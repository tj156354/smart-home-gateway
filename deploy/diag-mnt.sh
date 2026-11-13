#!/bin/bash
# 诊断 /mnt 挂载传播：宿主与容器两侧 mountinfo 标志 + 容器 /proc/mounts 实况
echo ===HOST_MOUNTINFO===
grep -E ' /mnt | /mnt/usb' /proc/self/mountinfo
echo ===CONT_MOUNTS===
docker exec smart-home-gateway sh -c 'grep mnt /proc/mounts; echo ---FLAGS---; grep -E " /mnt | /mnt/usb" /proc/self/mountinfo'
echo ===DONE===
