"""Voice ID (Owner Voiceprint Lock) — pure-Python adapter inspired by OpenUltron's voice_id.py.

In the browser HUD, Web Audio API extracts a lightweight normalized spectral
feature vector from 3 enrollment phrases and saves the mean voiceprint locally
in ~/.ultron_nexus/voiceid_owner.json. On desktop with onnxruntime + numpy,
this module also reports whether WeSpeaker ResNet34 neural Voice ID is available.
"""
from __future__ import annotations

import json
import math
import os
from pathlib import Path
from typing import Any

from ultron_nexus.config import DATA_DIR, ensure_dirs

PRINT_PATH = DATA_DIR / "voiceid_owner.json"
ENROLL_LINES = [
    "Ultron, what's the weather like today?",
    "Ultron, run a quick security check and report status.",
    "Ultron, set a timer for ten minutes and remind me to stretch.",
]


def _normalize(vec: list[float]) -> list[float]:
    norm = math.sqrt(sum(float(x) * float(x) for x in vec))
    if norm <= 1e-9:
        return [0.0 for _ in vec]
    return [float(x) / norm for x in vec]


def _cosine(a: list[float], b: list[float]) -> float:
    n = min(len(a), len(b))
    if n == 0:
        return 0.0
    return sum(a[i] * b[i] for i in range(n))


def desktop_onnx_available() -> bool:
    try:
        __import__("onnxruntime")
        __import__("numpy")
        return True
    except ImportError:
        return False


def status() -> dict[str, Any]:
    enrolled = PRINT_PATH.exists()
    samples = 0
    dim = 0
    if enrolled:
        try:
            d = json.loads(PRINT_PATH.read_text(encoding="utf-8"))
            samples = int(d.get("samples", 0))
            dim = len(d.get("vector", []))
        except Exception:
            enrolled = False
    return {
        "active": enrolled,
        "samples": samples,
        "vector_dim": dim,
        "mode": "onnx-wespeaker-ready" if desktop_onnx_available() else "web-audio-spectral",
        "enroll_lines": ENROLL_LINES,
    }


def enroll(vectors: list[list[float]]) -> dict[str, Any]:
    clean = [_normalize(v) for v in vectors if isinstance(v, list) and len(v) >= 8]
    if not clean:
        raise ValueError("Provide at least one valid voice feature vector (min 8 bands).")
    dim = min(len(v) for v in clean)
    mean = [sum(v[i] for v in clean) / len(clean) for i in range(dim)]
    unit = _normalize(mean)
    ensure_dirs()
    PRINT_PATH.write_text(
        json.dumps({"vector": unit, "samples": len(clean), "dim": dim}, indent=2),
        encoding="utf-8",
    )
    try:
        os.chmod(PRINT_PATH, 0o600)
    except OSError:
        pass
    return status()


def verify(vector: list[float], threshold: float = 0.78) -> dict[str, Any]:
    if not PRINT_PATH.exists():
        return {"active": False, "allowed": True, "score": None, "threshold": threshold}
    data = json.loads(PRINT_PATH.read_text(encoding="utf-8"))
    owner = data.get("vector", [])
    score = _cosine(_normalize(vector), owner)
    return {
        "active": True,
        "allowed": score >= threshold,
        "score": round(score, 4),
        "threshold": threshold,
    }


def forget() -> bool:
    existed = PRINT_PATH.exists()
    PRINT_PATH.unlink(missing_ok=True)
    return existed
