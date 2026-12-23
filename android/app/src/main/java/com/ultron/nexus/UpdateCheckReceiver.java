package com.ultron.nexus;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

import org.json.JSONObject;

/**
 * Battery-friendly background update checker that posts a push notification
 * whenever a newer Ultron AI release is available (checked every 6 hours and
 * once on app start if due, without ever duplicating alerts for the same version).
 */
public final class UpdateCheckReceiver extends BroadcastReceiver {
    public static final String CHANNEL_ID = "ultron_updates";
    public static final String DEFAULT_FEED_URL =
            "https://api.github.com/repos/emranmofficials/ultron-nexus/releases/latest";
    public static final String PREF_AUTO_NOTIFY = "auto_update_notify";
    public static final String PREF_UPDATE_URL = "update_url";
    public static final String PREF_LAST_CHECK = "last_update_check_ms";
    public static final String PREF_LAST_NOTIFIED = "last_notified_version";
    public static final long INTERVAL_MS = 6L * 60L * 60L * 1000L; // 6 hours
    public static final long STARTUP_THROTTLE_MS = 30L * 60L * 1000L; // 30 minutes
    private static final int ALARM_REQ = 7801;
    private static final int NOTIF_ID = 7802;

    public static void scheduleIfEnabled(Context ctx) {
        SharedPreferences prefs = ctx.getSharedPreferences(UltronEngine.PREFS, Context.MODE_PRIVATE);
        if (!prefs.getBoolean(PREF_AUTO_NOTIFY, true)) {
            cancel(ctx);
            return;
        }
        try {
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            PendingIntent pi = buildAlarmPi(ctx, PendingIntent.FLAG_UPDATE_CURRENT);
            long firstAt = System.currentTimeMillis() + 5L * 60L * 1000L;
            am.setInexactRepeating(AlarmManager.RTC_WAKEUP, firstAt, INTERVAL_MS, pi);
        } catch (Exception ignored) {}
    }

    public static void cancel(Context ctx) {
        try {
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            PendingIntent pi = buildAlarmPi(ctx, PendingIntent.FLAG_NO_CREATE);
            if (pi != null) {
                am.cancel(pi);
                pi.cancel();
            }
        } catch (Exception ignored) {}
    }

    public static void checkSoonIfDue(Context ctx) {
        final Context appCtx = ctx.getApplicationContext();
        SharedPreferences prefs = appCtx.getSharedPreferences(UltronEngine.PREFS, Context.MODE_PRIVATE);
        if (!prefs.getBoolean(PREF_AUTO_NOTIFY, true)) return;
        long last = prefs.getLong(PREF_LAST_CHECK, 0L);
        if (System.currentTimeMillis() - last < STARTUP_THROTTLE_MS) return;
        new Thread(() -> checkNow(appCtx, false), "UltronUpdateCheck").start();
    }

    public static JSONObject checkNow(Context ctx, boolean forceNotify) {
        SharedPreferences prefs = ctx.getSharedPreferences(UltronEngine.PREFS, Context.MODE_PRIVATE);
        String feed = prefs.getString(PREF_UPDATE_URL, "").trim();
        if (feed.isEmpty()) feed = DEFAULT_FEED_URL;

        JSONObject res = AppUpdater.checkForUpdate(ctx, feed);
        prefs.edit().putLong(PREF_LAST_CHECK, System.currentTimeMillis()).apply();

        if (res.optBoolean("ok", false) && res.optBoolean("updateAvailable", false)) {
            String remoteVer = res.optString("remoteVersion", "").trim();
            String lastNotified = prefs.getString(PREF_LAST_NOTIFIED, "");
            if (forceNotify || (!remoteVer.isEmpty() && !remoteVer.equals(lastNotified))) {
                String notes = res.optString("notes", "").replaceAll("[#*`]+", "").trim();
                if (notes.length() > 140) notes = notes.substring(0, 140) + "…";
                if (notes.isEmpty()) notes = "নতুন ভার্সন ডাউনলোড ও ইনস্টল করতে ট্যাপ করুন।";
                postUpdateNotification(ctx, remoteVer, notes);
                if (!remoteVer.isEmpty()) {
                    prefs.edit().putString(PREF_LAST_NOTIFIED, remoteVer).apply();
                }
            }
        }
        return res;
    }

    public static void postUpdateNotification(Context ctx, String version, String body) {
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                NotificationChannel ch = new NotificationChannel(CHANNEL_ID,
                        "Ultron App Updates", NotificationManager.IMPORTANCE_HIGH);
                ch.setDescription("Alerts when a new Ultron AI update is available");
                nm.createNotificationChannel(ch);
            }
            int pf = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) pf |= PendingIntent.FLAG_IMMUTABLE;

            Intent open = new Intent(ctx, MainActivity.class)
                    .putExtra("launch_update", true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent pi = PendingIntent.getActivity(ctx, NOTIF_ID, open, pf);

            String title = (version == null || version.isEmpty())
                    ? "Ultron AI আপডেট প্রস্তুত"
                    : "Ultron AI আপডেট প্রস্তুত · v" + version;
            String text = (body == null || body.isEmpty())
                    ? "নতুন ভার্সন ডাউনলোড ও ইনস্টল করতে ট্যাপ করুন।"
                    : body;

            Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(ctx, CHANNEL_ID)
                    : new Notification.Builder(ctx);
            b.setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setStyle(new Notification.BigTextStyle().bigText(text))
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .addAction(new Notification.Action.Builder(null, "আপডেট করুন", pi).build());
            nm.notify(NOTIF_ID, b.build());
        } catch (Exception ignored) {}
    }

    private static PendingIntent buildAlarmPi(Context ctx, int baseFlag) {
        Intent i = new Intent(ctx, UpdateCheckReceiver.class);
        int flags = baseFlag;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getBroadcast(ctx, ALARM_REQ, i, flags);
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        final PendingResult pr = goAsync();
        final Context appCtx = context.getApplicationContext();
        new Thread(() -> {
            try {
                SharedPreferences prefs = appCtx.getSharedPreferences(UltronEngine.PREFS, Context.MODE_PRIVATE);
                if (prefs.getBoolean(PREF_AUTO_NOTIFY, true)) {
                    checkNow(appCtx, false);
                }
            } catch (Exception ignored) {
            } finally {
                try { pr.finish(); } catch (Exception ignored) {}
            }
        }, "UltronUpdateAlarm").start();
    }
}
