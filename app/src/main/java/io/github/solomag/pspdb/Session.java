package io.github.solomag.pspdb;

import android.os.Handler;
import android.os.Looper;
import io.github.solomag.pspdb.proto.Frame;
import io.github.solomag.pspdb.proto.PadState;
import io.github.solomag.pspdb.proto.PspClient;
import io.github.solomag.pspdb.proto.PspException;
import io.github.solomag.pspdb.proto.ToolException;
import java.io.IOException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * One PSP the user is connected to. All its traffic runs on one thread, in order: the plugin answers
 * one command at a time. The live picture is a task that queues itself again, so other commands get
 * their turn between two pictures. Callbacks come on the main thread and stop with {@link #end}.
 */
final class Session {
    interface Work<T> {
        T run(PspClient client) throws IOException;
    }

    interface Done<T> {
        void on(T result);
    }

    interface Fail {
        void on(IOException error);
    }

    interface Live {
        /** A new connection: what was pressed before it does not count. */
        void connected();

        void frame(Frame frame, float fps);

        /** The PSP has no picture to give now; the connection and the buttons work. */
        void refused(IOException error);

        /** The picture stopped; it is tried again by itself. */
        void broken(IOException error);
    }

    /** A slower picture would make a long press of a tap: the let-go is sent before it. */
    private static final long SLOW_FRAME_MS = 150;
    private static final long BACK_LIMIT_MS = 180_000, GONE_LIMIT_MS = 30_000;

    final String title;
    final boolean usb;
    final PadState pad = new PadState();
    /** The PSP's `id` (plugin 2.15), "" when it tells none, null until asked; the connection thread's. */
    volatile String console;
    private final PspClient client;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ScheduledThreadPoolExecutor thread = new ScheduledThreadPoolExecutor(1);
    private volatile boolean ended;
    private volatile boolean visible = true;
    private volatile int liveTurn;      // odd while a live picture runs; each start and stop changes it

    // the connection thread's own
    private boolean padHeld;
    private long nextShot;
    private long frameMs = 200;
    private int frames;
    private long framesSince;
    private float fps;

    Session(String title, boolean usb, PspClient.Connector connector) {
        this(title, usb, connector, "");
    }

    Session(String title, boolean usb, PspClient.Connector connector, String password) {
        this.title = title;
        this.usb = usb;
        client = new PspClient(connector);
        client.setPassword(password);
        thread.setRejectedExecutionHandler(new ThreadPoolExecutor.DiscardPolicy());
    }

    /** Commands asked for and not finished yet (the live picture is not one). */
    private final java.util.concurrent.atomic.AtomicInteger jobs = new java.util.concurrent.atomic.AtomicInteger();

    boolean busy() {
        return jobs.get() > 0;
    }

    private void jobDone() {
        if (jobs.decrementAndGet() == 0) main.post(() -> {
            if (!busy()) KeepService.stop();        // what was just reported may have started the next job
        });
    }

    <T> void run(Work<T> work, Done<T> done, Fail fail) {
        jobs.incrementAndGet();
        if (thread.isShutdown()) {
            jobDone();
            return;
        }
        thread.execute(() -> {
            try {
                T r = work.run(client);
                post(() -> done.on(r));
            } catch (IOException | RuntimeException | OutOfMemoryError x) {     // a file provider may throw anything
                IOException e = known(x);
                post(() -> fail.on(e));
            } finally {
                jobDone();
            }
            if (!visible) client.close();
        });
    }

    void post(Runnable r) {
        main.post(() -> {
            if (!ended) r.run();
        });
    }

    /** Makes the command in progress fail now (a cancelled transfer); the next one connects again. */
    void breakLink() {
        client.breakLink();
    }

    /** In the background the connection is given up: the plugin serves one client, and it may be another's turn. */
    void setVisible(boolean now) {
        visible = now;
        if (!now) thread.execute(client::close);
    }

    // ---------------------------------------------------------------- live picture

    void startLive(boolean half, Live live) {
        stopLive();
        int turn = ++liveTurn;
        thread.execute(() -> {
            frames = 0;
            fps = 0;
            framesSince = nextShot = System.nanoTime();
            step(turn, half, live);
        });
    }

    void stopLive() {
        if ((liveTurn & 1) == 0) return;
        liveTurn++;
        pad.reset();
        thread.execute(this::release);
    }

    private void release() {
        if (!padHeld) return;
        padHeld = false;
        if (!client.isOpen()) return;       // the PSP let go when the connection ended
        try {
            client.pad(0, 0, 0);
        } catch (IOException ignored) {
            // it lets go by itself at the deadline
        }
    }

    /** Tells the PSP what changed on the pad; returns the buttons newly pressed. */
    private int sendPad() throws IOException {
        PadState.Command c = pad.next(System.nanoTime(), frameMs);
        if (c == null) return 0;
        padHeld = c.holdMs > 0;
        client.pad(c.buttons, c.holdMs, c.stick);
        return c.pressed;
    }

    private void step(int turn, boolean half, Live live) {
        if (turn != liveTurn) return;
        try {
            if (!client.isOpen()) {
                client.connect();
                padHeld = false;
                pad.reset();                // taps made while nothing answered would all arrive at once
                post(() -> {
                    if (turn == liveTurn) live.connected();
                });
            }
            if (pad.takeHome()) client.home();
            int fresh = sendPad();
            while (fresh != 0 && frameMs > SLOW_FRAME_MS && pad.awaitRelease(fresh)) {
                int more = sendPad();           // another finger may have come down meanwhile
                fresh = fresh & pad.sent() | more;
            }
            long t = System.nanoTime();
            if (t < nextShot) {
                thread.schedule(() -> step(turn, half, live), 50, TimeUnit.MILLISECONDS);
                return;
            }
            Frame f;
            try {
                f = client.liveShot(half);
            } catch (PspException e) {
                if (!e.isRefusal()) throw e;
                // no memory or no screen for a moment: the buttons go on meanwhile
                frames = 0;
                framesSince = nextShot = System.nanoTime() + 1_000_000_000L;
                post(() -> {
                    if (turn == liveTurn) live.refused(e);
                });
                thread.execute(() -> step(turn, half, live));
                return;
            }
            long now = System.nanoTime();
            frameMs = Math.max((now - t) / 1_000_000, frameMs * 8 / 10);
            frames++;
            if (now - framesSince >= 2_000_000_000L) {
                fps = frames * 1e9f / (now - framesSince);
                frames = 0;
                framesSince = now;
            }
            float shown = fps;
            post(() -> {
                if (turn == liveTurn) live.frame(f, shown);
            });
            thread.execute(() -> step(turn, half, live));
        } catch (InterruptedException x) {
            Thread.currentThread().interrupt();     // the session ends
        } catch (IOException | RuntimeException | OutOfMemoryError x) {
            IOException e = known(x, ToolException.Code.PHONE_NO_MEMORY);
            if (!client.isOpen()) {         // a break: nothing may stay pressed, also not after the return
                padHeld = false;
                pad.reset();
            }
            post(() -> {
                if (turn == liveTurn) live.broken(e);
            });
            if (locked(e)) return;          // trying the same word again changes nothing
            thread.schedule(() -> step(turn, half, live), 1, TimeUnit.SECONDS);
        }
    }

    /** Set by the window: the PSP now asks for a password, or for another one (its ini changed). */
    volatile Fail onLocked;

    private boolean locked(IOException e) {
        if (!(e instanceof PspException)) return false;
        PspException.Kind k = ((PspException) e).kind;
        if (k != PspException.Kind.PASSWORD_NEEDED && k != PspException.Kind.PASSWORD_WRONG) return false;
        post(() -> {
            Fail f = onLocked;
            if (f != null && !ended) f.on(e);
        });
        return true;
    }

    /** After an unexpected failure the stream may be out of step. */
    private IOException known(Throwable e) {
        return known(e, ToolException.Code.SCAN_NO_MEMORY);
    }

    private IOException known(Throwable e, ToolException.Code noMemory) {
        if (e instanceof IOException) return (IOException) e;
        client.close();
        if (e instanceof OutOfMemoryError) return new ToolException(noMemory);
        return new PspException(PspException.Kind.LOCAL_IO, String.valueOf(e.getMessage()), e);
    }

    // ---------------------------------------------------------------- restarts

    /** Runs a command after which the PSP leaves, then waits until it answers again. */
    void leave(Work<Void> work, Runnable left, Runnable back, Fail fail) {
        thread.execute(() -> {
            try {
                work.run(client);
            } catch (IOException | RuntimeException x) {
                IOException e = known(x);
                post(() -> fail.on(e));
                return;
            }
            post(left);
            long now = System.nanoTime();
            thread.schedule(() -> waitBack(now, false, back, fail), 2, TimeUnit.SECONDS);
        });
    }

    private void waitBack(long since, boolean gone, Runnable back, Fail fail) {
        long ms = (System.nanoTime() - since) / 1_000_000;
        IOException why = null;
        try {
            client.connect();
        } catch (IOException | RuntimeException e) {
            why = known(e);
        }
        // an answer before it was seen gone is the old program's: it leaves a moment after replying
        if (why == null && (gone || ms > GONE_LIMIT_MS)) {
            if (!visible) client.close();
            post(back);
            return;
        }
        client.close();
        if (ended) return;
        if (locked(why)) return;
        if (ms > BACK_LIMIT_MS) {
            IOException last = why != null ? why : new PspException(PspException.Kind.UNREACHABLE, "not back");
            post(() -> fail.on(last));
            return;
        }
        boolean nowGone = gone || why != null;
        thread.schedule(() -> waitBack(since, nowGone, back, fail), 2, TimeUnit.SECONDS);
    }

    // ---------------------------------------------------------------- end

    void end() {
        if (ended) return;
        stopLive();
        ended = true;
        KeepService.stop();
        thread.execute(() -> {
            client.close();
            thread.shutdownNow();
        });
        // a command stuck in a dead connection does not hold the thread for long
        main.postDelayed(client::abort, 1500);
    }
}
