package io.github.solomag.pspdb;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import io.github.solomag.pspdb.proto.PspClient;
import io.github.solomag.pspdb.proto.ToolException;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** The fourth tab: saves, plugins, memory scan, button recording. */
final class ToolsPanel implements Panel {
    /** Codes of the system's file picker; the files tab has the small ones. */
    static final int EXPORT = 11, PLUGIN = 12, MIRROR = 13;

    /** One tool's screen. */
    interface Tool {
        View view();

        /** Shown and in the foreground; reads from the PSP what it has not got yet. */
        void open();

        /** The back key: true when the tool used it. */
        default boolean back() {
            return false;
        }

        default void picked(int code, Uri uri) {
        }
    }

    final MainActivity host;
    final Session session;
    private final FrameLayout root;
    private final View home;
    private final Tool[] tools = new Tool[4];
    private int shown = -1;
    private Busy running;
    private int pickedCode;             // a chosen file waiting for the job in progress to end
    private Uri pickedUri;

    ToolsPanel(MainActivity host, Session session) {
        this.host = host;
        this.session = session;
        root = new FrameLayout(host);
        LinearLayout col = Ui.column(host);
        int pad = Ui.dp(host, 16);
        col.setPadding(pad, pad, pad, pad);
        int[] names = {R.string.saves, R.string.plugins, R.string.scan, R.string.recording};
        int[] about = {R.string.saves_about, R.string.plugins_about, R.string.scan_about, R.string.recording_about};
        for (int i = 0; i < names.length; i++) {
            int which = i;
            col.addView(Ui.button(host, names[i], () -> show(which)), Ui.wide(host, i == 0 ? 0 : 20));
            col.addView(Ui.text(host, host.getString(about[i]), 14, R.color.muted), Ui.wide(host, 6));
        }
        ScrollView s = new ScrollView(host);
        s.addView(col);
        home = s;
        root.addView(home);
    }

    private void show(int which) {
        shown = which;
        root.removeAllViews();
        if (which < 0) {
            root.addView(home);
            return;
        }
        root.addView(tool(which).view());
        tool(which).open();
    }

    private Tool tool(int which) {
        if (tools[which] == null)
            tools[which] = which == 0 ? new SavesView(this) : which == 1 ? new PluginsView(this)
                    : which == 2 ? new ScanView(this) : new RecordView(this);
        return tools[which];
    }

    @Override public View view() {
        return root;
    }

    @Override public void open() {
        if (shown >= 0) tools[shown].open();
    }

    @Override public void shut() {
    }

    @Override public boolean back() {
        if (shown < 0) return false;
        if (!tools[shown].back()) show(-1);
        return true;
    }

    void picked(int code, Intent data) {
        if (data == null || data.getData() == null) return;
        if (running != null) {      // the screen reloads on the way back from the picker
            pickedCode = code;
            pickedUri = data.getData();
        } else {
            tool(code == PLUGIN ? 1 : 0).picked(code, data.getData());
        }
    }

    private void afterJob() {
        Uri uri = pickedUri;
        if (uri == null || running != null) return;
        pickedUri = null;
        tool(pickedCode == PLUGIN ? 1 : 0).picked(pickedCode, uri);
    }

    void pick(Intent i, int code) {
        try {
            host.startActivityForResult(i.addCategory(Intent.CATEGORY_OPENABLE), code);
        } catch (ActivityNotFoundException e) {
            Ui.toast(host, host.getString(R.string.no_picker));
        }
    }

    /** A folder of the app's own on the phone's storage. */
    File folder(String name) {
        File f = host.getExternalFilesDir(name);
        return f != null ? f : new File(host.getFilesDir(), name);
    }

    // ---------------------------------------------------------------- work on the connection

    interface Job<T> {
        T run(PspClient client, Busy busy) throws IOException;
    }

