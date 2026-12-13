package org.privacylens.mobile;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.view.*;
import android.view.animation.PathInterpolator;
import android.widget.*;

final class Ui {
    enum Icon {
        BRAND,
        LIGHT,
        DARK,
        DEMO,
        PHOTO,
        PLAY,
        LOCK,
        BACK,
        UNDO,
        REDO,
        SAVE,
        EYE,
        FIT,
        CHECK,
        CLOSE,
        TUNE,
        STATS,
        LIST,
        SPLIT
    }
    static final int MINT = 0xff7befcb, DARK = 0xff092d24;
    static final PathInterpolator EASE = new PathInterpolator(.2f, 0, 0, 1);
    final Context context;
    final boolean light;
    final int page, surface, ink, muted, accent, onAccent, tone, line;
    final float density;

    Ui(Context context, boolean light) {
        this.context = context;
        this.light = light;
        density = context.getResources().getDisplayMetrics().density;
        page = light ? 0xfff3f7f6 : 0xff111315;
        surface = light ? 0xffe6edec : 0xff1c1f23;
        ink = light ? 0xff162125 : 0xfff5f7f8;
        muted = light ? 0xff495d60 : 0xffb3bec2;
        accent = light ? 0xff006953 : MINT;
        onAccent = light ? Color.WHITE : DARK;
        tone = light ? 0xffc7f1e4 : 0xff203d36;
        line = light ? 0xffc7d4d1 : 0xff343a3e;
    }

    int dp(float v) {
        return Math.round(v * density);
    }

    LinearLayout group(int orientation) {
        LinearLayout l = new LinearLayout(context);
        l.setOrientation(orientation);
        l.setGravity(Gravity.CENTER);
        return l;
    }

    TextView label(String text, int sp, int color, boolean medium) {
        TextView t = new TextView(context);
        style(t, text, sp, color, medium);
        return t;
    }

    private void style(TextView t, String text, int sp, int color, boolean medium) {
        t.setGravity(Gravity.CENTER);
        t.setText(text);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        t.setTypeface(Typeface.create(medium ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        t.setLetterSpacing(sp >= 22 ? -.032f : 0);
    }

    GradientDrawable shape(int color, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radius));
        return g;
    }

    void mark(TextView t, Icon icon, int size, int color) {
        Glyph glyph = new Glyph(icon, color);
        if (t instanceof Button && t.length() > 0)
            glyph.centerWith = t;
        glyph.setBounds(0, 0, dp(size), dp(size));
        t.setCompoundDrawablePadding(dp(9));
        t.setCompoundDrawables(glyph, null, null, null);
    }

    Button control(String title, Icon icon, Runnable action) {
        Button b = button("", icon, surface, ink, action);
        b.setContentDescription(title);
        b.setTooltipText(title);
        return b;
    }

    Button button(String text, Icon icon, int fill, int color, Runnable action) {
        boolean compact = text.isEmpty();
        Button b = new Button(context) {
            @Override
            public void setPressed(boolean pressed) {
                super.setPressed(pressed);
                if (isAttachedToWindow() && ValueAnimator.areAnimatorsEnabled()) {
                    float scale = pressed ? .94f : 1;
                    animate()
                            .scaleX(scale)
                            .scaleY(scale)
                            .setDuration(pressed ? 85 : 260)
                            .setInterpolator(EASE)
                            .start();
                }
            }
            @Override
            public void setEnabled(boolean enabled) {
                super.setEnabled(enabled);
                setAlpha(enabled ? 1 : .42f);
            }
        };
        b.setAllCaps(false);
        b.setStateListAnimator(null);
        b.setMinWidth(0);
        b.setMinimumWidth(dp(48));
        b.setMinHeight(dp(compact ? 48 : 56));
        b.setMinimumHeight(dp(48));
        style(b, text, 16, color, true);
        int[] focus = {android.R.attr.state_focused};
        int[] hover = {android.R.attr.state_hovered};
        StateListDrawable bg = new StateListDrawable();
        GradientDrawable ring = shape(fill, 32);
        ring.setStroke(dp(2), color);
        bg.addState(focus, ring);
        bg.addState(hover,
                shape(Color.valueOf(color).luminance() > .5f ? blend(fill, Color.WHITE)
                                                             : blend(fill, Color.BLACK),
                        32));
        bg.addState(new int[0], shape(fill, 32));
        b.setBackground(new RippleDrawable(
                ColorStateList.valueOf((color & 0xffffff) | 0x36000000), bg, shape(Color.WHITE, 32)));
        b.setPadding(dp(compact ? 12 : 16), dp(10), dp(compact ? 12 : 16), dp(10));
        mark(b, icon, compact ? 24 : 22, color);
        if (compact)
            b.setCompoundDrawablePadding(0);
        b.setOnClickListener(v -> action.run());
        return b;
    }

    private int blend(int base, int over) {
        return Color.rgb((Color.red(base) * 7 + Color.red(over)) / 8,
                (Color.green(base) * 7 + Color.green(over)) / 8,
                (Color.blue(base) * 7 + Color.blue(over)) / 8);
    }

    static final class Glyph extends Drawable {
        private TextView centerWith;
        final Icon icon;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Path path = new Path();

        Glyph(Icon icon, int color) {
            this.icon = icon;
            p.setColor(color);
            p.setStrokeWidth(1.9f);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
        }

        private void line(Canvas c, float... xy) {
            path.rewind();
            path.moveTo(xy[0], xy[1]);
            for (int i = 2; i < xy.length; i += 2) path.lineTo(xy[i], xy[i + 1]);
            c.drawPath(path, p);
        }

