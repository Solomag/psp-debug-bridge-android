package io.github.solomag.pspdb;

import android.app.AlertDialog;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.view.View;
import android.widget.TextView;
import io.github.solomag.pspdb.proto.Plugins;
import io.github.solomag.pspdb.proto.PspClient;
import io.github.solomag.pspdb.proto.PspFiles;
import io.github.solomag.pspdb.proto.PspText;
import io.github.solomag.pspdb.proto.ToolException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** ARK's plugin list: switch, install, remove, and the way back to the list that booted. */
final class PluginsView implements ToolsPanel.Tool {
    private final ToolsPanel tools;
    private final MainActivity host;
    private final ToolsPanel.Screen screen;
    private final TextView undo, keep;
    private Plugins.State state;

    PluginsView(ToolsPanel tools) {
        this.tools = tools;
        host = tools.host;
        screen = tools.new Screen(R.string.plugins);
        screen.buttons(new int[]{R.string.refresh, R.string.install, R.string.history}, this::load, this::pickPrx, this::history);
        TextView[] way = screen.buttons(new int[]{R.string.undo_change, R.string.keep_change}, () -> rollback(null), this::keep);
        undo = way[0];
        keep = way[1];
        undo.setVisibility(View.GONE);
        keep.setVisibility(View.GONE);
    }

    private Plugins plugins(PspClient c) {
        return new Plugins(new PspFiles(c), tools.folder("plugins-history"));
    }

    @Override public View view() {
        return screen.root;
    }

    @Override public void open() {
        if (state == null) load();
    }

    private void load() {
        tools.job(R.string.plugins, false, 0, (c, busy) -> plugins(c).state(), s -> {
            state = s;
            render();
        }, () -> {
            state = null;
            screen.set(new ArrayList<>());
        });
    }

    private void render() {
        List<ToolsPanel.Item> items = new ArrayList<>();
        for (Plugins.Line x : state.lines) {
            ToolsPanel.Item item = new ToolsPanel.Item(x.path,
                    host.getString(x.on() ? R.string.plugin_on : R.string.plugin_off, x.where), () -> actions(x));
            if (!x.on()) item.color = R.color.muted;
            items.add(item);
        }
        screen.set(items);
        boolean unproven = state.armed || state.trying;
        undo.setVisibility(state.previous ? View.VISIBLE : View.GONE);
        keep.setVisibility(unproven || state.failed ? View.VISIBLE : View.GONE);
        int note = state.failed ? R.string.plugins_failed : state.trying ? R.string.plugins_trying
                : state.armed ? R.string.plugins_armed : !state.guard ? R.string.plugins_no_guard
                : state.lines.isEmpty() ? R.string.plugins_none : 0;
        screen.note(note == 0 ? "" : host.getString(note), state.failed || note == R.string.plugins_no_guard);
    }

    private void actions(Plugins.Line x) {
        List<Integer> what = new ArrayList<>();
        what.add(x.on() ? R.string.switch_off : R.string.switch_on);
        if (!x.ours()) {
            what.add(R.string.remove_line);
            what.add(R.string.remove_file);
        }
        tools.menu(x.path, what, w -> {
            if (w == R.string.switch_on) change(c -> plugins(c).setOn(x.path, true, false));
            else if (w == R.string.switch_off && x.ours())
                Ui.confirm(host, x.path, host.getString(R.string.off_ours), R.string.switch_off, true,
                        () -> change(c -> plugins(c).setOn(x.path, false, true)));
            else if (w == R.string.switch_off) change(c -> plugins(c).setOn(x.path, false, false));
            else {
                boolean file = w == R.string.remove_file;
                Ui.confirm(host, host.getString(w), x.path + "\n\n" + host.getString(file ? R.string.remove_file_text : R.string.remove_line_text),
                        R.string.delete, true, () -> change(c -> plugins(c).remove(x.path, file)));
            }
        });
    }

    private interface Change {
        Plugins.Advice run(PspClient c) throws IOException;
    }

    private void change(Change what) {
        tools.job(R.string.plugins, false, R.string.cut_plugins, (c, busy) -> {
            busy.say(host.getString(R.string.plugins_writing));
            return what.run(c);
        }, advice -> changed(advice, ""), this::load);
    }

    private String words(Plugins.Advice a) {
        switch (a.kind) {
            case NO_GUARD: return host.getString(R.string.advice_no_guard);
            case PSPDB_OFF: return host.getString(R.string.advice_pspdb_off);
            case BEFORE_PSPDB: return host.getString(R.string.advice_before, a.early);
            case COVERED: return host.getString(R.string.advice_covered);
            default: return "";
        }
    }

