# Astralshore（原 StarSea / 岛中继 IslandRelay）

仅面向 **QQ（`com.tencent.mobileqq`）** 的本地通知中继与回复模块：通过星河岛官方公开 SDK（<https://astraflow.cc/island/>）接入星河岛，并借助 LSPosed 在本机把 SystemUI 侧的 QQ 通知回复通道接回 QQ 内核，缓解后台冻结导致的回复失败。

> **闭源专有软件（源码公开仅限阅读、审计与透明度，非开源许可）。** 本项目**不允许第三方自行编译、修改或重新签名**；仅允许从作者官方 Releases 或**经作者提交/书面授权的应用与模块商店**下载未经修改的官方原签 APK 进行个人非商业使用（详见 [LICENSE](LICENSE)）。

| 项 | 值 |
|---|---|
| 包名 | `com.islandrelay` |
| 当前版本 | **v2.33**（versionCode 36） |
| 官方签名指纹（SHA-256） | `87:E3:FD:4E:4C:A5:F6:C3:2A:0D:E2:4D:9C:C2:C5:2D:6A:C0:C1:7A:B6:86:A1:D6:0A:18:97:D3:BC:75:DA:24` |
| 运行环境 | Android 15+ / ColorOS（依赖 Hans 冻结行为）/ KernelSU + LSPosed 2.2.2 |
| 网络权限 | **不申请** `INTERNET`（应用进程不联网，无任何对外网络通信或数据外传） |
| 支持范围 | **严格仅限 QQ（`com.tencent.mobileqq`）**；不监听、不补丁、不代发微信、短信、Telegram 或其他应用 |
| 官方 SDK 接入 | `astraisland-sdk-0.1.3.aar`（协议版本 7，规范见 <https://astraflow.cc/island/>），零宿主内部耦合 |

## 风险与高权限能力告知

> **请在安装与使用前充分知悉以下能力与风险：**
>
> 1. **高权限与深度 Hook 能力**：本模块需要 **Root + LSPosed**，作用域覆盖 `com.android.systemui` 与 `com.tencent.mobileqq`。在启用期间，本模块具备**读取本机 QQ 通知、经 QQ 本地内核通道代发回复消息、以及在 QQ 进程内执行本地环境伪装（反 Root/Hook 检测）**的能力。
> 2. **零联网与隐私边界**：本应用**不申请 `INTERNET` 权限**，无任何对外联网、埋点或数据外传行为；**不会静默授予** `RECEIVE_SENSITIVE_NOTIFICATIONS`（敏感通知权限）；严格仅处理 QQ 通知，绝不越界监听其他通讯软件。
> 3. **用户知情同意与可控看门狗**：未同意应用内「使用前风险与权限告知」前不执行任何 Root 授权或写盘。后台防冻结看门狗（`/data/adb/service.d/01-islandrelay-watchdog.sh`）**默认关闭**，仅在用户于主界面开关中单独知情同意后才写入；看门狗**绝不干预星流前后台策略、不模拟按键、不操作任务栈**；关闭开关即立即终止并删除脚本，应用卸载后脚本亦会自动自检删除并退出。
> 4. **账号风控与合规免责**：对第三方客户端（QQ）实施进程 Hook、内核代发与环境伪装可能违反第三方应用的服务条款，存在触发账号风控、安全限制或随客户端/系统更新失效的潜在风险。请个人自行评估并承担全部使用风险，严禁用于商业或非法用途。

## 状态

| 项 | 状态 |
|---|---|
| 合规与安全整改（v2.33） | 全面落实预审 4 项要求并在 RMX3800（Android 17 / ColorOS）完成正式签名覆盖装机全链路实测：同意前 0 静默写看门狗 / 0 静默授 `RECEIVE_SENSITIVE_NOTIFICATIONS`；风险告知弹窗与看门狗独立开关实测通过（1327 B 零星流脚本、单进程、真机 `mksh` 卸载自检清理通过）；6 卡全绿（官方 SDK `READY`）、47721 鉴权与 68 KiB 防 OOM/静默拒连/24s 零写盘/非 QQ 拒绝/零报错零特征词全部通过 |
| 单元测试 | 全部纯 JVM 单元测试通过（覆盖协议、并发、风控隐蔽、严格仅 QQ 范围、`reply_nonce` 15min 吊销、`RootShell` stdin 规范与看门狗卸载自检） |
| Lint | 0 errors（`abortOnError = true`） |
| CI | 通过（单测 + Lint + R8 release 构建门） |
| REQ 协议 | 8 字段：op / chatType / peer / b64 / hint / uid / resolvedType / notifId |

