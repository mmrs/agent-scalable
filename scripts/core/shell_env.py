"""Shared PATH fix for every non-interactive shell-out (cron, a resident bot,
headless `claude -p`) — `claude`/`sc` often live where a bare subprocess's PATH
doesn't reach. Two layers: an explicit prepend of common install prefixes
(works on macOS, where the default shell is zsh, not bash), then
`source ~/.bashrc` (needs `-i`, since Ubuntu's bashrc bails when non-interactive).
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
    """`argv`, rewritten to run under the corrected PATH. `exec` hands off in
    the same pid, so a pidfile still tracks the real command."""
    quoted = " ".join(shlex.quote(str(a)) for a in argv)
    return ["/bin/bash", "-ilc", f"{RC_SOURCE_PREFIX}exec {quoted}"]
