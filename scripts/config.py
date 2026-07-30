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

PROJECT_ROOT = Path(__file__).resolve().parent.parent
DEFAULT_CONFIG_PATH = PROJECT_ROOT / "config" / "agent.toml"
DATA_DIR_ENV = "SC_AGENT_DATA_DIR"

# Rule names the engine actually implements. A rule in the TOML that is not
# listed here is a typo, not a feature — and typos that silently do nothing are
# how a stop-loss quietly stops working.
IMPLEMENTED_RULES = frozenset({
    "lot_gain", "lot_loss", "lot_milestone",
    "take_profit", "stop_loss", "move", "drawdown", "sma_cross",
    "concentration", "cash_drag",
})

REQUIRED_SECTIONS = frozenset({
    "agent", "safety", "cli", "market_hours", "monitor", "lots", "rules",
    "activity", "report",
})

# Keys every enabled rule must carry, whatever else it defines.
REQUIRED_RULE_KEYS = frozenset({"enabled", "action", "cooldown_hours"})

VALID_ACTIONS = frozenset({"BUY", "SELL", "TRIM", "WATCH", "INFO"})


class ConfigError(Exception):
    """Raised when agent.toml is missing, malformed, or internally inconsistent."""


@dataclass(frozen=True)
class ResolvedRule:
    """A rule's settings for one specific instrument, overrides already applied."""

    name: str
    isin: str | None
    values: dict[str, Any]
    suppressed: bool
    suppressed_reason: str | None

    @property
    def enabled(self) -> bool:
        return bool(self.values.get("enabled")) and not self.suppressed

    @property
    def action(self) -> str:
        return self.values["action"]

    @property
    def cooldown_hours(self) -> float:
        return float(self.values["cooldown_hours"])

    def get(self, key: str) -> Any:
        """Fetch a rule setting. Missing keys are an error, never a default."""
        if key not in self.values:
            raise ConfigError(
                f"[rules.{self.name}] has no '{key}'. Add it to config/agent.toml "
                f"— thresholds are never defaulted in code."
            )
        return self.values[key]

    def get_optional(self, key: str) -> Any | None:
        """For genuinely optional settings (e.g. min_abs_gain). None means 'not set'."""
        return self.values.get(key)


class Config:
    def __init__(self, raw: dict[str, Any], path: Path):
        self._raw = raw
        self.path = path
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
        return cls(raw, p)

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

        rules = self._raw["rules"]
        unknown = set(rules) - IMPLEMENTED_RULES
        if unknown:
            raise ConfigError(
                f"[rules.*] contains rule(s) the engine does not implement: "
                f"{', '.join(sorted(unknown))}. Known rules: "
                f"{', '.join(sorted(IMPLEMENTED_RULES))}"
            )

        for name, body in rules.items():
            gaps = REQUIRED_RULE_KEYS - set(body)
            if gaps:
                raise ConfigError(
                    f"[rules.{name}] is missing: {', '.join(sorted(gaps))}"
                )
            if body["action"] not in VALID_ACTIONS:
                raise ConfigError(
                    f"[rules.{name}].action = {body['action']!r} is not one of "
                    f"{', '.join(sorted(VALID_ACTIONS))}"
                )

        for isin, entry in self._instruments.items():
            for key, value in entry.items():
                if key in {"isin", "name", "note", "suppress_rules"}:
                    continue
                if key not in IMPLEMENTED_RULES:
                    raise ConfigError(
                        f"[[instrument]] {isin} overrides unknown rule {key!r}."
                    )
                if not isinstance(value, dict):
                    raise ConfigError(
                        f"[[instrument]] {isin} override for {key!r} must be a table, "
                        f"e.g. `{key}.threshold_pct = 10.0`"
                    )
            for muted in entry.get("suppress_rules", []):
                if muted not in IMPLEMENTED_RULES:
                    raise ConfigError(
                        f"[[instrument]] {isin} suppresses unknown rule {muted!r}."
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

    def section(self, name: str) -> dict[str, Any]:
        value = self.get(name)
        if not isinstance(value, dict):
            raise ConfigError(f"`{name}` is not a section in {self.path}.")
        return value

    def instrument(self, isin: str) -> dict[str, Any]:
        return self._instruments.get(isin, {})

    def instrument_note(self, isin: str) -> str | None:
        return self._instruments.get(isin, {}).get("note")

    def rule(self, name: str, isin: str | None = None) -> ResolvedRule:
        """Resolve a rule for an instrument: globals, then per-instrument overrides."""
        if name not in IMPLEMENTED_RULES:
            raise ConfigError(f"Unknown rule {name!r}.")
        rules = self._raw["rules"]
        if name not in rules:
            raise ConfigError(
                f"[rules.{name}] is not configured in {self.path}. Add it, or the "
                f"engine cannot know what you consider significant."
            )

        values = dict(rules[name])
        suppressed = False
        reason: str | None = None

        if isin:
            entry = self._instruments.get(isin, {})
            if name in entry.get("suppress_rules", []):
                suppressed = True
                reason = entry.get("note") or f"suppressed for {isin} in agent.toml"
            values.update(entry.get(name, {}))

        return ResolvedRule(
            name=name, isin=isin, values=values,
            suppressed=suppressed, suppressed_reason=reason,
        )

    def enabled_rules(self, isin: str | None = None) -> list[ResolvedRule]:
        """Every configured rule, resolved for this instrument, enabled ones only."""
        resolved = (self.rule(n, isin) for n in self._raw["rules"])
        return [r for r in resolved if r.enabled]

    def all_rules(self, isin: str | None = None) -> list[ResolvedRule]:
        """Every configured rule including suppressed/disabled — for `why`."""
        return [self.rule(n, isin) for n in self._raw["rules"]]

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

    def path_for(self, dotted: str) -> Path:
        """Resolve a configured relative path against the project root."""
        return PROJECT_ROOT / self.get(dotted)


_cached: Config | None = None


def load(path: Path | str | None = None, *, reload: bool = False) -> Config:
    global _cached
    if _cached is None or reload or path is not None:
        _cached = Config.load(path)
    return _cached
