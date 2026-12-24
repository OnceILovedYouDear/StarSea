# LSPosed / libxposed 入口（java_init.list 按类名反射加载，不能改名）
-keep class com.islandrelay.xposed.IslandRelayModule { *; }
-keepnames class com.islandrelay.xposed.**
-keepclassmembers class com.islandrelay.xposed.** { *; }

# QQ 进程内本地通道（QQEntry 由 IslandRelayModule 直接调用，CommandServer/Sender 全部反射调用 QQ 侧 API）。
# v2.22：不再整包 keep。只保住「必须按真实名字被找到/被调用」的成员：
#   - QQEntry.boot：IslandRelayModule 跨 ClassLoader 调用，必须可解析
#   - CommandServer：QQEntry 直接调用，同包可内联，但保持对外方法名以便诊断
#   - DebugOps：debug 源集，release 不存在，按名反射失败即返回 debug-unavailable
-keep class com.islandrelay.qqsend.QQEntry { public static void boot(java.lang.String, java.lang.ClassLoader); }
-keepclassmembers class com.islandrelay.qqsend.QQEntry { *; }
-keep class com.islandrelay.qqsend.CommandServer { public static void start(); }

# 星河岛 SDK（Kotlin 编写，含 Parcelable/反射调用）
-keep class com.astraisland.sdk.** { *; }
-dontwarn com.astraisland.sdk.**

# libxposed service 接口（运行时由 LSPosed 通过 XposedProvider 传入 binder，需保留 AIDL Stub/Proxy）
-keep class io.github.libxposed.service.** { *; }
-dontwarn io.github.libxposed.service.**

# 保留 Kotlin 元数据与注解，避免 SDK 运行时反射异常
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod
-dontwarn kotlin.**
-dontwarn kotlinx.**

# v2.22：包名扁平化 —— 让 com.islandrelay.qqsend.Sender 之类的类名不再出现在
# QQ 侧线程栈 / StackTraceElement 里（QSec 栈回溯能直接读到未混淆的类名）。
-allowaccessmodification
-repackageclasses 'a'
