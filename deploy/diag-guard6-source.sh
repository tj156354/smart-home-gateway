#!/bin/bash
# 只读发现 + 一次自愈执行：找出谁在跑旧 v6-firewall 副本，并用修好的脚本重建 GUARD6
set -u

echo "=== 1. 谁引用了 v6-firewall ==="
grep -rl "v6-firewall" /etc /usr/local /usr/lib/systemd /vol1/smarthome 2>/dev/null | head -20

echo "=== 2. cron 目录全览 ==="
ls -l /etc/cron.d/ 2>&1 | head -10
echo "--- /etc/crontab ---"
grep -v '^#' /etc/crontab 2>/dev/null | grep -v '^$' | head -10
echo "--- spool ---"
ls -l /var/spool/cron/crontabs/ 2>&1 | head -10
echo "--- 其他用户的 crontab 内容 ---"
for f in /var/spool/cron/crontabs/*; do [ -f "$f" ] && { echo "### $f"; grep -v '^#' "$f" | grep -v '^$'; }; done 2>/dev/null

echo "=== 3. rc.local / NM dispatcher / if-up.d ==="
cat /etc/rc.local 2>/dev/null | grep -v '^#' | grep -v '^$' | head -10
ls -l /etc/NetworkManager/dispatcher.d/ 2>/dev/null | head -10
ls -l /etc/network/if-up.d/ 2>/dev/null | head -10

echo "=== 4. cron 环境下 ip 是否可用 ==="
echo "which ip: $(command -v ip)"
echo "cron 默认 PATH 测试:"
env -i PATH=/usr/bin:/bin sh -c 'command -v ip || echo "  ip NOT in /usr/bin:/bin"'
echo "systemd/cron 单元 PATH:"
grep -rh '^PATH' /etc/cron.d/ /etc/crontab 2>/dev/null | head -3

echo "=== 5. 旧副本内容（确认它是 ae00 来源）==="
cat /usr/local/sbin/v6-firewall.sh 2>&1 | head -30

echo "=== 6. 手动执行修好的脚本，立即重建 GUARD6 ==="
bash /vol1/smarthome/scripts/v6-firewall.sh; echo "  run_rc=$?"
echo "--- GUARD6 now ---"
ip6tables -S GUARD6 | head -12
echo "--- MSSCLAMP6 ---"
ip6tables -t mangle -S MSSCLAMP6 2>&1 | head -4
echo DIAG5_DONE
