#!/bin/bash
# IPv6 下载卡死现场取证：240s 抓包 + 每8秒 ss 采样 + 审计日志对照（只读诊断）
rm -f /tmp/dlcap.pcap /tmp/dlcap.ss
echo "=== 0. iface/mtu/congestion ==="
ip link show enp2s0 | head -1
sysctl net.ipv4.tcp_congestion_control net.ipv4.tcp_available_congestion_control 2>/dev/null
ethtool -k enp2s0 2>/dev/null | grep -E '^(tcp-segmentation-offload|generic-segmentation-offload|generic-receive-offload)'
echo "=== 1. routes ==="
ip -6 route show default
ip route show default
echo "=== 2. start capture (tcp port 8090, 240s) ==="
timeout 240 tcpdump -i enp2s0 -nn 'tcp port 8090' -w /tmp/dlcap.pcap 2>/dev/null &
TPID=$!
for i in $(seq 1 30); do
  {
    echo "--- t=$(date +%T) ---"
    ss -tin sport = :8090
    echo "--- audit tail ---"
    docker exec smart-home-gateway sh -c 'ls /data/*.db 2>/dev/null; tail -5 /data/audit.log 2>/dev/null' 2>/dev/null
    docker logs --since 5m smart-home-gateway 2>&1 | grep -iE 'fs/(ticket|content)|ERROR' | tail -5
  } >> /tmp/dlcap.ss 2>&1
  sleep 8
done
wait $TPID
echo "=== 3. pcap summary ==="
echo "total packets: $(tcpdump -r /tmp/dlcap.pcap -nn 2>/dev/null | wc -l)"
CUR6=$(ip -6 -o addr show dev enp2s0 scope global | grep -v temporary | grep -v deprecated | awk '{print $4}' | cut -d/ -f1 | head -1 | awk -F: '{print $1":"$2":"$3":"$4}')
echo "--- external v6 peers (non-${CUR6:-unknown} prefix) ---"
tcpdump -r /tmp/dlcap.pcap -nn 2>/dev/null | grep -oE '2[0-9a-f]{3}:[0-9a-f:.]+' | sort | uniq -c | sort -rn | head -12
echo "--- retrans/RST/window-zero hints ---"
tcpdump -r /tmp/dlcap.pcap -nn 2>/dev/null | grep -cE 'Flags \[R' || true
echo "--- first 25 & last 25 packets ---"
tcpdump -r /tmp/dlcap.pcap -nn 2>/dev/null | head -25
tcpdump -r /tmp/dlcap.pcap -nn 2>/dev/null | tail -25
echo "=== 4. ss samples (tail 120 lines) ==="
tail -120 /tmp/dlcap.ss
echo CAP_DONE
