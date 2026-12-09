#!/bin/bash
# 向 dynv6 上报 J3160 当前稳定 IPv6 GUA（PD 前缀随光猫/路由重启轮换，必须动态上报）
# 不上报 IPv4：家宽无公网 IPv4，ipv4=auto 只会换来 Status=2 噪音
# token: /vol1/smarthome/secrets/dynv6.token (chmod 600)；cron: TJ 用户每 5 分钟
set -u
# 多接口 failover：按 IFACES 顺序（有线优先）取第一个稳定 GUA，拔线/无线接管后一个 cron 周期内自愈
IFACES=${IFACES:-enp2s0 wlp3s0}
ZONE=<直连域名>
TOKEN_FILE=/vol1/smarthome/secrets/dynv6.token
LOG=/vol1/smarthome/logs/ddns.log
install -d -m 755 /vol1/smarthome/logs 2>/dev/null

V6=""
SELIF=""
for IF in $IFACES; do
  CAND=$(ip -6 -o addr show dev "$IF" scope global | grep -v temporary | grep -v deprecated \
    | awk '{print $4}' | cut -d/ -f1 | grep 'ff:fe' | head -1)
  [ -z "$CAND" ] && CAND=$(ip -6 -o addr show dev "$IF" scope global | grep -v temporary | grep -v deprecated \
    | awk '{print $4}' | cut -d/ -f1 | head -1)
  if [ -n "$CAND" ]; then
    V6="$CAND"
    SELIF="$IF"
    break
  fi
done
if [ -z "$V6" ]; then
  echo "$(date '+%F %T') ERR no global v6 on any of: $IFACES" >>"$LOG"
  exit 1
fi

TOKEN=$(cat "$TOKEN_FILE")
URL="https://dynv6.com/api/update?zone=$ZONE&token=$TOKEN&ipv6=$V6"
# RC 必须在 curl 之后立刻取：$(date ...) 这类命令替换会把 $? 重置成 0，导致失败被记成成功
RESP=$(curl -fsS -m 30 "$URL" 2>&1)
RC=$?
if [ "$RC" -ne 0 ]; then
  sleep 5
  RESP=$(curl -fsS -m 30 "$URL" 2>&1)
  RC=$?
fi
echo "$(date '+%F %T') rc=$RC if=$SELIF v6=$V6 resp=$RESP" >>"$LOG"
tail -n 400 "$LOG" >"$LOG.tmp" && mv "$LOG.tmp" "$LOG"
exit "$RC"
