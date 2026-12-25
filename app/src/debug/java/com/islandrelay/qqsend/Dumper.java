package com.islandrelay.qqsend;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 自省器：把 QQ 内部的真实结构打印出来。
 *
 * 为什么需要：
 *   反射要写对方法名 / 字段名，靠猜会反复失败并反复重启。
 *   这里一次性输出：
 *     - 可用 runtime service 列表（哪些接口能拿到）
 *     - 最近会话列表的每一条：所有无参 getter 的返回值
 *     - 好友列表的前若干条：同上
 *   拿到真实输出后，解析逻辑一次就写对。
 */
public final class Dumper {

    private static final int MAX_ITEMS = 8;

    private Dumper() {}

    /** 服务可用性探测：KNOWN_SERVICES 里哪些能拿到实例。 */
    static String dumpServices(Object app) {
        StringBuilder sb = new StringBuilder();
        String[] names = {
                "com.tencent.qqnt.kernel.api.IKernelService",
                "com.tencent.qqnt.msg.api.IRecentContactService",
                "com.tencent.qqnt.msg.api.IRecentContactApi",
                "com.tencent.qqnt.msg.api.IMsgUtilApi",
                "com.tencent.qqnt.ntrelation.friendsinfo.api.IFriendsInfoService",
                "com.tencent.relation.common.api.IRelationNTUinAndUidApi",
                "com.tencent.mobileqq.activity.recent.RecentDataListManager",
                "com.tencent.mobileqq.activity.recent.data.RecentUser",
        };
        for (String n : names) {
            Object v = null;
            String note = "";
            try {
                Class<?> c = Class.forName(n, false, Sender.loaderPub());
                try {
                    Method m = app.getClass().getMethod("getRuntimeService", Class.class, String.class);
                    v = m.invoke(app, c, "");
                } catch (java.lang.reflect.InvocationTargetException e) {
                    note = " threw:" + e.getCause();
                } catch (Throwable t) {
                    note = " fail:" + t.getClass().getSimpleName();
                }
                sb.append("SVC ").append(n).append(" -> ")
                  .append(v == null ? "null" : v.getClass().getName())
                  .append(note).append('\n');
            } catch (ClassNotFoundException e) {
                sb.append("SVC ").append(n).append(" -> CLASS_NOT_FOUND\n");
            } catch (Throwable t) {
                sb.append("SVC ").append(n).append(" -> ERR ").append(t).append('\n');
            }
        }
        return sb.toString();
    }

    /** 把某个 Iterable 里前 N 个对象的所有无参 getter 打出来。 */
    static String dumpList(String label, Iterable<?> it) {        StringBuilder sb = new StringBuilder();
        int i = 0;
        for (Object o : it) {
            if (i >= MAX_ITEMS) { sb.append("... more\n"); break; }
            sb.append("--- ").append(label).append('[').append(i).append("] ")
              .append(o.getClass().getName()).append('\n');
            sb.append(getters(o));
            i++;
        }
        if (i == 0) sb.append("--- ").append(label).append(": EMPTY\n");
        return sb.toString();
    }

