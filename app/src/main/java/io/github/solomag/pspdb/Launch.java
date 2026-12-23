package io.github.solomag.pspdb;

import android.app.AlertDialog;
import io.github.solomag.pspdb.proto.DirEntry;
import io.github.solomag.pspdb.proto.PspClient;
import io.github.solomag.pspdb.proto.PspException;
import io.github.solomag.pspdb.proto.PspText;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Starting games, restarting the PSP. */
final class Launch {
    private Launch() {
    }

    static void run(MainActivity host, String path) {
        String what = path.toLowerCase(java.util.Locale.ROOT).endsWith("/eboot.pbp") ? PspText.parent(path) : path;
        what = what.substring(what.lastIndexOf('/') + 1);
        Ui.confirm(host, host.getString(R.string.run_q, what), host.getString(PspText.isIso(path) ? R.string.run_text : R.string.run_text_eboot),
                R.string.run, false, () -> host.leave(c -> {
                    c.run(path);
                    return null;
                }, R.string.starting));
    }

    static void reboot(MainActivity host) {
        String[] modes = {host.getString(R.string.reboot_xmb), host.getString(R.string.reboot_cold), host.getString(R.string.power_off)};
        new AlertDialog.Builder(host).setTitle(R.string.reboot).setItems(modes, (d, which) ->
                Ui.confirm(host, modes[which] + "?", host.getString(which == PspClient.REBOOT_OFF ? R.string.off_text : R.string.reboot_text),
                        which == PspClient.REBOOT_OFF ? R.string.power_off_yes : R.string.reboot_yes, true, () -> {
                            Session.Work<Void> work = c -> {
                                c.reboot(which);
                                return null;
                            };
                            if (which == PspClient.REBOOT_OFF) host.turnOff(work);
                            else host.leave(work, R.string.rebooting);
                        })).setNegativeButton(R.string.cancel, null).show();
    }

    /** ISO/CSO files and homebrew folders of the Memory Stick. */
    static void choose(MainActivity host, Session session) {
        Ui.toast(host, host.getString(R.string.reading));
        session.run(Launch::games, paths -> {
            if (paths.isEmpty()) {
                Ui.toast(host, host.getString(R.string.no_games));
                return;
            }
            String[] names = new String[paths.size()];
            for (int i = 0; i < names.length; i++) {
                String p = paths.get(i);
                names[i] = PspText.isIso(p) ? p.substring("ms0:/ISO/".length()) : p.substring("ms0:/PSP/GAME/".length(), p.lastIndexOf('/'));
            }
            new AlertDialog.Builder(host).setTitle(R.string.launch).setItems(names, (d, i) -> run(host, paths.get(i)))
                    .setNegativeButton(R.string.cancel, null).show();
        }, e -> Ui.error(host, e, session.usb));
    }

    private static List<String> games(PspClient c) throws IOException {
        List<String> out = new ArrayList<>();
        for (DirEntry e : sorted(c, "ms0:/ISO")) {
            String p = "ms0:/ISO/" + e.name;
            if (!e.dir && PspText.isIso(e.name)) out.add(p);
            else if (e.dir && !e.name.equalsIgnoreCase("VIDEO"))        // ARK's categories
                for (DirEntry in : sorted(c, p)) if (!in.dir && PspText.isIso(in.name)) out.add(p + "/" + in.name);
        }
        for (DirEntry e : sorted(c, "ms0:/PSP/GAME")) if (e.dir) out.add("ms0:/PSP/GAME/" + e.name + "/EBOOT.PBP");
        return out;
    }

    private static List<DirEntry> sorted(PspClient c, String dir) throws IOException {
        List<DirEntry> out;
        try {
            out = c.list(dir);
        } catch (PspException e) {
            if (e.kind == PspException.Kind.REMOTE) return new ArrayList<>();       // no such folder
            throw e;
        }
        out.removeIf(e -> e.badName);
        out.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
        return out;
    }
}
