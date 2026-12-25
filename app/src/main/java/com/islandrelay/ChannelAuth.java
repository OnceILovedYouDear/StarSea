package com.islandrelay;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;
import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.concurrent.TimeUnit;

/**
 * 本地回环通道（127.0.0.1:47721）的共享鉴权凭据。
 *
 * 威胁模型：任何普通 App 都能连 127.0.0.1，因此 CommandServer 必须校验调用方身份。
 * 方案：app 进程生成 32 字节随机 token，保存到本应用私有 SharedPreferences，
 * 同时由 root 写入 QQ 私有目录（仅 QQ uid 可读，其他普通 App 读不到）。
 * QQ 进程内的 CommandServer 从该文件读 token，每条连接先 AUTH 再执行命令。
 * 应用侧（含 systemui 补丁）发出的请求必须携带同一 token。
 *
 * v2.13 加固：
 *   - 删除硬编码 UID 兜底：UID 解析失败时中止写入，避免把含 token 的文件 chown 给错误应用。
 *   - 写入改为同目录临时文件 + mv -f 原子替换，避免并发读取读到空文件。
 *   - root 子进程等待加 5s 超时，超时 destroyForcibly，避免 daemon 异常卡死线程。
 *
 * v2.17 修复（端口同步失效根因）：
 *   app 进程运行在 zygote 分配的私有 mount namespace，普通 `su -c` 仍留在该 namespace，
 *   对 QQ/systemui 私有目录的写入只落在 app 自己的挂载视图（retval=0，全局 inode/mtime 不变）。
 *   改用 `su -M -c`（KernelSU/Magisk 的 --mount-master）在全局 mount namespace 写入。
 */
final class ChannelAuth {

    private static final String TAG = com.islandrelay.BuildConfig.DEBUG ? "IslandRelay" : "System";
    private static final String PREF = "channel_auth";
    private static final String KEY_TOKEN = "token";

    /**
     * v2.24：通道文件仍放在 QQ 私有 filesDir（SELinux 不允许 untrusted_app 读
     * /data/local/tmp：该目录上下文是 shell_data_file，实测 QQ 读不到，迁过去会直接
     * 让通道失效），改为「写完后由 EnvSpoof 对 QQ 侧的 Java 枚举/路径探测定向隐藏」。
     */
    static final String QQ_FILES = "/data/user/0/com.tencent.mobileqq/files";
    static final String QQ_TOKEN_FILE = QQ_FILES + "/.ilr_t";
    static final String QQ_PORT_FILE = QQ_FILES + "/.ilr_p";

    /** systemui 私有目录（token + port，仅 systemui uid 与 root 可读）。 */
    static final String SYSUI_FILES = "/data/user_de/0/com.android.systemui/files";
    static final String SYSUI_CHANNEL_FILE = SYSUI_FILES + "/.islandrelay_channel";
    static final int DEFAULT_PORT = 47721;

    /** root 子进程等待上限（毫秒）。 */
    private static final long ROOT_TIMEOUT_MS = 5000L;

    /** 串行化磁盘同步，防止初始化线程与 KeepAlive 周期线程并发踩 .tmp 文件。 */
    private static final Object SYNC_LOCK = new Object();

    /** 上次成功写入 QQ 私有目录的 token（进程内缓存，用于短路判断）。 */
    private static volatile String sLastSyncedToken;

    /** 上次成功写入 SystemUI 私有目录的 "token:port" 键（进程内缓存，用于短路判断）。 */
    private static volatile String sLastSysuiSynced;

    /**
     * 单次 su -M 探查命令：仅用 POSIX/mksh 内置 read -r 读取 QQ token、QQ port 与
     * SystemUI 通道文件，零额外子进程 fork，消除每 20s 轮询的重复写盘开销。
     */
    private static final String PROBE_CMD =
            "T=; P=; ST=; SP=; SX=; "
            + "[ -f " + QQ_TOKEN_FILE + " ] && read -r T < " + QQ_TOKEN_FILE + " 2>/dev/null; "
            + "[ -f " + QQ_PORT_FILE + " ] && read -r P < " + QQ_PORT_FILE + " 2>/dev/null; "
            + "if [ -f " + SYSUI_CHANNEL_FILE + " ]; then "
            + "{ read -r ST; read -r SP; read -r SX; } < " + SYSUI_CHANNEL_FILE + " 2>/dev/null; fi; "
            + "printf '%s|%s|%s|%s|%s\\n' \"$T\" \"$P\" \"$ST\" \"$SP\" \"$SX\"";

    /** 一次探查读回的磁盘通道快照（纯数据结构，便于单元测试）。 */
    static final class ProbeState {
        final String qqToken;
        final int qqPort;
        final String sysuiToken;
        final String sysuiPort;
        final boolean sysuiHasExtra;

