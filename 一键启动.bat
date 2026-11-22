@echo off
chcp 936 >nul
setlocal enabledelayedexpansion
set "ADB=E:\MuMu\nx_main\adb.exe"
set "MUMU=E:\MuMu\nx_main\MuMuNxMain.exe"
set "DEV=127.0.0.1:7555"
set "APK=%~dp0apk\waixz-farm.apk"
set "PYW="
for %%p in (pythonw.exe) do set "PYW=%%~$PATH:p"
if not defined PYW if exist "%LOCALAPPDATA%\Programs\Python\Python312\pythonw.exe" set "PYW=%LOCALAPPDATA%\Programs\Python\Python312\pythonw.exe"
if not defined PYW if exist "%LOCALAPPDATA%\Programs\Python\Python311\pythonw.exe" set "PYW=%LOCALAPPDATA%\Programs\Python\Python311\pythonw.exe"

echo ==================================================
echo    外星仔加速器 - 自动看广告   一键启动
echo ==================================================
echo.

if not exist "%ADB%" (
    echo [x] 找不到 adb: %ADB%
    echo     请确认 MuMu 安装在 E:\MuMu
    pause
    exit /b 1
)
if not exist "%APK%" (
    echo [x] 找不到脚本安装包: %APK%
    pause
    exit /b 1
)

"%ADB%" start-server >nul 2>&1
"%ADB%" connect %DEV% >nul 2>&1
"%ADB%" -s %DEV% shell echo ok >nul 2>&1
if errorlevel 1 goto START_EMU
goto READY

:START_EMU
echo [1/5] 模拟器没开，正在启动 MuMu...
start "" "%MUMU%"
echo       等待开机完成，最多 4 分钟...
set /a N=0
:WAIT_BOOT
timeout /t 5 /nobreak >nul
"%ADB%" connect %DEV% >nul 2>&1
set "BOOT="
for /f "tokens=*" %%b in ('""%ADB%" -s %DEV% shell getprop sys.boot_completed 2^>nul"') do set "BOOT=%%b"
if "%BOOT%"=="1" goto READY
set /a N+=1
if %N% GEQ 48 goto BOOT_FAIL
goto WAIT_BOOT

:BOOT_FAIL
echo [x] 模拟器启动超时，请手动打开 MuMu 后再运行本脚本。
echo     守护进程会自动检测，模拟器开机后也会自动接管。
pause
exit /b 1

:READY
echo [2/5] 安装 / 更新脚本 App...
"%ADB%" -s %DEV% install -r -g "%APK%" >"%TEMP%\waixz_install.txt" 2>&1
findstr /C:"Success" "%TEMP%\waixz_install.txt" >nul
if not errorlevel 1 goto INSTALLED
echo       旧版本签名不一致，先卸载再安装（时长在服务器上，不会丢）
"%ADB%" -s %DEV% uninstall com.waixz.farm >nul 2>&1
"%ADB%" -s %DEV% install -g "%APK%" >nul 2>&1
:INSTALLED

echo [3/5] 开启无障碍服务...
"%ADB%" -s %DEV% shell settings put secure enabled_accessibility_services com.waixz.farm/com.waixz.farm.AdsService
"%ADB%" -s %DEV% shell settings put secure accessibility_enabled 1

echo [4/5] 启动自动看广告...
"%ADB%" -s %DEV% shell am force-stop com.waixz.farm >nul 2>&1
timeout /t 1 /nobreak >nul
"%ADB%" -s %DEV% shell settings put secure enabled_accessibility_services com.waixz.farm/com.waixz.farm.AdsService >nul 2>&1
"%ADB%" -s %DEV% shell settings put secure accessibility_enabled 1 >nul 2>&1
"%ADB%" -s %DEV% shell am start -n com.waixz.farm/.MainActivity --ez autostart true >nul 2>&1

echo [5/5] 启动无人值守守护进程...
if not exist "%~dp0logs" mkdir "%~dp0logs"
if exist "%~dp0logs\watchdog.stop" del /q "%~dp0logs\watchdog.stop" >nul 2>&1
powershell -NoProfile -Command "Get-CimInstance Win32_Process -Filter \"Name='pythonw.exe' OR Name='python.exe'\" | Where-Object { $_.CommandLine -like '*watchdog.py*' } | ForEach-Object { Stop-Process -Id $_.ProcessId -Force }" >nul 2>&1
if defined PYW (
    > "%~dp0logs\run-watchdog.cmd" echo @echo off
    >>"%~dp0logs\run-watchdog.cmd" echo cd /d "%~dp0"
    >>"%~dp0logs\run-watchdog.cmd" echo :loop
    >>"%~dp0logs\run-watchdog.cmd" echo "%PYW%" "%~dp0watchdog.py"
    >>"%~dp0logs\run-watchdog.cmd" echo if errorlevel 4 exit /b 0
    >>"%~dp0logs\run-watchdog.cmd" echo if exist "%~dp0logs\watchdog.stop" exit /b 0
    >>"%~dp0logs\run-watchdog.cmd" echo timeout /t 10 /nobreak ^>nul
    >>"%~dp0logs\run-watchdog.cmd" echo goto loop
    start "" wscript.exe "%~dp0启动守护.vbs"
) else (
    echo       [i] 没找到 pythonw.exe，守护进程未启动（脚本本身仍会自动跑）
)

set "STARTUP=%APPDATA%\Microsoft\Windows\Start Menu\Programs\Startup"
if exist "%~dp0启动守护.vbs" (
    powershell -NoProfile -Command "$s=(New-Object -ComObject WScript.Shell).CreateShortcut('%STARTUP%\waixz-watchdog.lnk'); $s.TargetPath='%~dp0启动守护.vbs'; $s.WorkingDirectory='%~dp0'; $s.Save()" >nul 2>&1
    powershell -NoProfile -Command "$a=New-ScheduledTaskAction -Execute 'wscript.exe' -Argument '\"%~dp0启动守护.vbs\"'; $t=New-ScheduledTaskTrigger -Once -At (Get-Date).AddMinutes(2) -RepetitionInterval (New-TimeSpan -Minutes 5); Register-ScheduledTask -TaskName 'waixz-watchdog' -Action $a -Trigger $t -Force -ErrorAction SilentlyContinue | Out-Null" >nul 2>&1
)

echo.
echo 已启动。
echo  - 自动点「看广告 领时长」→ 看够时长 → 跳过 → 校验到账
echo  - 卡住 / 无障碍断连 / 模拟器重启都会自动恢复，不需要人盯着
echo  - 今日看完后自动挂起，明天 00:02 自动继续
echo  - 电脑重启后守护进程也会自动起来（启动项 + 计划任务）
echo.
echo 进度查看：模拟器里打开「外星仔自动看广告」App，或双击 查看日志.bat
echo 停止全部：双击 停止.bat
echo.
timeout /t 6 /nobreak >nul
exit /b 0