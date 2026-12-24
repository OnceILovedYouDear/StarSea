package com.islandrelay;

import android.os.IBinder;
import android.util.Log;

import java.util.List;

import io.github.libxposed.service.IXposedScopeCallback;
import io.github.libxposed.service.IXposedService;

/**
 * 保存 LSPosed 框架通过 XposedProvider（authority: com.islandrelay.XposedService）
 * 推送过来的 IXposedService binder，用于调用官方 requestScope() 让 LSPosed 自己弹作用域申请通知/弹窗。
 */
final class XposedServiceHolder {

    private static final String TAG = com.islandrelay.BuildConfig.DEBUG ? "IslandRelay" : "System";
    private static volatile IXposedService sService;

    private XposedServiceHolder() {}

    static void onBinder(IBinder binder) {
        if (binder == null) return;
        try {
            sService = IXposedService.Stub.asInterface(binder);
            Log.i(TAG, "XposedService binder received: " + sService);
        } catch (Throwable t) {
            Log.w(TAG, "XposedService binder fail", t);
        }
    }

    static boolean available() {
        return sService != null;
    }

    static void requestScope(List<String> packages, IXposedScopeCallback cb) {
        IXposedService svc = sService;
        if (svc == null) throw new IllegalStateException("XposedService not connected");
        try {
            svc.requestScope(packages, cb);
        } catch (Throwable t) {
            Log.w(TAG, "requestScope fail", t);
            throw new RuntimeException(t);
        }
    }
}
