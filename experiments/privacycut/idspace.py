"""Rescan IDSpace with the current detector, then compare measured box coverage."""
import argparse
import hashlib
import importlib.metadata
import json
import statistics
import tempfile
from pathlib import Path

import cv2
import numpy as np
from PIL import Image

from engine import bench, detect
from engine.graph import ROOT, cells, evaluate, optimize, utility_regions

PILOT = ROOT / "experiments" / "photo-pilot"
THRESHOLDS = (0, 8, 16, 24, 40)


def scan(pilot, output, legacy_png):
    rows = []
    records = json.loads((pilot / "idspace-manifest.json").read_text())["records"]
    with tempfile.TemporaryDirectory() as work:
        png = Path(work) / "legacy.png"
        for record in records:
            path = pilot / record["image"]
            if legacy_png:
                with Image.open(path) as source:
                    source.convert("RGB").save(png)
            _, found, _, ready, _ = detect.analyze(png if legacy_png else path)
            if not ready:
                raise RuntimeError("The production OCR and face models must be available")
            rows.append(dict(image=record["image"], sha256=hashlib.sha256(path.read_bytes()).hexdigest(),
                             detections=found))
            print(f"IDSpace: {len(rows)}/{len(records)}", flush=True)
    metadata = dict(legacy_png=legacy_png, detector_sha256=hashlib.sha256(Path(detect.__file__).read_bytes()).hexdigest(),
                    models={str(path.relative_to(ROOT)): hashlib.sha256(path.read_bytes()).hexdigest()
                            for path in sorted(detect.MODELS.rglob("*"))
                            if path.is_file() and (path.name.startswith("inference.") or path.suffix == ".onnx")},
                    packages={name: importlib.metadata.version(name) for name in
                              ("Pillow", "opencv-contrib-python", "onnxruntime", "paddleocr", "paddlepaddle")})
    bench.save_report(output, dict(metadata=metadata, rows=rows))


def covered_area(rectangle, boxes):
    l, t, r, b = rectangle
    intersections = {}
    for index, (x, y, u, v) in enumerate(boxes):
        intersection = max(l, x), max(t, y), min(r, u), min(b, v)
        if intersection[0] < intersection[2] and intersection[1] < intersection[3]:
            intersections[index] = intersection
    return sum(area for area, _ in cells(intersections).values())


def summarize(pilot, scans, output):
    records = json.loads((pilot / "idspace-manifest.json").read_text())["records"]
    metadata = json.loads((pilot / "idspace-mobile" / "metadata.json").read_text())["records"]
    countries = {f"idspace-mobile/{row['file']}": row["country"] for row in metadata}
    groups = {}
    for label, path in scans.items():
        data = json.loads(path.read_text())
        scan_metadata = data.get("metadata")
        predictions = {r["image"]: r for r in data["rows"]}
        if predictions.keys() != {r["image"] for r in records}:
            raise ValueError(f"{label} scan must contain the same 50 images as the manifest")
        rows = []
        for record in records:
            name = record["image"]
            sha = hashlib.sha256((pilot / name).read_bytes()).hexdigest()
            if "sha256" in predictions[name] and predictions[name]["sha256"] != sha:
                raise ValueError(f"Image changed: {name}")
            found = predictions[name]["detections"]
            truth = [{**t, "id": f"t{i}", "confidence": 1.0} for i, t in enumerate(record["truth"])]
            (target,) = truth
            l, t, r, b = target["box"]
            document_area = (r - l) * (b - t)
            with Image.open(pilot / name) as image:
                pixel_count = image.width * image.height
            region = [f for f in found if f["kind"] == "document" and f["box"] is not None]
            measurements = []
            for threshold in THRESHOLDS:
                for method, (algorithm, order) in bench.METHODS.items():
                    cut = optimize(found, "conference", threshold, algorithm, utility_regions(found), order)
                    masks = [f["box"] for f in found if f["id"] in cut["selected"] and f["box"] is not None]
                    covered = covered_area(target["box"], masks)
                    assessment = evaluate(truth, [target["id"]] if covered == document_area else [], "conference", threshold)
                    measurements.append(dict(threshold=threshold, method=method, status=cut["status"],
                                             covered=covered/document_area, full=int(covered == document_area),
                                             protected=int(assessment["feasible"]), masked=cut["area"]/pixel_count,
                                             background=1-(cut["area"]-covered)/(pixel_count-document_area)))
            entry = dict(image=name, country=countries[name], sha256=sha, detections=found,
                         document_findings=len(region), matched=bench.matches(region, truth),
                         best_iou=max((bench.overlap(f["box"], target["box"]) for f in region), default=0),
                         measurements=measurements)
            if label == "current":
                decoded, _ = detect.open_image(pilot / name)
                candidates = detect.visual_regions(cv2.cvtColor(np.asarray(decoded), cv2.COLOR_RGB2BGR))
                entry["best_contour_iou"] = max((bench.overlap(box, target["box"]) for box in candidates), default=0)
            rows.append(entry)
        totals = []
        for index, item in enumerate(rows[0]["measurements"]):
            batch = [row["measurements"][index] for row in rows]
            totals.append(dict(threshold=item["threshold"], method=item["method"],
                               full=sum(row["full"] for row in batch),
                               **{metric: statistics.mean(row[metric] for row in batch)
                                  for metric in ("covered", "masked", "background")}))
        groups[label] = dict(metadata=scan_metadata, document_findings=sum(r["document_findings"] for r in rows),
                             matched=sum(r["matched"] for r in rows), rows=rows, summary=totals)
    # Keep the per-image measurements small enough for ordinary Git review.
    temporary = None
    try:
        with tempfile.NamedTemporaryFile(mode="w", encoding="utf-8", dir=output.parent, delete=False) as file:
            temporary = Path(file.name)
            json.dump(dict(count=len(records), thresholds=THRESHOLDS, scans=groups), file,
                      ensure_ascii=False, separators=(",", ":"))
            file.write("\n")
        temporary.replace(output)
    finally:
        if temporary is not None:
            temporary.unlink(missing_ok=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)
    scanning = sub.add_parser("scan")
    scanning.add_argument("output", type=Path)
    scanning.add_argument("--pilot", type=Path, default=PILOT)
    scanning.add_argument("--legacy-png", action="store_true")
    comparing = sub.add_parser("compare")
    comparing.add_argument("baseline", type=Path)
    comparing.add_argument("current", type=Path)
    comparing.add_argument("output", type=Path)
    comparing.add_argument("--archive", type=Path)
    args = parser.parse_args()
    if args.command == "scan":
        scan(args.pilot, args.output, args.legacy_png)
    else:
        scans = dict(baseline=args.baseline, current=args.current)
        if args.archive:
            scans["archive"] = args.archive
        summarize(PILOT, scans, args.output)
