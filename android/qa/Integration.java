package org.privacylens.mobile;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.net.Uri;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.concurrent.TimeUnit;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, qualifiers = "w390dp-h844dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class Integration {
    @Test
    public void automaticallyMasksFindingsFromRescan() throws Exception {
        start();
        Context context = RuntimeEnvironment.getApplication();
        Bitmap image;
        try (InputStream input = context.getAssets().open("bench/sample-002.png")) {
            image = BitmapFactory.decodeStream(input);
        }
        Detector detector = new Detector(context.getAssets());
        try {
            Document document = new Document(new Risk(context.getAssets()), new Risk.Settings(),
                    image, new Detector.Scan());
            document.prepare(detector);
            assertFalse(document.automatic.isEmpty());
            assertTrue(document.checked.ready);
            assertTrue(document.canSave());
            assertNotNull(document.verified);
            Risk.Settings tuned = document.settings.copy();
            tuned.method = "exact";
            document.apply(tuned);
            assertTrue(document.hits.stream().filter(f -> f.kind.equals("automatic")).allMatch(f -> f.selected));
            assertNull(document.verified);
            assertFalse(document.canSave());
        } finally {
            detector.close();
            image.recycle();
        }
    }
    @Test
    public void sensitiveLabels() {
        assertEquals("secret", Detector.kind("Дата рождения: 01.02.2000"));
        assertEquals("secret", Detector.kind("Логин: example"));
        assertEquals("secret", Detector.kind("Домофон: 1234"));
        assertEquals("name", Detector.kind("Иванова Анна"));
    }
    MainActivity app;
    private org.robolectric.android.controller.ActivityController<MainActivity> controller;

    @After
    public void releaseActivity() {
        if (controller != null) controller.pause().stop().destroy();
    }
    void two(MaskCanvas m, int action, int a, int b) {
        MotionEvent.PointerCoords[] cs = {new MotionEvent.PointerCoords(), new MotionEvent.PointerCoords()};
        MotionEvent.PointerProperties[] ps = {
                new MotionEvent.PointerProperties(), new MotionEvent.PointerProperties()};
        for (int i = 0; i < 2; i++) {
            ps[i].id = i;
            ps[i].toolType = 1;
            cs[i].x = i == 0 ? a : b;
            cs[i].y = m.getHeight() / 2;
        }
        MotionEvent ev = MotionEvent.obtain(0, 10, action, 2, ps, cs, 0, 0, 1, 1, 0, 0, 0, 0);
        m.dispatchTouchEvent(ev);
        ev.recycle();
    }
    void pinch(MaskCanvas m) {
        move(m, 0, 120, 280);
        move(m, 3, 135, 305);
        assertTrue(m.masks.isEmpty());
        move(m, 0, 120, 280);
        move(m, 2, 130, 300);
        two(m, 261, 130, 210);
        two(m, 2, 90, 250);
        two(m, 262, 90, 250);
        move(m, 1, 90, 300);
        assertTrue(m.zoomed());
        assertEquals(0, m.masks.size());
        tap("Показать целиком");
        assertFalse(m.zoomed());
    }
    View root;
    <T extends View> T find(View v, Class<T> cls, String label) {
        if (cls.isInstance(v)
                && (label == null || label.equals(v.getContentDescription())
                        || (v instanceof TextView && label.equals(((TextView) v).getText().toString()))))
            return cls.cast(v);
        if (v instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) v;
            for (int i = 0; i < group.getChildCount(); i++) {
                T child = find(group.getChildAt(i), cls, label);
                if (child != null)
                    return child;
            }
        }
        return null;
    }
    void tap(String s) {
        Button b = find(root, Button.class, s);
        assertNotNull(s, b);
        assertTrue(s, b.isEnabled());
        b.performClick();
    }
    void tick(int ms) {
        shadowOf(android.os.Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS);
    }
    void snap(String name, int w, int h) throws Exception {
        tick(400);
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, w, h);
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        root.draw(new Canvas(bmp));
        try (FileOutputStream s = new FileOutputStream(name + ".png")) {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, s);
        }
    }
    void start() {
        controller = Robolectric.buildActivity(MainActivity.class).setup();
        app = controller.get();
        root = ((ViewGroup) app.findViewById(android.R.id.content)).getChildAt(0);
    }
    void move(View v, int action, int x, int y) {
        MotionEvent e = MotionEvent.obtain(100, 110, action, x, y, 0);
        assertTrue(v.dispatchTouchEvent(e));
        e.recycle();
    }
    void await() throws Exception {
        java.lang.reflect.Field field = MainActivity.class.getDeclaredField("busy");
        field.setAccessible(true);
        for (int i = 0; i < 1200 && field.getBoolean(app); i++) {
            Thread.sleep(50);
            tick(60);
        }
        assertFalse(field.getBoolean(app));
        tick(400);
    }
    Dialog dialog() {
        return org.robolectric.shadows.ShadowDialog.getLatestDialog();
    }
    void panel(String shot) throws Exception {
        tick(400);
        Dialog dialog = dialog();
        assertTrue(dialog.isShowing());
        View prev = root;
        root = dialog.getWindow().getDecorView();
        snap(shot, 378, Math.min(790, root.getHeight() > 0 ? root.getHeight() : 790));
        root = prev;
        dialog.dismiss();
        tick(100);
    }
    @Test
    public void demo() throws Exception {
        start();
        snap("start-auto", 390, 790);
        tap("Попробовать пример");
        assertNull(find(root, MaskCanvas.class, null));
        assertNotNull(find(root, ProgressBar.class, null));
        await();
        snap("auto", 390, 790);
        MaskCanvas m = find(root, MaskCanvas.class, null);
        assertNotNull(m);
        Document doc = m.doc;

        assertTrue(doc.canSave());
        assertNotNull(doc.verified);
        assertTrue(doc.remaining.risk <= doc.settings.limit);
        assertEquals(5, doc.hits.size());
        assertEquals(5, doc.current.hidden);
        pinch(m);
        tap("Показать оригинал");
        snap("before-auto", 390, 790);
        tap("К маскам");
        tap("Настройки");
        panel("options");
        tap("Настройки");
        tick(300);
        find(dialog().getWindow().getDecorView(), Button.class, "Риск и гиперграф").performClick();
        panel("graph");
        tap("Сравнить до и после");
        assertTrue(m.compare);
        snap("split", 390, 790);
        tap("К маскам");
        tap("Находки · 5");
        panel("found");
        tap("Проверить");
        await();
        panel("verified");
        assertEquals(0, doc.checked.hits.size());
        assertTrue(doc.canSave());
        assertNotNull(doc.verified);

        // Simulate a partial import followed by a successful rescan of the masked PNG.
        doc.scan.ready = false;
        doc.changed();
        assertFalse(doc.canSave());
        tap("Сохранить");
        await();
        assertTrue(doc.canSave());
        assertTrue(doc.checked.ready);
        assertNotNull(find(dialog().getWindow().getDecorView(), Button.class, "Сохранить PNG"));
        assertNotNull(find(dialog().getWindow().getDecorView(), Button.class, "ZIP с JSON-отчётом"));
        panel("recovered");

        doc.checked.ready = false;
        doc.checked.notes.add("Не удалось проверить текст.");
        assertFalse(doc.canSave());
        tap("Сохранить");
        View sheet = dialog().getWindow().getDecorView();
        assertNull(find(sheet, Button.class, "Сохранить PNG"));
        assertNull(find(sheet, Button.class, "ZIP с JSON-отчётом"));
        assertNotNull(find(sheet, TextView.class, "Не удалось проверить текст."));
        assertNull(find(sheet, TextView.class, "Остаточный риск · " + Risk.format(0)));
        assertNotNull(find(sheet, Button.class, "Проверить ещё раз"));
        panel("incomplete");
        tap("Проверить");
        await();
        panel("retried");
        assertTrue(doc.canSave());
        doc.checked.tags.add("EXIF");
        assertFalse(doc.canSave());
        doc.checked.tags.clear();
        doc.current.feasible = false;
        assertFalse(doc.canSave());
        doc.current.feasible = true;
        doc.remaining.feasible = false;
        assertFalse(doc.canSave());
        doc.remaining.feasible = true;
        assertTrue(doc.canSave());
        File out = new File("export.zip").getAbsoluteFile();
        app.onActivityResult(3, Activity.RESULT_OK, new Intent().setData(Uri.fromFile(out)));
        await();
        assertTrue(out.length() > 1000);
        assertTrue(doc.saved);
        try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(out)) {
            byte[] png = Detector.read(zip.getInputStream(zip.getEntry("image.png")), 1 << 20);
            assertArrayEquals(doc.verified, png);
            String report = new String(
                    Detector.read(zip.getInputStream(zip.getEntry("report.json")), 1 << 20), "UTF-8");
            assertFalse(report.contains("Ветрова"));
            org.json.JSONObject verification = new org.json.JSONObject(report).getJSONObject("verification");
            assertFalse(verification.getBoolean("initial_detectors_ready"));
            assertTrue(verification.getBoolean("detectors_ready"));
            assertTrue(verification.getBoolean("passed"));
            assertEquals(Redaction.hex(java.security.MessageDigest.getInstance("SHA-256").digest(png)),
                    verification.getString("sha256"));
        }
        doc.changed();
        assertFalse(doc.canSave());
        assertNull(doc.verified);
        doc.scan.ready = true;
        for (String method : new String[] {"exact", "greedy", "all"}) {
            Risk.Settings s = new Risk.Settings();
            s.method = method;
            doc.apply(s);
            assertTrue(doc.current.feasible);
            assertNull(doc.verified);
            System.out.println(method + " " + doc.current.area + " cost " + doc.current.cost + " risk "
                    + doc.current.risk);
        }
        for (String effect : new String[] {"adaptive", "solid", "blur", "pixelate"}) {
            Risk.Settings s = new Risk.Settings();
            s.effect = effect;
            doc.apply(s);
            try (FileOutputStream file = new FileOutputStream(effect + ".png")) {
                file.write(doc.layers.png());
            }
        }
        move(m, 0, 120, 280);
        move(m, 3, 135, 305);
        assertTrue(m.masks.isEmpty());
        move(m, 0, 120, 280);
        move(m, 2, 190, 300);
        move(m, 1, 200, 310);
        assertEquals(1, m.masks.size());
        assertNull(doc.verified);
        tap("Отменить маску");
        assertEquals(0, m.masks.size());
        tap("Вернуть маску");
        assertEquals(1, m.masks.size());
    }
    @Test
    public void benchmark() throws Exception {
        start();
        Risk risk = new Risk(app.getAssets());
        Detector detector = new Detector(app.getAssets());
        Bench b = new Bench(app, risk, detector, null, new Risk.Settings(), "all");
        b.run(2, () -> false, (i, n) -> System.out.println("sample " + i));
        assertEquals(8, b.report.getJSONArray("rows").length());
        try (FileOutputStream f = new FileOutputStream("metrics.csv")) {
            b.write(f, true);
        }
        try (FileOutputStream f = new FileOutputStream("metrics.json")) {
            b.write(f, false);
        }
        try (InputStream in = app.getAssets().open("bench/sample-009.png")) {
            Detector.Scan scanned = detector.scan(BitmapFactory.decodeStream(in), null);
            assertTrue(scanned.ready);

            assertTrue(scanned.hits.stream().anyMatch(x -> x.kind.equals("document")));
        }
        detector.close();
    }

    @Test
    @Config(qualifiers = "w800dp-h360dp-land-mdpi")
    public void landscape() throws Exception {
        start();
        snap("landscape-home", 800, 360);
        tap("Попробовать пример");
        await();
        snap("landscape-editor", 800, 360);
        MaskCanvas canvas = find(root, MaskCanvas.class, null);
        assertTrue(canvas.getHeight() >= 260);
        tap("Сравнить до и после");
        assertTrue(canvas.compare);
        tap("К маскам");
        assertFalse(canvas.original());
        assertTrue(canvas.doc.canSave());
    }

    @Test
    public void gallery() throws Exception {
        Uri uri = Uri.parse("content://org.privacylens.test/photos/1");
        Context ctx = RuntimeEnvironment.getApplication();
        // Simulate a provider returning the same, already closed stream on the metadata pass.
        shadowOf(ctx.getContentResolver())
                .registerInputStream(uri, ctx.getAssets().open("bench/sample-002.png"));
        Intent intent =
                new Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri);
        controller = Robolectric.buildActivity(MainActivity.class, intent).setup();
        app = controller.get();
        root = ((ViewGroup) app.findViewById(android.R.id.content)).getChildAt(0);
        assertNull(find(root, MaskCanvas.class, null));
        await();
        snap("shared", 390, 790);
        MaskCanvas m = find(root, MaskCanvas.class, null);
        assertNotNull(m);
        Document doc = m.doc;
        assertTrue(doc.canSave());
        assertNotNull(doc.verified);
        Hit phone = doc.hits.stream().filter(x -> x.kind.equals("phone")).findFirst().get();
        assertTrue(phone.selected);
        phone.selected = false;
        m.edited();
        assertFalse(doc.canSave());
        tap("Проверить");
        await();
        panel("gallery-checked");
        assertTrue(doc.canSave());
        doc.manual.add(new Rect(50, 300, 300, 480));
        m.edited();
        Risk.Settings strict = new Risk.Settings();
        strict.method = "exact";
        strict.limit = 0;
        doc.apply(strict);
        assertTrue(doc.current.feasible);
        assertEquals(1, doc.manual.size());
        assertFalse(doc.canSave());
        tap("Сохранить");
        await();
        panel("shared-strict");
        assertTrue(doc.canSave());
        app.onActivityResult(2, Activity.RESULT_OK,
                new Intent().setData(Uri.fromFile(new File("shared-output.png").getAbsoluteFile())));
        await();
        assertTrue(doc.saved);
    }
}
