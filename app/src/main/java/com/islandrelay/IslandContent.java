package com.islandrelay;

import android.app.Notification;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 岛内容管理器：接管微信 / QQ 通知，序列化成星流能吃的 IslandActivity。
 *
 * 三条职责：
 *   1. 收：RelayListener 抓到通知 → {@link #ingest}
 *   2. 存：按 activityId 索引，带优先级与淘汰（星流 MAX_CONCURRENT_PER_SOURCE = 3）
 *   3. 投：交给 IslandBridge → AstraIsland SDK
 *
 * 与星流的适配点（都是反编译 SDK 0.1.3 / AstraFlow v2.3.1.4 得出的硬事实）：
 *   - 协议最大并发 3，超出必须淘汰最旧
 *   - MessageCard.replyEnabled 不进 wire，所以回复改由 TextButton 触发本地面板
 *   - 标题上限 128 字符，正文上限 4096，超了宿主直接判 INVALID
 *   - setOwnNotification(id, tag) 让我们能压掉原通知横幅
 */
public final class IslandContent {

    private static final String TAG = "IslandRelay";

    /** 星流协议限额（IslandProtocol 常量）。 */
    static final int MAX_CONCURRENT = 3;
    static final int MAX_TITLE = 128;
    static final int MAX_BODY = 4096;
    static final int MAX_ACTIONS = 4;

    /** 卡片上的动作 id。回复走内联回复行（setReplyEnabled），不再占按钮位。 */
    static final String ACT_REPLY = "reply";
    static final String ACT_OPEN = "open";
    static final String ACT_READ = "read";
    static final String ACT_DISMISS = "dismiss";

    private static IslandContent sInstance;

    private final IslandBridge bridge;
    private final Handler main = new Handler(Looper.getMainLooper());

    /** activityId → 条目，按插入序，最旧在头部。 */
    private final LinkedHashMap<String, Item> items =
            new LinkedHashMap<>(8, 0.75f, false);

    /** 最近一次投递失败的 activityId，用于重试。 */
    private String lastFailedId;

    static final class Item {
        String activityId;
        String pkg;
        String appLabel;
        String title;
        String body;
        int notifId;
        String notifTag;
        String notifKey;
        long postedAt;
        Notification notification;
        /** 通知自带 peer 线索（shortcutId / channelId），重名时区分会话。 */
        String peerHint;
        int chatTypeHint;
        /** 通知到达瞬间向 QQ 内核锁定的会话 peerUid/chatType（重名时区分「导演」等）。 */
        String resolvedUid;
        int resolvedType;
        String resolvedTitle;
        /** 未读消息累计条数（同 key 更新时自增）。 */
        int count = 1;
    }

    private IslandContent(IslandBridge bridge) {
        this.bridge = bridge;
    }

    public static synchronized IslandContent get(IslandBridge bridge) {
        if (sInstance == null) sInstance = new IslandContent(bridge);
        return sInstance;
    }

    // ───────────────────── 收 ─────────────────────

    /**
     * 把一条通知并入岛内容。
     * 同 key + 同文本视为重复，直接丢弃（sweep 每 20s 会重复看到）。
     */
    public synchronized void ingest(IslandBridge.Pending p) {
        Log.i(TAG, "ingest in " + (p == null ? "null" : p.pkg + "/" + p.id + " key=" + p.key));
        if (p == null || p.key == null) return;

        String activityId = idOf(p);
        Item old = items.get(activityId);

        if (old != null) {
            if (eq(old.body, p.text) && eq(old.title, p.title)) {
                Log.d(TAG, "ingest dedup " + activityId);
                return;
            }
            // 同会话新消息：更新内容并累加计数
            // 注意：QQ 会复用通知 id（512/515/516）给不同会话，若标题/正文变化，
            // 必须清掉旧的 resolvedUid 并按新 postedAt 重新锁定，否则同名的另一个会话
            // 会沿用上一次锁定的 peerUid 发错人。
            old.body = clip(p.text, MAX_BODY);
            old.title = clip(p.title, MAX_TITLE);
            old.peerHint = p.peerHint;
            old.chatTypeHint = p.chatTypeHint;
            old.count++;
            old.notification = p.notification;
            old.postedAt = p.postedAt;
            old.resolvedUid = null;
            old.resolvedType = 0;
            old.resolvedTitle = null;
            Log.i(TAG, "ingest update " + activityId + " count=" + old.count);
            push(old);
            resolveTopAsync(old);
            return;
        }

        Item it = new Item();
        it.activityId = activityId;
        it.pkg = p.pkg;
        it.appLabel = bridge.labelOf(p.pkg);
        it.title = clip(p.title == null ? it.appLabel : p.title, MAX_TITLE);
        it.body = clip(p.text, MAX_BODY);
        it.notifId = p.id;
        it.notifTag = p.tag;
        it.notifKey = p.key;
        it.postedAt = p.postedAt > 0 ? p.postedAt : System.currentTimeMillis();
        it.notification = p.notification;
        it.peerHint = p.peerHint;
        it.chatTypeHint = p.chatTypeHint;

        items.put(activityId, it);
        Log.i(TAG, "ingest new " + activityId + " bodyLen=" + (it.body == null ? 0 : it.body.length()));

        enforceCap(activityId);
        push(it);

        // QQ 通知本身不带 peerUid：通知到达瞬间向 QQ 内核查「该名字当前最近会话」，
        // 带 postedAt 按 lastTime 最接近锁定；重名时靠这个区分正确的人。
        resolveTopAsync(it);

        // 如果回复先于通知 ingest 到达（app 刚启动/NLS 晚到），现在补发
        String pending = pendingReplies.remove(activityId);
        if (pending != null) {
            String[] parts = pending.split("\u0000", -1);
            String pText = parts.length > 0 ? parts[0] : pending;
            String pConv = parts.length > 1 ? parts[1] : null;
            String pHint = parts.length > 2 ? parts[2] : null;
            int pChat = 0;
            if (parts.length > 3) {
                try { pChat = Integer.parseInt(parts[3]); } catch (Throwable ignored) {}
            }
            Log.i(TAG, "replay pending reply " + activityId);
            onSubmit(activityId, pText, pConv, pHint, pChat);
        }
    }

    /** 通知到达（或同 id 更新）时后台向 QQ 内核查最近会话，按正文 + postedAt 锁定重名会话。 */
    private void resolveTopAsync(final Item it) {
        if (it == null || !"com.tencent.mobileqq".equals(it.pkg)
                || it.title == null || it.title.isEmpty()) return;
        final String titleSnap = it.title;
        final long postedAtSnap = it.postedAt;
        final String bodySnap = it.body;
        final int notifIdSnap = it.notifId;
        final String idSnap = it.activityId;
        bridge.bg().post(() -> {
            try {
                String[] r = QqSocketSender.resolveTop(titleSnap, postedAtSnap, bodySnap, notifIdSnap);
                if (r != null && r.length >= 2) {
                    boolean confident = r.length < 3 || "1".equals(r[2]);
                    if (!confident) {
                        // 低置信（时间窗内无匹配、仅按历史差值兜底）：不写入锁定，
                        // 等用户提交时缓存已刷新再同步补查，避免锁到错误的人。
                        Log.i(TAG, "resolvedTop postedAt=" + postedAtSnap
                                + " low-confidence uid=" + r[1] + ", defer to submit");
                        return;
                    }
                    synchronized (IslandContent.this) {
                        // 锁定返回时如果该 id 已被新会话覆盖（title/body 变了），丢弃旧结果
                        Item cur = items.get(idSnap);
                        if (cur == null || !titleSnap.equals(cur.title)
                                || cur.postedAt != postedAtSnap
                                || !eq(bodySnap, cur.body)) return;
                        cur.resolvedUid = r[1];
                        try { cur.resolvedType = Integer.parseInt(r[0]); } catch (Throwable ignored) {}
                        cur.resolvedTitle = titleSnap;
                    }
                    Log.i(TAG, "resolvedTop postedAt=" + postedAtSnap
                            + " bodyLen=" + (bodySnap == null ? 0 : bodySnap.length())
                            + " -> chatType=" + r[0] + " uid=" + r[1]);
                }
            } catch (Throwable ignored) {}
        });
    }

    /** 星流只允许 3 条并发；超出淘汰最旧的并通知宿主收起。 */
    private void enforceCap(String keep) {
        while (items.size() > MAX_CONCURRENT) {
            String victim = null;
            for (String k : items.keySet()) {
                if (!k.equals(keep)) { victim = k; break; }
            }
            if (victim == null) break;
            items.remove(victim);
            Log.i(TAG, "evict " + victim + " (cap " + MAX_CONCURRENT + ")");
            bridge.end(victim);
        }
    }

    private void push(Item it) {
        bridge.start(it, this::onPushFailed);
    }

    private void onPushFailed(String activityId) {
        lastFailedId = activityId;
        Log.w(TAG, "push failed " + activityId);
    }

    // ───────────────────── 用户动作 ─────────────────────

    /**
     * 星流卡片上的按钮被点。
     * 这就是"接管"的接入点：星流只负责显示，动作回我们本地执行。
     */
    public synchronized void onAction(String activityId, String actionId) {
        Item it = items.get(activityId);
        Log.i(TAG, "action " + activityId + "/" + actionId
                + (it == null ? " (unknown)" : ""));
        if (it == null) return;

        switch (actionId) {
            case ACT_REPLY:
                // 打开我们自己的回复面板（底部弹出，不抢岛的顶部区域）
                ReplyPanelActivity.open(bridge.context(), activityId);
                break;
            case ACT_OPEN:
                ReplySender.openOnly(bridge.context(), it.notification);
                break;
            case ACT_READ:
                // 「已读」= 收进岛历史但不再展示，与原通知共存
                remove(activityId);
                break;
            case ACT_DISMISS:
                ReplySender.dismiss(bridge.context(), it.notifKey);
                remove(activityId);
                break;
            default:
                break;
        }
    }

    /** 正在发送中的 activityId，防止重复点击/重放导致同一回复发多次。 */
    private final java.util.Set<String> inflight = new java.util.HashSet<>();

    /** 回复先于通知 ingest 到达时暂存，ingest 后补发。 */
    private final LinkedHashMap<String, String> pendingReplies = new LinkedHashMap<>();

    /** 回复面板提交了文字。 */
    public void onSubmit(String activityId, String text) {
        onSubmit(activityId, text, null, null, 0);
    }

    /** 带会话标题的提交：conv 非空时优先用它（防止通知 id 复用导致发错人）。 */
    public void onSubmit(String activityId, String text, String conv) {
        onSubmit(activityId, text, conv, null, 0);
    }

    /** 完整提交：conv 会话标题 + hint（shortcutId/channelId）+ chatTypeHint（1私聊 2群）。 */
    public void onSubmit(String activityId, String text, String conv, String hint, int chatTypeHint) {
        final Item it;
        synchronized (this) {
            it = items.get(activityId);
            if (it == null) {
                if (text != null && !text.trim().isEmpty()) {
                    pendingReplies.put(activityId, text.trim() + "\u0000" + (conv == null ? "" : conv)
                            + "\u0000" + (hint == null ? "" : hint) + "\u0000" + chatTypeHint);
                    Log.i(TAG, "submit queued (no item yet) " + activityId);
                }
                return;
            }
            if (!inflight.add(activityId)) {
                Log.i(TAG, "submit ignored (inflight) " + activityId);
                return;
            }
        }
        if (text == null || text.trim().isEmpty()) {
            synchronized (this) { inflight.remove(activityId); }
            return;
        }

        final String t = text.trim();
        final String useConv = (conv != null && !conv.trim().isEmpty())
                ? ReplyKeys.normalizeTitle(conv) : it.title;
        final String useHint = (hint != null && !hint.trim().isEmpty()) ? hint.trim()
                : (it.peerHint == null ? "" : it.peerHint);
        final int useChatType = chatTypeHint != 0 ? chatTypeHint : it.chatTypeHint;
        Log.i(TAG, "submit target=" + activityId + " convLen=" + (useConv == null ? 0 : useConv.length())
                + " hintLen=" + (useHint == null ? 0 : useHint.length())
                + " chatType=" + useChatType + " textLen=" + t.length());
        // 投递可能要走 root shell（多条命令，累计几秒），不能在主线程跑
        bridge.bg().post(() -> {
            boolean ok = false;
            try {
                String resolvedUid = null;
                int resolvedType = 0;
                synchronized (IslandContent.this) {
                    // 只有通知到达时锁定的会话名与本次回复的目标名一致才复用，避免串人
                    if (it.resolvedUid != null && it.resolvedTitle != null
                            && it.resolvedTitle.equals(useConv)) {
                        resolvedUid = it.resolvedUid;
                        resolvedType = it.resolvedType;
                    }
                }
                // 发送前总是向 QQ 内核重新解析一次目标会话：
                // 优先按通知正文与最近会话摘要比对，其次按时间窗（3s）；
                // 只有在无法高置信解析时才回落 ingest 时锁定的 resolvedUid。
                if ("com.tencent.mobileqq".equals(it.pkg)) {
                    String[] r = QqSocketSender.resolveTop(useConv, it.postedAt, it.body, it.notifId);
                    boolean confident = r != null && r.length >= 2
                            && (r.length < 3 || "1".equals(r[2]));
                    if (confident) {
                        resolvedUid = r[1];
                        try { resolvedType = Integer.parseInt(r[0]); } catch (Throwable ignored) {}
                        synchronized (IslandContent.this) {
                            it.resolvedUid = resolvedUid;
                            it.resolvedType = resolvedType;
                            it.resolvedTitle = useConv;
                        }
                        Log.i(TAG, "submit resolveTop fresh chatType="
                                + resolvedType + " uid=" + resolvedUid);
                    } else if (resolvedUid == null && r != null && r.length >= 2) {
                        resolvedUid = r[1];
                        try { resolvedType = Integer.parseInt(r[0]); } catch (Throwable ignored) {}
                        Log.i(TAG, "submit resolveTop low-conf chatType="
                                + resolvedType + " uid=" + resolvedUid);
                    }
                }
                Log.i(TAG, "submit resolvedUid=" + resolvedUid + " resolvedType=" + resolvedType
                        + " resolvedTitleLen=" + (resolvedUid == null || it.resolvedTitle == null
                                ? 0 : it.resolvedTitle.length()));
                ok = ReplySender.sendReply(
                        bridge.context(), it.notification, it.pkg, t, useConv, useHint, useChatType,
                        resolvedUid, resolvedType);
            } finally {
                Log.i(TAG, "submit " + activityId + " ok=" + ok);
                bridge.showResult(it, ok, t);
                synchronized (IslandContent.this) {
                    inflight.remove(activityId);
                    remove(activityId);
                }
            }
        });
    }

    // ───────────────────── 查询 / 生命周期 ─────────────────────

    public synchronized Item find(String activityId) {
        return items.get(activityId);
    }

    /** 腾一条最旧的位置给新的（星流并发上限 3）。返回被腾掉的 id。 */
    public synchronized String evictOldestExcept(String keep) {
        for (String k : items.keySet()) {
            if (!k.equals(keep)) {
                items.remove(k);
                bridge.end(k);
                return k;
            }
        }
        return null;
    }

    public synchronized void remove(String activityId) {
        Item it = items.remove(activityId);
        if (it != null) bridge.end(activityId);
    }

    /** 原通知被系统撤销时联动收起岛卡片。 */
    public synchronized void onNotificationRemoved(String key) {
        if (key == null) return;
        Iterator<Map.Entry<String, Item>> it = items.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Item> e = it.next();
            if (key.equals(e.getValue().notifKey)) {
                it.remove();
                Log.i(TAG, "removed by system " + e.getKey());
                bridge.end(e.getKey());
                return;
            }
        }
    }

    public synchronized List<Item> snapshot() {
        List<Item> out = new ArrayList<>(items.values());
        Collections.reverse(out);   // 新的在前
        return out;
    }

    // ───────────────────── 工具 ─────────────────────

    static String idOf(IslandBridge.Pending p) {
        String s = "relay-" + (p.pkg == null ? "x" : p.pkg.replace('.', '_')) + "-" + p.id;
        // 星流 MAX_ID_CHARS = 128，留余量
        return s.length() > 120 ? s.substring(0, 120) : s;
    }

    static String clip(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }

    /** 按字符边界安全截断（避免切在代理对中间）。 */
    static String shorten(String s, int n) {
        if (s == null) return "";
        if (s.length() <= n) return s;
        int end = n - 1;
        if (end > 0 && Character.isHighSurrogate(s.charAt(end - 1))) end--;
        return s.substring(0, end) + "…";
    }

    private static boolean eq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }
}
