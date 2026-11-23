package com.waixz.farm;

import android.content.ContentResolver;
import android.content.Context;
import android.os.SystemClock;
import android.provider.Settings;

/** 无障碍重绑定的统一实现：必须先清空/关闭，让设置真的发生变化，系统才会重新 bind。 */
public final class A11y {

    public static final String COMPONENT = "com.waixz.farm/com.waixz.farm.AdsService";

    private A11y() {
    }

    public static void rebind(Context c) {
        try {
            ContentResolver cr = c.getContentResolver();
            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 0);
            Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, "");
            SystemClock.sleep(800);
            Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, COMPONENT);
            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1);
            Farm.log("已重新绑定无障碍");
        } catch (Throwable t) {
            Farm.log("重新绑定失败（需要在电脑上授权一次）：" + t);
        }
    }
}
