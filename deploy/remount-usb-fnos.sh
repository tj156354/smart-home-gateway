#!/bin/bash
# 外接存储自动挂载（fnOS 兼容版）：扫描所有外接分区统一暴露到 /mnt/usb/<盘名> 供网关文件管理器浏览。
# fnOS 会抢先自挂外接盘到 /vol00/...，此时改为 bind mount 复用其挂载；未挂载的分区直接挂载。
# 插几块认几块、不依赖固定盘符；拔出后清理失效挂载。cron 每分钟执行。
ROOT=/mnt/usb
mkdir -p "$ROOT"

# 0) REFRESH=1：先卸掉所有 $ROOT 下的挂载再重挂（发新挂载事件）。
# 用途：容器 recreate 后不会继承已存在的 bind（rslave 只传新事件），
# 部署重建容器后跑一次 REFRESH=1 让容器重新看见盘。
if [ "$REFRESH" = "1" ]; then
  awk -v r="$ROOT/" 'index($2, r) == 1 {print $2}' /proc/mounts | while IFS= read -r mp; do
    umount -l "$mp" 2>/dev/null
  done
  sleep 1
fi

# 1) 清理失效挂载：挂载点在 $ROOT 下但源设备已消失 -> 懒卸载并删空目录
awk -v r="$ROOT/" 'index($2, r) == 1 {print $1 "\t" $2}' /proc/mounts | while IFS="$(printf '\t')" read -r src mp; do
  if [ ! -e "$src" ]; then
    umount -l "$mp" 2>/dev/null
    rmdir "$mp" 2>/dev/null
  fi
done

# 2) 枚举所有带可挂载文件系统的磁盘分区
for dev in /dev/sd*[0-9] /dev/nvme*n[0-9]p[0-9]; do
  [ -e "$dev" ] || continue
  # 系统盘保护：J3160 的 sda1-3 是引导/系统/存储池，绝不碰
  case "$dev" in /dev/sda*) continue ;; esac
  fstype=$(blkid -o value -s TYPE "$dev" 2>/dev/null)
  case "$fstype" in
    ntfs | vfat | exfat | ext4 | ext3 | ext2) ;;
    *) continue ;;
  esac
  # 已被挂载的分区：在 $ROOT 下则跳过；在系统关键路径则跳过；否则 bind 复用
  # 注意：findmnt 输出会把空格转义成 \x20，必须用 lsblk 取真实路径
  existing=$(lsblk -no MOUNTPOINTS "$dev" 2>/dev/null | head -1)
  if [ -n "$existing" ]; then
    case "$existing" in
      $ROOT/*) continue ;;
      / | /vol1 | /vol1/* | /boot | /boot/* | /vol00) continue ;;
    esac
  fi
  label=$(blkid -o value -s LABEL "$dev" 2>/dev/null)
  uuid=$(blkid -o value -s UUID "$dev" 2>/dev/null)
  base=${label:-$uuid}
  [ -z "$base" ] && base=$(basename "$dev")
  base=$(echo "$base" | tr ' ' '_')
  mp="$ROOT/$base"
  # 同名挂载点已被别的设备占用 -> 追加设备名去重
  if findmnt -rn -M "$mp" >/dev/null 2>&1; then
    cur=$(findmnt -rn -M "$mp" -o SOURCE)
    [ "$cur" = "$dev" ] && continue
    mp="$ROOT/${base}_$(basename "$dev")"
    findmnt -rn -M "$mp" >/dev/null 2>&1 && continue
  fi
  mkdir -p "$mp"
  if [ -n "$existing" ]; then
    mount --bind "$existing" "$mp" 2>/dev/null || rmdir "$mp"
  elif [ "$fstype" = ntfs ]; then
    mount -t ntfs-3g -o rw "$dev" "$mp" 2>/dev/null || mount -o ro "$dev" "$mp" 2>/dev/null || rmdir "$mp"
  else
    mount "$dev" "$mp" 2>/dev/null || rmdir "$mp"
  fi
done
