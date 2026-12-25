# LSPosed / libxposed 入口（java_init.list 按类名反射加载，仅保留入口类及其构造与生命周期方法；
# 不再通配 com.islandrelay.xposed.**，避免暴露内部类 IslandRelayModule$1 等名字）
-keep class com.islandrelay.xposed.IslandRelayModule {
    public <init>();
    public void onModuleLoaded(io.github.libxposed.api.XposedModuleInterface$ModuleLoadedParam);
    public void onPackageLoaded(io.github.libxposed.api.XposedModuleInterface$PackageLoadedParam);
    public boolean onHotReloading(io.github.libxposed.api.XposedModuleInterface$HotReloadingParam);
}

# 人脸支付官方 SDK 状态桥接 Provider（Manifest 声明）
-keep class com.facepayisland.app.IslandBridgeProvider {
    public <init>();
}

# Android 隐藏覆写回调：CameraManager.AvailabilityCallback 的 4 个虚方法
# 用于 SystemUI 内按需监听白名单原生刷脸前摄（绝不移除或重命名）
-keepclassmembers class * extends android.hardware.camera2.CameraManager$AvailabilityCallback {
    public void onCameraOpened(java.lang.String, java.lang.String);
    public void onCameraClosed(java.lang.String);
    public void onCameraAvailable(java.lang.String);
    public void onCameraUnavailable(java.lang.String);
}

# 保留 TaskStackListener 回调
-keepclassmembers class * extends android.app.TaskStackListener {
    public void onTaskStackChanged();
    public void onTaskMovedToFront(...);
    public void onTaskRemoved(int);
}
-dontwarn android.app.TaskStackListener

# QQ 进程内本地通道。
# v2.26：删掉 QQEntry / CommandServer 的 keep。
# 依据：IslandRelayModule 调 QQEntry.boot() 与 QQEntry 调 CommandServer.start() 都是
# 同一 APK/DEX 内的直接静态调用，不是 Class.forName 反射，R8 能正确重命名并解析。
# 保留它们只会让这两个类名明文出现在 QQ 侧 sendMsg 线程栈里。
# DebugOps 属 debug 源集，release 不存在，按名反射失败即返回 debug-unavailable（预期）。

# 星河岛官方公开 SDK 0.1.3（AAR 未自带 consumer proguard.txt，必须同时保护 protocol AIDL/Wire 与 sdk 包，
# 防止 -repackageclasses / -allowaccessmodification 重命名或剥离跨进程通信结构）
-keep class com.astraisland.protocol.** { *; }
-keep class com.astraisland.sdk.** { *; }
-dontwarn com.astraisland.**

# libxposed service 接口（运行时由 LSPosed 通过 XposedProvider 传入 binder，需保留 AIDL Stub/Proxy）
-keep class io.github.libxposed.service.** { *; }
-dontwarn io.github.libxposed.service.**

# 保留 Kotlin 元数据与注解，避免 SDK 运行时反射异常；
# 同时保留行号表并将源文件名统一抹成 SourceFile，兼顾 mapping 精确 retrace 与不暴露真实文件名。
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod, SourceFile, LineNumberTable
-renamesourcefileattribute SourceFile
-dontwarn kotlin.**
-dontwarn kotlinx.**

# v2.22：包名扁平化 —— 让 com.islandrelay.qqsend.Sender 之类的类名不再出现在
# QQ 侧线程栈 / StackTraceElement 里（QSec 栈回溯能直接读到未混淆的类名）。
-allowaccessmodification
-repackageclasses 'a'

# v2.26：Release 包彻底去掉 android.util.Log 调用。
# 仅改 TAG 不够——应用无需任何权限即可读取自己 UID 的 logcat 缓冲区，
# QQ 在自己的进程里调 logcat -d 就能读到我们打印的会话名/正文/peerUin。
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
    public static int e(...);
    public static int wtf(...);
    public static boolean isLoggable(...);
}
