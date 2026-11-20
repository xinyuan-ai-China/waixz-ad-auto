"""外星仔加速器 —— 自动看广告领可暂停时长。

流程（全部基于实测的 UI 结构，不依赖分辨率）：
  1. 首页点「看广告 领时长」(resource-id 以 UIADSubmit 结尾)
  2. 等穿山甲激励广告 Activity 出现
  3. 静置 N 秒（默认 25s，模拟真实观看）
  4. 点右上角「跳过」，若弹出确认框则点「残忍离开 / 坚持退出 / 关闭广告」（奖励照发）
  5. 回首页校验：阶段进度 +1、可暂停时长增加

用法:
  python waixingzai_ads.py                # 刷 3 个广告
  python waixingzai_ads.py --ads 9        # 刷 9 个
  python waixingzai_ads.py --dry-run      # 只读取当前状态，不点击
  python waixingzai_ads.py --max-minutes 180   # 时长满 3 小时就停
"""
from __future__ import annotations

import argparse
import json
import os
import random
import re
import sys
import time
from datetime import datetime

from adbkit import Adb, AdbError, find_by_rid, find_by_text, texts

APP_PKG = "com.etalien.booster"
HERE = os.path.dirname(os.path.abspath(__file__))


# ---------------------------------------------------------------- 日志
class Log:
    def __init__(self, path: str):
        self.path = path
        os.makedirs(os.path.dirname(path), exist_ok=True)
        self.f = open(path, "a", encoding="utf-8")

    def __call__(self, msg: str) -> None:
        line = f"[{datetime.now():%H:%M:%S}] {msg}"
        print(line, flush=True)
        self.f.write(line + "\n")
        self.f.flush()

    def close(self) -> None:
        self.f.close()


# ---------------------------------------------------------------- 首页状态
_STAGE_RE = re.compile(r"^\s*(\d+)\s*/\s*(\d+)\s*$")


def read_home(adb: Adb) -> dict:
    """解析首页：可暂停时长、各阶段进度、按钮状态。"""
    nodes = adb.dump_ui()

    def num(rid: str) -> int:
        n = find_by_rid(nodes, rid)
        try:
            return int(n.text) if n else 0
        except ValueError:
            return 0

    hours = num("UIPCDurationHourTxt")
    minutes = num("UIPCDurationMinuteTxt")
    seconds = num("UIPCDurationSecondTxt")

    # 三个阶段块：UITitle 后跟一个 UIStateTitle
    stages: list[dict] = []
    title = ""
    for n in nodes:
        if n.rid == "UITitle":
            title = n.text
        elif n.rid == "UIStateTitle":
            m = _STAGE_RE.match(n.text or "")
            stages.append({
                "title": title,
                "state": n.text,
                "progress": int(m.group(1)) if m else None,
                "total": int(m.group(2)) if m else None,
            })
            title = ""

    active = next((s for s in stages if s["progress"] is not None), None)

    btn_text = ""
    btn = find_by_rid(nodes, "UIADSubmit")
    if btn:
        sub = find_by_rid(nodes, "UIADSubmitText")
        btn_text = (sub.text if sub else "") or btn.text
        if not btn_text:
            cx, cy = btn.center
            for n in nodes:
                x1, y1, x2, y2 = n.bounds
                if n.text and x1 <= cx <= x2 and y1 <= cy <= y2:
                    btn_text = n.text
                    break

    return {
        "duration_min": hours * 60 + minutes + seconds / 60,
        "duration_text": f"{hours}时{minutes}分{seconds}秒",
        "progress": active["progress"] if active else 0,
        "total": active["total"] if active else 0,
        "stage_title": active["title"] if active else "—",
        "stages": stages,
        "button_text": btn_text,
        "button_center": btn.center if btn else None,
        "nodes": nodes,
    }


# ---------------------------------------------------------------- 广告页判定
# 实测该 App 接了多家广告 SDK：穿山甲(com.byazt)、Sigmob(com.sigmob)等，
# 但广告 Activity 都跑在 com.etalien.booster 包内，所以统一按「包内非 MainActivity」判定。
AD_HINTS = ("byazt", "sigmob", "qq.e", "kwad", "mintegral", "unity", "pangle", "csj", "ad.activity")
STORE_PKGS = ("com.android.vending", "com.mumu.store", "com.heytap.market",
              "com.android.browser", "com.UCMobile", "com.tencent.mtt")


def is_ad_window(focus: str) -> bool:
    if not focus:
        return False
    pkg, _, act = focus.partition("/")
    if pkg == APP_PKG:
        return "MainActivity" not in act
    return any(h.lower() in focus.lower() for h in AD_HINTS)


