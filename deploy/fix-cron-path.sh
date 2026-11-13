#!/bin/bash
# 修复 cron 不自愈：/etc/cron.d 任务默认 PATH 缺 /sbin，blkid 找不到导致 remount-usb 空转。
# 补 PATH 行后，卸掉现有 /mnt/usb 挂载，等 cron 下一分钟自愈，验证重启后能自动恢复。
set -e
printf 'PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin\n* * * * * root /vol1/smarthome/scripts/remount-usb.sh >/dev/null 2>&1\n' > /etc/cron.d/smarthome-usb
chmod 644 /etc/cron.d/smarthome-usb
echo ===NEWFILE===
cat /etc/cron.d/smarthome-usb
echo ===UMOUNT_FOR_TEST===
umount -l /mnt/usb/TJ || true
umount -l /mnt/usb/影音文件 || true
sleep 75
echo ===AFTER_CRON===
mount | grep '/mnt/usb' || echo NO_MOUNTS
echo ===CONTAINER===
docker exec smart-home-gateway sh -c 'ls /mnt/usb/TJ | head -2' || true
