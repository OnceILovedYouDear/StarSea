# Astralshore

[![License](https://img.shields.io/badge/License-Apache_2.0-0284C7.svg)](LICENSE)
[![Release](https://img.shields.io/badge/Release-v2.43-6366F1.svg)](https://github.com/OnceILovedYouDear/StarSea/releases)
[![API](https://img.shields.io/badge/libxposed-API_102-10B981.svg)](https://github.com/libxposed/libxposed)
[![Android](https://img.shields.io/badge/Android-10%2B-334155.svg)](#从源码构建)
[![CI](https://github.com/OnceILovedYouDear/StarSea/actions/workflows/ci.yml/badge.svg)](https://github.com/OnceILovedYouDear/StarSea/actions/workflows/ci.yml)

**Astralshore**（原 StarSea / 岛中继，包名 `com.islandrelay`，当前版本 **`v2.43`**）是一款开源的 Android / ColorOS LSPosed 二合一模块，基于纯 Java 17 与 `libxposed API 102`（`exceptionMode=protective`）构建：

1. **QQ 本地通知中继与内核直达回复**：严格仅面向 **QQ（`com.tencent.mobileqq`）** 的通知接管与双向回复通道；
2. **20 套原创 60/120fps 人脸支付动效双引擎**（整合自开源项目 `Siderealocean v1.4.0`）：仅运行于 **`com.android.systemui`**，QQ 进程零加载人脸动画代码、绝不注入任何支付 App 且零密码托管。

两者共同复用唯一星河岛官方公开 SDK 0.1.3（<https://astraflow.cc/island/>）连接，零宿主私有耦合、零 `INTERNET` 权限。

> **开源许可说明**：本项目的原创源码采用 **[Apache License 2.0](LICENSE)** 开源，欢迎阅读、自行构建、修改与提交 PR；仓库内附带的第三方预编译组件 `app/libs/astraisland-sdk-0.1.3.aar` 不在 Apache-2.0 覆盖范围内，继续适用其上游 **PolyForm Noncommercial License 1.0.0**（仅限非商业用途）并保留必需声明 `Required Notice: Copyright 2026 MuYuanXing / AstraIsland`，详见 [NOTICE.md](NOTICE.md)。

| 项 | 值 |
| --- | --- |
| 包名 | `com.islandrelay` |
| 当前版本 | **v2.43**（`versionCode = 46`） |
| 开源协议 | **Apache License 2.0**（原创源码）；`astraisland-sdk-0.1.3.aar` 适用 **PolyForm Noncommercial 1.0.0** |
| 官方发布签名指纹（SHA-256） | `87:E3:FD:4E:4C:A5:F6:C3:2A:0D:E2:4D:9C:C2:C5:2D:6A:C0:C1:7A:B6:86:A1:D6:0A:18:97:D3:BC:75:DA:24` |
| 运行环境 | Android 10+（推荐 Android 15+ / ColorOS）+ Root + LSPosed（API 102） |
| 网络权限 | **不申请** `INTERNET`（纯本机运行，无任何对外网络请求或数据外传） |
| 作用域与边界 | `com.android.systemui` + `com.tencent.mobileqq`；通知链路严格仅限 QQ，人脸支付动效仅限 SystemUI |
| 官方 SDK 接入 | `astraisland-sdk-0.1.3.aar`（协议版本 7，规范见 <https://astraflow.cc/island/>），零宿主内部耦合 |

---

## 风险与高权限能力告知

> **请在安装、构建与使用前充分知悉以下能力与风险：**
>
> 1. **高权限与深度 Hook 能力**：本模块需要 **Root + LSPosed**，作用域覆盖 `com.android.systemui` 与 `com.tencent.mobileqq`。启用期间具备**读取本机 QQ 通知、经 QQ 本地内核通道代发回复消息、在 QQ 进程内执行本地环境伪装（反 Root/Hook 检测）以及在 SystemUI 中渲染人脸支付动效**的能力。
> 2. **零联网与隐私边界**：本应用**不申请 `INTERNET` 权限**，无任何对外联网、埋点或数据外传；**不会静默授予** `RECEIVE_SENSITIVE_NOTIFICATIONS`（敏感通知权限）；通知中继严格仅处理 QQ，人脸支付动效绝不注入任何支付 App 且零密码托管。
> 3. **用户知情同意与可控看门狗**：未同意应用内「使用前风险与权限告知」前不执行任何 Root 授权或写盘。后台防冻结看门狗（`/data/adb/service.d/01-islandrelay-watchdog.sh`）**默认关闭**，仅在用户于设置页主动开启并同意独立弹窗后写入；**绝不干预星流前后台策略、不模拟按键、不操作任务栈**；关闭开关即停即删，卸载后自动自检清理。
> 4. **账号风控与免责**：对第三方客户端（QQ）执行 Hook、内核代发与环境伪装可能违反第三方应用的服务条款，存在触发账号风控、安全限制或随系统/客户端版本更新失效的风险。请自行评估并承担全部使用风险，严禁用于商业或非法用途。

---

## 核心特性

### 1. 严格仅 QQ 的通知中继与双通道回复

- **白名单仅限 QQ**：`RelayListener`（`NotificationListenerService`）与 SystemUI 通知补丁严格仅放行 `com.tencent.mobileqq`，绝不监听或修改微信、短信、Telegram 等其他应用。
- **回复分级通道**：官方原生 `RemoteInput` 优先 → SystemUI 内核直连 → 本应用侧内核兜底（均仅限 QQ）；全程自动，无无障碍点击或剪贴板劫持。
- **精确会话路由与防重复发送**：结合 `PendingIntent` extras（`key_peerId` / `key_peerUin`）、`shortcutId` 与标题一致性校验，防止 QQ 复用通知 ID 时串话；回执丢失或内核回调超时均判 `UNKNOWN`（结果未知），绝不盲目重发。
- **QQ 进程隐蔽与隔离（`EnvSpoof`）**：仅在 QQ 进程内运行，覆盖 6 组反检测与 `ContentProvider` 隐匿；QQ 进程字节码层零加载人脸支付动效类。
- **可选防冻结看门狗（默认关闭）**：仅维护本应用防冻结与回复发起时的 QQ 按需解冻；零星流干预，卸载自检自删。

### 2. 20 套原创 60/120fps 人脸支付动效双引擎（仅 SystemUI）

- **20 套零 `onDraw` 内存分配原创版式**：
  - **经典方卡系列（11 套）**：星海棱镜、虹膜光圈、日珥日冕、量子晶格、双螺旋链、流体液滴、折纸风车、脉冲心电、星门隧道、赛博取景、引力星系；
  - **多元异形系列（9 套）**：灵动胶囊、生物横幅、极光圆章、拓扑网格、瑞士极简、声波脉动、星轨雷达、液态星云、机甲切角；
  - 支持 6 档强调色系、3 档缩放、自定义圆角、竖屏位置微调及微粒/抖动开关，内置高活力原生工坊且待机严格 **0 帧渲染空转**。
- **官方公开 SDK 0.1.3 + 独立自绘双引擎**：支持「官方 SDK 优先（未就绪自动回退自绘）」「仅官方 SDK」「仅独立自绘」三档切换；官方 SDK 卡片锁屏强制 `HIDDEN`，支持 `SOURCE_DISABLED` / `NO_PERMISSION` 30 秒冷却熔断与 `RATE_LIMITED` 10 秒冷却、多线程 `ipcLock` 串行化与重连 `listMine()` 残留清理。
- **严格隔离与防死锁**：仅挂钩 `com.android.systemui`（`BiometricPrompt` + 支付宝/微信/云闪付原生刷脸前摄按需监听），高级「静默隐藏免确认人脸支付弹窗」默认关闭并内置纯指纹/需确认/设备凭据 100% 放行红线与硬超时兜底。

---

## 链路架构

```text
① QQ 通知中继与官方 SDK 链路（严格仅 QQ）
QQ 通知 → NMS 投递 → RelayListener（仅放行 com.tencent.mobileqq）
  → IslandContent（排重 / 双业务配额 2+1 / 不可变版本快照 / UTF-8 安全截断）
  → IslandBridge（官方 AstraIsland SDK 0.1.3 唯一共享连接，协议版本 7）

② QQ 回复执行链路（ACTION_REPLY_EXEC，仅 QQ）
ReplySender → ReplyProbe.requestSysuiReply（带 notifId/notifTag，等真实回执）
  → SystemUI: sendNativeForNotification（严格按 pkg/id/tag 精确取原生 action，禁 latest 回退）
       ├─ 命中 → OK_NATIVE
       └─ 未命中 → sysuiKernelSend → QQ 内核 → OK_KERNEL / UNKNOWN / ERR
  → 仅明确返回 ERR 时 → app 侧 QqSocketSender（经 RootShell su stdin + heredoc）兜底

③ QQ 发送内核（scope: com.tencent.mobileqq）
QQEntry.boot → CommandServer（127.0.0.1:47721，32B token 鉴权，64 KiB 单行上限，未认证 0B 静默断开）
  ├─ PING / TOP / REQ（release 仅此三项；app/src/debug/ 调试探针在 release 物理剥离）
  ├─ NotifIntentStore：抓 key_peerId / key_peerUin，带标题一致性保护
  └─ Sender / RecentProbe：按 peerUid 精确解析并发送，重名 fail-closed

④ 人脸支付动效双引擎链路（scope: com.android.systemui，QQ 进程零加载）
BiometricPrompt / 白名单刷脸前摄 → FacePayHooker / CameraFaceMonitor
  → AuthStateMachine（防串会话 / 硬超时兜底） → CompositeFaceRenderer
       ├─ 引擎 1：OfficialIslandIpcClient → IslandBridgeProvider（callingUid 强鉴权）
       │            → OfficialIslandClient（ipcLock 串行） → 共享 IslandBridge 官方 SDK 0.1.3
       └─ 引擎 2：OverlayController → FacePayOverlayView（20 套 60/120fps 独立自绘浮层）
```

---

## 目录结构

| 路径 | 职责 |
| --- | --- |
| `app/src/main/java/com/islandrelay/` | **QQ 通知中继与宿主主界面** |
| `  SetupActivity.java` / `LaunchIntroOverlayView.java` / `KeepAlive.java` | 三栏液态霓虹玻璃主界面（中继 / 动效 / 设置）、每次打开自动播放的「星海初绽」60/120fps 开屏动效、15s 风险告知门禁、可选看门狗与前台保活 |
| `  RelayListener.java` / `IslandContent.java` / `IslandBridge.java` | 仅 QQ 通知捕获、并发配额与版本快照、官方 SDK 0.1.3 共享连接（`OWN_CARD_ENABLED` 默认关闭，作 SDK 预留能力维护） |
| `  ReplySender.java` / `ReplyKeys.java` / `ReplyProbe.java` / `ReplyNonceStore.java` | 仅 QQ 分级回复投递、跨进程常量、15 分钟短效 `reply_nonce` 仓库 |
| `  ReplyPanelActivity.java` / `IslandTheme.java` / `IslandGeometry.java` | 本地默认回复面板界面与样式（零 Root、零外部配置读取） |
| `  ChannelAuth.java` / `QqSocketSender.java` / `RootShell.java` / `RootUi.java` | 32B 通道 token 同步、回环兜底、纯 `stdin` + heredoc Root 执行器（无 `su -c`） |
| `  EnvSpoof.java` | 仅 QQ 进程运行的 6 组环境隔离与 Provider 隐匿 |
| `  XposedProvider.java` / `XposedServiceHolder.java` | `libxposed` 服务发现与调用方 UID 强鉴权 |
| `  xposed/IslandRelayModule.java` | `libxposed API 102` 统一入口（按进程隔离挂载 QQ 通道或 SystemUI 通知/人脸引擎） |
| `  qqsend/QQEntry.java` / `CommandServer.java` / `Sender.java` / `RecentProbe.java` / `NotifIntentStore.java` | QQ 主进程内核发送服务（token 鉴权 + 64 KiB 上限 + 重名 fail-closed） |
| `app/src/main/java/com/facepayisland/` | **20 套原创人脸支付动效子系统（整合自 Siderealocean v1.4.0）** |
| `  core/`（11 类） | 纯 Java 状态机、20 套版式/色系/尺寸/几何算法、白名单与静默弹窗安全红线（零 Android 依赖） |
| `  ui/`（5 类） | 60/120fps 零分配 Canvas 自绘视图、SystemUI 浮层控制器、双引擎复合调度器、官方 SDK IPC 冷却客户端 |
| `  xposed/`（2 类） | `FacePayHooker`（BiometricPrompt 反射 Hook）与 `CameraFaceMonitor`（白名单前摄按需监听） |
| `  app/`（8 类） | 原生动画工坊面板、液态霓虹玻璃材质（`VibrantGlassDrawable`）、矢量图标/舞台组件、RemotePreferences 配置同步、`OfficialIslandClient` 与 `IslandBridgeProvider` |
| `app/src/debug/java/com/islandrelay/qqsend/` | **仅 Debug 源集探针**（`DebugOps` / `Dumper` / `Struct` / `ContactProbe` / `SendProbe`），Release 构建物理剔除 |
| `app/src/test/java/` | **117+ 项纯 JVM 单元测试**（覆盖协议、安全鉴权、隐蔽过滤、风控红线、状态机与 SDK 约束） |
| `app/proguard-rules.pro` | R8 最小化 keep（保护 `com.astraisland.protocol.**` / `sdk.**`、前摄回调与 `libxposed`）、包扁平化与 release 日志物理剥离 |
| `.github/workflows/ci.yml` | GitHub Actions CI：JVM 单元测试 + Android Lint + R8 `assembleRelease` 门禁 |

---

## 工程质量与校验

- **单元测试**：117+ 项纯 JVM JUnit 用例全通过（无需真机或模拟器即可一键运行）。
- **静态检查**：Android Lint `0 errors`（`abortOnError = true`）。
- **CI 门禁**：每次 `push` / `pull_request` 自动运行单测、Lint 汇总与 R8 `assembleRelease`。

### 关键设计决策（踩过的坑）

1. **为什么使用本地回环 TCP（`127.0.0.1:47721`）而非 `LocalSocket`**：QQ 位于 `untrusted_app_34` 域，SystemUI 位于 `platform_app` 域，SELinux Enforcing 会直接拒绝跨域 `unix_stream_socket`（`avc: denied { connectto }`）。本地回环 TCP + 32B 随机 token 鉴权 + 0B 静默断开是目前唯一可行且可控的方案。
2. **为什么通道文件放在 QQ `filesDir`（`.ilr_t` / `.ilr_p`）而非 `/data/local/tmp`**：`/data/local/tmp` 的 SELinux 上下文为 `shell_data_file`，`untrusted_app` 无法读取；放在 QQ 私有目录并由 `EnvSpoof` 定向隐藏，模块自身走 `FileInputStream` 直读避开 `File.exists` 拦截。
3. **为什么禁止 `pkg/latest` 回退且 `UNKNOWN` 不补发**：多会话并发时 `latest` 回退会导致串话；回执丢失或内核回调超时可能消息已实际发出，统一判 `UNKNOWN` 上抛绝不重复补发，仅明确 `ERR` 允许兜底。
4. **为什么 `isOurs()` 优先匹配 `RemoteInput.getResultKey()`**：ColorOS 自带浮窗回复 action 的 creator 同样是 `com.android.systemui`，仅看 creator 会误跳原生入口。

---

## 从源码构建

欢迎自由克隆、修改和从源码自行构建。

### 环境要求

- **JDK 17+**
- **Android SDK**：`platform-tools`、`platforms;android-35`、`build-tools;35.0.0`
- **Gradle 8.11.1**（通过仓库内置 `./gradlew` 自动下载）

### 1. 运行单元测试、Lint 与调试包（免签名密钥）

```bash
export ANDROID_HOME=/path/to/Android/Sdk
export JAVA_HOME=/path/to/jdk-17

./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

### 2. 构建 Release（R8 混淆验证 / 自签名发布包）

直接运行 `./gradlew :app:assembleRelease` 时，若未配置签名密钥会默认回退 debug 签名并给出提示，方便本地与 CI 直接验证 R8 混淆和资源压缩结果。

如需使用你自己的正式发布密钥签名，可通过环境变量（`ASTRALSHORE_STORE_FILE`、`ASTRALSHORE_STORE_PASSWORD`、`ASTRALSHORE_KEY_ALIAS`、`ASTRALSHORE_KEY_PASSWORD`，向下兼容 `STARSEA_*`）或本地 `.keystore/keystore.properties` / 根目录 `keystore.properties`（均已加入 `.gitignore`，**严禁提交至 Git**）配置：

```properties
# .keystore/keystore.properties（示例，勿提交）
storeFile=.keystore/your-release.p12
storePassword=YOUR_STORE_PASSWORD
keyAlias=your_alias
keyPassword=YOUR_KEY_PASSWORD
```

然后启用严格签名门禁（未配置有效密钥时自动失败，防止误发 debug 签名包）：

```bash
./gradlew :app:assembleRelease -PstrictReleaseSigning=true
```

> **提示**：`-repackageclasses` 与 `-allowaccessmodification` 引起的反射入口问题只在 R8 阶段暴露，改动反射或 Hook 代码后请务必运行一次 `:app:assembleRelease`。

---

## 官方 Release 预编译包签名指纹

从本仓库 [GitHub Releases](https://github.com/OnceILovedYouDear/StarSea/releases) 下载的官方预编译 APK 均使用 4096-bit RSA 证书签名（APK Signature Scheme v2 + v3），可用于校验文件未被篡改：

- **Subject**：`CN=Astralshore, OU=Release, O=Astralshore, C=CN`
- **SHA-256**：`87:E3:FD:4E:4C:A5:F6:C3:2A:0D:E2:4D:9C:C2:C5:2D:6A:C0:C1:7A:B6:86:A1:D6:0A:18:97:D3:BC:75:DA:24`

社区从源码自行编译的 APK 将携带你自己的签名指纹，应用「设置 → 关于 → 安装包签名」会自动识别并标注为「官方构建」或「自编译构建」。

---

## 安装与启用

1. 从 [Releases](https://github.com/OnceILovedYouDear/StarSea/releases) 下载官方预编译 APK（或使用你自行编译的 APK）安装。
2. 在 Root 管理器中授予 **Astralshore** Root 权限，并在 LSPosed 管理器中启用模块，确认作用域勾选 **`com.android.systemui`** 与 **`com.tencent.mobileqq`**。
3. 打开 Astralshore，阅读并同意「使用前风险与权限告知」（不会静默授予敏感通知权限）。
4. 如启用星河岛官方 SDK 模式，请在星流「外部应用接入」页允许 **Astralshore**；若希望每次刷脸都展示 20 套原创动效，在「动效 → 引擎与策略」切至「仅独立自绘」。
5. 点击「重启作用域（SystemUI / QQ）」，等待状态卡全部就绪。如遇系统后台冻结，可按需在设置页手动开启「后台防冻结看门狗（可选）」。

---

## 自检与排障

```bash
# 1) 读取通道 token（44 字符）
adb shell su -M -c "cat /data/user/0/com.tencent.mobileqq/files/.ilr_t"

# 2) 检测本地回环通道在线状态（将 <TOKEN> 替换为上一步输出）
adb shell "su -c 'printf \"AUTH\\t<TOKEN>\\nPING\\n\" | timeout 5 nc -w 3 127.0.0.1 47721'"
# 期望：OK authed 然后 OK pong

# 3) 验证未认证连接静默断开（期望 0 字节输出）
adb shell "su -c 'printf \"PING\\n\" | timeout 3 nc -w 2 127.0.0.1 47721'"

# 4) 验证 release 日志无残留特征（期望 0）
adb shell "logcat -d | grep -acE 'IslandQQSend|IslandRelay|com.islandrelay.qqsend'"
```

---

## 安全模型

详见 [SECURITY.md](SECURITY.md)。核心防线包括：

- **零联网权限**：不申请 `INTERNET`，无任何对外网络请求或数据上传。
- **纯 `stdin` Root 执行**：全仓 Root 调用统一经 `RootShell` 通过 `su` / `su -M` 的 `stdin` + `heredoc` 执行，杜绝 `/proc/<pid>/cmdline` 泄露与参数注入。
- **双域凭据隔离**：回环通道使用 32B 随机 `auth_token` + 64 KiB 行上限 + 未认证 0B 静默断开；通知 `PendingIntent` 仅携带 15 分钟短效 `reply_nonce`（通知移除即吊销），且忽略外部 `fillIn` 篡改字段。
- **最小范围与防死锁**：通知链路白名单仅放行 QQ、不静默授敏感通知；人脸动效仅限 SystemUI 且默认关闭静默隐藏；`channel_auth.xml` 排除云备份与换机迁移；所有导出组件均做运行时调用方 UID / token 强鉴权；release 包物理剥离 `android.util.Log` 与 `src/debug`。

---

## 开源许可与第三方组件校验

- **Astralshore 原创源码**：**[Apache License, Version 2.0](LICENSE)**
- **第三方二进制依赖（不归属 Apache-2.0，随仓提供以便离线可复现构建，完整声明见 [NOTICE.md](NOTICE.md) 及 APK 内 `assets/THIRD_PARTY_NOTICES.txt`）**：

| 文件 | 许可证 | SHA-256 校验值 | 说明 |
| --- | --- | --- | --- |
| `app/libs/astraisland-sdk-0.1.3.aar` | **PolyForm Noncommercial 1.0.0** | `dfac528518e446e3d880979a448bf1607d682ac8cc56bb375e79b3bdea72f449` | 星河岛官方公开 SDK（<https://astraflow.cc/island/>）；**仅限非商业用途**；保留 `Required Notice: Copyright 2026 MuYuanXing / AstraIsland` |
| `app/libs/libxposed-api-102.jar` | **Apache License 2.0** | `a515dd7a53cd7a47c05e101dff77d61acb3091a97b20a885b9ea3494412db985` | 源自 [io.github.libxposed](https://github.com/libxposed/libxposed) |
| `app/libs/libxposed-interface-102.jar` | **Apache License 2.0** | `08711eceb0ffb64cbade3536fa7bb48a5fe3420dfdb1e3edde12cea006ae207f` | 源自 [io.github.libxposed](https://github.com/libxposed/libxposed) |
| `gradle/wrapper/gradle-wrapper.jar` | **Apache License 2.0** | `2db75c40782f5e8ba1fc278a5574bab070adccb2d21ca5a6e5ed840888448046` | 官方 Gradle 8.11.1 Wrapper |

---

## 版本历史（近期）

| 版本 | 版本码 | 关键变更 |
| --- | --- | --- |
| **v2.43** | 46 | **星流官方 SDK 0.1.3 深度规范收口**：① 官方 SDK 胶囊图标替换为原创「星海支付盾牌」64×64 单色矢量 `glyph`，彻底规避系统人脸/解锁符号语义争议；② `OfficialIslandIpcClient.sendEventAsync()` 闭合 `SOURCE_DISABLED`/`NO_PERMISSION`/`RATE_LIMITED` 冷却熔断与刷新拦截（限流期仍放行收尾防卡片滞留）；③ `IslandBridge` 与 `OfficialIslandClient` 共用进程级 `clientIpcLock` 全链路串行保护底层 `IslandClient`，并移除预留消息卡上无作用的 `Priority.HIGH` |
| v2.42 | 45 | **每次打开必播「星海初绽」开启动画**：移除一次性 `intro_anim_shown_v1` 限制，改为每次冷启动及从后台重返前台时自动播放 60/120fps「星海初绽」开屏动效（配置变更重建、存在风险/Root 门禁弹窗或应用内重播期间绝不误触发；退后台立即停播释放、播完自动卸载确保待机严格 0 帧，轻触屏幕 220ms 平滑跳过） |
| v2.41 | 44 | **液态星海霓虹棱镜玻璃材质重制**：新增纯 Canvas 硬件加速 `VibrantGlassDrawable`，将全站卡片、弹窗、顶栏与悬浮底栏从浅白底升级为高通透星海暮光液态玻璃 + 左上/右下双色内部棱镜折射极光 + 顶部镜面高光弧 + 全周天青→紫藤→樱粉真渐变霓虹描边；底栏升级三色流光实心渐变胶囊，动效工坊 20 套瓷砖全面升级深空星夜玻璃质感并保持待机严格 0 帧 |
| v2.40 | 43 | **星海夜樱二次元视觉焕新与首次开启动画**：① 全屏沉浸式二次元星海夜樱壁纸 + 轻薄极光柔光幕（仅主应用加载，QQ/SystemUI 零加载）；② 全局升级高透冰晶亚克力毛玻璃卡片材质、星海彩虹顶条、多巴胺双色渐变按钮/图标方章与大圆角悬浮玻璃胶囊底栏；③ 新增纯 Canvas 60/120fps「星海初绽」首次启动开启动画（支持轻触跳过，播完自动卸载确保待机 0 帧空转，并在设置页提供一键重播入口） |
| v2.39 | 42 | **启动门禁与风险告知交互修复**：移除已获 Root 场景下每次进入重复弹出的「已获取 Root 权限」中间弹窗；无 Root 时明确阻断，有 Root 且未同意风险告知时一步直达「使用前风险与权限告知（15s）」必读弹窗，已同意后静默秒进主界面，并新增并发防重入守卫与全组合单元测试 |
| v2.38 | 41 | **正式转为 Apache License 2.0 开源仓库**：① 替换标准 Apache-2.0 `LICENSE`，更新 `NOTICE.md`、`assets/THIRD_PARTY_NOTICES.txt` 与应用内风险告知明确切割「原创源码 Apache-2.0 / 星河岛 SDK PolyForm Noncommercial 1.0.0」边界并公开全部随仓二进制 SHA-256；② 应用「设置 → 关于」新增开源许可展示并升级为动态读取 APK 签名证书自动区分「官方构建 / 自编译构建」；③ 补全 `.gitattributes`、`SECURITY.md` 与 `.gitignore` 密钥规则，`build.gradle.kts` 支持 `ASTRALSHORE_*` 环境变量（向下兼容 `STARSEA_*`）；④ 重写完整开源 `README.md`（补齐人脸支付子系统架构、完整目录结构与社区自编译指引） |
| v2.37 | 40 | 开发要求二次深审全部收口：`IslandBridgeProvider` 透传 `result_code` 对 `SOURCE_DISABLED`/`NO_PERMISSION` 冷却 30s、`RATE_LIMITED` 冷却 10s；`OfficialIslandClient` 引入独立 `ipcLock` 串行化根治多线程 IPC 乱序竞态；补全无障碍读屏说明与 UTF-16 代理对安全截断；删除残留废弃壁纸并清零全部有效 Lint 告警 |
| v2.36 | 39 | 星流开发者平台接入全量加固：补全 PolyForm 全链路与 APK 内嵌声明；`proguard-rules.pro` 保护 `com.astraisland.protocol.**` 全部 12 类与前摄回调；根治首次同意风险告知前提前 Root 写盘漏洞；修复负数测试会话防串校验、重连 `readyLatch` 与 `listMine()` 残留清理及自投路径 UTF-8 / 配额缺陷 |
| v2.35 | 38 | 底栏多级导航 UI 重构（固定顶栏 + 3 项底栏 + 3 二级钻取页，待机 0% GPU）+ `EnvSpoof` 新增 `ContentProvider` 全量隐匿与 QQ 进程字节码层零加载人脸模块隔离 |
| v2.34 | 37 | 深度整合 `Siderealocean v1.4.0` 20 套原创 60/120fps 人脸支付动效双引擎，复用唯一官方 SDK 0.1.3 连接，仅运行于 `com.android.systemui` |
| v2.33 | 36 | 预审合规与安全加固：看门狗默认关闭 + 独立开关/同意弹窗 + 卸载自删 + 零星流干预；严窄仅 QQ 与去静默敏感通知赋权；15 分钟 `reply_nonce`；全仓 `RootShell` 纯 `stdin` + heredoc |

---

## 参与贡献

欢迎通过 [Issues](https://github.com/OnceILovedYouDear/StarSea/issues) 反馈适配问题或提交 Pull Request！提交前请确认：

1. 本地运行 `./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleRelease` 全部通过；
2. 遵循 [SECURITY.md](SECURITY.md) 中的安全红线（不引入 `INTERNET` 权限、不扩大通知作用域、不向 `su -c` 传参、不读取第三方私有配置）；
3. 勿提交任何签名密钥、混淆映射表或个人设备标识信息。
