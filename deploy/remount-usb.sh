#!/bin/bash
# 外接存储自动挂载（fnOS 兼容版）：扫描所有外接分区统一暴露到 /mnt/usb/<盘名> 供
# 网关文件管理器浏览。fnOS 会抢先自挂外接盘到 /vol00/...，此时改为 bind mount 复用其挂载；
# 未挂载的分区直接挂载。插几块认几块、不依赖固定盘符；拔出后清理失效挂载。cron 每分钟执行。
#
# 并发与幂等防护（2026-11-11 重写起因：线上出现同盘叠挂两层 + _sdb1 后缀重复挂载点，
# 文件页盘数与总容量翻倍）：
#  - flock 互斥：cron 每分钟一次与手动 REFRESH 可能重叠，ntfs-3g 挂载耗时数秒，
#    两批同时判定“未挂载”就会往同一目录叠挂第二层；
#  - 每轮先自愈：叠挂压回一层、同源多挂载点只留无后缀正规目录、源设备消失的懒卸载；
#  - 挂载前再核一次目标挂载点，已挂同源设备则跳过，杜绝任何路径下的重复挂载。
# 探针缓存：blkid 对无文件系统分区不写缓存、每次真读盘，cron 每分钟扫会唤醒硬盘致休眠失效；
# 故按分区身份缓存探针结果（含空分区），存 /run 重启自清，REFRESH=1 清缓存重探。
ROOT=/mnt/usb
mkdir -p "$ROOT"
CACHE=/run/remount-usb-probe.cache

exec 9>/run/remount-usb.lock
flock -n 9 || exit 0

# 0) REFRESH=1：先卸掉所有 $ROOT 下的挂载再重挂（发新挂载事件）。
# 用途：容器 recreate 后不会继承已存在的 bind（rslave 只传新事件），
# 部署重建容器后跑一次 REFRESH=1 让容器重新看见盘。
if [ "$REFRESH" = "1" ]; then
  rm -f "$CACHE"
  awk -v r="$ROOT/" 'index($2, r) == 1 {print $2}' /proc/mounts | while IFS= read -r mp; do
    umount -l "$mp" 2>/dev/null
  done
  sleep 1
fi

# 1) 自愈清理（均在 $ROOT 下操作，不碰系统挂载）
#  a) 叠挂压层：同一挂载点在 /proc/mounts 出现多次 -> 逐层卸载只留一层
awk -v r="$ROOT/" 'index($2, r) == 1 {c[$2]++} END {for (mp in c) if (c[mp] > 1) print mp "\t" c[mp]}' /proc/mounts |
while IFS="$(printf '\t')" read -r mp n; do
  i=1
  while [ "$i" -lt "$n" ]; do
    umount "$mp" 2>/dev/null || umount -l "$mp" 2>/dev/null
    i=$((i + 1))
  done
done
#  b) 同源重复挂载：同一设备挂在 $ROOT 下多个目录 -> 只留首个（无后缀正规目录），其余懒卸+删目录
declare -A KEEP
while IFS="$(printf '\t')" read -r src mp; do
  if [ -z "${KEEP[$src]+x}" ]; then KEEP[$src]=$mp; continue; fi
  umount -l "$mp" 2>/dev/null
  rmdir "$mp" 2>/dev/null
done < <(awk -v r="$ROOT/" 'index($2, r) == 1 {print $1 "\t" $2}' /proc/mounts)
#  c) 失效挂载：源设备已消失 -> 懒卸载并删空目录，避免访问挂死
awk -v r="$ROOT/" 'index($2, r) == 1 {print $1 "\t" $2}' /proc/mounts | while IFS="$(printf '\t')" read -r src mp; do
  if [ ! -e "$src" ]; then
    umount -l "$mp" 2>/dev/null
    rmdir "$mp" 2>/dev/null
  fi
done
#  d) 卸载后的空目录残留（叠挂/后缀挂载点卸完后只剩空壳）：直接删除，
#     否则文件页按目录渲染卡片会多出空的“存储设备”。rmdir 只删空目录，误判也无损。
for d in "$ROOT"/*/; do
  [ -d "$d" ] || continue
  mp="${d%/}"
  findmnt -rn -M "$mp" >/dev/null 2>&1 && continue
  rmdir "$mp" 2>/dev/null
done

# 2) 枚举所有带可挂载文件系统的磁盘分区
for dev in /dev/sd*[0-9] /dev/nvme*n[0-9]p[0-9]; do
  [ -e "$dev" ] || continue
  # 系统盘保护：J3160 的 sda1-3 是引导/系统/存储池，绝不碰
  case "$dev" in /dev/sda*) continue ;; esac
  name=$(basename "$dev")
  key="$name:$(cat "/sys/class/block/$name/start" 2>/dev/null):$(cat "/sys/class/block/$name/size" 2>/dev/null)"
  line=$(awk -F'\t' -v k="$key" '$1==k{print; exit}' "$CACHE" 2>/dev/null)
  if [ -n "$line" ]; then
    IFS="$(printf '\t')" read -r _ fstype label uuid <<<"$line"
  else
    fstype=$(blkid -o value -s TYPE "$dev" 2>/dev/null)
    label=$(blkid -o value -s LABEL "$dev" 2>/dev/null)
    uuid=$(blkid -o value -s UUID "$dev" 2>/dev/null)
    printf '%s\t%s\t%s\t%s\n' "$key" "$fstype" "$label" "$uuid" >>"$CACHE"
  fi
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
  base=${label:-$uuid}
  [ -z "$base" ] && base=$(basename "$dev")
  base=$(echo "$base" | tr ' ' '_')
  mp="$ROOT/$base"
  # 目标目录已挂着同一设备 -> 已就位，跳过（幂等）
  cur=$(findmnt -rn -M "$mp" -o SOURCE 2>/dev/null)
  [ "$cur" = "$dev" ] && continue
  # 同名挂载点被别的设备占用 -> 追加设备名去重（不同盘同卷标才走这里）
  if [ -n "$cur" ]; then
    mp="$ROOT/${base}_$(basename "$dev")"
    cur2=$(findmnt -rn -M "$mp" -o SOURCE 2>/dev/null)
    [ "$cur2" = "$dev" ] && continue
    [ -n "$cur2" ] && continue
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
exit 0
