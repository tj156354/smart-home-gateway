#!/bin/bash
# 定性：Tailscale Funnel 的 --set-path=/app/ 到底剥不剥前缀
# 判据：/app/app/ 若被 Funnel 剥一层 -> 网关收到 /app/ -> 剥前缀 -> /index.html -> 302 到直连域名
#       若不剥            -> 网关收到 /app/app/ -> 剥一层 -> /app/ -> 无此资源 -> 401
set -u
F=https://n1-ha.tailbd9532.ts.net
probe() {
  local p="$1"
  local code loc
  code=$(curl -s -o /dev/null -w '%{http_code}' -m 25 "$F$p")
  loc=$(curl -s -o /dev/null -w '%{redirect_url}' -m 25 "$F$p")
  echo "  $p -> code=$code loc=$loc"
}
echo "=== Funnel 路径探针 ==="
probe /app/
probe /app
probe /app/app/
probe /app/index.html
probe /app/api/public/ingress
echo "=== 直连域名同路径对照（无 Funnel 参与） ==="
for p in /app/ /app/app/ ; do
  code=$(curl -s -o /dev/null -w '%{http_code}' -m 20 -6 -k "https://j3160-x7k2m9.dns.army:8443$p")
  echo "  $p -> $code"
done
exit 0
