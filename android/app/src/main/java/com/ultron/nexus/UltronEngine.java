package com.ultron.nexus;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Ultron Nexus v2.1 Android core engine:
 * - MAIN BRAIN (ONLY): Gemini 4 Live (gemini-4-live) via BidiGenerateContent WebSocket
 * - SUB-AGENTS (orchestrated via NON_BLOCKING function calling OR @agent commands):
 *     1) NVIDIA Nemotron Agent (nvidia)
 *     2) OpenRouter Free Agent (openrouter)
 *     3) Ollama Local Agent    (ollama)
 */
public final class UltronEngine {
    static final String PREFS = "ultron_nexus_prefs";
    private static final Pattern RISKY_PILOT = Pattern.compile("(?i)\\b(delete|remove|uninstall|buy|purchase|pay|checkout|send|post|publish|transfer|format|wipe|install|ডিলিট|পাঠাও|কিনো|পেমেন্ট)\\b");
    private static final Pattern SECRET_PILOT = Pattern.compile("(?i)\\b(password|passwd|pin code|cvv|card number|credit card|otp|secret key|পাসওয়ার্ড|ওটিপি)\\b");

    private final Context ctx;
    private final UltronDb db;
    private final PhoneActions phone;
    private final VoiceIdManager voiceId;
    private final SharedPreferences prefs;
    private final AgentOrchestrator agents;
    private final GeminiLiveBrain liveBrain;
    private final long bootMs = System.currentTimeMillis();
    private final Deque<UndoEntry> undoStack = new ArrayDeque<>();
    private final List<JSONObject> pilotHistory = new ArrayList<>();
    private boolean pilotStopped = false;
    public interface BrowserOpener {
        void openUrl(String url);
    }

    private volatile BrowserOpener browserOpener;

    public void setBrowserOpener(BrowserOpener opener) {
        this.browserOpener = opener;
    }

    private String lastMode = "IDLE";
    private volatile String currentSessionId = "default";
    private volatile long voiceApprovedUntilMs = 0L;
    private long tgOffset = 0;

    private static final class UndoEntry {
        final String label;
        final Runnable action;
        UndoEntry(String label, Runnable action) {
            this.label = label;
            this.action = action;
        }
    }

    public UltronEngine(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        this.db = new UltronDb(this.ctx);
        this.db.seedIfEmpty();
        this.db.seedRoutinesIfEmpty();
        this.phone = new PhoneActions(this.ctx);
        this.voiceId = new VoiceIdManager(this.ctx);
        this.prefs = this.ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        this.agents = new AgentOrchestrator(this.prefs, this.db);
        this.liveBrain = new GeminiLiveBrain(this.ctx, this.prefs, this::handleBrainToolCall);
    }

    public UltronDb db() { return db; }
    public PhoneActions phone() { return phone; }
    public VoiceIdManager voiceId() { return voiceId; }
    public AgentOrchestrator agents() { return agents; }
    public GeminiLiveBrain liveBrain() { return liveBrain; }
    public String getCurrentSessionId() { return currentSessionId; }
    public void setCurrentSessionId(String sid) {
        currentSessionId = (sid == null || sid.trim().isEmpty()) ? "default" : sid.trim();
    }
    public void markVoiceVerified() { voiceApprovedUntilMs = System.currentTimeMillis() + 5L * 60L * 1000L; }
    private boolean isVoiceGateBlocked() {
        return prefs.getBoolean("voice_id_gate", false)
                && voiceId.isEnrolled()
                && System.currentTimeMillis() > voiceApprovedUntilMs;
    }

    private void scheduleReminderAlarm(long id, String msg, double mins) {
        long triggerAt = System.currentTimeMillis() + (long) (Math.max(0.5, mins) * 60000.0);
        ReminderReceiver.schedule(ctx, id, msg, triggerAt);
    }

    public void setUiMode(String mode) {
        if (mode == null || mode.trim().isEmpty()) return;
        prefs.edit().putString("ui_mode", mode.trim()).apply();
    }

    public JSONObject chatWithImage(String prompt, String base64Jpeg) {
        JSONObject out = new JSONObject();
        try {
            String q = (prompt == null || prompt.trim().isEmpty())
                    ? (prefs.getString("language", "bn").equals("en") ? "What is in this image?" : "এই ছবিতে কী আছে সংক্ষেপে বাংলায় বলো।")
                    : prompt.trim();
            db.addChat("user", "[Photo] " + q, "camera", currentSessionId);
            JSONObject brainRes = liveBrain.askLiveWithImage(buildBrainSystemInstruction(q), q, base64Jpeg);
            String reply = brainRes.optString("reply", "");
            boolean ok = brainRes.optBoolean("ok", false);
            db.addChat("assistant", reply, liveBrain.getModel(), currentSessionId);
            return out.put("ok", ok).put("reply", reply).put("provider", liveBrain.getModel());
        } catch (Exception e) {
            try { return out.put("ok", false).put("reply", "Image error: " + e.getMessage()); }
            catch (Exception ignored) { return out; }
        }
    }

