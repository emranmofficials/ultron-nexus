"""Thread-safe shared Undo stack from Ultron-main (core/undo.py)."""
from __future__ import annotations

import threading
import time
from dataclasses import dataclass, field
from typing import Callable

MAX_DEPTH = 10


@dataclass
class _Entry:
    label: str
    undo: Callable[[], str]
    at: float = field(default_factory=time.time)


_stack: list[_Entry] = []
_lock = threading.Lock()


def push_undo(label: str, undo_fn: Callable[[], str]) -> None:
    if not callable(undo_fn):
        return
    with _lock:
        _stack.append(_Entry(label=str(label)[:120], undo=undo_fn))
        while len(_stack) > MAX_DEPTH:
            _stack.pop(0)


def can_undo() -> bool:
    with _lock:
        return bool(_stack)


def peek() -> str:
    with _lock:
        return _stack[-1].label if _stack else ""


def history() -> list[dict]:
    with _lock:
        return [{"label": e.label, "at": e.at} for e in reversed(_stack)]


def undo_last() -> str:
    with _lock:
        entry = _stack.pop() if _stack else None
    if entry is None:
        return "Nothing to undo right now. Reversible actions (files, notes, memory, workspace presets) are tracked automatically."
    try:
        detail = entry.undo() or ""
    except Exception as e:
        return f"Could not undo '{entry.label}': {e}"
    return f"Undone: {entry.label}." + (f" {detail}" if detail else "")


def clear() -> None:
    with _lock:
        _stack.clear()
