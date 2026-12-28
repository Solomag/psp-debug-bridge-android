package io.github.solomag.pspdb.proto;

import static io.github.solomag.pspdb.proto.ToolException.Code.*;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Savedata folders copied to the phone with their history, compared and put back; the logic and the
 * layout on disk of pc/pspsaves.py: STORE/SAVE/2026-12-23_194501/{SAVE/files, pspdb-save.json}.
 */
public final class Saves {
    static final String SAVEDATA = "ms0:/PSP/SAVEDATA";
    static final String MANIFEST = "pspdb-save.json";
    private static final Pattern STAMP = Pattern.compile("\\d{4}-\\d\\d-\\d\\d_\\d{6}(-\\d+)?");
    // folders of a restore under way, next to the save; no game takes them for a save of its own.
    // OLD is always whole and may be the only copy on the card; NEW may be half there and can always go
    static final String NEW = "_pspdb_new_", OLD = "_pspdb_old_";

    public static final class FileSum {
        public final long size;
        public final String sha;

        FileSum(long size, String sha) {
            this.size = size;
            this.sha = sha;
        }

        @Override public boolean equals(Object o) {
            return o instanceof FileSum && ((FileSum) o).size == size && ((FileSum) o).sha.equals(sha);
        }

        @Override public int hashCode() {
            return sha.hashCode();
        }
    }

    /** A save as it is now: its files and folders. */
    private static final class Snapshot {
        final Map<String, FileSum> files;
        final List<String> dirs;

        Snapshot(Map<String, FileSum> files, List<String> dirs) {
            this.files = files;
            this.dirs = new ArrayList<>(dirs);
            Collections.sort(this.dirs);
        }

        boolean same(Map<String, FileSum> f, List<String> d) {
            List<String> sorted = new ArrayList<>(d);
            Collections.sort(sorted);
            return files.equals(f) && dirs.equals(sorted);
        }

        boolean same(Snapshot o) {
            return same(o.files, o.dirs);
        }
    }

    /** A folder that came from elsewhere: a version with a readable list and all its files. */
    public static boolean wholeVersion(File folder) {
        try {
            return new Version(folder).whole();
        } catch (IOException e) {
            return false;
        }
    }

    public static final class Version {
        public final File folder;
        public final String stamp, save, title, why;
        final Map<String, FileSum> files = new TreeMap<>();
        final List<String> dirs = new ArrayList<>();

        Version(File folder) throws IOException {
            this.folder = folder;
            stamp = folder.getName();
            try {
                Map<?, ?> m = (Map<?, ?>) Json.parse(new String(PspFiles.readLocal(new File(folder, MANIFEST)), StandardCharsets.UTF_8));
                save = (String) m.get("save");
                for (Map.Entry<?, ?> e : ((Map<?, ?>) m.get("files")).entrySet()) {
                    List<?> v = (List<?>) e.getValue();
                    files.put((String) e.getKey(), new FileSum((Long) v.get(0), (String) v.get(1)));
                }
                for (Object d : (List<?>) m.get("dirs")) dirs.add((String) d);
                Object t = m.get("title"), w = m.get("why");
                title = t == null ? "" : t.toString();
                why = w == null ? "" : w.toString();
                List<String> all = new ArrayList<>(files.keySet());
                all.addAll(dirs);
                all.add(save);
                for (String rel : all)
                    for (String x : rel.split("/", -1))
                        if (!PspFiles.safeName(x)) throw new IOException("bad file name " + rel);
            } catch (RuntimeException e) {
                throw new IOException("not a readable version", e);
            }
        }

        public long size() {
            long n = 0;
            for (FileSum f : files.values()) n += f.size;
            return n;
        }

        private File path(String rel) {
            return new File(new File(folder, save), rel);
        }

        byte[] read(String rel) throws ToolException {
            byte[] data;
            try {
                data = PspFiles.readLocal(path(rel));
            } catch (IOException e) {
                throw new ToolException(SAVE_DAMAGED, save + " " + stamp, e);
            }
            if (!new FileSum(data.length, PspFiles.digest(data)).equals(files.get(rel)))
                throw new ToolException(SAVE_DAMAGED, save + " " + stamp + ": " + rel);
            return data;
        }

