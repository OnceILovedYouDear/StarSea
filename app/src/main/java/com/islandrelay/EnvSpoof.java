package com.islandrelay;

import android.util.Log;


import java.io.File;
import java.io.FileInputStream;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 环境伪装（参考 QTool EnvSpoof 的 6 组 hook，移植到岛中继的 libxposed 102 架构）。
 * 仅在 QQ 主进程（以及 MSF/其他 QQ 子进程）生效，用来对抗 QQ 风控对 Root / LSPosed / 自动化环境的检测。
 *
 * 6 组 hook（默认全开，与 QTool 一致）：
 *   1. SystemProperties.get  → 16 个 root/解锁属性改为官方值，init.svc.* 模拟器服务改为 stopped
 *   2. File.exists/isFile/isDirectory/canRead/canWrite → 68 条模拟器/root/Frida/自动化路径返回 false
 *   3. ApplicationPackageManager 枚举方法 → 从应用列表剔除模块、LSPosed/Magisk/KernelSU 管理器、自动化框架、双开容器
 *   4. Settings.Global/Secure/System.getInt → adb_enabled/development_settings_enabled/mock_location 返回 0；Debug.isDebuggerConnected → false
 *   5. Runtime.exec → 含 su/magisk/ksu/supolicy/resetprop/which su 的命令返回 FakeFailedProcess（退出码 127）
 *   6. com.tencent.turingfd.sdk.xq.TNative$aa 名称含 209311 的方法 → 清洗环境 Map 的 250/251/252/255/257/259/269/288/292/293 字段，
 *      并对 205（maps 文本）按行过滤（删 frida/xposed/lsposed/magisk/zygisk/riru 等行，保留腾讯自家 so 行）
 *
 * v2.17：按 QTool 字节码复核 ENV_MAP_OVERRIDE（251 应为 "0"），补按包名直查隐藏
 * （getPackageInfo/getApplicationInfo/getPackageUid 等对隐藏包抛 NameNotFoundException），
 * 并扩展 maps 清洗标记（qtool/libxposed/EdXposed/DexKit 等）。
 */
public final class EnvSpoof {

    private static final String TAG = com.islandrelay.BuildConfig.DEBUG ? "IslandRelay" : "System";

    private static boolean sInstalled = false;
    private static volatile boolean sTuringHooked = false;

    // ── 1. SystemProperties ──
    private static final String[][] ROOT_PROPS = {
            {"ro.boot.flash.locked", "1"},
            {"ro.boot.vbmeta.device_state", "locked"},
            {"ro.boot.verifiedbootstate", "green"},
            {"ro.boot.veritymode", "enforcing"},
            {"ro.boot.warranty_bit", "0"},
            {"ro.debuggable", "0"},
            {"ro.secure", "1"},
            {"ro.secureboot.lockstate", "locked"},
            {"ro.vendor.boot.warranty_bit", "0"},
            {"ro.vendor.warranty_bit", "0"},
            {"ro.warranty_bit", "0"},
            {"vendor.boot.vbmeta.device_state", "locked"},
            {"ro.lineage.device", ""},
            {"ro.dotOS.device", ""},
            {"ro.dalvik.vm.native.bridge", ""},
            {"nemud.player_package", ""},
            {"ro.build.tags", "release-keys"},
            {"ro.build.type", "user"},
            {"service.adb.root", "0"},
            {"persist.sys.usb.config", "mtp"},
            {"ro.boot.selinux", "enforcing"},
            {"ro.kernel.qemu", "0"},
            {"ro.secureboot.lockstate", "locked"},
            {"vendor.boot.verifiedbootstate", "green"},
            {"ro.boot.vbmeta.digest", ""},
    };
    private static final Set<String> EMULATOR_SERVICE_PROPS = new HashSet<>(Arrays.asList(
            "init.svc.su_kpbs_daemon", "init.svc.nemuinit", "init.svc.qemud", "init.svc.vbox86-setup",
            "init.svc.droid4x", "init.svc.noxd", "init.svc.ttVM_x86-setup", "init.svc.xxkmsg",
            "init.svc.microvirtd"));

