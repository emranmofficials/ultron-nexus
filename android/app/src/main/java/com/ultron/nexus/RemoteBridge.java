package com.ultron.nexus;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Remote Bridge connecting Android Ultron Nexus to:
 * 1) OpenUltron / Ultron-main PC companion servers
 * 2) Telegram Bot API (pure stdlib HttpURLConnection, whitelisted chat ID)
 */
public final class RemoteBridge {

    private RemoteBridge() {}

    public static JSONObject pingPcServer(String baseUrl) {
        JSONObject out = new JSONObject();
        String url = normalizeUrl(baseUrl);
        if (url.isEmpty()) {
            try { return out.put("ok", false).put("error", "PC Server URL is empty."); }
            catch (Exception e) { return out; }
        }
        String[] endpoints = {"/health", "/api/overview", "/api/status", "/"};
        for (String ep : endpoints) {
            long t0 = System.currentTimeMillis();
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(url + ep).openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(3500);
                conn.setReadTimeout(3500);
                int code = conn.getResponseCode();
                if (code >= 200 && code < 400) {
                    String body = readStream(conn.getInputStream());
                    if (body.length() > 260) body = body.substring(0, 260);
                    return out.put("ok", true)
                            .put("endpoint", url + ep)
                            .put("status", code)
                            .put("latency_ms", System.currentTimeMillis() - t0)
                            .put("preview", body);
                }
            } catch (Exception ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        try {
            return out.put("ok", false).put("error", "Could not reach PC server at " + url);
        } catch (Exception e) {
            return out;
        }
    }

    public static JSONObject sendPcChat(String baseUrl, String message) {
        JSONObject out = new JSONObject();
        String url = normalizeUrl(baseUrl);
        if (url.isEmpty()) {
            try { return out.put("ok", false).put("error", "Configure PC Server URL in Settings."); }
            catch (Exception e) { return out; }
        }
        String safe = SecurityShield.redact(message).text;
        // Try Ultron-Nexus web API first (/api/chat), then OpenAI-compat (/v1/chat/completions)
        try {
            JSONObject p1 = new JSONObject().put("message", safe);
            String r1 = postJson(url + "/api/chat", p1.toString(), null, 12000);
            JSONObject j1 = new JSONObject(r1);
            String reply = j1.optString("reply", "");
            if (!reply.isEmpty()) {
                return out.put("ok", true).put("reply", reply).put("source", "pc-nexus");
            }
        } catch (Exception ignored) {}

        try {
            JSONObject p2 = new JSONObject()
                    .put("model", "ultron-free")
                    .put("messages", new JSONArray()
                            .put(new JSONObject().put("role", "user").put("content", safe)));
            String r2 = postJson(url + "/v1/chat/completions", p2.toString(), null, 15000);
            JSONObject j2 = new JSONObject(r2);
            String reply = j2.getJSONArray("choices").getJSONObject(0)
                    .getJSONObject("message").getString("content");
            return out.put("ok", true).put("reply", reply).put("source", "openultron-pc");
        } catch (Exception e) {
            try { return out.put("ok", false).put("error", "PC chat failed: " + e.getMessage()); }
            catch (Exception ignored) { return out; }
        }
    }

    public static JSONObject telegramGetMe(String token) {
        JSONObject out = new JSONObject();
        if (token == null || token.trim().isEmpty()) {
            try { return out.put("ok", false).put("error", "Telegram Bot Token not set."); }
            catch (Exception e) { return out; }
        }
        try {
            String resp = get("https://api.telegram.org/bot" + token.trim() + "/getMe", 6000);
            JSONObject j = new JSONObject(resp);
            if (j.optBoolean("ok")) {
                JSONObject res = j.getJSONObject("result");
                return out.put("ok", true)
                        .put("username", res.optString("username"))
                        .put("first_name", res.optString("first_name"));
            }
            return out.put("ok", false).put("error", j.optString("description", "Failed"));
        } catch (Exception e) {
            try { return out.put("ok", false).put("error", e.getMessage()); }
            catch (Exception ignored) { return out; }
        }
    }

    public static JSONObject telegramSend(String token, String chatId, String text) {
        JSONObject out = new JSONObject();
        if (token == null || token.trim().isEmpty() || chatId == null || chatId.trim().isEmpty()) {
            try { return out.put("ok", false).put("error", "Set Telegram token & allowed chat ID in Settings."); }
            catch (Exception e) { return out; }
        }
        String safeText = SecurityShield.redact(text).text;
        try {
            JSONObject payload = new JSONObject()
                    .put("chat_id", chatId.trim())
                    .put("text", safeText);
            String resp = postJson("https://api.telegram.org/bot" + token.trim() + "/sendMessage",
                    payload.toString(), null, 8000);
            JSONObject j = new JSONObject(resp);
            return out.put("ok", j.optBoolean("ok")).put("description", j.optString("description", "sent"));
        } catch (Exception e) {
            try { return out.put("ok", false).put("error", e.getMessage()); }
            catch (Exception ignored) { return out; }
        }
    }

    public static JSONObject telegramPoll(String token, String allowedChatId, long offset) {
        JSONObject out = new JSONObject();
        if (token == null || token.trim().isEmpty()) {
            try { return out.put("ok", false).put("error", "Telegram token not set."); }
            catch (Exception e) { return out; }
        }
        try {
            String url = "https://api.telegram.org/bot" + token.trim() + "/getUpdates?timeout=1&limit=10";
            if (offset > 0) url += "&offset=" + offset;
            String resp = get(url, 6000);
            JSONObject j = new JSONObject(resp);
            JSONArray msgs = new JSONArray();
            long nextOffset = offset;
            if (j.optBoolean("ok")) {
                JSONArray res = j.optJSONArray("result");
                if (res != null) {
                    for (int i = 0; i < res.length(); i++) {
                        JSONObject upd = res.getJSONObject(i);
                        long uid = upd.optLong("update_id");
                        if (uid + 1 > nextOffset) nextOffset = uid + 1;
                        JSONObject m = upd.optJSONObject("message");
                        if (m == null) continue;
                        String cid = String.valueOf(m.optJSONObject("chat") != null
                                ? m.getJSONObject("chat").optLong("id") : 0);
                        boolean allowed = allowedChatId == null || allowedChatId.trim().isEmpty()
                                || allowedChatId.trim().equals(cid);
                        JSONObject item = new JSONObject();
                        item.put("chat_id", cid);
                        item.put("allowed", allowed);
                        item.put("text", SecurityShield.redact(m.optString("text", "")).text);
                        msgs.put(item);
                    }
                }
            }
            return out.put("ok", j.optBoolean("ok")).put("messages", msgs).put("next_offset", nextOffset);
        } catch (Exception e) {
            try { return out.put("ok", false).put("error", e.getMessage()); }
            catch (Exception ignored) { return out; }
        }
    }

    private static String normalizeUrl(String raw) {
        if (raw == null) return "";
        String u = raw.trim().replaceAll("/+$", "");
        if (u.isEmpty()) return "";
        if (!u.startsWith("http://") && !u.startsWith("https://")) u = "http://" + u;
        return u;
    }

    private static String get(String urlStr, int timeoutMs) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(timeoutMs);
        conn.setReadTimeout(timeoutMs);
        try {
            InputStream is = conn.getResponseCode() < 400 ? conn.getInputStream() : conn.getErrorStream();
            return readStream(is);
        } finally {
            conn.disconnect();
        }
    }

    private static String postJson(String urlStr, String body, String auth, int timeoutMs) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json");
        if (auth != null && !auth.isEmpty()) conn.setRequestProperty("Authorization", auth);
        conn.setConnectTimeout(timeoutMs);
        conn.setReadTimeout(timeoutMs);
        try (OutputStream os = conn.getOutputStream()) {
            os.write(body.getBytes(StandardCharsets.UTF_8));
        }
        try {
            InputStream is = conn.getResponseCode() < 400 ? conn.getInputStream() : conn.getErrorStream();
            return readStream(is);
        } finally {
            conn.disconnect();
        }
    }

    private static String readStream(InputStream is) throws Exception {
        if (is == null) return "";
        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
            return sb.toString();
        }
    }
}
