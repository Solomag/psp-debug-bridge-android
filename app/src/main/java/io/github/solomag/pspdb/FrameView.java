package io.github.solomag.pspdb;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.view.View;
import io.github.solomag.pspdb.proto.Frame;

/** The PSP's screen, as large as fits; over it a message while there is no fresh picture. */
final class FrameView extends View {
    private final Paint smooth = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Rect target = new Rect();
    private Bitmap bitmap;
    private String message;

    FrameView(Context context) {
        super(context);
        text.setColor(context.getColor(R.color.text));
        text.setTextSize(Ui.sp(this, 15));
        setContentDescription(context.getString(R.string.psp_screen));
    }

    void show(Frame f) {
        if (bitmap == null || bitmap.getWidth() != f.width || bitmap.getHeight() != f.height)
            bitmap = Bitmap.createBitmap(f.width, f.height, Bitmap.Config.ARGB_8888);
        bitmap.setPixels(f.pixels, 0, f.width, 0, 0, f.width, f.height);
        message = null;
        invalidate();
    }

    void say(String what) {
        message = what;
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        canvas.drawColor(0xFF000000);
        int w = getWidth(), h = getHeight();
        if (bitmap != null) {
            float k = Math.min(w / 480f, h / 272f);
            int bw = Math.round(480 * k), bh = Math.round(272 * k);
            target.set((w - bw) / 2, (h - bh) / 2, (w + bw) / 2, (h + bh) / 2);
            canvas.drawBitmap(bitmap, null, target, smooth);
        }
        if (message != null) {
            canvas.drawColor(0xB0000000);
            int room = Math.min(w - (int) Ui.dp(this, 32), (int) Ui.dp(this, 420));
            if (room <= 0) return;
            StaticLayout l = StaticLayout.Builder.obtain(message, 0, message.length(), text, room)
                    .setAlignment(Layout.Alignment.ALIGN_CENTER).build();
            canvas.save();
            canvas.translate((w - room) / 2f, Math.max(0, (h - l.getHeight()) / 2f));
            l.draw(canvas);
            canvas.restore();
        }
    }
}
