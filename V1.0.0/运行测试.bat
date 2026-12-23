@echo off
chcp 65001 >nul
title 局域网文件共享 · 运行测试
cd /d "%~dp0"

call "%~dp0构建.bat"
if errorlevel 1 exit /b 1

rem 去掉路径末尾的反斜杠，避免 -Dlfs.home="...\" 转义掉结束引号
set "PROJECT_DIR=%~dp0"
if "%PROJECT_DIR:~-1%"=="\" set "PROJECT_DIR=%PROJECT_DIR:~0,-1%"

echo.
echo  ==============================================
echo   运行综合测试（约 10~30 秒）
echo  ==============================================
echo.
java -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 -Dlfs.home="%PROJECT_DIR%" -cp "build\classes;lib\*" TestSuite
set TEST_EXIT=%ERRORLEVEL%

echo.
if %TEST_EXIT%==0 (
  echo  [通过] 全部测试通过
) else (
  echo  [失败] 存在失败用例，请查看上面的输出
)
echo.
pause
exit /b %TEST_EXIT%
