package com.islandrelay;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;

import com.astraisland.sdk.BuiltinSymbol;
import com.astraisland.sdk.ButtonLayout;
import com.astraisland.sdk.Capsule;
import com.astraisland.sdk.CapsuleTrailing;
import com.astraisland.sdk.EndReason;
import com.astraisland.sdk.IslandActivity;
import com.astraisland.sdk.IslandCallback;
import com.astraisland.sdk.IslandClient;
import com.astraisland.sdk.IslandImage;
import com.astraisland.sdk.IslandResult;
import com.astraisland.sdk.LockScreenVisibility;
import com.astraisland.sdk.MessageCard;
import com.astraisland.sdk.Outro;
import com.astraisland.sdk.Priority;
import com.astraisland.sdk.TextButton;

import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 星河岛官方公开 SDK（astraisland-sdk 0.1.3，通信版本 7）接入桥。
 * 规范参考：https://astraflow.cc/island/
 *
 * 严格遵循公开 SDK 约定：
 *   - 仅使用 com.astraisland.sdk 公开接口，不依赖宿主私有组件、私有 Provider 或私有配置文件；
 *   - 通过 IslandClient.isHostInstalled() 与 IslandClient.State 判断宿主安装与连接状态；
 *   - 所有阻塞调用（start / update / end / endAll / listMine）均在后台线程执行；
 *   - 宿主重启重连回到 READY 时在后台调用 listMine() 核对留存内容；
 *   - setOwnNotification 仅关联本应用自己的通知，不越界传入第三方包通知 id；
 *   - 不把 appIcon() 传给 MessageCard.setAvatar()。
 */
public final class IslandBridge {

    private static final String TAG = com.islandrelay.BuildConfig.DEBUG ? "IslandRelay" : "System";
    private static final int ACCENT = 0xFF0A84FF;

    /**
     * 自投 SDK 卡片开关：默认关闭，避免与系统通知在星河岛上产生双份重复卡片；
     * 仍按官方公开 SDK 规范保持连接、状态检测与回调注册。
     */
    static final boolean OWN_CARD_ENABLED = false;

    private static IslandBridge sInstance;

    /** 回复并发线程池参数：避免单条回复超时队头阻塞其他会话。 */
    private static final int REPLY_POOL_THREADS = 4;
    private static final int REPLY_QUEUE_CAP = 32;

    final Context ctx;
    private final Handler bg;
    private final ThreadPoolExecutor replyPool;
    private IslandClient client;
    private volatile IslandClient.State state = IslandClient.State.NOT_INSTALLED;
    private IslandContent content;

    interface PushFail { void onFail(String activityId); }

    /** 从 NotificationListenerService 递进来的一条原始通知。 */
    static final class Pending {
        String pkg;
        String title;
        String text;
        int id;
        String tag;
        String key;
        long postedAt;
        android.app.Notification notification;
        /** 通知自带的 peer 线索（shortcutId / channelId），用于重名时区分会话。 */
        String peerHint;
        /** 1=私聊 2=群 0=未知。 */
        int chatTypeHint;
    }

    private IslandBridge(Context c) {
        this.ctx = c.getApplicationContext();
        QqSocketSender.init(this.ctx);
        HandlerThread t = new HandlerThread("bg");
        t.start();
        this.bg = new Handler(t.getLooper());
        AtomicInteger workerIdx = new AtomicInteger(1);
        ThreadPoolExecutor pool = new ThreadPoolExecutor(
                REPLY_POOL_THREADS,
                REPLY_POOL_THREADS,
                60L,
                TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(REPLY_QUEUE_CAP),
                r -> {
                    Thread w = new Thread(r, "reply-io-" + workerIdx.getAndIncrement());
                    w.setDaemon(true);
                    return w;
                });
        pool.allowCoreThreadTimeOut(true);
        this.replyPool = pool;
        connect();
    }

    public static synchronized IslandBridge get(Context c) {
        if (sInstance == null) sInstance = new IslandBridge(c);
        return sInstance;
    }

    public Context context() { return ctx; }

    /** 后台线程 Handler，供岛卡片有序投递使用。 */
    public Handler bg() { return bg; }

