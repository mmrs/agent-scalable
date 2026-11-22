#!/bin/bash
# capture.sh <outDir> <dark 0|1> specs...  — seeds a fresh demo sign-in, then captures in one browser run
cd "$(dirname "$0")"
read -r SER HASH COOKIE < <(python3 -c '
import secrets,hashlib,base64
s=secrets.token_hex(8); t=secrets.token_hex(16)
print(s, hashlib.sha256(t.encode()).hexdigest(), base64.b64encode(f"{s}:{t}".encode()).decode().rstrip("="))')
docker exec agent-dev-mongo mongosh --quiet agent-scalable-fixtures --eval "db.console_sign_ins.deleteMany({}); db.console_sign_ins.insertOne({_id:'$SER',username:'demo@example.com',tokenHash:'$HASH',startedAt:new Date(),lastUsedAt:new Date(),expiresAt:new Date(Date.now()+30*864e5),device:'Mac · Chrome',_class:'capital.scalable.agent.console.entity.SignInEntity'})" >/dev/null
out=$1; dark=$2; shift 2
node cdp.mjs "$out" "$COOKIE" "$dark" "$@"
