# Demo

What the agent looks like in use. **Everything here is derived from the shipped
fixture data (`tests/fixtures/`) and the frozen parity baselines
(`tests/baselines/`) — no image shows a real account.**

The report screenshots are real output: the server was started with
`agent.broker.fixtures=tests/fixtures` and the reports built through the actual
MCP tools. The phone, watch and desktop images are mockups of the delivery
surfaces, using the exact message texts the parity baselines pin — the words are
real, the device frames are illustrations, rendered from the design canvas that
now sources them (re-alerts read `+14.0% ← +11.0%` with a `↑3.0` delta line, and
ATH/ATL mark the price line, matching what the bot actually sends). The earnings
digest is on the same canvas since 26.08, its cards worded exactly as
`EarningsTextParityTest` pins them; the same pass fixed the macOS and Watch
boards, which had been cropped on the right by a content-box sizing slip.

## Alerts

| | |
| --- | --- |
| ![Telegram alerts](telegram-alerts.png) | **Telegram alerts** (`telegram-alerts.png`). A SELL past its take-profit line, a SELL re-alert with the movement since the last alert and an all-time-high flag, a BUY past its dip line, a first alert landing on a running high, a watchlist move, and a late-day re-alert of a retreating gain that still names the reading it alerted at before (`+9.5% ← +14.0%`, `↓4.5`). Telegram messages are redacted by design: percentage, price and threshold — never share counts or amounts. |
| ![macOS notifications](macos-notifications.png) | **macOS notifications** (`macos-notifications.png`). The desktop banner is the unredacted counterpart — it never leaves the machine, so it carries the share count, cost basis and euro amount. |
| ![Apple Watch](apple-watch-notification.png) | **Apple Watch** (`apple-watch-notification.png`). The Telegram alert as it arrives on a wrist — nothing extra to configure, it is the same bot chat mirrored by the Watch. A first alert beside a re-alert at a running high naming its previous reading, so the wrist shows the same states as the phone. |

## Chat

![Telegram chat](telegram-chat.png)

**Two-way chat** (`telegram-chat.png`). Ask a question, get an answer. Every
figure comes from the server's tools, never from the model's memory, and a muted
holding is reported as muted, distinguishable from calm. Replies no longer carry a
mode header (`agent.chat.header` is off — it repeated on every message); briefs,
alerts and report files carry the checked mode themselves.

## Earnings digest

![Earnings digest](earnings-digest.png)

**Scheduled earnings digest** (`earnings-digest.png`). Who reports today, pushed
at the configured slots: pending reporters with the last close move, held names
flagged `❗HOLDING`, and reported ones with EPS estimate against actual.

## Reports

| | |
| --- | --- |
| ![Portfolio brief](report-portfolio-brief.png) | **Portfolio brief** (`report-portfolio-brief.png`). Built by `build_portfolio_report`: totals, every holding with its verdict and the arithmetic behind it, and the watchlist. The session badge on top is checked, not assumed. |
| ![Realized P&L](report-realized-pnl.png) | **Realized P&L** (`report-realized-pnl.png`). Built by `build_pnl_report` from the broker's own transaction history — FIFO, each sale paired against the oldest still-open buys. |
| ![Market report](report-market-daily.png) | **Daily market report** (`report-market-daily.png`). Built by `build_market_report`; the host researches, the server renders — it cannot invent a headline. |
| ![Archive](report-archive-index.png) | **Report archive** (`report-archive-index.png`). Every report written so far, browsable; the same list `list_reports` answers as data. |

## Editing the mockups

The device mockups are artboards on the "Agent Delivery Surfaces" design canvas,
and each PNG here is a 2x headless-Chrome capture of one artboard at exactly the
frame size the canvas gives it:

```bash
chrome --headless --hide-scrollbars --force-device-scale-factor=2 \
  --window-size=<frame-w>,<frame-h> --screenshot=out.png "file://$PWD/<Artboard>.dc.html"
```

Rules, each learned by getting it wrong once:

- The artboard root sizes `border-box`, with an explicit width and height equal to
  both the canvas frame and the capture window. A content-box root grows past the
  frame by its own padding and the capture cuts it off on the right — that is
  exactly how the 25.08 macOS and Watch images lost their right edge.
- An alert state added to one surface goes to every surface that shows alerts —
  the Telegram list, the macOS banners and the Watch. They tell one story; the
  Watch missing the running-high re-alert had to be pointed out rather than caught.
- Every word comes from a parity baseline or the real formatter
  (`tests/baselines/alerts`, `AlertTextService`, the earnings cards as
  `EarningsTextParityTest` pins them), and numbers come from `tests/fixtures`
  where one fits. Nothing on a mockup is free-hand copy.
- No fake device chrome: no painted status bar or keyboard. The real ones render
  on top of a notification, so a painted one doubles up — the pre-26.08 earnings
  digest had one.

## Reproducing the report screenshots

```bash
./mvnw package -DskipTests
docker run -d --rm -p 27017:27017 --name demo-mongo mongo:7.0.28
java -jar target/agent-server-0.0.1-SNAPSHOT.jar \
  --spring.profiles.active=dev \
  --agent.broker.fixtures=tests/fixtures \
  --agent.monitor.enabled=false \
  --agent.security.token=any-32-character-demo-token-here-x \
  --server.port=8899
```

A profile is required (a launch naming none resolves no `MONGO_URI` and stops), and the
`dev` profile expects the local MongoDB above; the fixture guard rewrites the database to
`agent-scalable-fixtures`, so a demo run cannot touch live state even against a real URI.
The screenshots themselves are headless-browser captures at 2x:

```bash
google-chrome --headless=new --hide-scrollbars --force-device-scale-factor=2 \
  --window-size=1280,<page-height> --screenshot=out.png "file://$PWD/output.offline/<report>.html"
```

The 1D/7D change columns show dashes on a fresh fixture run — the price store fills from
observation, and a throwaway database has observed nothing. That is the honest render, not
an omission.

Then call `build_portfolio_report`, `build_pnl_report` and `build_market_report`
through any MCP client. With fixtures set, no `sc` process is ever created and
reports land in an `.offline` directory beside the configured output, so a demo
run can never touch the live archive.
