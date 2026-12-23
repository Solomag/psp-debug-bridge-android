package io.github.solomag.pspdb;

import android.app.AlertDialog;
import io.github.solomag.pspdb.proto.Games;
import io.github.solomag.pspdb.proto.PspClient;
import io.github.solomag.pspdb.proto.PspText;
import java.util.concurrent.atomic.AtomicBoolean;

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

    /** Everything that can be started, to choose from. */
    static void choose(MainActivity host, Session session) {
        // many folders take a while on the only connection: the dialog keeps a second search away and can stop this one
        AtomicBoolean over = new AtomicBoolean(), running = new AtomicBoolean();
        Runnable cancel = () -> {
            over.set(true);
            if (running.get()) session.breakLink();     // the PSP may have stopped answering; before its turn the link is another command's
        };
        AlertDialog wait = new AlertDialog.Builder(host).setTitle(R.string.launch).setMessage(R.string.reading)
                .setNegativeButton(R.string.cancel, (d, w) -> cancel.run()).setOnCancelListener(d -> cancel.run())
                .setOnDismissListener(d -> {
                    over.set(true);
                    host.keepScreenOn(false);
                }).create();
        wait.setCanceledOnTouchOutside(false);
        wait.show();
        host.keepScreenOn(true);                        // the screen going off would end the search
        host.searching = wait;
        session.run(c -> {
            running.set(true);
            try {
                return Games.find(c, over::get);
            } finally {
                running.set(false);
            }
        }, paths -> {
            if (!wait.isShowing()) return;
            wait.dismiss();
            if (paths.isEmpty()) {
                Ui.toast(host, host.getString(R.string.no_games));
                return;
            }
            String[] names = new String[paths.size()];
            for (int i = 0; i < names.length; i++) names[i] = Games.title(paths.get(i));
            new AlertDialog.Builder(host).setTitle(R.string.launch).setItems(names, (d, i) -> run(host, paths.get(i)))
                    .setNegativeButton(R.string.cancel, null).show();
        }, e -> {
            if (!wait.isShowing()) return;
            wait.dismiss();
            Ui.error(host, e, session.usb);
        });
    }
}
