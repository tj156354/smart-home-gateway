#!/bin/bash
# 修复容器 DNS 空文件（开机竞态）：装入写死 dns 的 compose，只重建 gateway，然后验证健康门控转真
# 用法：printf '%s\n' "$PW" | ssh TJ@192.168.31.164 'sudo -S -p "" bash /tmp/fix-container-dns.sh'
set -e
cd /vol1/smarthome

BAK="compose.yaml.bak.$(date +%Y%m%d-%H%M%S)"
cp compose.yaml "$BAK"
echo "BACKUP=$BAK"

sed -i 's/\r$//' /tmp/compose.new.yaml
cp /tmp/compose.new.yaml compose.yaml
docker compose -f /vol1/smarthome/compose.yaml config -q && echo YAML_OK

docker compose -f /vol1/smarthome/compose.yaml up -d --force-recreate gateway 2>&1 | tail -3
echo "--- waiting 55s for startup ---"
sleep 55

echo "=== container resolv.conf ==="
docker exec smart-home-gateway cat /etc/resolv.conf
echo "=== container DoH ==="
docker exec smart-home-gateway curl -s -m 8 -H "Accept: application/dns-json" \
  "https://dns.alidns.com/resolve?name=j3160-x7k2m9.dns.army&type=AAAA"; echo
echo "=== health ==="
curl -s -o /dev/null -w "health=%{http_code}\n" http://127.0.0.1:8090/actuator/health
curl -sk -o /dev/null -w "tls8443=%{http_code}\n" https://127.0.0.1:8443/actuator/health
echo "=== ingress ==="
curl -s http://127.0.0.1:8090/api/public/ingress; echo
echo "=== funnel 入口回归 ==="
curl -s -o /dev/null -w "funnel_nav=%{http_code} loc=%{redirect_url}\n" -H "Accept: text/html" https://n1-ha.tailbd9532.ts.net/app/
curl -s -o /dev/null -w "funnel_api=%{http_code}\n" https://n1-ha.tailbd9532.ts.net/app/api/public/ingress
curl -s -o /dev/null -w "lan=%{http_code}\n" http://127.0.0.1:8090/actuator/health
echo "=== ingress 日志 ==="
docker logs --tail 200 smart-home-gateway 2>&1 | grep -i -E "direct-path|health check failed" | tail -5
echo FIX_DONE
