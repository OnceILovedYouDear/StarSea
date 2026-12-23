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

    /**
     * 统一会话标题清洗：去掉 QQ 多消息后缀「(N条新消息)」，并处理「发送者：内容」形态。
     * app 进程（RelayListener）、systemui 补丁（IslandRelayModule）与回复提交必须用同一套规则，
     * 否则 resolvedTitle 与 conv 字符串对不上，会丢弃已锁定的 peerUid。
     */
    public static String normalizeTitle(CharSequence cs) {
        if (cs == null) return "";
        String ts = cs.toString().trim();
        ts = ts.replaceAll("[（(]\\s*\\d+\\s*条新消息\\s*[)）]", "").trim();
        int sep = ts.indexOf('：');
        if (sep <= 0) sep = ts.indexOf(':');
        if (sep > 0 && sep < ts.length() - 1) {
            ts = ts.substring(0, sep).trim();
        }
        return ts;
    }
}
