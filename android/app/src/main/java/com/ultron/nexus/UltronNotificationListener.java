package com.ultron.nexus;

import android.app.Notification;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Optional Notification Reader keeping only the latest 25 non-ongoing notifications
 * strictly in volatile memory (never persisted or uploaded without explicit ask),
 * with automatic secret/OTP redaction via SecurityShield.
 */
public final class UltronNotificationListener extends NotificationListenerService {
    private static final int MAX_ITEMS = 25;
    private static final Deque<JSONObject> recent = new ArrayDeque<>();
    private static volatile boolean connected = false;

    public static boolean isConnected() { return connected; }

    public static boolean isEnabled(Context ctx) {
        try {
            String flat = Settings.Secure.getString(ctx.getContentResolver(), "enabled_notification_listeners");
            if (flat == null || flat.isEmpty()) return false;
            ComponentName cn = new ComponentName(ctx, UltronNotificationListener.class);
            return flat.contains(cn.flattenToString()) || flat.contains(cn.flattenToShortString());
        } catch (Exception e) {
            return false;
        }
    }

    public static JSONArray getRecent(int limit) {
        JSONArray out = new JSONArray();
        int n = Math.max(1, Math.min(MAX_ITEMS, limit));
        synchronized (recent) {
            int count = 0;
            for (JSONObject o : recent) {
                if (count++ >= n) break;
                out.put(o);
            }
        }
        return out;
    }

    public static void clear() {
        synchronized (recent) { recent.clear(); }
    }

    @Override
    public void onListenerConnected() {
        connected = true;
    }

    @Override
    public void onListenerDisconnected() {
        connected = false;
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn == null || sbn.isOngoing()) return;
        String pkg = sbn.getPackageName();
        if (pkg == null || pkg.equals(getPackageName())) return;
        try {
            Notification n = sbn.getNotification();
            if (n == null || n.extras == null) return;
            Bundle ex = n.extras;
            CharSequence titleCs = ex.getCharSequence(Notification.EXTRA_TITLE);
            CharSequence textCs = ex.getCharSequence(Notification.EXTRA_TEXT);
            String title = titleCs == null ? "" : titleCs.toString().trim();
            String text = textCs == null ? "" : textCs.toString().trim();
            if (title.isEmpty() && text.isEmpty()) return;

            String appLabel = pkg;
            try {
                PackageManager pm = getPackageManager();
                appLabel = String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)));
            } catch (Exception ignored) {}

            JSONObject obj = new JSONObject()
                    .put("app", appLabel)
                    .put("package", pkg)
                    .put("title", SecurityShield.redact(title).text)
                    .put("text", SecurityShield.redact(text.length() > 240 ? text.substring(0, 240) : text).text)
                    .put("ts", sbn.getPostTime());
            synchronized (recent) {
                recent.addFirst(obj);
                while (recent.size() > MAX_ITEMS) recent.removeLast();
            }
        } catch (Exception ignored) {}
    }
}
