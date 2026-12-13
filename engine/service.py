"""Private JSON-lines bridge to Tauri. No network listener."""
import base64
import csv
import io
import json
import math
import os
import sys
import tempfile
import zipfile
from hashlib import sha256
from pathlib import Path
from PIL import Image

from . import bench
from .detect import WARN, analyze
from .graph import CONFIG, ROOT, evaluate, optimize, utility_regions
from .verify import png_clean, render, verify


def preview(image):
    copy = image.copy()
    copy.thumbnail((1400, 1000))
    buffer = io.BytesIO()
    copy.save(buffer, "PNG")
    return "data:image/png;base64," + base64.b64encode(buffer.getvalue()).decode()


def atomic_save(path, write):
    path = Path(path)
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as handle:
        temp = Path(handle.name)
    try:
        write(temp)
        os.replace(temp, path)
    finally:
        temp.unlink(missing_ok=True)


class Workspace:
    def __init__(self, temporary, progress=None):
        self.temporary = temporary
        self.progress = progress
        self.checked = None
        self.image = None
        self.results = None

    def execute(self, action, args):
        if action == "settings":
            return {key: {"label": s["label"], "threshold": float(s["threshold"])} for key, s in CONFIG["scenarios"].items()}
        if action == "bench":
            manifest = Path(args["manifest"]) if args.get("manifest") else ROOT / "dataset/manifest.json"
            if not args.get("manifest") and not manifest.is_file():
                manifest = self.temporary / "dataset/manifest.json"
                if not manifest.is_file():
                    bench.generate(manifest.parent)
            self.results = bench.run(manifest, int(args["count"]), float(args["threshold"]),
                                     args["scenario"], args["split"], self.progress)
            return {k: v for k, v in self.results.items() if k != "rows"}
        if action == "save_bench":
            if self.results is None:
                raise ValueError("Сначала запустите эксперимент")
            path = Path(args["path"])
            if path.suffix.lower() == ".csv":
                def write_csv(target):
                    with target.open("w", newline="", encoding="utf-8-sig") as file:
                        writer = csv.DictWriter(file, self.results["rows"][0].keys())
                        writer.writeheader()
                        writer.writerows(self.results["rows"])
                atomic_save(path, write_csv)
            elif path.suffix.lower() == ".json":
                atomic_save(path, lambda p: p.write_text(json.dumps(self.results, ensure_ascii=False, indent=2), encoding="utf-8"))
            else:
                raise ValueError("Выберите расширение .json или .csv")
            return True
        if action == "load":
            source = Path(args["path"]).resolve() if args.get("path") else ROOT / "docs/media/sample-before.png"
            if not args.get("path") and not source.is_file():
                bench.generate(self.temporary, 1)
                source = self.temporary / "sample-001.png"
            image, features, tags, ready, notes = analyze(source)
            thumbnail = preview(image)
            self.image, self.features, self.source = image, features, source
            self.detectors_ready = ready
            self.checked = None
            return dict(preview=thumbnail, width=image.width, height=image.height, name=source.name,
                        features=features, tags=tags, ready=ready, notes=notes, critical=CONFIG["critical"])
        if self.image is None:
            raise ValueError("Сначала откройте изображение")
        if action == "export":
            if self.checked is None:
                raise ValueError("Сначала выполните проверку результата")
            png, report = self.checked
            if args.get("sha256") != report["verification"]["sha256"]:
                raise ValueError("Результат изменился. Повторите проверку перед сохранением.")
            path = Path(args["path"]).resolve()
            if path == self.source or (path.exists() and self.source.exists() and path.samefile(self.source)):
                raise ValueError("Выберите отдельный файл для результата")
            if path.suffix.lower() == ".zip":
                def write_zip(target):
                    with zipfile.ZipFile(target, "w", zipfile.ZIP_DEFLATED) as archive:
                        archive.writestr("image.png", png)
                        archive.writestr("report.json", json.dumps(report, ensure_ascii=False, indent=2))
                atomic_save(path, write_zip)
            elif path.suffix.lower() == ".png":
                atomic_save(path, lambda p: p.write_bytes(png))
            else:
                raise ValueError("Выберите расширение .zip или .png")
            return True
        self.checked = None
        scenario, threshold = args["scenario"], float(args["threshold"])
        if not math.isfinite(threshold) or threshold < 0:
            raise ValueError("Порог должен быть конечным неотрицательным числом")
        manual = []
        for index, box in enumerate(args.get("manual", [])):
            l, t, r, b = map(int, box)
            if not (0 <= l < r <= self.image.width and 0 <= t < b <= self.image.height):
                raise ValueError("Маска выходит за границы изображения")
            manual.append(dict(id=f"m{index}", kind="manual", box=[l,t,r,b], confidence=1, source="Ручная маска"))
        features = [*self.features, *manual]
        utility = utility_regions(features)
        selected = {f["id"] for f in manual} | set(args.get("selected", []))
        if not selected <= {f["id"] for f in features}:
            raise ValueError("Неизвестный идентификатор маски")
        selected |= {f["id"] for f in features if f["kind"] == "metadata"}
        if action == "optimize":
            return optimize(features, scenario, threshold, args["method"], utility)
        result = evaluate(features, selected, scenario, threshold, utility)
        if action == "evaluate":
            return result
        if action not in {"prepare", "verify"}:
            raise ValueError("Неизвестная команда")
        output = self.temporary / "redacted.png"
        render(self.image, features, selected, output, args.get("mask_style", "adaptive"))
        png = output.read_bytes()
        if action == "verify":
            verification = verify(output, scenario, threshold)
            verification["mode"] = "rescan"
        else:
            clean = png_clean(png)
            verification = dict(
                mode="cached_findings", passed=False,
                residual=result["residual"], findings=None, clean_metadata=clean,
                detectors_ready=self.detectors_ready, sha256=sha256(png).hexdigest(),
                areas=[], notes=[WARN],
            )
        if not result["feasible"]:
            verification["notes"].insert(0, "Проверьте порог риска и полное покрытие обязательных областей.")
        if action == "verify" and result["feasible"] and verification["passed"]:
            report = dict(scenario=scenario, threshold=threshold, risk_before=result["initial"],
                          modeled_residual=result["residual"], masked_pixels=result["area"],
                          verification={k: v for k, v in verification.items() if k != "areas"},
                          dimensions=[self.image.width, self.image.height], weighted_mask_cost=result["cost"],
                          mask_style=args.get("mask_style", "adaptive"),
                          feature_counts={kind: sum(f["kind"] == kind for f in features) for kind in sorted({f["kind"] for f in features})})
            self.checked = png, report
        with Image.open(io.BytesIO(png)) as image:
            return dict(result=result, verification=verification, preview=preview(image), exportable=self.checked is not None)


def main():
    with tempfile.TemporaryDirectory(prefix="privacylens-") as directory:
        def progress(done, total):
            print("PRIVACYLENS_PROGRESS:" + json.dumps(dict(done=done, total=total)), flush=True)

        workspace = Workspace(Path(directory), progress)
        for line in sys.stdin:
            try:
                request = json.loads(line)
                reply = {"ok": workspace.execute(request["action"], request.get("args", {}))}
            except Exception as error:
                reply = {"error": str(error)}
            print("PRIVACYLENS:" + json.dumps(reply, ensure_ascii=True), flush=True)


if __name__ == "__main__":
    main()
