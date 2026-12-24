# StarSea（岛中继 IslandRelay）

把 QQ 通知接管到星河岛（AstraFlow / `com.astraflow.tool`）上，在岛上内联回复；通过 LSPosed 模块把 SystemUI 侧的通知回复通道直接接回 QQ 内核，绕开 ColorOS 后台冻结。

> **仓库可公开访问、可下载安装包，但源码闭源。** 这不是开源项目：未授予任何开源许可，禁止再分发、修改、二次打包或商业使用（见 LICENSE）。 你可以自行克隆、构建，并**用你自己的签名**生成 APK 自用。

| 项 | 值 |
|---|---|
| 包名 | `com.islandrelay` |
| 当前版本 | **v2.28**（versionCode 31） |
| 运行环境 | Android 15+ / ColorOS（依赖 Hans 冻结行为）/ KernelSU + LSPosed 2.2.2 |
| 网络权限 | **不申请** `INTERNET`（应用进程不联网） |
| 支持范围 | **仅 QQ**；微信原生不带 `RemoteInput` 且无内核通道，暂不支持（见「已知限制」） |

## 状态

| 项 | 状态 |
|---|---|
| 真机回归（v2.28，192.168.1.70） | 22 项全通过，0 已知缺陷 |
| 单元测试 | 11 项通过 |
| Lint | 0 errors / 57 warnings |
| CI | 通过（含 R8 release 构建门） |
| REQ 协议 | 8 字段：op / chatType / peer / b64 / hint / uid / resolvedType / notifId |

## 功能特性

- **通知接管**：`NotificationListenerService` 捕获 QQ 通知，投递为星河岛卡片，支持岛上内联回复。
- **SystemUI 通知补丁**：在 `com.android.systemui` 进程内 hook `StatusBarNotification.getNotification()`，为无 `RemoteInput` 的 IM 通知补上回复 action 与消息形态标记，让星流渲染内联输入行。
- **回复双通道**：官方 `RemoteInput` 优先，其次是 SystemUI 内核直连，最后是 app 侧内核兜底。全程自动，无任何人工步骤。
- **会话精确解析**：优先用通知 `PendingIntent` extras 的 `key_peerId` / `key_peerUin` 锁定目标；带标题一致性校验，QQ 复用通知 id 时不会串到别的会话。
- **防重复发送**：回执丢失时（超时或广播被冻结）判为「结果未知」，不再补发内核，避免同一条消息发两次。
- **保活与防弹前台**：root 看门狗维持本应用与星流进程；星流被清理时无界面拉起并压回后台，不留最近任务卡片。
- **环境隐藏（EnvSpoof）**：在 QQ 进程内对抗 Root / LSPosed / KernelSU / Magisk / Frida / 模拟器检测，QQ 启动第一步即安装，覆盖 MAIN / MSF / ilink 等进程。

## 链路架构

```
① 岛卡链路
QQ 通知 → NMS 投递 → RelayListener（实时回调 + 20s sweep 补漏）
  → IslandContent（排重 / 上限 3 / 淘汰最旧）→ AstraIsland SDK → 岛卡片内联回复
  → IslandCallback.onReply → ReplySender

② 回复执行链路（ACTION_REPLY_EXEC）
ReplySender → ReplyProbe.requestSysuiReply（带 notifId/notifTag，等真实回执）
  → SystemUI: sendNativeForNotification（按 pkg/id/tag 精确取原生 action）
       ├─ 命中 → OK_NATIVE
       └─ 未命中 → IM 包禁止回退 pkg/latest，直接返回 false
  → 未命中且确认失败 → sysuiKernelSend → QQ 内核 → OK_KERNEL
  → 仍未成功（仅确认失败才走） → app 侧 QqSocketSender 兜底

③ QQ 发送内核（scope: com.tencent.mobileqq）
QQEntry.boot → CommandServer（127.0.0.1:47721，token 鉴权）
  ├─ PING / TOP / REQ（release 仅此三项，其余指令一律 unknown-op）
  ├─ NotifIntentStore：抓 key_peerId / key_peerUin，带标题一致性保护
  └─ Sender / RecentProbe：按 peerUid 解析并发送，备注名可匹配
```

