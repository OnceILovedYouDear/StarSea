package com.islandrelay.qqsend;

import android.util.Log;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 消息发送器 —— 全程反射。
 *
 * 关键点：
 *   1. 所有 QQ 类必须用宿主 ClassLoader 加载。
 *   2. KernelServiceImpl 的 service 字段是 ClearableLazyImpl 包装器，必须先解包。
 *   3. Contact 的 peerUid 必须是真实 uid，不能传显示名（传显示名不报错但消息落空）。
 *   4. sendMsg 是异步的，必须挂 IOperateCallback 才能看到真实结果码。
 */
public final class Sender {

    private static final String TAG = com.islandrelay.BuildConfig.DEBUG ? "IslandQQSend" : "System";

    private static volatile ClassLoader sHostLoader;

    public static void setHostLoader(ClassLoader cl) {
        sHostLoader = cl;
        Log.i(TAG, "host loader set: " + (cl == null ? "null" : cl.getClass().getName()));
    }

    private static ClassLoader loader() {
        ClassLoader cl = sHostLoader;
        if (cl != null) return cl;
        ClassLoader c2 = Thread.currentThread().getContextClassLoader();
        if (c2 != null) return c2;
        return ClassLoader.getSystemClassLoader();
    }

    public static ClassLoader loaderPub() { return loader(); }

    private static Class<?> cls(String name) throws ClassNotFoundException {
        return Class.forName(name, false, loader());
    }

    private Sender() {}

    // ───────────── 供自省命令用 ─────────────

    public static Object app() {
        try {
            return peekAppRuntime();
        } catch (Throwable t) {
            Log.w(TAG, "app() fail: " + t);
            return null;
        }
    }

    public static boolean ready() {
        try {
            Object app = peekAppRuntime();
            if (app == null) return false;
            Object k = getRuntimeService(app, "com.tencent.qqnt.kernel.api.IKernelService");
            return k != null;
        } catch (Throwable t) {
            return false;
        }
    }

    public static String dumpKernel() {
        try {
            Object app = peekAppRuntime();
            if (app == null) return "no-app";
            Object k = getRuntimeService(app, "com.tencent.qqnt.kernel.api.IKernelService");
            if (k == null) return "no-kernel";
            return Struct.kernel(k);
        } catch (Throwable t) {
            return "dumpKernel fail: " + t;
        }
    }

    public static String resolveFor(String peer) {
        Object app = app();
        if (app == null) return "no-app";
        Object kernel = getRuntimeService(app, "com.tencent.qqnt.kernel.api.IKernelService");
        String r = resolvePeerUid(app, kernel, 1, peer);
        return r == null ? "null" : r;
    }

    /** 打印 MsgService 的全部方法签名（用于找 generateMsgUniqueId 等）。 */
    public static String dumpMsgMethods() {
        try {
            Object app = peekAppRuntime();
            if (app == null) return "no-app";
            Object k = getRuntimeService(app, "com.tencent.qqnt.kernel.api.IKernelService");
            if (k == null) return "no-kernel";
            Object w = getField(k, "msgService");
            Object ms = Lazy.unwrap(w);
            if (ms == null) return "no-msgservice";
            StringBuilder sb = new StringBuilder();
            sb.append("MSG ").append(ms.getClass().getName()).append('\n');
            for (Method m : ms.getClass().getMethods()) {
                if (m.getDeclaringClass() == Object.class) continue;
                sb.append("  ").append(m.getName()).append('(');
                Class<?>[] pt = m.getParameterTypes();
                for (int i = 0; i < pt.length; i++) {
                    if (i > 0) sb.append(',');
                    sb.append(pt[i].getSimpleName());
                }
                sb.append(") -> ").append(m.getReturnType().getSimpleName()).append('\n');
            }
            return sb.toString();
        } catch (Throwable t) {
            return "dumpMsgMethods fail: " + t;
        }
    }

