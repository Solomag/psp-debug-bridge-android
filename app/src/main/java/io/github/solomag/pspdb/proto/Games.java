package io.github.solomag.pspdb.proto;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

/** What can be started from the Memory Stick; ISO and PSP/GAME may have one level of category folders. */
public final class Games {
    public static final String ISO = "ms0:/ISO/", HOMEBREW = "ms0:/PSP/GAME/";

    private Games() {
    }

    /** Full paths: ISO/CSO files, then the EBOOT.PBP of homebrew. One request per folder; stops between two of them. */
    public static List<String> find(PspClient c, BooleanSupplier stop) throws IOException {
        List<String> out = new ArrayList<>();
        for (String drive : c.drives()) find(c, stop, drive, out);
        return out;
    }

    private static void find(PspClient c, BooleanSupplier stop, String drive, List<String> out) throws IOException {
        String ISO = drive + Games.ISO.substring(4), HOMEBREW = drive + Games.HOMEBREW.substring(4);
        for (DirEntry e : sorted(c, stop, drive + "/ISO")) {
            String p = ISO + e.name;
            if (!e.dir && PspText.isIso(e.name)) out.add(p);
            else if (e.dir && !e.name.equalsIgnoreCase("VIDEO"))
                for (DirEntry in : sorted(c, stop, p)) if (!in.dir && PspText.isIso(in.name)) out.add(p + "/" + in.name);
        }
        for (DirEntry e : sorted(c, stop, drive + "/PSP/GAME")) {
            if (!e.dir) continue;
            List<DirEntry> inside = sorted(c, stop, HOMEBREW + e.name);
            if (addEboot(out, HOMEBREW + e.name, inside)) continue;
            for (DirEntry in : inside)
                if (in.dir) addEboot(out, HOMEBREW + e.name + "/" + in.name, sorted(c, stop, HOMEBREW + e.name + "/" + in.name));
        }
    }

    /** How the list names a path: without the common folder and the file name every homebrew has. */
    public static String title(String path) {
        return PspText.isIso(path) ? path.substring(ISO.length()) : path.substring(HOMEBREW.length(), path.lastIndexOf('/'));
    }

    private static boolean addEboot(List<String> out, String dir, List<DirEntry> inside) {
        for (DirEntry e : inside) {
            if (!e.dir && e.name.equalsIgnoreCase("EBOOT.PBP")) {
                out.add(dir + "/" + e.name);
                return true;
            }
        }
        return false;
    }

    private static List<DirEntry> sorted(PspClient c, BooleanSupplier stop, String dir) throws IOException {
        if (stop.getAsBoolean()) throw new PspException(PspException.Kind.CANCELLED, "cancelled");
        List<DirEntry> out;
        try {
            out = c.list(dir);
        } catch (PspException e) {
            // no such folder, or one too deep for the plugin
            if (e.kind == PspException.Kind.REMOTE || e.kind == PspException.Kind.PATH_TOO_LONG) return new ArrayList<>();
            throw e;
        }
        out.removeIf(e -> e.badName);
        out.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
        return out;
    }
}
