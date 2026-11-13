#!/bin/bash
# 部署 AList v3：原生二进制 + systemd（Docker 镜像源全灭后的备选路线）
set -x
BIN=/vol1/smarthome/alist-bin
DATA=/vol1/smarthome/alist
mkdir -p $BIN $DATA
uname -m
TAG=$(curl -sm 15 https://api.github.com/repos/AListGo/alist/releases/latest | grep -o '"tag_name": *"[^"]*"' | head -1 | cut -d'"' -f4)
[ -z "$TAG" ] && TAG=v3.58.0
echo TAG=$TAG
cd /tmp
OK=0
for P in "https://ghproxy.net/" "https://gh-proxy.com/" "https://mirror.ghproxy.com/" ""; do
  echo TRY_PROXY=$P
  curl -sm 300 -L -o alist.tar.gz ${P}https://github.com/AListGo/alist/releases/download/$TAG/alist-linux-amd64.tar.gz && [ -s alist.tar.gz ] && { OK=1; break; }
done
[ $OK -eq 0 ] && { echo DOWNLOAD_FAILED; exit 1; }
tar tzf alist.tar.gz | head -3
tar xzf alist.tar.gz -C $BIN alist 2>/dev/null || tar xzf alist.tar.gz -C $BIN
chmod +x $BIN/alist
$BIN/alist version
cat > /etc/systemd/system/alist.service <<EOF
[Unit]
Description=AList server
After=network.target
[Service]
ExecStart=$BIN/alist server --data $DATA
Restart=always
RestartSec=5
[Install]
WantedBy=multi-user.target
EOF
systemctl daemon-reload
systemctl enable --now alist
sleep 5
systemctl status alist --no-pager | head -6
journalctl -u alist --no-pager | grep -i -m3 password
ss -ltn | grep 5244 || echo PORT_NOT_LISTENING
ls /mnt/usb
