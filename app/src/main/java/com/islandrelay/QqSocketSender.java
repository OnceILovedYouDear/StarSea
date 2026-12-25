package com.islandrelay;

import android.content.Context;
import android.util.Log;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 岛上回复 → QQ 内核直发（纯 root 通道，应用本身不申请 INTERNET 权限、不直接联网）。
 *
 * 链路：
 *   岛上输入框 → IslandContent.onSubmit → ReplySender
 *     → QqSocketSender.send(会话名, 文字)
 *     → root shell: AUTH\t<token>\n<请求> | base64 -d | nc 127.0.0.1 <QQ 实际监听端口>
 *     → QQ 进程内 CommandServer（先验 token，再执行）→ IKernelMsgService.sendMsg(...)
 *
 * 安全（v2.9 加固，v2.31 补齐超时保护与 UNKNOWN 防重）：
 *   - 每条连接先发 AUTH\t<token>，token 来自本应用私有存储（由 root 同步到 QQ 私有目录）。
 *   - 目标端口从 QQ 私有目录 .ilr_p 读取（防 47721 被抢占）。
 *   - 应用进程本身无 INTERNET 权限，所有回环连接由 root（su）子进程发起，并加 Java 侧强制超时。
 *   - 收到 "UNKNOWN..." 或写出请求后读超时，直接返回 false 绝不二次解冻重发。
 */
final class QqSocketSender {

    private static final String TAG = com.islandrelay.BuildConfig.DEBUG ? "IslandRelay" : "System";

    /** 默认端口（实际端口读 QQ 私有目录 .ilr_p，防端口被抢占）。 */
    static final int PORT = 47721;

    private static volatile String sToken;
    /** root 看门狗监听的解冻触发文件（优先由 Context.getFilesDir 初始化，兼容多用户）。 */
    private static volatile File sWakeFile;

    private QqSocketSender() {}

