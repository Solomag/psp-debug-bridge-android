package io.github.solomag.pspdb;

import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;
import android.widget.ImageView;
import java.io.IOException;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** A full-size screenshot: shown, then saved to Pictures/pspdb or shared. */
final class Shots {
    private Shots() {
    }

    static void take(MainActivity host, Session session) {
        session.run(c -> c.shot(false), f -> {
            Bitmap b = Bitmap.createBitmap(f.pixels, f.width, f.height, Bitmap.Config.ARGB_8888);
            ImageView v = new ImageView(host);
            v.setImageBitmap(b);
            v.setAdjustViewBounds(true);
            v.setContentDescription(host.getString(R.string.psp_screen));
            int p = Ui.dp(host, 16);
            v.setPadding(p, p, p, 0);
            new AlertDialog.Builder(host).setTitle(R.string.shot).setView(v)
                    .setPositiveButton(R.string.save, (d, w) -> save(host, b, false))
                    .setNeutralButton(R.string.share, (d, w) -> save(host, b, true))
                    .setNegativeButton(R.string.close, null).show();
        }, e -> Ui.error(host, e, session.usb));
    }

    private static void save(MainActivity host, Bitmap b, boolean share) {
        ContentResolver r = host.getContentResolver();
        String name = "psp-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date()) + ".png";
        ContentValues v = new ContentValues();
        v.put(MediaStore.Images.Media.DISPLAY_NAME, name);
        v.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
        v.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/pspdb");
        Uri uri = null;
        try {
            uri = r.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
            if (uri == null) throw new IOException("MediaStore");
            try (OutputStream out = r.openOutputStream(uri)) {
                if (out == null || !b.compress(Bitmap.CompressFormat.PNG, 100, out)) throw new IOException("PNG");
            }
        } catch (IOException | RuntimeException e) {
            if (uri != null) r.delete(uri, null, null);
            Ui.error(host, e, false);
            return;
        }
        if (!share) {
            Ui.toast(host, host.getString(R.string.saved, "Pictures/pspdb/" + name));
            return;
        }
        Intent send = new Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        host.startActivity(Intent.createChooser(send, null));
    }
}
