"""Hybrid LLM Router using pure Python stdlib (zero dependencies).

Supports:
- Gemini API (generateContent REST)
- NVIDIA Nemotron (OpenAI-compatible REST)
- OpenRouter (:free models, OpenAI-compatible REST)
- Local Ollama (offline fallback, /api/chat)
- Any OpenAI-compatible endpoint
- Built-in Offline Deterministic Assistant fallback (when no API/Ollama is reachable)

Automatically redacts secrets before any cloud request (OpenUltron privacy rule).
"""
from __future__ import annotations

import json
import urllib.error
import urllib.request
from typing import Any

from ultron_nexus.security.credentials import stripper


def _http_post_json(url: str, payload: dict[str, Any], headers: dict[str, str], timeout: int = 30) -> dict[str, Any]:
    data = json.dumps(payload).encode("utf-8")
    req = urllib.request.Request(url, data=data, headers={"Content-Type": "application/json", **headers}, method="POST")
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return json.loads(resp.read().decode("utf-8", errors="replace"))


def _http_get_json(url: str, timeout: int = 3) -> dict[str, Any]:
    req = urllib.request.Request(url, method="GET")
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return json.loads(resp.read().decode("utf-8", errors="replace"))


def _call_gemini(api_key: str, model: str, system: str, messages: list[dict[str, str]], timeout: int) -> str:
    url = f"https://generativelanguage.googleapis.com/v1beta/models/{model}:generateContent?key={api_key}"
    contents = []
    for m in messages:
        role = "model" if m["role"] == "assistant" else "user"
        contents.append({"role": role, "parts": [{"text": m["content"]}]})
    payload: dict[str, Any] = {
        "contents": contents,
        "systemInstruction": {"parts": [{"text": system}]},
        "generationConfig": {"temperature": 0.6, "maxOutputTokens": 1024},
    }
    data = _http_post_json(url, payload, {}, timeout=timeout)
    cands = data.get("candidates") or []
    if not cands:
        raise RuntimeError("Gemini returned no candidates")
    parts = cands[0].get("content", {}).get("parts") or []
    return "".join(p.get("text", "") for p in parts).strip()


def _call_openai_compat(url: str, api_key: str, model: str, system: str, messages: list[dict[str, str]], timeout: int, extra_headers: dict[str, str] | None = None) -> str:
    headers = dict(extra_headers or {})
    if api_key:
        headers["Authorization"] = f"Bearer {api_key}"
    payload = {
        "model": model,
        "messages": [{"role": "system", "content": system}] + messages,
        "temperature": 0.6,
        "max_tokens": 1024,
    }
    data = _http_post_json(url, payload, headers, timeout=timeout)
    choices = data.get("choices") or []
    if not choices:
        raise RuntimeError("LLM returned no choices")
    return str(choices[0].get("message", {}).get("content", "")).strip()


def _call_ollama(base_url: str, model: str, system: str, messages: list[dict[str, str]], timeout: int) -> str:
    url = base_url.rstrip("/") + "/api/chat"
    payload = {
        "model": model,
        "messages": [{"role": "system", "content": system}] + messages,
        "stream": False,
    }
    data = _http_post_json(url, payload, {}, timeout=timeout)
    msg = data.get("message", {})
    return str(msg.get("content", "")).strip()


def probe_backends(cfg: dict[str, Any]) -> dict[str, Any]:
    ai = cfg.get("ai", {})
    ollama_url = ai.get("ollama_url", "http://127.0.0.1:11434").rstrip("/")
    ollama_online = False
    ollama_models: list[str] = []
    try:
        tags = _http_get_json(f"{ollama_url}/api/tags", timeout=1)
        ollama_online = True
        ollama_models = [m.get("name", "") for m in tags.get("models", []) if m.get("name")]
    except Exception:
        pass
    return {
        "configured_provider": ai.get("provider", "auto"),
        "gemini_ready": bool(ai.get("gemini_api_key")),
        "nvidia_ready": bool(ai.get("nvidia_api_key")),
        "openrouter_ready": bool(ai.get("openrouter_api_key")),
        "openai_compat_ready": bool(ai.get("openai_compat_base_url") and ai.get("openai_compat_model")),
        "ollama_online": ollama_online,
        "ollama_models": ollama_models,
        "offline_fallback": True,
    }


def _offline_reply(user_text: str, honorific: str, tool_context: str = "") -> str:
    low = (user_text or "").lower()
    if tool_context:
        return f"{honorific}, here is what I executed locally:\n{tool_context}"
    if any(k in low for k in ("hello", "hi", "hey", "নমস্কার", "হ্যালো", "সালাম")):
        return (
            f"Online and listening, {honorific}. No cloud key or Ollama server is active right now, "
            "so I am running in Offline Tactical Mode — try commands like 'time', 'status', 'audit network', "
            "'remind me in 5 minutes ...', 'calc 12*34', 'remember ...', 'recall ...', 'weather Dhaka', or 'undo'."
        )
    if any(k in low for k in ("help", "সাহায্য", "কি করতে পারো", "what can you do")):
        return (
            f"At your service, {honorific}. Even offline I can run local actions: system status, "
            "network/SSL/DNS audit, Cerebro knowledge graph memory, notes & FTS recall, reminders, "
            "calculator, workspace files with Undo, Pilot task planning, and Prometheus tool synthesis. "
            "Add a Gemini, NVIDIA Nemotron, OpenRouter key — or start Ollama — in Settings for full LLM reasoning."
        )
    return (
        f"Received, {honorific}. No external LLM or local Ollama model is currently reachable, "
        "so I cannot generate free-form prose yet. However, all local tools, Cerebro memory, "
        "security scanning, and Pilot planning are active. Configure Gemini / NVIDIA / OpenRouter / Ollama in Settings."
    )


