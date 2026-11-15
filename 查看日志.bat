@echo off
chcp 936 >nul
set "ADB=E:\MuMu\nx_main\adb.exe"
set "DEV=127.0.0.1:7555"
echo 正在显示运行日志（Ctrl+C 退出）...
echo.
"%ADB%" -s %DEV% logcat -s waixz:I
