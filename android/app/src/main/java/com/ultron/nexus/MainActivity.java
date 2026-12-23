package com.ultron.nexus;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.view.Gravity;
import android.view.TextureView;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity implements TextToSpeech.OnInitListener {
    private static final int REQ_SPEECH = 1001;
    private static final int REQ_AUDIO_PERM = 1002;
    private static final int REQ_DEVICE_AUTH = 1003;
    private static final int REQ_NOTIF_PERM = 1004;
    private static final int REQ_CAMERA = 1005;
    private static final int REQ_GALLERY = 1006;
    private static final int REQ_FILE = 1007;
    private static final int REQ_EXPORT = 1008;
    private static final int REQ_IMPORT = 1009;
    private static final int REQ_CONTACTS_PERM = 1010;
    private static final int REQ_MEDIA_PROJ = 1011;
    private static final int REQ_CAMERA_PERM = 1012;
    private static final int REQ_LOCATION_PERM = 1013;
    private static final int REQ_LOCAL_APK = 1014;
    private static final String NOTIF_CHANNEL = "ultron_reminders";

    private FrameLayout rootContainer;
    private FrameLayout liveCamCard;
    private LinearLayout browserOverlay;
    private WebView browserWebView;
    private TextView browserTitleView;
    private TextureView liveCamTexture;
    private LiveCameraHelper liveCamHelper;
    private String pendingInstallApkFile = null;
    private WebView webView;
    private UltronEngine engine;
    private TextToSpeech tts;
    private boolean ttsReady = false;
    private SpeechRecognizer wakeRecognizer;
    private boolean wakeModeActive = false;
    private SpeechRecognizer scribeRecognizer;
    private boolean scribeActive = false;
    private final StringBuilder scribeBuffer = new StringBuilder();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newCachedThreadPool();

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        engine = new UltronEngine(this);
        tts = new TextToSpeech(this, this);
        createNotifChannel();

        if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF_PERM);
        }

        webView = new WebView(this);
        webView.setBackgroundColor(0xFF060609);
        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setAllowFileAccess(true);
        ws.setMediaPlaybackRequiresUserGesture(false);

        webView.setWebChromeClient(new WebChromeClient());
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                handleSharedIntent(getIntent());
            }
        });
        webView.addJavascriptInterface(new Bridge(), "UltronAndroid");
        rootContainer = new FrameLayout(this);
        rootContainer.setBackgroundColor(0xFF060609);
        rootContainer.addView(webView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        setContentView(rootContainer);
        engine.liveBrain().setStreamListener(chunk -> runOnUiThread(() -> {
            if (webView != null) {
                webView.evaluateJavascript("window.onChatChunk && window.onChatChunk(" + JSONObject.quote(chunk) + ")", null);
            }
        }));
        engine.setBrowserOpener(url -> runOnUiThread(() -> showInAppBrowser(url)));
        UpdateInstallReceiver.setStatusListener((status, message) -> runOnUiThread(() -> {
            if (webView != null) {
                webView.evaluateJavascript(
                        "window.onInstallStatus && window.onInstallStatus("
                                + JSONObject.quote(status) + "," + JSONObject.quote(message) + ")", null);
            }
        }));
        webView.loadUrl("file:///android_asset/index.html");
        UpdateCheckReceiver.scheduleIfEnabled(this);
        UpdateCheckReceiver.checkSoonIfDue(this);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleSharedIntent(intent);
    }

    private void handleSharedIntent(Intent intent) {
        if (intent == null) return;
        if (intent.getBooleanExtra("launch_live", false)) {
            intent.removeExtra("launch_live");
            mainHandler.postDelayed(() -> setLiveBrainMode(true), 450);
        }
        if (intent.getBooleanExtra("launch_update", false)) {
            intent.removeExtra("launch_update");
            mainHandler.postDelayed(() -> webView.evaluateJavascript(
                    "window.onNativeOpenUpdater && window.onNativeOpenUpdater()", null), 450);
        }
        String targetView = intent.getStringExtra("launch_view");
        if (targetView != null && !targetView.isEmpty()) {
            intent.removeExtra("launch_view");
            final String tv = JSONObject.quote(targetView);
            mainHandler.postDelayed(() -> webView.evaluateJavascript(
                    "window.onNativeNavigate && window.onNativeNavigate(" + tv + ")", null), 350);
        }
        if (Intent.ACTION_SEND.equals(intent.getAction()) && "text/plain".equals(intent.getType())) {
            String shared = intent.getStringExtra(Intent.EXTRA_TEXT);
            if (shared != null && !shared.trim().isEmpty()) {
                intent.setAction(Intent.ACTION_MAIN);
                String safe = JSONObject.quote(shared.trim());
                runOnUiThread(() -> webView.evaluateJavascript(
                        "window.onNativeShared && window.onNativeShared(" + safe + ")", null));
            }
        }
    }

    private void createNotifChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(NOTIF_CHANNEL,
                    "Ultron Reminders", NotificationManager.IMPORTANCE_DEFAULT);
            ch.setDescription("Reminders and alerts from Ultron Nexus");
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.createNotificationChannel(ch);
        }
    }

    private void postNotification(String title, String body, int id) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm == null) return;
            Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(this, NOTIF_CHANNEL)
                    : new Notification.Builder(this);
            b.setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                    .setContentTitle(title)
                    .setContentText(body)
                    .setAutoCancel(true);
            nm.notify(id, b.build());
        } catch (Exception ignored) {}
    }

    private void vibrateShort(int ms) {
        try {
            Vibrator v = (Vibrator) getSystemService(VIBRATOR_SERVICE);
            if (v == null || !v.hasVibrator()) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                v.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE));
            } else {
                v.vibrate(ms);
            }
        } catch (Exception ignored) {}
    }

    @Override
    public void onInit(int status) {
        if (status == TextToSpeech.SUCCESS) {
            tts.setAudioAttributes(new android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build());
            setBestTtsLocale(true);
            tts.setPitch(engine.getTtsPitch());
            tts.setSpeechRate(engine.getTtsRate());
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override
                public void onStart(String utteranceId) { notifyTts(true); }
                @Override
                public void onDone(String utteranceId) { notifyTts(false); }
                @Override
                public void onError(String utteranceId) { notifyTts(false); }
            });
            ttsReady = true;
        }
    }

    private void notifyTts(boolean speaking) {
        runOnUiThread(() -> {
            if (webView != null) {
                webView.evaluateJavascript("window.onTtsState && window.onTtsState(" + speaking + ")", null);
            }
        });
    }

    private String currentLangTag() {
        String l = engine != null ? engine.getPublicConfig().optString("language", "bn") : "bn";
        return "en".equals(l) ? "en-US" : "bn-BD";
    }

    private void setBestTtsLocale(boolean preferBangla) {
        if (tts == null) return;
        if (preferBangla) {
            int res = tts.setLanguage(new Locale("bn", "BD"));
            if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                res = tts.setLanguage(new Locale("bn", "IN"));
            }
            if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                tts.setLanguage(Locale.US);
            }
        } else {
            tts.setLanguage(Locale.US);
        }
    }

    private void speakText(String text) {
        if (!ttsReady || text == null || text.isEmpty()) return;
        String clean = text.length() > 1400 ? text.substring(0, 1400) : text;
        boolean wantBn = UltronEngine.hasBangla(clean) || !"en-US".equals(currentLangTag());
        setBestTtsLocale(wantBn);
        tts.setPitch(engine.getTtsPitch());
        tts.setSpeechRate(engine.getTtsRate());
        // Split into safe chunks under TextToSpeech max speech length
        int maxChunk = 360;
        int idx = 0;
        int seq = 0;
        while (idx < clean.length()) {
            int end = Math.min(clean.length(), idx + maxChunk);
            if (end < clean.length()) {
                int sp = clean.lastIndexOf(' ', end);
                if (sp > idx + 60) end = sp;
            }
            String part = clean.substring(idx, end).trim();
            if (!part.isEmpty()) {
                tts.speak(part, seq == 0 ? TextToSpeech.QUEUE_FLUSH : TextToSpeech.QUEUE_ADD, null, "ultron_utt_" + seq);
                seq++;
            }
            idx = end;
        }
    }

    private void stopSpeaking() {
        if (tts != null) tts.stop();
        notifyTts(false);
    }

    private void launchVoiceInput() {
        vibrateShort(30);
        stopSpeaking();
        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        String langTag = currentLangTag();
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, langTag);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, langTag);
        intent.putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, false);
        intent.putExtra(RecognizerIntent.EXTRA_PROMPT,
                "en-US".equals(langTag) ? "Speak to Ultron..." : "বাংলায় বলুন, আমি শুনছি...");
        try {
            startActivityForResult(intent, REQ_SPEECH);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "Speech recognition not available on this device.", Toast.LENGTH_SHORT).show();
        }
    }

    private void setWakeWordMode(boolean enable) {
        if (!enable) {
            wakeModeActive = false;
            destroyWakeRecognizer();
            notifyWakeState(false, "Wake word OFF");
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_AUDIO_PERM);
            notifyWakeState(false, "Grant mic permission first");
            return;
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            notifyWakeState(false, "SpeechRecognizer unavailable");
            return;
        }
        wakeModeActive = true;
        notifyWakeState(true, "Listening for 'Ultron' / 'আলট্রন'");
        startWakeListening();
    }

    private void notifyWakeState(boolean active, String note) {
        runOnUiThread(() -> {
            if (webView != null) {
                webView.evaluateJavascript("window.onWakeState && window.onWakeState(" + active + "," + JSONObject.quote(note) + ")", null);
            }
        });
    }

    private void destroyWakeRecognizer() {
        if (wakeRecognizer != null) {
            try { wakeRecognizer.cancel(); wakeRecognizer.destroy(); } catch (Exception ignored) {}
            wakeRecognizer = null;
        }
    }

    private void startWakeListening() {
        if (!wakeModeActive) return;
        mainHandler.post(() -> {
            if (!wakeModeActive) return;
            try {
                destroyWakeRecognizer();
                wakeRecognizer = SpeechRecognizer.createSpeechRecognizer(this);
                wakeRecognizer.setRecognitionListener(new RecognitionListener() {
                    @Override public void onReadyForSpeech(Bundle params) {}
                    @Override public void onBeginningOfSpeech() {}
                    @Override public void onRmsChanged(float rmsdB) {}
                    @Override public void onBufferReceived(byte[] buffer) {}
                    @Override public void onEndOfSpeech() {}
                    @Override public void onEvent(int eventType, Bundle params) {}
                    @Override public void onPartialResults(Bundle partialResults) {}

                    @Override
                    public void onError(int error) {
                        if (wakeModeActive) {
                            mainHandler.postDelayed(MainActivity.this::startWakeListening, 900);
                        }
                    }

                    @Override
                    public void onResults(Bundle results) {
                        ArrayList<String> list = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                        if (list != null && !list.isEmpty()) {
                            String heard = list.get(0);
                            String low = heard.toLowerCase(Locale.ROOT);
                            if (low.contains("ultron") || low.contains("আলট্রন") || low.contains("আল্ট্রন")) {
                                vibrateShort(45);
                                String safe = JSONObject.quote(heard);
                                webView.evaluateJavascript("window.onNativeVoice && window.onNativeVoice(" + safe + ")", null);
                            }
                        }
                        if (wakeModeActive) {
                            mainHandler.postDelayed(MainActivity.this::startWakeListening, 700);
                        }
                    }
                });
                Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
                String langTag = currentLangTag();
                i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
                i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, langTag);
                i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, langTag);
                i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false);
                i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
                wakeRecognizer.startListening(i);
            } catch (Exception e) {
                wakeModeActive = false;
                notifyWakeState(false, "Wake listener stopped");
            }
        });
    }

    private void launchDeviceAuth() {
        KeyguardManager km = (KeyguardManager) getSystemService(KEYGUARD_SERVICE);
        if (km != null && km.isKeyguardSecure()) {
            Intent intent = km.createConfirmDeviceCredentialIntent("Ultron Nexus Owner Lock", "Verify identity to unlock settings.");
            if (intent != null) {
                startActivityForResult(intent, REQ_DEVICE_AUTH);
                return;
            }
        }
        Toast.makeText(this, "No device lock screen configured.", Toast.LENGTH_SHORT).show();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_SPEECH && resultCode == RESULT_OK && data != null) {
            ArrayList<String> matches = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            if (matches != null && !matches.isEmpty()) {
                String safe = JSONObject.quote(matches.get(0));
                runOnUiThread(() -> webView.evaluateJavascript(
                        "window.onNativeVoice && window.onNativeVoice(" + safe + ")", null));
            }
        } else if (requestCode == REQ_DEVICE_AUTH && resultCode == RESULT_OK) {
            engine.forceUnlockByDeviceAuth();
            runOnUiThread(() -> webView.evaluateJavascript(
                    "window.onOwnerUnlocked && window.onOwnerUnlocked()", null));
        } else if (requestCode == REQ_CAMERA && resultCode == RESULT_OK) {
            executor.execute(() -> {
                try {
                    android.graphics.Bitmap bmp = null;
                    java.io.File cap = PhotoProvider.getCaptureFile(MainActivity.this);
                    if (cap.exists() && cap.length() > 1000) {
                        android.graphics.BitmapFactory.Options bounds = new android.graphics.BitmapFactory.Options();
                        bounds.inJustDecodeBounds = true;
                        android.graphics.BitmapFactory.decodeFile(cap.getAbsolutePath(), bounds);
                        int maxSide = Math.max(bounds.outWidth, bounds.outHeight);
                        int sample = 1;
                        while (maxSide / sample > 1280) sample *= 2;
                        android.graphics.BitmapFactory.Options opts = new android.graphics.BitmapFactory.Options();
                        opts.inSampleSize = sample;
                        bmp = android.graphics.BitmapFactory.decodeFile(cap.getAbsolutePath(), opts);
                        if (bmp != null && Math.max(bmp.getWidth(), bmp.getHeight()) > 1280) {
                            float sc = 1280f / Math.max(bmp.getWidth(), bmp.getHeight());
                            bmp = android.graphics.Bitmap.createScaledBitmap(bmp,
                                    Math.round(bmp.getWidth() * sc), Math.round(bmp.getHeight() * sc), true);
                        }
                    }
                    if (bmp == null && data != null && data.getExtras() != null) {
                        Object rawBmp = data.getExtras().get("data");
                        if (rawBmp instanceof android.graphics.Bitmap) bmp = (android.graphics.Bitmap) rawBmp;
                    }
                    if (bmp == null) return;
                    java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                    bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 82, bos);
                    String b64 = android.util.Base64.encodeToString(bos.toByteArray(), android.util.Base64.NO_WRAP);
                    try { cap.delete(); } catch (Exception ignored) {}
                    JSONObject res = engine.chatWithImage("", b64);
                    final String replyJson = JSONObject.quote(res.toString());
                    runOnUiThread(() -> webView.evaluateJavascript(
                            "window.onNativePhotoResult && window.onNativePhotoResult(" + replyJson + ")", null));
                } catch (Exception ignored) {}
            });
        } else if (requestCode == REQ_GALLERY && resultCode == RESULT_OK && data != null && data.getData() != null) {
            final android.net.Uri uri = data.getData();
            executor.execute(() -> processImageUri(uri));
        } else if (requestCode == REQ_FILE && resultCode == RESULT_OK && data != null && data.getData() != null) {
            final android.net.Uri uri = data.getData();
            executor.execute(() -> processTextFileUri(uri));
        } else if (requestCode == REQ_EXPORT && resultCode == RESULT_OK && data != null && data.getData() != null) {
            final android.net.Uri uri = data.getData();
            executor.execute(() -> {
                try (java.io.OutputStream os = getContentResolver().openOutputStream(uri)) {
                    String json = BackupManager.exportJson(engine.db());
                    if (os != null) os.write(json.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    runOnUiThread(() -> webView.evaluateJavascript(
                            "window.onNativeToast && window.onNativeToast('Backup exported')", null));
                } catch (Exception e) {
                    runOnUiThread(() -> webView.evaluateJavascript(
                            "window.onNativeToast && window.onNativeToast(" + JSONObject.quote("Export failed: " + e.getMessage()) + ")", null));
                }
            });
        } else if (requestCode == REQ_IMPORT && resultCode == RESULT_OK && data != null && data.getData() != null) {
            final android.net.Uri uri = data.getData();
            executor.execute(() -> {
                try (java.io.InputStream is = getContentResolver().openInputStream(uri)) {
                    String raw = readUtf8Limit(is, 512 * 1024);
                    JSONObject res = BackupManager.importJson(engine.db(), raw);
                    if (res.optBoolean("ok")) RoutineReceiver.rescheduleAll(MainActivity.this);
                    String msg = res.optBoolean("ok")
                            ? ("Restored: " + res.optInt("notes") + " notes, " + res.optInt("memories") + " memories, "
                                    + res.optInt("reminders") + " reminders, " + res.optInt("routines") + " routines")
                            : ("Import failed: " + res.optString("error"));
                    runOnUiThread(() -> webView.evaluateJavascript(
                            "window.onNativeToast && window.onNativeToast(" + JSONObject.quote(msg) + ")", null));
                } catch (Exception e) {
                    runOnUiThread(() -> webView.evaluateJavascript(
                            "window.onNativeToast && window.onNativeToast(" + JSONObject.quote("Import failed: " + e.getMessage()) + ")", null));
                }
            });
        } else if (requestCode == REQ_LOCAL_APK && resultCode == RESULT_OK && data != null && data.getData() != null) {
            final android.net.Uri uri = data.getData();
            executor.execute(() -> {
                runOnUiThread(() -> webView.evaluateJavascript(
                        "window.onNativeToast && window.onNativeToast('Preparing APK installer...')", null));
                JSONObject staged = AppUpdater.stageLocalApk(MainActivity.this, uri);
                if (!staged.optBoolean("ok", false)) {
                    final String err = JSONObject.quote(staged.optString("error", "Invalid APK"));
                    runOnUiThread(() -> webView.evaluateJavascript(
                            "window.onNativeToast && window.onNativeToast(" + err + ")", null));
                    return;
                }
                JSONObject inst = AppUpdater.launchInstaller(MainActivity.this, staged.optString("file", "ultron-local.apk"));
                if (!inst.optBoolean("ok", false)) {
                    final String err = JSONObject.quote(inst.optString("error", "Install failed"));
                    runOnUiThread(() -> webView.evaluateJavascript(
                            "window.onNativeToast && window.onNativeToast(" + err + ")", null));
                }
            });
        } else if (requestCode == REQ_MEDIA_PROJ && resultCode == RESULT_OK && data != null) {
            ScreenShareService.setFrameListener(new ScreenShareService.FrameListener() {
                @Override
                public void onFrame(String base64Jpeg) {
                    engine.liveBrain().sendLiveVideoFrame(base64Jpeg);
                }
                @Override
                public void onStopped() {
                    runOnUiThread(() -> webView.evaluateJavascript(
                            "window.onNativeToast && window.onNativeToast('Screen share stopped')", null));
                }
            });
            Intent si = new Intent(this, ScreenShareService.class)
                    .setAction(ScreenShareService.ACTION_START)
                    .putExtra(ScreenShareService.EXTRA_RESULT_CODE, resultCode)
                    .putExtra(ScreenShareService.EXTRA_DATA, data);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(si);
            else startService(si);
            // Make sure Gemini 4 Live voice session is running to see the frames!
            if (!engine.liveBrain().isLiveActive()) setLiveBrainMode(true);
            runOnUiThread(() -> webView.evaluateJavascript(
                    "window.onNativeToast && window.onNativeToast('Screen sharing with Gemini 4 Live')", null));
        }
    }

    private void launchScreenShare() {
        if (ScreenShareService.isRunning()) {
            ScreenShareService.stop(this);
            runOnUiThread(() -> webView.evaluateJavascript(
                    "window.onNativeToast && window.onNativeToast('Screen share stopped')", null));
            return;
        }
        android.media.projection.MediaProjectionManager mpm =
                (android.media.projection.MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        if (mpm != null) {
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ_MEDIA_PROJ);
        }
    }

    private void processImageUri(android.net.Uri uri) {
        try (java.io.InputStream is = getContentResolver().openInputStream(uri)) {
            if (is == null) return;
            android.graphics.Bitmap bmp = android.graphics.BitmapFactory.decodeStream(is);
            if (bmp == null) return;
            int maxSide = Math.max(bmp.getWidth(), bmp.getHeight());
            if (maxSide > 1280) {
                float sc = 1280f / maxSide;
                bmp = android.graphics.Bitmap.createScaledBitmap(bmp,
                        Math.round(bmp.getWidth() * sc), Math.round(bmp.getHeight() * sc), true);
            }
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 82, bos);
            String b64 = android.util.Base64.encodeToString(bos.toByteArray(), android.util.Base64.NO_WRAP);
            JSONObject res = engine.chatWithImage("", b64);
            final String replyJson = JSONObject.quote(res.toString());
            runOnUiThread(() -> webView.evaluateJavascript(
                    "window.onNativePhotoResult && window.onNativePhotoResult(" + replyJson + ")", null));
        } catch (Exception ignored) {}
    }

    private void processTextFileUri(android.net.Uri uri) {
        try (java.io.InputStream is = getContentResolver().openInputStream(uri)) {
            if (is == null) return;
            String content = readUtf8Limit(is, 16000);
            String safe = SecurityShield.redact(content).text;
            String prompt = "Read and summarize this attached file briefly:\n\n" + safe;
            JSONObject res = engine.chat(prompt);
            final String replyJson = JSONObject.quote(res.toString());
            runOnUiThread(() -> webView.evaluateJavascript(
                    "window.onNativeFileResult && window.onNativeFileResult(" + replyJson + ")", null));
        } catch (Exception ignored) {}
    }

    private String readUtf8Limit(java.io.InputStream is, int maxBytes) throws java.io.IOException {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int total = 0, r;
        while (total < maxBytes && (r = is.read(buf, 0, Math.min(buf.length, maxBytes - total))) != -1) {
            bos.write(buf, 0, r);
            total += r;
        }
        return bos.toString("UTF-8");
    }

    private void launchGalleryPick() {
        Intent i = new Intent(Intent.ACTION_GET_CONTENT).setType("image/*");
        try { startActivityForResult(Intent.createChooser(i, "Select Image"), REQ_GALLERY); }
        catch (ActivityNotFoundException ignored) {}
    }

    private void launchFilePick() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"text/*", "application/json", "application/xml"});
        try { startActivityForResult(i, REQ_FILE); }
        catch (ActivityNotFoundException ignored) {}
    }

    private void launchBackupExport() {
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("application/json");
        i.putExtra(Intent.EXTRA_TITLE, "ultron-backup.json");
        try { startActivityForResult(i, REQ_EXPORT); }
        catch (ActivityNotFoundException ignored) {}
    }

    private void launchBackupImport() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("application/json");
        try { startActivityForResult(i, REQ_IMPORT); }
        catch (ActivityNotFoundException ignored) {}
    }

    private void launchCameraSnap() {
        Intent i = new Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE);
        try {
            java.io.File cap = PhotoProvider.getCaptureFile(this);
            if (cap.exists()) cap.delete();
            i.putExtra(android.provider.MediaStore.EXTRA_OUTPUT, PhotoProvider.getCaptureUri());
            i.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivityForResult(i, REQ_CAMERA);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "Camera unavailable on this device.", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        runOnUiThread(() -> webView.evaluateJavascript(
                "window.onPermissionsChanged && window.onPermissionsChanged()", null));
    }

    private JSONObject getPermissionsStatus() {
        JSONObject o = new JSONObject();
        try {
            boolean mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
            boolean camera = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
            boolean contacts = checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED;
            boolean location = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                    || checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
            boolean notif = Build.VERSION.SDK_INT < 33
                    || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
            boolean writeSet = android.provider.Settings.System.canWrite(this);
            boolean pilot = PilotAccessibilityService.isEnabled();
            boolean notifReader = UltronNotificationListener.isEnabled(this);
            o.put("mic", mic)
                    .put("camera", camera)
                    .put("contacts", contacts)
                    .put("location", location)
                    .put("notifications", notif)
                    .put("notif_reader", notifReader)
                    .put("write_settings", writeSet)
                    .put("pilot", pilot)
                    .put("screen", pilot)
                    .put("wake_word", wakeModeActive)
                    .put("owner_lock", engine.isOwnerLocked())
                    .put("voice_id", engine.voiceId().isEnrolled());
        } catch (Exception ignored) {}
        return o;
    }

    private void requestPermKind(String kind) {
        if (kind == null) return;
        switch (kind) {
            case "mic":
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_AUDIO_PERM);
                } else openAppDetailsSettings();
                break;
            case "camera":
                if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA_PERM);
                } else openAppDetailsSettings();
                break;
            case "location":
                if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
                        && checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{
                            Manifest.permission.ACCESS_COARSE_LOCATION,
                            Manifest.permission.ACCESS_FINE_LOCATION
                    }, REQ_LOCATION_PERM);
                } else openAppDetailsSettings();
                break;
            case "contacts":
                if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{Manifest.permission.READ_CONTACTS}, REQ_CONTACTS_PERM);
                } else openAppDetailsSettings();
                break;
            case "notifications":
                if (Build.VERSION.SDK_INT >= 33 &&
                        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF_PERM);
                } else {
                    try {
                        Intent i = new Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, getPackageName());
                        startActivity(i);
                    } catch (Exception e) { openAppDetailsSettings(); }
                }
                break;
            case "write_settings":
                try {
                    Intent i = new Intent(android.provider.Settings.ACTION_MANAGE_WRITE_SETTINGS,
                            android.net.Uri.parse("package:" + getPackageName()));
                    startActivity(i);
                } catch (Exception e) { openAppDetailsSettings(); }
                break;
            case "pilot":
            case "screen":
                try {
                    startActivity(new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS));
                } catch (Exception e) { openAppDetailsSettings(); }
                break;
            case "notif_reader":
                try {
                    startActivity(new Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
                } catch (Exception e) { openAppDetailsSettings(); }
                break;
            case "wake_word":
                setWakeWordMode(!wakeModeActive);
                runOnUiThread(() -> webView.evaluateJavascript(
                        "window.onPermissionsChanged && window.onPermissionsChanged()", null));
                break;
        }
    }

    private void openAppDetailsSettings() {
        try {
            Intent i = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception ignored) {}
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (pendingInstallApkFile != null && AppUpdater.canInstallPackages(this)) {
            final String file = pendingInstallApkFile;
            pendingInstallApkFile = null;
            executor.execute(() -> {
                JSONObject inst = AppUpdater.launchInstaller(MainActivity.this, file);
                if (!inst.optBoolean("ok", false)) {
                    final String err = JSONObject.quote(inst.optString("error", "Install failed"));
                    runOnUiThread(() -> webView.evaluateJavascript(
                            "window.onInstallStatus && window.onInstallStatus('error'," + err + ")", null));
                }
            });
        }
        if (webView != null) {
            runOnUiThread(() -> webView.evaluateJavascript(
                    "window.onPermissionsChanged && window.onPermissionsChanged()", null));
        }
    }

    @Override
    public void onBackPressed() {
        if (browserOverlay != null && browserOverlay.getVisibility() == View.VISIBLE) {
            if (browserWebView != null && browserWebView.canGoBack()) browserWebView.goBack();
            else closeInAppBrowser();
            return;
        }
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        wakeModeActive = false;
        scribeActive = false;
        stopLiveCamera();
        destroyWakeRecognizer();
        destroyScribeRecognizer();
        UltronForegroundService.stop(this);
        if (engine != null && engine.liveBrain() != null) {
            engine.liveBrain().stopLiveSession();
        }
        if (tts != null) {
            tts.stop();
            tts.shutdown();
        }
        executor.shutdownNow();
        super.onDestroy();
    }

    // ---------- Meeting Scribe (continuous voice-to-summary note) ----------
    private void destroyScribeRecognizer() {
        if (scribeRecognizer != null) {
            try { scribeRecognizer.cancel(); scribeRecognizer.destroy(); } catch (Exception ignored) {}
            scribeRecognizer = null;
        }
    }

    private void toggleScribe(boolean start) {
        if (!start) {
            scribeActive = false;
            destroyScribeRecognizer();
            UltronForegroundService.stop(this);
            final String raw = scribeBuffer.toString().trim();
            scribeBuffer.setLength(0);
            if (raw.isEmpty()) {
                runOnUiThread(() -> webView.evaluateJavascript(
                        "window.onScribeDone && window.onScribeDone(false, 'Nothing captured')", null));
                return;
            }
            executor.execute(() -> {
                String safeRaw = SecurityShield.redact(raw).text;
                String title = "Voice Note";
                String body = safeRaw;
                if (engine.liveBrain().hasApiKey()) {
                    JSONObject sum = engine.liveBrain().askLiveText(
                            "Summarize the following voice transcript into concise bullet points in Bengali (বাংলা) by default (unless the transcript is purely English). No intro.",
                            safeRaw);
                    if (sum.optBoolean("ok")) body = sum.optString("reply", safeRaw);
                }
                engine.db().addNote(title, body);
                final String msg = JSONObject.quote("Voice note saved");
                runOnUiThread(() -> webView.evaluateJavascript(
                        "window.onScribeDone && window.onScribeDone(true, " + msg + ")", null));
            });
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_AUDIO_PERM);
            runOnUiThread(() -> webView.evaluateJavascript(
                    "window.onScribeDone && window.onScribeDone(false, 'Grant mic permission first')", null));
            return;
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            runOnUiThread(() -> webView.evaluateJavascript(
                    "window.onScribeDone && window.onScribeDone(false, 'Speech recognition unavailable')", null));
            return;
        }
        stopSpeaking();
        scribeBuffer.setLength(0);
        scribeActive = true;
        UltronForegroundService.start(this, "Recording voice note...");
        runOnUiThread(() -> webView.evaluateJavascript("window.onScribeState && window.onScribeState(true, '')", null));
        listenScribeChunk();
    }

    private void listenScribeChunk() {
        if (!scribeActive) return;
        mainHandler.post(() -> {
            if (!scribeActive) return;
            try {
                destroyScribeRecognizer();
                scribeRecognizer = SpeechRecognizer.createSpeechRecognizer(this);
                scribeRecognizer.setRecognitionListener(new RecognitionListener() {
                    @Override public void onReadyForSpeech(Bundle params) {}
                    @Override public void onBeginningOfSpeech() {}
                    @Override public void onRmsChanged(float rmsdB) {}
                    @Override public void onBufferReceived(byte[] buffer) {}
                    @Override public void onEndOfSpeech() {}
                    @Override public void onEvent(int eventType, Bundle params) {}
                    @Override public void onPartialResults(Bundle partialResults) {}
                    @Override public void onError(int error) {
                        if (scribeActive) mainHandler.postDelayed(MainActivity.this::listenScribeChunk, 500);
                    }
                    @Override public void onResults(Bundle results) {
                        ArrayList<String> list = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                        if (list != null && !list.isEmpty()) {
                            if (scribeBuffer.length() > 0) scribeBuffer.append(" ");
                            scribeBuffer.append(list.get(0));
                            final String preview = JSONObject.quote(scribeBuffer.toString());
                            webView.evaluateJavascript("window.onScribeState && window.onScribeState(true, " + preview + ")", null);
                        }
                        if (scribeActive) mainHandler.postDelayed(MainActivity.this::listenScribeChunk, 350);
                    }
                });
                Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
                String langTag = currentLangTag();
                i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
                i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, langTag);
                i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, langTag);
                i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
                scribeRecognizer.startListening(i);
            } catch (Exception e) {
                scribeActive = false;
                UltronForegroundService.stop(this);
            }
        });
    }

    private void setLiveBrainMode(boolean enable) {
        if (!enable) {
            ScreenShareService.stop(this);
            stopLiveCamera();
            engine.liveBrain().stopLiveSession();
            UltronForegroundService.stop(this);
            if (wakeModeActive) {
                mainHandler.postDelayed(this::startWakeListening, 700);
            }
            return;
        }
        // Release SpeechRecognizer so GeminiLiveBrain has exclusive mic access
        destroyWakeRecognizer();
        if (scribeActive) {
            scribeActive = false;
            destroyScribeRecognizer();
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_AUDIO_PERM);
            runOnUiThread(() -> webView.evaluateJavascript(
                    "window.onLiveState && window.onLiveState('error', 'Grant RECORD_AUDIO permission first')", null));
            return;
        }
        if (!engine.liveBrain().hasApiKey()) {
            runOnUiThread(() -> webView.evaluateJavascript(
                    "window.onLiveState && window.onLiveState('error', 'Add Gemini API Key in Settings first')", null));
            return;
        }
        stopSpeaking();
        vibrateShort(40);
        engine.liveBrain().startLiveSession(engine.buildBrainSystemInstruction(), new GeminiLiveBrain.LiveCallback() {
            @Override
            public void onState(String state, String note) {
                if ("live".equals(state)) {
                    UltronForegroundService.start(MainActivity.this, "Gemini 4 Live active");
                } else if ("closed".equals(state) || "error".equals(state) || "idle".equals(state)) {
                    UltronForegroundService.stop(MainActivity.this);
                }
                runOnUiThread(() -> webView.evaluateJavascript(
                        "window.onLiveState && window.onLiveState(" + JSONObject.quote(state) + "," + JSONObject.quote(note) + ")", null));
            }
            @Override
            public void onUserTranscript(String text) {
                engine.db().addChat("user", text, "live-voice", engine.getCurrentSessionId());
                runOnUiThread(() -> webView.evaluateJavascript(
                        "window.onLiveTranscript && window.onLiveTranscript('user'," + JSONObject.quote(text) + ")", null));
            }
            @Override
            public void onModelText(String text) {
                engine.db().addChat("assistant", text, engine.liveBrain().getModel(), engine.getCurrentSessionId());
                runOnUiThread(() -> webView.evaluateJavascript(
                        "window.onLiveTranscript && window.onLiveTranscript('assistant'," + JSONObject.quote(text) + ")", null));
            }
            @Override
            public void onAgentEvent(String agentId, String task, String status) {
                runOnUiThread(() -> webView.evaluateJavascript(
                        "window.onLiveAgent && window.onLiveAgent(" + JSONObject.quote(agentId) + "," + JSONObject.quote(task) + "," + JSONObject.quote(status) + ")", null));
            }
            @Override
            public void onSpeaking(boolean speaking) {
                notifyTts(speaking);
            }
            @Override
            public void onError(String error) {
                UltronForegroundService.stop(MainActivity.this);
                runOnUiThread(() -> webView.evaluateJavascript(
                        "window.onLiveState && window.onLiveState('error'," + JSONObject.quote(error) + ")", null));
            }
        });
    }

    private void startLiveTranslate(String targetLangCode) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_AUDIO_PERM);
            return;
        }
        if (!engine.liveBrain().hasApiKey()) {
            runOnUiThread(() -> webView.evaluateJavascript(
                    "window.onLiveState && window.onLiveState('error', 'Add Gemini API Key in Settings first')", null));
            return;
        }
        // Release SpeechRecognizer so translator has exclusive mic access
        destroyWakeRecognizer();
        if (scribeActive) {
            scribeActive = false;
            destroyScribeRecognizer();
        }
        stopSpeaking();
        vibrateShort(35);
        engine.liveBrain().startTranslateSession(targetLangCode, new GeminiLiveBrain.LiveCallback() {
            @Override public void onState(String state, String note) {
                if ("live".equals(state)) {
                    UltronForegroundService.start(MainActivity.this, "Live Translate → " + targetLangCode);
                } else if ("closed".equals(state) || "error".equals(state) || "idle".equals(state)) {
                    UltronForegroundService.stop(MainActivity.this);
                }
                runOnUiThread(() -> webView.evaluateJavascript(
                        "window.onLiveState && window.onLiveState(" + JSONObject.quote(state) + "," + JSONObject.quote(note) + ")", null));
            }
            @Override public void onUserTranscript(String text) {
                runOnUiThread(() -> webView.evaluateJavascript(
                        "window.onLiveTranscript && window.onLiveTranscript('user'," + JSONObject.quote(text) + ")", null));
            }
            @Override public void onModelText(String text) {
                runOnUiThread(() -> webView.evaluateJavascript(
                        "window.onLiveTranscript && window.onLiveTranscript('assistant'," + JSONObject.quote(text) + ")", null));
            }
            @Override public void onAgentEvent(String a, String t, String s) {}
            @Override public void onSpeaking(boolean sp) { notifyTts(sp); }
            @Override public void onError(String err) {
                UltronForegroundService.stop(MainActivity.this);
                runOnUiThread(() -> webView.evaluateJavascript(
                        "window.onLiveState && window.onLiveState('error'," + JSONObject.quote(err) + ")", null));
            }
        });
    }

    public final class Bridge {
        @JavascriptInterface
        public void speak(String text) { speakText(text); }

        @JavascriptInterface
        public void stopSpeak() { stopSpeaking(); }

        @JavascriptInterface
        public void setMuted(boolean muted) {
            engine.liveBrain().setOutputMuted(muted);
            if (muted) stopSpeaking();
        }

        @JavascriptInterface
        public void startVoice() { runOnUiThread(MainActivity.this::launchVoiceInput); }

        @JavascriptInterface
        public void startCamera() { runOnUiThread(MainActivity.this::launchCameraSnap); }

        @JavascriptInterface
        public void pickGallery() { runOnUiThread(MainActivity.this::launchGalleryPick); }

        @JavascriptInterface
        public void pickFile() { runOnUiThread(MainActivity.this::launchFilePick); }

        @JavascriptInterface
        public void exportBackup() { runOnUiThread(MainActivity.this::launchBackupExport); }

        @JavascriptInterface
        public void importBackup() { runOnUiThread(MainActivity.this::launchBackupImport); }

        @JavascriptInterface
        public void pickLocalApk() {
            runOnUiThread(() -> {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("application/vnd.android.package-archive");
                try { startActivityForResult(i, REQ_LOCAL_APK); }
                catch (ActivityNotFoundException e) {
                    Intent fallback = new Intent(Intent.ACTION_GET_CONTENT).setType("*/*");
                    try { startActivityForResult(fallback, REQ_LOCAL_APK); }
                    catch (ActivityNotFoundException ignored) {}
                }
            });
        }

        @JavascriptInterface
        public void openInstallSettings() {
            runOnUiThread(() -> AppUpdater.openInstallPermissionSettings(MainActivity.this));
        }

        @JavascriptInterface
        public void openBrowser(String url) {
            runOnUiThread(() -> showInAppBrowser(url));
        }

        @JavascriptInterface
        public void startTranslate(String targetLang) { runOnUiThread(() -> startLiveTranslate(targetLang)); }

        @JavascriptInterface
        public void toggleScreenShare() { runOnUiThread(MainActivity.this::launchScreenShare); }

        @JavascriptInterface
        public void toggleLiveCamera() { runOnUiThread(MainActivity.this::toggleLiveCameraOverlay); }

        @JavascriptInterface
        public void setScribe(boolean start) { runOnUiThread(() -> toggleScribe(start)); }

        @JavascriptInterface
        public void requestContactsPerm() {
            runOnUiThread(() -> {
                if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{Manifest.permission.READ_CONTACTS}, REQ_CONTACTS_PERM);
                }
            });
        }

        @JavascriptInterface
        public void setWakeMode(boolean enable) { runOnUiThread(() -> setWakeWordMode(enable)); }

        @JavascriptInterface
        public void setLiveMode(boolean enable) { runOnUiThread(() -> setLiveBrainMode(enable)); }

        @JavascriptInterface
        public void haptic(int ms) { vibrateShort(Math.max(10, Math.min(200, ms))); }

        @JavascriptInterface
        public void keepScreenOn(boolean on) {
            runOnUiThread(() -> {
                if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            });
        }

        @JavascriptInterface
        public String callAsync(String callbackId, String action, String payloadJson) {
            executor.execute(() -> {
                String resJson;
                try {
                    JSONObject p = (payloadJson == null || payloadJson.isEmpty()) ? new JSONObject() : new JSONObject(payloadJson);
                    resJson = dispatch(action, p).toString();
                } catch (Exception e) {
                    try { resJson = new JSONObject().put("error", e.getMessage()).toString(); }
                    catch (Exception ex) { resJson = "{\"error\":\"unknown\"}"; }
                }
                final String jsArg = JSONObject.quote(resJson);
                runOnUiThread(() -> webView.evaluateJavascript(
                        "window.onNativeCallback && window.onNativeCallback(" + JSONObject.quote(callbackId) + ", " + jsArg + ")", null));
            });
            return "{\"queued\":true}";
        }

        private JSONObject dispatch(String action, JSONObject p) throws Exception {
            switch (action) {
                case "overview":
                    return engine.getOverview();
                case "permissions_status":
                    return getPermissionsStatus();
                case "request_permission":
                    runOnUiThread(() -> requestPermKind(p.optString("kind", "")));
                    return new JSONObject().put("ok", true);
                case "agents_status":
                    return new JSONObject().put("agents", engine.agents().getAgentsStatus())
                            .put("main_brain", engine.liveBrain().getModel())
                            .put("brain_ready", engine.liveBrain().hasApiKey())
                            .put("live_active", engine.liveBrain().isLiveActive());
                case "agent_run":
                    return engine.agents().runAgent(
                            p.optString("agent", "nvidia"),
                            p.optString("task", ""),
                            p.optString("context", ""));
                case "chat": {
                    // UltronEngine already schedules persistent AlarmManager notifications via ReminderReceiver.
                    return engine.chat(p.optString("message", ""));
                }
                case "chat_history": {
                    String sid = p.optString("session_id", engine.getCurrentSessionId());
                    engine.setCurrentSessionId(sid);
                    return new JSONObject()
                            .put("session_id", sid)
                            .put("messages", engine.db().recentChatForSession(sid, 60));
                }
                case "chat_clear": {
                    String sid = p.optString("session_id", engine.getCurrentSessionId());
                    engine.db().clearChatSession(sid);
                    return new JSONObject().put("ok", true);
                }
                case "chat_sessions":
                    return new JSONObject()
                            .put("current", engine.getCurrentSessionId())
                            .put("sessions", engine.db().listChatSessions());
                case "chat_session_new": {
                    String sid = engine.db().createChatSession(p.optString("title", "নতুন চ্যাট"));
                    engine.setCurrentSessionId(sid);
                    return new JSONObject().put("ok", true).put("session_id", sid);
                }
                case "chat_session_switch": {
                    String sid = p.optString("session_id", "default");
                    engine.setCurrentSessionId(sid);
                    return new JSONObject().put("ok", true).put("session_id", sid)
                            .put("messages", engine.db().recentChatForSession(sid, 60));
                }
                case "chat_session_delete": {
                    String sid = p.optString("session_id", "");
                    engine.db().deleteChatSession(sid);
                    if (sid.equals(engine.getCurrentSessionId())) engine.setCurrentSessionId("default");
                    return new JSONObject().put("ok", true).put("current", engine.getCurrentSessionId());
                }
                case "chat_search":
                    return new JSONObject().put("hits", engine.db().searchChat(p.optString("query", ""), 25));

                // Daily Recurring Routines
                case "routines":
                    return new JSONObject().put("routines", engine.db().listRoutines());
                case "routine_add": {
                    String rtitle = p.optString("title", "Routine");
                    int rhour = p.optInt("hour", 8);
                    int rmin = p.optInt("minute", 0);
                    String rtype = p.optString("action_type", "briefing");
                    long rid = engine.db().addRoutine(rtitle, rhour, rmin, rtype, true);
                    if (rid > 0) RoutineReceiver.schedule(MainActivity.this, rid, rtitle, rtype, rhour, rmin);
                    return new JSONObject().put("ok", rid > 0).put("id", rid);
                }
                case "routine_toggle": {
                    long rid = p.optLong("id");
                    boolean en = p.optBoolean("enabled", false);
                    engine.db().toggleRoutine(rid, en);
                    RoutineReceiver.rescheduleAll(MainActivity.this);
                    return new JSONObject().put("ok", true);
                }
                case "routine_delete": {
                    long rid = p.optLong("id");
                    engine.db().deleteRoutine(rid);
                    RoutineReceiver.cancel(MainActivity.this, rid);
                    return new JSONObject().put("ok", true);
                }

                // Location, Notifications & Media
                case "location_info":
                    return engine.phone().getLocationJson();
                case "notifications_recent":
                    return new JSONObject()
                            .put("enabled", UltronNotificationListener.isEnabled(MainActivity.this))
                            .put("items", UltronNotificationListener.getRecent(20));
                case "media_control":
                    return new JSONObject().put("ok", true)
                            .put("message", engine.phone().mediaControl(p.optString("op", "toggle")));

                // Phone control & telemetry
                case "device_telemetry":
                    return engine.phone().getDeviceTelemetry();
                case "phone_action": {
                    String kind = p.optString("kind", "");
                    String msg;
                    switch (kind) {
                        case "torch_on": msg = engine.phone().setFlashlight(true); break;
                        case "torch_off": msg = engine.phone().setFlashlight(false); break;
                        case "volume_set": msg = engine.phone().adjustVolume("set", p.optInt("value", 50)); break;
                        case "volume_mute": msg = engine.phone().adjustVolume("mute", 0); break;
                        case "brightness_set": msg = engine.phone().setBrightness(p.optInt("value", 60)); break;
                        case "ringer": msg = engine.phone().setRingerMode(p.optString("value", "normal")); break;
                        case "open_pkg": msg = engine.phone().openAppByPackage(p.optString("value", "")); break;
                        case "open_settings": msg = engine.phone().openSettingsPanel(p.optString("value", "settings")); break;
                        case "copy": msg = engine.phone().copyToClipboard(p.optString("value", "")); break;
                        case "share": msg = engine.phone().shareText(p.optString("value", "")); break;
                        default: msg = "Unknown phone action: " + kind;
                    }
                    engine.db().logAudit("phone:" + kind, "ok", "android", msg);
                    return new JSONObject().put("ok", true).put("message", msg)
                            .put("telemetry", engine.phone().getDeviceTelemetry());
                }
                case "apps_list":
                    return new JSONObject().put("apps", engine.phone().listInstalledApps(p.optString("filter", ""), 60));

                // Network tools
                case "net_audit": {
                    String out = NetworkTools.auditHost(p.optString("host", "example.com"));
                    engine.db().logAudit("net_audit", "ok", "android", p.optString("host"));
                    return new JSONObject().put("ok", true).put("output", out);
                }
                case "net_headers": {
                    String out = NetworkTools.checkSecurityHeaders(p.optString("url", "https://example.com"));
                    engine.db().logAudit("net_headers", "ok", "android", p.optString("url"));
                    return new JSONObject().put("ok", true).put("output", out);
                }
                case "net_local": {
                    String out = NetworkTools.probeLocalGateway(engine.phone().getLocalIp());
                    return new JSONObject().put("ok", true).put("output", out);
                }

                // Remote PC & Telegram
                case "pc_ping":
                    return engine.pingPc();
                case "tg_test":
                    return engine.tgTest();
                case "tg_send":
                    return engine.tgSend(p.optString("text", ""));
                case "tg_poll":
                    return engine.tgPoll();

                // Cerebro & Memories & Notes
                case "graph":
                    return engine.db().getGraph();
                case "node_add":
                    long nid = engine.db().upsertNode(p.optString("entity"), p.optString("node_type", "concept"),
                            p.optString("entity"), p.optString("info"));
                    return new JSONObject().put("ok", nid > 0).put("id", nid);
                case "link_add":
                    engine.db().linkEntities(p.optString("source"), p.optString("target"), p.optString("relation", "related_to"));
                    return new JSONObject().put("ok", true);
                case "graph_query":
                    return new JSONObject().put("results", engine.db().semanticQuery(p.optString("query"), 6));
                case "reminders":
                    return new JSONObject().put("reminders", engine.db().listReminders());
                case "set_ui_mode":
                    engine.setUiMode(p.optString("mode", "Assistant"));
                    return new JSONObject().put("ok", true);
                case "chat_image":
                    return engine.chatWithImage(p.optString("prompt", ""), p.optString("image_b64", ""));
                case "reminder_add": {
                    double mins = p.optDouble("minutes", 5);
                    String rmsg = p.optString("message");
                    long rid = engine.db().addReminder(rmsg, mins);
                    if (rid > 0) {
                        long when = System.currentTimeMillis() + (long) (Math.max(0.5, mins) * 60000.0);
                        ReminderReceiver.schedule(MainActivity.this, rid, rmsg, when);
                    }
                    return new JSONObject().put("ok", rid > 0).put("id", rid);
                }
                case "reminder_done": {
                    long rid = p.optLong("id");
                    engine.db().markReminderDone(rid);
                    ReminderReceiver.cancel(MainActivity.this, rid);
                    return new JSONObject().put("ok", true);
                }
                case "reminder_delete": {
                    long rid = p.optLong("id");
                    engine.db().deleteReminder(rid);
                    ReminderReceiver.cancel(MainActivity.this, rid);
                    return new JSONObject().put("ok", true);
                }
                case "memories":
                    return new JSONObject().put("memories", engine.db().listMemories(40));
                case "memory_add":
                    return new JSONObject().put("ok", engine.db().addMemory(p.optString("fact")) > 0);
                case "memory_delete":
                    engine.db().deleteMemory(p.optLong("id"));
                    return new JSONObject().put("ok", true);
                case "memory_clear":
                    engine.db().clearMemories();
                    return new JSONObject().put("ok", true);
                case "notes":
                    return new JSONObject().put("notes", engine.db().listNotes());
                case "note_add":
                    return new JSONObject().put("ok", engine.db().addNote(p.optString("title"), p.optString("body")) > 0);
                case "note_update":
                    engine.db().updateNote(p.optLong("id"), p.optString("title"), p.optString("body"));
                    return new JSONObject().put("ok", true);
                case "note_delete":
                    engine.db().deleteNote(p.optLong("id"));
                    return new JSONObject().put("ok", true);

                // Pilot
                case "pilot_state":
                    return engine.pilotState();
                case "pilot_plan":
                    return engine.planPilot(p.optString("goal"));
                case "pilot_stop":
                    vibrateShort(70);
                    return engine.stopPilot();

                // Security & Voice ID
                case "sec_test": {
                    String txt = p.optString("text", "");
                    SecurityShield.RedactResult rr = SecurityShield.redact(txt);
                    SecurityShield.ScanResult sr = SecurityShield.scanInjection(txt);
                    return new JSONObject()
                            .put("redacted", rr.text)
                            .put("redacted_types", new JSONArray(rr.types))
                            .put("injection", new JSONObject()
                                    .put("is_clean", sr.clean)
                                    .put("threat_level", sr.threatLevel)
                                    .put("findings", new JSONArray(sr.findings)));
                }
                case "owner_enable": {
                    String key = engine.enableOwnerLock(p.optString("pin", ""));
                    return new JSONObject().put("ok", true).put("locked", true).put("owner_key", key);
                }
                case "owner_disable": {
                    boolean ok = engine.disableOwnerLock(p.optString("owner_key", ""));
                    return new JSONObject().put("ok", ok).put("locked", engine.isOwnerLocked());
                }
                case "owner_device_auth":
                    runOnUiThread(MainActivity.this::launchDeviceAuth);
                    return new JSONObject().put("ok", true);
                case "voice_status":
                    return engine.voiceId().status();
                case "voice_enroll":
                    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                        runOnUiThread(() -> requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_AUDIO_PERM));
                        return new JSONObject().put("ok", false).put("error", "Grant RECORD_AUDIO permission and tap Enroll again.");
                    }
                    return engine.voiceId().enroll();
                case "voice_verify": {
                    JSONObject vr = engine.voiceId().verify();
                    if (vr.optBoolean("ok", false)) engine.markVoiceVerified();
                    return vr;
                }
                case "voice_clear":
                    engine.voiceId().clear();
                    return new JSONObject().put("ok", true).put("enrolled", false);

                case "audit":
                    return new JSONObject().put("entries", engine.db().listAudit(60));
                case "audit_clear":
                    engine.db().clearAudit();
                    return new JSONObject().put("ok", true);
                case "undo":
                    return new JSONObject().put("ok", true).put("message", engine.undoLast());
                case "undo_list":
                    return new JSONObject().put("history", engine.undoHistory());

                // Prometheus
                case "plugins":
                    return new JSONObject().put("plugins", engine.db().listPlugins());
                case "plugin_add": {
                    if (engine.isOwnerLocked() && !engine.verifyOwner(p.optString("owner_key", ""))) {
                        return new JSONObject().put("ok", false).put("message", "Owner lock active. Provide valid key.");
                    }
                    String pname = p.optString("name", "").trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]", "_");
                    if (pname.isEmpty()) return new JSONObject().put("ok", false).put("message", "Invalid tool name.");
                    String pdesc = p.optString("description", "Custom Android tool");
                    String preply = p.optString("template_reply", "[" + pname.toUpperCase(Locale.ROOT) + "] Executed: {query}");
                    engine.db().savePlugin(pname, pdesc, preply);
                    engine.db().logAudit("prometheus_evolve", "ok", "android", "Created tool " + pname);
                    return new JSONObject().put("ok", true).put("name", pname)
                            .put("message", "Tool '" + pname + "' active. Type '" + pname + " <input>' in chat.");
                }
                case "plugin_delete":
                    engine.db().deletePlugin(p.optLong("id"));
                    return new JSONObject().put("ok", true);

                // In-App Updater & APK Installer
                case "app_version":
                    return AppUpdater.currentVersion(MainActivity.this);
                case "update_check": {
                    String feed = p.optString("url", "");
                    if (feed.isEmpty()) feed = engine.getPublicConfig().optString("update_url", UpdateCheckReceiver.DEFAULT_FEED_URL);
                    return AppUpdater.checkForUpdate(MainActivity.this, feed);
                }
                case "update_test_notify": {
                    JSONObject ver = AppUpdater.currentVersion(MainActivity.this);
                    UpdateCheckReceiver.postUpdateNotification(MainActivity.this,
                            ver.optString("versionName", "3.6.0"),
                            "নতুন আপডেট পুশ নোটিফিকেশন সিস্টেম সঠিকভাবে কাজ করছে!");
                    return new JSONObject().put("ok", true);
                }
                case "update_download": {
                    String apkUrl = p.optString("apk_url", "");
                    String version = p.optString("version", "latest");
                    long size = p.optLong("size", 0);
                    String sha = p.optString("sha256", "");
                    return AppUpdater.downloadApk(MainActivity.this, apkUrl, version, size, sha, (pct, done, total) ->
                            runOnUiThread(() -> {
                                if (webView != null) {
                                    webView.evaluateJavascript(
                                            "window.onUpdateProgress && window.onUpdateProgress(" + pct + "," + done + "," + total + ")", null);
                                }
                            }));
                }
                case "update_download_install": {
                    String apkUrl = p.optString("apk_url", "");
                    String version = p.optString("version", "latest");
                    long size = p.optLong("size", 0);
                    String sha = p.optString("sha256", "");
                    JSONObject dl = AppUpdater.downloadApk(MainActivity.this, apkUrl, version, size, sha, (pct, done, total) ->
                            runOnUiThread(() -> {
                                if (webView != null) {
                                    webView.evaluateJavascript(
                                            "window.onUpdateProgress && window.onUpdateProgress(" + pct + "," + done + "," + total + ")", null);
                                }
                            }));
                    if (!dl.optBoolean("ok", false)) return dl;
                    String fn = dl.optString("file", AppUpdater.targetApkName(version));
                    JSONObject inst = AppUpdater.launchInstaller(MainActivity.this, fn);
                    if (inst.optBoolean("needs_permission", false)) pendingInstallApkFile = fn;
                    return new JSONObject()
                            .put("ok", inst.optBoolean("ok", false))
                            .put("needs_permission", inst.optBoolean("needs_permission", false))
                            .put("method", inst.optString("method", ""))
                            .put("error", inst.optString("error", ""))
                            .put("file", fn)
                            .put("bytes", dl.optLong("bytes", 0))
                            .put("sha256", dl.optString("sha256", ""));
                }
                case "update_install_file": {
                    String fn = p.optString("file", "ultron-update.apk");
                    JSONObject inst = AppUpdater.launchInstaller(MainActivity.this, fn);
                    if (inst.optBoolean("needs_permission", false)) pendingInstallApkFile = fn;
                    return inst;
                }

                // Config & Gemini 4 Brain / Worker Agents
                case "config_get":
                    return engine.getPublicConfig();
                case "config_save":
                    if (engine.isOwnerLocked() && !engine.verifyOwner(p.optString("owner_key", ""))) {
                        return new JSONObject().put("ok", false).put("error", "Owner lock active. Provide valid key.");
                    }
                    engine.saveConfig(p);
                    if (p.has(UpdateCheckReceiver.PREF_AUTO_NOTIFY)) {
                        UpdateCheckReceiver.scheduleIfEnabled(MainActivity.this);
                    }
                    return new JSONObject().put("ok", true).put("config", engine.getPublicConfig());
                default:
                    return new JSONObject().put("error", "Unknown action: " + action);
            }
        }
    }

    // ---------- In-App Live Camera Vision Overlay ----------
    private void toggleLiveCameraOverlay() {
        if (liveCamHelper != null && liveCamHelper.isActive()) {
            stopLiveCamera();
            runOnUiThread(() -> webView.evaluateJavascript(
                    "window.onNativeToast && window.onNativeToast('Live camera stopped')", null));
            return;
        }
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA_PERM);
            runOnUiThread(() -> webView.evaluateJavascript(
                    "window.onNativeToast && window.onNativeToast('Allow Camera permission first')", null));
            return;
        }
        if (liveCamCard == null) {
            liveCamCard = new FrameLayout(this);
            android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
            bg.setColor(0xFF0B0B11);
            bg.setCornerRadius(28f);
            bg.setStroke(2, 0xFFE11D48);
            liveCamCard.setBackground(bg);
            liveCamCard.setClipToOutline(true);

            liveCamTexture = new TextureView(this);
            liveCamCard.addView(liveCamTexture, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

            TextView closeBtn = new TextView(this);
            closeBtn.setText("✕");
            closeBtn.setTextColor(0xFFFFFFFF);
            closeBtn.setTextSize(14f);
            closeBtn.setGravity(Gravity.CENTER);
            android.graphics.drawable.GradientDrawable cbg = new android.graphics.drawable.GradientDrawable();
            cbg.setColor(0xB3000000);
            cbg.setShape(android.graphics.drawable.GradientDrawable.OVAL);
            closeBtn.setBackground(cbg);
            FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(72, 72, Gravity.TOP | Gravity.END);
            clp.setMargins(8, 8, 8, 8);
            closeBtn.setOnClickListener(v -> stopLiveCamera());
            liveCamCard.addView(closeBtn, clp);

            float d = getResources().getDisplayMetrics().density;
            FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
                    Math.round(126 * d), Math.round(168 * d), Gravity.TOP | Gravity.END);
            cardLp.setMargins(0, Math.round(78 * d), Math.round(16 * d), 0);
            rootContainer.addView(liveCamCard, cardLp);
        }
        liveCamCard.setVisibility(View.VISIBLE);
        liveCamHelper = new LiveCameraHelper(this, new LiveCameraHelper.FrameCallback() {
            @Override
            public void onFrame(String base64Jpeg) {
                engine.liveBrain().sendLiveVideoFrame(base64Jpeg);
            }
            @Override
            public void onError(String message) {
                runOnUiThread(() -> {
                    stopLiveCamera();
                    webView.evaluateJavascript("window.onNativeToast && window.onNativeToast(" + JSONObject.quote(message) + ")", null);
                });
            }
        });
        if (liveCamTexture.isAvailable()) {
            liveCamHelper.start(liveCamTexture);
        } else {
            liveCamTexture.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
                @Override public void onSurfaceTextureAvailable(android.graphics.SurfaceTexture st, int w, int h) {
                    if (liveCamHelper != null) liveCamHelper.start(liveCamTexture);
                }
                @Override public void onSurfaceTextureSizeChanged(android.graphics.SurfaceTexture st, int w, int h) {}
                @Override public boolean onSurfaceTextureDestroyed(android.graphics.SurfaceTexture st) { return true; }
                @Override public void onSurfaceTextureUpdated(android.graphics.SurfaceTexture st) {}
            });
        }
        runOnUiThread(() -> webView.evaluateJavascript(
                "window.onNativeToast && window.onNativeToast('Live camera active · streaming to Gemini 4 Live')", null));
    }

    private void stopLiveCamera() {
        if (liveCamHelper != null) {
            liveCamHelper.stop();
            liveCamHelper = null;
        }
        if (liveCamCard != null) {
            liveCamCard.setVisibility(View.GONE);
        }
    }

    // ---------- Built-in Sandboxed Obsidian In-App Browser ----------
    @SuppressLint("SetJavaScriptEnabled")
    private void showInAppBrowser(String rawUrl) {
        String url = (rawUrl == null || rawUrl.trim().isEmpty()) ? "https://duckduckgo.com" : rawUrl.trim();
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            try { url = "https://duckduckgo.com/?q=" + java.net.URLEncoder.encode(url, "UTF-8"); }
            catch (Exception ignored) { url = "https://duckduckgo.com"; }
        }
        final String startUrl = url;

        if (browserOverlay == null) {
            float d = getResources().getDisplayMetrics().density;
            browserOverlay = new LinearLayout(this);
            browserOverlay.setOrientation(LinearLayout.VERTICAL);
            browserOverlay.setBackgroundColor(0xFF060609);

            LinearLayout bar = new LinearLayout(this);
            bar.setOrientation(LinearLayout.HORIZONTAL);
            bar.setGravity(Gravity.CENTER_VERTICAL);
            bar.setBackgroundColor(0xFF101017);
            int padH = Math.round(10 * d);
            int padTop = Math.round(34 * d);
            bar.setPadding(padH, padTop, padH, Math.round(10 * d));

            bar.addView(makeBrowserBtn("←", v -> {
                if (browserWebView != null && browserWebView.canGoBack()) browserWebView.goBack();
            }, d));

            browserTitleView = new TextView(this);
            browserTitleView.setTextColor(0xFFFFFFFF);
            browserTitleView.setTextSize(13f);
            browserTitleView.setSingleLine(true);
            browserTitleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            tlp.setMargins(Math.round(8 * d), 0, Math.round(8 * d), 0);
            bar.addView(browserTitleView, tlp);

            bar.addView(makeBrowserBtn("↻", v -> {
                if (browserWebView != null) browserWebView.reload();
            }, d));
            bar.addView(makeBrowserBtn("↗", v -> {
                if (browserWebView != null && browserWebView.getUrl() != null) {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(browserWebView.getUrl())));
                    } catch (Exception ignored) {}
                }
            }, d));
            bar.addView(makeBrowserBtn("✕", v -> closeInAppBrowser(), d));

            browserWebView = new WebView(this);
            browserWebView.setBackgroundColor(0xFF060609);
            WebSettings bs = browserWebView.getSettings();
            bs.setJavaScriptEnabled(true);
            bs.setDomStorageEnabled(true);
            bs.setAllowFileAccess(false);
            bs.setAllowContentAccess(false);
            bs.setSupportZoom(true);
            bs.setBuiltInZoomControls(true);
            bs.setDisplayZoomControls(false);
            browserWebView.setWebViewClient(new WebViewClient() {
                @Override
                public boolean shouldOverrideUrlLoading(WebView view, android.webkit.WebResourceRequest req) {
                    String u = req.getUrl().toString();
                    return !(u.startsWith("http://") || u.startsWith("https://"));
                }
                @Override
                public void onPageFinished(WebView view, String loaded) {
                    if (browserTitleView != null) {
                        String t = view.getTitle();
                        browserTitleView.setText((t == null || t.isEmpty()) ? loaded : t);
                    }
                }
            });

            browserOverlay.addView(bar, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            browserOverlay.addView(browserWebView, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
            rootContainer.addView(browserOverlay, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }

        browserTitleView.setText(startUrl);
        browserOverlay.setVisibility(View.VISIBLE);
        browserWebView.loadUrl(startUrl);
    }

    private TextView makeBrowserBtn(String label, View.OnClickListener onClick, float d) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(0xFFFFFFFF);
        tv.setTextSize(16f);
        tv.setGravity(Gravity.CENTER);
        int sz = Math.round(36 * d);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(sz, sz);
        tv.setLayoutParams(lp);
        tv.setOnClickListener(onClick);
        return tv;
    }

    private void closeInAppBrowser() {
        if (browserOverlay != null) browserOverlay.setVisibility(View.GONE);
        if (browserWebView != null) browserWebView.loadUrl("about:blank");
    }
}
