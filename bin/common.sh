#!/usr/bin/env bash
#
# Shared by bin/deploy.sh, bin/rollback.sh and bin/run-prod.sh. Sourced, never run.
# Needs $ROOT set to the repository root.

# The JDK, pinned to a version rather than sdkman's `current` symlink — `current` is
# whatever `sdk default` last named, so a deploy could build the account's jar on a JDK
# nobody chose. Upgrading is an edit here. Callers decide what a miss means: a build
# must stop, a start must not.
JAVA_VERSION="26.0.2-amzn"
PINNED_JAVA_HOME="$HOME/.sdkman/candidates/java/$JAVA_VERSION"
if [ -x "$PINNED_JAVA_HOME/bin/java" ]; then
	export JAVA_HOME="$PINNED_JAVA_HOME"
	export PATH="$JAVA_HOME/bin:$PATH"
	JAVA_HOME_PINNED=1
else
	JAVA_HOME_PINNED=0
fi

DEPLOY_DIR="$ROOT/deploy"

# A symlink naming which timestamped jar is current, written only by deploy.sh and
# rollback.sh. The alarming name is aimed at humans tidying a directory of 52 MB files:
# deleting it drops the server back to running target/ at the next restart, which is
# quieter and worse than an obvious failure.
DEPLOY_POINTER="$DEPLOY_DIR/agent-scalable-do-not-delete.jar"
DEPLOY_JAR_GLOB="agent-server-*.jar"

# Enough that a jar which turns out bad days later still has predecessors on disk.
DEPLOY_KEEP=7

# Point the pointer at $1 (a bare filename in $DEPLOY_DIR) and restart.
#
# Staged under a temp name and renamed, never `ln -sfn` onto the live name: that
# unlinks before it creates, and an unattended 07:25 start could land in the gap.
# Relative target, so deploy/ stays movable and both writers agree on the shape.
publish_pointer_and_restart() {
	local name="$1" tmp="$DEPLOY_DIR/.pointer.$$.new"
	ln -sfn "$name" "$tmp"
	mv -T "$tmp" "$DEPLOY_POINTER"
	echo "restarting agent-scalable"
	systemctl --user restart agent-scalable
	systemctl --user is-active agent-scalable >/dev/null \
		|| { echo "unit is not active — journalctl --user -u agent-scalable" >&2; return 1; }
	# The journal names what actually started; the pointer only records intent.
	echo "unit active. What it started:"
	journalctl --user -u agent-scalable -b --no-pager | grep "bin/run-prod.sh: running" | tail -1
	echo "Markers:  journalctl --user -u agent-scalable -b | grep -E 'profile is active|Registered tools|Chat bridge up|Instrument table ready'"
}
