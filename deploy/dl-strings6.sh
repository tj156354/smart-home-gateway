#!/bin/bash
# grep -a 直接解析 pcap（无 strings 命令），只读
P=/tmp/dlcap.pcap
echo "=== A. keyword hit counts ==="
echo "attachment: $(grep -ao 'disposition=attachment' $P | wc -l)"
echo "fs/zip: $(grep -ao 'api/fs/zip' $P | wc -l)"
echo "fs/ticket: $(grep -ao 'api/fs/ticket' $P | wc -l)"
echo "fs/content: $(grep -ao 'api/fs/content' $P | wc -l)"
echo "inline: $(grep -ao 'disposition=inline' $P | wc -l)"
echo "=== B. all request lines (count) ==="
grep -aoE '(GET|POST|HEAD) /[a-zA-Z0-9/_.?=&%-]{1,180}' $P | sed 's/ticket=[^&]*/ticket=***/' | sort | uniq -c | sort -rn | head -50
echo "=== C. HTTP status lines ==="
grep -aoE 'HTTP/1\.1 [0-9]{3}' $P | sort | uniq -c | sort -rn | head -10
echo "=== D. ticket response bodies ==="
grep -ao '{"ticket":"[^"]*"' $P | head -6
echo GREP_DONE
