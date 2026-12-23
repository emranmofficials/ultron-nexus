"""Unified catalog of Ultron-main's 51 actions + OpenUltron's core modules.

Clearly tracks which capabilities run natively in pure-Python Termux mode vs
which activate extra desktop hooks (OpenCV, Playwright, PyAutoGUI, Home Assistant, BLE).
"""
from __future__ import annotations

UNIFIED_CATALOG: list[dict[str, str]] = [
    # God-Tier / Core
    {"name": "self_evolution", "origin": "Ultron-main", "category": "Evolution", "status": "active", "note": "Project Prometheus AST-checked hot-loader"},
    {"name": "chronos_predictive", "origin": "Ultron-main", "category": "Proactive", "status": "active", "note": "Context status, uptime & fatigue watch"},
    {"name": "cerebro_memory", "origin": "Ultron-main", "category": "Memory", "status": "active", "note": "Pure-Python Knowledge Graph + cosine RAG"},
    {"name": "voice_matrix", "origin": "Ultron-main", "category": "Voice", "status": "active", "note": "Browser Web Speech pitch/rate DSP tuning"},
    {"name": "voice_id", "origin": "OpenUltron", "category": "Voice", "status": "active", "note": "Owner voiceprint lock (Web Audio + optional ONNX)"},
    {"name": "owner_lock", "origin": "OpenUltron", "category": "Security", "status": "active", "note": "Local owner.key gate for privileged actions"},
    {"name": "credential_stripper", "origin": "OpenUltron", "category": "Security", "status": "active", "note": "Redacts API keys, tokens, OTPs, cards"},
    {"name": "injection_scanner", "origin": "OpenUltron", "category": "Security", "status": "active", "note": "Prompt/shell/exfil/jailbreak scanner"},
    {"name": "undo_stack", "origin": "Ultron-main", "category": "Safety", "status": "active", "note": "Shared thread-safe Undo stack (depth 10)"},
    {"name": "confirm_gate", "origin": "Both", "category": "Safety", "status": "active", "note": "Approval queue for irreversible actions"},
    # Security & Network
    {"name": "network_auditor", "origin": "Ultron-main", "category": "Cyber", "status": "active", "note": "Port probe, SSL/TLS cert & DNS audit"},
    {"name": "network_scanner", "origin": "Ultron-main", "category": "Cyber", "status": "active", "note": "Host latency & TCP port scan"},
    {"name": "airspace_sentinel", "origin": "Ultron-main", "category": "Cyber", "status": "desktop-extra", "note": "Requires bleak BLE library"},
    {"name": "sentry_protocol", "origin": "Ultron-main", "category": "Cyber", "status": "desktop-extra", "note": "Requires OpenCV webcam"},
    {"name": "biometric_sentinel", "origin": "Ultron-main", "category": "Cyber", "status": "desktop-extra", "note": "Requires OpenCV Face ID"},
    # Automation / Pilot
    {"name": "pilot_engine", "origin": "OpenUltron", "category": "Pilot", "status": "active", "note": "Safe planner, Esc×2 stop, password refusal"},
    {"name": "ghost_pilot", "origin": "Ultron-main", "category": "Pilot", "status": "desktop-extra", "note": "Requires pyautogui for live mouse control"},
    {"name": "browser_control", "origin": "Both", "category": "Pilot", "status": "desktop-extra", "note": "Requires playwright"},
    {"name": "computer_control", "origin": "Ultron-main", "category": "Pilot", "status": "desktop-extra", "note": "Desktop keyboard/mouse adapter"},
    {"name": "computer_settings", "origin": "Ultron-main", "category": "System", "status": "desktop-extra", "note": "OS volume/brightness/display adapter"},
    {"name": "system_command", "origin": "Both", "category": "System", "status": "active", "note": "Safe shell exec (owner-lock + confirm gated)"},
    {"name": "system_utility", "origin": "Ultron-main", "category": "System", "status": "active", "note": "OS, disk, memory, Python & env info"},
    {"name": "process_manager", "origin": "Ultron-main", "category": "System", "status": "active", "note": "Inspect processes (ps / psutil fallback)"},
    # DevOps & Files
    {"name": "workspace_recall", "origin": "Ultron-main", "category": "Memory", "status": "active", "note": "Notes & semantic search in SQLite"},
    {"name": "git_sentinel", "origin": "Ultron-main", "category": "DevOps", "status": "active", "note": "Git status, branch, log & diff summary"},
    {"name": "file_controller", "origin": "Both", "category": "Files", "status": "active", "note": "Sandboxed workspace read/write/list + Undo"},
    {"name": "code_helper", "origin": "Ultron-main", "category": "DevOps", "status": "active", "note": "AST syntax checker & snippet analyzer"},
    {"name": "dev_agent", "origin": "Ultron-main", "category": "DevOps", "status": "active", "note": "Delegates to Hybrid LLM + Prometheus"},
    # Daily Utilities & Channels
    {"name": "weather_report", "origin": "Both", "category": "Utility", "status": "active", "note": "Live keyless weather via wttr.in"},
    {"name": "calculator", "origin": "OpenUltron", "category": "Utility", "status": "active", "note": "Safe AST arithmetic evaluator"},
    {"name": "reminder", "origin": "Both", "category": "Utility", "status": "active", "note": "Persistent SQLite reminders with Undo"},
    {"name": "quick_timer", "origin": "Ultron-main", "category": "Utility", "status": "active", "note": "Countdown timer backed by reminders"},
    {"name": "web_search", "origin": "Both", "category": "Web", "status": "active", "note": "URL fetch / DuckDuckGo lite query"},
    {"name": "workspace_matrix", "origin": "Ultron-main", "category": "Workspace", "status": "active", "note": "Coding / Focus / Cyber / Chill presets"},
    {"name": "macro_protocol", "origin": "Ultron-main", "category": "Workspace", "status": "active", "note": "Chained multi-step local routines"},
    {"name": "telegram_bot", "origin": "Both", "category": "Channels", "status": "active", "note": "Stdlib long-polling bot with chat whitelist"},
    # Optional Hardware / Desktop extras from Ultron-main
    {"name": "gesture_control", "origin": "Ultron-main", "category": "Vision", "status": "desktop-extra", "note": "Project Minority (OpenCV hand tracking)"},
    {"name": "iot_overlord", "origin": "Ultron-main", "category": "IoT", "status": "desktop-extra", "note": "Project Genesis (Home Assistant / tinytuya)"},
    {"name": "optical_hud", "origin": "Ultron-main", "category": "Vision", "status": "desktop-extra", "note": "Requires pytesseract OCR"},
    {"name": "screen_processor", "origin": "Both", "category": "Vision", "status": "desktop-extra", "note": "Local Ollama vision / mss screenshot"},
    {"name": "war_room", "origin": "Ultron-main", "category": "Workspace", "status": "desktop-extra", "note": "Multi-monitor window tiling"},
    {"name": "meeting_scribe", "origin": "Ultron-main", "category": "Audio", "status": "desktop-extra", "note": "Requires SpeechRecognition/Whisper"},
    {"name": "youtube_video", "origin": "Ultron-main", "category": "Media", "status": "desktop-extra", "note": "Requires yt-dlp"},
    {"name": "android_bridge", "origin": "Ultron-main", "category": "Device", "status": "desktop-extra", "note": "Optional ADB bridge (disabled by default)"},
    {"name": "drone_swarm", "origin": "Ultron-main", "category": "Agent", "status": "active", "note": "Parallel task planner (hybrid LLM)"},
]
