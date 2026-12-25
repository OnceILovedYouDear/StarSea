package com.islandrelay;

import android.os.Bundle;
import android.os.IBinder;
import android.util.Log;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import io.github.libxposed.service.IXposedScopeCallback;
import io.github.libxposed.service.IXposedService;

/**
 * 统一持有 LSPosed 框架通过 XposedProvider（authority: com.islandrelay.XposedService）
 * 推送过来的唯一 IXposedService binder，同时服务 QQ 岛中继与人脸支付动画配置同步（RemotePreferences）。
 */
public final class XposedServiceHolder {

    private static final String TAG = com.islandrelay.BuildConfig.DEBUG ? "IslandRelay" : "System";
    private static volatile IXposedService sService;
    private static final CopyOnWriteArrayList<Runnable> sListeners = new CopyOnWriteArrayList<>();

    private XposedServiceHolder() {}

    static void onBinder(IBinder binder) {
        if (binder == null) return;
        try {
            sService = IXposedService.Stub.asInterface(binder);
            Log.i(TAG, "XposedService binder received: " + sService);
            for (Runnable r : sListeners) {
                try {
                    r.run();
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "XposedService binder fail", t);
        }
    }

    public static void addListener(Runnable listener) {
        if (listener != null) {
            sListeners.addIfAbsent(listener);
        }
    }

    public static void removeListener(Runnable listener) {
        if (listener != null) {
            sListeners.remove(listener);
        }
    }

    public static boolean available() {
        IXposedService svc = sService;
        try {
            return svc != null && svc.asBinder() != null && svc.asBinder().isBinderAlive();
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static String getFrameworkSummary() {
        IXposedService svc = sService;
        if (svc == null) return "未连接";
        try {
            return svc.getFrameworkName() + " " + svc.getFrameworkVersion()
                    + " (API " + svc.getApiVersion() + ")";
        } catch (Throwable t) {
            return "连接异常";
        }
    }

    public static List<String> getScope() {
        IXposedService svc = sService;
        if (svc == null) return Collections.emptyList();
        try {
            List<String> list = svc.getScope();
            return list == null ? Collections.emptyList() : list;
        } catch (Throwable t) {
            return Collections.emptyList();
        }
    }

    public static boolean isSystemUiInScope() {
        return getScope().contains("com.android.systemui");
    }

    public static void requestScope(List<String> packages, IXposedScopeCallback cb) {
        IXposedService svc = sService;
        if (svc == null) throw new IllegalStateException("XposedService not connected");
        try {
            svc.requestScope(packages, cb);
        } catch (Throwable t) {
            Log.w(TAG, "requestScope fail", t);
            throw new RuntimeException(t);
        }
    }

    public static void requestSystemUiScope(IXposedScopeCallback cb) {
        requestScope(Collections.singletonList("com.android.systemui"), cb);
    }

    @SuppressWarnings({"unchecked", "deprecation"})
    public static Map<String, Object> readRemotePreferences(String group) {
        IXposedService svc = sService;
        if (svc == null) return null;
        try {
            Bundle b = svc.requestRemotePreferences(group);
            if (b == null) return null;
            Object raw = b.getSerializable("map");
            if (raw instanceof Map) {
                Map<?, ?> m = (Map<?, ?>) raw;
                Map<String, Object> copy = new HashMap<>();
                for (Map.Entry<?, ?> e : m.entrySet()) {
                    if (e.getKey() instanceof String) {
                        copy.put((String) e.getKey(), e.getValue());
                    }
                }
                return copy;
            }
            return Collections.emptyMap();
        } catch (Throwable t) {
            Log.w(TAG, "readRemotePreferences fail: " + t.getMessage());
            return null;
        }
    }

    public static boolean writeRemotePreferences(String group, HashMap<String, Object> values) {
        IXposedService svc = sService;
        if (svc == null || values == null) return false;
        try {
            Bundle diff = new Bundle();
            diff.putSerializable("put", values);
            svc.updateRemotePreferences(group, diff);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "writeRemotePreferences fail: " + t.getMessage());
            return false;
        }
    }
}
