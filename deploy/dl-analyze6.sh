#!/bin/bash
# HTTP 层解析 /tmp/dlcap.pcap（明文 8090），只读
P=/tmp/dlcap.pcap
echo "=== A. all HTTP request lines (count) ==="
tcpdump -r $P -A -nn 2>/dev/null | grep -aE '^(GET|POST|HEAD|PUT|DELETE|OPTIONS) ' | sed 's/ticket=[^&]*/ticket=***/' | sort | uniq -c | sort -rn | head -40
echo "=== B. request lines with time+src ==="
tcpdump -r $P -nn -A 2>/dev/null | awk '/^[0-9][0-9]:/{ts=$1" "$3" > "$5} /^(GET|POST|HEAD|PUT|DELETE) /{print ts, "||", substr($0,1,150)}' | sed 's/ticket=[^&" ]*/ticket=***/' | head -150
echo "=== C. response first-lines + key headers ==="
tcpdump -r $P -A -nn 2>/dev/null | grep -aE '^HTTP/1\.1 [0-9]{3}|^Content-Disposition|^Content-Length|^Content-Range' | sort | uniq -c | sort -rn | head -40
echo "=== D. SYN (new connections) timeline ==="
tcpdump -r $P -nn 'tcp[tcpflags] & tcp-syn != 0 and tcp[tcpflags] & tcp-ack == 0' 2>/dev/null | head -50
echo "=== E. RST timeline ==="
tcpdump -r $P -nn 'tcp[tcpflags] & tcp-rst != 0' 2>/dev/null | head -30
echo "=== F. phone(240a) per-port packet count ==="
tcpdump -r $P -nn 2>/dev/null | grep -a '240a:' | awk '{print $3}' | sort | uniq -c | sort -rn | head -20
echo ANALYZE_DONE
