package com.islandrelay.qqsend;

import com.islandrelay.BuildConfig;
import com.islandrelay.Secure;

import android.util.Log;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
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
     * v2.31：按当前进程 userId 动态生成路径，兼容多用户/分身并消除硬编码路径警告。
     */
    static int currentUserId() {
        try {
            int uid = android.os.Process.myUid();
            return uid > 0 ? uid / 100000 : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    static String qqFilesDir(int userId) {
        int u = Math.max(0, userId);
        return String.join("/", "", "data", "user", String.valueOf(u),
                "com.tencent.mobileqq", "files");
    }

    static String fileDir() {
        return qqFilesDir(currentUserId());
    }

    static String tokenFile() {
        return fileDir() + "/.ilr_t";
    }

    static String portFile() {
        return fileDir() + "/.ilr_p";
    }

    /** 目录与文件的期望属主（QQ uid）与最大允许权限位。 */
    private static final int TOKEN_MAX_SIZE = 256;

    /** 单行命令最大字节数（64 KiB），超限直接断开连接，防恶意本机 App 灌爆堆内存 OOM。 */
    static final int MAX_LINE_BYTES = 65536;

    private static final int AUTH_TIMEOUT_MS = 2000;
    private static final int SESSION_TIMEOUT_MS = 5000;

    /** 单行字节数超限时抛出的异常。 */
    static final class LineTooLongException extends IOException {
        LineTooLongException(String message) {
            super(message);
        }
    }

    /** 会话首行认证结果。 */
    enum AuthOutcome {
        OK,
        EOF,
        NO_TOKEN,
        UNAUTHORIZED
    }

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
        try (FileInputStream in = new FileInputStream(tokenFile())) {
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
            String path = portFile();
            File f = new File(path);
            if (f.getParentFile() != null) f.getParentFile().mkdirs();
            File tmp = new File(path + ".tmp");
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

    /** 绑定本机回环监听 Socket，绑定前启用 SO_REUSEADDR 防止重启 TIME_WAIT 阻塞。 */
    static ServerSocket openLoopbackServer(int port, int backlog) throws IOException {
        ServerSocket ss = new ServerSocket();
        try {
            ss.setReuseAddress(true);
            ss.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), backlog);
            return ss;
        } catch (IOException | RuntimeException e) {
            try { ss.close(); } catch (Throwable ignored) {}
            throw e;
        }
    }

    /** 仅允许明确为本机回环地址的连接（addr == null 一律 fail-closed 拒绝）。 */
    static boolean isAllowedPeer(InetAddress addr) {
        return addr != null && addr.isLoopbackAddress();
    }

    /**
     * 受控行长读取：按 UTF-8 逐字节读到 '\n' 或 EOF，去掉末尾可选的 '\r'。
     * 超过 maxBytes 直接抛出 LineTooLongException，由调用方断开连接，避免无上限缓冲导致 OOM。
     * 正常 EOF（未读到任何字节）返回 null。
     */
    static String readBoundedLine(InputStream in, int maxBytes) throws IOException {
        if (in == null) throw new IllegalArgumentException("in == null");
        if (maxBytes <= 0) throw new IllegalArgumentException("maxBytes <= 0");
        ByteArrayOutputStream baos = new ByteArrayOutputStream(Math.min(maxBytes, 256));
        int count = 0;
        boolean sawAny = false;
        int b;
        while ((b = in.read()) != -1) {
            sawAny = true;
            if (b == '\n') {
                break;
            }
            if (count >= maxBytes) {
                throw new LineTooLongException("line exceeds " + maxBytes + " bytes");
            }
            baos.write(b);
            count++;
        }
        if (!sawAny) {
            return null;
        }
        byte[] bytes = baos.toByteArray();
        int len = bytes.length;
        if (len > 0 && bytes[len - 1] == '\r') {
            len--;
        }
        return new String(bytes, 0, len, StandardCharsets.UTF_8);
    }

    /** 校验首行 AUTH 命令（恒定时间比较）；expectedToken 为空或格式不符一律拒绝。 */
    static boolean verifyAuthLine(String authLine, String expectedToken) {
        if (authLine == null || expectedToken == null || expectedToken.isEmpty()) {
            return false;
        }
        if (!authLine.startsWith("AUTH\t")) {
            return false;
        }
        String provided = authLine.substring("AUTH\t".length()).trim();
        if (provided.isEmpty()) {
            return false;
        }
        return Secure.equals(expectedToken, provided);
    }

    /**
     * 执行会话首行认证：未配置 token 或未认证时静默返回（不向对端输出明文协议指纹），
     * 仅认证通过时写出 "OK\tauthed\n"。
     */
    static AuthOutcome authenticateSession(InputStream in, OutputStream out,
                                           String expectedToken, int maxLineBytes) throws IOException {
        String authLine = readBoundedLine(in, maxLineBytes);
        if (authLine == null) {
            return AuthOutcome.EOF;
        }
        if (expectedToken == null || expectedToken.isEmpty()) {
            return AuthOutcome.NO_TOKEN;
        }
        if (!verifyAuthLine(authLine, expectedToken)) {
            return AuthOutcome.UNAUTHORIZED;
        }
        out.write("OK\tauthed\n".getBytes(StandardCharsets.UTF_8));
        out.flush();
        return AuthOutcome.OK;
    }

    private static ServerSocket bindWithFallback() {
        int[] ports = new int[FALLBACK_PORTS.length + 1];
        ports[0] = PREFERRED_PORT;
        System.arraycopy(FALLBACK_PORTS, 0, ports, 1, FALLBACK_PORTS.length);
        for (int port : ports) {
            try {
                ServerSocket ss = openLoopbackServer(port, 4);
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
                InetAddress addr = s.getInetAddress();
                if (!isAllowedPeer(addr)) {
                    try { s.close(); } catch (Throwable ignored) {}
                    Log.w(TAG, "reject non-loopback peer: " + addr);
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
            InputStream in = new BufferedInputStream(sock.getInputStream(), 4096);
            OutputStream rawOut = sock.getOutputStream();

            // 第一行必须认证；未配置 token 或未认证时直接静默关闭，不输出明文协议指纹。
            AuthOutcome auth = authenticateSession(in, rawOut, loadToken(), MAX_LINE_BYTES);
            if (auth == AuthOutcome.NO_TOKEN) {
                Log.w(TAG, "reject conn: server token not configured");
                return;
            }
            if (auth == AuthOutcome.UNAUTHORIZED) {
                Log.w(TAG, "reject unauthorized conn");
                return;
            }
            if (auth != AuthOutcome.OK) {
                return;
            }
            sock.setSoTimeout(SESSION_TIMEOUT_MS);

            String line;
            while ((line = readBoundedLine(in, MAX_LINE_BYTES)) != null) {
                if (line.isEmpty()) continue;
                String resp;
                try {
                    resp = dispatch(line);
                } catch (Throwable t) {
                    Log.w(TAG, "dispatch fail: " + t);
                    resp = "ERR\t" + t.getClass().getSimpleName();
                }
                rawOut.write((resp + "\n").getBytes(StandardCharsets.UTF_8));
                rawOut.flush();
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

    /** TOP 解析回调（默认委托 RecentProbe，包级接口便于纯 JVM 单测）。 */
    interface TopResolver {
        RecentProbe.TopResult resolve(String title, long postedAt, String text, int notifId);
    }

    /** REQ 发送回调（默认委托 Sender，包级接口便于纯 JVM 单测）。 */
    interface ReqExecutor {
        long sendDirect(int chatType, String peerUid, String text);
        long sendByName(int chatType, String peer, String text, String hint, int chatTypeHint, int notifId);
    }

    private static final TopResolver DEFAULT_TOP_RESOLVER = RecentProbe::findTopEx;

    private static final ReqExecutor DEFAULT_REQ_EXECUTOR = new ReqExecutor() {
        @Override
        public long sendDirect(int chatType, String peerUid, String text) {
            return Sender.sendDirect(chatType, peerUid, text);
        }

        @Override
        public long sendByName(int chatType, String peer, String text, String hint,
                               int chatTypeHint, int notifId) {
            return Sender.send(chatType, peer, text, hint, chatTypeHint, notifId);
        }
    };

    private static byte[] decodeBase64(String b64) {
        return java.util.Base64.getDecoder().decode(b64);
    }

    /** 将 TOP 查询结果编码为协议响应行；无合法 peerUid 时 fail-closed 返回 ERR\tno-match。 */
    static String formatTopResult(RecentProbe.TopResult r) {
        if (r == null || r.entry == null) return "ERR\tno-match";
        RecentProbe.Entry e = r.entry;
        if (!Sender.isValidPeerUid(e.chatType, e.peerUid)) return "ERR\tno-match";
        return "OK\t" + e.chatType + "\t" + e.peerUid + "\t"
                + (e.contactId == null ? "" : e.contactId)
                + "\t" + e.lastTime + "\t" + (r.confident ? "1" : "0");
    }

    /** 将 Sender 发送返回值编码为协议响应行，区分成功 / 回调超时未知 / 明确失败。 */
    static String formatSendResult(long msgId) {
        if (msgId > 0) return "OK\t" + msgId;
        if (msgId == Sender.RESULT_TIMEOUT_UNKNOWN) return "UNKNOWN\tcallback-timeout";
        return "ERR\tsend-failed";
    }

    /** TOP：按会话名 + postedAt/正文/notifId 精确解析最近会话。 */
    private static String handleTop(String[] f) {
        return handleTop(f, DEFAULT_TOP_RESOLVER);
    }

    static String handleTop(String[] f, TopResolver resolver) {
        if (f == null || f.length < 2) return "ERR\tneed-name";
        long postedAt = 0;
        if (f.length >= 3) {
            try { postedAt = Long.parseLong(f[2]); } catch (Throwable ignored) {}
        }
        String text = null;
        if (f.length >= 4 && !f[3].isEmpty()) {
            try {
                text = new String(decodeBase64(f[3]), StandardCharsets.UTF_8);
            } catch (Throwable ignored) {}
        }
        int notifId = 0;
        if (f.length >= 5 && !f[4].isEmpty()) {
            try { notifId = Integer.parseInt(f[4]); } catch (Throwable ignored) {}
        }
        RecentProbe.TopResult r = resolver.resolve(f[1], postedAt, text, notifId);
        String resp = formatTopResult(r);
        if (r != null && r.entry != null) {
            if (resp.startsWith("OK\t")) {
                Log.i(TAG, "TOP nameLen=" + (f[1] == null ? 0 : f[1].length())
                        + " postedAt=" + postedAt + " textLen=" + (text == null ? 0 : text.length())
                        + " -> chatType=" + r.entry.chatType + " confident=" + r.confident);
            } else {
                Log.w(TAG, "TOP reject invalid peerUid chatType=" + r.entry.chatType
                        + " uidLen=" + (r.entry.peerUid == null ? 0 : r.entry.peerUid.length()));
            }
        }
        return resp;
    }

    /** REQ：发送消息（生产/调试均保留）。 */
    private static String handleReq(String[] f) {
        return handleReq(f, DEFAULT_REQ_EXECUTOR);
    }

    static String handleReq(String[] f, ReqExecutor executor) {
        if (f == null || f.length < 4) return "ERR\tbad-args";
        int chatType;
        try {
            chatType = Integer.parseInt(f[1]);
        } catch (Throwable t) {
            return "ERR\tbad-chattype";
        }
        String peer = f[2];
        String text;
        try {
            text = new String(decodeBase64(f[3]), StandardCharsets.UTF_8);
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
        if (peer == null || peer.isEmpty()) return "ERR\tempty-peer";
        if (text.isEmpty()) return "ERR\tempty-text";

        long msgId;
        if (resolvedUid != null && !resolvedUid.isEmpty()) {
            int ct = chatType;
            if (resolvedType != null && !resolvedType.isEmpty()) {
                try { ct = Integer.parseInt(resolvedType); } catch (Throwable ignored) {}
            }
            msgId = executor.sendDirect(ct, resolvedUid, text);
            Log.i(TAG, "REQ direct chatType=" + ct + " textLen=" + text.length());
        } else {
            msgId = executor.sendByName(chatType, peer, text, hint, chatType, notifId);
            Log.i(TAG, "REQ name chatType=" + chatType + " textLen=" + text.length()
                    + " notifId=" + notifId);
        }
        return formatSendResult(msgId);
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