## 功能特性

- **严格仅限 QQ 的通知中继**：`NotificationListenerService`（`RelayListener`）与 SystemUI 通知补丁严格只针对 `com.tencent.mobileqq` 生效，不监听也不修改微信、短信、Telegram 等其他应用。
- **官方公开 SDK 规范接入**：通过 `com.astraisland.sdk.IslandClient` 公开接口完成宿主可用性检查（`isHostInstalled()`）、状态监听（`NOT_INSTALLED` / `WAITING` / `REJECTED` / `READY`）、重连 `listMine()` 核对与官方 `Outro` 收尾；清单权限与 `<queries>` 由官方 `astraisland-sdk-0.1.3.aar` 自动合并，不读取宿主私有配置、不调用宿主私有组件或私有 Provider。
- **回复双通道**：官方原生 `RemoteInput` 优先，其次 SystemUI 内核直连，最后本应用侧内核兜底（均仅限 QQ）。全程自动，无无障碍点击或剪贴板劫持。
- **会话精确解析**：优先用通知 `PendingIntent` extras 的 `key_peerId` / `key_peerUin` 锁定目标；带标题一致性校验与含冒号群名保护，QQ 复用通知 id 时不会串话。
- **防重复发送**：回执丢失或内核回调超时均判为 `UNKNOWN`（结果未知），不再补发内核，避免同一条消息发两次。
- **可控后台看门狗（可选，默认关闭）**：仅维护本应用自身防冻结与用户发起回复时的 QQ 按需短暂解冻；需用户在主界面主动开启并同意独立弹窗才写入，关闭立即停删，卸载后自动检测并自删退出；零星流干预。
- **环境隔离（EnvSpoof）**：仅在 QQ 进程内运行，对抗常规 Root / LSPosed / KernelSU / Magisk / Frida / 模拟器检测。

## 链路架构

```
① 通知与官方 SDK 链路（严格仅 QQ）
QQ 通知 → NMS 投递 → RelayListener（仅放行 com.tencent.mobileqq）
  → IslandContent（排重 / 并发上限 3 / 不可变版本快照）
  → IslandBridge（官方 AstraIsland SDK 0.1.3 公开接口：https://astraflow.cc/island/）

② 回复执行链路（ACTION_REPLY_EXEC，仅 QQ）
ReplySender → ReplyProbe.requestSysuiReply（带 notifId/notifTag，等真实回执）
  → SystemUI: sendNativeForNotification（严格按 pkg/id/tag 精确取原生 action，禁 latest 回退）
       ├─ 命中 → OK_NATIVE
       └─ 未命中 → sysuiKernelSend → QQ 内核 → OK_KERNEL / UNKNOWN / ERR
  → 仅明确返回 ERR 时 → app 侧 QqSocketSender（经 RootShell su stdin + heredoc）兜底

③ QQ 发送内核（scope: com.tencent.mobileqq）
QQEntry.boot → CommandServer（127.0.0.1:47721，token 鉴权，64 KiB 单行上限，未认证静默断开）
  ├─ PING / TOP / REQ（release 仅此三项，其余指令一律 unknown-op）
  ├─ NotifIntentStore：抓 key_peerId / key_peerUin，带标题一致性保护
  └─ Sender / RecentProbe：按 peerUid 精确解析并发送，重名 fail-closed
```

## 关键设计（踩过的坑）

### 1. 为什么不用 LocalSocket 抽象命名空间
QQ 运行在 `untrusted_app_34`，SystemUI 在 `platform_app`，跨域 `unix_stream_socket` 在 SELinux Enforcing 下被拒（设备上直接抓到 `avc: denied { connectto }`）。**本地 TCP 回环是唯一可行传输**，固定端口 47721 是这条路的固有代价。

### 2. 为什么通道文件不能放 /data/local/tmp
该目录 SELinux 上下文是 `shell_data_file`，`untrusted_app` 域读不到，迁过去会让内核通道直接失效（实测全部回复 `no-token-configured`）。最终留在 QQ filesDir，改名 `.ilr_t` / `.ilr_p` 并由 EnvSpoof 定向隐藏。

