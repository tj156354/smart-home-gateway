#!/usr/bin/env bash
# 唯一部署入口（幂等）：构建 → 上传暂存 → sudo 替换 → recreate → 哈希 + 健康双判据。
# 背景：主机 gateway 目录权限 000，scp 直写 app.jar 会静默失败（rc=0 但文件未变）；
#       主机曾硬死机丢页缓存，故"重启后哈希仍一致"才是生效判据，scp 成功不算。
# 用法: ./deploy/deploy.sh <user@主机IP> [--skip-build] [--no-frontend]
# sudo 密码从 stdin 读一次（终端下不回显），只经管道交给远端 sudo -S：不落盘、不进脚本、不入仓库。
set -eu

HOST="${1:?用法: ./deploy/deploy.sh <user@主机IP> [--skip-build] [--no-frontend]}"
shift || true
SKIP_BUILD=0
NO_FRONTEND=0
for arg in "$@"; do
  case "$arg" in
    --skip-build) SKIP_BUILD=1 ;;
    --no-frontend) NO_FRONTEND=1 ;;
    *) echo "未知参数: $arg" >&2; exit 1 ;;
  esac
done

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
JAR="$ROOT/target/smart-home-gateway-0.1.0-SNAPSHOT.jar"
GATEWAY_DIR=/vol1/smarthome/gateway
COMPOSE=/vol1/smarthome/compose.yaml
SSH="ssh -o BatchMode=yes -o ConnectTimeout=10"

if [ -t 0 ]; then
  read -rs -p "sudo 密码（不回显）: " SUDO_PW; echo
else
  IFS= read -r SUDO_PW
fi
[ -n "$SUDO_PW" ] || { echo "未取到 sudo 密码" >&2; exit 1; }
trap 'unset SUDO_PW' EXIT
remote_sudo() { printf '%s\n' "$SUDO_PW" | $SSH "$HOST" "sudo -S -p '' $1"; }
remote_hash() { remote_sudo "sha256sum $GATEWAY_DIR/app.jar" | tr -d '\r' | grep -oE '[0-9a-f]{64}' | head -1; }

if [ "$SKIP_BUILD" = 0 ]; then
  if [ "$NO_FRONTEND" = 0 ]; then
    echo "== 前端构建"
    (cd "$ROOT/frontend" && npm run build)
  fi
  echo "== 后端打包（JAVA_HOME 须指向 JDK 21）"
  (cd "$ROOT" && mvn package -q -DskipTests)
fi
[ -f "$JAR" ] || { echo "本地 jar 不存在: $JAR（先去掉 --skip-build）" >&2; exit 1; }

LOCAL=$(sha256sum "$JAR" | cut -d' ' -f1)
echo "== 本地构建 $LOCAL"
REMOTE=$(remote_hash || true)
echo "== 主机在跑 ${REMOTE:-<读取失败>}"
if [ "$LOCAL" = "$REMOTE" ]; then
  echo "OK 已是当前构建，无需部署（幂等跳过）"
  exit 0
fi

echo "== 上传暂存 app.jar.new"
scp -o BatchMode=yes "$JAR" "$HOST:$GATEWAY_DIR/app.jar.new"

echo "== 替换 + 校验 + recreate（单次 sudo）"
printf '%s\n' "$SUDO_PW" | $SSH "$HOST" "sudo -S -p '' bash -c 'set -e
  mv $GATEWAY_DIR/app.jar.new $GATEWAY_DIR/app.jar
  chmod 000 $GATEWAY_DIR/app.jar
  sync
  H=\$(sha256sum $GATEWAY_DIR/app.jar | cut -d\" \" -f1)
  if [ \"\$H\" != \"$LOCAL\" ]; then echo HASH_MISMATCH_AFTER_SWAP; exit 2; fi
  docker compose -f $COMPOSE up -d --force-recreate gateway'"

echo "== 轮询健康（最多 150s）"
code=000
for _ in $(seq 1 30); do
  code=$($SSH "$HOST" "curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1:8090/api/public/ingress" || echo 000)
  [ "$code" = 200 ] && break
  sleep 5
done
[ "$code" = 200 ] || { echo "FAIL 网关未在限时内恢复（health=$code），查 docker logs smart-home-gateway" >&2; exit 3; }

echo "== 重启后复核哈希（唯一生效判据）"
AFTER=$(remote_hash || true)
if [ "$AFTER" != "$LOCAL" ]; then
  echo "FAIL 重启后哈希不一致（${AFTER:-读取失败}），部署未生效" >&2
  exit 4
fi
echo "OK 部署生效：health=200，哈希一致 $LOCAL"
