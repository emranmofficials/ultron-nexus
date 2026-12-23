"""Project Cerebro — Pure-Python Knowledge Graph, Cosine RAG, FTS Recall & Reminders.

Inspired by Ultron-main's memory/cerebro_graph.py and workspace_recall.py,
rebuilt without NumPy so it runs out-of-the-box on Termux/Android Python 3.14.
Secrets are redacted via CredentialStripper before storing.
"""
from __future__ import annotations

import collections
import json
import math
import re
import sqlite3
import threading
import time
from typing import Any

from ultron_nexus.config import DB_PATH, ensure_dirs
from ultron_nexus.security.credentials import stripper
from ultron_nexus.security.undo import push_undo

_LOCK = threading.Lock()


def _conn() -> sqlite3.Connection:
    ensure_dirs()
    conn = sqlite3.connect(str(DB_PATH), timeout=10.0)
    conn.execute("PRAGMA journal_mode = WAL")
    conn.execute("PRAGMA foreign_keys = ON")
    conn.executescript(
        """
        CREATE TABLE IF NOT EXISTS cerebro_nodes (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            entity TEXT UNIQUE NOT NULL,
            node_type TEXT NOT NULL DEFAULT 'concept',
            label TEXT NOT NULL,
            properties TEXT NOT NULL DEFAULT '{}',
            created_at REAL NOT NULL,
            updated_at REAL NOT NULL
        );
        CREATE TABLE IF NOT EXISTS cerebro_edges (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            source_id INTEGER NOT NULL,
            target_id INTEGER NOT NULL,
            relation TEXT NOT NULL,
            weight REAL NOT NULL DEFAULT 1.0,
            created_at REAL NOT NULL,
            FOREIGN KEY(source_id) REFERENCES cerebro_nodes(id) ON DELETE CASCADE,
            FOREIGN KEY(target_id) REFERENCES cerebro_nodes(id) ON DELETE CASCADE
        );
        CREATE TABLE IF NOT EXISTS notes (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            title TEXT NOT NULL,
            content TEXT NOT NULL,
            tags TEXT NOT NULL DEFAULT '',
            created_at REAL NOT NULL
        );
        CREATE TABLE IF NOT EXISTS reminders (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            message TEXT NOT NULL,
            due_at REAL NOT NULL,
            done INTEGER NOT NULL DEFAULT 0,
            created_at REAL NOT NULL
        );
        CREATE TABLE IF NOT EXISTS chat_history (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            role TEXT NOT NULL,
            content TEXT NOT NULL,
            provider TEXT NOT NULL DEFAULT '',
            ts REAL NOT NULL
        );
        CREATE INDEX IF NOT EXISTS idx_cerebro_entity ON cerebro_nodes(entity);
        CREATE INDEX IF NOT EXISTS idx_edges_src ON cerebro_edges(source_id);
        CREATE INDEX IF NOT EXISTS idx_edges_tgt ON cerebro_edges(target_id);
        """
    )
    return conn


def _tokenize(text: str) -> list[str]:
    clean = (text or "").lower()
    words = re.findall(r"[\w\u0980-\u09ff-]{2,}", clean)
    trigrams = [clean[i : i + 3] for i in range(max(0, len(clean) - 2)) if " " not in clean[i : i + 3]]
    return words + trigrams[:50]


def _tf_vector(text: str) -> dict[str, float]:
    counts = collections.Counter(_tokenize(text))
    if not counts:
        return {}
    norm = math.sqrt(sum(v * v for v in counts.values()))
    if norm <= 1e-9:
        return {}
    return {k: v / norm for k, v in counts.items()}


def _cosine_sparse(a: dict[str, float], b: dict[str, float]) -> float:
    if not a or not b:
        return 0.0
    if len(a) > len(b):
        a, b = b, a
    return sum(val * b.get(tok, 0.0) for tok, val in a.items())


