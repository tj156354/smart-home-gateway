#!/bin/bash
# 只读诊断 2：确认容器 DNS 空文件的波及范围 + Tailscale/Funnel 现状（步骤 D1 发现）
# 用法：printf '%s\n' "$PW" | ssh TJ@192.168.31.164 'sudo -S -p "" bash /tmp/diag-dns-ts.sh'
set -u

echo "=== host resolv.conf ==="
cat /etc/resolv.conf
echo "=== host resolvectl ==="
resolvectl status 2>/dev/null | head -15

echo "=== per-container nameserver count ==="
for c in $(docker ps --format '{{.Names}}'); do
  n=$(docker exec "$c" cat /etc/resolv.conf 2>/dev/null | grep -c '^nameserver')
  echo "$c -> nameserver_lines=$n"
  docker exec "$c" cat /etc/resolv.conf 2>/dev/null | grep '^nameserver' || echo "   (none / cannot read)"
done

echo "=== containers created-at ==="
docker ps --format '{{.Names}} | {{.Status}} | {{.CreatedAt}}'

echo "=== tailscale version ==="
docker exec tailscale tailscale version 2>&1 | head -2
echo "=== tailscale funnel status ==="
docker exec tailscale tailscale funnel status 2>&1
echo "=== tailscale serve status ==="
docker exec tailscale tailscale serve status 2>&1
echo "=== tailscale self (KeyExpiry/Online/IPs) ==="
docker exec tailscale tailscale status --json 2>/dev/null \
  | grep -E '"(KeyExpiry|Online|HostName|DNSName)"' | head -8
echo "DIAG2_DONE"
