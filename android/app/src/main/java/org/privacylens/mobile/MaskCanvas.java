package org.privacylens.mobile;

import android.animation.ValueAnimator;
import android.graphics.*;
import android.view.*;
import java.util.ArrayList;

final class MaskCanvas extends View {
    final Bitmap image;
    final ArrayList<Rect> masks;
    final Document doc;
    boolean compare;
    private Rect focus;
    private float split = .5f;
    final ArrayList<Rect> redo = new ArrayList<>();
    private final Paint photo = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path lens = new Path();
    private final RectF displayed = new RectF();
    private final Rect draft = new Rect();
    private final Runnable changed;
    private final Ui ui;
    private float scale, zoom = 1, dx, dy, lastSpan, focusX, focusY;
    private float startX, startY, pointerX, pointerY;
    private boolean drawing, hovering, pinching, original;
    private final ValueAnimator seal = ValueAnimator.ofFloat(0, 1);
    private float pulse = 1;

    MaskCanvas(Ui ui, Document doc, Runnable changed) {
        super(ui.context);
        this.ui = ui;
        this.doc = doc;
        this.image = doc.image;
        masks = doc.manual;
        this.changed = changed;
        seal.setDuration(360);
        seal.setInterpolator(Ui.EASE);
        seal.addUpdateListener(a -> {
            pulse = (float) a.getAnimatedValue();
            invalidate();
        });
        setBackground(ui.shape(ui.surface, 24));
        setClipToOutline(true);
        setPointerIcon(PointerIcon.getSystemIcon(getContext(), PointerIcon.TYPE_CROSSHAIR));
        setContentDescription("Проведите одним пальцем по данным, чтобы закрыть их. Два пальца меняют "
                + "масштаб и положение.");
    }

    boolean zoomed() {
        return zoom > 1.001f;
    }

    @Override
    protected void onDetachedFromWindow() {
        seal.cancel();
        super.onDetachedFromWindow();
    }

    private void confirmMask() {
        if (ValueAnimator.areAnimatorsEnabled())
            seal.start();
    }
    boolean original() {
        return original;
    }
    void showOriginal(boolean show) {
        original = show;
        compare = false;
        focus = null;
        cancelGesture();
        changed.run();
    }
    void compare() {
        showOriginal(true);
        compare = true;
        split = .5f;
        changed.run();
    }
    void focus(Rect box) {
        fit();
        showOriginal(true);
        focus = box;
    }
    void edited() {
        doc.changed();
        changed.run();
        invalidate();
    }

    void step(boolean forward) {
        ArrayList<Rect> from = forward ? redo : masks;
        if (from.isEmpty() || original)
            return;
        (forward ? masks : redo).add(from.remove(from.size() - 1));
        if (forward)
            confirmMask();
        else
            seal.end();
        cancelGesture();
        edited();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        cancelGesture();
        fit();
    }

    void fit() {
        zoom = 1;
        dx = dy = 0;
        position();
        changed.run();
    }

    private float clamp(float x, float min, float max) {
        return Math.max(min, Math.min(x, max));
    }

    private void position() {
        float w = getWidth(), h = getHeight();
        // Keep all four image corners visible inside the rounded workspace at 1x.
        float inset = Math.min(ui.dp(8), Math.min(w, h) / 4);
        scale = zoom * Math.min((w - 2 * inset) / image.getWidth(), (h - 2 * inset) / image.getHeight());
        float halfW = image.getWidth() * scale / 2, halfH = image.getHeight() * scale / 2;
        float limitX = Math.max(0, halfW - w / 2), limitY = Math.max(0, halfH - h / 2);
        dx = clamp(dx, -limitX, limitX);
        dy = clamp(dy, -limitY, limitY);
        float cx = w / 2 + dx, cy = h / 2 + dy;
        displayed.set(cx - halfW, cy - halfH, cx + halfW, cy + halfH);
        invalidate();
    }

