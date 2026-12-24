package com.islandrelay.xposed;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import com.islandrelay.ReplyKeys;
import com.islandrelay.Secure;

import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

/**
 * libxposed API 102 入口（星流同款规范）。
 *
 * 为什么不用老的 de.robv.android.xposed.IXposedHookLoadPackage：
 *   实测 LSPosed 2.2.2 上老接口的模块没有被加载（modules_*.log 里 0 条记录）。
 *   星流自己的 META-INF/xposed/module.prop 写的是 minApiVersion=102 /
 *   targetApiVersion=102，走的是 libxposed 新规范。这里对齐同一套。
 *
 * 补丁内容与老入口一致：给微信/QQ 通知补一个带 RemoteInput 的 action，
 * 让星流（com.astraflow.tool）的通知分支走内联输入行，而不是浮窗回复。
 */
public final class IslandRelayModule extends XposedModule {

    private static final String TAG = com.islandrelay.BuildConfig.DEBUG ? "IslandRelay" : "System";

    /**
     * 需要补 RemoteInput 的包。
     *
     * com.islandrelay 放在这里是自检用：投一条不带 RemoteInput 的普通测试通知，
     * 如果 hook 生效，日志会出现 "patched com.islandrelay/... actions 0 -> 1"，
     * 这就是补丁在 systemui 进程里真实执行的铁证，不必等真实 QQ 消息。
     */
    private static final String[] TARGET_PKGS = {
            "com.tencent.mm",
            "com.tencent.mobileqq",
            "com.islandrelay",
            "com.android.mms",
            "org.telegram.messenger",
    };

    private static final String REPLY_LABEL = "回复";

    private static volatile Context sCtx;

    /** system_server 自己的 NotificationListener 实例（如果能拿到）。 */
    private static volatile Object sListenerRef;

    /** 当前是不是在 system_server 进程里。 */
    private static volatile boolean sSystemServer = false;

    /** notify hook 是否已在本进程挂上（CAS 幂等：onModuleLoaded 与 onPackageLoaded 只允许一处生效）。 */
    private static final java.util.concurrent.atomic.AtomicBoolean sNotifyHooked =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    public IslandRelayModule() {
        super();
    }

