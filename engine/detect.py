"""Local pixel, text and metadata detectors. Reports contain no matched text."""
import os
os.environ["PADDLE_PDX_DISABLE_MODEL_SOURCE_CHECK"] = "True"
os.environ["HF_HUB_OFFLINE"] = "1"
os.environ.setdefault("OMP_NUM_THREADS", "1")

import re
import shutil
import subprocess
import tempfile
import warnings
from functools import lru_cache

import cv2
import numpy as np
from PIL import Image, ImageOps

from .graph import ROOT

cv2.setNumThreads(2)
MODELS = ROOT / "models"
Image.MAX_IMAGE_PIXELS = 32_000_000
WARN = "Распознавание может пропустить данные. Проверьте изображение вручную."

PATTERNS = {
    "phone": r"(?<!\d)(?:\+?[178][ .-]?)?\(?\d{3}\)?[ .-]\d{3}[ .-]\d{2}[ .-]?\d{2}(?!\d)",
    "address": r"\b(?:ул\.|улица |проспект |street |address\s*:)|\b\d{1,5}\s+\w+\s+(?:St|Rd|Ave|Street)\b",
    "plate": r"\b[АВЕКМНОРСТУХABEKMHOPCTYX]\s?\d{3}\s?[АВЕКМНОРСТУХABEKMHOPCTYX]{2}\s?\d{2,3}\b|\b[A-Z]{2}\d{2}\s?[A-Z]{3}\b",
    "school": r"\b(?:школа|лицей|гимназия|school|academy)\b",
    "city": r"\b(?:город |г\.\s*|city\s*:)",
    "name": r"\b(?:имя|фио|name|student)\s*:",
    "document": r"\b(?:паспорт|удостоверение личности|водительское удостоверение|passport|identity card|driver.s licen[cs]e)\b",
    "secret": r"\b(?:пароль|секретно|ключ доступа|password|confidential|api[ _-]?key|token|снилс|инн)\b|\b\d{4}(?:[ -]\d{4}){3}\b",
}


def open_image(path):
    with warnings.catch_warnings():
        warnings.simplefilter("error", Image.DecompressionBombWarning)
        with Image.open(path) as original:
            if original.format not in {"PNG", "JPEG", "WEBP", "BMP", "TIFF"} or original.n_frames != 1:
                raise ValueError("Поддерживаются однослойные PNG, JPEG, WebP, BMP и TIFF")
            metadata = sorted(set(original.info) - {"dpi", "jfif", "jfif_version", "jfif_unit", "jfif_density"})
            if original.getexif():
                metadata = sorted(set(metadata) | {"exif"})
            image = ImageOps.exif_transpose(original).convert("RGBA")
            clean = Image.new("RGB", image.size, "white")
            clean.paste(image, mask=image.getchannel("A"))
            return clean, metadata


def exiftool():
    return os.environ.get("PRIVACYLENS_EXIFTOOL") or shutil.which("exiftool")


def run_exiftool(tool, *args, timeout):
    return subprocess.run([tool, *args], capture_output=True, timeout=timeout, check=True,
                          creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))


def inspect_metadata(path, tags):
    if tool := exiftool():
        proc = run_exiftool(tool, "-G1", "-s", "-j", str(path.resolve()), timeout=15)
        import json
        structural = {"PNG:ImageWidth", "PNG:ImageHeight", "PNG:BitDepth", "PNG:ColorType", "PNG:Compression",
                      "PNG:Filter", "PNG:Interlace", "PNG:PixelsPerUnitX", "PNG:PixelsPerUnitY", "PNG:PixelUnits"}
        tags = sorted(set(tags) | {k for k in json.loads(proc.stdout)[0] if ":" in k and k not in structural and
                      k.split(":", 1)[0] not in {"ExifTool", "System", "File", "JFIF", "Composite"}})
    return tags


