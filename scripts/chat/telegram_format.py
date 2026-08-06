"""Turning a model's answer into a Telegram message that reads well on a phone.

Telegram understands a small HTML subset — <b>, <i>, <u>, <s>, <code>, <pre>,
<a> — and nothing else. The model writes CommonMark. Historically the bot
resolved that mismatch by *flattening* Markdown to plain text (`to_plain_text`),
so a reply arrived as an unbroken wall of characters with literal markers
stripped out.

`to_html` does the opposite and better thing: it translates. Escape first, then
convert the handful of constructs the model actually emits (emphasis, links,
code, headings, bullets) into the tags Telegram renders. Anything it cannot
translate is escaped, never passed through — a stray `<` in an answer must not
become markup, and must not make Telegram reject the whole message.

`to_plain_text` stays as the fallback: if Telegram refuses the HTML for any
reason, the caller re-sends the same answer flattened, so a formatting problem
can never cost the user their answer.
"""

from __future__ import annotations

import html
import re

# ── Markdown the model may emit ──────────────────────────────────────────────

_MD_FENCE = re.compile(r"```[a-zA-Z0-9_+-]*\n?(.*?)```", re.DOTALL)
_MD_INLINE_CODE = re.compile(r"`([^`\n]+)`")
_MD_LINK = re.compile(r"\[([^\]]+)\]\((https?://[^)\s]+)\)")
_MD_BOLD = re.compile(r"(\*\*|__)(.+?)\1", re.DOTALL)
_MD_ITALIC = re.compile(r"(?<![\w*_])[*_](?=\S)(.+?)(?<=\S)[*_](?![\w*_])", re.DOTALL)
_MD_HEADING = re.compile(r"(?m)^\s{0,3}#{1,6}\s+")
_MD_HEADING_LINE = re.compile(r"(?m)^\s{0,3}#{1,6}\s+(.+?)\s*$")
_MD_BULLET = re.compile(r"(?m)^(\s*)[-*+]\s+")
_MD_QUOTE = re.compile(r"(?m)^\s{0,3}>\s?")
_MD_RULE = re.compile(r"(?m)^\s{0,3}([-*_])(?:\s*\1){2,}\s*$")

# A mode badge the model wrote itself. The bot prepends a *checked* one, so its
# guess is redundant at best; dropping it also stops a stale "READ-ONLY" from
# the model's memory sitting under a header that says otherwise.
#
# The line must consist of NOTHING BUT badge vocabulary — mode words, separators,
# status emoji. An earlier version matched any line that merely *started* with
# one of those words, which silently ate real answers: "Monitor means the agent
# only suggests; it never trades." is the reply to a fair question, not a badge.
_MODE_WORD = r"(?:read[-\s]?only|read[-\s]?write|monitor|auto[-\s]?trade|not logged in|unknown)"
_BADGE_FILLER = r"[\s·|,:\-–—✅⚠️⛔🔐🤖🧠🧪*_`]*"
_LEADING_MODE = re.compile(
    rf"(?i)^{_BADGE_FILLER}(?:mode|session|agent)?{_BADGE_FILLER}"
    rf"{_MODE_WORD}(?:{_BADGE_FILLER}(?:mode|session|agent)?{_BADGE_FILLER}{_MODE_WORD})*"
    rf"{_BADGE_FILLER}(?:\n+|$)")

_SLOT = re.compile("\x00(\\d+)\x00")

_MODEL_DATE = re.compile(r"^\d{8}$")

# Telegram has no horizontal rule, so the header draws its own. Short on purpose:
# a full-width rule wraps on a narrow phone and stops looking like a rule.
RULE = "─" * 14


def strip_mode_line(text: str) -> str:
    """Drop a mode badge the model put at the top of its own answer."""
    if not text:
        return text
    previous = None
    while previous != text:                       # at most a badge and a subtitle
        previous = text
        text = _LEADING_MODE.sub("", text, count=1)
    return text.lstrip()


