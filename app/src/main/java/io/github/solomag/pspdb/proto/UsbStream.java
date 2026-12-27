package io.github.solomag.pspdb.proto;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** The plugin's own USB device as a stream: the rules of rc_protocol.h over plain bulk transfers. */
public final class UsbStream implements Link {
    /** The bulk endpoints; the Android part and the test's fake device implement it. */
    public interface Pipe {
        /** Vendor request 0x41 without data. */
        void control(int request, int value) throws IOException;

        void write(byte[] data, int off, int len) throws IOException;

        /** One transfer into buf (a multiple of 64 long). -1 = nothing yet; the data is not lost then. */
        int read(byte[] buf, int timeoutMs) throws IOException;

        void close();
    }

    static final int PACKET = 64;
    static final int REQ_RESET = 1;
    static final int RESET_ACK = -30;
    private static final int PIECE = 16384;
    private static final int SLICE_MS = 250;
    /** How long a new session waits: a held button or a file write may end first. */
    static int ackMs = 8000;

    private final Pipe pipe;
    private final byte[] in = new byte[PIECE];
    private int pos, end;
    private int timeoutMs = 40_000;
    private volatile boolean aborted;

    /** Starts a new session: the PSP drops what an earlier program left half done. */
    public UsbStream(Pipe pipe, int session) throws IOException {
        this.pipe = pipe;
        try {
            pipe.control(REQ_RESET, session & 0xFFFF);
            skipToAck(session & 0xFFFF);
        } catch (IOException e) {
            pipe.close();
            throw e;
        }
    }

    private void skipToAck(int session) throws IOException {
        byte[] ack = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(PspClient.RESP_MAGIC).putInt(RESET_ACK).putInt(session).array();
        long limit = System.nanoTime() + ackMs * 1_000_000L;
        int matched = 0;
        while (System.nanoTime() < limit) {
            if (pos == end && !fill(SLICE_MS)) continue;
            while (pos < end) {
                byte b = in[pos++];
                // the ack's first byte appears nowhere else in it, so a mismatch restarts simply
                matched = b == ack[matched] ? matched + 1 : b == ack[0] ? 1 : 0;
                if (matched == ack.length) return;
            }
        }
        throw new PspException(PspException.Kind.NO_ANSWER, "no reply to a new USB session");
    }

    private boolean fill(int ms) throws IOException {
        if (aborted) throw new PspException(PspException.Kind.CANCELLED, "aborted");
        int n = pipe.read(in, ms);
        if (n <= 0) return false;
        pos = 0;
        end = n;
        return true;
    }

    @Override public void send(byte[] data, int off, int len) throws IOException {
        // a message whose length is a multiple of 64 would not end the PSP's read: its last byte goes alone
        boolean split = len > 0 && len % PACKET == 0;
        int body = split ? len - 1 : len;
        for (int done = 0; done < body; ) {
            if (aborted) throw new PspException(PspException.Kind.CANCELLED, "aborted");
            int n = Math.min(PIECE, body - done);
            pipe.write(data, off + done, n);
            done += n;
        }
        if (split) pipe.write(data, off + len - 1, 1);
    }

    @Override public void readFully(byte[] buf, int off, int len) throws IOException {
        long limit = System.nanoTime() + timeoutMs * 1_000_000L;
        while (len > 0) {
            if (pos == end) {
                if (!fill(SLICE_MS)) {
                    if (System.nanoTime() > limit) throw new PspException(PspException.Kind.TIMEOUT, "no answer");
                    continue;
                }
                limit = System.nanoTime() + timeoutMs * 1_000_000L;
            }
            int n = Math.min(len, end - pos);
            System.arraycopy(in, pos, buf, off, n);
            pos += n;
            off += n;
            len -= n;
        }
    }

    @Override public void setReadTimeout(int ms) {
        timeoutMs = ms;
    }

    @Override public int idleLimitMs() {
        return 0;
    }

    /** Not a multiple of 64, so that each piece ends the PSP's read by itself. */
    @Override public int putWindow() {
        return 65535;
    }

    /**
     * One piece at a time: the PSP takes no data while its acknowledgement waits to be read, and nothing reads
     * here while a write runs, so writing ahead would stop both sides.
     */
    @Override public int putAhead() {
        return 65535;
    }

    @Override public void abort() {
        aborted = true;
    }

    @Override public void close() {
        pipe.close();
    }
}
