#!/bin/bash
# 步骤 C3+C4：改写 acme.sh reloadcmd 为最小免密重启，并借 --install-cert 自身执行一次做演练
# 禁止 --force / 重新签发（ZeroSSL 亦有配额）
set -u
S=/vol1/smarthome/secrets

echo "=== p12 before ==="
ls -l --time-style=+%F_%T "$S/gateway.p12"

echo "=== install-cert（会执行 reloadcmd，等于一次真实演练）==="
~/.acme.sh/acme.sh --install-cert -d j3160-x7k2m9.dns.army \
  --key-file "$S/tls.key" \
  --fullchain-file "$S/fullchain.pem" \
  --reloadcmd "openssl pkcs12 -export -in $S/fullchain.pem -inkey $S/tls.key -out $S/gateway.p12 -passout file:$S/keystore.pw && chmod 600 $S/gateway.p12 && sudo -n /usr/bin/docker restart smart-home-gateway" 2>&1 | tail -20
echo "install_rc=${PIPESTATUS[0]}"

echo "=== p12 after ==="
ls -l --time-style=+%F_%T "$S/gateway.p12"

echo "=== 解码后的 reloadcmd ==="
grep -h "^Le_ReloadCmd=" ~/.acme.sh/j3160-x7k2m9.dns.army*/j3160-x7k2m9.dns.army.conf \
  | sed -e "s/.*__ACME_BASE64__START_//" -e "s/__ACME_BASE64__END_.*//" | base64 -d; echo

echo "=== 续期时间未被重置 ==="
grep -h "^Le_NextRenewTime=" ~/.acme.sh/j3160-x7k2m9.dns.army*/j3160-x7k2m9.dns.army.conf

echo "=== 等 55s 后验证 ==="
sleep 55
curl -s -o /dev/null -w "health=%{http_code}\n" http://127.0.0.1:8090/actuator/health
curl -sk -o /dev/null -w "tls8443=%{http_code}\n" https://127.0.0.1:8443/actuator/health
curl -s -m 6 http://127.0.0.1:8090/api/public/ingress; echo
echo "=== 对外服务的证书 ==="
echo | openssl s_client -connect 127.0.0.1:8443 -servername j3160-x7k2m9.dns.army 2>/dev/null \
  | openssl x509 -noout -subject -dates -issuer
echo CERTCHAIN_DONE
