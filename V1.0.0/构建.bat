@echo off
chcp 65001 >nul
setlocal enabledelayedexpansion
cd /d "%~dp0"

echo.
echo  ==============================================================
echo         构建 局域网文件共享服务（Java 版）
echo  ==============================================================
echo.

where javac >nul 2>nul
if errorlevel 1 (
  echo  [错误] 未找到 javac，请先安装 JDK 17 或更高版本，并配置 PATH。
  echo    下载地址：https://adoptium.net/
  pause
  exit /b 1
)

if not exist "lib" mkdir "lib"
if not exist "lib\zxing-core-3.5.3.jar" (
  echo  [1/3] 未找到 ZXing，正在从 Maven Central 下载...
  powershell -NoProfile -ExecutionPolicy Bypass -Command "$ProgressPreference='SilentlyContinue'; Invoke-WebRequest -Uri 'https://repo1.maven.org/maven2/com/google/zxing/core/3.5.3/core-3.5.3.jar' -OutFile 'lib\zxing-core-3.5.3.jar'"
  if errorlevel 1 (
    echo  [错误] 下载失败。请手动下载 core-3.5.3.jar 放到 lib 目录：
    echo    https://repo1.maven.org/maven2/com/google/zxing/core/3.5.3/core-3.5.3.jar
    pause
    exit /b 1
  )
) else (
  echo  [1/3] ZXing 已存在，跳过下载。
)

echo  [2/3] 清理旧的 class 文件...
if exist "build\classes" rmdir /s /q "build\classes" >nul 2>nul
if not exist "build\classes" mkdir "build\classes"

echo  [3/3] 编译 Java 源码...
javac -encoding UTF-8 -cp "lib\*" -d "build\classes" *.java
if errorlevel 1 (
  echo.
  echo  [错误] 编译失败，请检查上面的错误信息。
  pause
  exit /b 1
)

echo.
echo  [完成] 编译成功：build\classes
echo.
endlocal
exit /b 0
