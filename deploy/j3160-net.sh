#!/bin/bash
# J3160 网络重配：【已过时——光猫已改桥接、小米路由拨号，网段迁至 31.x，见 j3160-net-31x.sh】
# 旧配置存档：①有线接管 .183（保留 .164 双地址）②手机热点 Xiaomitj 改 DHCP（工地场景，热点网段随机，固定IP必坏）
WUUID=$(nmcli -t -f UUID,TYPE con show | grep 802-3-ethernet | head -1 | cut -d: -f1)
echo WIRED_UUID=$WUUID
nmcli con mod "$WUUID" ipv4.addresses "192.168.1.164/24,192.168.1.183/24" ipv4.gateway 192.168.1.1 ipv4.dns 192.168.1.1
nmcli con delete Xiaomitj 2>/dev/null
nmcli con add type wifi con-name Xiaomitj ifname wlp3s0 ssid Xiaomitj ipv4.method auto connection.autoconnect yes connection.autoconnect-priority 10 802-11-wireless-security.key-mgmt wpa-psk 802-11-wireless-security.psk __REDACTED_SUDO__
sleep 1
nmcli con up "$WUUID"
sleep 3
ip -4 addr show | grep inet
echo ===CONNECTIONS===
nmcli -t -f NAME,UUID,TYPE,AUTOCONNECT connection show
echo NET_RECONFIG_DONE
