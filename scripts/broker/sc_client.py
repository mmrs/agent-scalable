"""The only module in this project that shells out to `sc`.

Two properties matter here:

1. It cannot place a trade. Commands are matched against `safety.allowed_commands`
   before a subprocess exists, and the API takes a command *name* plus keyword
   flags rather than a free-form argv, so there is no positional slot an ISIN or
   an amount could smuggle a subcommand through.

2. It can run without `sc` installed. Set SC_FIXTURE_DIR and every call reads a
   recorded JSON file instead. That is how the whole system is developed and
   tested before broker access is granted.
"""

from __future__ import annotations

import json
import os
import subprocess
import sys
import time
from datetime import datetime
from pathlib import Path
from typing import Any

from core import usage_events
from core.config import Config, load as load_config

FIXTURE_ENV = "SC_FIXTURE_DIR"

# The CLI's own contract, confirmed against `sc capabilities --json` on 0.5.0.
# Every command answers with a JSON envelope — including failures, which is why
# the exit code alone is never enough to decide whether a call succeeded.
#
#   success:  {"ok": true,  "command": "broker.holdings", "data": {...}}
#   failure:  {"ok": false, "command": "whoami",
#              "error": {"code": "no_session", "message": "..."},
#              "hints": ["Run 'sc login' first to create a session."]}
EXIT_OK = 0
EXIT_VALIDATION = 10
EXIT_AUTH_OR_CONFIG = 20
EXIT_NETWORK_OR_BACKEND = 30

# Rate limits need a real pause, not the normal retry cadence.
RATE_LIMIT_BACKOFF_MULTIPLIER = 4

_SESSION_CODES = ("no_session", "session_expired", "unauthorized", "unauthenticated",
                  "token_expired", "auth_required")
_SESSION_MARKERS = (
    "no active session", "not logged in", "unauthorized", "unauthenticated",
    "token expired", "session expired", "please log in", "re-authenticate", "401",
)
_NOT_ALLOWLISTED_MARKERS = ("allowlist", "allow-listed", "allow listed",
                            "installation code", "not_allowlisted")


class ScError(Exception):
    """`sc` ran and failed."""


class ForbiddenCommand(ScError):
    """A command outside `safety.allowed_commands` was requested."""


class SupervisedCommand(ForbiddenCommand):
    """A command only the human may run — authentication above all.

    Logging in is never something the agent does on its own initiative, so an
    expired session is a full stop with an instruction, not a self-heal.
    """


class ScNotInstalled(ScError):
    """The `sc` binary is not on PATH."""


class SessionExpired(ScError):
    """Authentication is stale — the fix is `sc login --local-read-only`."""


class RateLimited(ScError):
    """The backend refused for volume. Retryable, but only after waiting."""


class NotAllowlisted(ScError):
    """This installation has not been approved by Scalable yet."""


def _flag(name: str) -> str:
    return "--" + name.replace("_", "-")


def _fixture_slug(command: str, flags: dict[str, Any]) -> list[str]:
    """Fixture filenames, most specific first.

    `broker chart --isin X --timeframe 6m` looks for
      broker-chart--isin-X--timeframe-6m.json, then broker-chart.json
    so a single generic fixture covers the common case and a specific one can
    override it where a test needs distinct data per instrument.
    """
    base = command.replace(" ", "-")
    parts = [
        f"-{k.replace('_', '-')}-{v}"
        for k, v in sorted(flags.items())
        if v is not None and not isinstance(v, bool)
    ]
    specific = base + "".join(parts)
    return [f"{specific}.json", f"{base}.json"] if parts else [f"{base}.json"]


