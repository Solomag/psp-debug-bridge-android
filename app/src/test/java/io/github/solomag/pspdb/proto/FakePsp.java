package io.github.solomag.pspdb.proto;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.Deflater;

/**
 * The plugin's side as plugin/common/cmds.c does it: one client at a time, commands in order,
 * a path over 199 bytes drops the client. Files live in memory.
 */
final class FakePsp implements Closeable {
    static final String GREETING = "PSP Debug Bridge 2.9.0 link=wifi mode=xmb game=- ip=127.0.0.1 net=own hooks=6 vsh=1 part=2 free=1000KB usb=off";

    final Map<String, byte[]> files = Collections.synchronizedMap(new TreeMap<>());
    final List<String> log = Collections.synchronizedList(new ArrayList<>());
    final ServerSocket server;
    volatile String greeting = GREETING;
    volatile int refuse;            // answer everything but PING and PAD with this error
    volatile int dropAfter = -1;    // close the connection after sending this many more bytes
    volatile int dropUploadAt = -1; // close the connection after receiving this much of a file
    volatile boolean mute;          // accept, never answer
    volatile boolean writeFails;    // the card is full
    volatile int listFails;         // reading a folder stops with this error after its first entries
    volatile boolean huge;          // every GET is of a file over 2 GB, as before 2.12.2
    volatile int grown;             // a file being written: this many bytes come beyond the size told
    volatile int format;            // of the picture
    volatile int accepted;
    volatile int buttons, stick;
    volatile long holdUntil;
    volatile int deadAfter = -1;    // the link dies for good when this many more requests were answered
    volatile boolean deadDone;      // and the request that hits it is done before that
    volatile boolean dead;
    volatile boolean old;           // a plugin without RENAME, HASH, SWAP
    volatile String password = "";  // password= of the ini; the greeting must say auth=1 with it
    volatile String mode = "xmb";
    volatile String game = "";
    volatile String infoMore = "";  // more lines of the INFO answer (plugin 2.15: id=, root=, ef_total_mb=)
    static final int BASE = MemScan.RAM_BASE;
    final byte[] ram = new byte[3 * MemScan.CHUNK + 4096];
    final List<int[]> frozen = new ArrayList<>();    // {address, value, width}
    final ByteArrayOutputStream macro = new ByteArrayOutputStream();
    volatile int macroState;

    FakePsp() throws IOException {
        this(0);
    }

