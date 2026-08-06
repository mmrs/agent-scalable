"""Resolve and cache a small company logo per instrument.

The broker returns no logo, so one is fetched once by ISIN from a keyless CDN and
cached under ``data/logos/``. After that it is reused from disk; a miss is only
re-resolved when the cached file is absent. Whatever happens on the network, the
report must never show a broken image and must never block — so any failure falls
back to a locally-drawn initials tile, and offline runs never touch the network
at all.

Nothing here is a threshold or a tunable in the money-path sense; the URL
template, the toggle and the limits all live in ``[report]`` in agent.toml, so
this module reads them from there rather than defining any of its own.
"""

from __future__ import annotations

import base64
import hashlib
import html
import re
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

from core import usage_events
from core.config import Config

_SLUG = re.compile(r"[^A-Za-z0-9]")
# Corporate suffixes that carry no identity — dropped before taking initials so
# "Apple Inc" reads as "AP", not "AI", and "Vanguard ... ETF" as "VA".
_NOISE = {
    "inc", "incorporated", "corp", "corporation", "co", "company", "plc", "ltd",
    "limited", "llc", "ag", "se", "se.", "nv", "n.v.", "sa", "spa", "oyj", "asa",
    "holding", "holdings", "group", "technologies", "technology", "the", "and",
    "etf", "ucits", "plc.", "class",
}


def cache_dir(cfg: Config) -> Path:
    return cfg.cache_dir / "logos"


def _slug(isin: str) -> str:
    return _SLUG.sub("", isin or "").upper()


def _initials(name: str) -> str:
    words = [w for w in re.split(r"[\s./-]+", name or "") if w]
    meaningful = [w for w in words if w.lower().strip(".") not in _NOISE] or words
    letters = [w[0] for w in meaningful[:2] if w[:1].isalnum()]
    return ("".join(letters) or (name[:1] if name else "?")).upper()


def _monogram_svg(name: str) -> bytes:
    """A deterministic initials tile — same name, same colour, every time."""
    # Escaped: the fallback branch of _initials can return the name's first
    # character verbatim, and this string is written into SVG markup.
    initials = html.escape(_initials(name))
    hue = int(hashlib.md5((name or "").encode("utf-8")).hexdigest(), 16) % 360
    size = "16" if len(initials) > 1 else "20"
    return (
        f'<svg xmlns="http://www.w3.org/2000/svg" width="60" height="60" '
        f'viewBox="0 0 60 60" role="img">'
        f'<rect width="60" height="60" rx="13" fill="hsl({hue},52%,40%)"/>'
        f'<text x="30" y="30" fill="#fff" font-size="{size}" font-weight="600" '
        f'font-family="-apple-system,Segoe UI,Helvetica,Arial,sans-serif" '
        f'text-anchor="middle" dominant-baseline="central">{initials}</text>'
        f'</svg>'
    ).encode("utf-8")


def _looks_like_image(blob: bytes) -> bool:
    head = blob.lstrip()[:512].lower()
    return head.startswith(b"<svg") or b"<svg" in head or blob[:8] == b"\x89PNG\r\n\x1a\n"


def _fetch(cfg: Config, isin: str) -> bytes | None:
    template = cfg.get("report.logo_url_template")
    timeout = float(cfg.get("report.logo_timeout_seconds"))
    max_bytes = int(cfg.get("report.logo_max_bytes"))
    # Sanitised and percent-encoded, matching the slug used for the cache file:
    # the ISIN is broker-supplied, and interpolating it raw let it add path
    # segments or a query to the CDN URL.
    url = template.format(isin=urllib.parse.quote(_slug(isin), safe=""))
    usage_events.record("http", "logo")
    req = urllib.request.Request(url, headers={"User-Agent": "sc-agent/1.0"})
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            if resp.status != 200:
                return None
            blob = resp.read(max_bytes + 1)
    except (urllib.error.URLError, OSError, ValueError):
        return None
    if not blob or len(blob) > max_bytes or not _looks_like_image(blob):
        return None
    return blob


def resolve(cfg: Config, isin: str, name: str, ticker: str | None = None,
            *, allow_fetch: bool = True) -> Path:
    """Path to a cached logo for this instrument — real if resolvable, else a tile.

    Always returns a readable file. The real logo (``<isin>.svg``) is preferred
    and, once fetched, never re-fetched. A tile (``<isin>.mono.svg``) is written
    when a real one can't be had, so callers never deal with a missing file.
    """
    directory = cache_dir(cfg)
    directory.mkdir(parents=True, exist_ok=True)
    slug = _slug(isin) or _slug(ticker or "") or "unknown"

    real = directory / f"{slug}.svg"
    if real.exists() and real.stat().st_size > 0:
        return real

    if allow_fetch and isin and bool(cfg.get("report.logos_enabled")):
        blob = _fetch(cfg, isin)
        if blob:
            real.write_bytes(blob)
            return real

    mono = directory / f"{slug}.mono.svg"
    if not mono.exists() or mono.stat().st_size == 0:
        mono.write_bytes(_monogram_svg(name or ticker or isin))
    return mono


def data_uri(path: Path) -> str:
    """Base64 data-URI for embedding — self-contained, no external request."""
    blob = path.read_bytes()
    mime = "image/png" if blob[:8] == b"\x89PNG\r\n\x1a\n" else "image/svg+xml"
    return f"data:{mime};base64,{base64.b64encode(blob).decode('ascii')}"
