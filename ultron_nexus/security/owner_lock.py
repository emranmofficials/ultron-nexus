"""Owner lock adapted from OpenUltron's owner_lock.py.

Stores a local random secret in ~/.ultron_nexus/owner.key (mode 0600).
When enabled, owner-only actions (self-evolution, shell exec, config change,
pilot control, restart) require the X-Ultron-Owner header or CLI owner context.
"""
from __future__ import annotations

import os
import secrets
from contextvars import ContextVar

from ultron_nexus.config import DATA_DIR, ensure_dirs

KEY_FILE = DATA_DIR / "owner.key"
OWNER_ONLY_ACTIONS = {
    "prometheus_evolve",
    "system_command",
    "self_dev",
    "restart",
    "config_update",
}
owner_ok: ContextVar[bool] = ContextVar("owner_ok", default=False)


def locked() -> bool:
    return KEY_FILE.exists()


def enable() -> str:
    ensure_dirs()
    if not KEY_FILE.exists():
        key = secrets.token_hex(32)
        KEY_FILE.write_text(key, encoding="utf-8")
        try:
            os.chmod(KEY_FILE, 0o600)
        except OSError:
            pass
    return KEY_FILE.read_text(encoding="utf-8").strip()


def disable() -> None:
    KEY_FILE.unlink(missing_ok=True)


def verify(token: str | None) -> bool:
    if not token or not KEY_FILE.exists():
        return False
    expected = KEY_FILE.read_text(encoding="utf-8").strip()
    return secrets.compare_digest(token.strip(), expected)


def allowed(action_name: str) -> bool:
    if action_name not in OWNER_ONLY_ACTIONS:
        return True
    if not locked():
        return True
    return owner_ok.get()
