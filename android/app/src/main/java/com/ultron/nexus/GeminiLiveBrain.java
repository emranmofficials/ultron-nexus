package com.ultron.nexus;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.NoiseSuppressor;
import android.os.Build;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Gemini 4 Live (gemini-4-live) Main Brain client over the official BidiGenerateContent WebSocket.
 * - Real-time bidirectional voice (16kHz PCM in / 24kHz PCM out) + live transcription
 * - Fast single-turn text requests over Gemini 4 Live WebSocket
 * - Asynchronous NON_BLOCKING function calling delegating to:
 *     * nvidia_agent     (NVIDIA Nemotron)
 *     * openrouter_agent (OpenRouter :free models)
 *     * ollama_agent     (Ollama local/offline)
 *     * phone_action     (Android controls)
 *     * cerebro_memory   (Knowledge graph RAG)
 *     * network_audit    (Read-only security audit)
 */
public final class GeminiLiveBrain {
    public static final String DEFAULT_MODEL = "gemini-4-live";
    private static final String WS_BASE =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=";
    private static final int IN_RATE = 16000;
    private static final int OUT_RATE = 24000;

    public interface LiveCallback {
        void onState(String state, String note);
        void onUserTranscript(String text);
        void onModelText(String text);
        void onAgentEvent(String agentId, String task, String status);
        void onSpeaking(boolean speaking);
        void onError(String error);
    }

    public interface ToolHandler {
        JSONObject execute(String name, JSONObject args);
    }

    public interface StreamListener {
        void onChunk(String text);
    }

    private volatile StreamListener streamListener;

    public void setStreamListener(StreamListener listener) {
        this.streamListener = listener;
    }

    private final Context appContext;
    private final SharedPreferences prefs;
    private final ToolHandler toolHandler;
    private final ExecutorService toolPool = Executors.newCachedThreadPool();

    private MiniWebSocket liveWs;
    private LiveCallback liveCb;
    private final AtomicBoolean liveActive = new AtomicBoolean(false);
    private final AtomicBoolean micStreaming = new AtomicBoolean(false);
    private final AtomicBoolean outputMuted = new AtomicBoolean(false);
    private final Object micLock = new Object();
    private AudioRecord audioIn;
    private AcousticEchoCanceler aec;
    private NoiseSuppressor ns;
    private AudioTrack audioOut;
    private AudioManager audioManager;
    private AudioFocusRequest focusRequest;
    private final LinkedBlockingQueue<byte[]> audioQueue = new LinkedBlockingQueue<>();
    private final AtomicBoolean speakerRunning = new AtomicBoolean(false);
    private Thread speakerThread;
    private final StringBuilder outTranscriptBuf = new StringBuilder();
    private final StringBuilder inTranscriptBuf = new StringBuilder();

    public GeminiLiveBrain(Context ctx, SharedPreferences prefs, ToolHandler toolHandler) {
        this.appContext = ctx != null ? ctx.getApplicationContext() : null;
        this.prefs = prefs;
        this.toolHandler = toolHandler;
        if (this.appContext != null) {
            this.audioManager = (AudioManager) this.appContext.getSystemService(Context.AUDIO_SERVICE);
        }
    }

    public void setOutputMuted(boolean muted) {
        outputMuted.set(muted);
        if (muted) clearAudioOut();
    }

    public boolean isOutputMuted() {
        return outputMuted.get();
    }

    public boolean isLiveActive() {
        return liveActive.get();
    }

    public String getModel() {
        String m = prefs.getString("gemini_live_model", DEFAULT_MODEL).trim();
        return m.isEmpty() ? DEFAULT_MODEL : m;
    }

    public boolean hasApiKey() {
        return !prefs.getString("gemini_key", "").trim().isEmpty();
    }