class ScClient:
    def __init__(self, cfg: Config | None = None, *, fixture_dir: Path | str | None = None):
        self.cfg = cfg or load_config()
        self._allowed = frozenset(self.cfg.get("safety.allowed_commands"))
        self._denied = frozenset(self.cfg.get("safety.denied_commands"))
        env_fixture = os.environ.get(FIXTURE_ENV)
        self.fixture_dir = Path(fixture_dir or env_fixture) if (fixture_dir or env_fixture) else None

    @property
    def offline(self) -> bool:
        return self.fixture_dir is not None

    # ── the guard ────────────────────────────────────────────────────────────

    def _check(self, command: str) -> None:
        # Denylist first, and independently of the allowlist: adding one of these
        # to allowed_commands by accident must not be enough to enable it.
        head = command.split()[0] if command.split() else command
        if command in self._denied or head in self._denied:
            if head in {"login", "logout", "installation-code"}:
                raise SupervisedCommand(
                    f"`sc {command}` is yours to run, not the agent's. Authentication "
                    f"is always supervised — the agent never logs in or out on its own. "
                    f"Run it yourself in a terminal, then re-run the agent."
                )
            raise ForbiddenCommand(
                f"`sc {command}` is in safety.denied_commands. This agent monitors "
                f"only; it cannot place, cancel or modify anything."
            )
        if command not in self._allowed:
            raise ForbiddenCommand(
                f"`sc {command}` is not in safety.allowed_commands. This agent is "
                f"read-only and cannot run it. Allowed: {', '.join(sorted(self._allowed))}"
            )

    # ── logging ──────────────────────────────────────────────────────────────

    def _log_call(self, command: str, flags: dict[str, Any], *, offline: bool) -> float:
        parts = ["sc", command]
        for key, value in flags.items():
            if value is None or value is False:
                continue
            parts.append(_flag(key))
            if value is not True:
                parts.append(str(value))
        label = " [fixture]" if offline else ""
        ts = datetime.now().strftime("%Y-%m-%d %H:%M:%S")
        print(f"[{ts}][scalable-cli] {' '.join(parts)}{label} ...", end="", flush=True, file=sys.stderr)
        return time.monotonic()

    def _log_done(self, t0: float, *, ok: bool = True) -> None:
        ms = (time.monotonic() - t0) * 1000
        duration = f"{ms:.0f}ms" if ms < 1000 else f"{ms / 1000:.1f}s"
        mark = "✓" if ok else "✗"
        print(f" {mark} {duration}", file=sys.stderr)

    # ── invocation ───────────────────────────────────────────────────────────

    def run(self, command: str, **flags: Any) -> Any:
        """Run an allow-listed read command and return parsed JSON.

        `client.run("broker chart", isin="US0378331005", timeframe="6m")`
        """
        self._check(command)
        usage_events.record("cli", command, offline=self.offline or None)

        if command.startswith("broker "):
            pid = self.cfg.get("cli.portfolio_id")
            if pid and "portfolio_id" not in flags:
                flags["portfolio_id"] = pid

        if self.offline:
            return self._read_fixture(command, flags)
        return self._exec(command, flags)

    def _read_fixture(self, command: str, flags: dict[str, Any]) -> Any:
        """Fixtures carry the same envelope as the real CLI, and are unwrapped the
        same way — otherwise offline runs would exercise a shape live runs never see."""
        assert self.fixture_dir is not None
        t0 = self._log_call(command, flags, offline=True)
        try:
            tried = _fixture_slug(command, flags)
            for name in tried:
                candidate = self.fixture_dir / name
                if candidate.exists():
                    with candidate.open(encoding="utf-8") as fh:
                        body = json.load(fh)
                    if isinstance(body, dict) and "ok" in body:
                        if body.get("ok") is True:
                            self._log_done(t0)
                            return body.get("data", body)
                        self._log_done(t0, ok=False)
                        self._raise_for_envelope(command, body, EXIT_AUTH_OR_CONFIG)
                    self._log_done(t0)
                    return body
            self._log_done(t0, ok=False)
            raise ScError(
                f"No fixture for `sc {command}` in {self.fixture_dir}. Tried: {', '.join(tried)}"
            )
        except ScError:
            raise
        except Exception:
            self._log_done(t0, ok=False)
            raise

    def _argv(self, command: str, flags: dict[str, Any]) -> list[str]:
        argv = [self.cfg.get("cli.binary"), *command.split()]
        for key, value in flags.items():
            if value is None or value is False:
                continue
            if value is True:
                argv.append(_flag(key))
            else:
                argv += [_flag(key), str(value)]
        argv.append("--json")
        return argv

    def _exec(self, command: str, flags: dict[str, Any]) -> Any:
        t0 = self._log_call(command, flags, offline=False)
        argv = self._argv(command, flags)
        attempts = int(self.cfg.get("cli.retries")) + 1
        backoff = float(self.cfg.get("cli.retry_backoff_seconds"))
        timeout = float(self.cfg.get("cli.timeout_seconds"))

        last: Exception | None = None
        for attempt in range(attempts):
            try:
                proc = subprocess.run(
                    argv, capture_output=True, text=True, timeout=timeout, check=False,
                )
            except FileNotFoundError as exc:
                self._log_done(t0, ok=False)
                raise ScNotInstalled(
                    f"`{argv[0]}` is not on PATH. Install it with:\n"
                    f"  brew tap ScalableCapital/tap && brew install scalable-cli\n"
                    f"then `sc login --local-read-only`."
                ) from exc
            except subprocess.TimeoutExpired as exc:
                last = ScError(f"`sc {command}` timed out after {timeout}s")
                if attempt < attempts - 1:
                    time.sleep(backoff)
                    continue
                self._log_done(t0, ok=False)
                raise last from exc

            envelope = self._parse(command, proc.stdout, proc.stderr, proc.returncode)
            if envelope.get("ok") is True:
                self._log_done(t0)
                return envelope.get("data", envelope)

            code = str((envelope.get("error") or {}).get("code") or "").lower()

            # Rate limiting is retryable, but only after backing off properly —
            # an immediate retry just spends another unit of the same budget.
            if "rate_limit" in code and attempt < attempts - 1:
                last = RateLimited(self._error_text(command, envelope, proc.returncode))
                time.sleep(backoff * RATE_LIMIT_BACKOFF_MULTIPLIER * (attempt + 1))
                continue

            # A backend blip is worth another go; a bad request or a missing
            # session will fail identically however many times we ask.
            if (proc.returncode == EXIT_NETWORK_OR_BACKEND
                    and attempt < attempts - 1):
                last = ScError(self._error_text(command, envelope, proc.returncode))
                time.sleep(backoff)
                continue

            self._log_done(t0, ok=False)
            self._raise_for_envelope(command, envelope, proc.returncode)

        self._log_done(t0, ok=False)
        raise last or ScError(f"`sc {command}` failed")

    @staticmethod
    def _parse(command: str, stdout: str, stderr: str, code: int) -> dict:
        text = (stdout or "").strip()
        if not text:
            detail = (stderr or "").strip()[:300]
            raise ScError(
                f"`sc {command}` exited {code} with no output"
                + (f": {detail}" if detail else "")
            )
        try:
            body = json.loads(text)
        except json.JSONDecodeError as exc:
            raise ScError(
                f"`sc {command}` did not return the JSON envelope this version "
                f"documents. First 200 chars: {text[:200]!r}"
            ) from exc
        if not isinstance(body, dict) or "ok" not in body:
            # Tolerate a bare payload in case the envelope changes shape.
            return {"ok": code == EXIT_OK, "data": body}
        return body

    @staticmethod
    def _error_text(command: str, envelope: dict, code: int) -> str:
        error = envelope.get("error") or {}
        message = error.get("message") or "no message"
        kind = error.get("code") or f"exit {code}"
        hints = envelope.get("hints") or []
        tail = f" ({'; '.join(str(h) for h in hints)})" if hints else ""
        return f"`sc {command}` failed [{kind}]: {message}{tail}"

    @classmethod
    def _raise_for_envelope(cls, command: str, envelope: dict, code: int) -> None:
        error = envelope.get("error") or {}
        kind = str(error.get("code") or "").lower()
        blob = f"{kind} {error.get('message') or ''}".lower()

        if "rate_limit" in kind:
            raise RateLimited(
                "Scalable rate-limited the request. Lower "
                "monitor.max_chart_fetches_per_run in config/agent.toml, or wait "
                "a few minutes and re-run — cached series are reused, so a second "
                "attempt asks for far less."
            )
        if any(m in blob for m in _NOT_ALLOWLISTED_MARKERS):
            raise NotAllowlisted(
                "This installation is not allow-listed yet. Email your installation "
                "code (`sc installation-code`) to cli.beta@scalable.capital with "
                "subject 'Scalable CLI Allowlisting'."
            )
        if (kind in _SESSION_CODES or code == EXIT_AUTH_OR_CONFIG
                or any(m in blob for m in _SESSION_MARKERS)):
            raise SessionExpired(
                "No valid Scalable session. Run this yourself, in your own "
                "terminal:\n\n    sc login --local-read-only\n\n"
                "The agent will not attempt it — logging in is always supervised."
            )
        raise ScError(cls._error_text(command, envelope, code))

    # ── typed conveniences ───────────────────────────────────────────────────

    def whoami(self) -> Any:
        return self.run("whoami")

    def capabilities(self) -> Any:
        return self.run("capabilities")

    def holdings(self) -> Any:
        return self.run("broker holdings")

    def watchlist(self) -> Any:
        return self.run("broker watchlist")

    def overview(self) -> Any:
        return self.run("broker overview")

    def cash_breakdown(self) -> Any:
        return self.run("broker cash-breakdown")

    def quote(self, isin: str) -> Any:
        return self.run("broker quote", isin=isin)

    def chart(self, isin: str, timeframe: str) -> Any:
        return self.run("broker chart", isin=isin, timeframe=timeframe)

    def transactions(self, **flags: Any) -> Any:
        return self.run("broker transactions", **flags)
