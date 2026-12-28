package io.github.solomag.pspdb;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import io.github.solomag.pspdb.proto.PspFiles;
import io.github.solomag.pspdb.proto.Saves;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * The copies of saves also kept in a folder the user chose (Documents, an SD card, a cloud folder):
 * the app's own folder goes away with the app, that one stays. Both sides hold the same layout,
 * CONSOLE/SAVE/STAMP/..., and a version never changes once it is written, so keeping them equal
 * is copying the versions one side lacks. A version counts once its pspdb-save.json is there: that
 * file is written last.
 */
final class SaveMirror {
    private static final String MANIFEST = "pspdb-save.json";
    private static final Pattern STAMP = Pattern.compile("\\d{4}-\\d\\d-\\d\\d_\\d{6}(-\\d+)?");

    private static final class Doc {
        final String id;
        final boolean dir;
        final long size;

        Doc(String id, boolean dir, long size) {
            this.id = id;
            this.dir = dir;
            this.size = size;
        }
    }

    private final ContentResolver cr;
    private final Uri tree;
    /** Versions copied to the folder and taken from it. */
    int out, in;

    SaveMirror(ContentResolver cr, Uri tree) {
        this.cr = cr;
        this.tree = tree;
    }

    /** What went wrong with one copy while the others went on; the first of them is told. */
    private IOException failed;

    /**
     * store: the copies of one console on the phone; console: its folder's name in the tree. One copy
     * that fails does not stop the others; the first failure is thrown when all are done.
     */
    void sync(File store, String console) throws IOException {
        try {
            String root = DocumentsContract.getTreeDocumentId(tree);
            Map<String, Doc> top = kids(root);
            pass(store, folder(root, top, console), true);
            // copies sent while the plugin gave the PSP no ID: like the old ones on the phone, they are this PSP's
            Doc old = top.get(Saves.consoleName(""));
            if (old != null && old.dir && !console.equals(Saves.consoleName(""))) pass(store, old.id, false);
        } catch (RuntimeException e) {      // a provider that is gone, a permission taken back
            throw new IOException(String.valueOf(e.getMessage()), e);
        }
        if (failed != null) throw failed;
    }

    private void fail(Exception e) {
        if (failed == null) failed = e instanceof IOException ? (IOException) e : new IOException(String.valueOf(e.getMessage()), e);
    }

    /** send: the folder also gets what the phone has (not for a folder that is only read). */
    private void pass(File store, String mine, boolean send) throws IOException {
        {
            Map<String, Doc> there = kids(mine);
            TreeSet<String> saves = new TreeSet<>();
            String[] here = store.list();
            if (here != null) for (String n : here) if (new File(store, n).isDirectory()) saves.add(n);
            for (Map.Entry<String, Doc> e : there.entrySet()) if (e.getValue().dir) saves.add(e.getKey());
            for (String save : saves) {
                if (!PspFiles.safeName(save)) continue;
                File local = new File(store, save);
                Doc remote = there.get(save);
                Map<String, Doc> stamps;
                try {
                    stamps = remote == null ? new HashMap<>() : kids(remote.id);
                } catch (IOException | RuntimeException e) {
                    fail(e);        // this save's folder does not open: the others go on
                    continue;
                }
                String[] mineStamps = local.list();
                if (send && mineStamps != null) for (String stamp : mineStamps) {
                    File v = new File(local, stamp), list = new File(v, MANIFEST);
                    if (!STAMP.matcher(stamp).matches() || !list.isFile()) continue;
                    try {
                        Doc d = stamps.get(stamp);
                        // whole there: its list, written last, has every byte (a list cut short is sent again)
                        Doc sent = d != null && d.dir ? kids(d.id).get(MANIFEST) : null;
                        if (sent != null && !sent.dir && sent.size == list.length()) continue;
                        String saveDoc = remote != null ? remote.id : folder(mine, there, save);
                        if (remote == null) {
                            remote = new Doc(saveDoc, true, 0);
                            there.put(save, remote);
                        }
                        give(v, folder(saveDoc, stamps, stamp), true);
                        out++;
                    } catch (IOException | RuntimeException e) {
                        fail(e);
                    }
                }
                for (Map.Entry<String, Doc> e : stamps.entrySet()) {
                    String stamp = e.getKey();
                    File v = new File(local, stamp);
                    if (!e.getValue().dir || !STAMP.matcher(stamp).matches() || v.exists()) continue;
                    File tmp = new File(local, stamp + ".part");
                    try {
                        Doc list = kids(e.getValue().id).get(MANIFEST);
                        if (list == null || list.dir || list.size == 0) continue;      // half a version
                        wipe(tmp);
                        take(e.getValue().id, tmp);
                        // the name of a version is given only to a whole one: a readable list and every file of it
                        if (!Saves.wholeVersion(tmp)) throw new IOException("the copy " + save + "/" + stamp + " in the folder is not whole");
                        if (!tmp.renameTo(v)) throw new IOException("cannot name " + v);
                        in++;
                    } catch (IOException | RuntimeException x) {
                        wipe(tmp);
                        fail(x);
                    }
                }
            }
        }
    }

