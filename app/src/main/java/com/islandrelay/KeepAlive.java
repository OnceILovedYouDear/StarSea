package com.islandrelay;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 轻量前台服务：让 com.islandrelay 进程常驻，
 * 保证 NLS 回调与星河岛连接都在活着的进程里。
 *
 * 额外职责：
 *   - 每 20 秒调用一次 RelayListener.requestSweep()，补回错过回调的通知
 *   - 响应 ACTION_TEST / ACTION_SWEEP，用于无 adb 自测
 */
public final class KeepAlive extends Service {

    private static final String TAG = com.islandrelay.BuildConfig.DEBUG ? "IslandRelay" : "System";
    private static final String CH = "relay_alive_silent";
    private static final String OLD_CH = "relay_alive";
    private static final int ID = 0x524C;

    static final String ACTION_TEST = "com.islandrelay.TEST";
    static final String ACTION_TEST_RI = "com.islandrelay.TEST_RI";
    static final String ACTION_PROBE = "com.islandrelay.PROBE";
    static final String ACTION_SWEEP = "com.islandrelay.SWEEP";
    /** 直投探针：把文字直接灌进目标通知的 RemoteInput action。 */
    static final String ACTION_DUMP = "com.islandrelay.DUMP";
    /** 直投发送：target + text 两个 extra。 */
    static final String ACTION_SEND = "com.islandrelay.SEND";

    /** 对照实验用：带 RemoteInput 的自投通知的 tag。 */
    static final String TEST_RI_TAG = "islandtestri";

    /**
     * 星流通知分支探针的 tag。
     *
     * 关键：这个 tag 不在 RelayListener 的放行名单里，所以本模块不会为它投岛卡，
     * 屏幕上只会出现星流自己从通知层渲染的那一张。
     * 用来看「通知带 RemoteInput 时星流画内联回复还是浮窗回复」。
     */
    static final String PROBE_TAG = "starprobe";

    private static final long SWEEP_MS = 20_000L;
    /** 满足 Android 14/15+ FGS 契约后延迟撤除前台通知的时间窗口（毫秒）。 */
    private static final long STOP_FG_DELAY_MS = 300L;

