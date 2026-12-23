"""SQLite Action Audit Log (inspired by OpenUltron's /v1/ultron/actions audit trail).

Automatically redacts secrets before persisting entries.
"""
from __future__ import annotations

import json
import sqlite3
import threading
import time
from typing import Any

from ultron_nexus.config import DB_PATH, ensure_dirs
from ultron_nexus.security.credentials import stripper

_LOCK = threading.Lock()


def _conn() -> sqlite3.Connection:
    ensure_dirs()
    conn = sqlite3.connect(str(DB_PATH), timeout=10.0)
    conn.execute("PRAGMA journal_mode = WAL")
    conn.execute(
        """
        CREATE TABLE IF NOT EXISTS action_audit (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            ts REAL NOT NULL,
            action TEXT NOT NULL,
            source TEXT NOT NULL,
            status TEXT NOT NULL,
            params_json TEXT NOT NULL,
            result_preview TEXT NOT NULL,
            redacted_types TEXT NOT NULL,
            duration_ms REAL NOT NULL
        )
        """
    )
    conn.execute("CREATE INDEX IF NOT EXISTS idx_audit_ts ON action_audit(ts DESC)")
    return conn


def log_action(
    action: str,
    params: dict[str, Any] | None = None,
    result: str = "",
    status: str = "ok",
    source: str = "api",
    duration_ms: float = 0.0,
) -> int:
    raw_params = json.dumps(params or {}, ensure_ascii=False, default=str)
    safe_params, r1 = stripper.strip(raw_params)
    safe_result, r2 = stripper.strip((result or "")[:800])
    redacted = sorted(set(r1 + r2))
    with _LOCK:
        conn = _conn()
        try:
            with conn:
                cur = conn.execute(
                    """
                    INSERT INTO action_audit
                    (ts, action, source, status, params_json, result_preview, redacted_types, duration_ms)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    (
                        time.time(),
                        str(action)[:80],
                        str(source)[:40],
                        str(status)[:30],
                        safe_params[:2000],
                        safe_result,
                        json.dumps(redacted),
                        round(float(duration_ms), 2),
                    ),
                )
                return int(cur.lastrowid or 0)
        finally:
            conn.close()


def list_audit(limit: int = 50) -> list[dict[str, Any]]:
    limit = max(1, min(int(limit), 200))
    with _LOCK:
        conn = _conn()
        try:
            rows = conn.execute(
                """
                SELECT id, ts, action, source, status, params_json, result_preview, redacted_types, duration_ms
                FROM action_audit ORDER BY id DESC LIMIT ?
                """,
                (limit,),
            ).fetchall()
            out = []
            for r in rows:
                try:
                    params = json.loads(r[5])
                except Exception:
                    params = {}
                try:
                    redacted = json.loads(r[7])
                except Exception:
                    redacted = []
                out.append(
                    {
                        "id": r[0],
                        "ts": r[1],
                        "action": r[2],
                        "source": r[3],
                        "status": r[4],
                        "params": params,
                        "result_preview": r[6],
                        "redacted_types": redacted,
                        "duration_ms": r[8],
                    }
                )
            return out
        finally:
            conn.close()


def clear_audit() -> int:
    with _LOCK:
        conn = _conn()
        try:
            with conn:
                cur = conn.execute("DELETE FROM action_audit")
                return int(cur.rowcount or 0)
        finally:
            conn.close()
