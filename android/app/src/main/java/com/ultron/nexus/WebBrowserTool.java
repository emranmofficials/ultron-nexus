package com.ultron.nexus;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java Web Browsing, Search & Deep Research Engine for Ultron AI (zero external deps).
 * - Attribute-order-independent DuckDuckGo Lite parser + DuckDuckGo HTML fallback + Instant Answer API
 * - Deep research(): searches the live web and reads top 3 result pages in parallel with citations
 * - Strict SSRF protection (blocks localhost, private LAN IPs, non-http/https schemes)
 * - Secret/OTP redaction via SecurityShield before returning content to the LLM
 */
public final class WebBrowserTool {
    private static final String UA = "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36";
    private static final int MAX_BYTES = 280_000;
    private static final int MAX_TEXT_CHARS = 5500;
    private static final int MAX_RESEARCH_EXCERPT = 2200;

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
            return !(addr.isLoopbackAddress() || addr.isLinkLocalAddress()
                    || addr.isSiteLocalAddress() || addr.isAnyLocalAddress()
                    || addr.isMulticastAddress());
        } catch (Exception e) {
            return false;
        }
    }

    /** Multi-source web search (DDG Lite -> DDG HTML -> DDG Instant Answer API). */
    public static JSONObject search(String query) {
        JSONObject out = new JSONObject();
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) {
            try { return out.put("ok", false).put("error", "Empty search query"); }
            catch (Exception e) { return out; }
        }
        String encoded;
        try { encoded = URLEncoder.encode(q, "UTF-8"); }
        catch (Exception e) { return out; }

        // 1. DuckDuckGo Lite (fast, handles Bengali well, no JS)
        try {
            String html = fetchRaw("https://lite.duckduckgo.com/lite/?q=" + encoded, 12000);
            JSONArray results = parseDdgLite(html, 8);
            if (results.length() > 0) {
                return out.put("ok", true).put("query", q).put("source", "duckduckgo-lite").put("results", results);
            }
        } catch (Exception ignored) {}

        // 2. DuckDuckGo HTML fallback
        try {
            String html = fetchRaw("https://html.duckduckgo.com/html/?q=" + encoded, 12000);
            JSONArray results = parseDdgHtml(html, 8);
            if (results.length() > 0) {
                return out.put("ok", true).put("query", q).put("source", "duckduckgo-html").put("results", results);
            }
        } catch (Exception ignored) {}

        // 3. DuckDuckGo Instant Answer JSON fallback
        try {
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

    /** Deep Research: searches the web and reads the top 3 unique public result pages in parallel. */
    public static JSONObject research(String topic) {
        JSONObject sr = search(topic);
        if (!sr.optBoolean("ok", false)) return sr;

        JSONArray results = sr.optJSONArray("results");
        if (results == null || results.length() == 0) return sr;

        List<JSONObject> picks = new ArrayList<>();
        Set<String> seenHosts = new HashSet<>();
        for (int i = 0; i < results.length() && picks.size() < 3; i++) {
            JSONObject r = results.optJSONObject(i);
            if (r == null) continue;
            String u = r.optString("url", "").trim();
            if (!isPublicHttpUrl(u)) continue;
            String host = "";
            try { host = new URL(u).getHost().toLowerCase(); } catch (Exception ignored) {}
            if (!host.isEmpty() && seenHosts.contains(host) && results.length() > 3) continue;
            seenHosts.add(host);
            picks.add(r);
        }

        JSONArray sourcesRead = new JSONArray();
        ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, picks.size()));
        try {
            List<Callable<JSONObject>> tasks = new ArrayList<>();
            for (JSONObject r : picks) {
                final String url = r.optString("url", "");
                final String title = r.optString("title", "");
                final String snippet = r.optString("snippet", "");
                tasks.add(() -> {
                    JSONObject item = new JSONObject();
                    item.put("title", title).put("url", url).put("snippet", snippet);
                    try {
                        String html = fetchRaw(url, 9500);
                        String text = extractReadableText(html);
                        if (text.length() > MAX_RESEARCH_EXCERPT) {
                            text = text.substring(0, MAX_RESEARCH_EXCERPT) + "…";
                        }
                        item.put("excerpt", SecurityShield.redact(text).text);
                        item.put("read_ok", !text.isEmpty());
                    } catch (Exception e) {
                        item.put("excerpt", snippet);
                        item.put("read_ok", false);
                    }
                    return item;
                });
            }
            List<Future<JSONObject>> futs = pool.invokeAll(tasks, 14, TimeUnit.SECONDS);
            for (Future<JSONObject> f : futs) {
                if (f.isDone() && !f.isCancelled()) {
                    try { sourcesRead.put(f.get()); } catch (Exception ignored) {}
                }
            }
        } catch (Exception ignored) {
        } finally {
            pool.shutdownNow();
        }

        try {
            return new JSONObject()
                    .put("ok", true)
                    .put("query", topic)
                    .put("source", sr.optString("source", "duckduckgo"))
                    .put("results", results)
                    .put("sources_read", sourcesRead)
                    .put("instruction", "Synthesize a clear, well-structured, factual answer in Bengali citing the source titles and URLs.");
        } catch (Exception e) {
            return sr;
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
        return parseByClass(html, "result-link", "td", "result-snippet", limit);
    }

    private static JSONArray parseDdgHtml(String html, int limit) {
        return parseByClass(html, "result__a", "a", "result__snippet", limit);
    }

    private static JSONArray parseByClass(String html, String linkClass, String snipTag, String snipClass, int limit) {
        JSONArray arr = new JSONArray();
        if (html == null || html.isEmpty()) return arr;
        // Attribute-order-independent anchor matcher (handles href before OR after class!)
        Pattern anchorPat = Pattern.compile("(?is)<a\\s+[^>]*class=['\"][^'\"]*\\b" + Pattern.quote(linkClass) + "\\b[^'\"]*['\"][^>]*>(.*?)</a>");
        Pattern hrefPat = Pattern.compile("(?is)href=['\"]([^'\"]+)['\"]");
        Pattern snipPat = Pattern.compile("(?is)<" + snipTag + "[^>]*class=['\"][^'\"]*\\b" + Pattern.quote(snipClass) + "\\b[^'\"]*['\"][^>]*>(.*?)</" + snipTag + ">");

        Matcher am = anchorPat.matcher(html);
        Matcher sm = snipPat.matcher(html);
        while (am.find() && arr.length() < limit) {
            String fullTag = am.group(0);
            String title = stripTags(am.group(1)).trim();
            Matcher hm = hrefPat.matcher(fullTag);
            String href = hm.find() ? decodeEntities(hm.group(1)).trim() : "";
            String snippet = sm.find() ? stripTags(sm.group(1)).trim() : "";
            if (href.isEmpty() || title.isEmpty()) continue;

            href = unwrapDdgUrl(href);
            if (!href.startsWith("http://") && !href.startsWith("https://")) continue;

            try {
                arr.put(new JSONObject()
                        .put("title", SecurityShield.redact(title).text)
                        .put("url", href)
                        .put("snippet", SecurityShield.redact(snippet).text));
            } catch (Exception ignored) {}
        }
        return arr;
    }

    private static String unwrapDdgUrl(String href) {
        String h = href;
        if (h.startsWith("//")) h = "https:" + h;
        if (h.contains("uddg=")) {
            try {
                Matcher um = Pattern.compile("uddg=([^&]+)").matcher(h);
                if (um.find()) h = URLDecoder.decode(um.group(1), "UTF-8");
            } catch (Exception ignored) {}
        }
        return h;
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