def upsert_node(entity: str, node_type: str = "concept", label: str = "", properties: dict[str, Any] | None = None) -> dict[str, Any]:
    clean_ent = stripper.redact((entity or "").strip().lower())
    if not clean_ent:
        raise ValueError("Entity name cannot be empty.")
    clean_type = (node_type or "concept").strip().lower()
    clean_label = stripper.redact((label or entity).strip())
    safe_props = stripper.redact(json.dumps(properties or {}, ensure_ascii=False))
    now = time.time()
    with _LOCK:
        conn = _conn()
        try:
            prev = conn.execute(
                "SELECT id, node_type, label, properties FROM cerebro_nodes WHERE entity = ?",
                (clean_ent,),
            ).fetchone()
            with conn:
                conn.execute(
                    """
                    INSERT INTO cerebro_nodes (entity, node_type, label, properties, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?)
                    ON CONFLICT(entity) DO UPDATE SET
                        node_type = excluded.node_type,
                        label = excluded.label,
                        properties = excluded.properties,
                        updated_at = excluded.updated_at
                    """,
                    (clean_ent, clean_type, clean_label, safe_props, now, now),
                )
                row = conn.execute(
                    "SELECT id, entity, node_type, label, properties FROM cerebro_nodes WHERE entity = ?",
                    (clean_ent,),
                ).fetchone()
            if prev is None:
                nid = row[0]
                push_undo(f"Cerebro node '{clean_label}'", lambda nid=nid: delete_node_by_id(nid))
            return {
                "id": row[0],
                "entity": row[1],
                "node_type": row[2],
                "label": row[3],
                "properties": json.loads(row[4]),
            }
        finally:
            conn.close()


def delete_node_by_id(node_id: int) -> str:
    with _LOCK:
        conn = _conn()
        try:
            with conn:
                conn.execute("DELETE FROM cerebro_nodes WHERE id = ?", (node_id,))
            return f"Removed node #{node_id}."
        finally:
            conn.close()


def link_entities(source: str, target: str, relation: str = "related_to", weight: float = 1.0) -> dict[str, Any]:
    s = upsert_node(source)
    t = upsert_node(target)
    rel = (relation or "related_to").strip().lower()[:60]
    w = float(weight)
    with _LOCK:
        conn = _conn()
        try:
            with conn:
                cur = conn.execute(
                    "INSERT INTO cerebro_edges (source_id, target_id, relation, weight, created_at) VALUES (?, ?, ?, ?, ?)",
                    (s["id"], t["id"], rel, w, time.time()),
                )
                eid = int(cur.lastrowid or 0)
            return {"id": eid, "source": s["entity"], "target": t["entity"], "relation": rel, "weight": w}
        finally:
            conn.close()


def get_graph(limit: int = 120) -> dict[str, Any]:
    with _LOCK:
        conn = _conn()
        try:
            nodes = [
                {
                    "id": r[0],
                    "entity": r[1],
                    "node_type": r[2],
                    "label": r[3],
                    "properties": json.loads(r[4]) if r[4] else {},
                }
                for r in conn.execute(
                    "SELECT id, entity, node_type, label, properties FROM cerebro_nodes ORDER BY updated_at DESC LIMIT ?",
                    (limit,),
                ).fetchall()
            ]
            node_ids = {n["id"] for n in nodes}
            edges = []
            for r in conn.execute(
                "SELECT id, source_id, target_id, relation, weight FROM cerebro_edges ORDER BY id DESC LIMIT 300"
            ).fetchall():
                if r[1] in node_ids and r[2] in node_ids:
                    edges.append({"id": r[0], "source_id": r[1], "target_id": r[2], "relation": r[3], "weight": r[4]})
            return {"nodes": nodes, "edges": edges}
        finally:
            conn.close()


