package com.ultron.nexus;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Exports and imports personal user data (Notes, Memories, Reminders, Cerebro nodes)
 * as clean JSON — intentionally excludes all API keys, tokens, and Owner Lock hashes.
 */
public final class BackupManager {
    private BackupManager() {}

    public static String exportJson(UltronDb db) throws Exception {
        JSONObject root = new JSONObject();
        root.put("app", "Ultron AI");
        root.put("version", "3.5.0");
        root.put("exported_at", System.currentTimeMillis() / 1000L);
        root.put("notes", db.listNotes());
        root.put("memories", db.listMemories(200));
        root.put("reminders", db.listReminders());
        root.put("routines", db.listRoutines());
        root.put("graph", db.getGraph());
        return root.toString(2);
    }

    public static JSONObject importJson(UltronDb db, String rawJson) {
        JSONObject out = new JSONObject();
        int nNotes = 0, nMems = 0, nRems = 0, nRoutines = 0, nNodes = 0;
        try {
            JSONObject root = new JSONObject(rawJson);
            JSONArray notes = root.optJSONArray("notes");
            if (notes != null) {
                for (int i = 0; i < notes.length(); i++) {
                    JSONObject o = notes.optJSONObject(i);
                    if (o != null && db.addNote(o.optString("title"), o.optString("body")) > 0) nNotes++;
                }
            }
            JSONArray mems = root.optJSONArray("memories");
            if (mems != null) {
                for (int i = 0; i < mems.length(); i++) {
                    JSONObject o = mems.optJSONObject(i);
                    if (o != null && db.addMemory(o.optString("fact")) > 0) nMems++;
                }
            }
            JSONArray rems = root.optJSONArray("reminders");
            if (rems != null) {
                long nowSec = System.currentTimeMillis() / 1000L;
                for (int i = 0; i < rems.length(); i++) {
                    JSONObject o = rems.optJSONObject(i);
                    if (o == null || o.optBoolean("done", false)) continue;
                    double mins = Math.max(1.0, (o.optDouble("due_ts", nowSec + 600) - nowSec) / 60.0);
                    if (db.addReminder(o.optString("message"), mins) > 0) nRems++;
                }
            }
            JSONObject g = root.optJSONObject("graph");
            if (g != null && g.optJSONArray("nodes") != null) {
                JSONArray nodes = g.getJSONArray("nodes");
                for (int i = 0; i < nodes.length(); i++) {
                    JSONObject n = nodes.optJSONObject(i);
                    if (n != null && db.upsertNode(n.optString("entity"), n.optString("node_type", "concept"),
                            n.optString("label"), n.optString("info")) > 0) nNodes++;
                }
            }
            JSONArray routines = root.optJSONArray("routines");
            if (routines != null) {
                for (int i = 0; i < routines.length(); i++) {
                    JSONObject r = routines.optJSONObject(i);
                    if (r != null && db.addRoutine(
                            r.optString("title", "Routine"),
                            r.optInt("hour", 8),
                            r.optInt("minute", 0),
                            r.optString("action_type", "briefing"),
                            r.optBoolean("enabled", false)) > 0) nRoutines++;
                }
            }
            return out.put("ok", true)
                    .put("notes", nNotes).put("memories", nMems)
                    .put("reminders", nRems).put("routines", nRoutines).put("nodes", nNodes);
        } catch (Exception e) {
            try { return out.put("ok", false).put("error", e.getMessage()); }
            catch (Exception ignored) { return out; }
        }
    }
}
