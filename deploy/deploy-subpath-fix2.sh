#!/bin/bash
# 部署 /app/ 放行第二版 + 临时打开 Spring Security TRACE 以抓取真实被拒路径（验完即撤）
set -u
TS=$(date +%Y%m%d-%H%M%S)
ENVF=/vol1/smarthome/gateway/.env

echo "=== 备份 .env ==="
cp "$ENVF" "$ENVF.bak.$TS" && echo "ENV_BACKUP=$ENVF.bak.$TS"

echo "=== 临时加 TRACE ==="
if grep -q '^LOGGING_LEVEL_ORG_SPRINGFRAMEWORK_SECURITY=' "$ENVF"; then
  sed -i 's/^LOGGING_LEVEL_ORG_SPRINGFRAMEWORK_SECURITY=.*/LOGGING_LEVEL_ORG_SPRINGFRAMEWORK_SECURITY=TRACE/' "$ENVF"
else
  echo 'LOGGING_LEVEL_ORG_SPRINGFRAMEWORK_SECURITY=TRACE' >> "$ENVF"
fi
grep -n 'LOGGING_LEVEL' "$ENVF"

echo "=== 落地新 jar ==="
cp /vol1/smarthome/gateway/app.jar "/vol1/smarthome/gateway/app.jar.bak.$TS"
cp /tmp/app-new.jar /vol1/smarthome/gateway/app.jar && echo JAR_COPIED
md5sum /vol1/smarthome/gateway/app.jar

echo "=== recreate ==="
cd /vol1/smarthome || exit 1
docker compose -f /vol1/smarthome/compose.yaml up -d --force-recreate gateway 2>&1
echo "up_rc=$?"
sleep 55

echo "=== 健康 ==="
echo -n "health="; curl -s -o /dev/null -w '%{http_code}' -m 10 http://127.0.0.1:8090/actuator/health; echo

echo "=== 路径矩阵 ==="
for u in / /app /app/ /app/index.html /app/assets/index-BSmaQKwM.js /app/api/auth/status /app/api/admin/host-status /api/admin/host-status; do
  code=$(curl -s -o /dev/null -w '%{http_code}' -m 15 "http://192.168.31.164:8090$u")
  echo "  $u -> $code"
done

echo "=== 触发一次 /app/ 后抓 security TRACE ==="
curl -s -o /dev/null -m 15 "http://192.168.31.164:8090/app/"
sleep 2
docker logs --since 90s smart-home-gateway 2>&1 | grep -i -E 'security|authoriz|denied|/app' | tail -40
exit 0
