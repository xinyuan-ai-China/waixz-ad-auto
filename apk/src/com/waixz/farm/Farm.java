package com.waixz.farm;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;

/** 进程内共享状态：主界面读，无障碍服务写。 */
public final class Farm {

    public static final String TARGET_PKG = "com.etalien.booster";

    public static volatile boolean running = false;
    public static volatile String phaseText = "待启动";
    public static volatile int successCount = 0;
    public static volatile int failCount = 0;
    public static volatile double gainedMinutes = 0;

    /** 最近一次「有进展」的时刻（点击广告 / 广告页变化 / 奖励到账），守护进程据此判断卡死 */
    public static volatile long lastProgress = 0;

    /** 最近一次成功读到界面的时刻；长时间读不到说明无障碍连接处于假死状态 */
    public static volatile long lastRootOk = 0;

    /**
     * 首页「可暂停时长」的最近一次读数（分钟）。放这里而不是 AdsService 实例里，
     * 是因为无障碍重绑会让 AdsService 重建，实例字段会丢，对账就失去基准。
     * 同时持久化到 SharedPreferences，进程被回收也不丢。
     */
    public static volatile double knownMinutes = -1;

    /** 调试信息：当前状态机看到的界面，写进 status.json 方便排查 */
    public static volatile String debug = "";

    /** 广告最短观看秒数，与桌面脚本的 --hold 一致 */
    public static volatile int holdSeconds = 60;

    private static final ArrayDeque<String> LOGS = new ArrayDeque<>();
    private static final int LOG_MAX = 60;
    private static final SimpleDateFormat TS = new SimpleDateFormat("HH:mm:ss", Locale.CHINA);

    private static Context app;
    private static long lastStatusWrite = 0;
    private static boolean statsLoaded = false;

    private Farm() {
    }

    public static void init(Context c) {
        if (c != null) {
            app = c.getApplicationContext();
        }
        if (!statsLoaded && app != null) {
            // 进程重启后恢复计数与对账基准，避免「失败/成功次数」和已赚时长清零、
            // 以及重绑后丢掉首页时长基准导致下一条广告奖励对不上账。
            SharedPreferences p = prefs(app);
            successCount = p.getInt("success", 0);
            failCount = p.getInt("fail", 0);
            gainedMinutes = p.getFloat("gained", 0f);
            knownMinutes = p.getFloat("known", -1f);
            statsLoaded = true;
        }
    }

    public static void markProgress() {
        lastProgress = System.currentTimeMillis();
    }

    public static synchronized void log(String msg) {
        String line = TS.format(new Date()) + "  " + msg;
        LOGS.addLast(line);
        while (LOGS.size() > LOG_MAX) {
            LOGS.removeFirst();
        }
        android.util.Log.i("waixz", msg);
        appendFile(line);
    }

    public static synchronized String[] logs() {
        return LOGS.toArray(new String[0]);
    }

    public static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("farm", Context.MODE_PRIVATE);
    }

    public static void save(Context c) {
        if (c == null) {
            return;
        }
        prefs(c).edit()
                .putInt("success", successCount)
                .putInt("fail", failCount)
                .putFloat("gained", (float) gainedMinutes)
                .putFloat("known", (float) knownMinutes)
                .putString("phase", phaseText)
                .apply();
    }

    /**
     * 把状态写到外部私有目录，电脑端守护进程/日志脚本可直接读取：
     *   /sdcard/Android/data/com.waixz.farm/files/status.json
     *   /sdcard/Android/data/com.waixz.farm/files/waixz.log
     * 不需要任何存储权限。
     */
    public static void writeStatus() {
        writeStatus(false);
    }

    /** force=true 时跳过 3 秒节流：停止/断线这种状态必须立刻落盘。 */
    public static void writeStatus(boolean force) {
        long now = System.currentTimeMillis();
        if (!force && now - lastStatusWrite < 3000) {
            return;
        }
        lastStatusWrite = now;
        if (app != null) {
            // 跟着状态文件一起落盘（3 秒节流），进程被回收/重绑后计数和对账基准都不丢
            prefs(app).edit()
                    .putInt("success", successCount)
                    .putInt("fail", failCount)
                    .putFloat("gained", (float) gainedMinutes)
                    .putFloat("known", (float) knownMinutes)
                    .apply();
        }
        File dir = filesDir();
        if (dir == null) {
            return;
        }
        String json = "{\"ts\":" + now
                + ",\"running\":" + running
                + ",\"phase\":\"" + esc(phaseText) + "\""
                + ",\"success\":" + successCount
                + ",\"fail\":" + failCount
                + ",\"gained\":" + (int) Math.round(gainedMinutes)
                + ",\"lastProgress\":" + lastProgress
                + ",\"debug\":\"" + esc(debug) + "\""
                + ",\"version\":\"" + BuildInfo.VERSION + "\"}\n";
        write(new File(dir, "status.json"), json, false);
    }

    private static void appendFile(String line) {
        File dir = filesDir();
        if (dir == null) {
            return;
        }
        File f = new File(dir, "waixz.log");
        try {
            if (f.length() > 200 * 1024) {
                File old = new File(dir, "waixz.log.1");
                if (old.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    old.delete();
                }
                //noinspection ResultOfMethodCallIgnored
                f.renameTo(old);
            }
        } catch (Throwable ignored) {
        }
        write(f, line + "\n", true);
    }

    private static void write(File f, String text, boolean append) {
        FileWriter w = null;
        try {
            w = new FileWriter(f, append);
            w.write(text);
        } catch (Throwable ignored) {
        } finally {
            if (w != null) {
                try {
                    w.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static File filesDir() {
        try {
            return app == null ? null : app.getExternalFilesDir(null);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String esc(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
