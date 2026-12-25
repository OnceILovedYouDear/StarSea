package com.islandrelay;

import android.util.Log;

/**
 * Root 能力检测辅助（全部经 {@link RootShell} 通过 su 的 stdin 执行，绝不通过 -c 参数传命令）。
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
        String out = RootShell.execForOutput("echo root-ok", EXEC_TIMEOUT_MS, false, false, true);
        boolean ok = out != null && out.contains("root-ok");
        if (!ok) Log.w(TAG, "root unavailable: grant root to com.islandrelay in KernelSU");
        return ok;
    }
}
