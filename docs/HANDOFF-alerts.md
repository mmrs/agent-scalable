# Handoff — Alert System Rework (Scalable Portfolio Monitoring Agent)

Project: `~/workspace/agent-scalable`
Branch: `main` · Status: implemented + all 143 tests passing · **staged, NOT committed**
End-to-end WhatsApp delivery confirmed working (user received a live message).

## Hard rules (from CLAUDE.md — never violate)
1. **Never place/cancel/modify an order** (`sc broker trade`). Monitor only. Enforced by `.claude/hooks/block-trading.py`.
2. **Never log in** (`sc login`, `sc installation-code`). Auth is the user's supervised action. Print the command, stop.
3. **Never invent a number.** Every figure shown comes from `scripts/`. If data is missing, say so.
4. **Never edit** `[safety]` in `config/agent.toml`, `.claude/settings.json`, or `CLAUDE.md`.
5. **No AI attribution** in commits/PRs/code/comments. Write as the user.
6. **Never commit/push without explicit per-commit confirmation.**
7. No unnecessary comments — only explain non-obvious *why*.
8. `config/agent.toml` is the single source of truth for every tunable. `tests/test_config.py` forbids hardcoded thresholds in `scripts/`.

## What was just built
Reworked notifications into a **channel seam**: an alert is a payload; delivery is a pluggable channel. Fixes the old bug where clicking a macOS banner opened Script Editor (root cause: `osascript display notification` attribution).

### Files changed / added
- **NEW `scripts/alerts.py`** — `Alert` (with `from_signal`/`from_trade`, `local_text()`, `whatsapp_text()`), `Channel` base, `MacChannel`, `WhatsAppChannel`, `dispatch()`, `CHANNELS` map.
- **`scripts/monitor.py`** — removed `notify()` + inline osascript loop; now builds `Alert`s from `sig.rank(sig.collapse(emitted, cur))` + trades and calls `alerts_mod.dispatch(payloads, cfg, offline=client.offline)`. Removed now-unused `import subprocess`.
- **`scripts/config.py`** — credentials now live in a **git-ignored `config/secrets.toml`** `[secrets]` table, read by name via `Config.secret(name, default="")`. Loaded separately from the behavioural tree — **never merged**. Behavioural flags stay in `agent.toml`; only credentials go in secrets. Missing secret ≠ error (returns default so an unconfigured relay stays silent).
- **`scripts/state.py`** — `should_emit()` gained a directional re-alert floor: params `refire_up_pct`, `refire_down_pct`, `direction`. Applied on **every** re-fire path incl. post-cooldown. Logic order: (1) `previous is None`→fire; (2) compute `moved` (= `value-previous.value` for direction "above", negated for "below"); if it clears **neither** floor→suppress "unchanged" even if cooldown elapsed; (3) cooldown elapsed→fire; (4) `escalate_pct` met→fire; (5) cooling down. Both refire params optional (None = old behavior).
- **`scripts/signals.py`** — `apply_cooldowns()` passes `rule.get_optional("refire_up_pct")`, `("refire_down_pct")`, and `signal.direction` into `should_emit`.
- **`config/agent.toml`** — retired `[monitor] notify`; added `[alerts]` (with `enabled`, `kinds` list), `[alerts.macos]` (`enabled`, `sender`, `open_target`, `prefer_terminal_notifier`), `[alerts.whatsapp]` (`enabled`, `timeout_seconds` — **no credentials here**). Added `refire_up_pct=1.0` / `refire_down_pct=0.5` to rules `lot_gain`, `take_profit`, `move`, `drawdown`. Updated rules header comment.
- **NEW `config/secrets.toml.example`** — template documenting the CallMeBot opt-in handshake and the `[secrets]` keys `CALLMEBOT_WHATSAPP_NO` / `CALLMEBOT_API_KEY`. The real `config/secrets.toml` is git-ignored (verified: `git check-ignore` matches, `git ls-files` empty) and holds the user's live phone/apikey.
- **NEW `tests/test_alerts.py`** — payload titling, held-vs-watchlist, channel selection (macOS-only/WhatsApp-only/both/neither/offline/kind-filter), one-channel-raising isolation, terminal-notifier fallback, WhatsApp URL encoding + creds-missing skip, per-channel dedup (`test_identical_rendered_alerts_are_sent_once`), and **privacy assertions** (no €/name/share leaks). `cfg_with()` sets credentials via `cfg._secrets`, not the raw config tree.
- **`tests/test_signals.py`** — replaced `test_cooldown_expiry_allows_refiring` with 4 boundary tests (movement needed to refire; unchanged stays quiet past cooldown; small pullback refires; tiny drift stays quiet).

