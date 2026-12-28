package io.github.solomag.pspdb.proto;

import static io.github.solomag.pspdb.proto.ToolException.Code.*;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ARK's plugin list on the PSP, changed with a copy kept and a way back; the logic of pc/pspplugins.py.
 * The list is read and written byte for byte (ISO-8859-1): only the lines concerned change.
 * The way back is in the plugin (plugin/kernel/guard.c).
 */
public final class Plugins {
    static final String FOLDER = "ms0:/SEPLUGINS";
    static final String LIST = FOLDER + "/PLUGINS.TXT";
    static final String PREV = LIST + ".pspdb-prev", ARMED = LIST + ".pspdb-armed", TRYING = LIST + ".pspdb-trying",
            FAILED = LIST + ".pspdb-failed";
    static final String OURS = "pspdb/pspdb.prx";
    private static final List<String> ON = Arrays.asList("on", "1", "true", "enabled");
    private static final Pattern PATH_OK = Pattern.compile("[A-Za-z0-9_.+\\-()!&'\\[\\]/ ]+");
    private static final Pattern STATE = Pattern.compile("\\s*(.*?)\\s*(?=,|//|;|#|$)");
    private static final String BOM = "\u00EF\u00BB\u00BF";     // as ISO-8859-1 reads it

    public static final class Line {
        public final String where, path, state;
        final int a, b;         // the state word is line[a, b)

        Line(String where, String path, String state, int a, int b) {
            this.where = where;
            this.path = path;
            this.state = state;
            this.a = a;
            this.b = b;
        }

        public boolean on() {
            return ON.contains(state.toLowerCase(Locale.ROOT));
        }

        /** pspdb itself. */
        public boolean ours() {
            return path.toLowerCase(Locale.ROOT).endsWith(OURS);
        }
    }

    /** What happens if the PSP does not boot with the new list. */
    public static final class Advice {
        public enum Kind { NOTHING_NEW, NO_GUARD, PSPDB_OFF, BEFORE_PSPDB, COVERED }

        public final Kind kind;
        public final String early;      // BEFORE_PSPDB: the plugins that start before pspdb

        Advice(Kind kind, String early) {
            this.kind = kind;
            this.early = early;
        }
    }

    public static final class State {
        public final List<Line> lines;
        /** The last change was taken back; the PSP is checking it; it is checked at the next start. */
        public final boolean failed, trying, armed, previous, guard;

        State(List<Line> lines, boolean failed, boolean trying, boolean armed, boolean previous, boolean guard) {
            this.lines = lines;
            this.failed = failed;
            this.trying = trying;
            this.armed = armed;
            this.previous = previous;
            this.guard = guard;
        }
    }

    private final PspFiles p;
    private final File history;
    /** How long to wait for the PSP to finish checking the change before (20 tries). */
    long waitMs = 2000;

    public Plugins(PspFiles files, File history) {
        p = files;
        this.history = history;
    }

    // ---------------------------------------------------------------- the list's text

    static Line parse(String line) {
        String bare = line.startsWith(BOM) ? line.substring(3) : line;
        String text = bare.trim();
        int c1 = line.indexOf(','), c2 = c1 < 0 ? -1 : line.indexOf(',', c1 + 1);
        if (text.isEmpty() || text.startsWith("//") || text.startsWith(";") || text.startsWith("#") || c2 < 0) return null;
        String rest = line.substring(c2 + 1).replaceAll("\r+$", "");
        Matcher m = STATE.matcher(rest);
        if (!m.lookingAt()) return null;
        String where = line.substring(0, c1);
        if (where.startsWith(BOM)) where = where.substring(3);
        return new Line(where.trim(), line.substring(c1 + 1, c2).trim(), m.group(1), c2 + 1 + m.start(1), c2 + 1 + m.end(1));
    }

    static List<Line> lines(String text) {
        List<Line> out = new ArrayList<>();
        for (String row : text.split("\n", -1)) {
            Line x = parse(row);
            if (x != null) out.add(x);
        }
        return out;
    }

    /** The text with the chosen lines on or off. */
    static String switched(String text, Predicate<Line> chosen, boolean on) {
        String[] rows = text.split("\n", -1);
        for (int i = 0; i < rows.length; i++) {
            Line x = parse(rows[i]);
            if (x != null && chosen.test(x) && x.on() != on) rows[i] = rows[i].substring(0, x.a) + (on ? "on" : "off") + rows[i].substring(x.b);
        }
        return String.join("\n", rows);
    }

    static String full(String path) {
        return full(FOLDER, path);
    }

    /** dir: the plugins' folder of this PSP ("ef0:/SEPLUGINS" on a PSP Go that keeps them in its own storage). */
    static String full(String dir, String path) {
        return path.contains(":") ? path : dir + "/" + path;
    }

