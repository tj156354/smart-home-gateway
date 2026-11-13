#!/bin/bash
# 修 v6-firewall cron 长期空转：cron 的 PATH 不含 /usr/sbin，ip6tables/ip 全部 command not found。
# 步骤：备份旧脚本 → 装新脚本（显式 PATH + 自检落日志）→ 用 cron 同款精简环境实跑验证 → 改 crontab。
set -u
S=/vol1/smarthome/scripts/v6-firewall.sh
NEW=/tmp/v6-firewall.new.sh

echo "=== 备份并安装新脚本 ==="
cp -a "$S" "${S}.bak.$(date +%Y%m%d%H%M%S)"
sed -i 's/\r$//' "$NEW"
install -m 711 -o TJ -g Users "$NEW" "$S"
ls -l "$S"; ls -l /vol1/smarthome/scripts/v6-firewall.sh.bak.* 2>/dev/null | tail -3
head -12 "$S"

echo "=== 用 cron 同款精简环境实跑（env -i，PATH=/usr/bin:/bin） ==="
env -i PATH=/usr/bin:/bin HOME=/root SHELL=/bin/sh /bin/bash "$S"
echo "cron_env_rc=$?"

echo "=== 自检日志 ==="
tail -5 /vol1/smarthome/logs/v6-firewall.log 2>&1

echo "=== 规则确认 ==="
ip6tables -S INPUT 2>/dev/null | grep GUARD6
ip6tables -S GUARD6 2>/dev/null | wc -l
ip6tables -t mangle -S PREROUTING 2>/dev/null | grep MSSCLAMP6
ip6tables -L GUARD6 -v -n 2>/dev/null | sed -n '3,6p'

echo "=== 更新 root crontab（@reboot 延迟 120s，避开 dockerd 启动期清表） ==="
crontab -l 2>/dev/null > /tmp/cron.cur
grep -v 'v6-firewall.sh' /tmp/cron.cur > /tmp/cron.new
cat >> /tmp/cron.new <<'EOF'
*/5 * * * * /vol1/smarthome/scripts/v6-firewall.sh >/dev/null 2>&1
@reboot sleep 120; /vol1/smarthome/scripts/v6-firewall.sh >/dev/null 2>&1
EOF
crontab /tmp/cron.new && echo "crontab_installed"
crontab -l 2>/dev/null

echo "=== cron 服务与历史执行痕迹 ==="
pgrep -a cron 2>/dev/null | head -3
grep -h 'v6-firewall\|CRON' /var/log/syslog 2>/dev/null | tail -5
exit 0