### Design decisions (locked)
- **Three alert kinds, each its own banner**: `lot_gain` (FIFO lot), `take_profit` (per-holding profit), non-held `drawdown`/`move` (watchlist fall via `evidence["held"] is False`). No new rule was added — reuses existing rules.
- **Channels independent**: each table has its own `enabled`; `dispatch` asks every channel in `CHANNELS = {"macos": MacChannel, "whatsapp": WhatsAppChannel}`. One, both, or neither. Neither → still writes markdown log via `append_alerts()`. One channel failing never blocks another or the cycle.
- **Per-channel dedup**: `dispatch` collapses on `channel.dedup_key(alert)`, so two distinct signals on the same instrument that redact to the same line (e.g. `lot_gain` and `take_profit` both → `SELL AAPL +11%`) deliver once per channel. MacChannel keys on `title\nbody`; WhatsAppChannel keys on `whatsapp_text()`. (This fixed a real bug: one WhatsApp message showed two identical lines.)
- **Privacy (hardcoded, no config flag)**: `whatsapp_text()` = ticker + percent only (e.g. `SELL AAPL +11% (target 10%)`), masks to "a holding"/"a watchlist name" when ticker missing. CallMeBot is a third-party relay, so NO euro amounts, share counts, cost/value, or full names. `local_text()` keeps full detail (on-device only).
- **WhatsApp** via CallMeBot: `GET https://api.callmebot.com/whatsapp.php?phone=&text=&apikey=`. Credentials read via `cfg.secret("CALLMEBOT_WHATSAPP_NO")` / `cfg.secret("CALLMEBOT_API_KEY")` from git-ignored `config/secrets.toml`. Hermetic offline (skipped when `offline=True`, like `logos.py`). Skips + warns if creds missing. **Requires a one-time opt-in** ("I allow callmebot to send me messages" from the receiving number) before the apikey works — this is done; live delivery confirmed.
- **MacChannel** uses `terminal-notifier` when on PATH (`-title/-message/-group/-sender/-open file://<link>`); link = today's `output/alerts/YYYY-MM-DD.md`. Falls back to `osascript` if absent.

## Verify
```bash
cd tests && python3 -m unittest discover .        # 143 tests, all green
./sc-agent --offline monitor --force              # run twice: 2nd says "nothing new" (delta gate)
```

## Open items / not done
- **Staged, not committed** — 10 alert files staged (`scripts/alerts.py`, `config.py`, `monitor.py`, `state.py`, `signals.py`, `config/agent.toml`, `config/secrets.toml.example`, `tests/test_alerts.py`, `tests/test_signals.py`, `docs/HANDOFF-alerts.md`). Other unstaged changes in the tree (logos.py, scheduler.py, normalize.py, render_report.py, templates, sc-agent, README) belong to **other threads** — keep them out of this commit. Await explicit per-commit confirmation. Proposed message: `Add channel-routable alerts with WhatsApp relay and re-alert gate`.
- Clickable banner needs `brew install terminal-notifier` (user action).
- Project lives in `~/Documents`, so **launchd**-triggered monitor runs hit the macOS TCC permission wall (`Operation not permitted`, exit 512). Unrelated to this change. Options: grant Full Disk Access to the launchd-invoked binary, or move the project out of `~/Documents`, or run cycles directly. User has not asked to fix this.
- `Transaction` has no `ticker` field, so trade alerts pass `ticker=None` (masked in WhatsApp). Fine as-is.

## Key references
- `scripts/config.py`: `Config.get("a.b.c")` (nested, raises on missing); `Config.secret(name, default="")` reads git-ignored `config/secrets.toml` `[secrets]` (never merged into behavioural tree); `ResolvedRule.get_optional(key)` → None if absent; `cfg.rule(name, isin)` resolves globals + per-instrument overrides.
- `scripts/signals.py`: `Signal` dataclass has `direction` ("above"/"below"), `evidence` dict with `held`, `state_key()`, `value`, `threshold`, `ticker`.
- `tests/helpers.py`: `config()` loads shipped agent.toml; `config(tmp, extra)` appends TOML (can't redeclare a table — mutate `cfg._raw` instead, see `cfg_with()` in test_alerts.py).
