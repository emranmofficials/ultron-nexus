"""Auto-discovery ActionRegistry inspired by Ultron-main's core/action_loader.py,
enhanced with OpenUltron's OwnerLock, Audit Log, and CredentialStripper.
"""
from __future__ import annotations

import importlib.util
import re
import sys
import time
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Callable

from ultron_nexus.config import PLUGINS_DIR
from ultron_nexus.security import owner_lock
from ultron_nexus.security.audit import log_action
from ultron_nexus.security.credentials import stripper

_NAME_RE = re.compile(r"^[a-zA-Z_][a-zA-Z0-9_]{0,63}$")


@dataclass
class ActionRecord:
    name: str
    description: str
    category: str = "general"
    risk: str = "low"  # low | medium | high
    owner_only: bool = False
    source: str = "builtin"
    parameters: dict[str, Any] = field(default_factory=lambda: {"type": "object", "properties": {}})
    handler: Callable[..., str] | None = None
    file: str = ""

    def to_dict(self) -> dict[str, Any]:
        return {
            "name": self.name,
            "description": self.description,
            "category": self.category,
            "risk": self.risk,
            "owner_only": self.owner_only,
            "source": self.source,
            "parameters": self.parameters,
            "file": self.file,
        }


class ActionRegistry:
    def __init__(self) -> None:
        self._actions: dict[str, ActionRecord] = {}

    def register(self, rec: ActionRecord) -> None:
        if not _NAME_RE.match(rec.name):
            raise ValueError(f"Invalid action name: {rec.name}")
        if not callable(rec.handler):
            raise ValueError(f"Action '{rec.name}' has no callable handler.")
        self._actions[rec.name] = rec

    def has(self, name: str) -> bool:
        return name in self._actions

    def get(self, name: str) -> ActionRecord | None:
        return self._actions.get(name)

    def list_actions(self) -> list[dict[str, Any]]:
        return [self._actions[k].to_dict() for k in sorted(self._actions)]

    def count(self) -> int:
        return len(self._actions)

    def run(self, name: str, params: dict[str, Any] | None = None, source: str = "api") -> tuple[bool, str]:
        rec = self._actions.get(name)
        if rec is None:
            return False, f"Action '{name}' not found."
        if rec.owner_only and not owner_lock.allowed(name):
            msg = f"Action '{name}' is locked. Provide valid X-Ultron-Owner key."
            log_action(name, params, msg, status="denied", source=source)
            return False, msg

        t0 = time.monotonic()
        try:
            out = str(rec.handler(params or {}) or "Done.")
            safe_out = stripper.redact(out)
            dur = (time.monotonic() - t0) * 1000.0
            log_action(name, params, safe_out, status="ok", source=source, duration_ms=dur)
            return True, safe_out
        except Exception as exc:
            err = f"Action '{name}' failed: {exc}"
            dur = (time.monotonic() - t0) * 1000.0
            log_action(name, params, err, status="error", source=source, duration_ms=dur)
            return False, err

    def load_plugins_dir(self, plugins_dir: Path | None = None) -> list[str]:
        target = plugins_dir or PLUGINS_DIR
        loaded: list[str] = []
        if not target.exists():
            return loaded
        for py in sorted(target.glob("*.py")):
            if py.name.startswith("_"):
                continue
            try:
                rec = load_plugin_file(py)
                if rec:
                    self.register(rec)
                    loaded.append(rec.name)
            except Exception:
                continue
        return loaded


def load_plugin_file(py_path: Path) -> ActionRecord | None:
    mod_name = f"ultron_nexus_plugin_{py_path.stem}"
    spec = importlib.util.spec_from_file_location(mod_name, py_path)
    if not spec or not spec.loader:
        return None
    mod = importlib.util.module_from_spec(spec)
    sys.modules[mod_name] = mod
    spec.loader.exec_module(mod)
    tool = getattr(mod, "TOOL", None) or getattr(mod, "PLUGIN", None)
    if not isinstance(tool, dict):
        return None
    name = str(tool.get("name", "")).strip()
    handler = tool.get("handler")
    if not _NAME_RE.match(name) or not callable(handler):
        return None
    return ActionRecord(
        name=name,
        description=str(tool.get("description", "Custom plugin tool")),
        category=str(tool.get("category", "prometheus")),
        risk=str(tool.get("risk", "medium")),
        owner_only=bool(tool.get("owner_only", False)),
        source="plugin",
        parameters=tool.get("parameters") or {"type": "object", "properties": {}},
        handler=handler,
        file=py_path.name,
    )
