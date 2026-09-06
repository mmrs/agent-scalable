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

# Optional: the JDK may equally come from the system or an IDE.
if [ -s "$HOME/.sdkman/bin/sdkman-init.sh" ]; then
	# `set -u` is lifted across this one line: sdkman-init.sh reads variables it
	# has not set yet, so under -u it aborts on its own first line and takes the
	# launch with it. Restored immediately after — the strictness is wanted for
	# everything this script does itself.
	set +u
	# shellcheck disable=SC1091
	. "$HOME/.sdkman/bin/sdkman-init.sh"
	set -u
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

# Package, then exec the jar directly. Every start still builds the tree it runs —
# the freshness guarantee spring-boot:run gave — but Maven exits after packaging
# instead of staying resident as the JVM's parent for the life of the service.
#
# Verifying is a separate command on purpose. `./mvnw test` before deploying is the
# gate; a launcher that ran the suite would tempt someone to read a slow start as a
# passing build, and this script is what runs when the account is real.
./mvnw -q package -Dmaven.test.skip=true

# Newest match, resolved explicitly: a version bump leaves old jars in target/, and
# a glob handed straight to java would pass them all.
JAR="$(ls -t "$ROOT"/target/agent-server-*.jar | head -1)"
# Capped where the workload demonstrably fits (~456 MB RSS over a 7h run); left
# uncapped, G1 grows committed heap toward the default quarter-of-RAM ceiling.
exec java -Xmx512m -jar "$JAR" --spring.profiles.active=prod
