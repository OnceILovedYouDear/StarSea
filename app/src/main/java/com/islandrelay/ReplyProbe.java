package com.islandrelay;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.service.notification.StatusBarNotification;
import android.util.Log;

/**
 * 直投探针 / 直接投递器：从本应用进程（uid 10035）直接触发目标通知自带的
 * RemoteInput action，不经过星流、不经过 systemui 补丁。
 *
 * 为什么这条能成：
 *   Notification.Action 里的 PendingIntent 是目标应用（QQ）自己创建的。
 *   PendingIntent 的身份绑定在创建者身上——谁调用 send()，AMS 都以创建者的
 *   uid / 包名去派发。所以由我们进程调用 send()，QQ 收到的仍然是「来自 QQ
 *   自己的 reply action」，权限链完整，QQ 会正常处理。
 *
 * 这是岛内回复真正要走的路径：
 *   用户在岛上打字 → 我们拿到文字 → 取 QQ 通知里的 reply action →
 *   Bundle 填 RemoteInput 结果 → PendingIntent.send()
 */
final class ReplyProbe {

    private static final String TAG = com.islandrelay.BuildConfig.DEBUG ? "IslandRelay" : "System";

    private ReplyProbe() {}

    /**
     * 对目标包的活动通知逐个 action 尝试投递。
     *
     * @param pkg  目标包名；null = 全部
     * @param text 要投的文字；null / 空 = 只打印不投
     * @return true 表示至少有一次 send() 未抛异常
     */
    static boolean dumpAndTry(Context ctx, String pkg, String text) {
        StatusBarNotification[] arr;
        try {
            arr = RelayListener.activeSnapshot();
        } catch (Throwable t) {
            Log.w(TAG, "probe: getActiveNotifications fail", t);
            return false;
        }
        if (arr == null) {
            Log.w(TAG, "probe: active null");
            return false;
        }

        Log.i(TAG, "probe: total active=" + (arr == null ? "null" : String.valueOf(arr.length)));
        if (arr != null) {
            for (StatusBarNotification s : arr) {
                if (s == null) continue;
                Log.i(TAG, "probe [all] " + s.getPackageName() + "/" + s.getId() + " tag=" + s.getTag());
            }
        }

        boolean any = false;

        for (StatusBarNotification sbn : arr) {
            if (sbn == null) continue;
            if (pkg != null && !pkg.equals(sbn.getPackageName())) continue;
            Notification n = sbn.getNotification();
            if (n == null) {
                Log.i(TAG, "probe === " + sbn.getPackageName() + "/" + sbn.getId()
                        + " tag=" + sbn.getTag() + " notification=NULL");
                continue;
            }

            Log.i(TAG, "probe === " + sbn.getPackageName() + "/" + sbn.getId()
                    + " tag=" + sbn.getTag()
                    + " cat=" + n.category
                    + " sid=" + n.getShortcutId()
                    + " style=" + (n.getChannelId())
                    + " actions=" + (n.actions == null ? 0 : n.actions.length));

            if (n.actions == null) continue;

            for (int i = 0; i < n.actions.length; i++) {
                Notification.Action a = n.actions[i];
                if (a == null) continue;

                RemoteInput[] ris = null;
                try {
                    ris = a.getRemoteInputs();
                } catch (Throwable t) {
                    Log.w(TAG, "probe   action[" + i + "] getRemoteInputs fail: " + t);
                }
                int riCount = ris == null ? 0 : ris.length;

                // getSemanticAction 的数值：1 = REPLY（Notification.Action.SEMANTIC_ACTION_REPLY）
                int semantic = -1;
                try {
                    semantic = a.getSemanticAction();
                } catch (Throwable ignored) {
                }

                Log.i(TAG, "probe   action[" + i + "] title=" + a.title
                        + " ri=" + riCount
                        + " intent=" + (a.actionIntent == null ? "null" : "ok")
                        + " semantic=" + semantic);

                if (riCount == 0 || a.actionIntent == null) continue;

                if (text == null || text.isEmpty()) continue;

                PendingIntent pi = a.actionIntent;
                Intent fillIn = new Intent();
                Bundle results = new Bundle();
                for (RemoteInput ri : ris) {
                    Log.i(TAG, "probe     key=" + ri.getResultKey()
                            + " label=" + ri.getLabel()
                            + " freeForm=" + ri.getAllowFreeFormInput());
                    results.putCharSequence(ri.getResultKey(), text);
                }
                RemoteInput.addResultsToIntent(ris, fillIn, results);

                try {
                    pi.send(ctx, 0, fillIn);
                    any = true;
                    Log.i(TAG, "probe   SENT action[" + i + "] semantic=" + semantic
                            + " textLen=" + text.length());
                } catch (Throwable t) {
                    Log.w(TAG, "probe   send action[" + i + "] fail: " + t);
                }
            }
        }
        return any;
    }

