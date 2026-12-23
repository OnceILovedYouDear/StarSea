package com.islandrelay.qqsend;

import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 本地 TCP 回环服务器 —— 岛中继（uid 10035）→ 本模块（QQ 进程内）的单向通道。
 *
 * 为什么用 127.0.0.1 而不是 LocalServerSocket：
 *   LocalServerSocket 用抽象命名空间，跨 uid 连不上（SELinux 会拦）。
 *   TCP 回环是 Android 上跨 uid 通信最普通的方式，system_server 自己就在用，
 *   没有任何一个 ROM 会因为「监听了一个 127.0.0.1 端口」判定为异常。
 *
 * 协议：一行一条，字段用 \t 分隔
 *   REQ \t <chatType> \t <peerUin 或 昵称> \t <base64(text)>
 *   回：OK \t <msgId>   或   ERR \t <reason>
 */
public final class CommandServer {

    private static final String TAG = "IslandQQSend";

    /** 端口固定，岛中继侧硬编码同值。选高位避免与系统服务冲突。 */
    static final int PORT = 47721;

    private static final AtomicBoolean sStarted = new AtomicBoolean(false);
    private static volatile ServerSocket sServer;

    private CommandServer() {}

    public static void start() {
        if (!sStarted.compareAndSet(false, true)) return;
        Thread t = new Thread(CommandServer::loop, "island-qqsend-srv");
        t.setDaemon(true);
        t.start();
    }

    private static void loop() {
        try {
            ServerSocket ss = new ServerSocket(PORT, 4, InetAddress.getByName("127.0.0.1"));
            sServer = ss;
            Log.i(TAG, "listening 127.0.0.1:" + PORT);
            while (true) {
                Socket s;
                try {
                    s = ss.accept();
                } catch (Throwable t) {
                    Log.w(TAG, "accept fail: " + t);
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

    /** 解析一行命令并执行。 */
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
            // 取最近会话里该名字「刚刚发来消息」的那一条：
            // 优先按摘要正文与通知正文一致命中，其次按时间最近（与 postedAt 差值最小），
            // 返回 chatType\tpeerUid\tcontactId\tlastTime。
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
            Log.i(TAG, "TOP name=" + f[1] + " postedAt=" + postedAt + " text=" + text
                    + " -> chatType=" + e.chatType
                    + " uid=" + uid + " contactId=" + e.contactId + " lastTime=" + e.lastTime
                    + " confident=" + r.confident);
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
            Log.i(TAG, "REQ direct peer=" + peer + " uid=" + resolvedUid + " chatType=" + ct);
        } else {
            msgId = Sender.send(chatType, peer, text, hint, chatType);
        }
        if (msgId <= 0) return "ERR\tsend-failed";
        return "OK\t" + msgId;
    }

    /** 多行结果压成单行返回（\n → \\n），客户端按需还原。 */
    private static String oneLine(String s) {
        if (s == null) return "OK\t";
        return "OK\t" + s.replace("\r", "").replace("\n", "\\n");
    }

    static void stop() {
        try {
            if (sServer != null) sServer.close();
        } catch (Throwable ignored) {
        }
    }
}

