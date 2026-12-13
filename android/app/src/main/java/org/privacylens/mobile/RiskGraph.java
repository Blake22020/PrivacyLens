package org.privacylens.mobile;

import android.graphics.*;
import android.view.*;
import android.widget.*;
import java.util.ArrayList;
import java.util.function.Consumer;
import org.json.*;

/** One hub per active rule. Repeated kinds share a hub to keep the graph usable on a phone. */
final class RiskGraph extends FrameLayout {
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final ArrayList<ArrayList<View>> links = new ArrayList<>();
    private final Ui ui;
    private final int rows;
    RiskGraph(Ui ui, Document doc, Consumer<Hit> show) {
        super(ui.context);
        this.ui = ui;
        setBackground(ui.shape(ui.page, 20));
        rows = (doc.hits.size() + 1) / 2;
        setMinimumHeight(ui.dp(Math.max(168, rows * 60 + 20)));
        Region masks = Risk.masks(doc.hits);
        for (int i = 0; i < doc.hits.size(); i++) {
            Hit hit = doc.hits.get(i);
            boolean hidden = Risk.covered(masks, hit.box);
            int color = hidden ? ui.accent : ui.ink;
            TextView point = ui.label((i + 1) + " · "
                            + (hit.kind.equals("school")                ? "Учёба"
                                            : hit.kind.equals("secret") ? "Секрет"
                                                                        : hit.label()),
                    13, color, true);
            point.setBackground(ui.shape(hidden ? ui.tone : ui.surface, 18));
            point.setContentDescription(hit.label() + " " + (i + 1) + (hidden ? ", скрыто" : ", видно"));
            point.setOnClickListener(v -> show.accept(hit));
            point.setFocusable(true);
            point.setOnTouchListener(new Drag());
            addView(point);
        }
        for (int i = 0; i < doc.risk.rules.length(); i++) {
            JSONArray types = doc.risk.rules.optJSONObject(i).optJSONArray("types");
            ArrayList<View> members = new ArrayList<>();
            boolean complete = true;
            for (int j = 0; j < types.length(); j++) {
                boolean found = false;
                for (int k = 0; k < doc.hits.size(); k++)
                    if (doc.hits.get(k).kind.equals(types.optString(j))) {
                        members.add(getChildAt(k));
                        found = true;
                    }
                complete &= found;
            }
            if (complete)
                links.add(members);
        }
    }
    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int w = getWidth() * 38 / 100;
        for (int i = 0; i < getChildCount(); i++) {
            int x = i % 2 == 0 ? ui.dp(8) : getWidth() - ui.dp(8) - w;
            int y = (i / 2 * 2 + 1) * getHeight() / (rows * 2) - ui.dp(24);
            View v = getChildAt(i);
            v.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(ui.dp(48), MeasureSpec.EXACTLY));
            v.layout(x, y, x + w, y + ui.dp(48));
        }
    }
    @Override
    protected void dispatchDraw(Canvas c) {
        p.setStrokeWidth(ui.dp(1.5f));
        for (int i = 0; i < links.size(); i++) {
            float x = getWidth() / 2f, y = getHeight() * (i + 1f) / (links.size() + 1);
            p.setColor(ui.muted);
            for (View v : links.get(i))
                c.drawLine(x, y, v.getX() + v.getWidth() / 2f, v.getY() + v.getHeight() / 2f, p);
            p.setColor(ui.accent);
            c.drawCircle(x, y, ui.dp(5), p);
        }
        super.dispatchDraw(c);
    }
    private final class Drag implements OnTouchListener {
        float startX, startY, x, y;
        boolean moving;
        @Override
        public boolean onTouch(View v, MotionEvent e) {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                x = v.getX();
                y = v.getY();
                startX = e.getRawX();
                startY = e.getRawY();
                moving = false;
                getParent().requestDisallowInterceptTouchEvent(true);
            } else if (e.getActionMasked() == MotionEvent.ACTION_MOVE) {
                float dx = e.getRawX() - startX, dy = e.getRawY() - startY;
                moving |= Math.hypot(dx, dy) > ui.dp(6);
                if (moving) {
                    v.setX(Math.max(0, Math.min(getWidth() - v.getWidth(), x + dx)));
                    v.setY(Math.max(0, Math.min(getHeight() - v.getHeight(), y + dy)));
                    invalidate();
                }
            } else {
                getParent().requestDisallowInterceptTouchEvent(false);
                if (!moving && e.getActionMasked() == MotionEvent.ACTION_UP)
                    v.performClick();
            }
            return true;
        }
    }
}
