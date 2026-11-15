package com.waixz.farm;

import android.content.Context;
import android.content.SharedPreferences;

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

    /** 广告最短观看秒数，与桌面脚本的 --hold 一致 */
    public static volatile int holdSeconds = 50;

    private static final ArrayDeque<String> LOGS = new ArrayDeque<>();
    private static final int LOG_MAX = 60;
    private static final SimpleDateFormat TS = new SimpleDateFormat("HH:mm:ss", Locale.CHINA);

    private Farm() {
    }

    public static synchronized void log(String msg) {
        String line = TS.format(new Date()) + "  " + msg;
        LOGS.addLast(line);
        while (LOGS.size() > LOG_MAX) {
            LOGS.removeFirst();
        }
        android.util.Log.i("waixz", msg);
    }

    public static synchronized String[] logs() {
        return LOGS.toArray(new String[0]);
    }

    public static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("farm", Context.MODE_PRIVATE);
    }

    public static void save(Context c) {
        prefs(c).edit()
                .putInt("success", successCount)
                .putString("phase", phaseText)
                .apply();
    }
}
