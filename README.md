# 外星仔加速器 · 自动看广告领时长

通过 ADB 驱动 MuMu 模拟器里的「外星仔加速器」（`com.etalien.booster`），自动点「看广告 领时长」，
等广告满足最短观看时长后退出，回首页校验时长是否到账，循环执行。

**纯 Python + adb，无需 Appium / uiautomator2 / 模拟器 root。**

> 开源地址：https://github.com/xinyuan-ai-China/waixz-ad-auto ｜ MIT License
> 直接下载安装包：https://github.com/xinyuan-ai-China/waixz-ad-auto/releases/latest

---

## 零、一键启动（只用一个 bat，其余都在 APK 里）

自动化逻辑全部打包在安卓 App `外星仔自动看广告`（包名 `com.waixz.farm`）里：
点广告、跳过、领奖、退避重试、**无障碍断线自愈**、跨天续跑，都在 App 内部完成，
不再依赖电脑上跑守护进程。

**用法：双击桌面的「外星仔」**（或项目里的 `外星仔工具.bat`），选 `1` 启动。
它会自动完成：起模拟器 → 装最新版 → 授权 → 开无障碍 → 开始看广告。

> `外星仔工具.bat` 会**自动查找 MuMu / adb**（C~J 盘常见安装位置 → 注册表 → PATH），
> MuMu 装在哪个盘都行，不再要求 `E:\MuMu`；装在冷门位置时设环境变量 `WAIXZ_ADB` 指向
> `adb.exe` 即可。

菜单里还有：

| 选项 | 作用 |
| --- | --- |
| `1` 启动 | 装最新版 + 自动授权 + 开始看广告 |
| `2` 停止 | 停止脚本；重启电脑/模拟器也不会自己跑 |
| `3` 查看状态和日志 | 版本、实时状态、无障碍绑定、最近日志 |
| `4` 重启模拟器 | 重启后 App 内置守护会自动接回去继续跑 |

也支持命令行：`外星仔工具.bat start|stop|status|reboot`。

### 为什么现在不需要电脑端守护了

以前模拟器重启后，系统不会真的把无障碍绑上（设置里勾着也没用），只能靠电脑用 adb 修。
现在 App 通过一次性授权拿到 `WRITE_SECURE_SETTINGS`（`外星仔工具.bat` 会自动执行
`pm grant`），由 App 内置的 `GuardService` 每 15 秒自检：

- 无障碍没连上 → 自己把设置「先关掉、清空、再写回」重新绑定（只重复写同值不会触发绑定）；
- 前台常驻通知 → 进程不会被系统冻结/回收；
- 开机 / 更新后由 `BootReceiver` 自动拉起。

实测：故意把无障碍关掉后，**约 30 秒自动接回**并继续领奖，全程没有电脑参与。
### 为什么以前必须有人盯着（v1.0.2 及以前）

| 问题 | 根因 | v1.0.3 的修法 |
| --- | --- | --- |
| 跑一会儿就彻底停住，界面显示「已停止」 | App 用 `startService` 启动无障碍服务，界面一关，系统就以 **app idle** 为由把服务停掉，无障碍连接跟着断；进程还会被系统冻结 | 改成 **前台服务 + 常驻通知**，进程不再是后台可回收状态；主界面用静态引用控制，不再 `startService` |
| 无障碍断了以后再也不恢复 | `onUnbind` 里把 `running` 清成了 false，重启后也不会自动继续 | 不再清状态；重连后按持久化的状态自动继续 |
| 模拟器重启后脚本不动 | 开机后系统没把无障碍真正绑定，只写设置没用 | 守护进程检测「是否真的绑定」，没绑定就走 强制停止 → 重设 → 拉起 的序列 |
| 各种卡死只能人工发现 | 没有外部监督 | v1.0.3 加了电脑端 `watchdog.py`；v1.1.x 起改为 **App 内置 `GuardService`**，不再需要电脑 |

