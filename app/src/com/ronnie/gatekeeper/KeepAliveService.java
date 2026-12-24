package com.ronnie.gatekeeper;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/**
 * Minimal keep-alive foreground service (v1.9). Some phones
 * (notably Xiaomi/HyperOS) silently kill the accessibility
 * service when the screen locks, leaving the toggle ON but
 * nothing running. A visible foreground service makes the
 * process much harder to kill. It does no work itself: the
 * gate logic stays in GateService. No internet, no data.
 */
public class KeepAliveService extends Service {

    private static final String CHANNEL_ID = "gatekeeper_running";
    private static final int NOTIFICATION_ID = 1001;

    private static volatile boolean running;

    static boolean isRunning() { return running; }

    /** Start only if not already foreground (cheap retry points). */
    static void startIfNeeded(Context context) {
        if (!running) start(context);
    }

    static void start(Context context) {
        try {
            Intent intent = new Intent(context, KeepAliveService.class);
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(intent);
            } else {
                context.startService(intent);
            }
        } catch (Exception ignored) {
            // Background-start restrictions may refuse; the next
            // app open / service connect retries. Never crash.
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        running = true;
    }

    @Override
    public void onDestroy() {
        running = false;
        super.onDestroy();
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // Swiped from Recents (Xiaomi especially): try to come
        // straight back. START_STICKY is the other half.
        running = false;
        start(this);
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        running = true;
        NotificationManager nm = (NotificationManager)
                getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && nm != null) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID, "Gatekeeper running",
                    NotificationManager.IMPORTANCE_LOW);
            channel.setDescription(
                    "Keeps Gatekeeper running so the gate appears.");
            channel.setShowBadge(false);
            nm.createNotificationChannel(channel);
        }
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT
                | (Build.VERSION.SDK_INT >= 23
                        ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent tap = PendingIntent.getActivity(
                this, 0, open, piFlags);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        Notification notification = builder
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("Gatekeeper is running")
                .setContentText("What are you here for?")
                .setContentIntent(tap)
                .setOngoing(true)
                .setShowWhen(false)
                .build();
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION_ID, notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID, notification, 0);
            } else {
                startForeground(NOTIFICATION_ID, notification);
            }
        } catch (Exception ignored) {
            // If the system refuses foreground state, stop rather
            // than linger as a background service.
            running = false;
            stopSelf();
        }
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
