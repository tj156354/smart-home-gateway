#!/bin/bash
# APK 分发链重建：建 /vol1/smarthome/apk 目录、compose 挂到容器 /app/apk:ro、recreate、REFRESH 补盘
set -e
PW=__REDACTED_SUDO__
S() { echo "$PW" | sudo -S "$@"; }
COMPOSE=/vol1/smarthome/compose.yaml
APKDIR=/vol1/smarthome/apk

# 1) 分发目录 + 放入安装包/清单
S mkdir -p "$APKDIR"
S cp /tmp/SmartHome.apk "$APKDIR/SmartHome.apk"
S cp /tmp/version.json "$APKDIR/version.json"
S chmod 644 "$APKDIR/SmartHome.apk" "$APKDIR/version.json"
echo ===APKDIR_LS===
S ls -la "$APKDIR"

# 2) compose 加挂载（幂等：已存在则跳过）
if S grep -q "$APKDIR:/app/apk" "$COMPOSE"; then
  echo COMPOSE_ALREADY_HAS_APK_MOUNT
else
  S cp "$COMPOSE" "$COMPOSE.bak.$(date +%s)"
  S sed -i "\#- /vol1/smarthome/gateway/logs:/app/logs#a\      - $APKDIR:/app/apk:ro" "$COMPOSE"
  echo COMPOSE_MOUNT_ADDED
fi
echo ===GATEWAY_VOLUMES===
S sed -n '/^  gateway:/,/^  homeassistant:/p' "$COMPOSE" | grep -E 'volumes:|- /|type:|source:|target:|propagation:'

# 3) recreate gateway
cd /vol1/smarthome
S docker compose -f "$COMPOSE" up -d --force-recreate gateway
sleep 40

# 4) recreate 后必跑 REFRESH 让容器重新看见外接盘
S env REFRESH=1 bash /vol1/smarthome/scripts/remount-usb.sh
sleep 2

# 5) 验证：health + 分发链 + 盘
echo ===VERIFY===
curl -s -m 5 -o /dev/null -w gw-health:%{http_code}\n http://127.0.0.1:8090/actuator/health
curl -s -m 5 -w ver-json:%{http_code}\n http://127.0.0.1:8090/download/version.json
curl -s -m 5 -o /dev/null -w apk-dl:%{http_code} size:%{size_download}\n http://127.0.0.1:8090/download/SmartHome.apk
echo ===DISKS===
S docker exec smart-home-gateway grep mnt /proc/mounts
echo ===ALL_DONE===
