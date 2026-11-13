#!/bin/bash
# 光猫三段式登录：GET / 拿 token1 -> POST token1 换真登录页 -> POST token2+账密
CJ=/tmp/ontck3
rm -f $CJ
T1=$(curl -s -m 8 -c $CJ http://192.168.1.1/ | grep -o 'name="token" value="[a-z0-9]*"' | head -1 | cut -d'"' -f4)
echo T1=$T1
curl -s -m 10 -b $CJ -c $CJ -o /tmp/ont_login2.html --data-urlencode "token=$T1" http://192.168.1.1/cgi-bin/luci
echo ===STAGE2_FIELDS===
grep -o 'name="[^"]*"' /tmp/ont_login2.html | sort -u
grep -o '<title>[^<]*</title>' /tmp/ont_login2.html
T2=$(grep -o 'name="token" value="[a-z0-9]*"' /tmp/ont_login2.html | head -1 | cut -d'"' -f4)
echo T2=$T2
CODE=$(curl -s -m 10 -b $CJ -c $CJ -o /tmp/ont_after_login.html -w '%{http_code}' --data-urlencode "token=$T2" --data-urlencode "username=useradmin" --data-urlencode "password=__REDACTED_ONT__" http://192.168.1.1/cgi-bin/luci)
echo CODE=$CODE
grep -q sysauth $CJ && echo LOGIN_OK || echo LOGIN_FAIL
grep -o '<title>[^<]*</title>' /tmp/ont_after_login.html
cp $CJ /tmp/ont_session 2>/dev/null
