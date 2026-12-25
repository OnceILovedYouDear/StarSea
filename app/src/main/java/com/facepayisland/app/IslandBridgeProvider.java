package com.facepayisland.app;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Process;
import android.util.Log;

import com.islandrelay.BuildConfig;
import com.facepayisland.core.AuthConstants;

/**
 * 星河岛官方公开 SDK 0.1.3 本地状态桥接 Provider（authority = com.islandrelay.IslandBridge）。
 *
 * 安全红线：
 * 1. 严格校验调用方 callingUid：仅允许本应用自身 UID 或经 PackageManager 反查包名
 *    精确包含 "com.android.systemui" 的调用方；任何其他第三方应用调用直接拒绝返回 null；
 * 2. 仅接收最小纯状态事件（start/help/fail_retry/success/fail_dismiss/dismiss/ping），
 *    不接收、不存储、不转发任何支付金额、密码或账号隐私数据。
 */
public final class IslandBridgeProvider extends ContentProvider {

    private static final String TAG = BuildConfig.DEBUG ? "IslandBridgeProv" : "System";
    private static final String SYSTEMUI_PKG = "com.android.systemui";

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
        Context ctx = getContext();
        if (ctx == null || method == null) {
            return null;
        }
        int callingUid = Binder.getCallingUid();
        if (!isAuthorizedCaller(ctx, callingUid)) {
            Log.w(TAG, "reject unauthorized caller uid=" + callingUid);
            return null;
        }

        long token = Binder.clearCallingIdentity();
        try {
            OfficialIslandClient sdk = OfficialIslandClient.get(ctx);
            long sessionId = extras != null
                    ? extras.getLong(AuthConstants.BRIDGE_EXTRA_SESSION_ID, -1L)
                    : -1L;
            String message = extras != null
                    ? extras.getString(AuthConstants.BRIDGE_EXTRA_MESSAGE, null)
                    : null;
            long timeoutMs = extras != null
                    ? extras.getLong(AuthConstants.BRIDGE_EXTRA_TIMEOUT_MS,
                    AuthConstants.DETECTING_TIMEOUT_MS)
                    : AuthConstants.DETECTING_TIMEOUT_MS;

            OfficialIslandClient.DispatchOutcome out;
            switch (method) {
                case AuthConstants.BRIDGE_METHOD_PING:
                    out = sdk.ping();
                    break;
                case AuthConstants.BRIDGE_METHOD_START:
                    out = sdk.startOrResume(sessionId, message, timeoutMs);
                    break;
                case AuthConstants.BRIDGE_METHOD_HELP:
                    out = sdk.updateHelp(sessionId, message);
                    break;
                case AuthConstants.BRIDGE_METHOD_FAIL_RETRY:
                    out = sdk.showFailRetry(sessionId, message);
                    break;
                case AuthConstants.BRIDGE_METHOD_SUCCESS:
                    out = sdk.endSuccess(sessionId);
                    break;
                case AuthConstants.BRIDGE_METHOD_FAIL_DISMISS:
                    out = sdk.endFailDismiss(sessionId);
                    break;
                case AuthConstants.BRIDGE_METHOD_DISMISS:
                    out = sdk.endSilent(sessionId);
                    break;
                default:
                    return null;
            }

            Bundle result = new Bundle();
            result.putBoolean(AuthConstants.BRIDGE_RESULT_ACCEPTED, out != null && out.accepted);
            result.putString(AuthConstants.BRIDGE_RESULT_STATE,
                    out != null ? out.stateName : "UNKNOWN");
            result.putString(AuthConstants.BRIDGE_RESULT_CODE,
                    out != null && out.resultName != null ? out.resultName : "UNKNOWN");
            return result;
        } catch (Throwable t) {
            Log.w(TAG, "bridge call failed: " + t.getMessage());
            Bundle err = new Bundle();
            err.putBoolean(AuthConstants.BRIDGE_RESULT_ACCEPTED, false);
            err.putString(AuthConstants.BRIDGE_RESULT_STATE, "ERROR");
            err.putString(AuthConstants.BRIDGE_RESULT_CODE, "ERROR");
            return err;
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    static boolean isAuthorizedPackageList(int callingUid, int myUid, String[] packagesForUid) {
        if (callingUid == myUid) {
            return true;
        }
        if (packagesForUid == null || packagesForUid.length == 0) {
            return false;
        }
        for (String pkg : packagesForUid) {
            if (SYSTEMUI_PKG.equals(pkg)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isAuthorizedCaller(Context ctx, int callingUid) {
        if (callingUid == Process.myUid()) {
            return true;
        }
        try {
            PackageManager pm = ctx.getPackageManager();
            if (pm == null) return false;
            String[] pkgs = pm.getPackagesForUid(callingUid);
            return isAuthorizedPackageList(callingUid, Process.myUid(), pkgs);
        } catch (Throwable ignored) {
            return false;
        }
    }
}
