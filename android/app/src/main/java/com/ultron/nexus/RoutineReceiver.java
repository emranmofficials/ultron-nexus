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

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Calendar;

/**
 * Fires daily recurring Ultron AI routines (morning briefing, night silent mode, custom alerts)
 * and reschedules itself for the next day automatically.
 */
public final class RoutineReceiver extends BroadcastReceiver {
    public static final String CHANNEL_ID = "ultron_routines";
    public static final String EXTRA_ROUTINE_ID = "routine_id";
    public static final String EXTRA_TITLE = "routine_title";
    public static final String EXTRA_TYPE = "routine_type";
    public static final String EXTRA_HOUR = "routine_hour";
    public static final String EXTRA_MIN = "routine_min";

    public static void schedule(Context ctx, long id, String title, String type, int hour, int minute) {
        try {
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            Calendar cal = Calendar.getInstance();
            cal.set(Calendar.HOUR_OF_DAY, Math.max(0, Math.min(23, hour)));
            cal.set(Calendar.MINUTE, Math.max(0, Math.min(59, minute)));
            cal.set(Calendar.SECOND, 0);
            cal.set(Calendar.MILLISECOND, 0);
            if (cal.getTimeInMillis() <= System.currentTimeMillis() + 5000L) {
                cal.add(Calendar.DAY_OF_YEAR, 1);
            }
            PendingIntent pi = buildPi(ctx, id, title, type, hour, minute, PendingIntent.FLAG_UPDATE_CURRENT);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.getTimeInMillis(), pi);
            } else {
                am.set(AlarmManager.RTC_WAKEUP, cal.getTimeInMillis(), pi);
            }
        } catch (Exception ignored) {}
    }

    public static void cancel(Context ctx, long id) {
        try {
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            PendingIntent pi = buildPi(ctx, id, "", "reminder", 8, 0, PendingIntent.FLAG_NO_CREATE);
            if (pi != null) {
                am.cancel(pi);
                pi.cancel();
            }
        } catch (Exception ignored) {}
    }

    public static void rescheduleAll(Context ctx) {
        try {
            UltronDb db = new UltronDb(ctx);
            JSONArray list = db.listRoutines();
            for (int i = 0; i < list.length(); i++) {
                JSONObject r = list.optJSONObject(i);
                if (r == null) continue;
                long id = r.optLong("id");
                if (r.optBoolean("enabled", false)) {
                    schedule(ctx, id, r.optString("title", "Routine"),
                            r.optString("action_type", "briefing"),
                            r.optInt("hour", 8), r.optInt("minute", 0));
                } else {
                    cancel(ctx, id);
                }
            }
            db.close();
        } catch (Exception ignored) {}
    }

    private static PendingIntent buildPi(Context ctx, long id, String title, String type, int hour, int min, int base) {
        int req = 200000 + (int) (Math.abs(id) % 50000);
        Intent i = new Intent(ctx, RoutineReceiver.class)
                .putExtra(EXTRA_ROUTINE_ID, id)
                .putExtra(EXTRA_TITLE, title == null ? "Routine" : title)
                .putExtra(EXTRA_TYPE, type == null ? "briefing" : type)
                .putExtra(EXTRA_HOUR, hour)
                .putExtra(EXTRA_MIN, min);
        int flags = base;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getBroadcast(ctx, req, i, flags);
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        long id = intent.getLongExtra(EXTRA_ROUTINE_ID, 0);
        String title = intent.getStringExtra(EXTRA_TITLE);
        String type = intent.getStringExtra(EXTRA_TYPE);
        int hour = intent.getIntExtra(EXTRA_HOUR, 8);
        int min = intent.getIntExtra(EXTRA_MIN, 0);
        if (title == null || title.trim().isEmpty()) title = "Ultron Routine";

        // Reschedule for tomorrow automatically
        if (id > 0) schedule(context, id, title, type, hour, min);

        String body = "Tap to open Ultron AI";
        try {
            if ("silent".equals(type)) {
                PhoneActions pa = new PhoneActions(context);
                body = pa.setRingerMode("vibrate");
            } else if ("briefing".equals(type)) {
                UltronDb db = new UltronDb(context);
                int pend = db.pendingReminderCount();
                db.close();
                body = pend > 0 ? ("আপনার " + pend + "টি রিমাইন্ডার বাকি আছে। ব্রিফিং শুনতে ট্যাপ করুন।")
                        : "শুভ দিন! আজকের সব কাজ গুছানো আছে।";
            }
        } catch (Exception ignored) {}

        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID,
                    "Ultron Routines", NotificationManager.IMPORTANCE_DEFAULT);
            ch.setDescription("Daily recurring routines from Ultron AI");
            nm.createNotificationChannel(ch);
        }
        Intent open = new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int pf = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) pf |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pi = PendingIntent.getActivity(context, 250000 + (int) (id % 10000), open, pf);

        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(context, CHANNEL_ID)
                : new Notification.Builder(context);
        b.setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle(title)
                .setContentText(body)
                .setContentIntent(pi)
                .setAutoCancel(true);
        nm.notify(250000 + (int) (id % 10000), b.build());
    }
}
