package com.islandrelay.xposed;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Process;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;
import android.util.Base64;
import android.util.Log;

import com.islandrelay.ReplyKeys;
import com.islandrelay.Secure;

import java.lang.reflect.Method;
import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

/**
 * libxposed API 102 入口。
 *
 * 作用域（META-INF/xposed/scope.list）：
 *   - com.android.systemui：通知补丁（补 RemoteInput + 消息形态标记）、原生回复执行与内核直连回落
 *   - com.tencent.mobileqq：EnvSpoof 安装、QQEntry 通道启动、PendingIntent/notify 关联抓取
 */
public final class IslandRelayModule extends XposedModule {

    private static final boolean DBG = com.islandrelay.BuildConfig.DEBUG;
    private static final String TAG = DBG ? "IslandRelay" : "System";

    private static final String[] TARGET_PKGS = {
            "com.tencent.mm",
            "com.tencent.mobileqq",
            "com.islandrelay",
            "com.android.mms",
            "org.telegram.messenger",
    };

    private static final String REPLY_LABEL = "回复";

    /** SystemUI 广播回复执行有界线程池：最多 4 并发 + 16 队列，daemon 且空闲自动回收。 */
    private static final ThreadPoolExecutor sReplyPool;

    static {
        sReplyPool = new ThreadPoolExecutor(
                4, 4, 30L, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(16),
                r -> {
                    Thread t = new Thread(r);
                    t.setDaemon(true);
                    return t;
                },
                new ThreadPoolExecutor.AbortPolicy());
        sReplyPool.allowCoreThreadTimeOut(true);
    }

    /** 内核 socket 超时预算：单次读 <= 5000ms，多端口总耗时 <= 9500ms（低于 App 侧 12s 等待上限）。 */
    private static final long KERNEL_TOTAL_BUDGET_MS = 9500L;
    private static final int KERNEL_CONNECT_TIMEOUT_MS = 2000;
    private static final int KERNEL_READ_TIMEOUT_MS = 5000;

    private static volatile Context sCtx;

    /** SystemUI 自己的 NotificationListener 实例，用于重启后按需刷新活动通知缓存。 */
    private static volatile Object sListenerRef;

    /** notify hook 是否已在本进程挂上（CAS 幂等：onModuleLoaded 与 onPackageLoaded 只允许一处生效）。 */
    private static final AtomicBoolean sNotifyHooked = new AtomicBoolean(false);

    private static final AtomicBoolean sPiHooked = new AtomicBoolean(false);

    public IslandRelayModule() {
        super();
    }

    /** 仅在 DEBUG 包向 LSPosed 输出日志；配合调用点 if (DBG) 确保 javac 在 Release 期物理裁剪全部调试文本。 */
    private void dlog(int level, String msg) {
        if (DBG) {
            log(level, TAG, msg);
        }
    }

    @Override
    public void onModuleLoaded(XposedModuleInterface.ModuleLoadedParam param) {
        if (DBG) {
            dlog(Log.INFO, "module loaded (libxposed api " + getApiVersion() + ")");
        }

        // QQ 发送通道的启动放在 onPackageLoaded 里：onModuleLoaded 时 /proc/self/cmdline
        // 可能仍是 <pre-initialized>，只有 onPackageLoaded 才能可靠区分主进程。
        try {
            ClassLoader cl = IslandRelayModule.class.getClassLoader();
            String host = detectHostProcess();
            if (DBG) {
                dlog(Log.WARN, "onModuleLoaded host=" + host
                        + " cl=" + (cl == null ? "null" : cl.getClass().getSimpleName()));
            }
            // 只有 IM 主进程挂 notify / PendingIntent 抓取 hook；子进程保留在 onPackageLoaded 挂 EnvSpoof。
            if ("com.tencent.mobileqq".equals(host) || "com.tencent.mm".equals(host)) {
                if (sNotifyHooked.compareAndSet(false, true)) {
                    if (DBG) dlog(Log.WARN, "=== IM MAIN PROCESS " + host + " - hooking notify ===");
                    hookNotifyTopLevel(host, cl);
                    if ("com.tencent.mobileqq".equals(host)) hookPendingIntent(host, cl);
                } else {
                    if (DBG) dlog(Log.INFO, "notify hook already installed in " + host);
                }
            } else if (host.startsWith("com.tencent.mobileqq") || host.startsWith("com.tencent.mm")) {
                if (DBG) dlog(Log.INFO, "IM subprocess " + host + " -> EnvSpoof only (no notify hook)");
            }
        } catch (Throwable t) {
            if (DBG) dlog(Log.ERROR, "onModuleLoaded probe fail: " + t);
        }
    }

