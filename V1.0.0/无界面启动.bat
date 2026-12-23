@echo off
chcp 65001 >nul
title 局域网文件共享服务 · 无界面模式
color 0B
cd /d "%~dp0"

call "%~dp0构建.bat"
if errorlevel 1 exit /b 1

rem 去掉路径末尾的反斜杠，避免 -Dlfs.home="...\" 转义掉结束引号
set "PROJECT_DIR=%~dp0"
if "%PROJECT_DIR:~-1%"=="\" set "PROJECT_DIR=%PROJECT_DIR:~0,-1%"

echo.
echo  正在以无界面模式启动（适合服务器 / 远程桌面）。
echo  按 Ctrl+C 停止服务。
echo.
java -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 -Dlfs.home="%PROJECT_DIR%" -cp "build\classes;lib\*" Main --headless %*

echo.
pause
