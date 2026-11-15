# 更新日志

本项目的版本号写在 `apk/AndroidManifest.xml` 的 `android:versionName` 里，
每次发版请同步：

1. 改 `apk/AndroidManifest.xml` 里的 `versionCode`（+1）和 `versionName`；
2. 改 `apk/build.ps1` 里 `aapt2 link` 的 `--version-code` / `--version-name`；
3. 在下面加一条记录；
4. 重新构建 APK，打 tag（`v1.0.1` 这种），发 Release。

## v1.0.0 — 2026-11-15

首个可用版本。

**App（无障碍服务版，`com.waixz.farm`）**

- 自动点首页「看广告 领时长」，识别广告页并计时观看；
- 支持穿山甲、Sigmob 等 SDK：找「跳过」文字 / 顶部关闭图标 / 盲点兜底；
- 处理「再看 X 秒可得奖励」→ 继续观看补足时间；
- 处理「要放弃领取奖励吗」弹窗 → 没看够点「继续观看」，看够了点「关闭广告」；
- 落在广告落地页 / 应用市场时自动返回，回到桌面则重新拉起外星仔；
- 回首页读「可暂停时长」增量校验是否到账；
- 首页按钮变成「今日广告已看完，请明日再来」时自动停止；
- App 内展示状态、成功/失败次数、累计分钟与运行日志。

**桌面 Python 版**

- `waixingzai_ads.py`：同样的状态机，走 uiautomator dump + adb input tap；
- 参数：`--ads`、`--hold`、`--ad-timeout`、`--max-minutes`、`--dry-run`。

**构建**

- 无 Gradle 构建脚本 `apk/build.ps1`（Windows）/ `apk/build.sh`（Linux/macOS/Git Bash）：
  aapt2 → javac → d8 → zipalign → apksigner；
- 便携工具链：JDK 17 + build-tools 35 + android-35 平台包；
- GitHub Actions `.github/workflows/build-apk.yml`：推 tag 自动构建并发 Release。
