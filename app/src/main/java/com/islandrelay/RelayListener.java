package com.islandrelay;

import android.app.Notification;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

/**
 * 模块自己的通知监听服务。走 Android 标准 NotificationListenerService，
 * 由 NotificationManagerService 直接投递，完全不注入任何第三方应用进程。
 *
 * 该 ColorOS ROM 的 SystemUI 虽在 live listener 列表，hook 它的回调收不到东西，
 * 所以标准 NLS 是唯一可靠通道。
 *
 * 两条取数通道：
 *   1. onNotificationPosted 回调（实时）
 *   2. sweep() 主动 getActiveNotifications()（补漏：服务重启、进程被杀期间漏掉的消息）
 *
 * 注意：该 ROM 上 `adb shell cmd notification post` 的通知不进 NMS
 * （dumpsys 里 pkg=com.android.shell 记录恒为 0），测试须走应用内自投。
 */
public final class RelayListener extends NotificationListenerService {

    private static final String TAG = com.islandrelay.BuildConfig.DEBUG ? "IslandRelay" : "System";

    /** 自投测试通知的 tag；只放行该 tag，避免保活通知被当成消息上岛。 */
    static final String SELF_PKG = "com.islandrelay";
    static final String TEST_TAG = "islandtest";

    /** 上岛白名单；空 = 全部。 */
    static final String[] PKG_FILTER = {
            "com.tencent.mm",
            "com.tencent.mobileqq",
            "com.android.mms",
            "com.google.android.apps.messaging",
            "org.telegram.messenger",
    };

    @Override
    public void onCreate() {
        super.onCreate();
        sInstance = this;
    }

    @Override
    public void onDestroy() {
        if (sInstance == this) sInstance = null;
        super.onDestroy();
    }

    @Override
    public void onListenerConnected() {
        Log.i(TAG, "NLS connected");
        sweep();
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        handle(sbn, "cb");
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        if (sbn == null) return;
        if (!wanted(sbn)) return;
        Log.i(TAG, "removed " + sbn.getPackageName() + "/" + sbn.getId());
        IslandBridge bridge = IslandBridge.get(this);
        bridge.content().onNotificationRemoved(sbn.getKey());
    }

    /**
     * 主动扫描当前所有活动通知。
     *   - 监听服务刚连上时补回已有通知
     *   - KeepAlive 周期调用补漏
     */
    void sweep() {
        StatusBarNotification[] arr;
        try {
            arr = getActiveNotifications();
        } catch (Throwable t) {
            Log.w(TAG, "getActiveNotifications fail", t);
            return;
        }
        if (arr == null) {
            Log.i(TAG, "sweep: null");
            return;
        }
        Log.d(TAG, "sweep count=" + arr.length);
        for (StatusBarNotification s : arr) {
            if (s == null) continue;
            Log.v(TAG, "active " + s.getPackageName() + "/" + s.getId() + " tag=" + s.getTag());
            handle(s, "sweep");
        }
    }

