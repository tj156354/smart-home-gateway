#!/bin/bash
# 部署哈希比对：本地构建产物 vs 主机在跑 jar。
# 背景：主机 gateway 目录文件权限 000，scp 直写 app.jar 会静默失败（rc=0 但文件未变），
# 必须「scp 暂存 app.jar.new + sudo mv 替换」，且部署后以哈希一致为唯一生效判据。
# 用法: ./deploy/verify-deploy.sh <user@主机IP> [本地jar路径]
# sudo 密码走 ssh -t 交互输入，不落盘、不进脚本。
set -eu
HOST="${1:?用法: ./deploy/verify-deploy.sh <user@主机IP> [本地jar路径]}"
JAR="${2:-target/smart-home-gateway-0.1.0-SNAPSHOT.jar}"
[ -f "$JAR" ] || { echo "本地 jar 不存在: $JAR"; exit 1; }
LOCAL=$(sha256sum "$JAR" | cut -d' ' -f1)
REMOTE=$(ssh -t -o ConnectTimeout=8 "$HOST" "sudo sha256sum /vol1/smarthome/gateway/app.jar" 2>/dev/null | tr -d '\r' | cut -d' ' -f1)
echo "local: $LOCAL"
echo "host : $REMOTE"
if [ "$LOCAL" = "$REMOTE" ]; then
  echo "OK 哈希一致，主机在跑当前构建"
else
  echo "MISMATCH 主机 jar 与本地构建不一致（部署未生效或被回滚）"
  exit 2
fi