#!/bin/bash
# 抓 /app/ 500 的完整栈
set -u
curl -s -o /tmp/app500.txt -m 15 "http://192.168.31.164:8090/app/"
echo "=== 响应体 ==="
cat /tmp/app500.txt; echo
sleep 2
echo "=== 服务端日志（近 2 分钟，含栈） ==="
docker logs --since 2m smart-home-gateway 2>&1 | grep -v -E 'TRACE|DEBUG o.s.security' | tail -60
exit 0
