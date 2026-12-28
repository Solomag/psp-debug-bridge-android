package io.github.solomag.pspdb.proto;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** Finds PSPs: the plugin's UDP broadcast first, then a look at port 5560 of each neighbour. */
public final class Discovery {
    public static final int UDP_PORT = 5561;
    private static final int THREADS = 48;

    public static final class Found {
        public final String ip;
        /** The ping line; null when the port is open but nobody answered (another client is connected). */
        public final String greeting;

        Found(String ip, String greeting) {
            this.ip = ip;
            this.greeting = greeting;
        }
    }

    private Discovery() {
    }

    /** This device's own private IPv4 addresses with their broadcast address; no VPNs, no mobile data. */
    public static List<InterfaceAddress> localNets() throws IOException {
        List<InterfaceAddress> out = new ArrayList<>();
        for (NetworkInterface i : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            if (!i.isUp() || i.isLoopback() || i.isPointToPoint()) continue;
            for (InterfaceAddress a : i.getInterfaceAddresses())
                if (a.getAddress() instanceof Inet4Address && a.getBroadcast() != null && a.getAddress().isSiteLocalAddress()) out.add(a);
        }
        return out;
    }

    /** Broadcasts until somebody answers or the time is up. */
    public static List<Found> broadcast(Net net, List<InetAddress> targets, int port, int timeoutMs, BooleanSupplier stop) {
        Map<String, Found> found = new LinkedHashMap<>();
        List<DatagramSocket> sockets = new ArrayList<>();
        byte[] ask = "RCFIND".getBytes(StandardCharsets.US_ASCII);
        try {
            for (InetAddress t : targets) {
                DatagramSocket s = new DatagramSocket();
                sockets.add(s);
                s.setBroadcast(true);
                s.setSoTimeout(150);
                net.bind(s, t);
            }
            long end = System.nanoTime() + timeoutMs * 1_000_000L, resend = 0;
            byte[] buf = new byte[512];
            while (System.nanoTime() < end && found.isEmpty() && !stop.getAsBoolean()) {
                boolean send = System.nanoTime() >= resend;
                if (send) resend = System.nanoTime() + 700_000_000L;
                for (int i = 0; i < sockets.size(); i++) {
                    try {
                        if (send) sockets.get(i).send(new DatagramPacket(ask, ask.length, targets.get(i), port));
                    } catch (IOException ignored) {
                        continue;           // this network does not take broadcasts; the others may
                    }
                    try {
                        while (true) {
                            DatagramPacket p = new DatagramPacket(buf, buf.length);
                            sockets.get(i).receive(p);
                            String text = new String(buf, 0, p.getLength(), StandardCharsets.UTF_8);
                            String ip = p.getAddress().getHostAddress();
                            if (isPsp(text)) found.put(ip, new Found(ip, text));
                        }
                    } catch (SocketTimeoutException ignored) {
                        // nobody more on this one
                    }
                }
            }
        } catch (IOException ignored) {
            // no socket: the scan reports what it can
        } finally {
            for (DatagramSocket s : sockets) s.close();
        }
        return new ArrayList<>(found.values());
    }

    private static boolean isPsp(String text) {
        try {
            PspClient.checkGreeting(text);
            return true;
        } catch (PspException e) {
            return e.kind == PspException.Kind.OLD_PLUGIN;
        }
    }

    /** Tries a TCP port on every host; for the open ones asks who it is. */
    public static List<Found> scan(Net net, List<String> hosts, int port, int connectMs, int helloMs, BooleanSupplier stop) {
        List<Found> found = Collections.synchronizedList(new ArrayList<>());
        ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, Math.min(THREADS, hosts.size())));
        for (String h : hosts) {
            pool.execute(() -> {
                if (stop.getAsBoolean()) return;
                PspClient c = new PspClient(() -> TcpLink.connect(net, new Address(h, port), connectMs));
                c.helloMs = helloMs;
                try {
                    c.connect();
                    found.add(new Found(h, c.greeting()));
                } catch (PspException e) {
                    if (e.kind == PspException.Kind.NO_ANSWER) found.add(new Found(h, null));
                    else if (e.kind == PspException.Kind.OLD_PLUGIN) found.add(new Found(h, e.getMessage()));
                    // a PSP all the same: its password is asked for at the connection
                    else if (e.kind == PspException.Kind.PASSWORD_NEEDED) found.add(new Found(h, c.greeting()));
                } catch (IOException ignored) {
                    // not a PSP
                } finally {
                    c.close();
                }
            });
        }
        pool.shutdown();
        try {
            if (!pool.awaitTermination(60, TimeUnit.SECONDS)) pool.shutdownNow();
        } catch (InterruptedException e) {
            pool.shutdownNow();
            Thread.currentThread().interrupt();
        }
        return new ArrayList<>(found);
    }

    /** The /24 around an address, without the address itself. */
    public static List<String> neighbours(Inet4Address own) {
        byte[] b = own.getAddress();
        String prefix = (b[0] & 0xFF) + "." + (b[1] & 0xFF) + "." + (b[2] & 0xFF) + ".";
        List<String> out = new ArrayList<>();
        for (int i = 1; i < 255; i++) if (i != (b[3] & 0xFF)) out.add(prefix + i);
        return out;
    }

    public static List<Found> find(Net net, BooleanSupplier stop) throws IOException {
        List<InterfaceAddress> nets = localNets();
        if (nets.isEmpty()) throw new PspException(PspException.Kind.NO_NETWORK, "no local network");
        Set<InetAddress> casts = new LinkedHashSet<>();
        for (InterfaceAddress a : nets) casts.add(a.getBroadcast());
        List<Found> found = broadcast(net, new ArrayList<>(casts), UDP_PORT, 3000, stop);
        if (!found.isEmpty() || stop.getAsBoolean()) return found;
        Set<String> hosts = new LinkedHashSet<>();
        for (InterfaceAddress a : nets) hosts.addAll(neighbours((Inet4Address) a.getAddress()));
        return scan(net, new ArrayList<>(hosts), Address.TCP_PORT, 1200, 4000, stop);
    }
}
