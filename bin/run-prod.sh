#!/usr/bin/env bash
#
# Start the agent server against the real account.
#
#   bin/run-prod.sh
#
# Two things have to be right before the JVM starts, and getting either wrong
# produces a server that looks healthy and is quietly missing half its function.
#
# THE ENVIRONMENT. Spring can read the credentials from secret/prod.yaml on its
# own, so it starts happily either way — but the `claude` process the chat
# backend spawns cannot. It inherits this shell's environment and expands
# ${AGENT_TOKEN} out of it to authenticate against .mcp.json. Left unexported,
# Spring is satisfied, the bearer is empty, and chat reports the agent's own MCP
# server as unreachable with nothing pointing at the cause.
#
# THE PATH. This runs as a non-login shell, so none of the profile lines that
# normally build PATH are read. Every missing entry becomes a different
# misleading symptom:
#
#   ~/.local/bin   -> sc            absent: every broker read fails and the
#                                   agent reports "CLI NOT INSTALLED", which
#                                   reads as a missing install rather than a
#                                   missing directory
#   homebrew       -> claude        absent: the chat bot consumes questions and
#                                   answers nothing at all, silently
#   sdkman         -> java, maven   absent: nothing starts
#
# Both failures are slow to diagnose, which is why this script is in the
# repository rather than in somebody's home directory.
set -euo pipefail

# The repository root, from this script's own location — so it works from any
# working directory and on any machine, rather than a path baked in here.
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

# Homebrew lives in three places depending on the machine: Linux, Apple silicon,
# Intel Mac. All three are listed rather than detected — a missing directory on
# PATH costs nothing, and detection is one more thing to be wrong.
export PATH="$HOME/.local/bin:/home/linuxbrew/.linuxbrew/bin:/opt/homebrew/bin:/usr/local/bin:$PATH"

# The pinned JDK first; sdkman's `current` is whatever `sdk default` last named, and
# the account should not change JVM because someone switched versions elsewhere.
# Warned about rather than fatal, unlike in bin/deploy.sh: a start has no artifact to
# get wrong, and a server up on a near-enough JVM beats one down over a renamed
# directory.
# shellcheck disable=SC1091
. "$ROOT/bin/common.sh"
if [ "$JAVA_HOME_PINNED" != "1" ]; then
	echo "bin/run-prod.sh: JDK $JAVA_VERSION missing at $PINNED_JAVA_HOME — using PATH java." >&2
	if [ -s "$HOME/.sdkman/bin/sdkman-init.sh" ]; then
		# `set -u` lifted across this line: sdkman-init.sh reads variables it has not
		# set yet and aborts under -u, taking the launch with it.
		set +u
		# shellcheck disable=SC1091
		. "$HOME/.sdkman/bin/sdkman-init.sh"
		set -u
	fi
fi

SECRETS="$ROOT/secret/prod.yaml"
if [ ! -f "$SECRETS" ]; then
	echo "bin/run-prod.sh: $SECRETS is missing." >&2
	echo "Copy secret/prod.yaml.example and fill it in; it is gitignored." >&2
	exit 1
fi

# Flat KEY: "value" lines only, which is the shape prod.yaml has. Anything else
# in the file is ignored rather than guessed at. Values are assigned, never eval'd:
# eval re-parsed each value through the shell, so a secret containing $(...) or
# backticks would have been EXECUTED by the launcher that exists to protect it.
while IFS= read -r assignment; do
	key="${assignment%%:*}"
	value="${assignment#*: }"
	value="${value#\"}"
	value="${value%\"}"
	export "$key=$value"
done < <(grep -E '^[A-Z_]+: ".*"$' "$SECRETS")

for required in MONGO_URI AGENT_TOKEN; do
	if [ -z "${!required:-}" ]; then
		echo "bin/run-prod.sh: $required is empty in $SECRETS." >&2
		exit 1
	fi
done

# Named, not silently skipped: the server runs without them, and the failure
# shows up later as a bot that never answers rather than as a missing key.
# MONGO_CHAT_URI here rather than above: empty is a valid posture — chat answers without any
# database access — but it is indistinguishable from a forgotten secret, and every question
# that needs a collection comes back with nothing.
for expected in TELEGRAM_BOT_TOKEN TELEGRAM_CHAT_ID FINNHUB_API_KEY MONGO_CHAT_URI; do
	if [ -z "${!expected:-}" ]; then
		echo "bin/run-prod.sh: $expected is empty — the feature it powers will be off." >&2
	fi
done

# `agy` is warned about like the others, not required: it powers one chat provider, and a
# server without it answers everything through claude. Missing, it surfaces only when someone
# runs /use antigravity and reads the reason out of background_status.
for tool in sc claude agy; do
	command -v "$tool" >/dev/null 2>&1 \
		|| echo "bin/run-prod.sh: $tool is not on PATH — see the header for what that breaks." >&2
done

# Run what was deployed, not what is checked out. This script no longer packages: it
# used to, and every start rebuilt the tree it ran — which made the working directory a
# deploy path, and starts are not all deliberate (the host power-cycles and this unit
# comes back by itself around 07:25). Traded on 17.09.2026 for the opposite property.
# bin/deploy.sh publishes into output/deploy/; nothing else writes there.
DEPLOYED="$DEPLOY_POINTER"

# The fallback must stay: a start finding no published jar has to bring the account up
# anyway, and target/ is the only other place a jar lives. Loud, because running the
# build tree is the old behaviour and nobody should discover it by reading the source.
if [ -L "$DEPLOYED" ] || [ -f "$DEPLOYED" ]; then
	JAR="$(readlink -f "$DEPLOYED")"
else
	JAR="$(ls -t "$ROOT"/target/$DEPLOY_JAR_GLOB 2>/dev/null | head -1)"
	echo "bin/run-prod.sh: no $DEPLOYED — falling back to the build tree at" \
		"${JAR:-<none found>}. Run bin/deploy.sh to publish a confirmed jar." >&2
fi

[ -n "${JAR:-}" ] && [ -f "$JAR" ] \
	|| { echo "bin/run-prod.sh: no jar to run, in output/deploy/ or target/. Run bin/deploy.sh." >&2; exit 1; }

echo "bin/run-prod.sh: running $JAR on $(java -version 2>&1 | head -1)" >&2
# Capped where the workload demonstrably fits (~456 MB RSS over a 7h run); left
# uncapped, G1 grows committed heap toward the default quarter-of-RAM ceiling.
exec java -Xmx512m -jar "$JAR" --spring.profiles.active=prod
