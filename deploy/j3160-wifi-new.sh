#!/bin/bash
# J3160 无线备份线接入新路由器：SSID 与 PSK 均从主机 secrets 读取，脚本与仓库不持明文。
# 复用现有 wifi 连接配置，改 SSID+安全项后激活；有线仍是主线路。
# failover metric 与静态 IP 见 j3160-wifi-failover.sh（先本脚本后该脚本）。
# 安全：/vol1/smarthome/secrets/wifi.ssid 与 wifi.psk（chmod 600，带外创建），sudo 交互认证；
# 脚本与仓库不再持明文（明文曾入 2026-11-13 基线 git 历史，是否轮换由用户决策）。
set -e
PSK_FILE=/vol1/smarthome/secrets/wifi.psk
SSID_FILE=/vol1/smarthome/secrets/wifi.ssid
for f in "$PSK_FILE" "$SSID_FILE"; do
  if [ ! -r "$f" ]; then
    echo "ERR: $f 不存在或不可读，请先在主机带外创建（chmod 600）" >&2
    exit 1
  fi
done
PSK=$(cat "$PSK_FILE")
SSID=$(cat "$SSID_FILE")
CON='wugui&fish-wlp3s0'

echo ===BEFORE===
nmcli -t -f NAME,TYPE,DEVICE con show --active

# 改 SSID + WPA-PSK 密码（保持 ipv4 auto/DHCP）
sudo nmcli con mod "$CON" \
  802-11-wireless.ssid "$SSID" \
  802-11-wireless.mode infra \
  802-11-wireless-security.key-mgmt wpa-psk \
  802-11-wireless-security.psk "$PSK" \
  ipv4.method auto
echo MOD_OK

# 激活（失败不中断，继续看状态）
sudo nmcli con up "$CON" || echo CON_UP_FAILED
sleep 4

echo ===AFTER===
nmcli -t -f NAME,TYPE,DEVICE con show --active
echo ===WIFI_IP===
ip -4 addr show wlp3s0 | grep inet || echo NO_WIFI_IP
echo ===ROUTE_METRIC===
ip route | head -6
echo ===DONE===
