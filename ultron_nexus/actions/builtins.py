"""Pure-stdlib built-in action handlers combining Ultron-main & OpenUltron tools."""
from __future__ import annotations

import ast
import datetime
import json
import math
import operator
import os
import platform
import re
import shutil
import socket
import ssl
import subprocess
import sys
import time
import urllib.parse
import urllib.request
from pathlib import Path
from typing import Any

from ultron_nexus.actions.prometheus import synthesize_and_load
from ultron_nexus.actions.registry import ActionRecord, ActionRegistry
from ultron_nexus.config import WORKSPACE_DIR, ensure_dirs
from ultron_nexus.memory import cerebro
from ultron_nexus.pilot import pilot_engine
from ultron_nexus.security.credentials import stripper
from ultron_nexus.security.undo import push_undo, undo_last

_SAFE_OPS = {
    ast.Add: operator.add,
    ast.Sub: operator.sub,
    ast.Mult: operator.mul,
    ast.Div: operator.truediv,
    ast.FloorDiv: operator.floordiv,
    ast.Mod: operator.mod,
    ast.Pow: operator.pow,
    ast.USub: operator.neg,
    ast.UAdd: operator.pos,
}
_SAFE_FUNCS = {
    "sqrt": math.sqrt,
    "sin": math.sin,
    "cos": math.cos,
    "tan": math.tan,
    "log": math.log10,
    "ln": math.log,
    "abs": abs,
    "round": round,
    "pow": pow,
}
_WORKSPACE_PRESETS = {
    "coding": {"theme": "cyan", "hud": "orb", "status": "CODE", "tips": "Focus mode engaged — Git Sentinel & Prometheus standing by."},
    "cyber": {"theme": "crimson", "hud": "humanoid", "status": "AUDIT", "tips": "Cyber Audit posture active — Network Auditor & Injection Scanner armed."},
    "focus": {"theme": "amber", "hud": "orb", "status": "CHRONOS", "tips": "Minimal notifications, 90-minute Chronos fatigue timer running."},
    "chill": {"theme": "violet", "hud": "orb", "status": "IDLE", "tips": "Low-glare aesthetic engaged."},
}
_BOOT_TIME = time.time()


def _safe_eval_expr(node: ast.AST) -> float:
    if isinstance(node, ast.Constant) and isinstance(node.value, (int, float)):
        return float(node.value)
    if isinstance(node, ast.BinOp) and type(node.op) in _SAFE_OPS:
        left = _safe_eval_expr(node.left)
        right = _safe_eval_expr(node.right)
        if isinstance(node.op, ast.Pow) and abs(right) > 1000:
            raise ValueError("Exponent too large.")
        return float(_SAFE_OPS[type(node.op)](left, right))
    if isinstance(node, ast.UnaryOp) and type(node.op) in _SAFE_OPS:
        return float(_SAFE_OPS[type(node.op)](_safe_eval_expr(node.operand)))
    if isinstance(node, ast.Call) and isinstance(node.func, ast.Name) and node.func.id in _SAFE_FUNCS:
        args = [_safe_eval_expr(a) for a in node.args]
        return float(_SAFE_FUNCS[node.func.id](*args))
    if isinstance(node, ast.Name) and node.id == "pi":
        return math.pi
    if isinstance(node, ast.Name) and node.id == "e":
        return math.e
    raise ValueError("Unsupported expression.")


def _act_calculator(params: dict[str, Any]) -> str:
    expr = str(params.get("expression") or params.get("query") or "").strip()
    if not expr:
        return "Provide an arithmetic expression, e.g. 12 * (3 + 4)."
    expr = expr.replace("×", "*").replace("÷", "/").replace("^", "**")
    tree = ast.parse(expr, mode="eval")
    val = _safe_eval_expr(tree.body)
    if val.is_integer():
        return f"{expr} = {int(val)}"
    return f"{expr} = {val:.6g}"


def _act_time(_: dict[str, Any]) -> str:
    now = datetime.datetime.now()
    return now.strftime("Local time: %A, %d %B %Y — %I:%M:%S %p")


