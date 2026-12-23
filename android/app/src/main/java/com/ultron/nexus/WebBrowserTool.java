package com.ultron.nexus;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java Web Browsing & Search Engine for Ultron AI (zero external deps).
 * - Live web search via DuckDuckGo Lite HTML (with Instant Answer JSON fallback)
 * - Clean readable page text extractor for summarization & Q&A
 * - Strict SSRF protection (blocks localhost, private LAN IPs, non-http/https schemes)
 * - Secret/OTP redaction via SecurityShield before returning content to the LLM
 */
public final class WebBrowserTool {
    private static final String UA = "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36";
    private static final int MAX_BYTES = 260_000;
    private static final int MAX_TEXT_CHARS = 5500;

    private WebBrowserTool() {}

    public static boolean isPublicHttpUrl(String raw) {
        if (raw == null) return false;
        String u = raw.trim();
        if (!u.startsWith("http://") && !u.startsWith("https://")) return false;
        try {
            URL url = new URL(u);
            String host = url.getHost();
            if (host == null || host.isEmpty()) return false;
            String low = host.toLowerCase();
            if (low.equals("localhost") || low.endsWith(".local") || low.endsWith(".internal")) return false;
            InetAddress addr = InetAddress.getByName(host);
            if (addr.isLoopbackAddress() || addr.isLinkLocalAddress()
                    || addr.isSiteLocalAddress() || addr.isAnyLocalAddress()
                    || addr.isMulticastAddress()) {
                return false;
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public static JSONObject search(String query) {
        JSONObject out = new JSONObject();
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) {
            try { return out.put("ok", false).put("error", "Empty search query"); }
            catch (Exception e) { return out; }
        }
        try {
            String encoded = URLEncoder.encode(q, "UTF-8");
            String html = fetchRaw("https://lite.duckduckgo.com/lite/?q=" + encoded, 12000);
            JSONArray results = parseDdgLite(html, 6);
            if (results.length() > 0) {
                return out.put("ok", true).put("query", q).put("source", "duckduckgo").put("results", results);
            }
        } catch (Exception ignored) {}

        // Fallback: DuckDuckGo Instant Answer JSON API
        try {
            String encoded = URLEncoder.encode(q, "UTF-8");
            String raw = fetchRaw("https://api.duckduckgo.com/?q=" + encoded + "&format=json&no_html=1&skip_disambig=1", 10000);
            JSONObject json = new JSONObject(raw);
            JSONArray results = new JSONArray();
            String abs = json.optString("AbstractText", "").trim();
            if (!abs.isEmpty()) {
                results.put(new JSONObject()
                        .put("title", json.optString("Heading", q))
                        .put("url", json.optString("AbstractURL", ""))
                        .put("snippet", SecurityShield.redact(abs).text));
            }
            JSONArray topics = json.optJSONArray("RelatedTopics");
            if (topics != null) {
                for (int i = 0; i < topics.length() && results.length() < 6; i++) {
                    JSONObject t = topics.optJSONObject(i);
                    if (t == null || !t.has("Text")) continue;
                    results.put(new JSONObject()
                            .put("title", t.optString("Text", "").split(" - ")[0])
                            .put("url", t.optString("FirstURL", ""))
                            .put("snippet", SecurityShield.redact(t.optString("Text", "")).text));
                }
            }
            if (results.length() > 0) {
                return out.put("ok", true).put("query", q).put("source", "duckduckgo-api").put("results", results);
            }
            return out.put("ok", false).put("query", q).put("error", "No web results found.");
        } catch (Exception e) {
            try { return out.put("ok", false).put("error", "Search failed: " + e.getMessage()); }
            catch (Exception ignored) { return out; }
        }
    }

    public static JSONObject fetchPage(String rawUrl) {
        JSONObject out = new JSONObject();
        String u = rawUrl == null ? "" : rawUrl.trim();
        if (!u.startsWith("http://") && !u.startsWith("https://")) u = "https://" + u;
        if (!isPublicHttpUrl(u)) {
            try { return out.put("ok", false).put("error", "Blocked unsafe or private URL."); }
            catch (Exception e) { return out; }
        }
        try {
            String html = fetchRaw(u, 14000);
            String title = extractTitle(html);
            String text = extractReadableText(html);
            if (text.length() > MAX_TEXT_CHARS) text = text.substring(0, MAX_TEXT_CHARS) + "…";
            text = SecurityShield.redact(text).text;
            return out.put("ok", true)
                    .put("url", u)
                    .put("title", SecurityShield.redact(title).text)
                    .put("content", text);
        } catch (Exception e) {
            try { return out.put("ok", false).put("url", u).put("error", "Could not read page: " + e.getMessage()); }
            catch (Exception ignored) { return out; }
        }
    }

    private static JSONArray parseDdgLite(String html, int limit) {
        JSONArray arr = new JSONArray();
        if (html == null || html.isEmpty()) return arr;
        // Match DuckDuckGo Lite result links
        Pattern linkPat = Pattern.compile("(?is)<a[^>]+class=['\"]result-link['\"][^>]+href=['\"]([^'\"]+)['\"][^>]*>(.*?)</a>");
        Pattern snipPat = Pattern.compile("(?is)<td[^>]+class=['\"]result-snippet['\"][^>]*>(.*?)</td>");
        Matcher lm = linkPat.matcher(html);
        Matcher sm = snipPat.matcher(html);
        while (lm.find() && arr.length() < limit) {
            String href = decodeEntities(lm.group(1)).trim();
            String title = stripTags(lm.group(2)).trim();
            String snippet = sm.find() ? stripTags(sm.group(1)).trim() : "";
            if (href.isEmpty() || title.isEmpty()) continue;
            // Unwrap DDG redirect parameter if present
            if (href.contains("uddg=")) {
                try {
                    Matcher um = Pattern.compile("uddg=([^&]+)").matcher(href);
                    if (um.find()) href = java.net.URLDecoder.decode(um.group(1), "UTF-8");
                } catch (Exception ignored) {}
            }
            try {
                arr.put(new JSONObject()
                        .put("title", SecurityShield.redact(title).text)
                        .put("url", href)
                        .put("snippet", SecurityShield.redact(snippet).text));
            } catch (Exception ignored) {}
        }
        return arr;
    }

    private static String fetchRaw(String urlStr, int timeoutMs) throws Exception {
        URL url = new URL(urlStr);
        HttpURLConnection conn = null;
        try {
            for (int hop = 0; hop < 5; hop++) {
                conn = (HttpURLConnection) url.openConnection();
                conn.setInstanceFollowRedirects(false);
                conn.setRequestMethod("GET");
                conn.setRequestProperty("User-Agent", UA);
                conn.setRequestProperty("Accept", "text/html,application/json;q=0.9,*/*;q=0.8");
                conn.setRequestProperty("Accept-Language", "bn-BD,bn;q=0.9,en-US;q=0.8,en;q=0.7");
                conn.setConnectTimeout(timeoutMs);
                conn.setReadTimeout(timeoutMs);
                int status = conn.getResponseCode();
                if (status == HttpURLConnection.HTTP_MOVED_TEMP
                        || status == HttpURLConnection.HTTP_MOVED_PERM
                        || status == HttpURLConnection.HTTP_SEE_OTHER
                        || status == 307 || status == 308) {
                    String loc = conn.getHeaderField("Location");
                    conn.disconnect();
                    conn = null;
                    if (loc == null || loc.isEmpty()) throw new Exception("Empty redirect");
                    URL next = new URL(url, loc);
                    if (!isPublicHttpUrl(next.toString())) throw new Exception("Unsafe redirect blocked");
                    url = next;
                    continue;
                }
                if (status < 200 || status >= 300) throw new Exception("HTTP " + status);
                break;
            }
            if (conn == null) throw new Exception("Too many redirects");
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                char[] buf = new char[4096];
                int n, total = 0;
                while ((n = br.read(buf)) != -1 && total < MAX_BYTES) {
                    sb.append(buf, 0, n);
                    total += n;
                }
            }
            return sb.toString();
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String extractTitle(String html) {
        if (html == null) return "";
        Matcher m = Pattern.compile("(?is)<title[^>]*>(.*?)</title>").matcher(html);
        return m.find() ? stripTags(m.group(1)).trim() : "";
    }

    private static String extractReadableText(String html) {
        if (html == null) return "";
        String cleaned = html
                .replaceAll("(?is)<!--.*?-->", " ")
                .replaceAll("(?is)<script[^>]*>.*?</script>", " ")
                .replaceAll("(?is)<style[^>]*>.*?</style>", " ")
                .replaceAll("(?is)<noscript[^>]*>.*?</noscript>", " ")
                .replaceAll("(?is)<svg[^>]*>.*?</svg>", " ")
                .replaceAll("(?is)<(br|p|div|li|tr|h[1-6])[^>]*>", "\n");
        cleaned = stripTags(cleaned);
        return cleaned.replaceAll("[ \\t\\x0B\\f\\r]+", " ")
                .replaceAll("\\n{3,}", "\n\n")
                .trim();
    }

    private static String stripTags(String s) {
        if (s == null) return "";
        return decodeEntities(s.replaceAll("(?is)<[^>]+>", " "));
    }

    private static String decodeEntities(String s) {
        if (s == null) return "";
        return s.replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&apos;", "'")
                .replace("&nbsp;", " ")
                .replace("&#x27;", "'")
                .replace("&#x2F;", "/");
    }
}