### 3. 为什么隐藏 hook 不能走 File.exists
EnvSpoof 的隐藏逻辑对模块自身同样生效。`CommandServer` 改用 `FileInputStream` 直读避免被自身过滤规则拦截。

### 4. 为什么 isOurs() 不能只看 creator
ColorOS 自己的「浮窗回复」action 的 creator 也是 `com.android.systemui`，旧判据会把 ROM 的原生入口误判成我方注入而跳过。现改为先匹配 `RemoteInput.getResultKey()`。

### 5. 为什么禁止 pkg + /latest 回退
多会话并发时 `pkg/latest` 会把给 A 的回复错发到 B。现全链路只按精确 `pkg/id/tag` 与会话标题一致性匹配，未命中直接交由内核兜底。

### 6. 为什么超时不能当失败
`OK_NATIVE` / `OK_KERNEL` / `ERR` / `UNKNOWN` 四种状态含义不同。超时表示「请求已送达但结果未知」——SystemUI 或 QQ 内核可能已经发出去了，此时补发就是重复消息。`UNKNOWN` 直接按失败上抛，只有确认的 `ERR` 才允许兜底。

## 目录结构

| 路径 | 职责 |
|---|---|
| `RelayListener.java` | NLS，严格仅捕获 QQ 通知与周期 sweep |
| `IslandContent.java` | 排重、并发上限、回复目标解析与提交（含 `inflight` 防连点与不可变版本快照） |
| `IslandBridge.java` | 按官方公开 SDK 0.1.3 规范接入星河岛（`IslandClient` / `listMine` / `Outro`） |
| `IslandTheme.java` / `IslandGeometry.java` / `ReplyPanelActivity.java` | 本应用纯本地默认回复面板样式与界面（零 Root、零外部配置读取） |
| `ReplySender.java` / `ReplyKeys.java` / `ReplyProbe.java` / `ReplyNonceStore.java` | 仅 QQ 回复分级投递、跨进程常量、15 分钟短效 nonce 仓库 |
| `RootShell.java` / `RootUi.java` | 统一 Root stdin 执行器（无 `su -c`，支持 heredoc 防参数泄露） |
| `xposed/IslandRelayModule.java` | libxposed 入口：仅 QQ 的 SystemUI 通知补丁、回复执行、QQ notify/EnvSpoof 挂载 |
| `qqsend/CommandServer.java` | QQ 进程内命令服务（token 鉴权 + 64 KiB 上限 + 8 字段 REQ） |
| `qqsend/Sender.java` / `RecentProbe.java` / `NotifIntentStore.java` | 会话解析与内核发送（重名 fail-closed） |
| `qqsend/QQEntry.java` | QQ 主进程判定与 CommandServer 启动 |
| `EnvSpoof.java` | QQ 进程环境伪装与风控隐藏 |
| `ChannelAuth.java` | 通道 token/端口同步（`RootShell` `su -M` stdin + heredoc） |
| `KeepAlive.java` / `SetupActivity.java` | 前台保活、风险与权限告知弹窗、可选看门狗开关与作用域重启 |
| `app/proguard-rules.pro` | R8：入口最小化 keep、包扁平化、release 日志抑制 |
| `.github/workflows/ci.yml` | CI：单测 + Lint + R8 release 构建门 |

第三方依赖（`app/libs/`，随仓库提供），均不受 Astralshore 专有许可条款覆盖，各自遵循上游协议与版权声明：

- `astraisland-sdk-0.1.3.aar`（AstraIsland SDK，<https://astraflow.cc/island/>）：采用 **PolyForm Noncommercial License 1.0.0**（<https://polyformproject.org/licenses/noncommercial/1.0.0>），仅限非商业用途；保留上游声明 `Required Notice: Copyright 2026 MuYuanXing / AstraIsland`。
- `libxposed-api-102.jar`、`libxposed-interface-102.jar`：源自开源项目 **`io.github.libxposed`**（<https://github.com/libxposed/libxposed>），采用 **Apache License 2.0**（<https://www.apache.org/licenses/LICENSE-2.0>）。

## 构建（仅限作者）

> 本节仅供本项目作者维护使用。**第三方不得据此构建本项目**，见 [LICENSE](LICENSE)。
> 普通使用者请从官方 [Releases](../../releases) 或经作者授权的应用/模块商店下载官方原签 APK。

