#!/usr/bin/env bash
#
# Put the host's power and network settings in place from systemd/host/: root-owned
# files, plus the desktop session's own GNOME power settings.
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

[ -n "$check" ] && exit $((changed | dconf_changed))
[ "$changed" = 0 ] && { echo "host files already match systemd/host/"; exit 0; }

sudo systemctl daemon-reload
sudo udevadm control --reload
echo "systemd and udev reloaded; logind, NetworkManager and modprobe changes take effect on the next boot"
