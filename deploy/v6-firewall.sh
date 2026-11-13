#!/bin/bash
# IPv6 精准放行（补偿小米路由器 IPv6 防火墙一刀切关闭后的暴露面）：
# WAN 侧仅开放高位服务端口（8090 网关 / 8443 预留 HTTPS），其余 TCP/UDP 入站全部丢弃；
# LAN 前缀、链路本地、ICMPv6、已建立连接不受限。幂等：每次重建自有链，可被 cron 周期调用自愈。
set -u
# cron 的默认 PATH 是 /usr/bin:/bin，不含 /usr/sbin —— ip 与 ip6tables 都在那里，
# 导致 @reboot 与 */5 两条 cron 长期静默空转（2026-11-14 发现：重启后 28 分钟内 IPv6 无任何入站过滤、
# MSS 钳制也丢失）。必须显式补全 PATH。
export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
LOGFILE=${LOGFILE:-/vol1/smarthome/logs/v6-firewall.log}
mkdir -p "$(dirname "$LOGFILE")" 2>/dev/null
log() { printf '%s %s\n' "$(date '+%F %T')" "$*" >>"$LOGFILE"; }

# 多接口 failover：按 IFACES 顺序（有线优先）取第一个 /64；拔线无线接管期间必须能从 wlp3s0 取到
IFACES=${IFACES:-enp2s0 wlp3s0}
# 动态取当前 /64（PD 前缀随光猫/路由重启轮换，硬编码前缀已失效）：
# 优先稳定 EUI-64 地址（含 ff:fe），排除 temporary/deprecated，取前四组作为 LAN 放行段
LAN6=""
for IF in $IFACES; do
  CAND=$(ip -6 -o addr show dev "$IF" scope global | grep -v temporary | grep -v deprecated \
    | awk '{print $4}' | cut -d/ -f1 | grep 'ff:fe' | head -1)
  [ -z "$CAND" ] && CAND=$(ip -6 -o addr show dev "$IF" scope global | grep -v temporary | grep -v deprecated \
    | awk '{print $4}' | cut -d/ -f1 | head -1)
  if [ -n "$CAND" ]; then
    LAN6="$CAND"
    break
  fi
done
if [ -n "$LAN6" ]; then
  LAN6=$(printf '%s\n' "$LAN6" | awk -F: '{print $1":"$2":"$3":"$4"::/64"}')
else
  echo "WARN: no global IPv6 on any of: $IFACES, skip LAN accept rule" >&2
fi
PORTS='8090 8443'

ip6tables -N GUARD6 2>/dev/null || ip6tables -F GUARD6
ip6tables -C INPUT -j GUARD6 2>/dev/null || ip6tables -I INPUT 1 -j GUARD6

ip6tables -A GUARD6 -m conntrack --ctstate ESTABLISHED,RELATED -j ACCEPT
ip6tables -A GUARD6 -i lo -j ACCEPT
ip6tables -A GUARD6 -p icmpv6 -j ACCEPT
ip6tables -A GUARD6 -s fe80::/10 -j ACCEPT
[ -n "$LAN6" ] && ip6tables -A GUARD6 -s "$LAN6" -j ACCEPT
for p in $PORTS; do
  ip6tables -A GUARD6 -p tcp --dport "$p" -j ACCEPT
  # 纯ACK包放行：修复conntrack误判INVALID导致手机ACK被丢、下载僵死（纯ACK无法建新连接，不降低安全性）
  ip6tables -A GUARD6 -p tcp --dport "$p" --tcp-flags ACK ACK -j ACCEPT
done
ip6tables -A GUARD6 -p tcp -j DROP
ip6tables -A GUARD6 -p udp -j DROP

# IPv6 TCP MSS 钳制（修 PPPoEv6 PMTU 黑洞，2026-11-11）：
# NetworkManager 装的 metric100 默认路由不带 mtu，主机按接口 MTU 1500 发大包；而 PPPoEv6 实际
# 路径 MTU 仅 1480（RA 学到的 metric1024 路由里写着 mtu 1480，却被 metric100 压制）。IPv6 路由器
# 不分片、超大包在运营商链路被静默丢弃且不回 ICMPv6 PTB → 页面/缩略图等小请求正常，但图片/视频
# 等大流量下载握手后僵死、进度条不动。钳制 SYN 的 MSS 到 1400（=1480-40IPv6-20TCP-12时间戳选项，留余量）：
# 入站 SYN 钳制→主机发小包（修下载），出站 SYN-ACK 钳制→对端发小包（修上传）。幂等：自建链每次重建。
MSS=1400
ip6tables -t mangle -N MSSCLAMP6 2>/dev/null || ip6tables -t mangle -F MSSCLAMP6
ip6tables -t mangle -A MSSCLAMP6 -p tcp --tcp-flags SYN,RST SYN -j TCPMSS --set-mss "$MSS"
ip6tables -t mangle -C PREROUTING -j MSSCLAMP6 2>/dev/null || ip6tables -t mangle -I PREROUTING 1 -j MSSCLAMP6
ip6tables -t mangle -C OUTPUT -j MSSCLAMP6 2>/dev/null || ip6tables -t mangle -I OUTPUT 1 -j MSSCLAMP6

# 自检并落日志：以前所有失败都被 cron 的 >/dev/null 吞掉，规则丢了也没人知道
RULES=$(ip6tables -S GUARD6 2>/dev/null | grep -c '^-A')
HOOK=$(ip6tables -S INPUT 2>/dev/null | grep -c '^-A INPUT -j GUARD6')
MSSHOOK=$(ip6tables -t mangle -S PREROUTING 2>/dev/null | grep -c 'MSSCLAMP6')
if [ "${RULES:-0}" -ge 10 ] && [ "${HOOK:-0}" -eq 1 ] && [ "${MSSHOOK:-0}" -ge 1 ]; then
  log "OK guard6_rules=$RULES input_hook=$HOOK mss_hook=$MSSHOOK lan6=${LAN6:-none}"
else
  log "FAIL guard6_rules=${RULES:-0} input_hook=${HOOK:-0} mss_hook=${MSSHOOK:-0} lan6=${LAN6:-none}"
fi
exit 0
