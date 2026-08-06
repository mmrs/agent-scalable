"""The only module that speaks to a public finance API (Finnhub by default).

Two reads for the earnings bot: a quote (price + previous close, so the day's
% move is our own arithmetic, not the API's figure) and today's earnings-
calendar entry for a symbol. Requires FINNHUB_API_KEY in config/secrets.toml —
sign up free at https://finnhub.io/register.

Same fixture pattern as `sc_client.py`: pass `fixture_dir` (or set
FINANCE_FIXTURE_DIR) and every call reads a recorded file instead of the network.
"""

from __future__ import annotations

import json
import os
import time
import urllib.error
import urllib.parse
import urllib.request
from dataclasses import dataclass
from datetime import date, datetime, timedelta
from pathlib import Path
from typing import Any
from zoneinfo import ZoneInfo

from core import usage_events
from core.config import Config

FIXTURE_ENV = "FINANCE_FIXTURE_DIR"

# Transport-compatibility header, not a behavioural tunable — same reasoning
# as telegram_api's read grace period.
_USER_AGENT = "Mozilla/5.0 (compatible; sc-agent/1.0)"


class FinanceError(Exception):
    """A finance API call failed, was unauthorized, or returned a shape this
    module doesn't recognise."""


@dataclass
class Quote:
    symbol: str
    price: float | None
    previous_close: float | None

    @property
    def change_pct(self) -> float | None:
        """Last trading day's move — our own arithmetic, never an API field."""
        if self.price is None or self.previous_close in (None, 0):
            return None
        return (self.price - self.previous_close) / self.previous_close * 100.0


@dataclass
class EarningsInfo:
    symbol: str
    report_date: date | None
    is_estimate: bool = False
    timing: str | None = None   # "bmo" | "amc" | "dmh" when the provider says
    eps_estimate: float | None = None
    eps_actual: float | None = None

    def is_today(self, today: date) -> bool:
        return self.report_date is not None and self.report_date == today

    @property
    def is_reported(self) -> bool:
        """Finnhub only populates epsActual once actually reported — the one
        real signal for "already out", not derived from date or time."""
        return self.eps_actual is not None