def _act_chronos_status(_: dict[str, Any]) -> str:
    uptime_s = int(time.time() - _BOOT_TIME)
    hrs, rem = divmod(uptime_s, 3600)
    mins, secs = divmod(rem, 60)
    disk = shutil.disk_usage(Path.home())
    free_gb = disk.free / (1024 ** 3)
    total_gb = disk.total / (1024 ** 3)
    fatigue = "Consider a 5-minute stretch break." if uptime_s > 5400 else "Optimal focus window."
    rems = cerebro.list_reminders()
    overdue = sum(1 for r in rems if r["overdue"])
    return (
        f"[CHRONOS STATUS]\n"
        f"Platform: {platform.system()} {platform.release()} ({platform.machine()})\n"
        f"Python: {sys.version.split()[0]}\n"
        f"Session uptime: {hrs}h {mins}m {secs}s — {fatigue}\n"
        f"Storage: {free_gb:.1f} GB free / {total_gb:.1f} GB total\n"
        f"Pending reminders: {len(rems)} (overdue: {overdue})\n"
        f"Workspace: {WORKSPACE_DIR}"
    )


def _act_weather(params: dict[str, Any]) -> str:
    city = str(params.get("city") or params.get("query") or "Dhaka").strip()
    enc = urllib.parse.quote(city)
    url = f"https://wttr.in/{enc}?format=3"
    req = urllib.request.Request(url, headers={"User-Agent": "UltronNexus/1.0"})
    try:
        with urllib.request.urlopen(req, timeout=8) as resp:
            text = resp.read().decode("utf-8", errors="replace").strip()
        return f"Weather: {text}"
    except Exception as exc:
        return f"Could not fetch live weather for '{city}' (offline?): {exc}"


def _act_network_audit(params: dict[str, Any]) -> str:
    host = str(params.get("host") or params.get("query") or "example.com").strip()
    host = re.sub(r"^https?://", "", host).split("/")[0].split(":")[0]
    if not re.match(r"^[a-zA-Z0-9.\-]+$", host):
        return "Invalid hostname."
    lines = [f"[NETWORK AUDIT] Target: {host}", "-" * 44]
    try:
        t0 = time.monotonic()
        ip = socket.gethostbyname(host)
        dns_ms = (time.monotonic() - t0) * 1000
        lines.append(f"DNS Resolution: {ip} ({dns_ms:.1f} ms)")
    except Exception as exc:
        lines.append(f"DNS Resolution Failed: {exc}")
        return "\n".join(lines)

    for port, label in ((80, "HTTP"), (443, "HTTPS"), (22, "SSH")):
        s = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        s.settimeout(2.0)
        t0 = time.monotonic()
        try:
            res = s.connect_ex((ip, port))
            ms = (time.monotonic() - t0) * 1000
            state = f"OPEN ({ms:.0f} ms)" if res == 0 else "closed/filtered"
            lines.append(f"Port {port:<4} ({label:<5}): {state}")
        finally:
            s.close()

    # SSL/TLS inspection
    try:
        ctx = ssl.create_default_context()
        with socket.create_connection((host, 443), timeout=3.0) as raw:
            with ctx.wrap_socket(raw, server_hostname=host) as tls:
                cert = tls.getpeercert()
                lines.append(f"TLS Version: {tls.version()}")
                lines.append(f"SSL Expires: {cert.get('notAfter', 'unknown')}")
    except Exception as exc:
        lines.append(f"SSL/TLS Check: unavailable ({exc})")

    return "\n".join(lines)


def _safe_ws_path(rel: str) -> Path:
    ensure_dirs()
    clean = (rel or "").strip().lstrip("/\\")
    target = (WORKSPACE_DIR / clean).resolve()
    if WORKSPACE_DIR.resolve() not in target.parents and target != WORKSPACE_DIR.resolve():
        raise ValueError("Path escapes sandboxed workspace.")
    return target


