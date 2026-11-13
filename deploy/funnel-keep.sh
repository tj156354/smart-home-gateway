#!/bin/bash
# Funnel 链路守护（cron 每 10 分钟，root）
#
# 背景：Tailscale Funnel 是本机唯一的兜底外网入口（直连 8443 不健康时前端自动回落到它）。
# 历史上执行过 `tailscale serve ...` 导致 Funnel 被意外关闭 / 降级成 tailnet only，
# 因此本脚本【只读状态 + 显式重申 funnel 命令】，永不调用 serve 子命令，也永不执行
# tailscale up / logout / 改 hostname。
#
# 幂等：配置正确时只记一行 OK 日志（且仅在状态变化时写），漂移时逐条重申后复检。
# FORCE=1 可在配置正确时也强制重申一次，用于演练验证重申命令本身不会关掉 Funnel。
set -u

TS_BIN="docker exec tailscale tailscale"
HOST_SVC="n1-ha.tailbd9532.ts.net:443"
LOG=/vol1/smarthome/logs/funnel.log
STATE=/vol1/smarthome/logs/.funnel-keep.state
KEY_WARN_DAYS=30

install -d -m 755 /vol1/smarthome/logs 2>/dev/null

log() {
  echo "$(date '+%F %T') $*" >>"$LOG"
  tail -n 400 "$LOG" >"$LOG.tmp" && mv "$LOG.tmp" "$LOG"
}

# 期望配置（与 2026-11-13 抓取的黄金配置一致，压缩掉空白后做子串比对）
P_ROOT='http://127.0.0.1:8123'
P_APK='http://127.0.0.1:8091'
P_APP='http://127.0.0.1:8090'

EXPECT_ROOT='"/":{"Proxy":"http://127.0.0.1:8123"}'
EXPECT_APK='"/apk/":{"Proxy":"http://127.0.0.1:8091"}'
EXPECT_APP='"/app/":{"Proxy":"http://127.0.0.1:8090"}'

if ! docker ps --format '{{.Names}}' | grep -qx tailscale; then
  log "ERR tailscale container not running"
  exit 1
fi

STATUS=$($TS_BIN serve status --json 2>&1)
RC=$?
if [ "$RC" -ne 0 ]; then
  log "ERR serve status rc=$RC out=$STATUS"
  exit 1
fi

# 压缩空白，避免 JSON 缩进/空格差异导致误判
FLAT=$(printf '%s' "$STATUS" | tr -d ' \n\t\r')

MISS=""
case "$FLAT" in *"$EXPECT_ROOT"*) ;; *) MISS="$MISS /=$P_ROOT";; esac
case "$FLAT" in *"$EXPECT_APK"*)  ;; *) MISS="$MISS /apk/=$P_APK";; esac
case "$FLAT" in *"$EXPECT_APP"*)  ;; *) MISS="$MISS /app/=$P_APP";; esac
case "$FLAT" in *'"AllowFunnel":{'*true*'}'*) ;; *) MISS="$MISS AllowFunnel";; esac
case "$FLAT" in *'"TCP":{"443":{"HTTPS":true}'*) ;; *) MISS="$MISS TCP443";; esac

assert_funnel() {
  $TS_BIN funnel --bg --yes --https=443 --set-path=/     "$P_ROOT" >>"$LOG" 2>&1
  $TS_BIN funnel --bg --yes --https=443 --set-path=/apk/ "$P_APK"  >>"$LOG" 2>&1
  $TS_BIN funnel --bg --yes --https=443 --set-path=/app/ "$P_APP"  >>"$LOG" 2>&1
}

if [ -n "$MISS" ]; then
  log "DRIFT missing:$MISS -> re-assert"
  assert_funnel
  sleep 3
  AFTER=$($TS_BIN serve status --json 2>&1 | tr -d ' \n\t\r')
  STILL=""
  case "$AFTER" in *"$EXPECT_ROOT"*) ;; *) STILL="$STILL /";; esac
  case "$AFTER" in *"$EXPECT_APK"*)  ;; *) STILL="$STILL /apk/";; esac
  case "$AFTER" in *"$EXPECT_APP"*)  ;; *) STILL="$STILL /app/";; esac
  case "$AFTER" in *'"AllowFunnel":{'*true*'}'*) ;; *) STILL="$STILL AllowFunnel";; esac
  if [ -n "$STILL" ]; then
    log "ERR re-assert failed, still missing:$STILL"
    CUR=ERR
  else
    log "OK re-asserted successfully"
    CUR=OK
  fi
elif [ "${FORCE:-0}" = "1" ]; then
  log "FORCE=1 drill: config already correct, re-asserting to prove idempotence"
  assert_funnel
  sleep 3
  AFTER=$($TS_BIN serve status --json 2>&1 | tr -d ' \n\t\r')
  case "$AFTER" in
    *"$EXPECT_ROOT"*"$EXPECT_APK"*"$EXPECT_APP"*)
      case "$AFTER" in *'"AllowFunnel":{'*true*'}'*) log "OK drill passed: funnel intact after re-assert"; CUR=OK;;
        *) log "ERR drill: AllowFunnel lost after re-assert"; CUR=ERR;; esac ;;
    *) log "ERR drill: handler set changed after re-assert"; CUR=ERR ;;
  esac
else
  CUR=OK
fi

# 节点密钥过期预警（过期后 Funnel 与整个 tailnet 连接一起失效，只能在管理台关闭 Key expiry）
# tailscale 的 JSON 是 "KeyExpiry": "..."（冒号后带空格），别用无空格的死模式匹配，否则会误报 OK
EXP=$($TS_BIN status --json 2>/dev/null | grep -o '"KeyExpiry"[^,}]*' | head -1 \
  | sed -E 's/.*"([0-9]{4}-[0-9]{2}-[0-9]{2}T[^"]*)".*/\1/')
if [ -n "${EXP:-}" ]; then
  EXP_TS=$(date -d "$EXP" +%s 2>/dev/null || echo 0)
  NOW_TS=$(date +%s)
  if [ "$EXP_TS" -gt 0 ]; then
    DAYS=$(( (EXP_TS - NOW_TS) / 86400 ))
    if [ "$DAYS" -le "$KEY_WARN_DAYS" ]; then
      log "WARN node key expires $EXP (${DAYS}d left) - fix in Tailscale admin console: Machines -> n1-ha -> Disable key expiry"
      CUR=WARN
    fi
  fi
elif $TS_BIN status --json 2>/dev/null | grep -q '"KeyExpiry"'; then
  log "WARN KeyExpiry present but unparsable - check funnel-keep parsing"
  CUR=WARN
  EXP="(unparsable)"
else
  EXP="(no key expiry = OK)"
fi

# 仅在状态变化时写 OK 行，避免每 10 分钟刷一条噪音
PREV=$(cat "$STATE" 2>/dev/null || echo "")
if [ "$CUR" != "$PREV" ]; then
  [ "$CUR" = "OK" ] && log "OK funnel config intact, handlers=/ /apk/ /app/, keyExpiry=$EXP"
  echo "$CUR" >"$STATE"
fi

exit 0
