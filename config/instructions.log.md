# Instruction log

Every change applied via `/instruct`, dated. This is what lets a brief explain *why*
a signal's behaviour changed — "threshold changed 30.07 per your instruction" — rather
than leaving you to wonder why something stopped alerting.

Format:

```
YYYY-MM-DD · <what changed> · "<what you said>" · affects: <scope>
```

---

2026-07-30 · agent created · initial thresholds from `config/agent.toml` defaults · affects: all instruments
2026-07-30 · rules.lot_gain.threshold_pct 20.0 → 10.0, rules.take_profit.threshold_pct 25.0 → 10.0 · "reduce take profit to ten percent" · affects: all instruments
2026-07-30 · rules.stop_loss / rules.lot_loss confirmed at −15.0, unchanged · "stop loss to fifteen percent" · affects: all instruments
2026-08-06 · monitor.watch.down_pct 5.0 → 3.0 (up_pct confirmed at 5.0, unchanged) · "Update watch up and down pct to 5 and 3" · affects: all watchlist names
2026-08-11 · instruments IE000IVNQZ81 (TE Connectivity) muted: true · "mute TE Connectivity — no alerts" · affects: that watchlist name only
