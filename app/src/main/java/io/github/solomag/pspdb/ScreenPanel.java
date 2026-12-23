package io.github.solomag.pspdb;

import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import io.github.solomag.pspdb.proto.Frame;
import java.io.IOException;
import java.util.Locale;

/** The live picture and the pad. */
final class ScreenPanel implements Panel, Session.Live {
    private final MainActivity host;
    private final Session session;
    private final FrameView frame;
    private final PadView pad;
    private final LinearLayout bar;
    private final TextView fps, sharp, full;
    private final Layout root;
    private boolean half = true, wide, open;

    ScreenPanel(MainActivity host, Session session) {
        this.host = host;
        this.session = session;
        frame = new FrameView(host);
        pad = new PadView(host, session.pad);
        bar = Ui.row(host);
        fps = Ui.text(host, "", 13, R.color.muted);
        fps.setMinWidth(Ui.dp(host, 64));
        sharp = Ui.button(host, R.string.sharp, this::toggleSharp);
        full = Ui.button(host, R.string.full, () -> host.setWide(!wide));
        TextView shot = Ui.button(host, R.string.shot, () -> Shots.take(host, session));
        bar.addView(fps);
        for (TextView b : new TextView[]{sharp, shot, full}) {
            b.setTextSize(13);
            b.setMinHeight(Ui.dp(host, 40));
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            p.leftMargin = Ui.dp(host, 8);
            bar.addView(b, p);
        }
        root = new Layout();
        root.addView(frame);
        root.addView(pad);
        root.addView(bar);
    }

    /** Upright: picture, bar, pad one under another. Wide: the picture fills, the pad and the bar lie over it. */
    private final class Layout extends ViewGroup {
        Layout() {
            super(host);
        }

        @Override protected void onMeasure(int ws, int hs) {
            int w = MeasureSpec.getSize(ws), h = MeasureSpec.getSize(hs);
            setMeasuredDimension(w, h);
            bar.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(h, MeasureSpec.AT_MOST));
            boolean over = w > h;
            int fh = over ? h : Math.min(w * 272 / 480, h / 2);
            exact(frame, w, fh);
            exact(pad, w, over ? h : Math.max(0, h - fh - bar.getMeasuredHeight() - Ui.dp(host, 16)));
            pad.setOver(over);
        }

        private void exact(View v, int w, int h) {
            v.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
        }

        @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int w = r - l, h = b - t, x = (w - bar.getMeasuredWidth()) / 2, gap = Ui.dp(host, 8);
            frame.layout(0, 0, w, frame.getMeasuredHeight());
            int by = w > h ? gap : frame.getMeasuredHeight() + gap;
            bar.layout(x, by, x + bar.getMeasuredWidth(), by + bar.getMeasuredHeight());
            int py = w > h ? 0 : h - pad.getMeasuredHeight();
            pad.layout(0, py, w, py + pad.getMeasuredHeight());
        }
    }

    @Override public View view() {
        return root;
    }

    @Override public void open() {
        open = true;
        host.keepScreenOn(true);
        frame.say(host.getString(R.string.picture_wait));
        session.startLive(half, this);
    }

    @Override public void shut() {
        if (!open) return;
        open = false;
        pad.letGo();
        session.stopLive();
        host.keepScreenOn(false);
    }

    @Override public boolean back() {
        if (!wide) return false;
        host.setWide(false);
        return true;
    }

    void wide(boolean now) {
        wide = now;
        full.setText(now ? R.string.full_end : R.string.full);
        bar.setAlpha(now ? 0.75f : 1);
    }

    private void toggleSharp() {
        half = !half;
        sharp.setText(half ? R.string.sharp : R.string.fast);
        if (open) session.startLive(half, this);
        pad.letGo();
    }

    @Override public void connected() {
        pad.letGo();
    }

    @Override public void frame(Frame f, float rate) {
        frame.show(f);
        fps.setText(rate > 0 ? String.format(Locale.ROOT, "%.1f fps", rate) : "");
    }

    @Override public void refused(IOException error) {
        fps.setText("");
        frame.say(Ui.explain(host, error, session.usb) + "\n\n" + host.getString(R.string.picture_again));
    }

    @Override public void broken(IOException error) {
        pad.letGo();
        fps.setText("");
        frame.say(Ui.explain(host, error, session.usb) + "\n\n" + host.getString(R.string.picture_again));
    }
}
