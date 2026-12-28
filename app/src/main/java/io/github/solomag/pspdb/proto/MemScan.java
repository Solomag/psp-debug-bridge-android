package io.github.solomag.pspdb.proto;

import static io.github.solomag.pspdb.proto.ToolException.Code.*;

import java.io.IOException;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds a value in the PSP's memory by narrowing down, as cheat engines do; the logic of pc/pspscan.py.
 * All the work is on the phone: the PSP only sends memory. A step leaves the old scan as it was (for undo).
 */
public final class MemScan {
    static final int CMD_MEM = 22, CMD_PEEK = 23, CMD_POKE = 25, CMD_FREEZE = 26;
    static final int RAM_BASE = 0x08800000;     // CWCheat offsets count from here
    static final int CHUNK = 1024 * 1024, PAGE = 4096;
    private static final int FREEZE_ADD = 0, FREEZE_REMOVE = 1, FREEZE_CLEAR = 2, FREEZE_LIST = 3;

    public enum Type {
        U8(1), U16(2), U32(4), FLOAT(4);

        public final int width;

        Type(int width) {
            this.width = width;
        }
    }

    public enum Op { EQ, NE, GT, LT, CHANGED, SAME, UP, DOWN }

    public static final class Hit {
        public final int address;
        /** The bytes there, as an unsigned number. */
        public final long raw;

        Hit(int address, long raw) {
            this.address = address;
            this.raw = raw;
        }
    }

    public interface Progress {
        /** False stops the reading. */
        boolean on(long done, long total);
    }

    public final Type type;
    final int start;
    private final byte[] memory;    // as last read (only the found addresses are sure to be fresh)
    private final BitSet found;     // element numbers; null = every one
    public final int count;
    /** What ran when the scan started. */
    public final String game;
    private final String mode;

    private MemScan(Type type, int start, byte[] memory, BitSet found, String game, String mode) {
        this.type = type;
        this.start = start;
        this.memory = memory;
        this.found = found;
        this.count = found == null ? memory.length / type.width : found.cardinality();
        this.game = game;
        this.mode = mode;
    }

    /** The found addresses mean something only while what was scanned still runs. */
    public void sameGame(PspClient c) throws IOException {
        Map<String, String> now = c.info();
        if (!game.equals(now.getOrDefault("game", "")) || !mode.equals(now.getOrDefault("mode", "")))
            throw new ToolException(SCAN_GAME_CHANGED);
    }

    // ---------------------------------------------------------------- the PSP

    static byte[] peek(PspClient c, int address, int length) throws IOException {
        PspClient.Reply r = c.request(CMD_PEEK, address, length, 0, null);
        if (r.status < 0 || r.data.length != length) throw new ToolException(SCAN_REFUSED, hexAddress(address));
        return r.data;
    }

    /** Says whether the PSP still runs what the search began with; throws when it does not. */
    private interface Same {
        void check(PspClient c) throws IOException;
    }

    /** How often one part is read again after the link broke, and the pause before the first of them. */
    static final int RETRIES = 3;
    static long retryPauseMs = 1500;

    private static boolean linkBroke(PspException e) {
        switch (e.kind) {
            case LINK_LOST: case TIMEOUT: case UNREACHABLE: case NO_ANSWER: case REFUSED: case NO_NETWORK:
                return true;
            default:
                return false;
        }
    }

    /**
     * One part of the memory. A break of the link does not end the search: what is read so far stays,
     * the part is asked for again (the client connects anew) once the PSP shows the same game.
     */
    private static byte[] part(PspClient c, int address, int n, Same same, Runnable alive) throws IOException {
        for (int tries = 0; ; tries++) {
            try {
                if (tries > 0) same.check(c);
                return peek(c, address, n);
            } catch (PspException e) {
                if (tries >= RETRIES || !linkBroke(e)) throw e;
            }
            alive.run();
            try {
                Thread.sleep(retryPauseMs * (tries + 1));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ToolException(CANCELLED);
            }
            alive.run();
        }
    }

