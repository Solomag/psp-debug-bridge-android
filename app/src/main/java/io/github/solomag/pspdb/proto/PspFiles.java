package io.github.solomag.pspdb.proto;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Collection;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** File operations the save and plugin tools share; the logic of pc/pspfiles.py. */
public final class PspFiles {
    static final int CMD_COPY = 20, CMD_RENAME = 45, CMD_HASH = 46, CMD_SWAP = 47;
    private static final Pattern BAD_NAME = Pattern.compile(
            "[<>:\"/\\\\|?*\\x00-\\x1f\\ufffd]|[. ]$|^$|^(con|prn|aux|nul|com\\d|lpt\\d)(\\.|$)", Pattern.CASE_INSENSITIVE);

    static long pauseMs = 1000;
    private final PspClient c;
    private Boolean commands;       // has the plugin RENAME, HASH, SWAP and the PLUGINS.TXT guard?

    /** See {@link PspClient#at}; without a PSP the path stays. */
    public String at(String path) throws IOException {
        return c == null ? path : c.at(path);
    }

    public PspFiles(PspClient client) {
        c = client;
    }

    PspClient client() {
        return c;
    }

    public boolean supported() throws IOException {
        if (commands == null) commands = c.request(CMD_RENAME, 0, 0, 0, null).status == -2;
        return commands;
    }

    void needSupport() throws IOException {
        if (!supported()) throw new ToolException(ToolException.Code.OLD_PLUGIN, "2.10");
    }

    static byte[] encoded(String path) throws ToolException {
        byte[] e = path.getBytes(StandardCharsets.UTF_8);
        if (e.length > PspClient.PATH_MAX) throw new ToolException(ToolException.Code.PATH_TOO_LONG, path);
        return e;
    }

    /** Usable as a file name on the phone, and cannot lead out of its folder. */
    public static boolean safeName(String name) {
        return !BAD_NAME.matcher(name).find();
    }

    static String base(String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    static String folder(String path) {
        return path.substring(0, Math.max(0, path.lastIndexOf('/')));
    }

    Map<String, DirEntry> listing(String folder) throws IOException {
        String f = folder.replaceAll("/+$", "") + "/";
        encoded(f);
        Map<String, DirEntry> out = new LinkedHashMap<>();
        for (DirEntry e : c.list(f)) out.put(e.name, e);
        return out;
    }

    /** The entry as the card spells it (FAT names have no case), or null. */
    static String find(Collection<String> names, String name) {
        for (String n : names) if (n.equalsIgnoreCase(name)) return n;
        return null;
    }

    /** Looked up folder by folder: a listing that fails for another reason is an error, not a no. */
    boolean exists(String path) throws IOException {
        String[] parts = path.split("/");
        String at = parts[0];
        for (int i = 1; i < parts.length; i++) {
            String name = find(listing(at).keySet(), parts[i]);
            if (name == null) return false;
            at += "/" + name;
        }
        return true;
    }

    /** A whole file; tried again when the link breaks. */
    byte[] read(String path) throws IOException {
        encoded(path);
        for (int attempt = 0; ; attempt++) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try {
                c.get(path, out, (d, t) -> true);
                return out.toByteArray();
            } catch (PspException e) {
                if (e.isRefusal() || e.kind == PspException.Kind.CANCELLED || attempt == 2) throw e;
                c.close();
                pause();
            }
        }
    }

    void put(byte[] data, String path, boolean verify) throws IOException {
        encoded(path);
        c.put(path, new ByteArrayInputStream(data), data.length, (d, t) -> true, new PspClient.Upload());
        if (verify && !Arrays.equals(read(path), data)) throw new ToolException(ToolException.Code.VERIFY, path);
    }

    /** Size and SHA-1 of a file, read on the PSP. */
    Saves.FileSum sha1(String path) throws IOException {
        byte[] p = encoded(path);
        PspClient.Reply r;
        for (int attempt = 0; ; attempt++) {
            try {
                r = c.request(CMD_HASH, p.length, 0, 0, p);
                break;
            } catch (PspException e) {              // harmless to repeat
                if (e.isRefusal() || attempt == 2) throw e;
                c.close();
                pause();
            }
        }
        if (r.status < 0 || r.data.length != 20) throw failed("read " + path, r.status);
        return new Saves.FileSum(r.status, hex(r.data));
    }

