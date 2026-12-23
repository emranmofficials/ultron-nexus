#!/usr/bin/env python3
"""Ultron Nexus launcher — zero-dependency CLI & Local Web HUD server."""
from __future__ import annotations

import argparse
import sys

from ultron_nexus import __version__
from ultron_nexus.cli import run_cli
from ultron_nexus.config import load_config
from ultron_nexus.engine import UltronEngine
from ultron_nexus.server.app import create_server


def main() -> int:
    parser = argparse.ArgumentParser(description="Ultron Nexus — Unified AI Assistant (OpenUltron + Ultron-main)")
    parser.add_argument("mode", nargs="?", default="web", choices=["web", "cli", "status"], help="Launch mode: web HUD, interactive cli, or status JSON")
    parser.add_argument("--host", default=None, help="Bind host (default: 127.0.0.1)")
    parser.add_argument("--port", type=int, default=None, help="Bind port (default: 8765)")
    args = parser.parse_args()

    cfg = load_config()
    engine = UltronEngine()

    if args.mode == "status":
        import json
        print(json.dumps(engine.overview(), indent=2, ensure_ascii=False))
        return 0

    if args.mode == "cli":
        return run_cli(engine)

    host = args.host or cfg.get("server", {}).get("host", "127.0.0.1")
    port = args.port or int(cfg.get("server", {}).get("port", 8765))
    httpd, _ = create_server(host=host, port=port, engine=engine)
    print(f"======================================================")
    print(f"  ULTRON NEXUS v{__version__} — LOCAL HUD ONLINE")
    print(f"  Open in browser: http://{host}:{port}")
    print(f"  Active tools:    {engine.registry.count()} | Telemetry: OFF")
    print(f"  Press Ctrl+C to stop.")
    print(f"======================================================")
    try:
        httpd.serve_forever()
    except KeyboardInterrupt:
        print("\nShutting down Ultron Nexus.")
    finally:
        engine.telegram.stop()
        httpd.server_close()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