    private static void readInto(PspClient c, int address, byte[] to, int off, int length, Progress progress, Same same) throws IOException {
        for (int done = 0; done < length; ) {
            int at = done;
            Runnable alive = () -> {
                if (progress != null && !progress.on(at, length)) throw new Stopped();
            };
            int n = Math.min(CHUNK, length - done);
            try {
                alive.run();
                System.arraycopy(part(c, address + done, n, same, alive), 0, to, off + done, n);
            } catch (Stopped e) {
                throw new ToolException(CANCELLED);
            }
            done += n;
        }
    }

    private static final class Stopped extends RuntimeException {
        Stopped() {
            super(null, null, false, false);
        }
    }

    /** Start and size of a game's memory. */
    static int[] userMemory(PspClient c) throws IOException {
        PspClient.Reply r = c.request(CMD_MEM, 0, 0, 0, null);
        if (r.status < 0) throw new ToolException(OLD_PLUGIN, "2.7");
        for (String line : new String(r.data, java.nio.charset.StandardCharsets.UTF_8).split("\n")) {
            String[] f = line.trim().split("\\|");
            if (f.length == 7 && f[0].equals("P") && Long.parseLong(f[1], 16) == 2)
                return new int[]{(int) Long.parseLong(f[2], 16), (int) Long.parseLong(f[3], 16)};
        }
        throw new ToolException(SCAN_REFUSED, "no user memory");
    }

    /** value: what to look for, or null for every address. */
    public static MemScan start(PspClient c, Type type, String value, Progress progress) throws IOException {
        double[] want = value == null || value.isEmpty() ? null : textValue(value, type);
        int[] user = userMemory(c);
        Map<String, String> info = c.info();
        int length = user[1] - user[1] % type.width;
        if (length <= 0 || length > 64 << 20) throw new ToolException(SCAN_REFUSED, "range");
        byte[] memory = new byte[length];
        String game = info.getOrDefault("game", ""), mode = info.getOrDefault("mode", "");
        readInto(c, user[0], memory, 0, length, progress, again -> {
            Map<String, String> now = again.info();
            int[] u = userMemory(again);
            if (!game.equals(now.getOrDefault("game", "")) || !mode.equals(now.getOrDefault("mode", "")) || u[0] != user[0] || u[1] != user[1])
                throw new ToolException(SCAN_GAME_CHANGED);
        });
        BitSet found = null;
        if (want != null) {
            int n = length / type.width;
            found = new BitSet(n);
            for (int i = 0; i < n; i++) {
                double x = number(memory, i, type);
                if (want[1] > 0 ? x - want[0] >= -want[1] && x - want[0] <= want[1] : x == want[0]) found.set(i);
            }
        }
        return new MemScan(type, user[0], memory, found, game, mode);
    }

    /** The parts to read again when little is left, as {offset, length}; null: read all. */
    private List<int[]> pages() {
        if (found == null || count > 4096) return null;
        List<int[]> ranges = new ArrayList<>();
        for (int i = found.nextSetBit(0); i >= 0; i = found.nextSetBit(i + 1)) {
            int a = i * type.width / PAGE * PAGE;
            int[] last = ranges.isEmpty() ? null : ranges.get(ranges.size() - 1);
            if (last != null && a <= last[1] + 16 * PAGE) last[1] = Math.max(last[1], a + PAGE);      // close: one request
            else ranges.add(new int[]{a, a + PAGE});
        }
        long size = 0;
        for (int[] r : ranges) {
            r[1] = Math.min(r[1], memory.length) - r[0];
            size += r[1];
        }
        return ranges.size() > 256 || size > memory.length / 4 ? null : ranges;
    }