        boolean whole() {
            try {
                for (String rel : files.keySet()) read(rel);
                return true;
            } catch (ToolException e) {
                return false;
            }
        }
    }

    /** A save on the PSP, for the list. */
    public static final class Entry {
        public final String name, title;
        public final long size;
        public final List<Version> versions;

        Entry(String name, String title, long size, List<Version> versions) {
            this.name = name;
            this.title = title;
            this.size = size;
            this.versions = versions;
        }
    }

    public static final class Listing {
        public final List<Entry> saves = new ArrayList<>();
        /** An earlier restore was cut short: {@link #repair} brings the save back. */
        public boolean cutShort;
    }

    public static final class Backup {
        public final Version version;
        /** False: the newest copy on the phone holds the save as it is already. */
        public final boolean made;

        Backup(Version version, boolean made) {
            this.version = version;
            this.made = made;
        }
    }

    public static final class Change {
        public enum Kind { NEW, GONE, CHANGED }

        public final Kind kind;
        public final String file;

        Change(Kind kind, String file) {
            this.kind = kind;
            this.file = file;
        }
    }

    public static final class Repaired {
        public final String save;
        /** True: the save from before is back under its name; false: leftovers removed. */
        public final boolean broughtBack;

        Repaired(String save, boolean broughtBack) {
            this.save = save;
            this.broughtBack = broughtBack;
        }
    }

    /** Where a long job stands; true from cancelled() stops a copy between two files. */
    public interface Watch {
        void step(String what);

        boolean cancelled();
    }

    private final PspFiles p;
    private final File store;

    public Saves(PspFiles files, File store) {
        p = files;
        this.store = store;
    }

    private static final Pattern CONSOLE = Pattern.compile("[0-9a-f]{12}");

    /** The name of a console's folder: its `id` from the plugin's info (2.15), or "psp" when it gives none. */
    public static String consoleName(String id) {
        return id != null && CONSOLE.matcher(id).matches() ? id : "psp";
    }

    /**
     * Where the copies of one console are: ROOT/ID. A plugin that tells no ID (older than 2.15) keeps
     * ROOT itself, as all versions of the app before 0.4 did; the copies found there go to the first
     * console that does tell one, since they are most likely its own.
     */
    public static File storeOf(File root, String id) {
        if (id == null || !CONSOLE.matcher(id).matches()) return root;
        File mine = new File(root, id);
        String[] names = root.list();
        if (names != null) for (String n : names) {
            File f = new File(root, n);
            if (!f.isDirectory() || CONSOLE.matcher(n).matches()) continue;
            if (!mine.isDirectory() && !mine.mkdirs()) break;
            File to = new File(mine, n);
            if (!to.exists()) f.renameTo(to);
        }
        return mine;
    }

    public static boolean isArk(String save) {
        return save.toUpperCase(Locale.ROOT).startsWith("ARK_");
    }

    // ---------------------------------------------------------------- the phone's copies

    /** Oldest first. */
    public List<Version> versions(String save) {
        List<Version> out = new ArrayList<>();
        if (!PspFiles.safeName(save)) return out;
        String[] names = new File(store, save).list();
        if (names == null) return out;
        Arrays.sort(names);
        for (String n : names) {
            if (!STAMP.matcher(n).matches()) continue;
            try {
                out.add(new Version(new File(new File(store, save), n)));
            } catch (IOException e) {
                // a damaged one is left out
            }
        }
        return out;
    }

    /** Saves that have copies on the phone, also ones no longer on the PSP. */
    public List<String> stored() {
        List<String> out = new ArrayList<>();
        String[] names = store.list();
        if (names != null) for (String n : names) if (!versions(n).isEmpty()) out.add(n);
        Collections.sort(out, String.CASE_INSENSITIVE_ORDER);
        return out;
    }

