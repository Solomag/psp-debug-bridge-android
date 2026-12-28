package io.github.solomag.pspdb.proto;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * The plugin's commands. One thread; only {@link #abort} may come from another.
 * After a failure that leaves the stream out of step the link is closed, and the next command opens a new one.
 */
public final class PspClient {
    static final int REQ_MAGIC = 0x31435250;
    static final int RESP_MAGIC = 0x31525250;
    static final int CHUNKED = -1;
    /** In a chunked reply, in place of a length: the command failed halfway, its code follows and the reply ends. */
    static final int CHUNK_ERROR = -1;
    /** LIST, field b: this client knows CHUNK_ERROR. */
    static final int LIST_ERRORS = 1;
    static final int CMD_PING = 1, CMD_SHOT = 2, CMD_HOME = 4, CMD_GETFILE = 6, CMD_PUTFILE = 7, CMD_DELETE = 8,
            CMD_LIST = 9, CMD_MKDIR = 10, CMD_INFO = 11, CMD_REBOOT = 12, CMD_RUN = 13, CMD_PAD = 17;
    static final int ERR_BUSY = -20, ERR_STORAGE = -21, ERR_PROTECTED = -22, ERR_AUTH = -23, PUT_ACK = -31;
    /** 2.13, Wi-Fi: a = 0 asks for 16 bytes, a = 1 answers with HMAC-SHA1(password, those bytes). */
    static final int CMD_AUTH = 48, AUTH_HELLO = 0, AUTH_PROOF = 1, AUTH_NONCE = 16;
    public static final int NO_SUCH_FILE = 0x80010002;
    /** GET of a file of 2 GB or more: its size does not fit the reply. */
    public static final int FILE_TOO_BIG = 0x8001001B;
    /** CMD_PATH_MAX of the plugin less the final zero; a longer path makes it drop the client. */
    static final int PATH_MAX = 199;

    /** The plugin also has 1, a cold reset: left out, it is suspected of corrupting the PSP's settings. */
    public static final int REBOOT_XMB = 0, REBOOT_OFF = 2;

    private static final int QUICK_MS = 12_000;     // commands answered at once
    /** The plugin waits up to 35 s for another command to end before it says BUSY; the Memory Stick may be slow. */
    private static final int SLOW_MS = 40_000;
    private static final int MAX_REPLY = 8 << 20;   // listings, pictures, texts; never more
    private static final Pattern VERSION = Pattern.compile("PSP Debug Bridge (\\d+)\\.(\\d+)(?:\\.(\\d+))?\\S*");

    public interface Connector {
        Link open() throws IOException;
    }

    public interface Progress {
        /** Return false to cancel. */
        boolean on(long done, long total);
    }

    /** How far an upload got, for whoever cleans up after a failure. */
    public static final class Upload {
        /** The request went out: the PSP may have emptied the target. */
        public volatile boolean asked;
        /** The PSP confirmed that it has opened, and so emptied, the target. */
        public volatile boolean emptied;
        /** All of the file went out: a failure after that leaves open whether the PSP has it. */
        public volatile boolean sent;
    }

    private final Connector connector;
    private final byte[] head = new byte[12];
    private final byte[] chunk = new byte[16384];
    private volatile Link link;
    private volatile boolean aborted;
    private long lastIo;
    private String greeting = "";
    private volatile String password = "";
    /** How long a fresh connection waits for its first answer. */
    int helloMs = 8000;

    public PspClient(Connector connector) {
        this.connector = connector;
    }

    // ---------------------------------------------------------------- connection

    /** Opens the link and makes sure a plugin new enough is there. */
    public void connect() throws IOException {
        close();
        checkAborted();
        Link l = connector.open();
        link = l;
        try {
            checkAborted();
            String text;
            try {
                text = utf8(call(CMD_PING, 0, 0, 0, null, helloMs));
            } catch (PspException e) {
                if (e.kind == PspException.Kind.TIMEOUT)
                    throw new PspException(PspException.Kind.NO_ANSWER, "no reply to ping", e);
                throw e;
            }
            checkGreeting(text);
            lastIo = System.nanoTime();
            login(text);
            greeting = text;
        } catch (IOException e) {
            close();
            throw e;
        }
    }

