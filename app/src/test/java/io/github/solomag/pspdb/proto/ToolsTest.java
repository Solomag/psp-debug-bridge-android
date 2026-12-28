package io.github.solomag.pspdb.proto;

import static org.junit.Assert.*;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipInputStream;

public class ToolsTest {
    private static final String SAVE = "ms0:/PSP/SAVEDATA/ULUS10041DATA";
    private static final String LIST = "ms0:/SEPLUGINS/PLUGINS.TXT";

    @Rule public TemporaryFolder tmp = new TemporaryFolder();
    private FakePsp psp;
    private PspClient client;

    private static final Saves.Watch WATCH = new Saves.Watch() {
        @Override public void step(String what) {
        }

        @Override public boolean cancelled() {
            return false;
        }
    };

    @Before public void start() throws IOException {
        PspFiles.pauseMs = 0;
        MemScan.retryPauseMs = 0;
        psp = new FakePsp();
        client = psp.client();
    }

    @After public void stop() throws IOException {
        client.close();
        psp.close();
    }

    private interface Act {
        void run() throws Exception;
    }

    private static void fails(ToolException.Code code, Act act) throws Exception {
        try {
            act.run();
            fail("expected " + code);
        } catch (ToolException e) {
            assertEquals(code, e.code);
        }
    }

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private void file(String path, String text) {
        psp.files.put(path, bytes(text));
    }

    private void dir(String path) {
        psp.files.put(path + "/", new byte[0]);
    }

    private String at(String path) {
        byte[] f = psp.files.get(path);
        return f == null ? null : new String(f, StandardCharsets.UTF_8);
    }

    private Map<String, String> under(String folder) {
        Map<String, String> out = new TreeMap<>();
        synchronized (psp.files) {
            for (Map.Entry<String, byte[]> f : psp.files.entrySet())
                if (f.getKey().startsWith(folder + "/"))
                    out.put(f.getKey().substring(folder.length()), new String(f.getValue(), StandardCharsets.UTF_8));
        }
        return out;
    }

    private void card() {
        psp.files.clear();
        dir("ms0:/PSP");
        dir("ms0:/PSP/SAVEDATA");
        dir(SAVE);
        file(SAVE + "/DATA.BIN", "level 1");
        file(SAVE + "/ICON0.PNG", "icon");
        dir(SAVE + "/SUB");
        file(SAVE + "/SUB/A", "a");
    }

    private Saves saves() throws IOException {
        return new Saves(new PspFiles(client), new File(tmp.getRoot(), "saves"));
    }

    // ---------------------------------------------------------------- saves

    @Test public void pspGoKeepsEverythingOnItsOwnStorage() throws Exception {
        psp.infoMore = "root=ef0:\nef_total_mb=14000\n";
        String save = "ef0:/PSP/SAVEDATA/ULUS10041DATA";
        dir("ef0:/PSP");
        dir("ef0:/PSP/SAVEDATA");
        dir(save);
        file(save + "/PARAM.SFO", "sfo");
        file(save + "/DATA.BIN", "level 1");
        Saves s = saves();
        assertEquals(1, s.list(WATCH).saves.size());
        Saves.Backup one = s.backup("ULUS10041DATA", WATCH);
        file(save + "/DATA.BIN", "level 2");
        assertTrue(s.restore(one.version, WATCH));
        assertEquals("level 1", at(save + "/DATA.BIN"));
        dir("ef0:/SEPLUGINS");
        dir("ef0:/SEPLUGINS/pspdb");
        file("ef0:/SEPLUGINS/pspdb/pspdb.prx", "~PSP");
        file("ef0:/SEPLUGINS/PLUGINS.TXT", OURS.replace("ms0:", "ef0:") + "game, old/old.prx, off\r\n");
        Plugins p = manager();
        p.install("mine.prx", PRX, Arrays.asList("game"));
        assertArrayEquals(PRX, psp.files.get("ef0:/SEPLUGINS/mine/mine.prx"));
        assertTrue(at("ef0:/SEPLUGINS/PLUGINS.TXT").contains("game, ef0:/SEPLUGINS/mine/mine.prx, on"));
        // a line without a drive means the plugins' folder of that storage: the same file, not a second line
        p.confirm();
        p.install("old.prx", PRX, Arrays.asList("game"));
        assertArrayEquals(PRX, psp.files.get("ef0:/SEPLUGINS/old/old.prx"));
        String list = at("ef0:/SEPLUGINS/PLUGINS.TXT");
        assertTrue(list, list.contains("game, old/old.prx, on"));
        assertFalse(list, list.contains("ef0:/SEPLUGINS/old/old.prx"));
        p.confirm();
        p.setOn("ef0:/SEPLUGINS/old/old.prx", false, false);
        assertTrue(at("ef0:/SEPLUGINS/PLUGINS.TXT").contains("game, old/old.prx, off"));
        p.confirm();
        for (String f : psp.files.keySet()) assertFalse(f, f.startsWith("ms0:"));
        assertArrayEquals(new String[]{"ef0:", "ms0:"}, client.drives());
        assertEquals("ef0:/A", client.at("ms0:/A"));
        assertEquals("flash0:/A", client.at("flash0:/A"));
    }

