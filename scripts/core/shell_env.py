"""One shared PATH fix for every place this project shells out to a
non-interactive process (cron, a resident bot, or a headless `claude -p`
call) and needs a tool a normal interactive shell would find but a bare
`subprocess.run([...])` call won't — `claude` and `sc` are the concrete
cases, both commonly installed somewhere a plain subprocess's inherited PATH
doesn't reach.

Two layers, because neither alone covers both platforms this project runs on:

1. An explicit PATH prepend for the well-known install prefixes these tools
   land in — Homebrew on Apple Silicon macOS (/opt/homebrew), Homebrew on
   Intel macOS *or* Linuxbrew (/usr/local, or Linuxbrew's own prefix), and
   per-user pip/pipx installs (~/.local/bin). This doesn't depend on any
   shell config file existing at all, so it's the part that actually works
   on a Mac: bash isn't the default shell there (zsh has been since
   Catalina), and Homebrew's own installer writes its PATH setup into
   ~/.zprofile/~/.zshrc, not ~/.bashrc — a bash-only fix would miss it in
   the common case, and often finds no bash dotfile at all to fall back on
   either (a user who has never touched bash typically has neither
   ~/.bash_profile nor ~/.profile for `bash -l`'s own login-shell chain to
   pick up).
2. `source ~/.bashrc` as a catch-all for anything else (nvm, a custom
   dotfile) that only a bash-flavoured setup would have. Debian/Ubuntu's
   default ~/.bashrc opens with "if not running interactively, don't do
   anything" and returns immediately for a non-interactive shell, so this
   needs `-i` (interactive) on the bash invocation itself to even reach it
   — a plain forked bash subprocess (cron, Popen, or subprocess.run), not a
   login session launch, so `-i` here never triggers an MOTD banner into a
   log. Harmless no-op wherever ~/.bashrc doesn't exist or doesn't apply.
"""

from __future__ import annotations

import shlex

PATH_EXTRA_DIRS = (
    "/opt/homebrew/bin", "/opt/homebrew/sbin",
    "/usr/local/bin", "/usr/local/sbin",
    "/home/linuxbrew/.linuxbrew/bin", "/home/linuxbrew/.linuxbrew/sbin",
    "$HOME/.local/bin",
)
PATH_PREFIX = f'export PATH="{":".join(PATH_EXTRA_DIRS)}:$PATH"; '
RC_SOURCE_PREFIX = PATH_PREFIX + "source ~/.bashrc >/dev/null 2>&1; "


def wrap(argv: list[str]) -> list[str]:
    """An argv list, rewritten to run under a corrected PATH regardless of
    how the calling process itself was invoked. `exec` hands off to the real
    command in the same process (same pid) once the shell setup above runs,
    so anything tracking this process by pid (a pidfile, a subprocess handle)
    still tracks the command that's actually doing the work."""
    quoted = " ".join(shlex.quote(str(a)) for a in argv)
    return ["/bin/bash", "-ilc", f"{RC_SOURCE_PREFIX}exec {quoted}"]
