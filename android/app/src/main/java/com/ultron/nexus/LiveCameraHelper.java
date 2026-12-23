package com.ultron.nexus;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageFormat;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Base64;
import android.view.Surface;
import android.view.TextureView;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * Pure-SDK Camera2 live preview & JPEG frame streamer for Gemini 4 Live Vision.
 * Streams ~1 JPEG frame every 2.2s (max 720px) while the overlay is visible.
 */
public final class LiveCameraHelper {
    public interface FrameCallback {
        void onFrame(String base64Jpeg);
        void onError(String message);
    }

    private final Context ctx;
    private final FrameCallback cb;
    private CameraDevice camera;
    private CameraCaptureSession session;
    private ImageReader reader;
    private HandlerThread bgThread;
    private Handler bgHandler;
    private long lastFrameMs = 0;
    private volatile boolean active = false;

    public LiveCameraHelper(Context ctx, FrameCallback cb) {
        this.ctx = ctx.getApplicationContext();
        this.cb = cb;
    }

    public boolean isActive() { return active; }

    @SuppressLint("MissingPermission")
    public void start(TextureView previewView) {
        stop();
        if (previewView == null) return;
        active = true;
        bgThread = new HandlerThread("UltronLiveCam");
        bgThread.start();
        bgHandler = new Handler(bgThread.getLooper());

        try {
            CameraManager cm = (CameraManager) ctx.getSystemService(Context.CAMERA_SERVICE);
            if (cm == null) { stop(); cb.onError("Camera unavailable"); return; }
            String camId = pickBackCamera(cm);
            if (camId == null) { stop(); cb.onError("No camera found"); return; }

            reader = ImageReader.newInstance(640, 480, ImageFormat.JPEG, 2);
            reader.setOnImageAvailableListener(this::onImage, bgHandler);

            cm.openCamera(camId, new CameraDevice.StateCallback() {
                @Override
                public void onOpened(CameraDevice dev) {
                    if (!active) { dev.close(); return; }
                    camera = dev;
                    try {
                        SurfaceTexture st = previewView.getSurfaceTexture();
                        if (st == null) { stop(); return; }
                        st.setDefaultBufferSize(640, 480);
                        Surface previewSurface = new Surface(st);
                        Surface imgSurface = reader.getSurface();
                        final CaptureRequest.Builder req = dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                        req.addTarget(previewSurface);
                        req.addTarget(imgSurface);
                        req.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO);
                        dev.createCaptureSession(Arrays.asList(previewSurface, imgSurface),
                                new CameraCaptureSession.StateCallback() {
                                    @Override
                                    public void onConfigured(CameraCaptureSession s) {
                                        if (!active) return;
                                        session = s;
                                        try { s.setRepeatingRequest(req.build(), null, bgHandler); }
                                        catch (Exception e) { cb.onError("Camera preview failed"); }
                                    }
                                    @Override
                                    public void onConfigureFailed(CameraCaptureSession s) {
                                        if (active) cb.onError("Camera session failed");
                                        stop();
                                    }
                                }, bgHandler);
                    } catch (Exception e) {
                        cb.onError("Camera start error: " + e.getMessage());
                        stop();
                    }
                }
                @Override
                public void onDisconnected(CameraDevice dev) { dev.close(); stop(); }
                @Override
                public void onError(CameraDevice dev, int err) { dev.close(); stop(); cb.onError("Camera error " + err); }
            }, bgHandler);
        } catch (Exception e) {
            cb.onError("Camera error: " + e.getMessage());
            stop();
        }
    }

    private String pickBackCamera(CameraManager cm) throws Exception {
        String fallback = null;
        for (String id : cm.getCameraIdList()) {
            fallback = id;
            CameraCharacteristics ch = cm.getCameraCharacteristics(id);
            Integer facing = ch.get(CameraCharacteristics.LENS_FACING);
            if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) return id;
        }
        return fallback;
    }

    private void onImage(ImageReader r) {
        Image img = null;
        try {
            img = r.acquireLatestImage();
            if (img == null || !active) return;
            long now = System.currentTimeMillis();
            if (now - lastFrameMs < 2200) return;
            lastFrameMs = now;
            ByteBuffer buf = img.getPlanes()[0].getBuffer();
            byte[] raw = new byte[buf.remaining()];
            buf.get(raw);
            Bitmap bmp = BitmapFactory.decodeByteArray(raw, 0, raw.length);
            if (bmp == null) return;
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            bmp.compress(Bitmap.CompressFormat.JPEG, 60, bos);
            bmp.recycle();
            cb.onFrame(Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP));
        } catch (Exception ignored) {
        } finally {
            if (img != null) try { img.close(); } catch (Exception ignored) {}
        }
    }

    public void stop() {
        active = false;
        if (session != null) { try { session.close(); } catch (Exception ignored) {} session = null; }
        if (camera != null) { try { camera.close(); } catch (Exception ignored) {} camera = null; }
        if (reader != null) { try { reader.close(); } catch (Exception ignored) {} reader = null; }
        if (bgThread != null) { try { bgThread.quitSafely(); } catch (Exception ignored) {} bgThread = null; bgHandler = null; }
    }
}
