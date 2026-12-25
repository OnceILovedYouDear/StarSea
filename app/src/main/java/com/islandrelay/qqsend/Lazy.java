package com.islandrelay.qqsend;

import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * ClearableLazyImpl 解包器。
 *
 * QQ 的 KernelServiceImpl 里所有 service 字段都是
 *   com.tencent.qqnt.kernel.utils.ClearableLazyImpl
 * 这个类包装了真实的 service 实例。直接读字段拿到的是 lazy 包装器，
 * 不是 service 本身，所以 sendMsg 找不到（candidates=0）。
 *
 * 解包方法：依次尝试 get() / getValue() / 读内部 value 字段。
 */
final class Lazy {

    private static final String TAG = com.islandrelay.BuildConfig.DEBUG ? "IslandQQSend" : "System";

    private Lazy() {}

    /** 解包任意 ClearableLazy / Lazy 包装器；已是真实对象则原样返回，解包失败返回 null。 */
    static Object unwrap(Object o) {
        if (o == null) return null;
        String cn = o.getClass().getName();
        if (!cn.contains("ClearableLazy") && !cn.contains("Lazy")
                && !cn.contains("lazy")) {
            return o;
        }
        // 1. 无参方法 get / getValue / invoke
        for (String mn : new String[]{"get", "getValue", "invoke", "getOrCreate"}) {
            try {
                Method m = o.getClass().getMethod(mn);
                Object r = m.invoke(o);
                if (r != null && r != o) {
                    Log.i(TAG, "unwrap " + cn + "." + mn + "() -> " + r.getClass().getName());
                    return r;
                }
            } catch (Throwable ignored) {
            }
        }
        // 2. 读内部字段
        Class<?> c = o.getClass();
        int d = 0;
        while (c != null && d++ < 4) {
            for (Field f : c.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                String fn = f.getName();
                if (!fn.equals("d") && !fn.equals("value") && !fn.equals("a")
                        && !fn.equals("obj") && !fn.equals("v")) continue;
                try {
                    f.setAccessible(true);
                    Object v = f.get(o);
                    if (v != null && v != o && !v.getClass().getName().contains("Lazy")) {
                        Log.i(TAG, "unwrap field " + cn + "." + fn
                                + " -> " + v.getClass().getName());
                        return v;
                    }
                } catch (Throwable ignored) {
                }
            }
            c = c.getSuperclass();
        }
        Log.w(TAG, "unwrap failed for " + cn);
        return null;
    }
}
