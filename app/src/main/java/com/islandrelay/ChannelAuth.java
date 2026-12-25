package com.islandrelay;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;
import android.util.Log;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.InputStream;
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
 *
 * v2.31 加固：
 *   - 路径按当前 userId 动态生成（兼容多用户/分身，消除硬编码路径）。
 *   - 探查命令同步校验 .ilr_t 与 .islandrelay_channel 的属主与 600 权限，异常自动重写自愈。
 *   - 写入补充 chcon --reference=<父目录> 对齐 SELinux MCS category。
 *   - execRoot 独立排空 stderr，防止 su 吐告警污染首行解析。
 */
final class ChannelAuth {

    private static final String TAG = com.islandrelay.BuildConfig.DEBUG ? "IslandRelay" : "System";
    private static final String PREF = "channel_auth";
    private static final String KEY_TOKEN = "token";

    static final int DEFAULT_PORT = 47721;

    /** root 子进程等待上限（毫秒）。 */
    private static final long ROOT_TIMEOUT_MS = 5000L;

    /** 串行化磁盘同步，防止初始化线程与 KeepAlive 周期线程并发踩 .tmp 文件。 */
    private static final Object SYNC_LOCK = new Object();

    /** 上次成功写入 QQ 私有目录的 token（进程内缓存，用于短路判断）。 */
    private static volatile String sLastSyncedToken;

    /** 上次成功写入 SystemUI 私有目录的 "token:port" 键（进程内缓存，用于短路判断）。 */
    private static volatile String sLastSysuiSynced;