    private void handle(StatusBarNotification sbn, String via) {
        if (sbn == null) return;
        String pkg = sbn.getPackageName();
        Log.v(TAG, "onPosted via=" + via + " pkg=" + pkg + " id=" + sbn.getId() + " tag=" + sbn.getTag());
        // 诊断：所有通知都打 action / RemoteInput 计数，拿到真实数据后再收紧
        Notification probe = sbn.getNotification();
        if (probe != null) {
            Log.v(TAG, "PROBE " + pkg + "/" + sbn.getId()
                    + " actions=" + actionCount(probe) + " ri=" + remoteInputCount(probe));
        }
        if (!wanted(sbn)) return;

        Notification n = sbn.getNotification();
        if (n == null) return;

        // 聚合通知不上岛。
        // QQ / 微信的聚合通知（tag 含 g:Aggregate，或频道 push_oplus_category_important）
        // 不带 RemoteInput，上岛后用户在岛上回了也投不进 QQ。
        // 直接跳过，等同一会话的单会话通知到来 —— 那条带 RemoteInput，
        // 岛上一级通道就能零 UI 直投。
        if (isAggregate(sbn, n)) {
            Log.v(TAG, "skip aggregate " + pkg + "/" + sbn.getId()
                    + " tag=" + sbn.getTag() + " ch=" + n.getChannelId()
                    + " ri=" + remoteInputCount(n));
            return;
        }

        CharSequence title = null, text = null, sub = null;
        Bundle ex = n.extras;
        if (ex != null) {
            // 优先取 MessagingStyle 的会话标题：QQ 私聊/群聊通知的 EXTRA_TITLE 常是
            // 「联系人：联系人」或「发送者：内容」或「联系人(N条新消息)」，
            // 统一走 ReplyKeys.normalizeTitle，与 systemui 侧补丁/回复提交保持同一口径。
            CharSequence rawTitle = ex.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE);
            if (rawTitle == null || rawTitle.toString().trim().isEmpty()) {
                rawTitle = ex.getCharSequence(Notification.EXTRA_TITLE);
            }
            if (rawTitle != null) {
                title = ReplyKeys.normalizeTitle(rawTitle);
            }
            text = ex.getCharSequence(Notification.EXTRA_BIG_TEXT);
            if (text == null) text = ex.getCharSequence(Notification.EXTRA_TEXT);
            sub = ex.getCharSequence(Notification.EXTRA_SUB_TEXT);
            if (text == null) text = sub;
        }
        if (text == null) {
            Log.v(TAG, "skip no-text " + pkg + "/" + sbn.getId());
            return;
        }

        Log.d(TAG, "post(" + via + ") " + pkg + "/" + sbn.getId()
                + " textLen=" + text.length()
                + " actions=" + actionCount(n) + " ri=" + remoteInputCount(n));

        // 去重交给 IslandContent.ingest（按 activityId 判断同文本）；这里不再用独立签名环，
        // 否则通知被系统更新移除后（onNotificationRemoved 删掉 item）同文本的再次上岛会被永久跳过。

        IslandBridge.Pending p = new IslandBridge.Pending();
        p.pkg = pkg;
        p.title = title == null ? null : title.toString();
        p.text = text.toString();
        p.id = sbn.getId();
        p.tag = sbn.getTag();
        p.key = sbn.getKey();
        p.postedAt = sbn.getPostTime();
        p.notification = n;
        // 通知里的 shortcutId / channelId 往往带会话唯一 id（group_<群号> / private_<uin>），
        // 用于在重名会话之间做区分。
        try {
            String sc = n.getShortcutId();
            String ch = n.getChannelId();
            if (sc != null && !sc.isEmpty()) {
                p.peerHint = sc;
                if (sc.startsWith("group_")) p.chatTypeHint = 2;
                else if (sc.startsWith("private_")) p.chatTypeHint = 1;
            } else if (ch != null && !ch.isEmpty() && !"CHANNEL_ID_SHOW_BADGE".equals(ch)) {
                p.peerHint = ch;
            }
        } catch (Throwable ignored) {}

        // 交给内容管理器统一排重、限额、投岛
        IslandBridge.get(this).content().ingest(p);

