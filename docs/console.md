# The console

A small web app inside the agent, for reading its state and changing its settings from a phone or a
browser. It runs in the same JVM as the MCP server, on its own loopback port (`7100` in production),
with its own security chain, and answers only `/console/**`. It is published to the internet through
Tailscale Funnel under `/<spring.application.name>`, so other apps can share the machine's name; see
[Configuration](configuration.md#console--the-browser-facing-part) for every setting.

## Signing in

There is no password. The one address in `CONSOLE_EMAIL` asks for a six-digit code, which goes by
email (when a sender is configured) or to the authorised Telegram chat. A code works once, for a few
minutes, and dies after a few wrong tries; codes are capped per hour. Every request gets the same
answer whatever the address, so the page never tells a stranger which address is the real one. A
sign-in is remembered per browser, survives a deploy, and can be ended from the profile page, one
device or all of them. Its token rotates on every use. A browser that never stored the last renewal's
cookie sends the token before it, and is renewed again if it is the same kind of device; from another
kind, that device's sign-in ends, and a token older than that ends every sign-in.

## Pages

| Page | What it shows |
|---|---|
| Holdings | Every instrument with stored prices, tagged holding, watch or sold, searchable, with starred names. One opens in a panel, with its logo, to its price history over a chosen range, a day's open, high, low and close, your purchases, its last and next report dates, and its trades. Where the console opens |
| Reports | Realized P&L, trading volume, the portfolio overview (value, holdings, signals, watchlist, coming earnings), cash flow, projection, earnings reaction and the alert journal of any stored day, each built from the stored data when opened, with when that data was last read; and the two briefs |
| Portfolio brief, Market brief | Every run of the brief, newest first, by the model that wrote it; a failed run shows its reason. One opens to what that run found; the portfolio brief puts that day's stored price change beside each name's news, and the holdings as they stand now are the Portfolio overview |
| Transactions | Every stored trade, deposit, withdrawal, dividend, interest and tax row, with filters by type, money in or out, name or ISIN, and dates |
| Calendar | A month of earnings report dates and your reminders, with the chosen day's list; adds a reminder and stops one |
| Settings | Every tunable in the `settings` collection, grouped, each with a control that fits it. A change waits for a code sent to Telegram, then applies at once (live keys) or at the next start. **Telegram chat → Model provider** switches who answers in Telegram as `/use` does, behind the same kind of code. **Restart the agent**, behind its own, applies the ones waiting for a start; it is shown only when the server runs as the `agent-scalable` user unit |
| Health | Setup first: each optional part on or off, with the secret that turns it on (never a value). Then this process, its host and the newest database backup, its database, the settings sync, the jobs and the power source; refreshes every second |
| Session | The broker sign-in as the agent last recorded it: first seen, whether it declared read-only (a terminal sign-in without the flag shows ⚠️ Not read-only, with a warning, and Telegram is told once), estimated end or when it was found signed out, the reminder. Viewing it asks the broker nothing. **Start a read-only sign-in**, behind a Telegram code, starts the same sign-in as `/login`; the outcome, mode checked, arrives in Telegram |
| Jobs | Every scheduled job and each scheduled brief as a job of its own: schedule, next run, last runs with their warnings, and the last day's counts; refreshes every second |
| Activity | Settings changes, sign-ins and sign-outs by device, security events, the agent's own changes and each start and stop, newest first |
| Profile | The signed-in devices, and signing out of one or all; browser notifications turned on or off for this browser, the list of subscribed browsers (this one marked 🔔), and per browser: the kinds it takes, a test, a pause, and removing it. Every page also carries a web app manifest, so *Add to Home Screen* installs the console with its own icon |

Every page shows stored figures and says how old they are; none asks the broker. The pages are one
Angular app (`frontend/`, at `/console/app`) reading `/console/api`; the earlier addresses lead
there. Only the sign-in and error pages are plain HTML, so they work signed out and without script.

## Using it

- **As an app.** Every page carries a web app manifest and the agent's icon, so the console
  installs as an app with its own icon and window, and a browser tab shows the same mark:
  - **iPhone:** Safari → Share → *Add to Home Screen*.
  - **Android:** Chrome → menu → *Add to Home screen* or *Install app*.
  - **Laptop:** Chrome or Edge → the install icon at the right of the address bar, or menu →
    *Install* (Edge: *Apps* → *Install this site as an app*); Safari on a Mac → File →
    *Add to Dock*. It opens in its own window and shows in the Dock, Start menu or app launcher.
- **It keeps itself current.** An open page listens for what the agent stores and re-reads only
  that, so a price or a trade appears without a reload. Where the line cannot be held, it reads on
  a clock instead.
- **Feedback while it works.** A bar runs along the top while a page loads, and a button shows it
  is busy once pressed; a form posts once, however often it is tapped. Transactions and Activity
  change filters and pages in place, without a full reload.
- **Saving a setting** happens in place: the row asks for its Telegram code and updates, and the
  rest of the page stays where it was. A change that needs a start reads
  "⏳ Saved as … ; the agent still runs … until it next starts" until the agent restarts.
- **Finding a setting.** The Settings page groups sections by purpose, and a section with parts
  shows each under its own small heading. Everything about one report is under its heading in
  *Reports*: its switch and schedule, and for the earnings reaction the windows it measures. Only
  the page places them so; each row still shows its real key, which is what search and the yaml use.
- **Restarting** from the Settings page opens a short explanation first: what takes effect, that
  for about a minute nothing runs, and what stays (the jar, the broker session, your sign-ins and
  the stored data). Then a Telegram code confirms it.

## What it can never do

The console is the only part of the agent that answers the internet, so it is walled off in code,
not by convention:

- It cannot reach the broker. `ConsoleIsWalledOffTest` fails the build if anything in `console`
  depends on `broker` or `mcp`, or if the packages it reads through (`transactions`, `holdings`, `jobs`,
  `health`) reach the broker client or services, MCP, chat or the schedulers. The Transactions page
  reads what the syncs already stored; Health does not check the broker session. The one exception
  is the Session page's read-only sign-in: `ConsoleSignInService` is the console's single door to
  it, and calls only what Telegram's `/login` calls.
- It serves exactly the pages that test names; a new page fails the build until it is listed.
- It is the only writer of `settings` besides `mongosh`, and every write needs a Telegram code.
  MCP and chat cannot write settings at all (`OnlyTheConsoleWritesSettingsTest`).
- It is the only path that restarts the agent, again behind a Telegram code; the restart is
  `systemctl --user restart` of its own unit, on the jar already published, and nothing outside
  `console` may reach it (`OnlyTheConsoleWritesSettingsTest`).
- It never shows an address or a code in its history, and a failed history write never stops the
  action it describes.
