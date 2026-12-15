"""Local pixel, text and metadata detectors. Reports contain no matched text."""
import os
os.environ["PADDLE_PDX_DISABLE_MODEL_SOURCE_CHECK"] = "True"
os.environ["HF_HUB_OFFLINE"] = "1"
os.environ.setdefault("OMP_NUM_THREADS", "1")

import re
import shutil
import subprocess
import tempfile
import unicodedata
import warnings
from functools import lru_cache

import cv2
import numpy as np
from PIL import Image, ImageOps, UnidentifiedImageError

from .graph import ROOT

cv2.setNumThreads(2)
MODELS = ROOT / "models"
Image.MAX_IMAGE_PIXELS = 32_000_000
WARN = "Распознавание может пропустить данные. Проверьте изображение вручную."

PLATE_LETTER = r"[АВЕКМНОРСТУХABEKMHOPCTYX]"
PATTERNS = {
    "phone": (r"\b(?:телефон|тел\.?|моб\.?|phone|mobile|tel\.?)\s*:"
              r"|(?<!\d)\+?\d{10,15}(?!\d)"
              r"|(?<!\d)(?:\+?[178][ .-]*)?\(?\d{3}\)?[ .-]*\d{3}[ .-]*\d{2}[ .-]*\d{2}(?!\d)"),
    "address": (r"\b(?:ул\.|улица |проспект |пр-т |пер\.|переулок |наб\.|street |(?:address|адрес)\s*:|кв\.|квартира |дом\s*\d)"
                r"|\b\d{1,5}\s+(?:[\w'-]+\s+){1,4}(?:St|Rd|Ave|Street|Road|Avenue|Lane|Blvd|Drive)\b"),
    "plate": (rf"\b{PLATE_LETTER}\s?\d{{3}}\s?{PLATE_LETTER}\s?{PLATE_LETTER}[ -]?\d{{2,3}}\b"
              r"|\b[A-Z]{2}\s?\d{2}[ -]?[A-Z]{3}\b"),
    "school": r"\b(?:школа|лицей|гимназия|колледж|университет|school|academy|college|university)\b",
    "city": r"\b(?:город\b|г\.\s*(?=[а-яё])|city\s*:)",
    "name": (r"\b(?:имя|ф\.?\s?и\.?\s?о|name|student|фамилия)\s*[:.]"
             r"|^(?:имя|фио|фамилия|name|student)\s+[^\W\d_]{2,}\s+[^\W\d_]{2,}$"),
    "document": r"\b(?:паспорт|удостоверение личности|водительское удостоверение|passport|identity card|driver['’]?s? licen[cs]e)\b",
    "secret": (r"\b(?:пароль|логин|уч[её]тная запись|дата рождения|домофон|username|date of birth|секретно|ключ доступа|"
               r"password|confidential|api[ _-]?key|token|снилс|инн)\b|\b\d{4}(?:[ -]?\d{4}){3}\b"),
}
# Only tolerate a substitution in a field label, never in the value.
LABELS = {
    "city": ("город",), "school": ("школа", "лицей", "гимназия", "school", "academy"),
    "phone": ("телефон", "phone"), "secret": ("пароль", "логин", "password", "username"),
    "document": ("паспорт", "passport"), "address": ("улица", "адрес", "address"),
}
CYRILLIC = re.compile("[А-Яа-яЁё]")
OCR_WORD = re.compile("[A-Za-zА-Яа-яЁё]+")
LATIN_LOOKALIKES = str.maketrans("ABCEHKMOPTXYaceopxy", "АВСЕНКМОРТХУасеорху")
CYRILLIC_LOOKALIKES = str.maketrans("АВСЕНКМОРТХУасеорху", "ABCEHKMOPTXYaceopxy")
EVENT_LABEL = re.compile(r"(?:семинар|вебинар|лекция|конференция|практикум|seminar|webinar|lecture|conference|workshop)", re.I)


def open_image(path):
    try:
        return _decode_image(path)
    except (Image.DecompressionBombWarning, Image.DecompressionBombError) as error:
        raise ValueError("Слишком большое изображение. Уменьшите его до 32 Мп.") from error
    except (UnidentifiedImageError, OSError, SyntaxError) as error:
        raise ValueError("Не удалось прочитать изображение. Проверьте формат файла и доступ к нему.") from error