    // ── 2. File checks ──
    private static final String[] HIDDEN_PATHS = {
            "/system/priv-app/vmos-pro-intent", "/system/lib64/arm64/nb/libc.so", "/dev/socket/qemud",
            "/system/bin/qemud", "/dev/qemu_pipe", "/sys/qemu_trace", "/init.goldfish.rc",
            "/dev/socket/genyd", "/dev/socket/baseband_genyd", "/dev/goldfish_pipe",
            "/proc/device-tree/goldfish_pipe@a060000", "/ueventd.android_x86.rc", "/fstab.andy",
            "/ueventd.andy.rc", "/fstab.nox", "/init.nox.rc", "/ueventd.nox.rc", "/data/.bluestacks.prop",
            "/dev/vboxguest", "/sys/module/vboxguest", "/sys/class/misc/vboxguest",
            "/sys/devices/virtual/misc/vboxguest", "/dev/vboxuser", "/sys/devices/virtual/misc/vboxuser",
            "/sys/class/misc/vboxuser", "/sys/module/vboxsf", "/sys/module/vboxvideo", "/fstab.vbox86",
            "/init.vbox86.rc", "/ueventd.vbox86.rc", "/system/lib/hw/audio.primary.vbox86.so",
            "/system/lib/hw/camera.vbox86.so", "/system/lib/hw/gps.vbox86.so",
            "/system/lib/hw/gralloc.vbox86.so", "/system/lib/hw/sensors.vbox86.so",
            "/proc/device-tree/virtio_mmio@a000000", "/system/etc/init.buildroid.sh",
            "/system/bin/androVM-prop", "/system/bin/androVM_setprop", "/x86.prop",
            "/ueventd.ttVM_x86.rc", "/init.ttVM_x86.rc", "/fstab.ttVM_x86", "/system/lib/.aa",
            "/system/lib/ccc", "/system/lib64/.aa", "/system/lib64/ccc", "/system/bin/magisk",
            "/system/bin/magiskpolicy", "/system/addon.d/99-magisk.sh", "/system/lib64/libriruloader.so",
            "/system/framework/org.lineageos.platform-res.apk", "/system/addon.d/50-lineage.sh",
            "/system/priv-app/LineageSettingsProvider", "/system/priv-app/CMSettingsProvider",
            "/.dockerenv", "/hmdocker", "/system/etc/mumu-configs", "/system/priv-app/MuMuAudio",
            "/system/bin/mount.nemusf", "/system/bin/nemuVM-nemu-service", "/system/lib/libnemuVMprop.so",
            "/dev/mumuvmmguest", "/dev/mumuvmmuser", "/dev/apksafe_pipe", "/system/priv-app/romex",
            "/data/local/tmp/fs", "/data/local/tmp/svcbin", "/data/local/tmp/engined",
            "/data/local/tmp/perfd/perfd", "./sc4-500", "/data/local/tmp/frida-server",
            "/data/local/tmp/re.frida.server",
            "/system/bin/su", "/system/xbin/su", "/system/sbin/su", "/sbin/su", "/su/bin/su",
            "/magisk/.core/bin/su", "/system/bin/failsafe/su", "/system/xbin/daemonsu",
            "/data/adb/magisk", "/data/adb/ksu", "/data/adb/modules", "/data/adb/lspd",
            "/data/adb/riru", "/data/adb/zygisk", "/data/lspd", "/data/magisk", "/sbin/.magisk",
            "/debug_ramdisk/.magisk", "/sbin/su", "/system/bin/ksud", "/data/adb/ksud",
            "/system/bin/zygiskd", "/dev/socket/zygiskd", "/data/local/tmp/lsposed",
            "/dev/zygiskd", "/system/etc/init/magisk.rc", "/system/etc/init/ksud.rc",
            "/data/adb/lspd/config/modules_config.db", "/data/adb/lspd/log",
            "/data/.bluestacks.prop"
    };

    // ── 3. Packages ──
    private static final String[] HIDDEN_PACKAGES = {
            "com.qtool.app", "com.topjohnwu.magisk", "de.robv.android.xposed.installer",
            "org.lsposed.manager", "io.github.lsposed.manager", "me.weishu.kernelsu",
            "com.kingroot.kinguser", "com.kingroot.master", "com.lbe.security", "com.lbe.parallel",
            "com.sand.airdorid", "com.excelliance.dualaid", "xphonetouch.xphonetouch",
            "com.koushikdutta.vysor", "com.cyjh.mobileanjian", "com.touchsprite.android",
            "com.cyjh.gundam", "org.autojs.autojs", "com.sigma_rt.totalcontrol", "tc.mobileagent",
            // 隐藏 LSPosed / KernelSU / 隐藏方案 / 自动化 / 本模块与星流
            "me.bmax.apatch", "com.sy.kk", "com.astralsys.kernelsu", "com.kernelsu.next",
            "org.lsposed.lspatch", "io.github.lsposed.kernelsu", "org.meowcat.edxposed.manager",
            "com.oasisfeng.island", "com.shelter", "moe.shizuku.privileged.api",
            "com.termux", "com.termux.api", "com.vanillarice", "com.omarea.vtools",
            "com.didjdk.adbjoy", "com.byyoung.setting", "com.android.shell.peacekeeper",
            "com.islandrelay", "com.astraflow.tool"
    };

    // ── 4. Settings ──
    private static final Set<String> HIDE_SETTINGS = new HashSet<>(Arrays.asList(
            "mock_location", "adb_enabled", "development_settings_enabled",
            "stay_on_while_plugged_in", "install_non_market_apps",
            "verifier_verify_adb_installs", "development_settings_enabled"));