        ProbeState(String qqToken, int qqPort, String sysuiToken, String sysuiPort, boolean sysuiHasExtra) {
            this.qqToken = qqToken;
            this.qqPort = qqPort;
            this.sysuiToken = sysuiToken;
            this.sysuiPort = sysuiPort;
            this.sysuiHasExtra = sysuiHasExtra;
        }

        boolean matchesSysui(String token, int port) {
            return !sysuiHasExtra
                    && token != null
                    && token.equals(sysuiToken)
                    && String.valueOf(port).equals(sysuiPort);
        }
    }

    private ChannelAuth() {}

    /** 取本应用持有的 token；没有则生成并持久化。 */
    static synchronized String getOrCreate(Context ctx) {
        SharedPreferences sp = ctx.getApplicationContext()
                .getSharedPreferences(PREF, Context.MODE_PRIVATE);
        String t = sp.getString(KEY_TOKEN, null);
        if (t == null || t.length() < 32) {
            t = randomToken();
            sp.edit().putString(KEY_TOKEN, t).apply();
        }
        return t;
    }

    static synchronized String get(Context ctx) {
        if (ctx == null) return null;
        SharedPreferences sp = ctx.getApplicationContext()
                .getSharedPreferences(PREF, Context.MODE_PRIVATE);
        return sp.getString(KEY_TOKEN, null);
    }

    private static String randomToken() {
        byte[] b = new byte[32];
        new SecureRandom().nextBytes(b);
        return Base64.encodeToString(b, Base64.NO_WRAP | Base64.URL_SAFE);
    }

    /** 恒定时间比较（统一走公共工具 Secure，避免重复实现）。 */
    static boolean constantTimeEquals(String a, String b) {
        return Secure.equals(a, b);
    }

    /**
     * 用 root 把 token 写到 QQ 私有目录并同步 token+port 到 SystemUI 私有目录。
     *
     * v2.30 优化：合并 QQ token 健康检查、QQ 端口读取与 SystemUI 文件校验到单次
     * su -M 只读探查，并结合 sLastSyncedToken / sLastSysuiSynced 缓存短路：
     * 稳态每 20s 轮询仅 1 次只读探查、0 次写盘，仅在 token/port 变化或目标文件缺失/
     * 不一致时才写盘。
     */
    static void pushTokenToQq(Context ctx) {
        synchronized (SYNC_LOCK) {
            String token = getOrCreate(ctx);
            String qqUid = detectUid(ctx, "com.tencent.mobileqq");
            if (qqUid == null) {
                Log.w(TAG, "pushTokenToQq: cannot resolve QQ uid, abort (no hardcoded fallback)");
                return;
            }
            ProbeState st = probeChannelState();
            boolean qqHealthy = st != null
                    && token.equals(sLastSyncedToken)
                    && token.equals(st.qqToken);
            if (!qqHealthy) {
                String tmp = QQ_TOKEN_FILE + ".tmp";
                String cmd = "mkdir -p " + QQ_FILES + " && "
                        + "printf '%s' '" + token + "' > " + tmp + " && "
                        + "chown " + qqUid + ":" + qqUid + " " + tmp + " && "
                        + "chmod 600 " + tmp + " && "
                        + "mv -f " + tmp + " " + QQ_TOKEN_FILE + " && "
                        // 清掉更早版本用的旧文件名，避免两套名字并存。
                        + "rm -f " + QQ_FILES + "/.islandrelay_token "
                        + QQ_FILES + "/.islandrelay_port";
                if (runRoot(cmd)) {
                    sLastSyncedToken = token;
                }
            }
            int port = st != null ? st.qqPort : readQqPort();
            syncSystemUiLocked(ctx, token, port, st);
        }
    }

    /**
     * 把 token + QQ 实际监听端口写入 systemui 私有目录（root 写、属主 systemui），
     * 供 systemui 侧补丁直接读取（避免依赖广播与 getSentFromUid）。
     * 与 sLastSysuiSynced 联动短路：token/port 未变且磁盘文件完整一致时不写盘。
     */
    static void pushChannelToSystemUi(Context ctx) {
        synchronized (SYNC_LOCK) {
            String token = getOrCreate(ctx);
            ProbeState st = probeChannelState();
            int port = st != null ? st.qqPort : readQqPort();
            syncSystemUiLocked(ctx, token, port, st);
        }
    }

    private static void syncSystemUiLocked(Context ctx, String token, int port, ProbeState st) {
        try {
            String expectedKey = formatSysuiKey(token, port);
            if (st != null
                    && expectedKey.equals(sLastSysuiSynced)
                    && st.matchesSysui(token, port)) {
                return;
            }
            String sysuiUid = detectUid(ctx, "com.android.systemui");
            if (sysuiUid == null) {
                Log.w(TAG, "pushChannelToSystemUi: cannot resolve systemui uid, abort");
                return;
            }
            String tmp = SYSUI_CHANNEL_FILE + ".tmp";
            String cmd = "mkdir -p " + SYSUI_FILES + " && "
                    + "printf '%s\\n%s' '" + token + "' '" + port + "' > " + tmp + " && "
                    + "chown " + sysuiUid + ":" + sysuiUid + " " + tmp + " && "
                    + "chmod 600 " + tmp + " && "
                    + "mv -f " + tmp + " " + SYSUI_CHANNEL_FILE;
            if (runRoot(cmd)) {
                sLastSysuiSynced = expectedKey;
            }
        } catch (Throwable t) {
            Log.w(TAG, "pushChannelToSystemUi fail: " + t);
        }
    }

