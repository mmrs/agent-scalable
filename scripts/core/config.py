"""Loader for config/agent.toml — the single source of truth for every tunable.

No module in this package may define a numeric default. If a value is needed and
absent from the TOML, loading fails loudly rather than silently substituting
something plausible. That is the whole point: one file, one place to look.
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

# Every key the [verdict] block must carry. No threshold is ever defaulted in code.
REQUIRED_VERDICT_KEYS = frozenset({
    "sell_profit_pct", "buy_dip_pct",
    "sell_realert_up_pct", "sell_realert_down_pct",
    "buy_realert_up_pct", "buy_realert_down_pct",
})

# Every key [monitor.watch] must carry — the watchlist move rule. Same doctrine as
# REQUIRED_VERDICT_KEYS: a missing threshold is an error, never a silent default.
REQUIRED_WATCH_KEYS = frozenset({"enabled", "up_pct", "down_pct"})

# Keys an [[instrument]] block may set (besides its `verdict`/`watch` sub-tables).
# `finance_symbol` overrides the broker ticker when the earnings bot maps a holding
# to a finance-API symbol — needed for listings whose broker ticker ≠ the API's symbol.
INSTRUMENT_KEYS = frozenset({"isin", "name", "note", "mute", "verdict", "watch",
                             "finance_symbol"})


class ConfigError(Exception):
    """Raised when agent.toml is missing, malformed, or internally inconsistent."""


@dataclass(frozen=True)
class ResolvedVerdict:
    """One config section resolved for one instrument, overrides already applied.

    Used for both `[verdict]` (holdings: SELL/BUY vs average cost) and
    `[monitor.watch]` (watchlist: price moves vs a baseline price).
    `section` names which one, so a missing-key error points at the right table.
    """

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

        # Only *credentials* live in the git-ignored secrets.toml — never
        # behavioural flags. Its [secrets] table is read by name via
        # Config.secret(); every enable/disable switch stays in agent.toml.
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

        # The monitor bot's two rules are independently switchable, so each needs
        # its own gate present — an absent one would otherwise read as "off" and
        # silently stop alerting.
        for table, required in (("pnl", {"enabled"}), ("watch", REQUIRED_WATCH_KEYS)):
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
        """A credential from the git-ignored config/secrets.toml [secrets] table.

        Only credentials belong here — never behavioural flags. Missing is not an
        error (the channel that needs it decides how to degrade); it returns the
        default so an unconfigured relay simply stays silent.
        """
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
        """Resolve [monitor.watch] for one watchlist name.

        Same shape as `verdict()` — globals then per-instrument overrides — so a
        volatile name can carry its own band (`watch.up_pct = 12.0` inside its
        `[[instrument]]` block). `mute = true` is shared between the two rules:
        muting an instrument silences it whether it is held or merely watched.
        """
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
        """Where local state lives.

        Overridable via SC_AGENT_DATA_DIR so tests never touch the real
        ledger. They did once, and the result was a lot ledger holding a
        mixture of fixture instruments and genuinely-held ones — wrong in a way
        that looked plausible on screen.
        """
        override = os.environ.get(DATA_DIR_ENV)
        return Path(override) if override else PROJECT_ROOT / "data"

    @property
    def cache_dir(self) -> Path:
        """Where resolved-but-reusable lookups live: logos, finance-symbol
        search results — data fetched from a third party that costs a network
        call to redo, but carries no account information. Kept separate from
        `data_dir` (which holds account state) so it's obvious at a glance
        which directory is safe to delete without losing anything about the
        real portfolio. Overridable via SC_AGENT_CACHE_DIR for the same
        test-isolation reason as SC_AGENT_DATA_DIR.
        """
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
