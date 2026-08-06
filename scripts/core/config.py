"""Loader for config/agent.toml — the single source of truth for every tunable.

No module may define a numeric default. A missing value fails loudly at load,
never substitutes something plausible.
"""

from __future__ import annotations

import os
import tomllib
from dataclasses import dataclass
from pathlib import Path
from typing import Any

PROJECT_ROOT = Path(__file__).resolve().parents[2]   # scripts/core/config.py → repo root
DEFAULT_CONFIG_PATH = PROJECT_ROOT / "config" / "agent.toml"
DATA_DIR_ENV = "SC_AGENT_DATA_DIR"
CACHE_DIR_ENV = "SC_AGENT_CACHE_DIR"

REQUIRED_SECTIONS = frozenset({
    "agent", "safety", "cli", "market_hours", "monitor", "verdict", "report",
})

# Required keys per section — never defaulted in code, so a gap is a load-time error.
REQUIRED_VERDICT_KEYS = frozenset({
    "sell_profit_pct", "buy_dip_pct",
    "sell_realert_up_pct", "sell_realert_down_pct",
    "buy_realert_up_pct", "buy_realert_down_pct",
})
REQUIRED_WATCH_KEYS = frozenset({"enabled", "up_pct", "down_pct"})
REQUIRED_EXTREMES_KEYS = frozenset({"enabled"})

# Keys an [[instrument]] block may set. `finance_symbol` overrides the broker
# ticker for the earnings bot's finance-API lookup.
INSTRUMENT_KEYS = frozenset({"isin", "name", "note", "mute", "verdict", "watch",
                             "finance_symbol"})


class ConfigError(Exception):
    """Raised when agent.toml is missing, malformed, or internally inconsistent."""


@dataclass(frozen=True)
class ResolvedVerdict:
    """One config section resolved for one instrument, overrides applied.
    `section` names the source table, so a missing-key error points at it."""

    isin: str | None
    values: dict[str, Any]
    muted: bool
    note: str | None
    section: str = "verdict"

    def get(self, key: str) -> Any:
        """Fetch a setting. Missing keys are an error, never a default."""
        if key not in self.values:
            raise ConfigError(
                f"[{self.section}] has no '{key}'. Add it to config/agent.toml — "
                f"thresholds are never defaulted in code."
            )
        return self.values[key]

    def get_optional(self, key: str) -> Any | None:
        """For genuinely optional settings (e.g. min_abs_gain). None means 'not set'."""
        return self.values.get(key)