def _act_file_list(_: dict[str, Any]) -> str:
    ensure_dirs()
    files = sorted(p.relative_to(WORKSPACE_DIR).as_posix() for p in WORKSPACE_DIR.rglob("*") if p.is_file())
    if not files:
        return f"Workspace ({WORKSPACE_DIR}) is empty."
    return "Workspace files:\n" + "\n".join(f"- {f}" for f in files[:60])


def _act_file_write(params: dict[str, Any]) -> str:
    name = str(params.get("path") or params.get("filename") or "").strip()
    content = str(params.get("content") or "")
    if not name:
        return "Provide 'path' and 'content'."
    target = _safe_ws_path(name)
    existed = target.exists()
    old_content = target.read_text(encoding="utf-8", errors="replace") if existed else None
    target.parent.mkdir(parents=True, exist_ok=True)
    safe_content = stripper.redact(content)
    target.write_text(safe_content, encoding="utf-8")

    def _undo() -> str:
        if existed and old_content is not None:
            target.write_text(old_content, encoding="utf-8")
            return f"Restored previous '{name}'."
        target.unlink(missing_ok=True)
        return f"Removed newly created '{name}'."

    push_undo(f"write file '{name}'", _undo)
    return f"Saved '{name}' ({len(safe_content)} chars) in workspace. Undo available."


def _act_file_read(params: dict[str, Any]) -> str:
    name = str(params.get("path") or params.get("filename") or "").strip()
    if not name:
        return "Provide 'path'."
    target = _safe_ws_path(name)
    if not target.exists():
        return f"File '{name}' not found in workspace."
    return stripper.redact(target.read_text(encoding="utf-8", errors="replace")[:4000])


def _act_git_sentinel(params: dict[str, Any]) -> str:
    cwd = str(params.get("path") or Path.cwd()).strip()
    if not Path(cwd).exists():
        return f"Directory not found: {cwd}"
    try:
        res = subprocess.run(["git", "status", "-sb"], cwd=cwd, capture_output=True, text=True, timeout=5)
        log = subprocess.run(["git", "log", "-n", "5", "--oneline"], cwd=cwd, capture_output=True, text=True, timeout=5)
        if res.returncode != 0:
            return f"Not a git repository ({cwd}): {res.stderr.strip()}"
        return f"[GIT SENTINEL] {cwd}\n{res.stdout.strip()}\n\nRecent commits:\n{log.stdout.strip()}"
    except Exception as exc:
        return f"Git Sentinel error: {exc}"


def _act_code_check(params: dict[str, Any]) -> str:
    code = str(params.get("code") or "")
    if not code.strip():
        return "Provide Python 'code' to check."
    try:
        ast.parse(code)
        return "AST Syntax Check: PASSED (valid Python)."
    except SyntaxError as exc:
        return f"AST Syntax Check: FAILED at line {exc.lineno}: {exc.msg}"


def _act_cerebro_remember(params: dict[str, Any]) -> str:
    entity = str(params.get("entity") or params.get("title") or "").strip()
    info = str(params.get("info") or params.get("content") or "").strip()
    rel_to = str(params.get("link_to") or "").strip()
    if not entity:
        return "Provide 'entity' to remember."
    node = cerebro.upsert_node(entity, str(params.get("type") or "concept"), entity, {"info": info})
    extra = ""
    if rel_to:
        cerebro.link_entities(entity, rel_to, str(params.get("relation") or "related_to"))
        extra = f" Linked to '{rel_to}'."
    return f"Stored in Cerebro Graph: '{node['label']}'.{extra}"


def _act_cerebro_recall(params: dict[str, Any]) -> str:
    q = str(params.get("query") or "").strip()
    if not q:
        return "Provide 'query'."
    nodes = cerebro.semantic_query(q, top_k=5)
    notes = cerebro.search_notes(q, limit=5)
    lines = []
    if nodes:
        lines.append("Cerebro Graph Matches:")
        for n in nodes:
            lines.append(f"- {n['label']} ({n['node_type']}, score={n['score']}): {json.dumps(n['properties'], ensure_ascii=False)}")
    if notes:
        lines.append("Notes Matches:")
        for nt in notes:
            lines.append(f"- {nt['title']}: {nt['content'][:160]}")
    return "\n".join(lines) if lines else f"No Cerebro memory matches for '{q}'."