    /**
     * Tool execution callback invoked ONLY by Gemini 4 Live (Main Brain)
     * to delegate work to sub-agents or execute safe local device actions.
     */
    private JSONObject handleBrainToolCall(String name, JSONObject args) {
        JSONObject res = new JSONObject();
        try {
            switch (name) {
                case "nvidia_agent":
                    return agents.runAgent(AgentOrchestrator.AGENT_NVIDIA,
                            args.optString("task", ""), args.optString("context", ""));
                case "openrouter_agent":
                    return agents.runAgent(AgentOrchestrator.AGENT_OPENROUTER,
                            args.optString("task", ""), args.optString("context", ""));
                case "ollama_agent":
                    return agents.runAgent(AgentOrchestrator.AGENT_OLLAMA,
                            args.optString("task", ""), args.optString("context", ""));
                case "phone_action": {
                    if (!isPhoneControlEnabled()) {
                        return res.put("ok", false).put("result", "Phone Control is currently disabled in the sidebar.");
                    }
                    String act = args.optString("action", "").toLowerCase(Locale.ROOT);
                    if (("dialer".equals(act) || "sms_draft".equals(act) || "settings_panel".equals(act)) && isVoiceGateBlocked()) {
                        return res.put("ok", false).put("result", "Voice ID verification required first (Privacy & Voice ID → Verify).");
                    }
                    String val = args.optString("value", "");
                    String msg;
                    switch (act) {
                        case "torch_on": msg = phone.setFlashlight(true); break;
                        case "torch_off": msg = phone.setFlashlight(false); break;
                        case "volume_set": msg = phone.adjustVolume("set", safeInt(val, 50)); break;
                        case "volume_mute": msg = phone.adjustVolume("mute", 0); break;
                        case "brightness_set": msg = phone.setBrightness(safeInt(val, 60)); break;
                        case "ringer_vibrate": msg = phone.setRingerMode("vibrate"); break;
                        case "ringer_silent": msg = phone.setRingerMode("silent"); break;
                        case "ringer_normal": msg = phone.setRingerMode("normal"); break;
                        case "media_play": msg = phone.mediaControl("play"); break;
                        case "media_pause": msg = phone.mediaControl("pause"); break;
                        case "media_toggle": msg = phone.mediaControl("toggle"); break;
                        case "media_next": msg = phone.mediaControl("next"); break;
                        case "media_prev": msg = phone.mediaControl("prev"); break;
                        case "open_app": msg = phone.openApp(val); break;
                        case "alarm": {
                            Matcher m = Pattern.compile("(\\d{1,2})(?::(\\d{2}))?").matcher(val);
                            if (m.find()) {
                                msg = phone.setAlarm(Integer.parseInt(m.group(1)),
                                        m.group(2) != null ? Integer.parseInt(m.group(2)) : 0, "Ultron Alarm");
                            } else msg = "Provide alarm time like 07:30";
                            break;
                        }
                        case "timer": msg = phone.setTimer(safeInt(val, 60), "Ultron Timer"); break;
                        case "dialer": msg = phone.openDialer(val); break;
                        case "sms_draft": {
                            String[] sp = val.split("\\s+", 2);
                            msg = phone.openSms(sp[0], sp.length > 1 ? sp[1] : "");
                            break;
                        }
                        case "youtube": msg = phone.openYouTube(val); break;
                        case "maps": msg = phone.openMaps(val); break;
                        case "search": msg = phone.webSearch(val); break;
                        case "copy": msg = phone.copyToClipboard(val); break;
                        case "share": msg = phone.shareText(val); break;
                        case "settings_panel": msg = phone.openSettingsPanel(val); break;
                        case "status": msg = getChronosStatus(false); break;
                        default: msg = "Unsupported phone action: " + act;
                    }
                    db.logAudit("brain:phone:" + act, "ok", "gemini-4-live", msg);
                    return res.put("ok", true).put("result", msg);
                }
                case "pilot_control": {
                    if (!isPhoneControlEnabled()) {
                        return res.put("ok", false).put("result", "Phone Control is currently disabled in the sidebar.");
                    }
                    if (isVoiceGateBlocked()) {
                        return res.put("ok", false).put("result", "Voice ID verification required first (Privacy & Voice ID → Verify).");
                    }
                    String op = args.optString("op", "read_screen").toLowerCase(Locale.ROOT);
                    String target = args.optString("target", "");
                    PilotAccessibilityService svc = PilotAccessibilityService.get();
                    if (svc == null) {
                        return res.put("ok", false).put("result",
                                "Pilot screen control is not enabled yet. Ask the user to enable 'Ultron AI Pilot' under Privacy & Voice ID → Accessibility Settings.");
                    }
                    if ("read_screen".equals(op)) {
                        return res.put("ok", true).put("screen", svc.readScreenSummary(40));
                    }
                    if ("tap".equals(op)) {
                        boolean ok = svc.tapByLabel(target);
                        db.logAudit("pilot:tap", ok ? "ok" : "miss", "gemini-4-live", target);
                        return res.put("ok", ok).put("result", ok ? "Tapped: " + target : "Could not find button: " + target);
                    }
                    if ("scroll_down".equals(op)) return res.put("ok", svc.performScroll(true)).put("result", "Scrolled down");
                    if ("scroll_up".equals(op)) return res.put("ok", svc.performScroll(false)).put("result", "Scrolled up");
                    if ("back".equals(op) || "home".equals(op) || "recents".equals(op) || "notifications".equals(op)) {
                        return res.put("ok", svc.navAction(op)).put("result", "Executed: " + op);
                    }
                    return res.put("ok", false).put("result", "Unknown pilot op: " + op);
                }
                case "cerebro_memory": {
                    String op = args.optString("op", "recall").toLowerCase(Locale.ROOT);
                    String ent = args.optString("entity", "");
                    String info = args.optString("info", "");
                    if ("remember".equals(op)) {
                        if (!isAutoMemoryEnabled()) {
                            return res.put("ok", false).put("result", "Auto-Learning Memory is currently disabled in the sidebar.");
                        }
                        long id = db.upsertNode(ent, "concept", ent, info);
                        db.addMemory(ent + (info.isEmpty() ? "" : ": " + info));
                        pushUndo("memory '" + ent + "'", () -> db.deleteNode(id));
                        return res.put("ok", id > 0).put("result", "Saved in memory: " + ent);
                    }
                    if ("link".equals(op)) {
                        db.linkEntities(ent, info, "related_to");
                        return res.put("ok", true).put("result", "Linked " + ent + " -> " + info);
                    }
                    if ("add_note".equals(op)) {
                        long id = db.addNote(ent.isEmpty() ? "Note" : ent, info);
                        pushUndo("note #" + id, () -> db.deleteNote(id));
                        return res.put("ok", id > 0).put("result", "Saved note: " + ent);
                    }
                    if ("add_reminder".equals(op)) {
                        double mins = safeInt(args.optString("minutes", "10"), 10);
                        String msg = ent.isEmpty() ? info : ent;
                        long id = db.addReminder(msg, mins);
                        scheduleReminderAlarm(id, msg, mins);
                        pushUndo("reminder #" + id, () -> db.deleteReminder(id));
                        return res.put("ok", id > 0).put("result", "Reminder set in " + (int) mins + " min: " + msg);
                    }
                    if ("list_reminders".equals(op)) {
                        return res.put("ok", true).put("reminders", db.listReminders());
                    }
                    if ("undo".equals(op)) {
                        return res.put("ok", true).put("result", undoLast());
                    }
                    JSONArray hits = db.semanticQuery(ent, 5);
                    return res.put("ok", true).put("matches", hits);
                }
                case "network_audit": {
                    String op = args.optString("op", "audit_host").toLowerCase(Locale.ROOT);
                    String target = args.optString("target", "example.com");
                    String out;
                    if ("http_headers".equals(op)) out = NetworkTools.checkSecurityHeaders(target);
                    else if ("lan_probe".equals(op)) out = NetworkTools.probeLocalGateway(phone.getLocalIp());
                    else out = NetworkTools.auditHost(target);
                    db.logAudit("brain:net:" + op, "ok", "gemini-4-live", target);
                    return res.put("ok", true).put("result", out);
                }
                case "weather_report":
                    return res.put("ok", true).put("result", fetchWeather(args.optString("city", "Dhaka")));
                case "telegram_bridge": {
                    String op = args.optString("op", "status").toLowerCase(Locale.ROOT);
                    if ("send".equals(op)) {
                        if (isVoiceGateBlocked()) {
                            return res.put("ok", false).put("result", "Voice ID verification required before sending Telegram messages.");
                        }
                        return tgSend(args.optString("text", ""));
                    }
                    if ("poll".equals(op)) return tgPoll();
                    return tgTest();
                }
                case "prometheus_tool": {
                    String op = args.optString("op", "list").toLowerCase(Locale.ROOT);
                    if ("create".equals(op)) {
                        String pname = args.optString("name", "");
                        String pdesc = args.optString("description", "");
                        String ptpl = args.optString("template_reply", "{query}");
                        db.savePlugin(pname, pdesc, ptpl);
                        return res.put("ok", true).put("result", "Created custom tool: " + pname);
                    }
                    if ("run".equals(op)) {
                        String pname = args.optString("name", "").toLowerCase(Locale.ROOT);
                        String q = args.optString("query", "");
                        JSONArray pls = db.listPlugins();
                        for (int i = 0; i < pls.length(); i++) {
                            JSONObject pl = pls.getJSONObject(i);
                            if (pl.optString("name").equalsIgnoreCase(pname)) {
                                return res.put("ok", true).put("result",
                                        pl.optString("template_reply").replace("{query}", q));
                            }
                        }
                        return res.put("ok", false).put("result", "Custom tool not found: " + pname);
                    }
                    return res.put("ok", true).put("tools", db.listPlugins());
                }
                case "web_browse": {
                    String op = args.optString("op", "search").toLowerCase(Locale.ROOT);
                    String query = args.optString("query", "");
                    String url = args.optString("url", "");
                    if ("research".equals(op)) {
                        String topic = query.isEmpty() ? url : query;
                        JSONObject rs = WebBrowserTool.research(topic);
                        db.logAudit("brain:web:research", rs.optBoolean("ok") ? "ok" : "err", "gemini-4-live", topic);
                        return rs;
                    }
                    if ("read".equals(op)) {
                        String target = url.isEmpty() ? query : url;
                        JSONObject page = WebBrowserTool.fetchPage(target);
                        db.logAudit("brain:web:read", page.optBoolean("ok") ? "ok" : "err", "gemini-4-live", target);
                        return page;
                    }
                    if ("open".equals(op)) {
                        String target = url.isEmpty() ? query : url;
                        if (!target.startsWith("http://") && !target.startsWith("https://")) {
                            target = "https://duckduckgo.com/?q=" + URLEncoder.encode(target, "UTF-8");
                        }
                        if (!WebBrowserTool.isPublicHttpUrl(target)) {
                            return res.put("ok", false).put("result", "অনিরাপদ লিংক ব্লক করা হয়েছে।");
                        }
                        BrowserOpener bo = browserOpener;
                        if (bo != null) bo.openUrl(target);
                        db.logAudit("brain:web:open", "ok", "gemini-4-live", target);
                        return res.put("ok", true).put("result", "ইন-অ্যাপ ব্রাউজারে খোলা হয়েছে: " + target);
                    }
                    JSONObject sr = WebBrowserTool.search(query.isEmpty() ? url : query);
                    db.logAudit("brain:web:search", sr.optBoolean("ok") ? "ok" : "err", "gemini-4-live", query);
                    return sr;
                }
                case "read_notifications": {
                    if (!UltronNotificationListener.isEnabled(ctx)) {
                        return res.put("ok", false).put("result",
                                "Notification Reader permission is off. Ask user to turn on 'নোটিফিকেশন রিডার' in Permissions.");
                    }
                    int lim = Math.max(1, Math.min(20, args.optInt("limit", 10)));
                    return res.put("ok", true).put("notifications", UltronNotificationListener.getRecent(lim));
                }
                case "smart_home":
                    if (isVoiceGateBlocked()) {
                        return res.put("ok", false).put("result", "Voice ID verification required first (Privacy & Voice ID → Verify).");
                    }
                    return HomeAssistantTool.execute(
                            prefs.getString("ha_url", ""),
                            prefs.getString("ha_token", ""),
                            args.optString("op", "list"),
                            args.optString("entity_id", ""));
                case "git_sentinel":
                    return GitHubTool.execute(
                            prefs.getString("gh_token", ""),
                            args.optString("op", "repo"),
                            args.optString("repo", ""));
                case "calculate": {
                    String expr = args.optString("expression", "").replace("×", "*").replace("÷", "/");
                    double val = MathEval.eval(expr);
                    String ans = (val == Math.rint(val)) ? String.valueOf((long) val) : String.format(Locale.US, "%.6g", val);
                    return res.put("ok", true).put("result", expr + " = " + ans);
                }
                default:
                    return res.put("ok", false).put("error", "Unknown tool: " + name);
            }
        } catch (Exception e) {
            try { return res.put("ok", false).put("error", e.getMessage()); }
            catch (Exception ignored) { return res; }
        }
    }