## 关键设计（踩过的坑）

### 1. 为什么不用 LocalSocket 抽象命名空间
QQ 运行在 `untrusted_app_34`，SystemUI 在 `platform_app`，跨域 `unix_stream_socket` 在 SELinux Enforcing 下被拒（设备上直接抓到 `avc: denied { connectto }`）。**本地 TCP 回环是唯一可行传输**，固定端口 47721 是这条路的固有代价。

### 2. 为什么通道文件不能放 /data/local/tmp
该目录 SELinux 上下文是 `shell_data_file`，`untrusted_app` 域读不到，迁过去会让内核通道直接失效（实测全部回复 `no-token-configured`）。最终留在 QQ filesDir，改名 `.ilr_t` / `.ilr_p` 并由 EnvSpoof 定向隐藏。

### 3. 为什么隐藏 hook 不能走 File.exists
EnvSpoof 的隐藏逻辑对模块自身同样生效。`CommandServer` 早期用 `File.exists/canRead` 读 token，结果把文件对自己也隐藏了，通道直接死。现在改用 `FileInputStream` 直读。

### 4. 为什么 isOurs() 不能只看 creator
ColorOS 自己的「浮窗回复」action 的 creator 也是 `com.android.systemui`，旧判据会把 ROM 的原生入口误判成我方注入而跳过。现改为先匹配 `RemoteInput.getResultKey()`。

### 5. 为什么 IM 包禁止 pkg + /latest 回退
那份缓存是「最近一条带 RemoteInput 的通知」。多会话并发时，给 A 的回复会触发 B 的 PendingIntent，且同样返回成功。现在精确 key 未命中就直接返回 false 交给内核兜底。

### 6. 为什么超时不能当失败
`OK_NATIVE` / `OK_KERNEL` / `ERR` / `UNKNOWN` 四种状态含义不同。超时表示「请求已送达但结果未知」——SystemUI 可能已经发出去了，此时补发就是重复消息。`UNKNOWN` 直接失败上抛，只有确认的 `ERR` 才走内核兜底。

## 目录结构

| 路径 | 职责 |
|---|---|
| `RelayListener.java` | NLS，通知捕获与周期 sweep |
| `IslandContent.java` | 排重、并发上限、回复目标解析与提交（含 `inflight` 防连点） |
| `IslandBridge.java` / `IslandTheme.java` / `IslandGeometry.java` | 星河岛 SDK 投递、配色与几何 |
| `ReplySender.java` / `ReplyKeys.java` / `ReplyProbe.java` | 回复分级投递、跨进程常量、带回执的请求 |
| `xposed/IslandRelayModule.java` | libxposed 入口：SystemUI 通知补丁、回复执行、QQ notify/EnvSpoof 挂载 |
| `qqsend/CommandServer.java` | QQ 进程内命令服务（token 鉴权 + 8 字段 REQ） |
| `qqsend/Sender.java` / `RecentProbe.java` / `NotifIntentStore.java` | 会话解析与内核发送 |
| `qqsend/QQEntry.java` | 主进程判定与 CommandServer 启动 |
| `EnvSpoof.java` | QQ 进程环境伪装与风控隐藏 |
| `ChannelAuth.java` | 通道 token/端口同步（`su -M` 全局 mount namespace） |
| `KeepAlive.java` / `SetupActivity.java` | 前台保活、引导页、自检与作用域重启 |
| `app/proguard-rules.pro` | R8：去整包 keep、包扁平化、release 日志抑制 |
| `.github/workflows/ci.yml` | CI：单测 + Lint + R8 release 构建门 |

