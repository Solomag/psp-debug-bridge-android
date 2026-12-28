package io.github.solomag.pspdb;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;
import io.github.solomag.pspdb.proto.DirEntry;
import io.github.solomag.pspdb.proto.PspClient;
import io.github.solomag.pspdb.proto.PspException;
import io.github.solomag.pspdb.proto.PspFiles;
import io.github.solomag.pspdb.proto.PspText;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/** The Memory Stick: look around, download, upload, delete. */
final class FilesPanel implements Panel {
    private static final int DOWNLOAD = 1, UPLOAD = 2;
    private static final String ROOT = "ms0:/";

    private final MainActivity host;
    private final Session session;
    private final LinearLayout root;
    private final TextView where, note;
    private final ListView list;
    private final Rows rows = new Rows();
    private List<DirEntry> entries = new ArrayList<>();
    private String dir = ROOT;
    /** The PSP's drives once known; a PSP Go has two, and "up" at the top of one leads to the other. */
    private volatile String[] drives;
    private String cameFrom;
    private int turn;
    private String downloading;         // the PSP file the user is choosing a place for
    private String uploadDir;
    private Progress running;

    FilesPanel(MainActivity host, Session session) {
        this.host = host;
        this.session = session;
        root = Ui.column(host);
        int pad = Ui.dp(host, 16);
        where = Ui.text(host, dir, 17, R.color.text);
        where.setSingleLine();
        where.setEllipsize(TextUtils.TruncateAt.START);
        where.setPadding(pad, pad, pad, 0);
        root.addView(where);
        LinearLayout bar = Ui.row(host);
        bar.setBaselineAligned(false);
        bar.setPadding(pad, Ui.dp(host, 12), pad, Ui.dp(host, 8));
        TextView[] buttons = {Ui.button(host, R.string.up, this::up), Ui.button(host, R.string.refresh, () -> load(dir)),
                Ui.button(host, R.string.upload, this::pickUpload), Ui.button(host, R.string.new_folder, this::newFolder)};
        for (int i = 0; i < buttons.length; i++) {
            buttons[i].setTextSize(13);
            buttons[i].setPadding(Ui.dp(host, 4), 0, Ui.dp(host, 4), 0);
            LinearLayout.LayoutParams p = Ui.share(host, i == 0 ? 0 : 8);
            p.height = ViewGroup.LayoutParams.MATCH_PARENT;
            bar.addView(buttons[i], p);
        }
        root.addView(bar);
        note = Ui.text(host, "", 14, R.color.muted);
        note.setPadding(pad, Ui.dp(host, 4), pad, Ui.dp(host, 4));
        root.addView(note);
        list = new ListView(host);
        list.setAdapter(rows);
        list.setDivider(null);
        list.setOnItemClickListener((a, v, i, id) -> tap(entries.get(i)));
        root.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
    }

    private final class Rows extends BaseAdapter {
        @Override public int getCount() {
            return entries.size();
        }

        @Override public Object getItem(int i) {
            return entries.get(i);
        }

        @Override public long getItemId(int i) {
            return i;
        }

        @Override public View getView(int i, View old, ViewGroup parent) {
            LinearLayout r = (LinearLayout) old;
            if (r == null) {
                r = Ui.row(host);
                r.setPadding(Ui.dp(host, 16), 0, Ui.dp(host, 4), 0);
                r.setMinimumHeight(Ui.dp(host, 56));
                LinearLayout col = Ui.column(host);
                TextView name = Ui.text(host, "", 16, R.color.text);
                name.setMaxLines(2);
                name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                col.addView(name);
                col.addView(Ui.text(host, "", 13, R.color.muted));
                r.addView(col, Ui.share(host, 0));
                TextView more = Ui.text(host, "\u22EE", 22, R.color.muted);
                more.setGravity(Gravity.CENTER);
                more.setFocusable(false);
                r.addView(more, new LinearLayout.LayoutParams(Ui.dp(host, 48), Ui.dp(host, 56)));
            }
            DirEntry e = entries.get(i);
            LinearLayout col = (LinearLayout) r.getChildAt(0);
            TextView name = (TextView) col.getChildAt(0);
            name.setText(e.dir ? e.name + "/" : e.name);
            name.setTextColor(host.getColor(e.badName ? R.color.muted : e.dir ? R.color.accent : R.color.text));
            TextView size = (TextView) col.getChildAt(1);
            size.setText(e.dir ? "" : Ui.size(host, e.size));
            size.setVisibility(e.dir ? View.GONE : View.VISIBLE);
            View more = r.getChildAt(1);
            more.setContentDescription(host.getString(R.string.actions_for, e.name));
            more.setOnClickListener(v -> actions(e));
            more.setFocusable(false);
            return r;
        }
    }

