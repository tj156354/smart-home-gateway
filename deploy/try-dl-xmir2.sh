#!/bin/bash
# 重试下载 xmir-patcher 并校验 zip 完整性
URLS="https://gh-proxy.com/ https://github.moeyy.xyz/ https://hub.gitmirror.com/ https://mirror.ghproxy.com/"
for p in $URLS; do
  curl -sL -m 180 -o /tmp/xmir.zip "${p}https://github.com/openwrt-xiaomi/xmir-patcher/archive/refs/heads/master.zip"
  s=$(stat -c%s /tmp/xmir.zip 2>/dev/null)
  echo "$p size=${s:-0}"
  if [ "${s:-0}" -gt 100000 ] && unzip -tq /tmp/xmir.zip > /dev/null 2>&1; then
    echo DL_OK
    exit 0
  fi
done
echo DL_FAIL