        // 自检伪装 QQ 通知：ingest 后推进全链路模拟
        if (SELF_PKG.equals(pkg) && TEST_TAG.equals(sbn.getTag())
                && text != null && text.toString().contains(SelfTestFlow.MARKER)) {
            SelfTestFlow.onFakeQqIngested(this, text.toString());
        }
    }

    /**
     * 判定聚合通知。
     *
     * 依据（实测）：
     *   QQ 聚合通知：tag = "0|com.tencent.mobileqq|g:Aggregate_AlertingSection"
     *                channel = push_oplus_category_important
     *                actions = 0, ri = 0
     *   QQ 会话通知：tag = null，channel = CHANNEL_ID_SHOW_BADGE，actions = 2, ri = 1
     *
     * 例外：自投测试通知 tag 是 islandtest，不能被当聚合。
     */
    private static boolean isAggregate(StatusBarNotification sbn, Notification n) {
        try {
            String tag = sbn.getTag();
            if (tag != null && tag.contains("g:Aggregate")) return true;

            String key = sbn.getKey();
            if (key != null && key.contains("Aggregate")) return true;

            // 聚合频道：ColorOS 给 QQ 的"不重要汇总"频道，一律无 RemoteInput
            String ch = n.getChannelId();
            if (ch != null && ch.startsWith("push_oplus_category")) return true;
        } catch (Throwable t) {
            Log.d(TAG, "isAggregate check fail", t);
        }
        return false;
    }

    /** 白名单 + 自投测试通知的特殊放行。 */
    static boolean wanted(StatusBarNotification sbn) {        if (sbn == null) return false;
        String pkg = sbn.getPackageName();
        if (SELF_PKG.equals(pkg)) return TEST_TAG.equals(sbn.getTag());
        if (PKG_FILTER.length == 0) return true;
        for (String s : PKG_FILTER) if (s.equals(pkg)) return true;
        return false;
    }

    /** 供岛侧回调用：取消原通知。 */
    static void cancelKey(String key) {
        NotificationListenerService s = sInstance;
        if (s == null || key == null) return;
        try {
            s.cancelNotification(key);
        } catch (Throwable t) {
            Log.w(TAG, "cancel fail", t);
        }
    }

    /** 供 KeepAlive 周期补漏 / 自检触发。 */
    static void requestSweep() {
        NotificationListenerService s = sInstance;
        if (s instanceof RelayListener) ((RelayListener) s).sweep();
    }

    /** 当前活动通知快照（探针 / 直投用）。 */
    static StatusBarNotification[] activeSnapshot() {
        NotificationListenerService s = sInstance;
        Log.i(TAG, "activeSnapshot instance=" + (s == null ? "null" : s.getClass().getSimpleName())
                + " (" + System.identityHashCode(s) + ")");
        if (s == null) {
            Log.w(TAG, "activeSnapshot: RelayListener not created yet");
            return null;
        }
        try {
            StatusBarNotification[] a = s.getActiveNotifications();
            Log.i(TAG, "activeSnapshot count=" + (a == null ? "null" : String.valueOf(a.length)));
            return a;
        } catch (Throwable t) {
            Log.w(TAG, "activeSnapshot getActiveNotifications fail: " + t);
            return null;
        }
    }

    static volatile NotificationListenerService sInstance;

    /** 统计通知携带的 action 数（诊断用）。 */
    private static int actionCount(Notification n) {
        try {
            Notification.Action[] a = n.actions;
            return a == null ? 0 : a.length;
        } catch (Throwable t) {
            return -1;
        }
    }

    /** 统计所有 action 里 RemoteInput 的总数（诊断用）。 */
    private static int remoteInputCount(Notification n) {
        try {
            Notification.Action[] as = n.actions;
            if (as == null) return 0;
            int c = 0;
            for (Notification.Action a : as) {
                if (a == null) continue;
                android.app.RemoteInput[] ri = a.getRemoteInputs();
                if (ri != null) c += ri.length;
            }
            return c;
        } catch (Throwable t) {
            return -1;
        }
    }

    /** 最近投过的 key+text 签名环，用于 sweep 与回调之间的去重。 */
    private static final java.util.ArrayDeque<String> sSigs = new java.util.ArrayDeque<>();
    private static final int SIG_MAX = 64;

    private static synchronized boolean seen(String sig) {
        if (sSigs.contains(sig)) return true;
        sSigs.addLast(sig);
        while (sSigs.size() > SIG_MAX) sSigs.removeFirst();
        return false;
    }
}
