package com.ultron.nexus;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * Fires reliable Android notifications for Ultron AI reminders even when the app is closed,
 * with centralized schedule/cancel helpers shared by UltronEngine, MainActivity, and BootReceiver.
 */
public final class ReminderReceiver extends BroadcastReceiver {
    public static final String CHANNEL_ID = "ultron_reminders";
    public static final String ACTION_DONE = "com.ultron.nexus.REMINDER_DONE";
    public static final String ACTION_SNOOZE = "com.ultron.nexus.REMINDER_SNOOZE";
    public static final String EXTRA_ID = "reminder_id";
    public static final String EXTRA_MSG = "reminder_msg";

    public static void schedule(Context ctx, long id, String msg, long triggerAtMs) {
        try {
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            PendingIntent pi = buildPendingIntent(ctx, id, msg, PendingIntent.FLAG_UPDATE_CURRENT);
            long when = Math.max(System.currentTimeMillis() + 5000L, triggerAtMs);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, when, pi);
            } else {
                am.set(AlarmManager.RTC_WAKEUP, when, pi);
            }
        } catch (Exception ignored) {}
    }

    public static void cancel(Context ctx, long id) {
        try {
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            PendingIntent pi = buildPendingIntent(ctx, id, "", PendingIntent.FLAG_NO_CREATE);
            if (pi != null) {
                am.cancel(pi);
                pi.cancel();
            }
        } catch (Exception ignored) {}
    }

    private static PendingIntent buildPendingIntent(Context ctx, long id, String msg, int baseFlag) {
        int reqCode = (int) (Math.abs(id) % 100000);
        Intent intent = new Intent(ctx, ReminderReceiver.class);
        intent.putExtra(EXTRA_ID, id);
        intent.putExtra(EXTRA_MSG, msg == null ? "" : msg);
        int flags = baseFlag;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getBroadcast(ctx, reqCode, intent, flags);
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? "" : intent.getAction();
        long remId = intent.getLongExtra(EXTRA_ID, 0L);
        if (remId == 0L) remId = intent.getIntExtra(EXTRA_ID, 0);
        int notifId = (int) (Math.abs(remId) % 100000);
        String msg = intent.getStringExtra(EXTRA_MSG);
        if (msg == null || msg.trim().isEmpty()) msg = "Reminder";

        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);

        if (ACTION_DONE.equals(action)) {
            if (remId > 0) {
                try {
                    UltronDb db = new UltronDb(context);
                    db.markReminderDone(remId);
                    db.close();
                } catch (Exception ignored) {}
            }
            if (nm != null) nm.cancel(notifId);
            return;
        }

        if (ACTION_SNOOZE.equals(action)) {
            if (nm != null) nm.cancel(notifId);
            long snoozeMs = System.currentTimeMillis() + 10L * 60L * 1000L;
            schedule(context, remId > 0 ? remId : (System.currentTimeMillis() % 100000), msg, snoozeMs);
            return;
        }

        if (nm == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID,
                    "Ultron Reminders", NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("Scheduled reminders from Ultron AI");
            nm.createNotificationChannel(ch);
        }

        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) flags |= PendingIntent.FLAG_IMMUTABLE;

        Intent openIntent = new Intent(context, MainActivity.class);
        openIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(context, notifId, openIntent, flags);

        Intent doneI = new Intent(context, ReminderReceiver.class).setAction(ACTION_DONE)
                .putExtra(EXTRA_ID, remId).putExtra(EXTRA_MSG, msg);
        PendingIntent donePi = PendingIntent.getBroadcast(context, 110000 + notifId, doneI, flags);

        Intent snoozeI = new Intent(context, ReminderReceiver.class).setAction(ACTION_SNOOZE)
                .putExtra(EXTRA_ID, remId).putExtra(EXTRA_MSG, msg);
        PendingIntent snoozePi = PendingIntent.getBroadcast(context, 120000 + notifId, snoozeI, flags);

        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(context, CHANNEL_ID)
                : new Notification.Builder(context);
        b.setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle("Ultron AI")
                .setContentText(msg)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .addAction(new Notification.Action.Builder(null, "Done", donePi).build())
                .addAction(new Notification.Action.Builder(null, "Snooze 10m", snoozePi).build());
        nm.notify(notifId, b.build());
    }
}
