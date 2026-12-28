package io.github.solomag.pspdb;

import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.view.View;
import android.widget.TextView;
import io.github.solomag.pspdb.proto.PspException;
import io.github.solomag.pspdb.proto.PspFiles;
import io.github.solomag.pspdb.proto.Saves;
import io.github.solomag.pspdb.proto.ToolException;
import java.io.IOException;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Saves copied to the phone with their history, compared and put back. */
final class SavesView implements ToolsPanel.Tool {
    private final ToolsPanel tools;
    private final MainActivity host;
    private final ToolsPanel.Screen screen;
    private final TextView repair;
    private Saves.Listing listing;
    /** The copies on the phone, read off the main thread. */
    private Map<String, List<Saves.Version>> copiesOf = new LinkedHashMap<>();
    private int turn;

    private final class Watch implements Saves.Watch {
        private final ToolsPanel.Busy busy;

        Watch(ToolsPanel.Busy busy) {
            this.busy = busy;
        }

        @Override public void step(String what) {
            busy.say(what);
        }

        @Override public boolean cancelled() {
            return busy.cancelled;
        }
    }

    SavesView(ToolsPanel tools) {
        this.tools = tools;
        host = tools.host;
        screen = tools.new Screen(R.string.saves);
        screen.buttons(new int[]{R.string.refresh, R.string.backup_all, R.string.export_zip}, this::load, this::backupAll, this::export);
        repair = screen.buttons(new int[]{R.string.repair}, this::repair)[0];
        repair.setVisibility(View.GONE);
    }

    private Saves saves(io.github.solomag.pspdb.proto.PspClient c) {
        return new Saves(new PspFiles(c), tools.folder("saves"));
    }

    /** For what needs no PSP. */
    private Saves local() {
        return saves(null);
    }

    @Override public View view() {
        return screen.root;
    }

    @Override public void open() {
        if (listing == null) load();
    }

    private void load() {
        tools.job(R.string.saves, true, 0, (c, busy) -> saves(c).list(new Watch(busy)), l -> {
            listing = l;
            render();
        }, this::render);
    }

    /** Every copy has a manifest to read: on the connection's thread, where the copies do not change meanwhile. */
    private void render() {
        int mine = ++turn;
        Saves.Listing now = listing;
        tools.session.run(c -> {
            Saves local = local();
            Map<String, List<Saves.Version>> out = new LinkedHashMap<>();
            if (now != null) for (Saves.Entry e : now.saves) out.put(e.name, local.versions(e.name));
            for (String name : local.stored()) if (!out.containsKey(name)) out.put(name, local.versions(name));
            return out;
        }, found -> {
            if (mine == turn) show(found);
        }, e -> Ui.error(host, e, tools.session.usb));
    }

    private void show(Map<String, List<Saves.Version>> found) {
        copiesOf = found;
        List<ToolsPanel.Item> items = new ArrayList<>();
        List<String> onPsp = new ArrayList<>();
        if (listing != null)
            for (Saves.Entry e : listing.saves) {
                onPsp.add(e.name.toUpperCase(Locale.ROOT));
                List<Saves.Version> versions = of(e.name);
                String copies = versions.isEmpty() ? host.getString(R.string.no_copies)
                        : host.getString(R.string.copies, versions.size(), PspFiles.stampText(versions.get(versions.size() - 1).stamp));
                items.add(new ToolsPanel.Item(e.title.isEmpty() ? e.name : e.title,
                        (e.title.isEmpty() ? "" : e.name + " · ") + Ui.size(host, e.size) + "\n" + copies, () -> actions(e.name, true)));
            }
        for (String name : found.keySet()) {
            List<Saves.Version> versions = of(name);
            if (versions.isEmpty() || onPsp.contains(name.toUpperCase(Locale.ROOT))) continue;
            Saves.Version last = versions.get(versions.size() - 1);
            items.add(new ToolsPanel.Item(last.title.isEmpty() ? name : last.title,
                    name + "\n" + host.getString(listing == null ? R.string.on_phone : R.string.only_on_phone), () -> actions(name, false)));
        }
        screen.set(items);
        boolean cut = listing != null && listing.cutShort;
        repair.setVisibility(cut ? View.VISIBLE : View.GONE);
        screen.note(cut ? host.getString(R.string.restore_was_cut) : items.isEmpty() ? host.getString(R.string.no_saves) : "", cut);
    }

    private List<Saves.Version> of(String save) {
        return copiesOf.getOrDefault(save, Collections.emptyList());
    }

    private void actions(String save, boolean onPsp) {
        List<Integer> what = new ArrayList<>();
        if (onPsp) what.add(R.string.back_up);
        if (!of(save).isEmpty()) what.add(R.string.versions_of_save);
        tools.menu(save, what, w -> {
            if (w == R.string.back_up) backup(save);
            else versions(save);
        });
    }

    private void backup(String save) {
        tools.job(R.string.back_up, true, 0, (c, busy) -> saves(c).backup(save, new Watch(busy)), b -> {
            Ui.toast(host, host.getString(b.made ? R.string.backed_up : R.string.backup_same));
            render();
        }, null);
    }

