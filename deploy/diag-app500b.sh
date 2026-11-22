#!/bin/bash
set -u
curl -s -o /dev/null -m 15 "http://192.168.31.164:8090/app/"
sleep 2
echo "=== 异常头（ERROR/Exception 行 + 前 12 行栈） ==="
docker logs --since 90s smart-home-gateway 2>&1 | grep -n -E 'ERROR|WARN|^[a-zA-Z0-9_.]*(Exception|Error)' | head -20
echo "=== 首个异常块上下文 ==="
docker logs --since 90s smart-home-gateway 2>&1 | grep -A 12 -m 3 -E 'Servlet\.service|Exception|Error' | head -60
exit 0