    // ---------- Build shared setup payload for gemini-4-live ----------
    private JSONObject buildSetupPayload(String sysInstruction, boolean audioMode) throws Exception {
        String model = getModel();
        if (!model.startsWith("models/")) model = "models/" + model;

        String thinkingLevel = prefs.getString("gemini_thinking_level", "LOW").toUpperCase();
        String voiceName = prefs.getString("gemini_voice", "Charon").trim();
        if (voiceName.isEmpty()) voiceName = "Charon";

        JSONObject genCfg = new JSONObject();
        if (audioMode) {
            genCfg.put("responseModalities", new JSONArray().put("AUDIO"));
            genCfg.put("speechConfig", new JSONObject()
                    .put("voiceConfig", new JSONObject()
                            .put("prebuiltVoiceConfig", new JSONObject().put("voiceName", voiceName))));
        } else {
            genCfg.put("responseModalities", new JSONArray().put("TEXT"));
        }
        if (!"MINIMAL".equals(thinkingLevel) && !thinkingLevel.isEmpty()) {
            genCfg.put("thinkingConfig", new JSONObject().put("thinkingLevel", thinkingLevel));
        }

        JSONObject setup = new JSONObject()
                .put("model", model)
                .put("generationConfig", genCfg)
                .put("systemInstruction", new JSONObject()
                        .put("parts", new JSONArray().put(new JSONObject().put("text", sysInstruction))))
                .put("tools", new JSONArray().put(new JSONObject()
                        .put("functionDeclarations", buildToolDeclarations())));

        if (audioMode) {
            setup.put("inputAudioTranscription", new JSONObject());
            setup.put("outputAudioTranscription", new JSONObject());
        }
        return new JSONObject().put("setup", setup);
    }

