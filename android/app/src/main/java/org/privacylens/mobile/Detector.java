package org.privacylens.mobile;

import ai.onnxruntime.*;
import android.content.res.AssetManager;
import android.graphics.*;
import com.google.zxing.*;
import com.google.zxing.common.*;
import com.google.zxing.multi.qrcode.detector.MultiDetector;
import java.io.*;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;
import org.json.*;

final class Detector {
    private final AssetManager assets;
    private OrtEnvironment env;
    private OrtSession face, det, rec;
    private JSONArray alphabet;
    Detector(AssetManager assets) {
        this.assets = assets;
    }
    static byte[] read(InputStream input, int limit) throws IOException {
        try (InputStream in = input; ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            if (in == null)
                throw new IOException();
            byte[] buf = new byte[32768];
            for (int n; (n = in.read(buf)) != -1;) {
                if (bytes.size() + n > limit)
                    throw new IOException("Слишком большой файл");
                bytes.write(buf, 0, n);
            }
            return bytes.toByteArray();
        }
    }
    static String asset(AssetManager assets, String file) throws IOException {
        return new String(read(assets.open(file), 1 << 20), StandardCharsets.UTF_8);
    }
    private OrtSession model(String name) throws Exception {
        try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
            options.setIntraOpNumThreads(2);
            options.setInterOpNumThreads(1);
            options.setCPUArenaAllocator(false);
            options.setMemoryPatternOptimization(false);
            return env.createSession(read(assets.open(name + ".onnx"), 16 << 20), options);
        }
    }
    void close() {
        for (OrtSession s : new OrtSession[] {face, det, rec})
            if (s != null)
                try {
                    s.close();
                } catch (OrtException ignored) {
                }
        face = det = rec = null;
    }
    static final class Scan {
        final List<Hit> hits = new ArrayList<>();
        final List<String> tags = new ArrayList<>();
        final List<String> notes = new ArrayList<>();
        boolean ready = true;
    }
    Scan scan(Bitmap image, InputStream metadata) {
        Scan scan = new Scan();
        if (metadata != null) {
            try (DataInputStream in = new DataInputStream(new BufferedInputStream(metadata))) {
                metadata(in, scan.tags);
            } catch (IOException | IllegalStateException | SecurityException unavailable) {
                // A gallery provider can grant a single read. Decoded pixels are still usable.
                scan.notes.add("Не удалось прочитать все метаданные. При сохранении они будут удалены.");
            }
            if (!scan.tags.isEmpty())
                scan.hits.add(new Hit("metadata", null, 1));
        }
        try {
            qr(image, scan.hits);
        } catch (RuntimeException e) {
            scan.notes.add("Ошибка поиска QR-кодов.");
            scan.ready = false;
        }
        try {
            if (env == null) {
                env = OrtEnvironment.getEnvironment(OrtLoggingLevel.ORT_LOGGING_LEVEL_ERROR);
                env.setTelemetry(false);
            }
            if (face == null)
                face = model("yunet");
            faces(image, scan.hits);
        } catch (Exception | LinkageError e) {
            scan.ready = false;
            scan.notes.add("Не удалось проверить лица.");
        }
        try {
            if (det == null)
                det = model("det");
            if (rec == null)
                rec = model("rec");
            if (alphabet == null)
                alphabet = new JSONArray(asset(assets, "alphabet.json"));
            text(image, scan);
        } catch (Exception | LinkageError e) {
            scan.ready = false;
            scan.notes.add("Не удалось проверить текст.");
        }
        return scan;
    }

    // Only collect tag families. Never store text, decoded QR payloads or EXIF values.
    private void metadata(DataInputStream in, List<String> tags) throws IOException {
        int magic = in.readUnsignedShort();
        if (magic == 0x8950) {
            in.skipBytes(6);
            for (int i = 0; i < 4096; i++) {
                int length = in.readInt(), type = in.readInt();
                if (length < 0 || type == 0x49454e44)
                    break;
                if (type == 0x74455874 || type == 0x7a545874 || type == 0x69545874 || type == 0x65584966
                        || type == 0x69434350) {
                    String tag = "PNG · "
                            + new String(new byte[] {(byte) (type >> 24), (byte) (type >> 16),
                                                 (byte) (type >> 8), (byte) type},
                                    StandardCharsets.US_ASCII);
                    if (!tags.contains(tag))
                        tags.add(tag);
                }
                if (length > 100_000_000 || in.skipBytes(length + 4) != length + 4)
                    break;
            }
        } else if (magic == 0xffd8) {
            for (int i = 0; i < 128; i++) {
                int type = in.readUnsignedShort();
                if (type == 0xffda || type == 0xffd9)
                    break;
                int length = in.readUnsignedShort() - 2;
                if (type == 0xffe1 || type == 0xffed || type == 0xfffe)
                    tags.add(type == 0xffe1 ? "EXIF / XMP" : type == 0xffed ? "IPTC" : "Комментарий");
                if (length < 0 || in.skipBytes(length) != length)
                    break;
            }
        } else if (magic == 0x5249) {
            in.skipBytes(10);
            if (in.readInt() == 0x56503858) {
                in.skipBytes(4);
                int flags = in.readUnsignedByte();
                if ((flags & 8) != 0)
                    tags.add("EXIF");
                if ((flags & 4) != 0)
                    tags.add("XMP");
            }
        }
    }

    private static Bitmap scaled(Bitmap image, Rect crop, int w, int h) {
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        c.drawColor(Color.WHITE);
        c.drawBitmap(image, crop, new Rect(0, 0, w, h), new Paint(Paint.FILTER_BITMAP_FLAG));
        return out;
    }
    private static int[] pixels(Bitmap b) {
        int w = b.getWidth(), h = b.getHeight();
        int[] rgb = new int[w * h];
        b.getPixels(rgb, 0, w, 0, 0, w, h);
        return rgb;
    }
    private static Rect bounds(Bitmap b, double x, double y, double r, double bottom, int pad) {
        return new Rect(Math.max(0, (int) Math.floor(x) - pad), Math.max(0, (int) Math.floor(y) - pad),
                Math.min(b.getWidth(), (int) Math.ceil(r) + pad),
                Math.min(b.getHeight(), (int) Math.ceil(bottom) + pad));
    }

    private void qr(Bitmap b, List<Hit> hits) {
        double ratio = Math.min(1, 1800.0 / Math.max(b.getWidth(), b.getHeight()));
        int w = Math.max(1, (int) (b.getWidth() * ratio)), h = Math.max(1, (int) (b.getHeight() * ratio));
        Bitmap small = scaled(b, null, w, h);
        RGBLuminanceSource source = new RGBLuminanceSource(w, h, pixels(small));
        small.recycle();
        for (int pass = 0; pass < 2; pass++) try {
                BitMatrix matrix = new HybridBinarizer(pass == 0 ? source : source.invert()).getBlackMatrix();
                for (DetectorResult result : new MultiDetector(matrix).detectMulti(
                             Collections.singletonMap(DecodeHintType.TRY_HARDER, true))) {
                    ResultPoint[] p = result.getPoints();
                    float minX = Float.MAX_VALUE, minY = minX, maxX = 0, maxY = 0;
                    for (int i = 0; i < 4; i++) {
                        float x = i < 3 ? p[i].getX() : p[0].getX() + p[2].getX() - p[1].getX();
                        float y = i < 3 ? p[i].getY() : p[0].getY() + p[2].getY() - p[1].getY();
                        minX = Math.min(minX, x);
                        maxX = Math.max(maxX, x);
                        minY = Math.min(minY, y);
                        maxY = Math.max(maxY, y);
                    }
                    int pad = 8
                            + (int) Math.ceil(4 * Math.max(maxX - minX, maxY - minY) / ratio
                                    / (result.getBits().getWidth() - 7));
                    Rect box = bounds(b, minX / ratio, minY / ratio, maxX / ratio, maxY / ratio, pad);
                    hits.add(new Hit("qr", box, .99));
                }
            } catch (NotFoundException ignored) {
            }
    }

    private OrtSession.Result predict(OrtSession model, Bitmap b, Rect crop, int w, int h)
            throws OrtException {
        Bitmap input = scaled(b, crop, w, h);
        int[] rgb = pixels(input);
        input.recycle();
        int stride = model == face ? 640 : w, height = model == face ? 640 : h;
        float[] data = new float[3 * stride * height];
        float[] mean = {.485f, .456f, .406f}, std = {.229f, .224f, .225f};
        for (int channel = 0; channel < 3; channel++) {
            int base = channel * stride * height;
            for (int y = 0; y < h; y++)
                for (int x = 0; x < w; x++) {
                    int v = (rgb[y * w + x] >>> (8 * channel)) & 255;
                    data[base + y * stride + x] = model == face ? v
                            : model == det                      ? (v / 255f - mean[channel]) / std[channel]
                                                                : v / 127.5f - 1;
                }
        }
        try (OnnxTensor t = OnnxTensor.createTensor(
                     env, FloatBuffer.wrap(data), new long[] {1, 3, height, stride})) {
            return model.run(Collections.singletonMap(model.getInputNames().iterator().next(), t));
        }
    }
    private FloatBuffer values(OrtSession.Result result, String name) {
        return ((OnnxTensor) result.get(name).get()).getFloatBuffer();
    }
    private void faces(Bitmap b, List<Hit> out) throws OrtException {
        double scale = 640.0 / Math.max(b.getWidth(), b.getHeight());
        int w = Math.max(1, (int) Math.round(b.getWidth() * scale)),
            h = Math.max(1, (int) Math.round(b.getHeight() * scale));
        List<Hit> candidates = new ArrayList<>();
        try (OrtSession.Result result = predict(face, b, null, w, h)) {
            for (int stride : new int[] {8, 16, 32}) {
                FloatBuffer cls = values(result, "cls_" + stride), obj = values(result, "obj_" + stride),
                            bb = values(result, "bbox_" + stride);
                for (int i = 0; i < cls.limit(); i++) {
                    double confidence = Math.sqrt(Math.max(0, Math.min(1, cls.get(i) * obj.get(i))));
                    if (confidence < .55)
                        continue;
                    double x = (i % (640 / stride) + bb.get(4 * i)) * stride / scale,
                           y = (i / (640 / stride) + bb.get(4 * i + 1)) * stride / scale;
                    double rx = Math.exp(bb.get(4 * i + 2)) * stride / scale / 2,
                           ry = Math.exp(bb.get(4 * i + 3)) * stride / scale / 2;
                    Rect box = bounds(b, x - rx, y - ry, x + rx, y + ry, 8);
                    if (!box.isEmpty())
                        candidates.add(new Hit("face", box, confidence));
                }
            }
        }
        candidates.sort((a, c) -> Double.compare(c.confidence, a.confidence));
    outer:
        for (Hit f : candidates) {
            for (Hit prev : out)
                if (prev.kind.equals("face") && Hit.iou(f.box, prev.box) > .3)
                    continue outer;
            out.add(f);
        }
    }

    private static final String[][] RULES = {
            {"secret",
                    "[\\w.%+-]+@[\\w.-]+\\.[a-z]{2,}|пароль|логин|учётная запись|учетная запись|дата рождения|домофон|password|username|date of birth|секретно|ключ доступа|confidential|api[ "
                    + "_-]?key|token|снилс|\\bинн\\b|(?:\\d[ -]?){16}"},
            {"phone", "(?:\\+?\\d[() .-]*){10,15}|телефон|phone\\s*:"},
            {"document",
                    "паспорт|удостоверение личности|водительское удостоверение|passport|identity "
                    + "card|driver.s licen[cs]e"},
            {"address",
                    "\\b(?:ул\\.|улица |проспект |street "
                    + "|address\\s*:|адрес\\s*:|кв\\.|квартира |дом\\s*\\d)|\\d{1,5}\\s+\\w+\\s+(?:St|Rd|Ave|Street)\\b"},
            {"plate",
                    "\\b[АВЕКМНОРСТУХABEKMHOPCTYX]\\s?\\d{3}\\s?[АВЕКМНОРСТУХABEKMHOPCTYX]{2}\\s?\\d{2,3}\\b|"
                    + "\\b[a-z]{2}\\d{2}\\s?[a-z]{3}\\b"},
            {"school", "школа|лицей|гимназия|school|academy"},
            {"city", "\\b(?:город\\s*|г\\.\\s*|city\\s*:)"},
            {"name", "\\b(?:имя|фио|name|student|фамилия)\\s*[:：.]"}};
    static String kind(String line) {
        for (String[] r : RULES)
            if (Pattern.compile(r[1], Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(line).find())
                return r[0];
        if (line.matches("[А-ЯЁA-Z][а-яёa-z-]+(?:\\s+[А-ЯЁA-Z][а-яёa-z-]+){1,2}")
                || line.matches(
                        "(?iu).*(?:ович|евна|овна|евич|ов|ова|ев|ева|ский|ская|енко|ина)\\s+[А-ЯЁ][а-яё]+")
                || line.matches("[А-ЯЁ]{2,} [А-ЯЁ]{2,}(?: [А-ЯЁ]{2,})?"))
            return "name";
        return null;
    }
    private void text(Bitmap b, Scan scan) throws Exception {
        double ratio = 1152.0 / Math.max(b.getWidth(), b.getHeight());
        int w = 32 * Math.max(1, (int) Math.round(b.getWidth() * ratio / 32)),
            h = 32 * Math.max(1, (int) Math.round(b.getHeight() * ratio / 32));
        List<Rect> lines = new ArrayList<>();
        // Connected components of the DB probability map, expanded to include the full glyphs.
        try (OrtSession.Result result = predict(det, b, null, w, h)) {
            FloatBuffer map = ((OnnxTensor) result.get(0)).getFloatBuffer();
            int[] queue = new int[w * h];
            for (int i = 0; i < w * h; i++) {
                if (map.get(i) < .3f)
                    continue;
                int left = w, top = h, right = 0, bottom = 0, n = 1;
                float score = map.get(i);
                map.put(i, 0);
                queue[0] = i;
                for (int j = 0; j < n; j++) {
                    int at = queue[j], x = at % w, y = at / w;
                    left = Math.min(left, x);
                    right = Math.max(right, x);
                    top = Math.min(top, y);
                    bottom = Math.max(bottom, y);
                    for (int yy = Math.max(0, y - 1); yy <= Math.min(h - 1, y + 1); yy++)
                        for (int xx = Math.max(0, x - 1); xx <= Math.min(w - 1, x + 1); xx++) {
                            int index = yy * w + xx;
                            if (map.get(index) >= .3f) {
                                score += map.get(index);
                                map.put(index, 0);
                                queue[n++] = index;
                            }
                        }
                }
                if (n < 15 || right - left < 4 || bottom - top < 2 || score / n < .55f)
                    continue;
                double pad = .75 * n / (right - left + bottom - top);
                Rect line = bounds(b, (left - pad) * b.getWidth() / w, (top - pad) * b.getHeight() / h,
                        (right + 1 + pad) * b.getWidth() / w, (bottom + 1 + pad) * b.getHeight() / h, 1);
                if (!line.isEmpty())
                    lines.add(line);
            }
        }
        // A label and its value often appear as two adjacent DB components.
        // Cover the value too, even when OCR only recognizes the label.
        lines.sort(Comparator.comparingInt(r -> r.left));
        for (int i = 0; i < lines.size(); i++) {
            Rect a = lines.get(i);
            for (int j = i + 1; j < lines.size(); j++) {
                Rect b2 = lines.get(j);
                if (b2.left - a.right > a.height() * .80)
                    break;
                if (Math.abs(b2.centerY() - a.centerY()) < .35 * Math.min(a.height(), b2.height())) {
                    a.union(b2);
                    lines.remove(j--);
                }
            }
        }
        lines.sort(Comparator.comparingInt(Rect::centerY));
        if (lines.size() > 160) {
            scan.notes.add("Много текста. Проверены первые 160 строк.");
            scan.ready = false;
        }
        List<Rect> priorBoxes = new ArrayList<>();
        List<String> priorWords = new ArrayList<>();
        for (int i = 0; i < Math.min(lines.size(), 160); i++) {
            Rect line = lines.get(i);
            int width = Math.max(24, Math.min(1536, (int) Math.ceil(line.width() * 48.0 / line.height())));
            StringBuilder word = new StringBuilder();
            int last = 0, count = 0;
            double confidence = 0;
            try (OrtSession.Result pred = predict(rec, b, line, width, 48)) {
                OnnxTensor output = (OnnxTensor) pred.get(0);
                int classes = (int) output.getInfo().getShape()[2];
                if (classes != alphabet.length())
                    throw new IOException();
                FloatBuffer scores = output.getFloatBuffer();
                for (int t = 0; t < scores.limit(); t += classes) {
                    int best = 0;
                    for (int k = 1; k < classes; k++)
                        if (scores.get(t + k) > scores.get(t + best))
                            best = k;
                    if (best != 0 && best != last) {
                        word.append(alphabet.getString(best));
                        confidence += scores.get(t + best);
                        count++;
                    }
                    last = best;
                }
            }
            if (count == 0)
                continue;
            String value = word.toString().trim();
            String kind = kind(value);
            Rect box = new Rect(line);
            if (value.matches("[А-ЯЁA-Z][а-яёa-z-]+")) {
                for (int j = priorBoxes.size() - 1; j >= 0; j--) {
                    Rect prior = priorBoxes.get(j);
                    int gap = line.top - prior.bottom;
                    int overlap = Math.min(prior.right, line.right) - Math.max(prior.left, line.left);
                    if (gap >= -line.height() / 2 && gap < line.height()
                            && overlap >= Math.min(prior.width(), line.width()) * .5
                            && "name".equals(kind(priorWords.get(j) + " " + value))) {
                        kind = "name";
                        box.union(prior);
                        break;
                    }
                }
                priorBoxes.add(new Rect(line));
                priorWords.add(value);
            }
            if (kind == null)
                continue;
            if (kind.equals("document")) {
                Rect document = documentBounds(b, box);
                if (document == null)
                    scan.notes.add("Проверьте границы документа и закройте остальные поля.");
                else
                    box = document;
            }
            Rect padded = bounds(b, box.left, box.top, box.right, box.bottom, 4);
            scan.hits.add(new Hit(kind, padded, Math.min(1, confidence / count) * .94));
        }
    }
    // Locate rectangular card borders around a recognized document title.
    // Keep only connected contours whose four sides have substantial edge support.
    private Rect documentBounds(Bitmap b, Rect title) {
        double scale = Math.min(1, 1000.0 / Math.max(b.getWidth(), b.getHeight()));
        int w = Math.max(1, (int) Math.round(b.getWidth() * scale)),
            h = Math.max(1, (int) Math.round(b.getHeight() * scale));
        Bitmap reduced = scaled(b, null, w, h);
        int[] grey = pixels(reduced);
        reduced.recycle();
        for (int i = 0; i < grey.length; i++) {
            int px = grey[i];
            grey[i] = (Color.red(px) * 3 + Color.green(px) * 6 + Color.blue(px)) / 10;
        }
        boolean[] edge = new boolean[w * h];
        for (int y = 1; y < h - 1; y++)
            for (int x = 1; x < w - 1; x++) {
                int i = y * w + x;
                edge[i] = Math.abs(grey[i - 1] - grey[i + 1]) + Math.abs(grey[i - w] - grey[i + w]) > 48;
            }
        Rect smallest = null;
        int[] queue = new int[w * h];
        for (int i = 0; i < edge.length; i++)
            if (edge[i]) {
                edge[i] = false;
                queue[0] = i;
                int count = 1;
                int l = w, t = h, r = 0, d = 0;
                for (int j = 0; j < count; j++) {
                    int at = queue[j], x = at % w, y = at / w;
                    l = Math.min(l, x);
                    r = Math.max(r, x);
                    t = Math.min(t, y);
                    d = Math.max(d, y);
                    for (int yy = y - 1; yy <= y + 1; yy++)
                        for (int xx = x - 1; xx <= x + 1; xx++) {
                            int k = yy * w + xx;
                            if (edge[k]) {
                                edge[k] = false;
                                queue[count++] = k;
                            }
                        }
                }
                int width = r - l, height = d - t;
                if (height < 2.5 * scale * title.height() || width < 1.2 * height || width > 2.2 * height
                        || width * height < .025 * w * h || width * height > .85 * w * h)
                    continue;
                Rect candidate = bounds(b, l / scale, t / scale, r / scale, d / scale, 8);
                if (!candidate.contains(title))
                    continue;
                int left = 0, top = 0, right = 0, bottom = 0;
                for (int j = 0; j < count; j++) {
                    int x = queue[j] % w, y = queue[j] / w;
                    if (x - l < 4)
                        left++;
                    if (r - x < 4)
                        right++;
                    if (y - t < 4)
                        top++;
                    if (d - y < 4)
                        bottom++;
                }
                if (Math.min(left, right) < height * .65 || Math.min(top, bottom) < width * .65)
                    continue;
                if (smallest == null
                        || candidate.width() * candidate.height() < smallest.width() * smallest.height())
                    smallest = candidate;
            }
        return smallest;
    }
}
