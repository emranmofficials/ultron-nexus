package com.ultron.nexus;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Reschedules all pending Ultron AI reminders automatically after a device reboot
 * or app update.
 */
public final class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? "" : intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            return;
        }
        try {
            UltronDb db = new UltronDb(context);
            JSONArray rems = db.listReminders();
            long nowMs = System.currentTimeMillis();
            for (int i = 0; i < rems.length(); i++) {
                JSONObject r = rems.optJSONObject(i);
                if (r == null || r.optBoolean("done", false)) continue;
                long id = r.optLong("id");
                String msg = r.optString("message", "Reminder");
                long dueMs = (long) (r.optDouble("due_ts", 0) * 1000.0);
                if (dueMs > nowMs) {
                    ReminderReceiver.schedule(context, id, msg, dueMs);
                } else {
                    // Missed during reboot — surface gently shortly after boot
                    ReminderReceiver.schedule(context, id, msg, nowMs + 15000L + (i * 2000L));
                }
            }
            db.close();
            RoutineReceiver.rescheduleAll(context);
            UpdateCheckReceiver.scheduleIfEnabled(context);
        } catch (Exception ignored) {}
    }
}
