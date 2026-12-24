package com.islandrelay;

import android.content.Context;
import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * 岛上回复 → QQ 内核直发（纯 root 通道，应用本身不申请 INTERNET 权限、不直接联网）。
 *
 * 链路：
 *   岛上输入框 → IslandContent.onSubmit → ReplySender
 *     → QqSocketSender.send(会话名, 文字)
 *     → root shell: AUTH\t<token>\n<请求> | base64 -d | nc 127.0.0.1 <QQ 实际监听端口>
 *     → QQ 进程内 CommandServer（先验 token，再执行）→ IKernelMsgService.sendMsg(...)
 *
 * 安全（v2.9 加固）：
 *   - 每条连接先发 AUTH\t<token>，token 来自本应用私有存储（由 root 同步到 QQ 私有目录）。
 *   - 目标端口从 QQ 私有目录 .islandrelay_port 读取（防 47721 被抢占）。
 *   - 应用进程本身无 INTERNET 权限，所有回环连接由 root（su）子进程发起。
 */
final class QqSocketSender {

    private static final String TAG = com.islandrelay.BuildConfig.DEBUG ? "IslandRelay" : "System";

    /** 默认端口（实际端口读 QQ 私有目录 .islandrelay_port，防端口被抢占）。 */
    static final int PORT = 47721;

    /** root 看门狗监听的解冻触发文件。 */
    private static final String WAKE_FILE = "/data/user/0/com.islandrelay/files/wake_qq";

    private static volatile String sToken;

    private QqSocketSender() {}

    /** 应用进程初始化：同步缓存 token（不发 su），再后台把 token/端口同步到 QQ 与 systemui。 */
    static void init(Context ctx) {
        if (sToken != null) return;
        try {
            sToken = ChannelAuth.getOrCreate(ctx);
        } catch (Throwable t) {
            Log.w(TAG, "qqsend: init fail " + t);
            return;
        }
        // pushTokenToQq 会起 su 子进程并 waitFor，不能阻塞 Service.onCreate 主线程。
        final Context app = ctx.getApplicationContext();
        Thread t = new Thread(() -> {
            try { ChannelAuth.pushTokenToQq(app); }
            catch (Throwable e) { Log.w(TAG, "qqsend: init push fail " + e); }
        });
        t.setDaemon(true);
        t.start();
    }

    private static String token() {
        return sToken;
    }

    static boolean send(String conv, String text) {
        return send(conv, text, null, 0);
    }

    static boolean send(String conv, String text, String hint, int chatTypeHint) {
        return send(conv, text, hint, chatTypeHint, null, 0);
    }

    static boolean send(String conv, String text, String hint, int chatTypeHint,
                        String resolvedUid, int resolvedType) {
        return send(conv, text, hint, chatTypeHint, resolvedUid, resolvedType, 0);
    }

    static boolean send(String conv, String text, String hint, int chatTypeHint,
                        String resolvedUid, int resolvedType, int notifId) {
        if (conv == null || conv.trim().isEmpty()) {
            Log.w(TAG, "qqsend: empty conv");
            return false;
        }
        if (text == null || text.trim().isEmpty()) {
            Log.w(TAG, "qqsend: empty text");
            return false;
        }

        String c = conv.trim();
        String t = text.trim();
        String b64 = android.util.Base64.encodeToString(
                t.getBytes(StandardCharsets.UTF_8), android.util.Base64.NO_WRAP);
        String h = (hint == null ? "" : hint.replace("\t", "").replace("\n", ""));
        String ru = (resolvedUid == null ? "" : resolvedUid.replace("\t", "").replace("\n", ""));
        String rt = (resolvedType > 0 ? String.valueOf(resolvedType) : "");
        // v2.26：chatType 与 notifId 都要带出去。
        // chatType 写死 1 会让群聊通知被当作私聊发；notifId 用于查 NotifIntentStore
        // 里的 key_peerId，是备注名/重名/新会话场景下最可靠的标识。
        int ctOut = (resolvedType == 1 || resolvedType == 2) ? resolvedType
                : ((chatTypeHint == 1 || chatTypeHint == 2) ? chatTypeHint : 1);
        String req = "REQ\t" + ctOut + "\t" + c + "\t" + b64 + "\t" + h + "\t"
                + ru + "\t" + rt + "\t" + notifId + "\n";

        if (!alive()) {
            Log.i(TAG, "qqsend: QQ kernel not alive, requesting unfreeze");
            wakeQq();
            waitAlive(6000);
        }

        String line = rootTalk(req, 10, 8);
        Log.i(TAG, "qqsend: chatType=1 peerLen=" + c.length() + " resp=" + line);
        if (line != null && line.startsWith("OK")) return true;

        // 受控重试：一次解冻 + 一次重发，且同一个 QQ 进程内 30s 内不重复解冻，
        // 避免频繁写 wake_qq 造成 Wtlogin / MSF 心跳反复闪断。
        if (!wakeAllowed()) {
            Log.i(TAG, "qqsend: wake suppressed by cooldown");
            return false;
        }
        Log.i(TAG, "qqsend: chatType=1 failed, wake once and retry");
        wakeQq();
        waitAlive(4000);
        line = rootTalk(req, 10, 8);
        Log.i(TAG, "qqsend: retry resp=" + line);
        if (line != null && line.startsWith("OK")) return true;

        Log.w(TAG, "qqsend: failed after retry");
        return false;
    }

