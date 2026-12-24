package io.github.solomag.pspdb.proto;

import static io.github.solomag.pspdb.proto.ToolException.Code.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;

/** Button recording and replay on the PSP; the file is the text pc/pspmacro.py writes. */
public final class Macro {
    static final int CMD_MACRO = 27;
    static final int STATUS = 0, RECORD = 1, STOP = 2, PLAY = 3, READ = 4, LOAD = 5;
    public static final int IDLE = 0, RECORDING = 1, PLAYING = 2;
    static final int STEP = 8, MAX_STEPS = 2048, CHUNK = 64;
    private static final double FRAME_S = 1001.0 / 60000;
    private static final String HEADER = "# pspdb recording: frames (59.94 a second), buttons, stick (0..255)\n";

    private static final String[] NAMES = {"select", "start", "up", "right", "down", "left", "l", "r", "t", "o", "x", "s",
            "home", "note", "screen", "volup", "voldown"};
    private static final int[] BITS = {0x000001, 0x000008, 0x000010, 0x000020, 0x000040, 0x000080, 0x000100, 0x000200, 0x001000,
            0x002000, 0x004000, 0x008000, 0x010000, 0x800000, 0x400000, 0x100000, 0x200000};

    private Macro() {
    }

    private static PspClient.Reply call(PspClient c, int op, int arg, byte[] data) throws IOException {
        PspClient.Reply r = c.request(CMD_MACRO, op, arg, data == null ? 0 : data.length, data);
        if (r.status == -1) throw new ToolException(OLD_PLUGIN, "2.10");
        if (r.status == -2) throw new ToolException(MACRO_BUSY);
        if (r.status == -3) throw new ToolException(MACRO_EMPTY);
        if (r.status == -4) throw new ToolException(MACRO_TOO_LONG);
        if (r.status < 0) throw PspFiles.failed("record/replay", r.status);
        return r;
    }

    public static int state(PspClient c) throws IOException {
        byte[] d = call(c, STATUS, 0, null).data;
        return d.length < 12 ? IDLE : d[0];
    }

    public static void record(PspClient c) throws IOException {
        call(c, RECORD, 0, null);
    }

    public static void stop(PspClient c) throws IOException {
        call(c, STOP, 0, null);
    }

    /** Stops and returns the recording as text. */
    public static String finish(PspClient c) throws IOException {
        stop(c);
        byte[] d = call(c, READ, 0, null).data;
        if (d.length < STEP) throw new ToolException(MACRO_EMPTY);
        return toText(d);
    }

    public static void play(PspClient c, String text) throws IOException {
        byte[] d = fromText(text);
        for (int i = 0; i < d.length; i += CHUNK * STEP)
            call(c, LOAD, i / STEP, Arrays.copyOfRange(d, i, Math.min(d.length, i + CHUNK * STEP)));
        call(c, PLAY, 0, null);
    }

    static String toText(byte[] d) {
        StringBuilder out = new StringBuilder(HEADER);
        for (int i = 0; i + STEP <= d.length; i += STEP) {
            int frames = (d[i] & 0xFF) | (d[i + 1] & 0xFF) << 8, lx = d[i + 2] & 0xFF, ly = d[i + 3] & 0xFF;
            int mask = (int) MemScan.raw(Arrays.copyOfRange(d, i + 4, i + 8), 0, 4);
            StringBuilder held = new StringBuilder();
            for (int k = 0; k < BITS.length; k++)
                if ((mask & BITS[k]) != 0) held.append(held.length() == 0 ? "" : "+").append(NAMES[k]);
            out.append(frames).append(' ').append(held.length() == 0 ? "-" : held);
            if (lx != 128 || ly != 128) out.append(' ').append(lx).append(' ').append(ly);
            out.append('\n');
        }
        return out.toString();
    }

    static byte[] fromText(String text) throws ToolException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        String[] lines = text.split("\n");
        for (int number = 1; number <= lines.length; number++) {
            String line = lines[number - 1];
            int hash = line.indexOf('#');
            String cut = (hash < 0 ? line : line.substring(0, hash)).trim();
            if (cut.isEmpty()) continue;
            String[] w = cut.split("\\s+");
            int frames, lx = 128, ly = 128, mask = 0;
            try {
                if (w.length != 2 && w.length != 4) throw new NumberFormatException();
                frames = Integer.parseInt(w[0]);
                if (w.length == 4) {
                    lx = Integer.parseInt(w[2]);
                    ly = Integer.parseInt(w[3]);
                }
                if (frames < 1 || lx < 0 || lx > 255 || ly < 0 || ly > 255) throw new NumberFormatException();
            } catch (NumberFormatException e) {
                throw new ToolException(MACRO_BAD, String.valueOf(number));
            }
            if (!w[1].equals("-"))
                for (String name : w[1].split("\\+")) {
                    int k = Arrays.asList(NAMES).indexOf(name.toLowerCase(java.util.Locale.ROOT));
                    if (k < 0) throw new ToolException(MACRO_BAD, String.valueOf(number));
                    mask |= BITS[k];
                }
            while (frames > 0) {                    // a step holds up to 65535 frames
                int n = Math.min(frames, 0xFFFF);
                for (int v : new int[]{n, n >> 8, lx, ly, mask, mask >> 8, mask >> 16, mask >>> 24}) out.write(v);
                frames -= n;
                if (out.size() > MAX_STEPS * STEP) throw new ToolException(MACRO_TOO_LONG);
            }
        }
        if (out.size() == 0) throw new ToolException(MACRO_EMPTY);
        return out.toByteArray();
    }

    /** How long a recording plays. */
    public static double seconds(String text) throws ToolException {
        byte[] d = fromText(text);
        long frames = 0;
        for (int i = 0; i < d.length; i += STEP) frames += (d[i] & 0xFF) | (d[i + 1] & 0xFF) << 8;
        return frames * FRAME_S;
    }
}
