"""Explicit, one-time download. The application uses local directories only."""
from pathlib import Path
from urllib.request import urlretrieve
import hashlib
import tempfile

from huggingface_hub import snapshot_download

root = Path(__file__).resolve().parents[1] / "models"
root.mkdir(exist_ok=True)


def checksum(path):
    with path.open("rb") as model:
        return hashlib.file_digest(model, "sha256").hexdigest()


face = root / "yunet.onnx"
face_digest = "8f2383e4dd3cfbb4553ea8718107fc0423210dc964f9f4280604804ed2552fa4"
if not face.is_file() or checksum(face) != face_digest:
    with tempfile.TemporaryDirectory(dir=root) as work:
        download = Path(work) / face.name
        urlretrieve("https://media.githubusercontent.com/media/opencv/opencv_zoo/main/models/face_detection_yunet/face_detection_yunet_2023mar.onnx", download)
        if checksum(download) != face_digest:
            raise ValueError("Unexpected YuNet checksum")
        download.replace(face)

paddle_models = {
    "PP-OCRv5_mobile_det": ("0d63e78e2b680928f6b1747d76a08db6e645efb7", {
        "inference.json": "05feef1acb00aa4cd7362b15f7f501fc4f99d7b1fa73c1c871e0c7b1504b0f5c",
        "inference.pdiparams": "afa1820cb16c1fd0dad589d0f8b389139061c1ef6d68019685fd07be997dda5b",
        "inference.yml": "98069072e1b6b37d727fd9d9f11725faa46d6ea0de012f2ed26caea011c37699",
    }),
    "cyrillic_PP-OCRv5_mobile_rec": ("712d2d65556ccc1ea7b5d2bb232b018838b6a3ab", {
        "inference.json": "5d90f1bfca52d80c01de176c5238fae2459995a99ff1dbfe5319ab4ed1735df2",
        "inference.pdiparams": "434dc9fa2a99fa3653e08f8cf793ae56be7dd41c35c4980e6255147cc02bbc80",
        "inference.yml": "5c76cc91fa98410178a09f498db10050d0ec1634a660053d3005ab7be581f501",
    }),
}

for name, (revision, files) in paddle_models.items():
    folder = root / name
    valid = all((folder / f).is_file() and checksum(folder / f) == digest for f, digest in files.items())
    if not valid:
        snapshot_download(repo_id="PaddlePaddle/" + name, revision=revision, local_dir=folder,
                          allow_patterns=list(files), force_download=True)
        if any(checksum(folder / f) != digest for f, digest in files.items()):
            raise ValueError(f"Unexpected checksum for {name}")