依赖（`app/libs/`，需自行准备）：`astraisland-sdk-0.1.3.aar`、`libxposed-api-102.jar`、`libxposed-interface-102.jar`。

> 这三个是闭源第三方二进制，**不随本仓库分发**（`.gitignore` 已排除 `app/libs/*.aar` 与 `app/libs/*.jar`）。缺少它们时 `assembleRelease` 会在编译期报找不到类或包，属预期。

## 构建

要求 **JDK 17+** 与 **Android SDK**（Platform 35 / Build-Tools 35.0.0 / Platform-Tools）。Gradle 8.11.1 由 wrapper 下载。

```bash
export ANDROID_HOME=/path/to/Android/Sdk
export JAVA_HOME=/path/to/jdk-17

sdkmanager --install "platform-tools" "platforms;android-35" "build-tools;35.0.0"

./gradlew :app:testDebugUnitTest :app:lintDebug
./gradlew :app:assembleRelease   # 输出 app/build/outputs/apk/release/app-release.apk
```

### 构建注意事项

- **`assembleRelease` 是必需步骤**，不是可选项。`-repackageclasses` 与 `-allowaccessmodification` 引发的反射入口冲突只在 R8 阶段暴露，缺这一步只能等装机后才发现。CI 已把它设为门禁。
- **依赖源顺序**：官方源（`google` / `mavenCentral` / `gradlePluginPortal`）在前，aliyun 镜像只作加速兜底。Gradle 对某仓库返回硬错误时会**整个禁用该仓库**，若镜像排在首位，一次 502 就会让构建死掉且后面的可用源根本不会被尝试。
- **release 包日志全静默**（`-assumenosideeffects android.util.Log`）。排障只能用 debug 包，或凭 `mapping-release.txt` 还原崩溃栈。这是换取「QQ 读不到我们日志」的代价——应用无需任何权限即可读自己 UID 的 logcat。

## 自行构建与签名（用你自己的密钥）

本仓库允许任何人克隆并自行构建 APK。构建产物默认用 **debug 签名**，方便直接覆盖安装；
若你想用自己的发布密钥签名，在仓库根目录放一个 `keystore.properties` 即可，构建脚本会自动识别。

### 1. 生成你自己的密钥库

```bash
keytool -genkeypair -v \
  -keystore my-release.jks \
  -alias mykey \
  -keyalg RSA -keysize 2048 -validity 10000 \
  -storepass <你的库口令> -keypass <你的密钥口令> \
  -dname "CN=你的名字, O=YourOrg, C=CN"
```

### 2. 写 keystore.properties

放在**仓库根目录**（与 `settings.gradle.kts` 同级）：

```properties
storeFile=my-release.jks
storePassword=你的库口令
keyAlias=mykey
keyPassword=你的密钥口令
```

`storeFile` 用相对仓库根目录的路径；也可以写绝对路径。

### 3. 构建

```bash
./gradlew :app:assembleRelease
# 产物：app/build/outputs/apk/release/app-release.apk
```

### 签名行为说明

| 情况 | 签名结果 |
|---|---|
| 根目录**有** `keystore.properties` | 用你的 release 密钥签名 |
| 根目录**没有** `keystore.properties` | 回落 **debug 签名**，`assembleRelease` 照样成功 |

两种情况都已实测通过（v2.28 源码）：有密钥时证书为 `CN=StarSea Rebuild Test`，无密钥时为 `CN=Android Debug`，APK 均为 580,326 B。

### 校验签名

```bash
# 用 build-tools 里的 apksigner
$ANDROID_HOME/build-tools/<版本>/apksigner verify --print-certs \
  app/build/outputs/apk/release/app-release.apk
```

### 重要提醒

