#!/bin/bash
# 抓 /app/ 请求前后的完整日志（异常头 + security 决策），定位 401 真正来源
set -u
echo "=== 清标记：记录当前日志行数 ==="
BEFORE=$(docker logs smart-home-gateway 2>&1 | wc -l)
echo "before_lines=$BEFORE"

echo "=== 触发请求 ==="
echo -n "  /app/ -> "; curl -s -o /tmp/appresp.txt -w '%{http_code}' -m 15 "http://192.168.31.164:8090/app/"; echo
echo -n "  body: "; head -c 100 /tmp/appresp.txt; echo
echo -n "  /app/index.html -> "; curl -s -o /dev/null -w '%{http_code}' -m 15 "http://192.168.31.164:8090/app/index.html"; echo
echo -n "  / -> "; curl -s -o /dev/null -w '%{http_code}' -m 15 "http://192.168.31.164:8090/"; echo
sleep 2

echo "=== 新增日志（全文，去掉纯 at 栈行以便看头部） ==="
docker logs smart-home-gateway 2>&1 | tail -n +$((BEFORE+1)) | grep -v -E '^\s+at |^\s+\.\.\. [0-9]+ (common frames omitted)' | tail -80
exit 0