    /** 有界并发回复线程池，避免单条回复超时队头阻塞其他会话。 */
    public boolean postReply(Runnable task) {
        if (task == null) return false;
        try {
            replyPool.execute(task);
            return true;
        } catch (RejectedExecutionException e) {
            Log.w(TAG, "reply pool saturated, rejected");
            return false;
        }
    }

    public IslandContent content() {
        if (content == null) content = IslandContent.get(this);
        return content;
    }

    /** 官方公开 SDK 接口：判断设备上是否安装了支持当前通信版本的星河岛宿主。 */
    public boolean isHostInstalled() {
        IslandClient c = client;
        if (c == null) return false;
        try {
            return c.isHostInstalled();
        } catch (Throwable t) {
            return false;
        }
    }

    /** 官方公开 SDK 连接状态（NOT_INSTALLED / WAITING / REJECTED / READY）。 */
    public IslandClient.State state() {
        IslandClient c = client;
        if (c != null) {
            try {
                IslandClient.State live = c.getState();
                if (live != null) {
                    state = live;
                    return live;
                }
            } catch (Throwable ignored) {}
        }
        return state;
    }

    public boolean ready() {
        return state() == IslandClient.State.READY;
    }

    public String stateName() {
        return String.valueOf(state());
    }

    /** 按官方公开 SDK 规范断开连接并清理本应用在星河岛上的全部内容。 */
    public void disconnect() {
        IslandClient c = client;
        if (c == null) return;
        bg.post(() -> {
            try {
                c.disconnect();
            } catch (Throwable t) {
                Log.w(TAG, "disconnect fail", t);
            }
        });
    }

    // ───────────────────── 连接（按官方 SDK 0.1.3 规范） ─────────────────────

    private void connect() {
        try {
            client = new IslandClient(ctx);
            client.setCallback(new IslandCallback() {
                @Override public void onStateChanged(IslandClient.State s) {
                    state = s;
                    Log.i(TAG, "island state=" + s);
                    if (s == IslandClient.State.READY) {
                        syncMineOnReady();
                    }
                }

                @Override public void onAction(String id, String actionId) {
                    content().onAction(id, actionId);
                }

                @Override public void onReply(String id, String text) {
                    Log.i(TAG, "island native reply " + id + " textLen=" + (text == null ? 0 : text.length()));
                    content().onSubmit(id, text);
                }

                @Override public void onDismissed(String id) {
                    Log.i(TAG, "island dismissed " + id);
                }

                @Override public void onEnded(String id, EndReason reason) {
                    Log.d(TAG, "island ended " + id + " " + reason);
                }
            });
            client.connect();
            Log.i(TAG, "client created, sdk=" + IslandClient.SDK_VERSION
                    + " proto=" + IslandClient.PROTOCOL_VERSION
                    + " hostInstalled=" + client.isHostInstalled());
        } catch (Throwable t) {
            Log.e(TAG, "connect fail", t);
        }
    }

    /** 按官方 SDK 规范：进入/重连 READY 状态后在后台线程调用 listMine() 核对留存内容。 */
    private void syncMineOnReady() {
        final IslandClient c = client;
        if (c == null) return;
        bg.post(() -> {
            try {
                List<String> mine = c.listMine();
                Log.d(TAG, "island ready listMine count=" + (mine == null ? 0 : mine.size()));
            } catch (Throwable t) {
                Log.w(TAG, "listMine fail", t);
            }
        });
    }

    // ───────────────────── 投递 ─────────────────────

    void start(final IslandContent.Item it, final PushFail fail) {
        if (!OWN_CARD_ENABLED) {
            Log.d(TAG, "own card disabled, skip start " + it.activityId);
            return;
        }
        if (client == null || !ready()) {
            if (fail != null) fail.onFail(it.activityId);
            return;
        }
        bg.post(() -> {
            try {
                IslandResult r = client.start(build(it));
                Log.i(TAG, "start " + it.activityId + " -> " + r);
                if (r.getAccepted()) return;

                // 仅在名额满或繁忙时按官方限额规范淘汰最旧条目后重试一次
                if (r == IslandResult.QUOTA_EXCEEDED || r == IslandResult.BUSY) {
                    String victim = content().evictOldestExcept(it.activityId);
                    if (victim != null) {
                        Log.i(TAG, "evict for retry: " + victim);
                        IslandResult r2 = client.start(build(it));
                        Log.i(TAG, "start retry " + it.activityId + " -> " + r2);
                        if (r2.getAccepted()) return;
                    }
                }
                if (fail != null) fail.onFail(it.activityId);
            } catch (Throwable t) {
                Log.e(TAG, "start fail", t);
                if (fail != null) fail.onFail(it.activityId);
            }
        });
    }

