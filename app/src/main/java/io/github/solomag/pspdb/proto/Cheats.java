package io.github.solomag.pspdb.proto;

import static io.github.solomag.pspdb.proto.ToolException.Code.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A found address as a CWCheat code, added to a database on the card (TempAR reads the same format). */
public final class Cheats {
    /** Where CWCheat and TempAR keep theirs. */
    public static final String[] DATABASES = {"ms0:/seplugins/cwcheat/cheat.db", "ms0:/SEPLUGINS/TempAR/CHEAT.DB"};

    private final PspFiles p;

    public Cheats(PspFiles files) {
        p = files;
    }

    /** The databases that are on the card. */
    public java.util.List<String> databases() throws IOException {
        java.util.List<String> out = new java.util.ArrayList<>();
        for (String db : DATABASES) if (p.exists(p.at(db))) out.add(p.at(db));
        return out;
    }

    static String[] lines(int address, long value, int width, String name) throws ToolException {
        int off = address - MemScan.RAM_BASE;
        if (off < 0 || off >= 0x10000000) throw new ToolException(SCAN_REFUSED, MemScan.hexAddress(address));
        int kind = width == 1 ? 0 : width == 2 ? 1 : 2;
        return new String[]{"_C0 " + name, String.format(Locale.ROOT, "_L 0x%X%07X 0x%08X", kind, off, value)};
    }

    private static String dbId(String game) {
        return game.substring(0, 4) + "-" + game.substring(game.length() - 5);
    }

    /** The database with the code at the end of the game's section (made if missing); other bytes stay. */
    static byte[] add(byte[] old, String game, String[] code) {
        // ISO-8859-1 keeps every byte of the file; the new lines go in as UTF-8
        String db = new String(old, StandardCharsets.ISO_8859_1);
        String nl = db.contains("\r\n") || db.isEmpty() ? "\r\n" : "\n";
        StringBuilder add = new StringBuilder();
        for (String line : code) add.append(new String(line.getBytes(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1)).append(nl);
        Matcher head = Pattern.compile("^(?:\u00EF\u00BB\u00BF)?_S[ \\t]+" + Pattern.quote(dbId(game)) + "[ \\t]*\\r?$",
                Pattern.MULTILINE | Pattern.UNIX_LINES).matcher(db);
        boolean has = head.find();
        int after = has ? head.end() : 0;
        if (!db.isEmpty() && !db.endsWith("\n")) db += nl;
        String out;
        if (!has) {
            out = db + "_S " + dbId(game) + nl + "_G " + dbId(game) + nl + add;
        } else {
            Matcher next = Pattern.compile("^_S[ \\t]", Pattern.MULTILINE | Pattern.UNIX_LINES).matcher(db);
            int at = next.find(after) ? next.start() : db.length();
            out = db.substring(0, at) + add + db.substring(at);
        }
        return out.getBytes(StandardCharsets.ISO_8859_1);
    }

    /** DB.bak on the card, made once and known to be whole. */
    private void backup(String db, long size) throws IOException {
        String name = PspFiles.base(db) + ".bak";
        for (DirEntry e : p.listing(PspFiles.folder(db)).values()) {
            if (!e.name.equalsIgnoreCase(name)) continue;
            // cut short by a power loss: not something to rely on (our own codes add very little)
            if (size - e.size > 64 * 1024) throw new ToolException(CHEAT_BACKUP, db + ".bak");
            return;
        }
        boolean done = false;
        try {
            int st = p.copy(db, db + ".bak");
            if (st != size) throw PspFiles.failed("back up " + db, st);
            done = true;
        } finally {
            if (!done) {                // a half-made copy would pass for the backup next time
                try {
                    p.client().delete(db + ".bak");
                } catch (IOException ignored) {
                    // the failure above is the one to tell
                }
            }
        }
    }

    /** Adds the code under the running game's ID. */
    public void add(String db, int address, long value, int width, String codeName) throws IOException {
        String game = p.client().info().getOrDefault("game", "");
        if (!game.matches("[A-Z]{4}-?\\d{5}")) throw new ToolException(CHEAT_NO_GAME);
        String name = codeName.replaceAll("[\\r\\n]", " ").trim();
        String[] code = lines(address, value, width, name.isEmpty() ? MemScan.hexAddress(address) : name);
        byte[] old = p.read(db);
        backup(db, old.length);
        p.putWhole(add(old, game, code), db);       // the old one or the new one, never a part
    }
}