def to_html(text: str) -> str:
    """Translate the model's Markdown into the HTML subset Telegram renders."""
    if not text:
        return text

    slots: list[str] = []

    def stash(tag: str, body: str) -> str:
        body = html.escape(body.strip("\n"), quote=False)
        slots.append(f"<{tag}>{body}</{tag}>")
        return f"\x00{len(slots) - 1}\x00"

    def heading(match: re.Match) -> str:
        # A heading becomes a bold line; any emphasis inside it is already bold.
        return "<b>" + _MD_BOLD.sub(r"\2", match.group(1)) + "</b>"

    # Code first: its contents must survive every rule below untouched.
    text = _MD_FENCE.sub(lambda m: stash("pre", m.group(1)), text)
    text = _MD_INLINE_CODE.sub(lambda m: stash("code", m.group(1)), text)

    text = html.escape(text, quote=False)

    text = _MD_RULE.sub("", text)
    text = _MD_HEADING_LINE.sub(heading, text)
    text = _MD_HEADING.sub("", text)              # a heading marker with no text
    # The URL lands inside an attribute, so it needs the quote escaping the body
    # text does not: a `"` in a query string would otherwise close href early and
    # make Telegram reject the whole message. Only quotes — `&`, `<` and `>` were
    # escaped above, and escaping again would double-encode them.
    text = _MD_LINK.sub(
        lambda m: f'<a href="{m.group(2).replace(chr(34), "&quot;")}">{m.group(1)}</a>',
        text)
    text = _MD_BOLD.sub(r"<b>\2</b>", text)
    text = _MD_BULLET.sub(r"\1• ", text)          # before italic: a `* ` bullet is not emphasis
    text = _MD_ITALIC.sub(r"<i>\1</i>", text)
    text = _MD_QUOTE.sub("", text)

    text = _SLOT.sub(lambda m: slots[int(m.group(1))], text)
    return _tidy(text)


def to_plain_text(text: str) -> str:
    """Flatten Markdown into clean plain text — the fallback when HTML is refused."""
    if not text:
        return text
    text = _MD_FENCE.sub(r"\1", text)
    text = _MD_LINK.sub(r"\1 (\2)", text)
    text = _MD_BOLD.sub(r"\2", text)
    text = _MD_ITALIC.sub(r"\1", text)
    text = _MD_INLINE_CODE.sub(r"\1", text)
    text = _MD_HEADING.sub("", text)
    text = _MD_BULLET.sub(r"\1• ", text)
    text = _MD_QUOTE.sub("", text)
    text = text.replace("**", "").replace("```", "")  # sweep any leftovers
    return _tidy(text)


def html_to_plain(text: str) -> str:
    """Strip the tags `to_html` produced, keeping the link URLs visible.

    Used for the plain-text retry and for the audit log, so what is recorded
    reads the same as what was sent, minus the markup.
    """
    if not text:
        return text
    text = re.sub(r'<a href="([^"]+)">(.*?)</a>', r"\2 (\1)", text, flags=re.DOTALL)
    text = re.sub(r"</?(?:b|strong|i|em|u|s|code|pre|blockquote)>", "", text)
    return _tidy(html.unescape(text))


def _tidy(text: str) -> str:
    """Collapse the blank-line runs Markdown leaves behind; phones have no room."""
    text = re.sub(r"[ \t]+(\n)", r"\1", text)
    text = re.sub(r"\n{3,}", "\n\n", text)
    return text.strip()


def model_label(model: str) -> str:
    """A phone-sized name for the answering model.

    `claude-haiku-4-5-20251001` → `Haiku 4.5`. Anything that is not a Claude
    model id is shown exactly as configured rather than guessed at.
    """
    raw = (model or "").strip()
    if not raw:
        return "unknown"
    if not raw.lower().startswith("claude-"):
        return raw
    parts = [p for p in raw.split("-")[1:] if p and not _MODEL_DATE.match(p)]
    if not parts:
        return raw
    head, rest = parts[0].capitalize(), parts[1:]
    if rest and all(p.isdigit() for p in rest):
        return f"{head} {'.'.join(rest)}"
    return " ".join([head, *rest])
