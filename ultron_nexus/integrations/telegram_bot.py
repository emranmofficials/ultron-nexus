"""Pure-stdlib Telegram Bot integration (long polling, owner chat whitelist, secret redaction)."""
from __future__ import annotations

import json
import threading
import time
import urllib.parse
import urllib.request
from typing import Callable

from ultron_nexus.config import load_config
from ultron_nexus.security.audit import log_action
from ultron_nexus.security.credentials import stripper


class TelegramBridge:
    def __init__(self, handler: Callable[[str, str], str]) -> None:
        self._handler = handler
        self._thread: threading.Thread | None = None
        self._stop = threading.Event()
        self._status = "stopped"
        self._last_error = ""
        self._processed = 0
        self._offset = 0

    def status(self) -> dict:
        cfg = load_config().get("telegram", {})
        return {
            "running": bool(self._thread and self._thread.is_alive()),
            "state": self._status,
            "configured": bool(cfg.get("bot_token")),
            "allowed_chat_ids": cfg.get("allowed_chat_ids", []),
            "processed_messages": self._processed,
            "last_error": self._last_error,
        }

    def start(self) -> dict:
        if self._thread and self._thread.is_alive():
            return self.status()
        cfg = load_config().get("telegram", {})
        token = (cfg.get("bot_token") or "").strip()
        if not token:
            self._status = "unconfigured"
            self._last_error = "No Telegram bot token configured."
            return self.status()
        self._stop.clear()
        self._last_error = ""
        self._status = "running"
        self._thread = threading.Thread(target=self._loop, args=(token,), daemon=True)
        self._thread.start()
        return self.status()

    def stop(self) -> dict:
        self._stop.set()
        self._status = "stopped"
        return self.status()

    def _tg_call(self, token: str, method: str, payload: dict) -> dict:
        url = f"https://api.telegram.org/bot{token}/{method}"
        data = json.dumps(payload).encode("utf-8")
        req = urllib.request.Request(url, data=data, headers={"Content-Type": "application/json"}, method="POST")
        with urllib.request.urlopen(req, timeout=25) as resp:
            return json.loads(resp.read().decode("utf-8", errors="replace"))

    def _loop(self, token: str) -> None:
        while not self._stop.is_set():
            try:
                cfg = load_config().get("telegram", {})
                allowed = {str(x) for x in cfg.get("allowed_chat_ids", []) if str(x).strip()}
                res = self._tg_call(token, "getUpdates", {"offset": self._offset, "timeout": 15})
                for upd in res.get("result", []):
                    self._offset = int(upd["update_id"]) + 1
                    msg = upd.get("message") or {}
                    chat_id = str((msg.get("chat") or {}).get("id", ""))
                    text = (msg.get("text") or "").strip()
                    if not chat_id or not text:
                        continue
                    if allowed and chat_id not in allowed:
                        log_action("telegram_blocked", {"chat_id": chat_id}, "Unauthorized chat ID", status="blocked", source="telegram")
                        continue
                    reply = self._handler(text, f"telegram:{chat_id}")
                    safe_reply = stripper.redact(reply)[:3900]
                    self._tg_call(token, "sendMessage", {"chat_id": chat_id, "text": safe_reply})
                    self._processed += 1
            except Exception as exc:
                self._last_error = stripper.redact(str(exc))[:200]
                time.sleep(3)
        self._status = "stopped"
