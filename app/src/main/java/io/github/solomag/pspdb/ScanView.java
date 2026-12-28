package io.github.solomag.pspdb;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import io.github.solomag.pspdb.proto.Cheats;
import io.github.solomag.pspdb.proto.MemScan;
import io.github.solomag.pspdb.proto.PspFiles;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Finds a value in the running game's memory by narrowing down; writes, freezes, saves as a cheat code. */
final class ScanView implements ToolsPanel.Tool {
    private static final int SHOWN = 50;

    private final ToolsPanel tools;
    private final MainActivity host;
    private final ToolsPanel.Screen screen;
    private final Spinner type, op;
    private final EditText value;
    private final TextView first, next, undo;
    private MemScan scan, before;

    ScanView(ToolsPanel tools) {
        this.tools = tools;
        host = tools.host;
        screen = tools.new Screen(R.string.scan);
        type = spinner(host.getResources().getStringArray(R.array.scan_types));
        type.setSelection(2);
        op = spinner(host.getResources().getStringArray(R.array.scan_ops));
        value = new EditText(host);
        value.setSingleLine();
        value.setHint(R.string.scan_value);
        value.setTextSize(16);
        LinearLayout row = Ui.row(host);
        row.addView(type, Ui.share(host, 0));
        row.addView(op, Ui.share(host, 8));
        screen.top.addView(row);
        screen.top.addView(value, Ui.wide(host, 0));
        TextView[] b = screen.buttons(new int[]{R.string.scan_first, R.string.scan_next, R.string.scan_undo, R.string.frozen},
                this::first, this::next, this::undo, this::frozen);
        first = b[0];
        next = b[1];
        undo = b[2];
        state();
    }

    private Spinner spinner(String[] names) {
        Spinner s = new Spinner(host);
        ArrayAdapter<String> a = new ArrayAdapter<>(host, android.R.layout.simple_spinner_item, names);
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        s.setAdapter(a);
        s.setMinimumHeight(Ui.dp(host, 48));
        return s;
    }

    @Override public View view() {
        return screen.root;
    }

    @Override public void open() {
    }

    private void state() {
        boolean on = scan != null;
        first.setText(on ? R.string.scan_new : R.string.scan_first);
        type.setEnabled(!on);
        op.setVisibility(on ? View.VISIBLE : View.GONE);
        next.setEnabled(on);
        next.setAlpha(on ? 1 : 0.4f);
        undo.setEnabled(before != null);
        undo.setAlpha(before != null ? 1 : 0.4f);
        if (!on) {
            screen.note(host.getString(R.string.scan_how), false);
            screen.set(new ArrayList<>());
        }
    }

    /** "New scan" first only forgets the old one: the type can be chosen again. */
    private void first() {
        if (scan != null) {
            scan = before = null;
            state();
            return;
        }
        MemScan.Type t = MemScan.Type.values()[type.getSelectedItemPosition()];
        String v = value.getText().toString().trim();
        tools.job(R.string.scan_first, true, 0, (c, busy) -> {
            MemScan s = MemScan.start(c, t, v, busy::progress);
            return new Object[]{s, s.first(c, SHOWN)};
        }, r -> found(null, r), null);
    }

    private void next() {
        if (scan == null) return;
        MemScan from = scan;
        MemScan.Op o = MemScan.Op.values()[op.getSelectedItemPosition()];
        String v = value.getText().toString().trim();
        before = null;          // two copies of the memory are enough to hold; a third may not fit
        state();
        tools.job(R.string.scan_next, true, 0, (c, busy) -> {
            MemScan s = from.refine(c, o, v, busy::progress);
            return new Object[]{s, s.first(c, SHOWN)};
        }, r -> found(from, r), null);
    }

    private void undo() {
        if (before == null) return;
        MemScan back = before;
        tools.job(R.string.scan_undo, false, 0, (c, busy) -> new Object[]{back, back.first(c, SHOWN)}, r -> found(null, r), null);
    }

    @SuppressWarnings("unchecked")
    private void found(MemScan previous, Object[] r) {
        scan = (MemScan) r[0];
        before = previous;
        state();
        List<ToolsPanel.Item> items = new ArrayList<>();
        for (MemScan.Hit h : (List<MemScan.Hit>) r[1])
            items.add(new ToolsPanel.Item(MemScan.hexAddress(h.address), MemScan.show(h.raw, scan.type), () -> actions(h)));
        screen.set(items);
        screen.note(host.getString(scan.count > items.size() ? R.string.scan_found_more : R.string.scan_found, scan.count, items.size()), false);
    }

