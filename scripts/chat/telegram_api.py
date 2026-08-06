"""The one place that speaks HTTP to Telegram — both directions.

Outbound, `send_message` pushes text to a chat (used by the alert channel and by
the bot's own replies). Inbound, `get_updates` long-polls for messages the user
typed. Everything is stdlib `urllib`; there is nothing to install.

Failure is raised, not swallowed: a bad token, a blocked bot or a `ok:false`
body all surface as `TelegramError` carrying Telegram's own description, so each
caller decides whether that is fatal (the bot) or best-effort (the alert cycle).
"""

from __future__ import annotations

import json
import re
import urllib.error
import urllib.parse
import urllib.request

from core import usage_events

API = "https://api.telegram.org"
MAX_LEN = 4096  # Telegram rejects a single message longer than this.

# The socket read must outlast Telegram's server-side long-poll, or urlopen
# times out before getUpdates can return. This is transport grace, not a
# behavioural tunable, so it lives here rather than in agent.toml.
_READ_GRACE_SECONDS = 10


class TelegramError(Exception):
    """A Telegram API call failed or returned ok:false."""


class PartialSend(TelegramError):
    """A multi-part send failed part-way through.

    Carries what already reached the chat (`sent_ids`) and what did not
    (`unsent`), because both matter to the caller: the delivered parts still
    need to be tracked for expiry, and a retry must resume rather than send the
    whole answer again on top of what the user can already see.
    """

    def __init__(self, message: str, *, sent_ids: list[int], unsent: str):
        super().__init__(message)
        self.sent_ids = sent_ids
        self.unsent = unsent


def ok(body: str) -> bool:
    """Telegram replies with JSON {"ok":true,...} on success."""
    return '"ok":true' in (body or "").replace(" ", "").lower()


def reason(body: str) -> str:
    text = " ".join((body or "").split())
    return f" Telegram: {text[:180]}" if text else " (empty response)"


def _post(token: str, method: str, params: dict, *, timeout: float) -> str:
    usage_events.record("http", method)
    url = f"{API}/bot{token}/{method}"
    data = urllib.parse.urlencode(params).encode("utf-8")
    req = urllib.request.Request(url, data=data)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return resp.read().decode("utf-8", "replace")
    except urllib.error.HTTPError as exc:
        # Even on a 4xx Telegram puts the real cause in the JSON body
        # (bad token, chat not found, bot blocked) — read it, don't just
        # show the status code.
        try:
            detail = reason(exc.read().decode("utf-8", "replace"))
        except Exception:  # noqa: BLE001
            detail = ""
        raise TelegramError(f"HTTP {exc.code}.{detail}") from exc


def chunk(text: str, limit: int = MAX_LEN) -> list[str]:
    """Split `text` into pieces no longer than `limit`, preferring line breaks."""
    text = text or ""
    if len(text) <= limit:
        return [text]
    parts: list[str] = []
    remaining = text
    while len(remaining) > limit:
        window = remaining[:limit]
        cut = window.rfind("\n")
        if cut <= 0:
            cut = limit
        parts.append(remaining[:cut].rstrip("\n"))
        remaining = remaining[cut:].lstrip("\n")
    if remaining:
        parts.append(remaining)
    return parts


# Tags Telegram understands and that may legally wrap a run of text. A cut inside
# one of these has to close it and reopen it in the next part, or Telegram
# rejects the half it receives ("can't parse entities") and the reply is lost to
# a retry — the whole answer resent on top of the parts already delivered.
_TAG = re.compile(r"<(/?)([a-zA-Z][a-zA-Z0-9-]*)([^>]*)>")
_ENTITY = re.compile(r"&[#a-zA-Z0-9]*;?$")
_REOPEN_BUDGET = 96          # room reserved in each part for closing/reopening tags


def chunk_html(text: str, limit: int = MAX_LEN) -> list[str]:
    """Split HTML into parts Telegram will each accept on their own.

    Unlike `chunk`, this never cuts inside a tag or a character entity, and it
    closes whatever spans are open at the cut, reopening them at the head of the
    next part — so `<b>` crossing the boundary arrives as `<b>…</b>` + `<b>…</b>`
    rather than as an unclosed opener followed by an orphan closer.
    """
    text = text or ""
    if len(text) <= limit:
        return [text]

    parts: list[str] = []
    remaining = text
    prefix = ""                                   # tags reopened from the last cut
    while True:
        body = prefix + remaining
        if len(body) <= limit:
            parts.append(body)
            return parts

        cut = _safe_cut(remaining, limit - len(prefix) - _REOPEN_BUDGET)
        if cut <= 0:                              # nothing splittable — send as-is
            parts.append(body)
            return parts
        head, remaining = remaining[:cut], remaining[cut:]
        open_tags = _open_tags(prefix + head)
        parts.append(prefix + head.rstrip("\n")
                     + "".join(f"</{name}>" for name, _raw in reversed(open_tags)))
        # Reopen with the ORIGINAL tag text: `<a href="…">` reopened as a bare
        # `<a>` is not a link Telegram will accept.
        prefix = "".join(raw for _name, raw in open_tags)
        remaining = remaining.lstrip("\n")
        if not remaining:
            return parts


