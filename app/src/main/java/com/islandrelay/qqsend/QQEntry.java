package com.islandrelay.qqsend;

import android.util.Log;

/**
 * 并入岛中继后的入口。
 *
 * 关键设计：立即启动 socket 服务，不在启动时等 AppRuntime。
 * 早期版本在启动线程里等 Sender.ready()，但 ready() 依赖
 * IKernelService.msgService.service 非 null，这个条件在某些
 * 启动时序下永远不成立，导致服务根本没起来。
 * 现在改为：先起服务，发送时再逐次检查/重试。
 */
public final class QQEntry {

    private static final String TAG = com.islandrelay.BuildConfig.DEBUG ? "IslandQQSend" : "System";
    private static volatile boolean sBooted = false;

    private QQEntry() {}

    public static void boot(String pkg, ClassLoader hostCl) {
        // 用 Log.e 确保在 logcat 可见；LSPosed 也会转发模块类的日志。
        Log.e(TAG, "QQEntry.boot ENTER pkg=" + pkg);
        try {
            if (!"com.tencent.mobileqq".equals(pkg)) return;

            String proc = hostProcess();
            Log.e(TAG, "QQEntry proc=[" + proc + "]");

            // 只允许 QQ 主进程启动 CommandServer：
            // - 带 ":" 的是 :MSF/:video/:peak 等子进程；
            // - com.tencent.ilink.ServiceProcess 等独立 Service 进程也不含 ":"，
            //   若放行会抢占 47721~47724 端口，且那些进程没有 AppRuntime（no QQAppInterface）。
            if (!"com.tencent.mobileqq".equals(proc)) {
                Log.e(TAG, "QQEntry not main process, skip: " + proc);
                return;
            }
            if (sBooted) {
                Log.e(TAG, "QQEntry already booted");
                return;
            }
            sBooted = true;
            Sender.setHostLoader(hostCl);

            // 立即启动服务，不等 AppRuntime。
            CommandServer.start();
            Log.e(TAG, "QQEntry CommandServer.start() called");
        } catch (Throwable t) {
            Log.e(TAG, "QQEntry.boot FAIL: " + t);
        }
    }

    private static String hostProcess() {
        try {
            java.io.FileInputStream in = new java.io.FileInputStream("/proc/self/cmdline");
            byte[] buf = new byte[128];
            int n = in.read(buf);
            in.close();
            if (n <= 0) return "?";
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < n; i++) {
                if (buf[i] == 0) break;
                sb.append((char) (buf[i] & 0xFF));
            }
            return sb.toString();
        } catch (Throwable t) {
            return "err";
        }
    }
}