    /** Within one folder; with replace the new name may exist. */
    void rename(String old, String now, boolean replace) throws IOException {
        byte[] a = encoded(old), b = encoded(now);
        PspClient.Reply r;
        try {
            r = c.request(CMD_RENAME, a.length, b.length, replace ? 1 : 0, join(a, b));
        } catch (PspException e) {
            if (e.isRefusal()) throw e;
            c.close();                              // sent, no answer: it may have been done
            pause();
            Collection<String> names = listing(folder(old)).keySet();
            if (find(names, base(old)) != null || find(names, base(now)) == null) throw e;
            return;
        }
        if (r.status < 0) throw failed("rename " + old, r.status);
    }

    /** path becomes old and now becomes path, in one go on the PSP. */
    void swap(String now, String path, String old) throws IOException {
        encoded(now);
        encoded(path);
        encoded(old);
        byte[] names = (now + "\n" + path + "\n" + old).getBytes(StandardCharsets.UTF_8);
        PspClient.Reply r;
        try {
            r = c.request(CMD_SWAP, names.length, 0, 0, names);
        } catch (PspException e) {
            if (e.isRefusal()) throw e;
            c.close();
            pause();
            Collection<String> have = listing(folder(path)).keySet();
            if (find(have, base(now)) != null || find(have, base(path)) == null) throw e;
            return;
        }
        if (r.status < 0) throw failed("replace " + path, r.status);
    }

    /** A copy made by the PSP itself; returns the status. */
    int copy(String from, String to) throws IOException {
        byte[] a = encoded(from), b = encoded(to);
        return c.request(CMD_COPY, a.length, b.length, 0, join(a, b)).status;
    }

    /** Writes a file so that path is either the old one or the whole new one. */
    void putWhole(byte[] data, String path) throws IOException {
        String tmp = path + ".new";
        encoded(tmp);
        try {
            put(data, tmp, true);
        } catch (IOException e) {
            try {
                c.delete(tmp);
            } catch (IOException ignored) {
                // the failure of the upload is the one to tell
            }
            throw e;
        }
        if (supported()) {
            rename(tmp, path, true);
            return;
        }
        // an older plugin: the PSP copies it over by itself, a lost link cannot cut that short
        int st;
        try {
            st = copy(tmp, path);
        } catch (PspException e) {
            if (e.isRefusal()) throw e;
            c.close();                              // sent, no answer: the comparison below tells
            pause();
            st = 0;
        }
        if (st == -1) {                             // older still, without COPY; it did not read the names either
            c.close();
            put(data, path, true);
        } else if (st < 0 || !Arrays.equals(read(path), data)) {
            throw new ToolException(ToolException.Code.VERIFY, path);
        }
        c.delete(tmp);
    }

    /**
     * Puts the uploaded tmp (size bytes) in place of path, in the same folder. False when the plugin can
     * neither rename nor copy: nothing has changed then.
     */
    public boolean takeOver(String tmp, String path, long size) throws IOException {
        if (supported()) {
            rename(tmp, path, true);
            return true;
        }
        int st;
        try {
            st = copy(tmp, path);
        } catch (PspException e) {
            if (e.isRefusal()) throw e;
            c.close();                              // sent, no answer: the size below tells
            awaitCopy(folder(path), size);
            st = 0;
        }
        if (st == -1) {                             // no COPY; it did not read the names either
            c.close();
            return false;
        }
        if (st < 0) throw failed("replace " + path, st);
        DirEntry now = null;
        for (DirEntry e : listing(folder(path)).values()) if (!e.dir && e.name.equalsIgnoreCase(base(path))) now = e;
        if (now == null || now.size != size) throw new ToolException(ToolException.Code.VERIFY, path);
        try {
            c.delete(tmp);
        } catch (IOException ignored) {
            // the file is in place; the spare copy does no harm
        }
        return true;
    }

    void mkdirs(String path) throws IOException {
        int colon = path.indexOf(":/");
        String at = path.substring(0, colon + 1);
        for (String part : path.substring(colon + 2).split("/")) {
            if (part.isEmpty()) continue;
            at += "/" + part;
            c.mkdir(at);
        }
    }

    static ToolException failed(String what, int status) {
        return new ToolException(ToolException.Code.PSP_FILE, what + String.format(Locale.ROOT, ": 0x%08X", status));
    }

