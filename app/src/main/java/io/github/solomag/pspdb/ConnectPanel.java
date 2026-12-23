package io.github.solomag.pspdb;

import android.content.SharedPreferences;
import android.text.InputType;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import io.github.solomag.pspdb.proto.Address;
import io.github.solomag.pspdb.proto.Discovery;
import io.github.solomag.pspdb.proto.PspException;
import java.io.IOException;
import java.util.List;

/** The first screen: an address, a search, USB. */
final class ConnectPanel {
    private static final String KEY = "address";

    private final MainActivity host;
    private final ScrollView root;
    private final EditText address;
    private final TextView connect, search, usb, status;
    private final LinearLayout results;
    private final SharedPreferences saved;
    private volatile int searchTurn;
    private boolean searching;

    ConnectPanel(MainActivity host) {
        this.host = host;
        saved = host.getPreferences(MainActivity.MODE_PRIVATE);
        root = new ScrollView(host);
        root.setFillViewport(true);
        LinearLayout col = Ui.column(host);
        int pad = Ui.dp(host, 20);
        col.setPadding(pad, Ui.dp(host, 36), pad, pad);
        root.addView(col);

        TextView title = Ui.text(host, host.getString(R.string.connect_title), 26, R.color.text);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        col.addView(title);
        col.addView(Ui.text(host, host.getString(R.string.connect_about), 15, R.color.muted), Ui.wide(host, 8));

        TextView label = Ui.text(host, host.getString(R.string.address), 13, R.color.muted);
        col.addView(label, Ui.wide(host, 28));
        address = new EditText(host);
        address.setId(View.generateViewId());
        label.setLabelFor(address.getId());
        address.setHint("192.168.0.156");
        address.setHintTextColor(host.getColor(R.color.line));
        address.setSingleLine();
        address.setTextSize(20);
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        address.setImeOptions(EditorInfo.IME_ACTION_GO);
        address.setText(saved.getString(KEY, ""));
        address.setOnEditorActionListener((v, a, e) -> {
            if (a != EditorInfo.IME_ACTION_GO) return false;
            connectTyped();
            return true;
        });
        col.addView(address, Ui.wide(host, 0));

        connect = Ui.button(host, R.string.connect, true, this::connectTyped);
        col.addView(connect, Ui.wide(host, 12));
        search = Ui.button(host, R.string.search, this::toggleSearch);
        col.addView(search, Ui.wide(host, 10));
        usb = Ui.button(host, R.string.connect_usb, host::connectUsb);
        if (host.hasUsb()) col.addView(usb, Ui.wide(host, 10));

        status = Ui.text(host, "", 15, R.color.text);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        col.addView(status, Ui.wide(host, 20));
        results = Ui.column(host);
        col.addView(results, Ui.wide(host, 0));
    }

    View view() {
        return root;
    }

    void say(CharSequence text, boolean error) {
        status.setText(text);
        status.setTextColor(host.getColor(error ? R.color.danger : R.color.muted));
    }

    void busy(boolean now) {
        for (TextView b : new TextView[]{connect, usb, search}) {
            b.setEnabled(!now);
            b.setAlpha(now ? 0.5f : 1);
        }
    }

    void remember(String text) {
        address.setText(text);
        saved.edit().putString(KEY, text).apply();
    }

    private void connectTyped() {
        try {
            go(Address.parse(address.getText().toString()));
        } catch (PspException e) {
            say(Ui.explain(host, e, false), true);
        }
    }

    private void go(Address a) {
        stopSearch();
        results.removeAllViews();
        host.connectWifi(a);
    }

    // ---------------------------------------------------------------- search

    private void toggleSearch() {
        if (searching) {
            stopSearch();
            say("", false);
            return;
        }
        int turn = ++searchTurn;
        searching = true;
        search.setText(R.string.search_stop);
        results.removeAllViews();
        say(host.getString(R.string.searching), false);
        PhoneNet net = new PhoneNet(host.getApplicationContext());
        new Thread(() -> {
            List<Discovery.Found> found = null;
            IOException error = null;
            try {
                found = Discovery.find(net, () -> searchTurn != turn);
            } catch (IOException e) {
                error = e;
            }
            List<Discovery.Found> f = found;
            IOException e = error;
            root.post(() -> {
                if (searchTurn != turn) return;
                stopSearch();
                if (e != null) say(Ui.explain(host, e, false), true);
                else show(f);
            });
        }, "search").start();
    }

    void stopSearch() {
        searchTurn++;
        searching = false;
        search.setText(R.string.search);
    }

    private void show(List<Discovery.Found> found) {
        if (found.isEmpty()) {
            say(host.getString(R.string.search_none), true);
            return;
        }
        say(host.getString(R.string.search_found), false);
        for (Discovery.Found f : found) {
            TextView b = Ui.button(host, R.string.connect, () -> go(new Address(f.ip, Address.TCP_PORT)));
            b.setText(f.greeting == null ? host.getString(R.string.found_silent, f.ip) : f.ip);
            results.addView(b, Ui.wide(host, 10));
        }
    }
}
