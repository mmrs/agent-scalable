#!/usr/bin/env python3
"""Serves the report archive over HTTP, behind a login.

`python -m http.server` has no authentication, which is why the unit that ran it could only
ever bind the tailnet: the network was the whole access control. With a password the bind
address becomes a choice rather than the only defence.

Credentials come from `secret/prod.yaml`, beside the server's own — one home for the
account's secrets, one file to protect, and it is already gitignored. A real environment
variable outranks the file, which is the contract that file states about itself.

Two ways in, because one of them is not always offered. A **form** at /login sets a signed
cookie, which is what a browser gets; a managed Mac can have the Basic-auth prompt disabled
by policy, and there the popup simply never appears. **Basic auth** is still accepted for
curl and for anything that prefers it.

The cookie is signed with the password and a stored nonce, so it survives a restart of this
process while **Sign out really ends it**: signing out rotates the nonce, and every cookie
issued under the old one stops verifying at once. Without that, signing out only asked the
browser to forget a value that stayed valid server-side for its whole week. It is a POST from
a signed-in session, so neither a link nor a stranger on the LAN can end it.

The cookie is SameSite=Lax, not Strict: reports are opened from links in Telegram and other
apps, and Strict withheld the cookie on exactly those, asking for the password every time.
Lax still keeps it off cross-site POSTs and subresources, and no GET here changes anything.

A login remembers where it was going: the redirect to /login carries the page as `next`, and
a browser that already holds a valid cookie is sent straight on rather than shown the form.

One nonce, so signing out anywhere signs out everywhere. For a single reader that is the
honest reading of the button; a per-session nonce and a revoked set would be the answer for
more than one.

Serves on every address it is given, one socket each, so the LAN and the tailnet can both
reach it without either becoming 0.0.0.0. A wildcard is refused outright: these pages are
one careless interface away from somewhere they should not be, and "all of them" is never
the answer to which one.

An address may be given as `lan` or `tailnet` rather than a literal, and is then looked up
here, again on every attempt. At boot the start waits up to WAIT_SECONDS for every address,
because a value resolved once by the unit is frozen: on 01.10.2026 the DHCP lease landed two
seconds after start and the LAN went unserved all morning. What is still missing when the
wait runs out is named and skipped; only binding *nothing* is fatal.

Two refusals rather than defaults, for the reason the unit already gives about the address:
one that is not given must never become "every interface", and a password that is not set
must never become "no password". Both stop the process.

Basic auth and this cookie are both sent in the clear. Over the tailnet that is inside
WireGuard; over a LAN both the password and the pages are readable by anyone who can see
the traffic. A lock on the door, not a tunnel.
"""

import base64
import hashlib
import hmac
import html
import os
import re
import secrets as randomness
import subprocess
import sys
import threading
import time
import urllib.parse
from functools import partial
from http import HTTPStatus
from http.cookies import SimpleCookie
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

REALM = "Portfolio reports"

COOKIE = "reports_session"

# A week. Long enough not to be a daily chore, short enough that a forgotten laptop stops
# working before it is forgotten about.
SESSION_SECONDS = 7 * 24 * 3600

# Every spelling of "every interface". Refused rather than bound.
WILDCARDS = {"", "0.0.0.0", "::", "[::]", "*"}

# How long a start waits for every address before serving the ones it has.
WAIT_SECONDS = 90
RETRY_SECONDS = 2

# Bigger than any login form, small enough that nothing can post the machine out of memory.
MAX_FORM_BYTES = 4096

SECRETS = Path(__file__).resolve().parent.parent / "secret" / "prod.yaml"

# Beside the credentials it is mixed with, and gitignored with them. Not in the environment:
# signing out has to change it, and a process cannot rewrite the environment it was given.
SESSION_KEY = SECRETS.with_name("reports-session.key")

# The shape bin/run-prod.sh reads, and the only shape: flat KEY: "value" lines. Anything
# else in the file is ignored rather than guessed at.
ASSIGNMENT = re.compile(r'^([A-Z_]+): "(.*)"$')

