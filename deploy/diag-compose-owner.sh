#!/bin/bash
# 只读体检：确认 tailscale/homeassistant/mosquitto 三个容器是否由 /vol1/smarthome/compose.yaml 管理，
# 以及各自容器内 resolv.conf 现状（决定能否用 compose up -d 安全重建）
set -u
for c in tailscale homeassistant mosquitto smart-home-gateway; do
  echo "===== $c ====="
  docker inspect "$c" --format 'state={{.State.Status}} started={{.State.StartedAt}} project={{index .Config.Labels "com.docker.compose.project"}} service={{index .Config.Labels "com.docker.compose.service"}} cfgfile={{index .Config.Labels "com.docker.compose.project.config_files"}}' 2>&1
  echo "--- resolv.conf ---"
  docker exec "$c" cat /etc/resolv.conf 2>&1 | head -10
  echo "--- dns override in inspect ---"
  docker inspect "$c" --format 'HostConfig.Dns={{.HostConfig.Dns}}' 2>&1
done
echo "===== compose config -q ====="
cd /vol1/smarthome && docker compose -f /vol1/smarthome/compose.yaml config -q && echo "COMPOSE_CONFIG_OK"
echo "===== compose ps ====="
cd /vol1/smarthome && docker compose -f /vol1/smarthome/compose.yaml ps 2>&1
exit 0