    private Handler ui;
    private boolean channelCreated;
    /** 通道同步专用单线程：su 子进程等待是阻塞调用，不能放在主线程（v2.17）。 */
    private ExecutorService channelSync;
    private final Runnable stopFgTask = () -> {
        try {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } catch (Throwable ignored) {}
    };
    private final Runnable sweepTask = new Runnable() {
        @Override public void run() {
            try {
                RelayListener.requestSweep();
            } catch (Throwable t) {
                Log.w(TAG, "sweep tick fail", t);
            }
            // 周期重申 token/端口到 QQ 与 systemui 私有文件，覆盖进程重启/端口顺延场景。
            // 放后台单线程串行执行，避免 sweepTask 在 app 主线程阻塞在 Process.waitFor。
            ExecutorService ex = channelSync;
            if (ex != null && !ex.isShutdown()) {
                final android.content.Context app = getApplicationContext();
                try {
                    ex.execute(() -> {
                        try { ChannelAuth.pushTokenToQq(app); }
                        catch (Throwable t) { Log.w(TAG, "channel sync fail", t); }
                    });
                } catch (Throwable ignored) {}
            }
            if (ui != null) ui.postDelayed(this, SWEEP_MS);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        ui = new Handler(Looper.getMainLooper());
        enterForegroundBriefly();

        // 预热桥，避免第一条消息时才连星河岛
        IslandBridge.get(this);

        // 初始化回环通道鉴权：生成/缓存 token、写入 QQ 私有目录、以签名权限下发 systemui
        try {
            QqSocketSender.init(getApplicationContext());
        } catch (Throwable t) {
            Log.w(TAG, "channel auth init fail: " + t);
        }

        channelSync = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r);
            t.setDaemon(true);
            return t;
        });
        ui.postDelayed(sweepTask, SWEEP_MS);
    }

    private void ensureAliveChannel() {
        if (channelCreated) return;
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) {
            // IMPORTANCE_NONE：保留前台服务（保活），但通知中心不显示「岛中继」常驻通知。
            // 用新频道 id，因为旧频道 relay_alive 已以 MIN 创建，Android 不允许应用再改低重要性。
            try { nm.deleteNotificationChannel(OLD_CH); } catch (Throwable ignored) {}
            NotificationChannel c = new NotificationChannel(CH, "Astralshore 运行中",
                    NotificationManager.IMPORTANCE_NONE);
            c.setShowBadge(false);
            c.setLockscreenVisibility(Notification.VISIBILITY_SECRET);
            nm.createNotificationChannel(c);
            channelCreated = true;
        }
    }

    private Notification buildAliveNotification() {
        ensureAliveChannel();
        return new Notification.Builder(this, CH)
                .setContentTitle("Astralshore")
                .setContentText("通知中继运行中")
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setOngoing(true)
                .build();
    }

    /**
     * 每次 startForegroundService 触发 onCreate/onStartCommand 时都必须调用 startForeground，
     * 否则 Android 14/15+ 会在 5s 后抛 ForegroundServiceDidNotStartInTimeException。
     * 先进入前台满足系统 FGS 契约，再用可取消的延迟任务在 300ms 后撤掉通知，
     * 避免 ColorOS 将 IMPORTANCE_NONE 的 FGS 频道钳到 LOW 长期滞留通知栏。
     */
    private void enterForegroundBriefly() {
        if (ui == null) ui = new Handler(Looper.getMainLooper());
        Notification n = buildAliveNotification();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(ID, n);
        }
        ui.removeCallbacks(stopFgTask);
        ui.postDelayed(stopFgTask, STOP_FG_DELAY_MS);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        enterForegroundBriefly();
        String a = intent == null ? null : intent.getAction();
        if (ACTION_SWEEP.equals(a)) {
            RelayListener.requestSweep();
        } else if (BuildConfig.DEBUG) {
            handleDebugAction(a, intent);
        }
        return START_STICKY;
    }

    private void handleDebugAction(String a, Intent intent) {
        if (!BuildConfig.DEBUG || a == null) return;
        if (ACTION_TEST.equals(a)) {
            postTestNotification();
        } else if (ACTION_TEST_RI.equals(a)) {
            postTestNotificationWithRemoteInput();
        } else if (ACTION_PROBE.equals(a)) {
            postProbeNotification();
        } else if ("com.islandrelay.SELFTEST".equals(a)) {
            final String s = intent.getStringExtra("text");
            new Thread(() -> {
                boolean ok = SelfTest.runRoundTrip(this, s == null ? "roundtrip-1" : s);
                Log.i(TAG, "selftest done ok=" + ok);
            }).start();
        } else if (ACTION_DUMP.equals(a)) {
            final String t = intent.getStringExtra("target");
            final String s = intent.getStringExtra("text");
            final String target = t == null ? "com.tencent.mobileqq" : t;
            new Thread(() -> ReplyProbe.dumpAndTry(this, target, s)).start();
        } else if (ACTION_SEND.equals(a)) {
            final String t = intent.getStringExtra("target");
            final String s = intent.getStringExtra("text");
            final String target = t == null ? "com.tencent.mobileqq" : t;
            final String conv = intent.getStringExtra("conv");
            // 走三级链路。优先用岛上缓存的同一条通知（PendingIntent 已在内存，
            // 即使 QQ 事后撤回原通知仍可 send）。缓存没有才现查活动通知。
            new Thread(() -> {
                Notification n = null;
                IslandContent.Item cached = findCachedFor(target);
                if (cached != null) n = cached.notification;
                if (n == null) n = findLatestFor(target);
                boolean ok = ReplySender.sendReply(this, n, target, s, conv);
                Log.i(TAG, "send chain target=" + target + " convLen=" + (conv == null ? 0 : conv.length())
                        + " src=" + (cached != null ? "island-cache" : (n != null ? "active" : "none"))
                        + " ok=" + ok + " textLen=" + (s == null ? 0 : s.length()));
            }).start();
        }
    }

    /** 从岛内容缓存里按包名找最新一条（与真实路径同源，不依赖活动通知列表）。 */
    private IslandContent.Item findCachedFor(String pkg) {
        java.util.List<IslandContent.Item> all = IslandBridge.get(this).content().snapshot();
        for (IslandContent.Item it : all) {
            if (it != null && pkg.equals(it.pkg)) {
                int act = (it.notification == null || it.notification.actions == null)
                        ? 0 : it.notification.actions.length;
                Log.i(TAG, "findCachedFor " + pkg + " -> " + it.activityId + " actions=" + act);
                return it;
            }
        }
        Log.w(TAG, "findCachedFor " + pkg + " -> null (no island item)");
        return null;
    }

    /** 从当前活动通知里找目标包最新的一条，供直投用。 */
    private android.app.Notification findLatestFor(String pkg) {
        android.service.notification.StatusBarNotification[] arr = RelayListener.activeSnapshot();
        if (arr == null) return null;
        android.app.Notification best = null;
        long bestTime = -1;
        for (android.service.notification.StatusBarNotification s : arr) {
            if (s == null) continue;
            if (!pkg.equals(s.getPackageName())) continue;
            android.app.Notification n = s.getNotification();
            if (n == null) continue;
            // 优先带 RemoteInput 的
            if (n.actions != null) {
                for (android.app.Notification.Action act : n.actions) {
                    if (act == null) continue;
                    try {
                        android.app.RemoteInput[] ris = act.getRemoteInputs();
                        if (ris != null && ris.length > 0) {
                            if (s.getPostTime() > bestTime) {
                                best = n;
                                bestTime = s.getPostTime();
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        Log.i(TAG, "findLatestFor " + pkg + " -> " + (best == null ? "null" : "ri-notif"));
        return best;
    }

    /** 自投一条测试通知，走本应用自己的 NMS 通道。 */
    private void postTestNotification() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null) return;

        String chId = "relay_test";
        NotificationChannel c = new NotificationChannel(chId, "Astralshore 自检",
                NotificationManager.IMPORTANCE_HIGH);
        c.setShowBadge(false);
        nm.createNotificationChannel(c);

        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        Intent open = new Intent(this, SetupActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, flags);

        // 正文带时间戳：同一 tag/id 重复自投时必须换文本，
        // 否则 RelayListener 的 key+text 去重环会把后续测试全部吞掉。
        String body = "Astralshore 自检 #" + (System.currentTimeMillis() % 100000)
                + " - 通知回调与星河岛卡片投送验证。";

        Notification n = new Notification.Builder(this, chId)
                .setContentTitle("测试好友")
                .setContentText(body)
                .setStyle(new Notification.BigTextStyle().bigText(body))
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build();

        nm.notify(RelayListener.TEST_TAG, 0x7E57, n);
        Log.i(TAG, "test notification posted");
    }

    /**
     * 对照实验：投一条带 RemoteInput action 的通知。
     *
     * 目的：验证星流（AstraFlow）对「通知自带 RemoteInput」的原生通知
     * 是画内联输入行，还是继续画「浮窗回复」按钮。
     *
     * 星流 dex 里同时存在 getActions / getRemoteInputs /
     * [Landroid/app/Notification$Action; 与 SmallWindowReplyController，
     * 说明它按 RemoteInput 有无二选一。这一条就是给那个分支喂输入。
     */
    private void postTestNotificationWithRemoteInput() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null) return;

        String chId = "relay_test_ri";
        NotificationChannel c = new NotificationChannel(chId, "岛中继测试(RI)",
                NotificationManager.IMPORTANCE_HIGH);
        c.setShowBadge(false);
        nm.createNotificationChannel(c);

        int flags = PendingIntent.FLAG_UPDATE_CURRENT
                | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ? PendingIntent.FLAG_MUTABLE : 0);
        Intent result = new Intent(ReplyKeys.ACTION_REPLY_RESULT);
        result.setPackage(getPackageName());
        result.putExtra(ReplyKeys.EXTRA_PKG, "probe.remoteinput");
        result.putExtra(ReplyKeys.EXTRA_ID, 0x7E58);
        PendingIntent pi = PendingIntent.getBroadcast(this, 0x7E58, result, flags);

        android.app.RemoteInput ri = new android.app.RemoteInput.Builder(ReplyKeys.RESULT_KEY)
                .setLabel("回复")
                .setAllowFreeFormInput(true)
                .build();

        Notification.Action action = new Notification.Action.Builder(
                android.R.drawable.ic_menu_send, "回复", pi)
                .addRemoteInput(ri)
                .setAllowGeneratedReplies(true)
                .build();

        Intent open = new Intent(this, SetupActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent openPi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        String body = "RI 对照 #" + (System.currentTimeMillis() % 100000)
                + " - 本条通知自带 RemoteInput，用来验证星流播哪个分支。";

        Notification n = new Notification.Builder(this, chId)
                .setContentTitle("RI 对照好友")
                .setContentText(body)
                .setStyle(new Notification.BigTextStyle().bigText(body))
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentIntent(openPi)
                .addAction(action)
                .setAutoCancel(true)
                .build();

        nm.notify(TEST_RI_TAG, 0x7E58, n);
        Log.i(TAG, "test notification (with RemoteInput) posted");
    }

    /**
     * 星流通知分支探针。
     *
     * 这条通知不进入本模块的中继（tag 不在放行名单），
     * 屏幕上只会出现星流从通知层渲染的那一张，用来观察：
     *   - 补丁前：星流画「浮窗回复」按钮
     *   - 补丁后：星流应当画内联输入行
     *
     * 通知本身不带 RemoteInput，由 systemui 侧的补丁加上。
     */
    private void postProbeNotification() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null) return;

        String chId = "relay_probe";
        NotificationChannel c = new NotificationChannel(chId, "星流分支探针",
                NotificationManager.IMPORTANCE_HIGH);
        c.setShowBadge(false);
        c.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        nm.createNotificationChannel(c);

        Intent open = new Intent(this, SetupActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent openPi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        String body = "探针 #" + (System.currentTimeMillis() % 100000)
                + " - 本条通知本身不带 RemoteInput，靠 systemui 侧补丁补上。";

        // 用 MessagingStyle：真实 IM（QQ/微信）的通知就是这种形态。
        // 星流按通知形态判断是否走消息分支，普通 BigTextStyle 它不上岛。
        android.app.Person me = new android.app.Person.Builder()
                .setName("我").build();
        android.app.Person peer = new android.app.Person.Builder()
                .setName("探针好友").build();

        Notification.MessagingStyle style =
                new Notification.MessagingStyle(me)
                        .setConversationTitle("探针会话")
                        .addMessage(body, System.currentTimeMillis(), peer);

        Notification n = new Notification.Builder(this, chId)
                .setContentTitle("探针好友")
                .setContentText(body)
                .setStyle(style)
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentIntent(openPi)
                .setCategory(Notification.CATEGORY_MESSAGE)
                .setShortcutId("islandrelay_probe_conv")
                .setAutoCancel(true)
                .build();

        nm.notify(PROBE_TAG, 0x7E59, n);
        Log.i(TAG, "probe notification posted (MessagingStyle, no RemoteInput from app side)");
    }

    @Override
    public void onDestroy() {
        if (ui != null) {
            ui.removeCallbacks(sweepTask);
            ui.removeCallbacks(stopFgTask);
        }
        if (channelSync != null) channelSync.shutdownNow();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
