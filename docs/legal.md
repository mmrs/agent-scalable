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

This software runs **entirely on your local machine**. It does not:

- Transmit portfolio data, holdings, or balances to any remote server
- Store any data outside your local filesystem (`data/` and `output/` directories)
- Collect or report usage statistics

The only external communication is:

- **Scalable Capital CLI**: read-only calls to the `sc` binary on your machine, which
  in turn contacts Scalable Capital's API. This communication is governed by
  Scalable Capital's privacy policy and terms of service.
- **Telegram** (optional): if you enable the Telegram channel, alert messages are
  sent to Telegram's servers. Those messages contain only the company name, action
  (SELL/BUY), and percentage reading — never euro amounts, share counts, or account
  identifiers. Telegram's privacy policy governs that data.
- **Logo CDN** (optional): if `logos_enabled = true` in ``application.yaml``, logos
  are fetched by ISIN from `assets.parqet.com` and cached locally. Only ISINs are
  transmitted — no account data.

---

## License

This software is released under a [Personal Use License](../LICENSE). You may use,
view, and modify it for personal, non-commercial purposes only. Redistribution in
any form and any commercial use are prohibited without the copyright holder's
prior written permission.