要求 **JDK 17+** 与 **Android SDK**（Platform 35 / Build-Tools 35.0.0 / Platform-Tools）。Gradle 8.11.1 由 wrapper 下载。

```bash
export ANDROID_HOME=/path/to/Android/Sdk
export JAVA_HOME=/path/to/jdk-17

sdkmanager --install "platform-tools" "platforms;android-35" "build-tools;35.0.0"

./gradlew :app:testDebugUnitTest :app:lintDebug
./gradlew :app:assembleRelease -PstrictReleaseSigning=true
```

### 构建注意事项

- **正式签名与验证**：作者官方发布通过环境变量（`STARSEA_STORE_FILE` 等）或本地 `keystore.properties` 注入正式 release 密钥，并开启 `-PstrictReleaseSigning=true` 强制阻断未签名构建。
- **`assembleRelease` 是必需步骤**：`-repackageclasses` 与 `-allowaccessmodification` 引发的反射入口冲突只在 R8 阶段暴露，CI 已将其设为门禁。
- **release 包日志全静默**：除 R8 `-assumenosideeffects android.util.Log` 外，`IslandRelayModule` 的 `XposedModule.log` 与诊断逻辑亦经 `BuildConfig.DEBUG` 门禁剥离，release DEX 调试字符串 0 残留、LSPosed 模块日志 0 输出。

## 安装与启用

1. 从官方 Releases 或经作者授权的商店下载官方原签 APK 并安装，核对证书指纹为 `87:E3:FD:4E:4C:A5:F6:C3:2A:0D:E2:4D:9C:C2:C5:2D:6A:C0:C1:7A:B6:86:A1:D6:0A:18:97:D3:BC:75:DA:24`。
2. 打开 Astralshore，阅读并同意「使用前风险与权限告知」后完成本应用基础权限配置（不会静默授予敏感通知权限）。
3. LSPosed 中启用「Astralshore（`com.islandrelay`）」，作用域勾选 `com.android.systemui` 与 `com.tencent.mobileqq`。
4. 如遇系统后台冻结，可在主界面按需手动开启「后台防冻结看门狗（可选）」并同意独立弹窗；关闭开关即刻删除脚本，卸载应用后亦会自动清理。
5. 点击「重启作用域（SystemUI / QQ）」，等待 QQ 内核 47721 端口恢复。

## 自检与排障

```bash
# 1) 取通道 token（44 字符）
adb shell su -M -c "cat /data/user/0/com.tencent.mobileqq/files/.ilr_t"

# 2) 通道是否在线（把 <TOKEN> 替换为上一步输出）
adb shell "su -c 'printf \"AUTH\\t<TOKEN>\\nPING\\n\" | timeout 5 nc -w 3 127.0.0.1 47721'"
# 期望：OK authed 然后 OK pong

# 3) 未认证连接静默断开校验
adb shell "su -c 'printf \"PING\\n\" | timeout 3 nc -w 2 127.0.0.1 47721'"
# 期望：0 字节输出（静默断开，不暴露协议指纹）

# 4) 是否有残留特征（release 期望 0）
adb shell "logcat -d | grep -acE 'IslandQQSend|IslandRelay|com.islandrelay.qqsend'"
```

## 版本历史（近期）

| 版本 | 版本码 | 关键变更 |
|---|---|---|
| **v2.33** | 36 | 预审合规与安全加固：① 看门狗改为默认关闭 + 独立开关 + 独立知情同意弹窗 + 关闭即停即删 + 卸载自动自检清理，彻底移除对星流前后台策略干预、模拟 HOME 键及删任务栈逻辑；② 彻底移除静默授予 `RECEIVE_SENSITIVE_NOTIFICATIONS`，监听/补丁/回复全链路严格收窄至仅 QQ（移除微信/短信/Telegram）；③ 移除硬编码 `.LauncherBlueLight`、私有代理探测（`content://com.astraflow.tool.proxy`）与 Root 读 `island_app.xml`，按星河岛官方公开 SDK 0.1.3 规范接入（`isHostInstalled`/`state`/`listMine`/`Outro`/AAR 自动合并清单）；④ `reply_nonce` 有效期收紧至 15 分钟并联动通知移除即时吊销，全仓 `su` 经 `RootShell` 改走 `stdin` + heredoc，升级应用内风控与权限告知弹窗，并在 `LICENSE` 与 `README` 补充商店分发许可 |
| v2.32 | 35 | 品牌焕新为 `Astralshore`、替换全套 5 密度图标、启用正式 RSA 4096（v2+v3）独立签名发布 |
| v2.31 | 34 | 修复 `KeepAlive` FGS 崩溃、`reply_nonce` 密钥域隔离、全链路 `UNKNOWN` 防重、`RecentProbe` 重名 fail-closed、Android 12+ 备份隔离与 Lint 清理 |
| v2.30 | 33 | `CommandServer` 行长防 OOM 与静默拒未认证、`Sender` 等待 `IOperateCallback`、`EnvSpoof` 移除 `init.svc.*` 通配误杀、release 日志全静默 |