    static byte[] join(byte[] a, byte[] b) {
        byte[] out = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    /** An older plugin copies with the link held: it answers nothing else until the copy is over. */
    private void awaitCopy(String folder, long size) {
        long end = System.nanoTime() + (60_000 + size / 50) * 1_000_000;
        do {
            pause();
            try {
                c.list(folder);
                return;
            } catch (IOException e) {
                c.close();
            }
        } while (System.nanoTime() < end && !Thread.currentThread().isInterrupted());
    }

    private static void pause() {
        try {
            Thread.sleep(pauseMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ---------------------------------------------------------------- the phone's side

    /** On the disk before it gets its name. */
    static void writeLocal(File path, byte[] data) throws IOException {
        File dir = path.getAbsoluteFile().getParentFile();
        if (!dir.isDirectory() && !dir.mkdirs()) throw new ToolException(ToolException.Code.LOCAL_IO, dir.getPath());
        File tmp = new File(dir, path.getName() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(data);
            out.flush();
            out.getFD().sync();
        }
        if (!tmp.renameTo(path)) throw new ToolException(ToolException.Code.LOCAL_IO, path.getPath());
    }

    static byte[] readLocal(File f) throws IOException {
        try (RandomAccessFile in = new RandomAccessFile(f, "r")) {
            long n = in.length();
            if (n > 64 << 20) throw new ToolException(ToolException.Code.LOCAL_IO, f.getName());
            byte[] b = new byte[(int) n];
            in.readFully(b);
            return b;
        }
    }

    static String digest(byte[] data) {
        try {
            return hex(MessageDigest.getInstance("SHA-1").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String hex(byte[] b) {
        StringBuilder s = new StringBuilder(b.length * 2);
        for (byte x : b) s.append(Character.forDigit(x >> 4 & 15, 16)).append(Character.forDigit(x & 15, 16));
        return s.toString();
    }

    /** The time now; if that would not sort after all used ones, the last one with a number added. */
    static String newStamp(Collection<String> used) {
        String now = new SimpleDateFormat("yyyy-MM-dd_HHmmss", Locale.ROOT).format(new Date());
        String last = "";
        for (String u : used) if (u.compareTo(last) > 0) last = u;
        if (now.compareTo(last) > 0) return now;
        String time = last.substring(last.indexOf('_') + 1);
        int dash = time.indexOf('-');
        int n = dash < 0 ? 1 : Integer.parseInt(time.substring(dash + 1));
        return last.substring(0, 10) + "_" + (dash < 0 ? time : time.substring(0, dash)) + String.format(Locale.ROOT, "-%03d", n + 1);
    }

    /** "2026-12-23_194501" as "2026-12-23 19:45:01". */
    public static String stampText(String s) {
        return s.length() < 17 ? s : s.substring(0, 10) + " " + s.substring(11, 13) + ":" + s.substring(13, 15) + ":" + s.substring(15);
    }

    /** The text values of a PARAM.SFO; empty when it is not one. */
    static Map<String, String> parseSfo(byte[] data) {
        Map<String, String> out = new LinkedHashMap<>();
        try {
            ByteBuffer b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
            if (b.getInt(0) != 0x46535000) return out;
            int keys = b.getInt(8), values = b.getInt(12), count = b.getInt(16);
            for (int i = 0; i < Math.min(count, 256); i++) {
                int at = 20 + 16 * i;
                int koff = b.getShort(at) & 0xFFFF, fmt = b.getShort(at + 2) & 0xFFFF, size = b.getInt(at + 4), voff = b.getInt(at + 12);
                if (fmt != 0x0204) continue;
                int k = keys + koff, end = k;
                while (data[end] != 0) end++;
                int v = values + voff, stop = v;
                while (stop < Math.min(data.length, v + size) && data[stop] != 0) stop++;
                out.put(new String(data, k, end - k, StandardCharsets.US_ASCII), new String(data, v, stop - v, StandardCharsets.UTF_8));
            }
        } catch (IndexOutOfBoundsException e) {
            // cut short: what was read so far
        }
        return out;
    }

    static void delete(File f) {
        File[] in = f.listFiles();
        if (in != null) for (File x : in) delete(x);
        f.delete();
    }

    static void copyTo(File f, OutputStream out) throws IOException {
        out.write(readLocal(f));
    }
}
