package com.islandrelay.qqsend;

import android.util.Log;

import java.lang.reflect.Method;

/**
 * 联系人解析探针。
 *
 * 目标：弄清「会话名 → peerUid」的真实映射路径。
 * 打三类信息：
 *   1. IRelationNTUinAndUidApi 的方法（uin <-> uid）
 *   2. IFriendsInfoService 前几条好友的 uid/nick/remark（走 QRoute）
 *   3. RecentContactService 里名字含 recent 的方法及其返回
 */
final class ContactProbe {

    private static final String TAG = "IslandQQSend";

    private ContactProbe() {}

    static String probe() {
        StringBuilder sb = new StringBuilder();
        Object app = Sender.app();
        if (app == null) return "no-app";

        // 1. IRelationNTUinAndUidApi
        sb.append("=== IRelationNTUinAndUidApi ===\n");
        try {
            Object rel = qroute("com.tencent.relation.common.api.IRelationNTUinAndUidApi");
            if (rel == null) {
                sb.append("  QRoute null\n");
            } else {
                sb.append("  cls=").append(rel.getClass().getName()).append('\n');
                for (Method m : rel.getClass().getMethods()) {
                    if (m.getDeclaringClass() == Object.class) continue;
                    sb.append("  M ").append(m.getName()).append('(');
                    Class<?>[] pt = m.getParameterTypes();
                    for (int i = 0; i < pt.length; i++) {
                        if (i > 0) sb.append(',');
                        sb.append(pt[i].getSimpleName());
                    }
                    sb.append(") -> ").append(m.getReturnType().getSimpleName()).append('\n');
                }
            }
        } catch (Throwable t) {
            sb.append("  ERR ").append(t).append('\n');
        }

        // 2. IFriendsInfoService via QRoute
        sb.append("\n=== IFriendsInfoService ===\n");
        try {
            Object fs = qroute("com.tencent.qqnt.ntrelation.friendsinfo.api.IFriendsInfoService");
            if (fs == null) {
                sb.append("  QRoute null\n");
            } else {
                sb.append("  cls=").append(fs.getClass().getName()).append('\n');
                int dumped = 0;
                for (Method m : fs.getClass().getMethods()) {
                    if (!"getAllFriend".equals(m.getName())) continue;
                    if (m.getParameterCount() != 1) continue;
                    Object list = m.invoke(fs, "");
                    if (!(list instanceof Iterable)) continue;
                    for (Object fi : (Iterable<?>) list) {
                        if (dumped >= 8) break;
                        dumped++;
                        sb.append("  #").append(dumped).append(' ')
                          .append(fi.getClass().getName()).append('\n');
                        sb.append(getters(fi));
                    }
                    break;
                }
                if (dumped == 0) sb.append("  no friends dumped\n");
            }
        } catch (Throwable t) {
            sb.append("  ERR ").append(t).append('\n');
        }

        // 3. RecentContactService 里含 recent 的方法
        sb.append("\n=== RecentContactService recent* methods ===\n");
        try {
            Object k = Sender.getRuntimeServicePublic(app,
                    "com.tencent.qqnt.kernel.api.IKernelService");
            Object rcWrap = Sender.getFieldPublic(k, "recentContactService");
            Object rc = Lazy.unwrap(rcWrap);
            if (rc == null) {
                sb.append("  rc null\n");
            } else {
                sb.append("  cls=").append(rc.getClass().getName()).append('\n');
                for (Method m : rc.getClass().getMethods()) {
                    String n = m.getName().toLowerCase(java.util.Locale.ROOT);
                    if (!n.contains("recent") && !n.contains("contact")) continue;
                    if (m.getDeclaringClass() == Object.class) continue;
                    sb.append("  M ").append(m.getName()).append('(');
                    Class<?>[] pt = m.getParameterTypes();
                    for (int i = 0; i < pt.length; i++) {
                        if (i > 0) sb.append(',');
                        sb.append(pt[i].getSimpleName());
                    }
                    sb.append(") -> ").append(m.getReturnType().getSimpleName()).append('\n');
                }
            }
        } catch (Throwable t) {
            sb.append("  ERR ").append(t).append('\n');
        }

        return sb.toString();
    }

    private static Object qroute(String ifaceName) {
        try {
            Class<?> qroute = Class.forName("com.tencent.mobileqq.qroute.QRoute", false, Sender.loaderPub());
            Class<?> iface = Class.forName(ifaceName, false, Sender.loaderPub());
            return qroute.getMethod("api", Class.class).invoke(null, iface);
        } catch (Throwable t) {
            Log.w(TAG, "qroute " + ifaceName + " fail: " + t);
            return null;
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
                if (s.length() > 80) s = s.substring(0, 80) + "…";
                sb.append("      ").append(nm).append("() = ").append(s).append('\n');
                n++;
            } catch (Throwable ignored) {
            }
            if (n > 20) { sb.append("      ... more\n"); break; }
        }
        return sb.toString();
    }
}
