"""极简 ADB 封装：只依赖系统 adb.exe，不需要 uiautomator2 / Appium。

坐标与节点全部来自 `uiautomator dump` 的 XML，按 text / resource-id 查找，
不写死分辨率，换模拟器分辨率也能用。
"""
from __future__ import annotations

import re
import shutil
import subprocess
import time
import xml.etree.ElementTree as ET
from dataclasses import dataclass, field
from typing import Optional


class AdbError(RuntimeError):
    pass


@dataclass
class Node:
    text: str
    desc: str
    rid: str          # 已去掉包名前缀的 resource-id
    cls: str
    clickable: bool
    bounds: tuple[int, int, int, int]  # x1, y1, x2, y2
    raw: dict = field(default_factory=dict)

    @property
    def center(self) -> tuple[int, int]:
        x1, y1, x2, y2 = self.bounds
        return ((x1 + x2) // 2, (y1 + y2) // 2)

    def __repr__(self) -> str:  # 日志友好
        return f"<{self.rid or self.cls} text={self.text!r} {self.bounds}>"


_BOUNDS_RE = re.compile(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]")


def _parse_bounds(s: str) -> tuple[int, int, int, int]:
    m = _BOUNDS_RE.search(s or "")
    if not m:
        return (0, 0, 0, 0)
    return tuple(int(g) for g in m.groups())  # type: ignore[return-value]


def _norm_rid(rid: str) -> str:
    return rid.split("/")[-1] if rid else ""


class Adb:
    def __init__(self, serial: str = "127.0.0.1:7555", adb_path: Optional[str] = None):
        self.serial = serial
        self.adb = adb_path or self._find_adb()

    # ---------- 基础设施 ----------
    @staticmethod
    def _find_adb() -> str:
        candidates = [
            r"E:\MuMu\nx_main\adb.exe",
            r"E:\MuMu\nx_device\15.0\shell\adb.exe",
            r"C:\Program Files\Netease\MuMuPlayer-12.0\shell\adb.exe",
        ]
        for c in candidates:
            import os
            if os.path.isfile(c):
                return c
        found = shutil.which("adb")
        if found:
            return found
        raise AdbError("找不到 adb.exe，请在 config.json 里手动填 adb_path")

    def _run(self, *args: str, timeout: int = 25) -> str:
        cmd = [self.adb, "-s", self.serial, *args]
        try:
            p = subprocess.run(cmd, capture_output=True, timeout=timeout)
        except subprocess.TimeoutExpired as e:
            raise AdbError(f"adb 超时: {' '.join(args)}") from e
        out = p.stdout.decode("utf-8", "ignore")
        if p.returncode != 0 and not out.strip():
            err = p.stderr.decode("utf-8", "ignore").strip()
            raise AdbError(f"adb 失败({p.returncode}): {' '.join(args)} :: {err}")
        return out

    def connect(self) -> None:
        subprocess.run([self.adb, "connect", self.serial], capture_output=True, timeout=20)
        # 等设备上线
        for _ in range(10):
            if self.serial in self._run("devices"):
                return
            time.sleep(0.5)
        raise AdbError(f"无法连接设备 {self.serial}，请先启动 MuMu 模拟器")

    def shell(self, cmd: str, timeout: int = 25) -> str:
        return self._run("shell", cmd, timeout=timeout)

    # ---------- 常用动作 ----------
    def tap(self, x: int, y: int) -> None:
        self.shell(f"input tap {x} {y}")

    def swipe(self, x1: int, y1: int, x2: int, y2: int, ms: int = 300) -> None:
        self.shell(f"input swipe {x1} {y1} {x2} {y2} {ms}")

    def key(self, code: str) -> None:
        self.shell(f"input keyevent {code}")

    def wake(self) -> None:
        """点亮并解锁（无密码模拟器直接上划）。"""
        self.shell("input keyevent KEYCODE_WAKEUP")
        self.shell("input keyevent KEYCODE_MENU")
        time.sleep(0.6)

    def window_size(self) -> tuple[int, int]:
        out = self.shell("wm size")
        m = re.search(r"(\d+)x(\d+)", out)
        return (int(m.group(1)), int(m.group(2))) if m else (1440, 2560)

    def focus(self) -> str:
        """返回 'package/Activity'。"""
        out = self.shell("dumpsys window | grep -E 'mCurrentFocus|mFocusedApp'")
        for line in out.splitlines():
            m = re.search(r"([\w.]+)/([\w.$]+)", line)
            if m:
                return f"{m.group(1)}/{m.group(2)}"
        return ""

    def focus_package(self) -> str:
        return self.focus().split("/")[0]

    # ---------- UI 树 ----------
    def dump_ui(self, retries: int = 2) -> list[Node]:
        """返回当前窗口所有节点。广告页经常 dump 失败/卡住，所以超时短、带重试。"""
        last_err = ""
        for _ in range(retries):
            try:
                self.shell("uiautomator dump /sdcard/ui_auto.xml", timeout=8)
                raw = self.shell("cat /sdcard/ui_auto.xml", timeout=8)
                if "<hierarchy" not in raw:
                    last_err = "empty dump"
                    time.sleep(0.5)
                    continue
                return _parse_nodes(raw)
            except AdbError as e:  # dump 期间界面在动会失败
                last_err = str(e)
                time.sleep(0.5)
        raise AdbError(f"UI dump 失败: {last_err}")

    def screenshot(self, path: str) -> None:
        """保存 PNG，便于人工核对。"""
        p = subprocess.run([self.adb, "-s", self.serial, "exec-out", "screencap", "-p"],
                           capture_output=True, timeout=40)
        with open(path, "wb") as f:
            f.write(p.stdout)


def _parse_nodes(raw: str) -> list[Node]:
    # 去掉非法控制字符，防止 ET 解析失败
    raw = raw[raw.index("<hierarchy"):]
    raw = re.sub(r"[\x00-\x08\x0b\x0c\x0e-\x1f]", "", raw)
    try:
        root = ET.fromstring(raw)
    except ET.ParseError:
        # 截断的 XML，补上闭合标签再试
        root = ET.fromstring(raw + "</hierarchy>")
    nodes: list[Node] = []
    for el in root.iter("node"):
        a = el.attrib
        x1, y1, x2, y2 = _parse_bounds(a.get("bounds", ""))
        if x2 <= x1 or y2 <= y1:
            continue
        nodes.append(Node(
            text=a.get("text", ""),
            desc=a.get("content-desc", ""),
            rid=_norm_rid(a.get("resource-id", "")),
            cls=a.get("class", ""),
            clickable=a.get("clickable") == "true",
            bounds=(x1, y1, x2, y2),
            raw=a,
        ))
    return nodes


# ---------- 查找辅助 ----------
def find_by_text(nodes: list[Node], *needles: str) -> Optional[Node]:
    """任一关键词被包含即命中，优先短的（更精确的那个按钮）。"""
    hits = [n for n in nodes if n.text and any(k in n.text for k in needles)]
    if not hits:
        hits = [n for n in nodes if n.desc and any(k in n.desc for k in needles)]
    if not hits:
        return None
    return min(hits, key=lambda n: (n.bounds[2] - n.bounds[0]) * (n.bounds[3] - n.bounds[1]))


def find_by_rid(nodes: list[Node], rid: str) -> Optional[Node]:
    for n in nodes:
        if n.rid == rid:
            return n
    return None


def find_clickable_at(nodes: list[Node], x: int, y: int) -> Optional[Node]:
    """找到包含该坐标的最小可点击节点（用于点父容器）。"""
    hits = [n for n in nodes
            if n.clickable and n.bounds[0] <= x < n.bounds[2] and n.bounds[1] <= y < n.bounds[3]]
    if not hits:
        return None
    return min(hits, key=lambda n: (n.bounds[2] - n.bounds[0]) * (n.bounds[3] - n.bounds[1]))


def texts(nodes: list[Node]) -> list[str]:
    return [n.text for n in nodes if n.text]
