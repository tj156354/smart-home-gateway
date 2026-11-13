#!/bin/bash
# 只读诊断：外网网页下载卡住 + APP 连不上（IPv6 直连链路 vs Funnel）
echo "=== 1. global v6 addrs (对比 APP 存的地址是否已轮换) ==="
ip -6 addr show scope global
echo "=== 2. v6 default route ==="
ip -6 route show default
echo "=== 3. v6 egress ping alidns ==="
ping -6 -c 3 -W 2 2400:3200::1 2>&1 | tail -2
echo "=== 4. GUARD6 / MSSCLAMP6 counters ==="
ip6tables -L GUARD6 -n -v 2>/dev/null | head -25
ip6tables -L -n 2>/dev/null | grep -E 'GUARD6|MSSCLAMP6' | head -10
echo "=== 5. tailscale status / serve(funnel) ==="
tailscale status 2>&1 | head -6
tailscale serve status 2>&1 | head -25
echo "=== 6. listen ports ==="
ss -ltn | grep -E ':(8090|8443|443|80) '
echo "=== 7. docker containers ==="
docker ps --format '{{.Names}} {{.Status}}' 2>&1 | head -6
echo "=== 8. gateway fs/download logs (120m) ==="
GW=$(docker ps --format '{{.Names}}' | grep -i -m1 -E 'gate|smart')
echo "GW=$GW"
docker logs --since 120m "$GW" 2>&1 | grep -iE 'fs/(ticket|content|zip)|download|ERROR' | tail -40
echo "=== 9. established :8090 right now (看外网手机连接) ==="
ss -tn state established '( sport = :8090 )' | head -15
echo "=== 10. self curl over v6 ==="
V6=$(ip -6 addr show scope global | grep -oE 'inet6 [0-9a-f:]+' | awk '{print $2}' | head -1)
echo "V6=$V6"
curl -g -s -o /dev/null -w 'HEALTH6=%{http_code} time=%{time_total}\n' "http://[$V6]:8090/api/health" --max-time 10
echo DIAG_DONE
