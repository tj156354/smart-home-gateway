#!/bin/bash
# /vol1 存储链自愈：sda3 → md0(单盘RAID1) → LVM(trim_*) → /vol1。
# 硬死机曾写坏 md0 bitmap 超级块致阵列停摆、/vol1 丢失、docker 全灭（2026-12-09 实测）。
# root cron @reboot(sleep 150) + */5 巡检：/vol1 在位则零动作；缺失才重组阵列(去坏bitmap)+激活LV+挂载+拉docker。
set -u
export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
LOG=/var/log/vol1-rescue.log
mountpoint -q /vol1 && exit 0
echo "$(date '+%F %T') vol1 missing, attempting rescue" >>"$LOG"
if ! grep -q '^md0 : active' /proc/mdstat; then
  mdadm --stop /dev/md0 >>"$LOG" 2>&1
  mdadm --assemble --run --update=no-bitmap /dev/md0 /dev/sda3 >>"$LOG" 2>&1
fi
vgchange -ay >>"$LOG" 2>&1
LV=$(lvs --noheadings -o lv_path 2>/dev/null | grep trim_ | head -1 | tr -d ' ')
if [ -n "$LV" ]; then
  mkdir -p /vol1
  mount "$LV" /vol1 >>"$LOG" 2>&1
fi
if mountpoint -q /vol1; then
  systemctl reset-failed docker.service >>"$LOG" 2>&1
  systemctl start docker.service >>"$LOG" 2>&1
  echo "$(date '+%F %T') RESCUED vol1+docker" >>"$LOG"
else
  echo "$(date '+%F %T') RESCUE-FAILED" >>"$LOG"
fi
tail -n 200 "$LOG" >"$LOG.tmp" && mv "$LOG.tmp" "$LOG"
exit 0