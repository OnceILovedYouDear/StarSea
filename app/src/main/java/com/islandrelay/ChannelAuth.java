package com.islandrelay;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;

/**
 * 本地回环通道（127.0.0.1:47721）的共享鉴权凭据。
 *
 * 威胁模型：任何普通 App 都能连 127.0.0.1，因此 CommandServer 必须校验调用方身份。
 * 方案：app 进程生成 32 字节随机 token，保存到本应用私有 SharedPreferences，
 * 同时由 root 写入 QQ 私有目录（仅 QQ uid 可读，其他普通 App 读不到）。
 * QQ 进程内的 CommandServer 从该文件读 token，每条连接先 AUTH 再执行命令。
 * 应用侧（含 systemui 补丁）发出的请求必须携带同一 token。
 */
final class ChannelAuth {

    private static final String TAG = "IslandRelay";
    private static final String PREF = "channel_auth";
    private static final String KEY_TOKEN = "token";

    /** systemui 侧通道文件（由私有文件承载，不再使用广播）。 */
    private static volatile String sCachedToken;

    /** QQ 私有目录下的 token / 端口文件（仅 QQ uid 可读）。 */
    static final String QQ_FILES = "/data/user/0/com.tencent.mobileqq/files";
    static final String QQ_TOKEN_FILE = QQ_FILES + "/.islandrelay_token";
    static final String QQ_PORT_FILE = QQ_FILES + "/.islandrelay_port";
    /** systemui 私有目录（token + port，仅 systemui uid 与 root 可读）。 */
    static final String SYSUI_FILES = "/data/user_de/0/com.android.systemui/files";
    static final String SYSUI_CHANNEL_FILE = SYSUI_FILES + "/.islandrelay_channel";
    static final String SYSUI_UID = "10158";
    static final String QQ_UID = "10375";
    static final int DEFAULT_PORT = 47721;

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
        SharedPreferences sp = ctx.getApplicationContext()
                .getSharedPreferences(PREF, Context.MODE_PRIVATE);
        return sp.getString(KEY_TOKEN, null);
    }

    /** 缓存 systemui 侧拿到的 token（通过签名权限广播下发）。 */
    static void cacheFromSysui(String t) {
        if (t != null && t.length() >= 32) sCachedToken = t;
    }

    static String cachedToken() {
        return sCachedToken;
    }

    private static String randomToken() {
        byte[] b = new byte[32];
        new SecureRandom().nextBytes(b);
        return Base64.encodeToString(b, Base64.NO_WRAP | Base64.URL_SAFE);
    }

    /** 普通常量的恒定时间比较，避免按字节比较泄露时间。 */
    static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) return false;
        byte[] x = a.getBytes(StandardCharsets.UTF_8);
        byte[] y = b.getBytes(StandardCharsets.UTF_8);
        if (x.length != y.length) return false;
        int diff = 0;
        for (int i = 0; i < x.length; i++) diff |= (x[i] ^ y[i]);
        return diff == 0;
    }

    /** 用 root 把 token 写到 QQ 私有目录并修正属主/权限（供 QQ 进程读取）。 */
    static void pushTokenToQq(Context ctx) {
        String token = getOrCreate(ctx);
        String qqUid = detectUid(ctx, "com.tencent.mobileqq");
        String cmd = "mkdir -p " + QQ_FILES + "; "
                + "printf '%s' '" + token + "' > " + QQ_TOKEN_FILE + "; "
                + "chown " + qqUid + ":" + qqUid + " " + QQ_TOKEN_FILE + "; "
                + "chmod 600 " + QQ_TOKEN_FILE;
        runRoot(cmd);
        pushChannelToSystemUi(ctx);
    }

    /**
     * 把 token + QQ 实际监听端口写入 systemui 私有目录（root 写、属主 systemui），
     * 供 systemui 侧补丁直接读取（避免依赖广播与 getSentFromUid）。
     */
    static void pushChannelToSystemUi(Context ctx) {
        try {
            String token = getOrCreate(ctx);
            int port = readQqPort();
            String sysuiUid = detectUid(ctx, "com.android.systemui");
            String cmd = "mkdir -p " + SYSUI_FILES + "; "
                    + "printf '%s\\n%s' '" + token + "' '" + port + "' > " + SYSUI_CHANNEL_FILE + "; "
                    + "chown " + sysuiUid + ":" + sysuiUid + " " + SYSUI_CHANNEL_FILE + "; "
                    + "chmod 600 " + SYSUI_CHANNEL_FILE;
            runRoot(cmd);
        } catch (Throwable t) {
            Log.w(TAG, "pushChannelToSystemUi fail: " + t);
        }
    }

    /** 通过 PackageManager 取已安装包的真实 UID（不依赖 shell 输出解析）。 */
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
        if ("com.android.systemui".equals(pkg)) return SYSUI_UID;
        return QQ_UID;
    }

    private static String execRoot(String cmd) {
        Process p = null;
        try {
            p = new ProcessBuilder("/system/bin/su", "-c", cmd)
                    .redirectErrorStream(true).start();
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
            String line = r.readLine();
            p.waitFor();
            return line;
        } catch (Throwable t) {
            return null;
        } finally {
            if (p != null) try { p.destroy(); } catch (Throwable ignored) {}
        }
    }

    /** 用 root 读取 QQ 进程暴露的实际监听端口（防端口被抢占时自动切换）。 */
    static int readQqPort() {
        try {
            Process p = new ProcessBuilder("/system/bin/su", "-c",
                    "cat " + QQ_PORT_FILE + " 2>/dev/null").redirectErrorStream(true).start();
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
            String line = r.readLine();
            p.waitFor();
            if (line != null) {
                line = line.trim();
                if (line.matches("\\d{2,5}")) return Integer.parseInt(line);
            }
        } catch (Throwable t) {
            Log.w(TAG, "readQqPort fail: " + t);
        }
        return DEFAULT_PORT;
    }

    private static void runRoot(String cmd) {
        Process p = null;
        try {
            p = new ProcessBuilder("/system/bin/su", "-c", cmd)
                    .redirectErrorStream(true).start();
            p.waitFor();
        } catch (Throwable t) {
            Log.w(TAG, "ChannelAuth root fail: " + t);
        } finally {
            if (p != null) try { p.destroy(); } catch (Throwable ignored) {}
        }
    }
}
