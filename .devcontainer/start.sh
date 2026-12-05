#!/bin/bash
# starts the voice relay (keeps it alive) and makes its port public so game clients can connect
cd "$(dirname "$0")/.."
pkill -f relay/relay.js 2>/dev/null
( while true; do PORT=8080 node relay/relay.js >> /tmp/relay.log 2>&1; sleep 1; done ) &
disown
sleep 3
for i in 1 2 3 4 5 6; do gh codespace ports visibility 8080:public -c "$CODESPACE_NAME" >> /tmp/vis.log 2>&1 && break; sleep 5; done
