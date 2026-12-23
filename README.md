# 岛中继 IslandRelay 3.1

把微信 / QQ 通知接管到星河岛（AstraFlow / `com.astraflow.tool`）上，在岛上内联回复。
单模块 `com.islandrelay`，**不注入、不 hook 微信和 QQ 进程**。

## 三条链路

```
① 岛卡链路（已通）
微信/QQ 通知
  ↓ NMS（系统投递，无需注入）
RelayListener（NotificationListenerService）
  ↓ sweep 每 20s 补漏 + onNotificationPosted 实时
IslandContent（排重 / 上限 3 / 淘汰最旧）
  ↓ AstraIsland SDK 0.1.3（PUBLISH_ACTIVITY）
星河岛卡片 —— 星流渲染，带内联回复行
  ↓ IslandCallback.onReply(id, text)
ReplySender：RemoteInput → 剪贴板+contentIntent → ACTION_SEND

② systemui 补丁链路（v3.1 新增）
微信/QQ 通知（走星流自己的通知特性，不是我们的岛卡）
  ↓ systemui 进程内 StatusBarNotification.getNotification()
IslandRelayModule（libxposed api 102，scope=com.android.systemui）
  ↓ 检测 actions 里没有 RemoteInput → 追加一个带 RemoteInput 的 action
  ↓ PendingIntent 指向 com.islandrelay.action.REPLY_RESULT
ReplyResultReceiver → IslandContent.onSubmit → ReplySender
```

## 星流的接管方式（反编译 + 运行时实证）

星流不是 root 注入，也不是 NotificationListenerService，而是 LSPosed 模块：

```
META-INF/xposed/scope.list
  com.android.systemui
  com.android.launcher
  com.oplus.notificationmanager
  com.oplus.games
  com.coloros.weather2
  com.coloros.smartsidebar

META-INF/xposed/module.prop
  minApiVersion=102
  targetApiVersion=102
  staticScope=true
```

岛窗口归属 systemui：

```
Window{f8d6e69 u0 AstraIsland}
  mOwnerUid=10158  package=com.android.systemui
  mAttrs ty=STATUS_BAR_SUB_PANEL
  mBaseLayer=181000  mToken=WindowToken{type=2017}
```

渲染由星流的 native 层完成（mmap 进 systemui，随后 unlink）：

```
/data/user_de/0/com.android.systemui/code_cache/astra-native-*.so (deleted)
```

星流 dex 里跟回复相关的两套分支：

```
getActions / getRemoteInputs / [Landroid/app/Notification$Action;
com.oplus.systemui.notification.smallreply.SmallWindowReplyController
ExtensionUiState(floatingReplyEnabled=
floating_reply / floating_reply_apps / floating_reply_enabled
输入回复 / 浮窗回复 / 发送 / 已读
```

即：**通知带 RemoteInput → 内联输入行；通知不带 → 退回浮窗回复按钮。**

QQ / 微信通知实测 `actions=0 ri=0`，所以图里那个整宽「浮窗回复」按钮就是这条回退分支。

## 为什么用 libxposed api 102 而不是 XposedBridge

实测 LSPosed 2.2.2 上老式 `assets/xposed_init` + `IXposedHookLoadPackage` 的模块
**没有被加载**（`/data/adb/lspd/log/modules_*.log` 里 0 条记录，`/proc/<systemui>/maps` 里也没有我们的 APK）。
改成星流同款 `META-INF/xposed/{module.prop,java_init.list,scope.list}` + `XposedModule` 后：

```
(com.android.systemui)[com.islandrelay,IslandRelay,...] module loaded (libxposed api 102)
(com.android.systemui)[com.islandrelay,IslandRelay,...] package loaded: com.android.systemui
(com.android.systemui)[com.islandrelay,IslandRelay,...] hook installed on StatusBarNotification.getNotification
(com.android.systemui)[com.islandrelay,IslandRelay,...] hook installed on NotificationListener.onNotificationPosted
(com.android.systemui)[com.islandrelay,IslandRelay,...] captured systemui context
```

补丁真实执行的证据（pid 23299 = systemui）：

```
12-22 20:34:23.131 23299 23595 I IslandRelay: patched com.islandrelay/32343 actions 0 -> 1
```

## 注入点为什么选 getNotification()

