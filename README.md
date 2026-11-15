# 外星仔加速器 · 自动看广告领时长

通过 ADB 驱动 MuMu 模拟器里的「外星仔加速器」（`com.etalien.booster`），自动点「看广告 领时长」，
等广告满足最短观看时长后退出，回首页校验时长是否到账，循环执行。

**纯 Python + adb，无需 Appium / uiautomator2 / 模拟器 root。**

---

## 零、一键启动（推荐，已装进模拟器）

自动化逻辑已经打包成安卓 App `外星仔自动看广告`（包名 `com.waixz.farm`），
用**无障碍服务**在模拟器里自己点，跑起来后**不依赖电脑，也不用保持 ADB 连接**。

**用法：双击 `一键启动.bat`**，它会自动完成：

1. 模拟器没开就启动 MuMu（`E:\MuMu\nx_main\MuMuNxMain.exe`），等开机完成；
2. `adb install -r` 安装/更新 App；
3. 写入 `enabled_accessibility_services`，开启无障碍服务；
4. `am start ... --ez autostart true` 启动脚本并拉起外星仔，开始自动看广告。

其他文件：

| 文件 | 作用 |
| --- | --- |
| `一键启动.bat` | 上面这套流程，日常只需要双击这一个 |
| `查看日志.bat` | 实时看 App 的运行日志（`logcat -s waixz:I`） |
| `apk/waixz-farm.apk` | 已签名的安装包（约 29 KB） |
| `apk/` | App 源码 + 无 Gradle 构建脚本 `build.ps1` |
| `apk/debug.keystore` | 签名证书，`build.ps1` 会复用它，重装时不必卸载 |

App 内界面能看到：无障碍状态、当前阶段、成功/失败次数、累计分钟数、最近日志。
**今日广告全部看完后**（按钮变成「今日广告已看完，请明日再来」）脚本会自己停下来，
第二天再双击 `一键启动.bat` 即可。

改动逻辑后重新打包：

```powershell
cd apk
powershell -NoProfile -ExecutionPolicy Bypass -File .\build.ps1
```

> 构建脚本不依赖 Gradle：`aapt2 → javac → d8 → zipalign → apksigner`，
> 工具链来自便携 JDK17 + build-tools 35 + android-35（见脚本里的 `-SdkRoot` 参数）。
> 注意：`.ps1` 必须保持纯 ASCII（PowerShell 5.1 按 ANSI 读脚本）。

**脚本怎么点广告**：状态机与下面 Python 版完全一致 ——
找 `UIADSubmit` 按钮 → 计时观看（认广告自带倒计时「15s后获取奖励」）→
点「跳过」/顶部关闭图标 → 处理「再看X秒」「要放弃领取奖励吗」→
回首页读时长增量校验到账。所以穿山甲、Sigmob 等不同 SDK 都能覆盖。

---

## 一、实测结论（2026-11-15，MuMu 12 / Android 15 / 1440×2560）

| 项目 | 结论 |
| --- | --- |
| 包名 | `com.etalien.booster` |
| ADB 端口 | `127.0.0.1:7555`（多开依次 7556、7557…） |
| 广告 SDK | 穿山甲 `com.byazt.*`、Sigmob `com.sigmob.*` 等，均跑在 App 进程内 |
| 最短观看 | 约 40~50 秒；不足时点跳过会弹「再看 X 秒可得奖励」 |
| 退出方式 | 点右上「跳过」→「温馨提示」→「坚持退出」，**奖励照发** |
| 奖励判定 | 按「可暂停时长」增量 + 阶段进度变化判定，比返回值可靠 |
| 阶段一 | 9 个广告，每个 +20 分钟 |
| 阶段二 | 阶段一满 9/9 后自动解锁，3 个广告，每个 +30 分钟（1.5 倍） |
| 加油包 | 阶段二满 3/3 后解锁，9 个广告，每个 +10 分钟 |
| 常见异常 | ① 按钮变「广告加载失败，点击重试」 ② 广告点了跳到应用市场/落地页 ③ 广告计数卡死不动 |

> 每天能刷多少、有没有日上限，脚本里没有写死：连续 3 次拿不到时长就自动停。

---

## 二、运行前准备

1. 启动 MuMu 模拟器，并确认已登录外星仔加速器。
2. 确认 ADB 端口（模拟器里「设置 → 关于」或 MuMu 多开器右上角「ADB 端口」）。
3. 如果端口不是 7555，改 `config.json`：

