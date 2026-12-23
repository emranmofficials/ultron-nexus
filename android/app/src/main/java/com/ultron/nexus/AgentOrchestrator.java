package com.ultron.nexus;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * Specialized Worker Agents orchestrated ONLY by the Gemini 4 Live Main Brain:
 * 1) nvidia     -> NVIDIA Nemotron (reasoning, coding, architecture, planning)
 * 2) openrouter -> OpenRouter :free models (research, summarization, Bengali/English drafting)
 * 3) ollama     -> Local Ollama (private, offline, zero cloud egress)
 */
public final class AgentOrchestrator {

    public static final String AGENT_NVIDIA = "nvidia";
    public static final String AGENT_OPENROUTER = "openrouter";
    public static final String AGENT_OLLAMA = "ollama";

    public static final String DEFAULT_NVIDIA_MODEL = "nvidia/llama-3.1-nemotron-70b-instruct";
    public static final String DEFAULT_OPENROUTER_MODEL = "meta-llama/llama-3.3-70b-instruct:free";
    public static final String DEFAULT_OLLAMA_MODEL = "qwen3.5:2b";
    public static final String DEFAULT_OLLAMA_URL = "http://127.0.0.1:11434";

    private final SharedPreferences prefs;
    private final UltronDb db;
    private final Map<String, JSONObject> statusMap = new HashMap<>();

    public AgentOrchestrator(SharedPreferences prefs, UltronDb db) {
        this.prefs = prefs;
        this.db = db;
        initAgentState(AGENT_NVIDIA, "NVIDIA Nemotron Agent", "Coding, reasoning & planning");
        initAgentState(AGENT_OPENROUTER, "OpenRouter Free Agent", "Research, summaries & writing");
        initAgentState(AGENT_OLLAMA, "Ollama Local Agent", "Private & offline tasks");
    }

    private void initAgentState(String id, String name, String role) {
        try {
            JSONObject o = new JSONObject()
                    .put("id", id)
                    .put("name", name)
                    .put("role", role)
                    .put("state", "idle")
                    .put("last_task", "")
                    .put("last_latency_ms", 0)
                    .put("calls", 0);
            statusMap.put(id, o);
        } catch (Exception ignored) {}
    }

    public JSONArray getAgentsStatus() {
        JSONArray arr = new JSONArray();
        synchronized (statusMap) {
            for (String id : new String[]{AGENT_NVIDIA, AGENT_OPENROUTER, AGENT_OLLAMA}) {
                try {
                    JSONObject src = statusMap.get(id);
                    JSONObject copy = new JSONObject(src.toString());
                    boolean configured = isConfigured(id);
                    copy.put("configured", configured);
                    copy.put("model", getModel(id));
                    if (!configured && !"working".equals(copy.optString("state"))) {
                        copy.put("state", "no_key");
                    }
                    arr.put(copy);
                } catch (Exception ignored) {}
            }
        }
        return arr;
    }

    public boolean isConfigured(String agentId) {
        switch (agentId) {
            case AGENT_NVIDIA: return !prefs.getString("nvidia_key", "").trim().isEmpty();
            case AGENT_OPENROUTER: return !prefs.getString("openrouter_key", "").trim().isEmpty();
            case AGENT_OLLAMA: return !prefs.getString("ollama_url", DEFAULT_OLLAMA_URL).trim().isEmpty();
            default: return false;
        }
    }

    public String getModel(String agentId) {
        switch (agentId) {
            case AGENT_NVIDIA: return prefs.getString("nvidia_model", DEFAULT_NVIDIA_MODEL);
            case AGENT_OPENROUTER: return prefs.getString("openrouter_model", DEFAULT_OPENROUTER_MODEL);
            case AGENT_OLLAMA: return prefs.getString("ollama_model", DEFAULT_OLLAMA_MODEL);
            default: return "";
        }
    }