    private JSONArray buildToolDeclarations() throws Exception {
        JSONArray decls = new JSONArray();

        decls.put(new JSONObject()
                .put("name", "nvidia_agent")
                .put("behavior", "NON_BLOCKING")
                .put("description", "Delegate coding, debugging, math, architecture, or deep technical reasoning tasks to the NVIDIA Nemotron specialist agent.")
                .put("parameters", new JSONObject()
                        .put("type", "OBJECT")
                        .put("properties", new JSONObject()
                                .put("task", new JSONObject().put("type", "STRING").put("description", "Clear task description for NVIDIA Nemotron"))
                                .put("context", new JSONObject().put("type", "STRING").put("description", "Optional extra context")))
                        .put("required", new JSONArray().put("task"))));

        decls.put(new JSONObject()
                .put("name", "openrouter_agent")
                .put("behavior", "NON_BLOCKING")
                .put("description", "Delegate research synthesis, summarization, comparison, translation, or writing tasks to the OpenRouter free model specialist agent.")
                .put("parameters", new JSONObject()
                        .put("type", "OBJECT")
                        .put("properties", new JSONObject()
                                .put("task", new JSONObject().put("type", "STRING").put("description", "Clear task description for OpenRouter agent"))
                                .put("context", new JSONObject().put("type", "STRING").put("description", "Optional extra context")))
                        .put("required", new JSONArray().put("task"))));

        decls.put(new JSONObject()
                .put("name", "ollama_agent")
                .put("behavior", "NON_BLOCKING")
                .put("description", "Delegate private, sensitive, or local/offline tasks to the Ollama local specialist agent so data stays on-device/LAN.")
                .put("parameters", new JSONObject()
                        .put("type", "OBJECT")
                        .put("properties", new JSONObject()
                                .put("task", new JSONObject().put("type", "STRING").put("description", "Task for local Ollama agent"))
                                .put("context", new JSONObject().put("type", "STRING").put("description", "Optional extra context")))
                        .put("required", new JSONArray().put("task"))));

        decls.put(new JSONObject()
                .put("name", "phone_action")
                .put("behavior", "NON_BLOCKING")
                .put("description", "Control the Android phone safely: torch_on, torch_off, volume_set, volume_mute, brightness_set, ringer_vibrate, ringer_silent, ringer_normal, media_play, media_pause, media_toggle, media_next, media_prev, open_app, alarm, timer, dialer, sms_draft, youtube, maps, search, copy, share, settings_panel, status.")
                .put("parameters", new JSONObject()
                        .put("type", "OBJECT")
                        .put("properties", new JSONObject()
                                .put("action", new JSONObject().put("type", "STRING"))
                                .put("value", new JSONObject().put("type", "STRING")))
                        .put("required", new JSONArray().put("action"))));

        decls.put(new JSONObject()
                .put("name", "pilot_control")
                .put("behavior", "NON_BLOCKING")
                .put("description", "Hands-free Android screen Pilot (requires Accessibility enabled): read_screen, tap, scroll_down, scroll_up, back, home, recents, notifications. Never touches password fields.")
                .put("parameters", new JSONObject()
                        .put("type", "OBJECT")
                        .put("properties", new JSONObject()
                                .put("op", new JSONObject().put("type", "STRING").put("description", "read_screen | tap | scroll_down | scroll_up | back | home | recents | notifications"))
                                .put("target", new JSONObject().put("type", "STRING").put("description", "Button label for tap")))
                        .put("required", new JSONArray().put("op"))));

        decls.put(new JSONObject()
                .put("name", "cerebro_memory")
                .put("behavior", "NON_BLOCKING")
                .put("description", "Manage local Cerebro Knowledge Graph, notes, reminders, and undo: remember, recall, link, add_note, add_reminder, list_reminders, undo.")
                .put("parameters", new JSONObject()
                        .put("type", "OBJECT")
                        .put("properties", new JSONObject()
                                .put("op", new JSONObject().put("type", "STRING"))
                                .put("entity", new JSONObject().put("type", "STRING"))
                                .put("info", new JSONObject().put("type", "STRING"))
                                .put("minutes", new JSONObject().put("type", "STRING")))
                        .put("required", new JSONArray().put("op"))));

        decls.put(new JSONObject()
                .put("name", "network_audit")
                .put("behavior", "NON_BLOCKING")
                .put("description", "Read-only network security diagnostics: audit_host, http_headers, or lan_probe.")
                .put("parameters", new JSONObject()
                        .put("type", "OBJECT")
                        .put("properties", new JSONObject()
                                .put("op", new JSONObject().put("type", "STRING").put("description", "audit_host | http_headers | lan_probe"))
                                .put("target", new JSONObject().put("type", "STRING")))
                        .put("required", new JSONArray().put("op"))));

        decls.put(new JSONObject()
                .put("name", "weather_report")
                .put("behavior", "NON_BLOCKING")
                .put("description", "Fetch current weather for a city (default Dhaka).")
                .put("parameters", new JSONObject()
                        .put("type", "OBJECT")
                        .put("properties", new JSONObject()
                                .put("city", new JSONObject().put("type", "STRING")))));

        decls.put(new JSONObject()
                .put("name", "telegram_bridge")
                .put("behavior", "NON_BLOCKING")
                .put("description", "Send a message to the owner's whitelisted Telegram chat or check recent updates (send | poll | status).")
                .put("parameters", new JSONObject()
                        .put("type", "OBJECT")
                        .put("properties", new JSONObject()
                                .put("op", new JSONObject().put("type", "STRING"))
                                .put("text", new JSONObject().put("type", "STRING")))
                        .put("required", new JSONArray().put("op"))));

        decls.put(new JSONObject()
                .put("name", "prometheus_tool")
                .put("behavior", "NON_BLOCKING")
                .put("description", "Create, list, or run custom user-defined instant tools (create | list | run).")
                .put("parameters", new JSONObject()
                        .put("type", "OBJECT")
                        .put("properties", new JSONObject()
                                .put("op", new JSONObject().put("type", "STRING"))
                                .put("name", new JSONObject().put("type", "STRING"))
                                .put("description", new JSONObject().put("type", "STRING"))
                                .put("template_reply", new JSONObject().put("type", "STRING"))
                                .put("query", new JSONObject().put("type", "STRING")))
                        .put("required", new JSONArray().put("op"))));

        decls.put(new JSONObject()
                .put("name", "smart_home")
                .put("behavior", "NON_BLOCKING")
                .put("description", "Control Home Assistant smart-home devices (list | on | off | toggle).")
                .put("parameters", new JSONObject()
                        .put("type", "OBJECT")
                        .put("properties", new JSONObject()
                                .put("op", new JSONObject().put("type", "STRING"))
                                .put("entity_id", new JSONObject().put("type", "STRING")))
                        .put("required", new JSONArray().put("op"))));

        decls.put(new JSONObject()
                .put("name", "git_sentinel")
                .put("behavior", "NON_BLOCKING")
                .put("description", "Read-only GitHub helper: repos, repo, commits, or issues (requires owner/name for repo/commits/issues).")
                .put("parameters", new JSONObject()
                        .put("type", "OBJECT")
                        .put("properties", new JSONObject()
                                .put("op", new JSONObject().put("type", "STRING"))
                                .put("repo", new JSONObject().put("type", "STRING")))
                        .put("required", new JSONArray().put("op"))));

        decls.put(new JSONObject()
                .put("name", "web_browse")
                .put("behavior", "NON_BLOCKING")
                .put("description", "Browse and research the live web: 'research' searches the web AND reads top 3 sources in parallel with citations (preferred for deep research!), 'search' returns search results, 'read' extracts text from a URL, 'open' opens a URL visually in the in-app browser.")
                .put("parameters", new JSONObject()
                        .put("type", "OBJECT")
                        .put("properties", new JSONObject()
                                .put("op", new JSONObject().put("type", "STRING").put("description", "research | search | read | open"))
                                .put("query", new JSONObject().put("type", "STRING").put("description", "Topic or search query when op=research or op=search"))
                                .put("url", new JSONObject().put("type", "STRING").put("description", "Public http/https URL when op=read or op=open")))
                        .put("required", new JSONArray().put("op"))));

        decls.put(new JSONObject()
                .put("name", "read_notifications")
                .put("behavior", "NON_BLOCKING")
                .put("description", "Read recent non-ongoing phone notifications (requires optional Notification Reader permission). Useful when user asks about new messages or alerts.")
                .put("parameters", new JSONObject()
                        .put("type", "OBJECT")
                        .put("properties", new JSONObject()
                                .put("limit", new JSONObject().put("type", "INTEGER").put("description", "Max items (1-20)")))));

        decls.put(new JSONObject()
                .put("name", "calculate")
                .put("behavior", "NON_BLOCKING")
                .put("description", "Evaluate a safe arithmetic expression accurately.")
                .put("parameters", new JSONObject()
                        .put("type", "OBJECT")
                        .put("properties", new JSONObject()
                                .put("expression", new JSONObject().put("type", "STRING")))
                        .put("required", new JSONArray().put("expression"))));

        return decls;
    }