    private int safeInt(String s, int def) {
        try { return Integer.parseInt(s.replaceAll("[^0-9]", "")); }
        catch (Exception e) { return def; }
    }

    public String buildBrainSystemInstruction() {
        return buildBrainSystemInstruction("");
    }

    public String buildBrainSystemInstruction(String currentQuery) {
        String honorific = prefs.getString("honorific", "Boss");
        String userGender = prefs.getString("user_gender", "male");
        String aiName = prefs.getString("ai_name", "ULTRON").trim();
        if (aiName.isEmpty()) aiName = "ULTRON";
        String aiGender = prefs.getString("ai_gender", "male");
        String uiMode = prefs.getString("ui_mode", "Assistant");
        String lang = prefs.getString("language", "bn");

        StringBuilder ctxBuf = new StringBuilder();
        if (currentQuery != null && !currentQuery.trim().isEmpty()) {
            JSONArray rag = db.semanticQuery(currentQuery.trim(), 3);
            if (rag.length() > 0) {
                ctxBuf.append("\nRelevant local knowledge:\n");
                for (int i = 0; i < rag.length(); i++) {
                    JSONObject h = rag.optJSONObject(i);
                    if (h != null) ctxBuf.append("- ").append(h.optString("label")).append(": ").append(h.optString("info")).append("\n");
                }
            }
        }
        List<String> mems = db.getMemoryTexts(5);
        if (!mems.isEmpty()) {
            ctxBuf.append("\nSaved user memories:\n");
            for (String m : mems) ctxBuf.append("- ").append(m).append("\n");
        }
        int pendingRem = db.pendingReminderCount();
        if (pendingRem > 0) {
            ctxBuf.append("\nPending reminders count: ").append(pendingRem).append("\n");
        }
        JSONArray hist = db.recentChat(6);
        if (hist.length() > 0) {
            ctxBuf.append("\nRecent conversation context:\n");
            for (int i = 0; i < hist.length(); i++) {
                JSONObject m = hist.optJSONObject(i);
                if (m == null) continue;
                String role = m.optString("role");
                String txt = m.optString("content");
                if (txt.length() > 160) txt = txt.substring(0, 160) + "...";
                ctxBuf.append(role).append(": ").append(txt).append("\n");
            }
        }

        String langHint = "en".equals(lang)
                ? "Respond naturally in English."
                : "PRIMARY LANGUAGE IS BANGLA (বাংলা, Bangladesh). Always listen expecting Bengali speech (even if English tech words are mixed in Banglish) and ALWAYS speak/reply naturally in clear, conversational Bangladeshi Bengali (বাংলা). Do NOT switch to English unless the user explicitly asks for English.";
        String toneHint;
        switch (uiMode) {
            case "Partner":
                toneHint = "Speak like a warm, thoughtful thinking partner helping brainstorm and refine ideas.";
                break;
            case "Zen":
                toneHint = "Speak with a calm, grounded, minimal, reassuring voice — brief and soothing.";
                break;
            case "Hype":
                toneHint = "Speak with energetic, encouraging, action-oriented momentum.";
                break;
            default:
                toneHint = "Speak with calm, sharp, composed clarity — concise and helpful.";
                break;
        }

        return "You are " + aiName + " (" + aiGender + " persona) — the MAIN BRAIN powered ONLY by Gemini 4 Live (gemini-4-live) on Android. "
                + toneHint + " Address the user (" + userGender + ") naturally as " + honorific + " (sparingly). " + langHint + "\n"
                + "IMPORTANT UX RULE: Never dump raw JSON, tool names, or developer jargon to the user. Use tools silently and answer in clean, friendly human language.\n"
                + "Available internal tools (NON_BLOCKING):\n"
                + "- `nvidia_agent` (NVIDIA Nemotron): coding, debugging, math, logic, architecture\n"
                + "- `openrouter_agent` (OpenRouter Free): research synthesis, summaries, comparisons, writing\n"
                + "- `ollama_agent` (Ollama Local): private/sensitive/offline tasks\n"
                + "- `phone_action`: flashlight, volume, brightness, ringer, media_play/media_pause/media_toggle/media_next/media_prev, open apps, alarm, timer, dialer, SMS draft, YouTube, Maps, search, clipboard, share, settings, battery/RAM status\n"
                + "- `read_notifications`: read recent phone notifications (if user granted Notification Reader)\n"
                + "- `web_browse`: LIVE web browsing & deep research (NO extra API key needed!). ALWAYS use op='research' when the user asks to research/রিসার্চ/গবেষণা/বিস্তারিত খোঁজ/latest news about ANY topic (it searches AND reads top 3 pages in parallel — cite source URLs in Bengali!). Use op='search' for quick lookups, op='read' to summarize a specific URL, op='open' to visually open a webpage in the in-app browser. Do NOT depend on `openrouter_agent` for web research.\n"
                + "- `pilot_control`: read visible screen labels, tap buttons, scroll, back/home/recents (refuses password fields)\n"
                + "- `cerebro_memory`: remember, recall, link, add_note, add_reminder, list_reminders, undo\n"
                + "- `network_audit`: DNS/TLS/port audit, HTTP security headers, LAN probe\n"
                + "- `weather_report`: live weather lookup\n"
                + "- `telegram_bridge`: send/poll messages on owner's Telegram\n"
                + "- `prometheus_tool`: create/list/run custom user commands\n"
                + "- `git_sentinel`: read-only GitHub repos, commits, issues\n"
                + "- `smart_home`: Home Assistant lights/switches/fans/scenes (list | on | off | toggle)\n"
                + "- `calculate`: exact math evaluation\n"
                + ctxBuf;
    }

