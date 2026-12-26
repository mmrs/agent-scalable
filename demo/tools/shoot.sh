#!/bin/bash
# shoot.sh <workDir> [briefDay]  — every console and report picture of this folder, from the running demo
# server; the briefs are the ones stored on briefDay, today unless named.
set -e
cd "$(dirname "$0")"
work=$1; day=${2:-$(date +%F)}; month=$(date -d "$(date +%Y-%m-01) +1 month" +%Y-%m); app=/console/app
mkdir -p "$work"
docker exec -i agent-dev-mongo mongosh --quiet agent-scalable-fixtures < seed.js > /dev/null

both() { specs+=("$1-d|$2|1280|$3|$4" "$1-m|$2|390|$5|$4"); }
specs=()
for page in holdings reports transactions settings health session jobs activity profile; do
	both "$page" "$app/$page" 900 "" 844
done
both calendar "$app/calendar?month=$month" 900 "" 844
both holdings-detail "$app/holdings?stock=US67066G1040" 900 "" 844
both holdings-day "$app/holdings?stock=US67066G1040" 900 "[...document.querySelectorAll('button')].find(b => b.textContent.trim() === '24h').click()" 844
both settings-chat "$app/settings" 900 "[...document.querySelectorAll('.name')].find(b => b.textContent.includes('Telegram chat')).click(); setTimeout(() => document.getElementById('set-chat-provider').scrollIntoView({ block: 'center' }), 100)" 844
both drawer "$app/reports" 900 "document.querySelector(innerWidth < 600 ? '.tabs button' : '.fold').click()" 844
for report in portfolio pnl volume cash-flow projection earnings-reaction; do both "report-$report" "$app/reports/$report" full "" full; done
for brief in market portfolio; do both "brief-$brief" "$app/research/$brief/$day" full "" full; done
./capture.sh "$work" 0 "${specs[@]}"

specs=(); both settings-dark "$app/settings" 900 "" 844; both holdings-dark "$app/holdings" 900 "" 844
./capture.sh "$work" 1 "${specs[@]}"
node cdp.mjs "$work/signed-out" - 0 "login-d|/console/login|1280|900" "login-m|/console/login|390|844"

mv "$work"/signed-out/login-?.png "$work"/

console=../console; reports=../reports
for page in login drawer holdings holdings-detail holdings-day holdings-dark reports transactions calendar settings settings-chat settings-dark health session jobs activity profile; do
	python3 compose.py "$work/$page-d.png" "$work/$page-m.png" "$console/console-$page.png" console
done
while read -r page picture; do
	python3 compose.py "$work/$page-d.png" "$work/$page-m.png" "$reports/report-$picture.png" report
done <<'P'
report-portfolio portfolio-overview
report-pnl realized-pnl
report-volume trading-volume
report-cash-flow cash-flow
report-projection projection
report-earnings-reaction earnings-reaction
brief-market market-daily
brief-portfolio portfolio-brief
P