def _act_reminder_add(params: dict[str, Any]) -> str:
    msg = str(params.get("message") or "").strip()
    mins = float(params.get("minutes") or 5)
    if not msg:
        return "Provide 'message'."
    r = cerebro.add_reminder(msg, mins * 60)
    return f"Reminder #{r['id']} set for {mins:g} minute(s): {r['message']}"


def _act_workspace_preset(params: dict[str, Any]) -> str:
    preset = str(params.get("preset") or params.get("mode") or "coding").strip().lower()
    data = _WORKSPACE_PRESETS.get(preset)
    if not data:
        return f"Unknown preset '{preset}'. Choose: {', '.join(_WORKSPACE_PRESETS)}."
    return f"[WORKSPACE MATRIX: {preset.upper()}] Theme={data['theme']} | HUD={data['hud']} | Mode={data['status']}\n{data['tips']}"


def _act_process_list(_: dict[str, Any]) -> str:
    try:
        res = subprocess.run(["ps", "-eo", "pid,comm", "--sort=-pid"], capture_output=True, text=True, timeout=4)
        if res.returncode == 0:
            lines = res.stdout.strip().splitlines()[:20]
            return "Active processes:\n" + "\n".join(lines)
    except Exception:
        pass
    return f"Process list restricted on this OS sandbox (current PID: {os.getpid()})."


def _act_web_search(params: dict[str, Any]) -> str:
    query = str(params.get("query") or "").strip()
    if not query:
        return "Provide search 'query'."
    url = "https://lite.duckduckgo.com/lite/?q=" + urllib.parse.quote(query)
    req = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0 UltronNexus/1.0"})
    try:
        with urllib.request.urlopen(req, timeout=8) as resp:
            html = resp.read().decode("utf-8", errors="replace")
        titles = re.findall(r'class=["\']result-link["\'][^>]*>(.*?)</a>', html, re.IGNORECASE | re.DOTALL)
        cleaned = [re.sub(r"<[^>]+>", "", t).strip() for t in titles[:6]]
        if not cleaned:
            return f"No quick web results extracted for '{query}'."
        return "Web search results:\n" + "\n".join(f"- {c}" for c in cleaned)
    except Exception as exc:
        return f"Web search unavailable (offline?): {exc}"


def _act_undo(_: dict[str, Any]) -> str:
    return undo_last()


def _act_pilot(params: dict[str, Any]) -> str:
    goal = str(params.get("goal") or params.get("query") or "").strip()
    res = pilot_engine.plan_task(goal)
    if res["status"] == "blocked_secret":
        return f"[PILOT BLOCKED] {res['reason']}"
    steps = "\n".join(f"  {s['index']}. [{s['kind']}] {s['label']}" for s in res["steps"])
    return f"[PILOT: {res['status'].upper()} | {res['mode']}]\nGoal: {res['goal']}\n{steps}"


