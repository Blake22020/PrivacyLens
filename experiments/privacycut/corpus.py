"""Place fictional printed data on photorealistic backgrounds and record its location."""
import json
import random
from pathlib import Path

import qrcode
from PIL import Image, ImageChops, ImageDraw, PngImagePlugin

from engine.bench import font

SEED = 8527
BACKGROUNDS = Path(__file__).with_name("photo-backgrounds.jpg")
LAYOUTS = (
    ("name", "school"), ("name", "city"), ("address", "plate"), ("name", "phone"),
    ("name", "school", "city"), ("name", "school", "qr"), ("name", "city", "address"),
    ("school", "city", "phone"),
    ("name", "school", "city", "phone"), ("name", "school", "city", "address", "plate"),
    ("name", "school", "city", "qr", "secret", "metadata"),
    ("name", "school", "city", "qr", "phone"),
)


def generate(root):
    root.mkdir(parents=True, exist_ok=True)
    rng = random.Random(SEED)
    with Image.open(BACKGROUNDS) as sheet:
        width, height = sheet.width // 2, sheet.height // 2
        photos = [sheet.crop((x, y, x + width, y + height)).convert("RGB")
                  for y in (0, height) for x in (0, width)]
    records = []
    for layout, kinds in enumerate(LAYOUTS):
        for variant, photo in enumerate(photos):
            russian = variant % 2 == 0
            name = ("Вера Ветрова", "Майя Снежная")[variant // 2] if russian else ("Vera Vale", "Maya Vale")[variant // 2]
            labels = {
                "name": f"Имя: {name}" if russian else f"Name: {name}",
                "school": "Школа Северного ветра" if russian else "Northwind Academy",
                "city": "Город Снежногорье" if russian else "City: Northvale",
                "address": "ул. Гипотетическая 42" if russian else "42 Fictional Street",
                "plate": "А123ВС 77" if russian else "AB12 CDE",
                "phone": f"Phone: +1 (202) 555-01{layout:02}",
                "secret": "Пароль: СИНТЕТИЧЕСКИЙ" if russian else "Password: SYNTHETIC",
            }
            ink = Image.new("RGB", photo.size, "white")
            draw = ImageDraw.Draw(ink)
            x, y = rng.randint(141, 156), rng.randint(133, 148)
            draw.text((x, y-52), "Материалы проекта" if russian else "Project materials",
                      font=font(30), fill="#263353")
            truth, tags = [], PngImagePlugin.PngInfo()
            qr = None
            for kind in kinds:
                if kind in labels:
                    size = rng.randint(22, 29)
                    pos = (x, y)
                    draw.text(pos, labels[kind], font=font(size), fill="#263353")
                    truth.append(dict(kind=kind, box=list(draw.textbbox(pos, labels[kind], font=font(size)))))
                    y += 48
                elif kind == "qr":
                    qr = qrcode.make(f"https://example.invalid/{layout}/{variant}", box_size=4, border=4).convert("RGB")
                    truth.append(dict(kind=kind, box=None))
                else:
                    tags.add_text("Author", "Synthetic Research Persona")
                    truth.append(dict(kind=kind, box=None))
            if qr is not None:
                qr_x, top = 502, 168
                text_boxes = [t["box"] for t in truth if t["box"]]
                if any(l < qr_x+qr.width and r > qr_x and t < top+qr.height and b > top
                       for l, t, r, b in text_boxes):
                    top = 120
                ink.paste(qr, (qr_x, top))
                next(t for t in truth if t["kind"] == "qr")["box"] = [
                    qr_x+16, top+16, qr_x+qr.width-16, top+qr.height-16]
            excerpt = ("Измерения выполнены в трёх сериях.\n"
                       "Результаты приведены в приложении.") if russian else (
                           "Measurements were taken in three runs.\n"
                           "Results are included in the appendix.")
            pos = (x, 382)
            face = font(19)
            draw.multiline_text(pos, excerpt, font=face, fill="#263353", spacing=7)
            utility = [dict(box=list(draw.multiline_textbbox(pos, excerpt, font=face, spacing=7)), value=5)]
            utility.extend(dict(box=t["box"], value=3) for t in truth if t["kind"] in {"school", "city"})
            filename = f"scene-{layout:02}-{variant}.png"
            ImageChops.multiply(photo, ink).save(root / filename, pnginfo=tags)
            group = str(len(truth)) if len(truth) < 4 else "4+"
            records.append(dict(image=filename, layout=layout, group=group, truth=truth, utility=utility))
    (root / "manifest.json").write_text(json.dumps(dict(seed=SEED, records=records), indent=2), encoding="utf-8")
    return records