    // ── 5. Root commands ──
    private static final String[] ROOT_CMDS = {"su", "magisk", "ksu", "ksud", "supolicy", "resetprop",
            "which su", "magiskd", "apatch", "apd", "susfs", "zygiskd", "frida-server"};

    // ── 6. Turing map ──
    private static final String[] MAPS_HIDE_MARKERS = {
            "frida", "gum-js-loop", "pool-frida", "xposed", "XposedBridge", "lsposed", "LSPosed",
            "wekit", "WeKit", "libdexkit", "liblsposed", "liblspd", "magisk", "zygisk", "riru",
            "Riru", "riruloader", "/memfd:", "libriruloader", "kernelsu", "kernelsu-next", "ksud",
            "apatch", "susfs", "shamiko", "libksu", "zygisk_next", "zygisk-next", "magiskd",
            "lspatch", "liblspatch", "islandrelay", "IslandRelay", "com.islandrelay", "astraflow", "libastraisland",
            // v2.17：把 QTool 自身与其他常见注入痕迹也纳入清洗（libxposed/EdXposed/DexKit/qtool）
            "qtool", "QTool", "com.qtool", "libxposed", "EdXposed", "edxposed", "dexkit", "DexKit",
            "magiskpolicy", "resetprop", "lspd"
    };
    private static final String[] MAPS_KEEP_MARKERS = {
            "libbeacon", "libunitedconfig.so", "libturingxq.so", "libQSec.so", "libfekit.so",
            "libMSFKernel.so", "libqimei.so", "libqqdid.so", "libmsfboot", "libwtecdh.so",
            "libckeygenerator.so", "libqwssl", "libtsmqqsc.so", "libDBEncryptV2.so", "libpiccryptor.so"
    };

    private EnvSpoof() {}

    public static synchronized void install() {
        if (sInstalled) return;
        sInstalled = true;
        int total = 0;
        total += hookSystemProperties();
        total += hookFileChecks();
        total += hookPackageVisibility();
        total += hookPackageLookups();
        total += hookSettings();
        total += hookDebug();
        total += hookExec();
        total += hookTuringMap();
        Log.i(TAG, "EnvSpoof installed hooks=" + total);
        // Turing TNative$aa 通常在 QQ 启动后才加载，轮询补挂（最多 30 秒）
        Thread t = new Thread(() -> {
            for (int i = 0; i < 15; i++) {
                try { Thread.sleep(2000); } catch (Throwable ignored) {}
                if (sTuringHooked) return;
                int n = hookTuringMap();
                if (n > 0) {
                    Log.i(TAG, "EnvSpoof Turing hooks installed=" + n + " after " + ((i + 1) * 2) + "s");
                    return;
                }
            }
        });
        t.setDaemon(true);
        t.start();
    }

    // ── 反射 hook 工具（独立于 XposedModule 静态上下文，调用方传 hooker） ──

    private static io.github.libxposed.api.XposedInterface sXi;
    private static ClassLoader sHostCl;

    public static void setXposedInterface(io.github.libxposed.api.XposedInterface xi) {
        sXi = xi;
    }

    public static void setHostClassLoader(ClassLoader cl) {
        sHostCl = cl;
    }

    private static void hookAfter(Method m, String label, AfterHook cb) {
        try {
            sXi.hook(m).intercept(chain -> {
                Object ret = chain.proceed();
                try { return cb.after(ret, chain); } catch (Throwable t) { return ret; }
            });
        } catch (Throwable t) {
            Log.w(TAG, "EnvSpoof hookAfter fail " + label + ": " + t);
        }
    }

    private static void hookBefore(Method m, String label, BeforeHook cb) {
        try {
            sXi.hook(m).intercept(chain -> {
                try {
                    Object r = cb.before(chain);
                    if (r != SKIP) return r;
                } catch (Throwable t) {
                    Log.w(TAG, "EnvSpoof before fail " + label + ": " + t);
                }
                return chain.proceed();
            });
        } catch (Throwable t) {
            Log.w(TAG, "EnvSpoof hookBefore fail " + label + ": " + t);
        }
    }

    private static final Object SKIP = new Object();
    private interface AfterHook { Object after(Object ret, io.github.libxposed.api.XposedInterface.Chain chain); }
    private interface BeforeHook { Object before(io.github.libxposed.api.XposedInterface.Chain chain); }

    // ── 1. SystemProperties ──

    /** ROOT_PROPS 的 HashMap 索引（高频调用避免线性扫描）。 */
    private static final java.util.Map<String, String> ROOT_PROP_MAP = new java.util.HashMap<>();

    static {
        for (String[] kv : ROOT_PROPS) ROOT_PROP_MAP.put(kv[0], kv[1]);
    }

