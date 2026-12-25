@echo off
chcp 936 >nul
setlocal enabledelayedexpansion
title 外星仔自动看广告 - 控制台
REM ---- 自动查找 MuMu / adb（不再写死 E 盘）----
REM 优先级：环境变量 WAIXZ_ADB -> 各盘符常见安装布局 -> PATH 里的 adb
set "ADB="
set "MGR="
set "MUMAIN="
if defined WAIXZ_ADB if exist "%WAIXZ_ADB%" set "ADB=%WAIXZ_ADB%"
for %%D in (C D E F G H I J) do (
    if not defined ADB if exist "%%D:\MuMu\nx_main\adb.exe" (
        set "ADB=%%D:\MuMu\nx_main\adb.exe"
        set "MGR=%%D:\MuMu\nx_main\MuMuManager.exe"
        set "MUMAIN=%%D:\MuMu\nx_main\MuMuNxMain.exe"
    )
    if not defined ADB if exist "%%D:\MuMu\nx_device\15.0\shell\adb.exe" (
        set "ADB=%%D:\MuMu\nx_device\15.0\shell\adb.exe"
        set "MGR=%%D:\MuMu\nx_main\MuMuManager.exe"
        set "MUMAIN=%%D:\MuMu\nx_main\MuMuNxMain.exe"
    )
    if not defined ADB if exist "%%D:\Program Files\Netease\MuMuPlayer-12.0\shell\adb.exe" (
        set "ADB=%%D:\Program Files\Netease\MuMuPlayer-12.0\shell\adb.exe"
        set "MGR=%%D:\Program Files\Netease\MuMuPlayer-12.0\shell\MuMuManager.exe"
        set "MUMAIN=%%D:\Program Files\Netease\MuMuPlayer-12.0\MuMuNxMain.exe"
    )
)
if not defined ADB for /f "delims=" %%a in ('where adb 2^>nul') do if not defined ADB set "ADB=%%a"
if not defined MGR if defined ADB for %%F in ("%ADB%") do (
    if exist "%%~dpFMuMuManager.exe" set "MGR=%%~dpFMuMuManager.exe"
    if not defined MGR if exist "%%~dpF..\MuMuManager.exe" set "MGR=%%~dpF..\MuMuManager.exe"
)
if defined ADB for %%F in ("%ADB%") do (
    if not defined MUMAIN if exist "%%~dpFMuMuNxMain.exe" set "MUMAIN=%%~dpFMuMuNxMain.exe"
    if not defined MUMAIN if exist "%%~dpF..\MuMuNxMain.exe" set "MUMAIN=%%~dpF..\MuMuNxMain.exe"
    if not defined MUMAIN if exist "%%~dpF..\..\MuMuNxMain.exe" set "MUMAIN=%%~dpF..\..\MuMuNxMain.exe"
)
set "DEV=127.0.0.1:7555"
set "APK=%~dp0apk\waixz-farm.apk"
set "PKG=com.waixz.farm"
set "A11Y=com.waixz.farm/com.waixz.farm.AdsService"

if /i "%~1"=="start" set "ARG=1" & goto START
if /i "%~1"=="stop" set "ARG=1" & goto STOP
if /i "%~1"=="status" set "ARG=1" & goto STATUS
if /i "%~1"=="reboot" set "ARG=1" & goto REBOOT

if not defined ADB (
    echo [x] 找不到 adb.exe：已自动搜索 C~J 盘的 MuMu 常见安装位置。
    echo     如果 MuMu 装在其它位置：设置环境变量 WAIXZ_ADB 指向 adb.exe，
    echo     或编辑本文件顶部的 ADB 路径。
    pause
    exit /b 1
)

:menu
cls
echo ==================================================
echo          外星仔自动看广告 - 控制台
echo ==================================================
"%ADB%" connect %DEV% >nul 2>&1
"%ADB%" -s %DEV% shell echo ok >nul 2>&1
if errorlevel 1 (
    echo   模拟器：未连接
) else (
    set "VER="
    for /f "tokens=3" %%v in ('""%ADB%" -s %DEV% shell dumpsys package %PKG% | findstr versionName 2^>nul"') do set "VER=%%v"
    echo   模拟器：已连接    脚本版本：!VER!
)
echo.
echo   [1] 启动（装最新版 + 自动授权 + 开始看广告）
echo   [2] 停止（不会再自动跑）
echo   [3] 查看状态和日志
echo   [4] 重启模拟器
echo   [0] 退出
echo.
set "C="
set /p "C=请选择 [1]: "
if "%C%"=="" set "C=1"
if "%C%"=="1" goto START
if "%C%"=="2" goto STOP
if "%C%"=="3" goto STATUS
if "%C%"=="4" goto REBOOT
if "%C%"=="0" exit /b 0
goto menu

