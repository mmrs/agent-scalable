#!/usr/bin/env bash
#
# The whole agent on a simulated account: console, reports and MCP tools. No broker, no Telegram, no
# secrets; sign-in codes land in a mail catcher on this machine. Ctrl-C stops and removes everything.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"
. bin/common.sh

for tool in docker npm curl; do
	command -v "$tool" >/dev/null || { echo "demo: $tool is needed" >&2; exit 1; }
done
[ -z "$(docker ps -aq -f name=agent-demo-)" ] || { echo "demo: already running; docker stop agent-demo-mongo agent-demo-mail clears a leftover" >&2; exit 1; }

JAR=target/agent-server-0.0.1-SNAPSHOT.jar
TOKEN=demo-token-that-is-long-enough-32ch
MCP=http://127.0.0.1:8080/mcp

if [ ! -f "$JAR" ] || [ "${1:-}" = --build ]; then
	(cd frontend && npm ci --no-audit --no-fund --loglevel=error && NG_CLI_ANALYTICS=false npm run build --silent)
	rm -rf target/classes/static/console/app
	mkdir -p target/classes/static/console/app
	cp frontend/dist/* target/classes/static/console/app/
	./mvnw -q -DskipTests package
fi

SERVER=
stop() {
	[ -z "$SERVER" ] || { kill "$SERVER" 2>/dev/null; wait "$SERVER"; } || true
	docker stop agent-demo-mongo agent-demo-mail >/dev/null 2>&1 || true
}
trap stop EXIT
trap 'exit 130' INT TERM
docker run -d --rm -p 127.0.0.1:27018:27017 --name agent-demo-mongo mongo:7.0.28 >/dev/null
docker run -d --rm -p 127.0.0.1:1025:1025 -p 127.0.0.1:8025:8025 --name agent-demo-mail \
	axllent/mailpit:v1.29 >/dev/null

# The dev profile reads secret/dev.yaml when there is one, so every real channel is blanked here.
# Every day trades: the past totals are rebuilt from one read on a trading day, and a demo may start on a Sunday.
"${JAVA_HOME:+$JAVA_HOME/bin/}java" -jar "$JAR" --spring.profiles.active=dev \
	--agent.broker.fixtures=demo/fixtures --agent.monitor.enabled=false --agent.chat.enabled=false \
	--agent.research.portfolio.enabled=false --agent.research.market.enabled=false \
	--agent.market-hours.days=MONDAY,TUESDAY,WEDNESDAY,THURSDAY,FRIDAY,SATURDAY,SUNDAY \
	--MONGO_URI=mongodb://localhost:27018/agent-scalable --agent.security.token="$TOKEN" \
	--TELEGRAM_BOT_TOKEN= --TELEGRAM_CHAT_ID= --PUSH_VAPID_PRIVATE_KEY= \
	--CONSOLE_EMAIL=demo@example.com --CONSOLE_MAIL_USER=agent@example.com --CONSOLE_MAIL_PASSWORD=demo \
	--spring.mail.host=localhost --spring.mail.port=1025 \
	--spring.mail.properties.mail.smtp.auth=false \
	--spring.mail.properties.mail.smtp.starttls.enable=false \
	--spring.mail.properties.mail.smtp.starttls.required=false >target/demo.log 2>&1 &
SERVER=$!

for _ in $(seq 120); do
	grep -q 'Instrument table ready' target/demo.log && break
	kill -0 "$SERVER" 2>/dev/null || { echo "demo: the server stopped, see target/demo.log" >&2; exit 1; }
	sleep 1
done

call() {
	curl -sf "$MCP" -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
		-H 'Accept: application/json, text/event-stream' "${@:2}" -d "$1"
}
session="$(call '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"demo","version":"1"}}}' \
	-D - -o /dev/null | tr -d '\r' | sed -n 's/^mcp-session-id: //Ip')"
fill() {
	call '{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"'"$1"'","arguments":'"$2"'}}' \
		-H "Mcp-Session-Id: $session" >/dev/null || echo "demo: $1 failed, its page stays empty" >&2
}
fill ingest_refresh '{"dataset":"SNAPSHOT"}'
fill portfolio_backfill_prices '{"timeframe":"6m"}'
fill portfolio_backfill_cash '{}'
fill portfolio_backfill_income '{}'
fill portfolio_backfill_account_value '{}'

cat <<'TEXT'

  Console   http://127.0.0.1:7180   sign in as demo@example.com, "Send code by email"
  The code  http://127.0.0.1:8025
  Stop      Ctrl-C

TEXT
wait "$SERVER"
