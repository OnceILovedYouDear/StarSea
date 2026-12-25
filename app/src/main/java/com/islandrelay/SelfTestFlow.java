package com.islandrelay;

import android.app.Notification;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

/**
 * 自检全链路模拟：
 *   1. 伪装 QQ 消息发出一条带 RemoteInput 的测试通知
 *   2. RelayListener (NLS) 收到并 ingest
 *   3. 软件用本地通知对象模拟回复请求（PendingIntent → ReplyResultReceiver）
 *   4. ReplyResultReceiver 回投 selftest=true → 通知界面弹窗「自检成功」
 *   若 60 秒内没有收到测试回报，SetupActivity 侧超时弹窗「自检失败，请联系软件创作者进行处理」。
 */
final class SelfTestFlow {

    private static final String TAG = com.islandrelay.BuildConfig.DEBUG ? "IslandRelay" : "System";
    static final String MARKER = "Astralshore自检请求";

    interface Callback {
        void onDone(boolean ok, String msg);
    }

    private static volatile Callback sCallback;
    private static volatile String sCurrentId;
    private static volatile Notification sLocalNotif;
    private static volatile boolean sIngested;
    private static volatile boolean sFinished;

    private static final Handler main = new Handler(Looper.getMainLooper());

    private SelfTestFlow() {}

    static synchronized void begin(Context ctx, Callback cb) {
        sCallback = cb;
        sFinished = false;
        sIngested = false;
        sLocalNotif = null;
        String id = String.valueOf(System.currentTimeMillis() % 100000);
        sCurrentId = id;
        try {
            Notification n = SelfTest.postFakeQqNotification(ctx, id);
            sLocalNotif = n;
            Log.i(TAG, "selftest begin id=" + id + " fake QQ notification posted");
            if (n == null) finish(false, "伪装 QQ 通知创建失败");
        } catch (Throwable t) {
            Log.w(TAG, "selftest post fail", t);
            finish(false, "伪装 QQ 通知发送失败: " + t.getMessage());
        }
    }

    static synchronized void onFakeQqIngested(Context ctx, String text) {
        if (sFinished || sIngested) return;
        if (text == null || !text.contains(MARKER)) return;
        sIngested = true;
        Log.i(TAG, "selftest stage2: fake QQ notification ingested by NLS textLen="
                + (text == null ? 0 : text.length()));
        final Notification n = sLocalNotif;
        final String id = sCurrentId;
        main.postDelayed(() -> {
            if (sFinished) return;
            if (n == null) {
                finish(false, "本地通知对象为空");
                return;
            }
            boolean sent = ReplyProbe.sendToNotification(ctx, n, "自检回复 #" + id);
            Log.i(TAG, "selftest stage3: simulated reply request sent=" + sent);
            if (!sent) finish(false, "模拟回复请求发送失败");
        }, 600);
    }

    static synchronized void onRoundTrip(CharSequence text) {
        Log.i(TAG, "selftest stage4: roundtrip received textLen=" + (text == null ? 0 : text.length()));
        finish(true, "伪装 QQ 请求已走通「通知 → 中继 → 回复」完整链路，自检成功。");
    }

    static synchronized void fail(String msg) {
        finish(false, msg);
    }

    static boolean isFinished() {
        return sFinished;
    }

    private static void finish(boolean ok, String msg) {
        if (sFinished) return;
        sFinished = true;
        Callback cb = sCallback;
        sCallback = null;
        if (cb != null) main.post(() -> cb.onDone(ok, msg));
    }
}