    private void actions(MemScan.Hit h) {
        if (scan == null) return;
        int width = scan.type.width;
        MemScan.Type t = scan.type;
        List<Integer> what = new ArrayList<>();
        what.add(R.string.write_value);
        what.add(R.string.freeze);
        what.add(R.string.add_cheat);
        what.add(R.string.copy_address);
        tools.menu(MemScan.hexAddress(h.address), what, w -> {
            if (w == R.string.copy_address) {
                host.getSystemService(ClipboardManager.class)
                        .setPrimaryClip(ClipData.newPlainText("pspdb", MemScan.hexAddress(h.address)));
                Ui.toast(host, host.getString(R.string.copied));
                return;
            }
            String now = MemScan.typed(h.raw, t);
            MemScan from = scan;
            ask(w, now, typed -> {
                if (w == R.string.add_cheat) cheat(from, h, typed, width, t);
                else tools.job(w, false, 0, (c, busy) -> {
                    long bits = MemScan.bits(typed[0], t);
                    from.sameGame(c);
                    if (w == R.string.freeze) MemScan.freeze(c, h.address, bits, width);
                    else MemScan.poke(c, h.address, bits, width);
                    return null;
                }, x -> Ui.toast(host, host.getString(w == R.string.freeze ? R.string.frozen_done : R.string.written)), null);
            });
        });
    }

    /** The scan is of something that no longer runs: nothing may be written from it. */
    void gameChanged() {
        new AlertDialog.Builder(host).setTitle(R.string.failed).setMessage(R.string.t_game_changed)
                .setPositiveButton(R.string.scan_new, (d, w) -> {
                    scan = before = null;
                    state();
                })
                .setNegativeButton(R.string.cancel, null).show();
    }

    private interface Typed {
        void on(String[] typed);
    }

    /** The value, and for a cheat code its name. */
    private void ask(int title, String now, Typed then) {
        Context c = host;
        LinearLayout col = Ui.column(c);
        col.setPadding(Ui.dp(c, 20), Ui.dp(c, 8), Ui.dp(c, 20), 0);
        EditText v = new EditText(c);
        v.setSingleLine();
        v.setText(now);
        v.setHint(R.string.scan_value);
        col.addView(v);
        EditText name = new EditText(c);
        name.setSingleLine();
        name.setHint(R.string.cheat_name);
        if (title == R.string.add_cheat) col.addView(name);
        new AlertDialog.Builder(c).setTitle(title).setView(col)
                .setPositiveButton(R.string.ok, (d, w) -> then.on(new String[]{v.getText().toString(), name.getText().toString()}))
                .setNegativeButton(R.string.cancel, null).show();
    }

    private void cheat(MemScan from, MemScan.Hit h, String[] typed, int width, MemScan.Type t) {
        tools.job(R.string.add_cheat, false, 0, (c, busy) -> {
            from.sameGame(c);
            return new Cheats(new PspFiles(c)).databases();
        }, dbs -> {
            if (dbs.isEmpty()) {
                tools.tell(R.string.add_cheat, host.getString(R.string.no_cheat_db, String.join("\n", Cheats.DATABASES)));
                return;
            }
            String[] names = dbs.toArray(new String[0]);
            new AlertDialog.Builder(host).setTitle(R.string.cheat_which).setItems(names, (d, i) ->
                    tools.job(R.string.add_cheat, false, R.string.cut_cheat, (c, busy) -> {
                        long bits = MemScan.bits(typed[0], t);
                        from.sameGame(c);
                        new Cheats(new PspFiles(c)).add(names[i], h.address, bits, width, typed[1]);
                        return null;
                    }, x -> Ui.toast(host, host.getString(R.string.cheat_added)), null))
                    .setNegativeButton(R.string.cancel, null).show();
        }, null);
    }

    private void frozen() {
        tools.job(R.string.frozen, false, 0, (c, busy) -> MemScan.frozen(c), list -> {
            if (list.isEmpty()) {
                tools.tell(R.string.frozen, host.getString(R.string.frozen_none));
                return;
            }
            String[] names = new String[list.size()];
            for (int i = 0; i < names.length; i++) {
                MemScan.Frozen f = list.get(i);
                names[i] = String.format(Locale.ROOT, "%s = %d  (%d)", MemScan.hexAddress(f.address), f.value, f.width * 8);
            }
            new AlertDialog.Builder(host).setTitle(R.string.unfreeze_title)
                    .setItems(names, (d, i) -> tools.job(R.string.frozen, false, 0, (c, busy) -> {
                        MemScan.unfreeze(c, list.get(i).address);
                        return null;
                    }, x -> Ui.toast(host, host.getString(R.string.unfrozen)), null))
                    .setNeutralButton(R.string.unfreeze_all, (d, w) -> tools.job(R.string.frozen, false, 0, (c, busy) -> {
                        MemScan.unfreezeAll(c);
                        return null;
                    }, x -> Ui.toast(host, host.getString(R.string.unfrozen)), null))
                    .setNegativeButton(R.string.close, null).show();
        }, null);
    }
}
