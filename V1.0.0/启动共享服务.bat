@echo off
chcp 65001 >nul
title 局域网文件共享服务 · Java 管理控制台版
color 0B
cd /d "%~dp0"

echo.
echo  ==============================================================
echo     局域网文件共享服务  ·  Java 管理控制台版
echo     Local File Server  V1.0.0
echo  ==============================================================
echo.

where java >nul 2>nul
if errorlevel 1 (
  echo  [错误] 未找到 java，请先安装 JDK 17 或更高版本，并配置 PATH。
  echo    下载地址：https://adoptium.net/
  pause
  exit /b 1
)

call "%~dp0构建.bat"
if errorlevel 1 exit /b 1

rem 去掉路径末尾的反斜杠：否则 -Dlfs.home="...\" 会把结束引号转义掉，
rem 导致后面的 -cp / Main 参数被吞掉（java 只打印用法）。
set "PROJECT_DIR=%~dp0"
if "%PROJECT_DIR:~-1%"=="\" set "PROJECT_DIR=%PROJECT_DIR:~0,-1%"

echo.
echo  正在启动管理控制台...
echo  （关闭管理控制台窗口即可停止服务）
echo.
java -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 -Dlfs.home="%PROJECT_DIR%" -cp "build\classes;lib\*" Main %*

echo.
echo  -------------------------------------------------------------
echo   服务已停止。若要再次启动，请重新运行本脚本。
echo  -------------------------------------------------------------
echo.
pause
