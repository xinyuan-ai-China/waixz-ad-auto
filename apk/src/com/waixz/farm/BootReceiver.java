package com.waixz.farm;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 模拟器重启 / App 更新后自动接着跑。
 *
 * 无障碍服务本身会在开机后自动重连（只要设置里还勾着），
 * 这个 Receiver 只负责把「继续看广告」的意图再推一把。
 */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        Farm.init(context);
        if (!Farm.prefs(context).getBoolean("running", false)) {
            return;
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
