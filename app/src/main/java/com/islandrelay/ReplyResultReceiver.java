package com.islandrelay;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 接收 systemui 侧补丁投回来的回复文字。
 *
 * 安全（v2.13 收敛）：
 *   - 组件为 exported=true（systemui 与系统均可能发送），无法使用本应用 signature 权限
 *     拦截 systemui（签名不同）。因此统一强制校验 auth_token：
 *     token 存在本应用私有存储，仅本应用与 systemui 私有通道文件持有；
 *     不匹配直接丢弃。
 *   - BroadcastReceiver.getSentFromUid() 为 Android 14+ 隐藏方法，跨 ROM 兼容性差，
 *     仅作为附加审计信号记录，不再作为独立放行条件。
 */
public final class ReplyResultReceiver extends BroadcastReceiver {

    private static final String TAG = com.islandrelay.BuildConfig.DEBUG ? "IslandRelay" : "System";
    static final String EXTRA_AUTH_TOKEN = "auth_token";

    @Override
    public void onReceive(Context ctx, Intent intent) {
        if (intent == null) return;

        // SystemUI 回复执行回执：交给等待中的请求，不进入入站回复流程。
        if (ReplyKeys.ACTION_REPLY_DONE.equals(intent.getAction())) {
            if (!isTrusted(ctx, intent)) {
                Log.w(TAG, "reply done: reject untrusted sender");
                return;
            }
            ReplyProbe.deliverDone(intent.getStringExtra(ReplyKeys.EXTRA_REQUEST_ID),
                    intent.getStringExtra(ReplyKeys.EXTRA_STATUS),
                    intent.getStringExtra(ReplyKeys.EXTRA_REASON));
            return;
        }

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

        if (BuildConfig.DEBUG && intent.getBooleanExtra("selftest", false)) {
            Log.i(TAG, "SELFTEST ROUNDTRIP OK textLen=" + text.length());
            SelfTestFlow.onRoundTrip(text);
            return;
        }

        // 严格收窄至仅 QQ（Release 下拒绝处理任何非 QQ 回投广播）
        if (!ReplyKeys.isAllowedTargetPackage(pkg, BuildConfig.DEBUG)) {
            Log.w(TAG, "reply result: reject unsupported pkg=" + pkg);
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
        final PendingResult pending = goAsync();
        final AtomicBoolean finished = new AtomicBoolean(false);
        final Runnable onComplete = () -> {
            if (pending != null && finished.compareAndSet(false, true)) {
                try { pending.finish(); } catch (Throwable ignored) {}
            }
        };
        try {
            content.onSubmit(activityId, text.toString().trim(), conv, hint, chatTypeHint, onComplete);
        } catch (Throwable t) {
            onComplete.run();
            throw t;
        }
    }

    /**
     * 强制 auth_token 校验。发送方 uid 仅作审计信号，不参与放行。
     */
    private boolean isTrusted(Context ctx, Intent intent) {
        try {
            String provided = intent.getStringExtra(EXTRA_AUTH_TOKEN);
            String expected = ChannelAuth.get(ctx);
            boolean tokenOk = expected != null && ChannelAuth.constantTimeEquals(expected, provided);
            if (!tokenOk) return false;
            auditSenderUid(ctx);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 附加审计：记录 getSentFromUid（若平台支持），不影响放行结果。 */
    private void auditSenderUid(Context ctx) {
        try {
            java.lang.reflect.Method m = BroadcastReceiver.class.getMethod("getSentFromUid");
            int sentFrom = (Integer) m.invoke(this);
            int sysuiUid = ctx.getPackageManager().getPackageUid("com.android.systemui", 0);
            int selfUid = android.os.Process.myUid();
            if (sentFrom != sysuiUid && sentFrom != selfUid) {
                Log.w(TAG, "reply result audit: unexpected sender uid=" + sentFrom);
            }
        } catch (Throwable ignored) {}
    }
}
