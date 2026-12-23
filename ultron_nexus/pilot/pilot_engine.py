"""Safe Pilot automation planner & execution queue.

Combines OpenUltron Pilot safety rules:
- Refuses to type passwords, OTPs, CVVs, or card numbers
- Requires confirmation before delete / send / buy / install / post actions
- Emergency stop (double-Esc in UI or /api/pilot/stop)
- Optional desktop adapters (Playwright / PyAutoGUI / UIAutomation) auto-detected
"""
from __future__ import annotations

import re
import threading
import time
from typing import Any

from ultron_nexus.security.audit import log_action
from ultron_nexus.security.credentials import stripper

_RISKY_RE = re.compile(r"(?i)\b(delete|remove|uninstall|buy|purchase|pay|checkout|send|post|publish|transfer|format|wipe|install)\b")
_SECRET_INPUT_RE = re.compile(r"(?i)\b(password|passwd|pin code|cvv|card number|credit card|otp|secret key)\b")

_LOCK = threading.Lock()
_STOPPED = False
_HISTORY: list[dict[str, Any]] = []


def capabilities() -> dict[str, bool]:
    caps = {}
    for mod in ("playwright", "pyautogui", "uiautomation", "cv2", "pytesseract"):
        try:
            __import__(mod)
            caps[mod] = True
        except ImportError:
            caps[mod] = False
    return caps


def plan_task(goal: str, block_passwords: bool = True) -> dict[str, Any]:
    global _STOPPED
    _STOPPED = False
    raw = (goal or "").strip()
    if not raw:
        raise ValueError("Pilot goal cannot be empty.")

    safe_goal = stripper.redact(raw)
    if block_passwords and (_SECRET_INPUT_RE.search(raw) or stripper.looks_secret(raw)):
        entry = {
            "id": int(time.time() * 1000),
            "goal": safe_goal,
            "status": "blocked_secret",
            "steps": [],
            "reason": "Pilot refuses to type or transmit passwords, OTPs, card numbers, or API keys.",
            "ts": time.time(),
        }
        with _LOCK:
            _HISTORY.insert(0, entry)
            del _HISTORY[30:]
        log_action("pilot_plan", {"goal": safe_goal}, entry["reason"], status="blocked", source="pilot")
        return entry

    needs_confirm = bool(_RISKY_RE.search(raw))
    steps = _decompose_goal(safe_goal, needs_confirm)
    caps = capabilities()
    mode = "desktop-live" if (caps.get("pyautogui") or caps.get("playwright") or caps.get("uiautomation")) else "plan-and-preview"

    entry = {
        "id": int(time.time() * 1000),
        "goal": safe_goal,
        "status": "awaiting_confirmation" if needs_confirm else "ready",
        "mode": mode,
        "needs_confirmation": needs_confirm,
        "capabilities": caps,
        "steps": steps,
        "ts": time.time(),
    }
    with _LOCK:
        _HISTORY.insert(0, entry)
        del _HISTORY[30:]
    log_action("pilot_plan", {"goal": safe_goal}, f"Planned {len(steps)} steps ({entry['status']})", status="ok", source="pilot")
    return entry


def _decompose_goal(goal: str, needs_confirm: bool) -> list[dict[str, Any]]:
    low = goal.lower()
    steps = [
        {"index": 1, "kind": "observe", "label": "Inspect active screen / context and verify no password field is visible"},
    ]
    if any(k in low for k in ("browser", "open", "search", "youtube", "flight", "website", "url", "web")):
        steps.append({"index": 2, "kind": "navigate", "label": f"Focus browser tab or launch target URL for: {goal}"})
        steps.append({"index": 3, "kind": "interact", "label": "Locate accessible button/input labels via AXTree / UIAutomation"})
    elif any(k in low for k in ("calc", "add", "multiply", "subtract", "divide", "calculator")):
        steps.append({"index": 2, "kind": "launch", "label": "Focus Calculator window or compute locally"})
        steps.append({"index": 3, "kind": "interact", "label": "Press accessible digit & operator controls using cubic Bézier cursor path"})
    else:
        steps.append({"index": 2, "kind": "analyze", "label": f"Break down target UI actions for: {goal}"})
        steps.append({"index": 3, "kind": "interact", "label": "Execute verified steps with live Undo checkpointing"})

    if needs_confirm:
        steps.append({
            "index": len(steps) + 1,
            "kind": "confirm_gate",
            "label": "PAUSE — Ask Owner for explicit confirmation before irreversible action (send/delete/buy/post/install)",
        })
    steps.append({
        "index": len(steps) + 1,
        "kind": "verify",
        "label": "Verify outcome, log action trail, and release cursor control",
    })
    return steps


def emergency_stop() -> dict[str, Any]:
    global _STOPPED
    _STOPPED = True
    log_action("pilot_stop", {}, "Emergency stop engaged (Esc×2 / manual stop)", status="stopped", source="pilot")
    return {"stopped": True, "ts": time.time(), "message": "Pilot halted immediately."}


def state() -> dict[str, Any]:
    with _LOCK:
        return {
            "stopped": _STOPPED,
            "capabilities": capabilities(),
            "history": list(_HISTORY),
        }
