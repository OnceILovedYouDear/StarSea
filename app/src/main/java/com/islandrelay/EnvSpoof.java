package com.islandrelay;

import android.util.Log;

import java.io.File;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 宿主进程环境隔离与属性/路径规范化 hook（libxposed 102 架构）。
 * 仅在 QQ 进程（MAIN / MSF / 其他子进程）生效，覆盖 6 组接口：
 *   1. SystemProperties.get / native_get → 修正已登记的引导/构建属性及明确黑名单服务属性
 *   2. File.exists/isFile/isDirectory/canRead/canWrite/list/listFiles → 路径规范化后屏蔽登记路径与通道文件
 *   3. ApplicationPackageManager 枚举与按名直查 → 过滤已登记包名
 *   4. Settings.Global/Secure/System（含 3 参及 *ForUser 重载）与 Debug 调试状态
 *   5. Runtime.exec / ProcessBuilder.start → 拦截登记命令并返回退出码 127
 *   6. Turing 环境 Map（209311 + Map 方法）→ 规范化指定键并按行过滤 maps 文本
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
            {"vendor.boot.verifiedbootstate", "green"},
            {"ro.boot.vbmeta.digest", ""},
    };
    private static final Set<String> EMULATOR_SERVICE_PROPS = new HashSet<>(Arrays.asList(
            "init.svc.su_kpbs_daemon", "init.svc.nemuinit", "init.svc.qemud", "init.svc.vbox86-setup",
            "init.svc.droid4x", "init.svc.noxd", "init.svc.ttVM_x86-setup", "init.svc.xxkmsg",
            "init.svc.microvirtd"));

    /** 明确黑名单服务（精确匹配）：只针对调试/框架服务，绝不影响正常系统服务。 */
    private static final Set<String> BLOCKED_SERVICE_PROPS = new HashSet<>(Arrays.asList(
            "init.svc.adbd", "init.svc.su", "init.svc.daemonsu",
            "init.svc.apd", "init.svc.apatchd"));

    /** 明确黑名单服务前缀：只覆盖已知框架/注入守护进程，避免通配 init.svc.* 误伤系统服务。 */
    private static final String[] BLOCKED_SERVICE_PREFIXES = {
            "init.svc.magisk", "init.svc.ksu", "init.svc.frida",
            "init.svc.lspd", "init.svc.lsposed", "init.svc.zygisk",
            "init.svc.riru", "init.svc.apatch", "init.svc.shamiko",
            "init.svc.susfs"
    };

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
            "/data/local/tmp/perfd/perfd", "/data/local/tmp/frida-server",
            "/data/local/tmp/re.frida.server",
            "/system/bin/su", "/system/xbin/su", "/system/sbin/su", "/sbin/su", "/su/bin/su",
            "/magisk/.core/bin/su", "/system/bin/failsafe/su", "/system/xbin/daemonsu",
            "/data/adb/magisk", "/data/adb/ksu", "/data/adb/modules", "/data/adb/lspd",
            "/data/adb/riru", "/data/adb/zygisk", "/data/lspd", "/data/magisk", "/sbin/.magisk",
            "/debug_ramdisk/.magisk", "/system/bin/ksud", "/data/adb/ksud",
            "/system/bin/zygiskd", "/dev/socket/zygiskd", "/data/local/tmp/lsposed",
            "/dev/zygiskd", "/system/etc/init/magisk.rc", "/system/etc/init/ksud.rc",
            "/data/adb/lspd/config/modules_config.db", "/data/adb/lspd/log"
    };

    // ── 3. Packages ──
    private static final String[] HIDDEN_PACKAGES = {
            "com.qtool.app", "com.topjohnwu.magisk", "de.robv.android.xposed.installer",
            "org.lsposed.manager", "io.github.lsposed.manager", "me.weishu.kernelsu",
            "com.kingroot.kinguser", "com.kingroot.master", "com.lbe.security", "com.lbe.parallel",
            "com.sand.airdorid", "com.excelliance.dualaid", "xphonetouch.xphonetouch",
            "com.koushikdutta.vysor", "com.cyjh.mobileanjian", "com.touchsprite.android",
            "com.cyjh.gundam", "org.autojs.autojs", "com.sigma_rt.totalcontrol", "tc.mobileagent",
            "me.bmax.apatch", "com.sy.kk", "com.astralsys.kernelsu", "com.kernelsu.next",
            "org.lsposed.lspatch", "io.github.lsposed.kernelsu", "org.meowcat.edxposed.manager",
            "com.oasisfeng.island", "com.shelter", "moe.shizuku.privileged.api",
            "com.termux", "com.termux.api", "com.vanillarice", "com.omarea.vtools",
            "com.didjdk.adbjoy", "com.byyoung.setting", "com.android.shell.peacekeeper",
            "com.islandrelay", "com.facepayisland", "com.astraflow.tool"
    };

    // ── 4. Settings ──
    private static final Set<String> HIDE_SETTINGS = new HashSet<>(Arrays.asList(
            "mock_location", "adb_enabled", "development_settings_enabled",
            "stay_on_while_plugged_in", "install_non_market_apps",
            "verifier_verify_adb_installs"));

    // ── 5. Root commands ──
    private static final Set<String> ROOT_CMD_SET = new HashSet<>(Arrays.asList(
            "su", "magisk", "ksu", "ksud", "supolicy", "resetprop",
            "magiskd", "apatch", "apd", "susfs", "zygiskd", "frida-server"));

    // ── 6. Turing map ──
    private static final String[] MAPS_HIDE_MARKERS = {
            "frida", "gum-js-loop", "pool-frida", "xposed", "XposedBridge", "lsposed", "LSPosed",
            "wekit", "WeKit", "libdexkit", "liblsposed", "liblspd", "magisk", "zygisk", "riru",
            "Riru", "riruloader", "/memfd:", "libriruloader", "kernelsu", "kernelsu-next", "ksud",
            "apatch", "susfs", "shamiko", "libksu", "zygisk_next", "zygisk-next", "magiskd",
            "lspatch", "liblspatch", "islandrelay", "IslandRelay", "com.islandrelay",
            "facepayisland", "com.facepayisland", "astraflow", "libastraisland",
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
        total += hookProviderLookups();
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

    private static volatile io.github.libxposed.api.XposedInterface sXi;
    private static volatile ClassLoader sHostCl;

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
    private static final Map<String, String> ROOT_PROP_MAP = new HashMap<>();

    static {
        for (String[] kv : ROOT_PROPS) ROOT_PROP_MAP.put(kv[0], kv[1]);
    }

    /**
     * 计算指定系统属性的替换值；不需要修改时返回 null（调用方保留原值）。
     *
     * 严禁通配 init.svc.*：仅拦截 EMULATOR_SERVICE_PROPS 与明确黑名单服务，
     * 保证 init.svc.surfaceflinger / zygote / servicemanager 等正常系统服务不被误改。
     */
    static String spoofPropValue(String key, Object ret) {
        if (key == null || key.isEmpty()) return null;
        String override = ROOT_PROP_MAP.get(key);
        if (override != null) return override;
        if (EMULATOR_SERVICE_PROPS.contains(key)) return "stopped";
        if (isBlockedServiceProp(key) && ("running".equals(ret) || "restarting".equals(ret))) {
            return "stopped";
        }
        return null;
    }

    static boolean shouldSpoofProp(String key, Object ret) {
        return spoofPropValue(key, ret) != null;
    }

    private static boolean isBlockedServiceProp(String key) {
        if (!key.startsWith("init.svc.")) return false;
        if (BLOCKED_SERVICE_PROPS.contains(key)) return true;
        for (String prefix : BLOCKED_SERVICE_PREFIXES) {
            if (key.startsWith(prefix)) return true;
        }
        return false;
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
                    String spoofed = spoofPropValue((String) arg, ret);
                    return spoofed != null ? spoofed : ret;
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
            "/data/local/tmp", "/data/.bluestacks.prop", "/dev", "/proc", "/sys", "/ueventd",
            "/fstab", "/init", "/x86", "/.dockerenv", "/hmdocker", "/debug_ramdisk", "/product/system"
    };

    /**
     * 本模块自身在设备上的通道目录模式（位于 QQ 私有 filesDir，兼容多用户 /data/user/<N>/）。
     */
    private static final String QQ_DATA_FILES_DIR = "/data/data/com.tencent.mobileqq/files";
    private static final String DATA_USER_PREFIX = "/data/user/";
    private static final String QQ_FILES_SUFFIX = "/com.tencent.mobileqq/files";

    /** 这些文件名的任何出现都对本进程不可见（覆盖 list/listFiles 的返回值）。 */
    private static final String[] OWN_NAMES = {
            ".ilr_t", ".ilr_p", ".islandrelay_token", ".islandrelay_port",
    };

    /**
     * 纯 Java POSIX 路径规范化：合并重复 `/`、消解 `/./` 与 `/../`、去除末尾 `/`（根目录保留 `/`）。
     * 已处于规范形态的路径走零分配快路径直接返回原串。
     */
    static String normalizePath(String path) {
        if (path == null || path.isEmpty()) return path;
        int len = path.length();
        if (len == 1) return path;
        if (path.indexOf("//") < 0
                && path.charAt(len - 1) != '/'
                && !path.startsWith("./")
                && path.indexOf("/./") < 0
                && path.indexOf("/../") < 0
                && !path.endsWith("/.")
                && !path.endsWith("/..")) {
            return path;
        }
        boolean abs = path.charAt(0) == '/';
        ArrayList<String> parts = new ArrayList<>();
        int i = 0;
        while (i < len) {
            while (i < len && path.charAt(i) == '/') i++;
            if (i >= len) break;
            int start = i;
            while (i < len && path.charAt(i) != '/') i++;
            String seg = path.substring(start, i);
            if (".".equals(seg)) {
                continue;
            } else if ("..".equals(seg)) {
                if (!parts.isEmpty() && !"..".equals(parts.get(parts.size() - 1))) {
                    parts.remove(parts.size() - 1);
                } else if (!abs) {
                    parts.add("..");
                }
            } else {
                parts.add(seg);
            }
        }
        if (parts.isEmpty()) {
            return abs ? "/" : ".";
        }
        StringBuilder sb = new StringBuilder(len);
        if (abs) sb.append('/');
        for (int k = 0; k < parts.size(); k++) {
            if (k > 0) sb.append('/');
            sb.append(parts.get(k));
        }
        return sb.toString();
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
                    // 覆盖无参及带 FilenameFilter / FileFilter 的全部 list / listFiles 重载
                    if (m.getReturnType() != String[].class && m.getReturnType() != File[].class) continue;
                    m.setAccessible(true);
                    hookAfter(m, "File." + m.getName() + "/" + m.getParameterCount(), (ret, chain) -> {
                        if (ret == null) return null;
                        Object self = chain.getThisObject();
                        if (!(self instanceof File)) return ret;
                        String p = normalizePath(((File) self).getPath());
                        if (p == null || p.length() < 5) return ret;
                        // 本模块通道文件所在目录：只剔除通道文件名，其余原样返回。
                        if (isOurChannelDirNormalized(p)) return stripOwnNames(ret);
                        // 只清空明确敏感的顶层目录，不波及 /data/app、/data/user、/data/data 等正常目录。
                        if (!p.startsWith("/data")) return ret;
                        if (p.startsWith("/data/user") || p.startsWith("/data/data")) return ret;
                        if (!isSensitiveDataDirNormalized(p)) return ret;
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

    /** 只对这些顶层目录返回空列表，避免波及 /data/app 等正常目录。 */
    private static final String[] SENSITIVE_DATA_DIRS = {
            "/data", "/data/adb", "/data/local", "/data/local/tmp", "/data/magisk", "/data/lspd",
    };

    static boolean isSensitiveDataDir(String p) {
        String norm = normalizePath(p);
        return norm != null && isSensitiveDataDirNormalized(norm);
    }

    private static boolean isSensitiveDataDirNormalized(String norm) {
        for (String d : SENSITIVE_DATA_DIRS) if (norm.equals(d)) return true;
        return false;
    }

    /** 是否为 QQ 的 filesDir（本模块通道文件所在目录，兼容动态多用户 /data/user/<N>/）。 */
    static boolean isOurChannelDir(String p) {
        String norm = normalizePath(p);
        return norm != null && isOurChannelDirNormalized(norm);
    }

    private static boolean isOurChannelDirNormalized(String norm) {
        if (QQ_DATA_FILES_DIR.equals(norm)) return true;
        if (!norm.startsWith(DATA_USER_PREFIX) || !norm.endsWith(QQ_FILES_SUFFIX)) return false;
        int numStart = DATA_USER_PREFIX.length();
        int numEnd = norm.length() - QQ_FILES_SUFFIX.length();
        if (numEnd <= numStart) return false;
        for (int i = numStart; i < numEnd; i++) {
            char ch = norm.charAt(i);
            if (ch < '0' || ch > '9') return false;
        }
        return true;
    }

    /** 从 list/listFiles 结果里剔除本模块通道文件名，其余条目保持不变。 */
    private static Object stripOwnNames(Object ret) {
        if (ret instanceof String[]) {
            String[] arr = (String[]) ret;
            ArrayList<String> keep = new ArrayList<>(arr.length);
            for (String s : arr) if (!isOwnName(s)) keep.add(s);
            if (keep.size() == arr.length) return ret;
            return keep.toArray(new String[0]);
        }
        if (ret instanceof File[]) {
            File[] arr = (File[]) ret;
            ArrayList<File> keep = new ArrayList<>(arr.length);
            for (File f : arr) if (f == null || !isOwnName(f.getName())) keep.add(f);
            if (keep.size() == arr.length) return ret;
            return keep.toArray(new File[0]);
        }
        return ret;
    }

    /** 规范化后前缀短路再匹配：阻断 //、/./、/../ 与尾部斜杠绕过。 */
    static boolean isHiddenPath(String p) {
        String norm = normalizePath(p);
        if (norm == null || norm.length() < 4) return false;
        if (norm.charAt(0) != '/') {
            return "sc4-500".equals(norm) || norm.startsWith("sc4-500/");
        }
        // 本模块通道文件位于 /data/user 下，必须优先命中。
        if (isOwnPathNormalized(norm)) return true;
        boolean possible = false;
        for (String pre : HIDDEN_PATH_PREFIXES) {
            if (norm.startsWith(pre)) { possible = true; break; }
        }
        if (!possible) return false;
        for (String s : HIDDEN_PATHS) {
            if (norm.equals(s) || norm.startsWith(s + "/")) return true;
        }
        return false;
    }

    /** 是否为本模块通道文件（先规范化再精确匹配，允许 .tmp 后缀）。 */
    static boolean isOwnPath(String p) {
        String norm = normalizePath(p);
        return norm != null && isOwnPathNormalized(norm);
    }

    private static boolean isOwnPathNormalized(String norm) {
        int lastSlash = norm.lastIndexOf('/');
        if (lastSlash <= 0 || lastSlash >= norm.length() - 1) return false;
        String name = norm.substring(lastSlash + 1);
        if (!isOwnName(name)) return false;
        return isOurChannelDirNormalized(norm.substring(0, lastSlash));
    }

    /** 文件名是否为本模块通道文件（用于过滤 list/listFiles 的结果元素）。 */
    static boolean isOwnName(String name) {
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
                "queryIntentContentProviders", "queryContentProviders"));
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
            if (o instanceof android.content.pm.ProviderInfo) return ((android.content.pm.ProviderInfo) o).packageName;
        } catch (Throwable ignored) {}
        return null;
    }

    /** HIDDEN_PACKAGES 的 HashSet（查询 O(1)）。 */
    private static final Set<String> HIDDEN_PACKAGE_SET = new HashSet<>();

    static {
        for (String p : HIDDEN_PACKAGES) HIDDEN_PACKAGE_SET.add(p);
    }

    static boolean isHiddenPackage(String pkg) {
        return pkg != null && HIDDEN_PACKAGE_SET.contains(pkg);
    }

    static boolean isHiddenAuthority(String authority) {
        if (authority == null || authority.isEmpty()) return false;
        return authority.startsWith("com.islandrelay.")
                || authority.startsWith("com.facepayisland.");
    }

    /**
     * 拦截 ContentProvider 按 authority / ComponentName 直查，防止通过
     * resolveContentProvider("com.islandrelay.IslandBridge" / ".XposedService") 或 getProviderInfo 探测模块。
     */
    private static int hookProviderLookups() {
        int n = 0;
        try {
            Class<?> pm = Class.forName("android.app.ApplicationPackageManager");
            for (Method m : pm.getDeclaredMethods()) {
                String mn = m.getName();
                Class<?>[] pt = m.getParameterTypes();
                if (("resolveContentProvider".equals(mn) || "resolveContentProviderAsUser".equals(mn))
                        && pt.length >= 1 && pt[0] == String.class) {
                    m.setAccessible(true);
                    hookAfter(m, "PM." + mn, (ret, chain) -> {
                        Object arg0 = chain.getArg(0);
                        if (arg0 instanceof String && isHiddenAuthority((String) arg0)) {
                            return null;
                        }
                        if (ret instanceof android.content.pm.ProviderInfo) {
                            String pkg = ((android.content.pm.ProviderInfo) ret).packageName;
                            if (isHiddenPackage(pkg)) return null;
                        }
                        return ret;
                    });
                    n++;
                } else if ("getProviderInfo".equals(mn)
                        && pt.length >= 1 && pt[0] == android.content.ComponentName.class) {
                    m.setAccessible(true);
                    try {
                        sXi.hook(m)
                                .setExceptionMode(io.github.libxposed.api.XposedInterface.ExceptionMode.PASSTHROUGH)
                                .intercept(chain -> {
                                    Object arg0 = chain.getArg(0);
                                    if (arg0 instanceof android.content.ComponentName) {
                                        String pkg = ((android.content.ComponentName) arg0).getPackageName();
                                        if (isHiddenPackage(pkg)) {
                                            throw new android.content.pm.PackageManager.NameNotFoundException(pkg);
                                        }
                                    }
                                    return chain.proceed();
                                });
                        n++;
                    } catch (Throwable t) {
                        Log.w(TAG, "EnvSpoof hookProviderInfo fail: " + t);
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "spoof provider lookup fail: " + t);
        }
        return n;
    }

    /** 从 PackageManager 直查首参提取包名（兼容 String 与 VersionedPackage）。 */
    static String extractLookupPackageName(Object arg0) {
        if (arg0 instanceof String) return (String) arg0;
        if (arg0 instanceof android.content.pm.VersionedPackage) {
            return ((android.content.pm.VersionedPackage) arg0).getPackageName();
        }
        return null;
    }

    /**
     * 按包名直查时对隐藏包抛出标准异常（声明 NameNotFoundException 的方法抛 NameNotFoundException，
     * 如 getInstallerPackageName 等未声明者抛 IllegalArgumentException 与 AOSP 行为一致）。
     * 必须使用 PASSTHROUGH 异常模式，否则 libxposed 默认 PROTECTIVE 会吞掉异常并回退原方法。
     */
    private static int hookPackageLookups() {
        int n = 0;
        Set<String> names = new HashSet<>(Arrays.asList(
                "getPackageInfo", "getPackageInfoAsUser",
                "getApplicationInfo", "getApplicationInfoAsUser",
                "getPackageUid", "getPackageUidAsUser",
                "getPackageGids", "getPackageGidsAsUser",
                "getInstallSourceInfo", "getInstallerPackageName",
                "isPackageSuspended"));
        try {
            Class<?> pm = Class.forName("android.app.ApplicationPackageManager");
            for (Method m : pm.getDeclaredMethods()) {
                if (!names.contains(m.getName())) continue;
                Class<?>[] pt = m.getParameterTypes();
                if (pt.length < 1 || (pt[0] != String.class
                        && pt[0] != android.content.pm.VersionedPackage.class)) continue;
                boolean declaresNameNotFound = false;
                for (Class<?> ex : m.getExceptionTypes()) {
                    if (android.content.pm.PackageManager.NameNotFoundException.class.isAssignableFrom(ex)) {
                        declaresNameNotFound = true;
                        break;
                    }
                }
                final boolean throwNotFound = declaresNameNotFound;
                m.setAccessible(true);
                try {
                    sXi.hook(m)
                            .setExceptionMode(io.github.libxposed.api.XposedInterface.ExceptionMode.PASSTHROUGH)
                            .intercept(chain -> {
                                String pkg = extractLookupPackageName(chain.getArg(0));
                                if (isHiddenPackage(pkg)) {
                                    if (throwNotFound) {
                                        throw new android.content.pm.PackageManager.NameNotFoundException(pkg);
                                    }
                                    throw new IllegalArgumentException("Unknown package: " + pkg);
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

    static boolean isHiddenSetting(String name) {
        return name != null && HIDE_SETTINGS.contains(name);
    }

    private static int hookSettings() {
        int n = 0;
        try {
            for (String clsName : new String[]{"android.provider.Settings$Global",
                    "android.provider.Settings$Secure", "android.provider.Settings$System"}) {
                Class<?> c = Class.forName(clsName);
                for (Method m : c.getDeclaredMethods()) {
                    String mn = m.getName();
                    if (m.getParameterCount() < 2 || m.getParameterTypes()[1] != String.class) continue;
                    Class<?> rt = m.getReturnType();
                    if (("getInt".equals(mn) || "getIntForUser".equals(mn)) && rt == int.class) {
                        m.setAccessible(true);
                        hookBefore(m, clsName + "." + mn + "/" + m.getParameterCount(), chain -> {
                            Object name = chain.getArg(1);
                            if (name instanceof String && isHiddenSetting((String) name)) return 0;
                            return SKIP;
                        });
                        n++;
                    } else if (("getLong".equals(mn) || "getLongForUser".equals(mn)) && rt == long.class) {
                        m.setAccessible(true);
                        hookBefore(m, clsName + "." + mn + "/" + m.getParameterCount(), chain -> {
                            Object name = chain.getArg(1);
                            if (name instanceof String && isHiddenSetting((String) name)) return 0L;
                            return SKIP;
                        });
                        n++;
                    } else if (("getString".equals(mn) || "getStringForUser".equals(mn)) && rt == String.class) {
                        m.setAccessible(true);
                        hookBefore(m, clsName + "." + mn + "/" + m.getParameterCount(), chain -> {
                            Object name = chain.getArg(1);
                            if (name instanceof String && isHiddenSetting((String) name)) return "0";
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
                    List<String> cmd = ((ProcessBuilder) self).command();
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
        if (a == null) return "";
        StringBuilder sb = new StringBuilder();
        for (String s : a) {
            if (s != null) sb.append(s).append(' ');
        }
        return sb.toString().trim();
    }

    private static boolean isCmdDelimiter(char ch) {
        return Character.isWhitespace(ch)
                || ch == '\'' || ch == '"' || ch == ';' || ch == '|' || ch == '&'
                || ch == '(' || ch == ')' || ch == '`' || ch == '<' || ch == '>';
    }

    /**
     * 按 shell 词法边界拆分命令 token，对每个 token 剥离路径前缀取 basename 精确匹配 ROOT_CMD_SET。
     * 覆盖直接执行、带参绝对路径（/system/bin/su -c id）、which/sh -c 包装命令，
     * 同时避免误伤含 su 子串的普通词（surfaceflinger / suspend / result / issue）。
     */
    static boolean matchRootCmd(String cmd) {
        if (cmd == null || cmd.isEmpty()) return false;
        int len = cmd.length();
        int i = 0;
        while (i < len) {
            while (i < len && isCmdDelimiter(cmd.charAt(i))) i++;
            if (i >= len) break;
            int start = i;
            while (i < len && !isCmdDelimiter(cmd.charAt(i))) i++;
            int end = i;
            // 去除 token 末尾多余斜杠
            while (end > start && cmd.charAt(end - 1) == '/') end--;
            if (end <= start) continue;
            int slash = cmd.lastIndexOf('/', end - 1);
            int baseStart = (slash >= start) ? slash + 1 : start;
            if (baseStart < end) {
                String base = cmd.substring(baseStart, end);
                if (ROOT_CMD_SET.contains(base)) return true;
            }
            // 兼容相对路径如 "su/..." 首段命中
            int firstSlash = cmd.indexOf('/', start);
            if (firstSlash > start && firstSlash < end) {
                String head = cmd.substring(start, firstSlash);
                if (ROOT_CMD_SET.contains(head)) return true;
            }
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
     * 遍历所有候选类直到实际找到含 209311 + Map 参数的方法并挂钩，
     * 避免外层类 TNative 先加载时提前 break 导致误报降级。
     */
    private static int hookTuringMap() {
        ClassLoader cl = sHostCl != null ? sHostCl : EnvSpoof.class.getClassLoader();
        String[] candidateClasses = {
                "com.tencent.turingfd.sdk.xq.TNative$aa",
                "com.tencent.turingfd.sdk.xq.TNative",
                "com.tencent.turingfd.sdk.xq.TNative$aa$1",
        };
        int totalHooked = 0;
        StringBuilder foundClasses = new StringBuilder();
        for (String cn : candidateClasses) {
            Class<?> cand;
            try {
                cand = Class.forName(cn, false, cl);
            } catch (Throwable ignored) {
                continue;
            }
            if (foundClasses.length() > 0) foundClasses.append(',');
            foundClasses.append(cand.getName());

            int hookedInClass = 0;
            for (Method m : cand.getDeclaredMethods()) {
                if (!m.getName().contains("209311")) continue;
                if (m.getParameterCount() < 1) continue;
                Class<?>[] pt = m.getParameterTypes();
                int mapIdx = -1;
                for (int i = 0; i < pt.length; i++) {
                    if (Map.class.isAssignableFrom(pt[i])) { mapIdx = i; break; }
                }
                if (mapIdx < 0) continue;
                final int idx = mapIdx;
                m.setAccessible(true);
                hookBefore(m, "Turing." + m.getName(), chain -> {
                    Object arg = chain.getArg(idx);
                    if (arg instanceof Map) {
                        @SuppressWarnings("unchecked")
                        Map<Object, Object> map = (Map<Object, Object>) arg;
                        polluteMap(map);
                    }
                    return SKIP;
                });
                hookedInClass++;
            }
            if (hookedInClass > 0) {
                totalHooked += hookedInClass;
                sTuringHooked = true;
                Log.i(TAG, "Turing hooks installed=" + hookedInClass + " class=" + cand.getName());
                break;
            }
        }
        if (totalHooked == 0) {
            if (foundClasses.length() == 0) {
                Log.d(TAG, "Turing class not found in candidates yet (deferred)");
            } else {
                Log.w(TAG, "Turing candidate class(es) loaded without 209311+Map method yet: " + foundClasses);
            }
        }
        return totalHooked;
    }

    private static final String[][] ENV_MAP_OVERRIDE = {
            {"250", "1"}, {"251", "0"}, {"288", "0"}, {"252", "0"}, {"255", "0"},
            {"257", "1"}, {"259", "0"}, {"269", "1"}, {"292", "0"}, {"293", "1"}
    };
    /** 首次命中 Turing Map hook 时记录一条日志（用于验证 hook 确实被调用）。 */
    private static volatile boolean sMapHookLogged = false;

    private static int polluteMap(Map<Object, Object> map) {
        int changed = 0;
        for (String[] kv : ENV_MAP_OVERRIDE) {
            Object old = map.get(kv[0]);
            if (old == null || !kv[1].equals(String.valueOf(old))) {
                map.put(kv[0], kv[1]);
                changed++;
            }
        }
        // 205 = maps 文本：按行过滤；空行与隐藏标记行丢弃
        Object mapsObj = map.get("205");
        if (mapsObj instanceof String) {
            String cleaned = cleanMapsText((String) mapsObj);
            if (!cleaned.equals(mapsObj)) {
                map.put("205", cleaned);
                changed++;
            }
        }
        if (!sMapHookLogged) {
            sMapHookLogged = true;
            Log.i(TAG, "EnvSpoof Turing map hook invoked changed=" + changed
                    + " (250,257,269,293=1; 251/252/255/259/288/292=0)");
        }
        return changed;
    }

    static String cleanMapsText(String mapsText) {
        if (mapsText == null || mapsText.isEmpty()) return "";
        String[] lines = mapsText.split("\n");
        StringBuilder sb = new StringBuilder(mapsText.length());
        for (String line : lines) {
            if (line == null || line.isEmpty()) continue;
            if (shouldHideMapsLine(line)) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(line);
        }
        return sb.toString();
    }

    static boolean shouldHideMapsLine(String line) {
        if (line == null) return false;
        for (String k : MAPS_KEEP_MARKERS) if (line.contains(k)) return false;
        for (String h : MAPS_HIDE_MARKERS) if (line.contains(h)) return true;
        return false;
    }
}