    /** The next step; value may be null or empty where the step takes none. */
    public MemScan refine(PspClient c, Op op, String value, Progress progress) throws IOException {
        boolean given = value != null && !value.isEmpty();
        boolean needs = op == Op.EQ || op == Op.NE || op == Op.GT || op == Op.LT;
        if (needs && !given) throw new ToolException(SCAN_VALUE);
        boolean takes = needs || op == Op.UP || op == Op.DOWN;
        double[] v = given && takes ? textValue(value, type) : null;
        sameGame(c);
        List<int[]> pages = pages();
        byte[] now;
        if (pages == null) {
            now = new byte[memory.length];
            readInto(c, start, now, 0, now.length, progress, this::sameGame);
        } else {
            now = memory.clone();
            for (int[] r : pages) {
                if (progress != null && !progress.on(0, 0)) throw new ToolException(CANCELLED);
                readInto(c, start + r[0], now, r[0], r[1], progress == null ? null : (a, b) -> progress.on(0, 0), this::sameGame);
            }
        }
        int n = memory.length / type.width;
        BitSet keep = new BitSet(n);
        double want = v == null ? 0 : v[0], tol = v == null ? 0 : v[1];
        for (int i = found == null ? 0 : found.nextSetBit(0); i >= 0 && i < n; i = found == null ? i + 1 : found.nextSetBit(i + 1)) {
            boolean ok;
            if (op == Op.CHANGED || op == Op.SAME) {
                ok = (raw(memory, i, type.width) == raw(now, i, type.width)) == (op == Op.SAME);
            } else {
                double x = number(now, i, type), old = number(memory, i, type);
                switch (op) {
                    case EQ: ok = x - want >= -tol && x - want <= tol; break;
                    case NE: ok = !(x - want >= -tol && x - want <= tol); break;
                    case GT: ok = x > want; break;
                    case LT: ok = x < want; break;
                    case UP: ok = x > old && (v == null || x - old - want >= -tol && x - old - want <= tol); break;
                    default: ok = x < old && (v == null || old - x - want >= -tol && old - x - want <= tol); break;
                }
            }
            if (ok) keep.set(i);
        }
        return new MemScan(type, start, now, keep, game, mode);
    }

    /** The first n found, with the values as they are now. */
    public List<Hit> first(PspClient c, int n) throws IOException {
        List<Hit> out = new ArrayList<>();
        int total = memory.length / type.width;
        for (int i = found == null ? 0 : found.nextSetBit(0); i >= 0 && i < total && out.size() < n;
             i = found == null ? i + 1 : found.nextSetBit(i + 1)) {
            int address = start + i * type.width;
            out.add(new Hit(address, raw(peek(c, address, type.width), 0, type.width)));
        }
        return out;
    }

    static long raw(byte[] m, int i, int width) {
        long v = 0;
        for (int k = width - 1; k >= 0; k--) v = v << 8 | (m[i * width + k] & 0xFF);
        return v;
    }

    private static double number(byte[] m, int i, Type type) {
        long r = raw(m, i, type.width);
        return type == Type.FLOAT ? Float.intBitsToFloat((int) r) : r;
    }

    public static String show(long raw, Type type) {
        if (type == Type.FLOAT) return String.valueOf(Float.intBitsToFloat((int) raw));
        return raw + String.format(Locale.ROOT, "  0x%0" + type.width * 2 + "X", raw);
    }

    /** The value as it can be typed back. */
    public static String typed(long raw, Type type) {
        if (type != Type.FLOAT) return Long.toString(raw);
        float f = Float.intBitsToFloat((int) raw);
        return Float.isNaN(f) || Float.isInfinite(f) ? "" : new java.math.BigDecimal(Float.toString(f)).toPlainString();
    }

    public static String hexAddress(int address) {
        return String.format(Locale.ROOT, "%08X", address);
    }

    // ---------------------------------------------------------------- values