    private void render(Canvas c) {
        p.setColor(Color.WHITE);
        c.drawRect(displayed, p);
        c.drawBitmap(image, null, displayed, photo);
        c.save();
        float divider = getWidth() * split;
        if (compare)
            c.clipRect(divider, 0, getWidth(), getHeight());
        c.translate(displayed.left, displayed.top);
        c.scale(scale, scale);
        if (!original || compare)
            doc.layers.draw(c);
        else {
            p.setStyle(Paint.Style.STROKE);
            if (focus != null) {
                p.setStrokeWidth(ui.dp(5) / scale);
                p.setColor(Ui.DARK);
                c.drawRect(focus, p);
                p.setStrokeWidth(ui.dp(3) / scale);
                p.setColor(Ui.MINT);
                c.drawRect(focus, p);
            } else
                for (Hit f : doc.hits)
                    if (f.box != null) {
                        p.setStrokeWidth(ui.dp(4) / scale);
                        p.setColor(Ui.DARK);
                        c.drawRect(f.box, p);
                        p.setStrokeWidth(ui.dp(2) / scale);
                        p.setColor(f.selected ? Ui.MINT : 0xffffbe60);
                        c.drawRect(f.box, p);
                    }
            p.setStyle(Paint.Style.FILL);
        }
        if (drawing && !draft.isEmpty()) {
            p.setColor(0xa0000000);
            c.drawRect(draft, p);
            p.setAntiAlias(true);
            p.setColor(Ui.MINT);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(ui.dp(2) / scale);
            c.drawRect(draft, p);
            p.setStyle(Paint.Style.FILL);
        }
        p.setAntiAlias(true);
        c.restore();
        if (compare) {
            p.setColor(Ui.MINT);
            p.setStrokeWidth(ui.dp(2));
            c.drawLine(divider, 0, divider, getHeight(), p);
            c.drawCircle(divider, getHeight() / 2f, ui.dp(14), p);
            p.setColor(Ui.DARK);
            for (int i = -1; i <= 1; i += 2)
                c.drawLine(divider + i * ui.dp(3), getHeight() / 2f - ui.dp(5), divider + i * ui.dp(3),
                        getHeight() / 2f + ui.dp(5), p);
        }
    }

    @Override
    protected void onDraw(Canvas c) {
        if (scale <= 0)
            return;
        render(c);
        if (pulse < 1 && !original && !masks.isEmpty()) {
            Rect last = masks.get(masks.size() - 1);
            float spread = ui.dp(9) * pulse;
            p.setStyle(Paint.Style.STROKE);
            p.setColor(Ui.MINT);
            p.setAlpha(Math.round(255 * (1 - pulse)));
            p.setStrokeWidth(ui.dp(2));
            c.drawRoundRect(displayed.left + last.left * scale - spread,
                    displayed.top + last.top * scale - spread, displayed.left + last.right * scale + spread,
                    displayed.top + last.bottom * scale + spread, spread, spread, p);
            p.setStyle(Paint.Style.FILL);
            p.setAlpha(255);
        }
        if (drawing || hovering) {
            if (drawing && getHeight() > ui.dp(144) && getWidth() > ui.dp(104)) {
                float radius = ui.dp(43), edge = radius + ui.dp(6);
                float cx = clamp(pointerX, edge, getWidth() - edge);
                float cy = pointerY > ui.dp(122) ? pointerY - ui.dp(74) : pointerY + ui.dp(74);
                cy = clamp(cy, edge, getHeight() - edge);
                if (Math.abs(cy - pointerY) < radius + ui.dp(12))
                    cx = pointerX > getWidth() / 2f ? edge : getWidth() - edge;
                lens.rewind();
                lens.addCircle(cx, cy, radius, Path.Direction.CW);
                c.save();
                c.clipPath(lens);
                c.drawColor(ui.surface);
                c.translate(cx, cy);
                c.scale(2.4f, 2.4f);
                c.translate(-pointerX, -pointerY);
                render(c);
                c.restore();
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(ui.dp(2));
                p.setColor(Ui.MINT);
                c.drawCircle(cx, cy, radius, p);
                p.setStyle(Paint.Style.FILL);
                crosshair(c, cx, cy);
            }
            crosshair(c, pointerX, pointerY);
        }
    }

