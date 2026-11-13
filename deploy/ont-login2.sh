#!/bin/bash
# 光猫 LuCI 贴纸账号登录 + 后台菜单侦察（IPv6 防火墙放行前置步骤）
PAGE=$(curl -s -m 8 http://192.168.1.1/)
TOK=$(echo "$PAGE" | grep -o 'name="token" value="[a-z0-9]*"' | head -1 | cut -d'"' -f4)
echo TOKEN=$TOK
CJ=/tmp/ontck
rm -f $CJ
for P in '__REDACTED_ONT__' '__REDACTED_ONT__' '__REDACTED_ONT__' '__REDACTED_ONT__'; do
  CODE=$(curl -s -m 10 -c $CJ -o /tmp/ontresp.html -w '%{http_code}' --data-urlencode "token=$TOK" --data-urlencode "username=useradmin" --data-urlencode "password=$P" http://192.168.1.1/cgi-bin/luci)
  if grep -q sysauth $CJ; then echo LOGIN_OK pass=$P code=$CODE; break; fi
  echo LOGIN_FAIL pass=$P code=$CODE
  rm -f $CJ
done
if ! grep -q sysauth $CJ 2>/dev/null; then echo ALL_FAILED; exit 1; fi
cp $CJ /tmp/ont_session
curl -s -m 10 -b $CJ http://192.168.1.1/cgi-bin/luci/ -o /tmp/ont_menu.html
echo ===MENU===
grep -o 'cgi-bin/luci[^"]*' /tmp/ont_menu.html | sort -u | head -60
