#!/bin/bash
set -e
APP=/root/smart-home/gateway-app
if ! grep -q "JAVA_TOOL_OPTIONS" "$APP/.env"; then
  echo 'JAVA_TOOL_OPTIONS=-Xmx448m -Xms128m -XX:MaxMetaspaceSize=160m -XX:+UseSerialGC' >> "$APP/.env"
  echo "heap cap added"
else
  echo "heap cap already exists"
fi
cd "$APP"
docker compose up --build -d
sleep 5
docker ps --format '{{.Names}} {{.Status}}' | grep smart-home || true
echo DONE_ALL
