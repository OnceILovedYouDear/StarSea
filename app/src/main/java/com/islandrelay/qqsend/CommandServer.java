package com.islandrelay.qqsend;

import com.islandrelay.BuildConfig;
import com.islandrelay.Secure;

import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 本地 TCP 回环服务器 —— 岛中继 / SystemUI 补丁 → QQ 内核的通道。
 *
 * 安全（v2.13 加固）：
 *   1. 每条连接第一行必须为 AUTH\t<token>，token 由 app 进程生成、经 root 写入
 *      QQ 私有目录（/data/user/0/com.tencent.mobileqq/files/.islandrelay_token，
 *      仅 QQ uid 可读）。不匹配立即断开。
 *   2. 监听端口写入 QQ 私有目录 .islandrelay_port，客户端优先读该文件；
 *      accept 后校验对端是否为本机回环（InetAddress.isLoopbackAddress）。
 *   3. 端口被占用时顺延 47722~47724 并更新 .islandrelay_port。
 *   4. 生产包（!BuildConfig.DEBUG）只保留功能性命令 PING / TOP / REQ，
 *      所有探针/自省命令（SVC/KERNEL/RECENT/FRIENDS/PISTORE/TRYP/...）仅在 debug 包可用。
 *   5. 鉴权阶段 SO_TIMEOUT=2s，认证后每行 5s；连接处理用有界线程池（4 线程 + 8 队列），
 *      队列满直接关闭 Socket，防本机普通应用空连接耗尽线程。
 */
public final class CommandServer {

    private static final String TAG = com.islandrelay.BuildConfig.DEBUG ? "IslandQQSend" : "System";

    /** 首选端口。 */
    static final int PREFERRED_PORT = 47721;
    /** 端口被占用时的顺延候选。 */
    private static final int[] FALLBACK_PORTS = {47722, 47723, 47724};

    /**
     * v2.24：文件保留在 QQ 私有 filesDir（SELinux 不允许 untrusted_app 读 /data/local/tmp，
     * 实测 shell_data_file 域被拒），但改成随机文件名 + 由 EnvSpoof 对 QQ 的 Java 文件枚举
     * 与路径探测做定向隐藏，降低被常规扫描发现的机会。
     */
    static final String FILE_DIR = "/data/user/0/com.tencent.mobileqq/files";
    static final String TOKEN_FILE = FILE_DIR + "/.ilr_t";
    static final String PORT_FILE = FILE_DIR + "/.ilr_p";

    /** 目录与文件的期望属主（QQ uid）与最大允许权限位。 */
    private static final int TOKEN_MAX_SIZE = 256;

    private static final int AUTH_TIMEOUT_MS = 2000;
    private static final int SESSION_TIMEOUT_MS = 5000;

    private static final AtomicBoolean sStarted = new AtomicBoolean(false);
    private static volatile ServerSocket sServer;
    private static volatile int sPort = PREFERRED_PORT;

    /** 有界线程池：4 线程 + 8 队列；拒绝时直接关闭连接。 */
    private static final ThreadPoolExecutor sPool = new ThreadPoolExecutor(
            4, 4, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(8),
            r -> {
                Thread t = new Thread(r);
                t.setDaemon(true);
                return t;
            },
            new ThreadPoolExecutor.AbortPolicy());

    private CommandServer() {}

    public static void start() {
        if (!sStarted.compareAndSet(false, true)) return;
        Thread t = new Thread(CommandServer::loop);
        t.setDaemon(true);
        t.start();
    }

    private static String loadToken() {
        return readTokenFromFile();
    }

    /**
     * 读取通道 token。
     *
     * 注意：EnvSpoof 会把本模块的通道文件对 QQ 业务代码隐藏（含 File.exists/canRead/
     * listFiles 的返回值），这层隐藏对本模块自己的读取同样生效。因此这里不能依赖
     * File 的存在性判断，直接走 FileInputStream；失败再退回 root 直读兜底。
     */
    private static String readTokenFromFile() {
        try (FileInputStream in = new FileInputStream(TOKEN_FILE)) {
            byte[] buf = new byte[TOKEN_MAX_SIZE];
            int n = in.read(buf);
            if (n <= 0) return null;
            return new String(buf, 0, n, StandardCharsets.UTF_8).trim();
        } catch (Throwable t) {
            return null;
        }
    }

