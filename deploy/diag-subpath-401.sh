#!/bin/bash
# 只读定性：确认 /app/ 401 是授权拒绝（网关自定义入口点 JSON），以及子路径下静态资源是否可达
set -u
B=http://192.168.31.164:8090
echo "=== /app/ 响应体与头 ==="
curl -s -D - -m 10 "$B/app/" | head -20
echo
echo "=== 路径矩阵（含静态资源与鉴权对照） ==="
for u in / /index.html /app /app/ /app/index.html /app/assets/index-BSmaQKwM.js /app/api/auth/status /app/api/admin/host-status /api/admin/host-status /download/version.json; do
  code=$(curl -s -o /dev/null -w '%{http_code}' -m 10 "$B$u")
  echo "  $u -> $code"
done
echo
echo "=== /app/ 与 / 的响应体前 120 字节对比 ==="
echo -n "  /     : "; curl -s -m 10 "$B/" | head -c 120; echo
echo -n "  /app/ : "; curl -s -m 10 "$B/app/" | head -c 120; echo
exit 0
