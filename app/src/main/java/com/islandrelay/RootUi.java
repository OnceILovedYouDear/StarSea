package com.islandrelay;

import android.content.Context;
import android.util.Log;

/**
 * 会话自动回复器 —— root 守护脚本版。
 *
 * 为什么不是「app 自己跑 uiautomator」：
 *   ColorOS 的 OplusHansManager 会在应用退到后台后冻结整个进程
 *   （logcat: freeze uid: 10035 com.islandrelay），冻结后 app 里的线程不再调度，
 *   流程走到一半就断。所以把整个 UI 操作序列写成一个 shell 脚本，
 *   用 root 以 nohup 后台执行 —— 脚本属于 root 会话，不受 app 冻结影响。
 *
 * 链路：
 *   岛上打字 → ReplySender → RootUi.send()
 *     → 生成 /data/local/tmp/island_auto.sh
 *     → su -c 'nohup sh island_auto.sh &'
 *   脚本自己做：拉前台 → 进会话 → 找输入框 → 填字 → 找发送 → 点 → 校验
 *
 * 坐标不写死：脚本每步都 uiautomator dump，用 sed/grep 从 XML 抽 bounds 算中心点。
 */
final class RootUi {

    private static final String TAG = "IslandRelay";

    private static final String SCRIPT = "/data/local/tmp/island_auto.sh";
    private static final String OUT = "/data/local/tmp/island_auto.log";

    private RootUi() {}

    /** root 是否可用。未授 root 时返回 false，调用方降级。 */
    static boolean available() {
        String out = exec("echo root-ok");
        boolean ok = out != null && out.contains("root-ok");
        if (!ok) Log.w(TAG, "root unavailable: grant root to com.islandrelay in KernelSU");
        return ok;
    }

    /**
     * 全自动：打开对应会话、填字、点发送。阻塞约 1 秒（只负责把脚本甩出去）。
     */
    static boolean send(Context ctx, String pkg, String text, String convTitle) {
        if (text == null || text.trim().isEmpty()) return false;
        final String t = text.trim();
        final String conv = convTitle == null ? "" : convTitle;

        String script = buildScript(pkg, conv, t);

        // 写脚本（用 base64 避免任何引号/换行被 shell 吃掉）
        String b64 = android.util.Base64.encodeToString(
                script.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                android.util.Base64.NO_WRAP);
        exec("echo '" + b64 + "' | base64 -d > " + SCRIPT);
        exec("chmod 755 " + SCRIPT);

        // 后台甩出去。脚本独立于 app 进程，冻结不影响。
        String launch = exec("nohup sh " + SCRIPT + " > " + OUT + " 2>&1 & echo pid=$!");
        Log.i(TAG, "root auto launched conv=" + conv + " launch=" + (launch == null ? "null" : launch.trim()));
        return launch != null;
    }

    /** 读脚本执行结果（给上层判断用）。 */
    static String lastLog() {
        return exec("tail -40 " + OUT);
    }

    // ───────────────────── 脚本生成 ─────────────────────

