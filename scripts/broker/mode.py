"""What mode are we actually in? Stamped on every artifact the agent produces.

Two independent facts, never conflated:

  CLI session mode — is the `sc` session read-only, read-write, or absent?
                     Determined from the CLI, never assumed.
  Agent mode       — MONITOR or AUTO-TRADE, from config/agent.toml.

When the session mode cannot be determined it reports UNKNOWN. It never
defaults to the reassuring answer, because a badge that says READ-ONLY when
nobody checked is worse than no badge.
"""

from __future__ import annotations

from dataclasses import dataclass
from enum import Enum

from core.config import Config, load as load_config
from broker.normalize import pick
from broker.sc_client import ScClient, ScError, SessionExpired, NotAllowlisted, ScNotInstalled

READ_ONLY_PATHS = (
    "readOnly", "read_only", "localReadOnly", "local_read_only",
    "session.readOnly", "session.read_only", "session.localReadOnly",
    "auth.readOnly", "permissions.readOnly", "restrictions.readOnly",
)
MODE_PATHS = ("mode", "session.mode", "sessionMode", "accessMode", "scope", "session.scope")
SCOPE_PATHS = ("scopes", "session.scopes", "permissions", "grantedScopes")
SUBJECT_PATHS = ("subject", "user", "userId", "sub", "email", "clientId", "name")

_WRITE_SCOPE_HINTS = ("trade", "write", "order", "execute")

# UNKNOWN has two very different causes, and they deserve different words.
# This one means the CLI answered fine and simply does not carry session scope
# (true of `sc` 0.5.0: `whoami` returns person details, `capabilities` describes
# the build). Nothing is wrong; read-only just cannot be *proven* from here. The
# other cause — the call failed, the shape was unreadable — keeps the older,
# more cautious wording.
NO_SCOPE_REPORTED = ("`sc whoami` did not expose a read-only flag — this CLI has no "
                     "read command that reports session scope")


class SessionMode(Enum):
    READ_ONLY = "READ-ONLY"
    READ_WRITE = "READ-WRITE"
    NOT_LOGGED_IN = "NOT LOGGED IN"
    NOT_INSTALLED = "CLI NOT INSTALLED"
    NOT_ALLOWLISTED = "NOT ALLOWLISTED"
    UNKNOWN = "UNKNOWN"


class AgentMode(Enum):
    MONITOR = "MONITOR"
    AUTO_TRADE = "AUTO-TRADE"


class ModeMismatch(Exception):
    """Session is not in the state safety config requires, and policy is 'abort'."""


@dataclass(frozen=True)
class Status:
    session: SessionMode
    agent: AgentMode
    subject: str | None
    detail: str
    offline: bool
    ok: bool
    warning: str | None

    # ── renderings, one per surface ──────────────────────────────────────────

    @property
    def symbol(self) -> str:
        if self.session is SessionMode.READ_ONLY:
            return "✅"
        if self.session in (SessionMode.READ_WRITE, SessionMode.UNKNOWN):
            return "⚠️"
        return "⛔"

    def console(self) -> str:
        left = f"SC SESSION: {self.session.value} {self.symbol}"
        right = f"AGENT MODE: {self.agent.value}"
        if self.agent is AgentMode.MONITOR:
            right += " (no orders placed)"
        line = f"{left}  ·  {right}"
        if self.offline:
            line += "  ·  FIXTURE MODE (no live data)"
        return line

    def markdown(self) -> str:
        line = f"**{self.session.value}** {self.symbol} · agent **{self.agent.value}**"
        if self.agent is AgentMode.MONITOR:
            line += " — no orders placed"
        if self.offline:
            line += " · _fixture mode_"
        if self.warning:
            line += f"\n> ⚠️ {self.warning}"
        return line

    def telegram(self) -> str:
        """The mode block for a Telegram card — HTML, the subset Telegram renders.

        One labelled line per fact, because they are genuinely different
        questions: what the *CLI session* is allowed to do at the broker, and
        what the *agent* does with that access. Merged onto one line they read as
        a single badge, which is exactly the confusion this module exists to
        prevent.

        Same rule as every other surface: the mode shown is the mode that was
        checked. UNKNOWN says UNKNOWN and carries its ⚠️, rather than reading as
        a clean bill of health.
        """
        agent = f"🤖 <b>Agent mode:</b> {self.agent.value}"
        if self.agent is AgentMode.MONITOR:
            agent += " — suggests, never trades"
        lines = [f"🔐 <b>CLI session:</b> {self.session.value} {self.symbol}", agent]
        if self.offline:
            lines.append("🧪 <b>Data:</b> fixtures — not live")
        return "\n".join(lines)

    def html_badges(self) -> str:
        tone = {
            SessionMode.READ_ONLY: "ok",
            SessionMode.READ_WRITE: "warn",
            SessionMode.UNKNOWN: "warn",
        }.get(self.session, "bad")
        parts = [
            f'<span class="badge badge-{tone}">● SC SESSION: {self.session.value}</span>',
            f'<span class="badge badge-ok">● AGENT MODE: {self.agent.value}'
            f'{" — no orders placed" if self.agent is AgentMode.MONITOR else ""}</span>',
        ]
        if self.offline:
            parts.append('<span class="badge badge-mute">fixture mode — not live data</span>')
        if self.warning:
            parts.append(f'<span class="badge badge-warn">⚠️ {self.warning}</span>')
        return "\n".join(parts)