LOGIN_PAGE = """<!DOCTYPE html>
<html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="color-scheme" content="light dark">
<title>Portfolio reports</title>
<link rel="preconnect" href="https://fonts.googleapis.com">
<link rel="stylesheet" href="https://fonts.googleapis.com/css2?family=Inter:wght@400;500;600;700&display=swap">
<style>
 /* The reports' own theme (templates/fragments/theme.html), so signing in looks like the
    pages it opens. */
 :root {{ --ink:#0b1220; --ink2:#475569; --muted:#8a94a6; --line:#e6e8ee; --bg:#f4f5f8;
         --card:#fff; --accent:#4f46e5; --button:#4f46e5; --down:#c62f2f; --downtint:#fdecec;
         --shadow:0 1px 2px rgba(15,23,42,.04), 0 4px 16px rgba(15,23,42,.06); }}
 @media (prefers-color-scheme: dark) {{
  :root {{ --ink:#eef1f6; --ink2:#a3adbd; --muted:#6b7587; --line:#232836; --bg:#0b0d12;
          --card:#141821; --accent:#8b8cf8; --button:#5b5bd6; --down:#ff7a7a; --downtint:rgba(255,122,122,.12);
          --shadow:none; }}
 }}
 * {{ box-sizing:border-box; }}
 body {{ margin:0; min-height:100vh; display:flex; align-items:center; justify-content:center;
        background:var(--bg); color:var(--ink); padding:24px;
        font:15px/1.5 Inter,-apple-system,"Segoe UI",Roboto,system-ui,sans-serif;
        -webkit-font-smoothing:antialiased; }}
 form {{ width:100%; max-width:340px; background:var(--card); border:1px solid var(--line);
        border-radius:20px; padding:26px 24px 24px; box-shadow:var(--shadow); }}
 .brand {{ display:flex; align-items:center; gap:12px; margin-bottom:22px; }}
 .mark {{ flex:none; width:40px; height:40px; }}
 .mark svg {{ display:block; width:100%; height:100%; }}
 .kicker {{ font-size:11px; font-weight:600; letter-spacing:.1em; text-transform:uppercase;
           color:var(--muted); }}
 h1 {{ font-size:20px; margin:1px 0 0; font-weight:700; letter-spacing:-.01em; }}
 label {{ display:block; font-size:12.5px; font-weight:600; color:var(--ink2); margin:0 0 6px; }}
 input {{ width:100%; padding:11px 13px; margin:0 0 16px; font-family:inherit; font-size:16px;
         color:var(--ink); background:var(--bg); border:1px solid var(--line);
         border-radius:12px; }}
 input:focus {{ outline:2px solid var(--accent); outline-offset:-1px; background:var(--card); }}
 button {{ width:100%; min-height:46px; margin-top:4px; font-family:inherit; font-size:15px;
          font-weight:600; color:#fff; background:var(--button); border:0; border-radius:12px;
          cursor:pointer; }}
 .bad {{ color:var(--down); background:var(--downtint); font-size:13px; margin:0 0 16px;
        padding:9px 12px; border-radius:10px; }}
</style></head>
<body>
<form method="POST" action="/login" id="login" autocomplete="on">
 <div class="brand">
  <div class="mark"><svg viewBox="0 0 640 640" xmlns="http://www.w3.org/2000/svg" role="img" aria-label="Portfolio Agent"><defs><linearGradient id="pa-bg" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="#16202b"/><stop offset="1" stop-color="#0a1117"/></linearGradient><clipPath id="pa-tile"><rect width="640" height="640" rx="128"/></clipPath><radialGradient id="pa-glow"><stop offset="0" stop-color="#5bedaf" stop-opacity=".55"/><stop offset="1" stop-color="#5bedaf" stop-opacity="0"/></radialGradient></defs><rect width="640" height="640" rx="128" fill="url(#pa-bg)"/><path d="M0 16.5H640M0 100H640M0 183.5H640M0 267H640M0 350.5H640M0 434H640M0 517.5H640M0 601H640M67 0V640M150.5 0V640M234 0V640M317.5 0V640M401 0V640M484.5 0V640M568 0V640" stroke="#1b2531" stroke-width="2" clip-path="url(#pa-tile)"/><circle cx="342" cy="67" r="42" fill="url(#pa-glow)"/><g fill="none" stroke="#4ee7a6" stroke-linecap="round" stroke-linejoin="round"><path d="M326 122V76" stroke-width="12"/><rect x="129.5" y="139" width="391.5" height="371" rx="72" fill="#16252c" stroke-opacity=".35" stroke-width="34"/><rect x="129.5" y="139" width="391.5" height="371" rx="72" stroke-width="13"/><rect x="80.5" y="322" width="37" height="94" rx="9" stroke-width="12" stroke="#58d6a7"/><rect x="532.5" y="322" width="37" height="94" rx="9" stroke-width="12" stroke="#58d6a7"/><rect x="187.5" y="226.5" width="275" height="196" rx="28" fill="#081410" stroke-width="11" stroke="#3fe2a3"/><path d="M228 374 283 323 325 354 425 262M383 262H425V304" stroke-width="16" stroke="#5bedaf"/><path d="M248 471H404" stroke-width="12" stroke-dasharray="19 15.25" stroke-opacity=".55"/></g><g fill="#4ee7a6"><circle cx="342" cy="67" r="16" fill="#70e2ae"/><circle cx="178" cy="187" r="11.5"/><circle cx="473" cy="187" r="11.5"/><circle cx="178" cy="462" r="11.5"/><circle cx="473" cy="462" r="11.5"/><circle cx="228" cy="374" r="13.5" fill="#5bedaf"/><circle cx="283" cy="323" r="13.5" fill="#5bedaf"/><circle cx="325" cy="354" r="13.5" fill="#5bedaf"/></g></svg></div>
  <div>
   <div class="kicker">Scalable Portfolio Agent</div>
   <h1>Reports</h1>
  </div>
 </div>
 {error}
 <input type="hidden" name="next" value="{next}">
 <label for="u">User</label>
 <input id="u" name="username" type="text" autocomplete="username" autocapitalize="off"
        spellcheck="false" required autofocus>
 <label for="p">Password</label>
 <input id="p" name="password" type="password" autocomplete="current-password" required>
 <button type="submit">Sign in</button>
</form>
</body></html>
"""