    /** 上次解冻时间：解冻是重操作，30s 内不重复触发。 */
    private static volatile long sLastWakeAt;

    private static final long WAKE_COOLDOWN_MS = 30_000L;

    private static synchronized boolean wakeAllowed() {
        long now = System.currentTimeMillis();
        if (now - sLastWakeAt < WAKE_COOLDOWN_MS) return false;
        sLastWakeAt = now;
        return true;
    }

    /** 等 QQ 内核恢复响应（每 400ms 探活，最多 maxMs）。 */
    private static void waitAlive(long maxMs) {
        long deadline = System.currentTimeMillis() + maxMs;
        while (System.currentTimeMillis() < deadline) {
            if (alive()) {
                Log.i(TAG, "qqsend: QQ kernel alive after wake");
                return;
            }
            sleep(400);
        }
        Log.w(TAG, "qqsend: waitAlive timeout");
    }

    /** 写触发文件，root 看门狗会解冻 QQ 的 cgroup。 */
    private static void wakeQq() {
        try {
            java.io.File f = new java.io.File(WAKE_FILE);
            java.io.File dir = f.getParentFile();
            if (dir != null && !dir.exists()) dir.mkdirs();
            if (f.exists()) f.delete();
            if (f.createNewFile()) {
                Log.i(TAG, "qqsend: wake flag written");
            } else {
                Log.w(TAG, "qqsend: wake flag create failed");
            }
        } catch (Throwable t) {
            Log.w(TAG, "qqsend: wakeQq fail " + t);
        }
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (Throwable ignored) {}
    }

    static String[] resolveTop(String name, long postedAt) {
        return resolveTop(name, postedAt, null);
    }

    static String[] resolveTop(String name, long postedAt, String text) {
        return resolveTop(name, postedAt, text, 0);
    }

    static String[] resolveTop(String name, long postedAt, String text, int notifId) {
        if (name == null || name.trim().isEmpty()) return null;
        // 解析会话不再自动解冻 QQ：TOP 只是查询，为它唤醒 QQ 会制造额外的心跳闪断。
        // 需要解冻时由发送路径（send）显式触发一次受控 wake。
        if (!alive()) {
            Log.i(TAG, "qqsend: TOP skipped, QQ kernel not responding (no wake for query)");
            return null;
        }
        String clean = name.trim().replace("\t", "").replace("\n", "");
        String b64 = "";
        if (text != null && !text.isEmpty()) {
            b64 = android.util.Base64.encodeToString(
                    text.getBytes(StandardCharsets.UTF_8), android.util.Base64.NO_WRAP);
        }
        String req = "TOP\t" + clean + "\t" + postedAt + "\t" + b64 + "\t" + notifId + "\n";
        String line = rootTalk(req, 12, 10);
        Log.i(TAG, "qqsend: TOP postedAt=" + postedAt + " textLen=" + (text == null ? 0 : text.length())
                + " resp=" + line);
        if (line == null || !line.startsWith("OK\t")) return null;
        String[] p = line.split("\t", -1);
        if (p.length >= 3) {
            String conf = p.length >= 6 ? p[5] : "1";
            return new String[]{p[1], p[2], conf};
        }
        return null;
    }

    /** 探活：QQ 进程内的服务是否在线（经 root nc 回环，带 AUTH）。 */
    static boolean alive() {
        String line = rootTalk("PING\n", 4, 2);
        return line != null && line.startsWith("OK");
    }

    /**
     * 用 root 子进程（su + nc）与 QQ 内核做一次一问一答：
     * 自动附带 AUTH token 并读取 QQ 实际监听端口。
     */
    private static String rootTalk(String request, int timeoutSec, int ncWaitSec) {
        Process p = null;
        try {
            String token = token();
            if (token == null) {
                Log.w(TAG, "qqsend: rootTalk no token");
                return null;
            }
            String payload = "AUTH\t" + token + "\n" + request;
            String b64 = android.util.Base64.encodeToString(
                    payload.getBytes(StandardCharsets.UTF_8), android.util.Base64.NO_WRAP);
            int port = ChannelAuth.readQqPort();
            String cmd = "printf '%s' '" + b64 + "' | base64 -d | timeout " + timeoutSec
                    + " nc -w " + ncWaitSec + " 127.0.0.1 " + port;
            // -M：root 子进程切到全局 mount namespace（KernelSU/Magisk 均支持）；
            // 普通 su -c 留在 app 私有 mount ns，读写 QQ/systemui 私有目录可能命中副本。
            p = new ProcessBuilder("/system/bin/su", "-M", "-c", cmd)
                    .redirectErrorStream(true).start();
            BufferedReader r = new BufferedReader(
                    new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8));
            String first = r.readLine();
            if (first == null) return null;
            first = first.trim();
            if (first.startsWith("OK\tauthed")) {
                String second = r.readLine();
                return second == null ? null : second.trim();
            }
            return first;
        } catch (Throwable e) {
            Log.w(TAG, "qqsend: rootTalk fail " + e.getClass().getSimpleName() + " " + e.getMessage());
            return null;
        } finally {
            if (p != null) try { p.destroy(); } catch (Throwable ignored) {}
        }
    }
}
