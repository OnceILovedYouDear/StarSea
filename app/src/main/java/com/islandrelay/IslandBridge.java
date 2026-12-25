package com.islandrelay;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;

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
import com.astraisland.sdk.Priority;
import com.astraisland.sdk.TextButton;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 星河岛投送桥。运行在 com.islandrelay 自身进程。
 *
 * 关键事实（反编译 SDK 0.1.3 得出）：
 *   - PUBLISH_ACTIVITY 授予本应用 uid，SDK 只能在本进程用
 *   - MessageCard.replyEnabled 不进 wire（IslandActivity 16 字段无 reply），
 *     所以「在岛上打字」改由 TextButton → 本地面板完成
 *   - ButtonLayout 默认每行 3 个，最大 4
 *   - setOwnNotification(id, tag) 让星流把岛卡与原通知绑定，压掉系统横幅
 *
 * 不注入、不读取微信 / QQ 进程。
 */
public final class IslandBridge {

    private static final String TAG = com.islandrelay.BuildConfig.DEBUG ? "IslandRelay" : "System";
    private static final int ACCENT = 0xFF0A84FF;

    /**
     * 中继自投岛卡开关：false = 关闭岛中继自己通过 SDK 投递的卡片，
     * 只保留星流（AstraFlow）根据系统通知原生渲染的那张卡片。
     * 通知仍照常 ingest（供 ReplyResultReceiver 回复时解析会话/peerUid），只是不再调 client.start/update。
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

    public boolean ready() {
        return state == IslandClient.State.READY;
    }

    public String stateName() {
        return String.valueOf(state);
    }

    // ───────────────────── 连接 ─────────────────────

    private void connect() {
        try {
            client = new IslandClient(ctx);
            client.setCallback(new IslandCallback() {
                @Override public void onStateChanged(IslandClient.State s) {
                    state = s;
                    Log.i(TAG, "island state=" + s);
                }

                @Override public void onAction(String id, String actionId) {
                    content().onAction(id, actionId);
                }

                @Override public void onReply(String id, String text) {
                    // 当前协议宿主不触发；星流后续若补上协议，这里直接可用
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
            Log.i(TAG, "client created, hostInstalled=" + client.isHostInstalled());
        } catch (Throwable t) {
            Log.e(TAG, "connect fail", t);
        }
    }

    // ───────────────────── 投递 ─────────────────────

    void start(final IslandContent.Item it, final PushFail fail) {
        if (!OWN_CARD_ENABLED) {
            Log.d(TAG, "own card disabled, skip start " + it.activityId);
            return;
        }
        if (client == null) {
            if (fail != null) fail.onFail(it.activityId);
            return;
        }
        bg.post(() -> {
            try {
                IslandResult r = client.start(build(it));
                Log.i(TAG, "start " + it.activityId + " -> " + r);
                if (r == IslandResult.OK) return;

                // QUOTA_EXCEEDED / BUSY：腾一条位置重试一次
                String victim = content().evictOldestExcept(it.activityId);
                if (victim != null) {
                    Log.i(TAG, "evict for retry: " + victim);
                    IslandResult r2 = client.start(build(it));
                    Log.i(TAG, "start retry " + it.activityId + " -> " + r2);
                    if (r2 == IslandResult.OK) return;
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
        if (client == null) return;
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

    /** 回复结果卡片，1.5 秒后收起（读取不可变快照，避免异步线程访问可变 Item 字段）。 */
    void showResult(final IslandContent.SubmitSnapshot snap, final boolean ok, final String text) {
        if (!OWN_CARD_ENABLED) return;
        if (client == null || snap == null) return;
        bg.post(() -> {
            try {
                Capsule cap = new Capsule.Builder(appIcon(snap.pkg))
                        .setLabel(snap.appLabel)
                        .setTrailing(CapsuleTrailing.text(ok ? "已发出" : "未送达"))
                        .build();
                MessageCard card = new MessageCard.Builder(
                        snap.title,
                        ok ? "已发出：" + IslandContent.shorten(text, 60)
                           : "回复可能未送达，请检查后重试")
                        .build();
                client.update(new IslandActivity.Builder(snap.activityId, cap, card)
                        .setOwnNotification(snap.notifId, snap.notifTag)
                        .setAccentColor(ACCENT)
                        .build());
            } catch (Throwable t) {
                Log.w(TAG, "result card fail", t);
            }
            bg.postDelayed(() -> end(snap.activityId), 1500);
        });
    }

    // ───────────────────── 卡片构建 ─────────────────────

    private IslandActivity build(IslandContent.Item it) {
        Capsule cap = new Capsule.Builder(appIcon(it.pkg))
                .setLabel(it.appLabel)
                .setTrailing(CapsuleTrailing.text(IslandContent.shorten(it.body, 40)))
                .build();

        String title = it.count > 1 ? it.title + " (" + it.count + ")" : it.title;

        // 星流原生内联回复形态：
        //   setReplyEnabled(true) → 卡内出一条「回复 <联系人>」行，点它弹系统回复输入
        //   下面只留两个按钮（打开 / 已读），不再是三个整宽按钮
        //
        // 注意：不能调 setAvatar()。SDK 会抛 IllegalArgumentException：
        //   「头像 不接受应用图标：卡片顶部的来源栏已显示应用图标与名称。」
        // 传了它整张卡都推不上去（start fail），表现为「岛上什么都没出现」。
        MessageCard card = new MessageCard.Builder(title, it.body)
                .setReplyEnabled(true)
                .addButton(new TextButton(IslandContent.ACT_OPEN, "打开"))
                .addButton(new TextButton(IslandContent.ACT_READ, "已读"))
                .setButtonLayout(new ButtonLayout(2))
                .build();

        // alertOnStart/alertOnUpdate 是岛展开的开关：不置 true 时宿主只静默换图，
        // 屏幕上看不到任何动静。Priority.HIGH 让它抢在普通状态卡之前。
        return new IslandActivity.Builder(it.activityId, cap, card)
                .setPostedAt(it.postedAt)
                .setOwnNotification(it.notifId, it.notifTag)
                .setPriority(Priority.HIGH)
                .setAlertOnStart(true)
                .setAlertOnUpdate(true)
                .setLockScreenVisibility(LockScreenVisibility.TITLE_ONLY)
                .setAccentColor(ACCENT)
                .setContentDescription(it.appLabel + "：" + title)
                .build();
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
            return IslandImage.appIcon();
        }
    }
}
