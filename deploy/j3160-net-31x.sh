#!/bin/bash
# J3160 网段迁移：光猫已桥接、小米 BE3600 Pro 做主路由（31.x），
# 旧配置 192.168.1.x + 网关 1.1 已失效 → 有线改 31.164/31.183 静态，WiFi 改 DHCP。
# 本脚本执行会切断当前 SSH（IP 变了），必须 nohup 后台跑，日志 /tmp/mig31.log
PW=__REDACTED_SUDO__
S() { echo "$PW" | sudo -S "$@"; }
WUUID=$(S nmcli -t -f UUID,TYPE con show | grep 802-3-ethernet | head -1 | cut -d: -f1)
echo WUUID=$WUUID
S nmcli con mod "$WUUID" ipv4.addresses "192.168.31.164/24,192.168.31.183/24" ipv4.gateway 192.168.31.1 ipv4.dns 192.168.31.1
echo WIRED_MOD=$?
# 家里 WiFi（SSID wugui&fish，现由小米路由器发出，客户端拿 31.x DHCP）
S nmcli con mod "wugui&fish" ipv4.method auto ipv4.addresses "" ipv4.gateway "" ipv4.dns "" && echo WIFI_MOD=ok || echo WIFI_MOD=skip
S nmcli con up "$WUUID" || true
sleep 4
ip -4 addr show | grep inet
ping -c 2 -W 2 192.168.31.1 && echo GW_OK
ping -c 2 -W 3 baidu.com && echo INTERNET_OK
echo MIG_DONE
