#!/bin/bash
# 只读诊断 4：GUARD6 旧前缀来源 + 直连 000 的真实原因（A 记录 / IPv6 自连）
set -u
echo "=== 1. root crontab ==="
crontab -l 2>&1

echo "=== 2. 主机上所有 v6-firewall 副本 ==="
find /vol1/smarthome /root /usr/local /etc /opt -name "*v6-firewall*" -o -name "*v6fw*" 2>/dev/null | while read -r f; do
  echo "--- $f ($(stat -c '%y %s' "$f" 2>/dev/null)) ---"
  grep -n "ae00\|LAN6=" "$f" 2>/dev/null | head -5
done

echo "=== 3. 是否有 systemd 单元也在写防火墙 ==="
systemctl list-units --type=service --all 2>/dev/null | grep -i -E "v6|firewall|guard" | head -10
ls -l /etc/systemd/system/ 2>/dev/null | grep -i -E "v6|firewall" | head -5

echo "=== 4. install-v6fw 类安装脚本内容 ==="
for f in /vol1/smarthome/scripts/install-v6fw.sh /vol1/smarthome/install-v6fw.sh /root/install-v6fw.sh; do
  [ -f "$f" ] && { echo "--- $f ---"; cat "$f"; }
done

echo "=== 5. 当前 /vol1/smarthome/scripts/v6-firewall.sh 的 LAN6 段 ==="
sed -n '5,20p' /vol1/smarthome/scripts/v6-firewall.sh 2>&1

echo "=== 6. DNS 记录全貌（A / AAAA）==="
curl -s -m 8 -H "Accept: application/dns-json" "https://dns.alidns.com/resolve?name=j3160-x7k2m9.dns.army&type=A" | head -c 300; echo
curl -s -m 8 -H "Accept: application/dns-json" "https://dns.alidns.com/resolve?name=j3160-x7k2m9.dns.army&type=AAAA" | head -c 300; echo

echo "=== 7. 主机公网 IPv4 是什么 ==="
curl -4 -s -m 8 https://api.ipify.org 2>&1; echo

echo "=== 8. IPv6 直连自测（绕开 A 记录）==="
V6=$(ip -6 -o addr show dev enp2s0 scope global | awk '{print $4}' | cut -d/ -f1 | grep 'ff:fe' | head -1)
echo "stable_gua=$V6"
curl -6 -sk -m 10 -o /dev/null -w "  v6_literal=%{http_code} connect=%{time_connect} ssl=%{ssl_verify_result}\n" \
  "https://[$V6]:8443/actuator/health" 2>&1
curl -6 -sk -m 10 --resolve "j3160-x7k2m9.dns.army:8443:[$V6]" -o /dev/null \
  -w "  v6_sni=%{http_code} ssl=%{ssl_verify_result}\n" "https://j3160-x7k2m9.dns.army:8443/actuator/health" 2>&1

echo "=== 9. IPv4 直连自测（验证 A 记录是否是死路）==="
curl -4 -sk -m 8 -o /dev/null -w "  v4_code=%{http_code}\n" https://j3160-x7k2m9.dns.army:8443/actuator/health 2>&1

echo "=== 10. 默认解析顺序（curl 不加 -4/-6）==="
curl -s -m 12 -o /dev/null -w "  default_code=%{http_code} ip=%{remote_ip} time=%{time_total}\n" \
  https://j3160-x7k2m9.dns.army:8443/actuator/health 2>&1
echo DIAG4_DONE