    public JSONObject runAgent(String agentId, String task, String extraContext) {
        JSONObject out = new JSONObject();
        long t0 = System.currentTimeMillis();
        String id = agentId == null ? "" : agentId.trim().toLowerCase();
        String cleanTask = SecurityShield.redact(task == null ? "" : task.trim()).text;
        String cleanCtx = SecurityShield.redact(extraContext == null ? "" : extraContext.trim()).text;

        try {
            if (!statusMap.containsKey(id)) {
                return out.put("ok", false).put("agent", id).put("error", "Unknown agent: " + id);
            }
            if (cleanTask.isEmpty()) {
                return out.put("ok", false).put("agent", id).put("error", "Task is empty.");
            }
            // Security check on delegated task
            SecurityShield.ScanResult sr = SecurityShield.scanInjection(cleanTask);
            if (!sr.clean) {
                db.logAudit("agent:" + id, "blocked", "shield", "Injection blocked in task");
                return out.put("ok", false).put("agent", id).put("error", "Blocked by Security Shield: " + sr.findings);
            }

            updateState(id, "working", cleanTask, 0, false);

            String sysPrompt;
            String reply;
            String model = getModel(id);

            if (AGENT_NVIDIA.equals(id)) {
                String key = prefs.getString("nvidia_key", "").trim();
                if (key.isEmpty()) {
                    throw new IllegalStateException("NVIDIA API key not configured in Config tab.");
                }
                sysPrompt = "You are the NVIDIA Nemotron Specialist Agent working under the Gemini 4 Live Main Brain of Ultron Nexus. "
                        + "Focus on precise coding, math, logic, debugging, and technical reasoning. Keep output concise and structured.";
                reply = callOpenAiCompat("https://integrate.api.nvidia.com/v1/chat/completions",
                        key, model, sysPrompt, buildUserMsg(cleanTask, cleanCtx), 25000);
            } else if (AGENT_OPENROUTER.equals(id)) {
                String key = prefs.getString("openrouter_key", "").trim();
                if (key.isEmpty()) {
                    throw new IllegalStateException("OpenRouter API key not configured. Use web_browse(op='research') directly instead.");
                }
                sysPrompt = "You are the OpenRouter Free Specialist Agent working under the Gemini 4 Live Main Brain of Ultron Nexus. "
                        + "Focus on research synthesis, summarization, comparison, and clear Bengali/English writing. Be concise.";
                reply = callOpenAiCompat("https://openrouter.ai/api/v1/chat/completions",
                        key, model, sysPrompt, buildUserMsg(cleanTask, cleanCtx), 25000);
            } else {
                String baseUrl = prefs.getString("ollama_url", DEFAULT_OLLAMA_URL).trim().replaceAll("/+$", "");
                if (baseUrl.isEmpty()) {
                    throw new IllegalStateException("Ollama URL not configured in Config tab.");
                }
                sysPrompt = "You are the Ollama Local Specialist Agent working privately on-device/LAN under the Gemini 4 Live Main Brain of Ultron Nexus. "
                        + "Provide concise, privacy-safe answers.";
                JSONObject payload = new JSONObject()
                        .put("model", model)
                        .put("stream", false)
                        .put("messages", new JSONArray()
                                .put(new JSONObject().put("role", "system").put("content", sysPrompt))
                                .put(new JSONObject().put("role", "user").put("content", buildUserMsg(cleanTask, cleanCtx))));
                String resp = postJson(baseUrl + "/api/chat", payload.toString(), null, 18000);
                JSONObject j = new JSONObject(resp);
                if (!j.has("message")) {
                    throw new IllegalStateException("Ollama error: " + resp.substring(0, Math.min(200, resp.length())));
                }
                reply = j.getJSONObject("message").getString("content").trim();
            }

            long ms = System.currentTimeMillis() - t0;
            updateState(id, "ready", cleanTask, ms, true);
            db.logAudit("agent:" + id, "ok", "orchestrator", model + " (" + ms + "ms): " + cleanTask);
            return out.put("ok", true)
                    .put("agent", id)
                    .put("model", model)
                    .put("latency_ms", ms)
                    .put("reply", reply);
        } catch (Exception e) {
            long ms = System.currentTimeMillis() - t0;
            String err = e.getMessage() == null ? e.toString() : e.getMessage();
            updateState(id, "error", cleanTask, ms, false);
            db.logAudit("agent:" + id, "error", "orchestrator", err);
            try {
                return out.put("ok", false).put("agent", id).put("latency_ms", ms).put("error", err);
            } catch (Exception ignored) {
                return out;
            }
        }
    }

    private void updateState(String id, String state, String task, long ms, boolean incCalls) {
        synchronized (statusMap) {
            JSONObject o = statusMap.get(id);
            if (o == null) return;
            try {
                o.put("state", state);
                o.put("last_task", task.length() > 90 ? task.substring(0, 90) + "..." : task);
                if (ms > 0) o.put("last_latency_ms", ms);
                if (incCalls) o.put("calls", o.optInt("calls", 0) + 1);
            } catch (Exception ignored) {}
        }
    }

    private String buildUserMsg(String task, String ctx) {
        return ctx.isEmpty() ? task : ("Context:\n" + ctx + "\n\nTask:\n" + task);
    }

    private String callOpenAiCompat(String url, String key, String model, String sys, String userText, int timeoutMs) throws Exception {
        JSONObject payload = new JSONObject()
                .put("model", model)
                .put("messages", new JSONArray()
                        .put(new JSONObject().put("role", "system").put("content", sys))
                        .put(new JSONObject().put("role", "user").put("content", userText)));
        String resp = postJson(url, payload.toString(), "Bearer " + key, timeoutMs);
        JSONObject j = new JSONObject(resp);
        if (j.has("error")) {
            throw new IllegalStateException(j.getJSONObject("error").optString("message", j.optString("error")));
        }
        return j.getJSONArray("choices").getJSONObject(0)
                .getJSONObject("message").getString("content").trim();
    }

    private String postJson(String urlStr, String body, String authHeader, int timeoutMs) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json");
        conn.setRequestProperty("HTTP-Referer", "https://ultron-nexus.local");
        conn.setRequestProperty("X-Title", "Ultron Nexus Android");
        if (authHeader != null && !authHeader.isEmpty()) {
            conn.setRequestProperty("Authorization", authHeader);
        }
        conn.setConnectTimeout(timeoutMs);
        conn.setReadTimeout(timeoutMs);
        try (OutputStream os = conn.getOutputStream()) {
            os.write(body.getBytes(StandardCharsets.UTF_8));
        }
        try {
            InputStream is = conn.getResponseCode() < 400 ? conn.getInputStream() : conn.getErrorStream();
            if (is == null) return "";
            try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
                return sb.toString();
            }
        } finally {
            conn.disconnect();
        }
    }
}
