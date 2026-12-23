package com.ultron.nexus;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Unified on-device SQLite store combining:
 * - Project Cerebro Knowledge Graph (nodes, edges, pure-Java TF-IDF cosine RAG)
 * - Chat history & Personal memories
 * - Notes & Reminders
 * - Security Audit Log
 * - Project Prometheus custom tools/plugins
 */
public final class UltronDb extends SQLiteOpenHelper {
    private static final String DB_NAME = "ultron_nexus_v2.db";
    private static final int DB_VER = 2;

    public UltronDb(Context context) {
        super(context, DB_NAME, null, DB_VER);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS chat (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "role TEXT NOT NULL, content TEXT NOT NULL, " +
                "provider TEXT NOT NULL DEFAULT '', ts REAL NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS nodes (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "entity TEXT NOT NULL UNIQUE, node_type TEXT NOT NULL DEFAULT 'concept', " +
                "label TEXT NOT NULL, info TEXT NOT NULL DEFAULT '', ts REAL NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS edges (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "source_id INTEGER NOT NULL, target_id INTEGER NOT NULL, " +
                "relation TEXT NOT NULL DEFAULT 'related_to', ts REAL NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS reminders (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "message TEXT NOT NULL, due_ts REAL NOT NULL, " +
                "done INTEGER NOT NULL DEFAULT 0, ts REAL NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS audit (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "action TEXT NOT NULL, status TEXT NOT NULL, " +
                "source TEXT NOT NULL, preview TEXT NOT NULL, ts REAL NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS plugins (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "name TEXT NOT NULL UNIQUE, description TEXT NOT NULL DEFAULT '', " +
                "template_reply TEXT NOT NULL, ts REAL NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS memories (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "fact TEXT NOT NULL, ts REAL NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS notes (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "title TEXT NOT NULL, body TEXT NOT NULL, ts REAL NOT NULL)");
        ensureExtraSchema(db);
    }

    private void ensureExtraSchema(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS routines (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "title TEXT NOT NULL, hour INTEGER NOT NULL, minute INTEGER NOT NULL, " +
                "action_type TEXT NOT NULL DEFAULT 'briefing', enabled INTEGER NOT NULL DEFAULT 0, ts REAL NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS chat_sessions (" +
                "id TEXT PRIMARY KEY, title TEXT NOT NULL, updated_at REAL NOT NULL)");
        try { db.execSQL("ALTER TABLE chat ADD COLUMN session_id TEXT NOT NULL DEFAULT 'default'"); }
        catch (Exception ignored) {}
    }

    @Override
    public void onOpen(SQLiteDatabase db) {
        super.onOpen(db);
        if (!db.isReadOnly()) ensureExtraSchema(db);
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        onCreate(db);
    }

    public void seedIfEmpty() {
        JSONObject g = getGraph();
        JSONArray n = g.optJSONArray("nodes");
        if (n != null && n.length() > 0) return;

        long root = upsertNode("Ultron Nexus", "system", "Ultron Nexus", "Unified mobile AI assistant combining OpenUltron and Ultron-main.");
        long ou = upsertNode("OpenUltron", "source", "OpenUltron", "Local-first privacy architecture, Pilot safety planner, Voice ID, secret redaction.");
        long um = upsertNode("Ultron-main", "source", "Ultron-main", "Project Cerebro graph, Prometheus tool studio, Chronos telemetry, Network Auditor.");
        upsertNode("Cerebro Graph", "module", "Cerebro", "On-device SQLite Knowledge Graph with TF-IDF cosine semantic RAG recall.");
        upsertNode("Security Shield", "module", "Shield", "Automatic redaction for API keys, JWTs, private keys, OTPs, and Luhn cards + injection guard.");
        upsertNode("Pilot Planner", "module", "Pilot", "Safety-gated automation planner with risk confirmation and emergency STOP.");
        upsertNode("Prometheus", "module", "Prometheus", "Custom command studio for instant on-device tool creation.");
        upsertNode("Chronos", "module", "Chronos", "Live device telemetry: battery, RAM, storage, network, and reminders.");

        linkEntities("Ultron Nexus", "OpenUltron", "built_from");
        linkEntities("Ultron Nexus", "Ultron-main", "built_from");
        linkEntities("OpenUltron", "Security Shield", "provides");
        linkEntities("OpenUltron", "Pilot Planner", "provides");
        linkEntities("Ultron-main", "Cerebro Graph", "provides");
        linkEntities("Ultron-main", "Prometheus", "provides");
        linkEntities("Ultron-main", "Chronos", "provides");
        if (root > 0 && ou > 0 && um > 0) {
            logAudit("seed_graph", "ok", "system", "Initialized Cerebro Knowledge Graph");
        }
    }

    // ---------- Chat ----------
    public void addChat(String role, String content, String provider) {
        addChat(role, content, provider, "default");
    }

    public void addChat(String role, String content, String provider, String sessionId) {
        String sid = (sessionId == null || sessionId.trim().isEmpty()) ? "default" : sessionId.trim();
        String safe = SecurityShield.redact(content).text;
        double now = System.currentTimeMillis() / 1000.0;
        ContentValues cv = new ContentValues();
        cv.put("role", role);
        cv.put("content", safe);
        cv.put("provider", provider == null ? "" : provider);
        cv.put("session_id", sid);
        cv.put("ts", now);
        getWritableDatabase().insert("chat", null, cv);

        // Keep chat_sessions index fresh
        try (Cursor c = getReadableDatabase().rawQuery("SELECT title FROM chat_sessions WHERE id = ?", new String[]{sid})) {
            ContentValues sv = new ContentValues();
            sv.put("id", sid);
            sv.put("updated_at", now);
            if (!c.moveToFirst()) {
                String t = "user".equals(role)
                        ? (safe.length() > 38 ? safe.substring(0, 38) + "…" : safe)
                        : "Conversation";
                sv.put("title", t.isEmpty() ? "Conversation" : t);
                getWritableDatabase().insertWithOnConflict("chat_sessions", null, sv, SQLiteDatabase.CONFLICT_REPLACE);
            } else {
                getWritableDatabase().update("chat_sessions", sv, "id = ?", new String[]{sid});
            }
        } catch (Exception ignored) {}
    }

    public JSONArray recentChat(int limit) {
        return recentChatForSession("default", limit);
    }

    public JSONArray recentChatForSession(String sessionId, int limit) {
        String sid = (sessionId == null || sessionId.trim().isEmpty()) ? "default" : sessionId.trim();
        List<JSONObject> list = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT role, content, provider, ts FROM chat WHERE session_id = ? ORDER BY id DESC LIMIT ?",
                new String[]{sid, String.valueOf(limit)})) {
            while (c.moveToNext()) {
                JSONObject o = new JSONObject();
                o.put("role", c.getString(0));
                o.put("content", c.getString(1));
                o.put("provider", c.getString(2));
                o.put("ts", c.getDouble(3));
                list.add(o);
            }
        } catch (Exception ignored) {}
        Collections.reverse(list);
        JSONArray arr = new JSONArray();
        for (JSONObject o : list) arr.put(o);
        return arr;
    }

    public JSONArray listChatSessions() {
        JSONArray arr = new JSONArray();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id, title, updated_at FROM chat_sessions ORDER BY updated_at DESC LIMIT 30", null)) {
            while (c.moveToNext()) {
                arr.put(new JSONObject()
                        .put("id", c.getString(0))
                        .put("title", c.getString(1))
                        .put("updated_at", c.getDouble(2)));
            }
        } catch (Exception ignored) {}
        return arr;
    }

    public String createChatSession(String title) {
        String sid = "s_" + System.currentTimeMillis();
        ContentValues cv = new ContentValues();
        cv.put("id", sid);
        cv.put("title", (title == null || title.trim().isEmpty()) ? "নতুন চ্যাট" : title.trim());
        cv.put("updated_at", System.currentTimeMillis() / 1000.0);
        getWritableDatabase().insertWithOnConflict("chat_sessions", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
        return sid;
    }

    public void deleteChatSession(String sessionId) {
        if (sessionId == null || sessionId.isEmpty()) return;
        getWritableDatabase().delete("chat", "session_id = ?", new String[]{sessionId});
        getWritableDatabase().delete("chat_sessions", "id = ?", new String[]{sessionId});
    }

    public JSONArray searchChat(String query, int limit) {
        JSONArray arr = new JSONArray();
        String q = (query == null ? "" : query.trim());
        if (q.isEmpty()) return arr;
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT session_id, role, content, ts FROM chat WHERE content LIKE ? ORDER BY id DESC LIMIT ?",
                new String[]{"%" + q + "%", String.valueOf(Math.max(1, limit))})) {
            while (c.moveToNext()) {
                arr.put(new JSONObject()
                        .put("session_id", c.getString(0))
                        .put("role", c.getString(1))
                        .put("content", c.getString(2))
                        .put("ts", c.getDouble(3)));
            }
        } catch (Exception ignored) {}
        return arr;
    }

    public void clearChat() {
        clearChatSession("default");
    }

    public void clearChatSession(String sessionId) {
        String sid = (sessionId == null || sessionId.trim().isEmpty()) ? "default" : sessionId.trim();
        getWritableDatabase().delete("chat", "session_id = ?", new String[]{sid});
        getWritableDatabase().delete("chat_sessions", "id = ?", new String[]{sid});
    }

    // ---------- Cerebro Graph ----------
    public long upsertNode(String entity, String nodeType, String label, String info) {
        String ent = (entity == null ? "" : entity).trim();
        if (ent.isEmpty()) return -1;
        String safeInfo = SecurityShield.redact(info == null ? "" : info).text;
        String safeLabel = (label == null || label.trim().isEmpty()) ? ent : label.trim();
        String safeType = (nodeType == null || nodeType.trim().isEmpty()) ? "concept" : nodeType.trim();
        SQLiteDatabase db = getWritableDatabase();

        long existing = findNodeId(ent);
        ContentValues cv = new ContentValues();
        cv.put("entity", ent);
        cv.put("node_type", safeType);
        cv.put("label", safeLabel);
        cv.put("info", safeInfo);
        cv.put("ts", System.currentTimeMillis() / 1000.0);
        if (existing > 0) {
            db.update("nodes", cv, "id = ?", new String[]{String.valueOf(existing)});
            return existing;
        }
        return db.insert("nodes", null, cv);
    }

    public long findNodeId(String entity) {
        if (entity == null) return -1;
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id FROM nodes WHERE lower(entity) = lower(?) OR lower(label) = lower(?) LIMIT 1",
                new String[]{entity.trim(), entity.trim()})) {
            if (c.moveToFirst()) return c.getLong(0);
        } catch (Exception ignored) {}
        return -1;
    }

    public void deleteNode(long id) {
        SQLiteDatabase db = getWritableDatabase();
        db.delete("edges", "source_id = ? OR target_id = ?", new String[]{String.valueOf(id), String.valueOf(id)});
        db.delete("nodes", "id = ?", new String[]{String.valueOf(id)});
    }

    public void linkEntities(String src, String dst, String relation) {
        if (src == null || src.trim().isEmpty() || dst == null || dst.trim().isEmpty()) return;
        long sid = findNodeId(src);
        if (sid <= 0) sid = upsertNode(src, "concept", src, "");
        long tid = findNodeId(dst);
        if (tid <= 0) tid = upsertNode(dst, "concept", dst, "");
        if (sid <= 0 || tid <= 0 || sid == tid) return;
        ContentValues cv = new ContentValues();
        cv.put("source_id", sid);
        cv.put("target_id", tid);
        cv.put("relation", (relation == null || relation.trim().isEmpty()) ? "related_to" : relation.trim());
        cv.put("ts", System.currentTimeMillis() / 1000.0);
        getWritableDatabase().insert("edges", null, cv);
    }

    public JSONObject getGraph() {
        JSONArray nodes = new JSONArray();
        JSONArray edges = new JSONArray();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id, entity, node_type, label, info FROM nodes ORDER BY id ASC LIMIT 80", null)) {
            while (c.moveToNext()) {
                JSONObject o = new JSONObject();
                o.put("id", c.getLong(0));
                o.put("entity", c.getString(1));
                o.put("node_type", c.getString(2));
                o.put("label", c.getString(3));
                o.put("info", c.getString(4));
                nodes.put(o);
            }
        } catch (Exception ignored) {}
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id, source_id, target_id, relation FROM edges ORDER BY id ASC LIMIT 160", null)) {
            while (c.moveToNext()) {
                JSONObject o = new JSONObject();
                o.put("id", c.getLong(0));
                o.put("source_id", c.getLong(1));
                o.put("target_id", c.getLong(2));
                o.put("relation", c.getString(3));
                edges.put(o);
            }
        } catch (Exception ignored) {}
        JSONObject out = new JSONObject();
        try {
            out.put("nodes", nodes);
            out.put("edges", edges);
        } catch (Exception ignored) {}
        return out;
    }

    private static List<String> tokenize(String text) {
        List<String> toks = new ArrayList<>();
        if (text == null) return toks;
        String clean = text.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}\\s]+", " ");
        for (String w : clean.split("\\s+")) {
            if (w.length() >= 2) toks.add(w);
        }
        return toks;
    }

    /** Pure-Java TF-IDF cosine similarity semantic search over Cerebro nodes. */
    public JSONArray semanticQuery(String query, int limit) {
        List<String> qToks = tokenize(query);
        JSONArray res = new JSONArray();
        if (qToks.isEmpty()) return res;

        List<long[]> ids = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        List<String> types = new ArrayList<>();
        List<String> infos = new ArrayList<>();
        List<List<String>> docs = new ArrayList<>();

        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id, label, node_type, info, entity FROM nodes", null)) {
            while (c.moveToNext()) {
                ids.add(new long[]{c.getLong(0)});
                labels.add(c.getString(1));
                types.add(c.getString(2));
                infos.add(c.getString(3));
                docs.add(tokenize(c.getString(4) + " " + c.getString(1) + " " + c.getString(2) + " " + c.getString(3)));
            }
        } catch (Exception ignored) {}

        int nDocs = docs.size();
        if (nDocs == 0) return res;

        Map<String, Integer> df = new HashMap<>();
        for (List<String> d : docs) {
            Set<String> seen = new HashSet<>(d);
            for (String w : seen) df.put(w, df.getOrDefault(w, 0) + 1);
        }

        Map<String, Double> qVec = new HashMap<>();
        for (String w : qToks) {
            double idf = Math.log((nDocs + 1.0) / (df.getOrDefault(w, 0) + 1.0)) + 1.0;
            qVec.put(w, qVec.getOrDefault(w, 0.0) + idf);
        }
        double qNorm = norm(qVec);

        List<JSONObject> scored = new ArrayList<>();
        for (int i = 0; i < nDocs; i++) {
            Map<String, Double> dVec = new HashMap<>();
            for (String w : docs.get(i)) {
                double idf = Math.log((nDocs + 1.0) / (df.getOrDefault(w, 0) + 1.0)) + 1.0;
                dVec.put(w, dVec.getOrDefault(w, 0.0) + idf);
            }
            double dNorm = norm(dVec);
            double dot = 0.0;
            for (Map.Entry<String, Double> e : qVec.entrySet()) {
                Double dv = dVec.get(e.getKey());
                if (dv != null) dot += e.getValue() * dv;
            }
            double score = (qNorm > 0 && dNorm > 0) ? (dot / (qNorm * dNorm)) : 0.0;
            if (score > 0.04) {
                try {
                    JSONObject o = new JSONObject();
                    o.put("id", ids.get(i)[0]);
                    o.put("label", labels.get(i));
                    o.put("node_type", types.get(i));
                    o.put("info", infos.get(i));
                    o.put("score", Math.round(score * 1000.0) / 1000.0);
                    scored.add(o);
                } catch (Exception ignored) {}
            }
        }
        scored.sort(Comparator.comparingDouble((JSONObject o) -> o.optDouble("score", 0)).reversed());
        for (int i = 0; i < Math.min(limit, scored.size()); i++) res.put(scored.get(i));
        return res;
    }

    private static double norm(Map<String, Double> v) {
        double sum = 0.0;
        for (double x : v.values()) sum += x * x;
        return Math.sqrt(sum);
    }

    // ---------- Reminders ----------
    public long addReminder(String message, double minutesFromNow) {
        String safe = SecurityShield.redact(message == null ? "" : message.trim()).text;
        if (safe.isEmpty()) return -1;
        double now = System.currentTimeMillis() / 1000.0;
        double due = now + Math.max(0.5, minutesFromNow) * 60.0;
        ContentValues cv = new ContentValues();
        cv.put("message", safe);
        cv.put("due_ts", due);
        cv.put("done", 0);
        cv.put("ts", now);
        return getWritableDatabase().insert("reminders", null, cv);
    }

    public void markReminderDone(long id) {
        ContentValues cv = new ContentValues();
        cv.put("done", 1);
        getWritableDatabase().update("reminders", cv, "id = ?", new String[]{String.valueOf(id)});
    }

    public void deleteReminder(long id) {
        getWritableDatabase().delete("reminders", "id = ?", new String[]{String.valueOf(id)});
    }

    public int pendingReminderCount() {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT COUNT(*) FROM reminders WHERE done = 0", null)) {
            if (c.moveToFirst()) return c.getInt(0);
        } catch (Exception ignored) {}
        return 0;
    }

    public JSONArray listReminders() {
        JSONArray arr = new JSONArray();
        double now = System.currentTimeMillis() / 1000.0;
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id, message, due_ts, done FROM reminders ORDER BY done ASC, due_ts ASC LIMIT 50", null)) {
            while (c.moveToNext()) {
                JSONObject o = new JSONObject();
                double due = c.getDouble(2);
                boolean done = c.getInt(3) == 1;
                o.put("id", c.getLong(0));
                o.put("message", c.getString(1));
                o.put("due_ts", due);
                o.put("done", done);
                o.put("overdue", !done && due <= now);
                o.put("mins_left", Math.round((due - now) / 60.0));
                arr.put(o);
            }
        } catch (Exception ignored) {}
        return arr;
    }

    // ---------- Personal Memories ----------
    public long addMemory(String fact) {
        String safe = SecurityShield.redact(fact == null ? "" : fact).text.trim();
        if (safe.isEmpty()) return -1;
        ContentValues cv = new ContentValues();
        cv.put("fact", safe);
        cv.put("ts", System.currentTimeMillis() / 1000.0);
        return getWritableDatabase().insert("memories", null, cv);
    }

    public JSONArray listMemories(int limit) {
        JSONArray arr = new JSONArray();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id, fact, ts FROM memories ORDER BY id DESC LIMIT ?",
                new String[]{String.valueOf(limit)})) {
            while (c.moveToNext()) {
                JSONObject o = new JSONObject();
                o.put("id", c.getLong(0));
                o.put("fact", c.getString(1));
                o.put("ts", c.getDouble(2));
                arr.put(o);
            }
        } catch (Exception ignored) {}
        return arr;
    }

    public List<String> getMemoryTexts(int limit) {
        List<String> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT fact FROM memories ORDER BY id DESC LIMIT ?",
                new String[]{String.valueOf(limit)})) {
            while (c.moveToNext()) out.add(c.getString(0));
        } catch (Exception ignored) {}
        return out;
    }

    public void deleteMemory(long id) {
        getWritableDatabase().delete("memories", "id = ?", new String[]{String.valueOf(id)});
    }

    public void clearMemories() {
        getWritableDatabase().delete("memories", null, null);
    }

    // ---------- Notes ----------
    public long addNote(String title, String body) {
        String t = SecurityShield.redact(title == null ? "Note" : title.trim()).text;
        String b = SecurityShield.redact(body == null ? "" : body.trim()).text;
        if (b.isEmpty() && t.isEmpty()) return -1;
        ContentValues cv = new ContentValues();
        cv.put("title", t.isEmpty() ? "Note" : t);
        cv.put("body", b);
        cv.put("ts", System.currentTimeMillis() / 1000.0);
        return getWritableDatabase().insert("notes", null, cv);
    }

    public JSONArray listNotes() {
        JSONArray arr = new JSONArray();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id, title, body, ts FROM notes ORDER BY id DESC LIMIT 40", null)) {
            while (c.moveToNext()) {
                JSONObject o = new JSONObject();
                o.put("id", c.getLong(0));
                o.put("title", c.getString(1));
                o.put("body", c.getString(2));
                o.put("ts", c.getDouble(3));
                arr.put(o);
            }
        } catch (Exception ignored) {}
        return arr;
    }

    public void deleteNote(long id) {
        getWritableDatabase().delete("notes", "id = ?", new String[]{String.valueOf(id)});
    }

    public void updateNote(long id, String title, String body) {
        String t = SecurityShield.redact(title == null ? "Note" : title.trim()).text;
        String b = SecurityShield.redact(body == null ? "" : body.trim()).text;
        ContentValues cv = new ContentValues();
        cv.put("title", t.isEmpty() ? "Note" : t);
        cv.put("body", b);
        cv.put("ts", System.currentTimeMillis() / 1000.0);
        getWritableDatabase().update("notes", cv, "id = ?", new String[]{String.valueOf(id)});
    }

    // ---------- Audit Log ----------
    public void logAudit(String action, String status, String source, String preview) {
        String safe = SecurityShield.redact(preview == null ? "" : preview).text;
        if (safe.length() > 180) safe = safe.substring(0, 180);
        ContentValues cv = new ContentValues();
        cv.put("action", action == null ? "unknown" : action);
        cv.put("status", status == null ? "ok" : status);
        cv.put("source", source == null ? "android" : source);
        cv.put("preview", safe);
        cv.put("ts", System.currentTimeMillis() / 1000.0);
        getWritableDatabase().insert("audit", null, cv);
    }

    public JSONArray listAudit(int limit) {
        JSONArray arr = new JSONArray();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id, action, status, source, preview, ts FROM audit ORDER BY id DESC LIMIT ?",
                new String[]{String.valueOf(limit)})) {
            while (c.moveToNext()) {
                JSONObject o = new JSONObject();
                o.put("id", c.getLong(0));
                o.put("action", c.getString(1));
                o.put("status", c.getString(2));
                o.put("source", c.getString(3));
                o.put("preview", c.getString(4));
                o.put("ts", c.getDouble(5));
                arr.put(o);
            }
        } catch (Exception ignored) {}
        return arr;
    }

    public void clearAudit() {
        getWritableDatabase().delete("audit", null, null);
    }

    // ---------- Prometheus Custom Tools ----------
    public void savePlugin(String name, String description, String templateReply) {
        String cleanName = (name == null ? "" : name).trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]", "_");
        if (cleanName.isEmpty()) return;
        ContentValues cv = new ContentValues();
        cv.put("name", cleanName);
        cv.put("description", SecurityShield.redact(description == null ? "" : description).text);
        cv.put("template_reply", SecurityShield.redact(templateReply == null ? "" : templateReply).text);
        cv.put("ts", System.currentTimeMillis() / 1000.0);
        getWritableDatabase().insertWithOnConflict("plugins", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    public JSONArray listPlugins() {
        JSONArray arr = new JSONArray();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id, name, description, template_reply FROM plugins ORDER BY name ASC", null)) {
            while (c.moveToNext()) {
                JSONObject o = new JSONObject();
                o.put("id", c.getLong(0));
                o.put("name", c.getString(1));
                o.put("description", c.getString(2));
                o.put("template_reply", c.getString(3));
                arr.put(o);
            }
        } catch (Exception ignored) {}
        return arr;
    }

    public void deletePlugin(long id) {
        getWritableDatabase().delete("plugins", "id = ?", new String[]{String.valueOf(id)});
    }

    // ---------- Daily Recurring Routines ----------
    public void seedRoutinesIfEmpty() {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT COUNT(*) FROM routines", null)) {
            if (c.moveToFirst() && c.getInt(0) > 0) return;
        } catch (Exception ignored) { return; }
        addRoutine("সকালের ব্রিফিং", 8, 0, "briefing", false);
        addRoutine("রাতের স্লিপ মোড", 23, 30, "silent", false);
    }

    public long addRoutine(String title, int hour, int minute, String actionType, boolean enabled) {
        ContentValues cv = new ContentValues();
        cv.put("title", (title == null || title.trim().isEmpty()) ? "Routine" : title.trim());
        cv.put("hour", Math.max(0, Math.min(23, hour)));
        cv.put("minute", Math.max(0, Math.min(59, minute)));
        cv.put("action_type", (actionType == null || actionType.isEmpty()) ? "briefing" : actionType);
        cv.put("enabled", enabled ? 1 : 0);
        cv.put("ts", System.currentTimeMillis() / 1000.0);
        return getWritableDatabase().insert("routines", null, cv);
    }

    public void toggleRoutine(long id, boolean enabled) {
        ContentValues cv = new ContentValues();
        cv.put("enabled", enabled ? 1 : 0);
        getWritableDatabase().update("routines", cv, "id = ?", new String[]{String.valueOf(id)});
    }

    public void deleteRoutine(long id) {
        getWritableDatabase().delete("routines", "id = ?", new String[]{String.valueOf(id)});
    }

    public JSONArray listRoutines() {
        JSONArray arr = new JSONArray();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id, title, hour, minute, action_type, enabled FROM routines ORDER BY hour ASC, minute ASC", null)) {
            while (c.moveToNext()) {
                arr.put(new JSONObject()
                        .put("id", c.getLong(0))
                        .put("title", c.getString(1))
                        .put("hour", c.getInt(2))
                        .put("minute", c.getInt(3))
                        .put("action_type", c.getString(4))
                        .put("enabled", c.getInt(5) == 1));
            }
        } catch (Exception ignored) {}
        return arr;
    }
}
