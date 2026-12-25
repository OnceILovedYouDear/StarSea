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

    private static final String TAG = com.islandrelay.BuildConfig.DEBUG ? "IslandRelay" : "System";

    /** 等 SystemUI 回执的上限：原生发送通常 <1s，内核在 Hans 冻结窗口内最长到 8s。 */
    private static final long REPLY_WAIT_MS = 12_000L;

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
        return sendReply(ctx, n, pkg, text, convTitle, peerHint, chatTypeHint,
                resolvedUid, resolvedType, 0, null);
    }

    /**
     * 带通知标识的完整入口。
     *
     * notifId / notifTag 必须与收到通知时一致：SystemUI 侧按键 pkg + "/" + id + "/" + tag
     * 精确取原生 RemoteInput。传 0/null 会迫使对端回退到 pkg + "/latest"，
     * 多会话并发时会把给 A 的回复发到 B 上（v2.26 修复）。
     */
    static boolean sendReply(Context ctx, Notification n, String pkg, String text, String convTitle,
                             String peerHint, int chatTypeHint, String resolvedUid, int resolvedType,
                             int notifId, String notifTag) {
        if (text == null || text.isEmpty()) return false;

        // 0) QQ：官方 RemoteInput 优先，失败自动降级内核直发（仍全自动，无人工步骤）
        //    官方通道与真实客户端一致；内核只作为官方不可用时的兜底。
        if ("com.tencent.mobileqq".equals(pkg)) {
            if (convTitle == null || convTitle.trim().isEmpty()) {
                Log.w(TAG, "reply QQ rejected: empty conversation title");
                return false;
            }
            String st = ReplyProbe.requestSysuiReply(ctx, pkg, notifId, notifTag, convTitle, peerHint,
                    chatTypeHint, text, REPLY_WAIT_MS);
            if (ReplyKeys.STATUS_OK_NATIVE.equals(st)) {
                Log.i(TAG, "reply via native RemoteInput ok");
                return true;
            }
            if (ReplyKeys.STATUS_OK_KERNEL.equals(st)) {
                Log.i(TAG, "reply via sysui-side QQ kernel ok");
                return true;
            }
            // v2.28：UNKNOWN = 请求已发出但没等到回执（超时/广播被冻结挂起）。
            // 这时 SystemUI 可能已经发出去了，绝不能补发，否则重复。
            // 直接按失败上抛，岛内显示「可能未送达，请检查后重试」。
            if (ReplyKeys.STATUS_UNKNOWN.equals(st)) {
                Log.w(TAG, "reply outcome unknown (timeout), skip kernel fallback to avoid duplicate");
                return false;
            }
            // SystemUI 两条通道都确认不可用（STATUS_ERR）：本进程再试一次内核直发，安全。
            if (QqSocketSender.send(convTitle, text, peerHint, chatTypeHint, resolvedUid, resolvedType, notifId)) {
                Log.i(TAG, "reply via app-side QQ kernel ok convLen=" + convTitle.length()
                        + " hintLen=" + (peerHint == null ? 0 : peerHint.length()));
                return true;
            }
            Log.w(TAG, "reply all automatic paths failed, no manual fallback");
            return false;
        }

        // 1) 非 QQ：同样走 ACTION_REPLY_EXEC，带 notifId / notifTag 精确匹配，
        //    并等 SystemUI 的真实回执。v2.27 起不再用无回执的 SYSUI_SEND。
        //    SystemUI 侧对非 QQ 只走原生 RemoteInput，失败即返回 ERR，不会落内核。
        String st = ReplyProbe.requestSysuiReply(ctx, pkg, notifId, notifTag, convTitle, peerHint,
                chatTypeHint, text, REPLY_WAIT_MS);
        if (ReplyKeys.STATUS_OK_NATIVE.equals(st)) {
            Log.i(TAG, "reply via native RemoteInput ok pkg=" + pkg);
            return true;
        }
        // 回执超时/挂起判为结果未知：SystemUI 可能已发出，绝不回落本进程直投，避免重复发送。
        if (ReplyKeys.STATUS_UNKNOWN.equals(st)) {
            Log.w(TAG, "reply outcome unknown (timeout), skip local fallback to avoid duplicate pkg=" + pkg);
            return false;
        }

        // 2) 本进程直投（仅在本进程真持有 PendingIntent 时才会命中，SystemUI 不可用时的兜底）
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
