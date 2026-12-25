package com.islandrelay.qqsend;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * QQ 通知 contentIntent（action=com.tencent.mobileqq.action.MAINACTIVITY）的 extras 缓存。
 *
 * 由 IslandRelayModule 在 QQ 进程 hook PendingIntent.getActivity/getBroadcast 时写入，
 * 再在 NotificationManager.notify hook 里按「通知标题 + 正文」关联到具体通知。
 * CommandServer 的 TOP 命令可据此拿到该通知真正的目标 uin / chatType，解决重名会话。
 */
public final class NotifIntentStore {

    static final int MAX = 64;

    /** 无 param_notifyid 兜底绑定时允许的最大时间窗（ms），防止并发通知串话。 */
    static final long FALLBACK_WINDOW_MS = 3_000L;

    /** 携带匹配 param_notifyid 时允许绑定通知的最大时间窗（ms）。 */
    static final long EXACT_WINDOW_MS = 60_000L;

    /** 精确建档但尚未补录标题的 id 在 lookup 时允许直接采信的最大短窗（ms）。 */
    static final long UNBOUND_EXACT_LOOKUP_WINDOW_MS = 5_000L;

    /** 最近一次 PendingIntent.getActivity 捕获的 extras（未关联通知前暂存）。 */
    private static volatile String sLastExtras;
    private static volatile long sLastExtrasAt;

    /** key = title + "|" + text 或 notifyId → extras 文本。 */
    private static final LinkedHashMap<String, String> sByNotif = new LinkedHashMap<>();
    private static final LinkedHashMap<Integer, String> sById = new LinkedHashMap<>();
    /**
     * id -> 绑定时归一化后的会话标题（v2.27）。
     *
     * QQ 会复用 512 / 515 / 516 这类通知 id：同一个 id 先后属于不同会话时，
     * 单看 sById 会把「上一个会话的 key_peerId」当成当前会话的目标，导致发错人。
     * 这里记住绑定时的标题，lookup 时先核对标题一致才采用。
     */
    private static final LinkedHashMap<Integer, String> sTitleById = new LinkedHashMap<>();
    /** 已通过 extras 内 param_notifyid 精确建档的通知 id 集合，禁止被不相关 sLastExtras 覆盖。 */
    private static final Set<Integer> sExactIds = new HashSet<>();
    /** id 最近一次写入 sById 的时间戳，用于判断精确建档后的短窗标题补录。 */
    private static final Map<Integer, Long> sIdAt = new HashMap<>();

    private NotifIntentStore() {}

    public static synchronized void rememberIntent(String extras) {
        rememberIntent(extras, System.currentTimeMillis());
    }

    static synchronized void rememberIntent(String extras, long nowMs) {
        if (extras == null || extras.isEmpty()) return;
        sLastExtras = extras;
        sLastExtrasAt = nowMs;
        // extras 自带 param_notifyid=<id>，直接按通知 id 建档（不等 notify hook）
        long nid = parseLong(extras, "param_notifyid=");
        if (nid > 0 && nid < Integer.MAX_VALUE) {
            int id = (int) nid;
            sById.remove(id);
            sTitleById.remove(id);
            sById.put(id, extras);
            sExactIds.add(id);
            sIdAt.put(id, nowMs);
            evictIdIfNeeded();
        }
    }

    private static void evictIdIfNeeded() {
        if (sById.size() <= MAX) return;
        Iterator<Integer> it = sById.keySet().iterator();
        while (it.hasNext() && sById.size() > MAX) {
            Integer evictedId = it.next();
            it.remove();
            sTitleById.remove(evictedId);
            sExactIds.remove(evictedId);
            sIdAt.remove(evictedId);
        }
    }

    private static long parseLong(String s, String prefix) {
        int i = s.indexOf(prefix);
        if (i < 0) return 0;
        int start = i + prefix.length();
        int end = start;
        while (end < s.length() && Character.isDigit(s.charAt(end))) end++;
        if (end <= start) return 0;
        try { return Long.parseLong(s.substring(start, end)); } catch (Throwable t) { return 0; }
    }

    public static String lastIntent() {
        return sLastExtras;
    }

    public static long lastIntentAt() {
        return sLastExtrasAt;
    }

    /** 通知 notify 时调用：把最近捕获的 MAINACTIVITY extras 绑定到该通知的标题/正文与通知 id。 */
    public static synchronized void bindNotification(int id, String title, String text, long when) {
        bindNotification(id, title, text, when, System.currentTimeMillis());
    }

