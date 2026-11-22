#!/bin/bash
# 部署新 jar（/app/ 放行修复）并做回归验证
set -u
echo "=== 备份现网 jar ==="
cp /vol1/smarthome/gateway/app.jar /vol1/smarthome/gateway/app.jar.bak && echo BACKUP_OK
ls -l /vol1/smarthome/gateway/app.jar /tmp/app-new.jar

echo "=== 落地新 jar ==="
cp /tmp/app-new.jar /vol1/smarthome/gateway/app.jar && echo JAR_COPIED

echo "=== recreate gateway ==="
cd /vol1/smarthome || exit 1
docker compose -f /vol1/smarthome/compose.yaml up -d --force-recreate gateway 2>&1
echo "up_rc=$?"

echo "=== 等待启动 ==="
sleep 55

echo "=== 基础健康 ==="
echo -n "health="; curl -s -o /dev/null -w '%{http_code}' -m 10 http://127.0.0.1:8090/actuator/health; echo
echo -n "tls8443="; curl -sk -o /dev/null -w '%{http_code}' -m 10 https://127.0.0.1:8443/actuator/health; echo
echo -n "ingress="; curl -s -m 10 http://127.0.0.1:8090/api/public/ingress; echo

echo "=== LAN 路径矩阵（重点：/app/ 应 200，鉴权接口仍应 401） ==="
for u in / /index.html /app /app/ /app/index.html /app/assets/index-BSmaQKwM.js /app/api/auth/status /api/auth/status /app/api/admin/host-status /api/admin/host-status /download/version.json /download/SmartHome.apk; do
  code=$(curl -s -o /dev/null -w '%{http_code}' -m 15 "http://192.168.31.164:8090$u")
  echo "  $u -> $code"
done

echo "=== 直连 8443 子路径 ==="
for u in / /app/ /app/index.html; do
  code=$(curl -s -o /dev/null -w '%{http_code}' -m 15 -6 -k "https://j3160-x7k2m9.dns.army:8443$u")
  echo "  $u -> $code"
done

echo "=== Funnel 外网入口 ==="
echo -n "funnel_root="; curl -s -o /dev/null -w '%{http_code}' -m 25 https://n1-ha.tailbd9532.ts.net/ ; echo
echo -n "funnel_app_code="; curl -s -o /dev/null -w '%{http_code}' -m 25 https://n1-ha.tailbd9532.ts.net/app/ ; echo
echo -n "funnel_app_loc="; curl -s -o /dev/null -w '%{redirect_url}' -m 25 https://n1-ha.tailbd9532.ts.net/app/ ; echo

echo "=== 健康门控日志 ==="
docker logs --since 3m smart-home-gateway 2>&1 | grep -i -E 'direct-path|ingress|Started GatewayApplication' | tail -6
exit 0