    @Override public View view() {
        return root;
    }

    @Override public void open() {
        load(dir);
    }

    @Override public void shut() {
        turn++;
    }

    @Override public boolean back() {
        if (dir.endsWith(":/")) return false;
        up();
        return true;
    }

    private void up() {
        if (dir.endsWith(":/")) {
            String[] d = drives;
            if (d != null && d.length > 1) load((dir.startsWith(d[0]) ? d[1] : d[0]) + "/");
            return;
        }
        cameFrom = dir.substring(dir.lastIndexOf('/') + 1);
        load(PspText.parent(dir));
    }

    private void load(String first) {
        int mine = ++turn;
        say(host.getString(R.string.reading), false);
        String[] went = {first};
        session.run(c -> {
            if (drives == null) {
                drives = c.drives();
                if (first.equals(ROOT)) went[0] = drives[0] + "/";     // the first look: where the plugin lives
            }
            List<DirEntry> l = c.list(went[0]);
            l.sort((a, b) -> a.dir != b.dir ? (a.dir ? -1 : 1) : a.name.compareToIgnoreCase(b.name));
            return l;
        }, l -> {
            if (mine != turn) return;
            String to = went[0];
            boolean moved = !dir.equals(to);
            dir = to;
            entries = l;
            where.setText(dir);
            say(l.isEmpty() ? host.getString(R.string.empty) : "", false);
            rows.notifyDataSetChanged();
            if (!moved) return;
            int at = 0;
            for (int i = 0; i < l.size(); i++) if (l.get(i).name.equals(cameFrom)) at = i;
            cameFrom = null;
            list.setSelection(at);
        }, e -> {
            if (mine != turn) return;
            cameFrom = null;
            say(Ui.explain(host, e, session.usb), true);
        });
    }

    private void say(String text, boolean error) {
        note.setText(text);
        note.setTextColor(host.getColor(error ? R.color.danger : R.color.muted));
        note.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
    }

    /** The session is over: nobody will report the end of a transfer any more. Returns what to tell about one cut off. */
    String ended() {
        Progress p = running;
        if (p == null) return null;
        p.close();
        return p.cut != 0 ? host.getString(p.cut, p.name) : null;
    }

    // ---------------------------------------------------------------- one entry

    private void tap(DirEntry e) {
        if (e.dir && !e.badName) load(PspText.child(dir, e.name));
        else actions(e);
    }

    private void actions(DirEntry e) {
        if (e.badName) {
            Ui.toast(host, host.getString(R.string.bad_name));
            return;
        }
        String path = PspText.child(dir, e.name);
        List<Integer> what = new ArrayList<>();
        if (!e.dir) {
            if (PspText.isRunnable(path)) what.add(R.string.run);
            what.add(R.string.download);
        }
        what.add(R.string.delete);
        String[] names = new String[what.size()];
        for (int i = 0; i < names.length; i++) names[i] = host.getString(what.get(i));
        new AlertDialog.Builder(host).setTitle(e.name).setItems(names, (d, i) -> {
            int w = what.get(i);
            if (w == R.string.run) Launch.run(host, path);
            else if (w == R.string.download && e.size > Integer.MAX_VALUE)      // not to be asked for at all
                Ui.error(host, new PspException(PspException.Kind.REMOTE, "", PspClient.FILE_TOO_BIG, null), session.usb);
            else if (w == R.string.download) pickDownload(path, e.name);
            else delete(path, e.dir);
        }).setNegativeButton(R.string.cancel, null).show();
    }

