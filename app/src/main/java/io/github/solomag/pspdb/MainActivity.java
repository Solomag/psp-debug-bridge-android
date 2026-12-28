package io.github.solomag.pspdb;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.IOException;
import io.github.solomag.pspdb.proto.Address;
import io.github.solomag.pspdb.proto.PspClient;
import io.github.solomag.pspdb.proto.PspException;
import io.github.solomag.pspdb.proto.TcpLink;
import io.github.solomag.pspdb.proto.UsbStream;

/** The only window: the connect screen, or the tabs of a connected PSP. */
public final class MainActivity extends Activity {
    private static final String PERMISSION = "io.github.solomag.pspdb.USB_PERMISSION";
    /** Preference key, followed by the address: the word for that PSP. */
    private static final String PASSWORD = "password ";
    private AlertDialog passwordDialog;
    private static final int[] TABS = {R.string.tab_screen, R.string.tab_files, R.string.tab_status, R.string.tab_tools};

    private FrameLayout content;
    private LinearLayout tabs, waiting;
    private TextView waitingText;
    private ConnectPanel connect;
    private UsbManager usb;

    private Session session;            // connected, or being connected
    android.app.AlertDialog searching;  // the search for games, while it runs
    private boolean connected, leaving, started;
    private Panel[] panels;
    private int tab;
    private int usbSession = (int) (System.nanoTime() & 0x7FFF);