    /**
     * 把 KernelServiceImpl.recentContactService 解包后，枚举它的方法并尝试列出最近会话，
     * 用来确认「我的电脑」这类会话的真实 peerUid / chatType。
     */
    public static String dumpRecent() {
        try {
            Object app = peekAppRuntime();
            if (app == null) return "no-app";
            Object k = getRuntimeService(app, "com.tencent.qqnt.kernel.api.IKernelService");
            if (k == null) return "no-kernel";
            Object rcWrap = getField(k, "recentContactService");
            if (rcWrap == null) return "no recentContactService field";
            Object rc = Lazy.unwrap(rcWrap);
            if (rc == null) return "recentContactService null after unwrap";

            StringBuilder sb = new StringBuilder();
            sb.append("RECENT svc=").append(rc.getClass().getName()).append('\n');

            // 方法表
            for (Method m : rc.getClass().getMethods()) {
                if (m.getDeclaringClass() == Object.class) continue;
                sb.append("  M ").append(m.getName()).append('(');
                Class<?>[] pt = m.getParameterTypes();
                for (int i = 0; i < pt.length; i++) {
                    if (i > 0) sb.append(',');
                    sb.append(pt[i].getSimpleName());
                }
                sb.append(") -> ").append(m.getReturnType().getSimpleName()).append('\n');
            }

            // 尝试调用名字里含 recent 的方法
            int tried = 0;
            for (Method m : rc.getClass().getMethods()) {
                String n = m.getName();
                if (!n.toLowerCase().contains("recent")) continue;
                if (m.getParameterCount() > 2) continue;
                if (m.getReturnType() == void.class) continue;
                if (tried++ > 8) break;
                Object r;
                try {
                    if (m.getParameterCount() == 0) r = m.invoke(rc);
                    else if (m.getParameterCount() == 1) r = m.invoke(rc, 0);
                    else r = m.invoke(rc, 0, 100);
                } catch (Throwable t) {
                    sb.append("  CALL ").append(n).append(" !! ").append(t.getClass().getSimpleName())
                      .append(' ').append(t.getCause()).append('\n');
                    continue;
                }
                sb.append("  CALL ").append(n).append(" -> ")
                  .append(r == null ? "null" : r.getClass().getName()).append('\n');
                if (r instanceof Iterable) {
                    int i = 0;
                    for (Object it : (Iterable<?>) r) {
                        if (i >= 15) { sb.append("    ... more\n"); break; }
                        sb.append("    #").append(i).append(' ')
                          .append(it.getClass().getName()).append('\n');
                        sb.append(getters(it));
                        i++;
                    }
                    break;
                }
            }
            return sb.toString();
        } catch (Throwable t) {
            return "dumpRecent fail: " + t;
        }
    }

    private static String getters(Object o) {
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (Method m : o.getClass().getMethods()) {
            if (m.getParameterCount() != 0) continue;
            if (m.getDeclaringClass() == Object.class) continue;
            String nm = m.getName();
            if (!(nm.startsWith("get") || nm.startsWith("is"))) continue;
            try {
                Object v = m.invoke(o);
                String s = String.valueOf(v);
                if (s.length() > 90) s = s.substring(0, 90) + "…";
                sb.append("      ").append(nm).append("() = ").append(s).append('\n');
                n++;
            } catch (Throwable ignored) {
            }
            if (n > 25) { sb.append("      ... more getters\n"); break; }
        }
        return sb.toString();
    }

    // ───────────── 发送 ─────────────

    public static long send(int chatType, String peer, String text) {
        return send(chatType, peer, text, null, 0);
    }

    /**
     * 直接按已解析的 peerUid/chatType 发送（用于重名会话在通知到达瞬间锁定的会话）。
     */
    public static long sendDirect(int chatType, String peerUid, String text) {
        try {
            if (!isValidPeerUid(chatType, peerUid)) {
                Log.w(TAG, "sendDirect abort: invalid target chatType=" + chatType
                        + " uidLen=" + (peerUid == null ? 0 : peerUid.length()));
                return -1;
            }
            Object app = peekAppRuntime();
            if (app == null) { Log.w(TAG, "no QQAppInterface"); return -1; }
            Object kernelService = getRuntimeService(app,
                    "com.tencent.qqnt.kernel.api.IKernelService");
            if (kernelService == null) { Log.w(TAG, "no IKernelService"); return -1; }
            Object msgServiceWrap = getField(kernelService, "msgService");
            if (msgServiceWrap == null) { Log.w(TAG, "no msgService field"); return -1; }
            Object msgService = Lazy.unwrap(msgServiceWrap);
            if (msgService == null) { Log.w(TAG, "msgService null"); return -1; }

            Object contact = makeContact(chatType, peerUid);
            if (contact == null) { Log.w(TAG, "cannot build Contact"); return -1; }
            Object element = createTextElement(text);
            if (element == null) { Log.w(TAG, "cannot build MsgElement"); return -1; }
            ArrayList<Object> elements = new ArrayList<>();
            elements.add(element);
            long msgId = generateMsgId(msgService, chatType);
            if (msgId <= 0) {
                Log.w(TAG, "sendDirect abort: no valid msgId");
                return -1;
            }
            CallbackWaiter waiter = new CallbackWaiter();
            Object cb = makeCallback("sendMsg", waiter);
            if (cb == null) {
                Log.w(TAG, "sendDirect abort: cannot build IOperateCallback");
                return -1;
            }
            boolean ok = callSendMsg(msgService, msgId, contact, elements, cb, waiter);
            Log.i(TAG, "sendDirect chatType=" + chatType + " uid=" + peerUid
                    + " msgId=" + msgId + " ok=" + ok);
            return ok ? msgId : -1;
        } catch (Throwable t) {
            Log.e(TAG, "sendDirect fail: " + t);
            return -1;
        }
    }

