package com.waixz.farm;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * 模拟器重启 / App 更新后自动接着跑。
 *
 * 除了拉起界面，还会把常驻守护服务一起启动：
 * 开机后 Android 往往不会真的把无障碍绑上（设置里勾着也没用），
 * 只有守护服务能把它重新绑回来。
 */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        Farm.init(context);
        if (!Farm.prefs(context).getBoolean("running", false)) {
            return;
        }
        try {
            Intent g = new Intent(context, GuardService.class);
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(g);
            } else {
                context.startService(g);
            }
        } catch (Throwable ignored) {
        }
        try {
            Intent i = new Intent(context, MainActivity.class)
                    .putExtra("autostart", true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(i);
        } catch (Throwable ignored) {
            // 后台启动 Activity 被限制也没关系：无障碍服务连上后会自己拉起外星仔
        }
    }
}
