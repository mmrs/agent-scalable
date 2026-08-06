"""The inbound half of the Telegram bridge — ask a question, get an answer.

Deliberately small and paranoid: answers only TELEGRAM_CHAT_ID (a bot token is
a bearer secret, so the sender allow-list is the primary lock), never runs `sc`
itself (the question goes to a pluggable backend), and computes nothing about
the portfolio (every number is the backend's, sourced from ./sc-agent).

Run foreground with `./sc-agent chat`, or as a service with `./sc-agent bot
telegram start`.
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
    """The next update id to request, or None if unknowable. None ≠ 0: offset 0
    asks Telegram for everything it still holds (up to 24h), so a corrupt file
    used to answer a whole backlog on startup — the caller resyncs instead
    (`Bot._resync_offset`)."""
    path = _offset_path(cfg)
    if not path.exists():
        return 0                      # genuinely fresh: no backlog to skip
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


# Replies go out as Telegram HTML via telegram_format; `_deliver` falls back to
# plain text if Telegram rejects the markup, rather than losing the answer.
class Bot:
    """A long-running poller. Inject `backend`/`sleep`/`status` in tests to
    keep it hermetic; production builds the real backend and mode.detect()."""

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
        Cached for chat.header_cache_seconds. A failed check reports UNKNOWN,
        never the reassuring answer (mode.py's rule, kept here too)."""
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
        model = html.escape(telegram_format.model_label(str(self.cfg.get("chat.model"))))
        # The warning stays off the phone — a standing condition, not news; the
        # ⚠️ beside the session mode still carries the signal.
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
        """Append one full request/response record to data/bot_audit.log
        (JSONL) — the complete question/answer, distinct from the truncated
        status lines in bot.log. Never lets a logging failure break the loop."""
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
        """Send as HTML; if Telegram refuses the markup, retry flattened —
        a formatting bug must never cost the user the answer."""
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
            # The retry covers only the unsent rest, not the whole answer again.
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
        """Delete replies whose time is up. Runs once per poll tick, so a
        reply outlives its TTL by up to chat.poll_timeout_seconds — a privacy
        convenience, not a guarantee. The user's own message is never touched;
        the audit log is untouched either way."""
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
            except Exception as exc:  # noqa: BLE001 — one bad update must not stall the queue
                _log(f"update {uid} failed: {type(exc).__name__}: {exc}")
        self.sweep_expired()
        return highest

    def _resync_offset(self) -> int:
        """Skip whatever Telegram is still holding, answering none of it —
        reached when the stored offset is unreadable. Starting from 0 instead
        would replay up to a day of questions, each a real model call."""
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
            except Exception as exc:  # noqa: BLE001 — a resident bot that exits is silently off
                _log(f"unexpected error: {type(exc).__name__}: {exc}; retrying")
                self._sleep(backoff)