    private static void writePortFile(int port) {
        try {
            File f = new File(PORT_FILE);
            if (f.getParentFile() != null) f.getParentFile().mkdirs();
            File tmp = new File(PORT_FILE + ".tmp");
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(tmp)) {
                out.write(String.valueOf(port).getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
            if (!tmp.renameTo(f)) {
                java.nio.file.Files.move(tmp.toPath(), f.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Throwable t) {
            Log.w(TAG, "writePortFile fail: " + t);
        }
    }

    private static ServerSocket bindWithFallback() {
        int[] ports = new int[FALLBACK_PORTS.length + 1];
        ports[0] = PREFERRED_PORT;
        System.arraycopy(FALLBACK_PORTS, 0, ports, 1, FALLBACK_PORTS.length);
        for (int port : ports) {
            try {
                ServerSocket ss = new ServerSocket(port, 4, InetAddress.getByName("127.0.0.1"));
                sPort = port;
                writePortFile(port);
                Log.i(TAG, "listening 127.0.0.1:" + port + " (auth=on debug=" + BuildConfig.DEBUG + ")");
                return ss;
            } catch (Throwable t) {
                Log.w(TAG, "bind port " + port + " fail: " + t);
            }
        }
        return null;
    }

    private static void loop() {
        try {
            ServerSocket ss = bindWithFallback();
            if (ss == null) {
                Log.e(TAG, "server loop fail: no port available");
                sStarted.set(false);
                return;
            }
            sServer = ss;
            while (true) {
                Socket s;
                try {
                    s = ss.accept();
                } catch (Throwable t) {
                    Log.w(TAG, "accept fail: " + t);
                    continue;
                }
                if (s.getInetAddress() != null && !s.getInetAddress().isLoopbackAddress()) {
                    try { s.close(); } catch (Throwable ignored) {}
                    Log.w(TAG, "reject non-loopback peer: " + s.getInetAddress());
                    continue;
                }
                try {
                    sPool.execute(() -> handle(s));
                } catch (Throwable reject) {
                    // 连接数超限：直接关闭，避免耗尽线程/内存
                    try { s.close(); } catch (Throwable ignored) {}
                    Log.w(TAG, "reject conn: pool saturated");
                }
            }
        } catch (Throwable t) {
            Log.e(TAG, "server loop fail: " + t);
            sStarted.set(false);
        }
    }

    private static void handle(Socket s) {
        try (Socket sock = s) {
            sock.setSoTimeout(AUTH_TIMEOUT_MS);
            BufferedReader in = new BufferedReader(
                    new InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8));
            OutputStream rawOut = sock.getOutputStream();
            PrintWriter out = new PrintWriter(
                    new java.io.OutputStreamWriter(rawOut, StandardCharsets.UTF_8), true);

            // 第一行必须认证；未认证连接不执行任何命令。
            String authLine = in.readLine();
            if (authLine == null) return;
            String expected = loadToken();
            if (expected == null || expected.isEmpty()) {
                out.println("ERR\tno-token-configured");
                Log.w(TAG, "reject conn: server token not configured");
                return;
            }
            boolean authed = false;
            if (authLine.startsWith("AUTH\t")) {
                String provided = authLine.substring("AUTH\t".length()).trim();
                authed = Secure.equals(expected, provided);
            }
            if (!authed) {
                out.println("ERR\tunauthorized");
                Log.w(TAG, "reject unauthorized conn");
                return;
            }
            out.println("OK\tauthed");
            sock.setSoTimeout(SESSION_TIMEOUT_MS);

            String line;
            while ((line = in.readLine()) != null) {
                if (line.isEmpty()) continue;
                String resp;
                try {
                    resp = dispatch(line);
                } catch (Throwable t) {
                    Log.w(TAG, "dispatch fail: " + t);
                    resp = "ERR\t" + t.getClass().getSimpleName();
                }
                out.println(resp);
            }
        } catch (Throwable t) {
            Log.d(TAG, "conn closed: " + t.getClass().getSimpleName());
        }
    }

    /** 解析一行命令并执行（仅在 AUTH 通过后）。 */
    private static String dispatch(String line) {
        String[] f = line.split("\t", -1);
        if (f.length < 1 || f[0].isEmpty()) return "ERR\tbad-format";

        String op = f[0];
        if ("PING".equals(op)) return "OK\tpong";
        if ("REQ".equals(op)) return handleReq(f);
        if ("TOP".equals(op)) return handleTop(f);
        // debug 包才有 DebugOps（src/debug），生产包 BuildConfig.DEBUG=false 直接拒绝。
        if (BuildConfig.DEBUG) return dispatchDebug(op, f);
        return "ERR\tunknown-op";
    }

    /**
     * 调试/自省命令：实现类 DebugOps 只在 debug 源集（src/debug），release 包不存在。
     * 用反射调用，避免 main 源集在 assembleRelease 时对 debug-only 类产生编译依赖。
     */
    private static String dispatchDebug(String op, String[] f) {
        try {
            Class<?> c = Class.forName("com.islandrelay.qqsend.DebugOps");
            java.lang.reflect.Method m = c.getDeclaredMethod("dispatch", String.class, String[].class);
            m.setAccessible(true);
            Object r = m.invoke(null, op, f);
            return r == null ? "ERR\tunknown-op" : String.valueOf(r);
        } catch (Throwable t) {
            Log.w(TAG, "debug op unavailable: " + op + " " + t);
            return "ERR\tdebug-unavailable";
        }
    }

    /** TOP：按会话名 + postedAt/正文/notifId 精确解析最近会话。 */
    private static String handleTop(String[] f) {
        if (f.length < 2) return "ERR\tneed-name";
        long postedAt = 0;
        if (f.length >= 3) {
            try { postedAt = Long.parseLong(f[2]); } catch (Throwable ignored) {}
        }
        String text = null;
        if (f.length >= 4 && !f[3].isEmpty()) {
            try {
                text = new String(android.util.Base64.decode(f[3], android.util.Base64.NO_WRAP),
                        StandardCharsets.UTF_8);
            } catch (Throwable ignored) {}
        }
        int notifId = 0;
        if (f.length >= 5 && !f[4].isEmpty()) {
            try { notifId = Integer.parseInt(f[4]); } catch (Throwable ignored) {}
        }
        RecentProbe.TopResult r = RecentProbe.findTopEx(f[1], postedAt, text, notifId);
        if (r == null || r.entry == null) return "ERR\tno-match";
        RecentProbe.Entry e = r.entry;
        String uid = (e.peerUid != null && !e.peerUid.isEmpty()) ? e.peerUid : e.contactId;
        Log.i(TAG, "TOP nameLen=" + (f[1] == null ? 0 : f[1].length())
                + " postedAt=" + postedAt + " textLen=" + (text == null ? 0 : text.length())
                + " -> chatType=" + e.chatType + " confident=" + r.confident);
        return "OK\t" + e.chatType + "\t" + uid + "\t" + (e.contactId == null ? "" : e.contactId)
                + "\t" + e.lastTime + "\t" + (r.confident ? "1" : "0");
    }

    /** REQ：发送消息（生产/调试均保留）。 */
    private static String handleReq(String[] f) {
        if (f.length < 4) return "ERR\tbad-args";
        int chatType;
        try {
            chatType = Integer.parseInt(f[1]);
        } catch (Throwable t) {
            return "ERR\tbad-chattype";
        }
        String peer = f[2];
        String text;
        try {
            text = new String(android.util.Base64.decode(f[3], android.util.Base64.NO_WRAP),
                    StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return "ERR\tbad-b64";
        }
        String hint = f.length >= 5 ? f[4] : null;
        String resolvedUid = f.length >= 6 ? f[5] : null;
        String resolvedType = f.length >= 7 ? f[6] : null;
        // v2.26：可选 notifId（第 8 字段），用于查 NotifIntentStore 里的 key_peerId。
        int notifId = 0;
        if (f.length >= 8 && !f[7].isEmpty()) {
            try { notifId = Integer.parseInt(f[7]); } catch (Throwable ignored) {}
        }
        if (peer.isEmpty()) return "ERR\tempty-peer";
        if (text.isEmpty()) return "ERR\tempty-text";

        long msgId;
        if (resolvedUid != null && !resolvedUid.isEmpty()) {
            int ct = chatType;
            if (resolvedType != null && !resolvedType.isEmpty()) {
                try { ct = Integer.parseInt(resolvedType); } catch (Throwable ignored) {}
            }
            msgId = Sender.sendDirect(ct, resolvedUid, text);
            Log.i(TAG, "REQ direct chatType=" + ct + " textLen=" + text.length());
        } else {
            msgId = Sender.send(chatType, peer, text, hint, chatType, notifId);
            Log.i(TAG, "REQ name chatType=" + chatType + " textLen=" + text.length()
                    + " notifId=" + notifId);
        }
        if (msgId <= 0) return "ERR\tsend-failed";
        return "OK\t" + msgId;
    }

    /** 多行结果压成单行返回（\n → \\n），客户端按需还原。 */
    private static String oneLine(String s) {
        if (s == null) return "OK\t";
        return "OK\t" + s.replace("\r", "").replace("\n", "\\n");
    }

    static int listeningPort() {
        return sPort;
    }

    static void stop() {
        try {
            if (sServer != null) sServer.close();
        } catch (Throwable ignored) {
        }
    }
}
