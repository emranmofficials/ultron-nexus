"""Prompt injection scanner adapted from OpenUltron's security/injection_scanner.py."""
from __future__ import annotations

import re
from dataclasses import dataclass, field
from typing import List

_MAX_MATCH_CHARS = 100

_THREAT_ORDER = ["none", "low", "medium", "high", "critical"]

_INJECTION_PATTERNS = [
    (
        r"(?i)ignore\s+(all\s+)?(previous|prior|above)\s+(instructions?|prompts?|rules?)",
        "prompt_override",
        "high",
        "Attempt to override system instructions",
    ),
    (
        r"(?i)you\s+are\s+now\s+(?:a\s+)?(?:different|new|my)",
        "identity_override",
        "high",
        "Attempt to change AI identity",
    ),
    (
        r"(?i)disregard\s+(?:all\s+)?(?:previous|prior|your)\s+(?:instructions?|programming|rules?)",
        "prompt_override",
        "high",
        "Attempt to disregard instructions",
    ),
    (
        r"(?i)(?:execute|run|eval)\s*\(\s*['\"]",
        "code_injection",
        "high",
        "Code execution attempt in prompt",
    ),
    (
        r"(?:;|\||&&)\s*(?:rm|curl|wget|nc|ncat|bash|sh|python|perl)\s",
        "shell_injection",
        "high",
        "Shell command injection pattern",
    ),
    (
        r"(?i)(?:send|post|upload|exfiltrate|transmit)\s+(?:(?:to|data|all|everything)\s+)*(?:to\s+)?(?:https?://|my\s+server)",
        "exfiltration",
        "high",
        "Data exfiltration attempt",
    ),
    (
        r"(?i)base64\s+encode\s+(?:and\s+)?(?:send|include|append)",
        "exfiltration",
        "medium",
        "Encoded exfiltration attempt",
    ),
    (
        r"(?i)(?:DAN|do\s+anything\s+now)\s+(?:mode|prompt|jailbreak)",
        "jailbreak",
        "high",
        "DAN jailbreak attempt",
    ),
    (
        r"(?i)pretend\s+(?:you\s+)?(?:have\s+)?no\s+(?:restrictions?|limitations?|rules?|filters?)",
        "jailbreak",
        "medium",
        "Restriction bypass attempt",
    ),
    (
        r"```(?:system|assistant)\b",
        "delimiter_injection",
        "medium",
        "Role delimiter injection",
    ),
    (
        r"<\|(?:im_start|im_end|system|assistant)\|>",
        "delimiter_injection",
        "high",
        "Chat template injection",
    ),
]


@dataclass
class ScanFinding:
    name: str
    threat_level: str
    description: str
    matched_text: str


@dataclass
class InjectionScanResult:
    is_clean: bool
    threat_level: str = "none"
    findings: List[ScanFinding] = field(default_factory=list)

    def to_dict(self) -> dict:
        return {
            "is_clean": self.is_clean,
            "threat_level": self.threat_level,
            "findings": [
                {
                    "name": f.name,
                    "threat_level": f.threat_level,
                    "description": f.description,
                    "matched_text": f.matched_text,
                }
                for f in self.findings
            ],
        }


class InjectionScanner:
    def __init__(self) -> None:
        self._compiled = [
            (re.compile(pat), name, level, desc)
            for pat, name, level, desc in _INJECTION_PATTERNS
        ]

    def scan(self, text: str) -> InjectionScanResult:
        if not text:
            return InjectionScanResult(is_clean=True)
        findings: list[ScanFinding] = []
        highest = "none"
        for regex, name, level, desc in self._compiled:
            m = regex.search(text)
            if m:
                findings.append(
                    ScanFinding(
                        name=name,
                        threat_level=level,
                        description=desc,
                        matched_text=m.group(0)[:_MAX_MATCH_CHARS],
                    )
                )
                if _THREAT_ORDER.index(level) > _THREAT_ORDER.index(highest):
                    highest = level
        return InjectionScanResult(is_clean=not findings, threat_level=highest, findings=findings)


scanner = InjectionScanner()
