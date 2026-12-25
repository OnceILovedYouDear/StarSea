package com.islandrelay;

import android.util.Log;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/**
 * 统一的 Root 命令执行工具（全部通过 su 的 stdin 喂入脚本，绝不通过命令行参数 -c 传递命令）。
 *
 * 安全设计：
 *   1. argv 仅包含 su 可执行文件与模式参数（如 -M），彻底避免 /proc/<pid>/cmdline 暴露命令正文或凭据；
 *   2. stdout 与 stderr 在写入 stdin 前即启动独立守护线程消费，避免大输出管道缓冲满引发死锁；
 *   3. stdin 写入在独立守护线程完成并立即 flush + close，末尾附加 exit $? 透传真实退出码；
 *   4. 所有调用强制绑定超时上限，超时立即 destroyForcibly 并关闭全部流。
 */
final class RootShell {

    private static final String TAG = BuildConfig.DEBUG ? "IslandRelay" : "System";

    /** 逐行回调（用于协议交互实时记录已收到的首行/次行，避免超时强杀丢失已读状态）。 */
    interface LineConsumer {
        void onLine(String line);
    }

    static final class Result {
        final boolean exited;
        final int exitCode;
        final String stdout;
        final long elapsedMs;

        Result(boolean exited, int exitCode, String stdout, long elapsedMs) {
            this.exited = exited;
            this.exitCode = exitCode;
            this.stdout = stdout;
            this.elapsedMs = elapsedMs;
        }

        boolean isSuccess() {
            return exited && exitCode == 0;
        }
    }

    private RootShell() {}

    /**
     * 构造 su 候选启动参数列表（绝不含 -c，全部经 stdin 读取命令）。
     *
     * @param mountMaster   是否优先附加 -M（全局 mount namespace，供 KernelSU/Magisk 访问跨应用路径）
     * @param allowFallback 当 -M 失败时是否回退到普通 su
     */
    static String[][] suCandidates(boolean mountMaster, boolean allowFallback) {
        if (mountMaster && allowFallback) {
            return new String[][]{
                    {"/system/bin/su", "-M"},
                    {"/system/bin/su"},
                    {"su", "-M"},
                    {"su"},
            };
        }
        if (mountMaster) {
            return new String[][]{
                    {"/system/bin/su", "-M"},
                    {"su", "-M"},
            };
        }
        return new String[][]{
                {"/system/bin/su"},
                {"su"},
        };
    }

    /** 将待执行脚本包装为完整的 stdin 负载，显式追加 exit $? 确保返回最后命令的退出码并正常退出 shell。 */
    static String wrapScript(String script) {
        String body = script == null ? "" : script;
        if (body.endsWith("\n")) {
            return body + "exit $?\n";
        }
        return body + "\nexit $?\n";
    }

    /** 构造基于 stdin heredoc 的纯文本安全写文件片段（无单引号/参数暴露，tr -d 去除尾部换行）。 */
    static String buildHeredocWriteSingleLine(String targetPath, String value) {
        String delim = "__ILR_VAL_EOF__";
        return "tr -d '\\r\\n' <<'" + delim + "' > " + targetPath + "\n"
                + value + "\n"
                + delim;
    }

    /** 构造基于 stdin heredoc 的多行文件安全写入片段（不经 argv 暴露内容）。 */
    static String buildHeredocWriteLines(String targetPath, String... lines) {
        String delim = "__ILR_TXT_EOF__";
        StringBuilder sb = new StringBuilder();
        sb.append("cat <<'").append(delim).append("' > ").append(targetPath).append('\n');
        if (lines != null) {
            for (String line : lines) {
                sb.append(line == null ? "" : line).append('\n');
            }
        }
        sb.append(delim);
        return sb.toString();
    }

    /** 使用指定 su 参数数组通过 stdin 执行脚本，收集全部 stdout 文本。 */
    static Result exec(String[] suArgv, String script, long timeoutMs, boolean mergeStderr)
            throws InterruptedException {
        final StringBuilder sb = new StringBuilder();
        Result r = execStreaming(suArgv, script, timeoutMs, mergeStderr,
                line -> sb.append(line).append('\n'));
        return new Result(r.exited, r.exitCode, sb.toString(), r.elapsedMs);
    }

