# The report browser

`bin/report-server.py` serves the report archive (`output/`) over HTTP behind a login, so a brief
can be read from a phone or another machine. It is its own process and its own systemd unit,
`agent-reports.service`, independent of the agent: it only reads the files the agent writes, and
either can run, restart or fail without the other.

## What it serves

`index.html` at the archive's root, and each report kind in a folder of its own beside it —
`Realized P&L/`, `Cash Flow/`, `Daily Stock Report/` and the rest, named for the filename's
literal. The index opens on the newest of each kind (P&L, projection, portfolio brief, market
report, cash flow, trading volume, earnings reaction, alert journal) and links into those
folders. The earnings reaction report is the one undated file: `Earnings Reaction/Earnings Reaction.html`,
rewritten in place, so the index shows the date and time it was last written.

Every HTML page carries the agent's logo and the session and agent mode badges, which the reports
render themselves, and a **Sign out** button this server adds on the way out — the reports are
written by the agent and are not this server's to change on disk. HTML pages and the login form
go out `Cache-Control: no-store`, so a signed-out browser cannot show the last one.

Anything that is not an HTML page is served as Python's file server serves it, behind the same
login: a folder without an `index.html` (`/Cash Flow/`) answers with a plain listing of its files,
with no Sign out button and no `no-store`.

## Running it

The unit is `systemd/agent-reports.service`, symlinked into `~/.config/systemd/user/` — installing
it is in [Installation](installation.md#the-systemd-units). It runs:

```bash
bin/report-server.py 7000 /home/user/workspace/agent-scalable/output lan tailnet
```

the port, the directory, and one or more addresses. Moving this repository breaks the symlink and
the two absolute paths in the unit.

**`bin/deploy.sh` does not restart it.** That deploys the agent's jar; this server is a Python
script read at start. After editing `bin/report-server.py`, restart it yourself:

```bash
systemctl --user restart agent-reports
journalctl --user -u agent-reports -n 5      # prints every address it bound
```

What the journal prints on every start is also the answer to "where is it".

## Addresses

It serves two named addresses from one process, one socket each — the LAN and the tailnet — and
refuses a wildcard, so it is never on docker0 or on an interface added later.

**Neither address is written down**, so a DHCP change needs no edit at all. The LAN one is the
source address of the default route (`ip route get`) — whatever this machine would use to reach
the network it is actually on, which is not `hostname -I`, since that lists docker0 and the
tailnet too. The tailnet one comes from `tailscale ip -4`, because re-adding this node mints a
new `100.x`.

The unit passes the names `lan` and `tailnet`, and the script looks them up itself, again on every
retry, for up to 90s at start — a lookup done once by the unit was frozen, and a DHCP lease two
seconds late once left the LAN unserved all morning. Each address is served the moment it binds,
so a late tailnet costs the tailnet and not the reports; whatever is still missing after 90s is
named in the journal and skipped until the next restart. Binding nothing at all is what stops the
start, and `Restart=always` tries again.

From another machine the hostname works as well as the address — `http://thinkpad.local:7000/`
resolves through mDNS (avahi), which is worth preferring for the same reason the addresses are
not written down. It does not resolve *on* this machine, where `thinkpad` is `127.0.1.1` in
`/etc/hosts` and nothing is bound there.

## Signing in

Credentials are `REPORTS_USER` and `REPORTS_PASSWORD` in `secret/prod.yaml`, gitignored, beside
the server's own; an exported `REPORTS_*` variable outranks the file. Missing either one stops the
start — these pages carry the whole account, so unauthenticated is not a fallback.

There are two ways in, because one of them is not always offered. A **form** at `/login` sets a
signed cookie and is what a browser gets; a managed Mac can have the Basic-auth prompt disabled by
policy, and there the popup never appears at all. **Basic auth** is still accepted, for `curl` and
for anything that prefers it — a request that carries an `Authorization` header gets `401` rather
than the form, so a script still fails like a script.

The redirect to the form carries the page as `next`, so a login lands where it was going, and a
browser already holding a valid cookie skips the form. The fields are named `username` and
`password` with the matching `autocomplete` hints, which is what password managers save and fill;
on plain HTTP some browsers fill only after a tap in the field.

## Sessions and signing out

The cookie is signed with the password and a nonce in `secret/reports-session.key` (gitignored,
`0600`). It survives a restart of this process, and **Sign out really ends it**: signing out
rotates the nonce, so every cookie issued under the old one stops verifying at once. Without that,
the button only asked the browser to forget a value that stayed valid server-side for its whole
week.

One nonce, so signing out anywhere signs out everywhere — the honest reading of the button for a
single reader. Because it ends every session, signing out is a POST from a signed-in page: a link
to `/logout` just goes home, and an unauthenticated POST changes nothing.

Sessions expire after a week; changing `REPORTS_PASSWORD` also ends them all.

The cookie is `SameSite=Lax`. It was `Strict`, which withheld it whenever a report was opened from
a link in Telegram or another app — so the password was asked for almost every time, while a
reload of the same page worked. Lax still keeps it off cross-site POSTs and subresources. The
cookie belongs to the host it was set on, so the LAN address and the tailnet name each need their
own login.

## What it does not protect

Basic auth is base64, not encryption, and the cookie travels the same way. Over the tailnet both
are inside WireGuard; on the LAN the password and the pages are readable by anyone who can see the
traffic. A lock on the door, not a tunnel.

It used to run `python -m http.server` bound to the tailnet, where the network was the access
control. That is why a password had to come first: the bind address could not move to the LAN
while it was the only thing protecting the reports.

## Demo captures

The screenshots in `demo/reports/` and on the "Report Browser" design canvas come from a **copy**
of this script run from a scratch directory with its own `REPORTS_USER` and `REPORTS_PASSWORD`, so
the demo's Sign out cannot sign the real browser out. The recipe is in
[`demo/README.md`](../demo/README.md).
