"""Lightweight interactive Python CLI for Ultron Nexus (Termux/Android friendly)."""
from __future__ import annotations

import json
import sys

from ultron_nexus import __version__
from ultron_nexus.actions.builtins import build_default_registry
from ultron_nexus.engine import UltronEngine
from ultron_nexus.security import owner_lock


def run_cli(engine: UltronEngine | None = None) -> int:
    eng = engine or UltronEngine()
    # Direct CLI runs on the local device belong to the owner session
    owner_lock.owner_ok.set(True)

    print(f"=== ULTRON NEXUS v{__version__} (CLI Mode) ===")
    print("Type commands or chat naturally. Special: /status, /tools, /undo, /graph, /quit")
    print("-" * 58)
    while True:
        try:
            line = input("\nYou> ").strip()
        except (EOFError, KeyboardInterrupt):
            print("\nShutting down Ultron Nexus.")
            return 0
        if not line:
            continue
        if line in ("/quit", "/exit", "exit", "quit"):
            print("Ultron> Standing by, Boss.")
            return 0
        if line == "/status":
            print(json.dumps(eng.overview(), indent=2, ensure_ascii=False))
            continue
        if line == "/tools":
            for a in eng.registry.list_actions():
                tag = " [OWNER]" if a["owner_only"] else ""
                print(f"  - {a['name']:<20} ({a['category']}){tag}: {a['description']}")
            continue
        if line == "/undo":
            _, out = eng.registry.run("undo", {}, source="cli")
            print(f"Ultron> {out}")
            continue
        if line == "/graph":
            from ultron_nexus.memory import cerebro
            g = cerebro.get_graph(limit=30)
            print(f"Nodes: {len(g['nodes'])} | Edges: {len(g['edges'])}")
            for n in g["nodes"]:
                print(f"  * {n['label']} [{n['node_type']}]")
            continue

        res = eng.chat(line, source="cli")
        badge = f"[{res.get('provider', 'local')}]"
        print(f"Ultron {badge}> {res['reply']}")
