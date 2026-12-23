package io.github.solomag.pspdb;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.util.SparseArray;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import io.github.solomag.pspdb.proto.PadState;
import java.util.ArrayList;
import java.util.List;

/**
 * The PSP's buttons and stick. One view, so that several fingers work at once and a thumb may slide
 * from one button to the next. Upright it is a pad of its own; wide it lies over the picture.
 */
final class PadView extends View {
    private static final int HOME = 1 << 30;        // not a button of the pad: a command of its own
    private static final int DPAD = PadState.UP | PadState.DOWN | PadState.LEFT | PadState.RIGHT;

    private static final class Key {
        final int mask;
        final String label;
        final RectF box = new RectF();
        final boolean round;

        Key(int mask, String label, boolean round) {
            this.mask = mask;
            this.label = label;
            this.round = round;
        }
    }

    private final PadState pad;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final List<Key> keys = new ArrayList<>();
    private final RectF dpad = new RectF(), stick = new RectF();
    /** What each finger holds; a finger that started on nothing, or before a break, has no entry. */
    private final SparseArray<Integer> fingers = new SparseArray<>();
    private int stickFinger = -1;
    private float stickX, stickY;
    private int held;
    private boolean over;

    PadView(Context context, PadState pad) {
        super(context);
        this.pad = pad;
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeCap(Paint.Cap.ROUND);
        line.setStrokeJoin(Paint.Join.ROUND);
        text.setTextAlign(Paint.Align.CENTER);
        text.setFakeBoldText(true);
        keys.add(new Key(PadState.L, "L", false));
        keys.add(new Key(PadState.R, "R", false));
        keys.add(new Key(PadState.TRIANGLE, "", true));
        keys.add(new Key(PadState.CIRCLE, "", true));
        keys.add(new Key(PadState.CROSS, "", true));
        keys.add(new Key(PadState.SQUARE, "", true));
        keys.add(new Key(PadState.SELECT, "SELECT", false));
        keys.add(new Key(HOME, "HOME", false));
        keys.add(new Key(PadState.START, "START", false));
        keys.add(new Key(PadState.VOL_DOWN, "VOL \u2212", false));
        keys.add(new Key(PadState.VOL_UP, "VOL +", false));
        setContentDescription(context.getString(R.string.psp_buttons));
    }

    /** Wide: over the picture, half transparent. */
    void setOver(boolean over) {
        this.over = over;
        place(getWidth(), getHeight());
        invalidate();
    }

