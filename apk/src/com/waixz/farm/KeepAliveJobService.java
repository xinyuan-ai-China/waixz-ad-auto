package com.waixz.farm;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;

/**
 * 持久化定时任务：开机后系统会把它恢复并执行，用来兜底「开机自启被 ROM 拦掉」的情况。
 * 每 15 分钟醒一次，检查状态并在需要时重绑无障碍。
 */
public class KeepAliveJobService extends JobService {

    private static final int JOB_ID = 7401;

    public static void schedule(Context c) {
        try {
            JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null) {
                return;
            }
            JobInfo job = new JobInfo.Builder(JOB_ID,
                    new ComponentName(c, KeepAliveJobService.class))
                    .setPersisted(true)
                    .setPeriodic(15 * 60 * 1000L)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_NONE)
                    .build();
            js.schedule(job);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        Farm.init(this);
        if (!Farm.prefs(this).getBoolean("running", false)) {
            return false;
        }
        Farm.running = true;
        Farm.log("定时自检：确保无障碍在线");
        // 只有真的掉线（或读不到界面假死）才重绑：连接健康时强行重绑会把
        // AdsService 拆掉重建，正在看的广告白看、对账基准丢失，表现为「经常性失败」。
        boolean blind = Farm.lastRootOk > 0
                && System.currentTimeMillis() - Farm.lastRootOk > 120000;
        if (!AdsService.isConnected() || blind) {
            A11y.rebind(this);
        } else {
            Farm.log("定时自检：无障碍在线，无需重绑");
        }
        try {
            startForegroundService(new Intent(this, GuardService.class));
        } catch (Throwable ignored) {
        }
        return false;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return true;
    }
}
