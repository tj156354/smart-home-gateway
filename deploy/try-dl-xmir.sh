#!/bin/bash
# 依次尝试 github 加速代理下载 xmir-patcher
URLS="https://mirror.ghproxy.com/ https://ghproxy.net/ https://gh-proxy.com/ https://github.moeyy.xyz/ https://hub.gitmirror.com/"
for p in $URLS; do
  curl -sL -m 40 -o /tmp/xmir.zip "${p}https://github.com/openwrt-xiaomi/xmir-patcher/archive/refs/heads/master.zip"
  s=$(stat -c%s /tmp/xmir.zip 2>/dev/null)
  echo "$p -> ${s:-0}"
  if [ "${s:-0}" -gt 100000 ]; then
    echo DL_OK
    exit 0
  fi
done
echo DL_FAIL