    /** What to expect, and the restart that brings the change into force. */
    private void changed(Plugins.Advice advice, String extra) {
        String text = host.getString(R.string.plugins_done);
        if (!words(advice).isEmpty()) text += "\n\n" + words(advice);
        if (!extra.isEmpty()) text += "\n\n" + extra;
        state = null;
        new AlertDialog.Builder(host).setTitle(R.string.plugins).setMessage(text + "\n\n" + host.getString(R.string.reboot_text))
                .setPositiveButton(R.string.reboot_xmb, (d, w) -> {
                    screen.set(new ArrayList<>());
                    screen.note(host.getString(R.string.press_refresh), false);
                    host.leave(c -> {
                        c.reboot(PspClient.REBOOT_XMB);
                        return null;
                    }, R.string.rebooting);
                })
                .setNegativeButton(R.string.later, (d, w) -> load())
                .setOnCancelListener(d -> load()).show();
    }

    private void rollback(String stamp) {
        boolean held = state != null && (state.trying || state.failed);
        Ui.confirm(host, host.getString(R.string.undo_change), host.getString(stamp == null ? R.string.undo_text : R.string.history_text),
                R.string.put_back, true,
                () -> tools.job(R.string.plugins, false, R.string.cut_plugins, (c, busy) -> {
                    busy.say(host.getString(R.string.plugins_writing));
                    return plugins(c).rollback(stamp);
                }, r -> {
                    String extra = r.missing.isEmpty() ? "" : host.getString(R.string.plugins_missing, String.join("\n", r.missing));
                    if (held) extra += (extra.isEmpty() ? "" : "\n\n") + host.getString(R.string.plugins_held_again);
                    changed(r.advice, extra);
                },
                        this::load));
    }

    private void keep() {
        int text = state != null && state.trying ? R.string.keep_trying_text
                : state != null && state.failed && !state.armed ? R.string.keep_failed_text : R.string.keep_text;
        Ui.confirm(host, host.getString(R.string.keep_change), host.getString(text), R.string.keep_change, text == R.string.keep_trying_text,
                () -> tools.job(R.string.plugins, false, 0, (c, busy) -> {
                    plugins(c).confirm();
                    return null;
                }, x -> load(), this::load));
    }

    private void history() {
        Plugins local = plugins(null);
        List<String> all = local.stamps();
        if (all.isEmpty()) {
            Ui.toast(host, host.getString(R.string.history_none));
            return;
        }
        String[] names = new String[all.size()];
        for (int i = 0; i < names.length; i++) names[i] = PspFiles.stampText(all.get(names.length - 1 - i));
        new AlertDialog.Builder(host).setTitle(R.string.history).setItems(names, (d, i) -> {
            String stamp = all.get(all.size() - 1 - i);
            StringBuilder text = new StringBuilder();
            try {
                for (Plugins.Line x : local.kept(stamp))
                    text.append(x.path).append('\n').append(host.getString(x.on() ? R.string.plugin_on : R.string.plugin_off, x.where)).append("\n\n");
            } catch (IOException e) {
                Ui.error(host, e, tools.session.usb);
                return;
            }
            new AlertDialog.Builder(host).setTitle(names[i]).setMessage(text).setPositiveButton(R.string.put_back, (x, w) -> rollback(stamp))
                    .setNegativeButton(R.string.close, null).show();
        }).setNegativeButton(R.string.close, null).show();
    }

    // ---------------------------------------------------------------- install

    private void pickPrx() {
        tools.pick(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*"), ToolsPanel.PLUGIN);
    }

    @Override public void picked(int code, Uri uri) {
        String[] name = {""};
        tools.job(R.string.install, false, 0, (c, busy) -> {
            try {
                try (Cursor q = host.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                    if (q != null && q.moveToFirst()) name[0] = PspText.safeName(String.valueOf(q.getString(0)));
                }
                try (InputStream in = host.getContentResolver().openInputStream(uri)) {
                    if (in == null) throw new IOException("no stream");
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] b = new byte[65536];
                    for (int n; (n = in.read(b)) > 0; ) {
                        out.write(b, 0, n);
                        if (out.size() > 8 << 20) throw new ToolException(ToolException.Code.PLUGIN_NOT_PRX, name[0]);
                    }
                    return out.toByteArray();
                }
            } catch (ToolException e) {
                throw e;
            } catch (IOException e) {
                throw new ToolException(ToolException.Code.LOCAL_IO, String.valueOf(e.getMessage()), e);
            }
        }, data -> places(name[0], data), null);
    }

    private void places(String name, byte[] data) {
        boolean[] on = new boolean[Plugins.PLACES.length];
        String[] labels = {host.getString(R.string.place_vsh), host.getString(R.string.place_game), host.getString(R.string.place_umd),
                host.getString(R.string.place_homebrew), host.getString(R.string.place_pops)};
        new AlertDialog.Builder(host).setTitle(host.getString(R.string.install_where, name))
                .setMultiChoiceItems(labels, on, (d, i, checked) -> on[i] = checked)
                .setPositiveButton(R.string.install, (d, w) -> {
                    List<String> where = new ArrayList<>(Arrays.asList(Plugins.PLACES));
                    for (int i = on.length - 1; i >= 0; i--) if (!on[i]) where.remove(i);
                    if (where.isEmpty()) Ui.toast(host, host.getString(R.string.install_nowhere));
                    else change(c -> plugins(c).install(name, data, where));
                })
                .setNegativeButton(R.string.cancel, null).show();
    }
}
