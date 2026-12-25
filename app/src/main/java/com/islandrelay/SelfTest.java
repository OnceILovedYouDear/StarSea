package com.islandrelay;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;

/**
 * 双向通道自证：证明「第三方进程调用通知自带的 RemoteInput PendingIntent」
 * 能把文字送进通知的创建者手里。
 *
 * 做法：
 *   1. 自己发一条通知，带一个 RemoteInput action，
 *      PendingIntent 指向本应用的 ReplyResultReceiver（能落地看结果）。
 *   2. 用 ReplyProbe.sendToNotification 把文字塞回去。
 *   3. 看 ReplyResultReceiver 是否收到那段文字。
 *
 * 通了 → 说明机制成立：PendingIntent 的身份绑定在创建者身上，
 *        调用方是谁不影响派发，QQ 那条路同理。
 */
final class SelfTest {

    private static final String TAG = com.islandrelay.BuildConfig.DEBUG ? "IslandRelay" : "System";
    private static final String CH = "relay_selftest";
    private static final String TAG_SELF = "selftest_ri";

    private SelfTest() {}

    /**
     * 伪装 QQ 消息的测试通知：标题「QQ」、MessagingStyle、category=message，
     * 带一个指向本应用 ReplyResultReceiver 的 RemoteInput 回复 action。
     */
    static Notification postFakeQqNotification(Context ctx, String id) {
        if (!BuildConfig.DEBUG) return null;
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        if (nm == null) return null;

        String chId = "relay_test";
        NotificationChannel c = new NotificationChannel(chId, "Astralshore 自检",
                NotificationManager.IMPORTANCE_HIGH);
        c.setShowBadge(false);
        nm.createNotificationChannel(c);

        Intent target = new Intent(ReplyKeys.ACTION_REPLY_RESULT);
        target.setPackage("com.islandrelay");
        target.putExtra(ReplyKeys.EXTRA_PKG, "com.tencent.mobileqq");
        target.putExtra(ReplyKeys.EXTRA_ID, 4242);
        target.putExtra("selftest", true);

        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT
                | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ? PendingIntent.FLAG_MUTABLE : 0);
        PendingIntent pi = PendingIntent.getBroadcast(ctx, 4242, target, piFlags);

        RemoteInput ri = new RemoteInput.Builder(ReplyKeys.RESULT_KEY)
                .setLabel("回复")
                .setAllowFreeFormInput(true)
                .build();

        Notification.Action action = new Notification.Action.Builder(
                android.R.drawable.ic_menu_send, "回复", pi)
                .addRemoteInput(ri)
                .setAllowGeneratedReplies(true)
                .build();

        Intent open = new Intent(ctx, SetupActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent openPi = PendingIntent.getActivity(ctx, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        String body = SelfTestFlow.MARKER + " #" + id
                + " - QQ 伪装消息，验证通知→中继→回复链路。";
        android.app.Person me = new android.app.Person.Builder().setName("我").build();
        android.app.Person peer = new android.app.Person.Builder().setName("测试好友").build();
        Notification.MessagingStyle style =
                new Notification.MessagingStyle(me)
                        .setConversationTitle("测试好友")
                        .addMessage(body, System.currentTimeMillis(), peer);

        Notification n = new Notification.Builder(ctx, chId)
                .setContentTitle("QQ")
                .setContentText(body)
                .setStyle(style)
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentIntent(openPi)
                .setCategory(Notification.CATEGORY_MESSAGE)
                .setShortcutId("private_selftest")
                .addAction(action)
                .setAutoCancel(true)
                .build();

        nm.notify(RelayListener.TEST_TAG, 0x7E57, n);
        Log.i(TAG, "selftest fake QQ notification posted id=" + id);
        return n;
    }

    /** 发一条带 RemoteInput 的测试通知，返回它的 Notification。 */
    static Notification post(Context ctx, String probeText) {
        if (!BuildConfig.DEBUG) return null;
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        if (nm == null) return null;

        NotificationChannel c = new NotificationChannel(CH, "双向通道自证",
                NotificationManager.IMPORTANCE_HIGH);
        c.setShowBadge(false);
        nm.createNotificationChannel(c);

        Intent target = new Intent(ReplyKeys.ACTION_REPLY_RESULT);
        target.setPackage("com.islandrelay");
        target.putExtra(ReplyKeys.EXTRA_PKG, "selftest");
        target.putExtra(ReplyKeys.EXTRA_ID, 4242);
        target.putExtra("selftest", true);

        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT
                | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ? PendingIntent.FLAG_MUTABLE : 0);
        PendingIntent pi = PendingIntent.getBroadcast(ctx, 4242, target, piFlags);

        RemoteInput ri = new RemoteInput.Builder(ReplyKeys.RESULT_KEY)
                .setLabel("自证回复")
                .setAllowFreeFormInput(true)
                .build();

        Notification.Action action = new Notification.Action.Builder(
                android.R.drawable.ic_menu_send, "自证回复", pi)
                .addRemoteInput(ri)
                .setAllowGeneratedReplies(true)
                .build();

        Notification n = new Notification.Builder(ctx, CH)
                .setContentTitle("双向通道自证")
                .setContentText(probeText == null ? "selftest" : probeText)
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .addAction(action)
                .setAutoCancel(true)
                .build();

        nm.notify(TAG_SELF, 4242, n);
        Log.i(TAG, "selftest notification posted");
        return n;
    }

    /**
     * 全链路自证：发通知 → 取回自己的通知 → 用 RemoteInput 塞文字 → 看 receiver。
     * 返回 true 表示塞回动作成功发起。
     */
    static boolean runRoundTrip(Context ctx, String text) {
        if (!BuildConfig.DEBUG) return false;
        post(ctx, "roundtrip probe");
        sleep(600);

        android.service.notification.StatusBarNotification[] arr = RelayListener.activeSnapshot();
        if (arr == null) {
            Log.w(TAG, "selftest: no snapshot");
            return false;
        }

        Notification mine = null;
        for (android.service.notification.StatusBarNotification sbn : arr) {
            if (sbn == null) continue;
            if (!"com.islandrelay".equals(sbn.getPackageName())) continue;
            if (!TAG_SELF.equals(sbn.getTag())) continue;
            mine = sbn.getNotification();
            break;
        }

        if (mine == null) {
            Log.w(TAG, "selftest: own notification not found in snapshot");
            return false;
        }

        Log.i(TAG, "selftest: found own notif actions="
                + (mine.actions == null ? 0 : mine.actions.length));
        boolean ok = ReplyProbe.sendToNotification(ctx, mine, text);
        Log.i(TAG, "selftest: sendToNotification=" + ok + " textLen=" + (text == null ? 0 : text.length()));
        return ok;
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) {}
    }
}