星流自己也 hook 了 `NotificationListener.onNotificationPosted`。同一方法上的多个 hook，
执行先后由 LSPosed 的模块加载序决定，不可控——我们先改、星流后读，才有效。

改打 `StatusBarNotification.getNotification()` 后，任何一个消费者（星流的通知特性、
systemui 自己的渲染、我们的 NLS 回调）拿到的都是同一个已补过的 `Notification` 对象引用。
`onNotificationPosted` 保留为兜底，覆盖不走 `getNotification()` 的路径。

## 构建

```bash
export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
export ANDROID_HOME=/opt/android-sdk
cd /opt/islandrelay
/opt/gradle-8.11.1/bin/gradle --no-daemon :app:assembleDebug
```

产物：`app/build/outputs/apk/debug/app-debug.apk`（约 2.67 MB）

依赖（都在 `app/libs/`）：

| 文件 | 用途 |
|---|---|
| `astraisland-sdk-0.1.3.aar` | 星流岛协议 SDK，打进 APK |
| `libxposed-api-102.jar` | libxposed API，`compileOnly` |
| `libxposed-interface-102.jar` | libxposed service 接口，`compileOnly` |

## 安装

```bash
adb install -r app-debug.apk
adb shell pm grant com.islandrelay android.permission.POST_NOTIFICATIONS
adb shell cmd notification allow_listener com.islandrelay/com.islandrelay.RelayListener
adb shell am start -n com.islandrelay/.SetupActivity
adb shell am start-foreground-service -n com.islandrelay/.KeepAlive
```

## LSPosed 启用（必须）

模块声明了 `scope.list = com.android.systemui`，但 LSPosed 仍需把模块登记进 `modules_config.db`
并勾选 SystemUI。两种做法：

**A. 用 LSPosed Manager**（推荐）—— 模块列表里找到「岛中继」→ 启用 → 勾选「系统界面」→ 重启 SystemUI。

**B. 直接改数据库**（无 Manager 时）：

```bash
adb pull /data/adb/lspd/config/modules_config.db /tmp/mc.db
python3 - <<'PY'
import sqlite3
c = sqlite3.connect('/tmp/mc.db'); cur = c.cursor()
pkg = 'com.islandrelay'
apk = '<pm path com.islandrelay 的路径>'
cur.execute("insert or replace into modules(module_pkg_name,apk_path) values(?,?)", (pkg, apk))
cur.execute("insert or replace into modules_state(module_pkg_name,user_id,enabled,scope_request_blocked)"
            " values(?,0,1,0)", (pkg,))
cur.execute("insert or replace into scope(module_pkg_name,app_pkg_name,user_id) values(?,?,0)",
            (pkg, 'com.android.systemui'))
c.commit()
PY
adb push /tmp/mc.db /data/local/tmp/mc.db
adb shell su -c 'cp /data/local/tmp/mc.db /data/adb/lspd/config/modules_config.db'
adb shell su -c 'rm -f /data/adb/lspd/config/modules_config.db-wal /data/adb/lspd/config/modules_config.db-shm'
adb shell su -c 'killall com.android.systemui'
```

重装 APK 后 `modules.apk_path` 会失效，必须重跑这一步。

## 自检

三个 adb 入口：

```bash
# 普通测试通知（走我们的岛卡链路，ri=0 也出内联回复）
adb shell am start -n com.islandrelay/.SetupActivity --es cmd test

# 带 RemoteInput 的通知（验证 RI 回投链路）
adb shell am start -n com.islandrelay/.SetupActivity --es cmd testri

# 星流分支探针：通知本身不带 RI，靠 systemui 补丁补上
# tag=starprobe 不在中继白名单里，屏幕上只有星流自己画的那一张
adb shell am start -n com.islandrelay/.SetupActivity --es cmd probe
```

看补丁是否真的执行：

```bash
adb shell "logcat -d --pid=$(adb shell pidof com.android.systemui | tr -d '\r')" | grep IslandRelay
# 期望：IslandRelay: patched <pkg>/<id> actions N -> N+1
```

## 实测记录（realme RMX3800 / Android 15 / ColorOS / KernelSU + LSPosed 2.2.2）

**岛卡链路（v3.0 已通）**