    // ---------------------------------------------------------------- places

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        letGo();
        place(w, h);
    }

    private void place(int w, int h) {
        if (w == 0 || h == 0) return;
        if (over) placeOver(w, h);
        else placeUpright(w, h);
        line.setStrokeWidth(Ui.dp(this, 2.5f));
        // a thumb sliding off the edge is not the system's back gesture (it honours 200 dp of each edge)
        Rect left = new Rect(), right = new Rect();
        dpad.roundOut(left);
        left.left = 0;
        new RectF(key(PadState.CIRCLE).box.left, key(PadState.TRIANGLE).box.top, w, key(PadState.CROSS).box.bottom).roundOut(right);
        setSystemGestureExclusionRects(List.of(left, right));
    }

    private Key key(int mask) {
        for (Key k : keys) if (k.mask == mask) return k;
        throw new IllegalArgumentException();
    }

    private void box(int mask, float cx, float cy, float w, float h) {
        key(mask).box.set(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2);
    }

    private void symbols(float cx, float cy, float size) {
        float r = size * 0.19f, d = size / 2 - r;
        box(PadState.TRIANGLE, cx, cy - d, 2 * r, 2 * r);
        box(PadState.CROSS, cx, cy + d, 2 * r, 2 * r);
        box(PadState.SQUARE, cx - d, cy, 2 * r, 2 * r);
        box(PadState.CIRCLE, cx + d, cy, 2 * r, 2 * r);
    }

    private static void square(RectF r, float cx, float cy, float size) {
        r.set(cx - size / 2, cy - size / 2, cx + size / 2, cy + size / 2);
    }

    private void placeUpright(int w, int h) {
        float u = Ui.dp(this, 1), gap = 12 * u;
        // L/R 44, cross and symbols, stick, two rows of 40; shrinks on a short screen
        float big = Math.min(Math.min(w * 0.44f, 190 * u), (h - 5 * gap - 124 * u) * 0.58f);
        float small = big * 0.72f;
        float y = gap;
        box(PadState.L, gap + 50 * u, y + 22 * u, 100 * u, 44 * u);
        box(PadState.R, w - gap - 50 * u, y + 22 * u, 100 * u, 44 * u);
        y += 44 * u + gap;
        square(dpad, gap + big / 2, y + big / 2, big);
        symbols(w - gap - big / 2, y + big / 2, big);
        y += big + gap;
        square(stick, gap + big / 2, y + small / 2, small);
        float bx = w - gap - big / 2;
        box(PadState.VOL_DOWN, bx - 42 * u, y + small / 2, 76 * u, 40 * u);
        box(PadState.VOL_UP, bx + 42 * u, y + small / 2, 76 * u, 40 * u);
        y += small + gap;
        row(w / 2f, y + 20 * u, u);
    }

    private void placeOver(int w, int h) {
        float u = Ui.dp(this, 1), gap = 12 * u;
        float big = Math.min(170 * u, h * 0.42f), small = big * 0.72f;
        box(PadState.L, gap + 50 * u, gap + 20 * u, 100 * u, 40 * u);
        box(PadState.R, w - gap - 50 * u, gap + 20 * u, 100 * u, 40 * u);
        float y = 2 * gap + 40 * u + big / 2;
        square(dpad, gap + big / 2, y, big);
        symbols(w - gap - big / 2, y, big);
        square(stick, gap + big / 2, h - gap - small / 2, small);
        box(PadState.VOL_DOWN, w - gap - big / 2 - 42 * u, h - gap - 20 * u, 76 * u, 40 * u);
        box(PadState.VOL_UP, w - gap - big / 2 + 42 * u, h - gap - 20 * u, 76 * u, 40 * u);
        row(w / 2f, h - gap - 20 * u, u);
    }

    private void row(float cx, float cy, float u) {
        box(PadState.SELECT, cx - 100 * u, cy, 92 * u, 40 * u);
        box(HOME, cx, cy, 92 * u, 40 * u);
        box(PadState.START, cx + 100 * u, cy, 92 * u, 40 * u);
    }

    // ---------------------------------------------------------------- fingers

    private int hit(float x, float y) {
        float slop = Ui.dp(this, 6);
        for (Key k : keys) {
            RectF b = k.box;
            if (k.round) {
                float r = b.width() / 2 + slop;
                if (Math.hypot(x - b.centerX(), y - b.centerY()) <= r) return k.mask;
            } else if (x >= b.left - slop && x <= b.right + slop && y >= b.top - slop && y <= b.bottom + slop) {
                return k.mask;
            }
        }
        float dx = x - dpad.centerX(), dy = y - dpad.centerY(), r = dpad.width() / 2;
        double far = Math.hypot(dx, dy);
        if (far <= r + slop && far >= r * 0.18f) {
            // eight directions: a diagonal is within 22.5 degrees of it
            int m = 0;
            if (Math.abs(dx) > far * 0.3827) m |= dx > 0 ? PadState.RIGHT : PadState.LEFT;
            if (Math.abs(dy) > far * 0.3827) m |= dy > 0 ? PadState.DOWN : PadState.UP;
            return m;
        }
        return 0;
    }

    @SuppressLint("ClickableViewAccessibility")     // a game pad: no click to perform
    @Override public boolean onTouchEvent(MotionEvent e) {
        int i = e.getActionIndex(), id = e.getPointerId(i);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                float x = e.getX(i), y = e.getY(i);
                int m = hit(x, y);
                if (m == 0 && stickFinger < 0 && stick.contains(x, y)) {
                    stickFinger = id;
                    moveStick(x, y);
                } else if (m == HOME) {
                    pad.pressHome();
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                } else if (m != 0) {
                    fingers.put(id, m);
                }
                break;
            }
            case MotionEvent.ACTION_MOVE:
                for (int p = 0; p < e.getPointerCount(); p++) {
                    int pid = e.getPointerId(p);
                    if (pid == stickFinger) moveStick(e.getX(p), e.getY(p));
                    else if (fingers.indexOfKey(pid) >= 0) fingers.put(pid, hit(e.getX(p), e.getY(p)) & ~HOME);
                }
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP:
                fingers.remove(id);
                if (id == stickFinger) centreStick();
                break;
            case MotionEvent.ACTION_CANCEL:
                letGo();
                return true;
        }
        update();
        return true;
    }

    private void moveStick(float x, float y) {
        float r = stick.width() / 2, dx = (x - stick.centerX()) / r, dy = (y - stick.centerY()) / r;
        float far = (float) Math.hypot(dx, dy);
        if (far > 1) {
            dx /= far;
            dy /= far;
        }
        stickX = dx;
        stickY = dy;
        pad.stick(far < 0.12f ? 0 : dx, far < 0.12f ? 0 : dy);
    }

    private void centreStick() {
        stickFinger = -1;
        stickX = stickY = 0;
        pad.stick(0, 0);
    }

    private void update() {
        int now = 0;
        for (int i = 0; i < fingers.size(); i++) now |= fingers.valueAt(i);
        if ((now & ~held) != 0) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        if (now != held) pad.buttons(now);
        held = now;
        invalidate();
    }

    /** Forgets every finger; one still down counts only after it was lifted. */
    void letGo() {
        fingers.clear();
        centreStick();
        held = 0;
        pad.buttons(0);
        invalidate();
    }

    @Override public void onWindowFocusChanged(boolean has) {
        super.onWindowFocusChanged(has);
        if (!has) letGo();
    }

    // ---------------------------------------------------------------- drawing

    @Override protected void onDraw(Canvas c) {
        float u = Ui.dp(this, 1);
        for (Key k : keys) {
            boolean down = k.mask != HOME && (held & k.mask) != 0;
            float r = k.round ? k.box.width() / 2 : 10 * u;
            plate(c, k.box, r, down);
            if (k.round) {
                symbol(c, k, down);
            } else {
                text.setColor(getContext().getColor(R.color.text));
                text.setTextSize((k.label.length() == 1 ? 18 : 13) * u);
                c.drawText(k.label, k.box.centerX(), k.box.centerY() - (text.ascent() + text.descent()) / 2, text);
            }
        }
        cross(c, u);
        plate(c, stick, stick.width() / 2, false);
        float knob = stick.width() * 0.26f, reach = stick.width() / 2 - knob * 0.6f;
        fill.setColor(getContext().getColor(stickFinger >= 0 ? R.color.accent : R.color.muted));
        fill.setAlpha(over ? 170 : 255);
        c.drawCircle(stick.centerX() + stickX * reach, stick.centerY() + stickY * reach, knob, fill);
    }

    private void plate(Canvas c, RectF b, float r, boolean down) {
        fill.setColor(getContext().getColor(down ? R.color.line : R.color.surface));
        fill.setAlpha(over ? (down ? 220 : 110) : 255);
        c.drawRoundRect(b, r, r, fill);
        line.setColor(getContext().getColor(down ? R.color.accent : R.color.line));
        line.setAlpha(over ? 190 : 255);
        float w = line.getStrokeWidth();
        line.setStrokeWidth(w / 2);
        c.drawRoundRect(b, r, r, line);
        line.setStrokeWidth(w);
    }

    private void cross(Canvas c, float u) {
        float t = dpad.width() * 0.34f, cx = dpad.centerX(), cy = dpad.centerY();
        int[] dirs = {PadState.UP, PadState.RIGHT, PadState.DOWN, PadState.LEFT};
        RectF arm = new RectF();
        for (int i = 0; i < 4; i++) {
            c.save();
            c.rotate(90 * i, cx, cy);
            arm.set(cx - t / 2, dpad.top, cx + t / 2, cy - t * 0.42f);
            boolean down = (held & DPAD & dirs[i]) != 0;
            plate(c, arm, 9 * u, down);
            float a = t * 0.16f, ay = arm.centerY();
            path.rewind();
            path.moveTo(cx - a, ay + a / 2);
            path.lineTo(cx, ay - a / 2);
            path.lineTo(cx + a, ay + a / 2);
            line.setColor(getContext().getColor(down ? R.color.accent : R.color.text));
            c.drawPath(path, line);
            c.restore();
        }
    }

    private void symbol(Canvas c, Key k, boolean down) {
        float x = k.box.centerX(), y = k.box.centerY(), s = k.box.width() * 0.2f;
        int color = k.mask == PadState.TRIANGLE ? R.color.triangle : k.mask == PadState.CIRCLE ? R.color.circle
                : k.mask == PadState.CROSS ? R.color.cross : R.color.square;
        line.setColor(getContext().getColor(color));
        path.rewind();
        if (k.mask == PadState.TRIANGLE) {
            path.moveTo(x, y - s * 1.15f);
            path.lineTo(x + s * 1.1f, y + s * 0.8f);
            path.lineTo(x - s * 1.1f, y + s * 0.8f);
            path.close();
        } else if (k.mask == PadState.CIRCLE) {
            path.addCircle(x, y, s * 1.05f, Path.Direction.CW);
        } else if (k.mask == PadState.CROSS) {
            path.moveTo(x - s, y - s);
            path.lineTo(x + s, y + s);
            path.moveTo(x + s, y - s);
            path.lineTo(x - s, y + s);
        } else {
            path.addRect(x - s, y - s, x + s, y + s, Path.Direction.CW);
        }
        c.drawPath(path, line);
    }
}
