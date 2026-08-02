@echo off
chcp 65001 >nul
title 智能家居网关 - 一键启动
setlocal

echo ========================================
echo     智能家居网关中控系统 - 一键启动
echo ========================================
echo.

:: 设置环境
set JAVA_HOME=D:\new\jdk
set PATH=%JAVA_HOME%\bin;%PATH%
cd /d %~dp0

:: ============================================================
:: 第一步：启动 Docker + Home Assistant（HA 跑在 Docker 里，必须先起）
:: ============================================================
echo [1/5] 启动 Docker 引擎 + Home Assistant...
docker info >nul 2>&1
if errorlevel 1 (
    echo   Docker 未运行，正在启动 Docker Desktop ...
    start "" "C:\Program Files\Docker\Docker\Docker Desktop.exe"
    echo   等待 Docker 引擎就绪（最多约 2 分钟）...
    powershell -NoProfile -Command "for($i=0;$i -lt 40;$i++){ docker info *> $null; if($LASTEXITCODE -eq 0){exit 0}; Start-Sleep -Seconds 3 }; exit 1"
    if errorlevel 1 (
        echo   [警告] Docker 引擎启动超时，请手动确认 Docker Desktop 是否已启动后重试。
    )
)
docker compose -f docker-compose-ha.yml up -d
echo [完成] Home Assistant 已启动 (http://localhost:8123)
echo.

:: ============================================================
:: 第二步：确认 Mosquitto 服务（安装时已注册为 Windows 服务）
:: ============================================================
echo [2/5] MQTT Broker (Mosquitto)...
net start mosquitto >nul 2>&1
echo [完成] Mosquitto 已运行 (端口 1883)
echo.

:: ============================================================
:: 第三步：启动 Zigbee2MQTT
:: ============================================================
echo [3/5] 启动 Zigbee2MQTT (COM3)...
start "Zigbee2MQTT" /min cmd /c "cd zigbee2mqtt && node start-z2m.js"
timeout /t 5 /nobreak >nul
echo [完成] Zigbee2MQTT 已启动 (面板 http://localhost:8080)
echo. 

:: ============================================================
:: 第四步：远程访问（花生壳 HskService 为 Windows 服务，已开机自启）
:: 固定公网地址: https://6585wg5039qc.vicp.fun  ->  本地 127.0.0.1:8123
:: ============================================================
echo [4/5] 远程访问 (花生壳内网穿透，服务自启)...
sc query HskService | find "RUNNING" >nul 2>&1
if errorlevel 1 (
    echo   [提示] 花生壳服务未运行，请打开花生壳客户端确认穿透状态。
) else (
    echo [完成] 花生壳穿透运行中 -^> https://6585wg5039qc.vicp.fun
)
echo.

:: ============================================================
:: 第五步：启动 Spring Boot 网关服务
:: ============================================================
echo [5/5] 启动智能家居网关服务...
echo.
echo ========================================
echo   Home Assistant: http://localhost:8123
echo   公网访问(手机): https://6585wg5039qc.vicp.fun
echo   控制面板:       http://localhost:8090
echo   Zigbee2MQTT:    http://localhost:8080
echo ========================================
echo.
echo 提示: 关闭此窗口停止网关服务
echo.

:: 打开浏览器
start http://localhost:8123
start http://localhost:8090

mvn spring-boot:run -q