```
IslandRelay: NLS connected
IslandRelay: post(cb) com.tencent.mobileqq/520 text=[有人@我]歪包.:  @殇 🤔🤔🤔
IslandRelay: ingest new relay-com_tencent_mobileqq-520
IslandRelay: start relay-com_tencent_mobileqq-520 -> OK

# 点内联回复行 → 键入 → 点发送
IslandRelay: island native reply relay-com_islandrelay-32343 -> ...
IslandRelay: reply clipboard+launch=true
IslandRelay: submit relay-com_islandrelay-32343 ok=true
```

星流渲染的岛卡 UI 树：

```
EditText [129,471][969,614] hint=输入回复
Button   [1035,471][1178,614] text=发送
Button   [87,632][617,775]    text=取消
Button   [647,632][1178,775]  text=打开
Button   [367,775][898,918]   text=已读
```

**systemui 补丁链路（v3.1 已验证加载与执行）**

```
module loaded (libxposed api 102)
hook installed on StatusBarNotification.getNotification
hook installed on NotificationListener.onNotificationPosted
captured systemui context
patched com.islandrelay/32343 actions 0 -> 1
```

## 进度日志

- **2026-12-23 · 诊断-回复链路 / Bug修复-DEFER_BY_OPLUS**：通知回复无法返回 QQ。
  根因两层：① ColorOS Hans 把 `com.islandrelay` 标记 FROZEN，AMS `DEFER_BY_OPLUS SUB_REASON: FROZEN`
  无限期挂起发往本应用的 `REPLY_RESULT` manifest 广播（`cgroup.freeze=0` 解不了这个状态位）；
  ② `OplusAppStartupManager` 拦截 systemui 经 `PushSessionProvider` 拉起星流
  （`prevent start com.astraflow.tool`），星流进程死后岛内回复会话断链。
  修复：`cmd activity unfreeze --sticky` 本应用+星流（autoGrant 一次 + 看门狗每轮重申）；
  看门狗新增星流保活（pidof 不在就 root monkey 拉起、oom -900、cgroup 解冻）；
  `restartScope` 重启 SystemUI 后补拉星流。v2.3（versionCode 6）。
  验证：sticky unfreeze 后广播探针立即送达 `ReplyResultReceiver`
  （logcat `reply result: no RemoteInput results pkg=com.islandrelay/999`，探针未带 RemoteInput 属预期）；
  内核 `PING → OK pong`、`READY → OK true`。
  回滚：看门狗备份在 `/data/adb/service.d/01-islandrelay-watchdog.sh.bak`，
  代码回滚 `SetupActivity.java` 的 autoGrant/restartScope 两处即可。

- **2026-12-23 · 插件-岛中继 / 修复-星流静默保活与回复回程（v2.4+v2.5）**：
  ① 星流被清后弹前台 → 看门狗改「provider 无界面拉起 + HOME 压回 + 清最近任务」；
  ② 回复解析层 `ERR no-match` → `RecentProbe.findTopEx` 补 `key_peerId` / `uin→uid` 兜底；
  ③ 回复回程 `REPLY_RESULT` 被 Hans 冻结挂起 → 补丁 Broadcast 改发 `com.android.systemui`，
  systemui 动态接收后直接连 QQ 内核 47721 发送（v2.6 起改用 Java Socket，因为 systemui 无 su 权限）；
  ④ v2.5 扩大 `EnvSpoof` 隐藏范围（属性 native_get、22 条 root/框架路径、20 个框架/自动化包、
  Settings getLong/getString、ProcessBuilder.start、Turing maps 新标记、waitingForDebugger），实测 hooks=53。
  ⑤ v2.8 修正 systemui Socket 回复通道：接收器主线程不能建 Socket（NetworkOnMainThreadException）→
  丢后台线程；无 postedAt 时跳过 TOP 轮询（原本等满 3s/8s）直接走标准 `REQ` 空 uid 让 QQ 侧单次查表；
  实测 107ms 返回 `REQ resp=OK <msgId>`、`sysui direct reply handled ok=true`；失败时转发回 app 原链路
  （兼容微信/短信等非 QQ 包）。v2.8（versionCode 11，606,222 B，已装 41589 端口设备）。

- **2026-12-24 · 运维-代码托管 / 私有仓库**：项目初始化 git（`main` 分支，提交 `4eb604b`），新建 `.gitignore`（排除 `out/`、`build/`、`.gradle/`、`*.apk` 等本地构建产物），推送到 GitHub 私有仓库 https://github.com/OnceILovedYouDear/StarSea （`--private`，已验证 `isPrivate=true`）。回滚：本地 `git reset --hard HEAD` 或删除远端仓库即可。

