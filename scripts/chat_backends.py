"""Pluggable 'brains' for the Telegram bot — one question in, one answer out.

The default brain is Claude Code headless (`claude -p`) run *inside this repo*,
so the project's skills, the CLAUDE.md rules and the block-trading hook all apply
with no re-implementation: the bot inherits the exact guardrails of an
interactive session. Numbers still come from `./sc-agent` (the /portfolio skill
enforces that), never from the model.

Swapping the model, or the whole backend, is a one-line change in
config/agent.toml — `[chat] backend` picks the class, `model` picks the model.
A free, local Ollama backend can be dropped in the same way once it has a
read-only tool loop (see OllamaBackend).
"""

from __future__ import annotations

import json
import subprocess
from typing import Protocol, runtime_checkable

import usage_events
from config import Config


class BackendError(Exception):
    """The backend could not produce an answer."""


@runtime_checkable
class AgentBackend(Protocol):
    def answer(self, question: str) -> str: ...


# Standing instructions for every question. The hard guarantees (read-only, no
# invented numbers) are enforced by CLAUDE.md and the hook regardless; this
# restates them so a fresh headless session leads with the right posture and
# keeps the reply phone-sized.
_STANDING = (
    "You are the Scalable portfolio monitoring agent, answering a question over "
    "Telegram. Follow CLAUDE.md and the project skills exactly. Pick the skill "
    "that fits the question: 'portfolio' for verdicts and your own holdings' "
    "numbers, 'research' for news, earnings/financial-report dates, corporate "
    "events and analyst takes, 'instruct' to change a threshold or mute a "
    "holding. When a question is about a ticker's news, why it moved, or when it "
    "reports, use the 'research' skill — do not answer those from memory. "
    "You only monitor: never place, cancel or modify an order, and if asked to "
    "trade say so plainly and point at the Scalable app. "
    "Split your sources by kind. Portfolio figures — your holdings, average "
    "cost, profit/loss, and the SELL/BUY/HOLD verdicts — must come from "
    "./sc-agent; never invent or estimate one, and if that data isn't available "
    "say so. News, current market prices, earnings dates, events and analysis "
    "come from the web (WebSearch/WebFetch): search rather than recall, and cite "
    "each such claim with a source URL. Confirmed dates only; never guess an "
    "earnings date. "
    "Keep it phone-sized: lead with the answer in a few short lines, no preamble, "
    "no restating the question, no headings or bullet lists unless essential. "
    "Open with a compact 'READ-ONLY' tag on its own short line (the session mode "
    "— nothing else, no agent/monitor label), then the answer. This is market "
    "context, not investment advice. "
    "Reply in plain text only — no Markdown: no **bold**, *, _, #, backticks or "
    "tables; Telegram shows those symbols literally. A bare source URL on its own "
    "line is fine."
)
_REDACTION = (
    " Do not include euro amounts or share counts — give percentages, names, "
    "actions and dates only, matching how alerts are redacted."
)


def system_prompt(cfg: Config) -> str:
    prompt = _STANDING
    if bool(cfg.get("chat.redact")):
        prompt += _REDACTION
    return prompt


class ClaudeBackend:
    """Answer via Claude Code headless, run in the project root so skills, rules
    and the block-trading hook load exactly as in an interactive session.

    Output is requested as JSON (`--output-format json`) so each run reports its
    own token counts and cost; the answer text is the `result` field and the
    per-answer usage is stashed on `last_usage` for the audit log.
    """

    def __init__(self, cfg: Config):
        self.cfg = cfg
        self.last_usage: dict | None = None

    def _command(self, question: str) -> list[str]:
        cmd = [
            str(self.cfg.get("chat.claude.command")),
            "-p", question,
            "--append-system-prompt", system_prompt(self.cfg),
            "--model", str(self.cfg.get("chat.model")),
            "--output-format", "json",
        ]
        # extra_args stays last: --allowedTools is variadic and swallows what follows.
        extra = self.cfg.get("chat.claude.extra_args")
        if extra:
            cmd.extend(str(arg) for arg in extra)
        return cmd

    def answer(self, question: str) -> str:
        timeout = float(self.cfg.get("chat.answer_timeout_seconds"))
        self.last_usage = None
        try:
            proc = subprocess.run(
                self._command(question),
                cwd=str(self.cfg.project_root),
                capture_output=True, text=True, timeout=timeout,
            )
        except FileNotFoundError as exc:
            raise BackendError(
                f"`{self.cfg.get('chat.claude.command')}` not found — is Claude "
                f"Code installed and on PATH?") from exc
        except subprocess.TimeoutExpired as exc:
            raise BackendError(f"the model took longer than {timeout:.0f}s") from exc
        text, self.last_usage = _parse_result((proc.stdout or "").strip())
        if proc.returncode != 0 and not text:
            detail = (proc.stderr or "").strip() or "claude exited non-zero"
            raise BackendError(detail[:300])
        usage_events.record("api", str(self.cfg.get("chat.model")),
                            **(self.last_usage or {}))
        return text or "(the model returned nothing)"


def _parse_result(stdout: str) -> tuple[str, dict | None]:
    """Pull (answer, usage) out of `claude -p --output-format json` stdout.

    Falls back to treating stdout as the raw answer if it is not the expected
    JSON envelope, so an unexpected CLI version still yields a reply.
    """
    if not stdout:
        return "", None
    try:
        data = json.loads(stdout)
    except (ValueError, json.JSONDecodeError):
        return stdout, None
    if not isinstance(data, dict):
        return stdout, None
    text = data.get("result")
    if not isinstance(text, str):
        return stdout, None
    return text.strip(), _usage_summary(data)


def _usage_summary(data: dict) -> dict | None:
    """Compact, audit-friendly token/cost record from the JSON envelope."""
    summary: dict = {}
    usage = data.get("usage")
    if isinstance(usage, dict):
        for src, dst in (("input_tokens", "tokens_in"),
                         ("output_tokens", "tokens_out"),
                         ("cache_read_input_tokens", "cache_read_tokens"),
                         ("cache_creation_input_tokens", "cache_write_tokens")):
            val = usage.get(src)
            if isinstance(val, int):
                summary[dst] = val
    cost = data.get("total_cost_usd")
    if isinstance(cost, (int, float)):
        summary["cost_usd"] = round(float(cost), 6)
    turns = data.get("num_turns")
    if isinstance(turns, int):
        summary["model_turns"] = turns
    return summary or None


class OllamaBackend:
    """Free, local, offline brain via Ollama.

    Deferred by design: a local model must not answer portfolio questions until
    it can reach real figures through a read-only tool loop — otherwise it would
    invent numbers, breaking CLAUDE.md rule 3. Until that loop exists this backend
    refuses rather than guesses. The interface is here so switching is one config
    line the day it lands.
    """

    def __init__(self, cfg: Config):
        self.cfg = cfg

    def answer(self, question: str) -> str:
        raise BackendError(
            'the "ollama" backend is not wired up yet — set chat.backend = '
            '"claude" in config/agent.toml. A local model needs a read-only tool '
            "loop before it can answer without inventing numbers.")


_BACKENDS: dict[str, type] = {
    "claude": ClaudeBackend,
    "ollama": OllamaBackend,
}


def build_backend(cfg: Config) -> AgentBackend:
    name = str(cfg.get("chat.backend"))
    factory = _BACKENDS.get(name)
    if factory is None:
        raise BackendError(
            f"unknown chat.backend {name!r}; choose one of "
            f"{', '.join(sorted(_BACKENDS))}.")
    return factory(cfg)
