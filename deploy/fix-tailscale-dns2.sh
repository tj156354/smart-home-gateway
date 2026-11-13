#!/bin/bash
# 1) 用 COMPOSE_PROFILES 重建 tailscale 容器（该主机 compose 版本不认 up --profile 标志）
# 2) 校验 dns 生效 + Funnel 未丢 + 外网入口
# 3) 顺带排查 /apk/ 502（8091 是否有监听）与 /app/ 401 的路径矩阵
set -u
cd /vol1/smarthome || exit 1

echo "=== compose 版本 ==="
docker compose version 2>&1 | head -2

echo "=== 重建 tailscale（COMPOSE_PROFILES=cut） ==="
COMPOSE_PROFILES=cut docker compose -f /vol1/smarthome/compose.yaml up -d tailscale 2>&1
echo "up_rc=$?"
sleep 35

echo "=== 容器 DNS 与状态 ==="
docker inspect tailscale --format 'Dns={{.HostConfig.Dns}} state={{.State.Status}} started={{.State.StartedAt}}' 2>&1
docker exec tailscale cat /etc/resolv.conf 2>&1 | grep -E 'nameserver|Overrides'

echo "=== tailscale status ==="
docker exec tailscale tailscale status 2>&1

echo "=== funnel status ==="
docker exec tailscale tailscale funnel status 2>&1

echo "=== 跑一次 funnel-keep ==="
bash /vol1/smarthome/scripts/funnel-keep.sh; echo "keep_rc=$?"
docker exec tailscale tailscale serve status --json 2>&1 | tr -d ' \n\t' ; echo

echo "=== 外网入口实测 ==="
echo -n "funnel_root="; curl -s -o /dev/null -w '%{http_code}' -m 25 https://n1-ha.tailbd9532.ts.net/ ; echo
echo -n "funnel_app=";  curl -s -o /dev/null -w '%{http_code}' -m 25 https://n1-ha.tailbd9532.ts.net/app/ ; echo
echo -n "funnel_app_loc="; curl -s -o /dev/null -w '%{redirect_url}' -m 25 https://n1-ha.tailbd9532.ts.net/app/ ; echo
echo -n "funnel_apk=";  curl -s -o /dev/null -w '%{http_code}' -m 25 https://n1-ha.tailbd9532.ts.net/apk/ ; echo
echo -n "direct_root="; curl -s -o /dev/null -w '%{http_code}' -m 25 -6 -k https://j3160-x7k2m9.dns.army:8443/ ; echo
echo -n "direct_app=";  curl -s -o /dev/null -w '%{http_code}' -m 25 -6 -k https://j3160-x7k2m9.dns.army:8443/app/ ; echo

echo "=== 8091 是否有监听（/apk/ 后端） ==="
ss -ltnp 2>/dev/null | grep -E ':8091|:8090|:8443|:8123' || netstat -ltnp 2>/dev/null | grep -E ':8091|:8090|:8443|:8123'

echo "=== LAN 路径矩阵 ==="
for u in / /index.html /app /app/ /app/index.html /api/auth/status /download/SmartHome.apk; do
  code=$(curl -s -o /dev/null -w '%{http_code}' -m 10 "http://192.168.31.164:8090$u")
  echo "  $u -> $code"
done

echo "=== 网关最近日志（安全/入口相关） ==="
docker logs --since 3m smart-home-gateway 2>&1 | grep -i -E 'denied|401|ingress|direct-path|SubPath' | tail -10
exit 0
