package org.privacylens.mobile;

import android.animation.ValueAnimator;
import android.graphics.*;
import android.view.*;
import android.view.animation.LinearInterpolator;
import java.io.IOException;
import java.io.InputStream;

/** The same photo stack as the desktop editor, with a gesture demo on first use. */
final class IntroView extends View {
    private final Ui ui;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint pixels = new Paint();
    private final Path badge = new Path(), clip = new Path();
    private final RectF box = new RectF();
    private final Bitmap left, right, center, mosaic;
    private final Ui.Glyph lock = new Ui.Glyph(Ui.Icon.LOCK, Ui.DARK);
    private final ValueAnimator motion;
    private final boolean lesson;
    private float time, scale, cursorX = 184, cursorY = 108;
    private boolean tracking, dragging;
    private float downX, downY;

    IntroView(Ui ui, boolean lesson) {
        super(ui.context);
        this.ui = ui;
        this.lesson = lesson;
        left = photo("640");
        right = photo("507");
        center = photo("809");
        mosaic = Bitmap.createScaledBitmap(center, 24, 16, true);
        lock.setBounds(-16, -16, 16, 16);
        p.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        for (int i = 0; i < 240; i++) {
            double a = i * Math.PI / 120;
            double radius = 30 + 1.65 * Math.cos(12 * a);
            float x = (float) (radius * Math.cos(a)), y = (float) (radius * Math.sin(a));
            if (i == 0)
                badge.moveTo(x, y);
            else
                badge.lineTo(x, y);
        }
        badge.close();
        time = lesson ? 1 : .6f;
        motion = ValueAnimator.ofFloat(0, time);
        motion.setDuration(lesson ? 3800 : 850);
        motion.setInterpolator(new LinearInterpolator());
        motion.addUpdateListener(a -> {
            time = (float) a.getAnimatedValue();
            invalidate();
        });
        setContentDescription(lesson ? "Приложение находит и закрывает личные данные. Нажмите для повтора."
                                     : "Провести по фотографии, чтобы увидеть эффект мозаики. Нажмите для "
                                + "показа инструкции.");
    }