REM ============================================================ 启动
:START
cls
echo [1/5] 检查模拟器...
"%ADB%" -s %DEV% shell echo ok >nul 2>&1
if not errorlevel 1 goto EMU_OK
echo       模拟器没开，正在启动...
if exist "%MGR%" (
    "%MGR%" control -v 0 launch >nul 2>&1
) else (
    if defined MUMAIN start "" "%MUMAIN%"
)
set /a N=0
:WAIT_BOOT
timeout /t 5 /nobreak >nul
"%ADB%" connect %DEV% >nul 2>&1
set "BOOT="
for /f "tokens=*" %%b in ('""%ADB%" -s %DEV% shell getprop sys.boot_completed 2^>nul"') do set "BOOT=%%b"
if "%BOOT%"=="1" goto EMU_OK
set /a N+=1
if %N% GEQ 48 goto EMU_FAIL
goto WAIT_BOOT
:EMU_FAIL
echo [x] 模拟器启动超时，请打开 MuMu 后再试。
if defined ARG exit /b 0
pause
goto menu

:EMU_OK
echo [2/5] 安装 / 更新脚本 App...
"%ADB%" -s %DEV% install -r -g "%APK%" >"%TEMP%\waixz_install.txt" 2>&1
findstr /C:"Success" "%TEMP%\waixz_install.txt" >nul
if not errorlevel 1 goto INSTALLED
echo       旧版本签名不一致，先卸载再安装（时长在服务器上，不会丢）
"%ADB%" -s %DEV% uninstall %PKG% >nul 2>&1
"%ADB%" -s %DEV% install -g "%APK%" >nul 2>&1
:INSTALLED

echo [3/5] 授权（让 App 自己能修复无障碍）...
"%ADB%" -s %DEV% shell pm grant %PKG% android.permission.WRITE_SECURE_SETTINGS >nul 2>&1

echo [4/5] 打开无障碍服务...
"%ADB%" -s %DEV% shell settings put secure accessibility_enabled 0 >nul 2>&1
"%ADB%" -s %DEV% shell settings put secure enabled_accessibility_services '' >nul 2>&1
timeout /t 1 /nobreak >nul
"%ADB%" -s %DEV% shell settings put secure enabled_accessibility_services %A11Y% >nul 2>&1
"%ADB%" -s %DEV% shell settings put secure accessibility_enabled 1 >nul 2>&1

echo [5/5] 开始自动看广告...
"%ADB%" -s %DEV% shell am start -n %PKG%/.MainActivity --ez autostart true >nul 2>&1
timeout /t 3 /nobreak >nul
echo.
echo 已启动。之后不用再管：
echo   - 广告加载失败会自动退避重试（1/2/4/8/10 分钟）
echo   - 无障碍断线 / 模拟器重启会由 App 内置守护自动修复
echo   - 今日刷完自动挂起，明天 00:02 继续
echo.
echo 进度：模拟器里打开「外星仔自动看广告」，或选 [3] 看日志
if defined ARG exit /b 0
pause
goto menu

REM ============================================================ 停止
:STOP
cls
echo 正在停止...
"%ADB%" -s %DEV% shell am start -n %PKG%/.MainActivity --ez stop true >nul 2>&1
timeout /t 2 /nobreak >nul
"%ADB%" -s %DEV% shell input keyevent 3 >nul 2>&1
echo.
echo 已停止：脚本不再看广告，重启电脑/模拟器也不会自己跑。
echo 要恢复请选 [1]。
echo.
if defined ARG exit /b 0
pause
goto menu

REM ============================================================ 状态
:STATUS
cls
echo ---------------- 状态 ----------------
"%ADB%" -s %DEV% shell dumpsys package %PKG% | findstr versionName 2>nul
"%ADB%" -s %DEV% shell cat /sdcard/Android/data/%PKG%/files/status.json 2>nul
echo.
echo ---------------- 无障碍 ----------------
"%ADB%" -s %DEV% shell dumpsys accessibility | findstr /C:"Bound services" 2>nul
echo.
echo ---------------- 最近日志 ----------------
"%ADB%" -s %DEV% shell tail -n 30 /sdcard/Android/data/%PKG%/files/waixz.log 2>nul
echo.
if defined ARG exit /b 0
pause
goto menu

REM ============================================================ 重启模拟器
:REBOOT
cls
echo 正在重启模拟器（约 1 分钟）...
if exist "%MGR%" (
    "%MGR%" control -v 0 restart >nul 2>&1
) else (
    "%ADB%" -s %DEV% reboot >nul 2>&1
)
set /a N=0
:WAIT_REBOOT
timeout /t 5 /nobreak >nul
"%ADB%" connect %DEV% >nul 2>&1
set "BOOT="
for /f "tokens=*" %%b in ('""%ADB%" -s %DEV% shell getprop sys.boot_completed 2^>nul"') do set "BOOT=%%b"
if "%BOOT%"=="1" goto REBOOT_OK
set /a N+=1
if %N% GEQ 48 goto REBOOT_FAIL
goto WAIT_REBOOT
:REBOOT_OK
echo 模拟器已重启。App 内置守护会自动把无障碍接回来，并在 30 秒内继续看广告。
echo.
if defined ARG exit /b 0
pause
goto menu
:REBOOT_FAIL
echo [x] 重启超时，请手动检查 MuMu。
if defined ARG exit /b 0
pause
goto menu