    FakePsp(int port) throws IOException {
        server = new ServerSocket();
        server.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 2);
        Thread t = new Thread(this::serve, "fake-psp");
        t.setDaemon(true);
        t.start();
    }

    Address address() {
        return new Address("127.0.0.1", server.getLocalPort());
    }

    PspClient client() {
        return new PspClient(() -> TcpLink.connect(Net.DEFAULT, address(), 2000));
    }

    int heldNow() {
        return System.nanoTime() < holdUntil ? buttons : 0;
    }

    private void serve() {
        while (!server.isClosed()) {
            try (Socket s = server.accept()) {
                s.setSoTimeout(30000);
                accepted++;
                if (dead) continue;
                session(s.getInputStream(), s.getOutputStream());
            } catch (IOException e) {
                // the client left, or a planned break
            }
            buttons = stick = 0;    // serve_client: rcInput(0, 0, 0)
            holdUntil = 0;
        }
    }

    void session(InputStream in, OutputStream rawOut) throws IOException {
        OutputStream out = new OutputStream() {
            @Override public void write(int b) throws IOException {
                write(new byte[]{(byte) b}, 0, 1);
            }

            @Override public void write(byte[] b, int off, int len) throws IOException {
                if (dropAfter >= 0) {
                    int n = Math.min(len, dropAfter);
                    rawOut.write(b, off, n);
                    dropAfter -= n;
                    if (n < len) {
                        dropAfter = -1;
                        throw new IOException("planned break");
                    }
                    return;
                }
                rawOut.write(b, off, len);
            }
        };
        boolean authed = password.isEmpty();
        byte[] nonce = null;
        while (true) {
            ByteBuffer q = ByteBuffer.wrap(take(in, 20)).order(ByteOrder.LITTLE_ENDIAN);
            if (q.getInt() != PspClient.REQ_MAGIC) return;
            int cmd = q.getInt(), a = q.getInt(), b = q.getInt(), c = q.getInt();
            if (mute) {
                while (in.read() >= 0) { }      // until the client gives up
                return;
            }
            if (cmd == 48 && !old) {
                log.add("48 " + a);
                if (a == 0) {
                    if (password.isEmpty()) {
                        resp(out, 1, 0);
                        continue;
                    }
                    nonce = new byte[16];
                    new java.security.SecureRandom().nextBytes(nonce);
                    resp(out, 0, 16);
                    out.write(nonce);
                    continue;
                }
                byte[] got = take(in, b);
                if (password.isEmpty()) {
                    resp(out, 1, 0);
                    continue;
                }
                byte[] want;
                try {
                    javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA1");
                    mac.init(new javax.crypto.spec.SecretKeySpec(password.getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
                    want = nonce == null ? null : mac.doFinal(nonce);
                } catch (java.security.GeneralSecurityException e) {
                    throw new IOException(e);
                }
                nonce = null;
                if (!java.util.Arrays.equals(got, want)) {
                    resp(out, -23, 0);
                    return;
                }
                authed = true;
                resp(out, 0, 0);
                continue;
            }
            if (!authed && cmd != 1) {
                resp(out, -23, 0);          // these tests send nothing with a payload before the login
                continue;
            }
            boolean hasPath = cmd == 6 || cmd == 7 || cmd == 8 || cmd == 9 || cmd == 10 || cmd == 13 || cmd == 46;
            if (hasPath && (a <= 0 || a >= 200)) return;
            String path = hasPath ? new String(take(in, a), StandardCharsets.UTF_8) : "";
            if (refuse != 0 && cmd != 1 && cmd != 17) {
                resp(out, refuse, 0);
                continue;
            }
            log.add(cmd + " " + path + (cmd == 17 || cmd == 12 || cmd == 2 ? Integer.toHexString(a) : ""));
            OutputStream to = out;
            if (deadAfter == 0) {
                dead = true;
                deadAfter = -1;
                if (!deadDone) return;
                to = new ByteArrayOutputStream();      // done, the answer never arrives
                if (cmd == 7 && c != 0) {               // a windowed upload cannot go on: opened, so emptied
                    files.put(path, new byte[0]);
                    return;
                }
            } else if (deadAfter > 0) {
                deadAfter--;
            }
            run(in, to, cmd, a, b, c, path);
            if (dead) return;
        }
    }

    private void run(InputStream in, OutputStream out, int cmd, int a, int b, int c, String path) throws IOException {
            switch (cmd) {
                case 1: text(out, greeting); break;
                case 2: shot(out, a == 1); break;
                case 4: resp(out, -1, 0); break;
                case 6: {
                    byte[] f = files.get(path);
                    if (f == null) {
                        resp(out, PspClient.NO_SUCH_FILE, 0);
                        break;
                    }
                    if (huge) {
                        resp(out, 0x90000000, -1);
                        chunks(out, new byte[4096], 1024);
                        break;
                    }
                    resp(out, f.length, -1);
                    chunks(out, java.util.Arrays.copyOf(f, f.length + grown), 1024);
                    break;
                }
                case 7: put(in, out, path, b, c); break;
                case 8: {
                    boolean had = files.remove(path) != null || emptyFolder(path) && files.remove(path + "/") != null;
                    resp(out, had ? 0 : PspClient.NO_SUCH_FILE, 0);
                    break;
                }
                case 9: list(out, path, b); break;
                case 10: files.put(path + "/", new byte[0]); resp(out, 0, 0); break;
                case 11: text(out, "version=2.9.0\nmode=" + mode + "\n" + (game.isEmpty() ? "" : "game=" + game + "\n")
                        + "battery=77%\nms_free_mb=1024\nms_total_mb=30000\n" + infoMore); break;
                case 12: resp(out, 0, 0); break;
                case 13: resp(out, files.containsKey(path) ? 0 : PspClient.NO_SUCH_FILE, 0); break;
                case 17:
                    buttons = a;
                    stick = c;
                    holdUntil = System.nanoTime() + b * 1_000_000L;
                    resp(out, 0, 0);
                    break;
                case 20: {
                    String from = str(in, a), dest = str(in, b);
                    byte[] f = files.get(from);
                    if (f != null) files.put(dest, f.clone());
                    resp(out, f == null ? PspClient.NO_SUCH_FILE : f.length, 0);
                    break;
                }
                case 45: {
                    if (old) {
                        resp(out, -1, 0);
                        break;
                    }
                    if (a == 0 && b == 0) {
                        resp(out, -2, 0);
                        break;
                    }
                    String from = str(in, a), dest = str(in, b);
                    resp(out, move(from, dest, c != 0) ? 0 : PspClient.NO_SUCH_FILE, 0);
                    break;
                }
                case 46: {
                    byte[] f = files.get(path);
                    if (old || f == null) {
                        resp(out, old ? -1 : PspClient.NO_SUCH_FILE, 0);
                        break;
                    }
                    resp(out, f.length, 20);
                    try {
                        out.write(java.security.MessageDigest.getInstance("SHA-1").digest(f));
                    } catch (java.security.NoSuchAlgorithmException e) {
                        throw new IOException(e);
                    }
                    break;
                }
                case 47: {
                    String[] n = str(in, a).split("\n");
                    synchronized (files) {
                        if (!present(n[0]) || !present(n[1]) || present(n[2])) {
                            resp(out, PspClient.NO_SUCH_FILE, 0);
                            break;
                        }
                        move(n[1], n[2], false);
                        move(n[0], n[1], false);
                    }
                    resp(out, 0, 0);
                    break;
                }
                case 22: text(out, "M|free|1\nP|2|" + Integer.toHexString(BASE) + "|" + Integer.toHexString(ram.length) + "|0|0|0\n"); break;
                case 23: {
                    int off = a - BASE;
                    if (off < 0 || b < 0 || off + b > ram.length) {
                        resp(out, -2, 0);
                        break;
                    }
                    resp(out, b, -1);
                    chunks(out, java.util.Arrays.copyOfRange(ram, off, off + b), 4096);
                    break;
                }
                case 25: {
                    int off = a - BASE;
                    if (off < 0 || off + c > ram.length) {
                        resp(out, -2, 0);
                        break;
                    }
                    for (int i = 0; i < c; i++) ram[off + i] = (byte) (b >>> 8 * i);
                    resp(out, 0, 0);
                    break;
                }
                case 26: freeze(out, a, b, c >> 8, c & 255); break;
                case 27: macro(in, out, a, b, c); break;
                default: resp(out, -1, 0);
            }
    }

    private void freeze(OutputStream out, int address, int value, int op, int width) throws IOException {
        if (op == 0) {
            frozen.removeIf(f -> f[0] == address);
            if (frozen.size() >= 16) {
                resp(out, -4, 0);
                return;
            }
            frozen.add(new int[]{address, value, width});
            resp(out, 0, 0);
        } else if (op == 1) {
            resp(out, frozen.removeIf(f -> f[0] == address) ? 0 : -2, 0);
        } else if (op == 2) {
            frozen.clear();
            resp(out, 0, 0);
        } else {
            ByteBuffer x = ByteBuffer.allocate(12 * frozen.size()).order(ByteOrder.LITTLE_ENDIAN);
            for (int[] f : frozen) x.putInt(f[0]).putInt(f[1]).putInt(f[2]);
            resp(out, frozen.size(), x.capacity());
            out.write(x.array());
        }
    }

    private void macro(InputStream in, OutputStream out, int op, int arg, int length) throws IOException {
        byte[] data = length > 0 ? take(in, length) : new byte[0];
        switch (op) {
            case 0: {
                ByteBuffer x = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN);
                x.putInt(macroState).putInt(macro.size() / 8).putInt(0);
                resp(out, 0, 12);
                out.write(x.array());
                break;
            }
            case 1:
                if (macroState != 0) {
                    resp(out, -2, 0);
                    break;
                }
                macroState = 1;
                resp(out, 0, 0);
                break;
            case 2:
                macroState = 0;
                resp(out, macro.size() / 8, 0);
                break;
            case 3:
                if (macro.size() == 0) {
                    resp(out, -3, 0);
                    break;
                }
                macroState = 2;
                resp(out, 0, 0);
                break;
            case 4:
                resp(out, 0, -1);
                chunks(out, macro.toByteArray(), 64);
                break;
            case 5:
                if (arg == 0) macro.reset();
                if (arg != macro.size() / 8 || data.length > 64 * 8) {
                    resp(out, -4, 0);
                    break;
                }
                macro.write(data);
                resp(out, 0, 0);
                break;
            default: resp(out, -1, 0);
        }
    }

    private static String str(InputStream in, int n) throws IOException {
        return new String(take(in, n), StandardCharsets.UTF_8);
    }

    private boolean present(String path) {
        return files.containsKey(path) || files.containsKey(path + "/");
    }

    private boolean emptyFolder(String path) {
        synchronized (files) {
            for (String k : files.keySet()) if (k.startsWith(path + "/") && k.length() > path.length() + 1) return false;
        }
        return true;
    }

    private boolean move(String from, String dest, boolean replace) {
        synchronized (files) {
            if (!present(from) || present(dest) && !replace) return false;
            byte[] f = files.remove(from);
            if (f != null) {
                files.put(dest, f);
                return true;
            }
            Map<String, byte[]> moved = new TreeMap<>();
            for (String k : new ArrayList<>(files.keySet()))
                if (k.startsWith(from + "/")) moved.put(dest + k.substring(from.length()), files.remove(k));
            files.putAll(moved);
            return true;
        }
    }

    private void put(InputStream in, OutputStream out, String path, int size, int window) throws IOException {
        files.put(path, new byte[0]);           // O_TRUNC
        if (window != 0) resp(out, PspClient.PUT_ACK, 0);
        ByteArrayOutputStream got = new ByteArrayOutputStream();
        while (got.size() < size) {
            int n = Math.min(size - got.size(), window == 0 ? 1024 : window - got.size() % window);
            if (dropUploadAt >= 0 && got.size() + n > dropUploadAt) {
                dropUploadAt = -1;
                files.put(path, got.toByteArray());
                throw new IOException("planned break");
            }
            got.write(take(in, n));
            if (window != 0 && (got.size() % window == 0 || got.size() == size)) resp(out, PspClient.PUT_ACK, got.size());
        }
        if (writeFails) {
            resp(out, -4, 0);
            return;
        }
        files.put(path, got.toByteArray());
        resp(out, size, 0);
    }

    private void list(OutputStream out, String path, int errors) throws IOException {
        if (listFails != 0) {
            resp(out, 0, -1);
            byte[] line = "F 1 seen.txt\n".getBytes(StandardCharsets.UTF_8);
            chunk(out, line, 0, line.length);
            if (errors != PspClient.LIST_ERRORS) throw new IOException("an older client: the link is dropped");
            out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(PspClient.CHUNK_ERROR).putInt(listFails).array());
            return;
        }
        String dir = path.endsWith("/") ? path : path + "/";
        boolean there = dir.equals("ms0:/");
        synchronized (files) {
            for (String k : files.keySet()) there |= k.startsWith(dir);
        }
        if (!there) {
            resp(out, PspClient.NO_SUCH_FILE, 0);
            return;
        }
        resp(out, 0, -1);
        synchronized (files) {
            for (Map.Entry<String, byte[]> f : files.entrySet()) {
                if (!f.getKey().startsWith(dir) || f.getKey().equals(dir)) continue;
                String rest = f.getKey().substring(dir.length());
                boolean sub = rest.endsWith("/");
                if (rest.indexOf('/') >= 0 && rest.indexOf('/') != rest.length() - 1) continue;
                byte[] line = ((sub ? "D 0 " : "F " + f.getValue().length + " ")
                        + (sub ? rest.substring(0, rest.length() - 1) : rest) + "\n").getBytes(StandardCharsets.UTF_8);
                chunk(out, line, 0, line.length);
            }
        }
        chunk(out, new byte[0], 0, 0);
    }

    private void shot(OutputStream out, boolean half) throws IOException {
        int w = half ? 240 : 480, h = half ? 136 : 272;
        ByteBuffer px = ByteBuffer.allocate(w * h * 2).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < w * h; i++) px.putShort((short) (i == 0 ? 0x001F : i == 1 ? 0xFFFF : 0));
        Deflater z = new Deflater(1);
        z.setInput(px.array());
        z.finish();
        byte[] packed = new byte[w * h * 2 + 100];
        int n = z.deflate(packed);
        resp(out, 0, -1);
        byte[] hdr = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                .putShort((short) w).putShort((short) h).putShort((short) format).putShort((short) 3).array();
        chunk(out, hdr, 0, 8);
        for (int i = 0; i < n; i += 2048) chunk(out, packed, i, Math.min(2048, n - i));
        chunk(out, new byte[0], 0, 0);
    }

    private static void text(OutputStream out, String t) throws IOException {
        byte[] b = t.getBytes(StandardCharsets.UTF_8);
        resp(out, 0, b.length);
        out.write(b);
    }

    private static void chunks(OutputStream out, byte[] d, int size) throws IOException {
        for (int i = 0; i < d.length; i += size) chunk(out, d, i, Math.min(size, d.length - i));
        chunk(out, new byte[0], 0, 0);
    }

    private static void chunk(OutputStream out, byte[] d, int off, int n) throws IOException {
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(n).array());
        if (n > 0) out.write(d, off, n);
    }

    private static void resp(OutputStream out, int status, int len) throws IOException {
        out.write(ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).putInt(PspClient.RESP_MAGIC).putInt(status).putInt(len).array());
    }

    private static byte[] take(InputStream in, int n) throws IOException {
        byte[] b = new byte[n];
        for (int got = 0; got < n; ) {
            int k = in.read(b, got, n - got);
            if (k < 0) throw new IOException("client left");
            got += k;
        }
        return b;
    }

    @Override public void close() throws IOException {
        server.close();
    }
}
