package com.islandrelay;

import android.app.Notification;
import android.app.PendingIntent;
import android.content.Context;
import android.util.Log;

/**
 * 回复投递。不靠无障碍、不自动点击 UI、不要求用户切到目标 App 手动发送。
 *
 * 投递层级：
 *   1. QQ：岛内发送必须全自动，走 QQ 内核通道；失败返回 false，由岛内提示重试。
 *      不保留剪贴板、拉起 QQ 会话页、无障碍点击等任何人工兜底。
 *   2. 其他包：先交给 SystemUI 进程代发通知自带 RemoteInput；再试本进程持有的
 *      通知 RemoteInput。全部失败返回 false，不写剪贴板/不拉起会话页。
 *   3. openOnly() 仅用于用户主动点「打开会话」。
 */
final class ReplySender {

    private static final String TAG = "IslandRelay";

    private ReplySender() {}

    static boolean sendReply(Context ctx, Notification n, String pkg, String text) {
        return sendReply(ctx, n, pkg, text, null);
    }

    static boolean sendReply(Context ctx, Notification n, String pkg, String text, String convTitle) {
        return sendReply(ctx, n, pkg, text, convTitle, null, 0, null, 0);
    }

    static boolean sendReply(Context ctx, Notification n, String pkg, String text, String convTitle,
                             String peerHint, int chatTypeHint) {
        return sendReply(ctx, n, pkg, text, convTitle, peerHint, chatTypeHint, null, 0);
    }

    static boolean sendReply(Context ctx, Notification n, String pkg, String text, String convTitle,
                             String peerHint, int chatTypeHint, String resolvedUid, int resolvedType) {
        if (text == null || text.isEmpty()) return false;

        // 0) QQ 内核直发（全自动，无人工中间步骤）
        //    只在目标包是 QQ 时走这条。会话名用通知标题，内核侧做严格解析与校验。
        if ("com.tencent.mobileqq".equals(pkg)) {
            if (convTitle == null || convTitle.trim().isEmpty()) {
                Log.w(TAG, "reply QQ rejected: empty conversation title");
                return false;
            }
            if (QqSocketSender.send(convTitle, text, peerHint, chatTypeHint, resolvedUid, resolvedType)) {
                Log.i(TAG, "reply via QQ kernel ok convLen=" + convTitle.length()
                        + " hintLen=" + (peerHint == null ? 0 : peerHint.length())
                        + " resolvedUidLen=" + (resolvedUid == null ? 0 : resolvedUid.length()));
                return true;
            }
            // 不回落到剪贴板/打开 QQ/无障碍输入：岛内回复必须由模块自行完成，
            // 失败交给岛内 UI 提示用户重试。
            Log.w(TAG, "reply via QQ kernel failed, no manual fallback");
            return false;
        }

        // 1) 一级：交给 systemui 进程去 send（真正的 PendingIntent 在那边）
        if (ReplyProbe.sendViaSystemUi(ctx, pkg, text)) {
            Log.i(TAG, "reply delegated to systemui pkg=" + pkg);
            return true;
        }

        // 2) 本进程直投（仅在本进程真持有 PendingIntent 时才会命中）
        if (n != null && ReplyProbe.sendToNotification(ctx, n, text)) {
            Log.i(TAG, "reply via local RemoteInput pkg=" + pkg);
            return true;
        }

        // 全部自动通道失败：不回落到剪贴板/拉起目标 App 手动发送，
        // 返回 false 让岛内卡片显示失败并由用户重试。
        Log.w(TAG, "reply failed, no manual fallback pkg=" + pkg);
        return false;
    }

    static void openOnly(Context ctx, Notification n) {
        if (n != null) launchContent(ctx, n);
    }

    static void dismiss(Context ctx, String key) {
        if (key == null) return;
        try {
            RelayListener.cancelKey(key);
            Log.i(TAG, "cancel " + key);
        } catch (Throwable t) {
            Log.w(TAG, "dismiss fail", t);
        }
    }

    private static boolean launchContent(Context ctx, Notification n) {
        PendingIntent pi = n.contentIntent;
        if (pi == null) return false;
        try {
            pi.send(ctx, 0, null);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "contentIntent fail", t);
            return false;
        }
    }

    static String shorten(String s, int n) {
        if (s == null) return "";
        return s.length() <= n ? s : s.substring(0, n - 1) + "…";
    }
}
