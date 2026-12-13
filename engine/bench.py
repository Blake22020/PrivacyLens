"""Reproducible, renderer-annotated corpus and paired four-method benchmark."""
import argparse
import csv
import json
import os
import random
import statistics
import sys
import tempfile
import threading
import time
from pathlib import Path

import psutil
import qrcode
from PIL import Image, ImageDraw, ImageFont, PngImagePlugin

from .detect import analyze
from .graph import CONFIG, cells, evaluate, optimize, utility_regions

METHODS = {"M1": ("all", 3), "M2": ("exact", 1), "M3": ("exact", 2), "M4": ("exact", 3)}


def font(size):
    for candidate in (os.environ.get("PRIVACYLENS_FONT"), "/usr/share/fonts/TTF/DejaVuSans.ttf",
                      "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf", "/usr/share/fonts/TTF/GoogleSans-VariableFont_GRAD,opsz,wght.ttf", "C:/Windows/Fonts/arial.ttf"):
        if candidate and Path(candidate).exists():
            return ImageFont.truetype(candidate, size)
    raise RuntimeError("Установите DejaVu Sans или задайте PRIVACYLENS_FONT")


def generate(root, count=400, seed=753):
    root.mkdir(parents=True, exist_ok=True)
    records = []
    rng = random.Random(seed)
    for index in range(count):
        image = Image.new("RGB", (880, 560), rng.choice(["#dae7ef", "#ddd9ee", "#dce9df", "#e9e3d6"]))
        draw = ImageDraw.Draw(image)
        x, y = rng.randrange(26, 63), rng.randrange(25, 50)
        draw.rounded_rectangle((x, y, 850, 532), radius=16, fill="#ffffff", outline="#171f32", width=2)
        draw.rectangle((x+1, y+1, 849, y+75), fill="#263353")
        russian = (index + index // 10) % 2 == 0
        draw.text((x+24, y+18), "Материалы проекта" if russian else "Project materials",
                  font=font(31), fill="#fff")
        template = index % 10
        labels = [
            ("name", "Имя: Вера Ветрова" if russian else "Name: Vera Vale"),
            ("school", f"Школа Северного ветра {index%27}" if russian else f"Northwind Academy {index%27}"),
            ("city", "Город Снежногорье" if russian else "City: Northvale"),
        ][:3 if template < 7 else 2 if template < 9 else 0]
        if template in (1, 4, 7):
            labels.append(("phone", "Телефон: +1 (202) 555-01%02d" % (index % 100)))
        if template in (2, 5):
            labels.append(("address", "ул. Гипотетическая 42" if russian else "42 Fictional Street"))
        if template == 3:
            labels.append(("plate", "A123BC 77" if russian else "AB12 CDE"))
        if template == 6:
            labels.append(("secret", "Пароль: СИНТЕТИЧЕСКИЙ" if russian else "Password: SYNTHETIC"))
        if template == 8:
            labels.append(("document", "ПАСПОРТ • ОБРАЗЕЦ" if russian else "PASSPORT • SPECIMEN"))
        truth, utility = [], []
        for row, (kind, label) in enumerate(labels):
            pos = (x + 25 + rng.randrange(16), y + 100 + 42*row)
            face = font(28 + rng.randrange(4))
            box = list(draw.textbbox(pos, label, font=face))
            draw.text(pos, label, font=face, fill="#17243a")
            truth.append(dict(kind=kind, box=box))
            if kind in {"school", "name"}:
                utility.append(dict(box=box, value=4 if kind == "school" else 3))
        draw.line((x+25, 392, 816, 392), fill="#cad3df", width=2)
        draw.text((x+25, 418), "Схема измерений" if russian else "Measurement diagram", font=font(23), fill="#263353")
        for bar in range(10):
            end = 475 - (index + bar*7) % 35
            draw.rectangle((355+bar*43, end, 376+bar*43, 493), fill="#7686d7")
        utility.append(dict(box=[x+20, 410, 806, 502], value=5))
        if template in (0, 5):
            qr = qrcode.make(f"https://example.invalid/privacybench/{index}", box_size=3, border=4).convert("RGB")
            image.paste(qr, (711, 245))
            truth.append(dict(kind="qr", box=[723, 257, 699+qr.width, 233+qr.height]))
        tags = PngImagePlugin.PngInfo()
        if template in (0, 2):
            tags.add_text("Author", "Synthetic Research Persona")
            truth.append(dict(kind="metadata", box=None))
        filename = f"sample-{index+1:03}.png"
        image.save(root / filename, pnginfo=tags)
        records.append(dict(image=filename, truth=truth, utility=utility,
                            split="calibration" if index // 20 % 5 == 0 else "test"))
    (root / "manifest.json").write_text(json.dumps(dict(version=2, seed=seed, records=records), ensure_ascii=False), encoding="utf-8")
    return records


def overlap(a, b):
    if a is None or b is None:
        return float(a is None and b is None)
    width = max(0, min(a[2], b[2]) - max(a[0], b[0]))
    height = max(0, min(a[3], b[3]) - max(a[1], b[1]))
    area = width * height
    return area / ((a[2]-a[0])*(a[3]-a[1]) + (b[2]-b[0])*(b[3]-b[1]) - area)


def matches(detected, truth):
    candidates = [
        [j for j, t in enumerate(truth) if d["kind"] == t["kind"] and overlap(d["box"], t["box"]) >= .35]
        for d in detected
    ]
    owners = {}

    def assign(index, visited):
        for target in candidates[index]:
            if target not in visited:
                visited.add(target)
                if target not in owners or assign(owners[target], visited):
                    owners[target] = index
                    return True
        return False

    return sum(assign(i, set()) for i in range(len(detected)))


def count_detections(detected, truth, by_kind):
    """Accumulate one-to-one matches. No OCR strings or image data in reports."""
    matched = 0
    for kind in sorted({item["kind"] for item in detected + truth}):
        predictions = [item for item in detected if item["kind"] == kind]
        annotations = [item for item in truth if item["kind"] == kind]
        tp = matches(predictions, annotations)
        counts = by_kind.setdefault(kind, dict(tp=0, fp=0, fn=0))
        counts["tp"] += tp
        counts["fp"] += len(predictions) - tp
        counts["fn"] += len(annotations) - tp
        matched += tp
    return matched


def measured(call):
    process = psutil.Process()
    stop = threading.Event()
    memory = [process.memory_info().rss]
    def poll():
        while not stop.wait(.005):
            memory.append(process.memory_info().rss)
    monitor = threading.Thread(target=poll)
    monitor.start()
    start = time.perf_counter()
    try:
        result = call()
    finally:
        stop.set()
        monitor.join()
        memory.append(process.memory_info().rss)
    return result, (time.perf_counter()-start)*1000, max(memory)/2**20


def run(manifest, count=400, threshold=16, scenario="conference", split="all", progress=None, checkpoint=None):
    from hashlib import sha256

    manifest = manifest.resolve()
    root = manifest.parent
    if not 1 <= count or not 0 <= threshold < float("inf") or scenario not in CONFIG["scenarios"]:
        raise ValueError("Проверьте лимит, сценарий и порог эксперимента")
    raw = manifest.read_bytes()
    dataset = json.loads(raw)
    records = [r for r in dataset["records"] if split == "all" or r["split"] == split][:count]
    if not records:
        raise ValueError("Выбранная выборка пуста")
    paths = []
    fingerprint = sha256(raw)
    for record in records:
        path = (root / record["image"]).resolve()
        if not path.is_relative_to(root):
            raise ValueError("Путь изображения выходит за пределы корпуса")
        fingerprint.update(sha256(path.read_bytes()).digest())
        paths.append(path)
    corpus_digest = fingerprint.hexdigest()
    context = dict(corpus_sha256=corpus_digest, count=len(records), scenario=scenario, threshold=threshold, split=split)
    rows = []
    totals = [0, 0, 0]
    by_kind = {}
    start = 0
    if checkpoint:
        from . import detect, graph

        revision = sha256(repr(CONFIG).encode())
        for module in (detect, graph, sys.modules[run.__module__]):
            revision.update(Path(module.__file__).read_bytes())
        for model in sorted(p for p in detect.MODELS.rglob("*")
                            if p.is_file() and (p.suffix == ".onnx" or p.name.startswith("inference."))):
            revision.update(sha256(model.read_bytes()).digest())
        import importlib.metadata
        context["implementation"] = {
            "sha256": revision.hexdigest(),
            "python": sys.version,
            "packages": {package: importlib.metadata.version(package)
                         for package in ("paddlepaddle", "paddleocr", "onnxruntime", "ortools", "opencv-contrib-python")},
            "exiftool": detect.exiftool(),
        }
        if checkpoint.is_file():
            saved = json.loads(checkpoint.read_text(encoding="utf-8"))
            if saved["context"] != context:
                raise ValueError("Контрольная точка относится к другому корпусу, окружению или настройкам")
            rows, totals, by_kind = saved["rows"], saved["totals"], saved["by_kind"]
            start = len(rows) // len(METHODS)
            if len(rows) % len(METHODS) or start > len(records) or len(totals) != 3:
                raise ValueError("Повреждена контрольная точка эксперимента")
    if start < len(records):
        analyze(paths[start])  # warm up shared detectors
    for index, (record, path) in enumerate(zip(records, paths), 1):
        if index <= start:
            continue
        (image, found, _, ready, _), detect_ms, detect_mb = measured(lambda: analyze(path))
        if not ready:
            raise RuntimeError("Для эксперимента нужны обе модели PaddleOCR и YuNet")
        truth = [{**t, "id": f"t{i}", "confidence": 1} for i, t in enumerate(record["truth"])]
        tp = count_detections(found, truth, by_kind)
        totals = [a + b for a, b in zip(totals, (tp, len(found), len(truth)))]
        predicted_utility = utility_regions(found)
        pixel_count = image.width * image.height
        reference_utility = record.get("utility", [])
        _, valued_area = next(iter(cells({"image": [0, 0, *image.size]}, reference_utility).values()))
        for label, (algorithm, order) in METHODS.items():
            cut, elapsed, memory = measured(lambda: optimize(found, scenario, threshold, algorithm, predicted_utility, order))
            masks = [f for f in found if f["id"] in cut["selected"]]
            combined = truth + masks
            hidden = evaluate(combined, [f["id"] for f in masks], scenario, threshold)["hidden"]
            # Metadata is always discarded during fresh PNG encoding.
            hidden_truth = [t["id"] for t in truth if t["id"] in hidden or t["kind"] == "metadata"]
            oracle = evaluate(truth, hidden_truth, scenario, threshold)
            lost_utility = sum(cost for _, cost in cells(
                {f["id"]: f["box"] for f in masks if f["box"]}, reference_utility).values())
            rows.append(dict(image=record["image"], method=label, leakage=len(truth)-len(hidden_truth),
                             oracle_risk=oracle["residual"], protected=int(oracle["feasible"]),
                             masked=cut["area"]/pixel_count, utility=1-lost_utility/valued_area,
                             milliseconds=elapsed+detect_ms, peak_rss_mib=max(memory, detect_mb),
                             optimizer_status=cut["status"], optimizer_feasible=cut["feasible"]))
        if index == len(records) or index % 5 == 0:
            if checkpoint:
                save_report(checkpoint, dict(context=context, rows=rows, totals=totals, by_kind=by_kind))
            if progress:
                progress(index, len(records))
    tp, predicted, annotated = totals
    precision, recall = tp/max(1, predicted), tp/max(1, annotated)
    summary = {}
    for method in METHODS:
        selected = [r for r in rows if r["method"] == method]
        summary[method] = {key: statistics.mean(r[key] for r in selected)
                           for key in ("leakage", "oracle_risk", "protected", "masked", "utility", "milliseconds")}
        summary[method]["peak_rss_mib"] = max(r["peak_rss_mib"] for r in selected)
        summary[method]["optimizer_feasible"] = statistics.mean(r["optimizer_feasible"] for r in selected)
    return dict(count=len(records), scenario=scenario, threshold=threshold, split=split, seed=dataset.get("seed"),
                manifest_sha256=sha256(raw).hexdigest(), corpus_sha256=corpus_digest,
                detection_counts=dict(matched=tp, detected=predicted, annotated=annotated),
                detection_by_kind=by_kind,
                precision=precision, recall=recall, f1=2*precision*recall/max(1e-12, precision+recall),
                summary=summary, rows=rows)


def save_report(path, report):
    temporary = None
    try:
        with tempfile.NamedTemporaryFile(mode="w", encoding="utf-8", dir=path.parent, delete=False) as file:
            temporary = Path(file.name)
            json.dump(report, file, indent=2, ensure_ascii=False)
        temporary.replace(path)
    finally:
        if temporary is not None:
            temporary.unlink(missing_ok=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--dataset", type=Path, default=Path("dataset"))
    parser.add_argument("--output", type=Path, default=Path("benchmark.json"))
    parser.add_argument("--count", type=int, default=400)
    parser.add_argument("--split", choices=["all", "calibration", "test"], default="all")
    parser.add_argument("--scenario", choices=CONFIG["scenarios"], default="conference")
    parser.add_argument("--threshold", type=float)
    parser.add_argument("--checkpoint", type=Path)
    parser.add_argument("--generate-only", action="store_true")
    args = parser.parse_args()
    if args.generate_only:
        generate(args.dataset)
    else:
        manifest = args.dataset / "manifest.json"
        if not manifest.exists():
            generate(args.dataset)
        threshold = args.threshold if args.threshold is not None else float(CONFIG["scenarios"][args.scenario]["threshold"])
        if args.checkpoint and args.output.resolve() == args.checkpoint.resolve():
            parser.error("--output and --checkpoint need different paths")
        report = run(manifest, args.count, threshold, args.scenario, args.split,
                     lambda done, total: print(f"PrivacyBench {done}/{total}", file=sys.stderr, flush=True),
                     args.checkpoint)
        save_report(args.output, report)
        print(json.dumps({k:v for k,v in report.items() if k != "rows"}, indent=2))