    /** The word for a PSP with password= in its pspdb.ini; used at the next connection. */
    public void setPassword(String word) {
        password = word == null ? "" : trim(word);
    }

    /** As the PSP reads its ini: the spaces and tabs around the word do not count. */
    static String trim(String word) {
        int a = 0, b = word.length();
        while (a < b && (word.charAt(a) == ' ' || word.charAt(a) == '\t')) a++;
        while (b > a && (word.charAt(b - 1) == ' ' || word.charAt(b - 1) == '\t')) b--;
        return word.substring(a, b);
    }

    /** Proves that we know the PSP's password; the word itself is not sent. */
    private void login(String text) throws IOException {
        String word = password;
        if (word.isEmpty()) {
            if (text.contains(" auth=1")) {
                greeting = text;        // who it is, for the search
                throw new PspException(PspException.Kind.PASSWORD_NEEDED, "");
            }
            return;
        }
        Reply hello = request(CMD_AUTH, AUTH_HELLO, 0, 0, null);
        // 1: the PSP asks for none; -1: a plugin before 2.13
        if (hello.status != 0 || hello.data.length != AUTH_NONCE) return;
        byte[] proof;
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(word.getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
            proof = mac.doFinal(hello.data);
        } catch (GeneralSecurityException e) {
            throw new PspException(PspException.Kind.PASSWORD_WRONG, "no HMAC-SHA1 on this phone", e);
        }
        try {
            if (request(CMD_AUTH, AUTH_PROOF, proof.length, 0, proof).status < 0)
                throw new PspException(PspException.Kind.PASSWORD_WRONG, "");
        } catch (PspException e) {
            // the PSP hangs up right after its refusal; on some paths the break arrives before the refusal
            if (e.kind == PspException.Kind.PASSWORD_NEEDED || e.kind == PspException.Kind.LINK_LOST)
                throw new PspException(PspException.Kind.PASSWORD_WRONG, "", e);
            throw e;
        }
    }

    static void checkGreeting(String text) throws PspException {
        Matcher m = VERSION.matcher(text);
        if (!m.find()) {
            // before 2.0 the plugin was called RemoteControl
            throw new PspException(text.contains("RemoteControl") ? PspException.Kind.OLD_PLUGIN : PspException.Kind.NOT_PSPDB, text);
        }
        int major = Integer.parseInt(m.group(1)), minor = Integer.parseInt(m.group(2));
        // 2.4: uploads with acknowledgements
        if (major < 2 || major == 2 && minor < 4) throw new PspException(PspException.Kind.OLD_PLUGIN, m.group(1) + "." + m.group(2));
    }

    /** Whether the version in a ping line is this one or newer. */
    static boolean atLeast(String greeting, int major, int minor, int patch) {
        Matcher m = VERSION.matcher(greeting);
        if (!m.find()) return false;
        int a = Integer.parseInt(m.group(1)), b = Integer.parseInt(m.group(2));
        int p = m.group(3) == null ? 0 : Integer.parseInt(m.group(3));
        return a != major ? a > major : b != minor ? b > minor : p >= patch;
    }

    /**
     * Whether a failed upload leaves the file it was to replace (2.12.2: received under another name, swapped
     * in when whole). Older plugins empty the target at once. Connects first if need be.
     */
    public boolean keepsOldFile() throws IOException {
        ready();
        return atLeast(greeting, 2, 12, 2);
    }

    /** The ping line of the last connect. */
    public String greeting() {
        return greeting;
    }

    public void close() {
        Link l = link;
        link = null;
        if (l != null) l.close();
    }

    /** Any thread: whatever runs now fails soon, and nothing connects again. */
    public void abort() {
        aborted = true;
        Link l = link;
        if (l != null) l.abort();
    }

    /** Any thread: whatever runs now fails soon; the next command connects again. */
    public void breakLink() {
        Link l = link;
        if (l != null) l.abort();
    }

    public boolean isOpen() {
        return link != null;
    }

    private void checkAborted() throws PspException {
        if (aborted) throw new PspException(PspException.Kind.CANCELLED, "aborted");
    }

