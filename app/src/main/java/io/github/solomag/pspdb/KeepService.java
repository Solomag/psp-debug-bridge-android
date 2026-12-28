package io.github.solomag.pspdb;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;

/**
 * Keeps the app alive while a job on the PSP (a transfer, a memory search, a copy of saves) goes on
 * and the user looks at something else: without it Android may freeze or end the app in the middle.
 * It does nothing by itself; it is started when the window leaves the screen with a job running and
 * stops when the job ends or the window is back.
 */
public final class KeepService extends Service {
    private static final String CHANNEL = "work";
    private static final int NOTE = 1;
    private static volatile boolean wanted;
    private static volatile KeepService running;

    /** Call while the window is still on screen: Android refuses it from the background. */
    static void start(Context c) {
        if (wanted) return;
        wanted = true;
        try {
            c.startForegroundService(new Intent(c, KeepService.class));
        } catch (RuntimeException e) {
            wanted = false;     // not allowed now: the job goes on as long as Android lets it
        }
    }

    static void stop() {
        wanted = false;
        KeepService s = running;
        if (s != null) s.stopSelf();        // not started yet: onStartCommand sees `wanted`
    }

    static boolean isWanted() {
        return wanted;
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        running = this;
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, getString(R.string.working_channel), NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_note)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(getString(R.string.working_text))
                .setContentIntent(open)
                .setOngoing(true)
                .build();
        try {
            startForeground(NOTE, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } catch (RuntimeException e) {      // the day's allowance of such work is used up, or the window is gone
            wanted = false;
        }
        if (!wanted) stopSelf();
        return START_NOT_STICKY;
    }

    /** Android's limit for this kind of work (6 hours a day) is reached. */
    @Override public void onTimeout(int startId, int fgsType) {
        wanted = false;
        stopSelf();
    }

    @Override public void onDestroy() {
        running = null;
        wanted = false;
        super.onDestroy();
    }
}