    @Test public void drivesOfOtherPsps() throws Exception {
        assertArrayEquals(new String[]{"ms0:"}, client.drives());       // a plugin that tells nothing
        FakePsp go = new FakePsp();
        go.infoMore = "root=ms0:\nef_total_mb=14000\n";                // a PSP Go that runs the plugin from its card
        PspClient c = go.client();
        try {
            assertArrayEquals(new String[]{"ms0:", "ef0:"}, c.drives());
            assertEquals("ms0:/A", c.at("ms0:/A"));
        } finally {
            c.close();
            c.close();
            go.close();
        }
    }

    @Test public void copiesOfEachConsoleApart() throws Exception {
        File root = tmp.newFolder("store");
        File old = new File(root, "ULUS10041DATA/2026-12-23_194501");
        assertTrue(old.mkdirs());
        assertEquals(root, Saves.storeOf(root, ""));                    // a plugin without an ID: as before
        assertEquals(root, Saves.storeOf(root, null));
        assertTrue(old.isDirectory());
        File first = Saves.storeOf(root, "b94ad29fe8f9");               // the first console with one takes the old copies
        assertEquals(new File(root, "b94ad29fe8f9"), first);
        assertTrue(new File(first, "ULUS10041DATA/2026-12-23_194501").isDirectory());
        assertFalse(old.exists());
        File second = Saves.storeOf(root, "0123456789ab");
        assertEquals(new File(root, "0123456789ab"), second);
        assertFalse(new File(second, "ULUS10041DATA").exists());
        assertTrue(new File(first, "ULUS10041DATA/2026-12-23_194501").isDirectory());
        assertEquals("psp", Saves.consoleName(""));
        assertEquals("psp", Saves.consoleName("../x"));
        assertEquals("b94ad29fe8f9", Saves.consoleName("b94ad29fe8f9"));
    }