def _session_from_whoami(payload: object) -> tuple[SessionMode, str]:
    flag = pick(payload, *READ_ONLY_PATHS)
    if isinstance(flag, bool):
        return (SessionMode.READ_ONLY if flag else SessionMode.READ_WRITE,
                "from read-only flag in `sc whoami`")
    if isinstance(flag, str) and flag.lower() in {"true", "false"}:
        return (SessionMode.READ_ONLY if flag.lower() == "true" else SessionMode.READ_WRITE,
                "from read-only flag in `sc whoami`")

    mode = pick(payload, *MODE_PATHS)
    if isinstance(mode, str):
        text = mode.lower()
        if "read" in text and ("only" in text or text.endswith("ro")):
            return SessionMode.READ_ONLY, f"from mode={mode!r}"
        if any(hint in text for hint in _WRITE_SCOPE_HINTS) or "write" in text:
            return SessionMode.READ_WRITE, f"from mode={mode!r}"

    scopes = pick(payload, *SCOPE_PATHS)
    if isinstance(scopes, list) and scopes:
        text = " ".join(str(s).lower() for s in scopes)
        if any(hint in text for hint in _WRITE_SCOPE_HINTS):
            return SessionMode.READ_WRITE, "write scope present in session"
        return SessionMode.READ_ONLY, "no write scope in session"

    return SessionMode.UNKNOWN, NO_SCOPE_REPORTED


def detect(cfg: Config | None = None, client: ScClient | None = None) -> Status:
    cfg = cfg or load_config()
    client = client or ScClient(cfg)

    agent_mode = (AgentMode.AUTO_TRADE
                  if cfg.get("agent.mode") == "auto-trade" else AgentMode.MONITOR)
    subject: str | None = None

    try:
        payload = client.whoami()
        session, detail = _session_from_whoami(payload)
        value = pick(payload, *SUBJECT_PATHS)
        subject = str(value) if isinstance(value, (str, int)) else None
    except SessionExpired as exc:
        session, detail = SessionMode.NOT_LOGGED_IN, str(exc)
    except NotAllowlisted as exc:
        session, detail = SessionMode.NOT_ALLOWLISTED, str(exc)
    except ScNotInstalled as exc:
        session, detail = SessionMode.NOT_INSTALLED, str(exc)
    except ScError as exc:
        session, detail = SessionMode.UNKNOWN, f"could not determine: {exc}"

    warning: str | None = None
    ok = True

    if cfg.get("safety.require_read_only"):
        if session is SessionMode.READ_WRITE:
            warning = ("session is READ-WRITE — re-run `sc login --local-read-only` "
                       "yourself. The agent is still trade-blocked by its allowlist.")
            ok = False
        elif session is SessionMode.UNKNOWN:
            warning = (
                # The CLI answered; it just has nothing to say about scope. Saying
                # "could not confirm" here reads as a failure to investigate and
                # trains the eye to skip an amber badge that will never clear.
                "`sc` does not report session scope — read-only cannot be proven "
                "here. Orders are blocked by the allow-list regardless."
                if detail == NO_SCOPE_REPORTED else
                "could not confirm the session is read-only. The agent is still "
                "trade-blocked by its allowlist.")
            ok = False

    if not ok and cfg.get("safety.on_mode_mismatch") == "abort":
        raise ModeMismatch(warning or "session mode does not satisfy safety policy")

    return Status(
        session=session, agent=agent_mode, subject=subject, detail=detail,
        offline=client.offline, ok=ok, warning=warning,
    )


def preflight(cfg: Config | None = None, client: ScClient | None = None) -> Status:
    """Detect and print the banner. Every entrypoint starts here."""
    status = detect(cfg, client)
    print(status.console())
    if status.warning:
        print(f"  ⚠️  {status.warning}")
    return status


if __name__ == "__main__":
    import sys

    try:
        state = preflight()
    except ModeMismatch as exc:
        print(f"ABORT: {exc}")
        sys.exit(2)
    print(f"  detail: {state.detail}")
    if state.subject:
        print(f"  session: {state.subject}")
    sys.exit(0 if state.ok else 1)
