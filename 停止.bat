@echo off
chcp 936 >nul
setlocal
set "ADB=E:\MuMu\nx_main\adb.exe"
set "DEV=127.0.0.1:7555"

echo ==================================================
echo    外星仔自动看广告 - 停止
echo ==================================================
echo.
echo [1/4] 写入停止标记（防止守护进程被自动拉起）...
if not exist "%~dp0logs" mkdir "%~dp0logs"
echo stop > "%~dp0logs\watchdog.stop"

echo [2/4] 关闭守护进程...
powershell -NoProfile -Command "Get-CimInstance Win32_Process -Filter \"Name='pythonw.exe' OR Name='python.exe'\" | Where-Object { $_.CommandLine -like '*watchdog.py*' } | ForEach-Object { Stop-Process -Id $_.ProcessId -Force }" >nul 2>&1

echo [3/4] 关闭计划任务和开机启动...
schtasks /change /tn "waixz-watchdog" /disable >nul 2>&1
set "STARTUP=%APPDATA%\Microsoft\Windows\Start Menu\Programs\Startup"
if exist "%STARTUP%\waixz-watchdog.lnk" ren "%STARTUP%\waixz-watchdog.lnk" "waixz-watchdog.lnk.off" >nul 2>&1

echo [4/4] 停止脚本 App...
"%ADB%" connect %DEV% >nul 2>&1
"%ADB%" -s %DEV% shell am start -n com.waixz.farm/.MainActivity --ez stop true >nul 2>&1
timeout /t 2 /nobreak >nul
"%ADB%" -s %DEV% shell input keyevent 3 >nul 2>&1

echo.
echo 已完全停止：
echo   - 脚本不再看广告
echo   - 守护进程已退出，计划任务 / 开机启动已关闭，不会再自动跑
echo.
echo 要恢复：双击「外星仔-启动」
echo.
timeout /t 6 /nobreak >nul
exit /b 0
