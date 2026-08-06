"""The inbound half of the Telegram bridge — ask a question, get an answer.

The monitor pushes alerts out; this listens for messages coming back and answers
them. It is deliberately small and paranoid:

  * It answers exactly one chat — the TELEGRAM_CHAT_ID in config/secrets.toml —
    and silently ignores every other sender. A bot token is a bearer secret;
    anyone who finds the bot can message it, so the sender allow-list is the
    primary lock.
  * It never runs `sc` itself. The question goes to a pluggable backend
    (config: chat.backend). The default backend is Claude Code headless, run
    inside this repo, so the same skills, CLAUDE.md rules and block-trading hook
    that guard an interactive session guard this one too.
  * It computes nothing about the portfolio. Every number is the backend's,
    which the /portfolio skill sources from ./sc-agent.

Run it in the foreground with `./sc-agent chat`, or as a background service with
`./sc-agent bot telegram start`.
"""

from __future__ import annotations

import html
import json
import time
from datetime import datetime
from pathlib import Path

from broker import mode
from chat import telegram_api
from chat import telegram_format
from chat.chat_backends import BackendError, build_backend
from core.config import Config
from chat.telegram_format import to_plain_text  # noqa: F401 — re-exported for callers/tests


def _offset_path(cfg: Config) -> Path:
    return cfg.data_dir / "telegram_offset.json"


def read_offset(cfg: Config) -> int | None:
    """The next update id to request, or None if that is not knowable.

    None is not the same as 0. Offset 0 asks Telegram for *everything it still
    holds* — up to 24 hours of messages — so a corrupt offset file used to make
    the bot answer a backlog of old questions on startup, each one a real model
    call. The caller resynchronises instead (see `Bot._resync_offset`).
    """
    path = _offset_path(cfg)
    if not path.exists():
        return 0                      # genuinely fresh: there is no backlog to skip
    try:
        return int(json.loads(path.read_text(encoding="utf-8")).get("offset", 0))
    except (ValueError, TypeError, OSError, json.JSONDecodeError):
        return None


def write_offset(cfg: Config, offset: int) -> None:
    path = _offset_path(cfg)
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(
        json.dumps({"offset": offset,
                    "saved_at": datetime.now().isoformat(timespec="seconds")}, indent=2),
        encoding="utf-8")


def _log(message: str) -> None:
    stamp = datetime.now().strftime("%Y-%m-%d %H:%M:%S")
    print(f"[{stamp}][bot] {message}", flush=True)


def _audit_path(cfg: Config) -> Path:
    return cfg.data_dir / "bot_audit.log"


