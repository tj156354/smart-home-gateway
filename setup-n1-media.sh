#!/bin/bash
set -e
APP=/root/smart-home/gateway-app
UUID=F02699AE26997676

echo "== 1. fstab /mnt/media (UUID) =="
mkdir -p /mnt/media
if ! grep -q "$UUID" /etc/fstab; then
  echo "UUID=$UUID /mnt/media ntfs-3g defaults,nofail,uid=0,gid=0,umask=022 0 0" >> /etc/fstab
  echo "fstab entry added"
else
  echo "fstab entry already exists"
fi
mount -a || true
mountpoint -q /mnt/media && echo "/mnt/media mounted" || echo "WARN /mnt/media not mounted"

echo "== 2. disable USB autosuspend (prevent fake disconnect) =="
echo "options usbcore autosuspend=-1" > /etc/modprobe.d/usb-no-autosuspend.conf
echo -1 > /sys/module/usbcore/parameters/autosuspend 2>/dev/null || true
for d in /sys/bus/usb/devices/*/power/control; do echo on > "$d" 2>/dev/null || true; done
echo "usb autosuspend disabled"

echo "== 3. .env FILE_BROWSER_DIR=/mnt/media =="
if ! grep -q "FILE_BROWSER_DIR" "$APP/.env"; then
  echo "FILE_BROWSER_DIR=/mnt/media" >> "$APP/.env"
  echo "FILE_BROWSER_REQUIRE_MOUNT=true" >> "$APP/.env"
  echo ".env updated"
else
  echo ".env already has FILE_BROWSER_DIR"
fi

echo "== 4. rebuild container =="
cd "$APP"
docker compose up --build -d
sleep 4
docker ps --format '{{.Names}} {{.Status}}' | grep smart-home || true

echo "== 5. verify health =="
sleep 14
curl -s http://127.0.0.1:8090/actuator/health || true
echo ""

echo "== 6. container sees /mnt/media =="
docker exec smart-home-gateway sh -c 'ls /mnt/media; echo ---; grep /mnt/media /proc/mounts' || true
echo "== 7. fs status via api =="
docker exec smart-home-gateway sh -c 'wget -qO- http://127.0.0.1:8090/api/fs/status || true' 2>/dev/null || true
echo ""
echo "DONE_ALL"