    /** The plugins' folder of the PSP at hand; every action sets it first. */
    private String dir = FOLDER;

    static boolean sameFile(String dir, String a, String b) {
        return full(dir, a).equalsIgnoreCase(full(dir, b));
    }

    static boolean forXmb(String where) {
        String w = where.toLowerCase(Locale.ROOT);
        return w.equals("all") || w.equals("always") || !w.contains("/") && (w.contains("vsh") || w.contains("xmb"));
    }

    private static String afterDevice(String path) {
        return path.substring(path.indexOf(':') + 1);
    }

    /** The plugins ARK starts for the XMB, in its order. */
    static List<String> order(String text) {
        return order(FOLDER, text);
    }

    static List<String> order(String dir, String text) {
        List<String> out = new ArrayList<>();
        for (Line x : lines(text)) {
            if (!forXmb(x.where)) continue;
            String path = full(dir, x.path).toLowerCase(Locale.ROOT);
            if (x.on()) {
                boolean have = false;
                for (String q : out) have |= afterDevice(q).equals(afterDevice(path));
                if (!have) out.add(path);
            } else if (out.contains(path)) {
                int i = out.indexOf(path);
                String last = out.remove(out.size() - 1);
                if (i < out.size()) out.set(i, last);
            }
        }
        return out;
    }

    static Advice advice(String dir, String old, String now, boolean guard, String touched) {
        List<String> before = order(dir, old), after = order(dir, now), fresh = new ArrayList<>();
        for (String q : after) if (!before.contains(q) || !touched.isEmpty() && sameFile(dir, q, touched)) fresh.add(q);
        if (fresh.isEmpty()) return new Advice(Advice.Kind.NOTHING_NEW, "");
        if (!guard) return new Advice(Advice.Kind.NO_GUARD, "");
        int ours = -1;
        for (int i = 0; i < after.size() && ours < 0; i++) if (after.get(i).endsWith(OURS)) ours = i;
        if (ours < 0) return new Advice(Advice.Kind.PSPDB_OFF, "");
        StringBuilder early = new StringBuilder();
        for (String q : fresh)
            if (after.indexOf(q) < ours) early.append(early.length() == 0 ? "" : ", ").append(PspFiles.base(q));
        return early.length() > 0 ? new Advice(Advice.Kind.BEFORE_PSPDB, early.toString()) : new Advice(Advice.Kind.COVERED, "");
    }

    static String decode(byte[] d) {
        return new String(d, StandardCharsets.ISO_8859_1);
    }

    static byte[] encode(String s) {
        return s.getBytes(StandardCharsets.ISO_8859_1);
    }

    // ---------------------------------------------------------------- history on the phone

    /** Oldest first. */
    public List<String> stamps() {
        List<String> out = new ArrayList<>();
        String[] names = history.list();
        if (names != null) for (String n : names) if (n.endsWith(".txt")) out.add(n.substring(0, n.length() - 4));
        java.util.Collections.sort(out);
        return out;
    }

    public List<Line> kept(String stamp) throws IOException {
        return lines(decode(PspFiles.readLocal(new File(history, stamp + ".txt"))));
    }

    private String keep(byte[] data) throws IOException {
        List<String> have = stamps();
        if (!have.isEmpty()) {
            String last = have.get(have.size() - 1);
            if (Arrays.equals(PspFiles.readLocal(new File(history, last + ".txt")), data)) return last;
        }
        String stamp = PspFiles.newStamp(have);
        PspFiles.writeLocal(new File(history, stamp + ".txt"), data);
        return stamp;
    }

    /** A .prx that is about to be replaced or deleted, into the phone's history. */
    private void savePrx(String path) throws IOException {
        byte[] data = p.read(path);
        PspFiles.writeLocal(new File(new File(history, "files"), PspFiles.digest(data).substring(0, 8) + "-" + PspFiles.base(path)), data);
    }

    // ---------------------------------------------------------------- changes

    private Set<String> names() throws IOException {
        return p.listing(p.at(FOLDER)).keySet();
    }

    private static boolean has(Collection<String> names, String path) {
        return PspFiles.find(names, PspFiles.base(path)) != null;
    }

    private String list() throws IOException {
        return decode(p.read(p.at(LIST)));
    }

    public State state() throws IOException {
        dir = p.at(FOLDER);
        Set<String> names = names();
        String text = has(names, p.at(LIST)) ? list() : "";      // without a list the way back is still there
        return new State(lines(text), has(names, p.at(FAILED)), has(names, p.at(TRYING)), has(names, p.at(ARMED)), has(names, p.at(PREV)), p.supported());
    }

