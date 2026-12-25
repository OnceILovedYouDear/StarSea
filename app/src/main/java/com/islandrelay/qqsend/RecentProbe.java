package com.islandrelay.qqsend;

import android.util.Log;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 最近会话快照：一次性拿到「标题 → (chatType, contactId)」的映射。
 *
 * 结构来自实测（QQ 9.3.80）：
 *   CompleteRecentContactInfo.getChangedList() -> List<RecentContactInfo>
 *   RecentContactInfo:
 *     getChatType()   int    1=好友 2=群
 *     getContactId()  String 真正的 peerUid（长数字，如 7691986644378007625）
 *     getPeerUid()    String 同上？还是群号（实测等于 id）
 *     getPeerName()   String 会话标题（= 通知标题）
 *     getId()         long   uin / 群号
 */
final class RecentProbe {

    private static final String TAG = com.islandrelay.BuildConfig.DEBUG ? "IslandQQSend" : "System";

    private RecentProbe() {}

    /** 会话条目。 */
    static final class Entry {
        int chatType;
        String contactId;
        String peerUid;
        String peerName;
        long id;
        /** 最后消息时间（毫秒，若内核给秒级会自动换算）；0=未知。 */
        long lastTime;
        String sendNick;
        /** 备注名（通知标题有时用备注而不是 peerName）。 */
        String remark;
        /** 最后一条消息摘要文本（用于与通知正文比对，区分同名会话）。 */
        String abstractText;
        /** 最后一条消息发送者 uid：0=自己发的（本机发出），非 0=对方发来。 */
        long msgUid;
        /** 对方 QQ 号（uin），通知 PendingIntent 的 key_peerUin 即此值。 */
        long peerUin;
    }

    /**
     * 拉一份最近会话快照（同步，内部等异步回调）。
     * 返回可为空的列表。
     */
    static List<Entry> fetch() {
        List<Entry> out = new ArrayList<>();
        for (Object it : fetchRaw()) {
            Entry e = new Entry();
            e.chatType = intOf(it, "getChatType", 1);
            e.contactId = strOf(it, "getContactId");
            e.peerUid = strOf(it, "getPeerUid");
            e.peerName = strOf(it, "getPeerName");
            e.id = longOf(it, "getId", 0);
            e.lastTime = normalizeTime(longOfAny(it,
                    new String[]{"getLastMsgTime", "getLastTime", "getMsgTime",
                            "getTime", "getSendTime", "getLastMsgTimeMs", "getLastTimeStamp"}, 0));
            e.sendNick = strOf(it, "getSendNickName");
            e.remark = strOf(it, "getRemark");
            e.abstractText = abstractTextOf(it);
            e.msgUid = longOf(it, "getMsgUid", 0);
            e.peerUin = longOf(it, "getPeerUin", 0);
            if (e.peerName != null) out.add(e);
        }
        return out;
    }

