# Demo

![The agent in use](showcase.gif)

What the agent looks like in use. **No image shows a real account.** The reports come from
`demo/fixtures/`, a simulated account; the mockups from the shipped fixture data
(`tests/fixtures/`) and the frozen parity baselines (`tests/baselines/`).

The report screenshots are real output: the server was started with
`agent.broker.fixtures=demo/fixtures` and the reports built through the actual MCP tools.
`demo/fixtures/` is written by `demo/fixtures/generate.py` — almost four years of a seeded,
simulated account: monthly deposits and an ETF savings plan, a few hundred buys and sells, sales
taxed on their gain, dividends, interest and the odd withdrawal, with holdings, cash and the
account total all derived from that one history so they agree. It exists so the pages look like
an account in use; `tests/fixtures/` stays small because the suite pins its every figure. The phone, watch and desktop images are mockups of the delivery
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
| ![Telegram alerts](agent/telegram-alerts.png) | **Telegram alerts** (`telegram-alerts.png`). A SELL past its take-profit line, a SELL re-alert with the movement since the last alert and an all-time-high flag, a BUY past its dip line, a first alert landing on a running high, a watchlist move, and a late-day re-alert of a retreating gain that still names the reading it alerted at before (`+9.5% ← +14.0%`, `↓4.5`). Telegram messages are redacted by design: percentage, price and threshold — never share counts or amounts. |
| ![macOS notifications](agent/macos-notifications.png) | **macOS notifications** (`macos-notifications.png`). The desktop banner is the unredacted counterpart — it never leaves the machine, so it carries the share count, cost basis and euro amount. |
| ![Apple Watch](agent/apple-watch-notification.png) | **Apple Watch** (`apple-watch-notification.png`). The Telegram alert as it arrives on a wrist — nothing extra to configure, it is the same bot chat mirrored by the Watch. A first alert beside a re-alert at a running high naming its previous reading, so the wrist shows the same states as the phone. |

## Chat

![Telegram chat](agent/telegram-chat.png)

**Two-way chat** (`telegram-chat.png`). Ask a question, get an answer. Every
figure comes from the server's tools, never from the model's memory, and a muted
holding is reported as muted, distinguishable from calm. Every reply opens with the
header block the bot builds (`agent.chat.header` is on). It shows the checked session
mode, the agent mode, and the model and provider that actually answered, because `/use`
can change them. A fixture run adds the `🧪 Data: fixtures — not live` line.

## Earnings digest

![Earnings digest](agent/earnings-digest.png)

**Scheduled earnings digest** (`earnings-digest.png`). Who reports today, pushed
at the configured slots: pending reporters with the last close move, held names
flagged `❗HOLDING`, and reported ones with EPS estimate against actual.

## Reminders

![Reminders](agent/reminders.png)

**Reminder cards** (`reminders.png`). Things you asked to be told, in your own
words — the note comes back verbatim, attributed to the day you wrote it, with a
price snapshot from the store (named as observed, never implied to be live). The
card admits its own standing: the second one's reporting date moved and it says
from where; a late card and the last of a series say so too. Reminders reach
Telegram only — `telegram-kinds` carries `REMINDER`, the desktop banner list does
not. Both cards read exactly as `ReminderCardTest` pins them.

## Reports

Each image shows one report twice, side by side: the desktop page at 1280 px on the left and
the same file on a 390 px phone on the right, both full length. They are one file each, so
what a phone shows is what Telegram's viewer and a mail attachment show too.

| | |
| --- | --- |
| ![Portfolio brief](reports/report-portfolio-brief.png) | **Portfolio brief** (`report-portfolio-brief.png`). Built by `report_portfolio`: totals, every holding with its verdict and the arithmetic behind it, and the watchlist. The session badge on top is checked, not assumed. |
| ![Realized P&L](reports/report-realized-pnl.png) | **Realized P&L** (`report-realized-pnl.png`). Built by `report_pnl` from the broker's own transaction history — FIFO, each sale paired against the oldest still-open buys. |
| ![Trading volume](reports/report-trading-volume.png) | **Trading volume** (`report-trading-volume.png`). Built by `report_volume`: money in and out per day, week, month and year, from the same trade history, led by an Overall card for the whole history. A buy is money going in, not a loss, so it is not coloured as one. |
| ![Cash flow](reports/report-cash-flow.png) | **Cash flow** (`report-cash-flow.png`). Money paid in and taken out per day, week, month and year, as the broker labelled each movement, led by Overall. Every period carries its cumulative net, charted in its own panel above the period's flows. A confirmed but unsettled deposit shows on its own "all statuses" line. It has no tool: the schedule writes it, so this one was rendered from the fixture run's cash store. |
| ![Projection](reports/report-projection.png) | **Projection** (`report-projection.png`). Built by `report_projection`: lifetime P/L split into its parts, the money-weighted return over the whole cash history, and where the total goes at that rate and at zero. An extrapolation, and it says so. Needs `portfolio_backfill_cash` first on a fresh database. |
| ![Market report](reports/report-market-daily.png) | **Daily market report** (`report-market-daily.png`). Built by `report_market`; the host researches, the server renders — it cannot invent a headline. These figures are the 16 October 2026 closes, sourced on the page, and the stale-close notice says so. |
| ![Archive](reports/report-archive-index.png) | **Report archive** (`report-archive-index.png`). Every report written so far, browsable; the same list `report_list` answers as data. The newest of each kind on top — P&L, market, brief, projection, cash flow, volume, alert journal — then a filter, the kind chips and the list. Each kind lives in its own folder under `output/`; the index sits at the root. |

