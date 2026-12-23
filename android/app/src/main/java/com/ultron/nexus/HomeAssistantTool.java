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
 * Project Genesis (IoT / Smart Home) client for Home Assistant REST API.
 * Zero external dependencies. Runs silently when Gemini 4 Live invokes smart_home.
 */
public final class HomeAssistantTool {
    private HomeAssistantTool() {}

    public static JSONObject execute(String baseUrl, String token, String op, String entityId) {
        JSONObject out = new JSONObject();
        try {
            String url = (baseUrl == null ? "" : baseUrl.trim()).replaceAll("/+$", "");
            String tok = token == null ? "" : token.trim();
            if (url.isEmpty() || tok.isEmpty()) {
                return out.put("ok", false).put("error",
                        "Home Assistant URL & token not set. Add them in Advanced Settings.");
            }
            if (!url.startsWith("http://") && !url.startsWith("https://")) url = "http://" + url;

            String action = (op == null ? "list" : op.trim().toLowerCase());
            if ("list".equals(action) || "states".equals(action)) {
                String resp = request(url + "/api/states", "GET", tok, null);
                JSONArray all = new JSONArray(resp);
                JSONArray summary = new JSONArray();
                for (int i = 0; i < all.length() && summary.length() < 25; i++) {
                    JSONObject e = all.getJSONObject(i);
                    String id = e.optString("entity_id", "");
                    if (id.startsWith("light.") || id.startsWith("switch.") || id.startsWith("fan.") || id.startsWith("scene.")) {
                        summary.put(new JSONObject()
                                .put("entity_id", id)
                                .put("state", e.optString("state"))
                                .put("name", e.optJSONObject("attributes") != null
                                        ? e.getJSONObject("attributes").optString("friendly_name", id) : id));
                    }
                }
                return out.put("ok", true).put("devices", summary);
            }

            if (entityId == null || entityId.trim().isEmpty()) {
                return out.put("ok", false).put("error", "Missing entity_id (e.g. light.bedroom).");
            }
            String eid = entityId.trim();
            String domain = eid.contains(".") ? eid.split("\\.")[0] : "homeassistant";
            String service = "on".equals(action) || "turn_on".equals(action) ? "turn_on"
                    : "off".equals(action) || "turn_off".equals(action) ? "turn_off"
                    : "toggle";
            String body = new JSONObject().put("entity_id", eid).toString();
            request(url + "/api/services/" + domain + "/" + service, "POST", tok, body);
            return out.put("ok", true).put("result", eid + " -> " + service);
        } catch (Exception e) {
            try { return out.put("ok", false).put("error", e.getMessage()); }
            catch (Exception ignored) { return out; }
        }
    }

    private static String request(String urlStr, String method, String token, String body) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod(method);
        conn.setRequestProperty("Authorization", "Bearer " + token);
        conn.setRequestProperty("Content-Type", "application/json");
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(6000);
        if (body != null) {
            conn.setDoOutput(true);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(body.getBytes(StandardCharsets.UTF_8));
            }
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