    private static String buildScript(String pkg, String conv, String text) {
        String esc = shellQuote(text);
        String convEsc = shellQuote(conv);
        return ""
            + "#!/system/bin/sh\n"
            + "LOG=/data/local/tmp/island_auto.log\n"
            + "D=/data/local/tmp/island_ui.xml\n"
            + "say(){ echo \"$@\"; }\n"
            + "PKG=" + shellQuote(pkg) + "\n"
            + "CONV=" + convEsc + "\n"
            + "TEXT=" + esc + "\n"
            + "\n"
            // 把 bounds="[a,b][c,d]" 转成 "cx cy"
            + "mid(){ echo \"$1\" | sed -n 's/.*\\[\\([-0-9]*\\),\\([-0-9]*\\)\\]\\[\\([-0-9]*\\),\\([-0-9]*\\)\\].*/\\1 \\2 \\3 \\4/p' | { read x1 y1 x2 y2; echo $(( (x1+x2)/2 )) $(( (y1+y2)/2 )); }; }\n"
            + "\n"
            + "say \"=== start pkg=$PKG conv=$CONV text=$TEXT\"\n"
            // 1. 拉前台（QQ 冷启动慢，给足时间并重试等界面）
            + "TOP=$(dumpsys activity activities | grep -m1 topResumedActivity 2>/dev/null)\n"
            + "case \"$TOP\" in *\"$PKG\") say \"already front\";; *) say \"launching\"; monkey -p \"$PKG\" -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1;; esac\n"
            // 等 QQ 界面真正起来（最多 20 秒）
            + "n=0\n"
            + "while [ $n -lt 20 ]; do\n"
            + "  sleep 1\n"
            + "  T=$(dumpsys activity activities 2>/dev/null | grep -m1 topResumedActivity)\n"
            + "  case \"$T\" in *\"$PKG\") say \"front ok after ${n}s\"; break;; esac\n"
            + "  n=$((n+1))\n"
            + "done\n"
            + "sleep 2\n"
            // 2. 进会话
            + "if [ -n \"$CONV\" ]; then\n"
            + "  uiautomator dump $D >/dev/null 2>&1\n"
            + "  B=$(cat $D | tr '<' '\\n' | grep -F \"text=\\\"$CONV\\\"\" | head -1 | sed -n 's/.*bounds=\"\\([^\"]*\\)\".*/\\1/p')\n"
            + "  if [ -n \"$B\" ]; then C=$(mid \"$B\"); say \"tap conv $B -> $C\"; input tap $C; sleep 2; fi\n"
            + "fi\n"
            // 3. 找输入框（最多重试 12 次，每次 1 秒）
            + "EB=\"\"\n"
            + "k=0\n"
            + "while [ $k -lt 12 ]; do\n"
            + "  uiautomator dump $D >/dev/null 2>&1\n"
            + "  EB=$(cat $D 2>/dev/null | tr '<' '\\n' | grep 'class=\"android.widget.EditText\"' | sed -n 's/.*bounds=\"\\([^\"]*\\)\".*/\\1/p' | head -1)\n"
            + "  [ -n \"$EB\" ] && break\n"
            + "  say \"waiting EditText try $k\"\n"
            + "  sleep 1\n"
            + "  k=$((k+1))\n"
            + "done\n"
            + "if [ -z \"$EB\" ]; then say \"FAIL no EditText\"; exit 2; fi\n"
            + "EC=$(mid \"$EB\"); say \"input $EB -> $EC\"\n"
            // 4. 聚焦 + 清空 + 填字
            + "input tap $EC; sleep 1\n"
            + "input keyevent KEYCODE_MOVE_END\n"
            + "i=0; while [ $i -lt 60 ]; do input keyevent KEYCODE_DEL; i=$((i+1)); done; sleep 1\n"
            + "input text \"$TEXT\"; sleep 2\n"
            // 5. 找发送按钮：文本 -> resource-id 含 send -> 输入框右侧控件
            + "uiautomator dump $D >/dev/null 2>&1\n"
            + "SB=$(cat $D | tr '<' '\\n' | grep -E 'text=\"发送\"|content-desc=\"发送\"' | sed -n 's/.*bounds=\"\\([^\"]*\\)\".*/\\1/p' | head -1)\n"
            + "if [ -z \"$SB\" ]; then SB=$(cat $D | tr '<' '\\n' | grep -i 'resource-id=\"[^\"]*send' | sed -n 's/.*bounds=\"\\([^\"]*\\)\".*/\\1/p' | head -1); fi\n"
            + "if [ -z \"$SB\" ]; then say \"FAIL no send button\"; exit 3; fi\n"
            + "SC=$(mid \"$SB\"); say \"send $SB -> $SC\"\n"
            // 6. 点发送
            + "input tap $SC; sleep 2\n"
            // 7. 校验：输入框应已清空
            + "uiautomator dump $D >/dev/null 2>&1\n"
            + "LEFT=$(cat $D | tr '<' '\\n' | grep 'class=\"android.widget.EditText\"' | sed -n 's/.*text=\"\\([^\"]*\\)\".*/\\1/p' | head -1)\n"
            + "if [ -n \"$LEFT\" ]; then say \"WARN still in box: $LEFT\"; fi\n"
            + "say \"OK sent\"\n";
    }

    /** 把文字转成 shell 单引号安全形式。 */
    private static String shellQuote(String s) {
        if (s == null) return "''";
        return "'" + s.replace("'", "'\\''") + "'";
    }

    /** 跑一条 root 命令。 */
    private static String exec(String cmd) {
        String[][] cands = {
                { "/system/bin/su", "-c", cmd },
                { "su", "-c", cmd },
        };
        for (String[] c : cands) {
            Process p = null;
            try {
                p = new ProcessBuilder(c).redirectErrorStream(true).start();
                StringBuilder sb = new StringBuilder();
                try (java.io.BufferedReader r =
                             new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream()))) {
                    String line;
                    while ((line = r.readLine()) != null) sb.append(line).append('\n');
                }
                p.waitFor();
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