    /** 取最近会话原始对象（CompleteRecentContactInfo.getChangedList() 里的元素）。 */
    private static List<Object> fetchRaw() {
        List<Object> raw = new ArrayList<>();
        try {
            Object app = Sender.app();
            if (app == null) return raw;
            Object k = Sender.getRuntimeServicePublic(app,
                    "com.tencent.qqnt.kernel.api.IKernelService");
            if (k == null) return raw;
            Object rcWrap = Sender.getFieldPublic(k, "recentContactService");
            Object rc = Lazy.unwrap(rcWrap);
            if (rc == null) return raw;

            Method target = null;
            for (Method m : rc.getClass().getMethods()) {
                if ("getRecentContactListSnapShot".equals(m.getName())
                        && m.getParameterCount() == 2) {
                    target = m;
                    break;
                }
            }
            if (target == null) return raw;

            Class<?> cbIface = target.getParameterTypes()[1];
            final CopyOnWriteArrayList<Object> results = new CopyOnWriteArrayList<>();
            final CountDownLatch latch = new CountDownLatch(1);
            Object proxy = java.lang.reflect.Proxy.newProxyInstance(
                    Sender.loaderPub(), new Class<?>[]{cbIface},
                    (p, method, args) -> {
                        if (method.getDeclaringClass() == Object.class) {
                            String mn = method.getName();
                            if ("toString".equals(mn)) return "RecentSnapshotCallbackProxy";
                            if ("hashCode".equals(mn)) return System.identityHashCode(p);
                            if ("equals".equals(mn)) return args != null && args.length == 1 && p == args[0];
                            return null;
                        }
                        if (args != null) {
                            for (Object a : args) {
                                if (a != null) results.add(a);
                            }
                        }
                        latch.countDown();
                        return defaultReturn(method.getReturnType());
                    });

            target.invoke(rc, 100, proxy);

            try {
                latch.await(3000L, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }

            for (Object r : results) {
                if (r == null) continue;
                if (!"com.tencent.qqnt.kernel.nativeinterface.CompleteRecentContactInfo"
                        .equals(r.getClass().getName())) continue;
                sLastComplete = r;
                for (Method m : r.getClass().getMethods()) {
                    if (!"getChangedList".equals(m.getName())) continue;
                    if (m.getParameterCount() != 0) continue;
                    Object list = m.invoke(r);
                    if (!(list instanceof Iterable)) continue;
                    for (Object it : (Iterable<?>) list) {
                        if (it != null) raw.add(it);
                    }
                    break;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "RecentProbe.fetch fail: " + t);
        }
        return raw;
    }

    /** 按标题找会话。 */
    static Entry find(String title) {
        return find(title, null, 0);
    }

    /**
     * 按标题找会话；重名时用通知自带的 hint（shortcutId 如 group_123 / private_456）区分。
     */
    static Entry find(String title, String hint, int chatTypeHint) {
        if (title == null) return null;
        List<Entry> matches = new ArrayList<>();
        for (Entry e : fetch()) {
            // v2.26：通知标题可能是「备注名」而不是 QQ 昵称。v2.19 删掉 getAllFriend
            // 兜底后，只比 peerName 会让设了备注的好友直接 cannot resolve valid peerUid。
            if (title.equals(e.peerName) || (e.remark != null && title.equals(e.remark))) {
                matches.add(e);
            }
        }
        if (matches.isEmpty()) return null;
        if (matches.size() == 1) return matches.get(0);

        // 重名：优先按 hint 精确匹配
        if (hint != null && !hint.isEmpty()) {
            if (hint.startsWith("group_")) {
                String num = hint.substring("group_".length());
                for (Entry e : matches) {
                    if (e.chatType == 2 && (num.equals(e.peerUid) || num.equals(e.contactId)
                            || String.valueOf(e.id).equals(num))) {
                        Log.i(TAG, "RecentProbe: ambiguous name resolved by group hint " + hint);
                        return e;
                    }
                }
            } else if (hint.startsWith("private_")) {
                String num = hint.substring("private_".length());
                for (Entry e : matches) {
                    if (e.chatType == 1 && (num.equals(e.peerUid) || String.valueOf(e.id).equals(num))) {
                        Log.i(TAG, "RecentProbe: ambiguous name resolved by private hint " + hint);
                        return e;
                    }
                }
            }
        }
        // 次选：按 chatTypeHint 过滤
        if (chatTypeHint == 1 || chatTypeHint == 2) {
            List<Entry> byType = new ArrayList<>();
            for (Entry e : matches) if (e.chatType == chatTypeHint) byType.add(e);
            if (byType.size() == 1) {
                Log.i(TAG, "RecentProbe: ambiguous name resolved by chatTypeHint " + chatTypeHint);
                return byType.get(0);
            }
            if (!byType.isEmpty()) matches = byType;
        }
        Log.w(TAG, "RecentProbe: ambiguous name '" + title + "' matches=" + matches.size()
                + ", hint=" + hint + " chatTypeHint=" + chatTypeHint + ", picking first");
        return matches.get(0);
    }

    /**
     * 重名会话锁定：在多个同名条目里挑出「刚刚发来消息」的那一条。
     *
     * 关键：通知到达瞬间内核的最近会话缓存可能还没刷新（实测通知 postedAt 后 171ms 查询时
     * 多条同名会话的 lastTime 仍是较早的旧值），所以必须轮询重试，
     * 直到出现 lastTime 与 postedAt 接近的条目。
     *
     * 优先级：
     *   1) 条目 lastTime 与 postedAt 差值 ≤ WINDOW（10s）→ 取差值最小者，立即返回
     *   2) 轮询超时（2.5s）仍无接近者 → 取 lastTime 最大者，其次列表第一条
     */
    static final long MATCH_WINDOW_MS = 3_000L;
    /** v2.20：不再 250ms×12 轮询；单次查询的回调等待上限。 */
    static final long POLL_TOTAL_MS = 800L;
    static final long POLL_INTERVAL_MS = 200L;

    /** findTop 的结果包装：entry + 是否高置信度（正文命中 / 时间窗口内 / 唯一候选）。 */
    static final class TopResult {
        Entry entry;
        boolean confident;
        TopResult(Entry e, boolean c) { entry = e; confident = c; }
    }

    static TopResult findTopEx(String title, long refTimeMs, String notifText) {
        return findTopEx(title, refTimeMs, notifText, 0);
    }

    /**
     * 当目标会话暂不在 recent 列表中时，直接从 PendingIntent extras 构造高置信度 Entry。
     *   - 群聊（key_chat_type == 2）：从 key_peerId / key_peerUin / troop_uin 提取群号，
     *     需满足 Sender.isValidPeerUid(2, grp)。
     *   - 私聊：key_peerId 需满足 Sender.isValidPeerUid(1, piUid)。
     */
    static Entry entryFromPiExtras(String piExtras, String title, long refTimeMs) {
        if (piExtras == null || piExtras.isEmpty()) return null;
        long piUin = parseLongKey(piExtras, "key_peerUin=");
        int piType = (int) parseLongKey(piExtras, "key_chat_type=");
        String piUid = parseStrKey(piExtras, "key_peerId=");

        if (piType == 2) {
            String grp = (piUid != null && Sender.isValidPeerUid(2, piUid)) ? piUid
                    : (piUin > 0 ? String.valueOf(piUin) : null);
            if (!Sender.isValidPeerUid(2, grp)) {
                grp = parseStrKey(piExtras, "troop_uin=");
            }
            if (Sender.isValidPeerUid(2, grp)) {
                Entry e = new Entry();
                e.chatType = 2;
                e.peerUid = grp;
                e.contactId = grp;
                if (piUin > 0) {
                    e.peerUin = piUin;
                } else {
                    try { e.peerUin = Long.parseLong(grp); } catch (Throwable ignored) {}
                }
                e.peerName = title;
                e.lastTime = refTimeMs;
                return e;
            }
            return null;
        }

        if (piUid != null && Sender.isValidPeerUid(1, piUid)) {
            Entry e = new Entry();
            e.chatType = 1;
            e.peerUid = piUid;
            e.peerUin = piUin;
            e.peerName = title;
            e.lastTime = refTimeMs;
            return e;
        }
        return null;
    }

    static TopResult findTopEx(String title, long refTimeMs, String notifText, int notifId) {
        if (title == null || title.trim().isEmpty()) return null;
        String t = title.trim();
        String want = notifText == null ? "" : notifText.trim();
        // ⓪ 通知 PendingIntent 里携带的 key_peerUin / key_peerId 是最可靠的目标标识（重名完全免疫）
        String piExtras = NotifIntentStore.lookup(notifId, t, want);
        if (piExtras != null && !piExtras.isEmpty()) {
            long piUin = parseLongKey(piExtras, "key_peerUin=");
            int piType = (int) parseLongKey(piExtras, "key_chat_type=");
            if (piUin > 0) {
                for (Entry e : fetch()) {
                    if (e.peerUin == piUin) {
                        Log.i(TAG, "RecentProbe: TOP '" + t + "' by PI key_peerUin=" + piUin
                                + " -> chatType=" + e.chatType + " uid=" + e.peerUid
                                + " contactId=" + e.contactId + " peerName=" + e.peerName);
                        return new TopResult(e, true);
                    }
                }
            }
            // 会话不在最近列表（新消息刚来、缓存未刷新）：PI extras 里往往直接带
            // 私聊 key_peerId=u_xxx 或群聊 key_chat_type=2 + 群号，可跳过 recent 直接锁定。
            Entry direct = entryFromPiExtras(piExtras, t, refTimeMs);
            if (direct != null) {
                Log.i(TAG, "RecentProbe: TOP '" + t + "' by PI direct uid=" + direct.peerUid
                        + " chatType=" + direct.chatType + " (not in recent, direct)");
                return new TopResult(direct, true);
            }
            // 私聊且没有 key_peerId：用 uin 走 IRelationNTUinAndUidApi 换 uid。
            if (piUin > 0 && piType != 2) {
                String byUin = Sender.resolveFor(String.valueOf(piUin));
                if (Sender.isValidPeerUid(1, byUin)) {
                    Entry e = new Entry();
                    e.peerUid = byUin;
                    e.peerUin = piUin;
                    e.chatType = 1;
                    e.peerName = t;
                    e.lastTime = refTimeMs;
                    Log.i(TAG, "RecentProbe: TOP '" + t + "' by PI uin->uid " + piUin
                            + " -> " + byUin + " (not in recent, resolved)");
                    return new TopResult(e, true);
                }
            }
            if (piUin > 0) {
                Log.w(TAG, "RecentProbe: TOP '" + t + "' PI uin=" + piUin + " not in recent, fallback");
            }
        }
        long deadline = System.currentTimeMillis() + POLL_TOTAL_MS;
        Entry bestIncomingByDiff = null;
        long bestIncomingDiff = Long.MAX_VALUE;
        Entry bestAnyByDiff = null;
        long bestAnyDiff = Long.MAX_VALUE;
        int attempt = 0;
        while (true) {
            List<Entry> matches = collectMatches(t);
            if (!matches.isEmpty() && matches.size() == 1) {
                Log.i(TAG, "RecentProbe: TOP '" + t + "' unique match uid=" + matches.get(0).peerUid
                        + " chatType=" + matches.get(0).chatType);
                return new TopResult(matches.get(0), true);
            }
            if (matches.isEmpty()) {
                if (System.currentTimeMillis() >= deadline) return null;
                sleepQuiet(POLL_INTERVAL_MS);
                continue;
            }

            StringBuilder dbg = new StringBuilder();
            Entry contentHit = null;
            int contentHits = 0;
            for (Entry e : matches) {
                boolean incoming = e.msgUid != 0;
                long diff = (e.lastTime > 0 && refTimeMs > 0) ? Math.abs(e.lastTime - refTimeMs) : Long.MAX_VALUE;
                dbg.append(e.peerUid).append('@').append(e.lastTime)
                   .append("(uid=").append(e.msgUid).append(",abs=").append(shorten(e.abstractText, 16)).append(") ");
                if (!want.isEmpty() && want.equals(e.abstractText)) {
                    // 正文一致优先，但优先采信对方发来的条目
                    if (incoming || contentHit == null) { contentHit = e; }
                    if (incoming) contentHits++;
                }
                if (incoming && diff < bestIncomingDiff) { bestIncomingDiff = diff; bestIncomingByDiff = e; }
                if (diff < bestAnyDiff) { bestAnyDiff = diff; bestAnyByDiff = e; }
            }
            Log.i(TAG, "RecentProbe: TOP poll#" + attempt + " title=" + t
                    + " ref=" + refTimeMs + " want=" + shorten(want, 24)
                    + " cands=[" + dbg.toString().trim() + "]");
            attempt++;

            if (contentHit != null && (contentHit.msgUid != 0 || contentHits > 0 || bestIncomingByDiff == null)) {
                Log.i(TAG, "RecentProbe: TOP '" + t + "' by CONTENT '" + want + "' -> chatType="
                        + contentHit.chatType + " uid=" + contentHit.peerUid
                        + " contactId=" + contentHit.contactId + " lastTime=" + contentHit.lastTime);
                return new TopResult(contentHit, true);
            }
            if (bestIncomingByDiff != null && bestIncomingDiff <= MATCH_WINDOW_MS) {
                Log.i(TAG, "RecentProbe: TOP '" + t + "' by TIME(incoming) ref=" + refTimeMs
                        + " lastTime=" + bestIncomingByDiff.lastTime + " diff=" + bestIncomingDiff
                        + " chatType=" + bestIncomingByDiff.chatType + " uid=" + bestIncomingByDiff.peerUid
                        + " contactId=" + bestIncomingByDiff.contactId);
                return new TopResult(bestIncomingByDiff, true);
            }
            if (bestAnyByDiff != null && bestAnyDiff <= MATCH_WINDOW_MS) {
                Log.i(TAG, "RecentProbe: TOP '" + t + "' by TIME(any) ref=" + refTimeMs
                        + " lastTime=" + bestAnyByDiff.lastTime + " diff=" + bestAnyDiff
                        + " chatType=" + bestAnyByDiff.chatType + " uid=" + bestAnyByDiff.peerUid
                        + " contactId=" + bestAnyByDiff.contactId);
                return new TopResult(bestAnyByDiff, true);
            }
            if (System.currentTimeMillis() >= deadline) break;
            sleepQuiet(POLL_INTERVAL_MS);
        }
        if (bestIncomingByDiff != null && bestIncomingByDiff.lastTime > 0) {
            Log.w(TAG, "RecentProbe: TOP '" + t + "' timeout(low-conf), best incoming lastTime="
                    + bestIncomingByDiff.lastTime + " diff=" + bestIncomingDiff + " chatType="
                    + bestIncomingByDiff.chatType + " uid=" + bestIncomingByDiff.peerUid
                    + " contactId=" + bestIncomingByDiff.contactId);
            return new TopResult(bestIncomingByDiff, false);
        }
        if (bestAnyByDiff != null && bestAnyByDiff.lastTime > 0) {
            Log.w(TAG, "RecentProbe: TOP '" + t + "' timeout(low-conf), best any lastTime="
                    + bestAnyByDiff.lastTime + " diff=" + bestAnyDiff + " chatType="
                    + bestAnyByDiff.chatType + " uid=" + bestAnyByDiff.peerUid
                    + " contactId=" + bestAnyByDiff.contactId);
            return new TopResult(bestAnyByDiff, false);
        }
        Log.w(TAG, "RecentProbe: TOP '" + t + "' no usable candidate");
        return null;
    }

    static Entry findTop(String title, long refTimeMs) {
        return findTop(title, refTimeMs, null);
    }

    /**
     * 重名会话锁定（带正文比对）：先按 peerName/remark 收集候选，再在候选里：
     *   1) 对方发来（msgUid != 0）且摘要正文与通知正文一致 → 命中（最可靠）
     *   2) 对方发来且最后消息时间与通知到达时间接近（≤3s）→ 命中
     *   都不满足时轮询等待 QQ 刷新最近会话缓存，最多 3s。
     *
     * 说明：自己发出去的消息会把 lastTime 刷到当前时间且 msgUid=0，
     * 若不区分 msgUid，回复后再 sweep 重放旧通知时会误锁到刚发过消息的会话。
     */
    static Entry findTop(String title, long refTimeMs, String notifText) {
        TopResult r = findTopEx(title, refTimeMs, notifText);
        return r == null ? null : r.entry;
    }

    /** 按标题收集候选：先精确匹配 peerName；没有再匹配 remark；再匹配 sendNickName。 */
    private static List<Entry> collectMatches(String title) {
        List<Entry> all = fetch();
        List<Entry> byPeer = new ArrayList<>();
        for (Entry e : all) if (title.equals(e.peerName)) byPeer.add(e);
        if (!byPeer.isEmpty()) return byPeer;
        List<Entry> byRemark = new ArrayList<>();
        for (Entry e : all) if (e.remark != null && !e.remark.isEmpty() && title.equals(e.remark)) byRemark.add(e);
        if (!byRemark.isEmpty()) return byRemark;
        List<Entry> byNick = new ArrayList<>();
        for (Entry e : all) if (e.sendNick != null && !e.sendNick.isEmpty() && title.equals(e.sendNick)) byNick.add(e);
        return byNick;
    }

    /** 提取 RecentContactInfo.getAbstractContent() 里第一条元素的 content 文本。 */
    private static String abstractTextOf(Object raw) {
        try {
            Object ac = callMethod(raw, "getAbstractContent");
            if (ac instanceof Iterable) {
                for (Object el : (Iterable<?>) ac) {
                    if (el == null) continue;
                    String c = strOf(el, "getContent");
                    if (c != null && !c.isEmpty()) return c;
                    String ts = String.valueOf(el);
                    int i = ts.indexOf("content=");
                    if (i >= 0) {
                        int j = ts.indexOf(',', i);
                        if (j < 0) j = ts.indexOf('}', i);
                        if (j > i) return ts.substring(i + 8, j).trim();
                    }
                }
            }
        } catch (Throwable ignored) {}
        return "";
    }

    private static Object callMethod(Object o, String name) {
        try {
            Method m = o.getClass().getMethod(name);
            return m.invoke(o);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String shorten(String s, int n) {
        if (s == null) return "";
        return s.length() <= n ? s : s.substring(0, n) + "…";
    }

    /** 从 key=value; 串里取指定前缀后的数字值（如 key_peerUin=1234567890;）。 */
    static long parseLongKey(String dump, String prefix) {
        if (dump == null || prefix == null) return 0;
        int i = dump.indexOf(prefix);
        if (i < 0) return 0;
        int start = i + prefix.length();
        int end = start;
        while (end < dump.length() && Character.isDigit(dump.charAt(end))) end++;
        if (end <= start) return 0;
        try {
            return Long.parseLong(dump.substring(start, end));
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 从 key=value; 串里取指定前缀后的字符串值（如 key_peerId=u_xxx;）。 */
    static String parseStrKey(String dump, String prefix) {
        if (dump == null || prefix == null) return null;
        int i = dump.indexOf(prefix);
        if (i < 0) return null;
        int start = i + prefix.length();
        int end = dump.indexOf(';', start);
        if (end < 0) end = dump.length();
        String v = dump.substring(start, end).trim();
        return v.isEmpty() ? null : v;
    }

    static long diffOf(Entry e, long postedAt) {
        if (e == null || e.lastTime <= 0 || postedAt <= 0) return Long.MAX_VALUE;
        return Math.abs(e.lastTime - postedAt);
    }

    private static void sleepQuiet(long ms) {
        try { Thread.sleep(ms); } catch (Throwable ignored) {}
    }

    /** 最近一次 fetchRaw 拿到的 CompleteRecentContactInfo（诊断用）。 */
    private static volatile Object sLastComplete;

    /** 诊断：输出重名条目及样例条目的原始 getter 值（确认 lastTime 等字段名）。 */
    static String entryDump() {
        List<Entry> all = fetch();
        Map<String, Integer> nameCounts = new HashMap<>();
        for (Entry e : all) {
            if (e.peerName != null && !e.peerName.isEmpty()) {
                Integer c = nameCounts.get(e.peerName);
                nameCounts.put(e.peerName, c == null ? 1 : c + 1);
            }
        }
        StringBuilder sb = new StringBuilder();
        sb.append("count=").append(all.size()).append('\n');
        int matched = 0;
        for (Entry e : all) {
            Integer c = e.peerName == null ? null : nameCounts.get(e.peerName);
            if (c != null && c > 1) {
                sb.append("DUP chatType=").append(e.chatType)
                  .append(" contactId=").append(e.contactId)
                  .append(" peerUid=").append(e.peerUid)
                  .append(" id=").append(e.id)
                  .append(" lastTime=").append(e.lastTime)
                  .append(" sendNick=").append(e.sendNick)
                  .append(" peerName=").append(e.peerName).append('\n');
                matched++;
            }
        }
        if (matched == 0) {
            int limit = Math.min(3, all.size());
            for (int i = 0; i < limit; i++) {
                Entry e = all.get(i);
                sb.append("SAMPLE chatType=").append(e.chatType)
                  .append(" contactId=").append(e.contactId)
                  .append(" peerUid=").append(e.peerUid)
                  .append(" id=").append(e.id)
                  .append(" lastTime=").append(e.lastTime)
                  .append(" sendNick=").append(e.sendNick)
                  .append(" peerName=").append(e.peerName).append('\n');
            }
        }
        // 原始对象全部 getter（确认内核返回了哪些时间字段；限制条数避免过长）
        int shown = 0;
        for (Object raw : fetchRaw()) {
            if (shown >= 5) break;
            String pn = strOf(raw, "getPeerName");
            String rm = strOf(raw, "getRemark");
            Integer c = pn == null ? null : nameCounts.get(pn);
            boolean isDup = c != null && c > 1;
            if (isDup || (rm != null && !rm.isEmpty())) {
                sb.append("--- RAW #").append(shown++).append(" peerName=").append(pn)
                  .append(" remark=").append(rm).append(" ---\n");
                sb.append(rawGetters(raw));
            }
        }
        Object complete = sLastComplete;
        if (complete != null) {
            sb.append("--- COMPLETE ").append(complete.getClass().getName()).append(" ---\n");
            sb.append(rawGetters(complete));
        }
        return sb.toString();
    }

    /** 列出对象所有无参、非 void 的公开 getter（v2.17：从 Dumper 内联，debug-only 的 Dumper 移出 main 后仍可供 ENTRYDUMP 使用）。 */
    private static String rawGetters(Object o) {
        StringBuilder sb = new StringBuilder();
        Class<?> c = o.getClass();
        int n = 0;
        for (Method m : c.getMethods()) {
            if (m.getParameterCount() != 0) continue;
            if (m.getReturnType() == void.class) continue;
            if (m.getDeclaringClass() == Object.class) continue;
            String name = m.getName();
            if (!(name.startsWith("get") || name.startsWith("is"))) continue;
            try {
                Object v = m.invoke(o);
                String s = String.valueOf(v);
                if (s.length() > 120) s = s.substring(0, 120) + "…";
                sb.append("    ").append(name).append("() = ").append(s)
                  .append("  [").append(m.getReturnType().getSimpleName()).append("]\n");
                n++;
            } catch (Throwable t) {
                sb.append("    ").append(name).append("() !! ")
                  .append(t.getClass().getSimpleName()).append('\n');
            }
            if (n > 40) { sb.append("    ... more getters\n"); break; }
        }
        return sb.toString();
    }

    /** 探针文本（SNAP 命令用）。 */
    static String snapshot() {
        StringBuilder sb = new StringBuilder();
        List<Entry> all = fetch();
        sb.append("count=").append(all.size()).append('\n');
        int i = 0;
        for (Entry e : all) {
            sb.append('#').append(i++).append(" chatType=").append(e.chatType)
              .append(" contactId=").append(e.contactId)
              .append(" peerUid=").append(e.peerUid)
              .append(" peerUin=").append(e.peerUin)
              .append(" id=").append(e.id)
              .append(" lastTime=").append(e.lastTime)
              .append(" msgUid=").append(e.msgUid)
              .append(" peerName=").append(e.peerName).append('\n');
        }
        return sb.toString();
    }

    private static long normalizeTime(long t) {
        if (t <= 0) return 0;
        // 秒级（约 1.7e9）→ 毫秒
        if (t < 10_000_000_000L) return t * 1000L;
        return t;
    }

    private static long longOfAny(Object o, String[] getters, long def) {
        for (String g : getters) {
            long v = longOf(o, g, 0);
            if (v > 0) return v;
        }
        return def;
    }

    private static String strOf(Object o, String g) {
        try {
            Object v = o.getClass().getMethod(g).invoke(o);
            return v == null ? null : v.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    private static int intOf(Object o, String g, int def) {
        try {
            Object v = o.getClass().getMethod(g).invoke(o);
            return v instanceof Number ? ((Number) v).intValue() : def;
        } catch (Throwable t) {
            return def;
        }
    }

    private static long longOf(Object o, String g, long def) {
        try {
            Object v = o.getClass().getMethod(g).invoke(o);
            return v instanceof Number ? ((Number) v).longValue() : def;
        } catch (Throwable t) {
            return def;
        }
    }

    private static Object defaultReturn(Class<?> rt) {
        if (rt == boolean.class) return false;
        if (rt == int.class) return 0;
        if (rt == long.class) return 0L;
        if (rt == short.class) return (short) 0;
        if (rt == byte.class) return (byte) 0;
        if (rt == char.class) return (char) 0;
        if (rt == float.class) return 0f;
        if (rt == double.class) return 0d;
        return null;
    }
}
