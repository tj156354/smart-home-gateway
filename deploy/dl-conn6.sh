#!/bin/bash
# 回放 :48334 与 :48360 两条连接完整时间线，只读
P=/tmp/dlcap.pcap
echo "=== A. conn 48334: total / first / last ==="
tcpdump -r $P -nn 'tcp port 48334' 2>/dev/null | wc -l
tcpdump -r $P -nn 'tcp port 48334' 2>/dev/null | head -4
tcpdump -r $P -nn 'tcp port 48334' 2>/dev/null | tail -8
echo "=== B. conn 48334: requests (payload) ==="
tcpdump -r $P -nn -A 'tcp port 48334' 2>/dev/null | grep -aoE '(GET|POST) /[a-zA-Z0-9/_.?=&%-]{1,120}' | sed 's/ticket=[^&]*/ticket=***/' | head -30
echo "=== C. conn 48334: responses (HTTP lines + disposition) ==="
tcpdump -r $P -nn -A 'tcp port 48334' 2>/dev/null | grep -aoE 'HTTP/1\.1 [0-9]{3}|Content-Disposition: [a-z]+|Content-Range: bytes [0-9-]+/[0-9]+|Content-Length: [0-9]+' | head -40
echo "=== D. conn 48360: total / first / last ==="
tcpdump -r $P -nn 'tcp port 48360' 2>/dev/null | wc -l
tcpdump -r $P -nn 'tcp port 48360' 2>/dev/null | head -4
tcpdump -r $P -nn 'tcp port 48360' 2>/dev/null | tail -8
echo "=== E. conn 48360: requests ==="
tcpdump -r $P -nn -A 'tcp port 48360' 2>/dev/null | grep -aoE '(GET|POST) /[a-zA-Z0-9/_.?=&%-]{1,120}' | sed 's/ticket=[^&]*/ticket=***/' | head -30
echo "=== F. conn 48360: responses ==="
tcpdump -r $P -nn -A 'tcp port 48360' 2>/dev/null | grep -aoE 'HTTP/1\.1 [0-9]{3}|Content-Disposition: [a-z]+[^ ]*|Content-Range: bytes [0-9-]+/[0-9]+|Content-Length: [0-9]+' | head -40
echo "=== G. conn 48360: 响应头原文 ==="
tcpdump -r $P -nn -A 'tcp port 48360' 2>/dev/null | grep -a -m2 -A8 'HTTP/1.1 2' | head -40
echo CONN_DONE
