package io.github.solomag.pspdb.proto;

/**
 * What the on-screen pad holds, and what to tell the PSP between two pictures. The view writes from the
 * main thread, the connection thread asks {@link #next}.
 */
public final class PadState {
    public static final int SELECT = 0x1, START = 0x8, UP = 0x10, RIGHT = 0x20, DOWN = 0x40, LEFT = 0x80,
            L = 0x100, R = 0x200, TRIANGLE = 0x1000, CIRCLE = 0x2000, CROSS = 0x4000, SQUARE = 0x8000,
            VOL_UP = 0x100000, VOL_DOWN = 0x200000, NOTE = 0x800000;
    private static final int STICK_ON = 1 << 16;
    private static final long REFRESH_NS = 500_000_000L;

    public static final class Command {
        public final int buttons, holdMs, stick;

        Command(int buttons, int holdMs, int stick) {
            this.buttons = buttons;
            this.holdMs = holdMs;
            this.stick = stick;
        }
    }

    private int mask;           // fingers down now
    private int latched;        // pressed since the last command: a tap shorter than a picture still counts
    private int dropped;        // let go since the last command
    private int stick;
    private boolean home;
    private int sentButtons, sentStick;
    private long sentAt;

    public synchronized void buttons(int now) {
        latched |= now & ~mask;
        dropped |= mask & ~now;
        mask = now;
    }

    /** x, y from -1 to 1; 0, 0 lets go. */
    public synchronized void stick(float x, float y) {
        stick = x == 0 && y == 0 ? 0 : axis(x) | axis(y) << 8 | STICK_ON;
    }

    private static int axis(float v) {
        return Math.max(0, Math.min(255, (int) (128 + v * 127.5f)));
    }

    public synchronized void pressHome() {
        home = true;
    }

    public synchronized boolean takeHome() {
        boolean h = home;
        home = false;
        return h;
    }

    /** Everything let go, e.g. after a break: the PSP has released by itself. */
    public synchronized void reset() {
        mask = latched = dropped = stick = sentButtons = sentStick = 0;
        home = false;
    }

    /**
     * The command due now, or null. The PSP lets go by itself after holdMs (lost connection), so a held
     * button is refreshed; frameMs keeps the deadline well past a slow picture.
     */
    public synchronized Command next(long nowNs, long frameMs) {
        int want = mask | latched;
        // let go and pressed again between two commands: the PSP must see the gap
        int again = want & dropped & sentButtons;
        int out = want & ~again;
        boolean held = out != 0 || stick != 0;
        latched = again;
        dropped = 0;
        if (out == sentButtons && stick == sentStick && !(held && nowNs - sentAt > REFRESH_NS)) return null;
        sentButtons = out;
        sentStick = stick;
        sentAt = nowNs;
        return new Command(out, held ? (int) Math.max(1500, Math.min(5000, frameMs * 4)) : 0, stick);
    }
}