class FinanceClient:
    def __init__(self, cfg: Config, *, fixture_dir: Path | str | None = None):
        self.cfg = cfg
        env_fixture = os.environ.get(FIXTURE_ENV)
        self.fixture_dir = Path(fixture_dir or env_fixture) if (fixture_dir or env_fixture) else None
        self._last_request_at: float | None = None

    @property
    def offline(self) -> bool:
        return self.fixture_dir is not None

    def now(self) -> datetime:
        return datetime.now(ZoneInfo(self.cfg.timezone))

    def today(self) -> date:
        return self.now().date()

    # ── quotes ───────────────────────────────────────────────────────────────

    def quotes(self, symbols: list[str]) -> dict[str, Quote]:
        """Last price + previous close, one request per symbol (no batch
        endpoint on the free tier). An unrecognised/erroring symbol is simply
        absent from the result."""
        out: dict[str, Quote] = {}
        for symbol in symbols:
            q = self._quote_one(symbol)
            if q is not None:
                out[symbol] = q
        return out

    def _quote_one(self, symbol: str) -> Quote | None:
        if self.offline:
            return self._quote_fixture(symbol)

        path = str(self.cfg.get("earnings.source.quote_path")).format(symbol=symbol)
        body = self._get(str(self.cfg.get("earnings.source.base_url")) + path, "finnhub_quote")
        try:
            row = json.loads(body)
        except (ValueError, TypeError) as exc:
            raise FinanceError(f"unexpected quote response shape: {exc}") from exc
        price = _as_float(row.get("c")) if isinstance(row, dict) else None
        previous_close = _as_float(row.get("pc")) if isinstance(row, dict) else None
        if not price and not previous_close:
            return None  # Finnhub returns all-zero fields for an unrecognised symbol
        return Quote(symbol=symbol, price=price, previous_close=previous_close)

    def _quote_fixture(self, symbol: str) -> Quote | None:
        assert self.fixture_dir is not None
        path = self.fixture_dir / "quote.json"
        if not path.exists():
            raise FinanceError(f"No fixture for quotes in {self.fixture_dir}. Tried: quote.json")
        data = json.loads(path.read_text(encoding="utf-8"))
        row = data.get(symbol)
        if row is None:
            return None
        return Quote(symbol=symbol, price=_as_float(row.get("price")),
                    previous_close=_as_float(row.get("previous_close")))

    # ── earnings ─────────────────────────────────────────────────────────────

    def earnings(self, symbol: str) -> EarningsInfo | None:
        """Whether `symbol` has an earnings-calendar entry for today. None
        when the provider has nothing on file — never a guess or stale value."""
        if self.offline:
            return self._earnings_fixture(symbol)

        today_iso = self.today().isoformat()
        path = str(self.cfg.get("earnings.source.earnings_path")).format(
            symbol=symbol, from_date=today_iso, to_date=today_iso)
        body = self._get(str(self.cfg.get("earnings.source.base_url")) + path, "finnhub_earnings")
        try:
            payload = json.loads(body)
            rows = payload["earningsCalendar"]
        except (ValueError, KeyError, TypeError) as exc:
            raise FinanceError(f"unexpected earnings response shape: {exc}") from exc
        if not rows:
            return None
        row = rows[0]
        report_date = _parse_iso_date(row.get("date"))
        if report_date is None:
            return None
        return EarningsInfo(symbol=symbol, report_date=report_date,
                            timing=_opt_str(row.get("hour")),
                            eps_estimate=_as_float(row.get("epsEstimate")),
                            eps_actual=_as_float(row.get("epsActual")))

    def _earnings_fixture(self, symbol: str) -> EarningsInfo | None:
        assert self.fixture_dir is not None
        path = self.fixture_dir / f"earnings-{symbol}.json"
        if not path.exists():
            return None
        row = json.loads(path.read_text(encoding="utf-8"))
        report_date = _parse_iso_date(row.get("report_date"))
        if report_date is None:
            return None
        return EarningsInfo(symbol=symbol, report_date=report_date,
                            is_estimate=bool(row.get("is_estimate", False)),
                            timing=_opt_str(row.get("timing")),
                            eps_estimate=_as_float(row.get("eps_estimate")),
                            eps_actual=_as_float(row.get("eps_actual")))

    # ── historical close (N-trading-day lookback) ───────────────────────────

    def historical_close(self, symbol: str, trading_days_back: int) -> float | None:
        """Close price `trading_days_back` sessions before the most recent one.
        `<= 1` is the plain previous close, free from the broker snapshot, so
        this never fires an HTTP call for the default case."""
        if trading_days_back <= 1:
            return None
        if self.offline:
            return self._historical_close_fixture(symbol, trading_days_back)

        to_date = self.today() - timedelta(days=1)
        from_date = to_date - timedelta(days=trading_days_back * 2 + 7)
        from_ts = int(datetime.combine(from_date, datetime.min.time()).timestamp())
        to_ts = int(datetime.combine(to_date, datetime.max.time()).timestamp())
        path = str(self.cfg.get("earnings.source.candle_path")).format(
            symbol=symbol, from_ts=from_ts, to_ts=to_ts)
        body = self._get(str(self.cfg.get("earnings.source.base_url")) + path, "finnhub_candle")
        try:
            payload = json.loads(body)
        except (ValueError, TypeError) as exc:
            raise FinanceError(f"unexpected candle response shape: {exc}") from exc
        if not isinstance(payload, dict) or payload.get("s") != "ok":
            return None
        closes = payload.get("c")
        if not isinstance(closes, list) or len(closes) < trading_days_back:
            return None
        return _as_float(closes[-trading_days_back])

    def _historical_close_fixture(self, symbol: str, trading_days_back: int) -> float | None:
        assert self.fixture_dir is not None
        path = self.fixture_dir / f"candle-{symbol}.json"
        if not path.exists():
            return None
        data = json.loads(path.read_text(encoding="utf-8"))
        closes = data.get("closes")
        if not isinstance(closes, list) or len(closes) < trading_days_back:
            return None
        return _as_float(closes[-trading_days_back])

    # ── transport ────────────────────────────────────────────────────────────

    def _pace(self) -> None:
        """Sleep off the configured minimum gap since the last request — a
        full pass checks dozens of symbols, comfortably over Finnhub's
        free-tier 60/min cap if fired back-to-back."""
        interval = float(self.cfg.get("earnings.min_request_interval_seconds"))
        if self._last_request_at is not None:
            wait = interval - (time.monotonic() - self._last_request_at)
            if wait > 0:
                time.sleep(wait)
        self._last_request_at = time.monotonic()

    def _get(self, url: str, name: str) -> str:
        self._pace()
        usage_events.record("http", name)
        timeout = float(self.cfg.get("earnings.timeout_seconds"))
        token = self.cfg.secret("FINNHUB_API_KEY")
        if not token:
            raise FinanceError(
                "FINNHUB_API_KEY is missing from config/secrets.toml — sign up "
                "free at https://finnhub.io/register and add it there.")
        sep = "&" if "?" in url else "?"
        full_url = f"{url}{sep}token={urllib.parse.quote(token)}"
        req = urllib.request.Request(full_url, headers={"User-Agent": _USER_AGENT})
        try:
            with urllib.request.urlopen(req, timeout=timeout) as resp:
                return resp.read().decode("utf-8", "replace")
        except urllib.error.HTTPError as exc:
            # `url`, never `full_url`, in any message — the token must never
            # reach a log line or the console.
            raise FinanceError(f"HTTP {exc.code} from {url}") from exc
        except urllib.error.URLError as exc:
            raise FinanceError(f"could not reach {url}: {exc.reason}") from exc
        except TimeoutError as exc:
            raise FinanceError(f"timed out after {timeout:.0f}s: {url}") from exc


def _as_float(value: Any) -> float | None:
    if isinstance(value, (int, float)) and not isinstance(value, bool):
        return float(value)
    return None


def _opt_str(value: Any) -> str | None:
    return value if isinstance(value, str) and value else None


def _parse_iso_date(text: Any) -> date | None:
    if not isinstance(text, str) or not text:
        return None
    try:
        return date.fromisoformat(text[:10])
    except ValueError:
        return None