    private static ProbeState probeChannelState() {
        return parseProbe(execRoot(PROBE_CMD));
    }

    static String formatSysuiKey(String token, int port) {
        return (token == null ? "" : token) + ":" + port;
    }

    static int parsePort(String raw) {
        if (raw != null) {
            String line = raw.trim();
            if (line.matches("\\d{2,5}")) {
                int p = Integer.parseInt(line);
                if (p > 0 && p <= 65535) return p;
            }
        }
        return DEFAULT_PORT;
    }

    static ProbeState parseProbe(String line) {
        if (line == null) return null;
        String[] parts = line.split("\\|", -1);
        if (parts.length < 4) return null;
        String qqTok = parts[0].trim();
        int qqPort = parsePort(parts[1]);
        String sysTok = parts[2].trim();
        String sysPort = parts[3].trim();
        boolean hasExtra = parts.length >= 5 && !parts[4].trim().isEmpty();
        return new ProbeState(qqTok, qqPort, sysTok, sysPort, hasExtra);
    }

    /**
     * 通过 PackageManager 取已安装包的真实 UID。
     * 解析失败返回 null（调用方必须中止写入，不再使用开发机硬编码 UID 兜底）。
     */
    static String detectUid(Context ctx, String pkg) {
        try {
            int uid = ctx.getPackageManager().getPackageUid(pkg, 0);
            if (uid > 0) return String.valueOf(uid);
        } catch (Throwable ignored) {}
        String out = execRoot("stat -c %u /data/data/" + pkg + " 2>/dev/null");
        if (out != null) {
            String s = out.trim();
            if (s.matches("\\d{2,6}")) return s;
        }
        return null;
    }

    private static String execRoot(String cmd) {
        Process p = null;
        try {
            // -M：切到全局 mount namespace；普通 su -c 留在 app 私有 mount namespace，
            // 写入只落在副本里（v2.16 端口同步失效的真正根因）。
            p = new ProcessBuilder("/system/bin/su", "-M", "-c", cmd)
                    .redirectErrorStream(true).start();
            // 用 AtomicReference 保证跨线程可见性；限时 waitFor 防 daemon 异常卡死。
            final Process fp = p;
            final java.util.concurrent.atomic.AtomicReference<String> holder =
                    new java.util.concurrent.atomic.AtomicReference<>();
            Thread reader = new Thread(() -> {
                try {
                    BufferedReader r = new BufferedReader(
                            new InputStreamReader(fp.getInputStream(), StandardCharsets.UTF_8));
                    String line = r.readLine();
                    if (line != null) holder.set(line);
                } catch (Throwable ignored) {}
            });
            reader.setDaemon(true);
            reader.start();
            if (p.waitFor(ROOT_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                // 进程已退出；给 reader 正常读完输出的窗口，但不无限等
                reader.join(1000);
            } else {
                p.destroyForcibly();
                Log.w(TAG, "execRoot timeout, killed");
            }
            return holder.get();
        } catch (Throwable t) {
            return null;
        } finally {
            if (p != null) try { p.destroy(); } catch (Throwable ignored) {}
        }
    }

    /** 用 root 读取 QQ 进程暴露的实际监听端口（防端口被抢占时自动切换）。 */
    static int readQqPort() {
        return parsePort(execRoot("cat " + QQ_PORT_FILE + " 2>/dev/null"));
    }

    private static boolean runRoot(String cmd) {
        Process p = null;
        try {
            // -M：全局 mount namespace，避免写入 app 私有 namespace 的副本（v2.17）。
            p = new ProcessBuilder("/system/bin/su", "-M", "-c", cmd)
                    .redirectErrorStream(true).start();
            final Process fp = p;
            Thread drainer = new Thread(() -> {
                try (java.io.InputStream in = fp.getInputStream()) {
                    byte[] buf = new byte[256];
                    while (in.read(buf) != -1) { /* drain */ }
                } catch (Throwable ignored) {}
            });
            drainer.setDaemon(true);
            drainer.start();
            if (!p.waitFor(ROOT_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                p.destroyForcibly();
                Log.w(TAG, "runRoot timeout, killed");
                return false;
            }
            drainer.join(500);
            return p.exitValue() == 0;
        } catch (Throwable t) {
            Log.w(TAG, "ChannelAuth root fail: " + t);
            return false;
        } finally {
            if (p != null) try { p.destroy(); } catch (Throwable ignored) {}
        }
    }
}