@lru_cache(maxsize=1)
def ocr():
    det, rec = (MODELS / filename for filename in ("PP-OCRv5_mobile_det", "cyrillic_PP-OCRv5_mobile_rec"))
    if not all((p / "inference.yml").is_file() for p in (det, rec)):
        return None
    os.environ.setdefault("PADDLE_PDX_CACHE_HOME", paddle_cache().name)
    from paddleocr import PaddleOCR
    return PaddleOCR(text_detection_model_name=det.name, text_detection_model_dir=str(det),
                     text_recognition_model_name=rec.name, text_recognition_model_dir=str(rec),
                     use_doc_orientation_classify=False, use_doc_unwarping=False,
                     use_textline_orientation=False, device="cpu", enable_mkldnn=False, cpu_threads=2)


@lru_cache(maxsize=1)
def paddle_cache():
    return tempfile.TemporaryDirectory(prefix="privacylens-paddle-")


@lru_cache(maxsize=1)
def text_engines():
    from natasha import Doc, NewsEmbedding, NewsNERTagger, Segmenter
    from presidio_analyzer.predefined_recognizers import CreditCardRecognizer, EmailRecognizer, PhoneRecognizer
    return Doc, Segmenter(), NewsNERTagger(NewsEmbedding()), (
        ("secret", EmailRecognizer()), ("secret", CreditCardRecognizer()),
        ("phone", PhoneRecognizer(supported_regions=("RU", "US", "GB"))),
    )


@lru_cache(maxsize=1)
def faces():
    if not (model := MODELS / "yunet.onnx").is_file():
        return None
    import onnxruntime as ort
    ort.disable_telemetry_events()
    options = ort.SessionOptions()
    options.intra_op_num_threads = 2
    return ort.InferenceSession(str(model), sess_options=options, providers=["CPUExecutionProvider"])


