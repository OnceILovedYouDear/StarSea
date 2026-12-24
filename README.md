# StarSea（岛中继 IslandRelay）

[![CI](https://github.com/OnceILovedYouDear/StarSea/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/OnceILovedYouDear/StarSea/actions/workflows/ci.yml)

把微信 / QQ 通知接管到星河岛（AstraFlow / `com.astraflow.tool`）上，在岛上内联回复；通过 LSPosed 模块把 SystemUI 侧的通知回复通道直接接回 QQ 内核，绕开 ColorOS 后台冻结。

- 包名：`com.islandrelay`
- 当前版本：**v2.26**（versionCode 29）
- 依赖环境：Android 15+ / ColorOS（ColorOS 专有优化）/ KernelSU + LSPosed 2.2.2
- 不申请 `INTERNET` 权限（应用进程不联网）

## 功能特性

- **通知接管**：通过 `NotificationListenerService` 捕获微信 / QQ 通知，投递为星河岛卡片，支持岛上内联回复。
- **SystemUI 通知补丁**：在 `com.android.systemui` 进程内 hook `StatusBarNotification.getNotification()`，为无 `RemoteInput` 的 IM 通知补上回复 action，并补全消息形态标记（`category=message`、`shortcutId`），让星流渲染内联输入行而不是浮窗回复。
- **回复直达 QQ**：岛上回复广播改由 SystemUI 动态接收，SystemUI 通过 `127.0.0.1:47721` 本地回环 Socket 直连 QQ 进程内 `CommandServer`（QQ 内核 `IKernelMsgService.sendMsg`），解决 ColorOS Hans 冻结 `com.islandrelay` 导致 `REPLY_RESULT` 广播被 `DEFER_BY_OPLUS` 无限期挂起的问题；非 QQ 包自动回落原应用链路。
- **会话精确解析**：回复前向 QQ 内核查最近会话，优先按通知 `PendingIntent` extras 的 `key_peerUin` / `key_peerId` 精确锁定，重名会话不串人；新消息缓存未刷新时可直接用 `key_peerId` / `uin→uid` 兜底。
- **保活与防弹前台**：root 看门狗（`/data/adb/service.d/01-islandrelay-watchdog.sh`）维持本应用与星流进程；星流被清理时通过 `PushSessionProvider` 无界面拉起并立即压回后台，不留最近任务卡片、不抢占前台。
- **环境隐藏（EnvSpoof）**：在 QQ 进程内对抗 Root / LSPosed / KernelSU / Magisk / Frida / 模拟器 / 自动化框架等环境检测（系统属性、路径、包列表、`getPackageInfo/ApplicationInfo/Uid` 按名直查、Settings、`Runtime.exec` / `ProcessBuilder`、Turing maps 清洗等）；QQ 启动包加载第一步即安装，覆盖 MAIN / MSF / ilink 等进程。
- **UI**：StarSea 引导页（果冻玻璃卡片、全屏沉浸无白边、Root 权限检测、风险须知、重启作用域、自检）、自定义图标。

## 链路架构

```
① 岛卡链路
微信/QQ 通知
  ↓ NMS 系统投递（NotificationListenerService）
RelayListener（实时回调 + 20s sweep 补漏）
  ↓ IslandContent（排重 / 上限 3 / 淘汰最旧）
AstraIsland SDK 0.1.3（PUBLISH_ACTIVITY）
  ↓ 星河岛卡片（星流渲染，内联回复行）
IslandCallback.onReply(id, text) → ReplySender

② SystemUI 通知补丁链路（scope: com.android.systemui）
微信/QQ 通知
  ↓ StatusBarNotification.getNotification() hook（libxposed api 102）
IslandRelayModule：补 RemoteInput action + 消息形态标记
  ↓ PendingIntent 指向 com.islandrelay.action.REPLY_RESULT
  ↓ 广播目标：com.android.systemui 动态接收器
SystemUI 直接 Socket 127.0.0.1:47721 → QQ 进程内 CommandServer
  ↓ IKernelMsgService.sendMsg（sendDirect / send）
QQ 发出消息；失败时转发回 com.islandrelay.ReplyResultReceiver 走原链路

③ QQ 发送内核（scope: com.tencent.mobileqq）
QQEntry.boot → CommandServer（127.0.0.1:47721）
  ├─ PING / TOP / REQ（debug 包另有 SNAP / SVC / SENDSIGS 等探针，release 包不含探针类）
  ├─ NotifIntentStore：hook PendingIntent 抓取 key_peerUin / key_peerId
  └─ Sender / RecentProbe：按通知标题、正文、peerUid 解析会话并发送
```

## 目录结构

| 路径 | 职责 |
|---|---|
| `app/src/main/java/com/islandrelay/RelayListener.java` | NLS，通知捕获与周期 sweep |
| `IslandContent.java` | 排重、并发上限、回复目标解析与提交 |
| `IslandBridge.java` | 星河岛 SDK 投递与卡片构建 |
| `IslandTheme.java` / `IslandGeometry.java` | 读取星流配色与岛几何 |
| `ReplySender.java` / `ReplyKeys.java` | 回复投递分级与跨进程常量 |
| `ReplyResultReceiver.java` | 接收回复结果广播 |
| `xposed/IslandRelayModule.java` | libxposed 102 入口：SystemUI 通知补丁、回复广播直连、QQ notify/EnvSpoof 挂载 |
| `qqsend/*` | QQ 进程内发送通道（CommandServer / Sender / RecentProbe / NotifIntentStore / EnvSpoof 支撑） |
| `EnvSpoof.java` | QQ 进程环境伪装与风控隐藏 |
| `KeepAlive.java` / `SetupActivity.java` | 前台保活、引导页、自检与重启作用域 |
| `RootUi.java` / `ReplyPanelActivity.java` / `SelfTest*.java` | Root 辅助、备用面板、自检 |
| `gradlew` / `gradlew.bat` / `gradle/wrapper/` | Gradle 8.11.1 wrapper（本地与 CI 统一构建入口） |
| `.github/workflows/ci.yml` | GitHub Actions CI（单测 + Lint，Node 24 actions） |

## 构建

要求：**JDK 17+**、**Android SDK**（Platform 35 / Build-Tools 35.0.0 / Platform-Tools）。Gradle 8.11.1 由仓库自带 wrapper 自动下载（首次运行需联网）。

```bash
export ANDROID_HOME=/path/to/Android/Sdk
export JAVA_HOME=/path/to/jdk-17

# 首次或缺少 SDK 组件时安装（sdkmanager 需在 PATH 中）
sdkmanager --install "platform-tools" "platforms;android-35" "build-tools;35.0.0"

# 单测 + Lint
./gradlew :app:testDebugUnitTest :app:lintDebug

# Release APK（输出：app/build/outputs/apk/release/app-release.apk）
./gradlew :app:assembleRelease
```

说明：项目使用 Gradle Kotlin DSL（AGP 8.9.3 / Gradle 8.11.1），依赖已放在 `app/libs/`：

| 文件 | 用途 |
|---|---|
| `astraisland-sdk-0.1.3.aar` | AstraIsland SDK，打进 APK |
| `libxposed-api-102.jar` | libxposed API（compileOnly） |
| `libxposed-interface-102.jar` | libxposed service 接口 |

Release 包开启 R8 混淆与资源压缩，v2.18 产物 612,550 B（约 598 KiB，SHA-256 `6b98c8b5490cde136608a403db22c2cd11dbfc8d084789b85e27bdbeeae9cc8d`）；默认使用 debug 签名便于覆盖安装。

## 持续集成（CI）

工作流：[`.github/workflows/ci.yml`](.github/workflows/ci.yml)，`push` 到 `main` 或 Pull Request 触发，运行于 `ubuntu-latest`：

| 步骤 | 配置 |
|---|---|
| Checkout | `actions/checkout@v7`（Node 24） |
| JDK | `actions/setup-java@v6`（Node 24），Temurin 17 |
| Android SDK | `android-actions/setup-android@v4`（Node 24），`packages: 'platform-tools'`；随后独立一步 `sdkmanager --install "platforms;android-35" "build-tools;35.0.0"` |
| 单元测试 | `bash ./gradlew :app:testDebugUnitTest --no-daemon --stacktrace` |
| Lint | `bash ./gradlew :app:lintDebug --no-daemon --stacktrace` |

注意点：

- **不要请求旧版 `tools` 包**：`android-actions/setup-android@v3` 默认 `packages: tools platform-tools`，新版 Android SDK 仓库已移除旧的 `tools` 包，会在 SDK 设置阶段报 `Warning: Failed to find package 'tools'` 并 `sdkmanager` 退出码 1（v2.16–v2.18 连续三次 CI 失败均因此；之后已固定为 `@v4` + 显式安装 Platform 35 / Build-Tools 35.0.0）。
- 仓库已提交 Gradle wrapper（`gradlew` 索引权限 100755、`gradlew.bat`、`gradle/wrapper/gradle-wrapper.jar`、`gradle/wrapper/gradle-wrapper.properties`），CI 首次运行自动下载 Gradle 8.11.1；用 `bash ./gradlew` 调用，不依赖 checkout 后的文件可执行位。
- 2026-12-24 验证：run [51487852097](https://github.com/OnceILovedYouDear/StarSea/actions/runs/51487852097)（commit `38565a9`，修复 SDK 安装 + 补 wrapper）与 run [51488940923](https://github.com/OnceILovedYouDear/StarSea/actions/runs/51488940923)（commit `ca2b3f5`，升级 actions 到 Node 24 主版本）均为 **success**；最新 run 2m38s，`Unit tests` / `Lint` 全过，日志中 `Node.js 20 is deprecated` 警告 **0 次**。

## 安装与启用

1. 安装 APK 并打开 StarSea 引导页，按提示授予通知使用权、后台权限。
2. 在 LSPosed 管理器中启用「StarSea（com.islandrelay）」，作用域勾选：
   - `com.android.systemui`
   - `com.tencent.mobileqq`
3. 重启 SystemUI（或在应用内点击「重启作用域」），等待 QQ 内核 47721 端口恢复。
4. **重装 APK 后** `/data/app/...` 路径会变化，需更新 `/data/adb/lspd/config/modules_config.db` 中的 `apk_path`（或在 LSPosed 管理器中重新勾选模块），否则 LSPosed 不会加载。

LSPosed 数据库手动更新示例（root）：

```bash
adb pull /data/adb/lspd/config/modules_config.db /tmp/mc.db
python3 - <<'PY'
import sqlite3, sys
new_apk = sys.argv[1]
c = sqlite3.connect('/tmp/mc.db'); cur = c.cursor()
cur.execute("update modules set apk_path=? where module_pkg_name='com.islandrelay'", (new_apk,))
c.commit()
PY
adb push /tmp/mc.db /data/local/tmp/mc.db
adb shell su -c 'cp /data/local/tmp/mc.db /data/adb/lspd/config/modules_config.db'
adb shell su -c 'rm -f /data/adb/lspd/config/modules_config.db-wal /data/adb/lspd/config/modules_config.db-shm'
adb shell su -c 'killall com.android.systemui'
```

## 自检与排障

```bash
# 补丁是否在 SystemUI 生效
adb shell "logcat -d --pid=$(adb shell pidof com.android.systemui | tr -d '\r')" | grep IslandRelay
# 期望：IslandRelay: patched com.tencent.mobileqq/<id> actions 0 -> 1

# QQ 内核通道是否在线
adb shell "su -c 'printf \"PING\n\" | timeout 5 nc -w 3 127.0.0.1 47721'"
# 期望：OK pong

# 回复直连是否成功
adb shell "logcat -d | grep -a 'sysui direct'"
# 期望：sysui direct: REQ resp=OK <msgId> / sysui direct reply handled ok=true
```

常见问题：

- **回复不到 QQ**：确认 SystemUI 的 `sysui send receiver registered` 日志存在；QQ 内核 47721 端口在线；若此前被 ColorOS Hans 冻结，确认看门狗在运行且脚本内 `QQ_UID` / `ASTRA_UID` 是真实 app UID（v2.17 起 `SetupActivity` 用 PackageManager 解析并重写脚本，旧脚本的 0/999 会让解冻失效）。ColorOS Hans 会在 QQ 切后台约 25–42s 后冻结 uid 10375（约 18s 窗口）：窗口内原始 PING/REQ 可能超时，SystemUI 直连最长等 8s，若在 8s 内解冻仍会成功（v2.18 实测 5.7s 返回 OK）；超过 8s 则由 app 侧 `QqSocketSender.send` 写 `wake_qq` 让看门狗解冻 cgroup 并重试；仍失败时把 QQ 切到前台重试。
- **星流被清理后无法拉起**：确认 `/data/adb/service.d/01-islandrelay-watchdog.sh` 存在且有执行权限。
- **通知无内联输入行**：确认 LSPosed 作用域包含 `com.android.systemui` 且模块已加载。

## 版本历史

### v2.18（2026-12-24 · 隐藏包直查异常模式修复 + 单模块 7 分钟/6 分钟对比）
- **关键修复（v2.17 隐藏包直查实际未生效）**：`hookPackageLookups` 在 hook 回调里抛 `NameNotFoundException`，但 libxposed 默认 `ExceptionMode.DEFAULT` 落到 `PROTECTIVE`——框架捕获并向 LSPosed 日志打印 `Exception in hooker`，然后**继续执行原方法**，调用方拿到的仍是"包已安装"。v2.17 单独运行 7 分钟实测 126 次 `Exception in hooker`（全是 QQ `Dtc.checkAppInstalled` 在查 kernelsu/magisk/shizuku 等隐藏包）。v2.18 对这批 hook 显式设置 `.setExceptionMode(ExceptionMode.PASSTHROUGH)`，标准异常原样传给调用方；单独运行 6 分钟实测 `Exception in hooker=0`、`EnvSpoof installed hooks=69`、Turing Map `changed=10`，PING/REQ 正常。
- **单模块启用对比（设备 192.168.1.70）**：**仅 QTool 启用 7 分钟**（StarSea 禁用）→ modules log 中 StarSea 0 行，QTool 36 组 hook 安装在 main/MSF/ilink/video，Turing Map 仅 1 次清洗（3 项），`[ActionPerf]` 23 行，`CustomDevice` 0 次；**仅 StarSea 启用 6 分钟**（QTool 禁用）→ QTool 0 行，StarSea 69 组 hook 安装在 main/MSF/video，Turing Map 1 次清洗（changed=10），`Exception in hooker=0`，全时段 PING/REQ 正常（除 ColorOS Hans 冻结窗口内原始短超时探针，见下）。两轮均无强制下线/封号/风控日志，仅正常 `WtloginInitTask` 启动日志。
- **不复制 QTool 假机型指纹**：QTool 配置里 `custom_device` 原始值为 2（同为开关的 `env_spoof` 为 1=开启），7 分钟仅 QTool 运行期间 `CustomDevice` 日志/ActionPerf 均为 0，说明该功能当前未启用也不参与其防检测；其保存值 `manufacturer=realme / device=RE5C4FL1 / model=iPhone 19 Pro Max` 与真实设备 `realme / RMX3800 / RE5C4FL1 / qcom SM8650 / fingerprint=realme/RMX3800/RE5C4FL1:17/...` 矛盾，且不存在 "iPhone 19 Pro Max"；复制半套假机型反而制造可检测不一致与陌生设备登录风险。StarSea 保持真实 Build，不修改设备指纹。
- **后台冻结实测补充**：ColorOS Hans 在 QQ 切后台约 25–42s 后冻结 uid 10375（`freeze uid: 10375`），冻结窗口约 18s；期间原始 5s PING / 7s REQ 超时，但 SystemUI 直连 REQ 等待到 5.7s 时 QQ 解冻并返回 `OK`，`sysui direct reply handled ok=true`。说明 8s socket 超时在本次窗口内可兜住；若冻结超过 8s 会走 app fallback + `wake_qq` 解冻重试。
- **工程验证**：7 项单测全过、`lintDebug` 0 errors / 50 warnings；APK 612,550 B。
- **工程化 / CI**：补齐 Gradle 8.11.1 wrapper（`gradlew` / `gradlew.bat` / `gradle/wrapper/`）；修 CI 的 `setup-android` 默认 `tools` 包失效问题并显式安装 `platforms;android-35` 与 `build-tools;35.0.0`；三个 action 升级到 Node 24 主版本（`checkout@v7` / `setup-java@v6` / `setup-android@v4`）。CI run [51488940923](https://github.com/OnceILovedYouDear/StarSea/actions/runs/51488940923)（commit `ca2b3f5`）全步骤 success，`Node.js 20 is deprecated` 警告 0 次。

### v2.17（2026-12-24 · 端口同步根因修复 + 防检测补强 + 工程化收尾）
- **端口同步失效真正根因（mount namespace）**：app 运行在 zygote 分配的私有 mount namespace；普通 `su -c` 仍留在 app 挂载视图，对 QQ/systemui 私有目录写入只落在副本（KernelSU sulog 显示 `mv` retval=0，但全局 inode/mtime 不变）。`ChannelAuth` / `QqSocketSender` / `SetupActivity` 改为 `su -M -c`（KernelSU/Magisk `--mount-master`）进入全局 mount namespace；`KeepAlive` 通道同步移到单线程后台，`QqSocketSender.init` 异步 push，主线程不再卡在 `Process.waitFor`。
- **看门狗 UID 修复**：`SetupActivity.detectUid` 改用 `PackageManager.getPackageUid`，修复脚本写成 `QQ_UID=0` / `ASTRA_UID=999` 导致 cgroup 解冻对 QQ/星流无效；删除硬编码 10375 兜底；`execRoot` 加 `-M` 与 8s 超时。
- **EnvSpoof 防检测补强（对照 QTool 0.5.2 字节码）**：修正 Turing Map 覆盖表 `251 → "0"`（旧版误写 1；250/257/269/293 为 1，其余为 0）；maps 清洗标记新增 qtool / libxposed / EdXposed / DexKit 等；新增按包名直查隐藏（`getPackageInfo/getApplicationInfo/getPackageUid/getPackageGids` 对隐藏包抛 `NameNotFoundException`；该功能在 v2.17 因默认 PROTECTIVE 异常模式被框架吞掉未生效，v2.18 改为 PASSTHROUGH 修复）；EnvSpoof 提前到 QQ 包加载第一步安装。
- **工程化**：`Dumper` / `ContactProbe` / `SendProbe` 与新增 `DebugOps` 移入 `src/debug`，release 包不再包含探针类（`CommandServer` 通过反射仅在 `BuildConfig.DEBUG` 调用）；`lint { abortOnError = true }`（0 errors / 50 warnings）；单测 7 项全过（`ReplyKeysTest` 4 + `IslandContentPureTest` 3）；README 安全模型措辞与 v2.13 实现对齐。
- **设备实测（2026-12-24，192.168.1.70:41943）**：端口同步文件每 20s 刷新（mtime/inode 变化、属主/权限正确）；看门狗重写为 `QQ_UID=10375`/`ASTRA_UID=10365`；EnvSpoof `hooks=69` 在 main/MSF/ilink/video/tool 全进程安装，Turing Map hook 实测 `changed=10`（早于 QTool 的 36 hooks）；鉴权、release 调试指令剥离、SystemUI 直连回复、错端口自动回退 47721 均通过。

### v2.13 – v2.16（2026-12-24 · 安全审查整改）
- **SystemUI 接收器 Token 缓存失步修复**：`onReceive` 校验失败时按 ≥1s 节流重读 `.islandrelay_channel` 重试；`goAsync()` + `finally finish()` 延长广播生命周期，避免后台线程被降优先级/挂起。
- **QQ 回环服务加固**：`BuildConfig.DEBUG=false` 时剥离 SVC/KERNEL/RECENT/FRIENDS/PISTORE/TRYP 等调试自省指令，生产包仅保留 PING/TOP/REQ；鉴权阶段 SO_TIMEOUT 2s、会话 5s；4 线程 + 8 队列有界线程池，满则直接关闭 Socket。
- **ChannelAuth 加固**：删除硬编码 UID 兜底（解析失败直接中止写入）；临时文件 + `mv -f` 原子替换；root 子进程 5s 超时 `destroyForcibly`；`manifest <queries>` 补 QQ/systemui 包可见性。
- **ReplyResultReceiver**：修正注释，统一强制 auth_token，getSentFromUid 降级为审计信号。
- **EnvSpoof 性能**：File/SystemProperties/包列表 Hook 加前缀快速短路与 HashSet；Turing 与 `enqueueNotificationInternal` 改动态特征匹配并记录降级日志。
- **工程化**：`Secure.equals` 统一恒定时间比较（JDK `MessageDigest.isEqual`）；JUnit 单元测试 4 项通过；`.github/workflows/ci.yml`。
- **功能修复**：`QQEntry` 只允许 QQ 主进程启动 CommandServer（修复 `com.tencent.ilink.ServiceProcess` 抢占端口导致 `no QQAppInterface`）；systemui 端口连接失败时自动回退遍历 47721~47724。

### v2.12（2026-12-24）
- **systemui 动态接收器补上 auth_token 校验**：`REPLY_RESULT` / `SYSUI_SEND` 接收器注册为 EXPORTED，第三方应用可直接发广播借 systemui 的 token 代发 QQ 消息；现要求广播必须携带 `auth_token`（只有本应用与 systemui 私有文件持有），否则丢弃并记 `sysui receiver reject`。
- 应用侧三处 `REPLY_RESULT` 生产者（`ReplyProbe` / `KeepAlive` / `SelfTest`）统一附带 auth_token。
- 设备端实测：无 token 广播被拒、带 token 广播 `sysui direct: REQ resp=OK <msgId>` → `sysui direct reply handled ok=true`；`CommandServer` 侧未认证/错 token 均 `ERR unauthorized`，正确 token 返回 `OK authed` + `OK pong`。
- 运维教训：更新 LSPosed `modules_config.db` 前必须先停 `lspd` 并删除 WAL，否则运行中的 daemon 持旧 fd 会触发 `SQLiteDiskIOException` 崩溃；崩溃后需软重启 zygote（`setprop ctl.restart zygote`）重建 Zygisk bridge。

### v2.11（2026-12-24）
- 修复通道文件属主计算：改用 `PackageManager.getPackageUid()` 取真实 uid（此前 `dumpsys` 解析到系统用户 999 导致 chown 错误，token 文件停在 root 下 QQ 读不到）。
- 新增 systemui 私有通道文件 `/data/user_de/0/com.android.systemui/files/.islandrelay_channel`（token + 实际端口，属主 systemui 600），systemui 每次连接前重读，摆脱不可用的 `getSentFromUid` 广播路径。
- systemui 去掉了 token 广播接收，减少攻击面。
- 致谢：本版加固针对公开后收到的安全审查意见（本地 Socket 无鉴权 / 端口抢占 / 导出组件保护 / 日志脱敏）。

### v2.9（2026-12-24）
- 安全加固：本地回环通道加入 token 鉴权（AUTH 首行，未认证拒绝）、端口顺延+私有端口文件防抢占、对端回环校验。
- 导出组件保护：`ReplyResultReceiver` 校验 auth_token / 发送方 uid；`XposedProvider` 限定调用方 uid。
- 日志脱敏：正文/回复文本/会话名只记长度与 ID；token 下发 systemui 校验发送方，看门狗周期重申。
- 修复：`SetupActivity` 端口探测兼容顺延端口；token 属主取 QQ 实际 UID。

### v2.8（2026-12-23）
- SystemUI 直连 QQ 内核回复通道：广播目标改为 `com.systemui` 动态接收器，使用 Java Socket 连接 `127.0.0.1:47721`，后台线程执行，无 postedAt 时跳过 TOP 轮询直接走 `REQ`（107ms 返回 `OK`）。非 QQ 包或失败时转发回 app 原链路。
- 星流保活改为无界面拉起（provider + HOME 压回 + 清最近任务），解决后台清理后弹前台问题。
- 回复解析新增 `key_peerId` 直锁与 `uin→uid` 兜底，修复新消息 `ERR no-match`。
- EnvSpoof 隐藏范围扩展（属性 `native_get`、22 条 root/框架路径与目录枚举过滤、20 个框架/自动化包、Settings `getLong`/`getString`、`ProcessBuilder.start`、Turing maps 新标记、`waitingForDebugger`）。

### v2.3 – v2.7
- v2.3：看门狗动态读取 UID 并重启，修复重装后解冻失效；新增 `cmd activity unfreeze --sticky`；新增星流进程保活与 `restartScope` 补拉星流。
- v2.4–v2.7：UI 改版（白色主题 / 果冻玻璃卡片 / 全屏沉浸 / 图标）、`EnvSpoof` 初版移植、回复解析与 SystemUI 通道迭代。

## 安全模型与已知限制

本项目需要 root + LSPosed 并 hook SystemUI/QQ，**实际权限远高于普通联网应用**。请仅在极客副机自用，不要装在主力机或登录主号。v2.9 起做了如下加固：

- **本地回环通道鉴权（127.0.0.1:47721）**：每条连接第一行必须 `AUTH\t<token>`，token 为 32 字节随机数，由 app 私有存储生成、经 root 写入 QQ 私有目录（仅 QQ uid 可读，其他普通 App 读不到）。未认证连接直接拒绝，普通 App 无法读最近会话、拉好友列表或代发消息。
- **端口抢占防护**：QQ 侧把实际监听端口写入私有文件 `.islandrelay_port`（47721 被占用时自动顺延 47722~47724），客户端优先读该文件；同时校验对端为本机回环。
- **导出组件保护**：`ReplyResultReceiver` 强制校验 `auth_token`（v2.13 起 `getSentFromUid` 仅作附加审计信号，不再作为放行条件）；`XposedProvider.call` 仅接受 uid 0 / 1000 / 本应用。给 systemui 的 token/端口走 systemui 私有通道文件（root 经全局 mount namespace 写入，仅 systemui 可读），不再用广播分发 token。
- **日志脱敏**：消息正文、回复文本、会话名只记长度/ID，不再落明文到 logcat。

仍需注意的风险与限制：

- 非 QQ 通知（微信、短信等）仍依赖原应用链路，SystemUI 直连仅覆盖 QQ。
- 依赖 ColorOS 的 `cmd activity unfreeze` 与 Hans 行为特征，其他 ROM 可能表现不同。
- 重装 APK 后必须更新 LSPosed `modules_config.db` 的 `apk_path`。
- 模块需要 root（KernelSU / Magisk）以维护本地回环通道、看门狗与解冻。
- 通知内容会交给星河岛（AstraFlow）渲染，且第三方 SDK 为二进制 AAR；请自行评估隐私边界。

## 免责声明

本项目仅供个人学习、研究本机系统通知与自动化机制使用。使用本软件可能违反相关应用的服务条款，请自行评估账号风险并承担全部责任；作者不对任何直接或间接损失负责。请勿将本工具用于商业用途或非法用途。