    private final BroadcastReceiver usbEvents = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (PERMISSION.equals(i.getAction())) {
                if (session != null) return;
                UsbDevice d = UsbPipe.find(usb);
                if (d != null && usb.hasPermission(d)) connectUsb();
                else connect.say(Ui.explain(MainActivity.this, new PspException(PspException.Kind.USB_PERMISSION, ""), true), true);
            } else if (session != null && session.usb && UsbPipe.find(usb) == null) {
                disconnect(getString(R.string.usb_gone));
            }
        }
    };

    @SuppressLint("UnspecifiedRegisterReceiverFlag")        // the flag exists from 33 on
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        usb = getSystemService(UsbManager.class);
        LinearLayout root = Ui.column(this);
        content = new FrameLayout(this);
        root.addView(content, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        tabs = Ui.row(this);
        tabs.setBackgroundColor(getColor(R.color.surface));
        for (int i = 0; i < TABS.length; i++) {
            int which = i;
            TextView t = Ui.text(this, getString(TABS[i]), 14, R.color.muted);
            t.setGravity(Gravity.CENTER);
            t.setMinHeight(Ui.dp(this, 56));
            t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            t.setBackground(Ui.tappable(this, R.color.surface, 0));
            t.setOnClickListener(v -> select(which));
            tabs.addView(t, Ui.share(this, 0));
        }
        root.addView(tabs);

        waiting = Ui.column(this);
        waiting.setGravity(Gravity.CENTER);
        waiting.setPadding(Ui.dp(this, 32), 0, Ui.dp(this, 32), 0);
        waiting.addView(new android.widget.ProgressBar(this));
        waitingText = Ui.text(this, "", 17, R.color.text);
        waitingText.setGravity(Gravity.CENTER);
        waiting.addView(waitingText, Ui.wide(this, 20));
        waiting.addView(Ui.button(this, R.string.disconnect, () -> disconnect(null)), Ui.wide(this, 28));

        connect = new ConnectPanel(this);
        setContentView(root);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((v, in) -> {
                Insets i = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                v.setPadding(i.left, i.top, i.right, i.bottom);
                return WindowInsets.CONSUMED;
            });
        }
        render();

        IntentFilter f = new IntentFilter(PERMISSION);
        f.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(usbEvents, f, RECEIVER_NOT_EXPORTED);
        else registerReceiver(usbEvents, f);
        if (state == null) attached(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        attached(intent);
    }

    /** The PSP was plugged in and the system started this app for it. */
    private void attached(Intent i) {
        if (i != null && UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(i.getAction()) && session == null) connectUsb();
    }

    @Override protected void onStart() {
        super.onStart();
        started = true;
        if (session != null) session.setVisible(true);
        if (connected && !leaving) panels[tab].open();
    }

    /** The window is about to leave the screen: a job that runs is kept alive, see KeepService. */
    @Override protected void onPause() {
        super.onPause();
        if (session != null && session.busy()) KeepService.start(getApplicationContext());
    }

    @Override protected void onResume() {
        super.onResume();
        KeepService.stop();
    }

    @Override protected void onStop() {
        super.onStop();
        started = false;
        connect.stopSearch();
        if (connected && !leaving) panels[tab].shut();
        stopSearch();
        if (session != null) session.setVisible(false);
    }

    @Override protected void onDestroy() {
        unregisterReceiver(usbEvents);
        if (passwordDialog != null) passwordDialog.dismiss();
        stopSearch();
        if (panels != null) {           // their progress dialogs must not outlive the window
            ((FilesPanel) panels[1]).ended();
            ((ToolsPanel) panels[3]).ended();
        }
        if (session != null) session.end();
        session = null;
        super.onDestroy();
    }

    // ---------------------------------------------------------------- connection

    void connectWifi(Address a) {
        PhoneNet net = new PhoneNet(getApplicationContext());
        String word = getPreferences(MODE_PRIVATE).getString(PASSWORD + a, "");
        start(new Session(a.toString(), false, () -> TcpLink.connect(net, a, 5000), word), () -> connect.remember(a.toString()), a);
    }

    /** The PSP has password= in its pspdb.ini: ask for the word, keep it for this address, connect again. */
    private void askPassword(Address a, boolean wrong) {
        if (passwordDialog != null) passwordDialog.dismiss();
        EditText word = new EditText(this);
        word.setSingleLine();
        word.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        word.setHint(R.string.password_hint);
        FrameLayout box = new FrameLayout(this);
        int pad = Ui.dp(this, 20);
        box.setPadding(pad, Ui.dp(this, 8), pad, 0);
        box.addView(word);
        passwordDialog = new AlertDialog.Builder(this).setTitle(R.string.password_title)
                .setMessage(wrong ? R.string.e_password_wrong : R.string.password_about).setView(box)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.connect, (d, w) -> {
                    getPreferences(MODE_PRIVATE).edit().putString(PASSWORD + a, word.getText().toString()).apply();
                    if (session == null) connectWifi(a);
                }).show();
    }

    void connectUsb() {
        if (session != null) return;
        connect.stopSearch();
        UsbDevice d = UsbPipe.find(usb);
        if (d == null) {
            connect.say(Ui.explain(this, new PspException(PspException.Kind.USB_NOT_FOUND, ""), true), true);
            return;
        }
        if (!usb.hasPermission(d)) {
            // the system fills the answer in, so the intent has to be mutable; it names this app only
            Intent i = new Intent(PERMISSION).setPackage(getPackageName());
            usb.requestPermission(d, PendingIntent.getBroadcast(this, 0, i, Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0));
            connect.say(getString(R.string.usb_allow), false);
            return;
        }
        UsbManager m = usb;
        start(new Session("USB", true, () -> new UsbStream(UsbPipe.open(m), usbSession = usbSession + 1 & 0x7FFF)), () -> { }, null);
    }

    boolean isCurrent(Session s) {
        return s == session;
    }

    boolean hasUsb() {
        return getPackageManager().hasSystemFeature(PackageManager.FEATURE_USB_HOST);
    }

    /**
     * Android 13+: without this the work that goes on in the background shows no notification (it goes
     * on all the same). Asked once, at the first connection.
     */
    private void askNotifications() {
        if (android.os.Build.VERSION.SDK_INT < 33) return;
        String p = "android.permission.POST_NOTIFICATIONS";
        android.content.SharedPreferences prefs = getSharedPreferences("app", 0);
        if (checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED || prefs.getBoolean("asked-notifications", false)) return;
        prefs.edit().putBoolean("asked-notifications", true).apply();
        requestPermissions(new String[]{p}, 77);
    }

    private void start(Session s, Runnable ok, Address wifi) {
        if (session != null) return;
        session = s;
        askNotifications();
        s.setVisible(started);
        connect.busy(true);
        connect.say(getString(R.string.connecting, s.title), false);
        android.view.inputmethod.InputMethodManager ime = getSystemService(android.view.inputmethod.InputMethodManager.class);
        ime.hideSoftInputFromWindow(content.getWindowToken(), 0);
        s.run(c -> {
            c.connect();
            return null;
        }, r -> {
            ok.run();
            connect.busy(false);
            connect.say("", false);
            connected = true;
            panels = new Panel[]{new ScreenPanel(this, s), new FilesPanel(this, s), new StatusPanel(this, s), new ToolsPanel(this, s)};
            tab = 0;
            render();
            if (started) panels[tab].open();
        }, e -> failed(s, e, wifi));
        s.onLocked = e -> failed(s, e, wifi);
    }

    /** The connection could not be made, or the PSP's password changed under it. */
    private void failed(Session s, IOException e, Address wifi) {
        if (s != session) return;
        PspException.Kind k = e instanceof PspException ? ((PspException) e).kind : null;
        boolean word = wifi != null && (k == PspException.Kind.PASSWORD_NEEDED || k == PspException.Kind.PASSWORD_WRONG);
        disconnect(Ui.explain(this, e, s.usb));
        if (word && !isFinishing() && !isDestroyed()) askPassword(wifi, k == PspException.Kind.PASSWORD_WRONG);
    }

    private void stopSearch() {
        if (searching != null) searching.dismiss();
        searching = null;
    }

    /** Back to the connect screen; the text says why when the user did not ask for it. */
    void disconnect(CharSequence why) {
        if (session == null) return;
        stopSearch();
        if (connected && !leaving) panels[tab].shut();
        String cut = connected ? ((FilesPanel) panels[1]).ended() : null;
        if (cut != null) why = why == null ? cut : why + "\n\n" + cut;
        cut = connected ? ((ToolsPanel) panels[3]).ended() : null;
        if (cut != null) why = why == null ? cut : why + "\n\n" + cut;
        session.end();
        session = null;
        connected = leaving = false;
        panels = null;
        setWide(false);
        keepScreenOn(false);
        connect.busy(false);
        connect.say(why == null ? "" : why, why != null);
        render();
    }

    /** A command that makes the PSP go away and come back: a restart, a game. */
    void leave(Session.Work<Void> work, int message) {
        if (!connected || leaving) return;
        Session s = session;
        panels[tab].shut();
        setWide(false);
        leaving = true;
        waitingText.setText(message);
        render();
        boolean[] gone = {false};
        s.leave(work, () -> {
            gone[0] = true;
            // the PSP's USB is off after a restart until the user turns the plugin's mode on again
            if (s.usb) disconnect(getString(R.string.usb_after_restart));
        }, this::returned, e -> {
            if (gone[0]) {
                disconnect(getString(R.string.not_back));
                return;
            }
            returned();
            Ui.error(this, e, s.usb);
        });
    }

    private void returned() {
        leaving = false;
        render();
        if (started) panels[tab].open();
    }

    void turnOff(Session.Work<Void> work) {
        if (!connected || leaving) return;
        Session s = session;
        s.run(work, r -> disconnect(getString(R.string.turned_off)), e -> Ui.error(this, e, s.usb));
    }

    // ---------------------------------------------------------------- window

    private void select(int which) {
        if (!connected || leaving || which == tab) return;
        panels[tab].shut();
        tab = which;
        render();
        panels[tab].open();
    }

    private void render() {
        View show = !connected ? connect.view() : leaving ? waiting : panels[tab].view();
        if (content.getChildAt(0) != show) {
            content.removeAllViews();
            content.addView(show);
        }
        tabs.setVisibility(connected && !leaving && !wide ? View.VISIBLE : View.GONE);
        for (int i = 0; i < tabs.getChildCount(); i++) {
            TextView t = (TextView) tabs.getChildAt(i);
            t.setSelected(i == tab);
            t.setTextColor(getColor(i == tab ? R.color.accent : R.color.muted));
        }
    }

    private boolean wide;
    private long backAt = -3000;

    /** The PSP's picture over the whole screen, sideways. */
    @SuppressWarnings("deprecation")    // the way to hide the bars before 30
    void setWide(boolean now) {
        if (wide == now) return;
        wide = now;
        setRequestedOrientation(now ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE : ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT);
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                if (now) c.hide(WindowInsets.Type.systemBars());
                else c.show(WindowInsets.Type.systemBars());
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(!now ? 0 : View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        }
        if (panels != null) ((ScreenPanel) panels[0]).wide(now);
        render();
    }

    void keepScreenOn(boolean on) {
        if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    @SuppressWarnings("deprecation")
    @SuppressLint("GestureBackNavigation")
    @Override public void onBackPressed() {
        if (connected && !leaving && panels[tab].back()) return;
        if (session == null) {
            super.onBackPressed();
            return;
        }
        long now = android.os.SystemClock.uptimeMillis();
        if (connected && now - backAt > 3000) {     // one stray swipe must not end a game
            backAt = now;
            Ui.toast(this, getString(R.string.back_again));
            return;
        }
        disconnect(null);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (panels != null && request >= ToolsPanel.EXPORT) ((ToolsPanel) panels[3]).picked(request, result == RESULT_OK ? data : null);
        else if (panels != null) ((FilesPanel) panels[1]).picked(request, result == RESULT_OK ? data : null);
        else if (result == RESULT_OK && data != null) FilesPanel.orphan(this, request, data);
    }
}