    /** The dialog over a job: what is being done, and a way to stop where stopping is harmless. */
    final class Busy {
        private final AlertDialog dialog;
        private final TextView text;
        private final ProgressBar bar;
        private final int cut;
        private long shownAt;
        volatile boolean cancelled;

        private Busy(int title, boolean cancellable, int cut) {
            this.cut = cut;
            LinearLayout col = Ui.column(host);
            int p = Ui.dp(host, 24);
            col.setPadding(p, Ui.dp(host, 12), p, Ui.dp(host, 12));
            text = Ui.text(host, host.getString(R.string.preparing), 15, R.color.text);
            col.addView(text);
            bar = new ProgressBar(host, null, android.R.attr.progressBarStyleHorizontal);
            bar.setMax(1000);
            bar.setIndeterminate(true);
            col.addView(bar, Ui.wide(host, 12));
            AlertDialog.Builder b = new AlertDialog.Builder(host).setTitle(title).setView(col).setCancelable(false);
            if (cancellable) b.setNegativeButton(R.string.cancel, null);
            dialog = b.show();
            if (cancellable)
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v -> {
                    cancelled = true;
                    v.setEnabled(false);
                    text.setText(R.string.cancelling);
                });
            host.keepScreenOn(true);
            running = this;
        }

        void say(String what) {
            session.post(() -> {
                if (!cancelled) text.setText(what);
            });
        }

        /** For reading memory; false once cancelled. */
        boolean progress(long done, long total) {
            long now = System.nanoTime();
            if (total > 0 && (now - shownAt > 200_000_000L || done == total)) {
                shownAt = now;
                session.post(() -> {
                    if (cancelled) return;
                    bar.setIndeterminate(false);
                    bar.setProgress((int) (done * 1000 / total));
                    text.setText(host.getString(R.string.progress, host.getString(R.string.reading), Ui.size(host, done), Ui.size(host, total)));
                });
            }
            return !cancelled;
        }

