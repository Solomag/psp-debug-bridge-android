package io.github.solomag.pspdb;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.format.Formatter;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import io.github.solomag.pspdb.proto.PspClient;
import io.github.solomag.pspdb.proto.PspException;
import io.github.solomag.pspdb.proto.ToolException;
import java.util.function.Consumer;

/** Small pieces every screen uses. */
final class Ui {
    private Ui() {
    }

    static float dp(View v, float n) {
        return n * v.getResources().getDisplayMetrics().density;
    }

    static int dp(Context c, int n) {
        return Math.round(n * c.getResources().getDisplayMetrics().density);
    }

    static float sp(View v, float n) {
        return n * v.getResources().getDisplayMetrics().density * v.getResources().getConfiguration().fontScale;
    }

    static TextView text(Context c, CharSequence s, int size, int color) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(c.getColor(color));
        return t;
    }

    static TextView button(Context c, int label, Runnable click) {
        return button(c, label, false, click);
    }

    static TextView button(Context c, int label, boolean primary, Runnable click) {
        TextView b = text(c, c.getString(label), 15, primary ? R.color.ground : R.color.text);
        b.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(c, 14), dp(c, 8), dp(c, 14), dp(c, 8));
        b.setMinHeight(dp(c, 48));
        b.setBackground(tappable(c, primary ? R.color.accent : R.color.surface, primary ? 0 : R.color.line));
        b.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View v, android.view.accessibility.AccessibilityNodeInfo i) {
                super.onInitializeAccessibilityNodeInfo(v, i);
                i.setClassName("android.widget.Button");
            }
        });
        b.setOnClickListener(v -> click.run());
        return b;
    }

    static RippleDrawable tappable(Context c, int fill, int border) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(c.getColor(fill));
        shape.setCornerRadius(dp(c, 10));
        if (border != 0) shape.setStroke(dp(c, 1), c.getColor(border));
        return new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), shape, null);
    }

    static LinearLayout column(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    static LinearLayout.LayoutParams wide(Context c, int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(c, top);
        return p;
    }

    /** An equal share of a row. */
    static LinearLayout.LayoutParams share(Context c, int left) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        p.leftMargin = dp(c, left);
        return p;
    }

    static String size(Context c, long bytes) {
        return Formatter.formatShortFileSize(c, bytes);
    }

    static void toast(Context c, CharSequence s) {
        Toast.makeText(c, s, Toast.LENGTH_LONG).show();
    }

    static void confirm(Context c, CharSequence title, CharSequence text, int yes, boolean danger, Runnable then) {
        AlertDialog d = new AlertDialog.Builder(c).setTitle(title).setMessage(text)
                .setPositiveButton(yes, (x, w) -> then.run()).setNegativeButton(R.string.cancel, null).show();
        if (danger) d.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(c.getColor(R.color.danger));
    }

    static void error(Context c, Throwable e, boolean usb) {
        new AlertDialog.Builder(c).setTitle(R.string.failed).setMessage(explain(c, e, usb)).setPositiveButton(R.string.ok, null).show();
    }

    static void ask(Context c, int title, int hint, int yes, Consumer<String> then) {
        android.widget.EditText in = new android.widget.EditText(c);
        in.setHint(hint);
        in.setSingleLine();
        android.widget.FrameLayout f = new android.widget.FrameLayout(c);
        f.setPadding(dp(c, 20), dp(c, 8), dp(c, 20), 0);
        f.addView(in);
        AlertDialog d = new AlertDialog.Builder(c).setTitle(title).setView(f)
                .setPositiveButton(yes, (x, w) -> then.accept(in.getText().toString())).setNegativeButton(R.string.cancel, null).create();
        d.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        d.show();
        in.requestFocus();
    }

    /** A long monospaced text with a way to take it along; a log opens at its end. */
    static void longText(Context c, int title, String text, boolean atEnd) {
        TextView t = text(c, text, 12, R.color.text);
        t.setTypeface(Typeface.MONOSPACE);
        t.setTextIsSelectable(true);
        t.setPadding(dp(c, 20), dp(c, 8), dp(c, 20), dp(c, 8));
        ScrollView s = new ScrollView(c);
        s.addView(t);
        new AlertDialog.Builder(c).setTitle(title).setView(s).setPositiveButton(R.string.close, null)
                .setNeutralButton(R.string.copy, (d, w) -> {
                    c.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("pspdb", text));
                    toast(c, c.getString(R.string.copied));
                }).show();
        if (atEnd) s.post(() -> s.scrollTo(0, t.getHeight()));
    }

    private static String tool(Context c, ToolException e, boolean usb) {
        int id;
        switch (e.code) {
            case OLD_PLUGIN: id = R.string.t_old; break;
            case NOT_XMB: id = R.string.t_not_xmb; break;
            case PATH_TOO_LONG: id = R.string.e_path; break;
            case BAD_NAME: id = R.string.t_bad_name; break;
            case NOT_FOUND: id = R.string.e_no_file; break;
            case CANCELLED: id = R.string.e_cancelled; break;
            case LOCAL_IO: id = R.string.e_local; break;
            case PSP_FILE: id = R.string.t_psp_file; break;
            case SAVE_DAMAGED: id = R.string.t_save_damaged; break;
            case SAVE_CHANGED: id = R.string.t_save_changed; break;
            case SAVE_NOT_SENT: id = R.string.t_save_not_sent; break;
            case RESTORE_CUT: id = R.string.t_restore_cut; break;
            case VERIFY: id = R.string.t_verify; break;
            case PLUGIN_PENDING: id = R.string.t_pending; break;
            case PLUGIN_LIST_NOT_WRITTEN: id = R.string.t_list_not_written; break;
            case PLUGIN_NOT_PRX: id = R.string.t_not_prx; break;
            case PLUGIN_DUPLICATE: id = R.string.t_duplicate; break;
            case PLUGIN_OURS: id = R.string.t_ours; break;
            case PLUGIN_NO_PSPDB: id = R.string.t_no_pspdb; break;
            case PLUGIN_NO_PREVIOUS: id = R.string.t_no_previous; break;
            case PLUGIN_BAD_PATH: id = R.string.t_bad_path; break;
            case SCAN_VALUE: id = R.string.t_value; break;
            case SCAN_REFUSED: id = R.string.t_memory; break;
            case SCAN_NO_MEMORY: id = R.string.t_no_memory; break;
            case PHONE_NO_MEMORY: id = R.string.t_phone_memory; break;
            case SCAN_GAME_CHANGED: id = R.string.t_game_changed; break;
            case SCAN_NOT_FROZEN: id = R.string.t_not_frozen; break;
            case SCAN_FROZEN_FULL: id = R.string.t_frozen_full; break;
            case CHEAT_NO_GAME: id = R.string.t_no_game; break;
            case CHEAT_BACKUP: id = R.string.t_cheat_backup; break;
            case MACRO_BUSY: id = R.string.t_macro_busy; break;
            case MACRO_EMPTY: id = R.string.t_macro_empty; break;
            case MACRO_TOO_LONG: id = R.string.t_macro_long; break;
            default: id = R.string.t_macro_bad; break;
        }
        String text = c.getString(id, e.arg);
        return e.getCause() == null ? text : text + "\n\n" + explain(c, e.getCause(), usb);
    }

    static String explain(Context c, Throwable e, boolean usb) {
        if (e instanceof ToolException) return tool(c, (ToolException) e, usb);
        if (!(e instanceof PspException)) return c.getString(R.string.e_other, String.valueOf(e.getMessage()));
        PspException p = (PspException) e;
        switch (p.kind) {
            case BAD_ADDRESS: return c.getString(R.string.e_address);
            case UNKNOWN_NAME: return c.getString(R.string.e_name);
            case SHORT_FILE: return c.getString(R.string.e_short);
            case NO_NETWORK: return c.getString(R.string.e_network);
            case REFUSED: return c.getString(R.string.e_refused);
            case UNREACHABLE: return c.getString(R.string.e_unreachable);
            case NO_ANSWER: return c.getString(usb ? R.string.e_usb_silent : R.string.e_silent);
            case NOT_PSPDB: return c.getString(R.string.e_stranger);
            case OLD_PLUGIN: return c.getString(R.string.e_old);
            case PASSWORD_NEEDED: return c.getString(R.string.e_password_needed);
            case PASSWORD_WRONG: return c.getString(R.string.e_password_wrong);
            case LINK_LOST: return c.getString(usb ? R.string.e_usb_lost : R.string.e_lost);
            case TIMEOUT: return c.getString(R.string.e_timeout);
            case CANCELLED: return c.getString(R.string.e_cancelled);
            case BUSY: return c.getString(R.string.e_busy);
            case STORAGE: return c.getString(R.string.e_storage);
            case PROTECTED: return c.getString(R.string.e_protected);
            case PATH_TOO_LONG: return c.getString(R.string.e_path);
            case LOCAL_IO: return c.getString(R.string.e_local, String.valueOf(p.getMessage()));
            case USB_NOT_FOUND: return c.getString(R.string.e_usb_none);
            case USB_PERMISSION: return c.getString(R.string.e_usb_permission);
            case USB_OPEN: return c.getString(R.string.e_usb_open);
            default:
                if (p.code == PspClient.NO_SUCH_FILE) return c.getString(R.string.e_no_file);
                if (p.code == PspClient.FILE_TOO_BIG) return c.getString(R.string.e_too_big);
                if (p.code == -4) return c.getString(R.string.e_write);
                return c.getString(R.string.e_remote, p.getMessage());
        }
    }
}
