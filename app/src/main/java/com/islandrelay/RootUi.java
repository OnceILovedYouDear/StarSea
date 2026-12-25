package com.islandrelay;

import android.util.Log;

/**
 * Root 能力检测辅助。
 *
 * 旧的 RootUi.send()（uiautomator dump + 坐标点击 + 60 次 KEYCODE_DEL + monkey 拉起）
 * 已删除：回复链路走 RemoteInput / QQ 内核自动发送，不再使用无障碍通道、虚拟输入
 * 或自动化测试工具。
 */
final class RootUi {

    private static final String TAG = com.islandrelay.BuildConfig.DEBUG ? "IslandRelay" : "System";
    private static final long EXEC_TIMEOUT_MS = 5000L;

    private RootUi() {}

    /** root 是否可用。未授 root 时返回 false，调用方按无 root 降级。 */
    static boolean available() {
        String out = exec("echo root-ok");
        boolean ok = out != null && out.contains("root-ok");
        if (!ok) Log.w(TAG, "root unavailable: grant root to com.islandrelay in KernelSU");
        return ok;
    }

    /** 跑一条 root 命令，返回输出文本（带 5s 超时，失败返回 null）。 */
    private static String exec(String cmd) {
        String[][] cands = {
                { "/system/bin/su", "-c", cmd },
                { "su", "-c", cmd },
        };
        for (String[] c : cands) {
            Process p = null;
            try {
                p = new ProcessBuilder(c).redirectErrorStream(true).start();
                final Process fp = p;
                final StringBuilder sb = new StringBuilder();
                Thread reader = new Thread(() -> {
                    try (java.io.BufferedReader r = new java.io.BufferedReader(
                            new java.io.InputStreamReader(
                                    fp.getInputStream(), java.nio.charset.StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = r.readLine()) != null) sb.append(line).append('\n');
                    } catch (Throwable ignored) {}
                });
                reader.setDaemon(true);
                reader.start();
                if (!p.waitFor(EXEC_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                    p.destroyForcibly();
                    Log.w(TAG, "root exec timeout, killed: " + c[0]);
                    return null;
                }
                reader.join(500);
                String out = sb.toString();
                if (out.length() > 0) return out;
            } catch (Throwable t) {
                Log.w(TAG, "root exec fail: " + c[0] + " -> " + t);
            } finally {
                if (p != null) try { p.destroy(); } catch (Throwable ignored) {}
            }
        }
        return null;
    }
}