    private void delete(String path, boolean folder) {
        Ui.confirm(host, host.getString(folder ? R.string.delete_folder_q : R.string.delete_q),
                path + "\n\n" + host.getString(folder ? R.string.delete_folder_text : R.string.delete_text), R.string.delete, true,
                () -> session.run(c -> {
                    c.delete(path);
                    return null;
                }, r -> {
                    Ui.toast(host, host.getString(R.string.deleted));
                    load(dir);
                }, e -> {
                    if (folder && e instanceof PspException && ((PspException) e).kind == PspException.Kind.REMOTE)
                        new AlertDialog.Builder(host).setTitle(R.string.failed).setMessage(host.getString(R.string.e_folder, e.getMessage()))
                                .setPositiveButton(R.string.ok, null).show();
                    else Ui.error(host, e, session.usb);
                    load(dir);
                }));
    }

    private void newFolder() {
        String in = dir;
        Ui.ask(host, R.string.new_folder, R.string.folder_name, R.string.create, typed -> {
            String name = PspText.safeName(typed);
            if (name.isEmpty()) return;
            session.run(c -> {
                c.mkdir(PspText.child(in, name));
                return null;
            }, r -> load(dir), e -> Ui.error(host, e, session.usb));
        });
    }

    // ---------------------------------------------------------------- the system's file picker

