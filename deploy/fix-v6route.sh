#!/usr/bin/env bash
# fix-v6route.sh -- 消除IPv6双默认路由竞争：关闭wlp3s0（服务器只用有线）+ 补装tcpdump + 刷新GUARD6
set -uo pipefail

echo '=== 1. install tcpdump ==='
export DEBIAN_FRONTEND=noninteractive
apt-get install -y -qq tcpdump 2>&1 | tail -1
command -v tcpdump && echo TCPDUMP_OK

echo '=== 2. disable wifi interface ==='
WIFICONN=$(nmcli -t -f NAME,DEVICE connection show --active | grep ':wlp3s0$' | cut -d: -f1)
echo "active wifi conn: [$WIFICONN]"
nmcli device disconnect wlp3s0 2>&1
# 永久禁止自动连接（含所有wifi配置）
for c in $(nmcli -t -f NAME,TYPE connection show | grep ':802-11-wireless$' | cut -d: -f1); do
  nmcli connection modify "$c" connection.autoconnect no 2>/dev/null && echo "autoconnect off: $c"
done
nmcli radio wifi off 2>&1
sleep 2

echo '=== 3. verify routes ==='
ip -6 route show default
echo '--- v4 default ---'
ip route show default
echo '--- link ---'
ip link show wlp3s0 | head -1

echo '=== 4. refresh GUARD6 ==='
cp /tmp/v6-firewall.sh /usr/local/sbin/v6-firewall.sh
bash /usr/local/sbin/v6-firewall.sh && echo GUARD6_REFRESHED
ip6tables -L GUARD6 -n | grep -c 'ACK ACK'

echo FIXDONE
