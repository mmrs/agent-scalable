# Limitations

This document is an honest account of what the agent does not do, what it cannot
do, and where its output should be treated with caution.

---

## Broker dependency

**Only works with Scalable Capital via the official `sc` CLI.** The agent has no
abstraction layer for other brokers. Adapting it to another platform would require
reimplementing `scripts/broker/sc_client.py` and `scripts/broker/normalize.py` for that broker's
API shape.

The `sc` CLI is not available on Windows natively. macOS and Linux are the
supported platforms; Windows users can run the agent under WSL (Windows
Subsystem for Linux), which is the recommended path.

The keychain session that `sc login` creates is **machine-bound**. You cannot run
the agent in a cloud environment or on a remote server against a local account —
the broker rejects authentication from unrecognised machines.

---

## Average cost is the broker's figure

The verdict is computed from the blended average cost that Scalable Capital's
`holdings` API reports. This number:

- Reflects the broker's own cost-basis calculation, which may use different
  rounding or lot-matching conventions than you expect
- Is not independently verified by this agent
- May differ from German tax cost basis (Anschaffungskosten) in specific edge
  cases involving corporate actions, rights issues, or transfers

If the broker's average cost is wrong, the verdict will be wrong. Use `./sc-agent why`
to see the exact numbers being used.

---

## Verdict model is simple thresholds

The verdicts are purely mechanical:

```
profit ≥ sell_profit_pct  → SELL
loss   ≤ buy_dip_pct       → BUY
otherwise                  → HOLD
```

The agent does not consider:
- Fundamental valuation (P/E, EV/EBITDA, growth rates)
- Technical indicators (RSI, moving averages, volume)
- Sector exposure or portfolio concentration
- Tax implications of selling (Vorabpauschale, Verlustverrechnungstopf)
- Macro or market conditions
- Your investment horizon or risk tolerance

A SELL verdict means the holding has risen past your configured threshold. It does
not mean you should sell.

---

## Realized P/L is not a tax statement

The `./sc-agent report pnl` report computes FIFO realized gains from the broker's
transaction history. This figure:

- Is not your taxable gain under German law (Abgeltungsteuer applies different
  rules: Vorabpauschale, Teilfreistellung for funds, the loss segregation pots)
- Does not account for withholding taxes already deducted at source
- May differ from the annual tax statement (`Jahreskontoauszug`) your broker provides

Use the pnl report to understand your trading activity; use your broker's official
tax documents for any tax filing.

---

## No price data

The agent uses only the current quote the broker returns at the time of each
monitor cycle. It does not:

- Store a price history
- Track intraday highs and lows
- Know what price the holding opened at today

Day change figures come directly from the broker's `holdings` response. If the broker
returns no day change for a holding, the agent reports none — it does not estimate.

---

## Market hours are time-based

The monitor skips cycles outside `[market_hours]`. This is a simple clock check in
the Berlin timezone. It does not:

- Know about public holidays (the agent still runs on German public holidays if they
  fall on a weekday)
- Detect early market closes or halts
- Distinguish pre-market from regular session

---

## Alerts are best-effort

- **macOS banners** can be suppressed by Do Not Disturb, notification settings, or
  Focus mode. The agent has no way to confirm delivery.
- **Telegram** delivery depends on Telegram's infrastructure. The agent logs an error
  if the API call fails, but cannot retry delivery once it has moved on.
- **Deduplication** is in-memory within a monitor cycle. If the agent restarts, the
  dedup state resets and the same alert may fire again.

---

## No multi-currency support

All monetary values are reported in the single `base_currency` configured in
`config/agent.toml`. Holdings denominated in a different currency are shown in
whatever currency the broker returns — no conversion is performed.

---

## No native Windows support

The `sc` CLI is not available for Windows natively, and native Windows has no
`cron` or POSIX process model for the resident bot to use. Windows users should
run the agent under **WSL** (Windows Subsystem for Linux) — `cron` and the full
scheduling path work normally inside WSL, the same as on macOS or native Linux.
The agent is not tested on native Windows outside of WSL.
