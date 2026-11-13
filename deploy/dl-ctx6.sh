#!/bin/bash
# 定位 attachment 下载请求所在连接并回放其完整时间线，只读
P=/tmp/dlcap.pcap
echo "=== A. attachment 请求上下文（含时间戳与端口） ==="
tcpdump -r $P -nn -A 2>/dev/null | grep -B3 -A12 'disposition=attachment' | head -80
echo "=== B. 找出涉及连接的端口 ==="
tcpdump -r $P -nn -A 2>/dev/null | awk '/^[0-9][0-9]:/{hdr=$0} /disposition=attachment/{print hdr}' | head -10
echo GREPCTX_DONE
