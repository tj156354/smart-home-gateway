@echo off
chcp 65001 >nul
title 智能家居中控 - 桌面客户端打包

echo ==========================================
echo   智能家居中控 桌面客户端打包
echo ==========================================
echo.

cd /d "%~dp0desktop"

echo [1/3] 检查 Node.js 环境...
node -v >nul 2>&1
if errorlevel 1 (
    echo [错误] 未找到 Node.js
    pause
    exit /b 1
)
echo [√] Node.js 正常

echo.
echo [2/3] 安装依赖 (首次较慢, 会下载Electron)...
call npm install
if errorlevel 1 (
    echo [错误] 依赖安装失败
    pause
    exit /b 1
)
echo [√] 依赖安装完成

echo.
echo [3/3] 打包 Electron 应用...
call npm run dist
if errorlevel 1 (
    echo [错误] 打包失败
    pause
    exit /b 1
)

echo.
echo ==========================================
echo   打包完成！
echo   安装包位置: desktop\release\
echo ==========================================
echo.
explorer release
pause
