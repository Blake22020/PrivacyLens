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
    assert initial["detection_by_kind"] == {
        "name": dict(tp=1, fp=0, fn=0), "qr": dict(tp=0, fp=0, fn=1),
    }
    assert initial["summary"]["M1"]["leakage"] == 1
    assert all(row["protected"] == 0 for row in initial["rows"])
    assert calls == [image_path, image_path]
    assert bench.run(manifest, split="test", checkpoint=checkpoint) == initial
    assert len(calls) == 2


def test_per_kind_counts_are_one_to_one_and_include_unmatched_classes():
    box = [0, 0, 20, 20]
    name = dict(kind="name", box=box)
    found = [name, name, dict(kind="phone", box=box)]
    truth = [name, dict(kind="metadata", box=None)]
    counts = {}
    assert bench.count_detections(found, truth, counts) == bench.matches(found, truth) == 1
    assert counts == {
        "name": dict(tp=1, fp=1, fn=0), "phone": dict(tp=0, fp=1, fn=0),
        "metadata": dict(tp=0, fp=0, fn=1),
    }


def test_published_comparison_can_be_recomputed_from_boxes():
    from pathlib import Path

    report = json.loads((Path(__file__).parents[1] / "docs" / "detection.json").read_text(encoding="utf-8"))
    for sample in ("calibration", "independent"):
        rows = report[f"{sample}_rows"]
        assert len(rows) == len({row["image"] for row in rows}) == report[sample]["count"]
        for version in ("before", "after"):
            summary = report[sample][version]
            counts = {}
            for row in rows:
                assert all(set(item) == {"kind", "box"} for item in row[version])
                bench.count_detections(row[version], row["truth"], counts)
            assert counts == summary["by_kind"]
            matched = sum(bench.matches(row[version], row["truth"]) for row in rows)
            detected = sum(len(row[version]) for row in rows)
            annotated = sum(len(row["truth"]) for row in rows)
            assert (matched, detected, annotated) == (summary["matched"], summary["detected"], summary["annotated"])
            assert summary["precision"] == matched / detected
            assert summary["recall"] == matched / annotated
            assert summary["f1"] == 2 * matched / (detected + annotated)