# Replies go out as Telegram HTML (<b>, <i>, <code>, <a>) — see telegram_format,
# which translates the model's CommonMark into that subset and escapes everything
# else. Telegram rejects malformed markup outright, so `_deliver` falls back to
# plain text rather than let a formatting slip swallow an answer.
class Bot:
    """A long-running poller. Inject `backend` / `sleep` / `status` in tests to
    keep it hermetic; production builds the configured backend, sleeps for real,
    and asks mode.detect() what the session actually is."""

    def __init__(self, cfg: Config, *, backend=None, sleep=time.sleep, status=None):
        self.cfg = cfg
        self.token = cfg.secret("TELEGRAM_BOT_TOKEN").strip()
        self.allowed_chat = cfg.secret("TELEGRAM_CHAT_ID").strip()
        self.backend = backend or build_backend(cfg)
        self._sleep = sleep
        self._status_source = status or (lambda: mode.detect(self.cfg))
        self._status_cache: mode.Status | None = None
        self._status_at = 0.0
        # (due_at, chat, message_id) for replies that expire — see sweep_expired.
        self._expiring: list[tuple[float, str, int]] = []

    # ── the header ───────────────────────────────────────────────────────────

    def status(self) -> mode.Status:
        """The session/agent mode stamped on every reply, checked not assumed.

        Cached for chat.header_cache_seconds so a burst of questions does not
        re-run `sc whoami` per message. A failed check reports UNKNOWN — never
        the reassuring answer (mode.py's rule, kept here too).
        """
        now = time.monotonic()
        ttl = float(self.cfg.get("chat.header_cache_seconds"))
        if self._status_cache is not None and (now - self._status_at) < ttl:
            return self._status_cache
        try:
            status = self._status_source()
        except Exception as exc:  # noqa: BLE001 — incl. ModeMismatch; a badge must still render
            _log(f"mode check failed: {exc}")
            status = mode.Status(
                session=mode.SessionMode.UNKNOWN,
                agent=(mode.AgentMode.AUTO_TRADE
                       if self.cfg.get("agent.mode") == "auto-trade"
                       else mode.AgentMode.MONITOR),
                subject=None, detail=str(exc), offline=False, ok=False,
                warning="could not check the session mode",
            )
        self._status_cache, self._status_at = status, now
        return status

    def header(self) -> str:
        """The block every reply opens with — one fact per line, then a rule:

            🔐 CLI session: READ-ONLY ✅
            🤖 Agent mode: MONITOR — suggests, never trades
            🧠 Model: Haiku 4.5
            ─────────────
        """
        if not bool(self.cfg.get("chat.header")):
            return ""
        status = self.status()
        # Both values are ours, not the model's — but they still land in an HTML
        # message, and an unescaped '&' from a config value would break the send.
        model = html.escape(telegram_format.model_label(str(self.cfg.get("chat.model"))))
        # The warning stays off the phone. It is a standing condition, not news —
        # on the console it is one line among many, but here it doubled the header
        # of every reply to explain something that will not change. The ⚠️ beside
        # the session mode still carries the signal, and `./sc-agent status`
        # carries the sentence.
        return "\n".join([status.telegram(),
                          f"🧠 <b>Model:</b> {model}",
                          telegram_format.RULE])

    def compose(self, answer: str) -> str:
        """Header + formatted answer, ready to send."""
        body = telegram_format.to_html(telegram_format.strip_mode_line(answer))
        head = self.header()
        return f"{head}\n{body}".strip() if head else body

    # ── audit trail ──────────────────────────────────────────────────────────

    def _audit(self, **record) -> None:
        """Append one full request/response record to data/bot_audit.log (JSONL).

        The audit log is the ground-truth record for review: the *complete*
        question and answer, who asked, when, and which backend/model produced it
        — including unauthorised attempts and errors. Distinct from the
        operational bot.log (which only carries short, truncated status lines).
        Never lets a logging failure break the loop.
        """
        if not bool(self.cfg.get("chat.audit")):
            return
        entry = {
            "at": datetime.now().isoformat(timespec="seconds"),
            "backend": self.cfg.get("chat.backend"),
            "model": self.cfg.get("chat.model"),
            "redacted": bool(self.cfg.get("chat.redact")),
            **record,
        }
        try:
            path = _audit_path(self.cfg)
            path.parent.mkdir(parents=True, exist_ok=True)
            with path.open("a", encoding="utf-8") as fh:
                fh.write(json.dumps(entry, ensure_ascii=False) + "\n")
        except Exception as exc:  # noqa: BLE001 — auditing must never break the loop
            _log(f"audit write failed: {exc}")

    # ── one message ──────────────────────────────────────────────────────────

    def handle(self, update: dict) -> bool:
        """Process a single update. Returns True if a reply was delivered."""
        msg = update.get("message") or update.get("edited_message")
        if not isinstance(msg, dict):
            return False
        chat = str((msg.get("chat") or {}).get("id", ""))
        text = (msg.get("text") or "").strip()

        if chat != self.allowed_chat:
            _log(f"ignored message from unauthorised chat {chat!r}")
            self._audit(authorised=False, chat=chat, question=text,
                        answer=None, delivered=False, error=None, duration_ms=0)
            return False
        if not text:
            return False

        _log(f"question: {text[:120]}")
        started = time.monotonic()
        error = None
        usage = None
        try:
            answer = self.backend.answer(text)
            usage = getattr(self.backend, "last_usage", None)
        except BackendError as exc:
            error = str(exc)
            answer = f"⚠️ Couldn't answer that — {exc}"
        except Exception as exc:  # noqa: BLE001 — one bad answer must not kill the loop
            error = f"{type(exc).__name__}: {exc}"
            _log(f"backend crashed: {exc}")
            answer = "⚠️ Something went wrong answering that. Check the bot log."

        message = self.compose(answer)
        delivered, send_error = self._deliver(chat, message)
        if send_error and error is None:
            error = send_error

        self._audit(authorised=True, chat=chat, question=text,
                    answer=telegram_format.html_to_plain(message),
                    mode=self.status().session.value,
                    delivered=delivered, error=error,
                    duration_ms=int((time.monotonic() - started) * 1000),
                    **({"usage": usage} if usage else {}))
        return delivered

    def _deliver(self, chat: str, message: str) -> tuple[bool, str | None]:
        """Send as HTML; if Telegram refuses the markup, resend it flattened.

        A rejected tag is a formatting bug, and a formatting bug must never cost
        the user the answer — so the retry strips the markup rather than the text.
        """
        timeout = float(self.cfg.get("chat.reply_timeout_seconds"))
        mode_name = "HTML" if str(self.cfg.get("chat.format")) == "html" else ""
        if not mode_name:                       # chat.format = "plain": flatten the tags
            message = telegram_format.html_to_plain(message)
        retry_text = None
        try:
            sent = telegram_api.send_message(self.token, chat, message,
                                             timeout=timeout, parse_mode=mode_name)
            self._schedule_expiry(chat, sent)
            return True, None
        except telegram_api.PartialSend as exc:
            # Whatever reached the chat still has to expire on schedule, and the
            # retry must cover only the rest — resending the whole answer would
            # repeat the parts the user can already see.
            self._schedule_expiry(chat, exc.sent_ids)
            if not mode_name:
                _log(f"reply failed: {exc}")
                return False, f"reply failed: {exc}"
            retry_text = exc.unsent
            _log(f"HTML reply refused ({exc}); retrying "
                 f"{'the rest' if exc.sent_ids else 'it'} as plain text")
        except telegram_api.TelegramError as exc:
            if not mode_name:
                _log(f"reply failed: {exc}")
                return False, f"reply failed: {exc}"
            retry_text = message
            _log(f"HTML reply refused ({exc}); retrying as plain text")
        except Exception as exc:  # noqa: BLE001 — best-effort reply
            _log(f"reply failed: {exc}")
            return False, f"reply failed: {exc}"

        try:
            sent = telegram_api.send_message(self.token, chat,
                                             telegram_format.html_to_plain(retry_text),
                                             timeout=timeout, parse_mode="")
            self._schedule_expiry(chat, sent)
            return True, None
        except telegram_api.PartialSend as exc:
            self._schedule_expiry(chat, exc.sent_ids)
            _log(f"plain-text retry failed: {exc}")
            return False, f"reply failed: {exc}"
        except Exception as exc:  # noqa: BLE001 — best-effort reply
            _log(f"plain-text retry failed: {exc}")
            return False, f"reply failed: {exc}"

    # ── expiring replies ─────────────────────────────────────────────────────

    def _schedule_expiry(self, chat: str, message_ids: list[int]) -> None:
        """Queue a just-sent reply for deletion, if chat.expire_replies_after is set."""
        ttl = float(self.cfg.get("chat.expire_replies_after_seconds"))
        if ttl <= 0 or not message_ids:
            return
        due = time.monotonic() + ttl
        self._expiring.extend((due, chat, mid) for mid in message_ids)

    def sweep_expired(self) -> int:
        """Delete the replies whose time is up. Returns how many went.

        Called once per poll tick, so a reply outlives its TTL by up to
        chat.poll_timeout_seconds — the deletion is a privacy convenience, not a
        guarantee, and it is worth saying so plainly. Telegram only lets the bot
        remove its *own* messages: the question the user typed stays in the chat.
        The audit log is untouched either way — the record of what was answered
        lives in data/bot_audit.log, not in the chat.
        """
        if not self._expiring:
            return 0
        timeout = float(self.cfg.get("chat.reply_timeout_seconds"))
        now = time.monotonic()
        due = [item for item in self._expiring if item[0] <= now]
        self._expiring = [item for item in self._expiring if item[0] > now]
        gone = 0
        for _, chat, mid in due:
            try:
                telegram_api.delete_message(self.token, chat, mid, timeout=timeout)
                gone += 1
            except Exception as exc:  # noqa: BLE001 — a stuck reply must not stop the loop
                _log(f"could not delete message {mid}: {exc}")
        if gone:
            _log(f"expired {gone} reply message(s)")
        return gone

    # ── the loop ─────────────────────────────────────────────────────────────

    def poll_once(self, offset: int) -> int:
        """Fetch and handle one batch. Returns the next offset to request."""
        poll_timeout = float(self.cfg.get("chat.poll_timeout_seconds"))
        self.sweep_expired()
        updates = telegram_api.get_updates(self.token, offset, timeout=poll_timeout)
        highest = offset
        for update in updates:
            uid = update.get("update_id")
            if isinstance(uid, int):
                highest = max(highest, uid + 1)
            try:
                self.handle(update)
            except Exception as exc:  # noqa: BLE001 — see below
                # One update must never stall the queue. Without this the offset
                # is never written, Telegram re-delivers the same message on the
                # next poll, and the bot fails on it forever — a single bad
                # message would take the whole bot down until someone noticed.
                _log(f"update {uid} failed: {type(exc).__name__}: {exc}")
        self.sweep_expired()
        return highest

    def _resync_offset(self) -> int:
        """Skip whatever Telegram is still holding, answering none of it.

        Reached only when the stored offset is unreadable. `getUpdates(-1)`
        returns just the most recent update, so acknowledging past it discards
        the backlog — the alternative, starting from 0, replays up to a day of
        questions and pays for a model answer to each.
        """
        try:
            recent = telegram_api.get_updates(self.token, -1, timeout=0)
        except Exception as exc:  # noqa: BLE001 — resync is best-effort
            _log(f"offset unreadable and resync failed ({exc}); starting from 0")
            return 0
        ids = [u.get("update_id") for u in recent if isinstance(u.get("update_id"), int)]
        offset = max(ids) + 1 if ids else 0
        _log(f"offset file unreadable — skipping the backlog, resuming at {offset}")
        write_offset(self.cfg, offset)
        return offset

    def run(self) -> int:
        if not self.token or not self.allowed_chat:
            print("bot: TELEGRAM_BOT_TOKEN / TELEGRAM_CHAT_ID missing from "
                  "config/secrets.toml — nothing to listen with.")
            return 1
        backoff = float(self.cfg.get("chat.error_backoff_seconds"))
        offset = read_offset(self.cfg)
        if offset is None:
            offset = self._resync_offset()
        _log(f"up — backend={self.cfg.get('chat.backend')} "
             f"model={self.cfg.get('chat.model')} "
             f"redact={self.cfg.get('chat.redact')}; answering chat {self.allowed_chat}")
        while True:
            try:
                new_offset = self.poll_once(offset)
                if new_offset != offset:
                    offset = new_offset
                    write_offset(self.cfg, offset)
            except telegram_api.TelegramError as exc:
                _log(f"telegram error: {exc}; retrying")
                self._sleep(backoff)
            except OSError as exc:
                _log(f"network error: {exc}; retrying")
                self._sleep(backoff)
            except KeyboardInterrupt:
                _log("stopping (interrupt)")
                return 0
            except Exception as exc:  # noqa: BLE001 — the poller outranks any one error
                # A resident bot that exits is a bot that is silently off: the
                # pidfile goes stale and nothing says why. A ConfigError from a
                # key an older agent.toml lacks used to end the process on the
                # first message. Log it, back off, keep listening.
                _log(f"unexpected error: {type(exc).__name__}: {exc}; retrying")
                self._sleep(backoff)
