"""Central runtime engine orchestrating Chat, Instant Routing, Security, Memory, Pilot, Prometheus, and Telegram."""
from __future__ import annotations

import threading
import time
from typing import Any

from ultron_nexus import __version__
from ultron_nexus.actions.builtins import build_default_registry, route_natural_command
from ultron_nexus.actions.catalog import UNIFIED_CATALOG
from ultron_nexus.brain.llm import generate_reply, probe_backends
from ultron_nexus.brain.persona import build_system_prompt
from ultron_nexus.config import load_config
from ultron_nexus.integrations.telegram_bot import TelegramBridge
from ultron_nexus.memory import cerebro
from ultron_nexus.pilot import pilot_engine
from ultron_nexus.security import confirm, owner_lock, undo
from ultron_nexus.security.audit import log_action
from ultron_nexus.security.credentials import stripper
from ultron_nexus.security.injection import scanner
from ultron_nexus.voice import voice_id


class UltronEngine:
    def __init__(self) -> None:
        cerebro.seed_default_graph()
        self.registry = build_default_registry()
        self.telegram = TelegramBridge(handler=lambda text, src: self.chat(text, source=src)["reply"])
        self._lock = threading.Lock()
        self._last_mode = "IDLE"

    def handle_chat(self, text: str, source: str = "hud") -> dict[str, Any]:
        return self.chat(text, source=source)

    def chat(self, user_text: str, source: str = "hud", voice_vector: list[float] | None = None) -> dict[str, Any]:
        raw = (user_text or "").strip()
        if not raw:
            return {"reply": "Listening, Boss.", "provider": "local", "status": "IDLE", "ui": {}}

        cfg = load_config()
        sec = cfg.get("security", {})

        # Optional Voice ID check when vector is provided
        voice_check = None
        if voice_vector is not None:
            voice_check = voice_id.verify(voice_vector, float(sec.get("voice_id_threshold", 0.78)))
            if not voice_check["allowed"]:
                msg = f"Voice ID mismatch (score {voice_check['score']} < {voice_check['threshold']}). Command ignored."
                log_action("voice_id_reject", {"score": voice_check["score"]}, msg, status="denied", source=source)
                return {"reply": msg, "provider": "voice-id", "status": "LOCKED", "voice_check": voice_check, "ui": {"status": "LOCKED"}}

        # Prompt injection scan (OpenUltron security layer)
        inj = scanner.scan(raw) if sec.get("scan_prompt_injection", True) else None
        if inj and not inj.is_clean and inj.threat_level in ("high", "critical"):
            finding_names = ", ".join(f.name for f in inj.findings)
            warn = f"Security Shield blocked suspicious input ({finding_names}). No action was executed."
            log_action("injection_blocked", {"threats": finding_names}, warn, status="blocked", source=source)
            return {
                "reply": warn,
                "provider": "security-shield",
                "status": "ALERT",
                "injection": inj.to_dict(),
                "ui": {"status": "ALERT"},
            }

        # Instant zero-LLM tool router (0.1s feel from OpenUltron + Ultron-main tools)
        action_name, tool_out, ui_ev = route_natural_command(self.registry, raw, source=source)
        safe_user = stripper.redact(raw)
        cerebro.append_chat("user", safe_user, source)

        if action_name is not None and tool_out is not None:
            # For local deterministic commands, return instantly (no unnecessary cloud call)
            self._last_mode = ui_ev.get("status", "IDLE")
            cerebro.append_chat("assistant", tool_out, f"tool:{action_name}")
            return {
                "reply": tool_out,
                "provider": f"tool:{action_name}",
                "model": "instant-router",
                "action": action_name,
                "status": self._last_mode,
                "ui": ui_ev,
                "injection": inj.to_dict() if inj else {"is_clean": True, "findings": []},
                "voice_check": voice_check,
            }

        # Retrieve relevant Cerebro memory context
        mem_hits = cerebro.semantic_query(raw, top_k=3)
        mem_ctx = ""
        if mem_hits:
            mem_ctx = "Relevant Cerebro memories:\n" + "\n".join(
                f"- {m['label']} ({m['node_type']}): {m['properties']}" for m in mem_hits
            )
        system_prompt = build_system_prompt(
            honorific=cfg.get("honorific", "Boss"),
            mode=cfg.get("persona_mode", "ultron"),
            extra_context=mem_ctx,
        )

        history = cerebro.recent_chat(limit=12)
        messages = [{"role": h["role"], "content": h["content"]} for h in history if h["role"] in ("user", "assistant")]
        llm_res = generate_reply(cfg, system_prompt, messages)
        self._last_mode = "SPEAKING"
        cerebro.append_chat("assistant", llm_res["reply"], llm_res["provider"])
        log_action("llm_chat", {"provider": llm_res["provider"], "redacted": llm_res["redacted"]}, llm_res["reply"][:200], status="ok", source=source)

        return {
            "reply": llm_res["reply"],
            "provider": llm_res["provider"],
            "model": llm_res["model"],
            "redacted": llm_res["redacted"],
            "errors": llm_res["errors"],
            "status": self._last_mode,
            "ui": {"status": "IDLE"},
            "injection": inj.to_dict() if inj else {"is_clean": True, "findings": []},
            "voice_check": voice_check,
        }

    def overview(self) -> dict[str, Any]:
        cfg = load_config()
        graph = cerebro.get_graph(limit=120)
        rems = cerebro.list_reminders()
        return {
            "version": __version__,
            "app_name": "Ultron Nexus",
            "status": self._last_mode,
            "backends": probe_backends(cfg),
            "owner_locked": owner_lock.locked(),
            "voice_id": voice_id.status(),
            "telegram": self.telegram.status(),
            "active_actions": self.registry.count(),
            "catalog_count": len(UNIFIED_CATALOG),
            "cerebro_nodes": len(graph["nodes"]),
            "cerebro_edges": len(graph["edges"]),
            "pending_confirmations": len(confirm.list_pending()),
            "undo_available": undo.can_undo(),
            "undo_top": undo.peek(),
            "overdue_reminders": sum(1 for r in rems if r["overdue"]),
            "pending_reminders": len(rems),
            "pilot_stopped": pilot_engine.state()["stopped"],
            "telemetry_enabled": False,
        }