# Injected into every page served, so signing out does not mean clearing cookies by hand.
# A form, not a link: signing out ends every session, so a GET must not be able to do it.
LOGOUT_BUTTON = b"""
<style>
 .rs-out { position:fixed; right:14px; bottom:14px; z-index:2147483647; margin:0; }
 .rs-out button { font:600 12.5px/1 Inter,-apple-system,"Segoe UI",Roboto,system-ui,sans-serif;
           color:#475569; background:#fff; padding:10px 15px; border:1px solid #e6e8ee;
           border-radius:999px; box-shadow:0 4px 16px rgba(15,23,42,.12); cursor:pointer; }
 .rs-out button:hover { color:#4f46e5; border-color:#4f46e5; }
 @media (prefers-color-scheme: dark) {
  .rs-out button { color:#a3adbd; background:#141821; border-color:#232836;
                   box-shadow:0 4px 16px rgba(0,0,0,.4); }
  .rs-out button:hover { color:#8b8cf8; border-color:#8b8cf8; }
 }
 @media print { .rs-out { display:none; } }
</style>
<form class="rs-out" method="POST" action="/logout"><button type="submit">Sign out</button></form>
"""


def safe_next(target):
    """A same-site path to return to after login, or "/" — never an open redirect."""
    if not target.startswith("/") or target.startswith("//") or "\\" in target:
        return "/"
    return target


def secret(key):
    """The environment first — prod.yaml says an exported variable outranks it."""
    from_env = os.environ.get(key, "")
    if from_env:
        return from_env
    if not SECRETS.is_file():
        return ""
    for line in SECRETS.read_text().splitlines():
        found = ASSIGNMENT.match(line.strip())
        if found and found.group(1) == key:
            return found.group(2)
    return ""


class Credentials:
    """The one password, and the two things that can be checked against it."""

    def __init__(self, user, password):
        self.basic = base64.b64encode(f"{user}:{password}".encode()).decode()
        self.password = password
        self.lock = threading.Lock()

    def nonce(self):
        """The stored half of the signing key, minted on first use.

        <p>Read per request rather than held: rotating it is what makes signing out mean
        something, and a cached copy would keep honouring the sessions it just ended.
        """
        with self.lock:
            if not SESSION_KEY.is_file():
                self.rotate()
            return SESSION_KEY.read_text().strip()

    def rotate(self):
        """Ends every session at once. Written 0600 — it is half of what signs a cookie."""
        SESSION_KEY.write_text(randomness.token_hex(32) + "\n")
        os.chmod(SESSION_KEY, 0o600)

    def session(self, expires=None):
        expires = expires or int(time.time()) + SESSION_SECONDS
        key = f"{self.password}:{self.nonce()}".encode()
        signature = hmac.new(key, str(expires).encode(), hashlib.sha256).hexdigest()
        return f"{expires}.{signature}"

    def session_valid(self, token):
        expires, _, signature = (token or "").partition(".")
        if not signature or not expires.isdigit():
            return False
        # Expiry first: a signature check on an expired token proves nothing worth knowing.
        if int(expires) <= time.time():
            return False
        return hmac.compare_digest(self.session(int(expires)), token)

    def basic_valid(self, header):
        # compare_digest on the whole header value: comparing user and password separately
        # leaks which of the two was wrong through timing.
        return header.startswith("Basic ") and hmac.compare_digest(header[6:].strip(), self.basic)