    private Uri doc(String id) {
        return DocumentsContract.buildDocumentUriUsingTree(tree, id);
    }

    private Map<String, Doc> kids(String id) throws IOException {
        Map<String, Doc> found = new HashMap<>();
        String[] cols = {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE};
        try (Cursor c = cr.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id), cols, null, null, null)) {
            if (c == null) throw new IOException("the folder does not answer");
            while (c.moveToNext())
                found.put(c.getString(1), new Doc(c.getString(0), Document.MIME_TYPE_DIR.equals(c.getString(2)), c.isNull(3) ? -1 : c.getLong(3)));
        }
        return found;
    }

    /** The folder `name` under `parent`, made when missing; kids: what `parent` holds, kept up to date. */
    private String folder(String parent, Map<String, Doc> kids, String name) throws IOException {
        Doc d = kids.get(name);
        if (d != null && d.dir) return d.id;
        Uri made = DocumentsContract.createDocument(cr, doc(parent), Document.MIME_TYPE_DIR, name);
        if (made == null) throw new IOException("cannot make " + name);
        String id = DocumentsContract.getDocumentId(made);
        kids.put(name, new Doc(id, true, 0));
        return id;
    }

    /** A folder of the phone into a document folder; top: pspdb-save.json goes last. */
    private void give(File from, String to, boolean top) throws IOException {
        Map<String, Doc> there = kids(to);
        File[] files = from.listFiles();
        if (files == null) throw new IOException("cannot read " + from);
        for (File f : files) {
            if (f.isDirectory()) give(f, folder(to, there, f.getName()), false);
            else if (!(top && f.getName().equals(MANIFEST))) giveFile(f, to, there);
        }
        if (top) giveFile(new File(from, MANIFEST), to, there);
    }

    private void giveFile(File f, String to, Map<String, Doc> there) throws IOException {
        Doc d = there.get(f.getName());
        if (d != null && !d.dir && d.size == f.length() && !f.getName().equals(MANIFEST)) return;      // from a try that broke
        Uri uri = d != null ? doc(d.id) : DocumentsContract.createDocument(cr, doc(to), "application/octet-stream", f.getName());
        if (uri == null) throw new IOException("cannot make " + f.getName());
        try (InputStream in = new FileInputStream(f); OutputStream o = cr.openOutputStream(uri, "wt")) {
            if (o == null) throw new IOException("cannot write " + f.getName());
            pump(in, o);
        }
    }

    private void take(String from, File to) throws IOException {
        if (!to.mkdirs()) throw new IOException("cannot make " + to);
        for (Map.Entry<String, Doc> e : kids(from).entrySet()) {
            String name = e.getKey();
            if (name.isEmpty() || name.contains("/") || name.equals(".") || name.equals("..")) continue;
            File f = new File(to, name);
            if (e.getValue().dir) {
                take(e.getValue().id, f);
                continue;
            }
            try (InputStream in = cr.openInputStream(doc(e.getValue().id)); OutputStream o = new FileOutputStream(f)) {
                if (in == null) throw new IOException("cannot read " + name);
                pump(in, o);
            }
        }
    }

    private static void pump(InputStream in, OutputStream out) throws IOException {
        byte[] b = new byte[65536];
        for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
    }

    private static void wipe(File f) {
        File[] inside = f.listFiles();
        if (inside != null) for (File x : inside) wipe(x);
        f.delete();
    }
}
