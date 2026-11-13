#!/bin/bash
# J3160 无线备份线改 failover 形态（方案 P1-5）：
# 1) 高 metric（600 > 有线 100）避免同网段同 metric 双默认路由竞争（2026-11-11 教训：IPv6 约 25% 重传、大文件僵死）；
# 2) IPv4 改手动静态 .208，给壳候选一个不漂移的无线地址（DHCP 漂移曾致拔线后候选全灭）；
# 3) autoconnect yes，有线失联时自动接管。
# 用法：主机上以 root 或 sudo 交互执行；脚本不含任何密码。
set -e
CON='wugui&fish-wlp3s0'

echo ===BEFORE===
nmcli -t -f NAME,TYPE,DEVICE con show --active
ip route | head -4
ip -6 route show default || true

nmcli con mod "$CON" \
  ipv4.method manual \
  ipv4.addresses 192.168.31.208/24 \
  ipv4.gateway 192.168.31.1 \
  ipv4.dns 192.168.31.1 \
  ipv4.route-metric 600 \
  ipv6.route-metric 600 \
  connection.autoconnect yes
echo MOD_OK

nmcli con up "$CON" || echo CON_UP_FAILED
sleep 4

echo ===AFTER===
nmcli -t -f NAME,TYPE,DEVICE con show --active
ip -4 addr show wlp3s0 | grep inet || echo NO_WIFI_IP
echo ===ROUTE_METRIC===
ip route | head -6
ip -6 route show default || true
echo ===DONE===