    // ---------- Continuous Bidirectional Voice Session ----------
    public void startLiveSession(String sysInstruction, LiveCallback cb) {
        stopLiveSession();
        String key = prefs.getString("gemini_key", "").trim();
        if (key.isEmpty()) {
            cb.onError("Add your Gemini API key in Config tab to start Gemini 4 Live.");
            return;
        }
        this.liveCb = cb;
        liveActive.set(true);
        cb.onState("connecting", "Connecting to " + getModel() + "...");
        initAudioOut();

        liveWs = new MiniWebSocket(WS_BASE + key, new MiniWebSocket.Listener() {
            @Override
            public void onOpen() {
                try {
                    JSONObject setup = buildSetupPayload(sysInstruction, true);
                    liveWs.sendText(setup.toString());
                    cb.onState("setup", "Initializing Gemini 4 Live session...");
                } catch (Exception e) {
                    cb.onError("Setup failed: " + e.getMessage());
                    stopLiveSession();
                }
            }

            @Override
            public void onText(String message) {
                handleLiveServerMessage(message);
            }

            @Override
            public void onError(String error) {
                if (liveActive.get()) {
                    cb.onError("Live error: " + error);
                }
                stopLiveSession();
            }

            @Override
            public void onClose(int code, String reason) {
                boolean was = liveActive.getAndSet(false);
                stopMicStream();
                releaseAudioOut();
                if (was && liveCb != null) {
                    liveCb.onState("closed", reason.isEmpty() ? "Live session ended" : reason);
                    liveCb.onSpeaking(false);
                }
            }
        });
        liveWs.connect();
    }

    // ---------- Real-time Speech-to-Speech Translation (gemini-4-live-translate) ----------
    public void startTranslateSession(String targetLangCode, LiveCallback cb) {
        stopLiveSession();
        String key = prefs.getString("gemini_key", "").trim();
        if (key.isEmpty()) {
            cb.onError("Add your Gemini API key in Settings to use Live Translate.");
            return;
        }
        String code = (targetLangCode == null || targetLangCode.trim().isEmpty()) ? "en" : targetLangCode.trim();
        this.liveCb = cb;
        liveActive.set(true);
        cb.onState("connecting", "Starting Live Translate → " + code + "...");
        initAudioOut();

        liveWs = new MiniWebSocket(WS_BASE + key, new MiniWebSocket.Listener() {
            @Override
            public void onOpen() {
                try {
                    JSONObject setup = new JSONObject().put("setup", new JSONObject()
                            .put("model", "models/gemini-4-live-translate")
                            .put("generationConfig", new JSONObject()
                                    .put("responseModalities", new JSONArray().put("AUDIO"))
                                    .put("translationConfig", new JSONObject()
                                            .put("targetLanguageCode", code)
                                            .put("echoTargetLanguage", true)))
                            .put("inputAudioTranscription", new JSONObject())
                            .put("outputAudioTranscription", new JSONObject()));
                    liveWs.sendText(setup.toString());
                    cb.onState("setup", "Connecting translator...");
                } catch (Exception e) {
                    cb.onError("Translate setup failed: " + e.getMessage());
                    stopLiveSession();
                }
            }
            @Override public void onText(String message) { handleLiveServerMessage(message); }
            @Override public void onError(String error) {
                if (liveActive.get()) cb.onError("Translate error: " + error);
                stopLiveSession();
            }
            @Override public void onClose(int codeInt, String reason) {
                boolean was = liveActive.getAndSet(false);
                stopMicStream();
                releaseAudioOut();
                if (was && liveCb != null) {
                    liveCb.onState("closed", reason.isEmpty() ? "Translator stopped" : reason);
                    liveCb.onSpeaking(false);
                }
            }
        });
        liveWs.connect();
    }