    /**
     * 发送消息，支持通知自带的 peer hint（shortcutId：group_<群号> / private_<uin>）区分重名会话。
     */
    public static long send(int chatType, String peer, String text, String hint, int chatTypeHint) {
        return send(chatType, peer, text, hint, chatTypeHint, 0);
    }

    /**
     * 带通知 id 的发送：先用 NotifIntentStore 里该通知的 key_peerId / key_peerUin 直锁目标。
     *
     * v2.26：v2.21 删掉 TOP 预取后，NotifIntentStore 变成只写不读的死代码。
     * 通知 PendingIntent extras 里有 QQ 自己写的 key_peerId（u_xxx）与 key_peerUin，
     * 这是比「按标题猜最近会话」更可靠的标识——备注名、重名、刚来的新会话都靠它。
     */
    public static long send(int chatType, String peer, String text, String hint,
                            int chatTypeHint, int notifId) {
        try {
            Object app = peekAppRuntime();
            if (app == null) { Log.w(TAG, "no QQAppInterface"); return -1; }

            Object kernelService = getRuntimeService(app,
                    "com.tencent.qqnt.kernel.api.IKernelService");
            if (kernelService == null) { Log.w(TAG, "no IKernelService"); return -1; }

            Object msgServiceWrap = getField(kernelService, "msgService");
            if (msgServiceWrap == null) { Log.w(TAG, "no msgService field"); return -1; }
            Object msgService = Lazy.unwrap(msgServiceWrap);
            if (msgService == null) { Log.w(TAG, "msgService null"); return -1; }

            String peerUid = null;
            int useChatType = chatType;

            // ⓪-0 通知 PendingIntent extras 里的 key_peerId / key_peerUin 最可靠（v2.26）。
            //      v2.27：群聊的 key_peerId 是群号（纯数字），必须按 chatType=2 校验，
            //      否则会被私聊的 u_xxx 规则拒掉、退回按标题猜。
            if (notifId > 0) {
                String ex = NotifIntentStore.lookup(notifId, peer, null);
                if (ex != null && !ex.isEmpty()) {
                    String piUid = extractKey(ex, "key_peerId=");
                    long piUin = parseLongKey(ex, "key_peerUin=");
                    long piType = parseLongKey(ex, "key_chat_type=");
                    if (piType == 2 || chatType == 2) {
                        // 群聊：群号可能出现在 key_peerId、key_peerUin 或 troop_uin
                        String grp = (piUid != null && isValidPeerUid(2, piUid)) ? piUid
                                : (piUin > 0 ? String.valueOf(piUin) : null);
                        if (!isValidPeerUid(2, grp)) grp = extractKey(ex, "troop_uin=");
                        if (isValidPeerUid(2, grp)) {
                            useChatType = 2;
                            peerUid = grp;
                            Log.i(TAG, "send: resolved by PI group id");
                        }
                    } else if (piUid != null && isValidPeerUid(1, piUid)) {
                        useChatType = 1;
                        peerUid = piUid;
                        Log.i(TAG, "send: resolved by PI key_peerId");
                    } else if (piUin > 0) {
                        String uid = uinToUid(String.valueOf(piUin));
                        if (isValidPeerUid(1, uid)) {
                            useChatType = 1;
                            peerUid = uid;
                            Log.i(TAG, "send: resolved by PI key_peerUin");
                        }
                    }
                }
            }

            // ⓪ 通知 hint 仅在 ⓪-0 未解析出 peerUid 时作为次选：group_<群号> / private_<uin>
            if ((peerUid == null || peerUid.isEmpty()) && hint != null && !hint.isEmpty()) {
                if (hint.startsWith("group_")) {
                    String groupNo = hint.substring("group_".length()).trim();
                    if (isValidPeerUid(2, groupNo)) {
                        useChatType = 2;
                        peerUid = groupNo;
                        Log.i(TAG, "send: resolved by group hint peer=" + peer + " groupNo=" + groupNo);
                    }
                } else if (hint.startsWith("private_")) {
                    String uin = hint.substring("private_".length()).trim();
                    if (!uin.isEmpty()) {
                        String uid = uinToUid(uin);
                        if (isValidPeerUid(1, uid)) {
                            useChatType = 1;
                            peerUid = uid;
                            Log.i(TAG, "send: resolved by private hint peer=" + peer + " uin=" + uin + " uid=" + uid);
                        }
                    }
                }
            }

            if (peerUid == null || peerUid.isEmpty()) {
                // ① 最近会话表里按标题找（最可靠：chatType 与 peerUid 都直接拿到）
                String cleanPeer = normalizeConvName(peer);
                RecentProbe.Entry e = RecentProbe.find(cleanPeer, hint, chatTypeHint);
                if (e == null && !cleanPeer.equals(peer)) e = RecentProbe.find(peer, hint, chatTypeHint);
                if (e != null) {
                    useChatType = e.chatType;
                    // 只接受真实 peerUid；contactId 是数字内部 id，传给 Contact 内核
                    // 不报错但消息落空（实测），无 peerUid 时按未解析 fail-closed。
                    peerUid = e.peerUid;
                    Log.i(TAG, "send: recent hit peer=" + cleanPeer + " chatType=" + useChatType
                            + " peerUidLen=" + (peerUid == null ? 0 : peerUid.length())
                            + " contactIdLen=" + (e.contactId == null ? 0 : e.contactId.length()));
                } else if (chatType == 2) {
                    useChatType = 2;
                    peerUid = cleanPeer;
                } else {
                    peerUid = resolvePeerUid(app, kernelService, chatType, cleanPeer);
                    useChatType = isValidPeerUid(1, peerUid) ? 1 : chatType;
                }
            }
            if (!isValidPeerUid(useChatType, peerUid)) {
                Log.w(TAG, "cannot resolve valid peerUid chatType=" + useChatType
                        + " peerLen=" + (peer == null ? 0 : peer.length())
                        + " uidLen=" + (peerUid == null ? 0 : peerUid.length()));
                return -1;
            }

            Object contact = makeContact(useChatType, peerUid);
            if (contact == null) { Log.w(TAG, "cannot build Contact"); return -1; }

            Object element = createTextElement(text);
            if (element == null) { Log.w(TAG, "cannot build MsgElement"); return -1; }
            ArrayList<Object> elements = new ArrayList<>();
            elements.add(element);

            long msgId = generateMsgId(msgService, useChatType);
            if (msgId <= 0) {
                Log.w(TAG, "send abort: no valid msgId");
                return -1;
            }

            CallbackWaiter waiter = new CallbackWaiter();
            Object cb = makeCallback("sendMsg", waiter);
            if (cb == null) {
                Log.w(TAG, "send abort: cannot build IOperateCallback");
                return -1;
            }
            boolean ok = callSendMsg(msgService, msgId, contact, elements, cb, waiter);
            Log.i(TAG, "send chatType=" + useChatType + " peer=" + peer
                    + " uid=" + peerUid + " msgId=" + msgId + " ok=" + ok);
            return ok ? msgId : -1;
        } catch (Throwable t) {
            Log.e(TAG, "send fail: " + t);
            return -1;
        }
    }

