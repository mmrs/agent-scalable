#!/usr/bin/env bash
#
# Dump the real database to output/backups/ and keep the newest seven. The free Atlas
# cluster has no backups of its own. Run daily by systemd/agent-backup.timer.
#
#   bin/backup-db.sh
#
# Restoring is in docs/installation.md, "The database backup".
set -euo pipefail
umask 077

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
DIR="$ROOT/output/backups"
KEEP=7
# mongodump comes from the image the tests already pull.
IMAGE=mongo:7.0.28

mkdir -p "$DIR"
tmp="$DIR/.partial"
trap 'rm -f "$tmp"' EXIT

# The URI goes in over stdin as a config file, so it is never in a process list. Written under
# a temp name and renamed, so a failed dump never counts as one of the seven. The image's own
# entrypoint switches to a user that cannot open /dev/stdin.
sed -n 's/^MONGO_URI: "\(.*\)"$/uri: "\1"/p' "$ROOT/secret/prod.yaml" \
	| docker run --rm -i --entrypoint mongodump "$IMAGE" --quiet --config=/dev/stdin \
		--db=agent-scalable --archive --gzip >"$tmp"
[ -s "$tmp" ] || { echo "bin/backup-db.sh: the dump is empty" >&2; exit 1; }

name="agent-scalable-$(date +%Y%m%d-%H%M%S).archive.gz"
mv "$tmp" "$DIR/$name"
ls -1t "$DIR"/agent-scalable-*.archive.gz | tail -n +$((KEEP + 1)) | xargs -r rm --
echo "backed up to output/backups/$name ($(du -h "$DIR/$name" | cut -f1))"
