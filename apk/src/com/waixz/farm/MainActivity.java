package com.waixz.farm;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

public class MainActivity extends Activity {

    private TextView statusView;
    private TextView statView;
    private TextView logView;
    private Button toggleBtn;

    private final Handler ui = new Handler(Looper.getMainLooper());

    private final Runnable refresh = new Runnable() {
        @Override
        public void run() {
            render();
            ui.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Farm.init(this);
        Farm.running = Farm.prefs(this).getBoolean("running", false);
        KeepAliveJobService.schedule(this);
        buildUi();
        startGuard();

        boolean autostart = getIntent() != null && getIntent().getBooleanExtra("autostart", false);
        boolean stop = getIntent() != null && getIntent().getBooleanExtra("stop", false);
        if (stop) {
            AdsService.setRunning(this, false);
            finish();
            return;
        }
        if (autostart) {
            AdsService.setRunning(this, true);
            launchTarget();
            Farm.log("一键启动：已开始自动看广告");
            finish();
            return;
        }
        AdsService.kick(this);
        ui.post(refresh);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent == null) {
            return;
        }
        if (intent.getBooleanExtra("stop", false)) {
            AdsService.setRunning(this, false);
            finish();
            return;
        }
        if (intent.getBooleanExtra("autostart", false)) {
            startGuard();
            AdsService.setRunning(this, true);
            launchTarget();
            finish();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        render();
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacks(refresh);
        super.onDestroy();
    }

    // ------------------------------------------------------------ UI
    private void buildUi() {
        int pad = dp(20);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#101418"));
        root.setPadding(pad, dp(36), pad, pad);
        root.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        TextView title = new TextView(this);
        title.setText("外星仔 · 自动看广告");
        title.setTextColor(Color.WHITE);
        title.setTextSize(23);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("自动点「看广告 领时长」→ 看够时长 → 跳过 → 校验到账");
        sub.setTextColor(Color.parseColor("#8A97A5"));
        sub.setTextSize(12);
        sub.setPadding(0, dp(6), 0, dp(18));
        root.addView(sub);

        statusView = new TextView(this);
        statusView.setTextColor(Color.parseColor("#FFC857"));
        statusView.setTextSize(14);
        statusView.setPadding(0, 0, 0, dp(6));
        root.addView(statusView);

        statView = new TextView(this);
        statView.setTextColor(Color.parseColor("#7ED6A5"));
        statView.setTextSize(14);
        statView.setPadding(0, 0, 0, dp(16));
        root.addView(statView);

        toggleBtn = new Button(this);
        toggleBtn.setText("开始");
        toggleBtn.setTextSize(17);
        toggleBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (Farm.running) {
                    AdsService.setRunning(MainActivity.this, false);
                } else if (!isAccessibilityEnabled()) {
                    Farm.log("请先开启无障碍服务");
                    openAccessibilitySettings();
                } else {
                    startGuard();
                    AdsService.setRunning(MainActivity.this, true);
                    launchTarget();
                }
                render();
            }
        });
        root.addView(toggleBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));

        Button settings = new Button(this);
        settings.setText("打开无障碍设置");
        settings.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openAccessibilitySettings();
            }
        });
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44));
        sp.topMargin = dp(8);
        root.addView(settings, sp);

        TextView logTitle = new TextView(this);
        logTitle.setText("运行日志");
        logTitle.setTextColor(Color.parseColor("#8A97A5"));
        logTitle.setTextSize(12);
        logTitle.setPadding(0, dp(18), 0, dp(6));
        root.addView(logTitle);

        ScrollView scroll = new ScrollView(this);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        logView = new TextView(this);
        logView.setTextColor(Color.parseColor("#C9D3DE"));
        logView.setTextSize(11);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setGravity(Gravity.START);
        scroll.addView(logView);
        root.addView(scroll, lp);

        setContentView(root);
    }

    private void render() {
        if (statusView == null) {
            return;
        }
        boolean acc = isAccessibilityEnabled();
        String accText = acc ? "无障碍：已开启" : "无障碍：未开启（点下方按钮开启）";
        String runText = Farm.running ? "运行中" : "已停止";
        statusView.setText(accText + "　v" + BuildInfo.VERSION + "\n状态：" + runText
                + "    " + Farm.phaseText);

        double total = Farm.gainedMinutes;
        statView.setText("成功 " + Farm.successCount + " 次    失败 " + Farm.failCount
                + " 次    本次累计 +" + (int) Math.round(total) + " 分钟");

        String[] logs = Farm.logs();
        StringBuilder sb = new StringBuilder();
        int start = Math.max(0, logs.length - 18);
        for (int i = start; i < logs.length; i++) {
            sb.append(logs[i]).append('\n');
        }
        logView.setText(sb.length() == 0 ? "（暂无日志）" : sb.toString());

        toggleBtn.setText(Farm.running ? "停止" : "开始");
        toggleBtn.setBackgroundColor(Farm.running
                ? Color.parseColor("#B3453C") : Color.parseColor("#2E7D5B"));
        toggleBtn.setTextColor(Color.WHITE);
    }

    // ------------------------------------------------------------ 动作
    private boolean isAccessibilityEnabled() {
        try {
            android.view.accessibility.AccessibilityManager am =
                    (android.view.accessibility.AccessibilityManager)
                            getSystemService(ACCESSIBILITY_SERVICE);
            if (am != null) {
                for (android.accessibilityservice.AccessibilityServiceInfo info
                        : am.getEnabledAccessibilityServiceList(
                        android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK)) {
                    android.content.pm.ResolveInfo ri = info.getResolveInfo();
                    if (ri != null && ri.serviceInfo != null
                            && getPackageName().equals(ri.serviceInfo.packageName)) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        ComponentName cn = new ComponentName(this, AdsService.class);
        String enabled = Settings.Secure.getString(getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (TextUtils.isEmpty(enabled)) {
            return false;
        }
        return enabled.contains(cn.flattenToString());
    }

    private void startGuard() {
        try {
            Intent i = new Intent(this, GuardService.class);
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                startForegroundService(i);
            } else {
                startService(i);
            }
        } catch (Throwable t) {
            Farm.log("守护服务启动失败：" + t);
        }
    }

    private void launchTarget() {
        Intent i = getPackageManager().getLaunchIntentForPackage(Farm.TARGET_PKG);
        if (i != null) {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                startActivity(i);
            } catch (Throwable ignored) {
            }
        }
    }

    private void openAccessibilitySettings() {
        try {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        } catch (Throwable ignored) {
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
