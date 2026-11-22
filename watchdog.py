# -*- coding: utf-8 -*-
"""外星仔自动看广告 —— 电脑端守护进程（无人值守）。

作用：让脚本彻底不需要人盯着。定期检查模拟器和脚本状态，发现异常自动修复：

  1. 模拟器没开 / 开机没完成      → 拉起 MuMu 并等待开机
  2. 无障碍服务被关 / 没连上      → 用 adb 重新打开并重启脚本 App
  3. 脚本进程被杀 / 卡死不动      → 杀掉重开，接着上次的状态继续
  4. 连续 3 次都救不回来          → 重启模拟器（不会无限重启）
  5. 今日广告已看完               → 不打扰，等 App 自己第二天 00:02 继续

启动方式：由「一键启动.bat」用 pythonw 在后台拉起，无窗口。
停止方式：双击「停止.bat」，或删除 logs\\watchdog.stop 之前先建这个文件。
"""
from __future__ import annotations

import json
import os
import re
import socket
import subprocess
import sys
import tempfile
import threading
import time
import traceback
from datetime import datetime

BASE = os.path.dirname(os.path.abspath(__file__))
LOG_DIR = os.path.join(BASE, "logs")
LOG_FILE = os.path.join(LOG_DIR, "watchdog.log")
STOP_FILE = os.path.join(LOG_DIR, "watchdog.stop")
STATUS_JSON = "/sdcard/Android/data/com.waixz.farm/files/status.json"
PKG = "com.waixz.farm"
A11Y = "com.waixz.farm/com.waixz.farm.AdsService"
TARGET = "com.etalien.booster"
LOCK_PORT = 47801

DEFAULT_CFG = {
    "serial": "127.0.0.1:7555",
    "adb_path": r"E:\MuMu\nx_main\adb.exe",
    "emulator_path": r"E:\MuMu\nx_main\MuMuNxMain.exe",
    "mumu_manager": r"E:\MuMu\nx_main\MuMuManager.exe",
    "vm_index": "0",
}

CHECK_SECONDS = 20          # 多久检查一次
BOOT_WAIT_SECONDS = 240     # 等模拟器开机的最长时间
STALE_SECONDS = 150         # status.json 多久没更新算卡死
STALL_SECONDS = 25 * 60     # 多久没进展算卡死
A11Y_LABEL = "外星仔自动看广告"

HB = time.time()            # 主循环心跳，卡住时靠后台线程自杀重启


def load_cfg() -> dict:
    cfg = dict(DEFAULT_CFG)
    try:
        with open(os.path.join(BASE, "config.json"), "r", encoding="utf-8") as f:
            cfg.update(json.load(f))
    except Exception:
        pass
    return cfg


CFG = load_cfg()
ADB = CFG.get("adb_path") or "adb"
SERIAL = CFG.get("serial") or "127.0.0.1:7555"
EMULATOR = CFG.get("emulator_path") or ""
MUMU_MANAGER = CFG.get("mumu_manager") or ""
VM_INDEX = str(CFG.get("vm_index") or "0")


def log(msg: str) -> None:
    os.makedirs(LOG_DIR, exist_ok=True)
    line = datetime.now().strftime("%Y-%m-%d %H:%M:%S") + "  " + msg
    try:
        if os.path.exists(LOG_FILE) and os.path.getsize(LOG_FILE) > 1024 * 1024:
            os.replace(LOG_FILE, LOG_FILE + ".1")
        with open(LOG_FILE, "a", encoding="utf-8") as f:
            f.write(line + "\n")
    except Exception:
        pass
    try:
        print(line, flush=True)
    except Exception:
        pass


def _run(cmd: list, timeout: int) -> str:
    """跑一个命令，输出写临时文件而不是管道。

    Windows 上 adb 会拉起常驻的 adb server 并继承管道句柄，
    用 capture_output 一旦超时就会卡死读不回来（守护进程会假死）。
    写文件就没有句柄继承问题。
    """
    out = ""
    try:
        with tempfile.TemporaryFile() as f:
            p = subprocess.Popen(
                cmd,
                stdin=subprocess.DEVNULL,
                stdout=f,
                stderr=f,
                creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
            )
            try:
                p.wait(timeout=timeout)
            except subprocess.TimeoutExpired:
                p.kill()
                try:
                    p.wait(timeout=5)
                except Exception:
                    pass
            f.seek(0)
            out = f.read().decode("utf-8", "ignore")
    except Exception:
        pass
    return out


def adb(*args: str, timeout: int = 20) -> str:
    """执行 adb，失败返回空串，绝不抛异常。"""
    return _run([ADB, "-s", SERIAL, *args], timeout)


