package com.islandrelay.xposed;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import com.islandrelay.ReplyKeys;
import com.islandrelay.Secure;

import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.Map;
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
        try {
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

                    String key = pkg + "/" + id + "/" + tag;
                    if (hadRi) {
                        Notification.Action[] foreign = filterForeign(n.actions, pkg);
                        // 仅当过滤结果确实包含至少一个原生 RemoteInput 时才写缓存，
                        // 防止二次读取时把不含 RI 的 ROM「浮窗回复」覆写掉合法原生动作。
                        if (hasForeignRemoteInput(foreign, pkg)) {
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

    /** 兜底：通知从 NotificationListener 流进来时也补一次。 */
    private void hookOnPosted(ClassLoader cl) {
        try {
            Class<?> cls = cl.loadClass("com.android.systemui.statusbar.NotificationListener");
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
                                Notification.Action[] foreign = filterForeign(n.actions, pkg);
                                if (hasForeignRemoteInput(foreign, pkg)) {
                                    rememberActions(pkg + "/latest", foreign);
                                    rememberActions(pkg + "/" + id + "/" + tag, foreign);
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
            if (changed) {
                Log.i(TAG, "flagged message-shape " + pkg + "/" + id
                        + " cat=" + n.category + " sid=" + n.getShortcutId());
            }
        } catch (Throwable t) {
            Log.w(TAG, "patchCategory fail: " + t);
        }
    }

    // ───────────────────── systemui 侧发送 ─────────────────────

    /** systemui 侧持有的回环通道 token 与实际端口（由 app 经 root 写入 systemui 私有文件）。 */
    private static volatile String sChannelToken;
    private static volatile int sChannelPort = 47721;
    private static final String SYSUI_CHANNEL_FILE =
            "/data/user_de/0/com.android.systemui/files/.islandrelay_channel";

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
                    String provided = intent.getStringExtra("auth_token");
                    if (!verifyAuthToken(provided)) {
                        if (DBG) dlog(Log.WARN, "sysui receiver reject: bad/missing auth token");
                        return;
                    }
                    final PendingResult pending = goAsync();
                    if (ReplyKeys.ACTION_REPLY_EXEC.equals(intent.getAction())) {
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
                    if (ReplyKeys.ACTION_REPLY_RESULT.equals(intent.getAction())) {
                        final android.content.Context cx = c;
                        final android.content.Intent it = intent;
                        try {
                            sReplyPool.execute(() -> {
                                try {
                                    boolean ok = trySysuiDirectReply(cx, it);
                                    if (DBG) dlog(Log.INFO, "sysui direct reply handled ok=" + ok);
                                    if (!ok) {
                                        try {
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
                        return;
                    }
                    final String pkg = intent.getStringExtra("pkg");
                    final String text = intent.getStringExtra("text");
                    try {
                        sReplyPool.execute(() -> {
                            try {
                                if (DBG) dlog(Log.INFO, "send req pkg=" + pkg + " textLen=" + (text == null ? 0 : text.length()));
                                boolean ok = sendFromSystemUi(ctx, pkg, text);
                                if (DBG) dlog(Log.INFO, "send done ok=" + ok);
                            } finally {
                                if (pending != null) pending.finish();
                            }
                        });
                    } catch (RejectedExecutionException rej) {
                        if (DBG) dlog(Log.WARN, "sysui send rejected: pool saturated");
                        if (pending != null) pending.finish();
                    }
                }
            };
            android.content.IntentFilter f = new android.content.IntentFilter(
                    "com.islandrelay.SYSUI_SEND");
            f.addAction(ReplyKeys.ACTION_REPLY_RESULT);
            f.addAction(ReplyKeys.ACTION_REPLY_EXEC);
            ctx.registerReceiver(r, f, android.content.Context.RECEIVER_EXPORTED);
            if (DBG) dlog(Log.INFO, "sysui send receiver registered");
        } catch (Throwable t) {
            if (DBG) dlog(Log.ERROR, "hookSendReceiver fail: " + t);
        }
    }

    /** 在 systemui 进程内直接接管通知回复广播。 */
    private boolean trySysuiDirectReply(Context ctx, android.content.Intent intent) {
        try {
            if (intent == null) return false;
            String pkg = intent.getStringExtra(ReplyKeys.EXTRA_PKG);
            if (pkg == null || pkg.isEmpty()) return false;
            int id = intent.getIntExtra(ReplyKeys.EXTRA_ID, 0);
            String conv = intent.getStringExtra(ReplyKeys.EXTRA_CONV);
            String hint = intent.getStringExtra(ReplyKeys.EXTRA_HINT);
            android.os.Bundle results = android.app.RemoteInput.getResultsFromIntent(intent);
            if (results == null) {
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
            Log.i(TAG, "sysui direct: reply payload id=" + id + " textLen=" + t.length());
            return sysuiReplyNativeFirst(ctx, pkg, id, intent.getStringExtra(ReplyKeys.EXTRA_TAG),
                    conv, hint, t, intent.getIntExtra(ReplyKeys.EXTRA_CHAT_TYPE, 0));
        } catch (Throwable t) {
            Log.w(TAG, "sysui direct reply fail: " + t);
            return false;
        }
    }

    /** 回复投递的统一入口：官方 RemoteInput 优先，失败才降级到 QQ 内核 socket。 */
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
     * IM 包严禁回退 pkg + "/latest"，取不到精确 key 即返回 false 交给内核兜底。
     */
    private boolean sendNativeForNotification(Context ctx, String pkg, int notifId, String tag, String text) {
        if (pkg == null || text == null || text.isEmpty()) return false;
        Notification.Action[] cached = recallActions(pkg + "/" + notifId + "/" + tag);
        if (cached == null || cached.length == 0) {
            refreshFromActive(pkg, notifId, tag);
            cached = recallActions(pkg + "/" + notifId + "/" + tag);
        }
        if (cached == null || cached.length == 0) {
            if (isImPackage(pkg)) {
                if (DBG) {
                    dlog(Log.WARN, "native reply: no exact-key action for " + pkg + "/" + notifId
                            + ", refusing latest fallback (IM)");
                }
                return false;
            }
            cached = recallActions(pkg + "/latest");
        }
        if (cached == null || cached.length == 0) {
            if (DBG) dlog(Log.WARN, "native reply: no actions pkg=" + pkg);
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
            Log.i(TAG, "reply done req=" + (requestId == null ? "-" : requestId.length())
                    + " status=" + status + " reason=" + reason);
        } catch (Throwable t) {
            Log.w(TAG, "replyDone fail: " + t);
        }
    }

    /**
     * 经内核 socket 发送。
     *
     * chatType 仅在明确为 1（私聊）或 2（群聊）时透传对应值，未知时传 0，
     * 交由 QQ 侧 Sender 按 NotifIntentStore / RecentProbe 条目真实 chatType 决定，
     * 避免未知类型的群聊被强行偏向私聊。
     */
    private boolean sysuiKernelSend(Context ctx, String conv, String text, String hint,
                                    int notifId, int chatType) {
        if (conv == null || conv.trim().isEmpty()) {
            Log.w(TAG, "sysui direct: empty conv, skip");
            return false;
        }
        int ct = (chatType == 1 || chatType == 2) ? chatType : 0;
        String clean = conv.trim().replace("\t", "").replace("\n", "");
        String b64 = android.util.Base64.encodeToString(
                text.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                android.util.Base64.NO_WRAP);

        final String h = hint == null ? "" : hint.replace("\t", "").replace("\n", "");
        final String resolvedType = ct > 0 ? String.valueOf(ct) : "";
        // 8 字段格式：op / chatType / peer / b64 / hint / uid / resolvedType / notifId
        String resp = sysuiKernelTalk("REQ\t" + ct + "\t" + clean + "\t" + b64
                + "\t" + h + "\t\t" + resolvedType + "\t" + notifId + "\n");
        Log.i(TAG, "sysui direct: REQ resp=" + resp);
        return resp != null && resp.startsWith("OK");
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
            if (remainingBudgetMs(deadlineNs) <= 200L) {
                Log.w(TAG, "sysuiKernelTalk: total budget exhausted");
                return lastErr != null ? lastErr : "ERR\ttimeout";
            }
            String r = sysuiKernelTalkOnce(token, request, port, deadlineNs);
            if (r != null && !"ERR\tconnect-fail".equals(r)) {
                if (r.startsWith("OK") && sChannelPort != port) {
                    sChannelPort = port;
                    Log.i(TAG, "sysuiKernelTalk: swizzled port -> " + port);
                }
                return r;
            }
            lastErr = r;
            if (i == 0 && sChannelPort == port) {
                Log.w(TAG, "sysuiKernelTalk: port " + port + " refused, trying fallbacks");
            }
        }
        return lastErr;
    }

    private static String sysuiKernelTalkOnce(String token, String request, int port, long deadlineNs) {
        java.net.Socket sock = null;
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
            os.write(("AUTH\t" + token + "\n" + request)
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            os.flush();
            java.io.BufferedReader br = new java.io.BufferedReader(
                    new java.io.InputStreamReader(sock.getInputStream(), java.nio.charset.StandardCharsets.UTF_8));
            String first = br.readLine();
            if (first == null) return null;
            first = first.trim();
            if (first.startsWith("OK\tauthed")) {
                rem = remainingBudgetMs(deadlineNs);
                if (rem <= 100L) return "ERR\ttimeout";
                sock.setSoTimeout((int) Math.min(KERNEL_READ_TIMEOUT_MS, rem));
                String second = br.readLine();
                return second == null ? null : second.trim();
            }
            return first;
        } catch (java.net.ConnectException ce) {
            return "ERR\tconnect-fail";
        } catch (java.net.SocketTimeoutException te) {
            Log.w(TAG, "sysuiKernelTalk timeout port=" + port);
            return "ERR\ttimeout";
        } catch (Throwable e) {
            Log.w(TAG, "sysuiKernelTalk fail port=" + port + ": " + e);
            return null;
        } finally {
            if (sock != null) try { sock.close(); } catch (Throwable ignored) {}
        }
    }

    /** 在 systemui 进程内把文字塞回目标包通知的 RemoteInput（兼容旧 SYSUI_SEND 广播）。 */
    private boolean sendFromSystemUi(Context ctx, String pkg, String text) {
        if (pkg == null || text == null || text.isEmpty()) return false;
        Notification.Action[] cached = recallActions(pkg + "/latest");
        if (cached == null || cached.length == 0) {
            if (DBG) dlog(Log.INFO, "sysui send: cache miss, enumerating active notifications");
            refreshFromActive(pkg);
            cached = recallActions(pkg + "/latest");
        }
        if (cached == null || cached.length == 0) {
            if (DBG) dlog(Log.WARN, "sysui send: still no actions for " + pkg);
            return false;
        }
        for (Notification.Action a : cached) {
            if (a == null || a.actionIntent == null) continue;
            if (isOurs(a, pkg)) {
                if (DBG) {
                    String creator = "?";
                    try {
                        creator = String.valueOf(a.actionIntent.getCreatorPackage());
                    } catch (Throwable ignored) {
                    }
                    dlog(Log.INFO, "sysui send: skip own action title=" + a.title
                            + " creator=" + creator);
                }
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
                if (DBG) dlog(Log.INFO, "sysui SENT key=" + ris[0].getResultKey() + " textLen=" + text.length());
                return true;
            } catch (Throwable t) {
                if (DBG) dlog(Log.WARN, "sysui send fail: " + t);
            }
        }
        return false;
    }

    private void refreshFromActive(String pkg) {
        refreshFromActive(pkg, 0, null);
    }

    /**
     * 从 NLS 宿主枚举活动通知补缓存：先 filterForeign 剔除我方假 action，
     * 并确认存在真正的原生 RemoteInput 后才按精确 key 写入缓存。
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
                Notification.Action[] foreign = filterForeign(n.actions, pkg);
                boolean hasNativeRi = hasForeignRemoteInput(foreign, pkg);
                if (DBG) {
                    dlog(Log.INFO, "refreshFromActive: item " + p + "/" + id
                            + " actions=" + n.actions.length + " nativeRi=" + hasNativeRi);
                }
                if (!hasNativeRi) continue;
                rememberActions(pkg + "/" + id + "/" + tag, foreign);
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

    /** 判断一个 action 是否为本模块注入的假通道。 */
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
            return a.title != null && REPLY_LABEL.contentEquals(a.title);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 剔除本模块注入的假 action，只留外部（应用/ROM）action。 */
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

    /** 检查数组中是否至少包含一个可发送的真正原生 RemoteInput（非我方注入、带 actionIntent 与 RemoteInput）。 */
    private static boolean hasForeignRemoteInput(Notification.Action[] as, String ownerPkg) {
        if (as == null || as.length == 0) return false;
        for (Notification.Action a : as) {
            if (a == null || a.actionIntent == null) continue;
            if (isOurs(a, ownerPkg)) continue;
            try {
                RemoteInput[] ris = a.getRemoteInputs();
                if (ris != null && ris.length > 0) return true;
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    /** key -> 最后一次见到的带原生 RemoteInput 的 actions（固定容量 LRU，避免满容全清）。 */
    private static final int CACHE_MAX = 64;
    private static final LinkedHashMap<String, Notification.Action[]> sActionCache =
            new LinkedHashMap<String, Notification.Action[]>(CACHE_MAX, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Notification.Action[]> eldest) {
                    return size() > CACHE_MAX;
                }
            };

    private static synchronized void rememberActions(String key, Notification.Action[] actions) {
        if (key == null || actions == null || actions.length == 0) return;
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
        target.setPackage("com.android.systemui");
        ensureChannelToken();
        target.putExtra("auth_token", sChannelToken);
        target.putExtra(ReplyKeys.EXTRA_PKG, pkg);
        target.putExtra(ReplyKeys.EXTRA_ID, id);
        target.putExtra(ReplyKeys.EXTRA_TAG, tag);
        target.putExtra(ReplyKeys.EXTRA_CONV, conv);
        target.putExtra(ReplyKeys.EXTRA_HINT, hint);
        target.putExtra(ReplyKeys.EXTRA_CHAT_TYPE, chatTypeHint);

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
