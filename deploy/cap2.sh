#!/usr/bin/env bash
# cap2.sh -- 第二轮取证：tcpdump(已装) + v6 socket 采样
rm -f /tmp/v6dl2.pcap /tmp/v6dl2.ss /tmp/v6dl2.caperr
timeout 240 tcpdump -i enp2s0 -nn -s 200 'tcp port 8090 or icmp6' -w /tmp/v6dl2.pcap 2>/tmp/v6dl2.caperr &
TPID=$!
for i in $(seq 1 48); do
  echo "=== sample $i $(date +%T) ===" >> /tmp/v6dl2.ss
  ss -tin 2>/dev/null | grep -A1 '240a:' >> /tmp/v6dl2.ss
  sleep 5
done
wait $TPID
echo "pkts=$(tcpdump -r /tmp/v6dl2.pcap -nn 2>/dev/null | wc -l)"
echo CAP2_DONE
