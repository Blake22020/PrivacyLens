"""Serialize fresh pixels and verify the exact bytes that may be exported."""
from hashlib import sha256
from pathlib import Path
import struct
from zlib import crc32
from math import ceil, floor
from PIL import Image, ImageFilter, ImageStat

from .detect import WARN, analyze, exiftool, run_exiftool
from .graph import CONFIG, evaluate


PROTECTED_TEXT = {"name", "address", "phone", "plate", "document", "qr", "secret", "metadata"}
MASK_STYLES = {"adaptive", "solid", "pixelate", "blur"}
INK = (18, 24, 35)


def mask_parameters(feature):
    """Choose blur radius and pixel size from region geometry and configured risk."""
    left, top, right, bottom = map(int, feature["box"])
    shortest = max(1, min(right - left, bottom - top))
    confidence = min(1.0, max(0.0, float(feature.get("confidence", 1.0))))
    weights = CONFIG["weights"]
    max_weight = max(float(value) for value in weights.values()) or 1.0
    risk = min(1.0, max(0.0, float(weights.get(feature.get("kind"), 0)) / max_weight))
    radius = min(shortest * 0.48, (0.24 * shortest + 3.5) * (1 + 0.22 * risk + 0.18 * confidence))
    max_block = max(3, floor(shortest * 0.45))
    block = min(max_block, max(3, round((0.15 * shortest + 1) * (1 + 0.45 * risk + 0.2 * confidence))))
    return dict(radius=round(radius, 2), block=block)


def _region_style(feature, style, box):
    if style != "adaptive":
        return style
    kind = feature.get("kind", "")
    left, top, right, bottom = box
    if kind in CONFIG["critical"] or kind in PROTECTED_TEXT or kind == "manual" or min(right-left, bottom-top) < 8:
        return "solid"
    ratio = (right - left) / max(1, bottom - top)
    if kind == "face" or (kind in {"school", "city"} and ratio <= 3):
        return "blur"
    return "pixelate"


def _surrounding_color(source, box):
    """Choose an opaque fill from the median color immediately outside the mask."""
    l, t, r, b = box
    strips = [
        (l, max(0, t-4), r, t), (l, b, r, min(source.height, b+4)),
        (max(0, l-4), t, l, b), (r, t, min(source.width, r+4), b),
    ]
    samples = [source.crop(strip).resize((16, 4), Image.Resampling.NEAREST) for strip in strips
               if strip[0] < strip[2] and strip[1] < strip[3]]
    if not samples:
        return INK
    border = Image.new("RGB", (16, 4 * len(samples)))
    for row, sample in enumerate(samples):
        border.paste(sample, (0, row * 4))
    return tuple(int(channel) for channel in ImageStat.Stat(border).median)


def _blur_region(source, result, box, radius):
    left, top, right, bottom = box
    padding = ceil(radius * 2)
    outer = (max(0, left - padding), max(0, top - padding), min(source.width, right + padding), min(source.height, bottom + padding))
    blurred = source.crop(outer).filter(ImageFilter.GaussianBlur(radius=radius))
    region = blurred.crop((left - outer[0], top - outer[1], right - outer[0], bottom - outer[1]))
    result.paste(region, (left, top))


def _pixelate_region(source, result, box, block):
    left, top, right, bottom = box
    width, height = right - left, bottom - top
    crop = source.crop(box)
    reduced = crop.resize((max(1, width // block), max(1, height // block)), Image.Resampling.BOX)
    result.paste(reduced.resize((width, height), Image.Resampling.NEAREST), (left, top))


def render(image, features, selected, path, mask_style="solid"):
    if mask_style not in MASK_STYLES:
        raise ValueError("Неизвестный способ маскирования")
    result = image.copy()
    result.info.clear()
    chosen = [f for f in features if f["id"] in selected and f["box"]]
    chosen.sort(key=lambda f: _region_style(f, mask_style, tuple(map(int, f["box"]))) == "solid")
    for feature in chosen:
        box = tuple(map(int, feature["box"]))
        effect = _region_style(feature, mask_style, box)
        if effect == "solid":
            result.paste(_surrounding_color(image, box), box)
            continue
        parameters = mask_parameters(feature)
        if effect == "blur":
            _blur_region(image, result, box, parameters["radius"])
        else:
            _pixelate_region(image, result, box, parameters["block"])
    result.save(path, format="PNG", optimize=False)
    if tool := exiftool():
        run_exiftool(tool, "-overwrite_original", "-all=", str(path.resolve()), timeout=20)


def png_clean(data):
    if data[:8] != b"\x89PNG\r\n\x1a\n":
        return False
    offset = 8
    has_pixels = False
    while offset + 12 <= len(data):
        size, kind = struct.unpack_from(">I4s", data, offset)
        end = offset + size + 8
        if end + 4 > len(data) or crc32(data[offset + 4:end]) != struct.unpack_from(">I", data, end)[0]:
            return False
        if (offset == 8) != (kind == b"IHDR") or (kind == b"IHDR" and size != 13):
            return False
        has_pixels |= kind == b"IDAT"
        offset += size + 12
        if kind == b"IEND":
            return has_pixels and offset == len(data) and size == 0
        if kind not in {b"IHDR", b"IDAT"}:
            return False
    return False


def verify(path: Path, scenario, threshold):
    data = path.read_bytes()
    _, found, tags, ready, notes = analyze(path)
    result = evaluate(found, [], scenario, threshold)
    clean = png_clean(data) and not tags
    return dict(passed=bool(clean and ready and result["feasible"]),
                residual=result["residual"], findings=len(found), clean_metadata=clean,
                detectors_ready=ready, sha256=sha256(data).hexdigest(),
                areas=[dict(kind=f["kind"], box=f["box"]) for f in found if f["box"]],
                notes=[*notes, WARN])
