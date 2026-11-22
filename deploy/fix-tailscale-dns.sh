#!/bin/bash
# 重建 tailscale 容器以应用 compose 里新增的 dns: 固定解析（修复 Docker 启动竞态导致的空 resolv.conf）
# 前置：直连 8443 路径已健康（directHealthy=true），Funnel 短暂中断不影响外网访问
# 安全边界：不执行 tailscale up / logout / serve；只做 compose up -d 重建 + 只读校验 + funnel-keep 重申
set -u
cd /vol1/smarthome || exit 1

echo "=== 重建前 Funnel 状态 ==="
docker exec tailscale tailscale funnel status 2>&1

echo "=== compose up -d --profile cut tailscale ==="
docker compose -f /vol1/smarthome/compose.yaml up -d --profile cut tailscale 2>&1
echo "up_rc=$?"

echo "=== 等待 tailscaled 上线 ==="
sleep 30

echo "=== 容器 resolv.conf ==="
docker exec tailscale cat /etc/resolv.conf 2>&1

echo "=== HostConfig.Dns ==="
docker inspect tailscale --format '{{.HostConfig.Dns}} state={{.State.Status}} started={{.State.StartedAt}}' 2>&1

echo "=== tailscale status ==="
docker exec tailscale tailscale status 2>&1

echo "=== tailscale ip -4/-6 ==="
docker exec tailscale tailscale ip -4 2>&1
docker exec tailscale tailscale ip -6 2>&1

echo "=== funnel status ==="
docker exec tailscale tailscale funnel status 2>&1

echo "=== serve status --json ==="
docker exec tailscale tailscale serve status --json 2>&1

echo "=== 跑一次 funnel-keep（漂移则自动重申） ==="
bash /vol1/smarthome/scripts/funnel-keep.sh; echo "keep_rc=$?"
echo "=== 再查 funnel status ==="
docker exec tailscale tailscale funnel status 2>&1

echo "=== 外网入口实测 ==="
echo -n "funnel_nav=";  curl -s -o /dev/null -w '%{http_code}' -m 25 https://n1-ha.tailbd9532.ts.net/app/ ; echo
echo -n "funnel_root="; curl -s -o /dev/null -w '%{http_code}' -m 25 https://n1-ha.tailbd9532.ts.net/ ; echo
echo -n "funnel_apk=";  curl -s -o /dev/null -w '%{http_code}' -m 25 https://n1-ha.tailbd9532.ts.net/apk/ ; echo
echo -n "direct_nav=";  curl -s -o /dev/null -w '%{http_code}' -m 25 -6 -k https://j3160-x7k2m9.dns.army:8443/app/ ; echo
echo -n "lan_nav=";     curl -s -o /dev/null -w '%{http_code}' -m 15 http://192.168.31.164:8090/app/ ; echo

echo "=== 网关健康门控最新日志 ==="
docker logs --since 3m smart-home-gateway 2>&1 | grep -i -E 'ingress|direct-path' | tail -5

echo "=== funnel-keep 日志尾部 ==="
tail -n 6 /vol1/smarthome/logs/funnel.log
exit 0
