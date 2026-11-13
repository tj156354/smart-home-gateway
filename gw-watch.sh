#!/bin/bash
# 网关看门狗：每分钟探测健康接口，连续 3 次失败自动重启容器并留痕
LOG=/var/log/gw-watch.log
FAILFILE=/tmp/gw-fail-count
if curl -sf -m 5 http://127.0.0.1:8090/actuator/health >/dev/null 2>&1; then
  rm -f "$FAILFILE"
  exit 0
fi
n=$(cat "$FAILFILE" 2>/dev/null || echo 0)
n=$((n+1))
echo "$n" > "$FAILFILE"
echo "$(date '+%F %T') health fail #$n load=$(cat /proc/loadavg | cut -d' ' -f1-3)" >> "$LOG"
if [ "$n" -ge 3 ]; then
  echo "$(date '+%F %T') restarting smart-home-gateway" >> "$LOG"
  docker restart smart-home-gateway >> "$LOG" 2>&1
  rm -f "$FAILFILE"
fi
tail -2000 "$LOG" > "$LOG.tmp" && mv "$LOG.tmp" "$LOG"
