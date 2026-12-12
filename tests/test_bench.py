import json

from PIL import Image

from engine import bench


def test_custom_manifest_retains_missed_critical_data_as_leakage(tmp_path, monkeypatch):
    manifest = tmp_path / "custom.json"
    checkpoint = tmp_path / "checkpoint.json"
    image_path = tmp_path / "test.png"
    Image.new("RGB", (20, 10), "white").save(image_path)
    manifest.write_text(json.dumps({"records": [{
        "image": image_path.name,
        "split": "test",
        "truth": [
            {"kind": "name", "box": [1, 1, 5, 5]},
            {"kind": "qr", "box": [11, 1, 16, 5]},
        ],
    }]}))
    calls = []

    def analyze(path):
        calls.append(path)
        return Image.new("RGB", (20, 10), "white"), [
            {"id": "n", "kind": "name", "box": [1, 1, 5, 5], "confidence": 1},
        ], [], True, []

    monkeypatch.setattr(bench, "analyze", analyze)
    initial = bench.run(manifest, split="test", checkpoint=checkpoint)
    assert initial["recall"] == .5
    assert initial["precision"] == 1
    assert initial["summary"]["M1"]["leakage"] == 1
    assert all(row["protected"] == 0 for row in initial["rows"])
    assert calls == [image_path, image_path]
    assert bench.run(manifest, split="test", checkpoint=checkpoint) == initial
    assert len(calls) == 2
