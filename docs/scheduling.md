# Scheduling

The monitor runs automatically during market hours via the platform's native
scheduler. The agent detects the OS and installs the appropriate backend.

```bash
./sc-agent monitor --start    # install and start
./sc-agent monitor --stop     # remove
./sc-agent monitor --status   # is it running?
```

---

## macOS — LaunchAgent

`--start` installs a LaunchAgent plist in `~/Library/LaunchAgents/` and loads it.
The agent fires every `monitor.interval_minutes` minutes. Outside the
`[market_hours]` window it exits silently without calling the broker.

The plist template lives in `launchd/com.scalable-agent.monitor.plist.template`.
`--start` fills in the project directory and interval, writes the resolved file, and
calls `launchctl load`.

```bash
./sc-agent monitor --status    # shows whether the job is loaded + last log lines
tail -f data/monitor.log       # live log stream
```

To change the interval, update `monitor.interval_minutes` in `config/agent.toml`
and re-run `./sc-agent monitor --start`. The old job is replaced atomically.

## Linux / WSL — cron

`--start` writes a cron entry under the current user:

```
*/1 * * * * /path/to/sc-agent monitor --quiet
```

The interval comes from `config/agent.toml`. The agent enforces market hours
internally, so the cron entry can fire at any time without waste.

On WSL, the `sc` CLI session is scoped to the Windows keychain. Reports open via
`wslpath + powershell.exe` when `wslview` or `xdg-open` are not available.

---

## Market hours

```toml
[market_hours]
open  = "07:30"
close = "23:00"
days  = ["mon", "tue", "wed", "thu", "fri"]
timezone = "Europe/Berlin"   # inherited from [agent]
```

These are checked on every cycle. The agent skips the broker call entirely outside
this window, so scheduling a 1-minute interval is cheap even if you forget to set
reasonable hours.

To run outside market hours for testing:

```bash
./sc-agent monitor --force
```

---

## Logs

All monitor output goes to `data/monitor.log`. Each line is timestamped. The log
is not rotated automatically; rotate it manually or with `logrotate` if it grows
large.

```bash
tail -f data/monitor.log        # watch live
grep "SELL\|BUY" data/monitor.log   # see what fired
```
