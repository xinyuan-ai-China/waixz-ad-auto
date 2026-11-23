package com.waixz.farm;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 模拟器重启 / App 更新后自动接着跑。
 *
 * 部分模拟器 ROM 会拦掉第三方 App 的开机自启，所以这里除了重绑无障碍，
 * 还会登记一个「持久化定时任务」作为兜底（见 KeepAliveJobService）。
 */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        Farm.init(context);
        if (!Farm.prefs(context).getBoolean("running", false)) {
            return;
        }
        Farm.running = true;
        A11y.rebind(context);
        KeepAliveJobService.schedule(context);

        try {
            Intent i = new Intent(context, MainActivity.class)
                    .putExtra("autostart", true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(i);
        } catch (Throwable ignored) {
            // 后台启动 Activity 被拦也没关系：无障碍连上后 AdsService 会自己拉起外星仔
        }
    }
}
