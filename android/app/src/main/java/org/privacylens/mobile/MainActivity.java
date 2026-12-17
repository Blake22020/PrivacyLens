package org.privacylens.mobile;

import static android.view.ViewGroup.LayoutParams.*;
import static android.widget.LinearLayout.*;
import static org.privacylens.mobile.Ui.Icon.*;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.*;
import android.content.res.Configuration;
import android.graphics.*;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.*;

public final class MainActivity extends Activity {
    private static final int OPEN = 1, SAVE_FILE = 2, ZIP = 3, CORPUS = 4, CSV = 5, JSON = 6;
    private static final int MAX_SIDE = 4096, MAX_PIXELS = 8_000_000;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private Risk risk;
    private Risk.Settings settings = new Risk.Settings();
    private Detector detector;
    private Document doc;
    private Button findings, quick;
    private String progressLabel;
    private TextView progressText;
    private Bench bench;
    private volatile boolean cancelBench;
    private boolean runningBench;
    private Uri folder;
    private Runnable demo;

    private SharedPreferences prefs;
    private Ui ui;
    private FrameLayout root;
    private LinearLayout screen;
    private MaskCanvas editor;
    private TextView hint;
    private LinearLayout workspace, tools;
    private ScrollView toolScroll;
    private FrameLayout stage;
    private Button undo, redo, save, preview, fit;
    private boolean busy, lesson, example;
    private Uri source;

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getPreferences(MODE_PRIVATE);
        risk = new Risk(getAssets());
        detector = new Detector(getAssets());
        settings.scenario = prefs.getString("scenario", "conference");
        settings.limit = prefs.getInt("limit", risk.threshold(settings.scenario));
        settings.effect = prefs.getString("effect", "solid");
        // Older versions defaulted to "all" and also persisted that default.
        // Migrate it once to PrivacyCut; explicit choices made hereafter persist.
        String legacyMethod = prefs.getString("method", settings.method);
        settings.method = prefs.getString("threshold_method",
                "all".equals(legacyMethod) ? settings.method : legacyMethod);
        lesson = !prefs.getBoolean("introduced", false);
        prefs.edit().putBoolean("introduced", true).apply();
        ui = new Ui(this, prefs.getBoolean("light", false));
        root = new FrameLayout(this);
        setContentView(root);
        home();
        if (Intent.ACTION_SEND.equals(getIntent().getAction())) {
            Object value = getIntent().getParcelableExtra(Intent.EXTRA_STREAM);
            if (value instanceof Uri && "content".equals(((Uri) value).getScheme()))
                load((Uri) value);
        }
    }

    private void startScreen() {
        root.removeAllViews();
        root.setBackgroundColor(ui.page);
        getWindow().setStatusBarColor(ui.page);
        getWindow().setNavigationBarColor(ui.page);
        getWindow().getDecorView().setSystemUiVisibility(ui.light
                        ? View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                        : 0);
        screen = ui.group(VERTICAL);
        root.addView(screen, MATCH_PARENT, MATCH_PARENT);
    }

    private void enter(View v) {
        if (!ValueAnimator.areAnimatorsEnabled())
            return;
        v.setAlpha(.35f);
        v.setTranslationY(ui.dp(14));
        v.animate().alpha(1).translationY(0).setDuration(320).setInterpolator(Ui.EASE).start();
    }

    private boolean wide() {
        Configuration c = getResources().getConfiguration();
        return c.screenWidthDp >= 600 && c.screenWidthDp > c.screenHeightDp;
    }

    private LinearLayout bar(String title, Button back) {
        LinearLayout row = ui.group(HORIZONTAL);
        row.setPadding(ui.dp(12), ui.dp(6), ui.dp(12), ui.dp(6));
        if (back != null)
            row.addView(back, ui.dp(48), ui.dp(48));
        TextView name = ui.label(title, back == null ? 22 : 20, ui.ink, true);
        name.setAccessibilityHeading(true);
        name.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        name.setSingleLine();
        name.setEllipsize(TextUtils.TruncateAt.END);
        name.setPadding(ui.dp(back == null ? 6 : 12), 0, ui.dp(4), 0);
        if (back == null)
            ui.mark(name, BRAND, 30, ui.accent);
        row.addView(name, new LayoutParams(0, WRAP_CONTENT, 1));
        screen.addView(row, MATCH_PARENT, WRAP_CONTENT);
        return row;
    }

    private void addControl(LinearLayout row, Button b) {
        LayoutParams params = new LayoutParams(ui.dp(48), ui.dp(48));
        params.leftMargin = ui.dp(8);
        row.addView(b, params);
    }

    private void block(LinearLayout parent, View v, int width, int gap) {
        LayoutParams lp = new LayoutParams(width, WRAP_CONTENT);
        lp.topMargin = ui.dp(gap);
        parent.addView(v, lp);
    }

    private void home() {
        editor = null;
        // The detached controls keep their entire view tree (and bitmap) alive.
        undo = redo = save = preview = fit = findings = quick = null;
        hint = null;
        workspace = tools = null;
        toolScroll = null;
        stage = null;
        source = null;
        doc = null;
        startScreen();
        LinearLayout row = bar("PrivacyLens", null);
        IntroView art = new IntroView(ui, lesson);
        demo = () -> {
            if (lesson)
                art.replay();
            else {
                lesson = true;
                home();
            }
        };
        art.setOnClickListener(v -> demo.run());
        addControl(row, ui.control("Настройки и исследование", TUNE, this::options));
        addControl(row, ui.control(ui.light ? "Тёмная тема" : "Светлая тема", ui.light ? DARK : LIGHT, () -> {
            ui = new Ui(this, !ui.light);
            prefs.edit().putBoolean("light", ui.light).apply();
            home();
        }));

        boolean split = wide();
        Configuration config = getResources().getConfiguration();
        boolean small = !split && config.screenHeightDp < 660;
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        screen.addView(scroll, new LayoutParams(MATCH_PARENT, 0, 1));
        LinearLayout body = ui.group(split ? HORIZONTAL : VERTICAL);
        int margin = ui.dp(split ? 16 : 24);
        body.setPadding(margin, ui.dp(8), margin, ui.dp(18));
        scroll.addView(body, MATCH_PARENT, WRAP_CONTENT);
        int width = ui.dp(Math.min(410, config.screenWidthDp - 48));
        if (split)
            body.addView(art, new LayoutParams(0, ui.dp(230), 1));
        else {
            int height = small ? 124 : Math.min(258, Math.round(config.screenHeightDp * .31f));
            body.addView(art, width, ui.dp(height));
        }
        LinearLayout copy = ui.group(VERTICAL);
        if (split)
            body.addView(copy, new LayoutParams(0, WRAP_CONTENT, 1.12f));
        else
            body.addView(copy, width, WRAP_CONTENT);

        int size = small || split ? 28 : config.screenWidthDp < 370 ? 32 : 38;
        TextView heading = ui.label("Скройте\nличные данные", size, ui.ink, true);
        heading.setAccessibilityHeading(true);
        heading.setLineSpacing(0, 1.02f);
        block(copy, heading, MATCH_PARENT, split ? 0 : 6);
        TextView about = ui.label(lesson ? "Приложение само найдёт данные. Проверьте маски и сохраните копию."
                                         : "Откройте фото для поиска лиц, личных данных и QR-кодов.",
                small ? 14 : 16, ui.muted, false);
        about.setLineSpacing(ui.dp(4), 1);
        about.setMaxWidth(ui.dp(334));
        block(copy, about, WRAP_CONTENT, small || split ? 8 : 12);
        Button open = ui.button("Открыть фото", PHOTO, ui.accent, ui.onAccent, () -> picker(OPEN));
        Button sample = ui.button("Попробовать пример", PLAY, ui.tone, ui.accent, () -> load(null));
        block(copy, open, MATCH_PARENT, split || small ? 14 : 30);
        block(copy, sample, MATCH_PARENT, 10);
        TextView local = ui.label("Обработка на устройстве", 14, ui.muted, false);
        ui.mark(local, LOCK, 17, ui.accent);
        block(copy, local, WRAP_CONTENT, split || small ? 14 : 28);
        enter(copy);
        if (busy)
            progress();
    }

    @Override
    public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        if (editor == null)
            home();
        else {
            layoutEditor();
            updateHint();
        }
    }

    private void layoutEditor() {
        boolean landscape = wide();
        workspace.setOrientation(landscape ? HORIZONTAL : VERTICAL);
        LayoutParams area = landscape ? new LayoutParams(0, MATCH_PARENT, 1)
                                      : new LayoutParams(MATCH_PARENT, 0, 1);
        area.setMargins(ui.dp(12), ui.dp(6), landscape ? 0 : ui.dp(12), landscape ? ui.dp(12) : 0);
        stage.setLayoutParams(area);
        toolScroll.setLayoutParams(landscape
                ? new LayoutParams(ui.dp(Math.min(354, getResources().getConfiguration().screenWidthDp / 2)), MATCH_PARENT)
                : new LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        toolScroll.setFillViewport(landscape);
    }

    private void edit(Document loaded, Uri uri) {
        demo = null;
        doc = loaded;
        lesson = false;
        example = uri == null;
        source = uri;
        startScreen();
        editor = new MaskCanvas(ui, doc, this::refresh);
        LinearLayout row = bar(example ? "Пример" : "Редактор", ui.control("Назад", BACK, this::leave));
        undo = ui.control("Отменить маску", UNDO, () -> editor.step(false));
        redo = ui.control("Вернуть маску", REDO, () -> editor.step(true));
        addControl(row, undo);
        addControl(row, redo);
        addControl(row, ui.control("Настройки", TUNE, this::options));

        workspace = ui.group(VERTICAL);
        screen.addView(workspace, new LayoutParams(MATCH_PARENT, 0, 1));
        stage = new FrameLayout(this);
        workspace.addView(stage);
        tools = ui.group(VERTICAL);
        toolScroll = new ScrollView(this);
        toolScroll.addView(tools, MATCH_PARENT, WRAP_CONTENT);
        workspace.addView(toolScroll);
        layoutEditor();
        stage.addView(editor, MATCH_PARENT, MATCH_PARENT);
        hint = ui.label("", 14, ui.muted, false);
        hint.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        hint.setPadding(ui.dp(12), ui.dp(7), ui.dp(12), ui.dp(7));
        tools.addView(hint, MATCH_PARENT, WRAP_CONTENT);

        LinearLayout summary = ui.group(HORIZONTAL);
        summary.setPadding(ui.dp(12), 0, ui.dp(12), ui.dp(8));
        findings = ui.button("Находки", LIST, ui.tone, ui.accent, this::inspect);
        quick = ui.button("Проверить", CHECK, ui.surface, ui.ink, this::verify);
        for (Button b : new Button[] {findings, quick}) {
            b.setTextSize(14);
            b.setMinHeight(ui.dp(48));
            b.setPadding(ui.dp(8), 0, ui.dp(8), 0);
            LayoutParams params = new LayoutParams(0, WRAP_CONTENT, 1);
            if (b == quick)
                params.leftMargin = ui.dp(8);
            summary.addView(b, params);
        }
        tools.addView(summary, MATCH_PARENT, WRAP_CONTENT);
        LinearLayout actions = ui.group(HORIZONTAL);
        actions.setPadding(ui.dp(12), 0, ui.dp(12), ui.dp(12));
        preview = ui.control("Показать оригинал", EYE, () -> editor.showOriginal(!editor.original()));
        actions.addView(preview, ui.dp(48), ui.dp(48));
        addControl(actions, ui.control("Сравнить до и после", SPLIT, () -> {
            if (editor.compare)
                editor.showOriginal(false);
            else
                editor.compare();
        }));
        fit = ui.control("Показать целиком", FIT, () -> editor.fit());
        addControl(actions, fit);
        preview.setOnLongClickListener(v -> {
            editor.compare();
            return true;
        });
        save = ui.button("Сохранить PNG", SAVE, ui.accent, ui.onAccent, () -> {
            if (editor.original())
                editor.showOriginal(false);
            else if (doc.saved)
                home();
            else
                exportMenu();
        });
        save.setPadding(ui.dp(6), ui.dp(8), ui.dp(6), ui.dp(8));
        LayoutParams fill = new LayoutParams(0, WRAP_CONTENT, 1);
        fill.leftMargin = ui.dp(12);
        actions.addView(save, fill);
        tools.addView(actions, MATCH_PARENT, WRAP_CONTENT);
        refresh();
        enter(stage);
    }

    private void updateHint() {
        hint.setMinLines(1);
        String msg = editor.compare   ? "До   ·   Передвиньте разделитель   ·   После"
                : editor.original()   ? "Оригинал  ·  Зелёные области выбраны"
                : doc.saved           ? "Копия сохранена"
                : !doc.current.feasible ? "Закройте обязательные области и снизьте риск"
                : doc.checked != null && !doc.checked.ready ? "Проверка PNG не завершена · повторите её"
                : doc.checked != null && !doc.canSave() ? "Проверьте повторные находки"
                : doc.checked != null && doc.hits.isEmpty() ? "Ничего не найдено · проверьте вручную"
                : doc.checked != null ? "Скрыто " + doc.current.hidden + " из " + doc.hits.size() + " · PNG проверен"
                : !doc.scan.ready       ? "При сохранении проверим PNG ещё раз"
                : doc.hits.isEmpty()    ? "Ничего не найдено · проверьте вручную"
                                        : "Скрыто " + doc.current.hidden + " из " + doc.hits.size()
                        + "  ·  Риск " + Risk.format(doc.current.risk) + " из " + settings.limit;
        hint.setText(msg);
    }
    private void refresh() {
        if (editor == null)
            return;
        boolean editable = !busy && !editor.original();
        editor.setEnabled(!busy);
        undo.setEnabled(editable && !editor.masks.isEmpty());
        redo.setEnabled(editable && !editor.redo.isEmpty());
        preview.setEnabled(!busy);
        String label = editor.original() ? "Показать маски" : "Показать оригинал";
        preview.setContentDescription(label);
        preview.setTooltipText(label);
        fit.setVisibility(editor.zoomed() ? View.VISIBLE : View.GONE);
        fit.setEnabled(!busy && editor.zoomed());
        save.setEnabled(!busy);
        save.setText(editor.original() ? "К маскам" : doc.saved ? "Готово" : "Сохранить");
        if (editor.zoomed() && (wide() || getResources().getConfiguration().screenWidthDp < 370))
            save.setCompoundDrawables(null, null, null, null);
        else
            ui.mark(save, editor.original() ? BACK : doc.saved ? CHECK : SAVE, 22, ui.onAccent);
        findings.setText("Находки · " + doc.hits.size());
        quick.setText("Проверить");
        ui.mark(quick, CHECK, 18, ui.ink);
        updateHint();
    }
    private void leave() {
        if (busy)
            return;
        if (editor.original()) {
            editor.showOriginal(false);
            return;
        }
        if (!doc.dirty || doc.saved) {
            home();
            return;
        }
        AlertDialog dialog =
                new AlertDialog
                        .Builder(this,
                                ui.light ? android.R.style.Theme_Material_Light_Dialog_Alert
                                         : android.R.style.Theme_Material_Dialog_Alert)
                        .setTitle("Выйти без сохранения?")
                        .setMessage("Маски будут потеряны. Исходное фото останется без изменений.")
                        .setNegativeButton("Остаться", null)
                        .setPositiveButton("Выйти", (d, which) -> home())
                        .create();
        dialog.getWindow().setBackgroundDrawable(ui.shape(ui.surface, 28));
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setTextColor(ui.accent);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(ui.accent);
    }

    @Override
    public void onBackPressed() {
        if (runningBench) {
            cancelBench = true;
            return;
        }
        if (busy)
            return;
        if (editor != null)
            leave();
        else
            super.onBackPressed();
    }

    @Override
    public boolean onKeyShortcut(int key, KeyEvent e) {
        if (!busy && e.isCtrlPressed()) {
            if (key == KeyEvent.KEYCODE_O && editor == null) {
                picker(OPEN);
                return true;
            }
            if (key == KeyEvent.KEYCODE_S && editor != null) {
                editor.showOriginal(false);
                exportMenu();
                return true;
            }
            if (key == KeyEvent.KEYCODE_Z && editor != null) {
                editor.step(e.isShiftPressed());
                return true;
            }
        }
        return super.onKeyShortcut(key, e);
    }

    private void options() {
        Sheet sheet = new Sheet(ui, "Настройки");
        Risk.Settings draft = settings.copy();
        List<String> methods = Arrays.asList("exact", "greedy", "all");
        List<String> effects = Arrays.asList("adaptive", "solid", "pixelate", "blur");
        sheet.choice("Как скрыть",
                Arrays.asList("Автоматически", "Сплошная маска", "Пикселизация", "Размытие"),
                effects.indexOf(draft.effect), i -> draft.effect = effects.get(i));
        sheet.choice("Алгоритм", Arrays.asList("PrivacyCut · точный подбор", "Быстрый · жадный", "Скрыть всё"),
                methods.indexOf(draft.method), i -> draft.method = methods.get(i));
        sheet.policy(risk, draft);
        sheet.note("При подборе часть данных может остаться видимой. Чем ниже порог, тем строже отбор.");
        sheet.note("Для текста надёжнее сплошная маска. Размытие и пикселизация могут оставить читаемые "
                   + "детали.");
        if (editor == null) {
            sheet.action("Как скрыть данные", DEMO, demo);
            sheet.action("Исследование · PrivacyBench", STATS, this::research);
        } else {
            sheet.action("Сравнить до и после", SPLIT, editor::compare);
            sheet.action("Маска по координатам", FIT, this::coordinates);
            sheet.action("Риск и гиперграф", STATS, this::graph);
        }
        sheet.primary(editor == null ? "Сохранить настройки" : "Подобрать маски заново", CHECK, () -> {
            prefs.edit()
                    .putString("scenario", draft.scenario)
                    .putString("effect", draft.effect)
                    .putString("threshold_method", draft.method)
                    .putInt("limit", draft.limit)
                    .apply();
            settings = draft;
            if (doc != null) {
                editor.showOriginal(false);
                progress("Подбираем маски…");
                Document target = doc;
                worker.execute(() -> {
                    try {
                        target.apply(draft);
                    } catch (RuntimeException | OutOfMemoryError error) {
                        finishWork(() -> {
                            home();
                            message("Не удалось пересчитать маски. Откройте фото меньшего размера.");
                        });
                        return;
                    }
                    finishWork(() -> {
                        editor.showOriginal(false);
                        if (target.status.contains("FALLBACK") || target.status.equals("FEASIBLE"))
                            message("Много областей. Применён допустимый вариант без гарантии "
                                    + "оптимальности.");
                    });
                });
            }
        });
        sheet.show();
    }

    private void hideAll() {
        for (Hit f : doc.hits) f.selected = true;
        doc.status = "ALL";
        editor.edited();
        editor.showOriginal(false);
    }
    private void coordinates() {
        Sheet s = new Sheet(ui, "Ручная маска");
        int w = doc.image.getWidth(), h = doc.image.getHeight();
        s.note("Координаты в пикселях · " + w + " × " + h);
        EditText[] fields = new EditText[4];
        String[] names = {"Слева", "Сверху", "Справа", "Снизу"};
        for (int i = 0; i < 4; i++) {
            LinearLayout row = ui.group(HORIZONTAL);
            row.addView(ui.label(names[i], 16, ui.ink, false), new LayoutParams(0, WRAP_CONTENT, 1));
            fields[i] = s.number(names[i], i < 2 ? 0 : i == 2 ? w : h);
            row.addView(fields[i], new LayoutParams(0, WRAP_CONTENT, 1));
            s.add(row, 4);
        }
        Button apply = ui.button("Добавить маску", CHECK, ui.accent, ui.onAccent, () -> {
            int[] p = new int[4];
            for (int i = 0; i < 4; i++) try {
                    p[i] = Integer.parseInt(fields[i].getText().toString());
                } catch (NumberFormatException e) {
                    fields[i].setError("Введите число");
                    return;
                }
            Rect box = new Rect(p[0], p[1], p[2], p[3]);
            if (box.isEmpty() || !new Rect(0, 0, w, h).contains(box)) {
                message("Проверьте границы прямоугольника.");
                return;
            }
            s.dialog.dismiss();
            doc.manual.add(box);
            editor.redo.clear();
            editor.edited();
            editor.showOriginal(false);
        });
        s.add(apply, 12);
        s.show();
    }

    private void inspect() {
        Sheet s = new Sheet(ui, "Находки · " + doc.hits.size());
        s.note("Нажмите на название, чтобы увидеть область на оригинале. Отметьте данные для скрытия.");
        if (doc.hits.isEmpty())
            s.note("Автоматических находок нет. Проведите по фото, чтобы добавить маску.");
        for (String note : doc.scan.notes) s.note(note);
        if (doc.checked != null && !doc.checked.hits.isEmpty())
            s.action("Повторные находки", LIST, this::exportMenu);
        int index = 0;
        for (Hit f : doc.hits) {
            LinearLayout row = ui.group(HORIZONTAL);
            row.setBackground(ui.shape(ui.page, 18));
            boolean manual = f.kind.equals("manual") || f.kind.equals("automatic");
            String info = f.box == null ? TextUtils.join(", ", doc.scan.tags)
                    : manual            ? f.box.toShortString()
                                        : Math.round(100 * f.confidence) + "%"
                            + (risk.critical.contains(f.kind) ? " · обязательно" : "");
            TextView label = ui.label((++index) + ". " + f.label() + "\n" + info, 14, ui.ink, true);
            label.setPadding(ui.dp(14), ui.dp(10), ui.dp(4), ui.dp(10));
            label.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            label.setMinHeight(ui.dp(56));
            if (f.box != null) {
                label.setFocusable(true);
                label.setOnClickListener(v -> {
                    s.dialog.dismiss();
                    editor.focus(f.box);
                });
            }
            row.addView(label, new LayoutParams(0, WRAP_CONTENT, 1));
            if (manual) {
                Button remove = ui.control("Удалить маску", UNDO, () -> {
                    s.dialog.dismiss();
                    if (f.kind.equals("automatic"))
                        doc.automatic.remove(f.box);
                    else
                        doc.manual.remove(f.box);
                    editor.redo.clear();
                    editor.edited();
                    inspect();
                });
                row.addView(remove, ui.dp(48), ui.dp(48));
            } else {
                CheckBox toggle = new CheckBox(this);
                toggle.setChecked(f.selected);
                toggle.setEnabled(f.box != null);
                toggle.setContentDescription("Скрыть " + f.label() + " " + index);
                toggle.setButtonTintList(android.content.res.ColorStateList.valueOf(ui.accent));
                toggle.setOnCheckedChangeListener((v, on) -> {
                    f.selected = on;
                    doc.status = "CUSTOM";
                    editor.edited();
                });
                row.addView(toggle, ui.dp(52), ui.dp(56));
            }
            s.add(row, 8);
        }
        s.action("Скрыть всё", LOCK, this::hideAll);
        s.action("Риск и гиперграф", STATS, this::graph);
        s.action("Маска по координатам", FIT, this::coordinates);
        s.action("Сравнить до и после", SPLIT, editor::compare);
        s.primary("Показать результат", CHECK, () -> editor.showOriginal(false));
        s.show();
    }
    private void graph() {
        Sheet s = new Sheet(ui, "Оценка риска");
        s.note(risk.labels.get(risk.keys.indexOf(settings.scenario)) + " · порог " + settings.limit);
        s.section(Risk.format(doc.initial.risk) + " → " + Risk.format(doc.current.risk) + " балла");
        s.note(doc.current.feasible ? "Порог соблюдён по модели." : "Нужны дополнительные маски.");
        s.section("Гиперграф");
        if (!doc.hits.isEmpty()) {
            s.note("Перемещайте узлы или нажмите на признак, чтобы увидеть его на фото.");
            s.add(new RiskGraph(ui, doc, f -> {
                if (f.box != null) {
                    s.dialog.dismiss();
                    editor.focus(f.box);
                } else
                    message(TextUtils.join(", ", doc.scan.tags));
            }), 10);
        }
        s.note("Связи между признаками увеличивают риск. Указан вклад каждой группы до и после скрытия.");
        if (doc.initial.edges.isEmpty())
            s.note("Связанных признаков нет.");
        for (String edge : doc.initial.edges) {
            String name = edge.split("  ·")[0], after = "0";
            for (String visible : doc.current.edges)
                if (visible.startsWith(name + "  ·"))
                    after = visible.split("  ·  ")[1];
            s.section(name);
            s.note(edge.split("  ·  ")[1] + " → " + after);
        }
        s.note("Закрытая площадь · " + doc.current.area + " пикселей");
        if (doc.status.contains("FALLBACK") || doc.status.equals("FEASIBLE"))
            s.note("Подбор ограничен по времени или числу областей. Оптимальность не гарантирована.");
        s.primary("Находки", LIST, this::inspect);
        s.show();
    }
    private void verify() {
        progress("Проверяем и скрываем данные…");
        Document target = doc;
        worker.execute(() -> {
            try {
                target.prepare(detector);
                finishWork(this::exportMenu);
            } catch (Exception | OutOfMemoryError error) {
                finishWork(() -> message("Проверка не завершена. Попробуйте ещё раз."));
            }
        });
    }
    private void exportMenu() {
        if (doc.checked == null) {
            verify();
            return;
        }
        Sheet s = new Sheet(ui, "Проверка PNG");
        s.note(doc.image.getWidth() + " × " + doc.image.getHeight() + " · Метаданные будут удалены");
        if (!doc.current.feasible)
            s.note("Закройте обязательные области и снизьте риск до порога.");
        if (!doc.checked.ready) {
            s.section("Проверка PNG не завершена");
            s.note("Чтобы сохранить копию, повторите проверку.");
        } else {
            s.section("Остаточный риск · " + Risk.format(doc.remaining.risk));
            if (!doc.checked.tags.isEmpty())
                s.note("В PNG остались метаданные. Сохранение недоступно.");
            else if (doc.canSave())
                s.note(doc.scan.ready ? "Проверка пройдена."
                                      : "Первый анализ был неполным. Повторная проверка PNG пройдена.");
            else if (!doc.remaining.feasible)
                s.note("Не удалось автоматически закрыть все данные. Проверьте находки и повторите проверку.");
            if (!doc.checked.hits.isEmpty())
                s.note("Повторные находки · " + doc.checked.hits.size());
        }
        for (String note : doc.checked.notes) s.note(note);
        for (Hit f : doc.checked.hits)
            if (f.box != null)
                s.action(f.label(), FIT, () -> editor.focus(f.box));
        if (doc.checked.hits.stream().anyMatch(f -> f.box != null))
            s.action("Закрыть повторные находки", LOCK, () -> {
                for (Hit f : doc.checked.hits)
                    if (f.box != null && !doc.automatic.contains(f.box))
                        doc.automatic.add(new Rect(f.box));
                editor.redo.clear();
                editor.edited();
                editor.showOriginal(false);
            });
        s.note("Осмотрите фото перед отправкой. Распознавание может пропустить личные данные.");
        if (!doc.checked.ready && doc.current.feasible) {
            s.action("Уточнить маски вручную", FIT, () -> editor.showOriginal(false));
            s.primary("Проверить ещё раз", CHECK, this::verify);
        } else {
            s.action("Проверить ещё раз", CHECK, this::verify);
            if (doc.canSave()) {
                s.action("ZIP с JSON-отчётом", LIST, () -> picker(ZIP));
                s.primary("Сохранить PNG", SAVE, () -> picker(SAVE_FILE));
            } else
                s.primary("Открыть находки", LIST, this::inspect);
        }
        s.show();
    }
    private void picker(int request) {
        Intent intent = new Intent(request == CORPUS ? Intent.ACTION_OPEN_DOCUMENT_TREE
                        : request == OPEN            ? Intent.ACTION_OPEN_DOCUMENT
                                                     : Intent.ACTION_CREATE_DOCUMENT);
        if (request != CORPUS) {
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            String[] types = {
                    "", "image/*", "image/png", "application/zip", "", "text/csv", "application/json"};
            String[] names = {"", "", "privacylens.png", "privacylens.zip", "", "privacybench.csv",
                    "privacybench.json"};
            intent.setType(types[request]);
            if (request != OPEN)
                intent.putExtra(Intent.EXTRA_TITLE, names[request]);
        }
        try {
            startActivityForResult(intent, request);
        } catch (ActivityNotFoundException e) {
            message("Для выбора файла нужен файловый менеджер.");
        }
    }
    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result != RESULT_OK || data == null || data.getData() == null || busy)
            return;
        Uri uri = data.getData();
        if (request == OPEN) {
            load(uri);
            return;
        }
        if (request == CORPUS) {
            folder = uri;
            research();
            return;
        }
        if (uri.equals(source)) {
            message("Выберите отдельный файл для копии.");
            return;
        }
        if ((request == ZIP || request == SAVE_FILE) && doc != null && doc.canSave()) {
            Document target = doc;
            progress("Сохраняем копию…");
            worker.execute(() -> {
                try {
                    byte[] png = target.verified;
                    try (OutputStream stream = getContentResolver().openOutputStream(uri, "wt")) {
                        if (stream == null)
                            throw new IOException();
                        if (request == ZIP)
                            Redaction.zip(stream, png, target.report(png));
                        else
                            stream.write(png);
                    }
                    finishWork(() -> {
                        target.saved = true;
                        save.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                        enter(save);
                    });
                } catch (Exception | OutOfMemoryError error) {
                    finishWork(() -> message("Не удалось сохранить копию. Выберите другую папку."));
                }
            });
        } else if ((request == CSV || request == JSON) && bench != null) {
            progress("Экспортируем метрики…");
            worker.execute(() -> {
                try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                    bench.write(out, request == CSV);
                } catch (Exception error) {
                    finishWork(() -> message("Не удалось сохранить метрики."));
                    return;
                }
                finishWork(() -> message("Метрики сохранены."));
            });
        }
    }

    private void progress(String label) {
        progressLabel = label;
        progress();
    }
    private void progress() {
        busy = true;
        refresh();
        LinearLayout overlay = ui.group(VERTICAL);
        overlay.setBackgroundColor(ui.light ? 0xf0f3f7f6 : 0xf0111315);
        overlay.setClickable(true);
        screen.clearFocus();
        screen.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        screen.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        ProgressBar spinner = new ProgressBar(this);
        spinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(ui.accent));
        overlay.addView(spinner, ui.dp(44), ui.dp(44));
        progressText = ui.label(progressLabel, 16, ui.ink, true);
        progressText.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        block(overlay, progressText, WRAP_CONTENT, 16);
        if (runningBench)
            block(overlay, ui.button("Остановить", BACK, ui.tone, ui.accent, () -> cancelBench = true),
                    WRAP_CONTENT, 20);
        root.addView(overlay, MATCH_PARENT, MATCH_PARENT);
    }
    private void load(Uri uri) {
        progress("Ищем лица, текст и QR-коды…");
        worker.execute(() -> {
            try {
                ImageDecoder.Source input = uri == null
                        ? ImageDecoder.createSource(getAssets(), "sample-before.png")
                        : ImageDecoder.createSource(getContentResolver(), uri);
                Bitmap image = ImageDecoder.decodeBitmap(input, (decoder, info, src) -> {
                    decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                    int width = info.getSize().getWidth(), height = info.getSize().getHeight();
                    float scale = Math.min((float) MAX_SIDE / Math.max(width, height),
                            (float) Math.sqrt((double) MAX_PIXELS / ((long) width * height)));
                    if (scale < 1)
                        decoder.setTargetSize(Math.max(1, Math.round(width * scale)),
                                Math.max(1, Math.round(height * scale)));
                });
                InputStream metadata = null;
                try {
                    metadata = uri == null ? getAssets().open("sample-before.png")
                                           : getContentResolver().openInputStream(uri);
                } catch (IOException | RuntimeException ignored) {
                }
                Detector.Scan scan = detector.scan(image, metadata);
                if (metadata == null)
                    scan.notes.add("Не удалось прочитать метаданные.");
                Document loaded = new Document(risk, settings, image, scan);
                runOnUiThread(() -> {
                    if (isDestroyed() || isFinishing())
                        return;
                    progressLabel = "Проверяем и скрываем данные…";
                    progressText.setText(progressLabel);
                });
                loaded.prepare(detector);
                loaded.dirty = false;
                finishWork(() -> {
                    edit(loaded, uri);
                    if (!loaded.canSave())
                        exportMenu();
                });
            } catch (Exception | OutOfMemoryError error) {
                finishWork(() -> message("Не удалось обработать фото. Попробуйте другое изображение."));
            }
        });
    }

    private void finishWork(Runnable update) {
        runOnUiThread(() -> {
            if (isDestroyed() || isFinishing())
                return;
            root.removeViewAt(1);
            screen.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
            screen.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
            if (runningBench)
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            busy = false;
            runningBench = false;
            update.run();
            refresh();
        });
    }
    private void message(String text) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show();
    }
    @Override
    protected void onDestroy() {
        cancelBench = true;
        worker.execute(detector::close);
        worker.shutdown();
        super.onDestroy();
    }
    @Override
    protected void onPause() {
        if (editor != null && editor.original())
            editor.showOriginal(false);
        super.onPause();
    }

    private final Risk.Settings experiment = new Risk.Settings();
    private int limit = 10, subset = 0;
    private void research() {
        Sheet s = new Sheet(ui, "PrivacyBench");
        s.note(folder == null ? "Встроенный корпус · 400 синтетических изображений"
                              : "Выбрана папка с manifest.json и изображениями.");
        s.action("Выбрать папку корпуса", PHOTO, () -> picker(CORPUS));
        if (folder != null)
            s.action("Встроенный корпус", BACK, () -> {
                folder = null;
                research();
            });
        s.policy(risk, experiment);
        s.choice("Выборка", Arrays.asList("Весь корпус", "Тестовая", "Калибровочная"), subset,
                i -> subset = i);
        s.section("Лимит изображений · 1–400");
        EditText count = s.number("Лимит", limit);
        s.add(count, 0);
        s.note("Оставьте приложение открытым. Полный прогон может занять несколько минут.");
        if (bench != null)
            s.action("Последние результаты", STATS, this::metrics);
        s.primary("Запустить эксперимент", PLAY, () -> {
            try {
                limit = Integer.parseInt(count.getText().toString());
            } catch (NumberFormatException e) {
                limit = 0;
            }
            if (limit < 1 || limit > 400) {
                limit = 10;
                message("Укажите число от 1 до 400");
                research();
                return;
            }
            cancelBench = false;
            runningBench = true;
            progress("Подготовка корпуса…");
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            worker.execute(() -> {
                try {
                    Bench next = new Bench(this, risk, detector, folder, experiment.copy(),
                            new String[] {"all", "test", "calibration"}[subset]);
                    next.run(limit, () -> cancelBench, (n, total) -> runOnUiThread(() -> {
                        progressLabel = "PrivacyBench · " + n + " из " + total;
                        progressText.setText(progressLabel);
                    }));
                    finishWork(() -> {
                        bench = next;
                        metrics();
                    });
                } catch (InterruptedException e) {
                    finishWork(() -> message("Эксперимент остановлен."));
                } catch (Exception | OutOfMemoryError error) {
                    finishWork(
                            () -> message("Не удалось завершить эксперимент. Проверьте корпус и выборку."));
                }
            });
        });
        s.show();
    }
    private String percent(double v) {
        return Risk.format(v * 100) + "%";
    }
    private void metrics() {
        Sheet s = new Sheet(ui, "Результаты");
        JSONObject r = bench.report;
        s.note(risk.labels.get(risk.keys.indexOf(bench.config.scenario)) + " · порог " + bench.config.limit
                + " · кадров " + r.optInt("count") + "\n"
                + (bench.split.equals("test")                       ? "Тестовая выборка"
                                : bench.split.equals("calibration") ? "Калибровочная выборка"
                                                                    : "Весь корпус"));
        s.section("F1 · " + percent(r.optDouble("f1")));
        s.note("Точность " + percent(r.optDouble("precision")) + " · Полнота "
                + percent(r.optDouble("recall")));
        for (int i = 1; i <= 4; i++) {
            JSONObject m = bench.summary.optJSONObject("M" + i);
            s.section("M" + i + " · "
                    + new String[] {"", "Скрыть всё", "Отдельные признаки", "Парные связи", "Гиперграф"}[i]);
            ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
            bar.setProgressTintList(android.content.res.ColorStateList.valueOf(ui.accent));
            bar.setProgress((int) Math.round(100 * m.optDouble("protected")));
            s.add(bar, 6);
            s.note("Защита " + percent(m.optDouble("protected")) + " · Скрыто "
                    + percent(m.optDouble("masked")) + "\nИнформативность " + percent(m.optDouble("utility"))
                    + " · Утечек " + Risk.format(m.optDouble("leakage")) + "\nРиск "
                    + Risk.format(m.optDouble("oracle_risk")) + " · В пороге "
                    + percent(m.optDouble("optimizer_feasible")) + "\n"
                    + Risk.format(m.optDouble("milliseconds")) + " мс на кадр · "
                    + (m.optDouble("peak_rss_mib") == 0
                                    ? "RSS недоступен"
                                    : Risk.format(m.optDouble("peak_rss_mib")) + " МиБ RSS"));
        }
        s.action("Экспорт CSV", SAVE, () -> picker(CSV));
        s.action("Экспорт JSON", SAVE, () -> picker(JSON));
        s.primary("Новый эксперимент", PLAY, this::research);
        s.show();
    }
}
