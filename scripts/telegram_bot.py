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

Run it in the foreground with `./sc-agent bot`, or as a background service with
`./sc-agent bot --start`.
"""

from __future__ import annotations

import json
import re
import time
from datetime import datetime
from pathlib import Path

import telegram_api
from chat_backends import BackendError, build_backend
from config import Config


def _offset_path(cfg: Config) -> Path:
    return cfg.data_dir / "telegram_offset.json"


def read_offset(cfg: Config) -> int:
    path = _offset_path(cfg)
    if not path.exists():
        return 0
    try:
        return int(json.loads(path.read_text(encoding="utf-8")).get("offset", 0))
    except (ValueError, json.JSONDecodeError):
        return 0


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


# Telegram bot replies go out as plain text (parse_mode=""), because the model's
# CommonMark (**bold**, `code`, # headings) matches neither of Telegram's Markdown
# dialects and would either show literal markers or error on unescaped
# punctuation. The prompt already asks for plain text; this strips any markup the
# model emits anyway, so the user never sees a stray `**`.
_MD_FENCE = re.compile(r"```[a-zA-Z0-9_-]*\n?")
_MD_LINK = re.compile(r"\[([^\]]+)\]\((https?://[^)\s]+)\)")
_MD_BOLD = re.compile(r"(\*\*|__)(.+?)\1", re.DOTALL)
_MD_ITALIC = re.compile(r"(?<![\w*_])[*_](?=\S)(.+?)(?<=\S)[*_](?![\w*_])", re.DOTALL)
_MD_CODE = re.compile(r"`([^`]+)`")
_MD_HEADING = re.compile(r"(?m)^\s{0,3}#{1,6}\s+")
_MD_BULLET = re.compile(r"(?m)^(\s*)[-*+]\s+")
_MD_QUOTE = re.compile(r"(?m)^\s{0,3}>\s?")


def to_plain_text(text: str) -> str:
    """Flatten Markdown the model may emit into clean plain text for Telegram."""
    if not text:
        return text
    text = _MD_FENCE.sub("", text)
    text = _MD_LINK.sub(r"\1 (\2)", text)
    text = _MD_BOLD.sub(r"\2", text)
    text = _MD_ITALIC.sub(r"\1", text)
    text = _MD_CODE.sub(r"\1", text)
    text = _MD_HEADING.sub("", text)
    text = _MD_BULLET.sub(r"\1• ", text)
    text = _MD_QUOTE.sub("", text)
    text = text.replace("**", "").replace("```", "")  # sweep any leftovers
    return text.strip()


class Bot:
    """A long-running poller. Inject `backend` / `sleep` in tests to keep it
    hermetic; production builds the configured backend and sleeps for real."""

    def __init__(self, cfg: Config, *, backend=None, sleep=time.sleep):
        self.cfg = cfg
        self.token = cfg.secret("TELEGRAM_BOT_TOKEN").strip()
        self.allowed_chat = cfg.secret("TELEGRAM_CHAT_ID").strip()
        self.backend = backend or build_backend(cfg)
        self._sleep = sleep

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

        answer = to_plain_text(answer)
        reply_timeout = float(self.cfg.get("chat.reply_timeout_seconds"))
        delivered = True
        try:
            telegram_api.send_message(self.token, chat, answer,
                                      timeout=reply_timeout, parse_mode="")
        except Exception as exc:  # noqa: BLE001 — best-effort reply
            delivered = False
            if error is None:
                error = f"reply failed: {exc}"
            _log(f"reply failed: {exc}")

        self._audit(authorised=True, chat=chat, question=text, answer=answer,
                    delivered=delivered, error=error,
                    duration_ms=int((time.monotonic() - started) * 1000),
                    **({"usage": usage} if usage else {}))
        return delivered

    # ── the loop ─────────────────────────────────────────────────────────────

    def poll_once(self, offset: int) -> int:
        """Fetch and handle one batch. Returns the next offset to request."""
        poll_timeout = float(self.cfg.get("chat.poll_timeout_seconds"))
        updates = telegram_api.get_updates(self.token, offset, timeout=poll_timeout)
        highest = offset
        for update in updates:
            uid = update.get("update_id")
            if isinstance(uid, int):
                highest = max(highest, uid + 1)
            self.handle(update)
        return highest

    def run(self) -> int:
        if not self.token or not self.allowed_chat:
            print("bot: TELEGRAM_BOT_TOKEN / TELEGRAM_CHAT_ID missing from "
                  "config/secrets.toml — nothing to listen with.")
            return 1
        backoff = float(self.cfg.get("chat.error_backoff_seconds"))
        offset = read_offset(self.cfg)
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