    @Test public void backupKeepsHistory() throws Exception {
        card();
        Saves s = saves();
        Saves.Backup one = s.backup("ULUS10041DATA", WATCH);
        assertTrue(one.made);
        assertFalse(s.backup("ULUS10041DATA", WATCH).made);
        file(SAVE + "/DATA.BIN", "level 2");
        assertEquals(1, s.diff(one.version, WATCH).size());
        Saves.Backup two = s.backup("ULUS10041DATA", WATCH);
        assertTrue(two.made);
        assertEquals(2, s.versions("ULUS10041DATA").size());
        assertTrue(Saves.wholeVersion(two.version.folder));            // what a folder outside the app gives back
        File half = tmp.newFolder("half");
        assertFalse(Saves.wholeVersion(half));
        java.nio.file.Files.write(new File(half, "pspdb-save.json").toPath(), new byte[0]);
        assertFalse(Saves.wholeVersion(half));
        java.nio.file.Files.copy(new File(two.version.folder, "pspdb-save.json").toPath(), new File(half, "pspdb-save.json").toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        assertFalse(Saves.wholeVersion(half));                          // the list without its files
        assertEquals(Arrays.asList("ULUS10041DATA"), s.stored());
        assertEquals(1, s.list(WATCH).saves.size());
        ByteArrayOutputStream zip = new ByteArrayOutputStream();
        s.export(zip);
        int entries = 0;
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip.toByteArray()))) {
            while (in.getNextEntry() != null) entries++;
        }
        assertTrue(entries > 8);
    }

    @Test public void restorePutsAVersionBack() throws Exception {
        card();
        Saves s = saves();
        Saves.Version v = s.backup("ULUS10041DATA", WATCH).version;
        Map<String, String> wanted = under(SAVE);
        file(SAVE + "/DATA.BIN", "level 2");
        file(SAVE + "/EXTRA", "new");
        assertTrue(s.restore(v, WATCH));
        assertEquals(wanted, under(SAVE));
        assertFalse(s.restore(v, WATCH));
        assertEquals(3, s.versions("ULUS10041DATA").size());      // the states before were kept
        for (String k : psp.files.keySet()) assertFalse(k, k.contains("_pspdb_"));
    }

    @Test public void restoreOfADeletedSave() throws Exception {
        card();
        Saves s = saves();
        Saves.Version v = s.backup("ULUS10041DATA", WATCH).version;
        Map<String, String> wanted = under(SAVE);
        for (String k : wanted.keySet()) psp.files.remove(SAVE + k);
        psp.files.remove(SAVE + "/");
        assertTrue(s.restore(v, WATCH));
        assertEquals(wanted, under(SAVE));
    }

    @Test public void restoreNeedsTheXmb() throws Exception {
        card();
        Saves s = saves();
        Saves.Version v = s.backup("ULUS10041DATA", WATCH).version;
        psp.mode = "game";
        fails(ToolException.Code.NOT_XMB, () -> s.restore(v, WATCH));
        psp.mode = "xmb";
        psp.old = true;
        fails(ToolException.Code.OLD_PLUGIN, () -> saves().restore(v, WATCH));
    }

    /** The link dies at every request of a restore in turn; after repair the save is the old or the new one. */
    @Test public void restoreCutAnywhereLeavesAWholeSave() throws Exception {
        for (boolean done : new boolean[]{false, true}) {
            int cut = 0;
            for (; cut < 300; cut++) {
                card();
                File store = tmp.newFolder("cut" + done + cut);
                Saves s = new Saves(new PspFiles(client), store);
                Saves.Version v = s.backup("ULUS10041DATA", WATCH).version;
                Map<String, String> wanted = under(SAVE);
                file(SAVE + "/DATA.BIN", "level 2");
                Map<String, String> before = under(SAVE);
                psp.deadDone = done;
                psp.deadAfter = cut;
                boolean failed = false;
                try {
                    s.restore(v, WATCH);
                } catch (IOException e) {
                    failed = true;
                }
                boolean hit = psp.dead;
                psp.dead = false;
                psp.deadAfter = -1;
                client.close();
                new Saves(new PspFiles(client), store).repair(WATCH);
                Map<String, String> now = under(SAVE);
                assertTrue("cut " + cut + " " + done + ": " + now, now.equals(wanted) || now.equals(before));
                for (String k : psp.files.keySet()) assertFalse(cut + " " + k, k.contains("_pspdb_"));
                if (!failed) assertEquals(wanted, now);
                if (!hit) break;
            }
            assertTrue(cut > 20 && cut < 300);
        }
    }

    @Test public void sfoTitles() {
        assertEquals("", Saves.title(new byte[]{1, 2, 3}));
    }

    // ---------------------------------------------------------------- plugins

    private static final byte[] PRX = {'~', 'P', 'S', 'P', 1, 2, 3};
    private static final String OURS = "xmb, ms0:/SEPLUGINS/pspdb/pspdb.prx, on\r\n";

    private void plugins(String list) {
        psp.files.clear();
        dir("ms0:/SEPLUGINS");
        dir("ms0:/SEPLUGINS/pspdb");
        file("ms0:/SEPLUGINS/pspdb/pspdb.prx", "~PSP");
        file(LIST, list);
    }

    private Plugins manager() throws IOException {
        Plugins p = new Plugins(new PspFiles(client), new File(tmp.getRoot(), "history"));
        p.waitMs = 0;
        return p;
    }

    @Test public void pluginLinesSwitchByteForByte() {
        String text = "\u00EF\u00BB\u00BF# x\r\nvsh , a/a.prx ,  off   // note\r\ngame, b.prx, 1\r\n";
        assertEquals(2, Plugins.lines(text).size());
        String on = Plugins.switched(text, l -> l.path.equals("a/a.prx"), true);
        assertEquals(text.replace("off", "on"), on);
        assertEquals(Arrays.asList("ms0:/seplugins/a/a.prx"), Plugins.order(on));
    }

    @Test public void installSwitchRemoveRollback() throws Exception {
        plugins(OURS + "game, ms0:/SEPLUGINS/x.prx, on\r\n");
        String first = at(LIST);
        Plugins p = manager();
        Plugins.Advice a = p.install("mine.prx", PRX, Arrays.asList("vsh"));
        assertEquals(Plugins.Advice.Kind.COVERED, a.kind);
        String installed = first + "vsh, ms0:/SEPLUGINS/mine/mine.prx, on\r\n";
        assertEquals(installed, at(LIST));
        assertArrayEquals(PRX, psp.files.get("ms0:/SEPLUGINS/mine/mine.prx"));
        assertEquals(first, at(Plugins.PREV));
        assertNotNull(at(Plugins.ARMED));
        fails(ToolException.Code.PLUGIN_OURS, () -> p.setOn("ms0:/SEPLUGINS/pspdb/pspdb.prx", false, false));
        fails(ToolException.Code.PLUGIN_DUPLICATE, () -> p.install("x.prx", PRX, Arrays.asList("vsh")));
        fails(ToolException.Code.PLUGIN_NOT_PRX, () -> p.install("bad.prx", bytes("text"), Arrays.asList("vsh")));
        p.setOn("ms0:/SEPLUGINS/mine/mine.prx", false, false);
        assertEquals(installed.replace("mine.prx, on", "mine.prx, off"), at(LIST));
        p.remove("ms0:/SEPLUGINS/mine/mine.prx", true);
        assertEquals(first, at(LIST));
        assertNull(at("ms0:/SEPLUGINS/mine/mine.prx"));
        Plugins.Rolled back = p.rollback(null);
        assertEquals(installed.replace("mine.prx, on", "mine.prx, off"), at(LIST));
        assertEquals(Arrays.asList("ms0:/SEPLUGINS/x.prx"), back.missing);     // never was on the card
        p.confirm();
        assertNull(at(Plugins.ARMED));
        assertFalse(p.stamps().isEmpty());
        assertFalse(p.kept(p.stamps().get(0)).isEmpty());
        assertEquals(3, p.state().lines.size());
    }

    @Test public void rollbackKeepsPspdbOn() throws Exception {
        plugins(OURS);
        Plugins p = manager();
        fails(ToolException.Code.PLUGIN_NO_PREVIOUS, () -> p.rollback(null));
        file(Plugins.PREV, "game, a.prx, on\n");
        fails(ToolException.Code.PLUGIN_NO_PSPDB, () -> p.rollback(null));
        assertEquals(OURS, at(LIST));
    }

    @Test public void changesWaitForTheCheckToEnd() throws Exception {
        plugins(OURS + "vsh, a.prx, off\r\n");
        file(Plugins.TRYING, OURS);
        fails(ToolException.Code.PLUGIN_PENDING, () -> manager().setOn("a.prx", true, false));
    }

    /** The link dies at every request of an install: the list is whole, and the way back has the plugin off. */
    @Test public void installCutAnywhere() throws Exception {
        String first = OURS + "vsh, ms0:/SEPLUGINS/x.prx, on\r\n";
        String after = first + "vsh, ms0:/SEPLUGINS/mine/mine.prx, on\r\n";
        for (boolean done : new boolean[]{false, true}) {
            int cut = 0;
            for (; cut < 200; cut++) {
                plugins(first);
                psp.deadDone = done;
                psp.deadAfter = cut;
                try {
                    manager().install("mine.prx", PRX, Arrays.asList("vsh"));
                } catch (IOException e) {
                    // expected
                }
                boolean hit = psp.dead;
                psp.dead = false;
                psp.deadAfter = -1;
                client.close();
                String now = at(LIST);
                assertTrue(cut + " " + now, now.equals(first) || now.equals(after));
                if (now.equals(after)) {
                    assertArrayEquals(PRX, psp.files.get("ms0:/SEPLUGINS/mine/mine.prx"));
                    assertEquals(cut + "", first, at(Plugins.ARMED));
                }
                if (!hit) break;
            }
            assertTrue(cut > 8 && cut < 200);
        }
    }

    // ---------------------------------------------------------------- scan, cheats, recording

    @Test public void scanOfAnotherGameIsRefused() throws Exception {
        psp.mode = "game";
        psp.game = "ULUS10041";
        MemScan s = MemScan.start(client, MemScan.Type.U8, null, null);
        s.sameGame(client);
        psp.game = "UCUS98633";
        fails(ToolException.Code.SCAN_GAME_CHANGED, () -> s.sameGame(client));
        fails(ToolException.Code.SCAN_GAME_CHANGED, () -> s.refine(client, MemScan.Op.SAME, null, null));
        psp.game = "ULUS10041";
        psp.mode = "xmb";
        fails(ToolException.Code.SCAN_GAME_CHANGED, () -> s.sameGame(client));
    }

    @Test public void scanGoesOnAfterABreak() throws Exception {
        psp.mode = "game";
        psp.game = "ULUS10041";
        put32(2 * MemScan.CHUNK + 8, 500);
        psp.dropAfter = MemScan.CHUNK + 5000;           // the link breaks in the second part
        MemScan s = MemScan.start(client, MemScan.Type.U32, "500", null);
        assertEquals(1, s.count);
        assertEquals(-1, psp.dropAfter);                // the break did happen
        psp.dropAfter = 3000;                           // and once more while the next step reads its pages
        assertEquals(1, s.refine(client, MemScan.Op.SAME, null, null).count);
        assertEquals(-1, psp.dropAfter);
    }

    @Test public void scanAfterABreakIntoAnotherGameIsRefused() throws Exception {
        psp.mode = "game";
        psp.game = "ULUS10041";
        psp.dropAfter = MemScan.CHUNK + 5000;
        boolean[] swapped = {false};
        fails(ToolException.Code.SCAN_GAME_CHANGED, () -> MemScan.start(client, MemScan.Type.U8, null, (done, total) -> {
            if (psp.dropAfter == -1 && !swapped[0]) {       // the PSP came back with another game
                swapped[0] = true;
                psp.game = "UCUS98633";
            }
            return true;
        }));
        assertTrue(swapped[0]);
    }

    @Test public void scanStopsWhileItWaitsForThePsp() throws Exception {
        psp.mode = "game";
        psp.dropAfter = 5000;
        fails(ToolException.Code.CANCELLED, () -> MemScan.start(client, MemScan.Type.U8, null, (done, total) -> psp.dropAfter != -1));
    }

    @Test public void uploadTakesOverTheOldFile() throws Exception {
        for (boolean old : new boolean[]{false, true}) {       // by RENAME, else by COPY
            psp.old = old;
            file("ms0:/a.bin", "old");
            file("ms0:/a.bin.pspdb-new", "newer");
            assertTrue(new PspFiles(client).takeOver("ms0:/a.bin.pspdb-new", "ms0:/a.bin", 5));
            assertArrayEquals(bytes("newer"), psp.files.get("ms0:/a.bin"));
            assertNull(psp.files.get("ms0:/a.bin.pspdb-new"));
        }
    }

    private void put32(int off, int v) {
        for (int i = 0; i < 4; i++) psp.ram[off + i] = (byte) (v >>> 8 * i);
    }

    @Test public void scanNarrowsDown() throws Exception {
        put32(100 * 4, 500);
        put32(2 * MemScan.CHUNK + 8, 500);
        MemScan s = MemScan.start(client, MemScan.Type.U32, "500", null);
        assertEquals(2, s.count);
        put32(100 * 4, 450);
        MemScan less = s.refine(client, MemScan.Op.DOWN, "50", null);
        assertEquals(1, less.count);
        assertEquals(2, s.count);       // the step before stays for undo
        MemScan.Hit hit = less.first(client, 10).get(0);
        assertEquals(FakePsp.BASE + 400, hit.address);
        assertEquals(450, hit.raw);
        assertEquals(1, less.refine(client, MemScan.Op.SAME, null, null).count);
        assertEquals(0, less.refine(client, MemScan.Op.CHANGED, null, null).count);
        MemScan.poke(client, hit.address, 999, 4);
        assertEquals(1, less.refine(client, MemScan.Op.EQ, "999", null).count);
        assertEquals(1, less.refine(client, MemScan.Op.UP, null, null).count);
        MemScan all = MemScan.start(client, MemScan.Type.U8, null, null);
        assertEquals(psp.ram.length, all.count);
    }

    @Test public void scanValues() throws Exception {
        assertEquals(0xFF, MemScan.whole("-1", 1));
        assertEquals(0x80000000L, MemScan.whole("0x80000000", 4));
        fails(ToolException.Code.SCAN_VALUE, () -> MemScan.whole("256", 1));
        fails(ToolException.Code.SCAN_VALUE, () -> MemScan.whole("x", 4));
        put32(40, Float.floatToIntBits(1.26f));
        assertEquals(1, MemScan.start(client, MemScan.Type.FLOAT, "1.3", null).count);
    }

    @Test public void freezeList() throws Exception {
        MemScan.freeze(client, FakePsp.BASE + 4, 7, 2);
        assertEquals(7, MemScan.frozen(client).get(0).value);
        MemScan.unfreeze(client, FakePsp.BASE + 4);
        assertTrue(MemScan.frozen(client).isEmpty());
        fails(ToolException.Code.SCAN_NOT_FROZEN, () -> MemScan.unfreeze(client, FakePsp.BASE + 4));
    }

    @Test public void cheatGoesIntoTheGamesSection() throws Exception {
        String db = "ms0:/seplugins/cwcheat/cheat.db";
        dir("ms0:/seplugins");
        dir("ms0:/seplugins/cwcheat");
        file(db, "_S ULUS-10041\r\n_G Game\r\n_C0 a\r\n_L 0x00000001 0x00000002\r\n_S UCES-00001\r\n");
        Cheats c = new Cheats(new PspFiles(client));
        assertEquals(Arrays.asList(db), c.databases());
        fails(ToolException.Code.CHEAT_NO_GAME, () -> c.add(db, FakePsp.BASE + 16, 5, 4, "gold"));
        psp.game = "ULUS10041";
        String old = at(db);
        c.add(db, FakePsp.BASE + 16, 5, 4, "gold");
        assertEquals(old.replace("_S UCES", "_C0 gold\r\n_L 0x20000010 0x00000005\r\n_S UCES"), at(db));
        assertEquals(old, at(db + ".bak"));
    }

    @Test public void cheatCutAnywhereLeavesTheDatabaseWhole() throws Exception {
        String db = "ms0:/seplugins/cwcheat/cheat.db";
        for (boolean done : new boolean[]{false, true}) {
            int cut = 0;
            for (; cut < 60; cut++) {
                psp.files.clear();
                dir("ms0:/seplugins");
                dir("ms0:/seplugins/cwcheat");
                file(db, "_S ULUS-10041\r\n_G Game\r\n");
                file(db + ".bak", at(db));
                psp.game = "ULUS10041";
                String old = at(db), added = old + "_C0 gold\r\n_L 0x20000010 0x00000005\r\n";
                psp.deadDone = done;
                psp.deadAfter = cut;
                try {
                    new Cheats(new PspFiles(client)).add(db, FakePsp.BASE + 16, 5, 4, "gold");
                } catch (IOException e) {
                    // expected
                }
                boolean hit = psp.dead;
                psp.dead = false;
                psp.deadAfter = -1;
                client.close();
                assertTrue(cut + " " + at(db), old.equals(at(db)) || added.equals(at(db)));
                if (!hit) break;
            }
            assertTrue(cut > 4 && cut < 60);
        }
    }

    @Test public void floatsCanBeTypedBack() throws Exception {
        for (float f : new float[]{1.0e7f, 1.0e-5f, -2.5f}) {
            long raw = Float.floatToIntBits(f) & 0xFFFFFFFFL;
            assertEquals(raw, MemScan.bits(MemScan.typed(raw, MemScan.Type.FLOAT), MemScan.Type.FLOAT));
        }
    }

    @Test public void stateWithoutAList() throws Exception {
        plugins(OURS);
        psp.files.remove(LIST);
        file(Plugins.PREV, OURS);
        assertTrue(manager().state().previous);
    }

    @Test public void recordingRoundTrip() throws Exception {
        String text = "3 x+up\n70000 -\n2 o 0 255\n";
        byte[] d = Macro.fromText(text);
        assertEquals(4 * 8, d.length);
        Macro.play(client, text);
        assertArrayEquals(d, psp.macro.toByteArray());
        assertEquals(Macro.PLAYING, Macro.state(client));
        Macro.stop(client);
        String read = Macro.finish(client);
        assertArrayEquals(d, Macro.fromText(read));
        fails(ToolException.Code.MACRO_BAD, () -> Macro.fromText("1 nothing"));
        fails(ToolException.Code.MACRO_EMPTY, () -> Macro.fromText("# empty"));
        StringBuilder many = new StringBuilder();
        for (int i = 0; i < 2048; i++) many.append("1 x\n");
        psp.macro.reset();
        Macro.play(client, many.toString());
        assertEquals(2048 * 8, psp.macro.size());
    }
}
