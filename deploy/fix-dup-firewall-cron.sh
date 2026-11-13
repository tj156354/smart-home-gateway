#!/bin/bash
# 1) 清理 /etc/crontab 中指向旧硬编码副本的重复 v6-firewall 注册
# 2) 旧副本改为转发到唯一权威脚本（保留路径以兼容遗留引用）
# 3) 立即重建 GUARD6
# 4) 步骤 C1：最小范围免密 sudoers，只允许重启网关容器
set -e
TS=$(date +%Y%m%d-%H%M%S)

echo "=== A. 清理 /etc/crontab 旧条目 ==="
cp /etc/crontab "/etc/crontab.bak.$TS"
echo "backup=/etc/crontab.bak.$TS"
echo "命中行数: $(grep -c '/usr/local/sbin/v6-firewall.sh' /etc/crontab || true)"
sed -i '\#/usr/local/sbin/v6-firewall.sh#d' /etc/crontab
echo "--- 清理后 /etc/crontab 有效行 ---"
grep -v '^#' /etc/crontab | grep -v '^$' || echo "(无)"

echo "=== B. 旧副本改为转发 ==="
cp /usr/local/sbin/v6-firewall.sh "/usr/local/sbin/v6-firewall.sh.bak.$TS"
cat > /usr/local/sbin/v6-firewall.sh <<'EOF'
#!/bin/bash
# 2026-11-13 废弃：本副本曾硬编码 LAN6='240e:35c:3f09:ae00::/64'，PD 前缀轮换后失效，
# 且与 /vol1/smarthome/scripts/v6-firewall.sh 通过两处 cron 互相覆盖 GUARD6。
# 唯一权威实现在 /vol1；保留本路径只为兼容任何遗留引用。
exec /vol1/smarthome/scripts/v6-firewall.sh "$@"
EOF
chmod 755 /usr/local/sbin/v6-firewall.sh
cat /usr/local/sbin/v6-firewall.sh

echo "=== C. 立即重建 GUARD6 ==="
bash /vol1/smarthome/scripts/v6-firewall.sh
ip6tables -S GUARD6 | grep -E 'GUARD6 -s' || true

echo "=== D. 最小免密 sudoers（步骤 C1）==="
printf 'TJ ALL=(root) NOPASSWD: /usr/bin/docker restart smart-home-gateway\n' > /tmp/gwrestart.sudoers
chmod 0440 /tmp/gwrestart.sudoers
visudo -c -f /tmp/gwrestart.sudoers
install -m 0440 -o root -g root /tmp/gwrestart.sudoers /etc/sudoers.d/smarthome-gw-restart
visudo -c
rm -f /tmp/gwrestart.sudoers
ls -l /etc/sudoers.d/smarthome-gw-restart
echo FIX2_DONE