    public void sendLiveVideoFrame(String base64Jpeg) {
        if (!liveActive.get() || liveWs == null || !liveWs.isOpen() || base64Jpeg == null || base64Jpeg.isEmpty()) return;
        try {
            JSONObject pkt = new JSONObject()
                    .put("realtimeInput", new JSONObject()
                            .put("video", new JSONObject()
                                    .put("data", base64Jpeg)
                                    .put("mimeType", "image/jpeg")));
            liveWs.sendText(pkt.toString());
        } catch (Exception ignored) {}
    }

    public void sendLiveText(String text) {
        if (!liveActive.get() || liveWs == null || !liveWs.isOpen()) return;
        try {
            String safe = SecurityShield.redact(text).text;
            JSONObject msg = new JSONObject()
                    .put("realtimeInput", new JSONObject().put("text", safe));
            liveWs.sendText(msg.toString());
        } catch (Exception ignored) {}
    }

    public void stopLiveSession() {
        liveActive.set(false);
        stopMicStream();
        if (liveWs != null) {
            liveWs.close();
            liveWs = null;
        }
        releaseAudioOut();
        if (liveCb != null) {
            liveCb.onSpeaking(false);
            liveCb.onState("idle", "Live voice OFF");
        }
    }

    private void handleLiveServerMessage(String raw) {
        try {
            JSONObject msg = new JSONObject(raw);

            if (msg.has("setupComplete")) {
                if (liveCb != null) liveCb.onState("live", "LIVE · " + getModel());
                startMicStream();
                return;
            }

            if (msg.has("toolCall")) {
                JSONArray calls = msg.getJSONObject("toolCall").optJSONArray("functionCalls");
                if (calls != null) {
                    for (int i = 0; i < calls.length(); i++) {
                        JSONObject fc = calls.getJSONObject(i);
                        final String callId = fc.optString("id", "");
                        final String name = fc.optString("name", "");
                        final JSONObject args = fc.optJSONObject("args") != null ? fc.getJSONObject("args") : new JSONObject();
                        if (liveCb != null && name.endsWith("_agent")) {
                            liveCb.onAgentEvent(name, args.optString("task", ""), "working");
                        }
                        toolPool.execute(() -> {
                            JSONObject result = toolHandler.execute(name, args);
                            if (liveCb != null && name.endsWith("_agent")) {
                                liveCb.onAgentEvent(name, args.optString("task", ""),
                                        result.optBoolean("ok", true) ? "done" : "error");
                            }
                            try {
                                JSONObject resp = new JSONObject()
                                        .put("toolResponse", new JSONObject()
                                                .put("functionResponses", new JSONArray()
                                                        .put(new JSONObject()
                                                                .put("id", callId)
                                                                .put("name", name)
                                                                .put("response", result))));
                                if (liveWs != null && liveWs.isOpen()) {
                                    liveWs.sendText(resp.toString());
                                }
                            } catch (Exception ignored) {}
                        });
                    }
                }
            }

            if (msg.has("serverContent")) {
                JSONObject sc = msg.getJSONObject("serverContent");
                if (sc.optBoolean("interrupted", false)) {
                    clearAudioOut();
                    if (liveCb != null) liveCb.onSpeaking(false);
                }

                JSONObject inTr = sc.optJSONObject("inputTranscription");
                if (inTr != null) {
                    String t = inTr.optString("text", "");
                    if (!t.isEmpty()) inTranscriptBuf.append(t);
                }
                JSONObject outTr = sc.optJSONObject("outputTranscription");
                if (outTr != null) {
                    String t = outTr.optString("text", "");
                    if (!t.isEmpty()) outTranscriptBuf.append(t);
                }

                JSONObject modelTurn = sc.optJSONObject("modelTurn");
                if (modelTurn != null) {
                    JSONArray parts = modelTurn.optJSONArray("parts");
                    if (parts != null) {
                        for (int i = 0; i < parts.length(); i++) {
                            JSONObject part = parts.getJSONObject(i);
                            if (part.has("inlineData")) {
                                JSONObject inData = part.getJSONObject("inlineData");
                                String b64 = inData.optString("data", "");
                                if (!b64.isEmpty() && !outputMuted.get()) {
                                    byte[] pcm = Base64.decode(b64, Base64.DEFAULT);
                                    if (liveCb != null) liveCb.onSpeaking(true);
                                    playPcm(pcm);
                                }
                            } else if (part.has("text")) {
                                String txt = part.optString("text", "");
                                if (!txt.isEmpty()) outTranscriptBuf.append(txt);
                            }
                        }
                    }
                }

                if (sc.optBoolean("turnComplete", false)) {
                    if (inTranscriptBuf.length() > 0 && liveCb != null) {
                        liveCb.onUserTranscript(inTranscriptBuf.toString().trim());
                    }
                    inTranscriptBuf.setLength(0);
                    if (outTranscriptBuf.length() > 0 && liveCb != null) {
                        liveCb.onModelText(outTranscriptBuf.toString().trim());
                    }
                    outTranscriptBuf.setLength(0);
                    if (liveCb != null) liveCb.onSpeaking(false);
                }
            }
        } catch (Exception e) {
            if (liveCb != null) liveCb.onError("Parse error: " + e.getMessage());
        }
    }

