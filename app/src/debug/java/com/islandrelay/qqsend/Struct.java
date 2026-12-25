package com.islandrelay.qqsend;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Locale;

/**
 * 结构探测器（仅 debug 源集）：把 QQ 内部的真实对象结构与自省信息打印出来。
 *
 * v2.31：与 Sender 中的仅 DebugOps 自省方法（dumpKernel / dumpMsgMethods / dumpRecent）
 * 一并迁至 src/debug，减少 release 生产包冗余代码。
 */
final class Struct {

    private Struct() {}

    /** 打印 KernelServiceImpl 完整结构（供 DebugOps KERNEL 命令调用）。 */
    static String dumpKernel() {
        try {
            Object app = Sender.app();
            if (app == null) return "no-app";
            Object k = Sender.getRuntimeServicePublic(app,
                    "com.tencent.qqnt.kernel.api.IKernelService");
            if (k == null) return "no-kernel";
            return kernel(k);
        } catch (Throwable t) {
            return "dumpKernel fail: " + t;
        }
    }

    /** 打印 MsgService 的全部方法签名（用于找 generateMsgUniqueId 等）。 */
    static String dumpMsgMethods() {
        try {
            Object app = Sender.app();
            if (app == null) return "no-app";
            Object k = Sender.getRuntimeServicePublic(app,
                    "com.tencent.qqnt.kernel.api.IKernelService");
            if (k == null) return "no-kernel";
            Object w = Sender.getFieldPublic(k, "msgService");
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
    static String dumpRecent() {
        try {
            Object app = Sender.app();
            if (app == null) return "no-app";
            Object k = Sender.getRuntimeServicePublic(app,
                    "com.tencent.qqnt.kernel.api.IKernelService");
            if (k == null) return "no-kernel";
            Object rcWrap = Sender.getFieldPublic(k, "recentContactService");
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
                if (!n.toLowerCase(Locale.ROOT).contains("recent")) continue;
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

    /** 打印对象的所有实例字段（含父类链），值只打类型和摘要。 */
    static String fields(String label, Object o) {
        if (o == null) return label + " = null\n";
        StringBuilder sb = new StringBuilder();
        sb.append(label).append(" :: ").append(o.getClass().getName()).append('\n');
        Class<?> c = o.getClass();
        int depth = 0;
        while (c != null && depth++ < 4) {
            sb.append("  [").append(c.getName()).append("]\n");
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                String v;
                try {
                    f.setAccessible(true);
                    Object val = f.get(o);
                    if (val == null) v = "null";
                    else {
                        String s = String.valueOf(val);
                        if (s.length() > 90) s = s.substring(0, 90) + "…";
                        v = s + "  (" + val.getClass().getName() + ")";
                    }
                } catch (Throwable t) {
                    v = "<" + t.getClass().getSimpleName() + ">";
                }
                sb.append("    ").append(f.getName())
                  .append(" : ").append(f.getType().getSimpleName())
                  .append(" = ").append(v).append('\n');
            }
            c = c.getSuperclass();
        }
        return sb.toString();
    }

    /** 打印对象的无参方法名（不含 get/is 前缀过滤）。 */
    static String methods(String label, Object o) {
        if (o == null) return label + " = null\n";
        StringBuilder sb = new StringBuilder();
        sb.append(label).append(" methods:\n");
        for (Method m : o.getClass().getMethods()) {
            if (m.getParameterCount() != 0) continue;
            if (m.getDeclaringClass() == Object.class) continue;
            sb.append("    ").append(m.getName())
              .append("() -> ").append(m.getReturnType().getSimpleName()).append('\n');
        }
        return sb.toString();
    }

    /** KernelServiceImpl 的完整解剖：字段 + 每个字段的方法摘要。 */
    static String kernel(Object kernelService) {
        StringBuilder sb = new StringBuilder();
        sb.append(fields("KERNEL", kernelService));

        // 常见入口字段逐个展开
        String[] names = {"msgService", "msgServiceService", "kernelMsgService",
                          "groupService", "service", "mMsgService"};
        for (String n : names) {
            Object v = getFieldDeep(kernelService, n);
            if (v == null) continue;
            sb.append("\n---- field ").append(n).append(" ----\n");
            sb.append(fields(n, v));
            sb.append(methods(n, v));
        }
        return sb.toString();
    }

    private static Object getFieldDeep(Object o, String name) {
        Class<?> c = o == null ? null : o.getClass();
        int d = 0;
        while (c != null && d++ < 4) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(o);
            } catch (NoSuchFieldException e) {
                c = c.getSuperclass();
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }
}