```json
{
  "serial": "127.0.0.1:7555",
  "adb_path": "E:\\MuMu\\nx_main\\adb.exe"
}
```

自检：

```bash
E:\MuMu\nx_main\adb.exe connect 127.0.0.1:7555
E:\MuMu\nx_main\adb.exe devices
```

---

## 三、使用

```bash
# 只读：打印首页时长、各阶段进度、按钮文字，不点任何东西
python waixingzai_ads.py --dry-run

# 刷 3 个广告（默认）
python waixingzai_ads.py

# 刷满当天的量（连续 3 次没收益自动停）
python waixingzai_ads.py --ads 999

# 时长攒到 12 小时就停
python waixingzai_ads.py --ads 999 --max-minutes 720

# 觉得广告太短/被判无效时，加长静置时间
python waixingzai_ads.py --ads 5 --hold 60
```

| 参数 | 默认 | 说明 |
| --- | --- | --- |
| `--ads` | 3 | 本次最多尝试几个广告 |
| `--hold` | 50 | 进入广告后静置秒数，需大于广告最短观看时长 |
| `--ad-timeout` | 120 | 退出阶段（跳过/弹窗/落地页）最长耗时 |
| `--max-minutes` | 0 | 可暂停时长达到该值就停，0 表示不限 |
| `--dry-run` | — | 只读状态 |

也可以直接双击 `运行.bat`（默认刷 3 个）。

**建议执行节奏**：广告单价随时段浮动，脚本一次跑太久容易撞到「广告加载失败」冷却，
建议 `--ads 9` 一轮、间隔十几分钟再来一轮。

---

## 四、脚本怎么做的（实现要点）

1. **点按钮**：按 `resource-id` 末尾匹配 `UIADSubmit` 取父容器中心点击，不依赖分辨率。
2. **等广告**：轮询 `dumpsys window`，只要前台是 `com.etalien.booster` 但不是 `MainActivity`，就认为进了广告页
   （这样穿山甲、Sigmob 等不同 SDK 一网打尽）。
3. **看够时长**：静置 `--hold` 秒，期间若自动回到首页就提前结束。
4. **退广告**：
   - `uiautomator dump` 找「跳过」节点点击（找不到则按屏幕右上角 96%/2.2% 比例兜底）；
   - 出现「再看 X 秒可得奖励」→ 点「继续观看」，补足 X 秒后再退；
   - 出现「温馨提示」→ 点「坚持退出」；
   - 落在广告落地页 → 返回，返回无效则点「不感兴趣/跳过」，再无效强杀重启；
   - 广告计数卡死（25s 无变化）→ 返回；60s 无变化 → 强杀重启。
5. **校验**：回首页读 `UIPCDurationHourTxt/MinuteTxt/SecondTxt` 与 `UIStateTitle`，
   时长增加或阶段进度变化才算成功。
6. **容错**：连续 3 次无收益 → 停；每次操作间隔随机 2~8 秒，避免高频请求触发风控/冷却。

---

## 五、文件结构

```
项目16脚本广告/
├─ 一键启动.bat          ★ 日常用这个：起模拟器 → 装 APK → 开无障碍 → 开始自动看广告
├─ 查看日志.bat          实时查看 App 运行日志
├─ apk/
│  ├─ waixz-farm.apk     已签名安装包（无障碍服务版，跑在模拟器里）
│  ├─ src/               AdsService.java（状态机）、MainActivity.java、Farm.java
│  ├─ res/               UI 资源
│  ├─ build.ps1          无 Gradle 构建脚本（Windows：aapt2 → javac → d8 → 签名）
│  ├─ build.sh           同上，Linux/macOS/Git Bash 版（GitHub Actions 也用它）
│  └─ debug.keystore     签名证书（保持一致，重装不用卸载）
├─ waixingzai_ads.py     主程序（状态机 + 主循环）
├─ adbkit.py             ADB / uiautomator dump 封装，按 text、resource-id、bounds 查找节点
├─ config.json           设备序列号、adb 路径
├─ 运行.bat              双击运行（默认 3 个广告）
├─ logs/                 每次运行一个日志，含每次的时长增量与阶段变化
└─ shots/                调试时抓的界面截图 / UI 层级 XML
```

---

## 六、排查