- **`keystore.properties` 与 `*.jks` / `*.keystore` 已在 `.gitignore` 中排除**，不会误提交。请自己另行备份密钥，丢失后无法覆盖升级。
- **换签名后无法覆盖安装旧版**（Android 要求同包名同签名），必须先卸载再装。
- 若你只想要官方构建的现成 APK，直接到 Releases 页面下载，不需要自己构建。
## 安装与启用

1. 安装 APK，打开 StarSea 引导页，按提示授予通知使用权与后台权限。
2. LSPosed 中启用「StarSea（`com.islandrelay`）」，作用域勾选 `com.android.systemui` 与 `com.tencent.mobileqq`。
3. 重启 SystemUI（或应用内「重启作用域」），等待 QQ 内核 47721 端口恢复。
4. **重装 APK 后** `/data/app/...` 路径变化，必须更新 LSPosed `modules_config.db` 的 `apk_path`，否则模块不加载。

更新 `apk_path`。**必须先停 `lspd`，并且主库与 `-wal` 一起处理**，否则运行中的 daemon 持旧 fd 会触发 `SQLiteDiskIOException` 崩溃：

```bash
adb shell su -M -c "kill $(pidof lspd); sleep 2"
adb pull /data/adb/lspd/config/modules_config.db /tmp/mc.db
# 用 sqlite3 更新 apk_path 后推送回来（见下方脚本）
adb push /tmp/mc.db /data/local/tmp/mc.db
adb shell su -M -c "cat /data/local/tmp/mc.db > /data/adb/lspd/config/modules_config.db"
adb shell su -M -c "rm -f /data/adb/lspd/config/modules_config.db-wal /data/adb/lspd/config/modules_config.db-shm"
adb shell su -M -c "cd /data/adb/modules/zygisk_lsposed && nohup ./daemon --force </dev/null >/dev/null 2>&1 &"
adb shell su -M -c "setprop ctl.restart zygote"
```

## 自检与排障

```bash
# 1) 取通道 token（44 字符）
adb shell su -M -c "cat /data/user/0/com.tencent.mobileqq/files/.ilr_t"

# 2) 通道是否在线（把 <TOKEN> 替换为上一步输出）
adb shell "su -c 'printf \"AUTH\\t<TOKEN>\\nPING\\n\" | timeout 5 nc -w 3 127.0.0.1 47721'"
# 期望：OK authed 然后 OK pong

# 3) 补丁是否在 SystemUI 生效（仅 debug 包打印）
adb shell "logcat -d | grep -aE 'READ com.tencent|patched'"

# 4) 是否有残留特征（release 期望 0）
adb shell "logcat -d | grep -acE 'IslandQQSend|IslandRelay|com.islandrelay.qqsend'"
```

常见问题：

- **回复不到 QQ**：依次查 ①`.ilr_t` 存在且为 44 字符；②`PING` 返回 `OK authed`；③LSPosed 作用域含 `com.android.systemui`；④QQ 是否被 Hans 冻结（看门狗脚本里的 `QQ_UID` 必须是真实 uid，不能是 0）。
- **回复显示「可能未送达」**：说明回执超时（`STATUS_UNKNOWN`）。这是刻意设计——宁可不发也不重复发。让 QQ 到前台重试。
- **星流被清理后拉不起**：确认 `/data/adb/service.d/01-islandrelay-watchdog.sh` 存在且有执行权限。
- **通知无内联输入行**：确认 LSPosed 作用域含 `com.android.systemui` 且模块已加载。

## 版本历史（近期）