    /** 使用指定 su 参数数组通过 stdin 执行脚本，并实时将每行 stdout 交给 consumer。 */
    static Result execStreaming(String[] suArgv, String script, long timeoutMs,
                                boolean mergeStderr, LineConsumer consumer)
            throws InterruptedException {
        Process p = null;
        long startNs = System.nanoTime();
        try {
            ProcessBuilder pb = new ProcessBuilder(suArgv);
            if (mergeStderr) {
                pb.redirectErrorStream(true);
            }
            p = pb.start();
            final Process fp = p;

            Thread reader = new Thread(() -> {
                try (BufferedReader r = new BufferedReader(
                        new InputStreamReader(fp.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = r.readLine()) != null) {
                        if (consumer != null) consumer.onLine(line);
                    }
                } catch (Throwable ignored) {}
            });
            reader.setDaemon(true);
            reader.start();

            Thread errDrainer = null;
            if (!mergeStderr) {
                errDrainer = new Thread(() -> {
                    try (InputStream err = fp.getErrorStream()) {
                        byte[] buf = new byte[256];
                        while (err.read(buf) != -1) { /* drain stderr */ }
                    } catch (Throwable ignored) {}
                });
                errDrainer.setDaemon(true);
                errDrainer.start();
            }

            final byte[] payload = wrapScript(script).getBytes(StandardCharsets.UTF_8);
            Thread writer = new Thread(() -> {
                try (OutputStream os = fp.getOutputStream()) {
                    os.write(payload);
                    os.flush();
                } catch (Throwable ignored) {}
            });
            writer.setDaemon(true);
            writer.start();

            long waitMs = Math.max(500L, timeoutMs);
            boolean exited = p.waitFor(waitMs, TimeUnit.MILLISECONDS);
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs);
            int exitCode = -1;
            if (!exited) {
                p.destroyForcibly();
                closeQuietly(p.getOutputStream());
                closeQuietly(p.getInputStream());
                closeQuietly(p.getErrorStream());
                Log.w(TAG, "RootShell timeout (" + waitMs + "ms), killed");
            } else {
                exitCode = p.exitValue();
            }
            writer.join(200);
            reader.join(600);
            if (errDrainer != null) errDrainer.join(200);
            return new Result(exited, exitCode, "", elapsedMs);
        } catch (InterruptedException ie) {
            if (p != null) {
                try { p.destroyForcibly(); } catch (Throwable ignored) {}
            }
            throw ie;
        } catch (Throwable t) {
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs);
            Log.w(TAG, "RootShell exec fail: " + t.getClass().getSimpleName());
            return new Result(false, -1, "", elapsedMs);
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

    /** 依次尝试候选 su 二进制执行脚本，返回首个成功（exitCode==0）的 stdout；全部失败返回 null。 */
    static String execForOutput(String script, long timeoutMs,
                                boolean mountMaster, boolean allowFallback, boolean mergeStderr) {
        String[][] cands = suCandidates(mountMaster, allowFallback);
        for (String[] argv : cands) {
            try {
                Result r = exec(argv, script, timeoutMs, mergeStderr);
                if (r.isSuccess()) {
                    return r.stdout;
                }
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return null;
            }
        }
        return null;
    }

    /** 依次尝试候选 su 二进制执行脚本，返回是否至少有一个成功退出（exitCode==0）。 */
    static boolean run(String script, long timeoutMs,
                       boolean mountMaster, boolean allowFallback) {
        return execForOutput(script, timeoutMs, mountMaster, allowFallback, true) != null;
    }

    /** 执行脚本并提取 stdout 首行（不合并 stderr，防 su 告警污染首行）。 */
    static String execFirstLine(String script, long timeoutMs, boolean mountMaster) {
        String[][] cands = suCandidates(mountMaster, false);
        for (String[] argv : cands) {
            final java.util.concurrent.atomic.AtomicReference<String> first =
                    new java.util.concurrent.atomic.AtomicReference<>();
            try {
                Result r = execStreaming(argv, script, timeoutMs, false, line -> first.compareAndSet(null, line));
                if (r.isSuccess()) {
                    return first.get();
                }
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return null;
            }
        }
        return null;
    }

    private static void closeQuietly(Closeable c) {
        if (c == null) return;
        try { c.close(); } catch (Throwable ignored) {}
    }
}
