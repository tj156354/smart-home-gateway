#!/bin/bash
# 只读诊断 3：定位健康门控五个子检查里到底哪个静默返回 false
# 用法：printf '%s\n' "$PW" | ssh TJ@192.168.31.164 'sudo -S -p "" bash /tmp/diag-ingress3.sh'
set -u
G="docker exec smart-home-gateway"

echo "=== 1. keytool 加载 keystore（与 certValid 同一条 Java PKCS12 路径）==="
$G sh -c 'keytool -list -keystore /app/secrets/gateway.p12 -storepass "$SSL_KEYSTORE_PASSWORD" 2>&1 | head -10'

echo "=== 2. keytool 证书明细 ==="
$G sh -c 'keytool -list -v -keystore /app/secrets/gateway.p12 -storepass "$SSL_KEYSTORE_PASSWORD" 2>&1 | grep -E "Alias|Entry type|Owner|Valid" | head -8'

echo "=== 3. 容器内 DoH 多口径对照 ==="
$G sh -c 'curl -s -m 8 -H "Accept: application/dns-json" -o /dev/null -w "  default=%{http_code}\n" "https://dns.alidns.com/resolve?name=j3160-x7k2m9.dns.army&type=AAAA"'
$G sh -c 'curl -s -m 8 -A "Java-http-client/21.0.5" -H "Accept: application/dns-json" -o /dev/null -w "  java_ua=%{http_code}\n" "https://dns.alidns.com/resolve?name=j3160-x7k2m9.dns.army&type=AAAA"'
$G sh -c 'curl -s -m 8 --http1.1 -H "Accept: application/dns-json" -o /dev/null -w "  http11=%{http_code}\n" "https://dns.alidns.com/resolve?name=j3160-x7k2m9.dns.army&type=AAAA"'
$G sh -c 'curl -4 -s -m 8 -H "Accept: application/dns-json" -o /dev/null -w "  v4=%{http_code}\n" "https://dns.alidns.com/resolve?name=j3160-x7k2m9.dns.army&type=AAAA"'
$G sh -c 'curl -6 -s -m 8 -H "Accept: application/dns-json" -o /dev/null -w "  v6=%{http_code}\n" "https://dns.alidns.com/resolve?name=j3160-x7k2m9.dns.army&type=AAAA"'
$G sh -c 'curl -s -m 8 -H "Accept: application/dns-json" "https://dns.alidns.com/resolve?name=j3160-x7k2m9.dns.army&type=AAAA" | head -c 300; echo'

echo "=== 4. 容器内解析能力 ==="
$G sh -c 'getent hosts dns.alidns.com 2>&1 | head -4 || echo "  getent missing"'

echo "=== 5. 容器内自连 8443（对应 portOpen）==="
$G sh -c 'curl -sk -o /dev/null -w "  tls_local=%{http_code} connect=%{time_connect}\n" https://127.0.0.1:8443/actuator/health'

echo "=== 6. JVM 启动参数（是否有代理/IPv6 相关 -D）==="
$G sh -c 'tr "\0" " " < /proc/1/cmdline; echo'
$G java -version 2>&1 | head -2

echo "=== 7. 外置配置是否覆盖了 ingress ==="
ls -l /vol1/smarthome/gateway/config/ 2>&1
grep -rn -i -A8 "ingress" /vol1/smarthome/gateway/config/ 2>/dev/null | head -30
echo "--- 外置 logging 级别 ---"
grep -rn -i -A6 "logging" /vol1/smarthome/gateway/config/ 2>/dev/null | head -20

echo "=== 8. actuator 探测（可能被鉴权拦，看到什么算什么）==="
curl -s -m 6 -o /dev/null -w "  actuator_index=%{http_code}\n" http://127.0.0.1:8090/actuator
curl -s -m 6 -w "\n  env_redirect=%{http_code}\n" http://127.0.0.1:8090/actuator/env/ingress.redirect-enabled | head -c 400
curl -s -m 6 -w "\n  env_keystore=%{http_code}\n" http://127.0.0.1:8090/actuator/env/ingress.tls.keystore | head -c 400
curl -s -m 6 -o /dev/null -w "  scheduledtasks=%{http_code}\n" http://127.0.0.1:8090/actuator/scheduledtasks

echo "=== 9. 启动至今的 ingress 相关全部日志 ==="
docker logs smart-home-gateway 2>&1 | grep -i -E "direct-path|health check failed|IngressHealth|8443" | tail -15

echo "=== 10. 当前状态 ==="
date
curl -s -m 6 http://127.0.0.1:8090/api/public/ingress; echo
echo DIAG3_DONE