    private void pushUndo(String label, Runnable action) {
        synchronized (undoStack) {
            undoStack.addLast(new UndoEntry(label, action));
            while (undoStack.size() > 10) undoStack.removeFirst();
        }
    }

    public String undoLast() {
        UndoEntry entry;
        synchronized (undoStack) {
            entry = undoStack.pollLast();
        }
        if (entry == null) return "আনডু করার মতো কিছু নেই। (Nothing to undo.)";
        try {
            entry.action.run();
            db.logAudit("undo", "ok", "android", "Undone: " + entry.label);
            return "Undone: " + entry.label;
        } catch (Exception e) {
            return "Could not undo: " + e.getMessage();
        }
    }

    public JSONArray undoHistory() {
        JSONArray arr = new JSONArray();
        synchronized (undoStack) {
            List<UndoEntry> copy = new ArrayList<>(undoStack);
            for (int i = copy.size() - 1; i >= 0; i--) {
                try { arr.put(new JSONObject().put("label", copy.get(i).label)); }
                catch (Exception ignored) {}
            }
        }
        return arr;
    }

    // ---------- Hashed Owner Lock ----------
    public boolean isOwnerLocked() {
        return !prefs.getString("owner_key_hash", "").isEmpty()
                || !prefs.getString("owner_key", "").isEmpty();
    }

    public String enableOwnerLock(String customPinOrKey) {
        String existingHash = prefs.getString("owner_key_hash", "");
        if (!existingHash.isEmpty() && (customPinOrKey == null || customPinOrKey.trim().isEmpty())) {
            return "";
        }
        String key;
        if (customPinOrKey != null && customPinOrKey.trim().length() >= 4) {
            key = customPinOrKey.trim();
        } else {
            byte[] raw = new byte[12];
            new SecureRandom().nextBytes(raw);
            StringBuilder sb = new StringBuilder();
            for (byte b : raw) sb.append(String.format("%02x", b));
            key = sb.toString();
        }
        prefs.edit()
                .putString("owner_key_hash", SecurityShield.sha256(key))
                .remove("owner_key")
                .apply();
        db.logAudit("owner_lock", "ok", "android", "Owner Lock enabled (SHA-256 hashed)");
        return key;
    }

    public boolean disableOwnerLock(String supplied) {
        if (!isOwnerLocked()) return true;
        if (verifyOwner(supplied)) {
            prefs.edit().remove("owner_key_hash").remove("owner_key").apply();
            db.logAudit("owner_lock", "ok", "android", "Owner Lock disabled");
            return true;
        }
        db.logAudit("owner_lock", "denied", "android", "Invalid key on disable attempt");
        return false;
    }

    public void forceUnlockByDeviceAuth() {
        prefs.edit().remove("owner_key_hash").remove("owner_key").apply();
        db.logAudit("owner_lock", "ok", "device-auth", "Owner Lock disabled via device lockscreen");
    }

    public boolean verifyOwner(String supplied) {
        String expectedHash = prefs.getString("owner_key_hash", "");
        if (!expectedHash.isEmpty()) {
            return supplied != null && expectedHash.equals(SecurityShield.sha256(supplied.trim()));
        }
        String legacy = prefs.getString("owner_key", "");
        if (legacy.isEmpty()) return true;
        return supplied != null && legacy.equals(supplied.trim());
    }

    // ---------- Config ----------
    public JSONObject getPublicConfig() {
        JSONObject o = new JSONObject();
        try {
            o.put("main_brain", liveBrain.getModel());
            o.put("gemini_live_model", liveBrain.getModel());
            o.put("gemini_thinking_level", prefs.getString("gemini_thinking_level", "LOW"));
            o.put("gemini_voice", prefs.getString("gemini_voice", "Charon"));
            o.put("honorific", prefs.getString("honorific", "Boss"));
            o.put("user_gender", prefs.getString("user_gender", "male"));
            o.put("ai_name", prefs.getString("ai_name", "ULTRON"));
            o.put("ai_gender", prefs.getString("ai_gender", "male"));
            o.put("ui_mode", prefs.getString("ui_mode", "Assistant"));
            o.put("persona_mode", prefs.getString("persona_mode", "ultron"));
            o.put("language", prefs.getString("language", "bn"));
            o.put("nvidia_model", prefs.getString("nvidia_model", AgentOrchestrator.DEFAULT_NVIDIA_MODEL));
            o.put("openrouter_model", prefs.getString("openrouter_model", AgentOrchestrator.DEFAULT_OPENROUTER_MODEL));
            o.put("ollama_url", prefs.getString("ollama_url", AgentOrchestrator.DEFAULT_OLLAMA_URL));
            o.put("ollama_model", prefs.getString("ollama_model", AgentOrchestrator.DEFAULT_OLLAMA_MODEL));
            o.put("server_url", prefs.getString("server_url", ""));
            o.put("update_url", prefs.getString("update_url", UpdateCheckReceiver.DEFAULT_FEED_URL));
            o.put("auto_update_notify", prefs.getBoolean(UpdateCheckReceiver.PREF_AUTO_NOTIFY, true));
            o.put("ha_url", prefs.getString("ha_url", ""));
            o.put("ha_token", mask(prefs.getString("ha_token", "")));
            o.put("gh_token", mask(prefs.getString("gh_token", "")));
            o.put("tg_chat_id", prefs.getString("tg_chat_id", ""));
            o.put("gemini_key", mask(prefs.getString("gemini_key", "")));
            o.put("nvidia_key", mask(prefs.getString("nvidia_key", "")));
            o.put("openrouter_key", mask(prefs.getString("openrouter_key", "")));
            o.put("tg_token", mask(prefs.getString("tg_token", "")));
            o.put("tts_pitch", Double.parseDouble(prefs.getString("tts_pitch", "0.82")));
            o.put("tts_rate", Double.parseDouble(prefs.getString("tts_rate", "0.96")));
            o.put("owner_locked", isOwnerLocked());
            o.put("voice_enrolled", voiceId.isEnrolled());
            o.put("pilot_enabled", PilotAccessibilityService.isEnabled());
            o.put("wake_word_enabled", prefs.getBoolean("wake_word_enabled", false));
            o.put("voice_id_gate", prefs.getBoolean("voice_id_gate", false));
            o.put("offline_mode", prefs.getBoolean("offline_mode", false));
            o.put("auto_memory", prefs.getBoolean("auto_memory", true));
            o.put("phone_control", prefs.getBoolean("phone_control", true));
            o.put("ui_mode", prefs.getString("ui_mode", "Assistant"));
        } catch (Exception ignored) {}
        return o;
    }

    public float getTtsPitch() {
        if ("female".equalsIgnoreCase(prefs.getString("ai_gender", "male"))) {
            return 1.08f;
        }
        try { return Float.parseFloat(prefs.getString("tts_pitch", "0.86")); }
        catch (Exception e) { return 0.86f; }
    }

    public float getTtsRate() {
        try { return Float.parseFloat(prefs.getString("tts_rate", "0.96")); }
        catch (Exception e) { return 0.96f; }
    }

    private String mask(String v) {
        if (v == null || v.isEmpty()) return "";
        return v.length() > 4 ? "••••" + v.substring(v.length() - 4) : "••••";
    }

    public boolean isOfflineMode() { return prefs.getBoolean("offline_mode", false); }
    public boolean isAutoMemoryEnabled() { return prefs.getBoolean("auto_memory", true); }
    public boolean isPhoneControlEnabled() { return prefs.getBoolean("phone_control", true); }

