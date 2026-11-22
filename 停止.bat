@echo off
chcp 936 >nul
setlocal
set "ADB=E:\MuMu\nx_main\adb.exe"
set "DEV=127.0.0.1:7555"

echo 正在停止自动看广告（守护进程 + 脚本）...
if not exist "%~dp0logs" mkdir "%~dp0logs"
echo stop > "%~dp0logs\watchdog.stop"
powershell -NoProfile -Command "Get-CimInstance Win32_Process -Filter \"Name='pythonw.exe' OR Name='python.exe'\" | Where-Object { $_.CommandLine -like '*watchdog.py*' } | ForEach-Object { Stop-Process -Id $_.ProcessId -Force }" >nul 2>&1

"%ADB%" -s %DEV% shell am start -n com.waixz.farm/.MainActivity --ez stop true >nul 2>&1
timeout /t 2 /nobreak >nul
"%ADB%" -s %DEV% shell input keyevent 3 >nul 2>&1

echo 已停止。要恢复请双击 一键启动.bat
timeout /t 4 /nobreak >nul
exit /b 0