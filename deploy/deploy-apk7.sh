#!/usr/bin/env bash
# deploy-apk7.sh -- jar 热替换 + build 7 APK/version.json 分发 + recreate + 回验（不动存储挂载）
set -x
cp /tmp/app-new.jar /vol1/smarthome/gateway/app.jar && echo JAR_COPIED
cp /tmp/SmartHome.apk /vol1/smarthome/apk/SmartHome.apk && echo APK_COPIED
cp /tmp/version.json /vol1/smarthome/apk/version.json && echo VER_COPIED
chmod 644 /vol1/smarthome/apk/SmartHome.apk /vol1/smarthome/apk/version.json
cd /vol1/smarthome || exit 1
docker compose up -d --force-recreate gateway 2>&1 | tail -2
sleep 40
curl -s -o /dev/null -w 'health=%{http_code}\n' localhost:8090/actuator/health
curl -s localhost:8090/ | grep -o 'index-[A-Za-z0-9_-]*\.js' | head -1
curl -s localhost:8090/download/version.json | head -3
echo
curl -s -o /dev/null -w 'apk_dl=%{http_code} size=%{size_download}\n' localhost:8090/download/SmartHome.apk
echo DEPLOY_APK7_DONE
