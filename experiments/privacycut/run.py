"""Evaluate M1–M4 against one reference using labels or the desktop detector."""
import argparse
import csv
import hashlib
import importlib.metadata
import itertools
import statistics
import tempfile
from pathlib import Path

from PIL import Image

from corpus import BACKGROUNDS, generate
from engine import bench, detect, verify
from engine.graph import CONFIG, ROOT, cells, evaluate, optimize, utility_regions

HERE = Path(__file__).resolve().parent
SCENARIO = "conference"
THRESHOLDS = (0, 4, 8, 12, 16, 20, 24, 32, 40)
RESCAN_THRESHOLD = 16
LEAKAGE_BUDGETS = (0, .05, .10, .20, .30, .40, .50, .60, .70, .80, 1)
RISK_EQUAL_TOLERANCE = 1.0


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def measure(image, truth, found, reference, export=None):
    total = sum(cost for _, cost in cells({"frame": [0, 0, *image.size]}, reference).values())
    output_cache = {}
    predicted_utility = utility_regions(found)
    for threshold in THRESHOLDS:
        for method, (algorithm, order) in bench.METHODS.items():
            cut = optimize(found, SCENARIO, threshold, algorithm, predicted_utility, order)
            selected = tuple(cut["selected"])
            masks = [f for f in found if f["id"] in selected and f["box"] is not None]
            key = tuple(sorted(tuple(f["box"]) for f in masks))
            hidden = evaluate(truth + masks, [f["id"] for f in masks], SCENARIO, threshold)["hidden"]
            if export is not None:
                if key not in output_cache:
                    verify.render(image, found, selected, export, "solid")
                    if not verify.png_clean(export.read_bytes()):
                        raise RuntimeError("Export returned a PNG with unexpected metadata")
                    output_cache[key] = None
                if threshold == RESCAN_THRESHOLD and output_cache[key] is None:
                    # Regenerate if the current file was written for different masks.
                    verify.render(image, found, selected, export, "solid")
                    output_cache[key] = verify.verify(export, SCENARIO, threshold)
            # The export always discards metadata, including in the oracle run.
            hidden_truth = [t["id"] for t in truth if t["id"] in hidden or t["kind"] == "metadata"]
            score = evaluate(truth, hidden_truth, SCENARIO, threshold)
            mask_area = cells({f["id"]: f["box"] for f in masks}, reference)
            weighted_loss = sum(cost for _, cost in mask_area.values())
            recheck = output_cache.get(key) if threshold == RESCAN_THRESHOLD else None
            yield dict(threshold=threshold, method=method, features=len(truth),
                       leaks=len(truth)-len(hidden_truth), risk=score["residual"], protected=int(score["feasible"]),
                       mask=cut["area"]/(image.width*image.height), utility=1-weighted_loss/total,
                       status=cut["status"], solver_feasible=int(cut["feasible"]),
                       rescan_passed=int(recheck["passed"]) if recheck is not None else "",
                       rescan_risk=recheck["residual"] if recheck is not None else "")


def aggregate(rows):
    summaries = []
    for group in ("all", "2", "3", "4+"):
        for threshold in THRESHOLDS:
            for method in bench.METHODS:
                subset = [r for r in rows if r["threshold"] == threshold and r["method"] == method
                          and (group == "all" or r["group"] == group)]
                leaks = sum(r["leaks"] for r in subset)
                count = sum(r["features"] for r in subset)
                summaries.append(dict(group=group, threshold=threshold, method=method, images=len(subset),
                                      leaks=leaks, features=count, leak_rate=leaks/count,
                                      **{metric: statistics.mean(r[metric] for r in subset)
                                         for metric in ("risk", "protected", "mask", "utility", "solver_feasible")},
                                      rescan_pass_rate=statistics.mean(r["rescan_passed"] for r in subset)
                                      if subset[0]["rescan_passed"] != "" else None,
                                      rescan_passed_with_leaks=sum(r["rescan_passed"] == 1 and r["leaks"] > 0
                                                                   for r in subset)
                                      if subset[0]["rescan_passed"] != "" else None))
    return summaries


