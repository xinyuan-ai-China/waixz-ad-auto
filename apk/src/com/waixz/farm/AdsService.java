package com.waixz.farm;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.Calendar;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 外星仔加速器 —— 自动看广告领「可暂停时长」。
 *
 * 状态机：
 *   0 等首页「看广告 领时长」按钮 → 点击
 *   1 广告中：静置 holdSeconds 秒 → 点跳过 → 处理「再看X秒 / 坚持退出 / 落地页」
 *   2 冷却：回首页校验时长是否到账
 *
 * 所有点击都用 dispatchGesture 按坐标点，和 adb input tap 等价，
 * 因此对各家广告 SDK（穿山甲 / Sigmob…）的 WebView 广告都有效。
 */
public class AdsService extends AccessibilityService {

    private static final String TARGET = Farm.TARGET_PKG;
    private static final Pattern REMAIN = Pattern.compile("再看\\s*(\\d+)\\s*秒");
    private static final Pattern BROWSE = Pattern.compile("浏览\\s*(\\d+)\\s*秒");
    private static final Pattern COUNTDOWN = Pattern.compile("(\\d+)\\s*s?\\s*后获取奖励");
    private static final String[] EXIT_BUTTONS = {
            "残忍离开", "坚持退出", "关闭广告", "放弃奖励", "直接关闭", "退出广告"
    };
    private static final String[] LANDING = {"不感兴趣", "立即打开", "立即下载", "查看详情"};
    private static final String[] REWARD = {"领取奖励", "开心收下", "领取时长"};

    private static final String CHANNEL = "waixz_farm";
    private static final int NOTIF_ID = 7301;

    /**
     * 唯一实例。MainActivity 通过它把「开始/停止」立刻告诉正在运行的服务，
     * 不再用 startService（那会让系统把服务当成「已启动服务」，App 一进后台
     * 就被 ActivityManager 以 app idle 为由停掉，无障碍连接也跟着断）。
     */
    private static volatile AdsService instance;

    /** 无障碍服务是否真的连上了 */
    static boolean isConnected() {
        return instance != null;
    }

    private final Handler handler = new Handler(Looper.getMainLooper());

    private int phase = 0;
    private long phaseStart;
    private long lastChange;
    private long lastSkipTap;
    private long lastClickBtn;
    private long lastBack;
    private long lastLaunch;
    private long skipAllowedAt;
    private String lastSig = "";
    private int extraWaits;
    private int landingTries;
    private int skipTaps;
    private int backTaps;
    private long nonHomeSince;
    private long lastRewardTap;
    private long lastDoneLog;
    private long lastNote;
    private long resumeAt;
    private long nextClickAt;
    private int noFill;
    /** 回首页后等待奖励到账的宽限截止时刻（0 表示没有待校验的失败） */
    private long pendingFailAt;
    private boolean adSeen;
    private double startMinutes;
    private String homePkg;