    /**
     * 精确投递：只发 semantic==REPLY 或有 RemoteInput 的第一个 action。
     * 用于正式链路，避免把文字灌进「标记已读」「删除」这类非回复 action。
     */
    /**
     * 一级通道：把文字交给 systemui 进程去 send。
     *
     * 为何不在这里 send：
     *   本进程的 NLS 拿到的通知是 NMS binder 序列化的副本，
     *   actions 恒为 0，没有 PendingIntent。
     *   PendingIntent 只存在于 systemui 进程内的那份对象上。
     *   所以发广播让 systemui 侧的补丁去 send。
     */
    /**
     * @deprecated v2.27 起改用 {@link #requestSysuiReply}（带 notifId/notifTag 与真实回执）。
     *             这里保留仅为自检代码兼容，正式回复路径不再调用它。
     */
    @Deprecated
    static boolean sendViaSystemUi(Context ctx, String pkg, String text) {
        if (pkg == null || text == null || text.isEmpty()) return false;
        try {
            android.content.Intent i = new android.content.Intent("com.islandrelay.SYSUI_SEND");
            i.setPackage("com.android.systemui");
            i.putExtra("pkg", pkg);
            i.putExtra("text", text);
            String tok = ChannelAuth.get(ctx);
            if (tok != null) i.putExtra("auth_token", tok);
            ctx.sendBroadcast(i);
            Log.i(TAG, "asked systemui to send pkg=" + pkg + " textLen=" + text.length());
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "sendViaSystemUi fail: " + t);
            return false;
        }
    }

    /**
     * 请 SystemUI 执行一次回复并等待真实结果。
     *
     * 与 sendViaSystemUi 的区别：这里会阻塞到 SystemUI 回执（原生 RemoteInput 成功、
     * 内核兜底成功、或失败），调用方据此决定是否在岛内显示成功，不再"广播发出即成功"。
     *
     * @return {@link ReplyKeys#STATUS_OK_NATIVE} / {@link ReplyKeys#STATUS_OK_KERNEL} /
     *         {@link ReplyKeys#STATUS_ERR}；超时返回 {@link ReplyKeys#STATUS_ERR}（reason=timeout）
     */
    static String requestSysuiReply(Context ctx, String pkg, int notifId, String notifTag,
                                    String conv, String hint, int chatType, String text,
                                    long timeoutMs) {
        if (ctx == null || pkg == null || text == null || text.isEmpty()) return ReplyKeys.STATUS_ERR;
        final String requestId = java.util.UUID.randomUUID().toString();
        final Pending pending = new Pending();
        sPending.put(requestId, pending);
        try {
            android.content.Intent i = new android.content.Intent(ReplyKeys.ACTION_REPLY_EXEC);
            i.setPackage("com.android.systemui");
            i.putExtra("pkg", pkg);
            i.putExtra(ReplyKeys.EXTRA_ID, notifId);
            i.putExtra(ReplyKeys.EXTRA_TAG, notifTag);
            i.putExtra(ReplyKeys.EXTRA_CONV, conv == null ? "" : conv);
            i.putExtra(ReplyKeys.EXTRA_HINT, hint == null ? "" : hint);
            i.putExtra(ReplyKeys.EXTRA_CHAT_TYPE, chatType);
            i.putExtra(ReplyKeys.EXTRA_REQUEST_ID, requestId);
            i.putExtra("text", text);
            String tok = ChannelAuth.get(ctx);
            if (tok != null) i.putExtra("auth_token", tok);
            ctx.sendBroadcast(i);
            Log.i(TAG, "asked systemui to exec reply req=" + requestId.substring(0, 8)
                    + " pkg=" + pkg + " id=" + notifId + " textLen=" + text.length());

            boolean done = pending.latch.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS);
            if (!done) {
                // v2.28：超时 != 失败。SystemUI 可能已经把消息发出去了，只是回执广播
                // 被 ColorOS 冻结/挂起没送回来。返回 UNKNOWN 让调用方不要补发，
                // 否则会造成同一条消息发两次。
                Log.w(TAG, "reply exec timeout (outcome unknown) req=" + requestId.substring(0, 8));
                return ReplyKeys.STATUS_UNKNOWN;
            }
            return pending.status;
        } catch (Throwable t) {
            Log.w(TAG, "requestSysuiReply fail: " + t);
            return ReplyKeys.STATUS_ERR;
        } finally {
            sPending.remove(requestId);
        }
    }

    /** 在途请求：requestId → 等待中的结果。 */
    private static final class Pending {
        final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        volatile String status = ReplyKeys.STATUS_ERR;
    }

    private static final java.util.concurrent.ConcurrentHashMap<String, Pending> sPending =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * 由 ReplyResultReceiver 转发过来的 SystemUI 回执。
     * 没有匹配的 requestId（例如迟到的重复回执）时静默忽略。
     */
    static void deliverDone(String requestId, String status, String reason) {
        if (requestId == null) return;
        Pending p = sPending.get(requestId);
        if (p == null) {
            Log.i(TAG, "reply done (no waiter) status=" + status + " reason=" + reason);
            return;
        }
        if (status != null) p.status = status;
        Log.i(TAG, "reply done req=" + requestId.substring(0, Math.min(8, requestId.length()))
                + " status=" + status + " reason=" + reason);
        p.latch.countDown();
    }

    static boolean sendToNotification(Context ctx, Notification n, String text) {
        if (n == null || text == null || text.isEmpty()) return false;
        Notification.Action[] as = n.actions;
        if (as == null) return false;

        Notification.Action best = null;
        RemoteInput[] bestRi = null;

        for (Notification.Action a : as) {
            if (a == null || a.actionIntent == null) continue;
            RemoteInput[] ris;
            try {
                ris = a.getRemoteInputs();
            } catch (Throwable t) {
                continue;
            }
            if (ris == null || ris.length == 0) continue;

            int semantic = -1;
            try {
                semantic = a.getSemanticAction();
            } catch (Throwable ignored) {
            }
            // 语义明确是 REPLY，直接用
            if (semantic == Notification.Action.SEMANTIC_ACTION_REPLY) {
                best = a;
                bestRi = ris;
                break;
            }
            // 否则记住第一个带 RemoteInput 的，兜底用
            if (best == null) {
                best = a;
                bestRi = ris;
            }
        }

        if (best == null) return false;

        Intent fillIn = new Intent();
        Bundle results = new Bundle();
        for (RemoteInput ri : bestRi) {
            results.putCharSequence(ri.getResultKey(), text);
        }
        RemoteInput.addResultsToIntent(bestRi, fillIn, results);

        try {
            best.actionIntent.send(ctx, 0, fillIn);
            Log.i(TAG, "reply via app RemoteInput ok textLen=" + text.length());
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "reply via app RemoteInput fail: " + t);
            return false;
        }
    }
}