## 安全模型

本项目需要 root + LSPosed 并 hook SystemUI 与 QQ，**实际权限远高于普通联网应用**，并严格执行最小权限与纵深防御：

- **零联网权限**：不申请 `INTERNET`，无任何对外网络请求或数据上传。
- **Root 执行安全（纯 `stdin`）**：全仓所有 Root 调用统一通过 `RootShell` 经 `su` / `su -M` 的 `stdin` 执行（绝不向 `su -c` 传命令参数），token、消息负载与脚本内容均经 `heredoc` 传入，避免 `/proc/<pid>/cmdline` 泄露与参数注入。
- **本地回环鉴权**：每条连接首行必须 `AUTH` + TAB + 32 字节随机 token；未认证连接 0 字节静默断开，单行请求强制 64 KiB 上限防本地 OOM，仅限本机回环地址。
- **PendingIntent 短效 `reply_nonce` 密钥域分离**：SystemUI 补丁向通知注入的 `PendingIntent` 仅携带 16 字节随机 `reply_nonce`（全局 `auth_token` 绝不进入通知对象）；内存不可变记录有效期收紧为 **15 分钟**（上限 64 条），同一通知刷新立即作废旧 nonce，通知移除时经 `onNotificationRemoved` 即时吊销；处理回复时忽略外部可经 `fillIn` 篡改的元数据 extra。
- **严格仅 QQ 范围与权限最小化**：监听、补丁、回投、回复全链路严格白名单仅放行 `com.tencent.mobileqq`；不静默授予 `RECEIVE_SENSITIVE_NOTIFICATIONS`；看门狗默认关闭，须用户知情同意后启用，可随时关闭清除且卸载自检自删。
- **备份与传输隔离**：通过 Android 12+ `dataExtractionRules` 与 `fullBackupContent` 显式排除 `channel_auth.xml` 的云备份与换机迁移。
- **导出组件保护与日志抑制**：`SetupActivity` 调试入口在 release 直接短路；`ReplyResultReceiver` 强制校验 `auth_token` 与仅 QQ 包名；`XposedProvider` 仅接受 uid 0/1000/本应用；release 包移除全部 `android.util.Log` 与 `XposedModule.log`。

## 许可与商店分发

**闭源专有软件。保留所有权利（All Rights Reserved）。** 详见 [LICENSE](LICENSE)。

**允许**：

- 阅读与审计本仓库源码（仅供阅读参考、安全审查与透明度）；
- 从官方 [Releases](../../releases) 或**经版权人提交或书面授权的应用/模块商店**下载未经修改且保持官方原签名的 APK，并在你自己的设备上个人非商业使用；
- **经版权人提交上架或书面授权的应用/模块商店**，可在保持官方原签 APK 字节级完整未修改、保留署名/许可声明/风险提示、且免费非商业分发的前提下托管与向用户分发本软件（版权人保留随时更新或撤回授权的权利）。

**不允许**（未经作者书面许可）：

- **自行构建、编译或从源码产出任何二进制**；
- **用任何密钥为本软件签名或重新签名**；
- 在授权商店与官方 Releases 之外再分发、镜像、转传本软件或其构建产物；
- 发布修改版、fork、捆绑包或二次打包版本；
- 商业使用、售卖、出租或转授权；
- 换标、去除署名、风险告知或许可声明。

> 只有带有官方证书指纹（`87:E3:FD:4E:4C:A5:F6:C3:2A:0D:E2:4D:9C:C2:C5:2D:6A:C0:C1:7A:B6:86:A1:D6:0A:18:97:D3:BC:75:DA:24`）且经官方 Releases 或授权商店分发的未修改 APK 属于授权安装产物。
