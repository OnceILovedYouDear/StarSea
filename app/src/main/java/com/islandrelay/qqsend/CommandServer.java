package com.islandrelay.qqsend;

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
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 本地 TCP 回环服务器 —— 岛中继 / SystemUI 补丁 → QQ 内核的通道。
 *
 * 安全（v2.9 加固）：
 *   1. 每条连接第一行必须为 AUTH\t<token>，token 由 app 进程生成、经 root 写入
 *      QQ 私有目录（/data/user/0/com.tencent.mobileqq/files/.islandrelay_token，
 *      仅 QQ uid 可读）。不匹配立即断开，普通 App 无法读最近会话/拉好友/发消息。
 *   2. 监听端口写入 QQ 私有目录 .islandrelay_port，客户端优先读该文件；
 *      且 accept 后校验对端是否为本机回环（InetAddress.isLoopbackAddress）。
 *   3. 端口被占用时不再静默失败：尝试下一个高位端口并更新 .islandrelay_port，
 *      客户端读端口后重连，降低被抢占劫持的风险。
 *
 * 协议：一行一条，字段用 \t 分隔
 *   AUTH\t<token>
 *   REQ\t<chatType>\t<peer>\t<base64(text)>[\t<hint>\t<uid>\t<type>]
 *   回：OK\t<msgId>   或   ERR\t<reason>
 */
public final class CommandServer {

    private static final String TAG = "IslandQQSend";

    /** 首选端口。 */
    static final int PREFERRED_PORT = 47721;
    /** 端口被占用时的顺延候选。 */
    private static final int[] FALLBACK_PORTS = {47722, 47723, 47724};

    static final String TOKEN_FILE = "/data/user/0/com.tencent.mobileqq/files/.islandrelay_token";
    static final String PORT_FILE = "/data/user/0/com.tencent.mobileqq/files/.islandrelay_port";

    private static final AtomicBoolean sStarted = new AtomicBoolean(false);
    private static volatile ServerSocket sServer;
    private static volatile int sPort = PREFERRED_PORT;

    private CommandServer() {}

    public static void start() {
        if (!sStarted.compareAndSet(false, true)) return;
        Thread t = new Thread(CommandServer::loop, "island-qqsend-srv");
        t.setDaemon(true);
        t.start();
    }

    private static String loadToken() {
        try {
            File f = new File(TOKEN_FILE);
            if (!f.exists()) return null;
            try (FileInputStream in = new FileInputStream(f)) {
                byte[] buf = new byte[256];
                int n = in.read(buf);
                if (n <= 0) return null;
                return new String(buf, 0, n, StandardCharsets.UTF_8).trim();
            }
        } catch (Throwable t) {
            return null;
        }
    }

    private static void writePortFile(int port) {
        try {
            File f = new File(PORT_FILE);
            if (f.getParentFile() != null) f.getParentFile().mkdirs();
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(f)) {
                out.write(String.valueOf(port).getBytes(StandardCharsets.UTF_8));
                out.flush();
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
                Log.i(TAG, "listening 127.0.0.1:" + port + " (auth=on)");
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
                Thread h = new Thread(() -> handle(s), "island-qqsend-conn");
                h.setDaemon(true);
                h.start();
            }
        } catch (Throwable t) {
            Log.e(TAG, "server loop fail: " + t);
            sStarted.set(false);
        }
    }

    private static void handle(Socket s) {
        try (Socket sock = s) {
            sock.setSoTimeout(120_000);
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
                authed = constantTimeEquals(expected, provided);
            }
            if (!authed) {
                out.println("ERR\tunauthorized");
                Log.w(TAG, "reject unauthorized conn");
                return;
            }
            out.println("OK\tauthed");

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

    private static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) return false;
        byte[] x = a.getBytes(StandardCharsets.UTF_8);
        byte[] y = b.getBytes(StandardCharsets.UTF_8);
        if (x.length != y.length) return false;
        int diff = 0;
        for (int i = 0; i < x.length; i++) diff |= (x[i] ^ y[i]);
        return diff == 0;
    }

    /** 解析一行命令并执行（仅在 AUTH 通过后）。 */
    private static String dispatch(String line) {
        String[] f = line.split("\t", -1);
        if (f.length < 1 || f[0].isEmpty()) return "ERR\tbad-format";

        String op = f[0];
        if ("PING".equals(op)) return "OK\tpong";
        if ("READY".equals(op)) return "OK\t" + Sender.ready();
        if ("HELP".equals(op)) return "OK\tPING|READY|SVC|RECENT|FRIENDS|WHO<tab>peer|REQ<tab>chatType<tab>peer<tab>b64";
        if ("SVC".equals(op)) return oneLine(Dumper.dumpServices(Sender.app()));
        if ("KERNEL".equals(op)) return oneLine(Sender.dumpKernel());
        if ("RECENT".equals(op)) return oneLine(Sender.dumpRecent());
        if ("SNAP".equals(op)) return oneLine(RecentProbe.snapshot());
        if ("MSGMETHODS".equals(op)) return oneLine(Sender.dumpMsgMethods());
        if ("SENDSIGS".equals(op)) return oneLine(SendProbe.dumpSendMsgSigs());
        if ("GENERATE".equals(op)) return oneLine(SendProbe.dumpGenerate());
        if ("TRYP".equals(op) && f.length >= 3) {
            return oneLine(SendProbe.tryP(f[1], f[2]));
        }
        if ("PROBE".equals(op)) return oneLine(ContactProbe.probe());
        if ("FRIENDS".equals(op)) return oneLine(Dumper.dumpFriends(Sender.app()));
        if ("WHO".equals(op)) {
            if (f.length < 2) return "ERR\tneed-peer";
            String r = Sender.resolveFor(f[1]);
            return "OK\t" + r;
        }
        if ("TOP".equals(op)) {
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
        if ("ENTRYDUMP".equals(op)) return oneLine(RecentProbe.entryDump());
        if ("PISTORE".equals(op)) return oneLine(NotifIntentStore.dump());
        if ("PI".equals(op) && f.length >= 2) {
            String text = null;
            if (f.length >= 3 && !f[2].isEmpty()) {
                try {
                    text = new String(android.util.Base64.decode(f[2], android.util.Base64.NO_WRAP),
                            StandardCharsets.UTF_8);
                } catch (Throwable ignored) {}
            }
            String r = NotifIntentStore.lookup(f[1], text);
            return "OK\t" + (r == null ? "" : r);
        }
        if (!"REQ".equals(op)) return "ERR\tunknown-op";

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
            msgId = Sender.send(chatType, peer, text, hint, chatType);
            Log.i(TAG, "REQ name chatType=" + chatType + " textLen=" + text.length());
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
