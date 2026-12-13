package org.privacylens.mobile;

import android.content.Context;
import android.database.Cursor;
import android.graphics.*;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import java.io.*;
import java.security.*;
import java.util.*;
import java.util.function.*;
import org.json.*;

/** Runs the four desktop strategies on fresh local detections. No source pixels in the report. */
final class Bench {
    final Risk.Settings config;
    final String split;
    final JSONObject report = new JSONObject(), summary = new JSONObject();
    private final JSONArray rows = new JSONArray();
    private final Map<String, Uri> files = new HashMap<>();
    private final Context context;
    private final boolean builtIn;
    private final Risk risk;
    private final Detector detector;
    private static final String[] METRICS = {"leakage", "oracle_risk", "protected", "masked", "utility",
            "milliseconds", "peak_rss_mib", "optimizer_feasible"};
    private static final String[] COLUMNS = {"image", "method", "leakage", "oracle_risk", "protected",
            "masked", "utility", "milliseconds", "peak_rss_mib", "optimizer_status", "optimizer_feasible"};

    Bench(Context context, Risk risk, Detector detector, Uri folder, Risk.Settings config, String split)
            throws Exception {
        this.context = context;
        this.risk = risk;
        this.detector = detector;
        this.split = split;
        this.config = config;
        builtIn = folder == null;
        if (!builtIn)
            index(folder, DocumentsContract.getTreeDocumentId(folder), "", 0);
    }
    private void index(Uri folder, String parent, String prefix, int depth) throws IOException {
        Uri listing = DocumentsContract.buildChildDocumentsUriUsingTree(folder, parent);
        try (Cursor c = context.getContentResolver().query(listing,
                     new String[] {Document.COLUMN_DISPLAY_NAME, Document.COLUMN_DOCUMENT_ID,
                             Document.COLUMN_MIME_TYPE},
                     null, null, null)) {
            if (c == null)
                throw new IOException();
            while (c.moveToNext()) {
                String name = c.getString(0), id = c.getString(1);
                if (name == null || name.contains("/") || name.equals(".."))
                    continue;
                if (files.size() > 5000)
                    throw new IOException();
                if (Document.MIME_TYPE_DIR.equals(c.getString(2))) {
                    if (depth < 2)
                        index(folder, id, prefix + name + "/", depth + 1);
                } else
                    files.put(prefix + name, DocumentsContract.buildDocumentUriUsingTree(folder, id));
            }
        }
    }
    private byte[] file(String name, int max) throws IOException {
        if (name.startsWith("/") || name.contains("..") || (!builtIn && !files.containsKey(name)))
            throw new IOException();
        return Detector.read(builtIn ? context.getAssets().open("bench/" + name)
                                     : context.getContentResolver().openInputStream(files.get(name)),
                max);
    }
    private static Rect rect(JSONArray v, int w, int h) throws Exception {
        Rect r = new Rect(v.getInt(0), v.getInt(1), v.getInt(2), v.getInt(3));
        if (r.isEmpty() || !new Rect(0, 0, w, h).contains(r))
            throw new IOException();
        return r;
    }
    private static boolean assign(int i, List<Hit> found, List<Hit> truth, int[] taken, boolean[] visited) {
        Hit a = found.get(i);
        for (int j = 0; j < truth.size(); j++) {
            Hit b = truth.get(j);
            if (!visited[j] && a.kind.equals(b.kind) && Hit.iou(a.box, b.box) >= .35) {
                visited[j] = true;
                if (taken[j] < 0 || assign(taken[j], found, truth, taken, visited)) {
                    taken[j] = i;
                    return true;
                }
            }
        }
        return false;
    }
    private static double utility(Region region, JSONArray refs, int w, int h) throws Exception {
        double value = Risk.area(region);
        if (refs == null)
            return value;
        TreeMap<Double, Region> weights = new TreeMap<>(Collections.reverseOrder());
        for (int i = 0; i < refs.length(); i++) {
            JSONObject item = refs.getJSONObject(i);
            double weight = item.getDouble("value");
            if (weight > 1)
                weights.computeIfAbsent(weight, k -> new Region())
                        .union(rect(item.getJSONArray("box"), w, h));
        }
        Region uncovered = new Region(region);
        for (Map.Entry<Double, Region> pair : weights.entrySet()) {
            Region overlap = new Region(uncovered);
            overlap.op(pair.getValue(), Region.Op.INTERSECT);
            value += Risk.area(overlap) * (pair.getKey() - 1);
            uncovered.op(overlap, Region.Op.DIFFERENCE);
        }
        return value;
    }
    private double rss() {
        try (BufferedReader reader = new BufferedReader(new FileReader("/proc/self/status"))) {
            for (String line; (line = reader.readLine()) != null;)
                if (line.startsWith("VmRSS:"))
                    return Double.parseDouble(line.split("\\s+")[1]) / 1024;
        } catch (Exception ignored) {
        }
        return 0;
    }
    void run(int limit, BooleanSupplier cancelled, BiConsumer<Integer, Integer> progress) throws Exception {
        byte[] raw = file("manifest.json", 4 << 20);
        JSONObject data = new JSONObject(new String(raw, "UTF-8"));
        JSONArray records = data.getJSONArray("records");
        List<JSONObject> selected = new ArrayList<>();
        for (int i = 0; i < records.length() && selected.size() < limit; i++) {
            JSONObject record = records.getJSONObject(i);
            if (split.equals("all") || split.equals(record.optString("split")))
                selected.add(record);
        }
        if (selected.isEmpty())
            throw new IOException();
        MessageDigest sha = MessageDigest.getInstance("SHA-256"),
                      corpus = MessageDigest.getInstance("SHA-256");
        corpus.update(raw);
        int tp = 0, predicted = 0, annotated = 0, done = 0;
        for (JSONObject record : selected) {
            if (cancelled.getAsBoolean())
                throw new InterruptedException();
            String name = record.getString("image");
            byte[] bytes = file(name, 32 << 20);
            corpus.update(sha.digest(bytes));
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
            if ((long) opts.outWidth * opts.outHeight > 8000000)
                throw new IOException();
            Bitmap b = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
            if (b == null)
                throw new IOException();
            int w = b.getWidth(), h = b.getHeight();
            long start = System.nanoTime();
            Detector.Scan scan = detector.scan(b, new ByteArrayInputStream(bytes));
            b.recycle();
            if (!scan.ready)
                throw new IOException();
            double elapsed = (System.nanoTime() - start) / 1e6;
            List<Hit> truth = new ArrayList<>();
            JSONArray tags = record.getJSONArray("truth");
            for (int j = 0; j < tags.length(); j++) {
                JSONObject tag = tags.getJSONObject(j);
                String kind = tag.getString("kind");
                if (!risk.weights.has(kind))
                    throw new IOException();
                truth.add(new Hit(
                        kind, kind.equals("metadata") ? null : rect(tag.getJSONArray("box"), w, h), 1));
            }
            int[] owners = new int[truth.size()];
            Arrays.fill(owners, -1);
            for (int i = 0; i < scan.hits.size(); i++)
                if (assign(i, scan.hits, truth, owners, new boolean[truth.size()]))
                    tp++;
            predicted += scan.hits.size();
            annotated += truth.size();
            JSONArray refs = record.optJSONArray("utility");
            double total = utility(new Region(0, 0, w, h), refs, w, h);
            double detectMem = rss();
            for (int m = 1; m <= 4; m++) {
                Risk.Settings s = config.copy();
                s.method = m == 1 ? "all" : "exact";
                int order = m == 1 ? 3 : m - 1;
                long begin = System.nanoTime();
                String status = risk.optimize(scan.hits, s, order);
                Region masks = Risk.masks(scan.hits);
                Risk.Score cut = risk.evaluate(scan.hits, s, masks, order, false, false);
                double ms = elapsed + (System.nanoTime() - begin) / 1e6;
                Risk.Score oracle = risk.evaluate(truth, s, masks, 3, false, false);
                rows.put(new JSONObject()
                                .put("image", name)
                                .put("method", "M" + m)
                                .put("leakage", truth.size() - oracle.hidden)
                                .put("oracle_risk", oracle.risk)
                                .put("protected", oracle.feasible ? 1 : 0)
                                .put("masked", cut.area / (double) (w * h))
                                .put("utility", 1 - utility(masks, refs, w, h) / total)
                                .put("milliseconds", ms)
                                .put("peak_rss_mib", Math.max(detectMem, rss()))
                                .put("optimizer_status", status)
                                .put("optimizer_feasible", cut.feasible ? 1 : 0));
            }
            progress.accept(++done, selected.size());
        }
        double precision = tp / (double) Math.max(1, predicted),
               recall = tp / (double) Math.max(1, annotated);
        for (int m = 1; m <= 4; m++) {
            JSONObject metrics = new JSONObject();
            for (String key : METRICS) {
                boolean peak = key.equals("peak_rss_mib");
                double sum = 0;
                for (int i = m - 1; i < rows.length(); i += 4) {
                    double x = rows.getJSONObject(i).getDouble(key);
                    sum = peak ? Math.max(sum, x) : sum + x;
                }
                metrics.put(key, peak ? sum : sum / done);
            }
            summary.put("M" + m, metrics);
        }
        report.put("count", done)
                .put("scenario", config.scenario)
                .put("threshold", config.limit)
                .put("split", split)
                .put("seed", data.opt("seed"))
                .put("manifest_sha256", Redaction.hex(sha.digest(raw)))
                .put("corpus_sha256", Redaction.hex(corpus.digest()))
                .put("precision", precision)
                .put("recall", recall)
                .put("f1", 2 * precision * recall / Math.max(1e-12, precision + recall))
                .put("detection_counts",
                        new JSONObject()
                                .put("matched", tp)
                                .put("detected", predicted)
                                .put("annotated", annotated))
                .put("summary", summary)
                .put("rows", rows);
    }
    void write(OutputStream out, boolean csv) throws Exception {
        if (!csv) {
            out.write(report.toString(2).getBytes("UTF-8"));
            return;
        }
        Writer writer = new OutputStreamWriter(out, "UTF-8");
        writer.write("\ufeff" + String.join(",", COLUMNS) + "\r\n");
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            StringJoiner fields = new StringJoiner(",");
            for (String key : COLUMNS) {
                String v = row.getString(key);
                if (key.equals("image") && v.trim().matches("^[=+@-].*"))
                    v = "'" + v;
                fields.add("\"" + v.replace("\"", "\"\"") + "\"");
            }
            writer.write(fields + "\r\n");
        }
        writer.flush();
    }
}
