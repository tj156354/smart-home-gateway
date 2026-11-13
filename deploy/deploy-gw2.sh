#!/usr/bin/env bash
# deploy-gw2.sh -- 热替换 app.jar 并 recreate 网关容器，回验 health 与下发入口 chunk
cp /tmp/app-new.jar /vol1/smarthome/gateway/app.jar && echo JAR_COPIED
cd /vol1/smarthome || exit 1
docker compose up -d --force-recreate gateway 2>&1 | tail -2
RM=$(command -v remount-usb.sh || true)
[ -z "$RM" ] && [ -f /vol1/smarthome/remount-usb.sh ] && RM=/vol1/smarthome/remount-usb.sh
if [ -n "$RM" ]; then REFRESH=1 bash "$RM" >/dev/null 2>&1 && echo REMOUNT_OK; fi
sleep 45
curl -s -o /dev/null -w 'health=%{http_code}\n' localhost:8090/actuator/health
curl -s localhost:8090/ | grep -o 'index-[A-Za-z0-9_-]*\.js' | head -1
echo DEPLOY_DONE
