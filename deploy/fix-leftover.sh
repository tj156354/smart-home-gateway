#!/usr/bin/env bash
set -x
tr -d '\r' < /tmp/remount-usb-new.sh > /vol1/smarthome/scripts/remount-usb.sh
chmod 755 /vol1/smarthome/scripts/remount-usb.sh
bash /vol1/smarthome/scripts/remount-usb.sh
echo RUN_OK
ls /mnt/usb
grep -c ' /mnt/usb/' /proc/mounts
docker exec smart-home-gateway ls /mnt/usb
echo FIX_DONE
