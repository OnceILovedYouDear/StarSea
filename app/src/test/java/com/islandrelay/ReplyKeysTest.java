package com.islandrelay;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * 纯逻辑层本地单元测试（不依赖 Android 运行时，JVM 直接可跑）。
 */
public class ReplyKeysTest {

    @Test
    public void extraReplyNonce_matchesCrossModuleContract() {
        assertEquals("reply_nonce", ReplyKeys.EXTRA_REPLY_NONCE);
    }

    @Test
    public void stripUnreadSuffix_preservesColonAndStripsUnreadCount() {
        assertEquals("项目组:前端", ReplyKeys.stripUnreadSuffix("项目组:前端(3条新消息)"));
        assertEquals("研发：后端", ReplyKeys.stripUnreadSuffix("研发：后端（12 条新消息）"));
        assertEquals("Ops:Alert:P0", ReplyKeys.stripUnreadSuffix("  Ops:Alert:P0  "));
        assertEquals("张三", ReplyKeys.stripUnreadSuffix("张三(1条新消息)"));
        assertEquals("", ReplyKeys.stripUnreadSuffix(null));
        assertEquals("", ReplyKeys.stripUnreadSuffix(""));
        assertEquals("", ReplyKeys.stripUnreadSuffix("   "));
        // normalizeTitle 仍保留既有冒号截断语义，不破坏旧逻辑
        assertEquals("项目组", ReplyKeys.normalizeTitle("项目组:前端(3条新消息)"));
    }

    @Test
    public void normalizeTitle_stripsNewMessageSuffix() {
        assertEquals("张三", ReplyKeys.normalizeTitle("张三(2条新消息)"));
        assertEquals("张三", ReplyKeys.normalizeTitle("张三（12 条新消息）"));
        assertEquals("张三", ReplyKeys.normalizeTitle("  张三  "));
    }

    @Test
    public void normalizeTitle_handlesSenderPrefix() {
        assertEquals("张三", ReplyKeys.normalizeTitle("张三：你好"));
        assertEquals("张三", ReplyKeys.normalizeTitle("张三:hello"));
        assertEquals("", ReplyKeys.normalizeTitle((CharSequence) null));
        assertEquals("", ReplyKeys.normalizeTitle(""));
    }

    @Test
    public void secureEquals_matchesAndRejects() {
        String tok = "abc123XYZ_-0123456789abcdefghijklmnopqrstu";
        assertTrue(Secure.equals(tok, tok));
        assertTrue(Secure.equals(tok, new String(tok)));
        assertFalse(Secure.equals(tok, tok + "x"));
        assertFalse(Secure.equals(tok, "abc123XYZ_-0123456789abcdefghijklmnopqrstv"));
        assertFalse(Secure.equals(null, tok));
        assertFalse(Secure.equals(tok, null));
        assertFalse(Secure.equals(null, null));
    }

    @Test
    public void channelAuth_constantTimeEquals_delegatesToSecure() {
        assertTrue(ChannelAuth.constantTimeEquals("token-123456789012345678901234567890", "token-123456789012345678901234567890"));
        assertFalse(ChannelAuth.constantTimeEquals("a", "b"));
        assertFalse(ChannelAuth.constantTimeEquals("a", null));
    }
}
