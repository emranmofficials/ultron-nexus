"""Drop-in plugin template for Ultron Nexus (Project Prometheus compatible)."""
from __future__ import annotations


def example_tool(parameters: dict) -> str:
    query = str(parameters.get("query", "")).strip()
    return f"Example plugin received: {query}"


TOOL = {
    "name": "example_tool",
    "description": "Template plugin showing how to extend Ultron Nexus.",
    "category": "custom",
    "risk": "low",
    "parameters": {
        "type": "object",
        "properties": {
            "query": {"type": "string", "description": "Input text"},
        },
    },
    "handler": example_tool,
}
