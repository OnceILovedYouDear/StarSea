package com.islandrelay;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;

/**
 * 接收 systemui 侧补丁投回来的回复文字。
 *
 * 链路：
 *   星流岛内联输入框 → 我们补的 RemoteInput action →
 *   systemui 发 com.islandrelay.action.REPLY_RESULT →
 *   这里取 RemoteInput 结果 → ReplySender 投回原应用
 *
 * 另有一个用途：自投的「带 RemoteInput 的对照通知」被系统回复后，
 * 也走这里，用来确认 RemoteInput 链路本身通不通。
 */
public final class ReplyResultReceiver extends BroadcastReceiver {

    private static final String TAG = "IslandRelay";

    @Override
    public void onReceive(Context ctx, Intent intent) {
        if (intent == null) return;
        if (!ReplyKeys.ACTION_REPLY_RESULT.equals(intent.getAction())) return;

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
            // 自证通路：只记日志，证明链路真实闭环
            Log.i(TAG, "SELFTEST ROUNDTRIP OK text=" + text);
            SelfTestFlow.onRoundTrip(text);
            return;
        }

        Log.i(TAG, "reply result pkg=" + pkg + " id=" + id
                + " text=" + ReplySender.shorten(text.toString(), 40));

        String activityId = "relay-" + (pkg == null ? "x" : pkg.replace('.', '_')) + "-" + id;
        String conv = intent.getStringExtra(ReplyKeys.EXTRA_CONV);
        String hint = intent.getStringExtra(ReplyKeys.EXTRA_HINT);
        int chatTypeHint = intent.getIntExtra(ReplyKeys.EXTRA_CHAT_TYPE, 0);
        IslandContent content = IslandBridge.get(ctx).content();
        IslandContent.Item it = content.find(activityId);
        if (it == null) {
            // 对照通知 / app 刚启动 NLS 还没 ingest：先暂存，等 ingest 后补发
            Log.i(TAG, "reply result: no island item yet for " + activityId + ", queue pending conv=" + conv);
        }
        content.onSubmit(activityId, text.toString().trim(), conv, hint, chatTypeHint);
    }
}
