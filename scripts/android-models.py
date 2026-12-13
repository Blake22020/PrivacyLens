"""Export the verified Linux PaddleOCR weights to Android's offline ONNX runtime."""
import json
from pathlib import Path
import paddle2onnx
import yaml

root = Path(__file__).resolve().parents[1]
output = root / "models/android"
output.mkdir(exist_ok=True)
for stage, name in (("det", "PP-OCRv5_mobile_det"), ("rec", "cyrillic_PP-OCRv5_mobile_rec")):
    folder = root / "models" / name
    paddle2onnx.export(str(folder / "inference.json"), str(folder / "inference.pdiparams"),
                       str(output / f"{stage}.onnx"), opset_version=17, enable_optimize=False)
    if stage == "rec":
        spec = yaml.safe_load((folder / "inference.yml").read_text(encoding="utf-8"))
        alphabet = [""] + spec["PostProcess"]["character_dict"] + [" "]
        (output / "alphabet.json").write_text(json.dumps(alphabet), encoding="utf-8")