All of them carry one colour theme and, since 17.10.2026, the agent's logo in place of the old
"PA" mark (drawn as SVG from `demo/assets/logo.jpg`, so each report stays a single file). The alert
journal has no capture here. It is written on a schedule rather than by a tool, and a fixture
run would need a monitor cycle to give it anything to show.

## Console

![The console](console.gif)

`console.gif` walks the console alone, reports read inside it, made by `tools/make_console_gif.py`.

The browser side of the agent: a small signed-in web app on its own port, installable on a
phone's home screen. Each image shows the desktop page at 1280 px beside the same page on a
390 px phone, captured from a fixture run of the real server (`demo/tools/`, recipe below).

| | |
| --- | --- |
| ![Sign in](console/console-login.png) | **Sign in** (`console-login.png`). No password: a six-digit code goes to Telegram, or by email when a sender is configured, for the one address allowed. |
| ![The menu](console/console-drawer.png) | **The menu** (`console-drawer.png`). Every page in one drawer: Browse, Manage and System, the signed-in address and sign-out at its foot. |
| ![A report in the console](console/console-report-open.png) | **A report, inside the console** (`console-report-open.png`). Opened from the list, over it; back returns to the list where it was. |
| ![Reports](console/console-reports.png) | **Reports** (`console-reports.png`). The archive above, in the console's frame. A report opens over the index, so going back returns to the list where it was. |
| ![Holdings and watchlist](console/console-holdings.png) | **Holdings & Watchlist** (`console-holdings.png`). Every instrument with stored prices, tagged holding, watch or sold, searchable and starrable, refreshed every ten seconds. Stored figures only. |
| ![A holding's history](console/console-holdings-detail.png) | **A holding's history** (`console-holdings-detail.png`). One opens in a popup with its logo: the daily closes over a chosen range, a day's open, high, low and close, and its last and next report dates. |
| ![Transactions](console/console-transactions.png) | **Transactions** (`console-transactions.png`). Every stored deposit, withdrawal, dividend, interest and tax row, filtered by type, direction, name or ISIN, and dates. Stored figures only — the page never asks the broker. |
| ![Settings](console/console-settings.png) | **Settings** (`console-settings.png`). Every tunable, grouped. ⚡ live keys apply at once, the rest at the next start; each change waits for a code sent to Telegram, and **Restart the agent** applies the waiting ones. |
| ![Settings, dark](console/console-settings-dark.png) | **Dark mode** (`console-settings-dark.png`). Every page follows the system theme. |
| ![Health](console/console-health.png) | **Health** (`console-health.png`). Setup first — each optional part on or off and the secret that turns it on, never its value — then the process, host, database, settings sync, jobs and power, refreshed every second. |
| ![Session](console/console-session.png) | **Session** (`console-session.png`). The broker sign-in as last recorded: whether it declared read-only, its estimated end and reminder, and the read-only sign-in of `/login`, behind a Telegram code. A sign-in that is not read-only shows ⚠️ and is reported to Telegram once. |
| ![Jobs](console/console-jobs.png) | **Jobs** (`console-jobs.png`). Every scheduled job and scheduled report: its schedule, last runs with their warnings, and the next run. |
| ![Activity](console/console-activity.png) | **Activity** (`console-activity.png`). Sign-ins by device, settings changes, security events, the agent's own changes, and each start and stop. The events in this capture were seeded for the demo. |
| ![Profile](console/console-profile.png) | **Profile** (`console-profile.png`). Signed-in devices and signing out of one or all, and browser notifications — alerts that arrive with the console closed. Each subscribed browser has its own options: the kinds it takes, a test, a pause (here the Mac, paused for eight hours), and removing it; a Home Screen app is listed apart from its browser. |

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
docker run -d --rm -p 27017:27017 --name agent-dev-mongo mongo:7.0.28
java -jar target/agent-server-0.0.1-SNAPSHOT.jar \
  --spring.profiles.active=dev \
  --agent.broker.fixtures=demo/fixtures \
  --agent.monitor.enabled=false \
  --agent.chat.enabled=false \
  --TELEGRAM_BOT_TOKEN= --TELEGRAM_CHAT_ID= \
  --agent.security.token=any-32-character-demo-token-here-x \
  --server.port=8899
```

**Blank the Telegram credentials.** The `dev` profile imports `secret/dev.yaml`, which holds
the real bot token. A demo run without these flags polls that token beside production.
Telegram allows one poller per token, so production's chat logs a conflict until the demo
stops. That happened on 09.10.2026.

A profile is required (a launch naming none resolves no `MONGO_URI` and stops), and the
`dev` profile expects the local MongoDB above; the fixture guard rewrites the database to
`agent-scalable-fixtures`, so a demo run cannot touch live state even against a real URI.
The screenshots themselves are headless-browser captures at 2x:

```bash
google-chrome --headless=new --hide-scrollbars --force-device-scale-factor=2 \
  --window-size=1280,<page-height> --screenshot=desktop.png "file://$PWD/output/reports.offline/<Kind>/<report>.html"
google-chrome --headless=new --hide-scrollbars --force-device-scale-factor=2 \
  --window-size=390,<page-height> --screenshot=phone.png "file://$PWD/output/reports.offline/<Kind>/<report>.html"
```

Each pair is then laid side by side on a plain page — desktop left, phone right, both at their
CSS width — and that page captured once more at 2x. The page height is the document's own
`scrollHeight` at that width, read by loading the file once with a line of script that writes it
into the title.

**The "Report Browser" canvas comes first, then this folder.** The canvas is where the screens
are browsed and shared; the PNGs here are copied from the same captures once it is updated, so
the two never disagree — on 17.10.2026 the canvas was nearly deleted as unused, because this
recipe did not name it. For each artboard, capture its view at 2x: a phone's first screen at
390×844, a desktop page full length at 1280 wide, and dark mode at 1280×900 with
`--force-dark-mode --blink-settings=preferredColorScheme=0` (the login and the index in dark at
phone width). Upload the captures to the canvas as assets, point each artboard's `<img>` at its
new upload, set its frame to the capture's size, and add an artboard in each row for a report
kind that is new. Then lay the same desktop and phone captures side by side, as above, into
`reports/`.

The 1D/7D change columns show dashes on a fresh fixture run — the price store fills from
observation, and a throwaway database has observed nothing. That is the honest render, not
an omission.

The P&L's **Tax withheld** column is empty for a related reason, and also not an omission: fixture state is files only, by decision. A fixture run keeps no trade
cache — `TradeNormaliserService.fetch` and `cachedForLedger` both bypass it when the client
is offline, so trades derived from one recorded envelope never outlive the run — and
enrichment fills tax by writing that cache. The figures are in the fixtures regardless: every
settled sale has its own `broker-transaction-details-transaction-id-*.json`, including a
negative loss-pot refund. They are simply not read on this path.

The simulated account runs to 20 November 2026 (`END` in `generate.py`). The brief, P&L, volume,
projection, cash flow and archive index pictures and every console picture were recaptured on
03.12.2026 through the recipe below. The daily market report is still the October capture: it
carries researched, sourced figures a fixture run cannot make.

Run `python3 demo/fixtures/generate.py` if the fixtures need rebuilding (it is seeded, so the
same account comes out every time). Then call `portfolio_backfill_cash` and
`portfolio_backfill_income` first — without them the projection has no contribution, and the
P&L's income table and the projection's dividend line stay empty — and then `report_portfolio`,
`report_pnl`, `report_volume`, `report_market` and `report_projection` with no arguments (a
monthly contribution returns the figures without writing the file), through any MCP client. The
cash flow report has no tool: it is rendered by `CashFlowReportService` from the run's cash
store, as the schedule would.
With fixtures set, no `sc` process is ever created and reports land in an `.offline`
directory beside the configured output, so a demo run can never touch the live archive.

## Reproducing the console screenshots and the GIF

`demo/tools/` holds what made them. Start the fixture run above with a console address, which
the dev profile serves on port 7180:

```bash
java -jar target/agent-server-0.0.1-SNAPSHOT.jar --spring.profiles.active=dev \
  --agent.broker.fixtures=demo/fixtures --agent.monitor.enabled=false --agent.chat.enabled=false \
  --TELEGRAM_BOT_TOKEN= --TELEGRAM_CHAT_ID= --CONSOLE_EMAIL=demo@example.com \
  --agent.security.token=any-32-character-demo-token-here-x --server.port=8899
```

Call `portfolio_backfill_cash` and `portfolio_backfill_income` so Transactions has rows. A demo
run sends no code anywhere, so `capture.sh` seeds a remembered sign-in for `demo@example.com`
straight into the fixtures database (`agent-scalable-fixtures`, never the real one) and drives
headless Chrome through the pages in one browser session — a second session would present the
rotated token and, correctly, sign every device out:

```bash
demo/tools/capture.sh /tmp/shots 0 "settings-d|/console/settings|1280|900" "settings-m|/console/settings|390|844"
demo/tools/capture.sh /tmp/shots-dark 1 "settings-d|/console/settings|1280|900"
```

Each desktop and phone pair is then laid side by side on a plain page and captured once more,
and `make_gif.py` (Pillow) turns the demo images into `showcase.gif`, one captioned frame each;
`gifsicle -O3 --lossy=40` shrinks it.