    static synchronized void bindNotification(int id, String title, String text, long when, long nowMs) {
        String t = com.islandrelay.ReplyKeys.stripUnreadSuffix(title == null ? "" : title);
        String b = text == null ? "" : text.trim();

        String ex = sLastExtras;
        long at = sLastExtrasAt;
        long lastNid = (ex != null && !ex.isEmpty()) ? parseLong(ex, "param_notifyid=") : 0;

        boolean hasExact = id > 0 && sExactIds.contains(id) && sById.containsKey(id);
        boolean hasRecentUnboundLast = ex != null && !ex.isEmpty() && lastNid == 0
                && (nowMs - at <= FALLBACK_WINDOW_MS);
        String chosen = null;
        boolean updateById = false;

        if (id > 0 && ex != null && !ex.isEmpty() && lastNid == id) {
            // sLastExtras 携带的 param_notifyid 与当前 id 精确一致
            if (nowMs - at <= EXACT_WINDOW_MS) {
                chosen = ex;
                updateById = true;
            }
        } else if (hasExact) {
            String oldTitle = sTitleById.get(id);
            Long idAt = sIdAt.get(id);
            if (oldTitle != null && !t.isEmpty() && !oldTitle.equals(t) && hasRecentUnboundLast) {
                // 新通知标题与旧绑定标题不同，且短窗内刚捕获到无冲突 param_notifyid 的新 intent：
                // 说明该通知 id 已被无 param_notifyid 的新会话复用，清掉旧 exact 标记并更新映射。
                sExactIds.remove(id);
                chosen = ex;
                updateById = true;
            } else if (oldTitle == null && idAt != null && nowMs - idAt <= EXACT_WINDOW_MS) {
                // 尚未补录标题且处于 60s 精确建档窗内；仅当建档之后没有出现新的无 id 复用 intent 时补录。
                boolean reuseSign = hasRecentUnboundLast && at > idAt;
                if (!reuseSign) {
                    chosen = sById.get(id);
                    if (!t.isEmpty()) {
                        sTitleById.put(id, t);
                    }
                } else {
                    return;
                }
            } else {
                return;
            }
        } else if (hasRecentUnboundLast) {
            // 目标 id 尚未由 param_notifyid 精确建档，且 sLastExtras 未归属其他 notifyId，
            // 仅在极短时间窗（<= 3000ms）内允许兜底绑定。
            chosen = ex;
            updateById = (id > 0);
        }

        if (chosen == null || chosen.isEmpty()) return;

        if (!t.isEmpty()) {
            String key = t + "|" + b;
            sByNotif.remove(key);
            sByNotif.put(key, chosen);
            if (sByNotif.size() > MAX) {
                Iterator<Map.Entry<String, String>> it = sByNotif.entrySet().iterator();
                while (it.hasNext() && sByNotif.size() > MAX) { it.next(); it.remove(); }
            }
        }

        if (updateById && id > 0) {
            sById.remove(id);
            sById.put(id, chosen);
            sIdAt.put(id, nowMs);
            if (lastNid == id) {
                sExactIds.add(id);
            }
            sTitleById.remove(id);
            if (!t.isEmpty()) sTitleById.put(id, t);
            evictIdIfNeeded();
        }
    }

    /**
     * 按通知 id 优先，其次按标题+正文取最近一次绑定的 extras。
     *
     * id 命中时：
     *   - 若存在已绑定标题记录，必须与本次查询标题严格一致（查询标题为空亦视为不一致）；
     *   - 若尚未记录标题（bound == null），仅当该 id 为精确建档且仍在短窗（<= 5000ms）内才采信，
     *     超窗或非精确建档的未确认映射不再盲信，跳过走标题匹配。
     */
    public static synchronized String lookup(int id, String title, String text) {
        return lookup(id, title, text, System.currentTimeMillis());
    }

    static synchronized String lookup(int id, String title, String text, long nowMs) {
        String want = com.islandrelay.ReplyKeys.stripUnreadSuffix(title == null ? "" : title);
        if (id > 0) {
            String bound = sTitleById.get(id);
            if (bound != null) {
                if (!want.isEmpty() && bound.equals(want)) {
                    String v = sById.get(id);
                    if (v != null) return v;
                }
            } else if (sExactIds.contains(id)) {
                Long idAt = sIdAt.get(id);
                if (idAt != null && nowMs - idAt >= 0 && nowMs - idAt <= UNBOUND_EXACT_LOOKUP_WINDOW_MS) {
                    String v = sById.get(id);
                    if (v != null) return v;
                }
            }
        }
        if (want.isEmpty()) return null;
        return lookup(title, text);
    }

    /** 按通知标题+正文取最近一次绑定的 extras；空标题直接返回 null，不走模糊兜底。 */
    public static synchronized String lookup(String title, String text) {
        String t = com.islandrelay.ReplyKeys.stripUnreadSuffix(title == null ? "" : title);
        if (t.isEmpty()) return null;
        String b = text == null ? "" : text.trim();
        String key = t + "|" + b;
        String v = sByNotif.get(key);
        if (v != null) return v;
        // 标题匹配兜底（正文可能被 QQ 截断/带后缀）
        String best = null;
        String prefix = t + "|";
        for (Map.Entry<String, String> e : sByNotif.entrySet()) {
            if (e.getKey().startsWith(prefix)) best = e.getValue();
        }
        return best;
    }

    public static synchronized String dump() {
        StringBuilder sb = new StringBuilder();
        sb.append("lastAt=").append(sLastExtrasAt).append(" last=").append(sLastExtras).append('\n');
        for (Map.Entry<Integer, String> e : sById.entrySet()) {
            sb.append("id=").append(e.getKey()).append(" => ").append(e.getValue()).append('\n');
        }
        for (Map.Entry<String, String> e : sByNotif.entrySet()) {
            sb.append(e.getKey()).append(" => ").append(e.getValue()).append('\n');
        }
        return sb.toString();
    }

    /** 仅测试用：清空静态缓存。 */
    static synchronized void resetForTest() {
        sLastExtras = null;
        sLastExtrasAt = 0L;
        sByNotif.clear();
        sById.clear();
        sTitleById.clear();
        sExactIds.clear();
        sIdAt.clear();
    }

    /** 仅测试用：当前 sById 条目数。 */
    static synchronized int byIdSizeForTest() {
        return sById.size();
    }

    /** 仅测试用：当前 sTitleById 条目数。 */
    static synchronized int titleByIdSizeForTest() {
        return sTitleById.size();
    }

    /** 仅测试用：查询指定 id 当前绑定的标题。 */
    static synchronized String boundTitleForTest(int id) {
        return sTitleById.get(id);
    }

    /** 仅测试用：查询指定 id 是否处于精确建档集合中。 */
    static synchronized boolean isExactIdForTest(int id) {
        return sExactIds.contains(id);
    }
}
