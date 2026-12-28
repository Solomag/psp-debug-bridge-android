package io.github.solomag.pspdb.proto;

import static org.junit.Assert.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class PspClientTest {
    private FakePsp psp;
    private PspClient c;

    @Before public void start() throws IOException {
        psp = new FakePsp();
        c = psp.client();
    }

    @After public void stop() throws IOException {
        c.close();
        psp.close();
    }

    private interface Act {
        void run() throws IOException;
    }

    private static PspException fails(PspException.Kind kind, Act act) {
        try {
            act.run();
        } catch (PspException e) {
            assertEquals(e.getMessage(), kind, e.kind);
            return e;
        } catch (IOException e) {
            throw new AssertionError("not a PspException", e);
        }
        throw new AssertionError("expected " + kind);
    }

    private static byte[] random(int n) {
        byte[] b = new byte[n];
        new Random(n).nextBytes(b);
        return b;
    }

    @Test public void connectsAndReadsInfo() throws IOException {
        c.connect();
        assertEquals(FakePsp.GREETING, c.greeting());
        assertEquals("77%", c.info().get("battery"));
        assertEquals("one connection for everything", 1, psp.accepted);
    }

    @Test public void addresses() throws IOException {
        for (String bad : new String[]{"192.168.0", "192.168.0.300", "psp:99999", "", "a b", "1.2.3.4:"})
            fails(PspException.Kind.BAD_ADDRESS, () -> Address.parse(bad));
        assertEquals("192.168.0.50", Address.parse(" 192.168.0.50 ").toString());
        assertEquals("pc.lan:7000", Address.parse("pc.lan:7000").toString());
    }

    @Test public void saysWhatIsWrong() throws IOException {
        psp.greeting = "PSP Debug Bridge 2.3.1 link=wifi";
        fails(PspException.Kind.OLD_PLUGIN, c::connect);
        psp.greeting = "PSP RemoteControl 1.6 mode=xmb";
        fails(PspException.Kind.OLD_PLUGIN, c::connect);
        psp.greeting = "hello";
        fails(PspException.Kind.NOT_PSPDB, c::connect);
        psp.greeting = "PSP Debug Bridge 10.0 link=wifi";
        c.connect();
        c.close();

        int port;
        try (ServerSocket free = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            port = free.getLocalPort();
        }
        fails(PspException.Kind.REFUSED, () -> TcpLink.connect(Net.DEFAULT, new Address("127.0.0.1", port), 3000));
    }

    @Test public void aBusyPspIsToldApart() {
        c.helloMs = 500;
        psp.mute = true;
        fails(PspException.Kind.NO_ANSWER, c::connect);
    }

    @Test public void picturesInEveryFormat() throws IOException {
        for (int fmt = 0; fmt < 3; fmt++) {
            psp.format = fmt;
            Frame f = c.shot(fmt == 1);
            assertEquals(fmt == 1 ? 240 : 480, f.width);
            assertEquals(fmt == 1 ? 136 : 272, f.height);
            // 0x001F: full red in 565 and 5551; in 4444 also a little green
            assertEquals(fmt == 2 ? 0xFFFF1100 : 0xFFFF0000, f.pixels[0]);
            assertEquals(0xFFFFFFFF, f.pixels[1]);
            assertEquals(0xFF000000, f.pixels[2]);
        }
    }

    @Test public void listsFolders() throws IOException {
        psp.files.put("ms0:/PSP/", new byte[0]);
        psp.files.put("ms0:/a b.txt", new byte[5]);
        psp.files.put("ms0:/Игра.iso", new byte[7]);
        psp.files.put("ms0:/PSP/deep.txt", new byte[1]);
        List<DirEntry> l = c.list("ms0:/");
        assertEquals(3, l.size());
        assertTrue(l.stream().anyMatch(e -> e.dir && e.name.equals("PSP")));
        assertTrue(l.stream().anyMatch(e -> !e.dir && e.name.equals("a b.txt") && e.size == 5));
        assertTrue(l.stream().anyMatch(e -> e.name.equals("Игра.iso") && !e.badName));
    }

    @Test public void findsGamesAlsoInCategories() throws IOException {
        assertTrue(Games.find(c, () -> false).isEmpty());
        for (String f : new String[]{"ISO/", "ISO/b.iso", "ISO/A.CSO", "ISO/readme.txt", "ISO/CAT_x/", "ISO/CAT_x/c.cso", "ISO/VIDEO/", "ISO/VIDEO/film.iso",
                "PSP/", "PSP/GAME/", "PSP/GAME/HELLO/", "PSP/GAME/HELLO/EBOOT.PBP", "PSP/GAME/HELLO/data/", "PSP/GAME/HELLO/data/EBOOT.PBP",
                "PSP/GAME/CAT_Apps/", "PSP/GAME/CAT_Apps/Tool/", "PSP/GAME/CAT_Apps/Tool/eboot.pbp", "PSP/GAME/CAT_Apps/empty/", "PSP/GAME/UPDATE/"})
            psp.files.put("ms0:/" + f, new byte[0]);
        List<String> l = Games.find(c, () -> false);
        assertEquals(List.of("ms0:/ISO/A.CSO", "ms0:/ISO/b.iso", "ms0:/ISO/CAT_x/c.cso", "ms0:/PSP/GAME/CAT_Apps/Tool/eboot.pbp",
                "ms0:/PSP/GAME/HELLO/EBOOT.PBP"), l);
        assertEquals("CAT_x/c.cso", Games.title(l.get(2)));
        FakePsp go = new FakePsp();                                      // a PSP Go: its own storage, then the card
        go.infoMore = "root=ef0:\nef_total_mb=14000\n";
        for (String f : new String[]{"ef0:/ISO/", "ef0:/ISO/go.iso", "ms0:/ISO/", "ms0:/ISO/card.iso"}) go.files.put(f, new byte[0]);
        PspClient g = go.client();
        try {
            assertEquals(List.of("ef0:/ISO/go.iso", "ms0:/ISO/card.iso"), Games.find(g, () -> false));
            assertEquals("go.iso", Games.title("ef0:/ISO/go.iso"));
        } finally {
            g.close();
            g.close();
            go.close();
        }
        assertEquals("CAT_Apps/Tool", Games.title(l.get(3)));
        int[] asked = {0};
        fails(PspException.Kind.CANCELLED, () -> Games.find(c, () -> ++asked[0] > 3));
        assertEquals(4, asked[0]);
        c.info();       // the connection is still good
    }

    @Test public void filesGoBothWays() throws IOException {
        for (int size : new int[]{0, 1, 4095, 4096, 4097, 12288, 200_000}) {
            byte[] data = random(size);
            PspClient.Upload started = new PspClient.Upload();
            long[] last = {0};
            c.put("ms0:/f.bin", new ByteArrayInputStream(data), size, (d, t) -> {
                assertTrue(d >= last[0] && d <= t);
                last[0] = d;
                return true;
            }, started);
            assertTrue(started.emptied);
            assertEquals(size, last[0]);
            assertArrayEquals(data, psp.files.get("ms0:/f.bin"));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            assertEquals(size, c.get("ms0:/f.bin", out, (d, t) -> true));
            assertArrayEquals(data, out.toByteArray());
        }
        assertEquals("nothing broke the connection", 1, psp.accepted);
    }

    @Test public void aPasswordIsProvedNotSent() throws IOException {
        psp.password = "open sesame";
        psp.greeting = FakePsp.GREETING + " auth=1";
        fails(PspException.Kind.PASSWORD_NEEDED, c::connect);
        c.setPassword("guess");
        fails(PspException.Kind.PASSWORD_WRONG, c::connect);
        assertTrue(psp.log.toString(), !psp.log.toString().contains("11"));
        c.setPassword("open sesame");
        c.connect();
        assertEquals("77%", c.info().get("battery"));
        c.breakLink();                       // a new connection logs in again by itself
        assertEquals("77%", c.info().get("battery"));
    }

    @Test public void aPasswordNobodyAsksForDoesNoHarm() throws IOException {
        c.setPassword("left over");
        c.connect();                         // no password= on the PSP
        assertEquals("77%", c.info().get("battery"));
        c.close();
        psp.old = true;                      // a plugin before 2.13 does not know the command
        c.connect();
        assertEquals("77%", c.info().get("battery"));
    }

    @Test public void aFolderThatStopsHalfwayIsARefusal() throws IOException {
        c.connect();
        psp.listFails = 0x80010005;
        PspException e = fails(PspException.Kind.REMOTE, () -> c.list("ms0:/"));
        assertEquals(0x80010005, e.code);
        psp.listFails = 0;
        assertTrue(c.list("ms0:/").isEmpty());
        assertEquals("the connection was kept", 1, psp.accepted);
    }

    @Test public void refusalsKeepTheConnection() throws IOException {
        fails(PspException.Kind.REMOTE, () -> c.get("ms0:/none", new ByteArrayOutputStream(), (d, t) -> true));
        assertNull(c.text("ms0:/none", 100));
        fails(PspException.Kind.PATH_TOO_LONG, () -> c.list("ms0:/" + "x".repeat(200)));
        psp.refuse = PspClient.ERR_BUSY;
        fails(PspException.Kind.BUSY, () -> c.shot(true));
        psp.refuse = PspClient.ERR_STORAGE;
        fails(PspException.Kind.STORAGE, () -> c.list("ms0:/"));
        psp.refuse = PspClient.ERR_PROTECTED;
        PspClient.Upload started = new PspClient.Upload();
        fails(PspException.Kind.PROTECTED, () -> c.put("flash0:/x", new ByteArrayInputStream(new byte[9]), 9, (d, t) -> true, started));
        assertFalse(started.emptied);
        assertFalse("a refusal touches nothing", started.asked);
        psp.refuse = 0;
        psp.writeFails = true;
        fails(PspException.Kind.REMOTE, () -> c.put("ms0:/x", new ByteArrayInputStream(new byte[9]), 9, (d, t) -> true, started));
        assertTrue(started.emptied);
        assertEquals("77%", c.info().get("battery"));
        assertEquals(1, psp.accepted);
    }

    @Test public void aDeadConnectionIsReplacedForReading() throws IOException {
        c.connect();
        psp.dropAfter = 5;      // in the middle of the reply's head
        assertEquals("77%", c.info().get("battery"));
        assertEquals(2, psp.accepted);
    }

    @Test public void aBrokenDownloadIsNotGluedTogether() throws IOException {
        psp.files.put("ms0:/f", random(50_000));
        c.connect();
        psp.dropAfter = 20_000;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        fails(PspException.Kind.LINK_LOST, () -> c.get("ms0:/f", out, (d, t) -> true));
        assertTrue(out.size() > 0 && out.size() < 50_000);
        out.reset();
        c.get("ms0:/f", out, (d, t) -> true);
        assertArrayEquals(psp.files.get("ms0:/f"), out.toByteArray());
    }

    @Test public void aLostFirstAnswerLeavesTheTargetInDoubt() throws IOException {
        psp.files.put("ms0:/f", new byte[9]);
        c.connect();
        psp.dropAfter = 0;
        PspClient.Upload u = new PspClient.Upload();
        fails(PspException.Kind.LINK_LOST, () -> c.put("ms0:/f", new ByteArrayInputStream(random(500)), 500, (d, t) -> true, u));
        assertTrue(u.asked);
        assertFalse(u.emptied);
        assertEquals("the PSP had emptied it", 0, psp.files.get("ms0:/f").length);
    }

    @Test public void anUploadCancelledBeforeItsRequestTouchesNothing() throws IOException {
        psp.files.put("ms0:/f", new byte[9]);
        PspClient.Upload u = new PspClient.Upload();
        fails(PspException.Kind.CANCELLED, () -> c.put("ms0:/f", new ByteArrayInputStream(random(500)), 500, (d, t) -> false, u));
        assertFalse(u.asked);
        assertEquals(9, psp.files.get("ms0:/f").length);
    }

    @Test public void aDownloadCancelledBeforeItsDataWritesNothing() throws IOException {
        psp.files.put("ms0:/f", new byte[5000]);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        fails(PspException.Kind.CANCELLED, () -> c.get("ms0:/f", out, (d, t) -> false));
        assertEquals(0, out.size());
        boolean[] late = {false};       // pressed between the PSP's answer and the first data
        fails(PspException.Kind.CANCELLED, () -> c.get("ms0:/f", out, (d, t) -> {
            boolean first = !late[0];
            late[0] = true;
            return first;
        }));
        assertEquals(0, out.size());
    }

    @Test public void aFileTheCardCannotReadToItsEnd() throws IOException {
        psp.files.put("ms0:/f", new byte[5000]);
        psp.grown = -2000;
        fails(PspException.Kind.SHORT_FILE, () -> c.get("ms0:/f", new ByteArrayOutputStream(), (d, t) -> true));
        assertEquals("77%", c.info().get("battery"));
        assertEquals(1, psp.accepted);
    }

    @Test public void anUnknownNameIsNotABadAddress() {
        fails(PspException.Kind.UNKNOWN_NAME, () -> TcpLink.connect(Net.DEFAULT, new Address("no-such-host.invalid", 5560), 1000));
    }

    @Test public void aBrokenUploadSaysTheTargetWasTouched() throws IOException {
        c.connect();
        psp.dropUploadAt = 8192;
        PspClient.Upload started = new PspClient.Upload();
        fails(PspException.Kind.LINK_LOST, () -> c.put("ms0:/f", new ByteArrayInputStream(random(50_000)), 50_000, (d, t) -> true, started));
        assertTrue(started.emptied);
        c.delete("ms0:/f");
        assertFalse(psp.files.containsKey("ms0:/f"));
    }

    @Test public void cancelAndLocalFailuresLeaveAUsableClient() throws IOException {
        psp.files.put("ms0:/f", random(100_000));
        fails(PspException.Kind.CANCELLED, () -> c.get("ms0:/f", new ByteArrayOutputStream(), (d, t) -> d < 30_000));
        fails(PspException.Kind.LOCAL_IO, () -> c.get("ms0:/f", new OutputStream() {
            @Override public void write(int b) throws IOException {
                throw new IOException("no space");
            }
        }, (d, t) -> true));
        fails(PspException.Kind.CANCELLED, () -> c.put("ms0:/g", new ByteArrayInputStream(random(50_000)), 50_000, (d, t) -> d < 9000, new PspClient.Upload()));
        fails(PspException.Kind.LOCAL_IO, () -> c.put("ms0:/g", new ByteArrayInputStream(random(100)), 200, (d, t) -> true, new PspClient.Upload()));
        assertEquals("77%", c.info().get("battery"));
    }

    @Test public void theEndOfALongLog() throws IOException {
        psp.files.put("ms0:/log", "first line\nsecond\nthird\n".getBytes(StandardCharsets.UTF_8));
        assertEquals("first line\nsecond\nthird\n", c.text("ms0:/log", 100));
        assertEquals("third\n", c.text("ms0:/log", 10));
    }

    @Test public void aLogThatGrowsWhileItIsRead() throws IOException {
        psp.files.put("ms0:/log", "first\n".getBytes(StandardCharsets.UTF_8));
        psp.grown = 3000;
        assertEquals("first\n", c.text("ms0:/log", 100));
        assertEquals("77%", c.info().get("battery"));
        assertEquals("still in step", 1, psp.accepted);
    }

    @Test public void heldButtonsAreLetGoOnABreak() throws Exception {
        c.connect();
        c.pad(PadState.CROSS, 1500, 0);
        assertEquals(PadState.CROSS, psp.heldNow());
        psp.dropAfter = 0;
        fails(PspException.Kind.LINK_LOST, () -> c.liveShot(true));
        long end = System.nanoTime() + 1_000_000_000L;
        while (psp.heldNow() != 0 && System.nanoTime() < end) Thread.sleep(10);
        assertEquals(0, psp.heldNow());
        assertEquals("the live picture does not reconnect by itself", 1, psp.accepted);
    }

    @Test public void theDeadlineReleasesWithoutAnyBreak() throws Exception {
        c.pad(PadState.CROSS, 200, 0);
        assertEquals(PadState.CROSS, psp.heldNow());
        Thread.sleep(300);
        assertEquals(0, psp.heldNow());
    }

    @Test public void abortStopsABlockedCall() throws Exception {
        c.connect();
        psp.mute = true;
        Thread t = new Thread(() -> {
            try {
                Thread.sleep(200);
            } catch (InterruptedException ignored) {
                return;
            }
            c.abort();
        });
        t.start();
        long t0 = System.nanoTime();
        fails(PspException.Kind.CANCELLED, () -> c.info());
        assertTrue(System.nanoTime() - t0 < 3_000_000_000L);
        fails(PspException.Kind.CANCELLED, () -> c.info());
        assertEquals(1, psp.accepted);
    }

    @Test public void startsAndRestarts() throws IOException {
        psp.files.put("ms0:/ISO/a.cso", new byte[1]);
        c.run("ms0:/ISO/a.cso");
        assertEquals(PspClient.NO_SUCH_FILE, fails(PspException.Kind.REMOTE, () -> c.run("ms0:/ISO/b.iso")).code);
        c.reboot(PspClient.REBOOT_OFF);
        assertTrue(psp.log.contains("12 2"));
        assertFalse(c.home());
    }

    @Test public void findsByScan() {
        List<String> self = List.of("127.0.0.1");
        assertTrue(Discovery.scan(Net.DEFAULT, self, psp.address().port, 1000, 500, () -> false).get(0).greeting.startsWith("PSP Debug Bridge"));
        psp.password = "word";              // a PSP that asks for a password is found all the same
        psp.greeting = FakePsp.GREETING + " auth=1";
        assertTrue(Discovery.scan(Net.DEFAULT, self, psp.address().port, 1000, 500, () -> false).get(0).greeting.endsWith("auth=1"));
        psp.password = "";
        psp.greeting = FakePsp.GREETING;
        psp.mute = true;
        assertNull(Discovery.scan(Net.DEFAULT, self, psp.address().port, 1000, 500, () -> false).get(0).greeting);
        assertEquals(0, Discovery.scan(Net.DEFAULT, self, psp.address().port, 1000, 500, () -> true).size());
    }

    @Test public void findsByBroadcast() throws Exception {
        InetAddress self = InetAddress.getByName("127.0.0.1");
        try (DatagramSocket udp = new DatagramSocket(0, self)) {
            Thread t = new Thread(() -> {
                try {
                    DatagramPacket p = new DatagramPacket(new byte[64], 64);
                    udp.receive(p);
                    byte[] noise = "noise".getBytes(StandardCharsets.UTF_8), a = FakePsp.GREETING.getBytes(StandardCharsets.UTF_8);
                    udp.send(new DatagramPacket(noise, noise.length, p.getSocketAddress()));
                    udp.send(new DatagramPacket(a, a.length, p.getSocketAddress()));
                } catch (IOException ignored) {
                    // the test ends
                }
            });
            t.start();
            List<Discovery.Found> f = Discovery.broadcast(Net.DEFAULT, List.of(self), udp.getLocalPort(), 3000, () -> false);
            assertEquals(1, f.size());
            assertEquals("127.0.0.1", f.get(0).ip);
        }
        List<String> n = Discovery.neighbours((Inet4Address) InetAddress.getByName("192.168.0.11"));
        assertEquals(253, n.size());
        assertFalse(n.contains("192.168.0.11"));
    }

    @Test public void pathsAndTexts() {
        assertEquals("ms0:/", PspText.parent("ms0:/A"));
        assertEquals("ms0:/", PspText.parent("ms0:/"));
        assertEquals("ms0:/A", PspText.parent("ms0:/A/B"));
        assertEquals("ms0:/A", PspText.child("ms0:/", "A"));
        assertEquals("ms0:/A/B", PspText.child("ms0:/A", "B"));
        assertTrue(PspText.isRunnable("ms0:/PSP/GAME/X/EBOOT.PBP"));
        assertTrue(PspText.isRunnable("ms0:/ISO/a.CSO"));
        assertFalse(PspText.isRunnable("ms0:/X/EBOOT.PBP"));
        assertEquals("=== crash 2\nb", PspText.lastCrash("=== crash 1\na\n=== crash 2\nb\n"));
        assertEquals("a_b", PspText.safeName("a/b. "));
        assertEquals(Map.of("a", "1", "b", "x=y"), PspText.keyValues("a=1\nb=x=y\n=z\n"));
    }

    @Test public void tooBigFileFromAnOldPlugin() throws Exception {
        psp.files.put("ms0:/big.iso", new byte[1]);
        psp.huge = true;
        PspClient c = psp.client();
        try {
            c.get("ms0:/big.iso", new ByteArrayOutputStream(), (d, t) -> true);
            fail();
        } catch (PspException e) {
            assertEquals(PspException.Kind.REMOTE, e.kind);
            assertEquals(PspClient.FILE_TOO_BIG, e.code);
        }
        psp.huge = false;
        assertEquals(1, c.get("ms0:/big.iso", new ByteArrayOutputStream(), (d, t) -> true));
        c.close();
    }

    @Test public void versionsCompare() {
        assertTrue(PspClient.atLeast("PSP Debug Bridge 2.12.2 link=wifi", 2, 12, 2));
        assertTrue(PspClient.atLeast("PSP Debug Bridge 2.13 link=wifi", 2, 12, 2));
        assertTrue(PspClient.atLeast("PSP Debug Bridge 3.0.0", 2, 12, 2));
        assertFalse(PspClient.atLeast("PSP Debug Bridge 2.12.1 link=wifi", 2, 12, 2));
        assertFalse(PspClient.atLeast("PSP Debug Bridge 2.12 link=wifi", 2, 12, 2));
        assertFalse(PspClient.atLeast("PSP Debug Bridge 2.9.5", 2, 12, 2));
    }

    @Test public void uploadNameFitsThePath() {
        assertEquals("ms0:/a.bin.pspdb-new", PspText.uploadName("ms0:/", "a.bin"));
        assertEquals("ms0:/ISO/~pspdb.new", PspText.uploadName("ms0:/ISO", new String(new char[190]).replace('\0', 'n')));
    }
}
