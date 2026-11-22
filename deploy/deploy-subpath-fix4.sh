#!/bin/bash
# 部署第四版（/app/ 直接映射静态首页，不再 forward），验证 SPA 兜底入口恢复
set -u
echo "=== 落地新 jar ==="
cp /vol1/smarthome/gateway/app.jar /vol1/smarthome/gateway/app.jar.bak.$(date +%Y%m%d-%H%M%S)
cp /tmp/app-new4.jar /vol1/smarthome/gateway/app.jar && echo JAR_COPIED
md5sum /vol1/smarthome/gateway/app.jar

echo "=== recreate ==="
cd /vol1/smarthome || exit 1
docker compose -f /vol1/smarthome/compose.yaml up -d --force-recreate gateway 2>&1
echo "up_rc=$?"
sleep 55

echo "=== 健康 ==="
echo -n "health="; curl -s -o /dev/null -w '%{http_code}' -m 10 http://127.0.0.1:8090/actuator/health; echo
echo -n "tls8443="; curl -sk -o /dev/null -w '%{http_code}' -m 10 https://127.0.0.1:8443/actuator/health; echo
echo -n "ingress="; curl -s -m 10 http://127.0.0.1:8090/api/public/ingress; echo

echo "=== LAN 矩阵 ==="
for u in / /index.html /app /app/ /app/index.html /app/assets/index-BSmaQKwM.js /app/api/auth/status /api/auth/status /app/api/admin/host-status /api/admin/host-status /download/version.json /download/SmartHome.apk; do
  code=$(curl -s -o /dev/null -w '%{http_code}' -m 15 "http://192.168.31.164:8090$u")
  echo "  $u -> $code"
done

echo "=== /app/ 响应体前 100 字节（应为 SPA HTML） ==="
curl -s -m 15 "http://192.168.31.164:8090/app/" | head -c 100; echo
echo "=== /app/ 与 / 的 HTML 是否一致 ==="
curl -s -m 15 "http://192.168.31.164:8090/app/" > /tmp/a.html
curl -s -m 15 "http://192.168.31.164:8090/" > /tmp/b.html
if diff -q /tmp/a.html /tmp/b.html >/dev/null; then echo "IDENTICAL"; else echo "DIFFER:"; diff /tmp/a.html /tmp/b.html | head -10; fi

echo "=== 直连 8443（各试 3 次，观察是否有间歇失败） ==="
for u in / /app/ /app/index.html /api/public/ingress; do
  codes=""
  for i in 1 2 3; do
    c=$(curl -s -o /dev/null -w '%{http_code}' -m 20 -6 -k "https://j3160-x7k2m9.dns.army:8443$u")
    codes="$codes $c"
  done
  echo "  $u ->$codes"
done

echo "=== Funnel 外网入口 ==="
echo -n "funnel_root="; curl -s -o /dev/null -w '%{http_code}' -m 25 https://n1-ha.tailbd9532.ts.net/ ; echo
echo -n "funnel_app_code="; curl -s -o /dev/null -w '%{http_code}' -m 25 https://n1-ha.tailbd9532.ts.net/app/ ; echo
echo -n "funnel_app_loc="; curl -s -o /dev/null -w '%{redirect_url}' -m 25 https://n1-ha.tailbd9532.ts.net/app/ ; echo
echo -n "funnel_app_nofollow_body="; curl -s -m 25 https://n1-ha.tailbd9532.ts.net/app/ | head -c 60 ; echo
echo -n "funnel_assets="; curl -s -o /dev/null -w '%{http_code}' -m 25 https://n1-ha.tailbd9532.ts.net/app/assets/index-BSmaQKwM.js ; echo

echo "=== 跟随 302 后的最终落地（模拟外网用户完整链路） ==="
curl -s -L -k -6 -o /tmp/final.html -w 'final_code=%{http_code} final_url=%{url_effective} redirects=%{num_redirects}\n' -m 40 https://n1-ha.tailbd9532.ts.net/app/
head -c 100 /tmp/final.html; echo

echo "=== 日志：不应再有 StackOverflowError ==="
docker logs --since 3m smart-home-gateway 2>&1 | grep -cE 'StackOverflowError'
docker logs --since 3m smart-home-gateway 2>&1 | grep -iE 'direct-path|Started GatewayApplication|ERROR' | tail -5
exit 0