def semantic_query(query: str, top_k: int = 5) -> list[dict[str, Any]]:
    q_vec = _tf_vector(query)
    if not q_vec:
        return []
    with _LOCK:
        conn = _conn()
        try:
            rows = conn.execute("SELECT id, entity, node_type, label, properties FROM cerebro_nodes").fetchall()
            scored = []
            for r in rows:
                text = f"{r[1]} {r[2]} {r[3]} {r[4]}"
                sim = _cosine_sparse(q_vec, _tf_vector(text))
                if sim > 0.0:
                    scored.append((sim, r))
            scored.sort(key=lambda x: x[0], reverse=True)
            out = []
            for sim, r in scored[:top_k]:
                nid = r[0]
                outgoing = conn.execute(
                    "SELECT e.relation, e.weight, n.entity, n.label FROM cerebro_edges e JOIN cerebro_nodes n ON e.target_id = n.id WHERE e.source_id = ?",
                    (nid,),
                ).fetchall()
                incoming = conn.execute(
                    "SELECT e.relation, e.weight, n.entity, n.label FROM cerebro_edges e JOIN cerebro_nodes n ON e.source_id = n.id WHERE e.target_id = ?",
                    (nid,),
                ).fetchall()
                out.append(
                    {
                        "id": nid,
                        "entity": r[1],
                        "node_type": r[2],
                        "label": r[3],
                        "properties": json.loads(r[4]) if r[4] else {},
                        "score": round(sim, 4),
                        "connections": (
                            [{"direction": "out", "relation": c[0], "weight": c[1], "entity": c[2], "label": c[3]} for c in outgoing]
                            + [{"direction": "in", "relation": c[0], "weight": c[1], "entity": c[2], "label": c[3]} for c in incoming]
                        ),
                    }
                )
            return out
        finally:
            conn.close()


def add_note(title: str, content: str, tags: str = "") -> dict[str, Any]:
    safe_title = stripper.redact((title or "Note").strip()[:120])
    safe_content = stripper.redact((content or "").strip())
    safe_tags = stripper.redact((tags or "").strip()[:120])
    now = time.time()
    with _LOCK:
        conn = _conn()
        try:
            with conn:
                cur = conn.execute(
                    "INSERT INTO notes (title, content, tags, created_at) VALUES (?, ?, ?, ?)",
                    (safe_title, safe_content, safe_tags, now),
                )
                nid = int(cur.lastrowid or 0)
            push_undo(f"note '{safe_title}'", lambda nid=nid: delete_note(nid))
            return {"id": nid, "title": safe_title, "content": safe_content, "tags": safe_tags, "created_at": now}
        finally:
            conn.close()


def delete_note(note_id: int) -> str:
    with _LOCK:
        conn = _conn()
        try:
            with conn:
                conn.execute("DELETE FROM notes WHERE id = ?", (note_id,))
            return f"Deleted note #{note_id}."
        finally:
            conn.close()


def search_notes(query: str = "", limit: int = 20) -> list[dict[str, Any]]:
    q = (query or "").strip().lower()
    with _LOCK:
        conn = _conn()
        try:
            if not q:
                rows = conn.execute(
                    "SELECT id, title, content, tags, created_at FROM notes ORDER BY id DESC LIMIT ?",
                    (limit,),
                ).fetchall()
            else:
                like = f"%{q}%"
                rows = conn.execute(
                    "SELECT id, title, content, tags, created_at FROM notes WHERE LOWER(title) LIKE ? OR LOWER(content) LIKE ? OR LOWER(tags) LIKE ? ORDER BY id DESC LIMIT ?",
                    (like, like, like, limit),
                ).fetchall()
            return [{"id": r[0], "title": r[1], "content": r[2], "tags": r[3], "created_at": r[4]} for r in rows]
        finally:
            conn.close()


def add_reminder(message: str, due_in_seconds: float) -> dict[str, Any]:
    safe_msg = stripper.redact((message or "").strip()[:300])
    now = time.time()
    due_at = now + max(1.0, float(due_in_seconds))
    with _LOCK:
        conn = _conn()
        try:
            with conn:
                cur = conn.execute(
                    "INSERT INTO reminders (message, due_at, done, created_at) VALUES (?, ?, 0, ?)",
                    (safe_msg, due_at, now),
                )
                rid = int(cur.lastrowid or 0)
            push_undo(f"reminder '{safe_msg[:40]}'", lambda rid=rid: delete_reminder(rid))
            return {"id": rid, "message": safe_msg, "due_at": due_at, "done": False}
        finally:
            conn.close()