def _decode_image(path):
    with warnings.catch_warnings():
        warnings.simplefilter("error", Image.DecompressionBombWarning)
        with Image.open(path) as original:
            if original.format not in {"PNG", "JPEG", "WEBP", "BMP", "TIFF"} or getattr(original, "n_frames", 1) != 1:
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
    from tldextract import TLDExtract

    # Presidio's default validator fetches a public suffix list on first use.
    suffixes = TLDExtract(suffix_list_urls=(), cache_dir=None)

    class OfflineEmailRecognizer(EmailRecognizer):
        def validate_result(self, pattern_text):
            return bool(suffixes(pattern_text).fqdn)

    return Doc, Segmenter(), NewsNERTagger(NewsEmbedding()), (
        ("secret", OfflineEmailRecognizer()), ("secret", CreditCardRecognizer()),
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
    documents = set()
    for contour in contours:
        corners = cv2.approxPolyDP(contour, .025 * cv2.arcLength(contour, True), True)
        if len(corners) != 4 or not cv2.isContourConvex(corners):
            continue
        x, y, w, h = cv2.boundingRect(corners)
        if 1.2 <= w / h <= 2.2 and .025 <= w * h / gray.size <= .85 and cv2.contourArea(corners) >= .78 * w * h:
            documents.add(tuple(round(value / scale) for value in (x, y, x+w, y+h)))

    # Card outlines can be rounded, rotated, or visible in color only. Close
    # short gaps before measuring rectangularity in the contour's own frame.
    lab = cv2.cvtColor(small, cv2.COLOR_BGR2LAB)
    edges = cv2.Canny(lab[:, :, 0], 38, 110)
    for channel in (1, 2):
        edges |= cv2.Canny(lab[:, :, channel], 18, 54)
    closed = cv2.morphologyEx(edges, cv2.MORPH_CLOSE, np.ones((5, 5), np.uint8))
    contours, _ = cv2.findContours(closed, cv2.RETR_LIST, cv2.CHAIN_APPROX_SIMPLE)
    for contour in contours:
        _, (a, b), _ = cv2.minAreaRect(contour)
        area = a * b
        if not .015 * gray.size <= area <= .90 * gray.size or max(a, b) > 3 * min(a, b):
            continue
        if cv2.contourArea(contour) < .70 * area:
            continue
        x, y, w, h = cv2.boundingRect(contour)
        documents.add(tuple(round(value / scale) for value in (x, y, x+w, y+h)))
    return sorted(documents)


def document_region(box, candidates, fields=(), portraits=()):
    left, top, right, bottom = box
    inside = []
    for candidate in candidates:
        x, y, r, b = candidate
        if not (x <= left and y <= top and r >= right and b >= bottom and b-y >= 2.5 * (bottom-top)):
            continue
        # A reference below other fields is not a heading. A portrait inside
        # the same card is independent evidence even for nonstandard layouts.
        has_portrait = any(x <= l and y <= t and u <= r and v <= b for l, t, u, v in portraits)
        above = any(x <= l and y <= t and u <= r and v <= top for l, t, u, v in fields)
        if has_portrait or (not above and (top + bottom) / 2 <= y + (b-y) / 3):
            inside.append(candidate)
    return min(inside, key=lambda b: (b[2]-b[0]) * (b[3]-b[1]), default=None)



DOCUMENT_FIELDS = tuple(re.compile(pattern, re.I) for pattern in (
    r"\b(?:surname|given names?|forename|nom|pr[eé]nom|cognome|apellido|mbiemri|фамилия)\b",
    r"\b(?:birth|naissance|nacimiento|nascita|lindjes|рождения)\b",
    r"\b(?:expir\w*|valid until|validite|scadenza|vencimiento|skadimit|действителен)\b",
    r"\b(?:nationality|nationalit[eé]|nacionalidad|cittadinanza|shtet[eë]sia|гражданство)\b",
    r"\b(?:signature|firma|n[eë]nshkrimi|подпись)\b",
))
DOCUMENT_TITLE = re.compile(
    r"\b(?:identity document|identification card|national id|id card|carte (?:nationale d['’ ]?)?identit[eé]|"
    r"carteira de identidade|carta d['’ ]identit[aà]|documento (?:de identidad|nacional de identidad)|"
    r"let[eë]rnjoftim|passaporto|passeport|pasaporte|passaporte|personalausweis)\b", re.I
)
DOCUMENT_DATE = re.compile(
    r"(?<!\d)(?:\d{4}\s*[./-]\s*\d{1,2}\s*[./-]\s*\d{1,2}|"
    r"\d{1,2}\s*[./-]\s*\d{1,2}\s*[./-]\s*(?:\d{4}|\d{2})|"
    r"\d{1,2}\s+\d{1,2}\s+\d{4})(?!\d)"
)
MRZ_LINE = re.compile(r"(?:[PIVAC][A-Z<][A-Z]{3}[A-Z<]+<{2}|[A-Z0-9<]{12,}<{2})[A-Z0-9<]*")


def contains_box(outer, inner):
    return outer[0] <= inner[0] and outer[1] <= inner[1] and outer[2] >= inner[2] and outer[3] >= inner[3]


def document_boxes(candidates, lines, headings, portraits):
    """Require document evidence as well as a plausible card outline."""
    proposals = []
    for candidate in candidates:
        local = [(box, text, score) for box, text, score in lines if contains_box(candidate, box)]
        has_portrait = any(contains_box(candidate, box) for box in portraits)
        text = " ".join(line for _, line, _ in local)
        fields = sum(bool(pattern.search(text)) for pattern in DOCUMENT_FIELDS)
        dates = sum(bool(DOCUMENT_DATE.search(line)) for _, line, _ in local)
        mrz = any(len(value) >= 25 and MRZ_LINE.fullmatch(value)
                  for _, line, _ in local for value in [re.sub(r"\s+", "", line.upper())])
        anchored = any(document_region(box, (candidate,), [bounds for bounds, _, _ in local], portraits)
                       for box, _ in headings)
        if anchored or mrz or (has_portrait and (fields >= 2 or dates >= 2)):
            x, y, r, b = candidate
            proposals.append(((r-x) * (b-y), candidate, .94 if anchored or mrz else .85))

    # Inner outlines of a card are common. Prefer the larger of near-duplicate
    # proposals, retaining separately located documents.
    retained = []
    for area, box, confidence in sorted(proposals, reverse=True):
        x, y, r, b = box
        if any(max(0, min(r, u) - max(x, l)) * max(0, min(b, v) - max(y, t)) >= .78 * area
               for (l, t, u, v), _ in retained):
            continue
        retained.append((box, confidence))
    return retained


def normalize_name_text(line):
    return OCR_WORD.sub(
        lambda match: match[0].translate(LATIN_LOOKALIKES) if CYRILLIC.search(match[0]) else match[0],
        line,
    )


def entity_spans(line):
    doc_type, segmenter, ner, _ = text_engines()
    doc = doc_type(line)
    doc.segment(segmenter)
    doc.tag_ner(ner)
    return doc.spans


def person_spans(line):
    return [span for span in entity_spans(line) if span.type == "PER"]


def approximate_label(line):
    prefix = re.match(r"^([a-zA-Zа-яА-ЯёЁ]{5,12})([:.,\s]+)(\S)", line)
    if not prefix or not (":" in prefix[2] or prefix[3].isupper() or prefix[3].isdigit()):
        return None
    word = prefix[1].casefold()
    for kind, labels in LABELS.items():
        for label in labels:
            if len(label) == len(word) and sum(a != b for a, b in zip(label, word)) == 1:
                return kind
    return None


def plate_candidate(line):
    """Correct homoglyphs only within a complete registration number."""
    candidate = line.upper().translate(CYRILLIC_LOOKALIKES)
    if not re.fullmatch(r"[A-Z0-9 -]{7,14}", candidate):
        return False
    if re.fullmatch(PATTERNS["plate"], candidate):
        return True
    # O can be a letter in a plate. Only replace it inside a numeric group.
    candidate = re.sub(r"(?<=\d)O(?=\d|\b)|\bO(?=\d)", "0", candidate)
    return bool(re.fullmatch(PATTERNS["plate"], candidate))


def text_kinds(line):
    line = unicodedata.normalize("NFKC", line).strip()
    line = re.sub(r"[‐‑‒–—−]", "-", line)
    line = re.sub(r"\s*([@.])\s*", r"\1", line) if "@" in line else line
    normalized = normalize_name_text(line)
    found = {kind: .94 for kind, pattern in PATTERNS.items()
             if re.search(pattern, line, re.I) or (normalized != line and re.search(pattern, normalized, re.I))}
    if not found and plate_candidate(line):
        found["plate"] = .82
    if not found and (kind := approximate_label(normalized)):
        found[kind] = .76

    # A numeric ID alone is not evidence of a second, independent phone field.
    numeric_id = re.search(r"\b(?:инн|снилс)\b", normalized, re.I)
    if numeric_id and not re.search(r"тел|phone|\+", line, re.I):
        found.pop("phone", None)
    _, _, _, recognizers = text_engines()
    for kind, recognizer in recognizers:
        if numeric_id and kind == "phone" and "phone" not in found:
            continue
        hits = recognizer.analyze(line, entities=recognizer.supported_entities)
        if hits:
            found[kind] = max(found.get(kind, 0), max(hit.score for hit in hits))

    # Use the whole line for disambiguation. Natasha often treats isolated
    # capitalized words in addresses and organizations as people.
    if CYRILLIC.search(normalized) and found.keys().isdisjoint({"city", "school", "address", "name"}):
        for span in entity_spans(normalized):
            if span.type == "PER" and (not found or (span.start > 0 and len(OCR_WORD.findall(span.text)) >= 2)):
                found.setdefault("name", .8)
            elif span.type == "LOC" and not found and span.start == 0 and span.stop == len(normalized):
                found["city"] = .74
    elif (not found and re.fullmatch(r"[A-Z][a-z]+(?:[ '-][A-Z][a-z]+){1,2}", line)
          and not re.search(r"\b(?:Home|Menu|File|Edit|View|Tools|Help|Page|New|Save|Search|Download|"
                            r"Account|Profile|Dashboard|Summary|Details|Close|Print|Create|Delete|Show|Update|"
                            r"Privacy|Service|Personal|Contact|Support|About)\b|(?:tions?|ments?|ings)\b", line)):
        found["name"] = .62
    return found


def ocr_lines(page):
    """Reassemble adjacent OCR fragments before assigning types and masks."""
    fragments = []
    for text, score, polygon in zip(page["rec_texts"], page["rec_scores"], page["rec_polys"]):
        if not (text := text.strip()):
            continue
        left, top = np.min(polygon, axis=0)
        right, bottom = np.max(polygon, axis=0)
        if right > left and bottom > top:
            fragments.append((tuple(map(int, (left, top, right, bottom))), text, float(score)))

    # Scan left to right. Only join a close neighbour on the same baseline
    # and of similar height. Do not bridge columns or separate form fields.
    rows = []
    for box, text, score in sorted(fragments):
        l, t, r, b = box
        for i in range(len(rows) - 1, -1, -1):
            (x, y, end, bottom), prior, confidence = rows[i]
            h = min(b - t, bottom - y)
            if (max(b - t, bottom - y) > 2 * h or abs((t+b) - (y+bottom)) > .65 * h
                    or not -.65 * h <= l - end <= .55 * h):
                continue
            if re.match(r"^[^\W\d_]+\s*[:：]", text) and not prior.endswith((':', '：')):
                continue
            weight = len(prior) / (len(prior) + len(text))
            rows[i] = ((x, min(y, t), max(end, r), max(bottom, b)), prior + " " + text,
                       confidence * weight + score * (1 - weight))
            break
        else:
            rows.append((box, text, score))
    return sorted(rows, key=lambda row: (row[0][1], row[0][0]))


def text_regions(page, fragments=None):
    lines = []
    for box, text, score in ocr_lines(page) if fragments is None else fragments:
        kinds = {kind: score * strength for kind, strength in text_kinds(text).items()}
        lines.append((normalize_name_text(text), box, kinds))

    # OCR reads vertically stacked badge fields as separate lines.
    ordered = sorted(lines, key=lambda line: line[1][1] + line[1][3])
    combined = []
    merged = set()
    for index, (text, box, kinds) in enumerate(ordered):
        if index in merged or not OCR_WORD.fullmatch(text) or not CYRILLIC.search(text):
            continue
        left, top, right, bottom = box
        height = bottom - top
        for following_index in range(index + 1, len(ordered)):
            following, other_box, other_kinds = ordered[following_index]
            other_left, other_top, other_right, other_bottom = other_box
            center_gap = (other_top + other_bottom - top - bottom) / 2
            if center_gap > 1.65 * height:
                break
            overlap = min(right, other_right) - max(left, other_left)
            if center_gap < .45 * height or overlap < .6 * min(right - left, other_right - other_left):
                continue
            if "name" in kinds and EVENT_LABEL.fullmatch(following):
                context = f"{text} {following}"
                if not any(span.start < len(text) for span in person_spans(context)):
                    del kinds["name"]
                break
            if not (OCR_WORD.fullmatch(following) and CYRILLIC.search(following)):
                break
            if "name" in kinds or "name" in other_kinds:
                full_name = f"{text} {following}"
                if any(span.start == 0 and span.stop == len(full_name) for span in person_spans(full_name)):
                    confidence = max(kinds.pop("name", 0), other_kinds.pop("name", 0))
                    combined.append(("name", (min(left, other_left), min(top, other_top),
                                              max(right, other_right), max(bottom, other_bottom)), confidence))
                    merged.add(following_index)
            break
    for _, box, kinds in lines:
        for kind, confidence in kinds.items():
            yield kind, box, confidence
    yield from combined


def ocr_input(bgr):
    """Stretch low contrast without changing page geometry or the exported image."""
    step = max(1, max(bgr.shape[:2]) // 512)
    sample = cv2.cvtColor(bgr[::step, ::step], cv2.COLOR_BGR2GRAY)
    lo, hi = cv2.minMaxLoc(sample)[:2]
    if 8 <= hi - lo < 100:
        gray = cv2.cvtColor(bgr, cv2.COLOR_BGR2GRAY)
        return cv2.cvtColor(cv2.normalize(gray, None, 0, 255, cv2.NORM_MINMAX), cv2.COLOR_GRAY2BGR)
    return bgr


def qr_boxes(bgr):
    # ArUco locates the corner markers without decoding any private payload.
    # OpenCV's single-code fallback can also return arbitrary groups of text.
    ok, points = cv2.QRCodeDetectorAruco().detectMulti(bgr)
    if not ok:
        ok, points = cv2.QRCodeDetector().detectMulti(bgr)
    if not ok:
        return
    for polygon in np.asarray(points).reshape(-1, 4, 2):
        l, t = polygon.min(axis=0)
        r, b = polygon.max(axis=0)
        yield l, t, r, b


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
    for box in qr_boxes(bgr):
        add("qr", box, .99, "OpenCV", padding=8)
    pipeline = ocr()
    if pipeline is not None:
        for page in pipeline.predict(ocr_input(bgr)):
            fragments = ocr_lines(page)
            regions = list(text_regions(page, fragments))
            headings = [(box, confidence) for kind, box, confidence in regions if kind == "document"]
            headings.extend((box, .94 * score) for box, text, score in fragments if DOCUMENT_TITLE.search(text))
            portraits = [f["box"] for f in features if f["kind"] == "face"]
            confirmed = document_boxes(documents, fragments, headings, portraits)
            for box, confidence in confirmed:
                padding = max(8, round(.02 * min(box[2] - box[0], box[3] - box[1])))
                add("document", box, confidence, "PaddleOCR · контур OpenCV", padding=padding)
            for box, confidence in dict(headings).items():
                if not any(contains_box(region, box) for region, _ in confirmed):
                    add("document", box, confidence, "PaddleOCR · заголовок")
                    notes.append("Найден заголовок документа. Проверьте границы и остальные поля документа.")
            for kind, box, confidence in regions:
                if kind != "document":
                    add(kind, box, confidence, "PaddleOCR · Presidio · Natasha")
    else:
        ready = False
        notes.append("Модели PaddleOCR не установлены.")
    tags = inspect_metadata(path, tags)
    if tags:
        add("metadata", None, 1, "ExifTool" if exiftool() else "Pillow")
    if not exiftool():
        notes.append("ExifTool недоступен. Используется проверка структуры PNG и Pillow.")
    return image, features, tags, ready, list(dict.fromkeys(notes))