def adb_raw(*args: str, timeout: int = 20) -> str:
    return _run([ADB, *args], timeout)


def ash(cmd: str, timeout: int = 20) -> str:
    return adb("shell", cmd, timeout=timeout)


def device_ready() -> bool:
    adb_raw("connect", SERIAL, timeout=10)
    if "device" not in adb("get-state", timeout=8):
        return False
    return ash("getprop sys.boot_completed").strip() == "1"


def mumu_vm_started() -> bool:
    """模拟器实例是否已经启动（用户可能只是关掉了实例，主窗口还开着）。"""
    if not MUMU_MANAGER or not os.path.isfile(MUMU_MANAGER):
        return False
    out = _run([MUMU_MANAGER, "info", "-v", VM_INDEX], 25)
    return '"is_android_started": true' in out


def start_emulator() -> bool:
    """启动模拟器实例。

    以前这里是反复执行 MuMuNxMain.exe：模拟器实例已经关掉时，这样只会把
    主窗口一次次弹到前台，看着就像「一直在弹模拟器」。现在优先用
    MuMuManager 启动实例，实例已经在跑就什么都不做。
    """
    if mumu_vm_started():
        return True
    if MUMU_MANAGER and os.path.isfile(MUMU_MANAGER):
        log("模拟器实例没启动，用 MuMuManager 拉起（不会反复弹窗）…")
        _run([MUMU_MANAGER, "control", "-v", VM_INDEX, "launch"], 60)
    elif EMULATOR and os.path.isfile(EMULATOR):
        log("找不到 MuMuManager，改为启动 MuMu 主程序 …")
        try:
            subprocess.Popen([EMULATOR], cwd=os.path.dirname(EMULATOR),
                             stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        except Exception as e:
            log("！启动 MuMu 失败：%s" % e)
    else:
        log("！找不到 MuMu 启动器：%s" % EMULATOR)
        return False
    return wait_boot()


def wait_boot() -> bool:
    global HB
    t0 = time.time()
    while time.time() - t0 < BOOT_WAIT_SECONDS:
        HB = time.time()          # 等开机期间也要给心跳续命，别被自己判成卡死
        if device_ready():
            log("模拟器已开机（等了 %d 秒）" % int(time.time() - t0))
            return True
        time.sleep(5)
    log("等模拟器开机超时（%d 秒）" % BOOT_WAIT_SECONDS)
    return False


def read_status() -> dict | None:
    raw = ash("cat %s" % STATUS_JSON, timeout=10).strip()
    if not raw.startswith("{"):
        return None
    try:
        return json.loads(raw.splitlines()[-1])
    except Exception:
        return None


def a11y_enabled() -> bool:
    return A11Y in ash("settings get secure enabled_accessibility_services")


def a11y_bound() -> bool:
    """真正绑上了才算数：只写设置不绑定，系统不会把无障碍连上。"""
    out = ash("dumpsys accessibility | grep -m1 'Bound services'")
    return A11Y_LABEL in out


def enable_a11y() -> None:
    """真正把无障碍连上。

    只把同样的值再写一遍不会触发系统重新绑定；必须先清空/关掉，
    让设置真的发生变化，再写回去，系统才会重新 bind。
    """
    ash("settings put secure accessibility_enabled 0")
    ash("settings put secure enabled_accessibility_services ''")
    time.sleep(1)
    ash("settings put secure enabled_accessibility_services %s" % A11Y)
    ash("settings put secure accessibility_enabled 1")


def app_alive() -> bool:
    return bool(ash("pidof %s" % PKG).strip())


def launch_app() -> None:
    ash("am start -n %s/.MainActivity --ez autostart true" % PKG)


def recover(reason: str) -> None:
    """把脚本 App 彻底重启一次，状态会从 prefs 里自动恢复。"""
    log("发现异常：%s → 自动重启脚本" % reason)
    ash("am force-stop %s" % PKG)
    time.sleep(1)
    enable_a11y()
    time.sleep(1)
    launch_app()
    time.sleep(3)


def target_installed() -> bool:
    return "package:" in ash("pm list packages %s" % TARGET)


class Watchdog:
    def __init__(self) -> None:
        self.fail_streak = 0
        self.last_reboot = 0.0
        self.last_emulator_try = 0.0
        self.last_health_log = 0.0
        self.last_recover = 0.0

    def _recover_guard(self) -> bool:
        """修复之间至少隔 90 秒，避免 App 还在重连时又被强杀。"""
        now = time.time()
        if now - self.last_recover < 90:
            return False
        self.last_recover = now
        return True

    # ---------------- 检查项 ----------------
    def run(self) -> None:
        if not target_installed():
            self._log_throttled("外星仔加速器（%s）没装，等待安装 …" % TARGET, 600)
            return

        st = read_status()
        now = time.time()

        if st is None:
            self.fail_streak += 1
            if self._recover_guard():
                recover("读不到脚本状态文件")
            self._after_recover()
            return

        phase = str(st.get("phase") or "")
        done_for_today = ("明日" in phase) or ("明天" in phase)

        # App 明确说自己停了（只可能是人工点了停止）→ 不打扰
        if not st.get("running") and not done_for_today:
            self._log_throttled("脚本处于停止状态（%s），不自动启动" % phase, 600)
            return

        ts = float(st.get("ts") or 0) / 1000.0
        last_progress = float(st.get("lastProgress") or 0) / 1000.0

        stale = (now - ts) > STALE_SECONDS
        # 广告源没填充时「没进展」是正常的（在等填充），不算卡死，
        # 否则每 25 分钟白白重启一次，还会把退避计时器清零。
        no_ad = ("没填充" in phase) or ("加载失败" in phase) or ("加载失败" in str(st.get("debug", "")))
        stalled = (not no_ad) and last_progress > 0 and (now - last_progress) > STALL_SECONDS

        if done_for_today:
            self._log_throttled(
                "今日已完成，累计 %s 分钟，等待明天 00:02 自动继续"
                % st.get("gained", 0), 1800)
            self.fail_streak = 0
            return

        if stale:
            self.fail_streak += 1
            if self._recover_guard():
                recover("脚本 %d 秒没有心跳" % int(now - ts))
            self._after_recover()
            return

        if not a11y_enabled() or not a11y_bound():
            self.fail_streak += 1
            if self._recover_guard():
                recover("无障碍服务没连上")
            self._after_recover()
            return

        if not app_alive():
            self.fail_streak += 1
            if self._recover_guard():
                recover("脚本进程不在了")
            self._after_recover()
            return

        if stalled:
            self.fail_streak += 1
            if self._recover_guard():
                recover("%d 分钟没有任何进展（%s）"
                        % (int((now - last_progress) / 60), phase))
            self._after_recover()
            return

        # 一切正常
        self.fail_streak = 0
        self._log_throttled(
            "运行正常：%s｜成功 %s 次 / 失败 %s 次 / 累计 +%s 分钟"
            % (phase, st.get("success", 0), st.get("fail", 0), st.get("gained", 0)), 900)

    def _after_recover(self) -> None:
        if self.fail_streak < 3:
            return
        now = time.time()
        if now - self.last_reboot < 15 * 60:
            return
        self.last_reboot = now
        self.fail_streak = 0
        log("连续 3 次自动修复都失败，重启模拟器做最后兜底")
        ash("reboot", timeout=10)
        time.sleep(30)
        if wait_boot():
            time.sleep(10)
            enable_a11y()
            launch_app()

    def _log_throttled(self, msg: str, seconds: int) -> None:
        now = time.time()
        if now - self.last_health_log >= seconds:
            self.last_health_log = now
            log(msg)

    # ---------------- 主循环 ----------------
    def loop(self) -> None:
        global HB
        log("守护进程已启动（设备 %s）" % SERIAL)
        was_ready = True
        while True:
            HB = time.time()
            if os.path.exists(STOP_FILE):
                log("检测到停止标记，守护进程退出")
                return
            try:
                if not device_ready():
                    if was_ready:
                        log("模拟器掉线了")
                    was_ready = False
                    if time.time() - self.last_emulator_try > 300:
                        self.last_emulator_try = time.time()
                        start_emulator()
                    time.sleep(10)
                    continue
                if not was_ready:
                    was_ready = True
                    log("模拟器已上线")
                    enable_a11y()
                self.run()
            except Exception:
                log("守护进程异常：\n" + traceback.format_exc())
            time.sleep(CHECK_SECONDS)


def heartbeat_guard() -> None:
    """主循环卡死（adb 抽风）时自我退出，由外层 cmd 循环重新拉起。"""
    while True:
        time.sleep(30)
        if time.time() - HB > 480:
            log("守护进程卡住超过 8 分钟，自我重启")
            os._exit(3)


def single_instance() -> bool:
    s = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    try:
        s.bind(("127.0.0.1", LOCK_PORT))
        s.listen(1)
    except OSError:
        return False
    globals()["_LOCK"] = s   # 保持引用，进程退出自动释放
    return True


def main() -> None:
    os.makedirs(LOG_DIR, exist_ok=True)
    if os.path.exists(STOP_FILE):
        os.remove(STOP_FILE)
    if not single_instance():
        log("已经有一个守护进程在跑了，本次退出")
        os._exit(4)
    threading.Thread(target=heartbeat_guard, daemon=True).start()
    Watchdog().loop()


if __name__ == "__main__":
    main()
