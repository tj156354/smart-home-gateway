#!/bin/bash
# jackett/webterm 是 fnOS 界面创建的 docker run 容器（无 compose dns 字段可改），
# 开机竞态可能抓到空 resolv.conf。每 5 分钟巡检：无 nameserver 才 docker restart
# （restart 会按主机当前 resolv.conf 重写容器 DNS，届时网络已就绪）。永不 recreate。
set -u
LOG=/vol1/smarthome/logs/dns-guard.log
for C in jackett webterm; do
  docker inspect -f '{{.State.Running}}' "$C" 2>/dev/null | grep -q true || continue
  if ! docker exec "$C" cat /etc/resolv.conf 2>/dev/null | grep -q '^nameserver'; then
    echo "$(date '+%F %T') $C empty resolv.conf -> restart" >>"$LOG"
    docker restart "$C" >>"$LOG" 2>&1
  fi
done
if [ -f "$LOG" ]; then
  tail -n 200 "$LOG" >"$LOG.tmp" && mv "$LOG.tmp" "$LOG"
fi
exit 0