def compare(summary):
    overall = [r for r in summary if r["group"] == "all"]
    points = {}
    for method in bench.METHODS:
        points[method] = [r for r in overall if r["method"] == method]
    budgets = []
    for cap in LEAKAGE_BUDGETS:
        for method, candidates in points.items():
            eligible = [r for r in candidates if r["leak_rate"] <= cap]
            point = max(eligible, key=lambda r: (r["utility"], -r["leak_rate"], -r["risk"]), default=None)
            budgets.append(dict(cap=cap, method=method, point=point))
    equal_leakage = []
    for first, second in itertools.combinations(points, 2):
        pairs = [(a, b) for a in points[first] for b in points[second]
                 if a["leaks"] == b["leaks"] and abs(a["risk"]-b["risk"]) <= RISK_EQUAL_TOLERANCE]
        # M1 has exactly one operating point. Repeated thresholds would repeat the same comparison.
        unique = {}
        for a, b in pairs:
            key = (a["leaks"], a["risk"], b["risk"], a["mask"], b["mask"], a["utility"], b["utility"])
            unique.setdefault(key, (a, b))
        equal_leakage.extend(dict(first=a, second=b, utility_delta=b["utility"]-a["utility"]) for a, b in unique.values())
    return dict(budgets=budgets, equal_leakage=equal_leakage)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--mode", required=True, choices=["oracle", "real"])
    parser.add_argument("--work", type=Path, required=True)
    parser.add_argument("--output", type=Path, default=HERE)
    args = parser.parse_args()
    if CONFIG["scenarios"][SCENARIO]["threshold"] != RESCAN_THRESHOLD:
        raise RuntimeError("Unexpected policy for the fixed experiment")
    records = generate(args.work)
    args.output.mkdir(exist_ok=True, parents=True)
    prefix = args.output / args.mode
    rows, counts, trace = [], {}, []
    with tempfile.TemporaryDirectory() as work:
        export = Path(work) / "redacted.png" if args.mode == "real" else None
        for record in records:
            path = args.work / record["image"]
            truth = [{**t, "id": f"t{i}", "confidence": 1.0} for i, t in enumerate(record["truth"])]
            if args.mode == "oracle":
                with Image.open(path) as source:
                    image = source.convert("RGB")
                found = [{**t, "id": f"f{i}"} for i, t in enumerate(truth)]
            else:
                image, found, _, ready, _ = detect.analyze(path)
                if not ready:
                    raise RuntimeError("The production OCR and face models must be available")
                bench.count_detections(found, truth, counts)
            trace.append(dict(image=record["image"], sha256=sha(path), **({"detections": found} if export else {})))
            for row in measure(image, truth, found, record["utility"], export):
                rows.append(dict(image=record["image"], group=record["group"], **row))
            print(f"{args.mode}: {len(trace)}/{len(records)}", flush=True)
    summary = aggregate(rows)
    with prefix.with_suffix(".csv").open("w", newline="", encoding="utf-8") as file:
        csv_rows = csv.DictWriter(file, fieldnames=rows[0].keys())
        csv_rows.writeheader()
        csv_rows.writerows(rows)
    sources = [ROOT / path for path in ("config/risk.json", "engine/graph.py",
                                       "engine/detect.py", "engine/verify.py", "engine/bench.py",
                                       "experiments/privacycut/corpus.py", "experiments/privacycut/run.py")]
    sources.append(BACKGROUNDS)
    packages = ("Pillow", "qrcode", "ortools")
    if args.mode == "real":
        packages += ("opencv-contrib-python", "onnxruntime", "paddleocr", "paddlepaddle", "presidio-analyzer", "natasha")
    bench.save_report(prefix.with_suffix(".json"), dict(
        mode=args.mode, scenario=SCENARIO, thresholds=THRESHOLDS, rescan_threshold=RESCAN_THRESHOLD,
        equal_risk_tolerance=RISK_EQUAL_TOLERANCE, manifest_sha256=sha(args.work / "manifest.json"),
        font_sha256=sha(Path(bench.font(20).path)),
        sources={str(path.relative_to(ROOT)): sha(path) for path in sources},
        packages={name: importlib.metadata.version(name) for name in packages},
        models={str(path.relative_to(ROOT)): sha(path) for path in sorted(detect.MODELS.rglob("*"))
                if path.is_file() and (path.name.startswith("inference.") or path.suffix == ".onnx")}
        if args.mode == "real" else {},
        detection_by_kind=counts, inputs=trace, summary=summary, **compare(summary)))


if __name__ == "__main__":
    main()
