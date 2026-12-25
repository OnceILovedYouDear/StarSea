package com.islandrelay.qqsend;

import android.util.Log;

import java.lang.reflect.Method;
import java.util.ArrayList;

/**
 * MsgService 细节探针：找 generateMsgUniqueId，并尝试几种发送调用方式。
 */
final class SendProbe {

    private static final String TAG = "IslandQQSend";

    private SendProbe() {}

    static String dumpSendMsgSigs() {
        StringBuilder sb = new StringBuilder();
        try {
            Class<?> iface = Class.forName(
                    "com.tencent.qqnt.kernel.nativeinterface.IKernelMsgService",
                    false, Sender.loaderPub());
            sb.append("IFACE ").append(iface.getName()).append('\n');
            for (Method m : iface.getMethods()) {
                String n = m.getName().toLowerCase(java.util.Locale.ROOT);
                if (!(n.contains("send") || n.contains("generate") || n.contains("unique"))) continue;
                sb.append("  ").append(m.getName()).append('(');
                Class<?>[] pt = m.getParameterTypes();
                for (int i = 0; i < pt.length; i++) {
                    if (i > 0) sb.append(',');
                    sb.append(pt[i].getName());
                }
                sb.append(") -> ").append(m.getReturnType().getName()).append('\n');
            }
        } catch (Throwable t) {
            sb.append("ERR ").append(t).append('\n');
        }
        return sb.toString();
    }

    /** 列出 MsgService 上名字含 generate / unique / msgId 的方法。 */
    static String dumpGenerate() {
        StringBuilder sb = new StringBuilder();
        try {
            Object app = Sender.app();
            Object k = Sender.getRuntimeServicePublic(app,
                    "com.tencent.qqnt.kernel.api.IKernelService");
            Object w = Sender.getFieldPublic(k, "msgService");
            Object ms = Lazy.unwrap(w);
            if (ms == null) return "no-msgservice";
            sb.append("MSG ").append(ms.getClass().getName()).append('\n');
            for (Method m : ms.getClass().getMethods()) {
                if (m.getDeclaringClass() == Object.class) continue;
                String n = m.getName().toLowerCase(java.util.Locale.ROOT);
                if (!(n.contains("generate") || n.contains("unique") || n.contains("msgid"))) continue;
                sb.append("  ").append(m.getName()).append('(');
                Class<?>[] pt = m.getParameterTypes();
                for (int i = 0; i < pt.length; i++) {
                    if (i > 0) sb.append(',');
                    sb.append(pt[i].getSimpleName());
                }
                sb.append(") -> ").append(m.getReturnType().getSimpleName()).append('\n');
            }
        } catch (Throwable t) {
            sb.append("ERR ").append(t).append('\n');
        }
        return sb.toString();
    }

    /**
     * 尝试用 P(long, Contact, ArrayList, IOperateCallback) 发一条。
     * 这个签名比 sendMsg 少 HashMap，像简化版。
     */
    static String tryP(String peer, String text) {
        StringBuilder sb = new StringBuilder();
        try {
            Object app = Sender.app();
            Object k = Sender.getRuntimeServicePublic(app,
                    "com.tencent.qqnt.kernel.api.IKernelService");
            Object w = Sender.getFieldPublic(k, "msgService");
            Object ms = Lazy.unwrap(w);
            if (ms == null) return "no-msgservice";

            RecentProbe.Entry e = RecentProbe.find(peer);
            if (e == null) return "no recent entry for " + peer;
            sb.append("entry chatType=").append(e.chatType)
              .append(" contactId=").append(e.contactId)
              .append(" peerUid=").append(e.peerUid).append('\n');

            // 试两种 peerUid：群号(peerUid) 和 contactId
            for (String uid : new String[]{e.peerUid, e.contactId}) {
                if (uid == null || uid.isEmpty()) continue;
                try {
                    // 建 Contact
                    Class<?> cc = Class.forName(
                            "com.tencent.qqnt.kernelpublic.nativeinterface.Contact",
                            false, Sender.loaderPub());
                    Object contact = cc.getConstructor(int.class, String.class, String.class)
                            .newInstance(e.chatType, uid, "");
                    // 建文本元素
                    Class<?> qroute = Class.forName("com.tencent.mobileqq.qroute.QRoute",
                            false, Sender.loaderPub());
                    Class<?> msgUtilIface = Class.forName("com.tencent.qqnt.msg.api.IMsgUtilApi",
                            false, Sender.loaderPub());
                    Object util = qroute.getMethod("api", Class.class).invoke(null, msgUtilIface);
                    Object elem = util.getClass().getMethod("createTextElement", String.class)
                            .invoke(util, text);
                    ArrayList<Object> elems = new ArrayList<>();
                    elems.add(elem);

                    // 找 P 方法：第 4 个参数是 IOperateCallback 的 4 参方法
                    Method pMethod = null;
                    for (Method m : ms.getClass().getMethods()) {
                        if (!"P".equals(m.getName())) continue;
                        if (m.getParameterCount() != 4) continue;
                        pMethod = m;
                        break;
                    }
                    if (pMethod == null) { sb.append("no P method\n"); break; }

                    final Object[] holder = new Object[2];
                    Class<?> cbIface = pMethod.getParameterTypes()[3];
                    Object cb = java.lang.reflect.Proxy.newProxyInstance(
                            Sender.loaderPub(), new Class<?>[]{cbIface},
                            (p, method, args) -> {
                                StringBuilder s = new StringBuilder("CB P ").append(method.getName()).append('(');
                                if (args != null) for (Object a : args) s.append(a).append(',');
                                s.append(')');
                                holder[0] = s.toString();
                                return null;
                            });

                    long msgId = System.currentTimeMillis();
                    pMethod.invoke(ms, msgId, contact, elems, cb);
                    long deadline = System.currentTimeMillis() + 2500;
                    while (holder[0] == null && System.currentTimeMillis() < deadline) Thread.sleep(80);
                    sb.append("  try uid=").append(uid).append(" msgId=").append(msgId)
                      .append(" cb=").append(holder[0]).append('\n');
                } catch (Throwable t) {
                    sb.append("  try uid=").append(uid).append(" err=").append(t).append('\n');
                }
            }
        } catch (Throwable t) {
            sb.append("tryP fail: ").append(t).append('\n');
        }
        return sb.toString();
    }
}
