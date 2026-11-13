#!/usr/bin/env bash
# deploy-apk8.sh -- 仅分发 build 8 APK/version.json（jar 与网页未动，不 recreate）
set -x
cp /tmp/SmartHome.apk /vol1/smarthome/apk/SmartHome.apk && echo APK_COPIED
cp /tmp/version.json /vol1/smarthome/apk/version.json && echo VER_COPIED
chmod 644 /vol1/smarthome/apk/SmartHome.apk /vol1/smarthome/apk/version.json
curl -s localhost:8090/download/version.json | head -3
echo
curl -s -o /dev/null -w 'apk_dl=%{http_code} size=%{size_download}\n' localhost:8090/download/SmartHome.apk
echo DEPLOY_APK8_DONE
