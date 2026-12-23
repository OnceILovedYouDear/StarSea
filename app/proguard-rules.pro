# LSPosed / libxposed 入口（java_init.list 按类名反射加载）
-keep class com.islandrelay.xposed.IslandRelayModule { *; }
-keep class com.islandrelay.xposed.** { *; }

# QQ 进程内本地 socket 服务与反射辅助（QQEntry 由 IslandRelayModule 调起，CommandServer 等被反射/动态代理引用）
-keep class com.islandrelay.qqsend.** { *; }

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