    private boolean ticking = false;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            try {
                doTick();
            } catch (Throwable t) {
                Farm.log("异常：" + t);
            }
            try {
                Farm.writeStatus(true);
            } catch (Throwable ignored) {
            }
            if (Farm.running) {
                handler.postDelayed(this, 900);
            } else {
                ticking = false;
            }
        }
    };

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        Farm.init(this);
        Farm.log("无障碍服务已连接");
        Farm.lastRootOk = System.currentTimeMillis();
        // 前台保活由 GuardService 负责，这里只管无障碍本身。
        try {
            Intent gi = new Intent(this, GuardService.class);
            if (Build.VERSION.SDK_INT >= 26) {
                startForegroundService(gi);
            } else {
                startService(gi);
            }
        } catch (Throwable ignored) {
        }
        Farm.running = Farm.prefs(this).getBoolean("running", false);
        if (Farm.running) {
            if (Farm.lastProgress == 0) {
                Farm.markProgress();
            }
            Farm.log("按上次状态自动继续");
            startTicking();
        } else {
            Farm.phaseText = "待启动";
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String cmd = intent == null ? null : intent.getStringExtra("cmd");
        if ("start".equals(cmd)) {
            setRunning(this, true);
        } else if ("stop".equals(cmd)) {
            setRunning(this, false);
        }
        return START_STICKY;
    }

    /** 主界面/守护进程统一入口：只改状态，不走 startService。 */
    static void setRunning(Context c, boolean run) {
        Farm.init(c);
        if (run && Farm.running) {
            // 已经在跑，重复点「开始」不要重置退避计时器
            Farm.log("已经在运行，继续");
            kick(c);
            Farm.writeStatus(true);
            return;
        }
        Farm.running = run;
        Farm.prefs(c).edit().putBoolean("running", run).apply();
        if (run) {
            Farm.phaseText = "启动中";
            Farm.markProgress();
            Farm.log("开始自动看广告");
        } else {
            Farm.phaseText = "已停止";
            Farm.log("已停止");
        }
        AdsService s = instance;
        if (s != null) {
            if (run) {
                s.resumeAt = 0;
                s.nextClickAt = 0;
                s.startTicking();
            }
        }
        Farm.writeStatus(true);
    }

    /** 主界面打开时调用：服务还在但轮询因异常停了，就重新拉起来。 */
    static void kick(Context c) {
        AdsService s = instance;
        if (s != null && Farm.running) {
            s.startTicking();
        }
    }

    private void startTicking() {
        if (!ticking) {
            ticking = true;
            handler.post(tick);
        }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // 主动轮询即可，这里不做事，避免高频回调
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public boolean onUnbind(Intent intent) {
        // 不能把 running 清掉：清掉就再也不会自己恢复，必须人工重新点开始。
        // 系统的无障碍连接断了之后，只要设置里还勾着，系统会自己重连。
        Farm.log("无障碍连接断开，等待系统重连（会自动继续）");
        instance = null;
        Farm.writeStatus(true);
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        instance = null;
        Farm.log("服务进程被回收，等待系统重连（会自动继续）");
        Farm.writeStatus(true);
        super.onDestroy();
    }

    // ------------------------------------------------------------ 主循环
    private void doTick() {
        if (!Farm.running) {
            return;
        }
        long now = SystemClock.uptimeMillis();

        // 今日广告全部看完 → 挂起，第二天 00:02 自动接着跑（不用人再点一次）
        if (resumeAt > 0) {
            if (System.currentTimeMillis() < resumeAt) {
                Farm.phaseText = "今日已完成，明天自动继续";
                return;
            }
            resumeAt = 0;
            phase = 0;
            noFill = 0;
            nextClickAt = 0;
            Farm.log("已跨天，自动继续看广告");
            Farm.markProgress();
        }

        if (phase == 1 && now - phaseStart > 360000) {
            abort("单条广告超过 6 分钟");
            return;
        }

        if (phase == 2) {
            if (now - phaseStart > 5000) {
                phase = 0;
                Farm.phaseText = "等待首页";
            }
            return;
        }

        // 整体兜底：20 分钟没有任何进展（点了/退出/到账），就当作卡死重来一次。
        long wall = System.currentTimeMillis();
        if (phase == 0 && Farm.lastProgress > 0 && wall - Farm.lastProgress > 20 * 60 * 1000L) {
            Farm.log("20 分钟没有任何进展，重新拉起外星仔");
            Farm.markProgress();
            performGlobalAction(GLOBAL_ACTION_HOME);
            relaunchTarget(now, "长时间无进展");
            return;
        }

        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) {
            String fg = activeWindowPkg();
            Farm.debug = "root=null fg=" + fg + " phase=" + phase;
            if (isHomePkg(fg) || TARGET.equals(fg)) {
                // 广告窗口读不到（部分 WebView 广告）→ 到点盲点右上角
                if (phase == 1 && now - phaseStart > (Farm.holdSeconds + 8) * 1000L
                        && now - lastSkipTap > 6000 && skipTaps < 8) {
                    blindSkipTap();
                    lastSkipTap = now;
                    skipTaps++;
                    Farm.log("读不到广告界面，盲点右上角");
                } else if (isHomePkg(fg)) {
                    relaunchTarget(now, "界面读不到且已回桌面");
                }
            }
            return;
        }
        String pkg = str(root.getPackageName());
        Farm.lastRootOk = System.currentTimeMillis();

        if (!TARGET.equals(pkg)) {
            Farm.debug = "phase=" + phase + " pkg=" + shortPkg(pkg) + " (非外星仔)";
            // 通知栏/下拉面板挡在前面：按返回关掉，不要傻等
            if ("com.android.systemui".equals(pkg)) {
                if (now - lastBack > 4000) {
                    lastBack = now;
                    back();
                    Farm.log("关闭通知栏/系统界面");
                }
                return;
            }
            if (phase == 1) {
                if (isHomePkg(pkg)) {
                    // BACK 把 App 切到了后台：不要继续 BACK，重新拉起外星仔
                    relaunchTarget(now, "回到桌面");
                } else if (!"com.waixz.farm".equals(pkg) && now - lastBack > 3000) {
                    backTaps++;
                    lastBack = now;
                    if (backTaps <= 2) {
                        back();
                        Farm.log("误触外部应用 " + pkg + "，返回");
                    } else {
                        // 外部应用退不掉（比如抖音登录页），直接回桌面重新拉起
                        performGlobalAction(GLOBAL_ACTION_HOME);
                        phase = 2;
                        phaseStart = now;
                        Farm.log("外部应用 " + pkg + " 退不掉，回桌面重来");
                    }
                }
            } else {
                maybeLaunch(now);
            }
            return;
        }

        List<AccessibilityNodeInfo> nodes = collect(root);
        boolean onHome = byIdSuffix(nodes, "UIADSubmit") != null;
        Farm.debug = "phase=" + phase + " pkg=" + shortPkg(pkg) + " home=" + onHome
                + " btn=" + buttonText(nodes);

        // ---- 不在首页（开屏广告 / 视频广告 / 落地页）----
        if (!onHome) {
            if (phase == 0) {
                // 刚拉起 App 时先显示开屏/加载页，不能当成广告接管
                if (nonHomeSince == 0) {
                    nonHomeSince = now;
                }
                if (now - nonHomeSince < 8000) {
                    return;
                }
                adSeen = true;
                noFill = 0;
                // 开屏广告没有点按钮，没有「点击前时长」这个基准；
                // 用上一次在首页读到的时长当基准，否则算出来会是「+700 分钟」这种假数。
                startMinutes = Farm.knownMinutes > 0 ? Farm.knownMinutes : 0;
                // 启动 App 后先弹广告：直接接管，不点按钮
                phase = 1;
                phaseStart = now;
                lastChange = now;
                lastSig = "";
                lastSkipTap = 0;
                extraWaits = 0;
                landingTries = 0;
                skipTaps = 0; backTaps = 0;
                skipAllowedAt = now + Farm.holdSeconds * 1000L;
                Farm.log("检测到广告页，开始计时观看");
            }
            handleAd(nodes, now);
            return;
        }
        nonHomeSince = 0;

        // ---- 首页 ----
        if (phase == 1) {
            // 刚点完按钮时广告还在加载，首页还没消失，不能当成「已看完」
            if (adSeen || now - phaseStart > 25000) {
                finishAd(nodes, now);
            }
            return;
        }

        // 对账：奖励可能晚几秒才到账（或上一条广告退出时被漏记），
        // 回到首页时只要时长比已知值增加了，就补记，绝不把奖励落在地上。
        reconcileMinutes(nodes);

        // 刚回首页时奖励可能还没到账：先给宽限期，期间到账算成功；
        // 到期仍没变才记「无效观看」，且宽限期内不点下一条广告。
        if (pendingFailAt > 0) {
            if (now < pendingFailAt) {
                Farm.phaseText = "等待奖励到账校验（" + ((pendingFailAt - now + 999) / 1000) + " 秒）";
                return;
            }
            pendingFailAt = 0;
            Farm.failCount++;
            Farm.log("回到首页但时长没变（当前 " + fmtMinutes(readMinutes(nodes)) + "），记为无效观看");
            Farm.phaseText = "本次未到账";
            Farm.save(this);
        }

        AccessibilityNodeInfo btn = byIdSuffix(nodes, "UIADSubmit");
        if (btn != null && now - lastClickBtn > 5000) {
            String bt = buttonText(nodes);
            // 今日三个阶段的广告都看完了，按钮会变成「今日广告已看完，请明日再来」
            if (bt.contains("明日再来") || bt.contains("今日广告已看完")) {
                if (resumeAt == 0) {
                    Calendar cal = Calendar.getInstance();
                    cal.add(Calendar.DAY_OF_MONTH, 1);
                    cal.set(Calendar.HOUR_OF_DAY, 0);
                    cal.set(Calendar.MINUTE, 2);
                    cal.set(Calendar.SECOND, 0);
                    cal.set(Calendar.MILLISECOND, 0);
                    resumeAt = cal.getTimeInMillis();
                    Farm.log("今日广告已全部看完，进程保持运行，明天 00:02 自动继续");
                    Farm.phaseText = "今日已完成，明天自动继续";
                    Farm.markProgress();
                }
                return;
            }
            if (bt.contains("已完成")) {
                Farm.phaseText = "本阶段广告已看完";
                if (now - lastDoneLog > 60000) {
                    lastDoneLog = now;
                    Farm.log("本阶段显示「已完成」，继续看其它阶段的广告");
                }
                return;
            }
            if (bt.contains("加载失败")) {
                // 广告源没填充：指数退避，不要一秒点一次把号点废
                if (now < nextClickAt) {
                    long left = nextClickAt - now;
                    Farm.phaseText = "广告没填充，" + (left < 60000
                            ? ((left + 999) / 1000) + " 秒后再试"
                            : ((left + 59999) / 60000) + " 分钟后再试");
                    return;
                }
                noFill++;
                pendingFailAt = 0; // 明确是广告没填充，不是「无效观看」
                // 刚失败时很快就重试（广告经常一会儿就有货），连续失败才逐步拉长
                long waitMs = noFill <= 1 ? 15000L
                        : Math.min(5 * 60 * 1000L, 15000L << Math.min(noFill - 1, 5));
                nextClickAt = now + waitMs;
                // 关键：失败态的这个按钮本身就是「点击重试」，不点它就不会重新请求广告
                tapNode(btn);
                Farm.markProgress();
                Farm.phaseText = "已点重试，" + (waitMs < 60000
                        ? (waitMs / 1000) + " 秒后再看"
                        : (waitMs / 60000) + " 分钟后再看");
                Farm.log("点「点击重试」（连续失败 " + noFill + " 次），"
                        + (waitMs / 1000) + " 秒后再看");
                phase = 2;
                phaseStart = now;
                return;
            }
            double m0 = readMinutes(nodes);
            if (m0 <= 0) {
                // 首页时长还没加载出来，先别点，否则会把 0 当成起始值导致多记
                return;
            }
            startMinutes = m0;
            pendingFailAt = 0;
            Farm.phaseText = "点击广告按钮";
            tapNode(btn);
            Farm.markProgress();
            lastClickBtn = now;
            nextClickAt = 0;
            phase = 1;
            phaseStart = now;
            lastChange = now;
            lastSig = "";
            lastSkipTap = 0;
            extraWaits = 0;
            landingTries = 0;
            skipTaps = 0; backTaps = 0;
            adSeen = false;
            skipAllowedAt = now + Farm.holdSeconds * 1000L;
            Farm.log("点击「看广告 领时长」，当前 " + fmtMinutes(startMinutes));
        }
    }

    // ------------------------------------------------------------ 广告页处理
    private void handleAd(List<AccessibilityNodeInfo> nodes, long now) {
        String blob = joinText(nodes);
        // 各家 SDK 常把一句话拆成多个 TextView（如「再看」「11秒」「，即可获得」「奖励」），
        // 去掉分隔符后再匹配才能认出来，否则会一直漏掉退出弹窗。
        String flat = flat(blob);

        String sig = blob.length() > 160 ? blob.substring(0, 160) : blob;
        if (!sig.equals(lastSig)) {
            lastSig = sig;
            lastChange = now;
        }

        // 0) 广告自带倒计时（Sigmob「15s后获取奖励」）→ 校准可跳过时刻
        Matcher cd = COUNTDOWN.matcher(flat);
        if (cd.find()) {
            int left = parseInt(cd.group(1));
            if (left > 0 && left < 300) {
                long done = now + left * 1000L + 1500;
                if (done > skipAllowedAt) {
                    skipAllowedAt = done;
                }
                Farm.phaseText = "广告播放中（还剩 " + left + "s）";
            }
        }

        // 1) 退出广告的确认弹窗：必须先处理，否则后面点「跳过」全点在弹窗背后，
        //    上一条广告的奖励就永远领不到。
        //    快手：「再看 X 秒，即可获得奖励 / 留下看看 / 残忍离开」
        //    穿山甲：「坚持退出」  Sigmob：「要放弃领取奖励吗 / 继续观看 / 关闭广告」
        if (isExitDialog(flat)) {
            if (now - lastSkipTap > 2000) {
                int left = remainSeconds(flat);
                if (left > 8 && extraWaits < 3 && tapText(nodes, "继续观看")) {
                    extraWaits++;
                    lastSkipTap = now;
                    lastChange = now;
                    skipAllowedAt = now + left * 1000L + 2000;
                    Farm.log("还差 " + left + " 秒，点「继续观看」");
                    return;
                }
                for (String k : EXIT_BUTTONS) {
                    if (tapText(nodes, k)) {
                        lastSkipTap = now;
                        lastChange = now;
                        Farm.log("点「" + k + "」退出广告，奖励照发");
                        return;
                    }
                }
            }
            return;
        }

        // 2) 「再看 X 秒可得奖励」→ 视频被暂停了，点继续观看并补足时间
        int remain = remainSeconds(flat);
        if (remain > 0 && extraWaits < 3 && tapText(nodes, "继续观看")) {
            extraWaits++;
            skipAllowedAt = now + remain * 1000L + 2500;
            lastChange = now;
            Farm.log("还差 " + remain + " 秒，点「继续观看」");
            return;
        }

        // 3) 结束页领奖按钮：只在文字完全一致时点，避免点到「要放弃领取奖励吗」
        for (String k : REWARD) {
            if (now - lastRewardTap > 3000 && tapExactText(nodes, k)) {
                lastRewardTap = now;
                Farm.log("点「" + k + "」");
                return;
            }
        }

        // 4) 广告落地页 / 详情页：页面上还有「跳过」说明仍在广告播放页，不能当落地页返回
        boolean hasSkip = containsText(nodes, "跳过");
        boolean landing = false;
        if (!hasSkip && !cd.reset(flat).find()) {
            for (String k : LANDING) {
                if (flat.contains(k)) {
                    landing = true;
                    break;
                }
            }
        }
        if (landing) {
            if (now - lastBack > 4000) {
                lastBack = now;
                landingTries++;
                if (landingTries <= 2) {
                    back();
                    Farm.log("落在广告落地页，返回");
                } else if (landingTries <= 5) {
                    if (!tapText(nodes, "不感兴趣")) {
                        back();
                    }
                    Farm.log("落地页退不掉，换一种关法");
                } else {
                    abort("落地页死循环");
                }
            }
            return;
        }

        // 5) 看够时长后点跳过（弹窗会在下一轮被第 1 步接住）
        if (now >= skipAllowedAt && now - lastSkipTap > 4500) {
            // 快手直播 / 落地页这类广告根本没有跳过按钮：盲点几次没反应就改用返回键
            if (skipTaps >= 3) {
                if (backTaps >= 8) {
                    abort("多次跳过/返回仍退不出广告");
                } else if (now - lastBack > 1800) {
                    back();
                    backTaps++;
                    lastBack = now;
                    Farm.log("跳过无效，按返回第 " + backTaps + " 次");
                }
                return;
            }
            if (tapText(nodes, "跳过")) {
                skipTaps++;
                lastSkipTap = now;
                Farm.markProgress();
                Farm.log("点「跳过」");
            } else if (tapTopClose(nodes)) {
                skipTaps++;
                lastSkipTap = now;
                Farm.markProgress();
                Farm.log("点顶部关闭按钮");
            } else if (now - skipAllowedAt > 8000) {
                blindSkipTap();
                skipTaps++;
                lastSkipTap = now;
                Farm.log("找不到跳过按钮，盲点顶部");
            }
            return;
        }

        // 6) 卡死检测：先靠「跳过」自救，实在不动才放弃
        long sinceChange = now - lastChange;
        if (sinceChange > 150000) {
            abort("广告页卡死");
        }
    }

    private static String flat(String blob) {
        StringBuilder sb = new StringBuilder(blob.length());
        for (int i = 0; i < blob.length(); i++) {
            char c = blob.charAt(i);
            if (c == '|' || c == ' ' || c == '\n' || c == '\u00a0') {
                continue;
            }
            sb.append(c);
        }
        return sb.toString();
    }

    private static boolean isExitDialog(String flat) {
        for (String k : EXIT_BUTTONS) {
            if (flat.contains(k)) {
                return true;
            }
        }
        return flat.contains("放弃领取") || flat.contains("放弃本次") || flat.contains("不看了");
    }

    private static int remainSeconds(String flat) {
        Matcher m = REMAIN.matcher(flat);
        if (m.find()) {
            return parseInt(m.group(1));
        }
        Matcher b = BROWSE.matcher(flat);
        if (b.find()) {
            return parseInt(b.group(1));
        }
        return 0;
    }

    /** 回首页时补记奖励：奖励可能晚到账，或上一轮广告退出时漏记。 */
    private void reconcileMinutes(List<AccessibilityNodeInfo> nodes) {
        double m = readMinutes(nodes);
        if (m <= 0) {
            return;
        }
        double known = Farm.knownMinutes;
        if (known >= 0 && m > known + 0.9) {
            double gained = m - known;
            if (gained > 60) {
                Farm.knownMinutes = m;
                return;
            }
            Farm.successCount++;
            Farm.gainedMinutes += gained;
            pendingFailAt = 0; // 奖励在宽限期内到账：撤销「无效观看」判定
            Farm.markProgress();
            Farm.log("上一轮广告奖励到账 +" + (int) Math.round(gained) + " 分钟（当前 "
                    + fmtMinutes(m) + "）");
            Farm.phaseText = "补记到账 +" + (int) Math.round(gained) + " 分钟";
            Farm.save(this);
        }
        Farm.knownMinutes = m;
    }

    private void finishAd(List<AccessibilityNodeInfo> nodes, long now) {
        double m = readMinutes(nodes);
        if (m <= 0) {
            phase = 2;
            phaseStart = now;
            return;
        }
        boolean credited = false;
        double gained = m - startMinutes;
        if (startMinutes <= 0) {
            // 没有基准（刚启动就弹了开屏广告 / 无障碍重绑后接管）：只能对账，不能瞎算增量；
            // 有之前持久化的时长基准时，照常按增量记账。
            gained = 0;
            int before = Farm.successCount;
            reconcileMinutes(nodes);
            if (Farm.successCount > before) {
                credited = true;
            } else if (now - lastDoneLog > 60000) {
                lastDoneLog = now;
                Farm.log("本次没有起始时长，按对账处理（奖励以时长变化为准）");
            }
        } else if (gained > 60) {
            // 单个广告最多 30 分钟；超过说明起始值是 0 或读错了，别把累计刷爆
            gained = 0;
            Farm.log("时长增量异常（" + (int) Math.round(m - startMinutes) + " 分钟），本轮不计");
        }
        // 先结算奖励：哪怕首页同时显示「广告加载失败，点击重试」，
        // 时长已经涨了就必须记账，否则看起来像「一个奖励都没领到」。
        if (gained >= 1) {
            Farm.successCount++;
            Farm.gainedMinutes += gained;
            credited = true;
            noFill = 0;
            Farm.markProgress();
            Farm.log("到账 +" + (int) Math.round(gained) + " 分钟，累计 +"
                    + (int) Farm.gainedMinutes + " 分钟（当前 " + fmtMinutes(m) + "）");
            Farm.phaseText = "已到账 +" + (int) Math.round(gained) + " 分钟";
            Farm.save(this);
        }
        Farm.knownMinutes = m;

        if (buttonText(nodes).contains("加载失败")) {
            if (!credited) {
                Farm.phaseText = "广告加载失败，稍后重试";
                if (now - lastDoneLog > 60000) {
                    lastDoneLog = now;
                    Farm.log("广告加载失败，本轮不点、不计失败");
                }
            }
        } else if (!credited && startMinutes > 0) {
            // 奖励经常晚几秒才到账：先挂起，宽限期内到账由对账流程记成功；
            // 超过宽限期仍未到账才记失败（以前一回来就记失败，晚到账就变成又失败又成功）。
            pendingFailAt = now + 12000;
            Farm.phaseText = "等待奖励到账校验（12 秒）";
        }
        phase = 2;
        phaseStart = now;
    }

    private void abort(String why) {
        Farm.log("!" + why + "，放弃本条广告");
        Farm.failCount++;
        pendingFailAt = 0;
        Farm.phaseText = "放弃：" + why;
        phase = 2;
        phaseStart = SystemClock.uptimeMillis();
        performGlobalAction(GLOBAL_ACTION_HOME);
        lastLaunch = 0;
    }

    // ------------------------------------------------------------ 工具
    private void maybeLaunch(long now) {
        if (now - lastLaunch < 20000) {
            return;
        }
        lastLaunch = now;
        Intent i = getPackageManager().getLaunchIntentForPackage(TARGET);
        if (i == null) {
            Farm.phaseText = "未安装外星仔";
            return;
        }
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(i);
            Farm.log("拉起外星仔");
        } catch (Throwable t) {
            Farm.log("拉起失败：" + t);
        }
    }

    /** 回到桌面 / 界面丢失时重新拉起外星仔，并把广告计时重置为新一轮。 */
    private void relaunchTarget(long now, String why) {
        if (now - lastLaunch < 8000) {
            return;
        }
        lastLaunch = 0;
        maybeLaunch(now);
        phase = 0;
        adSeen = false;
        pendingFailAt = 0;
        nonHomeSince = 0;
        lastChange = now;
        lastSig = "";
        lastSkipTap = 0;
        extraWaits = 0;
        landingTries = 0;
        skipTaps = 0; backTaps = 0;
        Farm.phaseText = "等待首页";
        Farm.log(why + "，重新拉起外星仔");
    }

    private String activeWindowPkg() {
        try {
            for (android.view.accessibility.AccessibilityWindowInfo w : getWindows()) {
                if (w == null) {
                    continue;
                }
                if (w.isActive() || w.isFocused()) {
                    AccessibilityNodeInfo r = w.getRoot();
                    if (r != null) {
                        return str(r.getPackageName());
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private boolean isHomePkg(String pkg) {
        if (pkg == null || pkg.isEmpty()) {
            return false;
        }
        if (homePkg == null) {
            try {
                Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
                android.content.pm.ResolveInfo ri = getPackageManager().resolveActivity(home, 0);
                homePkg = ri == null ? "app.lawnchair" : ri.activityInfo.packageName;
            } catch (Throwable t) {
                homePkg = "app.lawnchair";
            }
        }
        return homePkg.equals(pkg);
    }

    private List<AccessibilityNodeInfo> collect(AccessibilityNodeInfo root) {
        List<AccessibilityNodeInfo> out = new ArrayList<>();
        walk(root, out, 0);
        return out;
    }

    private void walk(AccessibilityNodeInfo n, List<AccessibilityNodeInfo> out, int depth) {
        if (n == null || depth > 40 || out.size() > 800) {
            return;
        }
        out.add(n);
        for (int i = 0; i < n.getChildCount(); i++) {
            walk(n.getChild(i), out, depth + 1);
        }
    }

    private AccessibilityNodeInfo byIdSuffix(List<AccessibilityNodeInfo> nodes, String suffix) {
        for (AccessibilityNodeInfo n : nodes) {
            String id = n.getViewIdResourceName();
            if (id != null && id.endsWith(":id/" + suffix)) {
                return n;
            }
        }
        return null;
    }

    private boolean tapText(List<AccessibilityNodeInfo> nodes, String text) {
        // 先按文字找，再按 content-desc 找：不少广告的「跳过」/关闭按钮只有 content-desc
        for (AccessibilityNodeInfo n : nodes) {
            CharSequence t = n.getText();
            if (t != null && t.toString().contains(text) && isVisible(n)) {
                return tapNode(n);
            }
        }
        for (AccessibilityNodeInfo n : nodes) {
            CharSequence d = n.getContentDescription();
            if (d != null && d.toString().contains(text) && isVisible(n)) {
                return tapNode(n);
            }
        }
        return false;
    }

    private String buttonText(List<AccessibilityNodeInfo> nodes) {
        AccessibilityNodeInfo n = byIdSuffix(nodes, "UIADSubmitText");
        return n == null ? "" : str(n.getText());
    }

    private boolean tapExactText(List<AccessibilityNodeInfo> nodes, String text) {
        for (AccessibilityNodeInfo n : nodes) {
            CharSequence t = n.getText();
            if (t != null && t.toString().trim().equals(text) && isVisible(n)) {
                return tapNode(n);
            }
        }
        return false;
    }

    /**
     * Sigmob 等 SDK 的关闭按钮是顶部的小图标，没有文字。
     * 以前取第一个「可见的小节点」就点，常常点到顶部无关的标签/倒计时（点了没反应，
     * 连点 3 次后直接按返回退出，奖励也就没了）。现在按「可点击 / desc 是关闭 / 图片类」
     * 打分挑最像关闭按钮的那个；找不到像的宁可走盲点兜底。
     */
    private boolean tapTopClose(List<AccessibilityNodeInfo> nodes) {
        AccessibilityNodeInfo best = null;
        int bestScore = Integer.MIN_VALUE;
        for (AccessibilityNodeInfo n : nodes) {
            if (!n.isClickable() && !n.isVisibleToUser()) {
                continue;
            }
            Rect r = new Rect();
            n.getBoundsInScreen(r);
            if (r.width() <= 0 || r.height() <= 0 || r.width() > 140 || r.height() > 140) {
                continue;
            }
            if (r.top > 220) {
                continue;
            }
            int score = 0;
            CharSequence d = n.getContentDescription();
            String ds = d == null ? "" : d.toString().toLowerCase();
            if (ds.contains("关闭") || ds.contains("close") || ds.contains("跳过")
                    || ds.contains("skip") || ds.contains("取消") || ds.contains("cancel")) {
                score += 100;
            }
            if (n.isClickable()) {
                score += 10;
            }
            CharSequence t = n.getText();
            if (t != null && t.length() > 0) {
                // 有文字的顶部节点（标签、倒计时、广告标识）大概率不是关闭按钮
                score -= 20;
            }
            String cls = str(n.getClassName());
            if (cls.endsWith("ImageButton")) {
                score += 8;
            } else if (cls.endsWith("ImageView")) {
                score += 5;
            }
            if (score > bestScore) {
                bestScore = score;
                best = n;
            }
        }
        if (best == null || bestScore < 0) {
            return false;
        }
        return tapNode(best);
    }

    private boolean containsText(List<AccessibilityNodeInfo> nodes, String text) {
        for (AccessibilityNodeInfo n : nodes) {
            CharSequence t = n.getText();
            if (t != null && t.toString().contains(text) && isVisible(n)) {
                return true;
            }
        }
        return false;
    }

    private boolean isVisible(AccessibilityNodeInfo n) {
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        return r.width() > 0 && r.height() > 0;
    }

    private boolean tapNode(AccessibilityNodeInfo n) {
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        if (r.width() <= 0 || r.height() <= 0) {
            return false;
        }
        return tap(r.centerX(), r.centerY());
    }

    private boolean tap(int x, int y) {
        if (Build.VERSION.SDK_INT >= 24) {
            Path p = new Path();
            p.moveTo(x, y);
            GestureDescription g = new GestureDescription.Builder()
                    .addStroke(new GestureDescription.StrokeDescription(p, 0, 40))
                    .build();
            return dispatchGesture(g, null, null);
        }
        return false;
    }

    private void blindSkipTap() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int y = (int) (dm.heightPixels * 0.022f);
        // 交替点顶部左右两角：不同 SDK 的关闭按钮位置不一样
        if (skipTaps % 2 == 0) {
            tap(60, y);
        } else {
            tap(dm.widthPixels - 60, y);
        }
    }

    private void back() {
        performGlobalAction(GLOBAL_ACTION_BACK);
    }

    private double readMinutes(List<AccessibilityNodeInfo> nodes) {
        int h = num(nodes, "UIPCDurationHourTxt");
        int m = num(nodes, "UIPCDurationMinuteTxt");
        int s = num(nodes, "UIPCDurationSecondTxt");
        return h * 60 + m + s / 60.0;
    }

    private int num(List<AccessibilityNodeInfo> nodes, String idSuffix) {
        AccessibilityNodeInfo n = byIdSuffix(nodes, idSuffix);
        if (n == null || n.getText() == null) {
            return 0;
        }
        try {
            return Integer.parseInt(n.getText().toString().trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String joinText(List<AccessibilityNodeInfo> nodes) {
        StringBuilder sb = new StringBuilder();
        for (AccessibilityNodeInfo n : nodes) {
            CharSequence t = n.getText();
            if (t != null && t.length() > 0) {
                sb.append(t).append('|');
            }
        }
        return sb.toString();
    }

    private static int parseInt(String s) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String str(CharSequence cs) {
        return cs == null ? "" : cs.toString();
    }

    private static String shortPkg(String pkg) {
        if (pkg == null) {
            return "";
        }
        int i = pkg.lastIndexOf('.');
        return i < 0 ? pkg : pkg.substring(i + 1);
    }

    private static String fmtMinutes(double min) {
        int total = (int) Math.round(min);
        return (total / 60) + "时" + (total % 60) + "分";
    }
}