        private void close() {
            if (running != this) return;
            running = null;
            dialog.dismiss();
            host.keepScreenOn(false);
        }
    }

    /**
     * Runs a job under the dialog. cut: what to tell if the session ends in the middle, 0 for nothing.
     * failed may be null.
     */
    <T> void job(int title, boolean cancellable, int cut, Job<T> job, Session.Done<T> done, Runnable failed) {
        if (running != null || !host.isCurrent(session)) return;
        Busy busy = new Busy(title, cancellable, cut);
        session.run(c -> job.run(c, busy), r -> {
            busy.close();
            done.on(r);
            afterJob();
        }, e -> {
            busy.close();
            boolean cancelled = e instanceof ToolException && ((ToolException) e).code == ToolException.Code.CANCELLED;
            if (e instanceof ToolException && ((ToolException) e).code == ToolException.Code.SCAN_GAME_CHANGED)
                ((ScanView) tools[2]).gameChanged();
            else if (!cancelled) Ui.error(host, e, session.usb);
            if (failed != null) failed.run();
            afterJob();
        });
    }

    /** The session is over: nobody will report the end of a job. Returns what to tell about one cut off. */
    String ended() {
        if (pickedUri != null) FilesPanel.orphan(host, pickedCode, new Intent().setData(pickedUri));
        pickedUri = null;
        Busy b = running;
        if (b == null) return null;
        b.close();
        return b.cut != 0 ? host.getString(b.cut) : null;
    }

    // ---------------------------------------------------------------- pieces of the screens

    /** A line of a list. */
    static final class Item {
        final CharSequence title, sub;
        final Runnable tap;
        int color = R.color.text;

        Item(CharSequence title, CharSequence sub, Runnable tap) {
            this.title = title;
            this.sub = sub;
            this.tap = tap;
        }
    }

    /** The layout every tool has: a way back, buttons, a note, a list. */
    final class Screen {
        final LinearLayout root = Ui.column(host);
        final LinearLayout top = Ui.column(host);
        private final TextView note;
        private final List<Item> items = new ArrayList<>();
        private final BaseAdapter rows = new BaseAdapter() {
            @Override public int getCount() {
                return items.size();
            }

            @Override public Object getItem(int i) {
                return items.get(i);
            }

            @Override public long getItemId(int i) {
                return i;
            }

            @Override public View getView(int i, View old, ViewGroup parent) {
                LinearLayout r = (LinearLayout) old;
                if (r == null) {
                    r = Ui.column(host);
                    r.setPadding(Ui.dp(host, 16), Ui.dp(host, 8), Ui.dp(host, 16), Ui.dp(host, 8));
                    r.setMinimumHeight(Ui.dp(host, 56));
                    TextView t = Ui.text(host, "", 16, R.color.text);
                    t.setMaxLines(2);
                    t.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                    r.addView(t);
                    r.addView(Ui.text(host, "", 13, R.color.muted));
                }
                Item x = items.get(i);
                TextView t = (TextView) r.getChildAt(0), s = (TextView) r.getChildAt(1);
                t.setText(x.title);
                t.setTextColor(host.getColor(x.color));
                s.setText(x.sub);
                s.setVisibility(x.sub.length() == 0 ? View.GONE : View.VISIBLE);
                return r;
            }
        };

        Screen(int title) {
            int pad = Ui.dp(host, 16);
            TextView head = Ui.text(host, "\u2039  " + host.getString(title), 18, R.color.accent);
            head.setPadding(pad, pad, pad, Ui.dp(host, 8));
            head.setContentDescription(host.getString(R.string.back_to_tools));
            head.setOnClickListener(v -> show(-1));
            root.addView(head);
            top.setPadding(pad, 0, pad, 0);
            root.addView(top);
            note = Ui.text(host, "", 14, R.color.muted);
            note.setPadding(pad, Ui.dp(host, 6), pad, Ui.dp(host, 6));
            note.setVisibility(View.GONE);
            root.addView(note);
            ListView list = new ListView(host);
            list.setAdapter(rows);
            list.setDivider(null);
            list.setOnItemClickListener((a, v, i, id) -> {
                Runnable tap = items.get(i).tap;
                if (tap != null) tap.run();
            });
            root.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        }

        /** Buttons of equal width in one row under the title. */
        TextView[] buttons(int[] labels, Runnable... clicks) {
            LinearLayout bar = Ui.row(host);
            bar.setBaselineAligned(false);
            TextView[] out = new TextView[labels.length];
            for (int i = 0; i < labels.length; i++) {
                out[i] = Ui.button(host, labels[i], clicks[i]);
                out[i].setTextSize(13);
                out[i].setPadding(Ui.dp(host, 4), 0, Ui.dp(host, 4), 0);
                LinearLayout.LayoutParams p = Ui.share(host, i == 0 ? 0 : 8);
                p.height = ViewGroup.LayoutParams.MATCH_PARENT;
                bar.addView(out[i], p);
            }
            top.addView(bar, Ui.wide(host, 4));
            return out;
        }

        void note(CharSequence text, boolean warning) {
            note.setText(text);
            note.setTextColor(host.getColor(warning ? R.color.danger : R.color.muted));
            note.setVisibility(text.length() == 0 ? View.GONE : View.VISIBLE);
        }

        void set(List<Item> now) {
            items.clear();
            items.addAll(now);
            rows.notifyDataSetChanged();
        }
    }

    /** A list of things to do with one entry. */
    void menu(CharSequence title, List<Integer> what, java.util.function.IntConsumer chosen) {
        String[] names = new String[what.size()];
        for (int i = 0; i < names.length; i++) names[i] = host.getString(what.get(i));
        new AlertDialog.Builder(host).setTitle(title).setItems(names, (d, i) -> chosen.accept(what.get(i)))
                .setNegativeButton(R.string.cancel, null).show();
    }

    void tell(int title, CharSequence text) {
        new AlertDialog.Builder(host).setTitle(title).setMessage(text).setPositiveButton(R.string.ok, null).show();
    }
}