    /** 应用进程初始化：同步缓存 token 与 wake 文件路径（不发 su），再后台把 token/端口同步到 QQ 与 systemui。 */
    static void init(Context ctx) {
        if (ctx != null && sWakeFile == null) {
            try {
                File dir = ctx.getApplicationContext().getFilesDir();
                if (dir != null) sWakeFile = new File(dir, "wake_qq");
            } catch (Throwable ignored) {}
        }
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

    private static File wakeFile() {
        File cached = sWakeFile;
        if (cached != null) return cached;
        return new File(ChannelAuth.appFilesDir(), "wake_qq");
    }

    /** 清洗协议字段：去除 TAB / LF / CR，防止单行制表符协议注入。 */
    static String cleanField(String s) {
        if (s == null) return "";
        return s.replace("\t", "").replace("\n", "").replace("\r", "").trim();
    }

    /** 确定外发 chatType：仅明确为 1（私聊）或 2（群聊）时透传，未知时传 0（绝不硬编码 1）。 */
    static int resolveChatTypeOut(int resolvedType, int chatTypeHint) {
        if (resolvedType == 1 || resolvedType == 2) return resolvedType;
        if (chatTypeHint == 1 || chatTypeHint == 2) return chatTypeHint;
        return 0;
    }

    /** 是否为「结果未知」响应：包括对端回传 UNKNOWN 与本地写出后读超时。 */
    static boolean isUnknownOutcome(String line) {
        return line != null && line.startsWith(ReplyKeys.STATUS_UNKNOWN);
    }

    /**
     * 对单次 rootTalk 结果进行归类（纯静态方法，便于单元测试）：
     *   - Java 侧 waitFor 超时 → UNKNOWN\tjava-timeout
     *   - 已通过 AUTH 且读到第二行 → 返回第二行（OK / UNKNOWN / ERR）
     *   - 已通过 AUTH 但未读到第二行（读超时或 EOF）→ UNKNOWN\tread-eof
     *   - 首行非空且非 OK\tauthed → 返回首行
     *   - shell timeout 返回 124 或耗时达到 nc -w 读超时窗口 → UNKNOWN\ttimeout
     *   - 其他快速空返回（例如 127.0.0.1 立即 connection refused）→ null
     */
    static String classifyTalkOutcome(boolean exited, int exitCode, boolean authed,
                                      String first, String second, long elapsedMs, int ncWaitSec) {
        if (!exited) {
            return ReplyKeys.STATUS_UNKNOWN + "\tjava-timeout";
        }
        if (authed) {
            if (second != null && !second.isEmpty()) return second;
            return ReplyKeys.STATUS_UNKNOWN + "\tread-eof";
        }
        if (first != null && !first.isEmpty()) {
            return first;
        }
        if (exitCode == 124) {
            return ReplyKeys.STATUS_UNKNOWN + "\ttimeout";
        }
        if (ncWaitSec > 0 && elapsedMs >= Math.max(1000L, (ncWaitSec - 1L) * 1000L)) {
            return ReplyKeys.STATUS_UNKNOWN + "\tread-timeout";
        }
        return null;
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
        String c = cleanField(conv);
        if (c.isEmpty()) {
            Log.w(TAG, "qqsend: empty conv");
            return false;
        }
        if (text == null || text.trim().isEmpty()) {
            Log.w(TAG, "qqsend: empty text");
            return false;
        }

        String t = text.trim();
        String b64 = android.util.Base64.encodeToString(
                t.getBytes(StandardCharsets.UTF_8), android.util.Base64.NO_WRAP);
        String h = cleanField(hint);
        String ru = cleanField(resolvedUid);
        String rt = (resolvedType > 0 ? String.valueOf(resolvedType) : "");
        // 未知 chatType 透传 0，由 QQ 侧按 NotifIntentStore / RecentProbe 决定，不再强行写死 1。
        int ctOut = resolveChatTypeOut(resolvedType, chatTypeHint);
        String req = "REQ\t" + ctOut + "\t" + c + "\t" + b64 + "\t" + h + "\t"
                + ru + "\t" + rt + "\t" + notifId + "\n";

        if (!alive()) {
            if (wakeAllowed()) {
                Log.i(TAG, "qqsend: QQ kernel not alive, requesting unfreeze");
                wakeQq();
                waitAlive(6000);
            } else {
                Log.i(TAG, "qqsend: QQ kernel not alive, initial wake suppressed by cooldown");
            }
        }

        String line = rootTalk(req, 10, 8);
        Log.i(TAG, "qqsend: chatType=" + ctOut + " peerLen=" + c.length() + " resp=" + line);
        if (line != null && line.startsWith("OK")) return true;

        // 收到 UNKNOWN（如内核回调 3s 超时未知）或写出请求后读超时：结果未知，绝不二次解冻重发！
        if (isUnknownOutcome(line)) {
            Log.w(TAG, "qqsend: outcome unknown (" + line + "), refuse retry to avoid duplicate");
            return false;
        }

        // 受控重试：仅对明确失败且满足 30s 冷却时执行一次解冻 + 重发，
        // 避免频繁写 wake_qq 造成 Wtlogin / MSF 心跳反复闪断。
        if (!wakeAllowed()) {
            Log.i(TAG, "qqsend: wake suppressed by cooldown");
            return false;
        }
        Log.i(TAG, "qqsend: chatType=" + ctOut + " failed, wake once and retry");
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
            File f = wakeFile();
            File dir = f.getParentFile();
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
        String clean = cleanField(name);
        if (clean.isEmpty()) return null;
        // 解析会话不再自动解冻 QQ：TOP 只是查询，为它唤醒 QQ 会制造额外的心跳闪断。
        // 需要解冻时由发送路径（send）显式触发一次受控 wake。
        if (!alive()) {
            Log.i(TAG, "qqsend: TOP skipped, QQ kernel not responding (no wake for query)");
            return null;
        }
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
     * 自动附带 AUTH token 并读取 QQ 实际监听端口；带 Java 侧严格超时保护 + 独立读线程 + 流关闭。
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
            long startNs = System.nanoTime();
            // -M：root 子进程切到全局 mount namespace（KernelSU/Magisk 均支持）；
            // 不合并 stderr，避免 su/nc 告警污染协议首行解析。
            p = new ProcessBuilder("/system/bin/su", "-M", "-c", cmd).start();
            final Process fp = p;
            final AtomicReference<String> firstRef = new AtomicReference<>();
            final AtomicReference<String> secondRef = new AtomicReference<>();
            final AtomicBoolean authedRef = new AtomicBoolean(false);

            Thread reader = new Thread(() -> {
                try (BufferedReader r = new BufferedReader(
                        new InputStreamReader(fp.getInputStream(), StandardCharsets.UTF_8))) {
                    String first = r.readLine();
                    if (first != null) {
                        first = first.trim();
                        firstRef.set(first);
                        if (first.startsWith("OK\tauthed")) {
                            authedRef.set(true);
                            String second = r.readLine();
                            if (second != null) secondRef.set(second.trim());
                        }
                    }
                } catch (Throwable ignored) {}
            });
            reader.setDaemon(true);
            reader.start();

            Thread errDrainer = new Thread(() -> {
                try (InputStream err = fp.getErrorStream()) {
                    byte[] buf = new byte[256];
                    while (err.read(buf) != -1) { /* drain stderr */ }
                } catch (Throwable ignored) {}
            });
            errDrainer.setDaemon(true);
            errDrainer.start();

            long waitSec = Math.max(1L, timeoutSec + 2L);
            boolean exited = p.waitFor(waitSec, TimeUnit.SECONDS);
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs);
            int exitCode = -1;
            if (!exited) {
                p.destroyForcibly();
                closeQuietly(p.getInputStream());
                closeQuietly(p.getErrorStream());
                closeQuietly(p.getOutputStream());
                Log.w(TAG, "qqsend: rootTalk java waitFor timeout (" + waitSec + "s), killed");
            } else {
                exitCode = p.exitValue();
            }
            reader.join(500);
            errDrainer.join(200);

            return classifyTalkOutcome(exited, exitCode, authedRef.get(),
                    firstRef.get(), secondRef.get(), elapsedMs, ncWaitSec);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            if (p != null) try { p.destroyForcibly(); } catch (Throwable ignored) {}
            Log.w(TAG, "qqsend: rootTalk interrupted");
            return ReplyKeys.STATUS_UNKNOWN + "\tinterrupted";
        } catch (Throwable e) {
            Log.w(TAG, "qqsend: rootTalk fail " + e.getClass().getSimpleName() + " " + e.getMessage());
            return null;
        } finally {
            if (p != null) {
                closeQuietly(p.getOutputStream());
                closeQuietly(p.getInputStream());
                closeQuietly(p.getErrorStream());
                try {
                    if (p.isAlive()) p.destroyForcibly();
                    else p.destroy();
                } catch (Throwable ignored) {}
            }
        }
    }

    private static void closeQuietly(Closeable c) {
        if (c == null) return;
        try { c.close(); } catch (Throwable ignored) {}
    }
}
