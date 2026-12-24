package io.github.solomag.pspdb.proto;

import java.nio.charset.StandardCharsets;

/**
 * The fake PSP as a program, to try the app's screens without a PSP: it listens on 127.0.0.1:5560, and
 * "adb reverse tcp:5560 tcp:5560" makes that the phone's own 127.0.0.1:5560. Stops by itself after 20 minutes.
 */
final class FakePspMain {
    public static void main(String[] args) throws Exception {
        FakePsp p = new FakePsp(5560);
        p.files.put("ms0:/ISO/Test game.iso", new byte[3_000_000]);
        p.files.put("ms0:/ISO/", new byte[0]);
        p.files.put("ms0:/PSP/", new byte[0]);
        p.files.put("ms0:/PSP/GAME/", new byte[0]);
        p.files.put("ms0:/PSP/GAME/HELLO/", new byte[0]);
        p.files.put("ms0:/PSP/GAME/HELLO/EBOOT.PBP", new byte[100_000]);
        p.files.put("ms0:/notes.txt", "hello\n".getBytes(StandardCharsets.UTF_8));
        p.files.put(PspText.LOG, "0.1 start\n0.2 wifi up\n".getBytes(StandardCharsets.UTF_8));
        // for the tools: a save, a plugin list, a cheat database, a running game
        p.files.put("ms0:/PSP/SAVEDATA/", new byte[0]);
        p.files.put("ms0:/PSP/SAVEDATA/ULUS10041DATA/", new byte[0]);
        p.files.put("ms0:/PSP/SAVEDATA/ULUS10041DATA/DATA.BIN", "level 1".getBytes(StandardCharsets.UTF_8));
        p.files.put("ms0:/SEPLUGINS/", new byte[0]);
        p.files.put("ms0:/SEPLUGINS/pspdb/", new byte[0]);
        p.files.put("ms0:/SEPLUGINS/pspdb/pspdb.prx", new byte[]{'~', 'P', 'S', 'P'});
        p.files.put("ms0:/SEPLUGINS/PLUGINS.TXT",
                "vsh, ms0:/SEPLUGINS/pspdb/pspdb.prx, on\r\ngame, ms0:/SEPLUGINS/other.prx, off\r\n".getBytes(StandardCharsets.UTF_8));
        p.files.put("ms0:/SEPLUGINS/TempAR/", new byte[0]);
        p.files.put("ms0:/SEPLUGINS/TempAR/CHEAT.DB", "_S ULUS-10041\r\n_G Test\r\n".getBytes(StandardCharsets.UTF_8));
        p.game = "ULUS10041";
        p.ram[400] = 100;
        p.macro.write(new byte[]{60, 0, (byte) 128, (byte) 128, 0, 0x40, 0, 0});
        System.out.println("fake PSP on " + p.address());
        int seen = 0;
        for (long end = System.nanoTime() + 1_200_000_000_000L; System.nanoTime() < end; Thread.sleep(100)) {
            for (; seen < p.log.size(); seen++) {
                String s = p.log.get(seen);
                if (!s.startsWith("2 ")) System.out.println(s);         // pictures would fill the screen
            }
        }
        p.close();
    }
}
