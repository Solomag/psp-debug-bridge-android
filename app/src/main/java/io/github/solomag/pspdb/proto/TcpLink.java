package io.github.solomag.pspdb.proto;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NoRouteToHostException;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.Locale;

/** Wi-Fi: one TCP connection to the plugin's server. */
public final class TcpLink implements Link {
    private final Socket socket;
    private final InputStream in;
    private final OutputStream out;

    private TcpLink(Socket socket) throws IOException {
        this.socket = socket;
        socket.setTcpNoDelay(true);
        in = socket.getInputStream();
        out = socket.getOutputStream();
    }

    public static TcpLink connect(Net net, Address to, int timeoutMs) throws PspException {
        Socket s = null;
        try {
            InetAddress ip = net.resolve(to.host);
            s = net.socketFor(ip);
            s.connect(new InetSocketAddress(ip, to.port), timeoutMs);
            return new TcpLink(s);
        } catch (IOException e) {
            if (s != null) closeQuietly(s);
            throw new PspException(kindOf(e), to + ": " + e.getMessage(), e);
        }
    }

    private static PspException.Kind kindOf(IOException e) {
        if (e instanceof UnknownHostException) return PspException.Kind.UNKNOWN_NAME;
        // Android says "... failed: ENETUNREACH (Network is unreachable)", desktop Java "Connection refused"
        StringBuilder all = new StringBuilder();
        for (Throwable t = e; t != null; t = t.getCause()) all.append(t.getMessage()).append(' ');
        String text = all.toString().toLowerCase(Locale.ROOT);
        if (text.contains("enetunreach") || text.contains("network is unreachable")) return PspException.Kind.NO_NETWORK;
        if (e instanceof SocketTimeoutException || e instanceof NoRouteToHostException) return PspException.Kind.UNREACHABLE;
        if (text.contains("refused")) return PspException.Kind.REFUSED;
        if (e instanceof ConnectException) return PspException.Kind.UNREACHABLE;
        return PspException.Kind.UNREACHABLE;
    }

    @Override public void send(byte[] data, int off, int len) throws IOException {
        try {
            out.write(data, off, len);
        } catch (IOException e) {
            throw lost(e);
        }
    }

    @Override public void readFully(byte[] buf, int off, int len) throws IOException {
        try {
            while (len > 0) {
                int n = in.read(buf, off, len);
                if (n < 0) throw new PspException(PspException.Kind.LINK_LOST, "closed by the PSP");
                off += n;
                len -= n;
            }
        } catch (SocketTimeoutException e) {
            throw new PspException(PspException.Kind.TIMEOUT, "no answer", e);
        } catch (PspException e) {
            throw e;
        } catch (IOException e) {
            throw lost(e);
        }
    }

    private static PspException lost(IOException e) {
        return new PspException(PspException.Kind.LINK_LOST, String.valueOf(e.getMessage()), e);
    }

    @Override public void setReadTimeout(int ms) throws IOException {
        try {
            socket.setSoTimeout(ms);
        } catch (IOException e) {
            throw lost(e);
        }
    }

    @Override public int idleLimitMs() {
        return 25_000;      // the PSP's own limit is 30 s
    }

    @Override public int putWindow() {
        return 4096;
    }

    @Override public int putAhead() {
        return 12288;
    }

    @Override public void abort() {
        closeQuietly(socket);
    }

    @Override public void close() {
        closeQuietly(socket);
    }

    static void closeQuietly(Socket s) {
        try {
            s.close();
        } catch (IOException ignored) {
            // nothing left to do with it
        }
    }
}
