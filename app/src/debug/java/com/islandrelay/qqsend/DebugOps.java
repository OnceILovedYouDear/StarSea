package com.islandrelay.qqsend;

/**
 * 调试/自省命令分发（v2.17 从 main 源集移入 src/debug）。
 *
 * 生产 release 包只编译 src/main，不包含本类以及 Dumper / ContactProbe / SendProbe，
 * 从 Dex 里彻底移除 = 比运行时 BuildConfig.DEBUG 分支更强的收缩；debug 包由
 * CommandServer 通过反射调用 dispatch()，生产包 BuildConfig.DEBUG=false 时永不触发。
 */
final class DebugOps {

    private DebugOps() {}

    static String dispatch(String op, String[] f) {
        if ("READY".equals(op)) return "OK\t" + Sender.ready();
        if ("HELP".equals(op)) return "OK\tPING|READY|SVC|RECENT|FRIENDS|WHO<tab>peer|REQ<tab>chatType<tab>peer<tab>b64";
        if ("SVC".equals(op)) return oneLine(Dumper.dumpServices(Sender.app()));
        if ("KERNEL".equals(op)) return oneLine(Struct.dumpKernel());
        if ("RECENT".equals(op)) return oneLine(Struct.dumpRecent());
        if ("SNAP".equals(op)) return oneLine(Dumper.dumpRecentSnapshot());
        if ("MSGMETHODS".equals(op)) return oneLine(Struct.dumpMsgMethods());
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
        if ("ENTRYDUMP".equals(op)) return oneLine(Dumper.dumpRecentEntries());
        if ("PISTORE".equals(op)) return oneLine(NotifIntentStore.dump());
        if ("PI".equals(op) && f.length >= 2) {
            String text = null;
            if (f.length >= 3 && !f[2].isEmpty()) {
                try {
                    text = new String(android.util.Base64.decode(f[2], android.util.Base64.NO_WRAP),
                            java.nio.charset.StandardCharsets.UTF_8);
                } catch (Throwable ignored) {}
            }
            String r = NotifIntentStore.lookup(f[1], text);
            return "OK\t" + (r == null ? "" : r);
        }
        return "ERR\tunknown-op";
    }

    /** 多行结果压成单行返回（\n → \\n），客户端按需还原。 */
    private static String oneLine(String s) {
        if (s == null) return "OK\t";
        return "OK\t" + s.replace("\r", "").replace("\n", "\\n");
    }
}