| 现象 | 处理 |
| --- | --- |
| `无法连接设备` | 模拟器没开，或端口不对；`adb connect 127.0.0.1:7555` 手动试 |
| 一直「广告加载失败，点击重试」 | 广告冷却/无填充，等 10~30 分钟；或换个时段 |
| 进度涨了但时长没涨 | 阶段切换属正常；日志里会打印各阶段状态 |
| 老是卡在落地页 | 广告主投放的下载类素材，脚本会自动强杀重启，下一轮换广告素材 |
| 时长不动、阶段也不动 | 可能被判定无效观看，调大 `--hold`（如 65） |
| 想验证点击位置 | `python waixingzai_ads.py --dry-run` 会打印所有节点和 bounds |
| APK 版不动了 | 模拟器里打开「外星仔自动看广告」看日志；无障碍被系统关掉的话重跑 `一键启动.bat` |
| APK 版提示「无障碍：未开启」 | 设置 → 无障碍 → 已下载的服务 → 打开「外星仔自动看广告」，或重跑 `一键启动.bat` |
| `INSTALL_FAILED_UPDATE_INCOMPATIBLE` | 签名变了：先 `adb uninstall com.waixz.farm` 再装（时长在服务器，不丢） |

---

## 七、注意

- 这是自动化操作，违反 App 用户协议的话可能被封号/清零时长，风险自负。
- 广告是内容方的收入来源，请勿高强度刷量；脚本本身已做了随机间隔与失败即停。
- 分辨率不同不需要改代码：点击位置全部来自 UI 层级节点。

---

## 八、仓库与版本更新

仓库结构按「源码 + 文档 + 已构建 APK」维护，方便换电脑/重装后直接下载安装。

```
apk/debug.keystore   不入库（.gitignore），只留在这台机器上
apk/waixz-farm.apk   入库，配合 GitHub Release 作为更新包
logs/ shots/ apk/out/  运行产物，不入库
```

### 发一个新版本

**方式 A：让 GitHub 自动构建（推荐，什么都不用装）**

```powershell
git add -A
git commit -m "v1.0.1: 修复 xxx"
git tag v1.0.1
git push origin main --tags      # 推 tag 就会触发 Actions
```

`.github/workflows/build-apk.yml` 会自动：装 JDK17 + Android SDK → 用 `apk/build.sh` 构建 →
用仓库 Secret `ANDROID_KEYSTORE_BASE64` 里的证书签名 → 把 `waixz-farm.apk` 挂到对应 Release。

- 版本号不用改：`v1.0.1` → `versionName=1.0.1`、`versionCode=10001`，由 tag 自动换算。
- 也可以在 Actions 页面手动 `Run workflow`，只产出构建产物（artifact），不发 Release。
- 换了签名证书要同步更新 Secret：

```powershell
$b64 = [Convert]::ToBase64String([IO.File]::ReadAllBytes("apk\debug.keystore"))
gh secret set ANDROID_KEYSTORE_BASE64 --body $b64
```

**方式 B：本地构建（需要 Windows + 便携工具链）**

```powershell
# 1. 改版本号：apk/AndroidManifest.xml 的 versionCode/versionName
#    以及 apk/build.ps1 里 aapt2 link 的 --version-code / --version-name
# 2. 重新构建
cd apk
powershell -NoProfile -ExecutionPolicy Bypass -File .\build.ps1
cd ..

# 3. 提交 + 打 tag + 发 Release（把 APK 作为附件上传）
git add -A
git commit -m "v1.0.1: 修复 xxx"
git tag v1.0.1
git push origin main --tags
gh release create v1.0.1 apk/waixz-farm.apk --title "v1.0.1" --notes "更新说明"
```

> macOS / Linux / Git Bash 上等价于 `build.ps1` 的是 `apk/build.sh`，用法：
> `ANDROID_SDK_ROOT=/path/to/sdk KEYSTORE=apk/debug.keystore bash apk/build.sh`

### 换台电脑怎么继续用

1. `git clone` 仓库，双击 `一键启动.bat`；
2. 如果要自己重新构建 APK，需要补上便携工具链（见 `apk/build.ps1` 的 `-SdkRoot`），
   并且注意：**新机器上没有 `apk/debug.keystore` 时，构建出来的签名不同**，
   覆盖安装前要先 `adb uninstall com.waixz.farm`（时长在服务器上，不会丢）。
   想彻底避免这一步，就把 `apk/debug.keystore` 自己私下备份一份。