    /** 列出对象所有无参、非 void 的公开方法，调用并输出返回值。 */
    static String getters(Object o) {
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

    /** 列出最近会话：找所有名字像 getRecent 的方法，挨个试。 */
    static String dumpRecent(Object app) {
        StringBuilder sb = new StringBuilder();
        String[] ifaces = {
                "com.tencent.qqnt.msg.api.IRecentContactService",
                "com.tencent.qqnt.msg.api.IRecentContactApi",
                "com.tencent.mobileqq.activity.recent.RecentDataListManager",
        };
        for (String ifn : ifaces) {
            Object svc = getService(app, ifn);
            if (svc == null) { sb.append("RECENT ").append(ifn).append(" -> null\n"); continue; }
            sb.append("RECENT ").append(ifn).append(" -> ")
              .append(svc.getClass().getName()).append('\n');

            int tried = 0;
            for (Method m : svc.getClass().getMethods()) {
                String n = m.getName();
                if (!(n.startsWith("getRecent") || n.startsWith("getLastRecent")
                        || n.startsWith("getList") || n.startsWith("getAll"))) continue;
                if (m.getParameterCount() > 2) continue;
                if (m.getReturnType() == void.class) continue;
                if (tried++ > 6) break;

                Object r;
                try {
                    r = m.getParameterCount() == 0 ? m.invoke(svc) : m.invoke(svc, 0, 200);
                } catch (Throwable t) {
                    sb.append("  ").append(n).append("(?) !! ")
                      .append(t.getClass().getSimpleName()).append('\n');
                    continue;
                }
                sb.append("  ").append(n).append("(?) -> ")
                  .append(r == null ? "null" : r.getClass().getSimpleName())
                  .append('\n');
                if (r instanceof Iterable) {
                    sb.append(dumpList("recent", (Iterable<?>) r));
                    break;   // 一个能用的就够了
                }
                if (r != null && !(r instanceof CharSequence) && !(r instanceof Number)) {
                    sb.append(getters(r));
                }
            }
        }
        return sb.toString();
    }

    /** 好友列表前几条。 */
    static String dumpFriends(Object app) {
        StringBuilder sb = new StringBuilder();
        Object svc = getService(app,
                "com.tencent.qqnt.ntrelation.friendsinfo.api.IFriendsInfoService");
        if (svc == null) return "FRIENDS -> null\n";
        sb.append("FRIENDS -> ").append(svc.getClass().getName()).append('\n');

        int tried = 0;
        for (Method m : svc.getClass().getMethods()) {
            if (!"getAllFriend".equals(m.getName()) && !m.getName().startsWith("getAll")) continue;
            if (m.getParameterCount() > 1) continue;
            if (tried++ > 3) break;
            try {
                Object r = m.getParameterCount() == 1 ? m.invoke(svc, "") : m.invoke(svc);
                sb.append("  ").append(m.getName()).append(" -> ")
                  .append(r == null ? "null" : r.getClass().getSimpleName()).append('\n');
                if (r instanceof Iterable) {
                    sb.append(dumpList("friend", (Iterable<?>) r));
                    break;
                }
            } catch (Throwable t) {
                sb.append("  ").append(m.getName()).append(" !! ")
                  .append(t.getClass().getSimpleName()).append('\n');
            }
        }
        return sb.toString();
    }

    /** 诊断：输出重名条目及样例条目的原始 getter 值（v2.31 从 RecentProbe 迁入 src/debug）。 */
    static String dumpRecentEntries() {
        List<RecentProbe.Entry> all = RecentProbe.fetch();
        Map<String, Integer> nameCounts = new HashMap<>();
        for (RecentProbe.Entry e : all) {
            if (e.peerName != null && !e.peerName.isEmpty()) {
                Integer c = nameCounts.get(e.peerName);
                nameCounts.put(e.peerName, c == null ? 1 : c + 1);
            }
        }
        StringBuilder sb = new StringBuilder();
        sb.append("count=").append(all.size()).append('\n');
        int matched = 0;
        for (RecentProbe.Entry e : all) {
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
                RecentProbe.Entry e = all.get(i);
                sb.append("SAMPLE chatType=").append(e.chatType)
                  .append(" contactId=").append(e.contactId)
                  .append(" peerUid=").append(e.peerUid)
                  .append(" id=").append(e.id)
                  .append(" lastTime=").append(e.lastTime)
                  .append(" sendNick=").append(e.sendNick)
                  .append(" peerName=").append(e.peerName).append('\n');
            }
        }
        int shown = 0;
        for (Object raw : RecentProbe.fetchRaw()) {
            if (shown >= 5) break;
            String pn = RecentProbe.strOf(raw, "getPeerName");
            String rm = RecentProbe.strOf(raw, "getRemark");
            Integer c = pn == null ? null : nameCounts.get(pn);
            boolean isDup = c != null && c > 1;
            if (isDup || (rm != null && !rm.isEmpty())) {
                sb.append("--- RAW #").append(shown++).append(" peerName=").append(pn)
                  .append(" remark=").append(rm).append(" ---\n");
                sb.append(getters(raw));
            }
        }
        Object complete = RecentProbe.lastComplete();
        if (complete != null) {
            sb.append("--- COMPLETE ").append(complete.getClass().getName()).append(" ---\n");
            sb.append(getters(complete));
        }
        return sb.toString();
    }

    /** 最近会话快照文本（SNAP 命令用，v2.31 从 RecentProbe 迁入 src/debug）。 */
    static String dumpRecentSnapshot() {
        StringBuilder sb = new StringBuilder();
        List<RecentProbe.Entry> all = RecentProbe.fetch();
        sb.append("count=").append(all.size()).append('\n');
        int i = 0;
        for (RecentProbe.Entry e : all) {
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

    private static Object getService(Object app, String ifaceName) {
        try {
            Class<?> c = Class.forName(ifaceName, false, Sender.loaderPub());
            Method m = app.getClass().getMethod("getRuntimeService", Class.class, String.class);
            return m.invoke(app, c, "");
        } catch (Throwable t) {
            return null;
        }
    }
}

