"""Configuration manager for Ultron Nexus.

Follows OpenUltron's local-first defaults (127.0.0.1 binding, telemetry off,
secrets kept outside git) and supports hybrid AI backends: Gemini, NVIDIA
Nemotron, OpenRouter, Ollama (offline), or built-in offline assistant fallback.
"""
from __future__ import annotations

import json
import os
from pathlib import Path
from typing import Any

APP_ROOT = Path(__file__).resolve().parent.parent
DATA_DIR = Path(os.environ.get("ULTRON_NEXUS_HOME", Path.home() / ".ultron_nexus"))
CONFIG_PATH = DATA_DIR / "config.json"
WORKSPACE_DIR = DATA_DIR / "workspace"
PLUGINS_DIR = APP_ROOT / "plugins"
DB_PATH = DATA_DIR / "ultron_nexus.db"

DEFAULT_CONFIG: dict[str, Any] = {
    "app_name": "Ultron Nexus",
    "honorific": "Boss",
    "persona_mode": "ultron",  # ultron | neutral
    "server": {
        "host": "127.0.0.1",
        "port": 8765,
    },
    "ai": {
        "provider": "auto",  # auto | gemini | nvidia | openrouter | ollama | openai_compat | offline
        "gemini_api_key": "",
        "gemini_model": "gemini-2.0-flash",
        "nvidia_api_key": "",
        "nvidia_model": "nvidia/llama-3.1-nemotron-70b-instruct",
        "openrouter_api_key": "",
        "openrouter_model": "meta-llama/llama-3.3-70b-instruct:free",
        "ollama_url": "http://127.0.0.1:11434",
        "ollama_model": "qwen3.5:2b",
        "openai_compat_base_url": "",
        "openai_compat_api_key": "",
        "openai_compat_model": "",
        "timeout_seconds": 30,
    },
    "security": {
        "redact_secrets_before_cloud": True,
        "scan_prompt_injection": True,
        "require_confirm_for_risky": True,
        "voice_id_threshold": 0.78,
        "block_password_typing_in_pilot": True,
    },
    "voice": {
        "wake_word": "ultron",
        "wake_words": ["ultron", "hey ultron", "আলট্রন"],
        "tts_rate": 0.96,
        "tts_pitch": 0.78,
        "tts_lang": "en-US",
    },
    "telegram": {
        "enabled": False,
        "bot_token": "",
        "allowed_chat_ids": [],
    },
    "telemetry_enabled": False,  # Always off (OpenUltron privacy stance)
}


def ensure_dirs() -> None:
    DATA_DIR.mkdir(parents=True, exist_ok=True)
    WORKSPACE_DIR.mkdir(parents=True, exist_ok=True)
    PLUGINS_DIR.mkdir(parents=True, exist_ok=True)


def _deep_merge(base: dict[str, Any], override: dict[str, Any]) -> dict[str, Any]:
    out = dict(base)
    for k, v in override.items():
        if isinstance(v, dict) and isinstance(out.get(k), dict):
            out[k] = _deep_merge(out[k], v)
        else:
            out[k] = v
    return out


def load_config() -> dict[str, Any]:
    ensure_dirs()
    data: dict[str, Any] = {}
    if CONFIG_PATH.exists():
        try:
            data = json.loads(CONFIG_PATH.read_text(encoding="utf-8"))
        except Exception:
            data = {}
    cfg = _deep_merge(DEFAULT_CONFIG, data)

    # Environment variable overrides (never force-written to disk)
    env_map = {
        "GEMINI_API_KEY": ("ai", "gemini_api_key"),
        "NVIDIA_API_KEY": ("ai", "nvidia_api_key"),
        "OPENROUTER_API_KEY": ("ai", "openrouter_api_key"),
        "OLLAMA_HOST": ("ai", "ollama_url"),
        "ULTRON_MODEL": ("ai", "ollama_model"),
        "TELEGRAM_BOT_TOKEN": ("telegram", "bot_token"),
        "ULTRON_HONORIFIC": (None, "honorific"),
    }
    for env_key, (section, field) in env_map.items():
        val = os.environ.get(env_key, "").strip()
        if val:
            if section:
                cfg[section][field] = val
            else:
                cfg[field] = val

    # Telemetry is unconditionally forced off
    cfg["telemetry_enabled"] = False
    return cfg


def save_config(updates: dict[str, Any]) -> dict[str, Any]:
    ensure_dirs()
    current = {}
    if CONFIG_PATH.exists():
        try:
            current = json.loads(CONFIG_PATH.read_text(encoding="utf-8"))
        except Exception:
            current = {}
    # Never let callers overwrite secrets with masked placeholders
    cleaned = _strip_masked(updates)
    merged = _deep_merge(current, cleaned)
    merged["telemetry_enabled"] = False
    CONFIG_PATH.write_text(json.dumps(merged, indent=2, ensure_ascii=False), encoding="utf-8")
    try:
        os.chmod(CONFIG_PATH, 0o600)
    except OSError:
        pass
    return load_config()


def _strip_masked(obj: Any) -> Any:
    if isinstance(obj, dict):
        out = {}
        for k, v in obj.items():
            if isinstance(v, str) and v.startswith("••••"):
                continue
            out[k] = _strip_masked(v)
        return out
    return obj


def public_config(cfg: dict[str, Any] | None = None) -> dict[str, Any]:
    """Return config safe for sending to the web UI (masks API keys and tokens)."""
    c = cfg if cfg is not None else load_config()
    clone = json.loads(json.dumps(c))
    secret_fields = [
        ("ai", "gemini_api_key"),
        ("ai", "nvidia_api_key"),
        ("ai", "openrouter_api_key"),
        ("ai", "openai_compat_api_key"),
        ("telegram", "bot_token"),
    ]
    for sec, key in secret_fields:
        val = clone.get(sec, {}).get(key, "")
        if val:
            clone[sec][key] = f"••••{val[-4:]}" if len(val) > 4 else "••••"
    return clone
