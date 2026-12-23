"""Zero-dependency ThreadingHTTPServer bound to 127.0.0.1 with CSRF + OwnerLock."""
from __future__ import annotations

import json
import mimetypes
import secrets
import traceback
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Any
from urllib.parse import parse_qs, urlparse

from ultron_nexus.actions.catalog import UNIFIED_CATALOG
from ultron_nexus.actions.prometheus import list_plugins, synthesize_and_load
from ultron_nexus.config import load_config, public_config, save_config
from ultron_nexus.engine import UltronEngine
from ultron_nexus.memory import cerebro
from ultron_nexus.pilot import pilot_engine
from ultron_nexus.security import audit, confirm, owner_lock, undo
from ultron_nexus.security.credentials import stripper
from ultron_nexus.security.injection import scanner
from ultron_nexus.voice import voice_id

WEB_DIR = Path(__file__).resolve().parent.parent / "web"
MAX_BODY_BYTES = 1_048_576  # 1 MB


def create_server(host: str = "127.0.0.1", port: int = 8765, engine: UltronEngine | None = None) -> tuple[ThreadingHTTPServer, str]:
    eng = engine or UltronEngine()
    csrf_token = secrets.token_hex(24)

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, fmt: str, *args: Any) -> None:
            return  # Keep Termux console clean

        def _set_security_headers(self) -> None:
            self.send_header("X-Content-Type-Options", "nosniff")
            self.send_header("X-Frame-Options", "DENY")
            self.send_header("Referrer-Policy", "no-referrer")
            self.send_header(
                "Content-Security-Policy",
                "default-src 'self'; img-src 'self' data:; style-src 'self' 'unsafe-inline'; script-src 'self' 'unsafe-inline'; connect-src 'self'",
            )

        def _send_json(self, code: int, payload: Any) -> None:
            body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
            self.send_response(code)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            self._set_security_headers()
            self.end_headers()
            self.wfile.write(body)

        def _read_json(self) -> dict[str, Any]:
            length = int(self.headers.get("Content-Length") or "0")
            if length > MAX_BODY_BYTES:
                raise ValueError("Payload too large")
            if length <= 0:
                return {}
            raw = self.rfile.read(length).decode("utf-8", errors="replace")
            return json.loads(raw) if raw.strip() else {}

        def _require_csrf(self) -> bool:
            tok = self.headers.get("X-CSRF-Token", "")
            if not secrets.compare_digest(tok, csrf_token):
                self._send_json(HTTPStatus.FORBIDDEN, {"ok": False, "error": "Invalid or missing CSRF token."})
                return False
            return True

        def _apply_owner_ctx(self):
            supplied = self.headers.get("X-Ultron-Owner", "")
            ok = (not owner_lock.locked()) or owner_lock.verify(supplied)
            return owner_lock.owner_ok.set(ok)

        def _serve_static(self, rel_path: str) -> None:
            clean = rel_path.lstrip("/") or "index.html"
            target = (WEB_DIR / clean).resolve()
            if WEB_DIR.resolve() not in target.parents and target != WEB_DIR.resolve():
                self._send_json(HTTPStatus.FORBIDDEN, {"error": "Forbidden"})
                return
            if not target.exists() or not target.is_file():
                self._send_json(HTTPStatus.NOT_FOUND, {"error": "Not found"})
                return
            data = target.read_bytes()
            if target.name == "index.html":
                html = data.decode("utf-8").replace("__CSRF_TOKEN__", csrf_token)
                data = html.encode("utf-8")
            mime, _ = mimetypes.guess_type(str(target))
            self.send_response(HTTPStatus.OK)
            self.send_header("Content-Type", f"{mime or 'application/octet-stream'}; charset=utf-8" if (mime or "").startswith("text/") or mime == "application/javascript" else (mime or "application/octet-stream"))
            self.send_header("Content-Length", str(len(data)))
            self.send_header("Cache-Control", "no-store")
            self._set_security_headers()
            self.end_headers()
            self.wfile.write(data)

        def do_GET(self) -> None:
            parsed = urlparse(self.path)
            path = parsed.path
            qs = parse_qs(parsed.query)
            if not path.startswith("/api/"):
                self._serve_static(path)
                return

            try:
                if path == "/api/overview":
                    self._send_json(200, eng.overview())
                elif path == "/api/config":
                    self._send_json(200, public_config())
                elif path == "/api/chat/history":
                    limit = int((qs.get("limit") or ["40"])[0])
                    self._send_json(200, {"messages": cerebro.recent_chat(limit)})
                elif path == "/api/tools":
                    self._send_json(200, {
                        "active": eng.registry.list_actions(),
                        "catalog": UNIFIED_CATALOG,
                        "plugins": list_plugins(),
                    })
                elif path == "/api/cerebro/graph":
                    self._send_json(200, cerebro.get_graph(limit=120))
                elif path == "/api/cerebro/notes":
                    q = (qs.get("q") or [""])[0]
                    self._send_json(200, {"notes": cerebro.search_notes(q, limit=40)})
                elif path == "/api/reminders":
                    self._send_json(200, {"reminders": cerebro.list_reminders(include_done=True)})
                elif path == "/api/audit":
                    limit = int((qs.get("limit") or ["60"])[0])
                    self._send_json(200, {"entries": audit.list_audit(limit)})
                elif path == "/api/confirmations":
                    self._send_json(200, {"pending": confirm.list_pending()})
                elif path == "/api/undo":
                    self._send_json(200, {"can_undo": undo.can_undo(), "history": undo.history()})
                elif path == "/api/pilot":
                    self._send_json(200, pilot_engine.state())
                elif path == "/api/voice-id":
                    self._send_json(200, voice_id.status())
                elif path == "/api/telegram":
                    self._send_json(200, eng.telegram.status())
                else:
                    self._send_json(404, {"error": f"Unknown GET endpoint: {path}"})
            except Exception as exc:
                self._send_json(500, {"error": str(exc)})

        def do_POST(self) -> None:
            parsed = urlparse(self.path)
            path = parsed.path
            if not path.startswith("/api/"):
                self._send_json(404, {"error": "Not found"})
                return
            if not self._require_csrf():
                return

            tok = self._apply_owner_ctx()
            try:
                body = self._read_json()

                if path == "/api/chat":
                    res = eng.chat(str(body.get("message", "")), source="hud", voice_vector=body.get("voice_vector"))
                    self._send_json(200, res)

                elif path == "/api/chat/clear":
                    cerebro.clear_chat()
                    self._send_json(200, {"ok": True})

                elif path == "/api/tools/run":
                    name = str(body.get("name", ""))
                    params = body.get("params") if isinstance(body.get("params"), dict) else {}
                    ok, out = eng.registry.run(name, params, source="hud")
                    self._send_json(200 if ok else 400, {"ok": ok, "output": out})

                elif path == "/api/prometheus/evolve":
                    if not owner_lock.allowed("prometheus_evolve"):
                        self._send_json(403, {"ok": False, "message": "Owner lock is active. Provide X-Ultron-Owner key."})
                        return
                    res = synthesize_and_load(
                        eng.registry,
                        str(body.get("name", "")),
                        str(body.get("description", "")),
                        str(body.get("code", "")),
                    )
                    audit.log_action("prometheus_evolve", {"name": res.get("name")}, res.get("message", ""), status="ok" if res.get("ok") else "error", source="hud")
                    self._send_json(200 if res.get("ok") else 400, res)

                elif path == "/api/cerebro/node":
                    node = cerebro.upsert_node(
                        str(body.get("entity", "")),
                        str(body.get("node_type", "concept")),
                        str(body.get("label", "")),
                        body.get("properties") if isinstance(body.get("properties"), dict) else {"info": str(body.get("info", ""))},
                    )
                    self._send_json(200, {"ok": True, "node": node})

                elif path == "/api/cerebro/link":
                    edge = cerebro.link_entities(
                        str(body.get("source", "")),
                        str(body.get("target", "")),
                        str(body.get("relation", "related_to")),
                        float(body.get("weight", 1.0)),
                    )
                    self._send_json(200, {"ok": True, "edge": edge})

                elif path == "/api/cerebro/query":
                    hits = cerebro.semantic_query(str(body.get("query", "")), top_k=int(body.get("top_k", 5)))
                    self._send_json(200, {"ok": True, "results": hits})

                elif path == "/api/cerebro/notes":
                    note = cerebro.add_note(str(body.get("title", "")), str(body.get("content", "")), str(body.get("tags", "")))
                    self._send_json(200, {"ok": True, "note": note})

                elif path == "/api/reminders":
                    rem = cerebro.add_reminder(str(body.get("message", "")), float(body.get("minutes", 5)) * 60)
                    self._send_json(200, {"ok": True, "reminder": rem})

                elif path == "/api/reminders/done":
                    ok = cerebro.mark_reminder_done(int(body.get("id", 0)))
                    self._send_json(200, {"ok": ok})

                elif path == "/api/security/test":
                    text = str(body.get("text", ""))
                    redacted, found = stripper.strip(text)
                    inj = scanner.scan(text).to_dict()
                    self._send_json(200, {"redacted": redacted, "redacted_types": found, "injection": inj})

                elif path == "/api/security/owner-lock":
                    action = str(body.get("action", "")).lower()
                    if action == "enable":
                        key = owner_lock.enable()
                        self._send_json(200, {"ok": True, "locked": True, "owner_key": key})
                    elif action == "disable":
                        if owner_lock.locked() and not owner_lock.owner_ok.get():
                            self._send_json(403, {"ok": False, "error": "Provide current X-Ultron-Owner key to disable."})
                            return
                        owner_lock.disable()
                        self._send_json(200, {"ok": True, "locked": False})
                    else:
                        self._send_json(200, {"locked": owner_lock.locked(), "owner_key_present": owner_lock.locked()})

                elif path == "/api/audit/clear":
                    n = audit.clear_audit()
                    self._send_json(200, {"ok": True, "deleted": n})

                elif path == "/api/confirmations/resolve":
                    ok, msg = confirm.resolve(str(body.get("id", "")), bool(body.get("approve", False)))
                    self._send_json(200 if ok else 404, {"ok": ok, "message": msg})

                elif path == "/api/undo":
                    msg = undo.undo_last()
                    self._send_json(200, {"ok": True, "message": msg})

                elif path == "/api/pilot/plan":
                    res = pilot_engine.plan_task(str(body.get("goal", "")))
                    self._send_json(200, res)

                elif path == "/api/pilot/stop":
                    self._send_json(200, pilot_engine.emergency_stop())

                elif path == "/api/voice-id/enroll":
                    st = voice_id.enroll(body.get("vectors") or [])
                    self._send_json(200, {"ok": True, "status": st})

                elif path == "/api/voice-id/verify":
                    cfg = load_config()
                    thr = float(cfg.get("security", {}).get("voice_id_threshold", 0.78))
                    res = voice_id.verify(body.get("vector") or [], thr)
                    self._send_json(200, res)

                elif path == "/api/voice-id/forget":
                    self._send_json(200, {"ok": True, "removed": voice_id.forget(), "status": voice_id.status()})

                elif path == "/api/config":
                    if owner_lock.locked() and not owner_lock.owner_ok.get():
                        self._send_json(403, {"ok": False, "error": "Owner lock is active. Provide X-Ultron-Owner key."})
                        return
                    updated = save_config(body)
                    audit.log_action("config_update", {"keys": list(body.keys())}, "Config updated", status="ok", source="hud")
                    self._send_json(200, {"ok": True, "config": public_config(updated)})

                elif path == "/api/telegram/start":
                    self._send_json(200, eng.telegram.start())

                elif path == "/api/telegram/stop":
                    self._send_json(200, eng.telegram.stop())

                else:
                    self._send_json(404, {"error": f"Unknown POST endpoint: {path}"})
            except Exception as exc:
                self._send_json(400, {"ok": False, "error": str(exc)})
            finally:
                owner_lock.owner_ok.reset(tok)

    httpd = ThreadingHTTPServer((host, port), Handler)
    return httpd, csrf_token
