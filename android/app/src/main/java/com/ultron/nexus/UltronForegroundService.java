package com.ultron.nexus;

import android.app.ActivityManager;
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

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Crash-proof Foreground Service keeping Ultron AI's live voice or wake-word
 * session alive in the background without triggering ForegroundServiceDidNotStartInTimeException.
 */
public final class UltronForegroundService extends Service {
    public static final String CHANNEL_ID = "ultron_live_service";
    public static final String ACTION_START = "com.ultron.nexus.ACTION_START_SERVICE";
    public static final String ACTION_STOP = "com.ultron.nexus.ACTION_STOP_SERVICE";
    public static final String EXTRA_STATUS = "status_text";
    private static final int NOTIF_ID = 7701;

    private static final AtomicBoolean isStarted = new AtomicBoolean(false);
    private boolean foregroundCalled = false;

    private static boolean isAppInForeground() {
        try {
            ActivityManager.RunningAppProcessInfo info = new ActivityManager.RunningAppProcessInfo();
            ActivityManager.getMyMemoryState(info);
            return info.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void start(Context ctx, String statusText) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
                    ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                            != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                return; // Android 14+ forbids microphone FGS without RECORD_AUDIO
            }
            if (Build.VERSION.SDK_INT >= 31 && !isAppInForeground()) {
                // Android 12–16 forbid starting microphone FGS from background state.
                return;
            }
            Intent i = new Intent(ctx, UltronForegroundService.class);
            i.setAction(ACTION_START);
            i.putExtra(EXTRA_STATUS, statusText == null ? "Listening..." : statusText);
            isStarted.set(true);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ctx.startForegroundService(i);
            } else {
                ctx.startService(i);
            }
        } catch (Throwable ignored) {
            isStarted.set(false);
        }
    }

    public static void stop(Context ctx) {
        if (!isStarted.getAndSet(false)) {
            return; // Never send stop to a service that wasn't started
        }
        try {
            // Deliver ACTION_STOP instead of bare stopService so onCreate/onStartCommand
            // always satisfies startForeground() first on Android 12–16.
            Intent i = new Intent(ctx, UltronForegroundService.class);
            i.setAction(ACTION_STOP);
            ctx.startService(i);
        } catch (Throwable ignored) {
            try { ctx.stopService(new Intent(ctx, UltronForegroundService.class)); }
            catch (Throwable ignored2) {}
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        ensureChannel();
        // Satisfy Android's startForegroundService() contract immediately on creation.
        enterForegroundSafe("Ultron AI active");
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        ensureChannel();
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            if (!foregroundCalled) {
                enterForegroundSafe("Stopping...");
            }
            isStarted.set(false);
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    stopForeground(STOP_FOREGROUND_REMOVE);
                } else {
                    stopForeground(true);
                }
            } catch (Throwable ignored) {}
            stopSelf();
            return START_NOT_STICKY;
        }
        String text = (intent != null && intent.getStringExtra(EXTRA_STATUS) != null)
                ? intent.getStringExtra(EXTRA_STATUS)
                : "Ultron AI active";
        enterForegroundSafe(text);
        return START_NOT_STICKY;
    }

    private void enterForegroundSafe(String text) {
        Notification n = buildNotification(text);
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
            } else {
                startForeground(NOTIF_ID, n);
            }
            foregroundCalled = true;
        } catch (Throwable t) {
            try {
                startForeground(NOTIF_ID, n);
                foregroundCalled = true;
            } catch (Throwable ignored) {
                stopSelf();
            }
        }
    }

    private void ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID,
                    "Ultron Live Session", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Shows when Ultron AI live voice is active in the background");
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.createNotificationChannel(ch);
        }
    }

    private Notification buildNotification(String text) {
        Intent open = new Intent(this, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int pf = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) pf |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent openPi = PendingIntent.getActivity(this, 1, open, pf);

        Intent stopI = new Intent(this, UltronForegroundService.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 2, stopI, pf);

        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        b.setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("Ultron AI")
                .setContentText(text)
                .setOngoing(true)
                .setContentIntent(openPi)
                .addAction(new Notification.Action.Builder(null, "Stop", stopPi).build());
        return b.build();
    }

    @Override
    public void onDestroy() {
        isStarted.set(false);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