    private Bitmap photo(String id) {
        try (InputStream in = getContext().getAssets().open("photo-" + id + ".webp")) {
            return BitmapFactory.decodeStream(in);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        replay();
    }
    void replay() {
        if (ValueAnimator.areAnimatorsEnabled())
            motion.start();
        else {
            time = 1;
            invalidate();
        }
    }
    @Override
    protected void onDetachedFromWindow() {
        motion.cancel();
        super.onDetachedFromWindow();
    }

    private float ease(float start, float length) {
        return Ui.EASE.getInterpolation(Math.max(0, Math.min(1, (time - start) / length)));
    }

    @Override
    protected void onDraw(Canvas c) {
        scale = Math.min(getWidth() / 340f, getHeight() / 230f);
        c.translate(getWidth() * .5f - 170 * scale, getHeight() * .5f - 115 * scale);
        c.scale(scale, scale);
        p.setColor(ui.line);
        for (int x = 10; x <= 330; x += 20)
            for (int y = 15; y <= 215; y += 20) c.drawCircle(x, y, 1, p);
        float fan = ease(0, lesson ? .21f : .52f);
        print(c, left, 170 - 76 * fan, 122 + 12 * fan, 144, -14 * fan);
        print(c, right, 170 + 76 * fan, 122 + 12 * fan, 144, 14 * fan);
        print(c, center, 170, 104, 210, 0);
        if (lesson)
            drawLesson(c);
        else {
            float x = cursorX, y = cursorY;
            if (!tracking)
                x -= 42 * (1 - ease(.05f, .43f));
            box.set(x - 30, y - 29, x + 30, y + 29);
            c.save();
            c.clipRect(box);
            box.set(65, 34, 275, 174);
            c.drawBitmap(mosaic, null, box, pixels);
            c.restore();
            brackets(c, x - 31, y - 30, x + 31, y + 30);
        }
        float pop = ease(lesson ? .69f : .22f, lesson ? .19f : .33f);
        if (pop > 0) {
            c.save();
            c.translate(264, 168);
            float size = pop + .15f * (float) Math.sin(pop * Math.PI);
            c.scale(size, size);
            c.rotate(24 * (pop - 1));
            p.setColor(Ui.MINT);
            c.drawPath(badge, p);
            lock.draw(c);
            c.restore();
        }
    }

    private void print(Canvas c, Bitmap image, float x, float y, float width, float angle) {
        c.save();
        c.rotate(angle, x, y);
        box.set(x - width / 2 - 4, y - width / 3 - 4, x + width / 2 + 4, y + width / 3 + 4);
        p.setColor(ui.light ? Color.WHITE : 0xff434b4e);
        c.drawRoundRect(box, 20, 20, p);
        box.inset(4, 4);
        clip.rewind();
        clip.addRoundRect(box, 16, 16, Path.Direction.CW);
        c.clipPath(clip);
        c.drawBitmap(image, null, box, p);
        c.restore();
    }

    private void drawLesson(Canvas c) {
        float draw = ease(.37f, .34f);
        float x = 119 + 136 * draw, y = 90 + 37 * draw;
        p.setColor(0xfff6faf8);
        c.drawRoundRect(74, 78, 266, 139, 18, 18, p);
        p.setColor(0xffb3f1de);
        c.drawCircle(97, 108, 16, p);
        p.setColor(0xff16614e);
        c.drawCircle(97, 104, 4.5f, p);
        c.drawRoundRect(89, 110, 105, 117, 6, 6, p);
        p.setTextSize(17);
        p.setTextAlign(Paint.Align.CENTER);
        p.setColor(0xff182220);
        c.drawText("Вера Ветрова", 187, 115, p);
        if (draw > 0) {
            p.setColor(Color.BLACK);
            c.drawRect(119, 90, x, y, p);
            if (draw > .45f)
                brackets(c, 118, 89, x + 1, y + 1);
        }
        float touch = ease(.19f, .12f) - ease(.71f, .08f);
        if (touch > 0) {
            p.setColor(0x6641e5b7);
            c.drawCircle(x, y, 19 * touch, p);
            p.setColor(Ui.DARK);
            c.drawCircle(x, y, 10 * touch, p);
            p.setColor(Ui.MINT);
            c.drawCircle(x, y, 8 * touch, p);
        }
    }

    private void brackets(Canvas c, float l, float t, float r, float b) {
        p.setStrokeWidth(3);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setColor(Ui.MINT);
        for (int i = 0; i < 4; i++) {
            float x = i % 2 == 0 ? l : r, y = i < 2 ? t : b;
            c.drawLine(x, y, x + (x == l ? 10 : -10), y, p);
            c.drawLine(x, y, x, y + (y == t ? 10 : -10), p);
        }
    }

    private void track(MotionEvent e) {
        if (lesson || !ValueAnimator.areAnimatorsEnabled() || scale == 0)
            return;
        tracking = true;
        cursorX = Math.max(100, Math.min(240, 170 + (e.getX() - getWidth() * .5f) / scale));
        cursorY = Math.max(68, Math.min(140, 115 + (e.getY() - getHeight() * .5f) / scale));
        invalidate();
    }

    @Override
    public boolean onHoverEvent(MotionEvent e) {
        if (e.getActionMasked() != MotionEvent.ACTION_HOVER_EXIT)
            track(e);
        return super.onHoverEvent(e);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (!lesson) {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                downX = e.getX();
                downY = e.getY();
                dragging = false;
            } else if (e.getActionMasked() == MotionEvent.ACTION_MOVE
                    && Math.hypot(e.getX() - downX, e.getY() - downY) > ui.dp(8)) {
                dragging = true;
                track(e);
            } else if (dragging && e.getActionMasked() == MotionEvent.ACTION_UP) {
                setPressed(false);
                cancelLongPress();
                return true;
            }
        }
        return super.onTouchEvent(e);
    }
}