def is_home(focus: str) -> bool:
    return focus.startswith(APP_PKG) and "MainActivity" in focus


# ---------------------------------------------------------------- 单个广告
_REMAIN_RE = re.compile(r"再看\s*(\d+)\s*秒")


def tap_skip(adb: Adb, nodes: list) -> bool:
    """点右上角「跳过」。节点找不到时按屏幕比例兜底（不写死分辨率）。"""
    n = find_by_text(nodes, "跳过")
    if n:
        adb.tap(*n.center)
        return True
    w, h = adb.window_size()
    adb.tap(int(w * 0.96), int(h * 0.022))
    return False


def watch_one_ad(adb: Adb, log: Log, hold: int, ad_timeout: int) -> str:
    """返回 ok / load_fail / timeout / stray

    实测规则：广告必须看够时长（穿山甲激励视频约 40~45s），
    不够就点跳过会弹「再看 X 秒可得奖励」；够时长时点跳过 →
    「温馨提示」对话框 → 点「坚持退出」奖励照发（已实测 +20 分钟）。
    """
    home = read_home(adb)
    if not home["button_center"]:
        log("  ! 找不到「看广告 领时长」按钮")
        return "load_fail"

    log(f"  点击广告按钮（当前 {home['button_text'] or '—'}，进度 {home['progress']}/{home['total']}）")
    adb.tap(*home["button_center"])

    # --- 等广告 Activity 出现 ---
    t0 = time.time()
    appeared = False
    while time.time() - t0 < 15:
        if is_ad_window(adb.focus()):
            appeared = True
            break
        time.sleep(0.7)

    if not appeared:
        nodes = adb.dump_ui()
        blob = " ".join(texts(nodes))
        if "失败" in blob or "重试" in blob or "无广告" in blob:
            log("  ! 广告没加载出来（加载失败 / 无填充）")
            return "load_fail"
        log("  ! 点完没进广告页，可能弹了其它窗口")
        return "stray"

    log(f"  广告已出现，静置 {hold}s 模拟观看…")
    for _ in range(hold):
        time.sleep(1.0)
        if is_home(adb.focus()):          # 有的模板到点自动关
            log("  广告自行结束，回到首页")
            return "ok"

    # --- 退出阶段：跳过 → 处理弹窗 ---
    t_start = time.time()
    extra_waits = 0
    last_sig, last_change = "", time.time()
    back_pressed = False
    landing_tries = 0
    while time.time() - t_start < ad_timeout:
        focus = adb.focus()
        if is_home(focus):
            log("  已返回首页")
            return "ok"
        pkg = focus.split("/")[0]
        if pkg and pkg != APP_PKG:
            log(f"  ! 误触打开了 {pkg}，返回")
            adb.key("KEYCODE_BACK")
            time.sleep(1.5)
            continue

        try:
            nodes = adb.dump_ui(retries=1)
        except AdbError:
            nodes = []
        blob = " ".join(texts(nodes))

        sig = focus + "|" + blob[:120]
        if sig != last_sig:
            last_sig, last_change = sig, time.time()

        # 0) 快手广告的退出弹窗：「再看 X 秒，即可获得奖励 / 留下看看 / 残忍离开」
        #    文案被拆到多个 TextView，拼起来再认；点「残忍离开」奖励照发。
        flat = blob.replace(" ", "").replace("|", "")
        if any(k in flat for k in ("残忍离开", "留下看看", "关闭广告", "坚持退出", "放弃领取")):
            for k in ("残忍离开", "坚持退出", "关闭广告", "放弃奖励"):
                n = find_by_text(nodes, k)
                if n:
                    log(f"  点「{k}」退出广告，奖励照发")
                    adb.tap(*n.center)
                    time.sleep(2.5)
                    break
            continue

        # 1) 「再看 X 秒可得奖励」→ 还差时长，继续看完再退
        m = _REMAIN_RE.search(blob)
        if m and "坚持退出" in blob:
            remain = int(m.group(1))
            if remain > 0 and extra_waits < 3:
                extra_waits += 1
                log(f"  还差 {remain}s，点「继续观看」补足")
                n = find_by_text(nodes, "继续观看")
                if n:
                    adb.tap(*n.center)
                time.sleep(remain + random.uniform(2, 5))
                continue
            n = find_by_text(nodes, "坚持退出")
            if n:
                log("  点「坚持退出」")
                adb.tap(*n.center)
                time.sleep(2.5)
                continue

        # 2) 普通「温馨提示」确认框 → 坚持退出
        if "坚持退出" in blob:
            n = find_by_text(nodes, "坚持退出")
            if n:
                log("  弹窗：坚持退出（奖励照发）")
                adb.tap(*n.center)
                time.sleep(2.5)
                continue

        # 3) 广告落地页/详情页 → 先返回，返回无效就点「不感兴趣 / 关闭」，再不行强杀
        if any(k in blob for k in ("不感兴趣", "立即打开", "立即下载", "查看详情")):
            landing_tries += 1
            if landing_tries <= 2:
                log("  落在广告落地页，按返回")
                adb.key("KEYCODE_BACK")
                time.sleep(2.0)
            elif landing_tries <= 4:
                n = find_by_text(nodes, "不感兴趣", "关闭", "跳过")
                if n:
                    log(f"  落地页退不掉，点「{n.text}」")
                    adb.tap(*n.center)
                else:
                    adb.key("KEYCODE_BACK")
                time.sleep(2.5)
            else:
                log("  ! 落地页死循环，强杀重启")
                restart_app(adb, log)
                wait_home(adb, log)
                return "timeout"
            continue

        # 4) 结束页「领取奖励」
        n = find_by_text(nodes, "领取奖励", "立即领取", "开心收下")
        if n:
            log("  结束页：领取奖励")
            adb.tap(*n.center)
            time.sleep(1.5)
            continue

        # 5) 卡死（计数不动、点了没反应）→ BACK，再不行强杀重启
        stalled = time.time() - last_change
        if stalled > 60:
            log("  ! 广告页卡死，强杀重启")
            restart_app(adb, log)
            wait_home(adb, log)
            return "timeout"
        if stalled > 25 and not back_pressed:
            log("  ! 广告无响应，按返回")
            adb.key("KEYCODE_BACK")
            back_pressed = True
            time.sleep(3.0)
            continue

        # 6) 点跳过
        log("  点右上角「跳过」")
        tap_skip(adb, nodes)
        time.sleep(2.0)

    log("  ! 广告页超时，强制返回")
    adb.key("KEYCODE_BACK")
    time.sleep(1.5)
    if not is_home(adb.focus()):
        adb.shell(f"monkey -p {APP_PKG} -c android.intent.category.LAUNCHER 1")
        time.sleep(3)
    return "timeout"


