#!/bin/bash
# J3160 无线备份线接入新路由器：SSID 祐祐切克闹，密码 __REDACTED_WIFI_PSK__
# 复用现有 wifi 连接配置（已是 DHCP），改 SSID+安全项后激活；有线仍是主线路
set -e
PW=__REDACTED_SUDO__
S() { echo "$PW" | sudo -S "$@"; }
CON='wugui&fish-wlp3s0'

echo ===BEFORE===
nmcli -t -f NAME,TYPE,DEVICE con show --active

# 改 SSID + WPA-PSK 密码（保持 ipv4 auto/DHCP）
S nmcli con mod "$CON" \
  802-11-wireless.ssid '祐祐切克闹' \
  802-11-wireless.mode infra \
  802-11-wireless-security.key-mgmt wpa-psk \
  802-11-wireless-security.psk '__REDACTED_WIFI_PSK__' \
  ipv4.method auto
echo MOD_OK

# 激活（失败不中断，继续看状态）
S nmcli con up "$CON" || echo CON_UP_FAILED
sleep 4

echo ===AFTER===
nmcli -t -f NAME,TYPE,DEVICE con show --active
echo ===WIFI_IP===
ip -4 addr show wlp3s0 | grep inet || echo NO_WIFI_IP
echo ===ROUTE_METRIC===
ip route | head -6
echo ===DONE===
