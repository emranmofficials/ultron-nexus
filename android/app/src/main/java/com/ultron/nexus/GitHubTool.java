package com.ultron.nexus;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Git Sentinel (from Ultron-main) lightweight GitHub REST API client.
 * Read-only: lists repos, repo status, open issues, and latest commits.
 */
public final class GitHubTool {
    private GitHubTool() {}

    public static JSONObject execute(String token, String op, String repo) {
        JSONObject out = new JSONObject();
        try {
            String action = (op == null ? "repo" : op.trim().toLowerCase());
            if ("repos".equals(action) || "list".equals(action)) {
                if (token == null || token.trim().isEmpty()) {
                    return out.put("ok", false).put("error", "Add a GitHub token in Advanced Settings to list your repos.");
                }
                String body = get("https://api.github.com/user/repos?sort=updated&per_page=10", token);
                JSONArray arr = new JSONArray(body);
                JSONArray list = new JSONArray();
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject r = arr.getJSONObject(i);
                    list.put(new JSONObject()
                            .put("full_name", r.optString("full_name"))
                            .put("stars", r.optInt("stargazers_count"))
                            .put("open_issues", r.optInt("open_issues_count"))
                            .put("updated_at", r.optString("updated_at")));
                }
                return out.put("ok", true).put("repos", list);
            }

            if (repo == null || !repo.contains("/")) {
                return out.put("ok", false).put("error", "Provide repo as owner/name.");
            }
            String cleanRepo = repo.trim().replaceAll("^https?://github\\.com/", "").replaceAll("/+$", "");

            if ("commits".equals(action)) {
                String body = get("https://api.github.com/repos/" + cleanRepo + "/commits?per_page=5", token);
                JSONArray arr = new JSONArray(body);
                JSONArray commits = new JSONArray();
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject c = arr.getJSONObject(i);
                    JSONObject ci = c.optJSONObject("commit");
                    commits.put(new JSONObject()
                            .put("sha", c.optString("sha", "").substring(0, Math.min(7, c.optString("sha", "").length())))
                            .put("message", ci != null ? ci.optString("message", "").split("\n")[0] : ""));
                }
                return out.put("ok", true).put("repo", cleanRepo).put("commits", commits);
            }

            if ("issues".equals(action)) {
                String body = get("https://api.github.com/repos/" + cleanRepo + "/issues?state=open&per_page=6", token);
                JSONArray arr = new JSONArray(body);
                JSONArray issues = new JSONArray();
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject it = arr.getJSONObject(i);
                    issues.put(new JSONObject()
                            .put("number", it.optInt("number"))
                            .put("title", it.optString("title"))
                            .put("is_pr", it.has("pull_request")));
                }
                return out.put("ok", true).put("repo", cleanRepo).put("issues", issues);
            }

            String body = get("https://api.github.com/repos/" + cleanRepo, token);
            JSONObject r = new JSONObject(body);
            return out.put("ok", true)
                    .put("full_name", r.optString("full_name"))
                    .put("description", r.optString("description"))
                    .put("stars", r.optInt("stargazers_count"))
                    .put("forks", r.optInt("forks_count"))
                    .put("open_issues", r.optInt("open_issues_count"))
                    .put("default_branch", r.optString("default_branch"));
        } catch (Exception e) {
            try { return out.put("ok", false).put("error", e.getMessage()); }
            catch (Exception ignored) { return out; }
        }
    }

    private static String get(String urlStr, String token) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("GET");
        conn.setRequestProperty("Accept", "application/vnd.github+json");
        conn.setRequestProperty("User-Agent", "UltronAI-Android/2.6");
        if (token != null && !token.trim().isEmpty()) {
            conn.setRequestProperty("Authorization", "Bearer " + token.trim());
        }
        conn.setConnectTimeout(6000);
        conn.setReadTimeout(7000);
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