def face_boxes(rgb, model):
    # YuNet outputs one classification, object and box head per grid stride.
    height, width = rgb.shape[:2]
    ratio = 640 / max(height, width)
    resized = cv2.resize(rgb, (max(1, round(width * ratio)), max(1, round(height * ratio))))
    sample = np.zeros((640, 640, 3), dtype=np.float32)
    sample[:resized.shape[0], :resized.shape[1]] = resized[:, :, ::-1]
    sample = np.ascontiguousarray(sample.transpose(2, 0, 1)[None])
    outputs = dict(zip([x.name for x in model.get_outputs()], model.run(None, {model.get_inputs()[0].name: sample})))
    boxes, scores = [], []
    for stride in (8, 16, 32):
        cls, obj = (outputs[f"{k}_{stride}"].ravel() for k in ("cls", "obj"))
        values = np.sqrt(np.clip(cls, 0, 1) * np.clip(obj, 0, 1))
        for index in np.flatnonzero(values >= .55):
            dx, dy, logw, logh = outputs[f"bbox_{stride}"][0, index]
            row, col = divmod(int(index), 640 // stride)
            w, h = np.exp([logw, logh]) * stride
            x, y = (col + dx) * stride - w / 2, (row + dy) * stride - h / 2
            sx, sy = width / resized.shape[1], height / resized.shape[0]
            boxes.append([float(x*sx), float(y*sy), float(w*sx), float(h*sy)])
            scores.append(float(values[index]))
    for index in np.asarray(cv2.dnn.NMSBoxes(boxes, scores, .55, .3)).ravel():
        x, y, w, h = boxes[index]
        yield (x, y, x + w, y + h), scores[index]


def visual_regions(bgr):
    height, width = bgr.shape[:2]
    scale = min(1, 1200 / max(height, width))
    small = cv2.resize(bgr, (max(1, round(width * scale)), max(1, round(height * scale))))
    gray = cv2.cvtColor(small, cv2.COLOR_BGR2GRAY)
    contours, _ = cv2.findContours(cv2.Canny(gray, 55, 150), cv2.RETR_LIST, cv2.CHAIN_APPROX_SIMPLE)
    documents = []
    for contour in contours:
        corners = cv2.approxPolyDP(contour, .025 * cv2.arcLength(contour, True), True)
        if len(corners) != 4 or not cv2.isContourConvex(corners):
            continue
        x, y, w, h = cv2.boundingRect(corners)
        if 1.2 <= w / h <= 2.2 and .025 <= w * h / gray.size <= .85 and cv2.contourArea(corners) >= .78 * w * h:
            documents.append(tuple(round(value / scale) for value in (x, y, x+w, y+h)))
    return documents


def document_region(box, candidates):
    left, top, right, bottom = box
    inside = [b for b in candidates if b[0] <= left and b[1] <= top and b[2] >= right and b[3] >= bottom
              and b[3] - b[1] >= 2.5 * (bottom - top)]
    return min(inside, key=lambda b: (b[2]-b[0]) * (b[3]-b[1]), default=None)


def text_kinds(line):
    found = {kind: .94 for kind, pattern in PATTERNS.items() if re.search(pattern, line, re.I)}
    doc_type, segmenter, ner, recognizers = text_engines()
    for kind, recognizer in recognizers:
        hits = recognizer.analyze(line, entities=recognizer.supported_entities)
        if hits:
            found[kind] = max(found.get(kind, 0), max(hit.score for hit in hits))
    if re.search("[А-Яа-яЁё]", line):
        doc = doc_type(line)
        doc.segment(segmenter)
        doc.tag_ner(ner)
        if any(span.type == "PER" for span in doc.spans):
            found.setdefault("name", .8)
    elif re.fullmatch(r"[A-Z][a-z]+(?: [A-Z][a-z]+){1,2}", line):
        found.setdefault("name", .62)
    return found


def analyze(path):
    image, tags = open_image(path)
    rgb = np.asarray(image)
    bgr = cv2.cvtColor(rgb, cv2.COLOR_RGB2BGR)
    width, height = image.size
    features, notes = [], []
    ready = True

    def add(kind, box, confidence, source, padding=4):
        if box is not None:
            l, t, r, b = box
            box = [max(0, int(np.floor(l)) - padding), max(0, int(np.floor(t)) - padding),
                   min(width, int(np.ceil(r)) + padding), min(height, int(np.ceil(b)) + padding)]
            if box[0] >= box[2] or box[1] >= box[3]:
                return
        features.append(dict(id=f"f{len(features) + 1}", kind=kind, box=box,
                             confidence=round(float(confidence), 5), source=source))

    model = faces()
    if model is not None:
        for box, score in face_boxes(rgb, model):
            add("face", box, score, "YuNet · ONNX Runtime", padding=8)
    else:
        ready = False
        notes.append("YuNet не установлен.")
    documents = visual_regions(bgr)
    qr = cv2.QRCodeDetector()
    ok, points = qr.detectMulti(bgr)
    if not ok:
        ok, points = qr.detect(bgr)
    if ok:
        for polygon in np.asarray(points).reshape(-1, 4, 2):
            l, t = polygon.min(axis=0)
            r, b = polygon.max(axis=0)
            add("qr", (l, t, r, b), .99, "OpenCV", padding=8)
    pipeline = ocr()
    if pipeline is not None:
        for page in pipeline.predict(bgr):
            for line, score, polygon in zip(page["rec_texts"], page["rec_scores"], page["rec_polys"]):
                l, t = np.min(polygon, axis=0)
                r, b = np.max(polygon, axis=0)
                for kind, strength in text_kinds(line).items():
                    if kind == "document":
                        region = document_region((l, t, r, b), documents)
                        if region:
                            add(kind, region, float(score) * strength, "PaddleOCR · контур OpenCV", padding=8)
                            continue
                        notes.append("Найден заголовок документа. Проверьте границы и остальные поля документа.")
                    add(kind, (l, t, r, b), float(score) * strength, "PaddleOCR · Presidio · Natasha")
    else:
        ready = False
        notes.append("Модели PaddleOCR не установлены.")
    tags = inspect_metadata(path, tags)
    if tags:
        add("metadata", None, 1, "ExifTool" if exiftool() else "Pillow")
    if not exiftool():
        notes.append("ExifTool недоступен. Используется проверка структуры PNG и Pillow.")
    return image, features, tags, ready, list(dict.fromkeys(notes))
