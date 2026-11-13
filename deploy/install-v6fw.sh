#!/bin/bash
# 安装 v6-firewall.sh 到 /usr/local/sbin 并挂 cron 自愈（幂等）
set -u
sed -i 's/\r$//' /tmp/v6-firewall.sh
install -m 755 /tmp/v6-firewall.sh /usr/local/sbin/v6-firewall.sh
/usr/local/sbin/v6-firewall.sh
if ! grep -q v6-firewall /etc/crontab; then
  echo '*/5 * * * * root /usr/local/sbin/v6-firewall.sh >/dev/null 2>&1' >> /etc/crontab
  echo '@reboot root /usr/local/sbin/v6-firewall.sh >/dev/null 2>&1' >> /etc/crontab
fi
grep v6-firewall /etc/crontab
ip6tables -L GUARD6 -n
echo FW_DONE