    private Link ready() throws IOException {
        checkAborted();
        Link l = link;
        if (l != null && l.idleLimitMs() > 0 && System.nanoTime() - lastIo > l.idleLimitMs() * 1_000_000L) l = null;
        if (l == null) {
            connect();
            l = link;
        }
        return l;
    }

    // ---------------------------------------------------------------- requests

    private interface Job<T> {
        T run() throws IOException;
    }

    /** Runs a job; on anything but a refusal the stream may be out of step and is closed. */
    private <T> T guarded(Job<T> job) throws IOException {
        try {
            T r = job.run();
            lastIo = System.nanoTime();
            return r;
        } catch (IOException e) {
            if (e instanceof PspException && ((PspException) e).isRefusal()) {
                lastIo = System.nanoTime();
                throw e;
            }
            close();
            if (aborted) throw new PspException(PspException.Kind.CANCELLED, "aborted", e);
            throw e;
        }
    }

    /** For commands safe to repeat: one more try when the connection turns out dead (the PSP slept, Wi-Fi blinked). */
    private <T> T again(Job<T> job) throws IOException {
        try {
            return job.run();
        } catch (PspException e) {
            if (e.kind != PspException.Kind.LINK_LOST) throw e;
            return job.run();
        }
    }

    private void sendRequest(Link l, int cmd, int a, int b, int c, byte[] extra) throws IOException {
        ByteBuffer q = ByteBuffer.allocate(20 + (extra == null ? 0 : extra.length)).order(ByteOrder.LITTLE_ENDIAN);
        q.putInt(REQ_MAGIC).putInt(cmd).putInt(a).putInt(b).putInt(c);
        if (extra != null) q.put(extra);
        l.send(q.array(), 0, q.capacity());
    }

    private int replyLen;

    /** Reads rc_resp: returns the status, the length goes to replyLen. */
    private int readHead(Link l) throws IOException {
        l.readFully(head, 0, 12);
        if (int32(head, 0) != RESP_MAGIC) throw new PspException(PspException.Kind.NOT_PSPDB, "bad reply");
        replyLen = int32(head, 8);
        int status = int32(head, 4);
        if (status == UsbStream.RESET_ACK) throw new PspException(PspException.Kind.LINK_LOST, "out of step");
        return status;
    }

    private static void check(int status) throws PspException {
        if (status >= 0) return;
        PspException.Kind k = status == ERR_BUSY ? PspException.Kind.BUSY
                : status == ERR_STORAGE ? PspException.Kind.STORAGE
                : status == ERR_PROTECTED ? PspException.Kind.PROTECTED
                : status == ERR_AUTH ? PspException.Kind.PASSWORD_NEEDED : PspException.Kind.REMOTE;
        throw new PspException(k, String.format(Locale.ROOT, "0x%08X", status), status, null);
    }

    /** The payload of a reply whose head was just read. */
    private void readPayload(Link l, OutputStream to, long limit) throws IOException {
        if (replyLen != CHUNKED) {
            copy(l, to, replyLen, limit);
            return;
        }
        for (long total = 0; ; ) {
            l.readFully(head, 0, 4);
            int n = int32(head, 0);
            if (n == 0) return;
            if (n == CHUNK_ERROR) {
                l.readFully(head, 0, 4);
                check(int32(head, 0) < 0 ? int32(head, 0) : -1);
            }
            copy(l, to, n, limit - total);
            total += n;
        }
    }

    private void copy(Link l, OutputStream to, int n, long limit) throws IOException {
        if (n < 0 || n > limit) throw new PspException(PspException.Kind.LINK_LOST, "reply too long");
        while (n > 0) {
            int k = Math.min(n, chunk.length);
            l.readFully(chunk, 0, k);
            to.write(chunk, 0, k);
            n -= k;
        }
    }

    private byte[] call(int cmd, int a, int b, int c, byte[] extra, int timeoutMs) throws IOException {
        return guarded(() -> {
            Link l = cmd == CMD_PING && link != null ? link : ready();
            l.setReadTimeout(timeoutMs);
            sendRequest(l, cmd, a, b, c, extra);
            int status = readHead(l);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            readPayload(l, out, MAX_REPLY);
            check(status);
            return out.toByteArray();
        });
    }

