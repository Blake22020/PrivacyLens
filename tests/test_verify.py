import hashlib
import io
import json
import zipfile

import pytest
from PIL import Image, ImageDraw, PngImagePlugin

from engine import service
from engine.detect import MODELS, ROOT, open_image, text_regions
from engine.verify import mask_parameters, png_clean, render


def test_ocr_groups_split_name_without_masking_workshop_heading():
    lines = [
        ("Пракпический", (320, 227, 477, 265)),
        ("seminar", (343, 262, 447, 297)),
        ("Mаpинa", (809, 713, 916, 757)),
        ("Соколова", (795, 742, 930, 784)),
        ("Лицей «Маяк»", (785, 789, 931, 829)),
        ("Марина Соколова", (57, 1172, 277, 1223)),
    ]
    page = {
        "rec_texts": [text for text, _ in lines],
        "rec_scores": [.98, .70, .47, .98, .95, .83],
        "rec_polys": [[(l, t), (r, t), (r, b), (l, b)] for _, (l, t, r, b) in lines],
    }
    regions = {(kind, box) for kind, box, _ in text_regions(page)}
    assert regions == {
        ("name", (795, 713, 930, 784)),
        ("name", (57, 1172, 277, 1223)),
        ("school", (785, 789, 931, 829)),
    }


def test_render_overwrites_pixels_and_discards_metadata(tmp_path, monkeypatch):
    monkeypatch.setattr("engine.verify.exiftool", lambda: None)
    original = tmp_path / "source.png"
    tags = PngImagePlugin.PngInfo()
    tags.add_text("Author", "Synthetic Research Persona")
    background = (236, 216, 184)
    source = Image.new("RGB", (10, 10), background)
    source.paste((0, 0, 0), (1, 1, 4, 4))
    source.putpixel((2, 0), (255, 0, 0))
    source.save(original, pnginfo=tags)
    image, fields = open_image(original)
    assert fields == ["Author"]
    assert not png_clean(original.read_bytes())
    target = tmp_path / "result.png"
    render(image, [dict(id="f", box=[1, 1, 4, 4])], ["f"], target)
    raw = target.read_bytes()
    assert png_clean(raw)
    assert not png_clean(raw + b"hidden")
    assert not png_clean(raw[:-1])
    assert not png_clean(raw[:24] + bytes([raw[24] ^ 1]) + raw[25:])
    with Image.open(target) as redacted:
        assert redacted.info == {}
        assert redacted.getpixel((1, 1)) == background
        assert redacted.getpixel((4, 4)) == background
        assert redacted.getpixel((2, 0)) == (255, 0, 0)


def test_blur_is_sized_from_region_and_applies_to_phone(tmp_path, monkeypatch):
    monkeypatch.setattr("engine.verify.exiftool", lambda: None)
    source = Image.new("RGB", (100, 80), "white")
    draw = ImageDraw.Draw(source)
    for x in range(10, 50, 4):
        draw.rectangle((x, 12, x + 1, 45), fill="black")
    draw.line((58, 22, 91, 22), fill="black")
    features = [
        {"id": "face", "kind": "face", "box": [10, 10, 96, 58], "confidence": .92},
        {"id": "phone", "kind": "phone", "box": [58, 18, 92, 34], "confidence": .99},
    ]
    target = tmp_path / "blurred.png"
    render(source, features, ["face", "phone"], target, "blur")
    with Image.open(target) as output:
        assert output.crop((10, 10, 50, 48)).tobytes() != source.crop((10, 10, 50, 48)).tobytes()
        assert 0 < output.getpixel((75, 22))[0] < 255
    low = mask_parameters({**features[0], "confidence": .2})
    high = mask_parameters(features[0])
    assert high["radius"] > low["radius"]
    assert high["block"] >= low["block"]


def test_adaptive_pixelation_and_manual_style_override(tmp_path, monkeypatch):
    monkeypatch.setattr("engine.verify.exiftool", lambda: None)
    source = Image.new("RGB", (64, 64), "white")
    draw = ImageDraw.Draw(source)
    for x in range(8, 56, 4):
        draw.rectangle((x, 20, x + 1, 29), fill=(240, 40, 30))
    city = [{"id": "city", "kind": "city", "box": [8, 20, 56, 30], "confidence": .9}]
    pixelated_path = tmp_path / "pixelated.png"
    render(source, city, ["city"], pixelated_path, "adaptive")
    with Image.open(pixelated_path) as pixelated:
        before = source.crop((8, 20, 56, 30))
        after = pixelated.crop((8, 20, 56, 30))
        assert after.tobytes() != before.tobytes()
        assert after.getpixel((0, 0)) not in {(240, 40, 30), (255, 255, 255)}

    features = [{"id": "manual", "kind": "manual", "box": [8, 8, 56, 56], "confidence": 1}]
    target = tmp_path / "manual.png"
    render(source, features, ["manual"], target, "pixelate")
    with Image.open(target) as output:
        assert output.getpixel((8, 20)) not in {(240, 40, 30), (255, 255, 255), (18, 24, 35)}
    render(source, features, ["manual"], target, "adaptive")
    with Image.open(target) as output:
        assert output.getpixel((8, 20)) == (255, 255, 255)


