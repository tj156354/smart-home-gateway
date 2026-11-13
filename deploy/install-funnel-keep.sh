#!/bin/bash
# 安装 funnel-keep.sh + root cron，并做一次 FORCE=1 演练验证重申命令不会关掉 Funnel
set -u
TS=$(date +%Y%m%d-%H%M%S)
SRC=/tmp/funnel-keep.sh

sed -i 's/\r$//' "$SRC"
install -d -m 755 /vol1/smarthome/scripts
if [ -f /vol1/smarthome/scripts/funnel-keep.sh ]; then
  cp /vol1/smarthome/scripts/funnel-keep.sh "/vol1/smarthome/scripts/funnel-keep.sh.bak.$TS"
fi
install -m 755 "$SRC" /vol1/smarthome/scripts/funnel-keep.sh
bash -n /vol1/smarthome/scripts/funnel-keep.sh && echo "SYNTAX OK"

echo "=== 演练前 serve status ==="
docker exec tailscale tailscale serve status --json

echo "=== 第一次运行（配置正确，应只记录状态变化行） ==="
bash /vol1/smarthome/scripts/funnel-keep.sh; echo "rc=$?"

echo "=== FORCE=1 演练（强制重申一次） ==="
FORCE=1 bash /vol1/smarthome/scripts/funnel-keep.sh; echo "rc=$?"

echo "=== 演练后 serve status ==="
docker exec tailscale tailscale serve status --json

echo "=== 演练后 funnel status ==="
docker exec tailscale tailscale funnel status

echo "=== 演练后本机实测外网入口 ==="
echo -n "funnel_nav="; curl -s -o /dev/null -w '%{http_code}' -m 20 https://n1-ha.tailbd9532.ts.net/app/ ; echo
echo -n "funnel_api="; curl -s -o /dev/null -w '%{http_code}' -m 20 https://n1-ha.tailbd9532.ts.net/app/api/admin/host-status ; echo
echo -n "direct_self="; curl -s -o /dev/null -w '%{http_code}' -m 20 -6 https://j3160-x7k2m9.dns.army:8443/api/admin/host-status -k ; echo

echo "=== funnel-keep 日志 ==="
tail -n 20 /vol1/smarthome/logs/funnel.log

echo "=== 安装 cron（root，保留已有条目） ==="
crontab -l 2>/dev/null > /tmp/cron.cur
if grep -q 'funnel-keep.sh' /tmp/cron.cur; then
  echo "cron already present, skip"
else
  cp /tmp/cron.cur "/tmp/cron.bak.$TS"
  { cat /tmp/cron.cur; echo '*/10 * * * * /bin/bash /vol1/smarthome/scripts/funnel-keep.sh >/dev/null 2>&1'; } > /tmp/cron.new
  crontab /tmp/cron.new && echo "cron installed"
fi
echo "=== root crontab ==="
crontab -l 2>/dev/null
exit 0
