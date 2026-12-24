package com.islandrelay.qqsend;

import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/**
 * 结构探测器：把 QQ 内部的真实对象结构打印出来。
 *
 * 用途：反射写不对时，别再猜字段名——直接把类里的所有字段、类名、
 * 以及非 null 的值打出来，一眼就能看到真实结构。
 */
final class Struct {

    private static final String TAG = com.islandrelay.BuildConfig.DEBUG ? "IslandQQSend" : "System";

    private Struct() {}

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
