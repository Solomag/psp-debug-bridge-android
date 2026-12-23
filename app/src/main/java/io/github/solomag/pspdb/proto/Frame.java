package io.github.solomag.pspdb.proto;

import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/** A picture of the PSP's screen, ARGB. */
public final class Frame {
    private static final int HEADER = 8;
    private static final int[][] LUT = new int[3][];

    public final int width, height;
    public final int[] pixels;

    private Frame(int width, int height, int[] pixels) {
        this.width = width;
        this.height = height;
        this.pixels = pixels;
    }

    /** rc_shot_hdr, then a zlib stream of 16-bit rows. */
    static Frame decode(byte[] data, int len) throws PspException {
        if (len < HEADER) throw broken("header");
        int w = u16(data, 0), h = u16(data, 2), fmt = u16(data, 4);
        if (w == 0 || h == 0 || w > 1024 || h > 1024 || fmt > 2) throw broken(w + "x" + h + " format " + fmt);
        byte[] raw = new byte[w * h * 2];
        Inflater z = new Inflater();
        try {
            z.setInput(data, HEADER, len - HEADER);
            int got = 0;
            while (got < raw.length) {
                int n = z.inflate(raw, got, raw.length - got);
                if (n == 0) throw broken("short: " + got + " of " + raw.length);
                got += n;
            }
        } catch (DataFormatException e) {
            throw broken(String.valueOf(e.getMessage()));
        } finally {
            z.end();
        }
        int[] lut = lut(fmt), px = new int[w * h];
        for (int i = 0; i < px.length; i++) px[i] = lut[(raw[2 * i] & 0xFF) | (raw[2 * i + 1] & 0xFF) << 8];
        return new Frame(w, h, px);
    }

    private static synchronized int[] lut(int fmt) {
        if (LUT[fmt] == null) {
            int[] t = new int[65536];
            for (int p = 0; p < t.length; p++) {
                int r, g, b;
                if (fmt == 0) {             // 565, red in the low bits
                    r = (p & 31) * 255 / 31; g = (p >> 5 & 63) * 255 / 63; b = (p >> 11 & 31) * 255 / 31;
                } else if (fmt == 1) {      // 5551
                    r = (p & 31) * 255 / 31; g = (p >> 5 & 31) * 255 / 31; b = (p >> 10 & 31) * 255 / 31;
                } else {                    // 4444
                    r = (p & 15) * 17; g = (p >> 4 & 15) * 17; b = (p >> 8 & 15) * 17;
                }
                t[p] = 0xFF000000 | r << 16 | g << 8 | b;
            }
            LUT[fmt] = t;
        }
        return LUT[fmt];
    }

    private static int u16(byte[] d, int i) {
        return (d[i] & 0xFF) | (d[i + 1] & 0xFF) << 8;
    }

    private static PspException broken(String why) {
        return new PspException(PspException.Kind.LINK_LOST, "bad picture: " + why);
    }
}
