@echo off
chcp 936 >nul
setlocal
set "ADB=E:\MuMu\nx_main\adb.exe"
set "MUMU=E:\MuMu\nx_main\MuMuNxMain.exe"
set "DEV=127.0.0.1:7555"
set "APK=%~dp0apk\waixz-farm.apk"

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
echo [1/4] 模拟器没开，正在启动 MuMu...
start "" "%MUMU%"
echo       等待开机完成，最多 3 分钟...
set /a N=0
:WAIT_BOOT
timeout /t 5 /nobreak >nul
"%ADB%" connect %DEV% >nul 2>&1
set "BOOT="
for /f "tokens=*" %%b in ('""%ADB%" -s %DEV% shell getprop sys.boot_completed 2^>nul"') do set "BOOT=%%b"
if "%BOOT%"=="1" goto READY
set /a N+=1
if %N% GEQ 36 goto BOOT_FAIL
goto WAIT_BOOT

:BOOT_FAIL
echo [x] 模拟器启动超时，请手动打开 MuMu 后再运行本脚本。
pause
exit /b 1

:READY
echo [2/4] 安装 / 更新脚本 App...
"%ADB%" -s %DEV% install -r -g "%APK%" >"%TEMP%\waixz_install.txt" 2>&1
findstr /C:"Success" "%TEMP%\waixz_install.txt" >nul
if not errorlevel 1 goto INSTALLED
echo       旧版本签名不一致，先卸载再安装（时长在服务器上，不会丢）
"%ADB%" -s %DEV% uninstall com.waixz.farm >nul 2>&1
"%ADB%" -s %DEV% install -g "%APK%" >nul 2>&1
:INSTALLED

echo [3/4] 开启无障碍服务...
"%ADB%" -s %DEV% shell settings put secure enabled_accessibility_services com.waixz.farm/com.waixz.farm.AdsService
"%ADB%" -s %DEV% shell settings put secure accessibility_enabled 1

echo [4/4] 启动自动看广告...
"%ADB%" -s %DEV% shell am start -n com.waixz.farm/.MainActivity --ez autostart true >nul 2>&1

echo.
echo 已启动：脚本会自动点「看广告 领时长」，看够时长后跳过并校验到账。
echo 进度查看：在模拟器里打开「外星仔自动看广告」App，或运行 查看日志.bat
echo 全部广告看完后脚本会自动停止。
echo.
timeout /t 3 /nobreak >nul
exit /b 0
