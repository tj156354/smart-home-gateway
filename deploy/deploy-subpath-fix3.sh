#!/bin/bash
# 部署第三版（相对转发补绝对路径 + 放行 /error），并撤掉临时 TRACE
set -u
ENVF=/vol1/smarthome/gateway/.env
TS=$(date +%Y%m%d-%H%M%S)

echo "=== 撤掉临时 Security TRACE ==="
cp "$ENVF" "$ENVF.bak.$TS"
sed -i '/^LOGGING_LEVEL_ORG_SPRINGFRAMEWORK_SECURITY=/d' "$ENVF"
grep -n 'LOGGING_LEVEL' "$ENVF" || echo "TRACE_REMOVED"

echo "=== 落地新 jar ==="
cp /tmp/app-new.jar /vol1/smarthome/gateway/app.jar && echo JAR_COPIED
md5sum /vol1/smarthome/gateway/app.jar

echo "=== recreate ==="
cd /vol1/smarthome || exit 1
docker compose -f /vol1/smarthome/compose.yaml up -d --force-recreate gateway 2>&1
echo "up_rc=$?"
sleep 55

echo "=== 健康 ==="
echo -n "health="; curl -s -o /dev/null -w '%{http_code}' -m 10 http://127.0.0.1:8090/actuator/health; echo
echo -n "tls8443="; curl -sk -o /dev/null -w '%{http_code}' -m 10 https://127.0.0.1:8443/actuator/health; echo
echo -n "ingress="; curl -s -m 10 http://127.0.0.1:8090/api/public/ingress; echo

echo "=== LAN 矩阵（/app/ 应 200；鉴权接口应仍 401；不存在路径应 404 而非 401） ==="
for u in / /index.html /app /app/ /app/index.html /app/assets/index-BSmaQKwM.js /app/api/auth/status /api/auth/status /app/api/admin/host-status /api/admin/host-status /no-such-page /app/no-such-page /download/version.json; do
  code=$(curl -s -o /dev/null -w '%{http_code}' -m 15 "http://192.168.31.164:8090$u")
  echo "  $u -> $code"
done

echo "=== /app/ 响应体前 80 字节（应为 HTML） ==="
curl -s -m 15 "http://192.168.31.164:8090/app/" | head -c 80; echo

echo "=== 直连 8443 ==="
for u in / /app/ /app/index.html; do
  echo -n "  $u -> "; curl -s -o /dev/null -w '%{http_code}' -m 15 -6 -k "https://j3160-x7k2m9.dns.army:8443$u"; echo
done

echo "=== Funnel 外网入口（302 目标应仍是 directUrl + /） ==="
echo -n "funnel_root="; curl -s -o /dev/null -w '%{http_code}' -m 25 https://n1-ha.tailbd9532.ts.net/ ; echo
echo -n "funnel_app_code="; curl -s -o /dev/null -w '%{http_code}' -m 25 https://n1-ha.tailbd9532.ts.net/app/ ; echo
echo -n "funnel_app_loc="; curl -s -o /dev/null -w '%{redirect_url}' -m 25 https://n1-ha.tailbd9532.ts.net/app/ ; echo
echo -n "funnel_app_noredir_code="; curl -s -o /dev/null -w '%{http_code}' -m 25 https://n1-ha.tailbd9532.ts.net/app/index.html ; echo

echo "=== 健康门控与 TRACE 撤销确认 ==="
docker logs --since 2m smart-home-gateway 2>&1 | grep -cE 'TRACE'
docker logs --since 2m smart-home-gateway 2>&1 | grep -iE 'direct-path|Started GatewayApplication' | tail -3
exit 0
