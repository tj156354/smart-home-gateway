@echo off
chcp 65001 >nul
title 智能家居 - 远程访问 (cpolar 穿透 Home Assistant 8123)

set "CPOLAR=D:\new\cpolar.exe"
set "LOG=%~dp0cpolar.log"

echo ==========================================
echo   智能家居 远程访问 (cpolar 穿透 Home Assistant)
echo   把本地 HA (8123) 暴露为公网 https 地址
echo ==========================================
echo.

if not exist "%CPOLAR%" (
    echo [X] 未找到 cpolar: %CPOLAR%
    echo     请确认 cpolar 安装路径, 或直接打开 cpolar 客户端手动穿透 8123
    pause
    exit /b 1
)

echo [1/3] 关闭已有 cpolar 进程 ...
taskkill /IM cpolar.exe /F >nul 2>&1

echo [2/3] 启动穿透 8123 端口 ...
del "%LOG%*" >nul 2>&1
start "" /min "%CPOLAR%" http 8123 -log="%LOG%" -log-level=INFO

echo [3/3] 正在获取公网地址 (约 8 秒) ...
timeout /t 8 /nobreak >nul

powershell -NoProfile -Command "$u=Select-String -Path '%LOG%*' -Pattern 'https://[A-Za-z0-9._-]+\.cpolar\.(top|cn|io)' -AllMatches | %%{$_.Matches.Value} | Select-Object -Unique -First 1; if($u){Write-Host ''; Write-Host ('  >> 公网地址: ' + $u) -ForegroundColor Green; Write-Host ''}else{Write-Host '  未解析到地址, 请查看最小化的 cpolar 窗口' -ForegroundColor Yellow}"

echo ------------------------------------------
echo 用法:
echo   1. 手机 HA App 用上面的 [公网地址] 作为服务器/外部地址即可远程控制
echo   2. 免费版地址每次重启 cpolar 都会变; 变了就重新运行本脚本看新地址
echo   3. 作为服务器的本电脑需保持开机, cpolar 窗口(最小化)不要关闭
echo ------------------------------------------
echo.
echo 按任意键退出 (穿透会在后台继续运行) ...
pause >nul
