import socket

import cv2
import numpy as np
import pytest
import qrcode

from engine.detect import document_region, ocr_input, qr_boxes, text_kinds, text_regions


def page(*items):
    return {
        "rec_texts": [text for text, _, _ in items],
        "rec_scores": [.95] * len(items),
        "rec_polys": [[(x, 20), (end, 20), (end, 50), (x, 50)] for _, x, end in items],
    }


def test_label_and_value_form_one_region_in_reading_order():
    result = list(text_regions(page(("Петров", 186, 275), ("ФИО:", 12, 72), ("Максим", 68, 184))))
    assert [(kind, box) for kind, box, _ in result] == [("name", (12, 20, 275, 50))]
    assert 0 < result[0][2] <= .95


def test_separate_fields_and_columns_stay_separate():
    result = text_regions(page(("Город: Тула", 5, 182), ("Имя: Вадим", 188, 345), ("Лицей", 500, 582)))
    assert {(kind, box) for kind, box, _ in result} == {
        ("city", (5, 20, 182, 50)), ("name", (188, 20, 345, 50)), ("school", (500, 20, 582, 50))
    }


@pytest.mark.parametrize("line, expected", [
    ("Горoд: Тверь", "city"),
    ("Гороп Киров", "city"),
    ("Шкoлa №34", "school"),
    ("ул. Советская, 29", "address"),
    ("152 West Green Lane", "address"),
    ("+7 (900) 123–45–67", "phone"),
    ("СНИЛС: 111 111 111 11", "secret"),
    ("Р8О7СМ 34", "plate"),
    ("АМ67 ТХЕ", "plate"),
    ("National Identity Card", "document"),
    ("Сергей Волков", "name"),
])
def test_field_types(line, expected):
    assert set(text_kinds(line)) == {expected}


def test_email_uses_only_bundled_suffixes(monkeypatch):
    def offline(*args, **kwargs):
        pytest.fail("Detection attempted DNS resolution")

    monkeypatch.setattr(socket, "getaddrinfo", offline)
    assert "secret" in text_kinds("dev.team @ example . com")


@pytest.mark.parametrize("line", ["File Menu", "2025-11-17", "2025 г.", "12:45", "314159"])
def test_negative_lines(line):
    assert not text_kinds(line)


def test_document_heading_and_body_reference():
    card = (0, 0, 300, 180)
    assert document_region((28, 12, 152, 42), [card]) == card
    assert document_region((28, 110, 152, 147), [card]) is None
    fields = [(20, 6, 105, 26)]
    assert document_region((28, 34, 152, 60), [card], fields) is None
    assert document_region((28, 34, 152, 60), [card], fields, [(170, 15, 235, 110)]) == card


def test_ocr_contrast_preserves_coordinates_and_original_pixels():
    bgr = np.full((110, 300, 3), 165, np.uint8)
    bgr[25:60, 32:83] = 132
    result = ocr_input(bgr)
    assert bgr.min() == 132 and bgr.max() == 165
    assert result.shape == bgr.shape
    assert np.array_equal(result < 127, bgr < 150)
    assert result.max() == 255 and result.min() == 0


def test_qr_without_decoding():
    data = np.asarray(qrcode.make("offline", box_size=4).convert("RGB"))
    frame = np.full((260, 440, 3), 255, np.uint8)
    cv2.putText(frame, "HELLO", (20, 128), cv2.FONT_HERSHEY_SIMPLEX, 1, (0, 0, 0), 2)
    assert not list(qr_boxes(frame))
    frame[50:50+len(data), 260:260+len(data)] = data
    [(l, t, r, b)] = qr_boxes(frame)
    assert 260 <= l < r <= 260+len(data) and 50 <= t < b <= 50+len(data)


def test_jpeg_and_bmp_without_animation_attribute(tmp_path):
    from PIL import Image
    from engine.detect import open_image

    for suffix in ("jpg", "bmp"):
        path = tmp_path / f"card.{suffix}"
        Image.new("RGB", (37, 29), "white").save(path)
        image, tags = open_image(path)
        assert image.size == (37, 29)
        assert "exif" not in tags


def test_animated_webp_is_rejected(tmp_path):
    from PIL import Image
    from engine.detect import open_image

    path = tmp_path / "animated.webp"
    Image.new("RGB", (40, 30), "white").save(
        path, save_all=True, append_images=[Image.new("RGB", (40, 30), "red")], duration=100)
    with pytest.raises(ValueError, match="однослойные"):
        open_image(path)


def test_rotated_document_outline_requires_document_evidence():
    from engine.detect import document_boxes, visual_regions

    frame = np.full((420, 540, 3), 38, np.uint8)
    corners = cv2.boxPoints(((270, 210), (280, 155), 29)).astype(np.int32)
    cv2.fillConvexPoly(frame, corners, (140, 180, 214))
    candidates = visual_regions(frame)
    portrait = (170, 142, 214, 200)
    fields = [((240, 181, 325, 198), "Surname", .95),
              ((248, 208, 351, 226), "Date of birth", .95)]
    assert document_boxes(candidates, fields, [], []) == []
    assert document_boxes(candidates, fields[:1], [], [portrait]) == []
    [(box, _)] = document_boxes(candidates, fields, [], [portrait])
    l, t, r, b = box
    assert np.all((corners[:, 0] >= l-3) & (corners[:, 0] <= r+3))
    assert np.all((corners[:, 1] >= t-3) & (corners[:, 1] <= b+3))


def test_document_leaks_when_only_heading_is_covered():
    from engine.detect import document_boxes

    box = (110, 155, 190, 185)
    assert document_boxes([], [(box, "National ID", .97)], [(box, .97)], []) == []


def test_document_accepts_spaced_dates_only_with_portrait():
    from engine.detect import document_boxes

    box = (100, 100, 460, 315)
    dates = [((240, 171, 361, 189), "09 . 04 . 1987", .9),
             ((245, 220, 372, 240), "22 04 2032", .88)]
    assert document_boxes([box], dates, [], []) == []
    assert document_boxes([box], dates, [], [(121, 145, 211, 251)]) == [(box, .85)]