    /** A whole number as the unsigned value of width bytes (negative: two's complement). */
    static long whole(String text, int width) throws ToolException {
        int bits = width * 8;
        String t = text.trim();
        boolean minus = t.startsWith("-");
        String digits = minus || t.startsWith("+") ? t.substring(1) : t;
        long v;
        try {
            v = digits.startsWith("0x") || digits.startsWith("0X") ? Long.parseLong(digits.substring(2), 16) : Long.parseLong(digits);
        } catch (NumberFormatException e) {
            throw new ToolException(SCAN_VALUE, text);
        }
        if (v < 0 || (minus ? v > 1L << (bits - 1) : v >= 1L << bits)) throw new ToolException(SCAN_VALUE, text);
        return (minus ? -v : v) & ((1L << bits) - 1);
    }

    /** {number, tolerance}: integers are exact; a float matches to half of the last digit typed. */
    static double[] textValue(String text, Type type) throws ToolException {
        if (type != Type.FLOAT) return new double[]{whole(text, type.width), 0};
        Matcher m = Pattern.compile("[-+]?\\d+(?:\\.(\\d*))?").matcher(text.trim().replace(',', '.'));
        if (!m.matches()) throw new ToolException(SCAN_VALUE, text);
        int digits = m.group(1) == null ? 0 : m.group(1).length();
        return new double[]{Double.parseDouble(m.group()), 0.5 * Math.pow(10, -digits)};
    }

    /** The value as the number that goes into memory. */
    public static long bits(String text, Type type) throws ToolException {
        if (type != Type.FLOAT) return whole(text, type.width);
        float f = (float) textValue(text, type)[0];
        if (Float.isInfinite(f)) throw new ToolException(SCAN_VALUE, text);
        return Float.floatToIntBits(f) & 0xFFFFFFFFL;
    }

    // ---------------------------------------------------------------- writing

    public static void poke(PspClient c, int address, long value, int width) throws IOException {
        int st = c.request(CMD_POKE, address, (int) value, width, null).status;
        if (st == -1) throw new ToolException(OLD_PLUGIN, "2.9");
        if (st < 0) throw new ToolException(SCAN_REFUSED, hexAddress(address));
    }

    public static final class Frozen {
        public final int address, width;
        public final long value;

        Frozen(int address, long value, int width) {
            this.address = address;
            this.value = value;
            this.width = width;
        }
    }

    private static PspClient.Reply freeze(PspClient c, int op, int address, long value, int width) throws IOException {
        PspClient.Reply r = c.request(CMD_FREEZE, address, (int) value, op << 8 | width, null);
        if (r.status == -1) throw new ToolException(OLD_PLUGIN, "2.10");
        if (r.status == -2) throw new ToolException(op == FREEZE_REMOVE ? SCAN_NOT_FROZEN : SCAN_REFUSED, hexAddress(address));
        if (r.status == -4) throw new ToolException(SCAN_FROZEN_FULL);
        if (r.status < 0) throw new ToolException(SCAN_REFUSED, hexAddress(address));
        return r;
    }

    /** The plugin writes the value every frame until unfrozen. */
    public static void freeze(PspClient c, int address, long value, int width) throws IOException {
        freeze(c, FREEZE_ADD, address, value, width);
    }

    public static void unfreeze(PspClient c, int address) throws IOException {
        freeze(c, FREEZE_REMOVE, address, 0, 0);
    }

    public static void unfreezeAll(PspClient c) throws IOException {
        freeze(c, FREEZE_CLEAR, 0, 0, 0);
    }

    public static List<Frozen> frozen(PspClient c) throws IOException {
        byte[] d = freeze(c, FREEZE_LIST, 0, 0, 0).data;
        List<Frozen> out = new ArrayList<>();
        for (int i = 0; i + 12 <= d.length; i += 12) {
            int k = i / 4;
            out.add(new Frozen((int) raw(d, k, 4), raw(d, k + 1, 4), (int) raw(d, k + 2, 4)));
        }
        return out;
    }
}
