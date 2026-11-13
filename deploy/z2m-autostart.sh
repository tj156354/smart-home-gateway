#!/bin/bash
# Zigbee 棒插入后自动启动 zigbee2mqtt（cron 每分钟）；棒未插则什么都不做。
# 归属决策：棒后期插 J3160，配置已从 N1 克隆（serial.port=/dev/ttyUSB0）。
STICK=""
ls /dev/serial/by-id/ 2>/dev/null | grep -qi -e zigbee -e cc2538 -e cc2652 -e sonoff -e slzb && STICK=byid
[ -z "$STICK" ] && [ -e /dev/ttyUSB0 ] && STICK=ttyUSB0
[ -z "$STICK" ] && exit 0
docker ps | grep -q zigbee2mqtt && exit 0
cd /vol1/smarthome && docker compose --profile zigbee up -d zigbee2mqtt