    /** A reply whose status means something to the caller. */
    public static final class Reply {
        public final int status;
        public final byte[] data;

        Reply(int status, byte[] data) {
            this.status = status;
            this.data = data;
        }
    }

    /** Sends one command, never repeated; only busy, USB storage and protected flash are thrown. */
    public Reply request(int cmd, int a, int b, int c, byte[] extra) throws IOException {
        return guarded(() -> {
            Link l = ready();
            l.setReadTimeout(SLOW_MS);
            sendRequest(l, cmd, a, b, c, extra);
            int status = readHead(l);
            ByteArrayOutputStream out = new ByteArrayOutputStream(replyLen > 0 ? Math.min(replyLen, MAX_REPLY) : 1024);
            readPayload(l, out, MAX_REPLY);
            if (status == ERR_BUSY || status == ERR_STORAGE || status == ERR_PROTECTED || status == ERR_AUTH) check(status);
            return new Reply(status, out.toByteArray());
        });
    }

    // ---------------------------------------------------------------- commands

    public Frame shot(boolean half) throws IOException {
        byte[] d = again(() -> call(CMD_SHOT, half ? 1 : 0, 0, 0, null, SLOW_MS));
        return Frame.decode(d, d.length);
    }

    /** Like {@link #shot} without a second try and with less patience: a live picture must notice a break soon. */
    public Frame liveShot(boolean half) throws IOException {
        byte[] d = call(CMD_SHOT, half ? 1 : 0, 0, 0, null, QUICK_MS);
        return Frame.decode(d, d.length);
    }

    /** Holds the buttons until holdMs from now; never repeated by itself. */
    public void pad(int buttons, int holdMs, int stick) throws IOException {
        call(CMD_PAD, buttons, holdMs, stick, null, QUICK_MS);
    }

    /** The HOME menu; false where there is none. */
    public boolean home() throws IOException {
        try {
            call(CMD_HOME, 0, 0, 0, null, SLOW_MS);
            return true;
        } catch (PspException e) {
            if (e.kind == PspException.Kind.REMOTE) return false;
            throw e;
        }
    }

    public Map<String, String> info() throws IOException {
        return PspText.keyValues(utf8(again(() -> call(CMD_INFO, 0, 0, 0, null, SLOW_MS))));
    }

    private volatile String[] drives;

    /**
     * The PSP's drives, the one the plugin runs from first: {"ms0:"}, or on a PSP Go "ms0:" (the M2
     * card) and "ef0:" (its own storage). Asked once; a plugin older than 2.15 tells nothing: {"ms0:"}.
     */
    public String[] drives() throws IOException {
        String[] d = drives;
        if (d == null) {
            Map<String, String> info = info();
            boolean go = "ef0:".equals(info.get("root"));
            d = go ? new String[]{"ef0:", "ms0:"} : info.containsKey("ef_total_mb") ? new String[]{"ms0:", "ef0:"} : new String[]{"ms0:"};
            drives = d;
        }
        return d;
    }

    /** An "ms0:/..." path of the app's own (the plugin's files, PLUGINS.TXT, saves) on the plugin's drive. */
    public String at(String path) throws IOException {
        return path.startsWith("ms0:") ? drives()[0] + path.substring(4) : path;
    }

    public List<DirEntry> list(String path) throws IOException {
        byte[] p = path(path);
        byte[] d = again(() -> call(CMD_LIST, p.length, LIST_ERRORS, 0, p, SLOW_MS));
        List<DirEntry> out = new ArrayList<>();
        for (int i = 0; i < d.length; ) {
            int e = i;
            while (e < d.length && d[e] != '\n') e++;
            DirEntry entry = entry(d, i, e);
            if (entry != null) out.add(entry);
            i = e + 1;
        }
        return out;
    }