    // ---------- Single-turn Text (and optional Image) Query over Gemini 4 Live WebSocket ----------
    public JSONObject askLiveText(String sysInstruction, String userText) {
        return askLiveMultimodal(sysInstruction, userText, null);
    }

    public JSONObject askLiveWithImage(String sysInstruction, String userText, String base64Jpeg) {
        return askLiveMultimodal(sysInstruction, userText, base64Jpeg);
    }

    private JSONObject askLiveMultimodal(String sysInstruction, String userText, String base64Jpeg) {
        JSONObject out = new JSONObject();
        String key = prefs.getString("gemini_key", "").trim();
        if (key.isEmpty()) {
            try {
                return out.put("ok", false).put("needs_key", true)
                        .put("reply", "Gemini 4 Live (Main Brain) চালানোর জন্য Config ট্যাবে আপনার Gemini API Key যোগ করুন।\n"
                                + "সাব-এজেন্ট সরাসরি চালাতে লিখুন: @nvidia <প্রশ্ন>, @openrouter <প্রশ্ন>, অথবা @ollama <প্রশ্ন>।");
            } catch (Exception e) { return out; }
        }

        final StringBuilder answer = new StringBuilder();
        final StringBuilder errBuf = new StringBuilder();
        final JSONArray agentsUsed = new JSONArray();
        final java.util.concurrent.atomic.AtomicInteger pendingTools = new java.util.concurrent.atomic.AtomicInteger(0);
        final CountDownLatch done = new CountDownLatch(1);
        final MiniWebSocket[] ref = new MiniWebSocket[1];

        MiniWebSocket ws = new MiniWebSocket(WS_BASE + key, new MiniWebSocket.Listener() {
            @Override
            public void onOpen() {
                try {
                    ref[0].sendText(buildSetupPayload(sysInstruction, false).toString());
                } catch (Exception e) {
                    errBuf.append(e.getMessage());
                    done.countDown();
                }
            }

            @Override
            public void onText(String message) {
                try {
                    JSONObject msg = new JSONObject(message);
                    if (msg.has("setupComplete")) {
                        if (base64Jpeg != null && !base64Jpeg.isEmpty()) {
                            JSONObject imgPkt = new JSONObject()
                                    .put("realtimeInput", new JSONObject()
                                            .put("video", new JSONObject()
                                                    .put("data", base64Jpeg)
                                                    .put("mimeType", "image/jpeg")));
                            ref[0].sendText(imgPkt.toString());
                        }
                        String safe = SecurityShield.redact(userText).text;
                        JSONObject input = new JSONObject()
                                .put("realtimeInput", new JSONObject().put("text", safe));
                        ref[0].sendText(input.toString());
                        return;
                    }
                    if (msg.has("toolCall")) {
                        JSONArray calls = msg.getJSONObject("toolCall").optJSONArray("functionCalls");
                        if (calls != null) {
                            for (int i = 0; i < calls.length(); i++) {
                                JSONObject fc = calls.getJSONObject(i);
                                String cid = fc.optString("id", "");
                                String name = fc.optString("name", "");
                                JSONObject args = fc.optJSONObject("args") != null ? fc.getJSONObject("args") : new JSONObject();
                                agentsUsed.put(name);
                                pendingTools.incrementAndGet();
                                toolPool.execute(() -> {
                                    JSONObject r = toolHandler.execute(name, args);
                                    try {
                                        JSONObject tr = new JSONObject()
                                                .put("toolResponse", new JSONObject()
                                                        .put("functionResponses", new JSONArray()
                                                                .put(new JSONObject()
                                                                        .put("id", cid)
                                                                        .put("name", name)
                                                                        .put("response", r))));
                                        ref[0].sendText(tr.toString());
                                    } catch (Exception ignored) {
                                    } finally {
                                        pendingTools.decrementAndGet();
                                    }
                                });
                            }
                        }
                    }
                    if (msg.has("serverContent")) {
                        JSONObject sc = msg.getJSONObject("serverContent");
                        JSONObject mt = sc.optJSONObject("modelTurn");
                        if (mt != null && mt.has("parts")) {
                            JSONArray parts = mt.getJSONArray("parts");
                            for (int i = 0; i < parts.length(); i++) {
                                String t = parts.getJSONObject(i).optString("text", "");
                                if (!t.isEmpty()) {
                                    answer.append(t);
                                    StreamListener sl = streamListener;
                                    if (sl != null && base64Jpeg == null) sl.onChunk(t);
                                }
                            }
                        }
                        String interStatus = msg.optString("interactionStatus", "");
                        if (sc.optBoolean("turnComplete", false) && pendingTools.get() == 0) {
                            if (interStatus.isEmpty() || "IDLE".equals(interStatus)) {
                                if (answer.length() > 0) done.countDown();
                            }
                        }
                        if ("IDLE".equals(interStatus) && pendingTools.get() == 0 && answer.length() > 0) {
                            done.countDown();
                        }
                    }
                } catch (Exception e) {
                    errBuf.append(e.getMessage());
                    done.countDown();
                }
            }

            @Override
            public void onError(String error) {
                errBuf.append(error);
                done.countDown();
            }

            @Override
            public void onClose(int code, String reason) {
                if (answer.length() == 0 && errBuf.length() == 0 && !reason.isEmpty()) {
                    errBuf.append("Closed (").append(code).append("): ").append(reason);
                }
                done.countDown();
            }
        });
        ref[0] = ws;
        ws.connect();

        try {
            boolean ok = done.await(60, TimeUnit.SECONDS);
            ws.close();
            if (answer.length() > 0) {
                return out.put("ok", true)
                        .put("model", getModel())
                        .put("agents_used", agentsUsed)
                        .put("reply", answer.toString().trim());
            }
            if (!ok) {
                return out.put("ok", false).put("reply", "Gemini 4 Live response timed out. Check network/API key.");
            }
            return out.put("ok", false).put("reply", "Gemini 4 Live error: " + errBuf);
        } catch (Exception e) {
            ws.close();
            try { return out.put("ok", false).put("reply", "Gemini 4 Live error: " + e.getMessage()); }
            catch (Exception ignored) { return out; }
        }
    }

