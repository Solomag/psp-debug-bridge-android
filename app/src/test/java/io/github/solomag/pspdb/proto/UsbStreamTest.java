package io.github.solomag.pspdb.proto;

import static org.junit.Assert.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

/** The same commands over a fake USB device that checks the 64-byte rule. */
public class UsbStreamTest {
    private static final class FakeDevice implements UsbStream.Pipe {
        final FakePsp psp = new FakePsp();
        final LinkedBlockingQueue<byte[]> toPhone = new LinkedBlockingQueue<>();
        final PipedInputStream fromPhone = new PipedInputStream(1 << 20);
        final PipedOutputStream feed = new PipedOutputStream(fromPhone);
        /** Answers the phone has not taken yet: the PSP receives nothing while it waits to get rid of one. */
        final AtomicInteger untaken = new AtomicInteger();
        byte[] stale = new byte[0];
        boolean answersReset = true;
        volatile boolean closed;
        /** The PSP's read ends on a short packet: until one comes, what was sent waits. */
        final ByteArrayOutputStream unfinished = new ByteArrayOutputStream();

        FakeDevice() throws IOException {
        }

        @Override public void control(int request, int value) {
            assertEquals(1, request);
            if (stale.length > 0) toPhone.add(stale);
            if (answersReset) {
                for (int session : new int[]{value ^ 1, value}) {       // an older session's ack comes first
                    toPhone.add(ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
                            .putInt(PspClient.RESP_MAGIC).putInt(-30).putInt(session).array());
                }
            }
            Thread t = new Thread(() -> {
                try {
                    psp.session(fromPhone, new OutputStream() {
                        @Override public void write(int b) {
                            answer(new byte[]{(byte) b});
                        }

                        @Override public void write(byte[] b, int off, int len) {
                            answer(Arrays.copyOfRange(b, off, off + len));
                        }
                    });
                } catch (IOException ignored) {
                    // the test ends
                }
            });
            t.setDaemon(true);
            t.start();
        }

        private void answer(byte[] d) {
            untaken.incrementAndGet();
            toPhone.add(d);
        }

        @Override public void write(byte[] data, int off, int len) throws IOException {
            assertTrue(len > 0);
            // a real transfer would hang here: the PSP waits for the phone to read, the phone for the PSP
            if (untaken.get() > 0) throw new PspException(PspException.Kind.LINK_LOST, "written before the answer was read");
            unfinished.write(data, off, len);
            if (len % 64 != 0) {
                feed.write(unfinished.toByteArray());
                feed.flush();
                unfinished.reset();
                // time for the PSP to answer, so that writing ahead is always caught
                if (len > 1000) sleep(5);
            }
        }

        @Override public int read(byte[] buf, int timeoutMs) throws IOException {
            assertEquals(0, buf.length % 64);
            try {
                byte[] d = toPhone.poll(timeoutMs, TimeUnit.MILLISECONDS);
                if (d == null) return -1;
                untaken.updateAndGet(n -> Math.max(0, n - 1));      // the acks of a new session are not counted
                System.arraycopy(d, 0, buf, 0, d.length);
                return d.length;
            } catch (InterruptedException e) {
                throw new IOException(e);
            }
        }

        private static void sleep(int ms) throws IOException {
            try {
                Thread.sleep(ms);
            } catch (InterruptedException e) {
                throw new IOException(e);
            }
        }

        @Override public void close() {
            closed = true;
        }
    }

    @Test public void commandsAndFilesOverUsb() throws IOException {
        FakeDevice dev = new FakeDevice();
        dev.stale = new byte[]{0x50, 0x52, 0x50, 0x52, 0x52, 0x31, 9, 9};     // the end of an old reply
        PspClient c = new PspClient(() -> new UsbStream(dev, 0x1234));
        c.connect();
        assertEquals("77%", c.info().get("battery"));
        assertEquals(240, c.shot(true).width);
        for (int size : new int[]{0, 1, 63, 64, 65, 4096, 65_535, 65_536, 131_070, 300_000}) {
            byte[] data = new byte[size];
            new Random(size).nextBytes(data);
            c.put("ms0:/f", new ByteArrayInputStream(data), size, (d, t) -> true, new PspClient.Upload());
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            c.get("ms0:/f", out, (d, t) -> true);
            assertArrayEquals(data, out.toByteArray());
        }
        // a request of exactly 64 bytes: 20 + a path of 44
        try {
            c.list("ms0:/" + "x".repeat(39));
            fail();
        } catch (PspException e) {
            assertEquals(PspClient.NO_SUCH_FILE, e.code);          // no such folder, and the link stays
        }
        c.close();
        assertTrue(dev.closed);
    }

    @Test public void noAckMeansNoAnswer() throws IOException {
        FakeDevice dev = new FakeDevice();
        dev.answersReset = false;
        UsbStream.ackMs = 600;
        try {
            new UsbStream(dev, 7);
            fail();
        } catch (PspException e) {
            assertEquals(PspException.Kind.NO_ANSWER, e.kind);
        }
        assertTrue(dev.closed);
    }
}