@pytest.mark.skipif(not (MODELS / "yunet.onnx").is_file() or
                    not (ROOT / "docs/media/sample-before.png").is_file(), reason="Run model setup first")
def test_actual_detectors_and_export_use_verified_bytes(tmp_path, monkeypatch):
    analyze = service.analyze
    scans = []

    def count_scan(path):
        scans.append(path.name)
        return analyze(path)

    monkeypatch.setattr(service, "analyze", count_scan)
    monkeypatch.setattr("engine.verify.analyze", count_scan)
    workspace = service.Workspace(tmp_path)
    picture = workspace.execute("load", {"path": str(ROOT / "docs/media/sample-before.png")})
    assert picture["ready"]
    assert {"name", "school", "qr", "metadata"} <= {feature["kind"] for feature in picture["features"]}
    assert not any(feature["kind"] == "plate" for feature in picture["features"])
    png = tmp_path / "verified.png"
    archive_path = tmp_path / "verified.zip"
    options = {"scenario": "conference", "threshold": 0, "method": "exact", "mask_style": "solid"}
    with pytest.raises(ValueError):
        workspace.execute("export", {"path": str(png)})
    cut = workspace.execute("optimize", options)
    assert cut["feasible"]
    options.update(selected=cut["selected"], threshold=16)
    first = workspace.execute("prepare", options)
    changed = workspace.execute("prepare", {**options, "manual": [[50, 45, 300, 110]]})
    assert not first["exportable"] and not changed["exportable"]
    assert first["verification"]["sha256"] != changed["verification"]["sha256"]
    assert scans == ["sample-before.png"]
    with pytest.raises(ValueError):
        workspace.execute("export", {"path": str(png), "sha256": changed["verification"]["sha256"]})
    assert not png.exists()
    checked = workspace.execute("verify", options)
    assert checked["exportable"], checked["verification"]
    assert scans == ["sample-before.png", "redacted.png"]
    with pytest.raises(ValueError, match="изменился"):
        workspace.execute("export", {"path": str(png), "sha256": changed["verification"]["sha256"]})
    digest = checked["verification"]["sha256"]
    with pytest.raises(ValueError, match="отдельный"):
        workspace.execute("export", {"path": str(workspace.source), "sha256": digest})
    for path in (png, archive_path):
        workspace.execute("export", {"path": str(path), "sha256": digest})
    with zipfile.ZipFile(archive_path) as archive:
        raw = archive.read("image.png")
        report = json.loads(archive.read("report.json"))
    assert raw == png.read_bytes()
    assert report["verification"]["sha256"] == hashlib.sha256(raw).hexdigest()
    assert "Synthetic Research Persona" not in json.dumps(report)
    with Image.open(io.BytesIO(raw)) as redacted:
        assert list(redacted.size) == report["dimensions"]
    workspace.execute("evaluate", options)
    with pytest.raises(ValueError):
        workspace.execute("export", {"path": str(png)})


def test_invalid_files_and_pixel_limit_have_actionable_errors(tmp_path, monkeypatch):
    path = tmp_path / "фото.png"
    path.write_bytes(b"broken")
    with pytest.raises(ValueError, match="формат"):
        open_image(path)
    monkeypatch.setattr(Image, "MAX_IMAGE_PIXELS", 20)
    Image.new("RGB", (6, 6)).save(path)
    with pytest.raises(ValueError, match="32 Мп"):
        open_image(path)


def test_common_sensitive_labels():
    from engine.detect import text_kinds
    for label in ["Дата рождения: 01.02.2000", "Логин: example", "Домофон: 1234", "1234567890123456"]:
        assert "secret" in text_kinds(label)
    assert "phone" in text_kinds("+79991234567")
    assert "address" in text_kinds("Адрес: Тестовая, 7")
    assert "name" in text_kinds("Фамилия: Иванова")


def test_failed_rescan_revokes_export(tmp_path, monkeypatch):
    source = Image.new("RGB", (42, 42), "white")
    monkeypatch.setattr(service, "analyze", lambda _: (source, [], [], True, []))
    monkeypatch.setattr("engine.verify.exiftool", lambda: None)
    workspace = service.Workspace(tmp_path)
    workspace.execute("load", {"path": str(tmp_path / "input.png")})
    options = dict(scenario="conference", threshold=0, selected=[])
    monkeypatch.setattr("engine.verify.analyze", lambda _: (source, [], [], True, []))
    verified = workspace.execute("verify", options)
    assert verified["exportable"]
    monkeypatch.setattr("engine.verify.analyze", lambda _: (source, [], [], False, []))
    assert not workspace.execute("verify", options)["exportable"]
    with pytest.raises(ValueError, match="проверку"):
        workspace.execute("export", dict(path=str(tmp_path / "copy.png"), sha256=verified["verification"]["sha256"]))
