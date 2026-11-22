@echo off
chcp 936 >nul
setlocal
set "ADB=E:\MuMu\nx_main\adb.exe"
set "DEV=127.0.0.1:7555"

"%ADB%" connect %DEV% >nul 2>&1

echo ==================================================
echo    运行状态 / 日志
echo ==================================================
echo.
echo ---- 脚本状态 ----
"%ADB%" -s %DEV% shell cat /sdcard/Android/data/com.waixz.farm/files/status.json 2>nul
echo.
echo ---- 脚本日志（最近 40 条）----
"%ADB%" -s %DEV% shell tail -n 40 /sdcard/Android/data/com.waixz.farm/files/waixz.log 2>nul
echo.
echo ---- 守护进程日志（最近 30 条）----
if exist "%~dp0logs\watchdog.log" (
    powershell -NoProfile -Command "Get-Content -Tail 30 -Encoding UTF8 '%~dp0logs\watchdog.log'"
) else (
    echo （还没有守护进程日志）
)
echo.
echo ---- 守护进程是否在跑 ----
powershell -NoProfile -Command "Get-CimInstance Win32_Process -Filter \"Name='pythonw.exe' OR Name='python.exe'\" | Where-Object { $_.CommandLine -like '*watchdog.py*' } | Select-Object -First 1 ProcessId"
echo.
pause
exit /b 0