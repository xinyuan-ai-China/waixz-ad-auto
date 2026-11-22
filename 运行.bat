@echo off
chcp 65001 >nul
cd /d "%~dp0"
set PYTHONIOENCODING=utf-8
echo ============================================
echo  外星�?自动看广告领时长
echo  参数可改�?-ads 数量  --hold 静置秒数
echo ============================================
python waixingzai_ads.py --ads 3
echo.
echo 运行结束，按任意键关闭窗�?pause >nul