def build_default_registry() -> ActionRegistry:
    reg = ActionRegistry()
    builtins = [
        ActionRecord("time_now", "Report local date and time.", "utility", "low", handler=_act_time, file="builtins.py"),
        ActionRecord("calculator", "Safely evaluate arithmetic expressions (AST).", "utility", "low", parameters={"type": "object", "properties": {"expression": {"type": "string"}}}, handler=_act_calculator, file="builtins.py"),
        ActionRecord("chronos_status", "Project Chronos system health, uptime & fatigue report.", "proactive", "low", handler=_act_chronos_status, file="builtins.py"),
        ActionRecord("weather_report", "Fetch live keyless weather via wttr.in.", "utility", "low", parameters={"type": "object", "properties": {"city": {"type": "string"}}}, handler=_act_weather, file="builtins.py"),
        ActionRecord("network_auditor", "Audit DNS, TCP ports (80/443/22), and SSL/TLS cert.", "cyber", "low", parameters={"type": "object", "properties": {"host": {"type": "string"}}}, handler=_act_network_audit, file="builtins.py"),
        ActionRecord("file_list", "List files in the sandboxed workspace.", "files", "low", handler=_act_file_list, file="builtins.py"),
        ActionRecord("file_write", "Write a file in the sandboxed workspace (secret-redacted + Undo).", "files", "medium", parameters={"type": "object", "properties": {"path": {"type": "string"}, "content": {"type": "string"}}}, handler=_act_file_write, file="builtins.py"),
        ActionRecord("file_read", "Read a file from the sandboxed workspace.", "files", "low", parameters={"type": "object", "properties": {"path": {"type": "string"}}}, handler=_act_file_read, file="builtins.py"),
        ActionRecord("git_sentinel", "Check git branch status and recent commits.", "devops", "low", parameters={"type": "object", "properties": {"path": {"type": "string"}}}, handler=_act_git_sentinel, file="builtins.py"),
        ActionRecord("code_check", "Validate Python code syntax via AST.", "devops", "low", parameters={"type": "object", "properties": {"code": {"type": "string"}}}, handler=_act_code_check, file="builtins.py"),
        ActionRecord("cerebro_remember", "Store entity & link in Project Cerebro Knowledge Graph.", "memory", "low", parameters={"type": "object", "properties": {"entity": {"type": "string"}, "info": {"type": "string"}, "link_to": {"type": "string"}}}, handler=_act_cerebro_remember, file="builtins.py"),
        ActionRecord("cerebro_recall", "Semantic RAG query across Cerebro Graph & notes.", "memory", "low", parameters={"type": "object", "properties": {"query": {"type": "string"}}}, handler=_act_cerebro_recall, file="builtins.py"),
        ActionRecord("reminder_add", "Create a persistent SQLite reminder.", "utility", "low", parameters={"type": "object", "properties": {"message": {"type": "string"}, "minutes": {"type": "number"}}}, handler=_act_reminder_add, file="builtins.py"),
        ActionRecord("workspace_matrix", "Switch workspace preset (coding/cyber/focus/chill).", "workspace", "low", parameters={"type": "object", "properties": {"preset": {"type": "string"}}}, handler=_act_workspace_preset, file="builtins.py"),
        ActionRecord("process_manager", "Inspect active processes (sandbox-safe).", "system", "low", handler=_act_process_list, file="builtins.py"),
        ActionRecord("web_search", "Quick keyless DuckDuckGo Lite web search.", "web", "low", parameters={"type": "object", "properties": {"query": {"type": "string"}}}, handler=_act_web_search, file="builtins.py"),
        ActionRecord("pilot_plan", "Plan a safe Pilot automation sequence (Esc×2 stop + confirm gate).", "pilot", "medium", parameters={"type": "object", "properties": {"goal": {"type": "string"}}}, handler=_act_pilot, file="builtins.py"),
        ActionRecord("undo", "Reverse the most recent reversible action.", "safety", "low", handler=_act_undo, file="builtins.py"),
        ActionRecord(
            "prometheus_evolve",
            "Synthesize, AST-validate, compile, and hot-load a new plugin tool.",
            "evolution",
            "high",
            owner_only=True,
            parameters={"type": "object", "properties": {"name": {"type": "string"}, "description": {"type": "string"}, "code": {"type": "string"}}},
            handler=lambda p: synthesize_and_load(reg, str(p.get("name", "")), str(p.get("description", "")), str(p.get("code", "")))["message"],
            file="prometheus.py",
        ),
    ]
    for b in builtins:
        reg.register(b)
    reg.load_plugins_dir()
    return reg


