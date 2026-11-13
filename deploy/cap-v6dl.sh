#!/bin/bash
# 直连大文件卡死取证：100秒抓包 + 每5秒 ss -ti 采样
rm -f /tmp/v6dl.pcap /tmp/v6dl.ss /tmp/v6dl.caperr
timeout 300 tcpdump -i enp2s0 -nn 'tcp port 8090 or icmp6' -w /tmp/v6dl.pcap 2>/tmp/v6dl.caperr &
TPID=$!
for i in $(seq 1 30); do
  echo "=== sample $i $(date +%T) ===" >> /tmp/v6dl.ss
  ss -ti sport = :8090 >> /tmp/v6dl.ss 2>&1
  sleep 10
done
wait $TPID
echo CAP_DONE
tcpdump -r /tmp/v6dl.pcap -nn 2>/dev/null | wc -l
grep -c 'too big' /tmp/v6dl.pcap 2>/dev/null
tcpdump -r /tmp/v6dl.pcap -nn 2>/dev/null | grep -c 'icmp6'