class AuthenticatingHandler(SimpleHTTPRequestHandler):
    """Every path is behind the login except the login itself."""

    def __init__(self, *args, credentials, **kwargs):
        self.credentials = credentials
        super().__init__(*args, **kwargs)

    # ── routing ──────────────────────────────────────────────────────────────────────

    def do_GET(self):
        parsed = urllib.parse.urlparse(self.path)
        path = parsed.path
        if path == "/login":
            target = safe_next(urllib.parse.parse_qs(parsed.query).get("next", ["/"])[0])
            if self.authenticated():
                return self.redirect(target)
            return self.login_page(target=target)
        if path == "/logout":
            # Signing out is a POST; a link that still points here just goes home.
            return self.redirect("/")
        if not self.authenticated():
            return self.ask()
        page = self.html_file()
        if page:
            return self.serve_with_button(page)
        super().do_GET()

    def do_HEAD(self):
        if self.authenticated():
            super().do_HEAD()
        else:
            self.ask(body=False)

    def do_POST(self):
        path = urllib.parse.urlparse(self.path).path
        if path == "/logout":
            # Only a signed-in session may end them all. A cross-site POST carries no Lax
            # cookie, so it lands here unauthenticated and changes nothing.
            if not self.authenticated():
                return self.redirect("/login")
            return self.sign_out()
        if path != "/login":
            return self.send_error(HTTPStatus.NOT_FOUND)
        length = min(int(self.headers.get("Content-Length") or 0), MAX_FORM_BYTES)
        form = urllib.parse.parse_qs(self.rfile.read(length).decode("utf-8", "replace"))
        # "username" is the name password managers look for; "user" is what older saved forms post.
        user = (form.get("username") or form.get("user") or [""])[0]
        password = form.get("password", [""])[0]
        target = safe_next(form.get("next", ["/"])[0])
        offered = base64.b64encode(f"{user}:{password}".encode()).decode()
        if not hmac.compare_digest(offered, self.credentials.basic):
            # The same message for a wrong user as for a wrong password: which of the two
            # was right is not something a stranger should learn.
            return self.login_page(error="That user and password do not match.",
                                   status=HTTPStatus.UNAUTHORIZED, target=target)
        self.send_response(HTTPStatus.SEE_OTHER)
        self.send_header("Location", target)
        self.send_header("Set-Cookie", self.cookie(self.credentials.session(), SESSION_SECONDS))
        self.send_header("Content-Length", "0")
        self.end_headers()

    # ── authentication ───────────────────────────────────────────────────────────────

    def authenticated(self):
        header = self.headers.get("Authorization", "")
        if header:
            return self.credentials.basic_valid(header)
        cookies = SimpleCookie(self.headers.get("Cookie", ""))
        return COOKIE in cookies and self.credentials.session_valid(cookies[COOKIE].value)

    def ask(self, body=True):
        """A browser gets the form; anything that offered Basic auth gets told it failed."""
        if self.headers.get("Authorization"):
            self.send_response(HTTPStatus.UNAUTHORIZED)
            self.send_header("WWW-Authenticate", f'Basic realm="{REALM}", charset="UTF-8"')
            self.send_header("Content-Length", "0")
            self.end_headers()
            return
        self.redirect("/login?next=" + urllib.parse.quote(self.path, safe=""))

    def redirect(self, location):
        self.send_response(HTTPStatus.SEE_OTHER)
        self.send_header("Location", location)
        self.send_header("Content-Length", "0")
        self.end_headers()

    def sign_out(self):
        # The cookie is cleared AND the key it was signed with is rotated, so the copy the
        # browser is being asked to forget stops working whether it forgets it or not.
        self.credentials.rotate()
        self.send_response(HTTPStatus.SEE_OTHER)
        self.send_header("Location", "/login")
        self.send_header("Set-Cookie", self.cookie("", 0))
        self.send_header("Content-Length", "0")
        self.end_headers()

    @staticmethod
    def cookie(value, max_age):
        # HttpOnly so a script cannot read it, SameSite=Lax so a link from another app still
        # carries it while a cross-site POST does not. Not Secure: there is no TLS here, and a
        # Secure cookie would simply be dropped.
        return (f"{COOKIE}={value}; Path=/; Max-Age={max_age}; HttpOnly; SameSite=Lax")

    def login_page(self, error="", status=HTTPStatus.OK, target="/"):
        page = LOGIN_PAGE.format(error=f'<p class="bad">{error}</p>' if error else "",
                                 next=html.escape(target, quote=True))
        self.reply(page.encode(), status)

    def reply(self, body, status=HTTPStatus.OK):
        self.send_response(status)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        # These bodies are assembled per request — the page with its button, or the form —
        # so a cached copy is a copy of something this server no longer says. It is also
        # how a signed-out browser could still show the last page it was given.
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(body)

    # ── serving ──────────────────────────────────────────────────────────────────────

    def html_file(self):
        """The HTML this request resolves to, or None — everything else is served as it is."""
        path = Path(self.translate_path(self.path))
        if path.is_dir():
            index = path / "index.html"
            return index if index.is_file() else None
        return path if path.suffix == ".html" and path.is_file() else None

    def serve_with_button(self, page):
        """Adds the sign-out button on the way out.

        The reports are written by the agent and are not this server's to change on disk.
        Appended before the closing tag, or at the end of a page that has none, and the
        length is recomputed because the body no longer matches the file.
        """
        body = page.read_bytes()
        closing = body.rfind(b"</body>")
        body = (body[:closing] + LOGOUT_BUTTON + body[closing:]) if closing >= 0 \
            else body + LOGOUT_BUTTON
        self.reply(body)

    def log_message(self, fmt, *args):
        # The default logs the request line only, but be explicit: an Authorization header
        # or a session cookie must never reach the journal.
        sys.stderr.write("%s - %s\n" % (self.address_string(), fmt % args))


