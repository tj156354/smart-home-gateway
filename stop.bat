@echo off
chcp 65001 >nul
title 智能家居网关 - 停止服务

echo 正在停止所有服务...

:: 停止Node.js进程（MQTT Broker + Zigbee2MQTT）
taskkill /fi "WINDOWTITLE eq MQTT Broker" /f >nul 2>&1
taskkill /fi "WINDOWTITLE eq Zigbee2MQTT" /f >nul 2>&1

echo [完成] 所有服务已停止
pause
