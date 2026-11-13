#!/bin/bash
# 只读诊断：定位直连健康门控 directHealthy=false 的卡点（需在 J3160 上以 root 执行）
# 用法：printf '%s\n' "$PW" | ssh TJ@192.168.31.164 'sudo -S -p "" bash /tmp/diag-ingress.sh'
set -u
C="docker exec smart-home-gateway"

echo "=== 1. host date / container date ==="
date
$C date

echo "=== 2. container /proc/net/if_inet6 (host netns 共享) ==="
$C cat /proc/net/if_inet6

echo "=== 3. container /etc/resolv.conf ==="
$C cat /etc/resolv.conf

echo "=== 4. container DoH 出网 (curl) ==="
$C curl -s -m 8 -H "Accept: application/dns-json" \
  "https://dns.alidns.com/resolve?name=j3160-x7k2m9.dns.army&type=AAAA"
echo "  curl_rc=$?"

echo "=== 5. container 本地 8443 ==="
$C curl -sk -o /dev/null -w "  tls_local=%{http_code}\n" https://127.0.0.1:8443/actuator/health

echo "=== 6. 容器内 ingress 相关 env (SSL_KEYSTORE_PASSWORD 只报长度) ==="
$C sh -c 'env | grep -E "^INGRESS_" | sort; echo "SSL_KEYSTORE_PASSWORD length=${#SSL_KEYSTORE_PASSWORD}"'

echo "=== 7. keystore 是否可读 ==="
$C sh -c 'ls -l /app/secrets/ 2>&1; head -c 4 /app/secrets/gateway.p12 | od -c | head -1'

echo "=== 8. 网关日志中 ingress / 健康翻转记录 ==="
docker logs --tail 3000 smart-home-gateway 2>&1 | grep -i -E "ingress|direct-path|keystore|SslHostConfig|Connector" | tail -25

echo "=== 9. 网关日志中的异常 ==="
docker logs --tail 3000 smart-home-gateway 2>&1 | grep -i -E "ERROR|Exception" | tail -15

echo "=== 10. 定时任务线程是否存在 ==="
$C sh -c 'ls /proc/1/task | wc -l'
docker exec smart-home-gateway sh -c 'cat /proc/1/status | grep -E "^Threads"'

echo "=== 11. 当前 ingress 状态 ==="
curl -s -m 6 http://127.0.0.1:8090/api/public/ingress
echo
echo "DIAG_DONE"
