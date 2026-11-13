#!/usr/bin/env bash
# deploy-all.sh -- jar 热替换 + APK/version.json 分发 + 回验（在 J3160 上以 sudo 执行）
set -x
bash /tmp/deploy-gw2.sh
cp /tmp/SmartHome.apk /vol1/smarthome/apk/SmartHome.apk && echo APK_COPIED
cp /tmp/version.json /vol1/smarthome/apk/version.json && echo VER_COPIED
chmod 644 /vol1/smarthome/apk/SmartHome.apk /vol1/smarthome/apk/version.json
ls -l /vol1/smarthome/apk/
REFRESH=1 bash /vol1/smarthome/scripts/remount-usb.sh >/dev/null 2>&1 && echo REMOUNT_OK
curl -s -o /dev/null -w 'ver_json=%{http_code}\n' localhost:8090/download/version.json
curl -s localhost:8090/download/version.json
echo
curl -s -o /dev/null -w 'apk_dl=%{http_code} size=%{size_download}\n' localhost:8090/download/SmartHome.apk
echo DEPLOY_ALL_DONE