def resolve(address):
    """A literal as given; `lan` or `tailnet` looked up now, or "" while there is none yet."""
    commands = {
        # The source address of the default route, not `hostname -I`, which lists docker0 too.
        "lan": ["ip", "-4", "route", "get", "1.1.1.1"],
        "tailnet": ["/usr/bin/tailscale", "ip", "-4"],
    }
    if address not in commands:
        return address
    try:
        run = subprocess.run(commands[address], capture_output=True, text=True, timeout=5)
    except (OSError, subprocess.TimeoutExpired):
        return ""
    if run.returncode != 0:
        return ""
    out = run.stdout
    if address == "lan":
        found = re.search(r"\bsrc (\S+)", out)
        return found.group(1) if found else ""
    return out.split()[0] if out.split() else ""


def bind_all(addresses, port, handler):
    """Binds and serves every address it can, retrying the rest until WAIT_SECONDS have passed.

    Returns the serving threads."""
    servers, pending = [], list(addresses)
    deadline = time.monotonic() + WAIT_SECONDS
    failures = {}
    while pending:
        for address in list(pending):
            resolved = resolve(address)
            if resolved.strip() in WILDCARDS:
                failures[address] = "no address yet" if not resolved else "a wildcard"
                continue
            try:
                server = ThreadingHTTPServer((resolved, port), handler)
                # Served at once: an address already bound must not wait out the others.
                thread = threading.Thread(target=server.serve_forever, daemon=True)
                thread.start()
                servers.append(thread)
                pending.remove(address)
                print(f"serving on {resolved}:{port} ({address}), authenticated", flush=True)
            except OSError as failed:
                failures[address] = f"{resolved}: {failed}"
        if pending and time.monotonic() < deadline:
            time.sleep(RETRY_SECONDS)
        else:
            break
    for address in pending:
        # Named, not swallowed: a permanently wrong address must be readable in the journal.
        print(f"could not bind {address}:{port} after {WAIT_SECONDS}s — {failures[address]}",
              file=sys.stderr, flush=True)
    return servers


def main():
    if len(sys.argv) < 4:
        sys.exit("usage: report-server.py <port> <directory> <address|lan|tailnet> [...]")
    port, directory, addresses = int(sys.argv[1]), sys.argv[2], sys.argv[3:]

    wildcard = [a for a in addresses if a.strip() in WILDCARDS]
    if wildcard:
        sys.exit(f"refusing to start: {wildcard} would bind every interface. Name the "
                 f"addresses these reports may be reached on.")

    user, password = secret("REPORTS_USER"), secret("REPORTS_PASSWORD")
    if not user or not password:
        sys.exit(f"refusing to start: REPORTS_USER and REPORTS_PASSWORD must both be set, "
                 f"in the environment or in {SECRETS}. These reports are a brokerage "
                 f"account's; unauthenticated is not a fallback.")

    handler = partial(AuthenticatingHandler, directory=directory,
                      credentials=Credentials(user, password))

    print(f"serving {directory}", flush=True)
    servers = bind_all(addresses, port, handler)
    if not servers:
        sys.exit("refusing to run: not one address could be bound.")

    for thread in servers:
        thread.join()


if __name__ == "__main__":
    main()