    @Override
    public void onModuleLoaded(XposedModuleInterface.ModuleLoadedParam param) {
        log(Log.INFO, TAG, "module loaded (libxposed api " + getApiVersion() + ")");

        // ── QQ 发送通道的启动改到 onPackageLoaded 里 ──
        // onModuleLoaded 时 /proc/self/cmdline 还是 <pre-initialized>，
        // 判断不出当前是不是 QQ 主进程；只有 onPackageLoaded 才可靠。

        // 方案 A：在 system_server 进程里，onPackageLoaded 永远不会收到 "android"，
        // 只会收到它内部加载的各种子包（com.android.providers.settings 等）。
        // 所以探针必须在模块加载时就把当前 classloader 存下来并试一次。
        try {
            ClassLoader cl = IslandRelayModule.class.getClassLoader();
            String host = detectHostProcess();
            log(Log.WARN, TAG, "onModuleLoaded host=" + host
                    + " cl=" + (cl == null ? "null" : cl.getClass().getSimpleName()));
            if ("system_server".equals(host)) {
                log(Log.WARN, TAG, "=== IN SYSTEM_SERVER - probing now ===");
                sSystemServer = true;
                probeSystemServer(cl);
            }
            // 只有 IM 主进程挂 notify / PendingIntent 抓取 hook。
            // :MSF（长连接与安全心跳）、:video、ilink 等子进程既不发聊天通知也不持有
            // QQAppInterface，给它们挂通知 hook 只有暴露面没有收益；这些进程仍由
            // onPackageLoaded 保留 EnvSpoof（MSF 内确实存在环境检测）。
            if ("com.tencent.mobileqq".equals(host) || "com.tencent.mm".equals(host)) {
                if (sNotifyHooked.compareAndSet(false, true)) {
                    log(Log.WARN, TAG, "=== IM MAIN PROCESS " + host + " - hooking notify ===");
                    hookNotifyTopLevel(host, cl);
                    if ("com.tencent.mobileqq".equals(host)) hookPendingIntent(host, cl);
                } else {
                    log(Log.INFO, TAG, "notify hook already installed in " + host);
                }
            } else if (host.startsWith("com.tencent.mobileqq") || host.startsWith("com.tencent.mm")) {
                log(Log.INFO, TAG, "IM subprocess " + host + " -> EnvSpoof only (no notify hook)");
            }
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "onModuleLoaded probe fail: " + t);
        }
    }

    /** 判断当前进程是不是 system_server。 */
    private static String detectHostProcess() {
        try {
            // 读 /proc/self/cmdline 是最直接的办法
            java.io.FileInputStream in = new java.io.FileInputStream("/proc/self/cmdline");
            byte[] buf = new byte[128];
            int n = in.read(buf);
            in.close();
            if (n <= 0) return "?";
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < n; i++) {
                if (buf[i] == 0) break;
                sb.append((char) (buf[i] & 0xFF));
            }
            return sb.toString();
        } catch (Throwable t) {
            return "err:" + t.getClass().getSimpleName();
        }
    }

    @Override
    public void onPackageLoaded(XposedModuleInterface.PackageLoadedParam param) {
        String pkg = param.getPackageName();

        // 方案 A：system_server 进程里，用 com.android.server.* 包的 classloader。
        // onModuleLoaded 时 classloader 还是 LSPosed 的内存 dex（p1），
        // 看不到 com.android.server.*；到 package loaded 阶段才是真 classloader。
        if (pkg != null && pkg.startsWith("com.android.server")) {
            log(Log.WARN, TAG, "system_server pkg loaded: " + pkg + " -> installing NMS hook");
            sSystemServer = true;
            ClassLoader cl = param.getDefaultClassLoader();
            probeSystemServer(cl);
            hookNmsEnqueue(cl);
        }

        // 目标应用进程：EnvSpoof 在所有 QQ 进程安装（:MSF 里确实有环境检测），
        // 但 notify / PendingIntent 抓取只在主进程安装。
        if ("com.tencent.mobileqq".equals(pkg) || "com.tencent.mm".equals(pkg)) {
            String proc = detectHostProcess();
            boolean mainProc = pkg.equals(proc);
            log(Log.WARN, TAG, "target app loaded: " + pkg + " proc=" + proc + " main=" + mainProc);

            // v2.17：先装环境伪装，再启动 QQEntry / 通知 hook。QQ 启动早期就会做环境探测，
            // EnvSpoof 越早生效越好；实测原先比 QTool 早约 0.7s，这里再提前到包加载第一步。
            try {
                com.islandrelay.EnvSpoof.setXposedInterface(this);
                com.islandrelay.EnvSpoof.setHostClassLoader(param.getDefaultClassLoader());
                com.islandrelay.EnvSpoof.install();
            } catch (Throwable t) {
                log(Log.ERROR, TAG, "EnvSpoof install fail: " + t);
            }

            if ("com.tencent.mobileqq".equals(pkg) && mainProc) {
                try {
                    com.islandrelay.qqsend.QQEntry.boot(pkg, param.getDefaultClassLoader());
                } catch (Throwable t) {
                    log(Log.ERROR, TAG, "QQEntry.boot fail: " + t);
                }
            }

            if (mainProc) {
                // notify / PendingIntent hook 只装一次（CAS 守卫）。
                if (sNotifyHooked.compareAndSet(false, true)) {
                    hookPendingIntent(pkg, param.getDefaultClassLoader());
                    hookNotifyTopLevel(pkg, param.getDefaultClassLoader());
                }
            } else {
                log(Log.INFO, TAG, "subprocess " + proc + " -> EnvSpoof only (no notify hook)");
            }
        }

        log(Log.INFO, TAG, "package loaded: " + pkg);

        if (!"com.android.systemui".equals(pkg)) return;

        ClassLoader cl = param.getDefaultClassLoader();

        captureContext(cl);
        hookGetNotification(cl);
        hookOnPosted(cl);
    }

    /**
     * 方案 A 核心：在 NMS 的 enqueueNotificationInternal 上挂缓存 hook。
     *
     * 为何能拿到 PendingIntent：
     *   NMS 就是通知入队的地方，那一刻它持有目标应用原样的 Notification，
     *   PendingIntent 从未离开过这个进程。缓存下来的 actions 可以随时 send()。
     *
     * 选参参数为 12 的重载（最完整那个）。
     */
    private void hookNmsEnqueue(ClassLoader cl) {
        try {
            Class<?> nms = null;
            for (ClassLoader c : new ClassLoader[]{
                    cl, ClassLoader.getSystemClassLoader(),
                    Thread.currentThread().getContextClassLoader(),
                    IslandRelayModule.class.getClassLoader()}) {
                if (c == null) continue;
                try {
                    nms = Class.forName("com.android.server.notification.NotificationManagerService", false, c);
                    break;
                } catch (Throwable ignored) {
                }
            }
            if (nms == null) {
                log(Log.ERROR, TAG, "hookNmsEnqueue: NMS not found");
                return;
            }

            Method target = null;
            java.util.List<String> sigs = new java.util.ArrayList<>();
            for (Method m : nms.getDeclaredMethods()) {
                if (!"enqueueNotificationInternal".equals(m.getName())) continue;
                StringBuilder sg = new StringBuilder("(");
                for (Class<?> pt : m.getParameterTypes()) {
                    if (sg.length() > 1) sg.append(',');
                    sg.append(pt.getSimpleName());
                }
                sg.append(")");
                sigs.add(sg.toString());
                // 特征匹配：优先 12 参（完整重载），否则选参数最多的一个
                if (m.getParameterCount() == 12) {
                    target = m;
                } else if (target == null || m.getParameterCount() > target.getParameterCount()) {
                    target = m;
                }
            }
            if (target == null) {
                log(Log.ERROR, TAG, "hookNmsEnqueue: enqueueNotificationInternal not found");
                return;
            }
            target.setAccessible(true);
            final Method fm = target;
            final int pc = fm.getParameterCount();
            log(Log.WARN, TAG, "installing NMS enqueue hook, params=" + pc
                    + " selected=" + fm.getName() + " candidates=" + sigs.size()
                    + (sigs.isEmpty() ? "" : " sigs=" + sigs));

            hook(fm).intercept(chain -> {
                Object ret = chain.proceed();
                try {
                    captureFromEnqueueArgs(chain, pc);
                } catch (Throwable t) {
                    log(Log.WARN, TAG, "enqueue capture fail: " + t);
                }
                return ret;
            });
            log(Log.WARN, TAG, "=== NMS ENQUEUE HOOK INSTALLED ===");
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "hookNmsEnqueue fail: " + t);
        }
    }

    /**
     * 从 enqueue 的参数里取 Notification，把带 RemoteInput 的 actions 缓存。
     *
     * 实测参数表（ColorOS / Android 15）：
     *   0:String(pkg) 1:String(tag) 2:Integer(userId) 3:Integer(id)
     *   4:null 5:Integer 6:Notification  7:Integer 8:Boolean
     *   9:PostNotificationTracker 10:Boolean 11:Boolean
     *
     * 注意：不能用 instanceof Notification 判断——
     *   插件里的 Notification 引用与 system_server 里的不是同一个 Class 对象，
     *   instanceof 恒为 false。改按类名判断。
     */
    private void captureFromEnqueueArgs(io.github.libxposed.api.XposedInterface.Chain chain, int pc) {
        Object nObj = chain.getArg(6);
        String cls6 = nObj == null ? "null" : nObj.getClass().getName();
        log(Log.INFO, TAG, "[NMS] arg6=" + cls6);

        if (nObj == null) {
            for (int i = 0; i < pc; i++) {
                Object a = chain.getArg(i);
                if (a == null) continue;
                String cn = a.getClass().getName();
                if (cn.endsWith("android.app.Notification")) { nObj = a; break; }
            }
        }
        if (nObj == null) return;
        String cn = nObj.getClass().getName();
        if (!cn.endsWith("android.app.Notification")) {
            log(Log.INFO, TAG, "[NMS] not-notification class=" + cn);
            return;
        }

        try {
            String pkg = String.valueOf(chain.getArg(0));
            String tag = chain.getArg(1) == null ? null : String.valueOf(chain.getArg(1));
            int id = chain.getArg(3) instanceof Integer ? (Integer) chain.getArg(3) : -1;

            Object[] actions = readActions(nObj);
            int len = actions == null ? -1 : actions.length;
            if (len < 0) {
                // 只列非 static 的实例字段，这才是真正的数据成员
                StringBuilder sb = new StringBuilder();
                Class<?> cc = nObj.getClass();
                int guard = 0;
                while (cc != null && guard++ < 3) {
                    for (java.lang.reflect.Field f : cc.getDeclaredFields()) {
                        if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                        sb.append(f.getName()).append('(').append(f.getType().getSimpleName()).append(") ");
                    }
                    cc = cc.getSuperclass();
                }
                log(Log.INFO, TAG, "[NMS] INSTFIELDS " + sb);
            }
            log(Log.INFO, TAG, "[NMS] act=" + len + " pkg=" + pkg + "/" + id);
            if (actions == null || actions.length == 0) return;

            // 逐个 action 看有没有 RemoteInput（多路兜底：getRemoteInputs / ri 字段）
            int riCount = 0;
            for (Object a : actions) {
                if (a == null) continue;
                Object ris = callNoArg(a, "getRemoteInputs");
                if (ris == null) ris = readField(a, "mRemoteInputs");
                if (ris == null) ris = readField(a, "remoteInputs");
                if (ris instanceof Object[] && ((Object[]) ris).length > 0) riCount++;
            }
            log(Log.INFO, TAG, "[NMS] act=" + actions.length + " ri=" + riCount
                    + " pkg=" + pkg + "/" + id);
            if (riCount == 0) return;

            log(Log.WARN, TAG, "[NMS] CACHE " + pkg + "/" + id + " tag=" + tag
                    + " actions=" + actions.length + " ri=" + riCount);
            storeActions(pkg, tag, id, actions);
        } catch (Throwable t) {
            log(Log.WARN, TAG, "[NMS] capture fail: " + t);
        }
    }

    /** 全局缓存：key -> actions 数组（跨包共享，供发送时取）。 */
    private static final java.util.HashMap<String, Object[]> sNmsCache = new java.util.HashMap<>();

    // ───────────────────── 反射工具（多路兜底） ─────────────────────

    /** 读 actions：逐字段尝试并输出异常原因。 */
    private Object[] readActions(Object n) {
        if (n == null) return null;
        Class<?> c = n.getClass();
        int guard = 0;
        while (c != null && guard++ < 6) {
            java.lang.reflect.Field[] fs;
            try {
                fs = c.getDeclaredFields();
            } catch (Throwable t) {
                log(Log.WARN, TAG, "getDeclaredFields fail at " + c.getName() + ": " + t);
                c = c.getSuperclass();
                continue;
            }
            for (java.lang.reflect.Field f : fs) {
                if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                String fn = f.getName();
                String tn = f.getType().getSimpleName();
                if (!"actions".equals(fn) && !tn.contains("Action")) continue;
                try {
                    f.setAccessible(true);
                    Object v = f.get(n);
                    log(Log.INFO, TAG, "[READ] " + fn + ":" + tn + " = "
                            + (v == null ? "null" : v.getClass().getSimpleName()
                               + "/" + java.lang.reflect.Array.getLength(v)));
                    if (v instanceof Object[]) {
                        Object[] arr = (Object[]) v;
                        if (arr.length > 0) return arr;
                    }
                } catch (Throwable t) {
                    log(Log.WARN, TAG, "[READ] " + fn + " fail: " + t.getClass().getSimpleName()
                            + " " + t.getMessage());
                }
            }
            c = c.getSuperclass();
        }
        return null;
    }

    /** 扫描实例字段，找类型名匹配的数组字段。 */
    private static Object[] scanByType(Object obj, String typeHint) {
        Class<?> c = obj.getClass();
        int guard = 0;
        while (c != null && guard++ < 6) {
            try {
                for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                    if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                    String tn = f.getType().getSimpleName();
                    String tn2 = f.getType().getName();
                    if (!tn.contains(typeHint) && !tn2.contains("$Action")) continue;
                    try {
                        f.setAccessible(true);
                        Object v = f.get(obj);
                        if (v instanceof Object[]) {
                            Object[] arr = (Object[]) v;
                            if (arr.length > 0) {
                                return arr;
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }
            c = c.getSuperclass();
        }
        return null;
    }

    /** 沿类链找字段，public / declared / 全遍历 三级兼试。 */
    private static Object readField(Object obj, String name) {
        if (obj == null) return null;
        Class<?> c = obj.getClass();
        int guard = 0;
        while (c != null && guard++ < 6) {
            // 1. public 字段
            try {
                java.lang.reflect.Field f = c.getField(name);
                f.setAccessible(true);
                return f.get(obj);
            } catch (NoSuchFieldException ignored) {
            } catch (Throwable t) {
                return null;
            }
            // 2. declared
            try {
                java.lang.reflect.Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(obj);
            } catch (NoSuchFieldException ignored) {
            } catch (Throwable t) {
                return null;
            }
            // 3. 全遍历按名字匹配（跨 ClassLoader 时 getDeclaredField 可能不可靠）
            try {
                for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                    if (name.equals(f.getName())) {
                        f.setAccessible(true);
                        return f.get(obj);
                    }
                }
            } catch (Throwable ignored) {
            }
            c = c.getSuperclass();
        }
        return null;
    }

    /** 无参反射调用，沿类链找方法。 */
    private static Object callNoArg(Object obj, String name) {
        if (obj == null) return null;
        java.lang.reflect.Method m = findNoArg(obj.getClass(), name);
        if (m == null) return null;
        try {
            m.setAccessible(true);
            return m.invoke(obj);
        } catch (Throwable t) {
            return null;
        }
    }

    private static java.lang.reflect.Method findNoArg(Class<?> c, String name) {
        while (c != null) {
            try {
                return c.getDeclaredMethod(name);
            } catch (NoSuchMethodException e) {
                c = c.getSuperclass();
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }

    private static synchronized void storeActions(String pkg, String tag, int id, Object[] actions) {
        if (pkg == null) return;
        if (sNmsCache.size() > 64) sNmsCache.clear();
        sNmsCache.put(pkg, actions);
        sNmsCache.put(pkg + "/" + id + "/" + tag, actions);
    }

    /** 供 system_server 侧的发送广播使用。 */
    static synchronized Object[] getNmsActions(String pkg) {
        return pkg == null ? null : sNmsCache.get(pkg);
    }

    /**
     * 最高层 hook：应用进程调用 NotificationManager.notify() 时抓取。
     *
     * 实测结论：
     *   QQ 的 notify() 里传的 Notification，actions 字段能读到；
     *   但若操作不完整（比如只在 :remotecontrol 子进程挂上），收不到通知。
     *
     * 因此本方法同时做两件事：
     *   1. 尝试将 actions 序列化为可跨进程传递的形式（PendingIntent 本就不能跨进程，
     *      所以这里只记录“这个包有带 RemoteInput 的通知”，并保存 resultKey/label 等元数据）。
     *   2. 若同进程内能直接 send，则直接发。
     */
    private static volatile boolean sPiHooked = false;

    /**
     * 在 QQ 进程内 hook PendingIntent.getActivity/getBroadcast，抓取 contentIntent 的 extras
     * （action=com.tencent.mobileqq.action.MAINACTIVITY 时带 key_uin / troopuin / chatType 等），
     * 存入 NotifIntentStore，供后续通知 notify 时按标题+正文关联。
     */
    private void hookPendingIntent(String pkg, ClassLoader cl) {
        if (sPiHooked) return;
        sPiHooked = true;
        try {
            Class<?> piCls = cl.loadClass("android.app.PendingIntent");
            int hooked = 0;
            for (Method m : piCls.getDeclaredMethods()) {
                String n = m.getName();
                if (!"getActivity".equals(n) && !"getActivities".equals(n)
                        && !"getBroadcast".equals(n) && !"getService".equals(n)
                        && !"getForegroundService".equals(n)) continue;
                Class<?>[] ps = m.getParameterTypes();
                int intentIdx = -1;
                for (int i = 0; i < ps.length; i++) {
                    if (ps[i] != null && "android.content.Intent".equals(ps[i].getName())) {
                        intentIdx = i;
                        break;
                    }
                }
                final boolean isArray = intentIdx >= 0 && ps[intentIdx].isArray();
                if (intentIdx < 0) continue;
                final int idx = intentIdx;
                m.setAccessible(true);
                hook(m).intercept(chain -> {
                    Object ret = chain.proceed();
                    try {
                        Object arg = chain.getArg(idx);
                        Intent in = null;
                        if (arg instanceof Intent) {
                            in = (Intent) arg;
                        } else if (arg instanceof Intent[]) {
                            Intent[] arr = (Intent[]) arg;
                            if (arr.length > 0) in = arr[arr.length - 1];
                        }
                        if (in != null) {
                            String act = in.getAction();
                            if (act != null && (act.contains("MAINACTIVITY")
                                    || act.contains("notification") || act.contains("open_chat"))) {
                                String dump = dumpIntentExtras(in);
                                com.islandrelay.qqsend.NotifIntentStore.rememberIntent(dump);
                                Log.i(TAG, "PI_CAPTURE act=" + act + " " + dump);
                            }
                        }
                    } catch (Throwable t) {
                        Log.w(TAG, "PI_CAPTURE fail: " + t);
                    }
                    return ret;
                });
                hooked++;
            }
            log(Log.WARN, TAG, "hookPendingIntent installed count=" + hooked);
        } catch (Throwable t) {
            log(Log.WARN, TAG, "hookPendingIntent fail: " + t);
        }
    }

    /** 把 Intent 的 extras 全量转成单行文本（key=value）。 */
    private static String dumpIntentExtras(Intent in) {
        StringBuilder sb = new StringBuilder();
        try {
            android.os.Bundle b = in.getExtras();
            if (b == null) return "extras=null";
            for (String k : b.keySet()) {
                Object v = b.get(k);
                sb.append(k).append('=').append(v == null ? "null" : String.valueOf(v)).append(';');
            }
        } catch (Throwable t) {
            sb.append("err=").append(t);
        }
        return sb.toString();
    }

    private void hookNotifyTopLevel(String pkg, ClassLoader cl) {
        try {
            Class<?> nmCls = cl.loadClass("android.app.NotificationManager");
            for (Method m : nmCls.getDeclaredMethods()) {
                String n = m.getName();
                if (!"notify".equals(n) && !"notifyAsPackage".equals(n)) continue;
                Class<?>[] ps = m.getParameterTypes();
                boolean hasNotif = false;
                for (Class<?> p : ps) {
                    if (p != null && "android.app.Notification".equals(p.getName())) { hasNotif = true; break; }
                }
                if (!hasNotif) continue;
                m.setAccessible(true);
                final Method fm = m;
                final int pc = ps.length;
                log(Log.WARN, TAG, "installing notify hook on " + pkg + " sig=" + m);
                hook(fm).intercept(chain -> {
                    try {
                        for (int i = 0; i < pc; i++) {
                            Object a = chain.getArg(i);
                            if (a == null) continue;
                            if (!a.getClass().getName().endsWith("android.app.Notification")) continue;
                            // 把最近捕获的 MAINACTIVITY contentIntent extras 按通知 id/标题+正文绑定
                            try {
                                Notification nn = (Notification) a;
                                if (nn.extras != null) {
                                    CharSequence t = nn.extras.getCharSequence(Notification.EXTRA_TITLE);
                                    CharSequence x = nn.extras.getCharSequence(Notification.EXTRA_TEXT);
                                    int nid = -1;
                                    for (int j = 0; j < pc; j++) {
                                        Object o = chain.getArg(j);
                                        if (o instanceof Integer && (Integer) o > 0) { nid = (Integer) o; break; }
                                    }
                                    com.islandrelay.qqsend.NotifIntentStore.bindNotification(
                                            nid,
                                            t == null ? null : t.toString(),
                                            x == null ? null : x.toString(),
                                            nn.when);
                                }
                            } catch (Throwable ignored) {}
                            Object[] acts = readActions(a);
                            int len = acts == null ? -1 : acts.length;
                            log(Log.INFO, TAG, "[TOP] " + pkg + " arg" + i + " act=" + len);
                            if (acts != null && acts.length > 0) {
                                String tag = null;
                                int nid = -1;
                                for (int j = 0; j < pc; j++) {
                                    Object o = chain.getArg(j);
                                    if (o instanceof String) {
                                        String s = (String) o;
                                        if (s.indexOf('.') > 0) { /* pkg arg, ignore */ }
                                        else if (tag == null) tag = s;
                                    } else if (o instanceof Integer) {
                                        int v = (Integer) o;
                                        if (nid < 0 && v > 0) nid = v;
                                    }
                                }
                                storeActions(pkg, tag, nid, acts);
                                log(Log.WARN, TAG, "[TOP] CACHE " + pkg + "/" + nid + " actions=" + acts.length);
                                break;
                            }
                        }
                    } catch (Throwable t) {
                        log(Log.WARN, TAG, "top capture fail: " + t);
                    }
                    return chain.proceed();
                });
            }
        } catch (Throwable t) {
            log(Log.WARN, TAG, "hookNotifyTopLevel fail (" + pkg + "): " + t);
        }
    }

    /**
     * system_server 探针：只验证能否反射访问 NotificationManagerService，
     * 不 hook、不修改、不拦截。
     */
    private void probeSystemServer(ClassLoader cl) {
        try {
            Class<?> nms = null;
            Throwable last = null;

            // 多路 hi 尝试：传入的 cl -> 系统 cl -> 当前线程 cl -> Class.forName
            ClassLoader[] cands = new ClassLoader[] {
                    cl,
                    ClassLoader.getSystemClassLoader(),
                    Thread.currentThread().getContextClassLoader(),
                    IslandRelayModule.class.getClassLoader(),
            };
            for (ClassLoader c : cands) {
                if (c == null) continue;
                try {
                    nms = Class.forName("com.android.server.notification.NotificationManagerService", false, c);
                    log(Log.WARN, TAG, "probe: NMS found via " + c.getClass().getSimpleName()
                            + " -> " + nms.getName());
                    break;
                } catch (Throwable t) {
                    last = t;
                }
            }
            if (nms == null) {
                log(Log.ERROR, TAG, "probe: NMS not found in any classloader, last=" + last);
                return;
            }

            Method[] ms = nms.getDeclaredMethods();
            int enqueue = 0;
            for (Method m : ms) {
                if ("enqueueNotificationInternal".equals(m.getName())) {
                    enqueue++;
                    log(Log.WARN, TAG, "probe: found " + m.getName()
                            + " params=" + m.getParameterCount());
                }
            }
            log(Log.WARN, TAG, "probe: enqueueNotificationInternal count=" + enqueue);

            Class<?> lp = cl.loadClass("com.android.server.notification.NotificationRecord");
            log(Log.WARN, TAG, "probe: NotificationRecord loaded, methods="
                    + lp.getDeclaredMethods().length);

            log(Log.WARN, TAG, "=== PROBE OK - system_server hookable ===");
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "probe fail: " + t);
        }
    }

    /** 抓 Application.attach(Context) 拿 systemui 的 Context。 */
    private void captureContext(ClassLoader cl) {
        try {
            Class<?> appCls = cl.loadClass("android.app.Application");
            Method attach = appCls.getDeclaredMethod("attach", Context.class);
            attach.setAccessible(true);
            hook(attach).intercept(chain -> {
                Object r = chain.proceed();
                Object a0 = chain.getArg(0);
                if (a0 instanceof Context) {
                    sCtx = (Context) a0;
                    log(Log.INFO, TAG, "captured systemui context");
                    // context 拿到后才注册发送广播（时机依赖，避免注册时 sCtx 为空）
                    hookSendReceiver();
                }
                return r;
            });
        } catch (Throwable t) {
            log(Log.WARN, TAG, "attach hook fail: " + t);
        }
    }

    /**
     * 主注入点：StatusBarNotification.getNotification()。
     *
     * 所有消费者（星流的通知特性、systemui 渲染、我们自己的 NLS）拿到的都是
     * 这个方法返回的对象，改一次全局可见。这比 hook onNotificationPosted 稳，
     * 因为星流自己也 hook 了那里，先后顺序不可控。
     */
    private void hookGetNotification(ClassLoader cl) {
        try {
            Class<?> sbn = cl.loadClass("android.service.notification.StatusBarNotification");
            final Method getNotif = sbn.getDeclaredMethod("getNotification");
            final Method getPkg = sbn.getMethod("getPackageName");
            final Method getId = sbn.getMethod("getId");
            final Method getTag = sbn.getMethod("getTag");
            getNotif.setAccessible(true);

            hook(getNotif).intercept(chain -> {
                Object ret = chain.proceed();
                if (!(ret instanceof Notification)) return ret;
                try {
                    Object self = chain.getThisObject();
                    String pkg = (String) getPkg.invoke(self);
                    // 诊断：只在 debug 包里跑。release 下 describeActions 会为每个 action
                    // 调 getCreatorPackage()（Binder 往返），每条通知读一次纯属浪费，
                    // 而且日志内容（peerUin/会话名）不该出现在 release。
                    if (com.islandrelay.BuildConfig.DEBUG && pkg != null && pkg.startsWith("com.tencent")) {
                        Notification diag = (Notification) ret;
                        Log.i(TAG, "READ " + pkg + "/" + getId.invoke(self)
                                + " tag=" + getTag.invoke(self)
                                + " actions=" + (diag.actions == null ? 0 : diag.actions.length)
                                + " ri=" + (hasRemoteInput(diag) ? 1 : 0)
                                + " " + describeActions(diag, pkg));
                    }
                    if (!targeted(pkg)) return ret;
                    Notification n = (Notification) ret;
                    int id = (Integer) getId.invoke(self);
                    String tag = (String) getTag.invoke(self);
                    boolean hadRi = hasRemoteInput(n);

                    // 关键：QQ 会先用带 reply action 的通知投递，再立刻用
                    // 不带 action 的版本覆盖同一个 key。我们读到的往往是覆盖后那份。
                    // 所以按 key 记住最后一次见到的带 RemoteInput 的 actions，
                    // 后来被覆盖成 actions=0 时把它补回去。
                    String key = pkg + "/" + id + "/" + tag;
                    if (hadRi) {
                        Notification.Action[] foreign = filterForeign(n.actions, pkg);
                        if (foreign != null) {
                            rememberActions(key, foreign);
                            rememberActions(pkg + "/latest", foreign);
                        }
                    } else {
                        Notification.Action[] cached = recallActions(key);
                        if (cached != null && cached.length > 0) {
                            n.actions = cached;
                            hadRi = true;
                            Log.i(TAG, "restored actions " + key + " -> " + cached.length);
                        }
                    }

                    // 即使通知本身已带 RemoteInput（新版 QQ 原生就带），
                    // 仍要补消息形态标记：星流按 category / shortcutId 判分支，
                    // 缺这两样就走浮窗回复，而不是内联输入行。
                    patchCategory(n, pkg, id, tag);
                    if (hadRi) return ret;
                    patch(pkg, id, tag, n);
                } catch (Throwable t) {
                    log(Log.WARN, TAG, "getNotification patch fail: " + t);
                }
                return ret;
            });
            log(Log.INFO, TAG, "hook installed on StatusBarNotification.getNotification");
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "getNotification hook install fail: " + t);
        }
    }

    /** 兜底：通知从 NotificationListener 流进来时也补一次。 */
    private void hookOnPosted(ClassLoader cl) {
        try {
            Class<?> cls = cl.loadClass("com.android.systemui.statusbar.NotificationListener");
            Method m = null;
            for (Method mm : cls.getDeclaredMethods()) {
                if ("onNotificationPosted".equals(mm.getName())) { m = mm; break; }
            }
            if (m == null) {
                log(Log.WARN, TAG, "onNotificationPosted not found");
                return;
            }
            final Method fm = m;
            fm.setAccessible(true);
            hook(fm).intercept(chain -> {
                try {
                    // 存下 systemui 自己的 NotificationListener 实例。
                    // 它是 NLS 宿主，getActiveNotifications() 返回的对象带真 PendingIntent，
                    // 用于在 systemui 重启后补缓存（那时 onPosted 不会再触发）。
                    Object self = chain.getThisObject();
                    if (self != null) sListenerRef = self;

                    Object sbnObj = chain.getArg(0);
                    if (sbnObj != null) {
                        Class<?> sbnCls = sbnObj.getClass();
                        String pkg = (String) sbnCls.getMethod("getPackageName").invoke(sbnObj);
                        if (targeted(pkg)) {
                            Notification n = (Notification)
                                    sbnCls.getMethod("getNotification").invoke(sbnObj);
                            if (n != null) {
                                int id = (Integer) sbnCls.getMethod("getId").invoke(sbnObj);
                                String tag = (String) sbnCls.getMethod("getTag").invoke(sbnObj);

                                // ── 先记录原始值，再动手。补丁一旦执行就无法再看到原貌。 ──
                                int rawN = n.actions == null ? 0 : n.actions.length;
                                String rawDetail = describeActions(n, pkg);
                                log(Log.INFO, TAG, "RAW " + pkg + "/" + id + " tag=" + tag
                                        + " actions=" + rawN + " " + rawDetail);

                                // 只缓存「不是我们自己补的」那些 action。
                                // 判据：actionIntent 指向 com.islandrelay 的就是我们加的假通道，
                                // 缓存它会导致每次 send 都绕回自己，看起来像成功实际什么都没发。
                                Notification.Action[] own = filterForeign(n.actions, pkg);
                                if (own != null && own.length > 0) {
                                    rememberActions(pkg + "/latest", own);
                                    rememberActions(pkg + "/" + id + "/" + tag, own);
                                    log(Log.INFO, TAG, "cached actions onPosted " + pkg
                                            + "/" + id + " n=" + own.length);
                                }
                                patchCategory(n, pkg, id, tag);
                                if (!hasRemoteInput(n)) patch(pkg, id, tag, n);
                            }
                        }
                    }
                } catch (Throwable t) {
                    log(Log.WARN, TAG, "onPosted patch fail: " + t);
                }
                return chain.proceed();
            });
            log(Log.INFO, TAG, "hook installed on NotificationListener.onNotificationPosted");
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "onPosted hook install fail: " + t);
        }
    }

    /**
     * 补消息形态标记。
     *
     * 星流按通知是不是「消息型」决定走内联输入行还是浮窗回复。
     * 判定依据是 Android 标准的三件套：
     *   Notification.category = CATEGORY_MESSAGE
     *   Notification.shortcutId != null （conversation shortcut）
     *   MessagingStyle（可选，部分实现用它判）
     *
     * QQ / 微信的通知是 category=null、shortcutId=null、BigTextStyle，
     * 所以三个条件一个都不满足，必然落进浮窗回复分支。
     *
     * 这里只改内存里的 Notification 对象字段，不发通知、不改原应用。
     */
    private static void patchCategory(Notification n, String pkg, int id, String tag) {
        try {
            boolean changed = false;
            if (!Notification.CATEGORY_MESSAGE.equals(n.category)) {
                n.category = Notification.CATEGORY_MESSAGE;
                changed = true;
            }
            // shortcutId 是 conversation 的身份标识，星流用它区分会话。
            // Notification 上没有公开 setter，只能写隐藏字段 mShortcutId，
            // 顺带清 mShortcutIdBuffer，避免旧缓存值盖住。
            if (n.getShortcutId() == null) {
                String sid = pkg + ":" + (tag == null ? String.valueOf(id) : tag);
                if (setField(n, "mShortcutId", sid) || setField(n, "shortcutId", sid)) {
                    changed = true;
                }
                setField(n, "mShortcutIdBuffer", null);
            }
            if (changed) {
                Log.i(TAG, "flagged message-shape " + pkg + "/" + id
                        + " cat=" + n.category + " sid=" + n.getShortcutId());
            }
        } catch (Throwable t) {
            Log.w(TAG, "patchCategory fail: " + t);
        }
    }

    // ───────────────────── systemui 侧发送 ─────────────────────

    /**
     * systemui 侧直接投递。
     *
     * 为何必须在 systemui 里做：
     *   app 进程的 NLS 拿到的通知是 NMS 通过 binder 序列化的新副本，
     *   不经过 getNotification() 的 hook，所以那边永远 actions=0。
     *   只有 systemui 进程内的对象才持有真正的 PendingIntent。
     */
    /** 缓存 PendingIntent 里 key_peerId 的映射，用于 systemui 侧直接查会话 uid。 */
    private static final java.util.HashMap<String, String> sPeerIdCache = new java.util.HashMap<>();

    /** systemui 侧持有的回环通道 token 与实际端口（由 app 经 root 写入 systemui 私有文件）。 */
    private static volatile String sChannelToken;
    private static volatile int sChannelPort = 47721;
    private static final String SYSUI_CHANNEL_FILE =
            "/data/user_de/0/com.android.systemui/files/.islandrelay_channel";

    /**
     * 从 systemui 私有目录读取 app 写入的通道文件（第一行 token，第二行端口）。
     * 文件属主为 systemui uid、权限 600，普通 App 读不到。
     */
    private static synchronized void loadChannelFile() {
        try {
            java.io.File f = new java.io.File(SYSUI_CHANNEL_FILE);
            if (!f.exists()) return;
            java.io.BufferedReader br = new java.io.BufferedReader(
                    new java.io.InputStreamReader(new java.io.FileInputStream(f),
                            java.nio.charset.StandardCharsets.UTF_8));
            String t = br.readLine();
            String p = br.readLine();
            br.close();
            if (t != null && t.trim().length() >= 32) {
                sChannelToken = t.trim();
            }
            if (p != null) {
                String ps = p.trim();
                if (ps.matches("\\d{2,5}")) {
                    int pv = Integer.parseInt(ps);
                    if (pv > 1024 && pv < 65536) sChannelPort = pv;
                }
            }
            Log.i(TAG, "sysui channel file loaded port=" + sChannelPort
                    + " tokenLen=" + (sChannelToken == null ? 0 : sChannelToken.length()));
        } catch (Throwable t) {
            Log.w(TAG, "loadChannelFile fail: " + t);
        }
    }

    /** 缓存 token 广播 action/extra 名称（与 ChannelAuth 一致，避免 systemui 侧类加载差异）。 */
    private static final String ACTION_SYSUI_TOKEN = "com.islandrelay.SYSUI_TOKEN";
    private static final String PERMISSION_SYSUI_TOKEN = "com.islandrelay.permission.SYSUI_TOKEN";

    /** 通道文件重载节流：>= 1000ms。 */
    private static volatile long sLastChannelReload;
    private static final long CHANNEL_RELOAD_MIN_MS = 1000L;

    /**
     * 需要 token 之前调用：为空就立刻读一次（不受节流限制）。
     * 用在构建 PendingIntent 和回执广播这些「一旦缺 token 就永久失效」的位置。
     */
    private static void ensureChannelToken() {
        if (sChannelToken != null && !sChannelToken.isEmpty()) return;
        loadChannelFile();
    }

    /** 带节流的 loadChannelFile：token 为空或校验失败时触发重读。 */
    private static synchronized boolean reloadChannelIfStale() {
        long now = System.currentTimeMillis();
        if (now - sLastChannelReload < CHANNEL_RELOAD_MIN_MS) return false;
        sLastChannelReload = now;
        loadChannelFile();
        return true;
    }

    /** 校验 auth_token；空或首次失败时按节流重载通道文件后重试一次（应对 token 轮换/刚启动）。 */
    private static boolean verifyAuthToken(String provided) {
        if (provided == null || provided.length() < 16) return false;
        String cached = sChannelToken;
        if (cached != null && Secure.equals(cached, provided)) return true;
        if (reloadChannelIfStale()) {
            String fresh = sChannelToken;
            return fresh != null && Secure.equals(fresh, provided);
        }
        return false;
    }

    /** 兼容旧调用（统一走 Secure.equals）。 */
    private static boolean constantTimeEquals(String a, String b) {
        return Secure.equals(a, b);
    }

    private void hookSendReceiver() {
        try {
            final Context ctx = sCtx;
            if (ctx == null) {
                log(Log.WARN, TAG, "send receiver: no context yet");
                return;
            }
            // 从 systemui 私有文件读取 app(root) 写入的通道 token/端口。
            // 不再接收广播（广播可被同权限应用伪造），私有文件仅 systemui 与 root 可读。
            loadChannelFile();
            android.content.BroadcastReceiver r = new android.content.BroadcastReceiver() {
                @Override
                public void onReceive(android.content.Context c, android.content.Intent intent) {
                    if (intent == null) return;
                    // 动态接收器为 EXPORTED，任何应用都能发送本 action；
                    // 必须校验 auth_token（仅本应用与 systemui 私有文件持有）。
                    // 首次校验失败时按节流重读通道文件后重试（应对 token 轮换 / systemui 刚启动）。
                    String provided = intent.getStringExtra("auth_token");
                    if (!verifyAuthToken(provided)) {
                        log(Log.WARN, TAG, "sysui receiver reject: bad/missing auth token");
                        return;
                    }
                    // goAsync 延长广播生命周期：避免 onReceive 返回后后台线程被降优先级/挂起。
                    final PendingResult pending = goAsync();
                    if (ReplyKeys.ACTION_REPLY_EXEC.equals(intent.getAction())) {
                        // app 主动请求 SystemUI 代发一次回复：原生 RemoteInput 优先，
                        // 失败再走 SystemUI 自己的内核 socket；两条都失败才回执 ERR。
                        final android.content.Context cx = c;
                        final android.content.Intent it = intent;
                        Thread t = new Thread(() -> {
                            String status = ReplyKeys.STATUS_ERR;
                            String reason = "";
                            String reqId = null;
                            try {
                                reqId = it.getStringExtra(ReplyKeys.EXTRA_REQUEST_ID);
                                String pkg = it.getStringExtra(ReplyKeys.EXTRA_PKG);
                                int nid = it.getIntExtra(ReplyKeys.EXTRA_ID, 0);
                                String tag = it.getStringExtra(ReplyKeys.EXTRA_TAG);
                                String conv = it.getStringExtra(ReplyKeys.EXTRA_CONV);
                                String hint = it.getStringExtra(ReplyKeys.EXTRA_HINT);
                                int chatType = it.getIntExtra(ReplyKeys.EXTRA_CHAT_TYPE, 0);
                                String text = it.getStringExtra("text");
                                if (text == null || text.trim().isEmpty()) {
                                    reason = "empty-text";
                                } else {
                                    String body = text.trim();
                                    if (sendNativeForNotification(cx, pkg, nid, tag, body)) {
                                        status = ReplyKeys.STATUS_OK_NATIVE;
                                    } else if ("com.tencent.mobileqq".equals(pkg)
                                            && sysuiKernelSend(cx, conv, body, hint, nid, chatType)) {
                                        status = ReplyKeys.STATUS_OK_KERNEL;
                                    } else {
                                        reason = "no-native-and-kernel";
                                    }
                                }
                            } catch (Throwable e) {
                                reason = "exception:" + e.getClass().getSimpleName();
                                log(Log.WARN, TAG, "reply exec fail: " + e);
                            } finally {
                                replyDone(cx, reqId, status, reason);
                                if (pending != null) pending.finish();
                            }
                        });
                        t.setDaemon(true);
                        t.start();
                        return;
                    }
                    if (ReplyKeys.ACTION_REPLY_RESULT.equals(intent.getAction())) {
                        // Socket 不能在主线程，必须丢到后台线程；处理完再打日志。
                        final android.content.Context cx = c;
                        final android.content.Intent it = intent;
                        Thread t = new Thread(() -> {
                            try {
                                boolean ok = trySysuiDirectReply(cx, it);
                                log(Log.INFO, TAG, "sysui direct reply handled ok=" + ok);
                                if (!ok) {
                                    // 非 QQ 包或 QQ 内核不可用：转发回 app 的 manifest receiver，
                                    // 走原有 ReplyResultReceiver → ReplySender 链路，避免回归。
                                    try {
                                        android.content.Intent fwd = new android.content.Intent(it);
                                        fwd.setPackage("com.islandrelay");
                                        if (sChannelToken != null) {
                                            fwd.putExtra("auth_token", sChannelToken);
                                        }
                                        cx.sendBroadcast(fwd);
                                        log(Log.INFO, TAG, "sysui direct fallback forwarded to app");
                                    } catch (Throwable ignored) {}
                                }
                            } finally {
                                if (pending != null) pending.finish();
                            }
                        });
                        t.setDaemon(true);
                        t.start();
                        return;
                    }
                    final String pkg = intent.getStringExtra("pkg");
                    final String text = intent.getStringExtra("text");
                    Thread t = new Thread(() -> {
                        try {
                            log(Log.INFO, TAG, "send req pkg=" + pkg + " textLen=" + (text == null ? 0 : text.length()));
                            boolean ok = sendFromNmsCache(ctx, pkg, text);
                            if (!ok) {
                                log(Log.INFO, TAG, "nms cache miss, fallback to systemui path");
                                ok = sendFromSystemUi(ctx, pkg, text);
                            }
                            log(Log.INFO, TAG, "send done ok=" + ok);
                        } finally {
                            if (pending != null) pending.finish();
                        }
                    });
                    t.setDaemon(true);
                    t.start();
                }
            };
            android.content.IntentFilter f = new android.content.IntentFilter(
                    "com.islandrelay.SYSUI_SEND");
            f.addAction(ReplyKeys.ACTION_REPLY_RESULT);
            f.addAction(ReplyKeys.ACTION_REPLY_EXEC);
            ctx.registerReceiver(r, f, android.content.Context.RECEIVER_EXPORTED);
            log(Log.INFO, TAG, "sysui send receiver registered");
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "hookSendReceiver fail: " + t);
        }
    }

    /**
     * 在 systemui 进程内接管隆上回复。
     *
     * 背景：ColorOS Hans 会把后台的 com.islandrelay 标记 FROZEN，AMS 以
     * DEFER_BY_OPLUS 无限期挂起发往该应用的 manifest 广播（REPLY_RESULT），
     * cmd activity unfreeze --sticky 也很快被 Hans 重新冻上。
     * 而 systemui 进程稳定常驻、持有 INTERNET 权限，可直接回环连 QQ 内核查会话并发送。
     *
     * 链路：星流岛内回复 → 补丁 RemoteInput PendingIntent →
     *   com.islandrelay.REPLY_RESULT 广播（systemui 动态接收）→
     *   systemui 内 root-shell 经 127.0.0.1:47721 发 TOP + REQ 给 QQ 内核。
     * 若 QQ 内核未响应投递，返回 false 仍回落到原有 app 广播路径。
     */
    private boolean trySysuiDirectReply(Context ctx, android.content.Intent intent) {
        try {
            if (intent == null) return false;
            String pkg = intent.getStringExtra(ReplyKeys.EXTRA_PKG);
            // v2.27：不再限定 QQ。微信等 IM 也让 SystemUI 走原生 RemoteInput 精确发送，
            // 不绕回被 Hans 冻结的宿主 App；非 QQ 不会落入内核分支（见 sysuiReplyNativeFirst）。
            if (pkg == null || pkg.isEmpty()) return false;
            int id = intent.getIntExtra(ReplyKeys.EXTRA_ID, 0);
            String conv = intent.getStringExtra(ReplyKeys.EXTRA_CONV);
            String hint = intent.getStringExtra(ReplyKeys.EXTRA_HINT);
            android.os.Bundle results = android.app.RemoteInput.getResultsFromIntent(intent);
            if (results == null) {
                String act = intent.getAction();
                if (act != null && act.equals(ReplyKeys.ACTION_REPLY_RESULT)
                        && (intent.getStringExtra("pkg") == null
                            || intent.getStringExtra("pkg").isEmpty())) {
                    return false;
                }
            String raw = intent.getStringExtra("text");
                if (raw != null && !raw.trim().isEmpty()) {
                    Log.i(TAG, "sysui direct: reply payload id=" + id
                            + " textLen=" + ReplySenderShorten(raw, 10000).length());
                    return sysuiReplyNativeFirst(ctx, pkg, id, intent.getStringExtra(ReplyKeys.EXTRA_TAG),
                            conv, hint, raw.trim(), intent.getIntExtra(ReplyKeys.EXTRA_CHAT_TYPE, 0));
                }
                return false;
            }
            CharSequence text = results.getCharSequence(ReplyKeys.RESULT_KEY);
            if (text == null || text.toString().trim().isEmpty()) return false;
            String t = text.toString().trim();
            Log.i(TAG, "sysui direct: reply payload id=" + id
                    + " textLen=" + t.length());
            return sysuiReplyNativeFirst(ctx, pkg, id, intent.getStringExtra(ReplyKeys.EXTRA_TAG),
                    conv, hint, t, intent.getIntExtra(ReplyKeys.EXTRA_CHAT_TYPE, 0));
        } catch (Throwable t) {
            Log.w(TAG, "sysui direct reply fail: " + t);
            return false;
        }
    }

    /**
     * 回复投递的统一入口：官方 RemoteInput 优先，失败才降级到 QQ 内核 socket。
     *
     * 这样从通知动作进入的回复也走官方通道，避免无条件裸调 IKernelMsgService.sendMsg
     * 那种与无头协议机器人重叠的行为特征。
     */
    private boolean sysuiReplyNativeFirst(Context ctx, String pkg, int notifId, String tag,
                                          String conv, String hint, String text, int chatType) {
        if (sendNativeForNotification(ctx, pkg, notifId, tag, text)) {
            Log.i(TAG, "sysui direct: delivered via native RemoteInput");
            return true;
        }
        if (!"com.tencent.mobileqq".equals(pkg)) return false;
        Log.i(TAG, "sysui direct: native miss, falling back to QQ kernel");
        return sysuiKernelSend(ctx, conv, text, hint, notifId, chatType);
    }

    private static String ReplySenderShorten(String s, int n) {
        if (s == null) return "";
        return s.length() <= n ? s : s.substring(0, n) + "…";
    }

    /**
     * 只走通知自带的原生 RemoteInput（官方通道），不碰 QQ 内核。
     *
     * 查找顺序：按 key 精确命中 → pkg/latest → 重新枚举 NLS 活动通知再取一次。
     * 只有「非我方注入、有 actionIntent、带 RemoteInput」的 action 才算原生通道；
     * send() 正常返回即视为官方受理，调用方不得再发一次内核消息（避免重复/串会话）。
     */
    private boolean sendNativeForNotification(Context ctx, String pkg, int notifId, String tag, String text) {
        if (pkg == null || text == null || text.isEmpty()) return false;
        // 精确 key 优先。IM 包（QQ/微信）严禁回退 pkg + "/latest"：
        // 那份缓存是「最近一条带 RemoteInput 的通知」，多会话并发时会直接把给 A 的
        // 回复发到 B 的会话（v2.26 修复）。取不到精确 key 就返回 false，交给内核兜底。
        Notification.Action[] cached = recallActions(pkg + "/" + notifId + "/" + tag);
        if (cached == null || cached.length == 0) {
            refreshFromActive(pkg, notifId, tag);
            cached = recallActions(pkg + "/" + notifId + "/" + tag);
        }
        if (cached == null || cached.length == 0) {
            if (isImPackage(pkg)) {
                log(Log.WARN, TAG, "native reply: no exact-key action for " + pkg + "/" + notifId
                        + ", refusing latest fallback (IM)");
                return false;
            }
            cached = recallActions(pkg + "/latest");
        }
        if (cached == null || cached.length == 0) {
            log(Log.WARN, TAG, "native reply: no actions pkg=" + pkg);
            return false;
        }
        for (Notification.Action a : cached) {
            if (a == null || a.actionIntent == null) continue;
            if (isOurs(a, pkg)) continue;
            RemoteInput[] ris;
            try {
                ris = a.getRemoteInputs();
            } catch (Throwable t) {
                continue;
            }
            if (ris == null || ris.length == 0) continue;
            try {
                android.content.Intent fillIn = new android.content.Intent();
                android.os.Bundle results = new android.os.Bundle();
                for (RemoteInput ri : ris) results.putCharSequence(ri.getResultKey(), text);
                RemoteInput.addResultsToIntent(ris, fillIn, results);
                a.actionIntent.send(ctx, 0, fillIn);
                log(Log.INFO, TAG, "native reply SENT key=" + ris[0].getResultKey()
                        + " pkg=" + pkg + " textLen=" + text.length());
                return true;
            } catch (Throwable t) {
                log(Log.WARN, TAG, "native reply send fail: " + t);
            }
        }
        log(Log.WARN, TAG, "native reply: no usable native action pkg=" + pkg);
        return false;
    }

    /** 回执给 app（ReplyResultReceiver 之外的独立结果通道，避免与入站回复混淆）。 */
    private static void replyDone(Context ctx, String requestId, String status, String reason) {
        try {
            // v2.26：SystemUI 刚启动时可能还没读到通道文件。不回执就会被 ReplyResultReceiver
            // 以「缺 token」丢弃，App 侧白等 12s 超时后又重复发一次内核请求。
            ensureChannelToken();
            android.content.Intent i = new android.content.Intent(ReplyKeys.ACTION_REPLY_DONE);
            i.setPackage("com.islandrelay");
            i.putExtra(ReplyKeys.EXTRA_REQUEST_ID, requestId);
            i.putExtra(ReplyKeys.EXTRA_STATUS, status);
            i.putExtra(ReplyKeys.EXTRA_REASON, reason == null ? "" : reason);
            if (sChannelToken != null) i.putExtra("auth_token", sChannelToken);
            ctx.sendBroadcast(i);
            Log.i(TAG, "reply done req=" + (requestId == null ? "-" : requestId.length())
                    + " status=" + status + " reason=" + reason);
        } catch (Throwable t) {
            Log.w(TAG, "replyDone fail: " + t);
        }
    }

    /**
     * systemui 进程内经 Java Socket 直连 QQ 内核 127.0.0.1:47721
     * （systemui 自身有 INTERNET 权限，不依赖 su）：
     * 1) 先 TOP 按 conv/notifId 查 peerUid；2) 再 REQ 发送。
     */
    private boolean sysuiKernelSend(Context ctx, String conv, String text, String hint, int notifId) {
        return sysuiKernelSend(ctx, conv, text, hint, notifId, 0);
    }

    /**
     * 经内核 socket 发送。
     *
     * v2.26：chatType 不再写死为 1（私聊）。群聊通知如果不带出去，内核会拿私聊
     * Contact 去发，落空或发错目标；由调用方从通知的 EXTRA_CHAT_TYPE 取。
     */
    private boolean sysuiKernelSend(Context ctx, String conv, String text, String hint,
                                    int notifId, int chatType) {
        if (conv == null || conv.trim().isEmpty()) {
            Log.w(TAG, "sysui direct: empty conv, skip");
            return false;
        }
        int ct = (chatType == 1 || chatType == 2) ? chatType : 1;
        String clean = conv.trim().replace("\t", "").replace("\n", "");
        String b64 = android.util.Base64.encodeToString(
                text.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                android.util.Base64.NO_WRAP);

        // 查最近会话 / 发送：命令通道要求首行 AUTH，未带 token 会被 CommandServer 拒绝。
        final String h = hint == null ? "" : hint.replace("\t", "").replace("\n", "");
        // 8 字段格式与 QqSocketSender 对齐：op / chatType / peer / b64 / hint / uid / resolvedType / notifId。
        // 第 8 字段 notifId 让 QQ 侧能查 NotifIntentStore 的 key_peerId，不必靠标题猜会话。
        String resp = sysuiKernelTalk("REQ\t" + ct + "\t" + clean + "\t" + b64
                + "\t" + h + "\t\t" + ct + "\t" + notifId + "\n");
        Log.i(TAG, "sysui direct: REQ resp=" + resp);
        return resp != null && resp.startsWith("OK");
    }

    /**
     * systemui 进程内经 Java Socket 直连 QQ 内核 127.0.0.1:<port>：
     * 连接后先发 AUTH\t<token>\n 再发请求。
     * 端口优先用通道文件里的 sChannelPort；连接失败（Connection refused）时
     * 自动遍历候选端口 47721~47724，避免通道文件端口未及时同步导致回复失败。
     */
    private static String sysuiKernelTalk(String request) {
        // 每次连接前重读通道文件：端口顺延或 token 更新后可立即生效。
        loadChannelFile();
        String token = sChannelToken;
        if (token == null) {
            Log.w(TAG, "sysuiKernelTalk: no channel token yet");
            return "ERR\tno-token";
        }
        int preferred = sChannelPort > 0 ? sChannelPort : 47721;
        int[] candidates = {preferred, 47721, 47722, 47723, 47724};
        String lastErr = null;
        for (int i = 0; i < candidates.length; i++) {
            int port = candidates[i];
            boolean dup = false;
            for (int j = 0; j < i; j++) if (candidates[j] == port) { dup = true; break; }
            if (dup) continue;
            String r = sysuiKernelTalkOnce(token, request, port);
            if (r != null && !"ERR\tconnect-fail".equals(r)) {
                if (sChannelPort != port) {
                    sChannelPort = port;
                    Log.i(TAG, "sysuiKernelTalk: swizzled port -> " + port);
                }
                return r;
            }
            lastErr = r;
            if (i == 0 && sChannelPort == port) {
                // 首选端口失败：继续尝试候选端口
                Log.w(TAG, "sysuiKernelTalk: port " + port + " refused, trying fallbacks");
            }
        }
        return lastErr;
    }

    private static String sysuiKernelTalkOnce(String token, String request, int port) {
        java.net.Socket sock = null;
        try {
            sock = new java.net.Socket();
            sock.connect(new java.net.InetSocketAddress("127.0.0.1", port), 2000);
            sock.setSoTimeout(8000);
            java.io.OutputStream os = sock.getOutputStream();
            os.write(("AUTH\t" + token + "\n" + request)
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            os.flush();
            java.io.BufferedReader br = new java.io.BufferedReader(
                    new java.io.InputStreamReader(sock.getInputStream(), java.nio.charset.StandardCharsets.UTF_8));
            String first = br.readLine();
            if (first == null) return null;
            first = first.trim();
            if (first.startsWith("OK\tauthed")) {
                String second = br.readLine();
                return second == null ? null : second.trim();
            }
            return first;
        } catch (java.net.ConnectException ce) {
            return "ERR\tconnect-fail";
        } catch (Throwable e) {
            Log.w(TAG, "sysuiKernelTalk fail port=" + port + ": " + e);
            return null;
        } finally {
            if (sock != null) try { sock.close(); } catch (Throwable ignored) {}
        }
    }

    /**
     * 在 system_server 里用 NMS 缓存发送（真正带 PendingIntent 的那份）。
     *
     * 优先级最高：NMS 缓存的对象持有从未离开过 system_server 的 PendingIntent。
     */
    private boolean sendFromNmsCache(Context ctx, String pkg, String text) {
        Object[] actions = getNmsActions(pkg);
        if (actions == null || actions.length == 0) {
            log(Log.INFO, TAG, "nms-send: no cache for " + pkg);
            return false;
        }
        for (Object a : actions) {
            if (a == null) continue;
            // 跳过补丁注入的假 RemoteInput（指向 com.islandrelay 自己），避免回环
            if (a instanceof Notification.Action && isOurs((Notification.Action) a, pkg)) continue;
            Object intent = readField(a, "actionIntent");
            if (intent == null) intent = callNoArg(a, "getActionIntent");
            if (intent == null) continue;

            Object risObj = callNoArg(a, "getRemoteInputs");
            if (risObj == null) risObj = readField(a, "mRemoteInputs");
            if (!(risObj instanceof Object[])) continue;
            Object[] ris = (Object[]) risObj;
            if (ris.length == 0) continue;

            try {
                android.content.Intent fillIn = new android.content.Intent();
                android.os.Bundle results = new android.os.Bundle();
                for (Object ri : ris) {
                    Object key = callNoArg(ri, "getResultKey");
                    if (key != null) results.putCharSequence(String.valueOf(key), text);
                }
                addResultsToIntent(ris, fillIn, results);
                sendPendingIntent(intent, ctx, fillIn);
                log(Log.WARN, TAG, "NMS-SENT pkg=" + pkg + " textLen=" + (text == null ? 0 : text.length()));
                return true;
            } catch (Throwable t) {
                log(Log.WARN, TAG, "NMS-SENT fail: " + t);
            }
        }
        return false;
    }

    /** 反射调 RemoteInput.addResultsToIntent。 */
    private static void addResultsToIntent(Object[] ris, android.content.Intent fillIn, android.os.Bundle results) throws Throwable {
        Class<?> cls = Class.forName("android.app.RemoteInput");
        java.lang.reflect.Method m = cls.getMethod("addResultsToIntent",
                android.app.RemoteInput[].class, android.content.Intent.class, android.os.Bundle.class);
        android.app.RemoteInput[] arr = new android.app.RemoteInput[ris.length];
        for (int i = 0; i < ris.length; i++) arr[i] = (android.app.RemoteInput) ris[i];
        m.invoke(null, arr, fillIn, results);
    }

    /** 反射调 PendingIntent.send。 */
    private static void sendPendingIntent(Object pi, android.content.Context ctx, android.content.Intent fillIn) throws Throwable {
        Class<?> cls = Class.forName("android.app.PendingIntent");
        java.lang.reflect.Method m = cls.getMethod("send",
                android.content.Context.class, int.class, android.content.Intent.class);
        m.invoke(pi, ctx, 0, fillIn);
    }

    /** 在 systemui 进程内把文字塞回目标包通知的 RemoteInput。 */
    private boolean sendFromSystemUi(Context ctx, String pkg, String text) {
        if (pkg == null || text == null || text.isEmpty()) return false;
        Notification.Action[] cached = recallActions(pkg + "/latest");
        if (cached == null || cached.length == 0) {
            // 缓存空：可能是 systemui 重启后旧通知没重新投递。
            // 直接向 NLS 宿主枚举现有通知，那份对象带真 PendingIntent。
            log(Log.INFO, TAG, "sysui send: cache miss, enumerating active notifications");
            refreshFromActive(pkg);
            cached = recallActions(pkg + "/latest");
        }
        if (cached == null || cached.length == 0) {
            log(Log.WARN, TAG, "sysui send: still no actions for " + pkg);
            return false;
        }
        if (cached == null || cached.length == 0) {
            log(Log.WARN, TAG, "sysui send: no actions for " + pkg + " even after refresh");
            return false;
        }
        for (Notification.Action a : cached) {
            if (a == null || a.actionIntent == null) continue;
            // 跳过我们自己补的假通道：send 它只会绕回 com.islandrelay 自己，
            // 日志看起来成功，QQ 一无所知。
            if (isOurs(a, pkg)) {
                String creator = "?";
                try {
                    creator = String.valueOf(a.actionIntent.getCreatorPackage());
                } catch (Throwable ignored) {
                }
                log(Log.INFO, TAG, "sysui send: skip own action title=" + a.title
                        + " creator=" + creator);
                continue;
            }
            RemoteInput[] ris;
            try {
                ris = a.getRemoteInputs();
            } catch (Throwable t) {
                continue;
            }
            if (ris == null || ris.length == 0) continue;
            try {
                android.content.Intent fillIn = new android.content.Intent();
                android.os.Bundle results = new android.os.Bundle();
                for (RemoteInput ri : ris) {
                    results.putCharSequence(ri.getResultKey(), text);
                }
                RemoteInput.addResultsToIntent(ris, fillIn, results);
                a.actionIntent.send(ctx, 0, fillIn);
                log(Log.INFO, TAG, "sysui SENT key=" + ris[0].getResultKey() + " textLen=" + text.length());
                return true;
            } catch (Throwable t) {
                log(Log.WARN, TAG, "sysui send fail: " + t);
            }
        }
        return false;
    }

    /**
     * 从 systemui 自己的 NLS 宿主枚举活动通知，把带 RemoteInput 的 actions 缓存下来。
     *
     * 为何需要：systemui 重启后，之前已存在的通知不会重新触发 onPosted，
     * 缓存会是空的。这时直接从 NLS 宿主取一份——那份对象带真 PendingIntent。
     */
    private void refreshFromActive(String pkg) {
        refreshFromActive(pkg, 0, null);
    }

    /**
     * 从 NLS 宿主枚举活动通知补缓存。
     *
     * v2.26：按「每条通知各自的 pkg/id/tag」建索引，而不是抓到第一条就写 pkg + "/latest"。
     * 旧实现多会话并发时会把别的会话的 PendingIntent 覆盖进 latest，
     * 再被回退路径取走，导致回复发错人。
     *
     * @param wantId  非 0 时表示只需要这一条（精确补缓存）；0 表示全部索引
     * @param wantTag 配合 wantId 使用，可为 null
     */
    private void refreshFromActive(String pkg, int wantId, String wantTag) {
        Object inst = sListenerRef;
        if (inst == null) {
            log(Log.WARN, TAG, "refreshFromActive: no listener ref");
            return;
        }
        try {
            java.lang.reflect.Method gm = inst.getClass()
                    .getMethod("getActiveNotifications");
            gm.setAccessible(true);
            Object r = gm.invoke(inst);
            if (!(r instanceof Object[])) {
                log(Log.WARN, TAG, "refreshFromActive: unexpected result " + r);
                return;
            }
            Object[] arr = (Object[]) r;
            log(Log.INFO, TAG, "refreshFromActive: " + arr.length + " active");
            int indexed = 0;
            for (Object sbn : arr) {
                if (sbn == null) continue;
                Class<?> c = sbn.getClass();
                String p = (String) c.getMethod("getPackageName").invoke(sbn);
                if (!pkg.equals(p)) continue;
                Notification n = (Notification) c.getMethod("getNotification").invoke(sbn);
                int id = (Integer) c.getMethod("getId").invoke(sbn);
                String tag = (String) c.getMethod("getTag").invoke(sbn);
                int act = (n == null || n.actions == null) ? 0 : n.actions.length;
                boolean ri = n != null && hasRemoteInput(n);
                log(Log.INFO, TAG, "refreshFromActive: item " + p + "/" + id
                        + " actions=" + act + " ri=" + ri);
                if (n == null || n.actions == null || !ri) continue;
                rememberActions(pkg + "/" + id + "/" + tag, n.actions);
                indexed++;
                if (wantId != 0 && id == wantId && (wantTag == null || wantTag.equals(tag))) {
                    log(Log.INFO, TAG, "refreshFromActive: hit exact " + pkg + "/" + id);
                    return;
                }
            }
            log(Log.INFO, TAG, "refreshFromActive: indexed " + indexed + " for " + pkg);
        } catch (Throwable t) {
            log(Log.WARN, TAG, "refreshFromActive fail: " + t);
        }
    }

    /** IM 包：原生通道必须精确匹配，不能用 pkg + "/latest" 兜底。 */
    private static boolean isImPackage(String pkg) {
        return "com.tencent.mobileqq".equals(pkg) || "com.tencent.mm".equals(pkg);
    }

    // ───────────────────── action 缓存 ─────────────────────

    /**
     * 把 action 数组描述成一行可读文本，用于诊断原始内容。
     * 形如：[0]title=回复 ri=1 sem=1 intent=ok / [1]title=标记已读 ri=0 sem=0 intent=ok
     */
    private static String describeActions(Notification n, String ownerPkg) {
        Notification.Action[] as = n.actions;
        if (as == null) return "(null)";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < as.length; i++) {
            Notification.Action a = as[i];
            if (a == null) { sb.append('[').append(i).append("]null "); continue; }
            int ri = -1;
            try {
                RemoteInput[] r = a.getRemoteInputs();
                ri = r == null ? 0 : r.length;
            } catch (Throwable ignored) {
            }
            int sem = -1;
            try { sem = a.getSemanticAction(); } catch (Throwable ignored) {}
            boolean mine = isOurs(a, ownerPkg);
            String creator = "?";
            try {
                creator = a.actionIntent == null ? "no-intent"
                        : String.valueOf(a.actionIntent.getCreatorPackage());
            } catch (Throwable ignored) {
            }
            sb.append('[').append(i).append(']')
              .append("title=").append(a.title)
              .append(" ri=").append(ri)
              .append(" sem=").append(sem)
              .append(" intent=").append(a.actionIntent == null ? "null" : "ok")
              .append(" creator=").append(creator)
              .append(mine ? " MINE" : "")
              .append(' ');
        }
        return sb.toString();
    }

    /**
     * 判断一个 action 是不是「我们补丁注入的假通道」。
     *
     * v2.20 修正：旧实现用「creator == com.android.systemui」当唯一判据，会把 ColorOS
     * 自己给通知加的「浮窗回复」也误判成我们的注入（实测日志：
     *   [0]title=浮窗回复 ri=0 intent=ok creator=com.android.systemui MINE
     *   [1]title=回复     ri=1 intent=ok creator=com.tencent.mobileqq）
     * 结果既跳过了 ROM 的合法 action，也让原生通道永远命中不了。
     *
     * 现在的判据按可靠度排序：
     *   1. RemoteInput 的 resultKey 等于本模块的 RESULT_KEY —— 精确且几乎不可能撞车；
     *   2. 兜底：无 RemoteInput 且 creator 为 systemui 且标题就是我们的 REPLY_LABEL。
     */
    private static boolean isOurs(Notification.Action a, String ownerPkg) {
        if (a == null) return false;
        try {
            RemoteInput[] ris = a.getRemoteInputs();
            if (ris != null) {
                for (RemoteInput ri : ris) {
                    if (ri != null && ReplyKeys.RESULT_KEY.equals(ri.getResultKey())) return true;
                }
            }
        } catch (Throwable ignored) {
        }
        if (a.actionIntent == null) return false;
        try {
            String cp = a.actionIntent.getCreatorPackage();
            if (!"com.android.systemui".equals(cp)) return false;
            // systemui 创建的、没有我们 resultKey 的 action：只有当标题就是我们的注入标题时
            // 才排除，避免把 ColorOS 的「浮窗回复」当成自己人。
            return a.title != null && REPLY_LABEL.contentEquals(a.title);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 剔除不是目标应用自己建的 action，只留原生通道。 */
    private static Notification.Action[] filterForeign(Notification.Action[] as, String ownerPkg) {
        if (as == null || as.length == 0) return null;
        java.util.ArrayList<Notification.Action> keep = new java.util.ArrayList<>();
        for (Notification.Action a : as) {
            if (a == null) continue;
            if (isOurs(a, ownerPkg)) continue;
            keep.add(a);
        }
        return keep.isEmpty() ? null : keep.toArray(new Notification.Action[0]);
    }

    /** key -> 最后一次见到的带 RemoteInput 的 actions。 */
    private static final java.util.HashMap<String, Notification.Action[]> sActionCache =
            new java.util.HashMap<>();
    private static final int CACHE_MAX = 32;

    private static synchronized void rememberActions(String key, Notification.Action[] actions) {
        if (key == null || actions == null || actions.length == 0) return;
        if (sActionCache.size() >= CACHE_MAX && !sActionCache.containsKey(key)) {
            sActionCache.clear();
        }
        sActionCache.put(key, actions);
    }

    private static synchronized Notification.Action[] recallActions(String key) {
        return key == null ? null : sActionCache.get(key);
    }

    /** 反射写实例字段（含父类链），成功返回 true。 */
    private static boolean setField(Object obj, String name, Object value) {
        Class<?> c = obj.getClass();
        while (c != null) {
            try {
                java.lang.reflect.Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                f.set(obj, value);
                return true;
            } catch (NoSuchFieldException e) {
                c = c.getSuperclass();
            } catch (Throwable t) {
                return false;
            }
        }
        return false;
    }

    /** 给通知体补一个带 RemoteInput 的 action（调用方保证未重复）。 */
    private static void patch(String pkg, int id, String tag, Notification n) {
        Context ctx = sCtx;
        if (ctx == null) return;

        // 从通知里取会话标题，随 PendingIntent 一起带给 ReplyResultReceiver，
        // 避免通知 id 被 QQ 复用时回复落到错误的会话/人。
        // 必须与 app 侧 RelayListener 用同一套 normalizeTitle，否则 (N条新消息) 后缀
        // 会导致 resolvedTitle != conv，锁定的 peerUid 被丢弃。
        String conv = "";
        String hint = "";
        int chatTypeHint = 0;
        try {
            if (n.extras != null) {
                CharSequence c = n.extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE);
                if (c == null || c.toString().trim().isEmpty()) {
                    c = n.extras.getCharSequence(Notification.EXTRA_TITLE);
                }
                if (c != null) conv = ReplyKeys.normalizeTitle(c);
            }
            // 只接受真实的 group_<群号> / private_<uin>；
            // patchCategory 会补一个合成的 com.tencent.mobileqq:<id> shortcutId，不能当 hint。
            String sc = n.getShortcutId();
            if (sc != null && (sc.startsWith("group_") || sc.startsWith("private_"))) {
                hint = sc;
                chatTypeHint = sc.startsWith("group_") ? 2 : 1;
            } else {
                String ch = n.getChannelId();
                if (ch != null && !ch.isEmpty() && !"CHANNEL_ID_SHOW_BADGE".equals(ch)
                        && !ch.startsWith("push_oplus_category")) hint = ch;
            }
        } catch (Throwable ignored) {}

        Intent target = new Intent(ReplyKeys.ACTION_REPLY_RESULT);
        // 发往 systemui 自己（补丁动态接收器），由 systemui 直接调 QQ 内核 47721 发送；
        // 这样绕开被 ColorOS Hans 冻结的 app 进程（AMS DEFER_BY_OPLUS 会无限期挂起
        // 发给 com.islandrelay 的广播）。失败时 systemui 侧会转发回 app 的 manifest receiver。
        target.setPackage("com.android.systemui");
        // v2.26：首波通知可能在通道文件读到之前就打补丁，空 token 会被固化进
        // PendingIntent（FLAG_UPDATE_CURRENT 之后才刷新），导致回复一律被拒。
        ensureChannelToken();
        // 带上本地通道 token：fallback 转发回 app 时由其校验，防外部伪造回复注入。
        target.putExtra("auth_token", sChannelToken);
        target.putExtra(ReplyKeys.EXTRA_PKG, pkg);
        target.putExtra(ReplyKeys.EXTRA_ID, id);
        target.putExtra(ReplyKeys.EXTRA_TAG, tag);
        target.putExtra(ReplyKeys.EXTRA_CONV, conv);
        target.putExtra(ReplyKeys.EXTRA_HINT, hint);
        target.putExtra(ReplyKeys.EXTRA_CHAT_TYPE, chatTypeHint);

        // requestCode 带上 conv 的 hash，避免不同会话复用同一通知 id 时
        // FLAG_UPDATE_CURRENT 把旧卡片的 PendingIntent extras 覆盖成新会话。
        int reqCode = (id * 31 + conv.hashCode()) & 0x7fffffff;
        PendingIntent pi = PendingIntent.getBroadcast(
                ctx, reqCode, target,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);

        RemoteInput ri = new RemoteInput.Builder(ReplyKeys.RESULT_KEY)
                .setLabel(REPLY_LABEL)
                .setAllowFreeFormInput(true)
                .build();

        Notification.Action action = new Notification.Action.Builder(
                android.R.drawable.ic_menu_send, REPLY_LABEL, pi)
                .addRemoteInput(ri)
                .setAllowGeneratedReplies(true)
                .build();

        Notification.Action[] old = n.actions;
        int len = old == null ? 0 : old.length;
        Notification.Action[] merged = new Notification.Action[len + 1];
        if (len > 0) System.arraycopy(old, 0, merged, 0, len);
        merged[len] = action;
        n.actions = merged;
        Log.i(TAG, "patched " + pkg + "/" + id + " actions " + len + " -> " + (len + 1));
    }

    private static boolean targeted(String pkg) {
        if (pkg == null) return false;
        for (String p : TARGET_PKGS) if (p.equals(pkg)) return true;
        return false;
    }

    private static boolean hasRemoteInput(Notification n) {
        Notification.Action[] as = n.actions;
        if (as == null) return false;
        for (Notification.Action a : as) {
            if (a == null) continue;
            RemoteInput[] ri = a.getRemoteInputs();
            if (ri != null && ri.length > 0) return true;
        }
        return false;
    }
}