    void update(final IslandContent.Item it) {
        if (!OWN_CARD_ENABLED) return;
        if (client == null || !ready()) return;
        bg.post(() -> {
            try {
                Log.i(TAG, "update " + it.activityId + " -> " + client.update(build(it)));
            } catch (Throwable t) {
                Log.w(TAG, "update fail", t);
            }
        });
    }

    void end(String activityId) {
        if (!OWN_CARD_ENABLED) return;
        if (client == null) return;
        bg.post(() -> {
            try { client.end(activityId); } catch (Throwable ignored) {}
        });
    }

    void endAll() {
        if (!OWN_CARD_ENABLED) return;
        if (client == null) return;
        bg.post(() -> {
            try { client.endAll(); } catch (Throwable ignored) {}
        });
    }

    /** 回复结果收尾：使用官方公开 Outro 结束展示，读取不可变快照避免并发脏读。 */
    void showResult(final IslandContent.SubmitSnapshot snap, final boolean ok, final String text) {
        if (!OWN_CARD_ENABLED) return;
        if (client == null || snap == null) return;
        bg.post(() -> {
            try {
                String summary = ok
                        ? "已发出：" + IslandContent.shorten(text, 40)
                        : "回复可能未送达，请检查后重试";
                client.end(snap.activityId, new Outro(ok, summary));
            } catch (Throwable t) {
                Log.w(TAG, "result outro fail", t);
            }
        });
    }

    // ───────────────────── 卡片构建（严格遵循公开 SDK 0.1.3 规范） ─────────────────────

    private IslandActivity build(IslandContent.Item it) {
        Capsule cap = new Capsule.Builder(appIcon(it.pkg))
                .setLabel(IslandContent.shorten(it.appLabel, 32))
                .setTrailing(CapsuleTrailing.text(IslandContent.shorten(it.body, 40)))
                .build();

        String title = IslandContent.clip(
                it.count > 1 ? it.title + " (" + it.count + ")" : it.title,
                IslandContent.MAX_TITLE);

        MessageCard card = new MessageCard.Builder(title, IslandContent.clip(it.body, IslandContent.MAX_BODY))
                .setReplyEnabled(true)
                .addButton(new TextButton(IslandContent.ACT_OPEN, "打开"))
                .addButton(new TextButton(IslandContent.ACT_READ, "已读"))
                .setButtonLayout(new ButtonLayout(2))
                .build();

        IslandActivity.Builder ab = new IslandActivity.Builder(it.activityId, cap, card)
                .setPostedAt(it.postedAt > 0 ? it.postedAt : System.currentTimeMillis())
                .setPriority(Priority.HIGH)
                .setAlertOnStart(true)
                .setAlertOnUpdate(true)
                .setLockScreenVisibility(LockScreenVisibility.TITLE_ONLY)
                .setAccentColor(ACCENT)
                .setContentDescription(IslandContent.shorten(it.appLabel + "：" + title, 256));

        // 按公开 SDK 规范：setOwnNotification 仅可关联本应用自己的通知。
        if (RelayListener.SELF_PKG.equals(it.pkg)) {
            ab.setOwnNotification(it.notifId, it.notifTag);
        }
        return ab.build();
    }

    // ───────────────────── 小工具 ─────────────────────

    String labelOf(String pkg) {
        try {
            android.content.pm.PackageManager pm = ctx.getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (Throwable t) {
            return pkg == null ? "?" : pkg;
        }
    }

    IslandImage appIcon(String pkg) {
        try {
            Drawable d = ctx.getPackageManager().getApplicationIcon(pkg);
            int size = 144;
            Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bmp);
            d.setBounds(0, 0, size, size);
            d.draw(c);
            return IslandImage.picture(bmp);
        } catch (Throwable t) {
            return IslandImage.symbol(BuiltinSymbol.MESSAGE);
        }
    }
}
