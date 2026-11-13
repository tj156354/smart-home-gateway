#!/bin/bash
# 重建 homeassistant + mosquitto 以应用 compose 里固定的 dns:（修 Docker 开机 DNS 竞态）
# 数据均在 bind mount（config/data），重建不丢配置；zigbee2mqtt 未在运行，仅记录其 DNS 待生效
set -u
cd /vol1/smarthome || exit 1

echo "=== 重建前状态 ==="
for c in homeassistant mosquitto; do
  docker inspect "$c" --format "  $c Dns={{.HostConfig.Dns}} started={{.State.StartedAt}}" 2>&1
done
echo "  mosquitto 持久化文件:"; ls -l /vol1/smarthome/mosquitto/data 2>/dev/null | head -5 | sed 's/^/    /'

echo "=== recreate（compose 检测到 dns 变更会自动重建） ==="
docker compose -f /vol1/smarthome/compose.yaml up -d homeassistant mosquitto 2>&1
echo "up_rc=$?"

echo "=== 等待启动（HA 冷启动较慢） ==="
sleep 100

echo "=== 容器 DNS 生效确认 ==="
for c in homeassistant mosquitto smart-home-gateway tailscale; do
  docker inspect "$c" --format "  $c Dns={{.HostConfig.Dns}} state={{.State.Status}} started={{.State.StartedAt}}" 2>&1
done
echo "  HA resolv.conf:"; docker exec homeassistant cat /etc/resolv.conf 2>&1 | grep -E 'nameserver|Overrides' | sed 's/^/    /'
echo "  mosquitto resolv.conf:"; docker exec mosquitto cat /etc/resolv.conf 2>&1 | grep -E 'nameserver|Overrides' | sed 's/^/    /'

echo "=== 服务可用性 ==="
for i in 1 2 3 4 5 6; do
  ha=$(curl -s -o /dev/null -w '%{http_code}' -m 8 http://127.0.0.1:8123/)
  echo "  try$i HA(8123)=$ha"
  [ "$ha" = "200" ] || [ "$ha" = "302" ] && break
  sleep 20
done
echo -n "  MQTT(1883) 监听: "; ss -ltn 2>/dev/null | grep -q ':1883' && echo YES || echo NO
echo -n "  MQTT(9001) 监听: "; ss -ltn 2>/dev/null | grep -q ':9001' && echo YES || echo NO
echo -n "  HA 容器内解析 external: "; docker exec homeassistant python3 -c "import socket;print(socket.gethostbyname('dns.alidns.com'))" 2>&1 | head -1
echo -n "  mosquitto 容器内解析: "; docker exec mosquitto nslookup dns.alidns.com 2>&1 | tail -2 | head -1

echo "=== mosquitto 日志尾部 ==="
docker logs --since 3m mosquitto 2>&1 | tail -8 | sed 's/^/  /'

echo "=== HA 日志尾部（错误筛查） ==="
docker logs --since 3m homeassistant 2>&1 | grep -iE 'error|unable|failed' | tail -8 | sed 's/^/  /'

echo "=== 网关侧回归（HA 联动与入口） ==="
echo -n "  gateway health="; curl -s -o /dev/null -w '%{http_code}' -m 10 http://127.0.0.1:8090/actuator/health; echo
echo -n "  api/auth/status="; curl -s -o /dev/null -w '%{http_code}' -m 10 http://127.0.0.1:8090/api/auth/status; echo
echo -n "  ingress="; curl -s -m 10 http://127.0.0.1:8090/api/public/ingress; echo
echo -n "  funnel_root(HA via Funnel)="; curl -s -o /dev/null -w '%{http_code}' -m 25 https://n1-ha.tailbd9532.ts.net/; echo
echo -n "  funnel_app="; curl -s -o /dev/null -w '%{http_code}' -m 25 https://n1-ha.tailbd9532.ts.net/app/; echo
echo -n "  direct_root="; curl -s -o /dev/null -w '%{http_code}' -m 25 -6 -k https://j3160-x7k2m9.dns.army:8443/; echo

echo "=== 全部容器 DNS 总览（收尾） ==="
for c in $(docker ps --format '{{.Names}}'); do
  printf '  %-22s %s\n' "$c" "$(docker inspect "$c" --format '{{.HostConfig.Dns}}' 2>/dev/null)"
done

echo "=== 重启后 IPv6 直连链路复核（23:47 主机重启过） ==="
GUA=$(ip -6 -o addr show dev enp2s0 scope global 2>/dev/null | grep -v temporary | grep -v deprecated | awk '{print $4}' | cut -d/ -f1 | grep 'ff:fe' | head -1)
echo "  当前稳定 GUA=${GUA:-取不到}"
echo -n "  dynv6 AAAA="; curl -s -m 10 -H 'accept: application/dns-json' 'https://dns.alidns.com/resolve?name=j3160-x7k2m9.dns.army&type=AAAA' | grep -o '"data":"[^"]*"' | head -1; echo
echo -n "  tls8443_via_GUA="; curl -s -o /dev/null -w '%{http_code}' -m 20 -k --resolve "j3160-x7k2m9.dns.army:8443:[$GUA]" https://j3160-x7k2m9.dns.army:8443/; echo
echo -n "  GUARD6 计数="; ip6tables -L GUARD6 -v -n 2>/dev/null | tail -4 | tr '\n' '|'; echo
exit 0