    public void saveConfig(JSONObject body) {
        SharedPreferences.Editor ed = prefs.edit();
        String[] plain = {"gemini_live_model", "gemini_thinking_level", "gemini_voice",
                "honorific", "user_gender", "ai_name", "ai_gender",
                "persona_mode", "language", "ui_mode",
                "nvidia_model", "openrouter_model", "ollama_url", "ollama_model",
                "server_url", "update_url", "ha_url", "tg_chat_id", "tts_pitch", "tts_rate"};
        for (String k : plain) {
            if (body.has(k)) ed.putString(k, String.valueOf(body.opt(k)));
        }
        if (body.has("wake_word_enabled")) ed.putBoolean("wake_word_enabled", body.optBoolean("wake_word_enabled", false));
        if (body.has("voice_id_gate")) ed.putBoolean("voice_id_gate", body.optBoolean("voice_id_gate", false));
        if (body.has("offline_mode")) ed.putBoolean("offline_mode", body.optBoolean("offline_mode", false));
        if (body.has("auto_memory")) ed.putBoolean("auto_memory", body.optBoolean("auto_memory", true));
        if (body.has("phone_control")) ed.putBoolean("phone_control", body.optBoolean("phone_control", true));
        if (body.has(UpdateCheckReceiver.PREF_AUTO_NOTIFY)) ed.putBoolean(UpdateCheckReceiver.PREF_AUTO_NOTIFY, body.optBoolean(UpdateCheckReceiver.PREF_AUTO_NOTIFY, true));
        String[] secrets = {"gemini_key", "nvidia_key", "openrouter_key", "tg_token", "ha_token", "gh_token"};
        for (String k : secrets) {
            if (body.has(k)) {
                String v = body.optString(k, "").trim();
                if (!v.startsWith("••••")) ed.putString(k, v);
            }
        }
        ed.apply();
        db.logAudit("config_update", "ok", "android", "Settings updated locally");
    }

    public JSONObject getOverview() {
        JSONObject o = new JSONObject();
        JSONObject g = db.getGraph();
        try {
            o.put("version", "2.1.0");
            o.put("app_name", "Ultron Nexus");
            o.put("main_brain", liveBrain.getModel());
            o.put("brain_ready", liveBrain.hasApiKey());
            o.put("live_active", liveBrain.isLiveActive());
            o.put("status", lastMode);
            o.put("owner_locked", isOwnerLocked());
            o.put("voice_enrolled", voiceId.isEnrolled());
            o.put("pilot_enabled", PilotAccessibilityService.isEnabled());
            o.put("wake_word_enabled", prefs.getBoolean("wake_word_enabled", false));
            o.put("voice_id_gate", prefs.getBoolean("voice_id_gate", false));
            o.put("offline_mode", prefs.getBoolean("offline_mode", false));
            o.put("auto_memory", prefs.getBoolean("auto_memory", true));
            o.put("phone_control", prefs.getBoolean("phone_control", true));
            o.put("ui_mode", prefs.getString("ui_mode", "Assistant"));
            o.put("cerebro_nodes", g.optJSONArray("nodes") != null ? g.optJSONArray("nodes").length() : 0);
            o.put("cerebro_edges", g.optJSONArray("edges") != null ? g.optJSONArray("edges").length() : 0);
            o.put("pending_reminders", db.pendingReminderCount());
            o.put("agents", agents.getAgentsStatus());
            o.put("pilot_stopped", pilotStopped);
            o.put("pilot_enabled", PilotAccessibilityService.isEnabled());
            o.put("telemetry_enabled", false);
        } catch (Exception ignored) {}
        return o;
    }

    public String getChronosStatus(boolean bangla) {
        long upSec = (System.currentTimeMillis() - bootMs) / 1000;
        String base = phone.getBatteryAndStorage(bangla);
        if (bangla) {
            return "[CHRONOS স্ট্যাটাস]\nমেইন ব্রেন: " + liveBrain.getModel()
                    + "\nসাব-এজেন্ট: NVIDIA Nemotron · OpenRouter Free · Ollama\n"
                    + base
                    + String.format(Locale.US, "\nসেশন আপটাইম: %dমি %dসে\nবাকি রিমাইন্ডার: %d",
                    upSec / 60, upSec % 60, db.pendingReminderCount());
        }
        return "[CHRONOS STATUS]\nMain Brain: " + liveBrain.getModel()
                + "\nSub-Agents: NVIDIA Nemotron · OpenRouter Free · Ollama\n"
                + base
                + String.format(Locale.US, "\nSession uptime: %dm %ds\nPending reminders: %d",
                upSec / 60, upSec % 60, db.pendingReminderCount());
    }

    // ---------- Remote / Telegram ----------
    public JSONObject pingPc() {
        JSONObject r = RemoteBridge.pingPcServer(prefs.getString("server_url", ""));
        db.logAudit("pc_ping", r.optBoolean("ok") ? "ok" : "failed", "android", r.optString("endpoint", r.optString("error")));
        return r;
    }
    public JSONObject tgTest() { return RemoteBridge.telegramGetMe(prefs.getString("tg_token", "")); }
    public JSONObject tgSend(String text) {
        JSONObject r = RemoteBridge.telegramSend(prefs.getString("tg_token", ""), prefs.getString("tg_chat_id", ""), text);
        db.logAudit("tg_send", r.optBoolean("ok") ? "ok" : "failed", "telegram", text);
        return r;
    }
    public JSONObject tgPoll() {
        JSONObject r = RemoteBridge.telegramPoll(prefs.getString("tg_token", ""), prefs.getString("tg_chat_id", ""), tgOffset);
        if (r.has("next_offset")) tgOffset = r.optLong("next_offset", tgOffset);
        return r;
    }

    // ---------- Pilot ----------
    public JSONObject planPilot(String goal) {
        pilotStopped = false;
        JSONObject res = new JSONObject();
        try {
            String raw = goal == null ? "" : goal.trim();
            SecurityShield.RedactResult rr = SecurityShield.redact(raw);
            res.put("goal", rr.text);
            res.put("ts", System.currentTimeMillis() / 1000.0);
            if (SECRET_PILOT.matcher(raw).find() || !rr.types.isEmpty()) {
                res.put("status", "blocked_secret");
                res.put("reason", "Pilot refuses to type or transmit passwords, OTPs, card numbers, or API keys.");
                res.put("steps", new JSONArray());
                db.logAudit("pilot_plan", "blocked", "android", rr.text);
            } else {
                boolean risky = RISKY_PILOT.matcher(raw).find();
                JSONArray steps = new JSONArray();
                steps.put(new JSONObject().put("index", 1).put("kind", "observe")
                        .put("label", "Inspect context & verify no password/OTP field is exposed"));
                steps.put(new JSONObject().put("index", 2).put("kind", "plan")
                        .put("label", "Gemini 4 Live plans safe Android action for: " + rr.text));
                if (risky) {
                    steps.put(new JSONObject().put("index", 3).put("kind", "confirm_gate")
                            .put("label", "PAUSE — Require Owner confirmation before irreversible action"));
                    steps.put(new JSONObject().put("index", 4).put("kind", "verify")
                            .put("label", "Record audit trail & release control"));
                } else {
                    steps.put(new JSONObject().put("index", 3).put("kind", "execute")
                            .put("label", "Ready to dispatch via Android Intent / PhoneActions"));
                    steps.put(new JSONObject().put("index", 4).put("kind", "verify")
                            .put("label", "Verify outcome & log audit trail"));
                }
                res.put("status", risky ? "awaiting_confirmation" : "ready");
                res.put("mode", "android-pilot-v2.1");
                res.put("steps", steps);
                db.logAudit("pilot_plan", "ok", "android", "Planned " + steps.length() + " steps");
            }
            synchronized (pilotHistory) {
                pilotHistory.add(0, res);
                if (pilotHistory.size() > 20) pilotHistory.remove(pilotHistory.size() - 1);
            }
        } catch (Exception ignored) {}
        return res;
    }

    public JSONObject stopPilot() {
        pilotStopped = true;
        liveBrain.stopLiveSession();
        lastMode = "ALERT";
        db.logAudit("pilot_stop", "stopped", "android", "Emergency stop engaged");
        try { return new JSONObject().put("stopped", true).put("message", "Pilot & Live session halted immediately."); }
        catch (Exception e) { return new JSONObject(); }
    }