    private interface Upload {
        void run() throws IOException;
    }

    /**
     * Copies, the way back, then the new list; returns whether the plugin watches the next boot.
     * changedFile: the .prx upload writes; the list to go back to has it off, because the file it knew,
     * if any, was another one. backAgain: a rollback; cut short, it must find its list again, so PREV is written last.
     */
    private boolean apply(String old, String now, String changedFile, Upload upload, boolean backAgain) throws IOException {
        boolean guard = p.supported();
        Set<String> names = names();
        for (int attempt = 0; has(names, p.at(TRYING)); attempt++) {
            if (attempt == 20) throw new ToolException(PLUGIN_PENDING);
            try {
                Thread.sleep(waitMs);
            } catch (InterruptedException e) {
                throw new ToolException(CANCELLED);
            }
            names = names();
        }
        boolean keptOne = false;
        if (!old.isEmpty()) {
            keep(encode(old));
            keptOne = true;
            String before = changedFile.isEmpty() ? old : switched(old, x -> sameFile(dir, x.path, changedFile), false);
            if (!backAgain) p.putWhole(encode(before), p.at(PREV));
        }
        if (guard && !old.isEmpty()) {
            // an unproven change already: the list to go back to is still the one from before it
            String base = has(names, p.at(ARMED)) ? decode(p.read(p.at(ARMED))) : old;
            List<String> unproven = new ArrayList<>();
            if (!changedFile.isEmpty()) unproven.add(changedFile);
            if (has(names, p.at(ARMED))) {
                Set<String> both = new LinkedHashSet<>(order(dir, old));
                both.retainAll(order(dir, now));
                for (String q : order(dir, base)) if (!both.contains(q) && !q.endsWith(OURS)) unproven.add(q);
            }
            String back = switched(base, x -> {
                for (String q : unproven) if (sameFile(dir, x.path, q)) return true;
                return false;
            }, false);
            if (!has(names, p.at(ARMED)) || !back.equals(base)) p.putWhole(encode(back), p.at(ARMED));
            if (has(names, p.at(FAILED))) p.client().delete(p.at(FAILED));
        }
        if (upload != null) upload.run();
        if (!now.equals(old)) {
            try {
                p.putWhole(encode(now), p.at(LIST));
            } catch (IOException e) {
                throw new ToolException(PLUGIN_LIST_NOT_WRITTEN, "", e);
            }
            if (keptOne && backAgain) p.putWhole(encode(old), p.at(PREV));
        }
        return guard && !old.isEmpty();     // without an old list there is nothing to put back
    }

    /** Switches every line of this plugin (same file) on or off. */
    public Advice setOn(String path, boolean on, boolean force) throws IOException {
        dir = p.at(FOLDER);
        String text = list();
        if (!on && !force) for (Line x : lines(text)) if (x.ours() && sameFile(dir, x.path, path)) throw new ToolException(PLUGIN_OURS);
        String now = switched(text, x -> sameFile(dir, x.path, path), on);
        boolean guard = !now.equals(text) && apply(text, now, "", null, false);
        return advice(dir, text, now, guard, "");
    }

    static void checkPrx(byte[] d, String name) throws ToolException {
        if (d.length >= 4 && d[0] == '~' && d[1] == 'P' && d[2] == 'S' && d[3] == 'P') return;
        if (d.length >= 18 && d[0] == 0x7F && d[1] == 'E' && d[2] == 'L' && d[3] == 'F' && d[16] == (byte) 0xA0 && d[17] == (byte) 0xFF) return;
        throw new ToolException(PLUGIN_NOT_PRX, name);
    }

    /** Where ARK may start a plugin: vsh umd homebrew game pops always, or a game ID. */
    public static final String[] PLACES = {"vsh", "game", "umd", "homebrew", "pops"};

