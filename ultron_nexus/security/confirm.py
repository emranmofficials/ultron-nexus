"""Confirmation queue for irreversible or high-risk actions (inspired by Ultron-main core/confirm.py and OpenUltron Pilot safety)."""
from __future__ import annotations

import secrets
import threading
import time
from dataclasses import dataclass, field
from typing import Callable

PENDING_TTL_SECONDS = 300.0


@dataclass
class PendingConfirmation:
    id: str
    action: str
    description: str
    risk: str
    params: dict
    execute_fn: Callable[[], str]
    created_at: float = field(default_factory=time.time)

    def to_dict(self) -> dict:
        return {
            "id": self.id,
            "action": self.action,
            "description": self.description,
            "risk": self.risk,
            "params": self.params,
            "created_at": self.created_at,
            "expires_in": max(0, int(PENDING_TTL_SECONDS - (time.time() - self.created_at))),
        }


_PENDING: dict[str, PendingConfirmation] = {}
_LOCK = threading.Lock()


def _prune() -> None:
    now = time.time()
    expired = [k for k, v in _PENDING.items() if now - v.created_at > PENDING_TTL_SECONDS]
    for k in expired:
        _PENDING.pop(k, None)


def request_confirmation(
    action: str,
    description: str,
    params: dict,
    execute_fn: Callable[[], str],
    risk: str = "high",
) -> PendingConfirmation:
    cid = secrets.token_hex(6)
    item = PendingConfirmation(
        id=cid,
        action=action,
        description=description,
        risk=risk,
        params=params,
        execute_fn=execute_fn,
    )
    with _LOCK:
        _prune()
        _PENDING[cid] = item
    return item


def list_pending() -> list[dict]:
    with _LOCK:
        _prune()
        return [v.to_dict() for v in sorted(_PENDING.values(), key=lambda x: x.created_at, reverse=True)]


def resolve(confirm_id: str, approve: bool) -> tuple[bool, str]:
    with _LOCK:
        _prune()
        item = _PENDING.pop(confirm_id, None)
    if item is None:
        return False, f"Confirmation '{confirm_id}' not found or expired."
    if not approve:
        return True, f"Cancelled risky action '{item.action}'."
    try:
        return True, str(item.execute_fn())
    except Exception as e:
        return False, f"Approved action '{item.action}' failed: {e}"
