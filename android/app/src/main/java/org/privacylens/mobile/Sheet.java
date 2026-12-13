package org.privacylens.mobile;

import static android.view.ViewGroup.LayoutParams.*;
import static android.widget.LinearLayout.*;
import static org.privacylens.mobile.Ui.Icon.*;

import android.app.*;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.function.*;

final class Sheet {
    final Ui ui;
    final Dialog dialog;
    final LinearLayout body, frame;
    final ScrollView scroll;
    Sheet(Ui ui, String title) {
        this.ui = ui;
        dialog = new Dialog(ui.context, android.R.style.Theme_Material_Dialog_NoActionBar);
        frame = ui.group(VERTICAL);
        frame.setBackground(ui.shape(ui.surface, 30));
        int pad = ui.dp(20);
        frame.setPadding(pad, ui.dp(12), pad, pad);
        LinearLayout row = ui.group(HORIZONTAL);
        TextView heading = ui.label(title, 22, ui.ink, true);
        heading.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        heading.setAccessibilityHeading(true);
        row.addView(heading, new LayoutParams(0, WRAP_CONTENT, 1));
        row.addView(ui.control("Закрыть", CLOSE, dialog::dismiss), ui.dp(48), ui.dp(48));
        frame.addView(row, MATCH_PARENT, WRAP_CONTENT);
        body = ui.group(VERTICAL);
        body.setPadding(0, 0, 0, ui.dp(6));
        scroll = new ScrollView(ui.context);
        scroll.addView(body, MATCH_PARENT, WRAP_CONTENT);
        frame.addView(scroll, new LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1));
        dialog.setContentView(frame);
        dialog.setCanceledOnTouchOutside(true);
        Window w = dialog.getWindow();
        w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        w.setDimAmount(.62f);
        w.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    }
    void show() {
        dialog.show();
        int max = ui.context.getResources().getDisplayMetrics().widthPixels - ui.dp(12);
        dialog.getWindow().setLayout(Math.min(max, ui.dp(540)), WRAP_CONTENT);
    }
    void add(View v, int top) {
        LayoutParams p = new LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        p.topMargin = ui.dp(top);
        body.addView(v, p);
    }
    TextView note(String label) {
        TextView t = ui.label(label, 15, ui.muted, false);
        t.setGravity(Gravity.START);
        t.setLineSpacing(ui.dp(3), 1);
        add(t, 8);
        return t;
    }
    void section(String text) {
        TextView t = ui.label(text, 17, ui.ink, true);
        t.setGravity(Gravity.START);
        add(t, 16);
    }
    Button action(String name, Ui.Icon icon, Runnable next) {
        Button b = ui.button(name, icon, ui.tone, ui.accent, () -> {
            dialog.dismiss();
            next.run();
        });
        add(b, 10);
        return b;
    }
    void primary(String text, Ui.Icon icon, Runnable next) {
        Button b = ui.button(text, icon, ui.accent, ui.onAccent, () -> {
            dialog.dismiss();
            next.run();
        });
        LayoutParams lp = new LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        lp.topMargin = ui.dp(10);
        frame.addView(b, lp);
    }
    void choice(String title, List<String> names, int selected, IntConsumer change) {
        TextView field = ui.label("", 16, ui.ink, true);
        field.setBackground(ui.shape(ui.page, 18));
        field.setMinHeight(ui.dp(64));
        field.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        field.setPadding(ui.dp(16), ui.dp(10), ui.dp(14), ui.dp(10));
        field.setClickable(true);
        field.setFocusable(true);
        ui.mark(field, TUNE, 19, ui.accent);
        int[] index = {selected};
        Runnable update = () -> {
            android.text.SpannableString text =
                    new android.text.SpannableString(title + "\n" + names.get(index[0]));
            text.setSpan(new android.text.style.ForegroundColorSpan(ui.muted), 0, title.length(), 0);
            text.setSpan(new android.text.style.RelativeSizeSpan(.84f), 0, title.length(), 0);
            field.setText(text);
        };
        update.run();
        field.setOnClickListener(v -> {
            Sheet list = new Sheet(ui, title);
            for (int i = 0; i < names.size(); i++) {
                final int k = i;
                Button b = list.action(names.get(i), index[0] == i ? CHECK : LIST, () -> {
                    index[0] = k;
                    update.run();
                    change.accept(k);
                });
                if (index[0] != i) {
                    b.setTextColor(ui.ink);
                    b.setBackground(ui.shape(ui.page, 18));
                }
            }
            list.show();
        });
        add(field, 8);
    }
    void policy(Risk risk, Risk.Settings settings) {
        TextView label = ui.label("", 16, ui.ink, true);
        label.setGravity(Gravity.START);
        SeekBar bar = new SeekBar(ui.context);
        bar.setMax(40);
        bar.setProgressTintList(ColorStateList.valueOf(ui.accent));
        bar.setThumbTintList(ColorStateList.valueOf(ui.accent));
        bar.setMinimumHeight(ui.dp(48));
        bar.setContentDescription("Допустимый риск");
        Runnable update = () -> label.setText("Допустимый риск  ·  " + settings.limit + " из 40");
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int progress, boolean user) {
                settings.limit = progress;
                update.run();
            }
            public void onStartTrackingTouch(SeekBar b) {}
            public void onStopTrackingTouch(SeekBar b) {}
        });
        choice("Сценарий", risk.labels, risk.keys.indexOf(settings.scenario), i -> {
            settings.scenario = risk.keys.get(i);
            settings.limit = risk.threshold(settings.scenario);
            bar.setProgress(settings.limit);
            update.run();
        });
        bar.setProgress(settings.limit);
        update.run();
        add(label, 18);
        add(bar, 0);
    }
    EditText number(String title, int value) {
        EditText text = new EditText(ui.context);
        text.setInputType(InputType.TYPE_CLASS_NUMBER);
        text.setText(String.valueOf(value));
        text.setTextColor(ui.ink);
        text.setSelectAllOnFocus(true);
        text.setContentDescription(title);
        text.setHint(title);
        text.setHintTextColor(ui.muted);
        text.setBackgroundTintList(ColorStateList.valueOf(ui.accent));
        text.setMinHeight(ui.dp(48));
        return text;
    }
}
