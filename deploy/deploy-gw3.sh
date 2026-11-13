#!/usr/bin/env bash
# deploy-gw3.sh -- jar 热替换 + 挂载脚本换新 + recreate + REFRESH 清挂 + 回验
set -x
cp /tmp/app-new.jar /vol1/smarthome/gateway/app.jar && echo JAR_COPIED
cp /tmp/remount-usb-new.sh /vol1/smarthome/scripts/remount-usb.sh && echo SCRIPT_COPIED
sed -i 's/\r$//' /vol1/smarthome/scripts/remount-usb.sh
chmod 755 /vol1/smarthome/scripts/remount-usb.sh
cd /vol1/smarthome || exit 1
docker compose up -d --force-recreate gateway 2>&1 | tail -2
REFRESH=1 bash /vol1/smarthome/scripts/remount-usb.sh && echo REFRESH_DONE
sleep 45
curl -s -o /dev/null -w 'health=%{http_code}\n' localhost:8090/actuator/health
curl -s localhost:8090/ | grep -o 'index-[A-Za-z0-9_-]*\.js' | head -1
echo --- MOUNTS_HOST ---
grep -c ' /mnt/usb/' /proc/mounts
ls /mnt/usb
echo --- MOUNTS_CONTAINER ---
docker exec smart-home-gateway sh -c 'grep -c " /mnt/usb/" /proc/mounts; ls /mnt/usb'
echo DEPLOY3_DONE
