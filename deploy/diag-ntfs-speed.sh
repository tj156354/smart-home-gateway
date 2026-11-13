#!/bin/bash
# 佐证视频流畅度：ntfs-3g 读盘速度 + CPU 规格
echo ===FIND_VIDEO===
V=$(find /mnt/usb -type f \( -iname '*.mp4' -o -iname '*.mkv' -o -iname '*.mov' \) -size +50M 2>/dev/null | head -1)
echo "FILE=$V"
echo ===NTFS3G_READ_100MB===
echo __REDACTED_SUDO__ | sudo -S dd if="$V" of=/dev/null bs=1M count=100 2>&1 | tail -1
echo ===CPU===
nproc
grep -m1 'model name' /proc/cpuinfo
echo ===DONE===