    private static DirEntry entry(byte[] d, int from, int to) {
        int sp = from + 2;
        while (sp < to && d[sp] != ' ') sp++;
        if (sp + 1 >= to || d[from + 1] != ' ') return null;
        long size;
        try {
            size = Long.parseLong(new String(d, from + 2, sp - from - 2, StandardCharsets.US_ASCII));
        } catch (NumberFormatException e) {
            return null;
        }
        String name;
        boolean bad = false;
        try {
            name = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(d, sp + 1, to - sp - 1)).toString();
        } catch (CharacterCodingException e) {
            name = new String(d, sp + 1, to - sp - 1, StandardCharsets.UTF_8);
            bad = true;
        }
        return new DirEntry(d[from] == 'D', size, name, bad);
    }

    /** Downloads into out; returns the size. A failure of out itself is LOCAL_IO. */
    public long get(String path, OutputStream out, Progress progress) throws IOException {
        byte[] p = path(path);
        long[] done = {0};
        try {
            return getOnce(p, out, progress, done);
        } catch (PspException e) {
            // like again(), but only while nothing has been written: a repeat would append
            if (e.kind != PspException.Kind.LINK_LOST || done[0] > 0) throw e;
            return getOnce(p, out, progress, done);
        }
    }

    private long getOnce(byte[] p, OutputStream out, Progress progress, long[] done) throws IOException {
        return guarded(() -> {
            Link l = ready();
            l.setReadTimeout(SLOW_MS);
            sendRequest(l, CMD_GETFILE, p.length, 0, 0, p);
            int status = readHead(l);
            if (status < 0) {
                if (replyLen == CHUNKED) {
                    // a plugin before 2.12.2 sends a file of 2 GB or more under its cut size: the rest is not read
                    close();
                    throw new PspException(PspException.Kind.REMOTE, "file too big", FILE_TOO_BIG, null);
                }
                readPayload(l, new ByteArrayOutputStream(), MAX_REPLY);
                check(status);
            }
            if (!progress.on(done[0], status)) throw new PspException(PspException.Kind.CANCELLED, "cancelled");
            OutputStream counted = new OutputStream() {
                @Override public void write(int b) throws IOException {
                    write(new byte[]{(byte) b}, 0, 1);
                }

                @Override public void write(byte[] b, int off, int len) throws IOException {
                    // a log may have grown since the PSP told its size; the promised bytes are all that counts
                    len = (int) Math.min(len, status - done[0]);
                    if (len <= 0) return;
                    // before the write too: the first one replaces what the user had under this name
                    if (!progress.on(done[0], status)) throw new PspException(PspException.Kind.CANCELLED, "cancelled");
                    try {
                        out.write(b, off, len);
                    } catch (IOException e) {
                        throw new PspException(PspException.Kind.LOCAL_IO, String.valueOf(e.getMessage()), e);
                    }
                    done[0] += len;
                    if (!progress.on(done[0], status)) throw new PspException(PspException.Kind.CANCELLED, "cancelled");
                }
            };
            readPayload(l, counted, (long) status + MAX_REPLY);
            if (done[0] != status) throw new PspException(PspException.Kind.SHORT_FILE, "short file: " + done[0] + " of " + status);
            return done[0];
        });
    }

    /** A small text file; null when it is not there. Longer than max: only its end. */
    public String text(String path, int max) throws IOException {
        TailBuffer tail = new TailBuffer(max);
        try {
            get(path, tail, (d, t) -> true);
        } catch (PspException e) {
            if (e.kind == PspException.Kind.REMOTE && e.code == NO_SUCH_FILE) return null;
            throw e;
        }
        return tail.text();
    }

    /**
     * Uploads exactly size bytes of in, replacing the file. A plugin before 2.12.2 empties the target before the
     * first byte ({@link #keepsOldFile}): after a failure {@code state} tells how far it got.
     */
    public void put(String path, InputStream in, long size, Progress progress, Upload state) throws IOException {
        byte[] p = path(path);
        if (size < 0 || size > Integer.MAX_VALUE) throw new PspException(PspException.Kind.LOCAL_IO, "size " + size);
        guarded(() -> {
            Link l = ready();
            l.setReadTimeout(SLOW_MS);
            // connecting again may have taken seconds, and a request sent now would empty the file
            if (!progress.on(0, size)) throw new PspException(PspException.Kind.CANCELLED, "cancelled");
            state.asked = true;
            int window = l.putWindow(), ahead = l.putAhead();
            sendRequest(l, CMD_PUTFILE, p.length, (int) size, window, p);
            int status = readHead(l);
            if (status != PUT_ACK) {
                if (status < 0) state.asked = false;
                check(status);      // refused: no data goes
                throw new PspException(PspException.Kind.LINK_LOST, "unexpected answer to put");
            }
            state.emptied = true;
            byte[] buf = new byte[window];
            long sent = 0, acked = 0;
            while (acked < size) {
                while (sent < size && sent - acked < ahead) {
                    int n = (int) Math.min(window, size - sent);
                    readLocal(in, buf, n);
                    l.send(buf, 0, n);
                    sent += n;
                    if (sent == size) state.sent = true;
                }
                if (readHead(l) != PUT_ACK || replyLen <= acked || replyLen > sent)
                    throw new PspException(PspException.Kind.LINK_LOST, "upload out of step");
                acked = replyLen;
                if (!progress.on(acked, size)) throw new PspException(PspException.Kind.CANCELLED, "cancelled");
            }
            status = readHead(l);
            check(status);
            if (status != size) throw new PspException(PspException.Kind.REMOTE, "written " + status + " of " + size, status, null);
            return null;
        });
    }

    private static void readLocal(InputStream in, byte[] buf, int n) throws PspException {
        try {
            for (int got = 0; got < n; ) {
                int k = in.read(buf, got, n - got);
                if (k < 0) throw new IOException("the file ended early");
                got += k;
            }
        } catch (IOException e) {
            throw new PspException(PspException.Kind.LOCAL_IO, String.valueOf(e.getMessage()), e);
        }
    }

    /** A file or an empty folder. */
    public void delete(String path) throws IOException {
        byte[] p = path(path);
        call(CMD_DELETE, p.length, 0, 0, p, SLOW_MS);
    }

    public void mkdir(String path) throws IOException {
        byte[] p = path(path);
        call(CMD_MKDIR, p.length, 0, 0, p, SLOW_MS);
    }

    /** Starts an ISO/CSO or a homebrew EBOOT.PBP; the PSP goes away for up to a minute then. */
    public void run(String path) throws IOException {
        byte[] p = path(path);
        call(CMD_RUN, p.length, PspText.isIso(path) ? 1 : 0, 0, p, SLOW_MS);
        close();
    }

    public void reboot(int mode) throws IOException {
        call(CMD_REBOOT, mode, 0, 0, null, SLOW_MS);
        close();
    }

    // ---------------------------------------------------------------- bytes

    private static byte[] path(String path) throws PspException {
        byte[] p = path.getBytes(StandardCharsets.UTF_8);
        if (p.length == 0 || p.length > PATH_MAX) throw new PspException(PspException.Kind.PATH_TOO_LONG, path);
        return p;
    }

    private static int int32(byte[] d, int i) {
        return (d[i] & 0xFF) | (d[i + 1] & 0xFF) << 8 | (d[i + 2] & 0xFF) << 16 | d[i + 3] << 24;
    }

    private static String utf8(byte[] d) {
        return new String(d, StandardCharsets.UTF_8);
    }

    /** Keeps the last max bytes written to it. */
    static final class TailBuffer extends OutputStream {
        private final byte[] ring;
        private long total;

        TailBuffer(int max) {
            ring = new byte[max];
        }

        @Override public void write(int b) {
            ring[(int) (total++ % ring.length)] = (byte) b;
        }

        @Override public void write(byte[] b, int off, int len) {
            for (int i = 0; i < len; i++) write(b[off + i]);
        }

        String text() {
            int n = (int) Math.min(total, ring.length);
            byte[] out = new byte[n];
            for (int i = 0; i < n; i++) out[i] = ring[(int) ((total - n + i) % ring.length)];
            String s = utf8(out);
            if (total <= ring.length) return s;
            int nl = s.indexOf('\n');       // the first line is cut somewhere
            return nl < 0 ? s : s.substring(nl + 1);
        }
    }
}
