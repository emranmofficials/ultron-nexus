"""Project Prometheus — Safe Autonomous Tool Synthesizer & Hot-Loader.

Adapted from Ultron-main's actions/self_evolution.py with stricter AST checks
and OpenUltron OwnerLock compatibility.
"""
from __future__ import annotations

import ast
import json
import py_compile
import re
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

from ultron_nexus.actions.registry import ActionRegistry, load_plugin_file
from ultron_nexus.config import PLUGINS_DIR, ensure_dirs

_BANNED_CALLS = {
    "system",
    "popen",
    "eval",
    "exec",
    "__import__",
    "rmtree",
}
_BANNED_SIGNATURES = [
    r"format\s+[c-zC-Z]:",
    r"rm\s+-rf\s+/",
    r":\(\)\s*\{\s*:\s*\|\s*:\s*&\s*\}\s*;",
    r"subprocess\.(?:Popen|run|call).*shell\s*=\s*True",
]


def clean_identifier(name: str) -> str:
    clean = re.sub(r"[^a-zA-Z0-9_]", "_", (name or "").strip().lower())
    clean = re.sub(r"_+", "_", clean).strip("_")
    if not clean or clean[0].isdigit():
        clean = f"tool_{clean}" if clean else "custom_tool"
    return clean[:60]


def validate_code(code: str) -> tuple[bool, str]:
    try:
        tree = ast.parse(code)
    except SyntaxError as exc:
        return False, f"Syntax error on line {exc.lineno}: {exc.msg}"

    for pat in _BANNED_SIGNATURES:
        if re.search(pat, code, re.IGNORECASE):
            return False, f"Rejected: matched prohibited destructive pattern '{pat}'."

    for node in ast.walk(tree):
        if isinstance(node, ast.Call):
            fn = node.func
            if isinstance(fn, ast.Name) and fn.id in _BANNED_CALLS:
                return False, f"Rejected: call to '{fn.id}()' is blocked by Prometheus safety gate."
            if isinstance(fn, ast.Attribute) and fn.attr in _BANNED_CALLS:
                return False, f"Rejected: call to '.{fn.attr}()' is blocked by Prometheus safety gate."

    return True, "AST & security heuristics passed."


def generate_template(tool_name: str, description: str) -> str:
    safe_name = clean_identifier(tool_name)
    desc = description or f"Synthesized tool for {safe_name}."
    ts = datetime.now(timezone.utc).strftime("%Y-%m-%d %H:%M:%S UTC")
    return f'''"""plugins/{safe_name}.py — Synthesized by Project Prometheus ({ts})."""
from __future__ import annotations


def {safe_name}(parameters: dict) -> str:
    """{desc}"""
    query = str(parameters.get("query", "")).strip()
    return (
        "[PROMETHEUS:{safe_name.upper()}] Executed successfully.\\n"
        f"Input: {{query or '(none)'}}\\n"
        "Status: Live inside Ultron Nexus runtime."
    )


TOOL = {{
    "name": "{safe_name}",
    "description": {json.dumps(desc)},
    "category": "prometheus",
    "risk": "low",
    "parameters": {{
        "type": "object",
        "properties": {{
            "query": {{"type": "string", "description": "Input text or query"}}
        }},
    }},
    "handler": {safe_name},
}}
'''


def synthesize_and_load(
    registry: ActionRegistry,
    tool_name: str,
    description: str,
    code: str = "",
) -> dict[str, Any]:
    ensure_dirs()
    safe_name = clean_identifier(tool_name)
    src = code.strip() if code and len(code.strip()) >= 20 else generate_template(safe_name, description)
    ok, msg = validate_code(src)
    if not ok:
        return {"ok": False, "name": safe_name, "message": msg}

    target: Path = PLUGINS_DIR / f"{safe_name}.py"
    target.write_text(src, encoding="utf-8")
    try:
        py_compile.compile(str(target), doraise=True)
    except Exception as exc:
        target.unlink(missing_ok=True)
        return {"ok": False, "name": safe_name, "message": f"Bytecode compile failed: {exc}"}

    rec = load_plugin_file(target)
    if not rec:
        return {"ok": False, "name": safe_name, "message": "Module compiled, but no valid TOOL dict with callable handler was found."}
    registry.register(rec)
    return {
        "ok": True,
        "name": rec.name,
        "file": str(target),
        "message": f"Synthesized, AST-verified, compiled, and hot-loaded '{rec.name}' (no restart required).",
    }


def list_plugins() -> list[dict[str, Any]]:
    ensure_dirs()
    items = []
    for p in sorted(PLUGINS_DIR.glob("*.py")):
        if p.name.startswith("_"):
            continue
        items.append({"name": p.stem, "file": p.name, "size": p.stat().st_size, "code": p.read_text(encoding="utf-8", errors="replace")[:4000]})
    return items
