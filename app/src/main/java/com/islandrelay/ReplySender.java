package com.islandrelay;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * 回复投递。不 hook 微信 / QQ，不靠无障碍。
 *
 * 缓徐层级（清楚谁负责什么）：
 *   一级  通知自带 RemoteInput → 直接 addResults + send
 *         零 UI，文字真进入目标应用。
 *   二级  root 自动回复 → 打开对应会话 + 填字 + 点发送
 *         全程无需人工。QQ 聚合通知 / 微信走这条。
 *   三级  剪贴板 + contentIntent 拉起会话页
 *         root 不可用时的降级。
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

        // 0) QQ 内核直发（最高优先级，零 UI，不 hook）
        //    只在目标包是 QQ 时走这条。会话名用通知标题，内核自己解析。
        if ("com.tencent.mobileqq".equals(pkg) && convTitle != null) {
            if (QqSocketSender.send(convTitle, text, peerHint, chatTypeHint, resolvedUid, resolvedType)) {
                Log.i(TAG, "reply via QQ kernel ok conv=" + convTitle + " hint=" + peerHint
                        + " resolvedUid=" + resolvedUid);
                return true;
            }
            // 不再交给 systemui：systemui 的 NMS 缓存里最前面是补丁注入的假 RemoteInput
            // （指向我们自己 REPLY_RESULT），会把文字绕回本进程形成回环重复发送/串字。
            Log.w(TAG, "reply via QQ kernel failed, no systemui fallback for QQ");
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

        // 2) root 全自动：打开对应会话 + 填字 + 点发送
        if (RootUi.available()) {
            if (RootUi.send(ctx, pkg, text, convTitle)) {
                Log.i(TAG, "reply sent via root ui pkg=" + pkg + " conv=" + convTitle);
                return true;
            }
            Log.w(TAG, "root auto-send failed pkg=" + pkg);
        }

        // 3) 兜底：剪贴板 + 拉起会话页
        putClipboard(ctx, text);
        boolean launched = n != null && launchContent(ctx, n);
        Log.i(TAG, "reply clipboard+launch=" + launched + " pkg=" + pkg);
        if (!launched) {
            launched = viaSend(ctx, pkg, text);
            Log.i(TAG, "reply ACTION_SEND=" + launched + " pkg=" + pkg);
        }
        return launched;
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

    private static void putClipboard(Context ctx, String text) {
        try {
            ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("island-reply", text));
        } catch (Throwable t) {
            Log.w(TAG, "clipboard fail", t);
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

    private static boolean viaSend(Context ctx, String pkg, String text) {
        try {
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType("text/plain");
            i.putExtra(Intent.EXTRA_TEXT, text);
            i.setPackage(pkg);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "ACTION_SEND fail", t);
            return false;
        }
    }

    static String shorten(String s, int n) {
        if (s == null) return "";
        return s.length() <= n ? s : s.substring(0, n - 1) + "…";
    }
}
