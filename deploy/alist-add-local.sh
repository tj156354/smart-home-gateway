#!/bin/bash
# 在 AList 里预挂两块外接硬盘为本地存储
TOKEN=$(curl -s -X POST http://127.0.0.1:5244/api/auth/login -H 'Content-Type: application/json' -d '{"username":"admin","password":"__REDACTED_ALIST__"}' | sed -n 's/.*"token":"\([^"]*\)".*/\1/p')
echo TOKEN_LEN=${#TOKEN}
curl -s -X POST http://127.0.0.1:5244/api/admin/storage/create -H "Authorization: $TOKEN" -H 'Content-Type: application/json' -d '{"mount_path":"/TJ","order":0,"driver":"Local","addition":"{\"root_folder_path\":\"/mnt/usb/TJ\"}"}'
echo
curl -s -X POST http://127.0.0.1:5244/api/admin/storage/create -H "Authorization: $TOKEN" -H 'Content-Type: application/json' -d '{"mount_path":"/影音文件","order":0,"driver":"Local","addition":"{\"root_folder_path\":\"/mnt/usb/影音文件\"}"}'
echo
curl -s http://127.0.0.1:5244/api/admin/storage/list -H "Authorization: $TOKEN" | head -c 800
