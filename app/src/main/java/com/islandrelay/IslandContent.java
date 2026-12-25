package com.islandrelay;

import android.app.Notification;
import android.util.Log;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 岛内容管理器：仅接管 QQ（com.tencent.mobileqq）通知，并按星河岛公开 SDK 0.1.3 规范管理条目。
 *
 * 三条职责：
 *   1. 收：RelayListener 抓到 QQ 通知 → {@link #ingest}
 *   2. 存：按 activityId 索引，带并发上限与淘汰（公开 SDK 限额：每应用最多 3 条）
 *   3. 投：交给 IslandBridge → 官方 AstraIsland SDK（https://astraflow.cc/island/）
 *
 * 遵循公开 SDK 0.1.3 字段限制：
 *   - 并发上限 3 条，超出淘汰最旧
 *   - 标题上限 128 字符，正文上限 4096 字符
 */
public final class IslandContent {

    private static final String TAG = com.islandrelay.BuildConfig.DEBUG ? "IslandRelay" : "System";

    /**
     * 星流协议每应用总并发限额为 3 条：
     * 合并后人脸支付卡片（facepay_auth）固定预留 1 条，QQ 通知中继上限收敛为 2 条（2 + 1 = 3），
     * 避免并发投递互相触发 QUOTA_EXCEEDED。
     */
    static final int MAX_CONCURRENT = 2;
    static final int MAX_TITLE = 128;
    static final int MAX_BODY = 4096;
    /** 官方 SDK 全卡 UTF-8 总文字上限 8192B，正文预算 4096B 为标题/胶囊/按钮/读屏留足余量。 */
    static final int MAX_BODY_UTF8_BYTES = 4096;
    static final int MAX_ACTIONS = 4;

    /** 卡片上的动作 id。回复走内联回复行（setReplyEnabled），不再占按钮位。 */
    static final String ACT_REPLY = "reply";
    static final String ACT_OPEN = "open";
    static final String ACT_READ = "read";
    static final String ACT_DISMISS = "dismiss";

    /** 未入岛回复暂存上限与过期时间（防通知未到达导致永久内存泄漏）。 */
    static final int MAX_PENDING_REPLIES = 16;
    static final long PENDING_REPLY_TTL_MS = 60_000L;

    private static IslandContent sInstance;

    private final IslandBridge bridge;

    /** activityId → 条目，按插入序，最旧在头部。 */
    private final LinkedHashMap<String, Item> items =
            new LinkedHashMap<>(8, 0.75f, false);

    /** 单调递增版本号计数器，用于防止同 activityId 新旧消息交替时的 ABA 误删。 */
    private long nextVersion = 1L;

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
        /** 单调版本号：每次新建或 ingest 更新自增。 */
        long version;
    }

    /** 回复提交期间持有的不可变快照，彻底消除异步线程无锁读取可变 Item 字段的问题。 */
    static final class SubmitSnapshot {
        final String activityId;
        final String pkg;
        final String appLabel;
        final String title;
        final String peerHint;
        final int chatTypeHint;
        final int notifId;
        final String notifTag;
        final Notification notification;
        final String resolvedUid;
        final int resolvedType;
        final String resolvedTitle;
        final long version;

        SubmitSnapshot(Item it) {
            this.activityId = it.activityId;
            this.pkg = it.pkg;
            this.appLabel = it.appLabel;
            this.title = it.title;
            this.peerHint = it.peerHint;
            this.chatTypeHint = it.chatTypeHint;
            this.notifId = it.notifId;
            this.notifTag = it.notifTag;
            this.notification = it.notification;
            this.resolvedUid = it.resolvedUid;
            this.resolvedType = it.resolvedType;
            this.resolvedTitle = it.resolvedTitle;
            this.version = it.version;
        }
    }

    IslandContent(IslandBridge bridge) {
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
            // 清掉旧的 resolvedUid（旧版本在 ingest 阶段预取；v2.20 起只在兜底时解析），否则同名的另一个会话
            // 会沿用上一次锁定的 peerUid 发错人。
            old.body = clip(p.text, MAX_BODY);
            old.title = clip(p.title, MAX_TITLE);
            old.peerHint = p.peerHint;
            old.chatTypeHint = p.chatTypeHint;
            old.count++;
            old.version = nextVersion++;
            old.notification = p.notification;
            old.postedAt = p.postedAt;
            old.resolvedUid = null;
            old.resolvedType = 0;
            old.resolvedTitle = null;
            Log.i(TAG, "ingest update " + activityId + " count=" + old.count + " ver=" + old.version);
            push(old);
            return;
        }

        Item it = new Item();
        it.activityId = activityId;
        it.pkg = p.pkg;
        it.appLabel = bridge == null ? (p.pkg == null ? "?" : p.pkg) : bridge.labelOf(p.pkg);
        it.title = clip(p.title == null ? it.appLabel : p.title, MAX_TITLE);
        it.body = clip(p.text, MAX_BODY);
        it.notifId = p.id;
        it.notifTag = p.tag;
        it.notifKey = p.key;
        it.postedAt = p.postedAt > 0 ? p.postedAt : System.currentTimeMillis();
        it.notification = p.notification;
        it.peerHint = p.peerHint;
        it.chatTypeHint = p.chatTypeHint;
        it.version = nextVersion++;

        items.put(activityId, it);
        Log.i(TAG, "ingest new " + activityId + " bodyLen=" + (it.body == null ? 0 : it.body.length()));

        enforceCap(activityId);
        push(it);

        // 不在通知到达时预取最近会话：官方 RemoteInput 通道不需要 peerUid，
        // 只有真正落到内核兜底时才在提交阶段单次解析（v2.20 起）。
        // 这样可以避免每条通知都触发一次内核查询与 QQ 解冻。

        // 如果回复先于通知 ingest 到达（app 刚启动/NLS 晚到），现在补发
        PendingReply pending = pendingReplies.poll(activityId, System.currentTimeMillis());
        if (pending != null) {
            Log.i(TAG, "replay pending reply " + activityId);
            onSubmit(activityId, pending.text, pending.conv, pending.hint, pending.chatTypeHint);
        }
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
            if (bridge != null) bridge.end(victim);
        }
    }

    private void push(Item it) {
        if (bridge != null) bridge.start(it, this::onPushFailed);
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

    /** 正在发送中的 "activityId#version"，防重复点击/重放且不阻塞同 id 新版本回复。 */
    private final java.util.Set<String> inflight = new java.util.HashSet<>();

    static String inflightKey(String activityId, long version) {
        return activityId + "#" + version;
    }

    /** 回复先于通知 ingest 到达时的独立包装对象（替代 \u0000 字符串拼接）。 */
    static final class PendingReply {
        final String text;
        final String conv;
        final String hint;
        final int chatTypeHint;
        final long createdAt;

        PendingReply(String text, String conv, String hint, int chatTypeHint, long createdAt) {
            this.text = text;
            this.conv = conv;
            this.hint = hint;
            this.chatTypeHint = chatTypeHint;
            this.createdAt = createdAt;
        }
    }

    /** 带容量上限与 TTL 的暂存回复队列（纯逻辑实现，便于单测）。 */
    static final class PendingReplyQueue {
        private final int maxEntries;
        private final long ttlMs;
        private final LinkedHashMap<String, PendingReply> entries = new LinkedHashMap<>();

        PendingReplyQueue(int maxEntries, long ttlMs) {
            this.maxEntries = maxEntries;
            this.ttlMs = ttlMs;
        }

        void put(String activityId, PendingReply reply, long now) {
            if (activityId == null || reply == null) return;
            pruneExpired(now);
            entries.remove(activityId);
            while (entries.size() >= maxEntries) {
                Iterator<String> it = entries.keySet().iterator();
                if (!it.hasNext()) break;
                it.next();
                it.remove();
            }
            entries.put(activityId, reply);
        }

        PendingReply poll(String activityId, long now) {
            if (activityId == null) return null;
            pruneExpired(now);
            PendingReply r = entries.remove(activityId);
            if (r == null || isExpired(r, now)) return null;
            return r;
        }

        int size() {
            return entries.size();
        }

        private void pruneExpired(long now) {
            Iterator<Map.Entry<String, PendingReply>> it = entries.entrySet().iterator();
            while (it.hasNext()) {
                if (isExpired(it.next().getValue(), now)) {
                    it.remove();
                }
            }
        }

        private boolean isExpired(PendingReply r, long now) {
            return now - r.createdAt > ttlMs;
        }
    }

    /** 回复先于通知 ingest 到达时暂存，带容量上限（16）与 TTL（60s），ingest 后补发。 */
    private final PendingReplyQueue pendingReplies =
            new PendingReplyQueue(MAX_PENDING_REPLIES, PENDING_REPLY_TTL_MS);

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
        onSubmit(activityId, text, conv, hint, chatTypeHint, null);
    }

    /** 带完成回调的完整提交（供 BroadcastReceiver.goAsync() 释放 PendingResult）。 */
    public void onSubmit(String activityId, String text, String conv, String hint,
                         int chatTypeHint, Runnable onComplete) {
        if (text == null || text.trim().isEmpty()) {
            runQuietly(onComplete);
            return;
        }
        final String t = text.trim();
        final Item it;
        final SubmitSnapshot snap;
        final String inflightKey;
        final String useConv;
        final String useHint;
        final int useChatType;
        final String matchedResolvedUid;
        final int matchedResolvedType;

        synchronized (this) {
            it = items.get(activityId);
            if (it == null) {
                long now = System.currentTimeMillis();
                pendingReplies.put(activityId,
                        new PendingReply(t, conv, hint, chatTypeHint, now), now);
                Log.i(TAG, "submit queued (no item yet) " + activityId);
                runQuietly(onComplete);
                return;
            }
            inflightKey = inflightKey(activityId, it.version);
            if (!inflight.add(inflightKey)) {
                Log.i(TAG, "submit ignored (inflight) " + inflightKey);
                runQuietly(onComplete);
                return;
            }
            snap = new SubmitSnapshot(it);
            useConv = (conv != null && !conv.trim().isEmpty())
                    ? ReplyKeys.stripUnreadSuffix(conv) : snap.title;
            useHint = (hint != null && !hint.trim().isEmpty()) ? hint.trim()
                    : (snap.peerHint == null ? "" : snap.peerHint);
            useChatType = chatTypeHint != 0 ? chatTypeHint : snap.chatTypeHint;
            // 只有通知到达时锁定的会话名与本次回复的目标名一致才复用，避免串人
            if (snap.resolvedUid != null && snap.resolvedTitle != null
                    && snap.resolvedTitle.equals(useConv)) {
                matchedResolvedUid = snap.resolvedUid;
                matchedResolvedType = snap.resolvedType;
            } else {
                matchedResolvedUid = null;
                matchedResolvedType = 0;
            }
        }

        Log.i(TAG, "submit target=" + inflightKey + " convLen=" + (useConv == null ? 0 : useConv.length())
                + " hintLen=" + (useHint == null ? 0 : useHint.length())
                + " chatType=" + useChatType + " textLen=" + t.length());
        // 投递可能要走跨进程等待/root shell，提交到有界并发回复线程池，
        // 避免单条回复超时队头阻塞其他会话。
        boolean accepted = bridge != null && bridge.postReply(() -> {
            boolean ok = false;
            try {
                // 先走官方 RemoteInput（ReplySender 内部），失败才需要内核 peerUid。
                // 这里不再无脑预解析：省掉每条约会触发一次的最近会话轮询与解冻。
                Log.i(TAG, "submit target pkg=" + snap.pkg + " convLen="
                        + (useConv == null ? 0 : useConv.length())
                        + " hintLen=" + (useHint == null ? 0 : useHint.length()));
                ok = ReplySender.sendReply(
                        bridge.context(), snap.notification, snap.pkg, t, useConv, useHint, useChatType,
                        matchedResolvedUid, matchedResolvedType, snap.notifId, snap.notifTag);
            } finally {
                Log.i(TAG, "submit " + inflightKey + " ok=" + ok);
                bridge.showResult(snap, ok, t);
                synchronized (IslandContent.this) {
                    inflight.remove(inflightKey);
                    // showResult 已用 Outro 结束星河岛卡片，这里仅清本地槽位，绝不再发第二次 end() 抹掉 1.6s 收尾
                    removeIfVersionMatches(activityId, it, snap.version, false);
                }
                runQuietly(onComplete);
            }
        });
        if (!accepted) {
            if (bridge != null) bridge.showResult(snap, false, t);
            synchronized (this) {
                inflight.remove(inflightKey);
            }
            runQuietly(onComplete);
        }
    }

    /** 仅当当前槽位仍是同一对象且版本号一致时才删除，根除同 id 新消息到达时的 ABA 误删。 */
    synchronized boolean removeIfVersionMatches(String activityId, Item expectedItem, long expectedVersion) {
        return removeIfVersionMatches(activityId, expectedItem, expectedVersion, true);
    }

    synchronized boolean removeIfVersionMatches(String activityId, Item expectedItem,
                                                long expectedVersion, boolean sendEndToBridge) {
        Item cur = items.get(activityId);
        if (cur != null && cur == expectedItem && cur.version == expectedVersion) {
            items.remove(activityId);
            if (sendEndToBridge && bridge != null) bridge.end(activityId);
            return true;
        }
        return false;
    }

    private static void runQuietly(Runnable r) {
        if (r == null) return;
        try { r.run(); } catch (Throwable ignored) {}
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
                if (bridge != null) bridge.end(k);
                return k;
            }
        }
        return null;
    }

    public synchronized void remove(String activityId) {
        Item it = items.remove(activityId);
        if (it != null && bridge != null) bridge.end(activityId);
    }

    /** 星河岛宿主主动结束（EXPIRED / REMOVED）时仅同步清理本地槽位，不回发重复 end()。 */
    public synchronized boolean onHostEnded(String activityId) {
        if (activityId == null) return false;
        return items.remove(activityId) != null;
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
                if (bridge != null) bridge.end(e.getKey());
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
        return shorten(s, max);
    }

    /** 返回去首尾空白后的非空字符串；空白或 null 时返回 fallback（满足 SDK 非空白校验）。 */
    static String nonBlank(String s, String fallback) {
        if (s != null) {
            String trimmed = s.trim();
            if (!trimmed.isEmpty()) return trimmed;
        }
        return fallback;
    }

    /** 按字符边界安全截断（避免切在代理对中间）。 */
    static String shorten(String s, int n) {
        if (s == null) return "";
        if (n <= 0) return "";
        if (s.length() <= n) return s;
        int end = n - 1;
        if (end > 0 && Character.isHighSurrogate(s.charAt(end - 1))) end--;
        return s.substring(0, Math.max(0, end)) + "…";
    }

    /**
     * 同时受 UTF-16 字符数与 UTF-8 字节数双重约束的安全截断（绝不切在代理对中间），
     * 防止长中文消息触发星河岛 SDK 8192 UTF-8 字节总上限异常。
     */
    static String clipUtf8Safe(String s, int maxChars, int maxUtf8Bytes) {
        if (s == null || maxChars <= 0 || maxUtf8Bytes <= 0) return "";
        String charClipped = shorten(s, maxChars);
        if (charClipped.getBytes(StandardCharsets.UTF_8).length <= maxUtf8Bytes) {
            return charClipped;
        }
        // "…" 占 3 个 UTF-8 字节
        int budget = maxUtf8Bytes - 3;
        if (budget <= 0) return "";
        StringBuilder sb = new StringBuilder();
        int used = 0;
        int i = 0;
        while (i < s.length()) {
            int cp = s.codePointAt(i);
            int charCount = Character.charCount(cp);
            int byteLen = utf8ByteLength(cp);
            if (used + byteLen > budget || sb.length() + charCount > maxChars - 1) {
                break;
            }
            sb.appendCodePoint(cp);
            used += byteLen;
            i += charCount;
        }
        if (sb.length() == 0) return "";
        return sb.append('…').toString();
    }

    private static int utf8ByteLength(int codePoint) {
        if (codePoint <= 0x7F) return 1;
        if (codePoint <= 0x7FF) return 2;
        if (codePoint <= 0xFFFF) return 3;
        return 4;
    }

    private static boolean eq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }
}
