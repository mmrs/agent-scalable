"""Generate the market report — indices, mega-caps, news, sentiment, upcoming
watchlist earnings — by running the `/market-report` Claude skill headlessly.

Unlike render_report.py / render_pnl.py this isn't deterministic: the report
is live web research an LLM does, so there's no scripts-only path to build it.
This module only owns the *invocation* — the same headless `claude -p`
pattern chat_backends.ClaudeBackend already uses for the Telegram bot — and
confirms the skill actually produced a file. It never writes report content
itself, and it never asks the skill to *deliver* the file (there's no live
chat pane in a headless run to deliver to) — writing it to output/ is the
whole job; `sc-agent report market` handles opening it afterward.
"""

from __future__ import annotations

import subprocess
from pathlib import Path

from core import usage_events
from chat.chat_backends import _parse_result
from core.config import Config
from reports.render_report import latest_report
from core.shell_env import wrap as shell_wrap

_PROMPT = (
    "Run the /market-report skill now and produce today's market report. "
    "Write the HTML file to output/ exactly as the skill instructs. Skip any "
    "delivery/send step — this is a headless run with no live chat to "
    "deliver to; writing the file to output/ is the deliverable. When done, "
    "reply with a short one-line confirmation of the file path you wrote."
)


class MarketReportError(Exception):
    """The market report could not be generated."""


def _command(cfg: Config) -> list[str]:
    inner = [
        str(cfg.get("chat.claude.command")),
        "-p", _PROMPT,
        "--model", str(cfg.get("chat.model")),
        "--output-format", "json",
    ]
    # extra_args stays last: --allowedTools is variadic and swallows what follows
    # (same reasoning as chat_backends.ClaudeBackend._command).
    extra = cfg.get("report.market.extra_args")
    if extra:
        inner.extend(str(arg) for arg in extra)
    return shell_wrap(inner)


def generate(cfg: Config, *, offline: bool = False) -> Path:
    """Run the market-report skill headlessly and return the file it wrote.

    Raises MarketReportError short of a genuinely fresh file: offline mode, a
    missing `claude` binary, a timeout, a non-zero exit with no usable output,
    or a "success" that produced no new file at all — a subprocess exiting 0
    is not proof it actually wrote anything, so that gets checked explicitly
    rather than trusted.
    """
    if offline:
        raise MarketReportError(
            "the market report needs a live broker session and live web "
            "research — there is nothing to build offline.")

    before = latest_report(cfg, "report.market_report_format")
    before_mtime = before.stat().st_mtime if before else None

    timeout = float(cfg.get("report.market.timeout_seconds"))
    try:
        proc = subprocess.run(
            _command(cfg), cwd=str(cfg.project_root),
            capture_output=True, text=True, timeout=timeout,
        )
    except FileNotFoundError as exc:
        raise MarketReportError(
            f"`{cfg.get('chat.claude.command')}` not found — is Claude Code "
            f"installed and on PATH?") from exc
    except subprocess.TimeoutExpired as exc:
        raise MarketReportError(
            f"the model took longer than {timeout:.0f}s researching the market"
        ) from exc

    text, usage = _parse_result((proc.stdout or "").strip())
    if proc.returncode != 0 and not text:
        detail = (proc.stderr or "").strip() or "claude exited non-zero"
        raise MarketReportError(detail[:300])
    usage_events.record("api", str(cfg.get("chat.model")), **(usage or {}))

    after = latest_report(cfg, "report.market_report_format")
    if after is None:
        raise MarketReportError(
            "claude finished but no market report file appeared in "
            f"{cfg.path_for('report.output_dir')} — check data/ for what went "
            "wrong rather than trusting a stale file.")
    # A different filename (a new date) is proof enough on its own — only a
    # same-day rerun, which overwrites the *same* filename, needs the mtime
    # check, since two different files can share a coarse (same-second)
    # timestamp and a bare mtime comparison would miss that they differ.
    if before is not None and after == before and after.stat().st_mtime == before_mtime:
        raise MarketReportError(
            "claude finished but the market report file wasn't actually "
            "rewritten — check data/ for what went wrong rather than "
            "trusting a stale file.")
    return after