def _safe_cut(text: str, limit: int) -> int:
    """The largest offset ≤ `limit` that lands between tags, not inside one."""
    if limit <= 0:
        return 0
    window = text[:limit]
    # Never split a tag: if an unmatched '<' opens after the last '>', back up.
    last_open, last_close = window.rfind("<"), window.rfind(">")
    if last_open > last_close:
        window = window[:last_open]
    window = _ENTITY.sub("", window)              # nor a half-written &amp;
    newline = window.rfind("\n")
    return newline if newline > 0 else len(window)


def _open_tags(fragment: str) -> list[tuple[str, str]]:
    """(name, opening tag) for every span still open at the end of `fragment`,
    outermost first. The raw tag is kept so it can be reopened with attributes."""
    stack: list[tuple[str, str]] = []
    for match in _TAG.finditer(fragment):
        closing, name = match.group(1), match.group(2).lower()
        if closing:
            for index in range(len(stack) - 1, -1, -1):   # tolerate stray closers
                if stack[index][0] == name:
                    stack.pop(index)
                    break
        else:
            stack.append((name, match.group(0)))
    return stack


def send_message(token: str, chat: str, text: str, *, timeout: float,
                 parse_mode: str = "HTML", preview: bool = False) -> list[int]:
    """Deliver `text` to `chat`, split across as many messages as MAX_LEN needs.

    `parse_mode` empty sends plain text — the safe choice for free-form model
    output that may contain stray '<' or '&'. Raises `TelegramError` on failure.

    Returns the id of every message sent, in order — what a caller needs to
    delete them again later (see `delete_message`). A reply that was split into
    three parts yields three ids; callers that don't care can ignore the list.
    """
    parts = chunk_html(text) if parse_mode == "HTML" else chunk(text)
    ids: list[int] = []
    for index, part in enumerate(parts):
        params = {
            "chat_id": chat,
            "text": part,
            "disable_web_page_preview": "false" if preview else "true",
        }
        if parse_mode:
            params["parse_mode"] = parse_mode

        def fail(detail: str) -> PartialSend:
            # What already landed cannot be unsent — hand both halves back so the
            # caller can track the delivered ids and retry only the rest.
            return PartialSend(detail, sent_ids=[i for i in ids if i is not None],
                               unsent="\n".join(parts[index:]))

        try:
            body = _post(token, "sendMessage", params, timeout=timeout)
        except TelegramError as exc:
            raise fail(str(exc)) from exc
        if not ok(body):
            raise fail(reason(body).strip())
        ids.append(_message_id(body))
    return [i for i in ids if i is not None]


def _message_id(body: str) -> int | None:
    """The message_id out of a sendMessage response, or None if unreadable."""
    try:
        value = json.loads(body).get("result", {}).get("message_id")
    except (ValueError, AttributeError, json.JSONDecodeError):
        return None
    return value if isinstance(value, int) else None


def delete_message(token: str, chat: str, message_id: int, *, timeout: float) -> None:
    """Remove one message the bot itself sent.

    Telegram only permits this for the bot's *own* outgoing messages, and only
    within 48 hours of sending — a message the user typed in a private chat can
    never be deleted this way. Raises `TelegramError` if Telegram refuses (most
    often because the message is already gone, which the caller may ignore).
    """
    body = _post(token, "deleteMessage",
                 {"chat_id": chat, "message_id": message_id}, timeout=timeout)
    if not ok(body):
        raise TelegramError(reason(body).strip())


def get_updates(token: str, offset: int, *, timeout: float) -> list[dict]:
    """Long-poll for new updates past `offset`. `timeout` is Telegram's poll
    window in seconds; the socket waits a little longer so the poll returns
    first. Returns the list of raw update dicts (may be empty)."""
    body = _post(token, "getUpdates", {
        "offset": offset,
        "timeout": int(timeout),
        "allowed_updates": json.dumps(["message"]),
    }, timeout=timeout + _READ_GRACE_SECONDS)
    try:
        payload = json.loads(body)
    except json.JSONDecodeError as exc:
        raise TelegramError(f"malformed getUpdates response: {exc}") from exc
    if not payload.get("ok"):
        raise TelegramError(reason(body).strip())
    result = payload.get("result", [])
    return result if isinstance(result, list) else []
