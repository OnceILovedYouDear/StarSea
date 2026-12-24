package com.islandrelay.qqsend;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * QQ 通知 contentIntent（action=com.tencent.mobileqq.action.MAINACTIVITY）的 extras 缓存。
 *
 * 由 IslandRelayModule 在 QQ 进程 hook PendingIntent.getActivity/getBroadcast 时写入，
 * 再在 NotificationManager.notify hook 里按「通知标题 + 正文」关联到具体通知。
 * CommandServer 的 TOP 命令可据此拿到该通知真正的目标 uin / chatType，解决重名会话。
 */
public final class NotifIntentStore {

    private static final int MAX = 64;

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

    private NotifIntentStore() {}

    public static synchronized void rememberIntent(String extras) {
        if (extras == null || extras.isEmpty()) return;
        sLastExtras = extras;
        sLastExtrasAt = System.currentTimeMillis();
        // extras 自带 param_notifyid=<id>，直接按通知 id 建档（不等 notify hook）
        long nid = parseLong(extras, "param_notifyid=");
        if (nid > 0 && nid < Integer.MAX_VALUE) {
            int id = (int) nid;
            sById.remove(id);
            sTitleById.remove(id);
            sById.put(id, extras);
            if (sById.size() > MAX) {
                java.util.Iterator<Integer> it = sById.keySet().iterator();
                while (it.hasNext() && sById.size() > MAX) { it.next(); it.remove(); }
            }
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
        String ex = sLastExtras;
        long at = sLastExtrasAt;
        if (ex == null || ex.isEmpty()) return;
        // 只接受 60 秒内捕获的 intent，避免把旧会话的 extras 绑到新通知
        if (System.currentTimeMillis() - at > 60_000L) return;
        String t = com.islandrelay.ReplyKeys.normalizeTitle(title == null ? "" : title);
        String b = text == null ? "" : text.trim();
        String key = t + "|" + b;
        sByNotif.remove(key);
        sByNotif.put(key, ex);
        if (id > 0) {
            sById.remove(id);
            sById.put(id, ex);
            sTitleById.remove(id);
            if (!t.isEmpty()) sTitleById.put(id, t);
            if (sById.size() > MAX) {
                java.util.Iterator<Integer> it = sById.keySet().iterator();
                while (it.hasNext() && sById.size() > MAX) { it.next(); it.remove(); }
            }
        }
        if (sByNotif.size() > MAX) {
            java.util.Iterator<Map.Entry<String, String>> it = sByNotif.entrySet().iterator();
            while (it.hasNext() && sByNotif.size() > MAX) { it.next(); it.remove(); }
        }
    }

    /**
     * 按通知 id 优先，其次按标题+正文取最近一次绑定的 extras。
     *
     * v2.27：id 命中还要求「绑定时记录的标题」与本次一致，否则视为通知 id 已被
     * 另一个会话复用，跳过 id 分支走标题匹配。bound==null 或 want 为空时保守采用。
     */
    public static synchronized String lookup(int id, String title, String text) {
        String want = com.islandrelay.ReplyKeys.normalizeTitle(title == null ? "" : title);
        if (id > 0) {
            String bound = sTitleById.get(id);
            if (bound == null || want.isEmpty() || bound.equals(want)) {
                String v = sById.get(id);
                if (v != null) return v;
            }
        }
        return lookup(title, text);
    }

    /** 按通知标题+正文取最近一次绑定的 extras。 */
    public static synchronized String lookup(String title, String text) {
        String t = com.islandrelay.ReplyKeys.normalizeTitle(title == null ? "" : title);
        String b = text == null ? "" : text.trim();
        String key = t + "|" + b;
        String v = sByNotif.get(key);
        if (v != null) return v;
        // 标题匹配兜底（正文可能被 QQ 截断/带后缀）
        String best = null;
        for (Map.Entry<String, String> e : sByNotif.entrySet()) {
            String k = e.getKey();
            if (k.startsWith(t + "|")) best = e.getValue();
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
}