    /** 读 /proc/self/cmdline 判断当前进程名。 */
    private static String detectHostProcess() {
        try (java.io.FileInputStream in = new java.io.FileInputStream("/proc/self/cmdline")) {
            byte[] buf = new byte[128];
            int n = in.read(buf);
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

        // 目标应用进程：EnvSpoof 在所有 QQ 进程安装（含 :MSF），
        // 但 notify / PendingIntent 抓取只在主进程安装。
        if ("com.tencent.mobileqq".equals(pkg) || "com.tencent.mm".equals(pkg)) {
            String proc = detectHostProcess();
            boolean mainProc = pkg.equals(proc);
            if (DBG) dlog(Log.WARN, "target app loaded: " + pkg + " proc=" + proc + " main=" + mainProc);

            try {
                com.islandrelay.EnvSpoof.setXposedInterface(this);
                com.islandrelay.EnvSpoof.setHostClassLoader(param.getDefaultClassLoader());
                com.islandrelay.EnvSpoof.install();
            } catch (Throwable t) {
                if (DBG) dlog(Log.ERROR, "EnvSpoof install fail: " + t);
            }

            if ("com.tencent.mobileqq".equals(pkg) && mainProc) {
                try {
                    com.islandrelay.qqsend.QQEntry.boot(pkg, param.getDefaultClassLoader());
                } catch (Throwable t) {
                    if (DBG) dlog(Log.ERROR, "QQEntry.boot fail: " + t);
                }
            }

            if (mainProc) {
                if (sNotifyHooked.compareAndSet(false, true)) {
                    hookPendingIntent(pkg, param.getDefaultClassLoader());
                    hookNotifyTopLevel(pkg, param.getDefaultClassLoader());
                }
            } else {
                if (DBG) dlog(Log.INFO, "subprocess " + proc + " -> EnvSpoof only (no notify hook)");
            }
        }

        if (DBG) dlog(Log.INFO, "package loaded: " + pkg);

        if (!"com.android.systemui".equals(pkg)) return;

        ClassLoader cl = param.getDefaultClassLoader();

        captureContext(cl);
        hookGetNotification(cl);
        hookOnPosted(cl);
    }

    /**
     * 在 QQ 进程内 hook PendingIntent.getActivity/getActivities/getBroadcast/getService，
     * 抓取 contentIntent 的 extras（action=com.tencent.mobileqq.action.MAINACTIVITY 时带
     * key_peerId / key_peerUin / key_chat_type 等），存入 NotifIntentStore。
     */
    private void hookPendingIntent(String pkg, ClassLoader cl) {
        if (!sPiHooked.compareAndSet(false, true)) return;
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
                    if (ps[i] == Intent.class || ps[i] == Intent[].class) {
                        intentIdx = i;
                        break;
                    }
                }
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
                                if (DBG) dlog(Log.INFO, "PI_CAPTURE act=" + act + " " + dump);
                            }
                        }
                    } catch (Throwable t) {
                        if (DBG) dlog(Log.WARN, "PI_CAPTURE fail: " + t);
                    }
                    return ret;
                });
                hooked++;
            }
            if (DBG) dlog(Log.WARN, "hookPendingIntent installed count=" + hooked);
        } catch (Throwable t) {
            if (DBG) dlog(Log.WARN, "hookPendingIntent fail: " + t);
        }
    }

    /** 把 Intent 的 extras 全量转成单行文本（key=value;）。 */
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

    /** 在目标 IM 主进程 hook NotificationManager.notify，将通知 id/标题/正文绑定到 NotifIntentStore。 */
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
                if (DBG) {
                    dlog(Log.WARN, "installing notify hook on " + pkg + " sig=" + m);
                }
                hook(fm).intercept(chain -> {
                    try {
                        for (int i = 0; i < pc; i++) {
                            Object a = chain.getArg(i);
                            if (a == null) continue;
                            if (!a.getClass().getName().endsWith("android.app.Notification")) continue;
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
                            break;
                        }
                    } catch (Throwable t) {
                        if (DBG) dlog(Log.WARN, "top capture fail: " + t);
                    }
                    return chain.proceed();
                });
            }
        } catch (Throwable t) {
            if (DBG) dlog(Log.WARN, "hookNotifyTopLevel fail (" + pkg + "): " + t);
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
                try {
                    Object a0 = chain.getArg(0);
                    if (a0 instanceof Context) {
                        sCtx = (Context) a0;
                        if (DBG) dlog(Log.INFO, "captured systemui context");
                        // context 拿到后才注册发送广播（时机依赖，避免注册时 sCtx 为空）
                        hookSendReceiver();
                    }
                } catch (Throwable t) {
                    if (DBG) dlog(Log.WARN, "captureContext after fail: " + t);
                }
                return r;
            });
        } catch (Throwable t) {
            if (DBG) dlog(Log.WARN, "attach hook fail: " + t);
        }
    }

    /**
     * 主注入点：StatusBarNotification.getNotification()。
     *
     * 所有消费者（星流的通知特性、systemui 渲染、我们自己的 NLS）拿到的都是
     * 这个方法返回的对象，改一次全局可见。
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
                    if (DBG && pkg != null && pkg.startsWith("com.tencent")) {
                        Notification diag = (Notification) ret;
                        dlog(Log.INFO, "READ " + pkg + "/" + getId.invoke(self)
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

                    String key = pkg + "/" + id + "/" + tag;
                    String conv = extractConvTitle(n);
                    if (hadRi) {
                        Notification.Action[] foreign = extractForeignWithRi(n.actions, pkg);
                        // 仅当过滤结果确实包含至少一个原生 RemoteInput 时才写缓存，
                        // 防止二次读取时把不含 RI 的 ROM「浮窗回复」覆写掉合法原生动作。
                        if (foreign != null) {
                            rememberActions(key, foreign, conv);
                            if (!isImPackage(pkg)) {
                                rememberActions(pkg + "/latest", foreign, conv);
                            }
                        }
                    } else {
                        Notification.Action[] cached = recallActions(key, conv);
                        if (cached != null && cached.length > 0) {
                            n.actions = cached;
                            hadRi = true;
                            if (DBG) dlog(Log.INFO, "restored actions " + key + " -> " + cached.length);
                        }
                    }

                    patchCategory(n, pkg, id, tag);
                    if (hadRi) return ret;
                    patch(pkg, id, tag, n);
                } catch (Throwable t) {
                    if (DBG) dlog(Log.WARN, "getNotification patch fail: " + t);
                }
                return ret;
            });
            if (DBG) dlog(Log.INFO, "hook installed on StatusBarNotification.getNotification");
        } catch (Throwable t) {
            if (DBG) dlog(Log.ERROR, "getNotification hook install fail: " + t);
        }
    }

    /** 兜底：通知从 NotificationListener 流进来时也补一次，并同步 hook onNotificationRemoved 清理缓存。 */
    private void hookOnPosted(ClassLoader cl) {
        try {
            Class<?> cls = cl.loadClass("com.android.systemui.statusbar.NotificationListener");
            hookOnRemoved(cls);

            Method m = null;
            for (Method mm : cls.getDeclaredMethods()) {
                if ("onNotificationPosted".equals(mm.getName())) { m = mm; break; }
            }
            if (m == null) {
                if (DBG) dlog(Log.WARN, "onNotificationPosted not found");
                return;
            }
            final Method fm = m;
            fm.setAccessible(true);
            hook(fm).intercept(chain -> {
                try {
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

                                // 诊断日志仅在 debug 包执行，避免 release 每条通知触发 describeActions Binder IPC。
                                if (DBG) {
                                    int rawN = n.actions == null ? 0 : n.actions.length;
                                    String rawDetail = describeActions(n, pkg);
                                    dlog(Log.INFO, "RAW " + pkg + "/" + id + " tag=" + tag
                                            + " actions=" + rawN + " " + rawDetail);
                                }

                                // 仅当存在真正原生 RemoteInput 时才缓存，避免不含 RI 的 ROM 动作覆盖缓存。
                                Notification.Action[] foreign = extractForeignWithRi(n.actions, pkg);
                                if (foreign != null) {
                                    String conv = extractConvTitle(n);
                                    if (!isImPackage(pkg)) {
                                        rememberActions(pkg + "/latest", foreign, conv);
                                    }
                                    rememberActions(pkg + "/" + id + "/" + tag, foreign, conv);
                                    if (DBG) {
                                        dlog(Log.INFO, "cached actions onPosted " + pkg
                                                + "/" + id + " n=" + foreign.length);
                                    }
                                }
                                patchCategory(n, pkg, id, tag);
                                if (!hasRemoteInput(n)) patch(pkg, id, tag, n);
                            }
                        }
                    }
                } catch (Throwable t) {
                    if (DBG) dlog(Log.WARN, "onPosted patch fail: " + t);
                }
                return chain.proceed();
            });
            if (DBG) dlog(Log.INFO, "hook installed on NotificationListener.onNotificationPosted");
        } catch (Throwable t) {
            if (DBG) dlog(Log.ERROR, "onPosted hook install fail: " + t);
        }
    }

    /** 通知移除时立即按 pkg/id/tag 清理 sActionCache，防止后续 id 复用串话。 */
    private void hookOnRemoved(Class<?> cls) {
        try {
            int hooked = 0;
            Class<?> target = cls;
            while (target != null && hooked == 0 && target != Object.class) {
                for (Method mm : target.getDeclaredMethods()) {
                    if (!"onNotificationRemoved".equals(mm.getName())) continue;
                    if (mm.isSynthetic() || mm.isBridge()) continue;
                    Class<?>[] pt = mm.getParameterTypes();
                    if (pt.length < 1 || !StatusBarNotification.class.isAssignableFrom(pt[0])) {
                        continue;
                    }
                    mm.setAccessible(true);
                    hook(mm).intercept(chain -> {
                        try {
                            Object sbnObj = chain.getArg(0);
                            if (sbnObj instanceof StatusBarNotification) {
                                StatusBarNotification sbn = (StatusBarNotification) sbnObj;
                                String pkg = sbn.getPackageName();
                                if (targeted(pkg)) {
                                    String key = pkg + "/" + sbn.getId() + "/" + sbn.getTag();
                                    removeActions(key);
                                    if (DBG) dlog(Log.INFO, "removed cached actions " + key);
                                }
                            }
                        } catch (Throwable t) {
                            if (DBG) dlog(Log.WARN, "onRemoved cleanup fail: " + t);
                        }
                        return chain.proceed();
                    });
                    hooked++;
                }
                target = target.getSuperclass();
            }
            if (DBG) dlog(Log.INFO, "hook installed on NotificationListener.onNotificationRemoved count=" + hooked);
        } catch (Throwable t) {
            if (DBG) dlog(Log.ERROR, "onRemoved hook install fail: " + t);
        }
    }

    /** 补消息形态标记（category=CATEGORY_MESSAGE + shortcutId）。 */
    private static void patchCategory(Notification n, String pkg, int id, String tag) {
        try {
            boolean changed = false;
            if (!Notification.CATEGORY_MESSAGE.equals(n.category)) {
                n.category = Notification.CATEGORY_MESSAGE;
                changed = true;
            }
            if (n.getShortcutId() == null) {
                String sid = pkg + ":" + (tag == null ? String.valueOf(id) : tag);
                if (setField(n, "mShortcutId", sid) || setField(n, "shortcutId", sid)) {
                    changed = true;
                }
                setField(n, "mShortcutIdBuffer", null);
            }
            if (changed && DBG) {
                Log.i(TAG, "flagged message-shape " + pkg + "/" + id
                        + " cat=" + n.category + " sid=" + n.getShortcutId());
            }
        } catch (Throwable t) {
            if (DBG) Log.w(TAG, "patchCategory fail: " + t);
        }
    }

    // ───────────────────── systemui 侧发送 ─────────────────────

    /** systemui 侧持有的回环通道 token 与实际端口（由 app 经 root 写入 systemui 私有文件）。 */
    private static volatile String sChannelToken;
    private static volatile int sChannelPort = 47721;

    private static String sysuiChannelFile() {
        int userId = Math.max(0, Process.myUid() / 100000);
        return "/data/user_de/" + userId + "/com.android.systemui/files/.islandrelay_channel";
    }

    private static synchronized void loadChannelFile() {
        try {
            java.io.File f = new java.io.File(sysuiChannelFile());
            if (!f.exists()) return;
            String t;
            String p;
            try (java.io.BufferedReader br = new java.io.BufferedReader(
                    new java.io.InputStreamReader(new java.io.FileInputStream(f),
                            java.nio.charset.StandardCharsets.UTF_8))) {
                t = br.readLine();
                p = br.readLine();
            }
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
            if (DBG) {
                Log.i(TAG, "sysui channel file loaded port=" + sChannelPort
                        + " tokenLen=" + (sChannelToken == null ? 0 : sChannelToken.length()));
            }
        } catch (Throwable t) {
            if (DBG) Log.w(TAG, "loadChannelFile fail: " + t);
        }
    }

    /** 通道文件重载节流：>= 1000ms。 */
    private static volatile long sLastChannelReload;
    private static final long CHANNEL_RELOAD_MIN_MS = 1000L;

    /** 需要 token 之前调用：为空就立刻读一次（不受节流限制）。 */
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

    /** 校验 auth_token；空或首次失败时按节流重载通道文件后重试一次。 */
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

    private void hookSendReceiver() {
        try {
            final Context ctx = sCtx;
            if (ctx == null) {
                if (DBG) dlog(Log.WARN, "send receiver: no context yet");
                return;
            }
            loadChannelFile();
            android.content.BroadcastReceiver r = new android.content.BroadcastReceiver() {
                @Override
                public void onReceive(android.content.Context c, android.content.Intent intent) {
                    if (intent == null) return;
                    String action = intent.getAction();
                    if (ReplyKeys.ACTION_REPLY_EXEC.equals(action)) {
                        String provided = intent.getStringExtra("auth_token");
                        if (!verifyAuthToken(provided)) {
                            if (DBG) dlog(Log.WARN, "sysui receiver reject: bad/missing auth token");
                            return;
                        }
                        final PendingResult pending = goAsync();
                        final android.content.Context cx = c;
                        final android.content.Intent it = intent;
                        try {
                            sReplyPool.execute(() -> {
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
                                        if (sendNativeForNotification(cx, pkg, nid, tag, conv, body)) {
                                            status = ReplyKeys.STATUS_OK_NATIVE;
                                        } else if ("com.tencent.mobileqq".equals(pkg)) {
                                            String kStatus = sysuiKernelSend(cx, conv, body, hint, nid, chatType);
                                            if (ReplyKeys.STATUS_OK_KERNEL.equals(kStatus)) {
                                                status = ReplyKeys.STATUS_OK_KERNEL;
                                            } else if (ReplyKeys.STATUS_UNKNOWN.equals(kStatus)) {
                                                status = ReplyKeys.STATUS_UNKNOWN;
                                                reason = "kernel-unknown";
                                            } else {
                                                reason = "no-native-and-kernel";
                                            }
                                        } else {
                                            reason = "no-native-and-kernel";
                                        }
                                    }
                                } catch (Throwable e) {
                                    reason = "exception:" + e.getClass().getSimpleName();
                                    if (DBG) dlog(Log.WARN, "reply exec fail: " + e);
                                } finally {
                                    replyDone(cx, reqId, status, reason);
                                    if (pending != null) pending.finish();
                                }
                            });
                        } catch (RejectedExecutionException rej) {
                            if (DBG) dlog(Log.WARN, "reply exec rejected: pool saturated");
                            replyDone(cx, it.getStringExtra(ReplyKeys.EXTRA_REQUEST_ID),
                                    ReplyKeys.STATUS_ERR, "pool-saturated");
                            if (pending != null) pending.finish();
                        }
                        return;
                    }
                    if (ReplyKeys.ACTION_REPLY_RESULT.equals(action)) {
                        String nonce = intent.getStringExtra(ReplyKeys.EXTRA_REPLY_NONCE);
                        final PatchRecord rec = getPatchRecord(nonce);
                        if (rec != null) {
                            // 命中内存 PatchRecord：直接放行并完全忽略 intent 中可能被恶意 NLS fillIn
                            // 篡改的 pkg/id/tag/conv/hint/chat_type/text，仅从 RemoteInput 取用户输入。
                            final String userText = extractRemoteInputText(intent);
                            if (userText == null) {
                                if (DBG) dlog(Log.WARN, "sysui direct reply: nonce hit but empty RemoteInput text");
                                return;
                            }
                            final PendingResult pending = goAsync();
                            final android.content.Context cx = c;
                            try {
                                sReplyPool.execute(() -> {
                                    try {
                                        String directStatus = trySysuiDirectReply(cx, rec.pkg, rec.id, rec.tag,
                                                rec.conv, rec.hint, userText, rec.chatType);
                                        if (DBG) dlog(Log.INFO, "sysui direct reply handled status=" + directStatus);
                                        // 仅确认未投递(STATUS_ERR)时才用干净的 PatchRecord fallback 转发 App；
                                        // STATUS_UNKNOWN 视为结果未知不再转发重发。
                                        if (ReplyKeys.STATUS_ERR.equals(directStatus)) {
                                            forwardCleanFallbackToApp(cx, rec, userText);
                                        }
                                    } finally {
                                        if (pending != null) pending.finish();
                                    }
                                });
                            } catch (RejectedExecutionException rej) {
                                if (DBG) dlog(Log.WARN, "sysui direct reply rejected: pool saturated");
                                if (pending != null) pending.finish();
                            }
                            return;
                        }

                        // 未命中有效 nonce：要求持有 auth_token（受信任内部调用）。
                        String provided = intent.getStringExtra("auth_token");
                        if (!verifyAuthToken(provided)) {
                            if (DBG) dlog(Log.WARN, "sysui receiver reject: bad/missing nonce and auth token");
                            return;
                        }
                        final PendingResult pending = goAsync();
                        final android.content.Context cx = c;
                        final android.content.Intent it = intent;
                        try {
                            sReplyPool.execute(() -> {
                                try {
                                    String pkg = it.getStringExtra(ReplyKeys.EXTRA_PKG);
                                    int id = it.getIntExtra(ReplyKeys.EXTRA_ID, 0);
                                    String tag = it.getStringExtra(ReplyKeys.EXTRA_TAG);
                                    String conv = it.getStringExtra(ReplyKeys.EXTRA_CONV);
                                    String hint = it.getStringExtra(ReplyKeys.EXTRA_HINT);
                                    int chatType = it.getIntExtra(ReplyKeys.EXTRA_CHAT_TYPE, 0);
                                    String userText = extractRemoteInputText(it);
                                    if (userText == null) {
                                        String raw = it.getStringExtra("text");
                                        if (raw != null && !raw.trim().isEmpty()) {
                                            userText = raw.trim();
                                        }
                                    }
                                    if (pkg == null || pkg.isEmpty() || userText == null) {
                                        return;
                                    }
                                    String directStatus = trySysuiDirectReply(cx, pkg, id, tag,
                                            conv, hint, userText, chatType);
                                    if (DBG) dlog(Log.INFO, "sysui trusted direct reply status=" + directStatus);
                                    if (ReplyKeys.STATUS_ERR.equals(directStatus)) {
                                        try {
                                            ensureChannelToken();
                                            android.content.Intent fwd = new android.content.Intent(it);
                                            fwd.setPackage("com.islandrelay");
                                            if (sChannelToken != null) {
                                                fwd.putExtra("auth_token", sChannelToken);
                                            }
                                            cx.sendBroadcast(fwd);
                                            if (DBG) dlog(Log.INFO, "sysui direct fallback forwarded to app");
                                        } catch (Throwable ignored) {}
                                    }
                                } finally {
                                    if (pending != null) pending.finish();
                                }
                            });
                        } catch (RejectedExecutionException rej) {
                            if (DBG) dlog(Log.WARN, "sysui direct reply rejected: pool saturated");
                            if (pending != null) pending.finish();
                        }
                    }
                }
            };
            android.content.IntentFilter f = new android.content.IntentFilter();
            f.addAction(ReplyKeys.ACTION_REPLY_RESULT);
            f.addAction(ReplyKeys.ACTION_REPLY_EXEC);
            registerReceiverCompat(ctx, r, f);
            if (DBG) dlog(Log.INFO, "sysui send receiver registered");
        } catch (Throwable t) {
            if (DBG) dlog(Log.ERROR, "hookSendReceiver fail: " + t);
        }
    }

    /** API 33+ 显式传 RECEIVER_EXPORTED，API < 33 走 2 参重载并精准压制 Lint 误报。 */
    @android.annotation.SuppressLint("UnspecifiedRegisterReceiverFlag")
    private static void registerReceiverCompat(Context ctx,
                                               android.content.BroadcastReceiver receiver,
                                               android.content.IntentFilter filter) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ctx.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            ctx.registerReceiver(receiver, filter);
        }
    }

    /** 仅从 RemoteInput Bundle 提取用户输入文本（忽略普通 extra）。 */
    private static String extractRemoteInputText(Intent intent) {
        if (intent == null) return null;
        try {
            Bundle results = RemoteInput.getResultsFromIntent(intent);
            if (results == null) return null;
            CharSequence cs = results.getCharSequence(ReplyKeys.RESULT_KEY);
            if (cs == null) return null;
            String t = cs.toString().trim();
            return t.isEmpty() ? null : t;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 用内存中不可变 PatchRecord 重装干净 Intent 转发给 App 侧 ReplyResultReceiver。 */
    private void forwardCleanFallbackToApp(Context cx, PatchRecord rec, String userText) {
        try {
            ensureChannelToken();
            if (sChannelToken == null || sChannelToken.isEmpty()) {
                reloadChannelIfStale();
            }
            if (sChannelToken == null || sChannelToken.isEmpty()) {
                if (DBG) dlog(Log.WARN, "sysui direct fallback skipped: channel token unavailable");
                return;
            }
            Intent fwd = new Intent(ReplyKeys.ACTION_REPLY_RESULT);
            fwd.setPackage("com.islandrelay");
            fwd.putExtra("auth_token", sChannelToken);
            fwd.putExtra(ReplyKeys.EXTRA_PKG, rec.pkg);
            fwd.putExtra(ReplyKeys.EXTRA_ID, rec.id);
            if (rec.tag != null) {
                fwd.putExtra(ReplyKeys.EXTRA_TAG, rec.tag);
            }
            fwd.putExtra(ReplyKeys.EXTRA_CONV, rec.conv == null ? "" : rec.conv);
            fwd.putExtra(ReplyKeys.EXTRA_HINT, rec.hint == null ? "" : rec.hint);
            fwd.putExtra(ReplyKeys.EXTRA_CHAT_TYPE, rec.chatType);

            RemoteInput ri = new RemoteInput.Builder(ReplyKeys.RESULT_KEY)
                    .setLabel(REPLY_LABEL)
                    .setAllowFreeFormInput(true)
                    .build();
            Bundle results = new Bundle();
            results.putCharSequence(ReplyKeys.RESULT_KEY, userText);
            RemoteInput.addResultsToIntent(new RemoteInput[]{ri}, fwd, results);

            cx.sendBroadcast(fwd);
            if (DBG) dlog(Log.INFO, "sysui direct fallback forwarded to app");
        } catch (Throwable t) {
            if (DBG) dlog(Log.WARN, "sysui direct fallback forward fail: " + t);
        }
    }

    /** 在 systemui 进程内直接接管通知回复广播，返回 STATUS_OK_NATIVE / STATUS_OK_KERNEL / STATUS_UNKNOWN / STATUS_ERR。 */
    private String trySysuiDirectReply(Context ctx, String pkg, int id, String tag,
                                       String conv, String hint, String text, int chatType) {
        try {
            if (pkg == null || pkg.isEmpty() || text == null || text.isEmpty()) {
                return ReplyKeys.STATUS_ERR;
            }
            if (DBG) {
                dlog(Log.INFO, "sysui direct: reply payload id=" + id + " textLen=" + text.length());
            }
            return sysuiReplyNativeFirst(ctx, pkg, id, tag, conv, hint, text, chatType);
        } catch (Throwable t) {
            if (DBG) dlog(Log.WARN, "sysui direct reply fail: " + t);
            return ReplyKeys.STATUS_ERR;
        }
    }

    /** 回复投递的统一入口：官方 RemoteInput 优先，失败才降级到 QQ 内核 socket。 */
    private String sysuiReplyNativeFirst(Context ctx, String pkg, int notifId, String tag,
                                         String conv, String hint, String text, int chatType) {
        if (sendNativeForNotification(ctx, pkg, notifId, tag, conv, text)) {
            if (DBG) dlog(Log.INFO, "sysui direct: delivered via native RemoteInput");
            return ReplyKeys.STATUS_OK_NATIVE;
        }
        if (!"com.tencent.mobileqq".equals(pkg)) return ReplyKeys.STATUS_ERR;
        if (DBG) dlog(Log.INFO, "sysui direct: native miss, falling back to QQ kernel");
        return sysuiKernelSend(ctx, conv, text, hint, notifId, chatType);
    }

    /**
     * 只走通知自带的原生 RemoteInput（官方通道），不碰 QQ 内核。
     * IM 包严禁回退 pkg + "/latest"，取不到精确 key 或标题不一致即返回 false 交给内核兜底。
     */
    private boolean sendNativeForNotification(Context ctx, String pkg, int notifId, String tag,
                                              String expectedConv, String text) {
        if (pkg == null || text == null || text.isEmpty()) return false;
        String exactKey = pkg + "/" + notifId + "/" + tag;
        Notification.Action[] cached = recallActions(exactKey, expectedConv);
        if (cached == null || cached.length == 0) {
            refreshFromActive(pkg, notifId, tag);
            cached = recallActions(exactKey, expectedConv);
        }
        if (cached == null || cached.length == 0) {
            if (isImPackage(pkg)) {
                if (DBG) {
                    dlog(Log.WARN, "native reply: no exact-key action for " + pkg + "/" + notifId
                            + ", refusing latest fallback (IM)");
                }
                return false;
            }
            cached = recallActions(pkg + "/latest", expectedConv);
        }
        if (cached == null || cached.length == 0) {
            if (DBG) dlog(Log.WARN, "native reply: no actions pkg=" + pkg);
            return false;
        }
        for (Notification.Action a : cached) {
            if (a == null || a.actionIntent == null) continue;
            RemoteInput[] ris;
            try {
                ris = a.getRemoteInputs();
            } catch (Throwable t) {
                continue;
            }
            if (isOurs(a, ris)) continue;
            if (ris == null || ris.length == 0) continue;
            try {
                android.content.Intent fillIn = new android.content.Intent();
                android.os.Bundle results = new android.os.Bundle();
                for (RemoteInput ri : ris) results.putCharSequence(ri.getResultKey(), text);
                RemoteInput.addResultsToIntent(ris, fillIn, results);
                a.actionIntent.send(ctx, 0, fillIn);
                if (DBG) {
                    dlog(Log.INFO, "native reply SENT key=" + ris[0].getResultKey()
                            + " pkg=" + pkg + " textLen=" + text.length());
                }
                return true;
            } catch (Throwable t) {
                if (DBG) dlog(Log.WARN, "native reply send fail: " + t);
            }
        }
        if (DBG) dlog(Log.WARN, "native reply: no usable native action pkg=" + pkg);
        return false;
    }

    /** 回执给 app（独立结果通道）。 */
    private static void replyDone(Context ctx, String requestId, String status, String reason) {
        try {
            ensureChannelToken();
            android.content.Intent i = new android.content.Intent(ReplyKeys.ACTION_REPLY_DONE);
            i.setPackage("com.islandrelay");
            i.putExtra(ReplyKeys.EXTRA_REQUEST_ID, requestId);
            i.putExtra(ReplyKeys.EXTRA_STATUS, status);
            i.putExtra(ReplyKeys.EXTRA_REASON, reason == null ? "" : reason);
            if (sChannelToken != null) i.putExtra("auth_token", sChannelToken);
            ctx.sendBroadcast(i);
            if (DBG) {
                Log.i(TAG, "reply done req=" + (requestId == null ? "-" : requestId.length())
                        + " status=" + status + " reason=" + reason);
            }
        } catch (Throwable t) {
            if (DBG) Log.w(TAG, "replyDone fail: " + t);
        }
    }

    /**
     * 经内核 socket 发送，返回 STATUS_OK_KERNEL / STATUS_UNKNOWN / STATUS_ERR。
     *
     * chatType 仅在明确为 1（私聊）或 2（群聊）时透传对应值，未知时传 0，
     * 交由 QQ 侧 Sender 按 NotifIntentStore / RecentProbe 条目真实 chatType 决定，
     * 避免未知类型的群聊被强行偏向私聊。
     */
    private String sysuiKernelSend(Context ctx, String conv, String text, String hint,
                                   int notifId, int chatType) {
        if (conv == null || conv.trim().isEmpty()) {
            if (DBG) Log.w(TAG, "sysui direct: empty conv, skip");
            return ReplyKeys.STATUS_ERR;
        }
        int ct = (chatType == 1 || chatType == 2) ? chatType : 0;
        String clean = conv.trim().replace("\t", "").replace("\r", "").replace("\n", "");
        String b64 = Base64.encodeToString(
                text.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                Base64.NO_WRAP);

        final String h = hint == null ? "" : hint.replace("\t", "").replace("\r", "").replace("\n", "");
        final String resolvedType = ct > 0 ? String.valueOf(ct) : "";
        // 8 字段格式：op / chatType / peer / b64 / hint / uid / resolvedType / notifId
        String resp = sysuiKernelTalk("REQ\t" + ct + "\t" + clean + "\t" + b64
                + "\t" + h + "\t\t" + resolvedType + "\t" + notifId + "\n");
        if (DBG) Log.i(TAG, "sysui direct: REQ resp=" + resp);
        if (resp != null && resp.startsWith("OK")) return ReplyKeys.STATUS_OK_KERNEL;
        if (resp != null && resp.startsWith("UNKNOWN")) return ReplyKeys.STATUS_UNKNOWN;
        return ReplyKeys.STATUS_ERR;
    }

    private static long remainingBudgetMs(long deadlineNs) {
        return TimeUnit.NANOSECONDS.toMillis(deadlineNs - System.nanoTime());
    }

    /**
     * systemui 进程内经 Java Socket 直连 QQ 内核 127.0.0.1:<port>：
     * 连接后先发 AUTH\t<token>\n 再发请求；多端口总耗时受 KERNEL_TOTAL_BUDGET_MS（9500ms）限制。
     */
    private static String sysuiKernelTalk(String request) {
        long deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(KERNEL_TOTAL_BUDGET_MS);
        loadChannelFile();
        String token = sChannelToken;
        if (token == null) {
            if (DBG) Log.w(TAG, "sysuiKernelTalk: no channel token yet");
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
            if (remainingBudgetMs(deadlineNs) <= 200L) {
                if (DBG) Log.w(TAG, "sysuiKernelTalk: total budget exhausted");
                return lastErr != null ? lastErr : "ERR\ttimeout";
            }
            String r = sysuiKernelTalkOnce(token, request, port, deadlineNs);
            if (r != null && !"ERR\tconnect-fail".equals(r)) {
                if (r.startsWith("OK") && sChannelPort != port) {
                    sChannelPort = port;
                    if (DBG) Log.i(TAG, "sysuiKernelTalk: swizzled port -> " + port);
                }
                return r;
            }
            lastErr = r;
            if (DBG && i == 0 && sChannelPort == port) {
                Log.w(TAG, "sysuiKernelTalk: port " + port + " refused, trying fallbacks");
            }
        }
        return lastErr;
    }

    private static String sysuiKernelTalkOnce(String token, String request, int port, long deadlineNs) {
        java.net.Socket sock = null;
        boolean reqWritten = false;
        boolean authed = false;
        try {
            long rem = remainingBudgetMs(deadlineNs);
            if (rem <= 100L) return "ERR\ttimeout";
            int connectTimeout = (int) Math.min(KERNEL_CONNECT_TIMEOUT_MS, rem);

            sock = new java.net.Socket();
            sock.connect(new java.net.InetSocketAddress("127.0.0.1", port), connectTimeout);

            rem = remainingBudgetMs(deadlineNs);
            if (rem <= 100L) return "ERR\ttimeout";
            sock.setSoTimeout((int) Math.min(KERNEL_READ_TIMEOUT_MS, rem));

            java.io.OutputStream os = sock.getOutputStream();
            reqWritten = true;
            os.write(("AUTH\t" + token + "\n" + request)
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            os.flush();
            java.io.BufferedReader br = new java.io.BufferedReader(
                    new java.io.InputStreamReader(sock.getInputStream(), java.nio.charset.StandardCharsets.UTF_8));
            String first = br.readLine();
            if (first == null) return "ERR\tclosed";
            first = first.trim();
            if (first.startsWith("OK\tauthed")) {
                authed = true;
                rem = remainingBudgetMs(deadlineNs);
                if (rem <= 100L) return "UNKNOWN\tread-timeout";
                sock.setSoTimeout((int) Math.min(KERNEL_READ_TIMEOUT_MS, rem));
                String second = br.readLine();
                return second == null ? "UNKNOWN\teof" : second.trim();
            }
            return first;
        } catch (java.net.ConnectException ce) {
            return "ERR\tconnect-fail";
        } catch (java.net.SocketTimeoutException te) {
            if (DBG) Log.w(TAG, "sysuiKernelTalk timeout port=" + port + " reqWritten=" + reqWritten);
            return reqWritten ? "UNKNOWN\tread-timeout" : "ERR\tconnect-timeout";
        } catch (Throwable e) {
            if (DBG) Log.w(TAG, "sysuiKernelTalk fail port=" + port + ": " + e);
            return authed ? "UNKNOWN\tio" : "ERR\tio";
        } finally {
            if (sock != null) try { sock.close(); } catch (Throwable ignored) {}
        }
    }

    /**
     * 从 NLS 宿主枚举活动通知补缓存：一步 extractForeignWithRi 剔除我方假 action 并确认原生 RemoteInput，
     * 同时记录当前通知标题按精确 key 写入缓存。
     */
    private void refreshFromActive(String pkg, int wantId, String wantTag) {
        Object inst = sListenerRef;
        if (inst == null) {
            if (DBG) dlog(Log.WARN, "refreshFromActive: no listener ref");
            return;
        }
        try {
            Method gm = inst.getClass().getMethod("getActiveNotifications");
            gm.setAccessible(true);
            Object r = gm.invoke(inst);
            if (!(r instanceof Object[])) {
                if (DBG) dlog(Log.WARN, "refreshFromActive: unexpected result " + r);
                return;
            }
            Object[] arr = (Object[]) r;
            if (DBG) dlog(Log.INFO, "refreshFromActive: " + arr.length + " active");
            int indexed = 0;
            for (Object sbn : arr) {
                if (sbn == null) continue;
                Class<?> c = sbn.getClass();
                String p = (String) c.getMethod("getPackageName").invoke(sbn);
                if (!pkg.equals(p)) continue;
                Notification n = (Notification) c.getMethod("getNotification").invoke(sbn);
                int id = (Integer) c.getMethod("getId").invoke(sbn);
                String tag = (String) c.getMethod("getTag").invoke(sbn);
                if (n == null || n.actions == null) continue;
                Notification.Action[] foreign = extractForeignWithRi(n.actions, pkg);
                boolean hasNativeRi = foreign != null;
                if (DBG) {
                    dlog(Log.INFO, "refreshFromActive: item " + p + "/" + id
                            + " actions=" + n.actions.length + " nativeRi=" + hasNativeRi);
                }
                if (!hasNativeRi) continue;
                rememberActions(pkg + "/" + id + "/" + tag, foreign, extractConvTitle(n));
                indexed++;
                if (wantId != 0 && id == wantId && (wantTag == null || wantTag.equals(tag))) {
                    if (DBG) dlog(Log.INFO, "refreshFromActive: hit exact " + pkg + "/" + id);
                    return;
                }
            }
            if (DBG) dlog(Log.INFO, "refreshFromActive: indexed " + indexed + " for " + pkg);
        } catch (Throwable t) {
            if (DBG) dlog(Log.WARN, "refreshFromActive fail: " + t);
        }
    }

    /** IM 包：原生通道必须精确匹配，不能用 pkg + "/latest" 兜底。 */
    private static boolean isImPackage(String pkg) {
        return "com.tencent.mobileqq".equals(pkg) || "com.tencent.mm".equals(pkg);
    }

    // ───────────────────── action 缓存 ─────────────────────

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

    /** 判断一个 action 是否为本模块注入的假通道（接收预取的 RemoteInput[] 以减少重复调用与 Binder IPC）。 */
    private static boolean isOurs(Notification.Action a, RemoteInput[] ris) {
        if (a == null) return false;
        if (ris != null) {
            for (RemoteInput ri : ris) {
                if (ri != null && ReplyKeys.RESULT_KEY.equals(ri.getResultKey())) return true;
            }
        }
        if (a.actionIntent == null) return false;
        if (a.title == null || !REPLY_LABEL.contentEquals(a.title)) return false;
        try {
            return "com.android.systemui".equals(a.actionIntent.getCreatorPackage());
        } catch (Throwable t) {
            return false;
        }
    }

    /** 判断一个 action 是否为本模块注入的假通道。 */
    private static boolean isOurs(Notification.Action a, String ownerPkg) {
        if (a == null) return false;
        RemoteInput[] ris = null;
        try {
            ris = a.getRemoteInputs();
        } catch (Throwable ignored) {
        }
        return isOurs(a, ris);
    }

    /**
     * 一步完成过滤与检测：剔除本模块注入的假 action，同时确认保留结果至少包含一个
     * 带 actionIntent 与 RemoteInput 的真正原生动作。避免热路径对每个 action 重复调 2 次 getCreatorPackage()。
     */
    private static Notification.Action[] extractForeignWithRi(Notification.Action[] as, String ownerPkg) {
        if (as == null || as.length == 0) return null;
        java.util.ArrayList<Notification.Action> keep = null;
        boolean hasRi = false;
        for (Notification.Action a : as) {
            if (a == null) continue;
            RemoteInput[] ris = null;
            try {
                ris = a.getRemoteInputs();
            } catch (Throwable ignored) {
            }
            if (isOurs(a, ris)) continue;
            if (keep == null) keep = new java.util.ArrayList<>(as.length);
            keep.add(a);
            if (!hasRi && a.actionIntent != null && ris != null && ris.length > 0) {
                hasRi = true;
            }
        }
        return (hasRi && keep != null) ? keep.toArray(new Notification.Action[0]) : null;
    }

    /**
     * 统一提取通知会话标题：优先使用 EXTRA_CONVERSATION_TITLE（仅去未读后缀，保留群名中的冒号），
     * 否则退回 EXTRA_TITLE 并用 normalizeTitle 去掉「发送者：内容」形态。
     */
    private static String extractConvTitle(Notification n) {
        if (n == null || n.extras == null) return "";
        try {
            CharSequence convTitle = n.extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE);
            if (convTitle != null && !convTitle.toString().trim().isEmpty()) {
                String stripped = ReplyKeys.stripUnreadSuffix(convTitle);
                return stripped == null ? "" : stripped;
            }
            CharSequence title = n.extras.getCharSequence(Notification.EXTRA_TITLE);
            if (title != null && !title.toString().trim().isEmpty()) {
                String norm = ReplyKeys.normalizeTitle(title);
                return norm == null ? "" : norm;
            }
        } catch (Throwable ignored) {}
        return "";
    }

    private static final class CachedActions {
        final Notification.Action[] actions;
        final String conv;
        final long savedAt;

        CachedActions(Notification.Action[] actions, String conv, long savedAt) {
            this.actions = actions;
            this.conv = conv;
            this.savedAt = savedAt;
        }
    }

    /** key -> 最后一次见到的带原生 RemoteInput 的 actions（固定容量 LRU + 6h TTL + 标题一致性校验）。 */
    private static final int CACHE_MAX = 64;
    private static final long ACTION_CACHE_TTL_MS = 6L * 60L * 60L * 1000L;
    private static final LinkedHashMap<String, CachedActions> sActionCache =
            new LinkedHashMap<String, CachedActions>(CACHE_MAX, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, CachedActions> eldest) {
                    return size() > CACHE_MAX;
                }
            };

    private static synchronized void rememberActions(String key, Notification.Action[] actions, String conv) {
        if (key == null || actions == null || actions.length == 0) return;
        String normConv = conv == null ? "" : conv.trim();
        sActionCache.put(key, new CachedActions(actions, normConv, SystemClock.elapsedRealtime()));
    }

    private static synchronized Notification.Action[] recallActions(String key, String expectedConv) {
        if (key == null) return null;
        CachedActions entry = sActionCache.get(key);
        if (entry == null) return null;
        if (SystemClock.elapsedRealtime() - entry.savedAt > ACTION_CACHE_TTL_MS) {
            sActionCache.remove(key);
            return null;
        }
        String exp = expectedConv == null ? "" : expectedConv.trim();
        if (!exp.isEmpty() && !entry.conv.isEmpty() && !exp.equals(entry.conv)) {
            return null;
        }
        return entry.actions;
    }

    private static synchronized void removeActions(String key) {
        if (key != null) {
            sActionCache.remove(key);
        }
    }

    // ───────────────────── PendingIntent nonce 密钥域隔离 ─────────────────────

    private static final class PatchRecord {
        final String pkg;
        final int id;
        final String tag;
        final String conv;
        final String hint;
        final int chatType;
        final long createdAt;

        PatchRecord(String pkg, int id, String tag, String conv, String hint,
                    int chatType, long createdAt) {
            this.pkg = pkg;
            this.id = id;
            this.tag = tag;
            this.conv = conv;
            this.hint = hint;
            this.chatType = chatType;
            this.createdAt = createdAt;
        }
    }

    private static final SecureRandom sRng = new SecureRandom();
    private static final int PATCH_RECORD_MAX = 128;
    private static final long PATCH_RECORD_TTL_MS = 12L * 60L * 60L * 1000L;
    private static final LinkedHashMap<String, PatchRecord> sPatchRecords =
            new LinkedHashMap<String, PatchRecord>(PATCH_RECORD_MAX, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, PatchRecord> eldest) {
                    return size() > PATCH_RECORD_MAX;
                }
            };

    private static synchronized void putPatchRecord(String nonce, PatchRecord rec) {
        if (nonce == null || nonce.isEmpty() || rec == null) return;
        sPatchRecords.put(nonce, rec);
    }

    private static synchronized PatchRecord getPatchRecord(String nonce) {
        if (nonce == null || nonce.isEmpty()) return null;
        PatchRecord rec = sPatchRecords.get(nonce);
        if (rec == null) return null;
        if (SystemClock.elapsedRealtime() - rec.createdAt > PATCH_RECORD_TTL_MS) {
            sPatchRecords.remove(nonce);
            return null;
        }
        return rec;
    }

    private static String generateNonce() {
        byte[] raw = new byte[16];
        sRng.nextBytes(raw);
        return Base64.encodeToString(raw, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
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

        String conv = extractConvTitle(n);
        String hint = "";
        int chatTypeHint = 0;
        try {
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

        // 密钥域分离：PendingIntent 绝不携带 auth_token 或目标元数据，仅放随机 nonce，
        // 真实目标信息保存在 SystemUI 进程内不可变 sPatchRecords 中，彻底阻断恶意 NLS fillIn 篡改。
        String nonce = generateNonce();
        putPatchRecord(nonce, new PatchRecord(pkg, id, tag, conv, hint, chatTypeHint,
                SystemClock.elapsedRealtime()));

        Intent target = new Intent(ReplyKeys.ACTION_REPLY_RESULT);
        target.setPackage("com.android.systemui");
        target.putExtra(ReplyKeys.EXTRA_REPLY_NONCE, nonce);

        int reqCode = Objects.hash(pkg, id, tag, conv) & 0x7fffffff;
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            piFlags |= PendingIntent.FLAG_MUTABLE;
        }
        PendingIntent pi = PendingIntent.getBroadcast(ctx, reqCode, target, piFlags);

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
        if (DBG) Log.i(TAG, "patched " + pkg + "/" + id + " actions " + len + " -> " + (len + 1));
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
