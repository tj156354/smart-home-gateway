#!/bin/bash
# 光猫登录表单侦察：字段名/表单 action/输入框结构
curl -s -m 8 http://192.168.1.1/ -o /tmp/ontlogin.html
wc -c /tmp/ontlogin.html
echo ===FIELDS===
grep -o 'name="[^"]*"' /tmp/ontlogin.html | sort -u
echo ===FORM===
grep -o '<form[^>]*>' /tmp/ontlogin.html
echo ===INPUTS===
grep -o '<input[^>]*>' /tmp/ontlogin.html
echo ===TITLE===
grep -o '<title>[^<]*</title>' /tmp/ontlogin.html