    private void pickDownload(String path, String name) {
        downloading = path;
        pick(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE, name), DOWNLOAD);
    }

    private void pickUpload() {
        uploadDir = dir;
        pick(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), UPLOAD);
    }

    private void pick(Intent i, int code) {
        try {
            host.startActivityForResult(i.addCategory(Intent.CATEGORY_OPENABLE), code);
        } catch (ActivityNotFoundException e) {
            Ui.toast(host, host.getString(R.string.no_picker));
        }
    }

    void picked(int code, Intent data) {
        if (data == null) return;
        if (code == DOWNLOAD) {
            if (downloading != null && data.getData() != null) download(downloading, data.getData());
            else orphan(host, code, data);
            downloading = null;
        } else if (code == UPLOAD && uploadDir != null) {
            List<Uri> uris = new ArrayList<>();
            ClipData many = data.getClipData();
            for (int i = 0; many != null && i < many.getItemCount(); i++) uris.add(many.getItemAt(i).getUri());
            if (many == null && data.getData() != null) uris.add(data.getData());
            if (!uris.isEmpty()) plan(uploadDir, uris);
        }
    }

    /** The connection went away while the user was choosing a place: the empty file made there goes too. */
    static void orphan(Context c, int code, Intent data) {
        ContentResolver r = c.getContentResolver();
        Uri to = data.getData();
        if ((code == DOWNLOAD || code == ToolsPanel.EXPORT) && to != null) new Thread(() -> {
            if (realSize(r, to) == 0) discard(r, to);
        }).start();
        Ui.toast(c, c.getString(R.string.connect_again));
    }

    static void discard(ContentResolver r, Uri uri) {
        try {
            DocumentsContract.deleteDocument(r, uri);
        } catch (IOException | RuntimeException ignored) {
            // the place does not allow it; the message about the failure stays true
        }
    }

    /** -1 when the provider does not say. */
    private static long sizeOf(ContentResolver r, Uri uri) {
        try (Cursor q = r.query(uri, new String[]{OpenableColumns.SIZE}, null, null, null)) {
            return q != null && q.moveToFirst() && !q.isNull(0) ? q.getLong(0) : -1;
        } catch (RuntimeException e) {
            return -1;
        }
    }

    // ---------------------------------------------------------------- progress

    private final class Progress implements PspClient.Progress {
        private final AlertDialog dialog;
        private final TextView text;
        private final ProgressBar bar;
        private long shownAt;
        private volatile String name = "";
        volatile boolean cancelled;
        volatile int cut;       // what to tell if the session ends right now, 0 for nothing

        Progress(int title) {
            LinearLayout col = Ui.column(host);
            int p = Ui.dp(host, 24);
            col.setPadding(p, Ui.dp(host, 12), p, 0);
            text = Ui.text(host, host.getString(R.string.preparing), 15, R.color.text);
            col.addView(text);
            bar = new ProgressBar(host, null, android.R.attr.progressBarStyleHorizontal);
            bar.setMax(1000);
            bar.setIndeterminate(true);
            col.addView(bar, Ui.wide(host, 12));
            dialog = new AlertDialog.Builder(host).setTitle(title).setView(col).setCancelable(false)
                    .setNegativeButton(R.string.cancel, null).show();
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v -> {
                cancelled = true;
                v.setEnabled(false);
                text.setText(R.string.cancelling);
                session.breakLink();
            });
            host.keepScreenOn(true);
            running = this;
        }

        void file(String what) {
            name = what;
            shownAt = 0;
        }

        @Override public boolean on(long done, long total) {
            long now = System.nanoTime();
            if (now - shownAt > 200_000_000L || done == total) {
                shownAt = now;
                String n = name;
                session.post(() -> {
                    if (cancelled) return;
                    bar.setIndeterminate(false);
                    bar.setProgress(total > 0 ? (int) (done * 1000 / total) : 1000);
                    text.setText(host.getString(R.string.progress, n, Ui.size(host, done), Ui.size(host, total)));
                });
            }
            return !cancelled;
        }

        void close() {
            if (running != this) return;
            running = null;
            dialog.dismiss();
            host.keepScreenOn(false);
        }
    }

    /** What a cancelled transfer fails with depends on where it stood; for the user it is a cancellation. */
    private static IOException real(Progress p, IOException e) {
        return p.cancelled ? new PspException(PspException.Kind.CANCELLED, "cancelled", e) : e;
    }

    // ---------------------------------------------------------------- transfers

    /** Opens, and so empties, the chosen file only when the first byte is there. */
    private static final class Late extends OutputStream {
        private final ContentResolver r;
        private final Uri uri;
        private final Runnable opening;
        private OutputStream out;

        Late(ContentResolver r, Uri uri, Runnable opening) {
            this.r = r;
            this.uri = uri;
            this.opening = opening;
        }

        boolean opened() {
            return out != null;
        }

        void open() throws IOException {
            if (out != null) return;
            opening.run();
            out = r.openOutputStream(uri, "wt");
            if (out == null) throw new PspException(PspException.Kind.LOCAL_IO, "no stream");
        }

        @Override public void write(int b) throws IOException {
            open();
            out.write(b);
        }

        @Override public void write(byte[] b, int off, int len) throws IOException {
            open();
            out.write(b, off, len);
        }

        @Override public void close() throws IOException {
            if (out != null) out.close();
        }
    }

    private void download(String path, Uri to) {
        Progress p = new Progress(R.string.download);
        p.file(path.substring(path.lastIndexOf('/') + 1));
        ContentResolver r = host.getContentResolver();
        int[] trace = {0};              // the message about what the failure did to the user's file
        session.run(c -> {
            long before = realSize(r, to);      // the user may have chosen a file with something in it
            Late out = new Late(r, to, () -> p.cut = before == 0 ? 0 : R.string.cut_download);
            try (out) {
                c.get(path, out, p);
                out.open();                     // an empty file is a file too
            } catch (IOException | RuntimeException e) {
                if (out.opened() || before == 0) discard(r, to);
                if (out.opened() && before != 0) trace[0] = before > 0 ? R.string.old_lost_phone : R.string.cut_download;
                throw e;
            }
            return null;
        }, x -> {
            p.close();
            Ui.toast(host, host.getString(R.string.downloaded));
        }, e -> {
            p.close();
            String text = Ui.explain(host, real(p, e), session.usb);
            if (trace[0] != 0) text += "\n\n" + host.getString(trace[0], p.name);
            new AlertDialog.Builder(host).setTitle(R.string.failed).setMessage(text).setPositiveButton(R.string.ok, null).show();
        });
    }

    private static final class Source {
        final Uri uri;
        final String name;
        final long size;
        DirEntry old;           // the file of this name on the PSP

        Source(Uri uri, String name, long size) {
            this.uri = uri;
            this.name = name;
            this.size = size;
        }
    }

    /** Reads names and sizes, compares with what is on the PSP, asks before replacing. */
    private void plan(String to, List<Uri> uris) {
        ContentResolver r = host.getContentResolver();
        StringBuilder replaced = new StringBuilder();
        Progress p = new Progress(R.string.upload);     // also keeps a second transfer from starting meanwhile
        session.run(c -> {
            List<DirEntry> there = c.list(to);
            List<Source> out = new ArrayList<>();
            for (Uri u : uris) {
                Source s = source(r, u);
                for (Source o : out)
                    if (o.name.equalsIgnoreCase(s.name)) throw new PspException(PspException.Kind.LOCAL_IO, host.getString(R.string.same_name, s.name));
                out.add(s);
                for (DirEntry e : there) {
                    if (!e.name.equalsIgnoreCase(s.name)) continue;
                    if (e.dir) throw new PspException(PspException.Kind.LOCAL_IO, host.getString(R.string.is_folder, s.name));
                    s.old = e;
                    replaced.append(replaced.length() == 0 ? "" : "\n").append(e.name);
                }
            }
            return out;
        }, l -> {
            p.close();
            if (p.cancelled) return;
            if (replaced.length() == 0) upload(to, l);
            else Ui.confirm(host, host.getString(R.string.replace_q), replaced, R.string.replace, true, () -> upload(to, l));
        }, e -> {
            p.close();
            if (!p.cancelled) Ui.error(host, e, session.usb);
        });
    }

    private static Source source(ContentResolver r, Uri u) {
        String name = null;
        long size = -1;
        try (Cursor q = r.query(u, new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null)) {
            if (q != null && q.moveToFirst()) {
                name = q.getString(0);
                if (!q.isNull(1)) size = q.getLong(1);
            }
        }
        name = PspText.safeName(name == null ? String.valueOf(u.getLastPathSegment()) : name);
        return new Source(u, name.isEmpty() ? "file" : name, size);
    }

    private void upload(String to, List<Source> files) {
        if (!host.isCurrent(session)) return;       // the question outlived the connection
        Progress p = new Progress(R.string.upload);
        ContentResolver r = host.getContentResolver();
        File cache = new File(host.getCacheDir(), "upload");
        String[] current = {""};
        String[] trace = {null};        // what the failure left on the PSP
        session.run(c -> {
            for (Source s : files) {
                current[0] = s.name;
                p.file(s.name);
                try {
                    replace(c, r, to, s, cache, p, trace);
                } finally {
                    cache.delete();
                }
            }
            return null;
        }, x -> {
            p.close();
            Ui.toast(host, host.getString(R.string.uploaded));
            load(dir);
        }, e -> {
            p.close();
            String text = current[0] + "\n\n" + Ui.explain(host, real(p, e), session.usb);
            if (trace[0] != null) text += "\n\n" + trace[0];
            new AlertDialog.Builder(host).setTitle(R.string.failed).setMessage(text).setPositiveButton(R.string.ok, null).show();
            load(dir);
        });
    }

    /** One file to the PSP; the one it replaces stays until the new one is whole there. */
    private void replace(PspClient c, ContentResolver r, String to, Source s, File cache, Progress p, String[] trace) throws IOException {
        boolean keeps = c.keepsOldFile();
        // an older plugin empties the target at once: the new file goes under another name first
        String temp = s.old != null && !keeps ? PspText.uploadName(to, s.name) : null;
        p.cut = s.old != null ? R.string.cut_upload_kept : R.string.cut_upload;
        long size = send(c, r, to, s, temp, keeps, cache, p, trace);
        if (temp == null) return;
        boolean done;
        try {
            done = new PspFiles(c).takeOver(temp, PspText.child(to, s.name), size);
        } catch (IOException | RuntimeException e) {
            trace[0] = host.getString(R.string.temp_kept, temp.substring(temp.lastIndexOf('/') + 1), s.name);
            throw e;
        }
        if (done) return;
        try {
            c.delete(temp);
        } catch (IOException ignored) {
            // the upload below is what matters
        }
        p.cut = R.string.cut_upload;        // neither rename nor copy: only writing over the old file is left
        send(c, r, to, s, null, false, cache, p, trace);
    }

    /** Sends to temp, or to the file itself when temp is null; returns the size. */
    private long send(PspClient c, ContentResolver r, String to, Source s, String temp, boolean keeps, File cache, Progress p,
                      String[] trace) throws IOException {
        PspClient.Upload state = new PspClient.Upload();
        try {
            long size = stream(c, r, s, temp != null ? temp : PspText.child(to, s.name), cache, p, state);
            if (temp != null && p.cancelled) throw new PspException(PspException.Kind.CANCELLED, "cancelled");
            return size;
        } catch (IOException | RuntimeException e) {
            trace[0] = afterFailure(c, to, s, temp, keeps, state, e);
            throw e;
        }
    }

    /** The source had more bytes than it said when the upload began: what was sent is its beginning. */
    private static final String GREW = "the file grew while it was being sent";

    /** Clears up after a failed upload; returns what to tell about the file, null for nothing. */
    private String afterFailure(PspClient c, String to, Source s, String temp, boolean keeps, PspClient.Upload state, Exception e) {
        if (!state.asked) return null;
        if (temp != null) {                 // the old file was not touched
            String kept = host.getString(R.string.old_kept, s.name);
            try {
                c.close();                  // a cancelled transfer leaves the connection broken
                c.delete(temp);
            } catch (IOException x) {
                if (!(x instanceof PspException && ((PspException) x).code == PspClient.NO_SUCH_FILE))
                    kept += "\n" + host.getString(R.string.partial_left, temp.substring(temp.lastIndexOf('/') + 1));
            }
            return kept;
        }
        if (GREW.equals(e.getMessage())) return host.getString(R.string.grew_sent, s.name);
        if (keeps) {                        // the plugin drops its partial file itself
            if (s.old == null) return null;
            boolean refused = e instanceof PspException && ((PspException) e).isRefusal();
            return host.getString(state.sent && !refused ? R.string.replace_unknown : R.string.old_kept, s.name);
        }
        int message = cleanUp(c, to, s, state);
        return message == 0 ? null : host.getString(message, s.name);
    }

    /** Removes what a failed upload to an older plugin left; returns the message about it, 0 for none. */
    private static int cleanUp(PspClient c, String to, Source s, PspClient.Upload state) {
        if (!state.asked) return 0;
        try {
            boolean emptied = state.emptied;
            if (!emptied) {         // the request may have been lost on the way: then the old file is whole and stays
                DirEntry now = null;
                for (DirEntry e : c.list(to)) if (!e.dir && e.name.equalsIgnoreCase(s.name)) now = e;
                if (now == null) return s.old == null ? 0 : R.string.old_lost;
                // no data goes before the PSP's first answer: a file it has touched is exactly empty
                emptied = now.size == 0 && (s.old == null || s.old.size != 0);
            }
            if (emptied) c.delete(PspText.child(to, s.name));
            return emptied && s.old != null ? R.string.old_lost : 0;
        } catch (IOException e) {
            if (e instanceof PspException && ((PspException) e).code == PspClient.NO_SUCH_FILE) return s.old == null ? 0 : R.string.old_lost;
            return state.emptied ? R.string.partial_left : R.string.maybe_lost;
        }
    }

    /** A provider's word is not enough for an empty file: that one may be deleted. -1 when unknown. */
    private static long realSize(ContentResolver r, Uri uri) {
        long told = sizeOf(r, uri);
        return told <= 0 ? lengthOf(r, uri) : told;
    }

    /** Whether the size a provider told is the file's real one: the PSP's old file is gone before a wrong one shows. */
    private static boolean sure(ContentResolver r, Source s) {
        return s.size > 0 && lengthOf(r, s.uri) == s.size;
    }

    /** The length of the opened file, -1 when it has none (a stream). May wait for a cloud: not for the main thread. */
    private static long lengthOf(ContentResolver r, Uri uri) {
        try (AssetFileDescriptor d = r.openAssetFileDescriptor(uri, "r")) {
            return d == null ? -1 : d.getLength();
        } catch (IOException | RuntimeException e) {
            return -1;
        }
    }

    private static long stream(PspClient c, ContentResolver r, Source s, String path, File cache, Progress p, PspClient.Upload state) throws IOException {
        long size = s.size;
        boolean direct = sure(r, s);
        if (!direct) {          // the protocol wants the size first
            try (InputStream in = open(r, s.uri); OutputStream out = new FileOutputStream(cache)) {
                byte[] b = new byte[65536];
                for (int n; (n = in.read(b)) > 0; ) {
                    if (p.cancelled) throw new PspException(PspException.Kind.CANCELLED, "cancelled");
                    out.write(b, 0, n);
                }
            }
            size = cache.length();
        }
        try (InputStream in = !direct ? new FileInputStream(cache) : open(r, s.uri)) {
            if (p.cancelled) throw new PspException(PspException.Kind.CANCELLED, "cancelled");
            c.put(path, in, size, p, state);
            if (in.read() != -1) throw new PspException(PspException.Kind.LOCAL_IO, GREW);
        }
        return size;
    }

    private static InputStream open(ContentResolver r, Uri uri) throws IOException {
        InputStream in = r.openInputStream(uri);
        if (in == null) throw new PspException(PspException.Kind.LOCAL_IO, "no stream");
        return in;
    }
}
