#!/usr/bin/env bash
#
# Publish a confirmed jar and restart the real account's server.
#
#   bin/deploy.sh            test, build, publish, restart
#   bin/deploy.sh --no-test  skip the suite, for code already proven
#
# The only thing that writes output/deploy/. bin/run-prod.sh reads it and never builds, so the
# account runs what someone deliberately published — not what happens to be checked out
# when the host powers on at 07:25. That frees the working tree to hold unfinished work,
# which is the property to preserve if this script is ever changed.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck disable=SC1091
. "$ROOT/bin/common.sh"
cd "$ROOT"

# Fatal here, a warning in run-prod.sh: a wrong JDK is a wrong artifact.
[ "$JAVA_HOME_PINNED" = "1" ] || {
	echo "deploy: JDK $JAVA_VERSION missing at $PINNED_JAVA_HOME." >&2
	echo "        sdk install java $JAVA_VERSION, or update bin/common.sh." >&2
	exit 1
}
echo "deploy: building on $JAVA_VERSION"

# One command, so the gate lives in the lifecycle that produces the artifact: no green
# suite, no jar, and set -e stops before output/deploy/ is touched. Not -q — a deploy is when
# someone should see which tests ran. Docker must be up; the database tests fail rather
# than skip without it, which is wanted.
if [ "${1:-}" = "--no-test" ]; then
	# -DskipTests, not -Dmaven.test.skip: tests still compile, so a deploy cannot
	# succeed against a suite that no longer builds against the code it covers.
	echo "deploy: --no-test given, not running the suite" >&2
	./mvnw package -DskipTests
else
	./mvnw package
fi

BUILT="$(ls -t "$ROOT"/target/$DEPLOY_JAR_GLOB | head -1)"
[ -n "$BUILT" ] || { echo "deploy: package produced no jar" >&2; exit 1; }

mkdir -p "$DEPLOY_DIR"
NAME="$(basename "${BUILT%.jar}")-$(date -u +%Y%m%d-%H%M%S).jar"

# Copied to a partial name and renamed in: a reader must never find a truncated jar
# under a name that looks finished.
cp "$BUILT" "$DEPLOY_DIR/.$NAME.partial"
mv -T "$DEPLOY_DIR/.$NAME.partial" "$DEPLOY_DIR/$NAME"
echo "deploy: published $NAME"

# Never prune by age alone: the running JVM holds its jar open, and each kept jar is a
# rollback target for bin/rollback.sh.
ls -t "$DEPLOY_DIR"/$DEPLOY_JAR_GLOB 2>/dev/null | tail -n +$((DEPLOY_KEEP + 1)) | while read -r old; do
	echo "deploy: pruning $(basename "$old")"
	rm -f "$old"
done

publish_pointer_and_restart "$NAME"