        @Override
        public void draw(Canvas c) {
            c.save();
            if (centerWith != null && centerWith.getLayout() != null && centerWith.getLineCount() == 1) {
                // TextView centers the text in the space left after its compound drawable.
                float unused = centerWith.getWidth() - centerWith.getCompoundPaddingLeft()
                        - centerWith.getCompoundPaddingRight() - centerWith.getLayout().getLineWidth(0);
                c.translate(Math.max(0, unused / 2), 0);
            }
            c.translate(getBounds().left, getBounds().top);
            c.scale(getBounds().width() / 24f, getBounds().height() / 24f);
            p.setStyle(Paint.Style.STROKE);
            path.rewind();
            switch (icon) {
                case BRAND:
                    p.setStyle(Paint.Style.FILL);
                    path.moveTo(12, 1);
                    path.quadTo(17, 4, 22, 5);
                    path.lineTo(22, 11);
                    path.quadTo(22, 18, 12, 23);
                    path.quadTo(2, 18, 2, 11);
                    path.lineTo(2, 5);
                    path.close();
                    path.moveTo(5, 11);
                    path.quadTo(12, 3, 19, 11);
                    path.quadTo(12, 19, 5, 11);
                    path.setFillType(Path.FillType.EVEN_ODD);
                    c.drawPath(path, p);
                    c.drawCircle(12, 11, 2.4f, p);
                    break;
                case LIGHT:
                    c.drawCircle(12, 12, 4, p);
                    for (int i = 0; i < 8; i++) {
                        c.drawLine(12, 2, 12, 4, p);
                        c.rotate(45, 12, 12);
                    }
                    break;
                case DARK:
                    path.moveTo(21, 14);
                    path.cubicTo(18, 25, 2, 23, 3, 11);
                    path.quadTo(4, 4, 11, 3);
                    path.cubicTo(7, 10, 14, 17, 21, 14);
                    c.drawPath(path, p);
                    break;
                case DEMO:
                    c.drawCircle(12, 12, 9, p);
                    line(c, 10, 10, 10, 9, 12, 8, 14, 9, 14, 11, 12, 13, 12, 14);
                    c.drawPoint(12, 17, p);
                    break;
                case PHOTO:
                    c.drawRoundRect(3, 3, 21, 21, 4, 4, p);
                    c.drawCircle(8.5f, 8.5f, 1.3f, p);
                    line(c, 4, 18, 9, 13, 12, 16, 16, 11, 21, 16);
                    break;
                case PLAY:
                    c.drawCircle(12, 12, 9, p);
                    p.setStyle(Paint.Style.FILL);
                    line(c, 10, 7.5f, 17, 12, 10, 16.5f);
                    break;
                case LOCK:
                    c.drawRoundRect(5, 10, 19, 21, 3, 3, p);
                    path.moveTo(8, 10);
                    path.lineTo(8, 7);
                    path.cubicTo(8, 1, 16, 1, 16, 7);
                    path.lineTo(16, 10);
                    c.drawPath(path, p);
                    c.drawLine(12, 15, 12, 16.5f, p);
                    break;
                case BACK:
                    line(c, 11, 5, 4, 12, 11, 19);
                    c.drawLine(4, 12, 20, 12, p);
                    break;
                case REDO:
                case UNDO:
                    if (icon == Icon.REDO)
                        c.scale(-1, 1, 12, 12);
                    line(c, 9, 5, 4, 10, 9, 15);
                    path.rewind();
                    path.moveTo(4, 10);
                    path.lineTo(13, 10);
                    path.quadTo(21, 10, 21, 18);
                    c.drawPath(path, p);
                    break;
                case SAVE:
                    line(c, 4, 16, 4, 20, 20, 20, 20, 16);
                    line(c, 7, 10, 12, 15, 17, 10);
                    c.drawLine(12, 15, 12, 3, p);
                    break;
                case EYE:
                    path.moveTo(2, 12);
                    path.cubicTo(7, 3, 17, 3, 22, 12);
                    path.cubicTo(17, 21, 7, 21, 2, 12);
                    c.drawPath(path, p);
                    c.drawCircle(12, 12, 3, p);
                    break;
                case FIT:
                    for (int i = 0; i < 4; i++) {
                        line(c, 4, 9, 4, 4, 9, 4);
                        c.rotate(90, 12, 12);
                    }
                    break;
                case CLOSE:
                    c.drawLine(6, 6, 18, 18, p);
                    c.drawLine(6, 18, 18, 6, p);
                    break;
                case TUNE:
                    for (int i = 0; i < 3; i++) {
                        float y = 6 + i * 6, x = i == 1 ? 15 : 9;
                        c.drawLine(3, y, x - 2, y, p);
                        c.drawLine(x + 2, y, 21, y, p);
                        c.drawCircle(x, y, 2, p);
                    }
                    break;
                case STATS:
                    line(c, 4, 4, 4, 20, 21, 20);
                    c.drawLine(9, 15, 9, 10, p);
                    c.drawLine(14, 15, 14, 4, p);
                    c.drawLine(19, 15, 19, 8, p);
                    break;
                case LIST:
                    for (int y = 6; y <= 18; y += 6) {
                        c.drawLine(8, y, 21, y, p);
                        c.drawPoint(3, y, p);
                    }
                    break;
                case SPLIT:
                    c.drawRoundRect(3, 5, 21, 19, 3, 3, p);
                    c.drawLine(12, 2, 12, 22, p);
                    break;
                case CHECK:
                    line(c, 4, 12, 10, 18, 20, 6);
                    break;
            }
            c.restore();
        }
        @Override
        public void setAlpha(int alpha) {
            p.setAlpha(alpha);
        }
        @Override
        public void setColorFilter(ColorFilter f) {
            p.setColorFilter(f);
        }
        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