def generate_reply(
    cfg: dict[str, Any],
    system_prompt: str,
    messages: list[dict[str, str]],
    tool_context: str = "",
) -> dict[str, Any]:
    ai = cfg.get("ai", {})
    sec = cfg.get("security", {})
    honorific = cfg.get("honorific", "Boss")
    timeout = int(ai.get("timeout_seconds", 30))
    provider = (ai.get("provider") or "auto").lower()

    # OpenUltron privacy guarantee: redact secrets before sending to cloud LLMs
    redact_cloud = sec.get("redact_secrets_before_cloud", True)
    redacted_types: list[str] = []

    def _sanitize_messages(msgs: list[dict[str, str]]) -> list[dict[str, str]]:
        if not redact_cloud:
            return msgs
        safe_msgs = []
        for m in msgs:
            c, found = stripper.strip(m.get("content", ""))
            redacted_types.extend(found)
            safe_msgs.append({"role": m["role"], "content": c})
        return safe_msgs

    safe_messages = _sanitize_messages(messages)
    safe_system = stripper.redact(system_prompt) if redact_cloud else system_prompt

    order: list[str]
    if provider == "offline":
        order = []
    elif provider == "auto":
        order = ["gemini", "nvidia", "openrouter", "openai_compat", "ollama"]
    else:
        order = [provider, "ollama"] if provider != "ollama" else ["ollama"]

    errors: list[str] = []
    for p in order:
        try:
            if p == "gemini" and ai.get("gemini_api_key"):
                text = _call_gemini(
                    ai["gemini_api_key"],
                    ai.get("gemini_model", "gemini-2.0-flash"),
                    safe_system,
                    safe_messages,
                    timeout,
                )
                return {"reply": text, "provider": "gemini", "model": ai.get("gemini_model"), "redacted": sorted(set(redacted_types)), "errors": errors}
            if p == "nvidia" and ai.get("nvidia_api_key"):
                text = _call_openai_compat(
                    "https://integrate.api.nvidia.com/v1/chat/completions",
                    ai["nvidia_api_key"],
                    ai.get("nvidia_model", "nvidia/llama-3.1-nemotron-70b-instruct"),
                    safe_system,
                    safe_messages,
                    timeout,
                )
                return {"reply": text, "provider": "nvidia", "model": ai.get("nvidia_model"), "redacted": sorted(set(redacted_types)), "errors": errors}
            if p == "openrouter" and ai.get("openrouter_api_key"):
                text = _call_openai_compat(
                    "https://openrouter.ai/api/v1/chat/completions",
                    ai["openrouter_api_key"],
                    ai.get("openrouter_model", "meta-llama/llama-3.3-70b-instruct:free"),
                    safe_system,
                    safe_messages,
                    timeout,
                    extra_headers={"X-Title": "Ultron Nexus"},
                )
                return {"reply": text, "provider": "openrouter", "model": ai.get("openrouter_model"), "redacted": sorted(set(redacted_types)), "errors": errors}
            if p == "openai_compat" and ai.get("openai_compat_base_url") and ai.get("openai_compat_model"):
                url = ai["openai_compat_base_url"].rstrip("/") + "/chat/completions"
                text = _call_openai_compat(
                    url,
                    ai.get("openai_compat_api_key", ""),
                    ai["openai_compat_model"],
                    safe_system,
                    safe_messages,
                    timeout,
                )
                return {"reply": text, "provider": "openai_compat", "model": ai["openai_compat_model"], "redacted": sorted(set(redacted_types)), "errors": errors}
            if p == "ollama":
                text = _call_ollama(
                    ai.get("ollama_url", "http://127.0.0.1:11434"),
                    ai.get("ollama_model", "qwen3.5:2b"),
                    safe_system,
                    messages,  # local only
                    min(timeout, 25),
                )
                return {"reply": text, "provider": "ollama", "model": ai.get("ollama_model"), "redacted": [], "errors": errors}
        except (urllib.error.URLError, urllib.error.HTTPError, TimeoutError, OSError, RuntimeError, ValueError) as exc:
            errors.append(f"{p}: {exc}")

    last_user = messages[-1]["content"] if messages else ""
    return {
        "reply": _offline_reply(last_user, honorific, tool_context=tool_context),
        "provider": "offline",
        "model": "local-deterministic",
        "redacted": sorted(set(redacted_types)),
        "errors": errors,
    }
