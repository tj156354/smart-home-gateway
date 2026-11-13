#!/bin/bash
# 光猫登录 v4：真表单字段 username/psd/line/line1/line2
CJ=/tmp/ontck4
rm -f $CJ
T1=$(curl -s -m 8 -c $CJ http://192.168.1.1/ | grep -o 'name="token" value="[a-z0-9]*"' | head -1 | cut -d'"' -f4)
curl -s -m 10 -b $CJ -c $CJ -o /tmp/ont_login2.html --data-urlencode "token=$T1" http://192.168.1.1/cgi-bin/luci
echo ===INPUTS===
grep -o '<input[^>]*>' /tmp/ont_login2.html
echo ===JSCHECK===
grep -o -e md5 -e sha1 -e sha256 -e encrypt /tmp/ont_login2.html | sort | uniq -c
getval() { grep -o "name=\"$1\" value=\"[^\"]*\"" /tmp/ont_login2.html | head -1 | cut -d'"' -f4; }
LINE=$(getval line); LINE1=$(getval line1); LINE2=$(getval line2)
echo LINE=[$LINE] LINE1=[$LINE1] LINE2=[$LINE2]
CODE=$(curl -s -m 10 -b $CJ -c $CJ -o /tmp/ont_after4.html -w '%{http_code}' --data-urlencode "username=useradmin" --data-urlencode "psd=__REDACTED_ONT__" --data-urlencode "line=$LINE" --data-urlencode "line1=$LINE1" --data-urlencode "line2=$LINE2" http://192.168.1.1/cgi-bin/luci)
echo CODE=$CODE
grep -q sysauth $CJ && echo LOGIN_OK || echo LOGIN_FAIL
grep -o '<title>[^<]*</title>' /tmp/ont_after4.html
cp $CJ /tmp/ont_session 2>/dev/null
