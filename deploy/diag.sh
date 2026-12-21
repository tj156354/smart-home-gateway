#!/usr/bin/env bash
# 一站式只读体检：主机负载/磁盘/挂载、网关健康与入口、相册索引进度、IPv6 防火墙自检。
# 不改任何东西、不需要 sudo（加 --logs 时才用 ssh -t 交互 sudo 取容器日志）。
# 用法: ./deploy/diag.sh <user@主机IP> [--logs]
set -eu

HOST="${1:?用法: ./deploy/diag.sh <user@主机IP> [--logs]}"
LOGS=0
[ "${2:-}" = "--logs" ] && LOGS=1
SSH="ssh -o BatchMode=yes -o ConnectTimeout=10"

echo "===== 主机"
$SSH "$HOST" 'date "+%F %T %Z"; uptime; df -h / /vol1 | tail -2; echo "-- 媒体盘挂载:"; findmnt -n -o SOURCE,TARGET,FSTYPE | grep "/mnt/usb" || echo "（无外接盘挂载）"'

echo "===== 网关"
$SSH "$HOST" 'curl -s -o /dev/null -w "ingress=%{http_code}\n" http://127.0.0.1:8090/api/public/ingress; curl -s http://127.0.0.1:8090/api/public/ingress; echo; curl -s http://127.0.0.1:8090/actuator/health; echo'

echo "===== 相册索引（只读）"
$SSH "$HOST" 'sqlite3 "file:/mnt/usb/.album/album.db?mode=ro" "select (select count(*) from photo) photos, (select count(*) from photo where emb is not null) emb, (select count(*) from photo where scene is not null) scene, (select count(*) from photo where faces_at is not null) face_scanned, (select count(*) from person) persons, (select count(*) from doc_label) doc_labels; select v from index_meta where k=\"last_run\";" 2>/dev/null || echo "（索引库不可读：外接盘未挂载？）"'

echo "===== IPv6 防火墙自检"
$SSH "$HOST" 'tail -2 /vol1/smarthome/logs/v6-firewall.log 2>/dev/null || echo "（无自检日志：cron 未生效？）"'

if [ "$LOGS" = 1 ]; then
  echo "===== 容器状态与近期日志（交互 sudo）"
  ssh -t "$HOST" 'sudo bash -c "docker ps --format \"{{.Names}}\t{{.Status}}\"; echo; docker logs --tail 20 smart-home-gateway"'
fi