# ---------------------------------------------------------------- 主循环
def restart_app(adb: Adb, log: Log) -> None:
    log("  强杀并重启外星仔")
    adb.shell(f"am force-stop {APP_PKG}")
    time.sleep(1.5)
    adb.shell(f"monkey -p {APP_PKG} -c android.intent.category.LAUNCHER 1")
    time.sleep(2.0)


def wait_home(adb: Adb, log: Log, budget: float = 55) -> bool:
    """重启后等首页，途中处理开屏广告。"""
    t0 = time.time()
    last_skip = 0.0
    while time.time() - t0 < budget:
        focus = adb.focus()
        if is_home(focus):
            time.sleep(1.2)
            return True
        pkg = focus.split("/")[0]
        if not pkg:
            time.sleep(1.0)
            continue
        if pkg != APP_PKG:
            adb.key("KEYCODE_BACK")
            time.sleep(1.2)
            continue
        # App 内的非首页（开屏广告 / 广告页）
        if time.time() - last_skip > 3:
            try:
                nodes = adb.dump_ui(retries=1)
            except AdbError:
                nodes = []
            n = find_by_text(nodes, "跳过", "关闭", "坚持退出", "不感兴趣")
            if n:
                log(f"  处理开屏/广告页：点「{n.text}」")
                adb.tap(*n.center)
                last_skip = time.time()
        time.sleep(1.0)
    return is_home(adb.focus())


def recover_to_home(adb: Adb, log: Log, budget: float = 40) -> bool:
    """把窗口拉回外星仔首页；退不出来就强杀重启。"""
    if is_home(adb.focus()):
        return True

    t0 = time.time()
    while time.time() - t0 < budget:
        focus = adb.focus()
        if is_home(focus):
            return True
        pkg = focus.split("/")[0]
        if pkg and pkg != APP_PKG:
            log(f"  关闭外部页面 {pkg}")
            adb.key("KEYCODE_BACK")
            time.sleep(1.2)
            continue
        try:
            nodes = adb.dump_ui(retries=1)
        except AdbError:
            nodes = []
        n = find_by_text(nodes, "坚持退出", "不感兴趣", "关闭")
        if n:
            log(f"  点「{n.text}」")
            adb.tap(*n.center)
            time.sleep(1.5)
            continue
        adb.key("KEYCODE_BACK")
        time.sleep(1.2)

    restart_app(adb, log)
    return wait_home(adb, log)


