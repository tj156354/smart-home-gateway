#!/bin/bash
# 重置 fnOS 原生 AList 的 admin 密码（停服离线改库，再等 fnOS 守护拉回）
set -x
OLDPID=$(cat /vol1/@appdata/alist3/alist3.pid 2>/dev/null || pgrep -f 'alist3/bin/alist' | head -1)
echo OLDPID=$OLDPID
kill $OLDPID
sleep 4
pgrep -af 'alist3/bin/alist' || echo ALIST_DOWN
sudo -u alist3 /vol1/@appcenter/alist3/bin/alist admin set __REDACTED_ALIST__ --data /vol1/@appdata/alist3
sleep 20
pgrep -af 'alist3/bin/alist' || echo NOT_RESTARTED
ss -ltn | grep 5244 || echo PORT_DOWN
