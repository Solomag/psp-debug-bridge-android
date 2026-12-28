package io.github.solomag.pspdb.proto;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** What the plugin's texts and paths mean. */
public final class PspText {
    public static final String LOG = "ms0:/SEPLUGINS/pspdb/pspdb.log";
    public static final String CRASH_LOG = "ms0:/SEPLUGINS/pspdb/crash.log";
    private static final String CRASH_MARK = "=== crash";

    private PspText() {
    }

    static Map<String, String> keyValues(String text) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String line : text.split("\n")) {
            int eq = line.indexOf('=');
            if (eq > 0) out.put(line.substring(0, eq), line.substring(eq + 1).trim());
        }
        return out;
    }

    /** The last entry of crash.log. */
    public static String lastCrash(String log) {
        int i = log.lastIndexOf(CRASH_MARK);
        return (i < 0 ? log : log.substring(i)).trim();
    }

    public static boolean isIso(String path) {
        String p = path.toLowerCase(Locale.ROOT);
        return p.endsWith(".iso") || p.endsWith(".cso");
    }

    /** What the plugin can start: ISO/CSO, or an EBOOT.PBP under PSP/GAME. */
    public static boolean isRunnable(String path) {
        String p = path.toLowerCase(Locale.ROOT);
        return isIso(p) || p.endsWith("/eboot.pbp") && p.contains("/psp/game");
    }

    /** "ms0:/A/B" -> "ms0:/A"; the root ("ms0:/") stays. */
    public static String parent(String dir) {
        int i = dir.lastIndexOf('/');
        return i < 0 || dir.endsWith(":/") ? dir : dir.charAt(i - 1) == ':' ? dir.substring(0, i + 1) : dir.substring(0, i);
    }

    public static String child(String dir, String name) {
        return dir.endsWith("/") ? dir + name : dir + "/" + name;
    }

    /** Where a new file for dir/name is received before it replaces the old one. */
    public static String uploadName(String dir, String name) {
        String tmp = child(dir, name) + ".pspdb-new";
        if (tmp.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= PspClient.PATH_MAX) return tmp;
        return child(dir, "~pspdb.new");
    }

    /** A name FAT takes, made from any name; "" when nothing is left. */
    public static String safeName(String name) {
        return name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").replaceAll("[. ]+$", "").trim();
    }
}