    private void crosshair(Canvas c, float x, float y) {
        for (int i = 0; i < 2; i++) {
            p.setColor(i == 0 ? Ui.DARK : Ui.MINT);
            p.setStrokeWidth(ui.dp(i == 0 ? 3 : 1.5f));
            float r = ui.dp(10);
            c.drawLine(x - r, y, x + r, y, p);
            c.drawLine(x, y - r, x, y + r, p);
        }
    }

    @Override
    public boolean onHoverEvent(MotionEvent e) {
        pointerX = e.getX();
        pointerY = e.getY();
        hovering = !original && !drawing && e.getActionMasked() != MotionEvent.ACTION_HOVER_EXIT
                && displayed.contains(pointerX, pointerY);
        invalidate();
        return super.onHoverEvent(e);
    }

    private void pinch(MotionEvent e, boolean first) {
        float x = (e.getX(0) + e.getX(1)) / 2, y = (e.getY(0) + e.getY(1)) / 2;
        float span = (float) Math.hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1));
        if (!first && lastSpan > 0) {
            float next = clamp(zoom * span / lastSpan, 1, 8);
            float ratio = next / zoom;
            dx = x - getWidth() / 2f - (focusX - getWidth() / 2f - dx) * ratio;
            dy = y - getHeight() / 2f - (focusY - getHeight() / 2f - dy) * ratio;
            boolean wasZoomed = zoomed();
            zoom = next;
            position();
            if (wasZoomed != zoomed())
                changed.run();
        }
        lastSpan = span;
        focusX = x;
        focusY = y;
    }

    private void cancelGesture() {
        drawing = hovering = pinching = false;
        draft.setEmpty();
        invalidate();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (!isEnabled() || scale <= 0)
            return false;
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_CANCEL) {
            cancelGesture();
            return true;
        }
        if (action == MotionEvent.ACTION_POINTER_DOWN) {
            cancelGesture();
            pinching = true;
            pinch(e, true);
            return true;
        }
        if (action == MotionEvent.ACTION_POINTER_UP) {
            lastSpan = 0;
            return true;
        }
        if (action == MotionEvent.ACTION_DOWN)
            cancelGesture();
        if (pinching) {
            if (action == MotionEvent.ACTION_MOVE && e.getPointerCount() == 2)
                pinch(e, false);
            if (action == MotionEvent.ACTION_UP)
                cancelGesture();
            return true;
        }
        if (compare) {
            split = clamp(e.getX() / getWidth(), .02f, .98f);
            invalidate();
            return true;
        }
        if (original)
            return true;
        pointerX = clamp(e.getX(), displayed.left, displayed.right);
        pointerY = clamp(e.getY(), displayed.top, displayed.bottom);
        float x = clamp((pointerX - displayed.left) / scale, 0, image.getWidth());
        float y = clamp((pointerY - displayed.top) / scale, 0, image.getHeight());
        if (action == MotionEvent.ACTION_DOWN) {
            drawing = displayed.contains(e.getX(), e.getY());
            startX = x;
            startY = y;
        } else if (drawing && (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP)) {
            draft.set((int) Math.floor(Math.min(startX, x)), (int) Math.floor(Math.min(startY, y)),
                    (int) Math.ceil(Math.max(startX, x)), (int) Math.ceil(Math.max(startY, y)));
            if (action == MotionEvent.ACTION_UP) {
                if (Math.abs(x - startX) * scale >= ui.dp(2) && Math.abs(y - startY) * scale >= ui.dp(2)) {
                    masks.add(new Rect(draft));
                    redo.clear();
                    confirmMask();
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    edited();
                }
                cancelGesture();
            }
        }
        invalidate();
        return true;
    }
}
