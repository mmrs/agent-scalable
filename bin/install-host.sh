#!/usr/bin/env bash
#
# Put the host's power and network settings in place from systemd/host/: root-owned
# files, the desktop session's own GNOME power settings, the console's Funnel and the firewall.
#
#   bin/install-host.sh           install what differs, then reload systemd and udev
#   bin/install-host.sh --check   name what differs, change nothing
#
# Separate from bin/deploy.sh on purpose: these run as root and one of them powers the
# machine off, so they change only when someone runs this.
set -euo pipefail
[ -n "${BASH_VERSION:-}" ] || exec bash "$0" "$@"

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SRC="$ROOT/systemd/host"

# source  destination  mode
FILES=(
	"ac-loss-shutdown          /usr/local/sbin/ac-loss-shutdown                 755"
	"ac-loss-shutdown.service  /etc/systemd/system/ac-loss-shutdown.service     644"
	"90-ac-loss-shutdown.rules /etc/udev/rules.d/90-ac-loss-shutdown.rules      644"
	"10-agent-lid.conf         /etc/systemd/logind.conf.d/10-agent-lid.conf     644"
	"wifi-powersave-off.conf   /etc/NetworkManager/conf.d/wifi-powersave-off.conf 644"
	"cfg80211.conf             /etc/modprobe.d/cfg80211.conf                    644"
)

# The user's GNOME power keys, as `dconf dump` prints them: no idle suspend, and a power
# button that does nothing. Only the keys set away from the default are listed.
DCONF_DIR=/org/gnome/settings-daemon/plugins/power/
DCONF_FILE=gnome-power.dconf

check=
[ "${1:-}" = --check ] && check=1

changed=0
for entry in "${FILES[@]}"; do
	read -r name dest mode <<<"$entry"
	if [ -f "$dest" ] && cmp -s "$SRC/$name" "$dest"; then
		echo "same     $dest"
		continue
	fi
	changed=1
	if [ -n "$check" ]; then
		echo "differs  $dest"
		continue
	fi
	sudo install -D -o root -g root -m "$mode" "$SRC/$name" "$dest"
	echo "install  $dest"
done

if [ -z "$check" ] && [ "$changed" = 1 ]; then
	sudo systemctl daemon-reload
	sudo udevadm control --reload
	echo "systemd and udev reloaded; logind, NetworkManager and modprobe changes take effect on the next boot"
fi

dconf_changed=0
if [ "$(dconf dump "$DCONF_DIR")" = "$(cat "$SRC/$DCONF_FILE")" ]; then
	echo "same     dconf $DCONF_DIR"
elif [ -n "$check" ]; then
	echo "differs  dconf $DCONF_DIR"
	dconf_changed=1
else
	dconf load "$DCONF_DIR" <"$SRC/$DCONF_FILE"
	echo "load     dconf $DCONF_DIR"
fi

# The firewall: incoming denied, Tailscale allowed. The Funnel arrives through tailscaled, so it needs no
# rule. An install lists the live rules, so a port opened by hand shows; --check, without root, reads
# only the settings. A firewall already up is left running: ufw drops it for a moment to change a default.
firewall_changed=0
denied() { grep -qs '^DEFAULT_INPUT_POLICY="DROP"' /etc/default/ufw; }
enabled() { grep -qs '^ENABLED=yes' /etc/ufw/ufw.conf; }
if [ -z "$check" ]; then
	sudo ufw allow in on tailscale0
	{ enabled && [[ "$(sudo ufw status)" == "Status: active"* ]]; } || sudo ufw --force enable
	denied || sudo ufw default deny incoming
	systemctl is-enabled --quiet ufw || sudo systemctl enable ufw
	sudo ufw status
elif denied && enabled && systemctl is-enabled --quiet ufw; then
	echo "same     firewall settings (sudo ufw status shows the live rules)"
else
	echo "differs  firewall settings"
	firewall_changed=1
fi

# The console's Funnel: our mount on our HTTPS port, forwarding to the console. Other apps may
# share the host under their own path or port and are left alone; only a handler elsewhere that
# reaches this console, or MCP's 8721, is drift, since it would publish this app a second time.
# shellcheck disable=SC1091
. "$SRC/console-funnel.conf"
funnel_state() {
	tailscale funnel status --json 2>/dev/null | python3 -I -c '
import json, sys
port, target, mount = sys.argv[1], sys.argv[2], sys.argv[3]
try:
    status = json.load(sys.stdin)
except ValueError:
    print("unreadable"); sys.exit(0)
allowed = any(on and hp.endswith(":" + port) for hp, on in (status.get("AllowFunnel") or {}).items())
ours, strays = False, []
for hp, site in (status.get("Web") or {}).items():
    for path, h in (site.get("Handlers") or {}).items():
        proxy = (h or {}).get("Proxy") or ""
        if hp.endswith(":" + port) and path == mount and proxy == target:
            ours = True
        elif proxy.rstrip("/") in (target.rstrip("/"), "http://127.0.0.1:8721"):
            strays.append(hp.rsplit(":", 1)[1] + " " + path)
print("ok" if allowed and ours else "missing")
for stray in strays:
    print("stray " + stray)
' "$HTTPS_PORT" "$TARGET" "${MOUNT:-/}"
}
funnel_changed=0
state=$(funnel_state)
if [ "$state" = ok ]; then
	echo "same     funnel :$HTTPS_PORT${MOUNT:-/} -> $TARGET"
elif [ -n "$check" ]; then
	echo "differs  funnel :$HTTPS_PORT${MOUNT:-/} -> $TARGET"
	printf '%s\n' "$state" | sed -n 's/^stray /         also published at :/p'
	funnel_changed=1
else
	# Only this app's handlers change: never `funnel reset`, which would take other apps down.
	printf '%s\n' "$state" | sed -n 's/^stray //p' | while read -r port path; do
		sudo tailscale funnel --https="$port" --set-path="$path" off
		echo "remove   funnel :$port$path"
	done
	sudo tailscale funnel --bg --https="$HTTPS_PORT" --set-path="${MOUNT:-/}" "$TARGET"
	echo "apply    funnel :$HTTPS_PORT${MOUNT:-/} -> $TARGET"
fi

[ -z "$check" ] || exit $((changed | dconf_changed | firewall_changed | funnel_changed))
