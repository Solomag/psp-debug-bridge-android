package io.github.solomag.pspdb;

import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import io.github.solomag.pspdb.proto.PspText;
import java.util.Map;

/** Battery, space, mode; the log and the last crash; launch and restart. */
final class StatusPanel implements Panel {
    private static final int LOG_MAX = 64 * 1024, CRASH_MAX = 256 * 1024;

    private final MainActivity host;
    private final Session session;
    private final ScrollView root;
    private final LinearLayout facts;
    private final TextView note;

    StatusPanel(MainActivity host, Session session) {
        this.host = host;
        this.session = session;
        root = new ScrollView(host);
        LinearLayout col = Ui.column(host);
        int pad = Ui.dp(host, 16);
        col.setPadding(pad, pad, pad, pad);
        root.addView(col);
        facts = Ui.column(host);
        col.addView(facts);
        note = Ui.text(host, "", 14, R.color.muted);
        col.addView(note, Ui.wide(host, 8));
        pair(col, 16, Ui.button(host, R.string.refresh, this::load), Ui.button(host, R.string.shot, () -> Shots.take(host, session)));
        pair(col, 10, Ui.button(host, R.string.log, () -> text(R.string.log, PspText.LOG, LOG_MAX)),
                Ui.button(host, R.string.crash, () -> text(R.string.crash, PspText.CRASH_LOG, CRASH_MAX)));
        pair(col, 10, Ui.button(host, R.string.launch, () -> Launch.choose(host, session)),
                Ui.button(host, R.string.reboot, () -> Launch.reboot(host)));
        col.addView(Ui.button(host, R.string.disconnect, () -> host.disconnect(null)), Ui.wide(host, 24));
    }

    private void pair(LinearLayout col, int top, View a, View b) {
        LinearLayout r = Ui.row(host);
        r.setBaselineAligned(false);
        LinearLayout.LayoutParams pa = Ui.share(host, 0), pb = Ui.share(host, 10);
        pa.height = pb.height = ViewGroup.LayoutParams.MATCH_PARENT;
        r.addView(a, pa);
        r.addView(b, pb);
        col.addView(r, Ui.wide(host, top));
    }

    @Override public View view() {
        return root;
    }

    @Override public void open() {
        load();
    }

    @Override public void shut() {
    }

    @Override public boolean back() {
        return false;
    }

    private void load() {
        note.setTextColor(host.getColor(R.color.muted));
        note.setText(R.string.reading);
        session.run(c -> c.info(), this::show, e -> {
            note.setTextColor(host.getColor(R.color.danger));
            note.setText(Ui.explain(host, e, session.usb));
        });
    }

    private void text(int title, String path, int max) {
        Ui.toast(host, host.getString(R.string.reading));
        session.run(c -> c.text(c.at(path), max), t -> {
            String s = t == null ? "" : title == R.string.crash ? PspText.lastCrash(t) : t.trim();
            if (s.isEmpty()) Ui.toast(host, host.getString(title == R.string.crash ? R.string.no_crash : R.string.no_log));
            else Ui.longText(host, title, s, title != R.string.crash);     // the cause of a crash comes first
        }, e -> Ui.error(host, e, session.usb));
    }

    // ---------------------------------------------------------------- facts

    private void show(Map<String, String> m) {
        note.setText("");
        facts.removeAllViews();
        fact(R.string.battery, battery(m));
        fact(R.string.space, space(m));
        fact(R.string.mode, mode(m));
        fact(R.string.address, session.title);
        fact(R.string.versions, host.getString(R.string.versions_text, m.getOrDefault("version", "?"), firmware(m.get("firmware"))));
        fact(R.string.clock, host.getString(R.string.mhz, m.getOrDefault("cpu_mhz", "?")));
    }

    private void fact(int name, String value) {
        LinearLayout r = Ui.column(host);
        r.setPadding(0, Ui.dp(host, 8), 0, Ui.dp(host, 8));
        r.addView(Ui.text(host, host.getString(name), 13, R.color.muted));
        TextView v = Ui.text(host, value, 18, R.color.text);
        v.setTextIsSelectable(true);
        r.addView(v);
        facts.addView(r);
    }

    private static int number(Map<String, String> m, String key) {
        try {
            return Integer.parseInt(m.getOrDefault(key, "-1").replace("%", ""));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private String battery(Map<String, String> m) {
        if (number(m, "battery_present") == 0) return host.getString(R.string.battery_none);
        int percent = number(m, "battery"), minutes = number(m, "battery_minutes"), mv = number(m, "battery_mv");
        StringBuilder s = new StringBuilder(percent < 0 ? host.getString(R.string.unknown) : percent + "%");
        if (number(m, "charging") == 1) s.append(", ").append(host.getString(R.string.charging));
        else if (number(m, "ac") == 1) s.append(", ").append(host.getString(R.string.on_ac));
        else if (minutes > 0) s.append(", ").append(host.getString(R.string.time_left, minutes / 60, minutes % 60));
        if (mv > 0) s.append(", ").append(host.getString(R.string.volts, mv / 1000f));
        return s.toString();
    }

    private String space(Map<String, String> m) {
        long free = number(m, "ms_free_mb"), total = number(m, "ms_total_mb");
        if (total <= 0) return host.getString(R.string.no_card);
        return host.getString(R.string.free_of, Ui.size(host, free * 1048576), Ui.size(host, total * 1048576));
    }

    private String mode(Map<String, String> m) {
        String mode = m.getOrDefault("mode", "?"), game = m.getOrDefault("game", "");
        int name = mode.equals("xmb") ? R.string.mode_xmb : mode.equals("game") ? R.string.mode_game : mode.equals("homebrew") ? R.string.mode_homebrew : 0;
        String s = name == 0 ? mode : host.getString(name);
        return name == R.string.mode_xmb || game.length() < 2 ? s : s + " " + game;
    }

    /** "6060110" (hex 0x06060110) is 6.61. */
    static String firmware(String hex) {
        try {
            int v = Integer.parseInt(hex, 16);
            return (v >> 24) + "." + (v >> 16 & 0xFF) + (v >> 8 & 0xFF);
        } catch (NumberFormatException | NullPointerException e) {
            return "?";
        }
    }
}
