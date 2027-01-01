# Legal & Disclaimer

## Not investment advice

This software produces mechanical threshold verdicts based on the percentage difference
between a holding's blended average cost and its current market price. It does not
constitute investment advice, financial advice, trading advice, or any other kind of
financial recommendation.

The verdicts — SELL, BUY, HOLD — are outputs of a simple rule engine. They reflect
only that a configurable numeric threshold has been crossed. They do not account for
your personal financial situation, investment objectives, tax position, risk tolerance,
or any other factor relevant to an investment decision.

**Do not make financial decisions based solely on the output of this software.** Consult
a qualified financial adviser before acting on any information this tool provides.

---

## No affiliation with Scalable Capital

This project is **not affiliated with, endorsed by, or supported by Scalable Capital
GmbH** in any way. It is an independent, community-developed tool that uses the
publicly available Scalable Capital CLI.

Scalable Capital, the Scalable Capital logo, and related marks are trademarks of
Scalable Capital GmbH. This project uses the name solely to describe compatibility.

---

## Company names and logos

Company names and logos shown by the console, the reports and the screenshots in this repository
are trademarks of their respective owners, used only to identify the instruments. No affiliation
with or endorsement by those companies is implied. Logos from [Parqet](https://parqet.com).

---

## Use at your own risk

This software is provided "as is", without warranty of any kind, express or implied.
The authors make no representations or warranties regarding:

- The accuracy, completeness, or timeliness of broker data read through the `sc` CLI
- The correctness of any verdict, percentage figure, or P/L calculation
- The reliability of alert delivery via macOS notifications or Telegram
- The suitability of the software for any particular purpose

In no event shall the authors be liable for any financial loss, missed opportunity,
incorrect trade decision, data loss, or any other damage arising from the use of
this software.

---

## Data and privacy

This software runs on your own machine, but it does **not** keep all of its data
there. It requires a MongoDB database — in production a hosted one (MongoDB Atlas;
`ProdDatabaseGuard` refuses a localhost URI on the prod profile) — which holds
per-ISIN profit-and-loss readings, the trade history behind realized P/L, and the
full chat transcript. See [Privacy](privacy.md) for the complete table of what is
stored where and for how long. The software does not collect or report usage
statistics to the authors.

The external communication is:

- **MongoDB** (required): alert state, the cycle clock, usage tallies, the alert
  journal and the chat transcript are written to the configured database — hosted,
  in production. Your database provider's terms govern that data.
- **Scalable Capital CLI**: read-only calls to the `sc` binary on your machine, which
  in turn contacts Scalable Capital's API. This communication is governed by
  Scalable Capital's privacy policy and terms of service.
- **Telegram** (optional): if you enable the Telegram channel, alert messages are
  sent to Telegram's servers. An alert carries the company name, action (SELL/BUY), market
  price, percentage and threshold — never a position's value, a share count or an account
  identifier. The P/L notice after the close carries the day's realized amount unless
  `agent.pnl-notice.amounts` is false, and a chat reply carries whatever you asked for.
  Telegram's privacy policy governs that data.
- **Anthropic or Google** (optional): each chat question, and the portfolio data the tools return
  while answering it, goes to the company behind the chosen provider: Anthropic for `claude`,
  Google for `antigravity`. The scheduled briefs send it the names held and watched, without
  amounts. See [Privacy](privacy.md).
- **Finnhub** (optional): earnings dates are looked up by ticker symbol. Only symbols are
  transmitted.
- **Browser push services** (optional): a notification is encrypted to the browser that asked for
  it, so the service that relays it cannot read it.
- **The console's own path** (optional): Tailscale Funnel relays it, Gmail carries sign-in codes
  where a sender is configured, and Google Fonts serves its typeface.
- **Logo CDN** (optional): unless `agent.reports.logos-enabled` is set to false in
  the `settings` collection, logos are fetched by ISIN from `assets.parqet.com` and cached
  locally. Only ISINs are transmitted — no account data.

---

## License

This software is released under a [Personal Use License](../LICENSE). You may use, view
and modify it for personal, non-commercial purposes only. Redistribution in any form and any
commercial use are prohibited without the copyright holder's prior written permission; forking
it on GitHub and proposing changes back as a pull request are the two exceptions.
