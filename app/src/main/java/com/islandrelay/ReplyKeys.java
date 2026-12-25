package com.islandrelay;

/**
 * 跨进程共用的常量。放在不依赖 Xposed API 的普通类里，
 * 这样 app 进程和 systemui 进程都能编译期内联它。
 */
public final class ReplyKeys {

    private ReplyKeys() {
    }

    /** RemoteInput 的 result key，回投时按它填结果。 */
    public static final String RESULT_KEY = "islandrelay_reply";

    /** systemui 侧补丁回投结果用的广播 action。 */
    public static final String ACTION_REPLY_RESULT = "com.islandrelay.action.REPLY_RESULT";

    /** app → systemui：请 systemui 执行一次回复（原生 RemoteInput 优先，失败再内核兜底）。 */
    public static final String ACTION_REPLY_EXEC = "com.islandrelay.action.REPLY_EXEC";

    /** systemui → app：回复执行结果回执（携带 requestId 与 status）。 */
    public static final String ACTION_REPLY_DONE = "com.islandrelay.action.REPLY_DONE";

    /** 回执/请求关联 id，用于把异步结果对回到具体的岛卡片。 */
    public static final String EXTRA_REQUEST_ID = "request_id";

    /** 回执状态：OK_NATIVE / OK_KERNEL / ERR。 */
    public static final String EXTRA_STATUS = "status";

    /** 回执补充原因（如 native-miss / kernel-fail），仅用于日志与诊断。 */
    public static final String EXTRA_REASON = "reason";

    /** 状态常量。 */
    public static final String STATUS_OK_NATIVE = "OK_NATIVE";
    public static final String STATUS_OK_KERNEL = "OK_KERNEL";
    public static final String STATUS_ERR = "ERR";

    /**
     * v2.28：发出了请求但没等到回执（超时/广播被冻结挂起）——
     * 「不确定对方发没发」。与 ERR 的关键区别：ERR 表示确认没发，可以安全补发；
     * UNKNOWN 可能已经发出去了，再补发就是重复消息，必须当作失败上抛让用户重试。
     */
    public static final String STATUS_UNKNOWN = "UNKNOWN";

    /** 回投结果里携带来源包的 extra key。 */
    public static final String EXTRA_PKG = "pkg";

    /** 回投结果里携带来源通知 id 的 extra key。 */
    public static final String EXTRA_ID = "id";

    /** 回投结果里携带来源通知 tag 的 extra key。 */
    public static final String EXTRA_TAG = "tag";

    /** 回投结果里携带会话标题（通知上的 EXTRA_CONVERSATION_TITLE / 清理后的 EXTRA_TITLE）。 */
    public static final String EXTRA_CONV = "conv";

    /** 回投结果里携带的 peer 线索（通知 shortcutId / channelId，带会话唯一 id）。 */
    public static final String EXTRA_HINT = "hint";

    /** 回投结果里携带的会话类型提示：1=私聊 2=群 0=未知。 */
    public static final String EXTRA_CHAT_TYPE = "chat_type";

    /** SystemUI 注入的回复 PendingIntent 随机短时效 nonce（替代全局 auth_token，有效期 15 分钟）。 */
    public static final String EXTRA_REPLY_NONCE = "reply_nonce";

    /** 唯一支持的宿主 IM 包名（严格收窄至仅 QQ，绝不监听或补丁微信/短信/Telegram 等其他应用）。 */
    public static final String QQ_PACKAGE = "com.tencent.mobileqq";

    /** 判断包名是否为 QQ。 */
    public static boolean isQqPackage(String pkg) {
        return QQ_PACKAGE.equals(pkg);
    }

    /**
     * 严格监听与补丁白名单判定：
     *   - Release 构建仅放行 QQ（com.tencent.mobileqq）；
     *   - Debug 构建额外允许本应用（com.islandrelay）用于自检探针；
     *   - 微信、短信、Telegram 及其他任意包一律拒绝。
     */
    public static boolean isAllowedTargetPackage(String pkg, boolean debugBuild) {
        if (QQ_PACKAGE.equals(pkg)) return true;
        return debugBuild && "com.islandrelay".equals(pkg);
    }

    /**
     * 仅去掉首尾空白与 QQ 多消息后缀「(N条新消息)」，绝不截断冒号。
     * 用于保留含冒号的群名/备注（如 EXTRA_CONVERSATION_TITLE 或已解析会话名）。
     */
    public static String stripUnreadSuffix(CharSequence cs) {
        if (cs == null) return "";
        String ts = cs.toString().trim();
        return ts.replaceAll("[（(]\\s*\\d+\\s*条新消息\\s*[)）]", "").trim();
    }

    /**
     * 统一会话标题清洗：去掉 QQ 多消息后缀「(N条新消息)」，并处理「发送者：内容」形态。
     * 仅适用于可能带「发送者：内容」的普通 EXTRA_TITLE；已有独立会话名请使用 {@link #stripUnreadSuffix}。
     */
    public static String normalizeTitle(CharSequence cs) {
        String ts = stripUnreadSuffix(cs);
        if (ts.isEmpty()) return "";
        int sep = ts.indexOf('：');
        if (sep <= 0) sep = ts.indexOf(':');
        if (sep > 0 && sep < ts.length() - 1) {
            ts = ts.substring(0, sep).trim();
        }
        return ts;
    }
}
