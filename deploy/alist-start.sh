#!/bin/bash
# 手动拉起 fnOS 原生 AList（与 fnOS 启动方式一致：alist3 用户 + setsid 脱管）
setsid runuser -u alist3 -- /vol1/@appcenter/alist3/bin/alist server --data /vol1/@appdata/alist3 >/dev/null 2>&1 &
sleep 6
pgrep -af 'alist3/bin/alist server' || echo START_FAILED
ss -ltn | grep 5244 || echo PORT_DOWN
curl -s -m 5 -X POST http://127.0.0.1:5244/api/auth/login -H 'Content-Type: application/json' -d '{"username":"admin","password":"__REDACTED_ALIST__"}' | head -c 300
echo
# 清理我这边未落地的部署残留
rm -rf /vol1/smarthome/alist-bin /vol1/smarthome/alist /tmp/alist.tar.gz /tmp/deploy-alist.sh /tmp/alist-reset-pwd.sh
echo CLEANED
