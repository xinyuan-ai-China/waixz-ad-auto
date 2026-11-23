package com.waixz.farm;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;

/**
 * 常驻守护服务（前台服务，带常驻通知）。
 *
 * 负责两件事：
 *   1. 让进程一直是前台状态，不被系统冻结/回收；
 *   2. 无障碍连接断了的时候，自己把设置重写一遍（先清空再写回）重新绑定 ——
 *      这一步需要 WRITE_SECURE_SETTINGS，由「外星仔工具.bat」一次性授权。
 *
 * 这样就不需要电脑上再跑一个守护进程了，整套东西都在这一个 APK 里。
 */
public class GuardService extends Service {

    private static final String CHANNEL = "waixz_farm";
    private static final int NOTIF_ID = 7301;
    private static final String A11Y =
            "com.waixz.farm/com.waixz.farm.AdsService";
    private static final long CHECK_MS = 15000;
    private static final long REBIND_GAP_MS = 60000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private long lastRebind;
    private long lastNote;
    private boolean started;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            try {
                check();
            } catch (Throwable t) {
                Farm.log("守护异常：" + t);
            }
            updateNote(false);
            Farm.writeStatus();
            if (Farm.running) {
                handler.postDelayed(this, CHECK_MS);
            } else {
                started = false;
                stopSelf();
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        Farm.init(this);
        // 进程重启后从持久化的状态恢复，否则守护服务会误以为「没在跑」而不修复
        Farm.running = Farm.prefs(this).getBoolean("running", false);
        KeepAliveJobService.schedule(this);
        startFg();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        Farm.init(this);
        Farm.running = Farm.prefs(this).getBoolean("running", false);
        if (!Farm.running) {
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        startFg();
        if (!started) {
            started = true;
            handler.removeCallbacks(tick);
            handler.post(tick);
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        started = false;
        handler.removeCallbacks(tick);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // ------------------------------------------------------------ 检查
    private void check() {
        if (!Farm.running) {
            return;
        }
        long nowW = System.currentTimeMillis();
        // 连接还在但很久读不到界面 → 无障碍连接处于假死状态，也要重绑
        boolean blind = Farm.lastRootOk > 0 && nowW - Farm.lastRootOk > 120000;
        if (AdsService.isConnected() && !blind) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (now - lastRebind < REBIND_GAP_MS) {
            return;
        }
        lastRebind = now;
        if (blind) {
            Farm.log("无障碍连接异常（读不到界面），重新绑定");
        }
        rebind();
        // 给新连接一个观察窗口，避免还没连上就又被判定为假死
        Farm.lastRootOk = System.currentTimeMillis();
    }

    /**
     * 把无障碍设置「先关掉、清空、再写回」，系统才会重新 bind。
     * 只把同样的值再写一遍是不会触发重新绑定的。
     */
    private void rebind() {
        ContentResolver cr = getContentResolver();
        try {
            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 0);
            Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, "");
            SystemClock.sleep(800);
            Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, A11Y);
            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1);
            Farm.log("无障碍断开了，已自动重新绑定");
        } catch (Throwable t) {
            Farm.log("重新绑定失败（需要在电脑上授权一次）：" + t);
        }
    }

    // ------------------------------------------------------------ 通知
    private void startFg() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) {
                return;
            }
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(CHANNEL, "自动看广告",
                        NotificationManager.IMPORTANCE_LOW);
                ch.setShowBadge(false);
                ch.setSound(null, null);
                nm.createNotificationChannel(ch);
            }
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, buildNote(), ServiceInfo.FOREGROUND_SERVICE_TYPE_NONE);
            } else {
                startForeground(NOTIF_ID, buildNote());
            }
        } catch (Throwable t) {
            Farm.log("前台通知失败：" + t);
        }
    }

    private Notification buildNote() {
        PendingIntent pi = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        String title = Farm.running ? "自动看广告 · 运行中" : "自动看广告 · 已停止";
        String text = Farm.phaseText + "　成功 " + Farm.successCount + " 次";
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        return b.setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(pi)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .build();
    }

    private void updateNote(boolean force) {
        long now = SystemClock.elapsedRealtime();
        if (!force && now - lastNote < 10000) {
            return;
        }
        lastNote = now;
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(NOTIF_ID, buildNote());
            }
        } catch (Throwable ignored) {
        }
    }
}