    /** Copies the .prx to ms0:/SEPLUGINS/NAME/ and adds its lines, switched on. */
    public Advice install(String fileName, byte[] data, List<String> places) throws IOException {
        dir = p.at(FOLDER);
        if (!fileName.toLowerCase(Locale.ROOT).endsWith(".prx") || fileName.contains("/"))
            throw new ToolException(PLUGIN_NOT_PRX, fileName);
        checkPrx(data, fileName);
        String target = p.at(FOLDER) + "/" + fileName.substring(0, fileName.length() - 4) + "/" + fileName;
        if (!PATH_OK.matcher(afterDevice(target)).matches() || target.length() > 120)
            throw new ToolException(PLUGIN_BAD_PATH, target);
        if (target.toLowerCase(Locale.ROOT).endsWith(OURS)) throw new ToolException(PLUGIN_OURS);
        String text = list();
        for (Line x : lines(text))
            if (PspFiles.base(full(dir, x.path)).equalsIgnoreCase(fileName) && !full(dir, x.path).equalsIgnoreCase(target))
                throw new ToolException(PLUGIN_DUPLICATE, x.path);
        boolean there = p.exists(target);
        boolean replaced = there && !Arrays.equals(p.read(target), data);
        boolean send = !there || replaced;
        Set<String> levels = new LinkedHashSet<>(places);
        String now = switched(text, x -> sameFile(dir, x.path, target) && levels.contains(x.where.toLowerCase(Locale.ROOT)), true);
        String eol = text.contains("\r\n") ? "\r\n" : "\n";
        for (String w : levels) {
            boolean have = false;
            for (Line x : lines(now)) have |= sameFile(dir, x.path, target) && x.where.equalsIgnoreCase(w);
            if (!have) now += (!now.isEmpty() && !now.endsWith("\n") ? eol : "") + w + ", " + target + ", on" + eol;
        }
        String touched = send ? target : "";
        if (now.equals(text) && !send) return new Advice(Advice.Kind.NOTHING_NEW, "");
        boolean guard = apply(text, now, touched, !send ? null : () -> {
            if (replaced) savePrx(target);
            p.mkdirs(PspFiles.folder(target));
            p.putWhole(data, target);
        }, false);
        return advice(dir, text, now, guard, touched);
    }

    /** Takes the plugin's lines out; files: deletes the .prx too (a copy stays on the phone). */
    public Advice remove(String path, boolean files) throws IOException {
        dir = p.at(FOLDER);
        String text = list();
        String whole = full(dir, path);
        List<String> rows = new ArrayList<>();
        for (String row : text.split("\n", -1)) {
            Line x = parse(row);
            if (x != null && sameFile(dir, x.path, path)) {
                if (x.ours()) throw new ToolException(PLUGIN_OURS);
                continue;
            }
            rows.add(row);
        }
        String now = String.join("\n", rows);
        boolean guard = apply(text, now, "", null, false);
        if (files && whole.toLowerCase(Locale.ROOT).matches("(ms|ef)0:/.*") && p.exists(whole)) {
            savePrx(whole);
            p.client().delete(whole);
        }
        return advice(dir, text, now, guard, "");
    }

    public static final class Rolled {
        public final Advice advice;
        /** Plugins switched on in the list that are not on the card. */
        public final List<String> missing;

        Rolled(Advice advice, List<String> missing) {
            this.advice = advice;
            this.missing = missing;
        }
    }

    /** The list from before the last change (stamp null), or one from the phone's history. */
    public Rolled rollback(String stamp) throws IOException {
        dir = p.at(FOLDER);
        String text = p.exists(p.at(LIST)) ? list() : "";
        Set<String> names = names();
        String now;
        if (stamp != null) now = decode(PspFiles.readLocal(new File(history, stamp + ".txt")));
        else if (has(names, p.at(PREV))) now = decode(p.read(p.at(PREV)));
        else throw new ToolException(PLUGIN_NO_PREVIOUS);
        boolean ours = false;
        for (Line x : lines(now)) ours |= x.ours() && x.on() && forXmb(x.where);
        if (!ours) throw new ToolException(PLUGIN_NO_PSPDB);
        if (now.equals(text)) return new Rolled(new Advice(Advice.Kind.NOTHING_NEW, ""), new ArrayList<>());
        // the change on trial is judged by hand; the list that did boot stays the one to go back to
        if (has(names, p.at(TRYING))) p.rename(p.at(TRYING), p.at(ARMED), true);
        boolean guard = apply(text, now, "", null, true);
        return new Rolled(advice(dir, text, now, guard, ""), gone(now));
    }

    private List<String> gone(String text) {
        Map<String, String> wanted = new LinkedHashMap<>();
        for (Line x : lines(text)) {
            String f = full(dir, x.path).replaceAll("/+", "/");
            if (x.on() && !x.path.isEmpty() && f.toLowerCase(Locale.ROOT).matches("(ms|ef)0:/.*") && f.matches("[\\x20-\\x7e]+"))
                wanted.put(f.toLowerCase(Locale.ROOT), f);
        }
        List<String> out = new ArrayList<>();
        for (String f : wanted.values()) {
            try {
                if (!p.exists(f)) out.add(f);
            } catch (IOException e) {
                break;      // only for a warning: the list is back already
            }
        }
        return out;
    }

    /** Keeps the last change without waiting for a boot to prove it. */
    public void confirm() throws IOException {
        dir = p.at(FOLDER);
        Set<String> names = names();
        for (String f : new String[]{p.at(TRYING), p.at(ARMED), p.at(FAILED)}) if (has(names, f)) p.client().delete(f);
    }
}
