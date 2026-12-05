#!/bin/bash
# starts the voice relay (kept alive in a loop) and makes its port public so game clients can connect
cd "$(dirname "$0")/.."
pkill -f "node relay/relay.js" 2>/dev/null
setsid nohup bash -c 'while true; do PORT=8080 node relay/relay.js >> /tmp/relay.log 2>&1; sleep 1; done' > /dev/null 2>&1 < /dev/null &
sleep 3
for i in 1 2 3 4 5 6 7 8; do
  if gh codespace ports visibility 8080:public -c "$CODESPACE_NAME" >> /tmp/vis.log 2>&1; then echo "vis ok" >> /tmp/vis.log; break; fi
  echo "vis try $i failed name=$CODESPACE_NAME tok=${GITHUB_TOKEN:+set}" >> /tmp/vis.log; sleep 5
done
