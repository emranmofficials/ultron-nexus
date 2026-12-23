"""Credential & secret redaction before cloud calls, memory storage, or audit logging.

Extends OpenUltron's CredentialStripper with Gemini, NVIDIA, OpenRouter,
private key, OTP, and payment card number patterns.
"""
from __future__ import annotations

import re
from typing import List, Tuple

_CREDENTIAL_PATTERNS: List[Tuple[str, re.Pattern[str]]] = [
    ("openai_or_api_key", re.compile(r"\bsk-[a-zA-Z0-9_-]{20,}")),
    ("gemini_api_key", re.compile(r"\bAIza[0-9A-Za-z\-_]{35}\b")),
    ("nvidia_api_key", re.compile(r"\bnvapi-[0-9A-Za-z\-_]{20,}\b")),
    ("aws_key", re.compile(r"\bAKIA[0-9A-Z]{16}\b")),
    ("github_token", re.compile(r"\bgh[pousr]_[a-zA-Z0-9]{36,}\b")),
    ("slack_token", re.compile(r"\bxox[baprs]-[0-9A-Za-z\-]{10,}\b")),
    ("telegram_token", re.compile(r"\b\d{8,10}:[A-Za-z0-9_-]{35}\b")),
    ("bearer_token", re.compile(r"Bearer\s+[a-zA-Z0-9_\-\.]{20,}", re.IGNORECASE)),
    ("private_key", re.compile(r"-----BEGIN [A-Z ]+ PRIVATE KEY-----[\s\S]+?-----END [A-Z ]+ PRIVATE KEY-----")),
    ("card_number", re.compile(r"\b(?:\d[ -]*?){13,19}\b")),
    ("otp_code", re.compile(r"(?i)\b(?:otp|one[- ]time(?: pass(?:code|word))?|verification code)\s*(?:is|:|=)\s*(\d{4,8})\b")),
]


def _luhn_ok(digits: str) -> bool:
    if not (13 <= len(digits) <= 19) or not digits.isdigit():
        return False
    total = 0
    for i, ch in enumerate(reversed(digits)):
        n = int(ch)
        if i % 2 == 1:
            n *= 2
            if n > 9:
                n -= 9
        total += n
    return total % 10 == 0


class CredentialStripper:
    """Redacts API keys, tokens, private keys, OTPs, and Luhn-valid card numbers."""

    def strip(self, text: str) -> tuple[str, list[str]]:
        if not text:
            return "", []
        found: list[str] = []
        result = text
        for label, pattern in _CREDENTIAL_PATTERNS:
            if label == "card_number":
                def _repl_card(m: re.Match[str]) -> str:
                    digits = re.sub(r"\D", "", m.group(0))
                    if _luhn_ok(digits):
                        found.append(label)
                        return f"[REDACTED:{label}]"
                    return m.group(0)
                result = pattern.sub(_repl_card, result)
            elif label == "otp_code":
                def _repl_otp(m: re.Match[str]) -> str:
                    found.append(label)
                    full = m.group(0)
                    code = m.group(1)
                    return full[: -len(code)] + "[REDACTED:otp_code]"
                result = pattern.sub(_repl_otp, result)
            else:
                def _repl(m: re.Match[str], lbl: str = label) -> str:
                    found.append(lbl)
                    return f"[REDACTED:{lbl}]"
                result = pattern.sub(_repl, result)
        return result, sorted(set(found))

    def redact(self, text: str) -> str:
        cleaned, _ = self.strip(text)
        return cleaned

    def looks_secret(self, text: str) -> bool:
        _, found = self.strip(text)
        return bool(found)


stripper = CredentialStripper()


def wrap_tool_output(tool_name: str, content: str, success: bool = True) -> str:
    """Wrap tool output in XML boundary markers with secrets redacted."""
    status = "success" if success else "error"
    safe = stripper.redact(content)
    return f'<tool_result name="{tool_name}" status="{status}">\n{safe}\n</tool_result>'
