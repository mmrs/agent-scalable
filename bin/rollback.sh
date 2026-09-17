#!/usr/bin/env bash
#
# Put the real account back on a previously published jar.
#
#   bin/rollback.sh           list what can be rolled back to, change nothing
#   bin/rollback.sh 2         the 2nd newest published jar
#   bin/rollback.sh <name>    that jar by name
#
# Separate from bin/deploy.sh on purpose: a rollback has to work when the build is
# broken, which is exactly when one happens.
#
# THE JAR AND NOTHING ELSE. main still holds the code rolled back, so the next deploy
# re-ships it — that is `git revert`. A migration that has run stays run.
set -euo pipefail
[ -n "${BASH_VERSION:-}" ] || exec bash "$0" "$@"

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck disable=SC1091
. "$ROOT/bin/common.sh"
cd "$DEPLOY_DIR" 2>/dev/null || { echo "rollback: no $DEPLOY_DIR — nothing was published." >&2; exit 1; }

# Read once, so the list shown and the list indexed are the same array.
mapfile -t JARS < <(ls -t $DEPLOY_JAR_GLOB 2>/dev/null || true)
[ "${#JARS[@]}" -gt 0 ] || { echo "rollback: no published jars in $DEPLOY_DIR." >&2; exit 1; }

CURRENT="$(readlink "$DEPLOY_POINTER" 2>/dev/null || true)"
# What is executing, which the pointer need not match: a deploy repoints before it
# restarts, so a failed start leaves the two disagreeing.
PID="$(systemctl --user show -p MainPID --value agent-scalable 2>/dev/null || echo 0)"
RUNNING=""
[ "$PID" != "0" ] && [ -r "/proc/$PID/cmdline" ] \
	&& RUNNING="$(basename "$(tr '\0' '\n' < "/proc/$PID/cmdline" | grep -E '\.jar$' || true)")"

if [ "$#" -eq 0 ]; then
	echo "Published jars in $DEPLOY_DIR (newest first):"
	echo
	for i in "${!JARS[@]}"; do
		mark=""
		[ "${JARS[$i]}" = "$CURRENT" ] && mark="$mark  <- pointer"
		[ "${JARS[$i]}" = "$RUNNING" ] && mark="$mark  <- running"
		printf "  %d  %s%s\n" "$((i + 1))" "${JARS[$i]}" "$mark"
	done
	echo
	echo "Roll back with:  bin/rollback.sh <number|name>"
	[ "${#JARS[@]}" -gt 1 ] || echo "Only one jar is published — nothing to roll back to."
	exit 0   # listing is not a failure
fi

# An index or a name; resolved to a name before anything is touched, so both forms
# share one validation below.
TARGET="$1"
case "$TARGET" in
	''|*[!0-9]*) ;;  # holds a non-digit — treat as a filename
	*)
		i=$((TARGET - 1))
		[ "$i" -ge 0 ] && [ "$i" -lt "${#JARS[@]}" ] \
			|| { echo "rollback: $TARGET is out of range; there are ${#JARS[@]} published jars." >&2; exit 1; }
		TARGET="${JARS[$i]}"
		;;
esac

# A regular file, not just a name: a dangling pointer is read as present by
# bin/run-prod.sh, which then will not fall back. This must not be able to create one.
[ -f "$DEPLOY_DIR/$TARGET" ] \
	|| { echo "rollback: $TARGET is not a published jar. Run bin/rollback.sh to list them." >&2; exit 1; }

# Refused rather than restarted: a rollback with nothing to roll back must not look
# like one that worked.
[ "$TARGET" != "$CURRENT" ] \
	|| { echo "rollback: the pointer already names $TARGET — nothing to do." >&2; exit 0; }

echo "rollback: $CURRENT"
echo "      ->  $TARGET"
publish_pointer_and_restart "$TARGET"