    private static Object peekAppRuntime() throws Throwable {
        Class<?> mobileQQ = cls("mqq.app.MobileQQ");
        Method get = mobileQQ.getMethod("getMobileQQ");
        Object inst = get.invoke(null);
        if (inst == null) return null;
        Method peek = mobileQQ.getMethod("peekAppRuntime");
        return peek.invoke(inst);
    }

    private static Object getRuntimeService(Object app, String ifaceName) {
        return getRuntimeServicePublic(app, ifaceName);
    }

    public static Object getRuntimeServicePublic(Object app, String ifaceName) {
        try {
            Class<?> iface = cls(ifaceName);
            Method m = app.getClass().getMethod("getRuntimeService", Class.class, String.class);
            return m.invoke(app, iface, "");
        } catch (java.lang.reflect.InvocationTargetException e) {
            Log.w(TAG, "getRuntimeService(" + ifaceName + ") threw: " + e.getCause());
            return null;
        } catch (Throwable t) {
            Log.w(TAG, "getRuntimeService(" + ifaceName + ") fail: " + t);
            return null;
        }
    }

    public static Object getFieldPublic(Object obj, String name) {
        return getField(obj, name);
    }

    private static Object getField(Object obj, String name) {
        Class<?> c = obj.getClass();
        while (c != null) {
            try {
                java.lang.reflect.Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(obj);
            } catch (NoSuchFieldException e) {
                c = c.getSuperclass();
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }

    private static String resolvePeerUid(Object app, Object kernelService, int chatType, String peer) {
        try {
            if (peer == null || peer.isEmpty()) return null;
            if (chatType == 2) return isValidPeerUid(2, peer) ? peer : null;

            boolean numeric = peer.matches("\\d{5,}");
            if (numeric) {
                // IRelationNTUinAndUidApi 走 QRoute（getRuntimeService 会抛
                // build AppRuntime service fatal）。
                Object rel = qrouteApi("com.tencent.relation.common.api.IRelationNTUinAndUidApi");
                if (rel != null) {
                    for (String mn : new String[]{"getUidFromUin", "getUidByUin"}) {
                        try {
                            Method m = rel.getClass().getMethod(mn, String.class);
                            Object r = m.invoke(rel, peer);
                            if (r instanceof String && isValidPeerUid(1, (String) r)) {
                                Log.i(TAG, "uin->uid " + peer + " -> " + r);
                                return (String) r;
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
                Log.w(TAG, "uin->uid unresolved for numeric peer, fail-closed");
                return null;
            }

            // 1) 从 KernelServiceImpl.recentContactService 查（「我的电脑」在这里）
            String byRecent = resolveFromRecent(kernelService, peer);
            if (isValidPeerUid(1, byRecent)) return byRecent;

            // 2) 不再遍历全量好友列表（getAllFriend）：一次回复不该拉整条关系链。

            Log.w(TAG, "not resolved, fail-closed (no raw peer fallback) peerLen=" + peer.length());
            return null;
        } catch (Throwable t) {
            Log.w(TAG, "resolvePeerUid fail, fail-closed: " + t);
            return null;
        }
    }

    /** uin → uid（IRelationNTUinAndUidApi，走 QRoute）。 */
    /** 从 key=value; 串里取字符串值（NotifIntentStore extras 用）。 */
    private static String extractKey(String src, String prefix) {
        if (src == null) return null;
        int i = src.indexOf(prefix);
        if (i < 0) return null;
        int start = i + prefix.length();
        int end = start;
        while (end < src.length()) {
            char c = src.charAt(end);
            if (c == ';' || c == '\n' || c == '\r') break;
            end++;
        }
        if (end <= start) return null;
        return src.substring(start, end).trim();
    }

    /** 从 key=value; 串里取数字值。 */
    private static long parseLongKey(String src, String prefix) {
        String v = extractKey(src, prefix);
        if (v == null || v.isEmpty()) return 0;
        try { return Long.parseLong(v); } catch (Throwable t) { return 0; }
    }

    private static String uinToUid(String uin) {
        try {
            Object rel = qrouteApi("com.tencent.relation.common.api.IRelationNTUinAndUidApi");
            if (rel == null) return null;
            for (String mn : new String[]{"getUidFromUin", "getUidByUin"}) {
                try {
                            Method m = rel.getClass().getMethod(mn, String.class);
                            Object r = m.invoke(rel, uin);
                            if (r instanceof String && isValidPeerUid(1, (String) r)) {
                                Log.i(TAG, "uin->uid " + uin + " -> " + r);
                                return (String) r;
                            }
                } catch (Throwable ignored) {}
            }
        } catch (Throwable t) {
            Log.w(TAG, "uinToUid fail: " + t);
        }
        return null;
    }

    /**
     * 目标 peerUid 合法性校验（fail-closed）。
     *
     * 实测约定：
     *   - 好友 / 私聊 (chatType=1)：QQ NT 内核 uid，形如 u_xxx；中文标题、裸数字 uin、
     *     contactId 内部 id 都不是合法 peerUid（传给 Contact 可能不报错但消息落空）。
     *   - 群聊 (chatType=2)：群号，5~15 位数字。
     * 空值、控制字符、非 ASCII、空白一律拒绝。调用方必须在 makeContact/sendMsg 前校验。
     */
    static boolean isValidPeerUid(int chatType, String uid) {
        if (uid == null || uid.isEmpty() || uid.length() > 128) return false;
        if (chatType == 1) return uid.matches("u_[A-Za-z0-9_=+/\\-]{4,127}");
        if (chatType == 2) return uid.matches("\\d{5,15}");
        return false;
    }

    /** 去掉 QQ 通知标题里的未读计数后缀：「张三(2条新消息)」→「张三」。 */
    private static String normalizeConvName(String s) {
        if (s == null) return "";
        String t = s.trim();
        t = t.replaceAll("[（(]\\s*\\d+\\s*条新消息\\s*[)）]", "").trim();
        return t;
    }

    /** 通过 QRoute.api 拿服务（IFriendsInfoService / IMsgUtilApi 用这个，不走 getRuntimeService）。 */
    private static Object qrouteApi(String ifaceName) {
        try {
            Class<?> qroute = cls("com.tencent.mobileqq.qroute.QRoute");
            Class<?> iface = cls(ifaceName);
            return qroute.getMethod("api", Class.class).invoke(null, iface);
        } catch (Throwable t) {
            Log.w(TAG, "qrouteApi(" + ifaceName + ") fail: " + t);
            return null;
        }
    }

    /**
     * 最近会话候选的精确匹配与唯一性消歧（包级可见，便于纯 JVM 单测）：
     * 仅接受 peerName 或 remark 与目标完全相等的条目；仅唯一命中时返回其合法 uid，
     * 多命中（同名会话）fail-closed 返回 null。
     */
    static String matchUniqueRecentPeer(List<String[]> candidates, String peer) {
        if (candidates == null || peer == null || peer.isEmpty()) return null;
        String matchedUid = null;
        int hits = 0;
        for (String[] row : candidates) {
            if (row == null || row.length < 3) continue;
            String peerName = row[0];
            String remark = row[1];
            String uid = row[2];
            if (peer.equals(peerName) || peer.equals(remark)) {
                if (hits > 0 && matchedUid != null && matchedUid.equals(uid)) {
                    // 同一会话在列表里重复出现，不视为冲突
                    continue;
                }
                hits++;
                if (hits > 1) {
                    return null;
                }
                matchedUid = uid;
            }
        }
        if (hits == 1 && isValidPeerUid(1, matchedUid)) {
            return matchedUid;
        }
        return null;
    }

    /**
     * 从 recentContactService 按标题精确匹配 peerUid（仅认 peerName / remark 精确一致，
     * 且仅唯一命中才返回；多命中 fail-closed 返回 null）。
     * 关键：从 KernelServiceImpl 字段拿，不走 getRuntimeService。
     */
    private static String resolveFromRecent(Object kernelService, String peer) {
        try {
            if (peer == null || peer.isEmpty()) return null;
            Object rcWrap = getField(kernelService, "recentContactService");
            if (rcWrap == null) { Log.w(TAG, "no recentContactService field"); return null; }
            Object rc = Lazy.unwrap(rcWrap);
            if (rc == null) { Log.w(TAG, "recentContactService null"); return null; }

            for (Method m : rc.getClass().getMethods()) {
                String n = m.getName();
                if (!n.toLowerCase().contains("recent")) continue;
                if (m.getParameterCount() > 2) continue;
                if (m.getReturnType() == void.class) continue;

                Object r;
                try {
                    if (m.getParameterCount() == 0) r = m.invoke(rc);
                    else if (m.getParameterCount() == 1) r = m.invoke(rc, 0);
                    else r = m.invoke(rc, 0, 100);
                } catch (Throwable t) {
                    continue;
                }
                if (!(r instanceof Iterable)) continue;

                int scanned = 0;
                int hits = 0;
                String matchedUid = null;
                List<String[]> rows = new ArrayList<>();
                for (Object it : (Iterable<?>) r) {
                    if (it == null) continue;
                    scanned++;
                    String peerName = str(it, "getPeerName");
                    String remark = str(it, "getRemark");
                    String uid = firstStr(it, "getPeerUid", "getUid");
                    if (peer.equals(peerName) || peer.equals(remark)) {
                        rows.add(new String[]{peerName, remark, uid});
                        if (!(hits > 0 && matchedUid != null && matchedUid.equals(uid))) {
                            hits++;
                            if (hits == 1) matchedUid = uid;
                        }
                    }
                }
                if (hits > 1) {
                    Log.w(TAG, "recent ambiguous match count=" + hits
                            + " via " + m.getName() + " (scanned " + scanned + "), fail-closed");
                    return null;
                }
                String unique = matchUniqueRecentPeer(rows, peer);
                if (unique != null) {
                    Log.i(TAG, "recent exact unique match -> " + unique
                            + " via " + m.getName() + " (scanned " + scanned + ")");
                    return unique;
                }
                Log.i(TAG, "recent(" + m.getName() + ") scanned " + scanned + ", no exact unique match");
            }
            return null;
        } catch (Throwable t) {
            Log.w(TAG, "resolveFromRecent fail: " + t);
            return null;
        }
    }

    private static String firstStr(Object o, String... getters) {
        for (String g : getters) {
            String v = str(o, g);
            if (v != null && !v.isEmpty()) return v;
        }
        return null;
    }

    private static String str(Object o, String getter) {
        try {
            Object r = o.getClass().getMethod(getter).invoke(o);
            return r == null ? null : r.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    private static Object makeContact(int chatType, String peerUid) {
        try {
            Class<?> c = cls("com.tencent.qqnt.kernelpublic.nativeinterface.Contact");
            java.lang.reflect.Constructor<?> ctor = c.getConstructor(
                    int.class, String.class, String.class);
            return ctor.newInstance(chatType, peerUid, "");
        } catch (Throwable t) {
            Log.w(TAG, "makeContact fail: " + t);
            return null;
        }
    }

    private static Object createTextElement(String text) {
        try {
            Object util = qrouteApi("com.tencent.qqnt.msg.api.IMsgUtilApi");
            if (util == null) { Log.w(TAG, "IMsgUtilApi null"); return null; }
            Method create = util.getClass().getMethod("createTextElement", String.class);
            return create.invoke(util, text);
        } catch (Throwable t) {
            Log.w(TAG, "createTextElement fail: " + t);
            return null;
        }
    }

    /**
     * 生成发送用的 msgId。
     *
     * 实测 MsgService 上是 generateMsgUniqueId(int chatType) -> Long（1 个参数）。
     * 之前按 2 个参数找必然找不到，走了时间戳兜底，结果内核返回错误码 5。
     */
    private static long generateMsgId(Object msgService, int chatType) {
        for (Method m : msgService.getClass().getMethods()) {
            if (!"generateMsgUniqueId".equals(m.getName())) continue;
            if (m.getParameterCount() != 1) continue;
            try {
                Object r = m.invoke(msgService, chatType);
                if (r instanceof Number) {
                    long id = ((Number) r).longValue();
                    Log.i(TAG, "generateMsgUniqueId(" + chatType + ") = " + id);
                    return id;
                }
            } catch (Throwable t) {
                Log.w(TAG, "generateMsgUniqueId fail: " + t);
            }
        }
        Log.w(TAG, "generateMsgUniqueId not found, fallback timestamp");
        return -1;
    }

    /** sendMsg 等待 IOperateCallback 回调的超时上限（毫秒）。 */
    static final long SEND_CALLBACK_TIMEOUT_MS = 3000L;

    /**
     * IOperateCallback 结果同步等待器（包级可见，便于纯 JVM 单测）。
     * 解析回调首个整型错误码；仅当明确收到回调且 result == 0 才判定成功。
     */
    static final class CallbackWaiter {
        private final CountDownLatch latch = new CountDownLatch(1);
        private volatile int resultCode = Integer.MIN_VALUE;
        private volatile String errMsg = "";
        private volatile boolean completed = false;

        synchronized void onCallback(Object[] args) {
            if (completed) return;
            int code = Integer.MIN_VALUE;
            String msg = "";
            if (args != null) {
                for (Object a : args) {
                    if (code == Integer.MIN_VALUE && (a instanceof Integer
                            || a instanceof Long || a instanceof Short || a instanceof Byte)) {
                        code = ((Number) a).intValue();
                    } else if (msg.isEmpty() && a instanceof String) {
                        msg = (String) a;
                    }
                }
            }
            this.resultCode = code;
            this.errMsg = msg;
            this.completed = true;
            latch.countDown();
        }

        boolean await(long timeoutMs) {
            try {
                return latch.await(timeoutMs, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }

        boolean isCompleted() { return completed; }
        int resultCode() { return resultCode; }
        String errMsg() { return errMsg; }
        boolean isSuccess() { return completed && resultCode == 0; }
    }

    /** 动态代理 IOperateCallback，记录内核返回码并唤醒等待器。 */
    private static Object makeCallback(final String label, final CallbackWaiter waiter) {
        try {
            Class<?> cbIface = cls("com.tencent.qqnt.kernel.nativeinterface.IOperateCallback");
            return java.lang.reflect.Proxy.newProxyInstance(
                    loader(), new Class<?>[]{cbIface},
                    (proxy, method, args) -> {
                        if (method.getDeclaringClass() == Object.class) {
                            String mn = method.getName();
                            if ("toString".equals(mn)) return "IOperateCallbackProxy(" + label + ")";
                            if ("hashCode".equals(mn)) return System.identityHashCode(proxy);
                            if ("equals".equals(mn)) return args != null && args.length == 1 && proxy == args[0];
                            return null;
                        }
                        StringBuilder sb = new StringBuilder();
                        sb.append("CB ").append(label).append(' ').append(method.getName()).append('(');
                        if (args != null) {
                            for (Object a : args) sb.append(a).append(',');
                        }
                        sb.append(')');
                        Log.i(TAG, sb.toString());
                        if (waiter != null) {
                            waiter.onCallback(args);
                        }
                        Class<?> rt = method.getReturnType();
                        if (rt == boolean.class) return false;
                        if (rt == int.class) return 0;
                        if (rt == long.class) return 0L;
                        if (rt == short.class) return (short) 0;
                        if (rt == byte.class) return (byte) 0;
                        if (rt == char.class) return (char) 0;
                        if (rt == float.class) return 0f;
                        if (rt == double.class) return 0d;
                        return null;
                    });
        } catch (Throwable t) {
            Log.w(TAG, "makeCallback fail: " + t);
            return null;
        }
    }

    private static boolean callSendMsg(Object msgService, long msgId,
                                       Object contact, ArrayList<Object> elements,
                                       Object callback, CallbackWaiter waiter) {
        if (callback == null || waiter == null) {
            Log.e(TAG, "sendMsg abort: callback/waiter null");
            return false;
        }
        int tried = 0;
        for (Method m : msgService.getClass().getMethods()) {
            if (!"sendMsg".equals(m.getName())) continue;
            tried++;
            StringBuilder sig = new StringBuilder();
            for (Class<?> p : m.getParameterTypes()) sig.append(p.getSimpleName()).append(',');
            Log.i(TAG, "sendMsg candidate paramCount=" + m.getParameterCount()
                    + " sig=(" + sig + ")");
            if (m.getParameterCount() != 5) continue;
            try {
                m.setAccessible(true);
                invokeSendMsg(m, msgService, msgId, contact, elements, callback);
            } catch (java.lang.reflect.InvocationTargetException e) {
                Log.e(TAG, "sendMsg threw: " + e.getCause());
                continue;
            } catch (Throwable t) {
                Log.e(TAG, "sendMsg invoke fail: " + t);
                continue;
            }
            boolean arrived = waiter.await(SEND_CALLBACK_TIMEOUT_MS);
            if (!arrived) {
                Log.w(TAG, "sendMsg callback timeout after " + SEND_CALLBACK_TIMEOUT_MS
                        + "ms msgId=" + msgId + " sig=(" + sig + ")");
                return false;
            }
            if (waiter.isSuccess()) {
                Log.i(TAG, "sendMsg OK via sig=(" + sig + ") cbCode=0");
                return true;
            }
            Log.e(TAG, "sendMsg kernel error via sig=(" + sig + ") cbCode=" + waiter.resultCode()
                    + " err=" + waiter.errMsg());
            return false;
        }
        Log.e(TAG, "sendMsg not called; candidates=" + tried);
        return false;
    }

    /**
     * 执行 sendMsg 反射调用。
     *
     * v2.27：默认仍在当前后台线程执行（保持 v2.26 已验证的行为）。
     * 若把 SEND_ON_MAIN 置 true，会切到 QQ 主线程 Looper 执行，让 FEKit / QSec 采样到
     * 的栈顶落在 ActivityThread.main / Looper.loop，而不是 ThreadPoolExecutor$Worker。
     *
     * 之所以默认关闭：真实 QQ 的发包也不一定在主线程（设备上可见 QQ_DISPATCHER /
     * NtStartup_pool_ 等），且 msgService 内部可能做 Binder 同步，硬塞主线程有 ANR 风险。
     * 需要时再打开并实测。
     */
    private static final boolean SEND_ON_MAIN = false;

    private static void invokeSendMsg(final Method m, final Object msgService, final long msgId,
                                      final Object contact, final ArrayList<Object> elements,
                                      final Object callback) throws Throwable {
        final HashMap<Integer, Object> extra = new HashMap<Integer, Object>();
        if (!SEND_ON_MAIN || android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            m.invoke(msgService, msgId, contact, elements, extra, callback);
            return;
        }
        final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.atomic.AtomicReference<Throwable> err =
                new java.util.concurrent.atomic.AtomicReference<>();
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
            try {
                m.invoke(msgService, msgId, contact, elements, extra, callback);
            } catch (Throwable t) {
                err.set(t);
            } finally {
                latch.countDown();
            }
        });
        if (!latch.await(2500, java.util.concurrent.TimeUnit.MILLISECONDS)) {
            throw new IllegalStateException("sendMsg main-thread wait timeout");
        }
        Throwable t = err.get();
        if (t != null) throw t;
    }
}
