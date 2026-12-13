"""Generate an independent synthetic field recognition set, without engine imports."""
import argparse
import hashlib
import json
import random
from pathlib import Path

import qrcode
from PIL import Image, ImageDraw, ImageFilter, ImageFont, PngImagePlugin

# Different vocabulary, renderer and layout from PrivacyBench. No real contact data.
FIELDS = {
    "name": ("ФИО: Анна Орлова", "Name: Colin Reed", "Иван Кузнецов", "Elena Morris",
             "Имя: Тимур Данилов", "Student: Emily Wood", "Олег Смирнов", "Name: James Scott"),
    "school": ("Лицей № 17", "Willow School", "Гимназия Восток", "Oak Grove Academy",
               "Школа искусств", "Linden School", "Лицей Горизонт", "Maple Academy"),
    "city": ("г. Пермь", "City: York", "Город: Самара", "City: Bristol",
             "Город Томск", "City: Cardiff", "г. Омск", "City: Boston"),
    "plate": ("К482ЕТ 16", "LF68 RXT", "С256ОР 178", "DG24 WLP",
              "В719МХ 23", "NK19 VRS", "Т508АА 50", "YP73 GHD"),
    "address": ("ул. Лунная, 81", "71 Garden Road", "проспект Мира, 10", "9 Harbor Ave",
                "Улица Садовая, 6", "18 Maple Street", "Адрес: Тихая, 14", "Address: 28 Elm St"),
    "phone": ("+1 415 555 0117", "Phone: 212-555-0184", "Телефон: 555-01-34", "+1 (303) 555-0156",
              "Тел.: 202 555 0127", "Phone: 310 555 0171", "+1-212-555-0196", "Phone: 6465550132"),
    "secret": ("Логин: demo42", "mike@example.org", "Пароль: Пример7", "Token: DEMO-481",
               "ИНН: 0000000000", "Username: tester", "Дата рождения: 03.04.1998", "Password: mock87"),
    "document": ("Паспорт РФ", "Passport", "Водительское удостоверение", "Identity Card",
                 "Удостоверение личности", "Driver's License", "ПАСПОРТ", "PASSPORT COPY"),
}
NEUTRAL = ("Monthly Report", "План работы", "Open Settings", "Статистика",
           "Sales Overview", "Сводка за месяц", "Team Schedule", "Время начала 14:30")


def generate(root, fonts, seed=916270):
    root.mkdir(parents=True, exist_ok=True)
    rng = random.Random(seed)
    records = []
    kinds = list(FIELDS)
    for i in range(40):
        if i % 2 == 0:
            rng.shuffle(kinds)
        rows = [(k, FIELDS[k][i // 2 % 8]) for k in kinds[(i % 2)*4:(i % 2+1)*4]] if i < 32 else []
        rows.insert(rng.randrange(len(rows)+1), (None, NEUTRAL[i % len(NEUTRAL)]))
        if i >= 32:
            rows.extend([(None, x) for x in ("2026-03-19", "Total 184.25", "График 3", "Version 2.4")])
        bg, fg = rng.choice([("#fffdf6", "#242924"), ("#ebf3ff", "#354368"),
                             ("#243146", "#ffffff"), ("#eeeeee", "#626262")])
        im = Image.new("RGB", (620, 334), bg)
        draw = ImageDraw.Draw(im)
        truth = []
        for j, (kind, text) in enumerate(rows):
            size = rng.randint(24, 33)
            path = rng.choice(fonts)
            face = ImageFont.truetype(path, size)
            while face.getlength(text) > 400:
                size -= 1
                face = ImageFont.truetype(path, size)
            xy = (rng.randint(18, 60), 14 + j*62 + rng.randrange(8))
            draw.text(xy, text, font=face, fill=fg)
            if kind:
                truth.append(dict(kind=kind, box=draw.textbbox(xy, text, font=face)))
        if i < 32 and i % 3 == 1:
            unit = rng.choice([2, 3, 4])
            qr = qrcode.make(f"mock-ticket-{i:04d}", border=4, box_size=unit).convert("RGB")
            x, y = 604 - qr.width, rng.randint(15, 310 - qr.height)
            im.paste(qr, (x, y))
            pad = unit * 4
            truth.append(dict(kind="qr", box=[x+pad, y+pad, x+qr.width-pad, y+qr.height-pad]))
        if i % 5 == 2:
            im = im.filter(ImageFilter.GaussianBlur(.8))
        tags = PngImagePlugin.PngInfo()
        if i < 32 and i % 4 == 2:
            tags.add_text("Comment", "Mock ticket")
            truth.append(dict(kind="metadata", box=None))
        filename = f"ticket-{i:02d}.png"
        im.save(root / filename, pnginfo=tags)
        records.append(dict(image=filename, split="test", truth=truth, utility=[]))
    hashes = [hashlib.sha256(path.read_bytes()).hexdigest() for path in fonts]
    manifest = dict(version=2, seed=seed, fonts=hashes, records=records)
    (root / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False), encoding="utf-8")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("root", type=Path)
    parser.add_argument("fonts", type=Path, nargs="+")
    args = parser.parse_args()
    generate(args.root, args.fonts)