    private static int hookSystemProperties() {
        int n = 0;
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            for (Method m : sp.getDeclaredMethods()) {
                if (!"get".equals(m.getName()) && !"native_get".equals(m.getName())) continue;
                if (m.getParameterCount() < 1 || m.getParameterTypes()[0] != String.class) continue;
                m.setAccessible(true);
                hookAfter(m, "SystemProperties." + m.getName(), (ret, chain) -> {
                    Object arg = chain.getArg(0);
                    if (!(arg instanceof String)) return ret;
                    String key = (String) arg;
                    String override = ROOT_PROP_MAP.get(key);
                    if (override != null) return override;
                    if (EMULATOR_SERVICE_PROPS.contains(key)) return "stopped";
                    if (key.startsWith("init.svc.") && "running".equals(ret)) return "stopped";
                    return ret;
                });
                n++;
            }
        } catch (Throwable t) { Log.w(TAG, "spoof props fail: " + t); }
        return n;
    }

    // ── 2. File checks ──

    /** 根路径快速短路前缀：只有这些前缀才可能命中 HIDDEN_PATHS，其余直接跳过线性扫描。 */
    private static final String[] HIDDEN_PATH_PREFIXES = {
            "/system", "/sbin", "/su", "/magisk", "/data/adb", "/data/lspd", "/data/magisk",
            "/data/local/tmp", "/dev", "/proc", "/sys", "/ueventd", "/fstab", "/init",
            "/x86", "/.dockerenv", "/hmdocker", "./sc4-500", "/debug_ramdisk", "/product/system"
    };

    /**
     * 本模块自身在设备上的落点（v2.26 修正注释）。
     *
     * 实际位置是 QQ 私有 filesDir 下的 .ilr_t / .ilr_p。曾尝试迁到 /data/local/tmp，
     * 但该目录 SELinux 上下文是 shell_data_file，QQ 的 untrusted_app_34 域读不到，
     * 迁过去会让内核通道直接失效，因此保留在 filesDir，改为在这里对精确路径隐身。
     */
    private static final String[] OWN_PATHS = {
            "/data/user/0/com.tencent.mobileqq/files/.ilr_t",
            "/data/user/0/com.tencent.mobileqq/files/.ilr_p",
            "/data/data/com.tencent.mobileqq/files/.ilr_t",
            "/data/data/com.tencent.mobileqq/files/.ilr_p",
            "/data/user/0/com.tencent.mobileqq/files/.islandrelay_token",
            "/data/user/0/com.tencent.mobileqq/files/.islandrelay_port",
    };

    /** 这些文件名的任何出现都对本进程不可见（覆盖 list/listFiles 的返回值）。 */
    private static final String[] OWN_NAMES = {
            ".ilr_t", ".ilr_p", ".islandrelay_token", ".islandrelay_port",
    };

    /** 运行时构造前缀集合，并用首字符分桶进一步减少比较次数。 */
    private static final Set<String> HIDDEN_TOP_LEVEL = new HashSet<>();

    static {
        for (String p : HIDDEN_PATH_PREFIXES) HIDDEN_TOP_LEVEL.add(p);
    }

    private static int hookFileChecks() {
        int n = 0;
        Set<String> names = new HashSet<>(Arrays.asList("exists", "isFile", "isDirectory", "canRead", "canWrite"));
        try {
            Class<?> fc = File.class;
            for (Method m : fc.getDeclaredMethods()) {
                if (names.contains(m.getName())) {
                    if (m.getParameterCount() != 0 || m.getReturnType() != boolean.class) continue;
                    m.setAccessible(true);
                    hookAfter(m, "File." + m.getName(), (ret, chain) -> {
                        if (!Boolean.TRUE.equals(ret)) return ret;
                        Object self = chain.getThisObject();
                        if (self instanceof File) {
                            String p = ((File) self).getPath();
                            if (isHiddenPath(p)) return false;
                        }
                        return ret;
                    });
                    n++;
                } else if ("list".equals(m.getName()) || "listFiles".equals(m.getName())) {
                    if (m.getParameterCount() > 0) continue;
                    if (m.getReturnType() != String[].class && m.getReturnType() != File[].class) continue;
                    m.setAccessible(true);
                    hookAfter(m, "File." + m.getName(), (ret, chain) -> {
                        Object self = chain.getThisObject();
                        if (!(self instanceof File)) return ret;
                        String p = ((File) self).getPath();
                        if (p == null || p.length() < 5) return ret;
                        // 本模块通道文件所在目录：只剔除自己的那几个名字，其余原样返回。
                        // （不能整体放行 /data/user，否则 getFilesDir() 扫描会直接看到通道文件。）
                        if (isOurChannelDir(p)) return stripOwnNames(ret);
                        // v2.26：只清空真正敏感的顶层目录。
                        // 旧实现把 /data 下除 /data/user、/data/data 外全部返回 []，
                        // 连 QQ 自己的 /data/app/... 与 /data/media/... 都被清空，
                        // 属于明显的异常信号，反而更容易被注意到。
                        char c0 = p.charAt(0);
                        if (c0 != '/' || p.length() < 5 || !p.startsWith("/data")) return ret;
                        if (p.contains("/data/user") || p.contains("/data/data")) return ret;
                        if (!isSensitiveDataDir(p)) return ret;
                        return emptyListOf(ret);
                    });
                    n++;
                }
            }
        } catch (Throwable t) { Log.w(TAG, "spoof file fail: " + t); }
        return n;
    }

    private static Object emptyListOf(Object ret) {
        if (ret instanceof String[]) return new String[0];
        if (ret instanceof File[]) return new File[0];
        return ret;
    }

    /** 只对这些顶层目录做「看起来什么都没有」的处理，避免波及 /data/app 等正常目录。 */
    private static final String[] SENSITIVE_DATA_DIRS = {
            "/data", "/data/adb", "/data/local", "/data/local/tmp", "/data/magisk", "/data/lspd",
    };

    private static boolean isSensitiveDataDir(String p) {
        if (p == null) return false;
        String t = p.endsWith("/") ? p.substring(0, p.length() - 1) : p;
        for (String d : SENSITIVE_DATA_DIRS) if (t.equals(d)) return true;
        return false;
    }

    /** 是否为 QQ 的 filesDir（本模块通道文件所在目录）。 */
    private static final String[] CHANNEL_DIRS = {
            "/data/user/0/com.tencent.mobileqq/files",
            "/data/data/com.tencent.mobileqq/files",
    };

    private static boolean isOurChannelDir(String p) {
        if (p == null) return false;
        String t = p.endsWith("/") ? p.substring(0, p.length() - 1) : p;
        for (String d : CHANNEL_DIRS) if (t.equals(d)) return true;
        return false;
    }

    /** 从 list/listFiles 结果里剔除本模块通道文件名，其余条目保持不变。 */
    private static Object stripOwnNames(Object ret) {
        if (ret instanceof String[]) {
            String[] arr = (String[]) ret;
            java.util.ArrayList<String> keep = new java.util.ArrayList<>(arr.length);
            for (String s : arr) if (!isOwnName(s)) keep.add(s);
            if (keep.size() == arr.length) return ret;
            return keep.toArray(new String[0]);
        }
        if (ret instanceof File[]) {
            File[] arr = (File[]) ret;
            java.util.ArrayList<File> keep = new java.util.ArrayList<>(arr.length);
            for (File f : arr) if (f == null || !isOwnName(f.getName())) keep.add(f);
            if (keep.size() == arr.length) return ret;
            return keep.toArray(new File[0]);
        }
        return ret;
    }

    /** 快速短路后精确匹配：非目标前缀路径直接返回 false，不发生线性黑名单扫描。 */
    private static boolean isHiddenPath(String p) {
        if (p == null || p.length() < 4) return false;
        char c0 = p.charAt(0);
        if (c0 != '/' && c0 != '.') return false;
        // 本模块自身的通道文件：位于被放行的 /data/user 下，必须优先命中，
        // 否则 QQ 常规扫描 getFilesDir() 就能看到这两个陌生文件。
        if (isOwnPath(p)) return true;
        // 前缀短路：只检查以 HIDDEN_PATH_PREFIXES 开头路径
        boolean possible = false;
        for (String pre : HIDDEN_PATH_PREFIXES) {
            if (p.startsWith(pre)) { possible = true; break; }
        }
        if (!possible) return false;
        for (String s : HIDDEN_PATHS) if (p.equals(s) || p.startsWith(s + "/")) return true;
        return false;
    }

    /** 是否为本模块通道文件（精确匹配，允许 .tmp 后缀）。 */
    private static boolean isOwnPath(String p) {
        for (String own : OWN_PATHS) {
            if (p.equals(own) || p.startsWith(own + ".")) return true;
        }
        return false;
    }

    /** 文件名是否为本模块通道文件（用于过滤 list/listFiles 的结果元素）。 */
    private static boolean isOwnName(String name) {
        if (name == null) return false;
        for (String n : OWN_NAMES) {
            if (name.equals(n) || name.startsWith(n + ".")) return true;
        }
        return false;
    }

    // ── 3. Package visibility ──

    private static int hookPackageVisibility() {
        int n = 0;
        Set<String> methods = new HashSet<>(Arrays.asList(
                "getInstalledPackages", "getInstalledApplications",
                "queryIntentActivities", "queryIntentServices", "queryBroadcastReceivers",
                "getInstalledPackagesAsUser", "getInstalledApplicationsAsUser",
                "queryIntentContentProviders", "getPackageInfo", "getApplicationInfo"));
        try {
            Class<?> pm = Class.forName("android.app.ApplicationPackageManager");
            for (Method m : pm.getDeclaredMethods()) {
                if (!methods.contains(m.getName())) continue;
                if (!List.class.isAssignableFrom(m.getReturnType())) continue;
                m.setAccessible(true);
                hookAfter(m, "PM." + m.getName(), (ret, chain) -> {
                    if (!(ret instanceof List)) return ret;
                    List<Object> src = new ArrayList<>();
                    for (Object o : (List<?>) ret) src.add(o);
                    List<Object> out = new ArrayList<>();
                    for (Object o : src) {
                        String pkg = packageOf(o);
                        if (pkg == null || !isHiddenPackage(pkg)) out.add(o);
                    }
                    return out;
                });
                n++;
            }
        } catch (Throwable t) { Log.w(TAG, "spoof pkg fail: " + t); }
        return n;
    }

    private static String packageOf(Object o) {
        if (o == null) return null;
        try {
            if (o instanceof android.content.pm.ResolveInfo) {
                android.content.pm.ResolveInfo ri = (android.content.pm.ResolveInfo) o;
                if (ri.activityInfo != null) return ri.activityInfo.packageName;
                if (ri.serviceInfo != null) return ri.serviceInfo.packageName;
                if (ri.providerInfo != null) return ri.providerInfo.packageName;
                return null;
            }
            if (o instanceof android.content.pm.PackageInfo) return ((android.content.pm.PackageInfo) o).packageName;
            if (o instanceof android.content.pm.ApplicationInfo) return ((android.content.pm.ApplicationInfo) o).packageName;
        } catch (Throwable ignored) {}
        return null;
    }

    // ── 3. Packages ──

    /** HIDDEN_PACKAGES 的 HashSet（查询 O(1)）。 */
    private static final Set<String> HIDDEN_PACKAGE_SET = new HashSet<>();

    static {
        for (String p : HIDDEN_PACKAGES) HIDDEN_PACKAGE_SET.add(p);
    }

    private static boolean isHiddenPackage(String pkg) {
        return HIDDEN_PACKAGE_SET.contains(pkg);
    }

    /**
     * v2.17：除枚举列表外，直接按包名查询也要隐藏。
     * QTool EnvSpoof 只过滤 getInstalledPackages/queryIntent* 等列表；QQ 若直接用
     * getPackageInfo("com.qtool.app")/getApplicationInfo/getPackageUid 点名探测模块包，
     * 仍可能命中。这里让隐藏包的按名查询抛出标准 NameNotFoundException（等价于未安装）。
     * 仅在 QQ 进程生效，不影响本应用自身解析 QQ/systemui UID。
     */
    private static int hookPackageLookups() {
        int n = 0;
        Set<String> names = new HashSet<>(Arrays.asList(
                "getPackageInfo", "getPackageInfoAsUser", "getApplicationInfo", "getApplicationInfoAsUser",
                "getPackageUid", "getPackageUidAsUser", "getPackageGids", "getPackageGidsAsUser"));
        try {
            Class<?> pm = Class.forName("android.app.ApplicationPackageManager");
            for (Method m : pm.getDeclaredMethods()) {
                if (!names.contains(m.getName())) continue;
                Class<?>[] pt = m.getParameterTypes();
                if (pt.length < 1 || pt[0] != String.class) continue;
                m.setAccessible(true);
                try {
                    // 关键（v2.18）：libxposed 默认 ExceptionMode 是 DEFAULT → PROTECTIVE，
                    // hook 抛出的异常会被框架吞掉并继续走原方法（日志 'Exception in hooker'），
                    // 导致 NameNotFoundException 根本传不到调用方、包直查隐藏完全失效。
                    // 必须设为 PASSTHROUGH，让标准 NameNotFoundException 原样传给 getPackageInfo 调用方。
                    sXi.hook(m)
                            .setExceptionMode(io.github.libxposed.api.XposedInterface.ExceptionMode.PASSTHROUGH)
                            .intercept(chain -> {
                                Object a0 = chain.getArg(0);
                                if (a0 instanceof String && isHiddenPackage((String) a0)) {
                                    throw new android.content.pm.PackageManager.NameNotFoundException((String) a0);
                                }
                                return chain.proceed();
                            });
                    n++;
                } catch (Throwable t) {
                    Log.w(TAG, "EnvSpoof hookPackageLookup fail " + m.getName() + ": " + t);
                }
            }
        } catch (Throwable t) { Log.w(TAG, "spoof pkg lookup fail: " + t); }
        return n;
    }

    // ── 4. Settings ──

    private static int hookSettings() {
        int n = 0;
        try {
            for (String clsName : new String[]{"android.provider.Settings$Global",
                    "android.provider.Settings$Secure", "android.provider.Settings$System"}) {
                Class<?> c = Class.forName(clsName);
                for (Method m : c.getDeclaredMethods()) {
                    String mn = m.getName();
                    if ("getInt".equals(mn) && m.getParameterCount() == 2) {
                        m.setAccessible(true);
                        hookBefore(m, clsName + ".getInt", chain -> {
                            Object name = chain.getArg(1);
                            if (name instanceof String && HIDE_SETTINGS.contains(name)) return 0;
                            return SKIP;
                        });
                        n++;
                    } else if ("getLong".equals(mn) && m.getParameterCount() == 2) {
                        m.setAccessible(true);
                        hookBefore(m, clsName + ".getLong", chain -> {
                            Object name = chain.getArg(1);
                            if (name instanceof String && HIDE_SETTINGS.contains(name)) return 0L;
                            return SKIP;
                        });
                        n++;
                    } else if ("getString".equals(mn) && m.getParameterCount() >= 2
                            && m.getParameterTypes()[1] == String.class) {
                        m.setAccessible(true);
                        hookBefore(m, clsName + ".getString", chain -> {
                            Object name = chain.getArg(1);
                            if (name instanceof String && HIDE_SETTINGS.contains(name)) return "0";
                            return SKIP;
                        });
                        n++;
                    }
                }
            }
        } catch (Throwable t) { Log.w(TAG, "spoof settings fail: " + t); }
        return n;
    }

    private static int hookDebug() {
        int n = 0;
        try {
            Method m = android.os.Debug.class.getMethod("isDebuggerConnected");
            hookAfter(m, "Debug.isDebuggerConnected", (ret, chain) -> false);
            n++;
        } catch (Throwable t) { Log.w(TAG, "spoof debug fail: " + t); }
        try {
            Method m2 = android.os.Debug.class.getMethod("waitingForDebugger");
            hookAfter(m2, "Debug.waitingForDebugger", (ret, chain) -> false);
            n++;
        } catch (Throwable t) { Log.w(TAG, "spoof debug2 fail: " + t); }
        return n;
    }

    // ── 5. Runtime.exec ──

    private static int hookExec() {
        int n = 0;
        try {
            for (Method m : Runtime.class.getDeclaredMethods()) {
                if (!"exec".equals(m.getName())) continue;
                m.setAccessible(true);
                hookBefore(m, "Runtime.exec", chain -> {
                    Object arg = chain.getArg(0);
                    String cmd = null;
                    if (arg instanceof String) cmd = (String) arg;
                    else if (arg instanceof String[]) cmd = join((String[]) arg);
                    if (cmd != null && matchRootCmd(cmd)) {
                        return new FakeFailedProcess(cmd);
                    }
                    return SKIP;
                });
                n++;
            }
        } catch (Throwable t) { Log.w(TAG, "spoof exec fail: " + t); }
        try {
            Method start = ProcessBuilder.class.getMethod("start");
            start.setAccessible(true);
            hookBefore(start, "ProcessBuilder.start", chain -> {
                Object self = chain.getThisObject();
                if (self instanceof ProcessBuilder) {
                    java.util.List<String> cmd = ((ProcessBuilder) self).command();
                    if (cmd != null && matchRootCmd(join(cmd.toArray(new String[0])))) {
                        return new FakeFailedProcess("pb");
                    }
                }
                return SKIP;
            });
            n++;
        } catch (Throwable t) { Log.w(TAG, "spoof pb fail: " + t); }
        return n;
    }

    private static String join(String[] a) {
        StringBuilder sb = new StringBuilder();
        for (String s : a) sb.append(s).append(' ');
        return sb.toString().trim();
    }

    private static boolean matchRootCmd(String cmd) {
        String c = cmd.trim();
        for (String r : ROOT_CMDS) {
            if (c.equals(r) || c.startsWith(r + " ") || c.contains(" " + r + " ")
                    || c.startsWith(r + "/") || c.endsWith("/" + r)) return true;
        }
        return false;
    }

    /** 假的失败进程：退出码 127、无输出，给 Runtime.exec 调用方看。 */
    private static final class FakeFailedProcess extends Process {
        FakeFailedProcess(String cmd) {}
        @Override public java.io.OutputStream getOutputStream() { return new java.io.ByteArrayOutputStream(); }
        @Override public java.io.InputStream getInputStream() { return new java.io.ByteArrayInputStream(new byte[0]); }
        @Override public java.io.InputStream getErrorStream() { return new java.io.ByteArrayInputStream(new byte[0]); }
        @Override public int waitFor() { return 127; }
        @Override public int exitValue() { return 127; }
        @Override public void destroy() {}
    }

    // ── 6. Turing map pollution ──

    /**
     * 动态查找 Turing 混淆类：优先按已知类名 com.tencent.turingfd.sdk.xq.TNative$aa，
     * 找不到时尝试扫描常见 Turing / 安全 SDK 包下的候选类，按「方法名含 209311 + 参数含 Map」
     * 的特征匹配，并记录降级日志（避免混淆类名随版本变动后静默失效）。
     */
    private static int hookTuringMap() {
        int n = 0;
        ClassLoader cl = sHostCl != null ? sHostCl : EnvSpoof.class.getClassLoader();
        String[] candidateClasses = {
                "com.tencent.turingfd.sdk.xq.TNative$aa",
                "com.tencent.turingfd.sdk.xq.TNative",
                "com.tencent.turingfd.sdk.xq.TNative$aa$1",
        };
        Class<?> tn = null;
        for (String cn : candidateClasses) {
            try {
                tn = Class.forName(cn, false, cl);
                break;
            } catch (Throwable ignored) {}
        }
        if (tn == null) {
            Log.d(TAG, "Turing class not found in candidates yet (deferred)");
            return 0;
        }
        int mapMethodCount = 0;
        for (Method m : tn.getDeclaredMethods()) {
            // 特征匹配：方法名含 209311 且参数里存在 Map
            if (!m.getName().contains("209311")) continue;
            if (m.getParameterCount() < 1) continue;
            Class<?>[] pt = m.getParameterTypes();
            int mapIdx = -1;
            for (int i = 0; i < pt.length; i++) {
                if (java.util.Map.class.isAssignableFrom(pt[i])) { mapIdx = i; break; }
            }
            if (mapIdx < 0) continue;
            final int idx = mapIdx;
            mapMethodCount++;
            m.setAccessible(true);
            hookBefore(m, "Turing." + m.getName(), chain -> {
                Object arg = chain.getArg(idx);
                if (arg instanceof java.util.Map) {
                    @SuppressWarnings("unchecked")
                    java.util.Map<Object, Object> map = (java.util.Map<Object, Object>) arg;
                    polluteMap(map);
                }
                return SKIP;
            });
            n++;
        }
        if (n > 0) {
            sTuringHooked = true;
            Log.i(TAG, "Turing hooks installed=" + n + " class=" + tn.getName());
        } else {
            Log.w(TAG, "Turing class found but no 209311+Map method (degraded): " + tn.getName());
        }
        return n;
    }

    /**
     * 与 QTool EnvSpoof.ENV_MAP_OVERRIDE 逐字节码核对后的覆盖表（v2.17 修正）：
     *   250=1, 251=0, 288=0, 252=0, 255=0, 257=1, 259=0, 269=1, 292=0, 293=1
     * 旧实现把 251 也写成了 "1"，与 QTool 不一致；251 可能是"检测到异常"标志位，必须为 "0"。
     */
    private static final String[][] ENV_MAP_OVERRIDE = {
            {"250", "1"}, {"251", "0"}, {"288", "0"}, {"252", "0"}, {"255", "0"},
            {"257", "1"}, {"259", "0"}, {"269", "1"}, {"292", "0"}, {"293", "1"}
    };
    /** 首次命中 Turing Map hook 时记录一条日志（无论是否需要改值，用于验证 hook 确实被调用）。 */
    private static volatile boolean sMapHookLogged = false;

    private static int polluteMap(java.util.Map<Object, Object> map) {
        int changed = 0;
        for (String[] kv : ENV_MAP_OVERRIDE) {
            Object old = map.get(kv[0]);
            if (old == null || !kv[1].equals(String.valueOf(old))) {
                map.put(kv[0], kv[1]);
                changed++;
            }
        }
        // 205 = maps 文本：按行过滤；空行与隐藏标记行丢弃（与 QTool 的 split/filter/join 行为一致）
        Object mapsObj = map.get("205");
        if (mapsObj instanceof String) {
            String[] lines = ((String) mapsObj).split("\n");
            StringBuilder sb = new StringBuilder();
            for (String line : lines) {
                if (line == null || line.isEmpty()) continue;
                if (shouldHideMapsLine(line)) continue;
                if (sb.length() > 0) sb.append('\n');
                sb.append(line);
            }
            String cleaned = sb.toString();
            if (!cleaned.equals(mapsObj)) {
                map.put("205", cleaned);
                changed++;
            }
        }
        if (!sMapHookLogged) {
            sMapHookLogged = true;
            // QTool 同时开启时它可能先清洗，此处 changed 可能为 0；日志只证明 StarSea 的 hook 确实被调用。
            Log.i(TAG, "EnvSpoof Turing map hook invoked changed=" + changed + " (250,257,269,293=1; 251/252/255/259/288/292=0)");
        }
        return changed;
    }

    private static boolean shouldHideMapsLine(String line) {
        if (line == null) return false;
        for (String k : MAPS_KEEP_MARKERS) if (line.contains(k)) return false;
        for (String h : MAPS_HIDE_MARKERS) if (line.contains(h)) return true;
        return false;
    }
}
