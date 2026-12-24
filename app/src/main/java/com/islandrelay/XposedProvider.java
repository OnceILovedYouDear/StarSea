package com.islandrelay;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;
import android.util.Log;

import io.github.libxposed.service.IXposedService;

/**
 * libxposed 服务发现 Provider：authority = com.islandrelay.XposedService。
 * LSPosed 启动时枚举已启用模块的 XposedService Provider，调用 call("SendBinder", null, extras)，
 * 把 IXposedService binder 放进 extras 的 "binder" 字段交给我们。
 */
public final class XposedProvider extends ContentProvider {

    private static final String TAG = com.islandrelay.BuildConfig.DEBUG ? "IslandRelay" : "System";

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        // 调用方校验：只接受 root / system_server / LSPosed 进程（uid 0 或 1000）,
        // 普通 App 无法向此 provider 注入伪造的 IXposedService binder。
        int callingUid = android.os.Binder.getCallingUid();
        if (callingUid != 0 && callingUid != 1000 && callingUid != android.os.Process.myUid()) {
            Log.w(TAG, "XposedProvider reject caller uid=" + callingUid);
            return null;
        }
        if (IXposedService.SEND_BINDER.equals(method) && extras != null) {
            IBinder binder = extras.getBinder("binder");
            if (binder != null) {
                Log.i(TAG, "XposedProvider received IXposedService binder");
                XposedServiceHolder.onBinder(binder);
            }
            return new Bundle();
        }
        return null;
    }
}