    private void backupAll() {
        if (listing == null) {
            load();
            return;
        }
        List<Saves.Entry> all = new ArrayList<>(listing.saves);
        tools.job(R.string.backup_all, true, 0, (c, busy) -> {
            Saves s = saves(c);
            Saves.Watch watch = new Watch(busy);
            int made = 0, same = 0;
            StringBuilder failed = new StringBuilder();
            for (Saves.Entry e : all) {
                if (busy.cancelled) throw new ToolException(ToolException.Code.CANCELLED);
                try {
                    if (s.backup(e.name, watch).made) made++;
                    else same++;
                } catch (ToolException x) {
                    if (x.code == ToolException.Code.CANCELLED || x.code == ToolException.Code.OLD_PLUGIN) throw x;
                    failed.append('\n').append(e.name).append(": ").append(Ui.explain(host, x, tools.session.usb));
                } catch (PspException x) {
                    if (!x.isRefusal()) throw x;        // the link is gone: the rest would fail the same way
                    failed.append('\n').append(e.name).append(": ").append(Ui.explain(host, x, tools.session.usb));
                }
            }
            return host.getString(R.string.backup_all_done, made, same) + (failed.length() == 0 ? "" : "\n" + failed);
        }, text -> {
            tools.tell(R.string.backup_all, text);
            render();
        }, this::render);
    }

    private static String why(MainActivity host, Saves.Version v) {
        if (v.why.startsWith("before restoring")) return host.getString(R.string.why_before_restore);
        return v.why.isEmpty() ? "" : host.getString(R.string.why_interrupted);
    }

    private void versions(String save) {
        List<Saves.Version> all = of(save);
        String[] names = new String[all.size()];
        for (int i = 0; i < names.length; i++) {
            Saves.Version v = all.get(names.length - 1 - i);        // newest first
            String why = why(host, v);
            names[i] = PspFiles.stampText(v.stamp) + " · " + Ui.size(host, v.size()) + (why.isEmpty() ? "" : "\n" + why);
        }
        new AlertDialog.Builder(host).setTitle(save).setItems(names, (d, i) -> {
            Saves.Version v = all.get(all.size() - 1 - i);
            tools.menu(PspFiles.stampText(v.stamp), Arrays.asList(R.string.compare, R.string.restore), w -> {
                if (w == R.string.compare) compare(v);
                else restore(v);
            });
        }).setNegativeButton(R.string.close, null).show();
    }

    private void compare(Saves.Version v) {
        tools.job(R.string.compare, false, 0, (c, busy) -> saves(c).diff(v, new Watch(busy)), changes -> {
            StringBuilder text = new StringBuilder();
            for (Saves.Change x : changes)
                text.append(host.getString(x.kind == Saves.Change.Kind.NEW ? R.string.diff_new
                        : x.kind == Saves.Change.Kind.GONE ? R.string.diff_gone : R.string.diff_changed, x.file)).append('\n');
            tools.tell(R.string.compare, changes.isEmpty() ? host.getString(R.string.diff_none) : text);
        }, null);
    }

    private void restore(Saves.Version v) {
        String text = host.getString(R.string.restore_text, v.save, PspFiles.stampText(v.stamp));
        if (Saves.isArk(v.save)) text += "\n\n" + host.getString(R.string.restore_ark);
        Ui.confirm(host, host.getString(R.string.restore_q), text, R.string.restore, true,
                () -> tools.job(R.string.restore, false, R.string.cut_restore, (c, busy) -> saves(c).restore(v, new Watch(busy)), done -> {
                    Ui.toast(host, host.getString(done ? R.string.restored : R.string.restore_same));
                    load();
                }, this::load));
    }

    private void repair() {
        tools.job(R.string.repair, false, R.string.cut_restore, (c, busy) -> saves(c).repair(new Watch(busy)), done -> {
            StringBuilder text = new StringBuilder();
            for (Saves.Repaired r : done)
                text.append(host.getString(r.broughtBack ? R.string.repaired_back : R.string.repaired_removed, r.save)).append('\n');
            tools.tell(R.string.repair, done.isEmpty() ? host.getString(R.string.repaired_nothing) : text);
            load();
        }, this::load);
    }

    private void export() {
        tools.session.run(c -> local().stored().isEmpty(), none -> {
            if (none) Ui.toast(host, host.getString(R.string.nothing_to_export));
            else pickExport();
        }, e -> Ui.error(host, e, tools.session.usb));
    }

    private void pickExport() {
        String name = "pspdb-saves-" + new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(new Date()) + ".zip";
        tools.pick(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/zip").putExtra(Intent.EXTRA_TITLE, name), ToolsPanel.EXPORT);
    }

    /** Needs no PSP, but shares its thread: the copies do not change under it. */
    @Override public void picked(int code, Uri uri) {
        tools.job(R.string.export_zip, false, 0, (c, busy) -> {
            try (OutputStream out = host.getContentResolver().openOutputStream(uri, "wt")) {
                if (out == null) throw new IOException("no stream");
                local().export(out);
            } catch (IOException e) {
                throw new ToolException(ToolException.Code.LOCAL_IO, String.valueOf(e.getMessage()), e);
            }
            return null;
        }, x -> Ui.toast(host, host.getString(R.string.exported)),
                () -> FilesPanel.discard(host.getContentResolver(), uri));     // half a ZIP would pass for a whole one
    }
}
