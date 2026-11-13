#!/bin/bash
# 只读盘点：为「配置总账」文档收集事实（不打印任何密钥/密码明文）
set -u
mask() { sed -E 's/(PASSWORD|TOKEN|SECRET|KEY|PW)=.*/\1=<masked>/I'; }

echo "### 主机身份"
hostname; hostname -f 2>/dev/null
ip -4 -o addr show scope global | awk '{print "  v4: "$2" "$4}'
ip -6 -o addr show dev enp2s0 scope global 2>/dev/null | awk '{print "  v6: "$4" ("$NF")"}' | head -4
echo "  默认路由:"; ip route show default 2>/dev/null | sed 's/^/    /'

echo "### 监听端口"
ss -ltnp 2>/dev/null | awk 'NR>1{print "  "$4" "$6}' | sort -u

echo "### /vol1/smarthome 目录结构（2 层）"
find /vol1/smarthome -maxdepth 2 -not -path '*/data/*' -not -path '*/config/*' -not -path '*/logs/*' 2>/dev/null | sort | sed 's/^/  /' | head -60

echo "### secrets 目录（仅文件名与权限）"
ls -l /vol1/smarthome/secrets 2>/dev/null | sed 's/^/  /'

echo "### gateway/.env（键名，敏感值已遮蔽）"
cat /vol1/smarthome/gateway/.env 2>/dev/null | mask | sed 's/^/  /'

echo "### scripts 目录"
ls -l /vol1/smarthome/scripts 2>/dev/null | sed 's/^/  /'

echo "### root crontab"
crontab -l 2>/dev/null | grep -v '^#' | grep -v '^$' | sed 's/^/  /'
echo "### /etc/crontab 中的自有任务"
grep -v '^#' /etc/crontab 2>/dev/null | grep -v '^$' | sed 's/^/  /'
echo "### TJ 用户 crontab"
crontab -l -u TJ 2>/dev/null | grep -v '^#' | grep -v '^$' | sed 's/^/  /'

echo "### acme.sh 证书与 cron"
ls -d /root/.acme.sh/*dns.army* 2>/dev/null | sed 's/^/  /'
ls -l /root/.acme.sh/*dns.army*/ 2>/dev/null | head -12 | sed 's/^/  /'
grep -h 'acme.sh' /root/.acme.sh/*dns.army*/*.conf 2>/dev/null | head -0
sed -n '1,40p' /root/.acme.sh/*dns.army*/*dns.army*.conf 2>/dev/null | grep -E '^(Le_Webroot|Le_Keylength|Le_NextRenewTime|Le_API|Le_Alt|Le_ReloadCmd)' | sed 's/^/  /'
grep -n 'acme' /var/spool/cron/crontabs/root 2>/dev/null | sed 's/^/  /'
crontab -l 2>/dev/null | grep -i acme | sed 's/^/  /'

echo "### acme.sh 账户/CA"
ls /root/.acme.sh/ca/ 2>/dev/null | sed 's/^/  /'
ls /root/.acme.sh/ca/*/ 2>/dev/null | sed 's/^/  /'

echo "### Tailscale"
docker exec tailscale tailscale status 2>&1 | head -5 | sed 's/^/  /'
docker exec tailscale tailscale funnel status 2>&1 | grep -E 'Funnel|proxy' | sed 's/^/  /'
docker exec tailscale tailscale status --json 2>/dev/null | grep -o '"KeyExpiry":"[^"]*"' | head -1 | sed 's/^/  /'
ls -l /vol1/smarthome/tailscale 2>/dev/null | head -6 | sed 's/^/  /'

echo "### 容器 DNS 现状"
for c in smart-home-gateway tailscale homeassistant mosquitto; do
  printf '  %-20s %s\n' "$c" "$(docker inspect "$c" --format '{{.HostConfig.Dns}}' 2>/dev/null)"
done

echo "### 防火墙链"
ip6tables -L GUARD6 -n --line-numbers 2>/dev/null | sed 's/^/  /'
ip6tables -t mangle -L MSSCLAMP6 -n 2>/dev/null | sed 's/^/  /'

echo "### 公网域名解析（DoH）"
for t in AAAA A; do
  printf '  %s: ' "$t"
  curl -s -m 10 -H 'Accept: application/dns-json' "https://dns.alidns.com/resolve?name=j3160-x7k2m9.dns.army&type=$t" | tr -d ' \n' | sed 's/.*"Answer"://'; echo
done

echo "### ddns 日志尾部"
tail -n 3 /vol1/smarthome/logs/ddns.log 2>/dev/null | mask | sed 's/^/  /'
echo "### funnel 日志尾部"
grep -E '^20' /vol1/smarthome/logs/funnel.log 2>/dev/null | tail -3 | sed 's/^/  /'
exit 0
