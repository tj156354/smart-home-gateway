#!/bin/bash
# 光猫 LuCI 超级账号登录尝试（仅内网探测，不存储凭据）
PAGE=$(curl -s -m 8 http://192.168.1.1/)
TOK=$(echo "$PAGE" | grep -o 'name="token" value="[a-z0-9]*"' | head -1 | cut -d'"' -f4)
echo TOKEN=$TOK
for UP in 'telecomadmin:__REDACTED_ONT_SUPER__' 'telecomadmin:admin' 'useradmin:admin' 'admin:admin'; do
  U=${UP%%:*}; P=${UP#*:}
  CJ=/tmp/ontck.$$
  CODE=$(curl -s -m 10 -c $CJ -o /tmp/ontresp.html -w '%{http_code}' --data-urlencode "token=$TOK" --data-urlencode "username=$U" --data-urlencode "password=$P" http://192.168.1.1/cgi-bin/luci)
  if grep -q sysauth $CJ; then
    echo LOGIN_OK user=$U code=$CODE
    grep sysauth $CJ
    cp $CJ /tmp/ont_session
    rm -f $CJ
    exit 0
  fi
  echo LOGIN_FAIL user=$U code=$CODE
  rm -f $CJ
done
echo ALL_LOGIN_FAILED