    // ---------- AudioRecord (16kHz PCM) & AudioTrack (24kHz PCM, Loudspeaker / Media Path) ----------
    @SuppressLint("MissingPermission")
    private void startMicStream() {
        if (micStreaming.getAndSet(true)) return;
        new Thread(() -> {
            int bufSize = Math.max(AudioRecord.getMinBufferSize(IN_RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), 3200);
            AudioRecord localRec;
            synchronized (micLock) {
                if (!liveActive.get() || !micStreaming.get()) return;
                try {
                    localRec = new AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, IN_RATE,
                            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufSize);
                    if (localRec.getState() != AudioRecord.STATE_INITIALIZED) {
                        localRec.release();
                        micStreaming.set(false);
                        if (liveCb != null) liveCb.onError("Mic init failed. Grant RECORD_AUDIO.");
                        return;
                    }
                    audioIn = localRec;
                    int sid = localRec.getAudioSessionId();
                    try {
                        if (AcousticEchoCanceler.isAvailable()) {
                            aec = AcousticEchoCanceler.create(sid);
                            if (aec != null) aec.setEnabled(true);
                        }
                    } catch (Throwable ignored) {}
                    try {
                        if (NoiseSuppressor.isAvailable()) {
                            ns = NoiseSuppressor.create(sid);
                            if (ns != null) ns.setEnabled(true);
                        }
                    } catch (Throwable ignored) {}
                    localRec.startRecording();
                } catch (Exception e) {
                    micStreaming.set(false);
                    if (liveCb != null && liveActive.get()) liveCb.onError("Mic error: " + e.getMessage());
                    return;
                }
            }
            try {
                byte[] chunk = new byte[3200]; // 100ms of 16kHz 16-bit mono PCM
                while (liveActive.get() && micStreaming.get() && liveWs != null && liveWs.isOpen()) {
                    int n;
                    synchronized (micLock) {
                        if (audioIn == null || !micStreaming.get()) break;
                        n = audioIn.read(chunk, 0, chunk.length);
                    }
                    if (n > 0) {
                        byte[] send = (n == chunk.length) ? chunk : java.util.Arrays.copyOf(chunk, n);
                        String b64 = Base64.encodeToString(send, Base64.NO_WRAP);
                        JSONObject pkt = new JSONObject()
                                .put("realtimeInput", new JSONObject()
                                        .put("audio", new JSONObject()
                                                .put("data", b64)
                                                .put("mimeType", "audio/pcm;rate=16000")));
                        liveWs.sendText(pkt.toString());
                    }
                }
                if (liveWs != null && liveWs.isOpen()) {
                    liveWs.sendText(new JSONObject().put("realtimeInput",
                            new JSONObject().put("audioStreamEnd", true)).toString());
                }
            } catch (Exception e) {
                if (liveCb != null && liveActive.get()) liveCb.onError("Mic error: " + e.getMessage());
            } finally {
                stopMicStream();
            }
        }, "GeminiLive-Mic").start();
    }

    private void stopMicStream() {
        micStreaming.set(false);
        synchronized (micLock) {
            if (aec != null) {
                try { aec.release(); } catch (Throwable ignored) {}
                aec = null;
            }
            if (ns != null) {
                try { ns.release(); } catch (Throwable ignored) {}
                ns = null;
            }
            if (audioIn != null) {
                try { audioIn.stop(); } catch (Exception ignored) {}
                try { audioIn.release(); } catch (Exception ignored) {}
                audioIn = null;
            }
        }
    }

    private void requestFocus() {
        if (audioManager == null) return;
        try {
            AudioAttributes attrs = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                        .setAudioAttributes(attrs)
                        .setAcceptsDelayedFocusGain(false)
                        .setOnAudioFocusChangeListener(focusChange -> {})
                        .build();
                audioManager.requestAudioFocus(focusRequest);
            } else {
                audioManager.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT);
            }
        } catch (Throwable ignored) {}
    }

    private void abandonFocus() {
        if (audioManager == null) return;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && focusRequest != null) {
                audioManager.abandonAudioFocusRequest(focusRequest);
                focusRequest = null;
            }
        } catch (Throwable ignored) {}
    }

    private synchronized void initAudioOut() {
        releaseAudioOut();
        requestFocus();
        int minBuf = AudioTrack.getMinBufferSize(OUT_RATE,
                AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
        // USAGE_MEDIA ensures crisp main LOUDSPEAKER output (never trapped in earpiece)
        // and automatically routes to Bluetooth / wired headsets when connected.
        audioOut = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build())
                .setAudioFormat(new AudioFormat.Builder()
                        .setSampleRate(OUT_RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build())
                .setBufferSizeInBytes(Math.max(minBuf * 3, 24576))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build();
        audioOut.play();

        audioQueue.clear();
        speakerRunning.set(true);
        final AudioTrack track = audioOut;
        speakerThread = new Thread(() -> {
            while (speakerRunning.get()) {
                try {
                    byte[] pcm = audioQueue.poll(120, TimeUnit.MILLISECONDS);
                    if (pcm == null || pcm.length == 0) continue;
                    if (outputMuted.get()) continue;
                    if (track.getPlayState() != AudioTrack.PLAYSTATE_PLAYING) {
                        track.play();
                    }
                    track.write(pcm, 0, pcm.length);
                } catch (InterruptedException ie) {
                    break;
                } catch (Throwable ignored) {}
            }
        }, "GeminiLive-Spk");
        speakerThread.start();
    }

    private void playPcm(byte[] pcm) {
        if (speakerRunning.get() && !outputMuted.get() && pcm != null && pcm.length > 0) {
            audioQueue.offer(pcm);
        }
    }

    private synchronized void clearAudioOut() {
        audioQueue.clear();
        if (audioOut != null) {
            try { audioOut.pause(); audioOut.flush(); audioOut.play(); } catch (Exception ignored) {}
        }
    }

    private synchronized void releaseAudioOut() {
        speakerRunning.set(false);
        audioQueue.clear();
        if (speakerThread != null) {
            speakerThread.interrupt();
            speakerThread = null;
        }
        if (audioOut != null) {
            try { audioOut.stop(); } catch (Exception ignored) {}
            try { audioOut.release(); } catch (Exception ignored) {}
            audioOut = null;
        }
        abandonFocus();
    }
}
