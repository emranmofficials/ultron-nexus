package com.ultron.nexus;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.util.Base64;
import android.util.DisplayMetrics;
import android.view.WindowManager;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

/**
 * Optional MediaProjection Foreground Service for live screen sharing with Gemini 4 Live.
 * Streams ~1 JPEG frame every 2 seconds (max 768px wide) only while active, and stops
 * immediately when the user taps Stop or closes the session.
 */
public final class ScreenShareService extends Service {
    public static final String CHANNEL_ID = "ultron_screen_share";
    public static final String ACTION_START = "com.ultron.nexus.SCREEN_START";
    public static final String ACTION_STOP = "com.ultron.nexus.SCREEN_STOP";
    public static final String EXTRA_RESULT_CODE = "result_code";
    public static final String EXTRA_DATA = "result_data";
    private static final int NOTIF_ID = 7702;

    public interface FrameListener {
        void onFrame(String base64Jpeg);
        void onStopped();
    }

    private static volatile FrameListener frameListener;
    private static volatile boolean running = false;

    public static void setFrameListener(FrameListener listener) {
        frameListener = listener;
    }

    public static boolean isRunning() {
        return running;
    }

    public static void stop(Context ctx) {
        running = false;
        try { ctx.stopService(new Intent(ctx, ScreenShareService.class)); }
        catch (Exception ignored) {}
    }

    private MediaProjection projection;
    private VirtualDisplay virtualDisplay;
    private ImageReader imageReader;
    private HandlerThread workerThread;
    private Handler workerHandler;
    private long lastFrameMs = 0;

    private boolean foregroundCalled = false;

    @Override
    public void onCreate() {
        super.onCreate();
        ensureChannel();
        enterForegroundSafe();
    }

    private void enterForegroundSafe() {
        Notification n = buildNotification();
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            } else {
                startForeground(NOTIF_ID, n);
            }
            foregroundCalled = true;
        } catch (Throwable t) {
            try {
                startForeground(NOTIF_ID, n);
                foregroundCalled = true;
            } catch (Throwable ignored) {}
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!foregroundCalled) {
            ensureChannel();
            enterForegroundSafe();
        }
        if (intent == null || ACTION_STOP.equals(intent.getAction())) {
            cleanup();
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) stopForeground(STOP_FOREGROUND_REMOVE);
                else stopForeground(true);
            } catch (Throwable ignored) {}
            stopSelf();
            return START_NOT_STICKY;
        }

        int code = intent.getIntExtra(EXTRA_RESULT_CODE, 0);
        Intent data = Build.VERSION.SDK_INT >= 33
                ? intent.getParcelableExtra(EXTRA_DATA, Intent.class)
                : intent.getParcelableExtra(EXTRA_DATA);
        if (data == null) {
            cleanup();
            stopSelf();
            return START_NOT_STICKY;
        }

        try {
            MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
            if (mpm == null) { stopSelf(); return START_NOT_STICKY; }
            projection = mpm.getMediaProjection(code, data);
            if (projection == null) { stopSelf(); return START_NOT_STICKY; }

            workerThread = new HandlerThread("UltronScreenShare");
            workerThread.start();
            workerHandler = new Handler(workerThread.getLooper());

            DisplayMetrics dm = new DisplayMetrics();
            WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
            if (wm != null) wm.getDefaultDisplay().getRealMetrics(dm);
            int srcW = Math.max(360, dm.widthPixels);
            int srcH = Math.max(640, dm.heightPixels);
            float scale = Math.min(1f, 720f / Math.max(srcW, srcH));
            final int w = Math.max(240, Math.round(srcW * scale));
            final int h = Math.max(240, Math.round(srcH * scale));
            final int density = dm.densityDpi > 0 ? dm.densityDpi : 320;

            projection.registerCallback(new MediaProjection.Callback() {
                @Override
                public void onStop() {
                    cleanup();
                    stopSelf();
                }
            }, workerHandler);

            imageReader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2);
            imageReader.setOnImageAvailableListener(this::onImage, workerHandler);

            virtualDisplay = projection.createVirtualDisplay(
                    "UltronScreen", w, h, density,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    imageReader.getSurface(), null, workerHandler);
            running = true;
        } catch (Exception e) {
            cleanup();
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    private void onImage(ImageReader reader) {
        Image img = null;
        try {
            img = reader.acquireLatestImage();
            if (img == null || !running) return;
            long now = System.currentTimeMillis();
            if (now - lastFrameMs < 2200) return; // ~1 frame every 2.2s to save bandwidth/battery
            lastFrameMs = now;

            Image.Plane[] planes = img.getPlanes();
            if (planes == null || planes.length == 0) return;
            ByteBuffer buf = planes[0].getBuffer();
            int pixelStride = planes[0].getPixelStride();
            int rowStride = planes[0].getRowStride();
            int rowPadding = rowStride - pixelStride * img.getWidth();

            Bitmap bmp = Bitmap.createBitmap(
                    img.getWidth() + rowPadding / Math.max(1, pixelStride),
                    img.getHeight(), Bitmap.Config.ARGB_8888);
            bmp.copyPixelsFromBuffer(buf);
            Bitmap cropped = Bitmap.createBitmap(bmp, 0, 0, img.getWidth(), img.getHeight());
            bmp.recycle();

            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            cropped.compress(Bitmap.CompressFormat.JPEG, 65, bos);
            cropped.recycle();

            String b64 = Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP);
            FrameListener fl = frameListener;
            if (fl != null) fl.onFrame(b64);
        } catch (Exception ignored) {
        } finally {
            if (img != null) {
                try { img.close(); } catch (Exception ignored) {}
            }
        }
    }

    private void cleanup() {
        boolean wasRunning = running;
        running = false;
        if (virtualDisplay != null) {
            try { virtualDisplay.release(); } catch (Exception ignored) {}
            virtualDisplay = null;
        }
        if (imageReader != null) {
            try { imageReader.close(); } catch (Exception ignored) {}
            imageReader = null;
        }
        if (projection != null) {
            try { projection.stop(); } catch (Exception ignored) {}
            projection = null;
        }
        if (workerThread != null) {
            try { workerThread.quitSafely(); } catch (Exception ignored) {}
            workerThread = null;
        }
        if (wasRunning && frameListener != null) {
            frameListener.onStopped();
        }
    }

    private void ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID,
                    "Ultron Screen Share", NotificationManager.IMPORTANCE_LOW);
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.createNotificationChannel(ch);
        }
    }

    private Notification buildNotification() {
        int pf = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) pf |= PendingIntent.FLAG_IMMUTABLE;
        Intent stopI = new Intent(this, ScreenShareService.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 3, stopI, pf);

        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        b.setSmallIcon(android.R.drawable.ic_menu_view)
                .setContentTitle("Ultron AI — Screen Share")
                .setContentText("Sharing screen frames with Gemini 4 Live")
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "Stop", stopPi).build());
        return b.build();
    }

    @Override
    public void onDestroy() {
        cleanup();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