def route_natural_command(reg: ActionRegistry, text: str, source: str = "chat") -> tuple[str | None, str | None, dict[str, Any]]:
    """Instant zero-LLM router (inspired by OpenUltron's 0.1s instant commands).

    Returns (action_name, result_text, ui_event).
    """
    raw = (text or "").strip()
    low = raw.lower()
    if not raw:
        return None, None, {}

    # HUD visual mode switches
    if "humanoid mode" in low or "sentinel mode" in low:
        return "hud_mode", "Switching HUD to Sentinel Humanoid wireframe.", {"hud_mode": "humanoid", "status": "SENTINEL"}
    if "orb mode" in low or "neural orb" in low:
        return "hud_mode", "Switching HUD to Crimson Neural Orb.", {"hud_mode": "orb", "status": "IDLE"}

    if low in ("undo", "revert", "আনডু"):
        _, out = reg.run("undo", {}, source=source)
        return "undo", out, {"status": "IDLE"}

    if re.search(r"\b(time|date|clock|কয়টা|সময়|তারিখ)\b", low) and len(raw.split()) <= 6:
        _, out = reg.run("time_now", {}, source=source)
        return "time_now", out, {"status": "IDLE"}

    if re.search(r"\b(status|chronos|health|uptime|স্ট্যাটাস)\b", low) and len(raw.split()) <= 5:
        _, out = reg.run("chronos_status", {}, source=source)
        return "chronos_status", out, {"status": "CHRONOS"}

    m_calc = re.match(r"^(?:calc|calculate|compute|math)\s+(.+)$", raw, re.IGNORECASE)
    if m_calc:
        _, out = reg.run("calculator", {"expression": m_calc.group(1)}, source=source)
        return "calculator", out, {"status": "CODE"}

    m_weather = re.match(r"^(?:weather|forecast)(?:\s+in|\s+for)?\s*(.*)$", raw, re.IGNORECASE)
    if m_weather and len(raw.split()) <= 6:
        city = m_weather.group(1).strip() or "Dhaka"
        _, out = reg.run("weather_report", {"city": city}, source=source)
        return "weather_report", out, {"status": "SEARCH"}

    m_audit = re.match(r"^(?:audit|scan|ssl|network audit)\s+([a-zA-Z0-9.\-:]+)$", raw, re.IGNORECASE)
    if m_audit:
        _, out = reg.run("network_auditor", {"host": m_audit.group(1)}, source=source)
        return "network_auditor", out, {"status": "AUDIT"}

    m_rem = re.match(r"^remind(?:\s+me)?\s+(?:in\s+(\d+(?:\.\d+)?)\s*(?:m|min|mins|minute|minutes)\s+)?(.+)$", raw, re.IGNORECASE)
    if m_rem:
        mins = float(m_rem.group(1)) if m_rem.group(1) else 5.0
        _, out = reg.run("reminder_add", {"minutes": mins, "message": m_rem.group(2)}, source=source)
        return "reminder_add", out, {"status": "CHRONOS"}

    m_mem = re.match(r"^(?:remember)\s+([^:]+?)(?::\s*(.+))?$", raw, re.IGNORECASE)
    if m_mem:
        ent = m_mem.group(1).strip()
        info = (m_mem.group(2) or "Saved via Ultron Nexus").strip()
        _, out = reg.run("cerebro_remember", {"entity": ent, "info": info}, source=source)
        return "cerebro_remember", out, {"status": "MEMORY"}

    m_rec = re.match(r"^(?:recall|search memory|cerebro)\s+(.+)$", raw, re.IGNORECASE)
    if m_rec:
        _, out = reg.run("cerebro_recall", {"query": m_rec.group(1).strip()}, source=source)
        return "cerebro_recall", out, {"status": "MEMORY"}

    m_pilot = re.match(r"^(?:pilot(?:\s+mode)?[:,.\s]+)(.+)$", raw, re.IGNORECASE)
    if m_pilot:
        _, out = reg.run("pilot_plan", {"goal": m_pilot.group(1).strip()}, source=source)
        return "pilot_plan", out, {"status": "PILOT"}

    m_search = re.match(r"^(?:search|web search)\s+(.+)$", raw, re.IGNORECASE)
    if m_search:
        _, out = reg.run("web_search", {"query": m_search.group(1).strip()}, source=source)
        return "web_search", out, {"status": "SEARCH"}

    if low in ("git status", "git"):
        _, out = reg.run("git_sentinel", {}, source=source)
        return "git_sentinel", out, {"status": "CODE"}

    if low in ("list files", "files"):
        _, out = reg.run("file_list", {}, source=source)
        return "file_list", out, {"status": "CODE"}

    return None, None, {}
