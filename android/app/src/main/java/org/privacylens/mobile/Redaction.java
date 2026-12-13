package org.privacylens.mobile;

import android.graphics.*;
import java.io.*;
import java.security.*;
import java.util.*;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.json.*;

final class Redaction {
    private static final class Layer {
        final Rect box;
        final Paint paint = new Paint();
        Bitmap patch;
        Layer(Bitmap b, Hit f, String effect, double weight) {
            box = f.box;
            if (f.kind.equals("automatic"))
                effect = "solid";
            int side = Math.min(box.width(), box.height());
            if (effect.equals("adaptive")) {
                if (side < 8)
                    effect = "solid";
                else if (f.kind.equals("face"))
                    effect = "blur";
                else if (f.kind.equals("school") || f.kind.equals("city"))
                    effect = box.width() > 3 * box.height() ? "pixelate" : "blur";
                else
                    effect = "solid";
            }
            if (effect.equals("solid")) {
                paint.setColor(border(b, box));
                return;
            }
            boolean smooth = effect.equals("blur");
            double block = smooth
                    ? Math.min(side * .48, (.24 * side + 3.5) * (1 + .22 * weight + .18 * f.confidence))
                    : Math.min(.45 * side, (.15 * side + 1) * (1 + .45 * weight + .2 * f.confidence));
            int step = Math.max(3, (int) Math.round(block));
            int w = Math.max(1, box.width() / step), h = Math.max(1, box.height() / step);
            patch = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(patch);
            c.drawColor(Color.WHITE);
            c.drawBitmap(b, box, new Rect(0, 0, w, h), new Paint(Paint.FILTER_BITMAP_FLAG));
            if (smooth) {
                // Gaussian approximation on the reduced grid, then bilinear reconstruction.
                int[] rgb = new int[w * h];
                patch.getPixels(rgb, 0, w, 0, 0, w, h);
                int[] next = new int[rgb.length];
                for (int pass = 0; pass < 4; pass++) {
                    for (int i = 0; i < rgb.length; i++) {
                        int before = pass % 2 == 0 ? (i % w > 0 ? i - 1 : i) : (i >= w ? i - w : i);
                        int after = pass % 2 == 0 ? (i % w < w - 1 ? i + 1 : i)
                                                  : (i + w < rgb.length ? i + w : i);
                        int a = rgb[before], m = rgb[i], z = rgb[after];
                        next[i] = Color.rgb((Color.red(a) + 2 * Color.red(m) + Color.red(z)) / 4,
                                (Color.green(a) + 2 * Color.green(m) + Color.green(z)) / 4,
                                (Color.blue(a) + 2 * Color.blue(m) + Color.blue(z)) / 4);
                    }
                    int[] tmp = next;
                    next = rgb;
                    rgb = tmp;
                }
                patch.setPixels(rgb, 0, w, 0, 0, w, h);
            }
            paint.setFilterBitmap(smooth);
        }
        private int border(Bitmap image, Rect r) {
            int[][] samples = new int[3][256];
            int n = 0;
            for (int i = 0; i < 4; i++)
                for (int j = 0; j < 64; j++) {
                    int x = i < 2 ? r.left + j * r.width() / 64 : i == 2 ? r.left - 2 : r.right + 1;
                    int y = i >= 2 ? r.top + j * r.height() / 64 : i == 0 ? r.top - 2 : r.bottom + 1;
                    if (x < 0 || y < 0 || x >= image.getWidth() || y >= image.getHeight())
                        continue;
                    int px = image.getPixel(x, y);
                    if (Color.alpha(px) < 128)
                        continue;
                    samples[0][n] = Color.red(px);
                    samples[1][n] = Color.green(px);
                    samples[2][n++] = Color.blue(px);
                }
            if (n == 0)
                return 0xff121823;
            for (int[] values : samples) Arrays.sort(values, 0, n);
            return Color.rgb(samples[0][n / 2], samples[1][n / 2], samples[2][n / 2]);
        }
    }
    private final List<Layer> layers = new ArrayList<>();
    final Bitmap image;
    Redaction(Bitmap image, List<Hit> hits, Risk risk, String effect) {
        this.image = image;
        for (Hit f : hits)
            if (f.selected && f.box != null)
                layers.add(new Layer(image, f, effect, risk.weights.optDouble(f.kind, 0) / 18));
        layers.sort(Comparator.comparing(l -> l.patch == null));
    }
    void draw(Canvas c) {
        for (int i = 0; i < layers.size(); i++) {
            Layer layer = layers.get(i);
            if (layer.patch == null)
                c.drawRect(layer.box, layer.paint);
            else
                c.drawBitmap(layer.patch, null, layer.box, layer.paint);
        }
    }
    byte[] png() throws IOException {
        int w = image.getWidth(), h = image.getHeight();
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try {
            Canvas c = new Canvas(out);
            c.drawColor(Color.WHITE);
            c.drawBitmap(image, null, new Rect(0, 0, w, h), null);
            draw(c);
            if (!out.compress(Bitmap.CompressFormat.PNG, 100, bytes))
                throw new IOException();
        } finally {
            out.recycle();
        }
        return clean(bytes.toByteArray());
    }
    // Only structural chunks of a new true-color PNG may reach the output.
    private static byte[] clean(byte[] png) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(png));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (in.readLong() != 0x89504e470d0a1a0aL)
            throw new IOException();
        out.write(png, 0, 8);
        boolean pixels = false;
        while (in.available() >= 12) {
            int offset = png.length - in.available();
            int len = in.readInt(), type = in.readInt();
            if (len < 0 || len > in.available() - 4 || in.skipBytes(len) != len)
                throw new IOException();
            CRC32 crc = new CRC32();
            crc.update(png, offset + 4, len + 4);
            if (in.readInt() != (int) crc.getValue())
                throw new IOException();
            if ((offset == 8) != (type == 0x49484452))
                throw new IOException();
            if (type == 0x49444154)
                pixels = true;
            if (type == 0x49484452 || type == 0x49444154 || type == 0x49454e44)
                out.write(png, offset, len + 12);
            if (type == 0x49454e44 && pixels && len == 0 && in.available() == 0)
                return out.toByteArray();
        }
        throw new IOException("Повреждён PNG");
    }
    static String hex(byte[] hash) {
        StringBuilder text = new StringBuilder();
        for (byte b : hash) text.append(String.format(Locale.ROOT, "%02x", b & 255));
        return text.toString();
    }
    static void zip(OutputStream out, byte[] png, JSONObject report) throws Exception {
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("image.png"));
            zip.write(png);
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("report.json"));
            zip.write(report.toString(2).getBytes("UTF-8"));
            zip.closeEntry();
        }
    }
}