def safe_state(adb: Adb, log: Log) -> dict:
    """读首页状态；不在首页时先恢复。读失败返回空状态。"""
    if not recover_to_home(adb, log):
        log("  ! 无法回到首页")
        return {"duration_min": 0, "duration_text": "—", "progress": 0, "total": 0,
                "button_text": "", "button_center": None, "nodes": []}
    try:
        return read_home(adb)
    except AdbError as e:
        log(f"  ! 读取首页状态失败：{e}")
        return {"duration_min": 0, "duration_text": "—", "progress": 0, "total": 0,
                "button_text": "", "button_center": None, "nodes": []}


def main() -> int:
    ap = argparse.ArgumentParser(description="外星仔加速器 自动看广告领时长")
    ap.add_argument("--ads", type=int, default=3, help="本次最多刷几个广告")
    ap.add_argument("--hold", type=int, default=50, help="广告页静置秒数，需大于广告最短观看时长（实测 45s 左右）")
    ap.add_argument("--ad-timeout", type=int, default=120, help="退出阶段的额外等待上限秒数")
    ap.add_argument("--max-minutes", type=float, default=0, help="可暂停时长达到该值就停（0=不限）")
    ap.add_argument("--dry-run", action="store_true", help="只读状态，不点击")
    args = ap.parse_args()

    cfg_path = os.path.join(HERE, "config.json")
    cfg = {}
    if os.path.isfile(cfg_path):
        with open(cfg_path, encoding="utf-8") as f:
            cfg = json.load(f)

    log = Log(os.path.join(HERE, "logs", f"run-{datetime.now():%Y%m%d-%H%M%S}.log"))
    adb = Adb(cfg.get("serial", "127.0.0.1:7555"), cfg.get("adb_path"))
    adb.connect()
    log(f"已连接 {adb.serial}，分辨率 {adb.window_size()[0]}x{adb.window_size()[1]}")

    adb.wake()
    if not recover_to_home(adb, log):
        log("! 无法进入外星仔首页，退出")
        return 1

    st = safe_state(adb, log)
    log(f"初始状态：可暂停时长 {st['duration_text']}，{st['stage_title']} {st['progress']}/{st['total']}，"
        f"按钮「{st['button_text']}」")
    for s in st["stages"]:
        log(f"    阶段：{s['title']:<6} {s['state']}")

    if args.dry_run:
        for n in st["nodes"]:
            if n.text:
                log(f"  {n.rid:<22} {n.text!r:<45} {n.bounds}")
        return 0

    done = 0
    fails = 0
    for i in range(1, args.ads + 1):
        before = st
        if before["button_center"] is None:
            log("! 首页没有可用的广告按钮，停止")
            break
        if args.max_minutes and before["duration_min"] >= args.max_minutes:
            log(f"可暂停时长已达 {before['duration_min']:.0f} 分钟（上限 {args.max_minutes:.0f}），停止")
            break

        log(f"— 第 {i}/{args.ads} 个广告（{before['stage_title']} {before['progress']}/{before['total']}）—")
        res = watch_one_ad(adb, log, args.hold, args.ad_timeout)

        after = safe_state(adb, log)
        gained = after["duration_min"] - before["duration_min"]
        stage_changed = (after["stage_title"], after["progress"]) != (before["stage_title"], before["progress"])
        log(f"  结果：{before['duration_text']} → {after['duration_text']}（{gained:+.0f} 分钟），"
            f"{before['stage_title']} {before['progress']}/{before['total']} → "
            f"{after['stage_title']} {after['progress']}/{after['total']}")

        if gained > 0 or stage_changed:
            done += 1
            fails = 0
        else:
            fails += 1
            log(f"  ! 无收益（{res}），可能广告无效或已冷却")
            wait = random.uniform(6, 12)
            time.sleep(wait)
            after = safe_state(adb, log)
        st = after

        if fails >= 3:
            log("! 连续 3 次无收益，停止（可能是今日次数上限、冷却中或广告无填充）")
            break
        if i < args.ads:
            time.sleep(random.uniform(4, 8))

    log(f"本次成功 {done} 个广告，当前可暂停时长 {st['duration_text']}，"
        f"{st['stage_title']} {st['progress']}/{st['total']}")
    for s in st["stages"]:
        log(f"    阶段：{s['title']:<6} {s['state']}")
    log.close()
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except KeyboardInterrupt:
        print("\n已中断")
