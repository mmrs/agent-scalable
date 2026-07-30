"""Terminal formatting. Honours NO_COLOR and non-tty output."""

from __future__ import annotations

import os
import sys
from typing import Sequence

_ENABLED = sys.stdout.isatty() and not os.environ.get("NO_COLOR")

CODES = {
    "reset": "\033[0m", "bold": "\033[1m", "dim": "\033[2m",
    "red": "\033[31m", "green": "\033[32m", "yellow": "\033[33m",
    "blue": "\033[34m", "magenta": "\033[35m", "cyan": "\033[36m",
    "grey": "\033[90m",
    "on_red": "\033[41m", "on_green": "\033[42m", "on_yellow": "\033[43m",
    "on_blue": "\033[44m",
}

ACTION_STYLE = {
    "SELL": ("on_red", "bold"),
    "TRIM": ("on_yellow", "bold"),
    "BUY": ("on_green", "bold"),
    "WATCH": ("on_blue", "bold"),
    "INFO": ("grey",),
}


def paint(text: str, *styles: str) -> str:
    if not _ENABLED or not styles:
        return text
    prefix = "".join(CODES.get(s, "") for s in styles)
    return f"{prefix}{text}{CODES['reset']}"


def enabled() -> bool:
    return _ENABLED


def signed(value: float | None, suffix: str = "%", places: int = 2) -> str:
    if value is None:
        return "—"
    text = f"{value:+.{places}f}{suffix}"
    return paint(text, "green" if value >= 0 else "red")


def money(value: float | None, currency: str, places: int = 2) -> str:
    if value is None:
        return "—"
    return f"{currency} {value:,.{places}f}"


def signed_money(value: float | None, currency: str) -> str:
    if value is None:
        return "—"
    return paint(f"{value:+,.2f} {currency}", "green" if value >= 0 else "red")


def action_tag(action: str) -> str:
    return paint(f" {action:<5}", *ACTION_STYLE.get(action, ("grey",)))


def visible_len(text: str) -> int:
    """Length ignoring ANSI escapes, so columns line up when colour is on."""
    out, i = 0, 0
    while i < len(text):
        if text[i] == "\033":
            while i < len(text) and text[i] != "m":
                i += 1
            i += 1
            continue
        out += 1
        i += 1
    return out


def pad(text: str, width: int, align: str = "<") -> str:
    gap = max(0, width - visible_len(text))
    if align == ">":
        return " " * gap + text
    if align == "^":
        left = gap // 2
        return " " * left + text + " " * (gap - left)
    return text + " " * gap


def table(headers: Sequence[str], rows: Sequence[Sequence[str]],
          aligns: Sequence[str] | None = None, indent: str = "  ") -> str:
    if not rows:
        return indent + paint("(nothing to show)", "grey")
    aligns = list(aligns or ["<"] * len(headers))
    widths = [visible_len(h) for h in headers]
    for row in rows:
        for i, cell in enumerate(row):
            widths[i] = max(widths[i], visible_len(str(cell)))

    lines = [indent + "  ".join(
        paint(pad(h.upper(), widths[i], aligns[i]), "grey", "bold")
        for i, h in enumerate(headers)
    )]
    for row in rows:
        lines.append(indent + "  ".join(
            pad(str(cell), widths[i], aligns[i]) for i, cell in enumerate(row)
        ))
    return "\n".join(lines)


def heading(text: str, count: str | None = None) -> str:
    line = paint(text.upper(), "bold")
    if count:
        line += "  " + paint(count, "grey")
    return "\n" + line


def rule_line(width: int = 72) -> str:
    return paint("─" * width, "grey")