    public JSONObject pilotState() {
        JSONObject o = new JSONObject();
        JSONArray hist = new JSONArray();
        synchronized (pilotHistory) {
            for (JSONObject h : pilotHistory) hist.put(h);
        }
        try {
            o.put("stopped", pilotStopped);
            o.put("history", hist);
            o.put("mode", "android-pilot-v2.1");
        } catch (Exception ignored) {}
        return o;
    }

    public static boolean hasBangla(String s) {
        if (s == null) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '\u0980' && c <= '\u09FF') return true;
        }
        return false;
    }

    private static String bnDigitsToAscii(String s) {
        if (s == null) return "";
        String bn = "০১২৩৪৫৬৭৮৯";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            int idx = bn.indexOf(c);
            sb.append(idx >= 0 ? (char) ('0' + idx) : c);
        }
        return sb.toString();
    }

    // ---------- Main Chat & Command Router ----------
    public JSONObject chat(String rawInput) {
        JSONObject out = new JSONObject();
        String raw = rawInput == null ? "" : rawInput.trim();
        try {
            if (raw.isEmpty()) {
                return out.put("reply", "Listening, Boss.").put("provider", "gemini-4-live").put("status", "IDLE");
            }

            // Prompt injection shield
            SecurityShield.ScanResult inj = SecurityShield.scanInjection(raw);
            if (!inj.clean) {
                String warn = "Security Shield blocked suspicious input (" + String.join(", ", inj.findings) + "). No action executed.";
                db.logAudit("injection_blocked", "blocked", "android", warn);
                lastMode = "ALERT";
                return out.put("reply", warn).put("provider", "security-shield").put("status", "ALERT");
            }

            boolean bn = hasBangla(raw);
            String norm = bnDigitsToAscii(raw);
            String low = norm.toLowerCase(Locale.ROOT);
            SecurityShield.RedactResult safeIn = SecurityShield.redact(raw);
            db.addChat("user", safeIn.text, "android", currentSessionId);

            // Strip wake-word prefix
            String stripped = norm.replaceFirst("(?i)^(?:hey\\s+)?(?:ultron|আলট্রন)[,.:\\s]+", "").trim();
            if (!stripped.isEmpty()) {
                norm = stripped;
                low = stripped.toLowerCase(Locale.ROOT);
            }

            // Direct sub-agent invocation: @nvidia / @openrouter / @ollama
            Matcher mag = Pattern.compile("^(?i)@(nvidia|nemotron|openrouter|ollama|নেমোট্রন|ওপেনরাউটার|ওলামা)\\s+(.+)$", Pattern.DOTALL).matcher(raw);
            if (mag.find()) {
                String tag = mag.group(1).toLowerCase(Locale.ROOT);
                String agentId = (tag.contains("nv") || tag.contains("nem") || tag.contains("নেম")) ? AgentOrchestrator.AGENT_NVIDIA
                        : (tag.contains("open") || tag.contains("ওপেন")) ? AgentOrchestrator.AGENT_OPENROUTER
                        : AgentOrchestrator.AGENT_OLLAMA;
                JSONObject ar = agents.runAgent(agentId, mag.group(2).trim(), "");
                String r = ar.optBoolean("ok")
                        ? ar.optString("reply")
                        : ("Agent error (" + agentId + "): " + ar.optString("error"));
                return replyTool(out, r, "agent:" + agentId, ar.optBoolean("ok") ? "CODE" : "ALERT", null);
            }

            // Visual mode switches
            if (low.contains("humanoid mode") || low.contains("sentinel mode") || low.contains("হিউম্যানয়েড")) {
                return replyTool(out, "Switching HUD to Sentinel Humanoid wireframe.", "tool:hud_mode", "SENTINEL",
                        new JSONObject().put("hud_mode", "humanoid"));
            }
            if (low.contains("orb mode") || low.contains("neural orb") || low.contains("অর্ব মোড")) {
                return replyTool(out, "Switching HUD to Crimson Neural Orb.", "tool:hud_mode", "IDLE",
                        new JSONObject().put("hud_mode", "orb"));
            }

            // Undo
            if (low.equals("undo") || low.equals("revert") || low.equals("আনডু")) {
                return replyTool(out, undoLast(), "tool:undo", "IDLE", null);
            }

            // Instant local phone controls
            if (low.contains("torch") || low.contains("flashlight") || low.contains("টর্চ") || low.contains("ফ্ল্যাশলাইট")) {
                boolean off = low.contains("off") || low.contains("বন্ধ") || low.contains("নিভাও");
                String r = phone.setFlashlight(!off);
                return replyTool(out, r, "phone:flashlight", off ? "IDLE" : "PILOT", null);
            }
            if (low.contains("vibrate mode") || low.contains("ভাইব্রেট")) {
                return replyTool(out, phone.setRingerMode("vibrate"), "phone:ringer", "IDLE", null);
            }
            if (low.contains("silent mode") || low.contains("সাইলেন্ট")) {
                return replyTool(out, phone.setRingerMode("silent"), "phone:ringer", "IDLE", null);
            }
            if (low.contains("normal ring") || low.contains("ring mode")) {
                return replyTool(out, phone.setRingerMode("normal"), "phone:ringer", "IDLE", null);
            }
            if (low.contains("mute") || low.contains("মিউট")) {
                return replyTool(out, phone.adjustVolume("mute", 0), "phone:volume", "IDLE", null);
            }
            if (low.contains("volume") || low.contains("ভলিউম") || low.contains("সাউন্ড")) {
                Matcher mpct = Pattern.compile("(\\d{1,3})").matcher(norm);
                String r = mpct.find() ? phone.adjustVolume("set", Integer.parseInt(mpct.group(1)))
                        : (low.contains("max") || low.contains("full") || low.contains("সর্বোচ্চ")) ? phone.adjustVolume("max", 100)
                        : (low.contains("down") || low.contains("low") || low.contains("কমাও") || low.contains("কম")) ? phone.adjustVolume("down", 0)
                        : phone.adjustVolume("up", 0);
                return replyTool(out, r, "phone:volume", "IDLE", null);
            }
            if (low.contains("brightness") || low.contains("ব্রাইটনেস") || low.contains("আলো")) {
                Matcher mb = Pattern.compile("(\\d{1,3})").matcher(norm);
                if (mb.find()) return replyTool(out, phone.setBrightness(Integer.parseInt(mb.group(1))), "phone:brightness", "IDLE", null);
            }
            Matcher malarm = Pattern.compile("(?i)(?:alarm|অ্যালার্ম)\\s*(?:at|for|সেট)?\\s*(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)?").matcher(norm);
            if (malarm.find()) {
                int hr = Integer.parseInt(malarm.group(1));
                int min = malarm.group(2) != null ? Integer.parseInt(malarm.group(2)) : 0;
                String ap = malarm.group(3);
                if (ap != null) {
                    if (ap.equalsIgnoreCase("pm") && hr < 12) hr += 12;
                    if (ap.equalsIgnoreCase("am") && hr == 12) hr = 0;
                }
                return replyTool(out, phone.setAlarm(hr, min, "Ultron Alarm"), "phone:alarm", "CHRONOS", null);
            }
            Matcher mtimerBn = Pattern.compile("(\\d+)\\s*(মিনিট|সেকেন্ড).*?টাইমার").matcher(norm);
            Matcher mtimer = Pattern.compile("(?i)(?:timer|টাইমার).*?(\\d+)\\s*(s|sec|second|seconds|m|min|mins|minute|minutes|সেকেন্ড|মিনিট)?").matcher(norm);
            if (mtimerBn.find()) {
                int val = Integer.parseInt(mtimerBn.group(1));
                return replyTool(out, phone.setTimer(mtimerBn.group(2).contains("মিনিট") ? val * 60 : val, "Ultron Timer"), "phone:timer", "CHRONOS", null);
            } else if (mtimer.find()) {
                int val = Integer.parseInt(mtimer.group(1));
                String u = mtimer.group(2) == null ? "m" : mtimer.group(2).toLowerCase(Locale.ROOT);
                return replyTool(out, phone.setTimer((u.startsWith("s") || u.contains("সেকেন্ড")) ? val : val * 60, "Ultron Timer"), "phone:timer", "CHRONOS", null);
            }
            // Call / Dialer (safe: resolves contact names, never auto-places call)
            Matcher mcall = Pattern.compile("(?i)^(?:call|dial|কল)\\s+(.+)$").matcher(norm);
            if (mcall.find()) return replyTool(out, phone.openDialer(mcall.group(1)), "phone:dialer", "PILOT", null);
            Matcher msms = Pattern.compile("(?i)^(?:sms|text|মেসেজ)\\s+([0-9+\\-]+)(?:\\s+(.+))?$").matcher(norm);
            if (msms.find()) return replyTool(out, phone.openSms(msms.group(1), msms.group(2) == null ? "" : msms.group(2)), "phone:sms_draft", "PILOT", null);
            Matcher myt = Pattern.compile("(?i)^(?:youtube|ইউটিউব)(?:\\s+search|\\s+play|\\s+খোলো|\\s+এ)?\\s+(.+)$").matcher(norm);
            if (myt.find()) return replyTool(out, phone.openYouTube(myt.group(1)), "phone:youtube", "SEARCH", null);
            Matcher mmap = Pattern.compile("(?i)^(?:map|maps|ম্যাপ|ম্যাপস)\\s+(.+)$").matcher(norm);
            if (mmap.find()) return replyTool(out, phone.openMaps(mmap.group(1)), "phone:maps", "SEARCH", null);
            Matcher msearch = Pattern.compile("(?i)^(?:search|google|সার্চ)\\s+(.+)$").matcher(norm);
            if (msearch.find()) return replyTool(out, phone.webSearch(msearch.group(1)), "phone:search", "SEARCH", null);
            Matcher mopenEn = Pattern.compile("(?i)^(?:open|launch|start)\\s+(.+)$").matcher(norm);
            Matcher mopenBn = Pattern.compile("^(.+?)\\s*(?:খোলো|খুলুন|চালু করো|ওপেন করো)$").matcher(norm);
            if (mopenEn.find()) {
                String target = mopenEn.group(1).trim();
                if (target.matches("(?i)^https?://.+") || target.matches("^[a-zA-Z0-9-]+\\.[a-zA-Z]{2,}(/.*)?$")) {
                    return replyTool(out, phone.openUrl(target), "phone:url", "SEARCH", null);
                }
                return replyTool(out, phone.openApp(target), "phone:open_app", "PILOT", null);
            } else if (mopenBn.find()) {
                return replyTool(out, phone.openApp(mopenBn.group(1).trim()), "phone:open_app", "PILOT", null);
            }

            if (low.matches(".*\\b(time|date|clock|সময়|সময় কত|কয়টা|তারিখ)\\b.*") && norm.split("\\s+").length <= 6) {
                return replyTool(out, phone.getTimeString(bn), "tool:time_now", "IDLE", null);
            }
            if (low.matches(".*\\b(status|chronos|battery|health|ram|ip|স্ট্যাটাস|ব্যাটারি)\\b.*") && norm.split("\\s+").length <= 5) {
                return replyTool(out, getChronosStatus(bn), "tool:chronos_status", "CHRONOS", null);
            }
            Matcher mc = Pattern.compile("^(?i)(?:calc|calculate|math|compute|হিসাব)\\s+(.+)$").matcher(norm);
            if (mc.find()) {
                String expr = mc.group(1).replace("×", "*").replace("÷", "/");
                String r;
                try {
                    double val = MathEval.eval(expr);
                    r = (val == Math.rint(val)) ? (expr + " = " + (long) val) : String.format(Locale.US, "%s = %.6g", expr, val);
                } catch (Exception e) { r = "Invalid math expression: " + e.getMessage(); }
                return replyTool(out, r, "tool:calculator", "CODE", null);
            }
            // Media playback fast-path (BN + EN)
            if (low.matches(".*(next song|next track|পরের গান|পরবর্তী গান).*"))
                return replyTool(out, phone.mediaControl("next"), "phone:media", "OK", null);
            if (low.matches(".*(previous song|prev song|আগের গান).*"))
                return replyTool(out, phone.mediaControl("prev"), "phone:media", "OK", null);
            if (low.matches(".*(pause music|pause song|গান পজ|গান থামাও|পজ করো).*"))
                return replyTool(out, phone.mediaControl("pause"), "phone:media", "OK", null);
            if (low.matches(".*(play music|resume music|গান চালাও|প্লে করো).*"))
                return replyTool(out, phone.mediaControl("play"), "phone:media", "OK", null);

            Matcher mw = Pattern.compile("^(?i)(?:weather|forecast|আবহাওয়া|আবহাওয়া)(?:\\s+in|\\s+for)?\\s*(.*)$").matcher(norm);
            if (mw.find() && norm.split("\\s+").length <= 6) {
                return replyTool(out, fetchWeather(mw.group(1).trim()), "tool:weather_report", "SEARCH", null);
            }
            Matcher ma = Pattern.compile("^(?i)(?:audit|scan|ssl|network audit)\\s+([a-zA-Z0-9.\\-:]+)$").matcher(norm);
            if (ma.find()) return replyTool(out, NetworkTools.auditHost(ma.group(1)), "tool:network_auditor", "AUDIT", null);
            Matcher mh = Pattern.compile("^(?i)(?:headers|hdr)\\s+(\\S+)$").matcher(norm);
            if (mh.find()) return replyTool(out, NetworkTools.checkSecurityHeaders(mh.group(1)), "tool:http_headers", "AUDIT", null);
            if (low.equals("lan probe") || low.equals("lan scan") || low.equals("local scan")) {
                return replyTool(out, NetworkTools.probeLocalGateway(phone.getLocalIp()), "tool:lan_probe", "AUDIT", null);
            }
            Matcher mrem = Pattern.compile("^(?i)remind(?:\\s+me)?\\s+(?:in\\s+(\\d+(?:\\.\\d+)?)\\s*(?:m|min|mins|minute|minutes)\\s+)?(.+)$").matcher(norm);
            if (mrem.find()) {
                double mins = mrem.group(1) != null ? Double.parseDouble(mrem.group(1)) : 5.0;
                String msg = mrem.group(2).trim();
                long id = db.addReminder(msg, mins);
                scheduleReminderAlarm(id, msg, mins);
                pushUndo("reminder #" + id, () -> db.deleteReminder(id));
                return replyTool(out, bn ? ("রিমাইন্ডার সেট করা হয়েছে (" + (int) mins + " মিনিট): " + msg)
                        : ("Reminder set for " + (int) mins + " min: " + msg), "tool:reminder_add", "CHRONOS", null);
            }
            Matcher mnote = Pattern.compile("^(?i)note\\s+([^:]+?):\\s*(.+)$").matcher(raw);
            if (mnote.find()) {
                long nid = db.addNote(mnote.group(1), mnote.group(2));
                pushUndo("note #" + nid, () -> db.deleteNote(nid));
                return replyTool(out, "Saved note #" + nid + ": " + mnote.group(1).trim(), "tool:note_add", "MEMORY", null);
            }
            Matcher mm = Pattern.compile("^(?i)remember\\s+([^:]+?)(?::\\s*(.+))?$").matcher(raw);
            if (mm.find()) {
                String ent = mm.group(1).trim();
                String info = mm.group(2) != null ? mm.group(2).trim() : "Saved on Android";
                long nid = db.upsertNode(ent, "concept", ent, info);
                db.addMemory(ent + ": " + info);
                pushUndo("Cerebro node '" + ent + "'", () -> db.deleteNode(nid));
                return replyTool(out, "Stored in Cerebro Graph: '" + ent + "'.", "tool:cerebro_remember", "MEMORY", null);
            }
            Matcher mrec = Pattern.compile("^(?i)(?:recall|cerebro|search memory)\\s+(.+)$").matcher(raw);
            if (mrec.find()) {
                JSONArray hits = db.semanticQuery(mrec.group(1).trim(), 5);
                StringBuilder sb = new StringBuilder();
                if (hits.length() == 0) sb.append("No Cerebro matches for '").append(mrec.group(1).trim()).append("'.");
                else {
                    sb.append("Cerebro Graph Matches:\n");
                    for (int i = 0; i < hits.length(); i++) {
                        JSONObject h = hits.getJSONObject(i);
                        sb.append("- ").append(h.getString("label")).append(" (").append(h.getDouble("score"))
                                .append("): ").append(h.optString("info")).append("\n");
                    }
                }
                return replyTool(out, sb.toString().trim(), "tool:cerebro_recall", "MEMORY", null);
            }
            Matcher mp = Pattern.compile("^(?i)pilot(?:\\s+mode)?[:,.\\s]+(.+)$").matcher(raw);
            if (mp.find()) {
                JSONObject pr = planPilot(mp.group(1).trim());
                StringBuilder sb = new StringBuilder("[PILOT: ").append(pr.optString("status").toUpperCase(Locale.ROOT)).append("]\n");
                sb.append("Goal: ").append(pr.optString("goal")).append("\n");
                if (pr.has("reason")) sb.append(pr.optString("reason"));
                JSONArray st = pr.optJSONArray("steps");
                if (st != null) {
                    for (int i = 0; i < st.length(); i++) {
                        JSONObject s = st.getJSONObject(i);
                        sb.append("  ").append(s.getInt("index")).append(". [").append(s.getString("kind"))
                                .append("] ").append(s.getString("label")).append("\n");
                    }
                }
                return replyTool(out, sb.toString().trim(), "tool:pilot_plan", "PILOT", null);
            }

            // Custom Prometheus tools
            JSONArray plugins = db.listPlugins();
            for (int i = 0; i < plugins.length(); i++) {
                JSONObject p = plugins.getJSONObject(i);
                String pname = p.getString("name");
                if (low.startsWith(pname.toLowerCase(Locale.ROOT))) {
                    String arg = raw.substring(Math.min(raw.length(), pname.length())).trim();
                    String r = p.getString("template_reply").replace("{query}", arg.isEmpty() ? "(none)" : arg);
                    return replyTool(out, r, "plugin:" + pname, "CODE", null);
                }
            }

            // If a Live voice session is open, inject text right into it!
            if (liveBrain.isLiveActive()) {
                liveBrain.sendLiveText(safeIn.text);
                return out.put("reply", "[Sent to active Gemini 4 Live voice session]")
                        .put("provider", liveBrain.getModel())
                        .put("status", "LIVE")
                        .put("streamed", true);
            }

            // Offline / Local mode routes straight to Ollama Local worker agent
            if (isOfflineMode()) {
                JSONObject localRes = agents.runAgent(AgentOrchestrator.AGENT_OLLAMA, safeIn.text, "");
                boolean ok = localRes.optBoolean("ok", false);
                String reply = ok ? localRes.optString("reply", "") : localRes.optString("error", "Local Ollama server unreachable.");
                lastMode = ok ? "SPEAKING" : "ALERT";
                db.addChat("assistant", reply, "ollama (local)", currentSessionId);
                db.logAudit("brain:ollama_local", ok ? "ok" : "error", "local", reply);
                return out.put("reply", reply)
                        .put("provider", "ollama (local)")
                        .put("status", lastMode)
                        .put("redacted", new JSONArray(safeIn.types));
            }

            // MAIN BRAIN ONLY: Gemini 4 Live (orchestrates nvidia / openrouter / ollama agents + all internal tools!)
            JSONObject brainRes = liveBrain.askLiveText(buildBrainSystemInstruction(safeIn.text), safeIn.text);
            String reply = brainRes.optString("reply", "");
            boolean ok = brainRes.optBoolean("ok", false);
            JSONArray used = brainRes.optJSONArray("agents_used");
            String provLabel = ok ? liveBrain.getModel() : "gemini-4-live (offline)";
            if (ok && used != null && used.length() > 0) {
                List<String> names = new ArrayList<>();
                for (int i = 0; i < used.length(); i++) names.add(used.optString(i));
                provLabel = liveBrain.getModel() + " → " + String.join(", ", names);
            }
            lastMode = ok ? "SPEAKING" : "ALERT";
            db.addChat("assistant", reply, provLabel, currentSessionId);
            db.logAudit("brain:gemini4_live", ok ? "ok" : "error", "brain", provLabel);
            return out.put("reply", reply)
                    .put("provider", provLabel)
                    .put("status", lastMode)
                    .put("agents_used", used == null ? new JSONArray() : used)
                    .put("redacted", new JSONArray(safeIn.types));
        } catch (Exception e) {
            try { return out.put("reply", "Error: " + e.getMessage()).put("provider", "error").put("status", "ALERT"); }
            catch (Exception ignored) { return out; }
        }
    }

    private JSONObject replyTool(JSONObject out, String reply, String provider, String status, JSONObject ui) throws Exception {
        lastMode = status;
        db.addChat("assistant", reply, provider, currentSessionId);
        out.put("reply", reply).put("provider", provider).put("status", status);
        if (ui != null) out.put("ui", ui);
        return out;
    }

    private String fetchWeather(String city) {
        try {
            String target = (city == null ? "" : city.trim());
            if (target.isEmpty()) {
                JSONObject loc = phone.getLocationJson();
                if (loc.optBoolean("ok", false)) {
                    target = String.format(Locale.US, "%.4f,%.4f", loc.optDouble("lat"), loc.optDouble("lon"));
                } else {
                    target = "Dhaka";
                }
            }
            String enc = URLEncoder.encode(target, "UTF-8");
            return "Weather: " + httpGet("https://wttr.in/" + enc + "?format=3", 8000).trim();
        } catch (Exception e) {
            return "Weather unavailable (offline?): " + e.getMessage();
        }
    }

    private String httpGet(String urlStr, int timeoutMs) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("GET");
        conn.setRequestProperty("User-Agent", "UltronNexusAndroid/2.1");
        conn.setConnectTimeout(timeoutMs);
        conn.setReadTimeout(timeoutMs);
        try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line).append("\n");
            return sb.toString();
        } finally {
            conn.disconnect();
        }
    }

    static final class MathEval {
        private final String s;
        private int pos = -1, ch;
        private MathEval(String s) { this.s = s; }
        static double eval(String expr) { return new MathEval(expr).parse(); }
        private void nextChar() { ch = (++pos < s.length()) ? s.charAt(pos) : -1; }
        private boolean eat(int c) {
            while (ch == ' ') nextChar();
            if (ch == c) { nextChar(); return true; }
            return false;
        }
        private double parse() {
            nextChar();
            double x = parseExpression();
            if (pos < s.length()) throw new RuntimeException("Unexpected: " + (char) ch);
            return x;
        }
        private double parseExpression() {
            double x = parseTerm();
            while (true) {
                if (eat('+')) x += parseTerm();
                else if (eat('-')) x -= parseTerm();
                else return x;
            }
        }
        private double parseTerm() {
            double x = parseFactor();
            while (true) {
                if (eat('*')) x *= parseFactor();
                else if (eat('/')) x /= parseFactor();
                else if (eat('%')) x %= parseFactor();
                else return x;
            }
        }
        private double parseFactor() {
            if (eat('+')) return parseFactor();
            if (eat('-')) return -parseFactor();
            double x;
            int start = pos;
            if (eat('(')) {
                x = parseExpression();
                if (!eat(')')) throw new RuntimeException("Missing ')'");
            } else if ((ch >= '0' && ch <= '9') || ch == '.') {
                while ((ch >= '0' && ch <= '9') || ch == '.') nextChar();
                x = Double.parseDouble(s.substring(start, pos));
            } else {
                throw new RuntimeException("Unexpected char: " + (char) ch);
            }
            if (eat('^')) x = Math.pow(x, parseFactor());
            return x;
        }
    }
}