def delete_reminder(rid: int) -> str:
    with _LOCK:
        conn = _conn()
        try:
            with conn:
                conn.execute("DELETE FROM reminders WHERE id = ?", (rid,))
            return f"Removed reminder #{rid}."
        finally:
            conn.close()


def list_reminders(include_done: bool = False) -> list[dict[str, Any]]:
    with _LOCK:
        conn = _conn()
        try:
            sql = "SELECT id, message, due_at, done, created_at FROM reminders"
            if not include_done:
                sql += " WHERE done = 0"
            sql += " ORDER BY due_at ASC LIMIT 50"
            rows = conn.execute(sql).fetchall()
            now = time.time()
            return [
                {
                    "id": r[0],
                    "message": r[1],
                    "due_at": r[2],
                    "due_in_seconds": round(r[2] - now, 1),
                    "overdue": (r[2] <= now and not r[3]),
                    "done": bool(r[3]),
                }
                for r in rows
            ]
        finally:
            conn.close()


def mark_reminder_done(rid: int) -> bool:
    with _LOCK:
        conn = _conn()
        try:
            with conn:
                cur = conn.execute("UPDATE reminders SET done = 1 WHERE id = ?", (rid,))
                return cur.rowcount > 0
        finally:
            conn.close()


def append_chat(role: str, content: str, provider: str = "") -> None:
    safe_content = stripper.redact(content or "")
    with _LOCK:
        conn = _conn()
        try:
            with conn:
                conn.execute(
                    "INSERT INTO chat_history (role, content, provider, ts) VALUES (?, ?, ?, ?)",
                    (role, safe_content, provider, time.time()),
                )
        finally:
            conn.close()


def recent_chat(limit: int = 20) -> list[dict[str, Any]]:
    with _LOCK:
        conn = _conn()
        try:
            rows = conn.execute(
                "SELECT role, content, provider, ts FROM chat_history ORDER BY id DESC LIMIT ?",
                (limit,),
            ).fetchall()
            return [{"role": r[0], "content": r[1], "provider": r[2], "ts": r[3]} for r in reversed(rows)]
        finally:
            conn.close()


def clear_chat() -> None:
    with _LOCK:
        conn = _conn()
        try:
            with conn:
                conn.execute("DELETE FROM chat_history")
        finally:
            conn.close()


def seed_default_graph() -> None:
    g = get_graph(limit=1)
    if g["nodes"]:
        return
    upsert_node("ultron nexus", "system", "Ultron Nexus", {"role": "Unified AI Core"})
    upsert_node("openultron", "source", "OpenUltron", {"origin": "OpenJarvis / Apache 2.0"})
    upsert_node("ultron-main", "source", "Ultron-main", {"origin": "51-tool desktop engine"})
    upsert_node("cerebro", "module", "Project Cerebro", {"engine": "SQLite Knowledge Graph"})
    upsert_node("prometheus", "module", "Project Prometheus", {"engine": "AST Hot-Load Synthesizer"})
    upsert_node("pilot", "module", "Pilot Engine", {"safety": "Esc×2 stop + confirm gate"})
    upsert_node("security", "module", "Security Shield", {"features": "Redaction + Injection + OwnerLock"})
    link_entities("ultron nexus", "openultron", "built_from", 1.0)
    link_entities("ultron nexus", "ultron-main", "merges_tools_from", 1.0)
    link_entities("ultron nexus", "cerebro", "remembers_via", 0.9)
    link_entities("ultron nexus", "prometheus", "evolves_via", 0.9)
    link_entities("ultron nexus", "pilot", "automates_via", 0.85)
    link_entities("ultron nexus", "security", "protected_by", 1.0)
