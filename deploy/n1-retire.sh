#!/bin/bash
# N1 退役：有线改 .184（避免日后开机与 J3160 的 .183 冲突）→ 关机
U=750cca06-5918-3cb5-8fd4-ec3d5224766a
nmcli con mod $U ipv4.addresses 192.168.1.184/24 ipv4.gateway 192.168.1.1 ipv4.dns 192.168.1.1
sleep 1
nmcli con up $U
sleep 8
systemctl poweroff