    /** 当前进程所属 Android userId（单用户主空间为 0）。 */
    static int currentUserId() {
        try {
            int uid = android.os.Process.myUid();
            return uid >= 0 ? uid / 100000 : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /** 本应用私有 files 目录（动态 userId）。 */
    static String appFilesDir() {
        return appFilesDir(currentUserId());
    }

    static String appFilesDir(int userId) {
        return String.join("/", "", "data", "user", String.valueOf(Math.max(0, userId)),
                "com.islandrelay", "files");
    }

    /** QQ 私有 files 目录（由 EnvSpoof 对 QQ 侧 Java 探测隐藏通道文件）。 */
    static String qqFiles() {
        return qqFiles(currentUserId());
    }

    static String qqFiles(int userId) {
        return String.join("/", "", "data", "user", String.valueOf(Math.max(0, userId)),
                "com.tencent.mobileqq", "files");
    }

    static String qqTokenFile() {
        return qqFiles() + "/.ilr_t";
    }

    static String qqPortFile() {
        return qqFiles() + "/.ilr_p";
    }

    /** systemui 私有目录（token + port，仅 systemui uid 与 root 可读）。 */
    static String sysuiFiles() {
        return sysuiFiles(currentUserId());
    }

    static String sysuiFiles(int userId) {
        return String.join("/", "", "data", "user_de", String.valueOf(Math.max(0, userId)),
                "com.android.systemui", "files");
    }

    static String pkgDataDir(int userId, String pkg) {
        return String.join("/", "", "data", "user", String.valueOf(Math.max(0, userId)), pkg);
    }

    static String sysuiChannelFile() {
        return sysuiFiles() + "/.islandrelay_channel";
    }

    /**
     * 单次 su -M 探查命令：读取 QQ token、QQ port、SystemUI 通道文件内容，
     * 并用 stat -c '%u:%a' 同步校验 .ilr_t 与 .islandrelay_channel 的属主与权限位，
     * 稳态仅 1 次只读探查、0 次写盘；内容/属主/权限任意异常即触发重写自愈。
     */
    static String buildProbeCmd(int userId) {
        String qqTok = qqFiles(userId) + "/.ilr_t";
        String qqPort = qqFiles(userId) + "/.ilr_p";
        String sysCh = sysuiFiles(userId) + "/.islandrelay_channel";
        return "T=; P=; ST=; SP=; SX=; QM=; SM=; "
                + "[ -f " + qqTok + " ] && { read -r T < " + qqTok + " 2>/dev/null; "
                + "QM=$(stat -c '%u:%a' " + qqTok + " 2>/dev/null); }; "
                + "[ -f " + qqPort + " ] && read -r P < " + qqPort + " 2>/dev/null; "
                + "if [ -f " + sysCh + " ]; then "
                + "{ read -r ST; read -r SP; read -r SX; } < " + sysCh + " 2>/dev/null; "
                + "SM=$(stat -c '%u:%a' " + sysCh + " 2>/dev/null); fi; "
                + "printf '%s|%s|%s|%s|%s|%s|%s\\n' \"$T\" \"$P\" \"$ST\" \"$SP\" \"$SX\" \"$QM\" \"$SM\"";
    }

    /** 校验 stat -c '%u:%a' 输出是否满足「目标 UID + 600 权限」。 */
    static boolean matchesOwnerAndMode(String statMeta, String expectedUid) {
        if (statMeta == null || expectedUid == null || expectedUid.isEmpty()) return false;
        int sep = statMeta.indexOf(':');
        if (sep <= 0 || sep >= statMeta.length() - 1) return false;
        String uid = statMeta.substring(0, sep).trim();
        String mode = statMeta.substring(sep + 1).trim();
        return expectedUid.equals(uid) && ("600".equals(mode) || "0600".equals(mode));
    }

    /** 一次探查读回的磁盘通道快照（纯数据结构，便于单元测试）。 */
    static final class ProbeState {
        final String qqToken;
        final int qqPort;
        final String sysuiToken;
        final String sysuiPort;
        final boolean sysuiHasExtra;
        final String qqMeta;
        final String sysuiMeta;

        ProbeState(String qqToken, int qqPort, String sysuiToken, String sysuiPort, boolean sysuiHasExtra) {
            this(qqToken, qqPort, sysuiToken, sysuiPort, sysuiHasExtra, null, null);
        }

        ProbeState(String qqToken, int qqPort, String sysuiToken, String sysuiPort,
                   boolean sysuiHasExtra, String qqMeta, String sysuiMeta) {
            this.qqToken = qqToken;
            this.qqPort = qqPort;
            this.sysuiToken = sysuiToken;
            this.sysuiPort = sysuiPort;
            this.sysuiHasExtra = sysuiHasExtra;
            this.qqMeta = qqMeta;
            this.sysuiMeta = sysuiMeta;
        }

        boolean matchesQq(String token, String qqUid) {
            return token != null
                    && token.equals(qqToken)
                    && matchesOwnerAndMode(qqMeta, qqUid);
        }

        boolean matchesSysui(String token, int port) {
            return !sysuiHasExtra
                    && token != null
                    && token.equals(sysuiToken)
                    && String.valueOf(port).equals(sysuiPort);
        }

        boolean matchesSysui(String token, int port, String sysuiUid) {
            return matchesSysui(token, port)
                    && matchesOwnerAndMode(sysuiMeta, sysuiUid);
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
     * 稳态每 20s 轮询仅 1 次只读探查、0 次写盘；token/port 变化、目标文件缺失、
     * 内容不一致、或属主/权限不为 <uid>:600 时立即原子重写并对齐 SELinux MCS category。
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
                    && st.matchesQq(token, qqUid);
            if (!qqHealthy) {
                String qqDir = qqFiles();
                String qqTok = qqTokenFile();
                String tmp = qqTok + ".tmp";
                String cmd = "mkdir -p " + qqDir + " && "
                        + "printf '%s' '" + token + "' > " + tmp + " && "
                        + "chown " + qqUid + ":" + qqUid + " " + tmp + " && "
                        + "chmod 600 " + tmp + " && "
                        + "(chcon --reference=" + qqDir + " " + tmp + " 2>/dev/null || true) && "
                        + "mv -f " + tmp + " " + qqTok + " && "
                        // 清掉更早版本用的旧文件名，避免两套名字并存。
                        + "rm -f " + qqDir + "/.islandrelay_token "
                        + qqDir + "/.islandrelay_port";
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
     * 与 sLastSysuiSynced 联动短路：token/port 未变且磁盘文件与属主权限一致时不写盘。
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
            String sysuiUid = detectUid(ctx, "com.android.systemui");
            if (sysuiUid == null) {
                Log.w(TAG, "pushChannelToSystemUi: cannot resolve systemui uid, abort");
                return;
            }
            String expectedKey = formatSysuiKey(token, port);
            if (st != null
                    && expectedKey.equals(sLastSysuiSynced)
                    && st.matchesSysui(token, port, sysuiUid)) {
                return;
            }
            String sysDir = sysuiFiles();
            String sysCh = sysuiChannelFile();
            String tmp = sysCh + ".tmp";
            String cmd = "mkdir -p " + sysDir + " && "
                    + "printf '%s\\n%s' '" + token + "' '" + port + "' > " + tmp + " && "
                    + "chown " + sysuiUid + ":" + sysuiUid + " " + tmp + " && "
                    + "chmod 600 " + tmp + " && "
                    + "(chcon --reference=" + sysDir + " " + tmp + " 2>/dev/null || true) && "
                    + "mv -f " + tmp + " " + sysCh;
            if (runRoot(cmd)) {
                sLastSysuiSynced = expectedKey;
            }
        } catch (Throwable t) {
            Log.w(TAG, "pushChannelToSystemUi fail: " + t);
        }
    }

    private static ProbeState probeChannelState() {
        return parseProbe(execRoot(buildProbeCmd(currentUserId())));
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
        String qqMeta = parts.length >= 6 ? parts[5].trim() : null;
        String sysMeta = parts.length >= 7 ? parts[6].trim() : null;
        return new ProbeState(qqTok, qqPort, sysTok, sysPort, hasExtra, qqMeta, sysMeta);
    }

    /**
     * 通过 PackageManager 取已安装包的真实 UID。
     * 解析失败返回 null（调用方必须中止写入，不再使用硬编码 UID 兜底，且排除 999 假 UID）。
     */
    static String detectUid(Context ctx, String pkg) {
        try {
            int uid = ctx.getPackageManager().getPackageUid(pkg, 0);
            if (uid >= 1000 && uid != 999) return String.valueOf(uid);
        } catch (Throwable ignored) {}
        String pkgDir = pkgDataDir(currentUserId(), pkg);
        String out = execRoot("stat -c %u " + pkgDir + " 2>/dev/null");
        if (out != null) {
            String s = out.trim();
            if (s.matches("\\d{4,7}") && !"999".equals(s)) return s;
        }
        return null;
    }

    private static String execRoot(String cmd) {
        Process p = null;
        try {
            // -M：切到全局 mount namespace；不合并 stderr，避免 su 吐告警污染首行 stdout 解析。
            p = new ProcessBuilder("/system/bin/su", "-M", "-c", cmd).start();
            final Process fp = p;
            final java.util.concurrent.atomic.AtomicReference<String> holder =
                    new java.util.concurrent.atomic.AtomicReference<>();
            Thread reader = new Thread(() -> {
                try (BufferedReader r = new BufferedReader(
                        new InputStreamReader(fp.getInputStream(), StandardCharsets.UTF_8))) {
                    String line = r.readLine();
                    if (line != null) holder.set(line);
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

            if (p.waitFor(ROOT_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                // 进程已退出；给 reader 正常读完输出的窗口，但不无限等
                reader.join(1000);
                errDrainer.join(200);
            } else {
                p.destroyForcibly();
                Log.w(TAG, "execRoot timeout, killed");
            }
            return holder.get();
        } catch (Throwable t) {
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

    /** 用 root 读取 QQ 进程暴露的实际监听端口（防端口被抢占时自动切换）。 */
    static int readQqPort() {
        return parsePort(execRoot("cat " + qqPortFile() + " 2>/dev/null"));
    }

    private static boolean runRoot(String cmd) {
        Process p = null;
        try {
            // -M：全局 mount namespace，避免写入 app 私有 namespace 的副本（v2.17）。
            p = new ProcessBuilder("/system/bin/su", "-M", "-c", cmd)
                    .redirectErrorStream(true).start();
            final Process fp = p;
            Thread drainer = new Thread(() -> {
                try (InputStream in = fp.getInputStream()) {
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