## 已知限制

- `ReplySender` 对真实 QQ / 微信通知仍落在第二级（剪贴板 + 拉起会话页），
  因为原通知本身没有 RemoteInput，`viaRemoteInput` 走不到。
  补丁只解决「星流画哪种卡」，不改变「QQ 有没有开放回投通道」这件事。
- 重装 APK 后必须更新 `modules_config.db` 里的 `apk_path`，否则 LSPosed 不会加载。
- `SmallWindowReplyController` 与 `浮窗回复` 字串在 SystemUI APK 里 grep 为 0，
  说明那是星流自己的字符串资源，不是 ColorOS 注入的。

## 文件

| 文件 | 职责 |
|---|---|
| `RelayListener.java` | NLS，实时回调 + 周期 sweep |
| `IslandContent.java` | 排重、并发上限、动作分发 |
| `IslandBridge.java` | SDK 投递、卡片构建、回调接入 |
| `IslandTheme.java` | 读星流 prefs 取配色与几何 |
| `IslandGeometry.java` | 解析星流岛几何串 |
| `ReplySender.java` | 三级回复投递 |
| `ReplyKeys.java` | 跨进程共用常量（RI key / action / extras） |
| `ReplyResultReceiver.java` | 接 systemui 补丁投回的回复文字 |
| `xposed/IslandRelayModule.java` | libxposed 102 入口，给通知补 RemoteInput |
| `KeepAlive.java` | 前台服务 + 20s sweep + 三种自投测试 |
| `SetupActivity.java` | 引导页 + adb 触发入口 |
| `ReplyPanelActivity.java` | 备用底部面板（3.0 起不参与主链路） |

- **2026-12-23 07:58 白色主题与区块化卡片**：`SetupActivity` 改为白色区块化卡片（系统状态 / 快捷操作 / 说明三卡）+ 50% 透明壁纸（不透明白底）；移除 `FLAG_LAYOUT_NO_LIMITS` 与全屏透明标志，`SetupActivity` 使用 `Theme.Material.Light.NoActionBar`，消除顶部黑边与通知栏重叠；全新卸载清理数据并重装 07:55 release 包（374,450 B），保持首次打开公告状态。

- **2026-12-23 08:02 首版紧凑卡片 + 雾感壁纸**：`SetupActivity` 恢复首版 WynAI Signal Desk 紧凑模块化布局（顶栏品牌块 + 1×2 状态双卡 + 操作卡 + 说明卡），白色主题保持无重叠状态栏；壁纸 alpha 0.50 → 0.78，叠加白色垂直雾感渐变蒙层，卡片半透白 `#EBFFFFFF`；08:00 release 包（375,406 B）已部署并清空数据保持新用户状态。

- **2026-12-23 08:54 精简操作与全屏无边**：`SetupActivity` 删除「申请作用域」「通知测试」按钮及逻辑，操作区只保留「重启作用域」；窗口改为全屏沉浸（透明状态栏/导航栏、壁纸延伸至上下边缘、ScrollView 用状态栏/导航栏高度留白），消除上下白边且不重叠；版本 2.2（versionCode 5），08:53 release 包 394,510 B 已部署。

- **2026-12-23 08:56 软件图标与左上角图标**：用户上传图片生成各密度 `ic_launcher` / `ic_launcher_round` / `ic_launcher_foreground` 并在 manifest 绑定 `android:icon`、`android:roundIcon`；生成 `ic_brand.png` 替换 `SetupActivity` 顶栏左上角 `SS` 文本块为圆角 `ImageView`；08:56 release 包 596,670 B 已部署。

- **2026-12-23 09:10 修复重启作用域后无法发 QQ**：`restartScope` 在 force-stop QQ 后通过 `monkey` 重新拉起 QQ 并轮询 47721 端口确认 CommandServer 恢复，随后调用 `autoGrantIfRoot()`；看门狗改为动态读取应用/QQ 当前 UID（修复重装后 UID 10035→10045 失配导致解冻失效），按精确 PID 杀掉旧看门狗并用 `setsid` 重启；09:09 release 包 597,558 B 已验证重启后端口在线且发送 `ok=true`。
