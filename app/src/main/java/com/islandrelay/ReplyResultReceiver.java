package com.islandrelay;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;

/**
 * 接收 systemui 侧补丁投回来的回复文字。
 *
 * 安全（v2.9 加固）：
 *   1. manifest 声明 signature 级权限 com.islandrelay.permission.REPLY_RESULT，
 *      普通 App 无同签名无法向本 receiver 发送广播。
 *   2. onReceive 再做双重校验：
 *      - auth_token 与本应用私有 token 一致（防伪造）；或
 *      - 广播发送方 uid 为 systemui / 本应用（API 33+ getSentFromUid，覆盖 token 尚未下发的竞态）。
 *      不满足直接丢弃。
 */
public final class ReplyResultReceiver extends BroadcastReceiver {

    private static final String TAG = "IslandRelay";
    static final String EXTRA_AUTH_TOKEN = "auth_token";

    @Override
    public void onReceive(Context ctx, Intent intent) {
        if (intent == null) return;
        if (!ReplyKeys.ACTION_REPLY_RESULT.equals(intent.getAction())) return;

        if (!isTrusted(ctx, intent)) {
            Log.w(TAG, "reply result: reject untrusted sender");
            return;
        }

        String pkg = intent.getStringExtra(ReplyKeys.EXTRA_PKG);
        int id = intent.getIntExtra(ReplyKeys.EXTRA_ID, 0);

        Bundle results = android.app.RemoteInput.getResultsFromIntent(intent);
        if (results == null) {
            Log.w(TAG, "reply result: no RemoteInput results pkg=" + pkg + "/" + id);
            return;
        }

        CharSequence text = results.getCharSequence(ReplyKeys.RESULT_KEY);
        if (text == null || text.toString().trim().isEmpty()) {
            Log.w(TAG, "reply result: empty text pkg=" + pkg + "/" + id);
            return;
        }

        boolean selftest = intent.getBooleanExtra("selftest", false);
        if (selftest) {
            Log.i(TAG, "SELFTEST ROUNDTRIP OK textLen=" + text.length());
            SelfTestFlow.onRoundTrip(text);
            return;
        }

        Log.i(TAG, "reply result pkg=" + pkg + " id=" + id + " textLen=" + text.length());

        String activityId = "relay-" + (pkg == null ? "x" : pkg.replace('.', '_')) + "-" + id;
        String conv = intent.getStringExtra(ReplyKeys.EXTRA_CONV);
        String hint = intent.getStringExtra(ReplyKeys.EXTRA_HINT);
        int chatTypeHint = intent.getIntExtra(ReplyKeys.EXTRA_CHAT_TYPE, 0);
        IslandContent content = IslandBridge.get(ctx).content();
        IslandContent.Item it = content.find(activityId);
        if (it == null) {
            Log.i(TAG, "reply result: no island item yet for " + activityId + ", queue pending");
        }
        content.onSubmit(activityId, text.toString().trim(), conv, hint, chatTypeHint);
    }

    private boolean isTrusted(Context ctx, Intent intent) {
        try {
            // 1) token 校验
            String provided = intent.getStringExtra(EXTRA_AUTH_TOKEN);
            String expected = ChannelAuth.get(ctx);
            if (expected != null && ChannelAuth.constantTimeEquals(expected, provided)) return true;
            // 2) 发送方 uid 校验（Android 14+ BroadcastReceiver.getSentFromUid，反射调用）
            try {
                java.lang.reflect.Method m = BroadcastReceiver.class.getMethod("getSentFromUid");
                int sentFrom = (Integer) m.invoke(this);
                int sysuiUid = ctx.getPackageManager().getPackageUid("com.android.systemui", 0);
                if (sentFrom == sysuiUid || sentFrom == android.os.Process.myUid()) return true;
            } catch (Throwable ignored) {}
            return false;
        } catch (Throwable t) {
            return false;
        }
    }
}