| 版本 | 版本码 | 关键变更 | APK | SHA-256 前缀 |
|---|---|---|---|---|
| **v2.28** | 31 | 回执丢失判为 UNKNOWN，不再补发内核（修复重复发送） | 580,326 B | `1295faff` |
| v2.27 | 30 | REQ 补第 8 字段 notifId；通知 id 复用加标题校验；非 QQ 接入精确通道；看门狗 boot 等待移出循环 | 580,290 B | `b30ea828` |
| v2.26 | 29 | 修复跨会话发错人（notifId 透传 + IM 禁 latest 回退）；恢复 peer 身份解析；封堵导出组件后门；release 日志抑制 | 579,826 B | `a047831d` |
| v2.25 | 28 | 通道文件改名 `.ilr_t`/`.ilr_p` + EnvSpoof 定向隐藏（`/data/local/tmp` 方案被 SELinux 否决后回滚） | 600,730 B | `96456834` |
| v2.23 | 26 | R8 去整包 keep + 包扁平化；release 日志 tag 中性化 | 599,710 B | `b9d0c000` |
| v2.21 | 24 | 原生 RemoteInput 优先 + 真实回执 + 去 TOP 轮询 + 受控 wake + MSF 清理 | 611,750 B | `44544b87` |
| v2.19 | 22 | 脏参数 fail-closed；移除 RootUi/剪贴板自动兜底；monkey 改显式组件；线程名中性化 | 609,122 B | `7adbc101` |

更早版本（v2.3–v2.18）的实现细节记录在内部进度日志中，不在本仓库展开。

## 已知限制

| 项 | 状态 | 说明 |
|---|---|---|
| **微信回复** | **不支持** | 真机实测 `actions=1 ri=0`，微信原生不带 `RemoteInput`，唯一 action 是 ColorOS 的「浮窗回复」；微信侧也没有 `CommandServer` 等价物。当前正确降级为 `ERR`，不会误发 |
| 47721 端口暴露 | 无法消除 | QQ 读自己的 `/proc/net/tcp` 无需任何权限，监听在本进程内必然可见。TCP 是 SELinux 下唯一可行传输 |
| Native 层 readdir | 未覆盖 | Java 层隐藏对 libc `opendir/readdir` 无效。要拦需要 inline hook 或 ptrace，属 native 注入，超出 LSPosed Java hook 范围 |
| /data 目录枚举 | 已收敛 | 现仅清 `/data`、`/data/adb`、`/data/local`、`/data/local/tmp`、`/data/magisk`、`/data/lspd`；QQ 自身 `/data/app` 不再被误清空 |
| SEND_ON_MAIN | 默认关闭 | 切主线程发包可让栈顶落在 `ActivityThread.main`，但真实 QQ 也在非主线程发包，且主线程阻塞往返有 ANR 风险，需实测后再定 |
| 其他 ROM | 未验证 | 依赖 ColorOS 的 `cmd activity unfreeze` 与 Hans 冻结行为 |

## 安全模型

本项目需要 root + LSPosed 并 hook SystemUI/QQ，**实际权限远高于普通联网应用**。

- **本地回环鉴权**：每条连接首行必须 `AUTH` + TAB + token，token 为 32 字节随机数，由 app 私有存储生成、经 root 写入 QQ 私有目录（仅 QQ uid 可读）。未认证连接直接拒绝。
- **端口顺延**：`.ilr_p` 记录实际端口（47721 被占用时顺延 47722–47724），客户端优先读该文件；同时校验对端为本机回环。
- **导出组件保护**：`SetupActivity` 的 `cmd=send/dump` 等调试入口在 release 直接短路；`ReplyResultReceiver` 强制校验 `auth_token`；`XposedProvider` 仅接受 uid 0/1000/本应用。
- **日志抑制**：release 包 `android.util.Log` 全部被 R8 移除，不止是改 tag——应用无需权限即可读自己 UID 的 logcat。

## 许可

**闭源专有软件。保留所有权利（All Rights Reserved）。**

未经作者书面许可，不得复制、分发、修改、反向工程、二次打包或用于任何商业用途。本仓库不授予任何开源许可。

## 免责声明

本项目仅供个人学习、研究本机系统通知与自动化机制使用。使用本软件可能违反相关应用的服务条款，请自行评估账号风险并承担全部责任；作者不对任何直接或间接损失负责。请勿将本工具用于商业用途或非法用途。
