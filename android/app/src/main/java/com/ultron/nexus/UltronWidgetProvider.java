package com.ultron.nexus;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.widget.RemoteViews;

/**
 * Obsidian-themed Home Screen Widget with instant Live Voice & Chat shortcuts.
 */
public final class UltronWidgetProvider extends AppWidgetProvider {
    @Override
    public void onUpdate(Context context, AppWidgetManager mgr, int[] appWidgetIds) {
        int pf = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) pf |= PendingIntent.FLAG_IMMUTABLE;

        for (int appWidgetId : appWidgetIds) {
            RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.ultron_widget);

            Intent liveIntent = new Intent(context, MainActivity.class)
                    .putExtra("launch_live", true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent livePi = PendingIntent.getActivity(context, 9101 + appWidgetId, liveIntent, pf);

            Intent chatIntent = new Intent(context, MainActivity.class)
                    .putExtra("launch_view", "chat")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent chatPi = PendingIntent.getActivity(context, 9201 + appWidgetId, chatIntent, pf);

            views.setOnClickPendingIntent(R.id.widget_root, livePi);
            views.setOnClickPendingIntent(R.id.widget_mic_btn, livePi);
            views.setOnClickPendingIntent(R.id.widget_chat_btn, chatPi);
            mgr.updateAppWidget(appWidgetId, views);
        }
    }
}
