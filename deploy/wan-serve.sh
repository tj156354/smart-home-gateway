#!/usr/bin/env bash
# wan-serve.sh -- 取证外网 Funnel 端点指向：serve 配置 / 监听端口 / 容器 / 本机入口哈希
set -x
echo --- SERVE_STATUS ---
echo __REDACTED_SUDO__ | sudo -S tailscale serve status 2>&1 | head -40
echo --- LISTEN ---
echo __REDACTED_SUDO__ | sudo -S ss -ltn 2>/dev/null | grep -E ':(8090|443|8443|8080)' | head -10
echo --- DOCKER ---
docker ps --format '{{.Names}} {{.Ports}}' 2>&1 | head -10
echo --- LOCAL_ENTRY ---
curl -s localhost:8090/ | grep -o 'index-[A-Za-z0-9_-]*\.js' | head -1
echo --- HOSTNAME ---
hostname
echo SERVE_PROBE_DONE