class Config:
    def __init__(self, raw: dict[str, Any], path: Path,
                 *, secrets: dict[str, Any] | None = None):
        self._raw = raw
        self.path = path
        self._secrets = secrets or {}
        self._instruments = self._index_instruments()
        self._validate()

    # ── loading ──────────────────────────────────────────────────────────────

    @classmethod
    def load(cls, path: Path | str | None = None) -> Config:
        p = Path(path) if path else DEFAULT_CONFIG_PATH
        if not p.exists():
            raise ConfigError(f"Config not found: {p}")
        try:
            with p.open("rb") as fh:
                raw = tomllib.load(fh)
        except tomllib.TOMLDecodeError as exc:
            raise ConfigError(f"{p} is not valid TOML: {exc}") from exc

        # secrets.toml holds credentials only — never behavioural flags.
        secrets: dict[str, Any] = {}
        spath = p.parent / "secrets.toml"
        if spath.exists():
            try:
                with spath.open("rb") as fh:
                    secrets = tomllib.load(fh).get("secrets", {})
            except tomllib.TOMLDecodeError as exc:
                raise ConfigError(f"{spath} is not valid TOML: {exc}") from exc
        return cls(raw, p, secrets=secrets)

    def _index_instruments(self) -> dict[str, dict[str, Any]]:
        index: dict[str, dict[str, Any]] = {}
        for entry in self._raw.get("instrument", []):
            isin = entry.get("isin")
            if not isin:
                raise ConfigError("An [[instrument]] block is missing its `isin`.")
            if isin in index:
                raise ConfigError(f"Duplicate [[instrument]] block for {isin}.")
            index[isin] = entry
        return index

    # ── validation ───────────────────────────────────────────────────────────

    def _validate(self) -> None:
        missing = REQUIRED_SECTIONS - set(self._raw)
        if missing:
            raise ConfigError(
                f"{self.path} is missing required section(s): "
                f"{', '.join(sorted(missing))}"
            )

        gaps = REQUIRED_VERDICT_KEYS - set(self._raw["verdict"])
        if gaps:
            raise ConfigError(
                f"[verdict] is missing: {', '.join(sorted(gaps))}"
            )

        # Each monitor rule is switched independently, so each needs its own gate.
        for table, required in (("pnl", {"enabled"}), ("watch", REQUIRED_WATCH_KEYS),
                                ("extremes", REQUIRED_EXTREMES_KEYS)):
            block = self._raw["monitor"].get(table)
            if not isinstance(block, dict):
                raise ConfigError(
                    f"[monitor.{table}] is missing from {self.path}. The monitor bot's "
                    f"holdings and watchlist rules are switched independently; add the "
                    f"section rather than relying on a default."
                )
            short = required - set(block)
            if short:
                raise ConfigError(
                    f"[monitor.{table}] is missing: {', '.join(sorted(short))}"
                )

        for isin, entry in self._instruments.items():
            unknown = set(entry) - INSTRUMENT_KEYS
            if unknown:
                raise ConfigError(
                    f"[[instrument]] {isin} has unknown key(s): "
                    f"{', '.join(sorted(unknown))}. Allowed: "
                    f"{', '.join(sorted(INSTRUMENT_KEYS))}."
                )
            override = entry.get("verdict", {})
            if not isinstance(override, dict):
                raise ConfigError(
                    f"[[instrument]] {isin} `verdict` override must be a table, "
                    f"e.g. `verdict.sell_profit_pct = 25.0`"
                )
            stray = set(override) - set(self._raw["verdict"])
            if stray:
                raise ConfigError(
                    f"[[instrument]] {isin} verdict override sets unknown key(s): "
                    f"{', '.join(sorted(stray))}."
                )

            watch_override = entry.get("watch", {})
            if not isinstance(watch_override, dict):
                raise ConfigError(
                    f"[[instrument]] {isin} `watch` override must be a table, "
                    f"e.g. `watch.up_pct = 12.0`"
                )
            stray = set(watch_override) - set(self._raw["monitor"]["watch"])
            if stray:
                raise ConfigError(
                    f"[[instrument]] {isin} watch override sets unknown key(s): "
                    f"{', '.join(sorted(stray))}."
                )

        if self.get("agent.mode") == "auto-trade" and not self.get("safety.allow_trading"):
            raise ConfigError(
                "agent.mode = 'auto-trade' requires safety.allow_trading = true. "
                "Note that auto-trade is not implemented; the agent cannot place orders."
            )

    # ── access ───────────────────────────────────────────────────────────────

    def get(self, dotted: str) -> Any:
        """`cfg.get("monitor.interval_minutes")`. Missing keys raise."""
        node: Any = self._raw
        for part in dotted.split("."):
            if not isinstance(node, dict) or part not in node:
                raise ConfigError(
                    f"{self.path} has no `{dotted}`. Every value the agent uses must "
                    f"be declared there."
                )
            node = node[part]
        return node

    def secret(self, name: str, default: str = "") -> str:
        """A credential from secrets.toml. Missing is not an error — the caller
        decides how to degrade; returns `default` so an unconfigured relay stays silent."""
        value = self._secrets.get(name, default)
        return str(value if value is not None else default)

    def section(self, name: str) -> dict[str, Any]:
        value = self.get(name)
        if not isinstance(value, dict):
            raise ConfigError(f"`{name}` is not a section in {self.path}.")
        return value

    def instrument(self, isin: str) -> dict[str, Any]:
        return self._instruments.get(isin, {})

    def instrument_note(self, isin: str) -> str | None:
        return self._instruments.get(isin, {}).get("note")

    def verdict(self, isin: str | None = None) -> ResolvedVerdict:
        """Resolve [verdict] for an instrument: globals, then per-instrument overrides."""
        values = dict(self._raw["verdict"])
        muted = False
        note: str | None = None
        if isin:
            entry = self._instruments.get(isin, {})
            values.update(entry.get("verdict", {}))
            muted = bool(entry.get("mute", False))
            note = entry.get("note")
        return ResolvedVerdict(isin=isin, values=values, muted=muted, note=note)

    def watch(self, isin: str | None = None) -> ResolvedVerdict:
        """Resolve [monitor.watch] for one watchlist name. Same shape as
        `verdict()`; `mute` is shared, so it silences a name whether held or watched."""
        values = dict(self._raw["monitor"]["watch"])
        muted = False
        note: str | None = None
        if isin:
            entry = self._instruments.get(isin, {})
            values.update(entry.get("watch", {}))
            muted = bool(entry.get("mute", False))
            note = entry.get("note")
        return ResolvedVerdict(isin=isin, values=values, muted=muted, note=note,
                               section="monitor.watch")

    # ── convenience for values read all over the codebase ────────────────────

    @property
    def currency(self) -> str:
        return self.get("agent.base_currency")

    @property
    def timezone(self) -> str:
        return self.get("agent.timezone")

    @property
    def date_format(self) -> str:
        return self.get("agent.date_format")

    @property
    def project_root(self) -> Path:
        return PROJECT_ROOT

    @property
    def data_dir(self) -> Path:
        """Where account state lives. Overridable via SC_AGENT_DATA_DIR so
        tests never touch the real ledger."""
        override = os.environ.get(DATA_DIR_ENV)
        return Path(override) if override else PROJECT_ROOT / "data"

    @property
    def cache_dir(self) -> Path:
        """Where reusable third-party lookups live (logos, symbol search) —
        no account data, safe to delete. Overridable via SC_AGENT_CACHE_DIR."""
        override = os.environ.get(CACHE_DIR_ENV)
        return Path(override) if override else PROJECT_ROOT / "cache"

    def path_for(self, dotted: str) -> Path:
        """Resolve a configured relative path against the project root."""
        return PROJECT_ROOT / self.get(dotted)


_cached: Config | None = None


def load(path: Path | str | None = None, *, reload: bool = False) -> Config:
    global _cached
    if _cached is None or reload or path is not None:
        _cached = Config.load(path)
    return _cached