### 无人值守能做到什么程度

- 广告无填充（「广告加载失败，点击重试」）：指数退避 1/2/4/8/10 分钟重试，不会一秒点一次；
- 卡在广告页 / 落地页 / 外部 App：按返回、回桌面、重新拉起，单条广告超过 6 分钟放弃重来；
- 20 分钟没有任何进展：自动回桌面重新拉起外星仔；
- 无障碍断线 / 模拟器重启：App 内置守护 30 秒内自动重新绑定；
- 全天广告刷完之后：挂起等待，第二天 00:02 自动继续，不需要再点一次。

> 只需要双击一次「外星仔」选启动。之后电脑和模拟器保持开着即可。
> 注意：MuMu 的固件会拦截第三方 App 的开机自启，所以**模拟器重启后**要在「外星仔」里点一次 `1`；
> 平时（不重启）断线、卡住都会自动恢复。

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
3. 如果端口不是 7555，改 `config.json` 的 `serial`。`adb_path` 留空即可：
   脚本和 `外星仔工具.bat` 会自动在 C~J 盘常见 MuMu 安装位置 / 注册表 / PATH 里找
   `adb.exe`，**不再要求装在 E 盘**；确实装在冷门位置时再填完整路径：

```json
{
  "serial": "127.0.0.1:7555",
  "adb_path": ""
}
```

> 也可以设环境变量 `WAIXZ_ADB` 指向 adb.exe，优先级最高。

自检（用自动识别的 adb，或 PATH 里的 adb）：

```bash
adb connect 127.0.0.1:7555
adb devices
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

也可以直接用 `python waixingzai_ads.py` 运行（默认刷 3 个）。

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
├─ 外星仔工具.bat        ★ 唯一的入口：启动 / 停止 / 状态 / 重启模拟器
├─ apk/
│  ├─ waixz-farm.apk     已签名安装包（含内置守护 GuardService）
│  ├─ src/               AdsService（状态机）、GuardService（自愈守护）、MainActivity、BootReceiver、Farm
│  ├─ res/               UI 资源
│  ├─ build.ps1          无 Gradle 构建脚本（Windows：aapt2 → javac → d8 → 签名）
│  ├─ build.sh           同上，Linux/macOS/Git Bash 版（GitHub Actions 也用它）
│  └─ debug.keystore     签名证书（保持一致，重装不用卸载）
├─ waixingzai_ads.py     桌面 Python 备用主程序（不使用 APK 时的替代方案）
├─ adbkit.py             ADB / uiautomator dump 封装
├─ config.json           设备序列号、adb 路径
├─ logs/                 运行日志
└─ shots/                调试截图 / UI 层级 XML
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
| APK 版不动了 | 双击「外星仔」选 `3` 看状态和日志；只要 `phase` 在变就说明在正常工作 |
| 显示「广告加载失败」 | 广告源没填充，App 会自动退避重试，等着即可 |
| 无障碍显示未绑定 | App 内置守护会在 30 秒内自己重新绑定；仍不行就选 `1` 重新启动 |
| 重启电脑后没自动跑 | 本来就不会自动跑；双击「外星仔」选 `1` 即可 |
| 脚本提示「无障碍：未开启」 | App 内置守护会在 30 秒内自动重新绑定 |
| 电脑重启后没自动跑 | 双击「外星仔」选 `1` 即可 |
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

1. `git clone` 仓库，双击 `外星仔工具.bat` 选 `1`；
2. 如果要自己重新构建 APK，需要补上便携工具链（见 `apk/build.ps1` 的 `-SdkRoot`），
   并且注意：**新机器上没有 `apk/debug.keystore` 时，构建出来的签名不同**，
   覆盖安装前要先 `adb uninstall com.waixz.farm`（时长在服务器上，不会丢）。
   想彻底避免这一步，就把 `apk/debug.keystore` 自己私下备份一份。