    /** All copies as a zip the PC tool's saves folder can take as it is. */
    public void export(OutputStream out) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            for (String save : stored())
                for (Version v : versions(save)) zipTree(zip, v.folder, save + "/" + v.stamp + "/");
        }
    }

    private static void zipTree(ZipOutputStream zip, File dir, String at) throws IOException {
        File[] in = dir.listFiles();
        if (in == null) return;
        Arrays.sort(in);
        for (File f : in) {
            boolean d = f.isDirectory();
            zip.putNextEntry(new ZipEntry(at + f.getName() + (d ? "/" : "")));
            if (!d) PspFiles.copyTo(f, zip);
            zip.closeEntry();
            if (d) zipTree(zip, f, at + f.getName() + "/");
        }
    }

    // ---------------------------------------------------------------- reading the PSP

    private void tree(String folder, String rel, List<String> files, List<String> dirs) throws IOException {
        String at = rel.isEmpty() ? folder : folder + "/" + rel.substring(0, rel.length() - 1);
        for (DirEntry e : new TreeMap<>(p.listing(at)).values()) {
            if (e.badName || !PspFiles.safeName(e.name)) throw new ToolException(BAD_NAME, at + "/" + e.name);
            if (e.dir) {
                dirs.add(rel + e.name);
                tree(folder, rel + e.name + "/", files, dirs);
            } else {
                files.add(rel + e.name);
            }
        }
    }

    private Snapshot snapshot(String folder) throws IOException {
        List<String> files = new ArrayList<>(), dirs = new ArrayList<>();
        tree(folder, "", files, dirs);
        Map<String, FileSum> sums = new TreeMap<>();
        for (String rel : files) sums.put(rel, p.sha1(folder + "/" + rel));
        return new Snapshot(sums, dirs);
    }

    private Map<String, DirEntry> savedata() throws IOException {
        return p.listing(p.at(SAVEDATA));
    }

    static String title(byte[] sfo) {
        Map<String, String> s = PspFiles.parseSfo(sfo);
        StringBuilder out = new StringBuilder();
        for (String key : new String[]{"TITLE", "SAVEDATA_TITLE", "SAVEDATA_DETAIL"}) {
            String v = s.getOrDefault(key, "").trim().replaceAll("\\s+", " ");
            if (!v.isEmpty()) out.append(out.length() == 0 ? "" : " | ").append(v);
        }
        return out.toString();
    }

    public Listing list(Watch watch) throws IOException {
        Listing out = new Listing();
        TreeSet<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (DirEntry e : savedata().values()) {
            if (e.name.startsWith(NEW) || e.name.startsWith(OLD)) out.cutShort = true;
            else if (e.dir && !e.badName) names.add(e.name);
        }
        for (String name : names) {
            check(watch);
            watch.step(name);
            Map<String, DirEntry> inside = p.listing(p.at(SAVEDATA) + "/" + name);
            String sfo = PspFiles.find(inside.keySet(), "PARAM.SFO");
            long size = 0;
            for (DirEntry e : inside.values()) size += e.size;
            String title = sfo == null ? "" : title(p.read(p.at(SAVEDATA) + "/" + name + "/" + sfo));
            out.saves.add(new Entry(name, title, size, versions(name)));
        }
        return out;
    }

    private static void check(Watch w) throws ToolException {
        if (w.cancelled()) throw new ToolException(CANCELLED);
    }

    // ---------------------------------------------------------------- copy

    public Backup backup(String save, Watch watch) throws IOException {
        p.needSupport();
        return backup(save, save, "", watch);
    }

    /** folder: where the save is, when not under its own name. */
    private Backup backup(String save, String folder, String why, Watch watch) throws IOException {
        if (!PspFiles.safeName(save)) throw new ToolException(BAD_NAME, save);
        String remote = p.at(SAVEDATA) + "/" + folder;
        watch.step(save);
        Snapshot now = snapshot(remote);
        List<Version> have = versions(save);
        if (!have.isEmpty()) {
            Version last = have.get(have.size() - 1);
            if (now.same(last.files, last.dirs) && last.whole()) return new Backup(last, false);
        }
        File home = new File(store, save);
        if (!home.isDirectory() && !home.mkdirs()) throw new ToolException(LOCAL_IO, home.getPath());
        List<String> stamps = new ArrayList<>();
        String[] old = home.list();
        if (old != null)
            for (String n : old) {
                if (n.startsWith(".part")) PspFiles.delete(new File(home, n));
                else if (STAMP.matcher(n).matches()) stamps.add(n);
            }
        String stamp = PspFiles.newStamp(stamps);
        File part = new File(home, ".part-" + stamp), top = new File(part, save);
        Map<String, Object[]> known = new LinkedHashMap<>();
        for (Version v : have)
            for (Map.Entry<String, FileSum> f : v.files.entrySet()) known.put(f.getValue().sha, new Object[]{v, f.getKey()});
        boolean done = false;
        try {
            if (!top.mkdirs()) throw new ToolException(LOCAL_IO, top.getPath());
            for (String d : now.dirs)
                if (!new File(top, d).mkdirs()) throw new ToolException(LOCAL_IO, d);
            byte[] sfo = new byte[0];
            StringBuilder files = new StringBuilder();
            for (Map.Entry<String, FileSum> f : now.files.entrySet()) {
                check(watch);
                String rel = f.getKey();
                watch.step(save + "/" + rel);
                byte[] data = null;
                Object[] k = known.get(f.getValue().sha);
                if (k != null) {
                    try {
                        data = ((Version) k[0]).read((String) k[1]);
                    } catch (ToolException e) {
                        // damaged on the phone: take it from the PSP
                    }
                }
                if (data == null) data = p.read(remote + "/" + rel);
                if (!new FileSum(data.length, PspFiles.digest(data)).equals(f.getValue()))
                    throw new ToolException(SAVE_CHANGED, save);
                PspFiles.writeLocal(new File(top, rel), data);
                if (rel.equalsIgnoreCase("PARAM.SFO")) sfo = data;
                files.append(files.length() == 0 ? "" : ",\n  ").append(Json.quote(rel)).append(": [")
                        .append(f.getValue().size).append(", ").append(Json.quote(f.getValue().sha)).append(']');
            }
            if (!snapshot(remote).same(now)) throw new ToolException(SAVE_CHANGED, save);
            StringBuilder dirs = new StringBuilder();
            for (String d : now.dirs) dirs.append(dirs.length() == 0 ? "" : ", ").append(Json.quote(d));
            String manifest = "{\n \"format\": 1,\n \"save\": " + Json.quote(save) + ",\n \"title\": " + Json.quote(title(sfo))
                    + ",\n \"why\": " + Json.quote(why) + ",\n \"files\": {\n  " + files + "\n },\n \"dirs\": [" + dirs + "]\n}\n";
            PspFiles.writeLocal(new File(part, MANIFEST), manifest.getBytes(StandardCharsets.UTF_8));
            if (!part.renameTo(new File(home, stamp))) throw new ToolException(LOCAL_IO, stamp);
            done = true;
        } finally {
            if (!done) PspFiles.delete(part);
        }
        return new Backup(new Version(new File(home, stamp)), true);
    }

    // ---------------------------------------------------------------- compare

    /** What differs between a copy and the save on the PSP now (the copy is the older side). */
    public List<Change> diff(Version v, Watch watch) throws IOException {
        p.needSupport();
        String now = PspFiles.find(savedata().keySet(), v.save);
        if (now == null) throw new ToolException(NOT_FOUND, v.save);
        watch.step(v.save);
        Map<String, FileSum> there = snapshot(p.at(SAVEDATA) + "/" + now).files;
        List<Change> out = new ArrayList<>();
        TreeSet<String> all = new TreeSet<>(v.files.keySet());
        all.addAll(there.keySet());
        for (String rel : all) {
            if (!there.containsKey(rel)) out.add(new Change(Change.Kind.GONE, rel));
            else if (!v.files.containsKey(rel)) out.add(new Change(Change.Kind.NEW, rel));
            else if (!v.files.get(rel).equals(there.get(rel))) out.add(new Change(Change.Kind.CHANGED, rel));
        }
        return out;
    }

    // ---------------------------------------------------------------- put back

    private void inXmb() throws IOException {
        p.needSupport();
        if (!"xmb".equals(p.client().info().get("mode"))) throw new ToolException(NOT_XMB);
    }

    /** A folder of a restore, with everything in it. */
    private void deleteOurs(String folder) throws IOException {
        if (!folder.startsWith(NEW) && !folder.startsWith(OLD)) throw new IllegalStateException(folder);
        String remote = p.at(SAVEDATA) + "/" + folder;
        List<String> files = new ArrayList<>(), dirs = new ArrayList<>();
        tree(remote, "", files, dirs);
        Collections.reverse(dirs);
        files.addAll(dirs);
        for (String rel : files) p.client().delete(remote + "/" + rel);
        p.client().delete(remote);
    }

    /**
     * The save from before a restore: first it gets the name of what can go, so that a deletion cut
     * short does not leave half a save under the name of a whole one.
     */
    private void dropOld(String save) throws IOException {
        if (PspFiles.find(savedata().keySet(), NEW + save) != null) deleteOurs(NEW + save);
        p.rename(p.at(SAVEDATA) + "/" + OLD + save, p.at(SAVEDATA) + "/" + NEW + save, false);
        deleteOurs(NEW + save);
    }

    /** Leftovers of interrupted restores: the old save gets its name back, or goes if the new one has it. */
    public List<Repaired> repair(Watch watch) throws IOException {
        inXmb();
        return repairNow(watch);
    }

    private List<Repaired> repairNow(Watch watch) throws IOException {
        List<Repaired> done = new ArrayList<>();
        Collection<String> names = savedata().keySet();
        for (String name : names) {
            if (!name.startsWith(OLD)) continue;
            String save = name.substring(OLD.length());
            if (!PspFiles.safeName(save)) continue;
            if (PspFiles.find(names, save) != null) {
                backup(save, name, "left by an interrupted restore", watch);    // normally it has it already
                dropOld(save);
                done.add(new Repaired(save, false));
            } else {
                p.rename(p.at(SAVEDATA) + "/" + name, p.at(SAVEDATA) + "/" + save, false);
                done.add(new Repaired(save, true));
            }
        }
        for (String name : savedata().keySet()) {
            if (!name.startsWith(NEW)) continue;
            deleteOurs(name);
            done.add(new Repaired(name.substring(NEW.length()), false));
        }
        return done;
    }

    /**
     * Puts a copy back; the save as it is now is copied first. Returns false when the PSP has exactly
     * this version already. Never cancelled half way by the caller: a cut is what repair is for.
     */
    public boolean restore(Version v, Watch watch) throws IOException {
        String save = v.save;
        Map<String, byte[]> data = new TreeMap<>();     // all of it, checked, before anything is touched
        for (String rel : v.files.keySet()) data.put(rel, v.read(rel));
        inXmb();
        repairNow(watch);
        String now = PspFiles.find(savedata().keySet(), save);
        Snapshot kept = null;
        if (now != null) {
            Version copy = backup(save, now, "before restoring " + v.stamp, watch).version;
            kept = new Snapshot(copy.files, copy.dirs);     // a change after the copy stops the restore below
            if (kept.same(v.files, v.dirs)) return false;
        }
        String target = p.at(SAVEDATA) + "/" + (now != null ? now : save);
        String fresh = p.at(SAVEDATA) + "/" + NEW + save, old = p.at(SAVEDATA) + "/" + OLD + save;
        try {
            p.client().mkdir(fresh);
            for (String d : v.dirs) p.client().mkdir(fresh + "/" + d);
            for (Map.Entry<String, byte[]> f : data.entrySet()) {
                watch.step(save + "/" + f.getKey());
                p.put(f.getValue(), fresh + "/" + f.getKey(), false);
            }
            if (!snapshot(fresh).same(v.files, v.dirs)) throw new ToolException(VERIFY, fresh);
            if (kept != null && !snapshot(target).same(kept)) throw new ToolException(SAVE_CHANGED, save);
        } catch (IOException e) {
            try {
                deleteOurs(NEW + save);
            } catch (IOException ignored) {
                // repair removes it later
            }
            throw new ToolException(SAVE_NOT_SENT, save, e);
        }
        try {
            if (now != null) p.swap(fresh, target, old);
            else p.rename(fresh, target, false);
            if (!snapshot(target).same(v.files, v.dirs)) throw new ToolException(VERIFY, target);
        } catch (IOException e) {
            throw new ToolException(RESTORE_CUT, save, e);
        }
        if (now != null) {
            try {
                dropOld(save);
            } catch (IOException e) {
                // the previous save stays under another name; the list offers repair
            }
        }
        return true;
    }
}
