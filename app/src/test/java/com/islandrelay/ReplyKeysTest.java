package com.islandrelay;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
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
    public void strictQqOnlyTargetScope_rejectsWeChatSmsTelegramAndOtherApps() {
        assertEquals(1, RelayListener.PKG_FILTER.length);
        assertEquals("com.tencent.mobileqq", RelayListener.PKG_FILTER[0]);

        // QQ 始终放行
        assertTrue(ReplyKeys.isQqPackage("com.tencent.mobileqq"));
        assertTrue(ReplyKeys.isAllowedTargetPackage("com.tencent.mobileqq", false));
        assertTrue(ReplyKeys.isAllowedTargetPackage("com.tencent.mobileqq", true));
        assertTrue(RelayListener.wantedPackage("com.tencent.mobileqq", null, false));

        // 微信、短信、Telegram 与未知包在 Release / Debug 均严格拒绝
        String[] blocked = {
                "com.tencent.mm",
                "com.android.mms",
                "com.google.android.apps.messaging",
                "org.telegram.messenger",
                "com.astraflow.tool",
                "",
                null
        };
        for (String pkg : blocked) {
            assertFalse("must reject in release: " + pkg,
                    ReplyKeys.isAllowedTargetPackage(pkg, false));
            assertFalse("must reject in debug: " + pkg,
                    ReplyKeys.isAllowedTargetPackage(pkg, true));
            assertFalse("RelayListener must reject in release: " + pkg,
                    RelayListener.wantedPackage(pkg, null, false));
            assertFalse("RelayListener must reject in debug: " + pkg,
                    RelayListener.wantedPackage(pkg, null, true));
        }

        // 本应用自检包：Release 严格拒绝，仅 Debug 且精确匹配 TEST_TAG 放行
        assertFalse(ReplyKeys.isAllowedTargetPackage("com.islandrelay", false));
        assertTrue(ReplyKeys.isAllowedTargetPackage("com.islandrelay", true));
        assertFalse(RelayListener.wantedPackage("com.islandrelay", RelayListener.TEST_TAG, false));
        assertTrue(RelayListener.wantedPackage("com.islandrelay", RelayListener.TEST_TAG, true));
        assertFalse(RelayListener.wantedPackage("com.islandrelay", "other_tag", true));
    }

    @Test
    public void replyNonceStore_enforces15MinTtlReplacementAndNotificationRevocation() {
        assertEquals(15L * 60L * 1000L, ReplyNonceStore.DEFAULT_TTL_MS);
        assertEquals(64, ReplyNonceStore.DEFAULT_MAX_RECORDS);

        ReplyNonceStore store = new ReplyNonceStore();
        long t0 = 1_000_000L;
        ReplyNonceStore.Record r1 = new ReplyNonceStore.Record(
                "com.tencent.mobileqq", 512, null, "张三", "private_1001", 1, t0);
        store.put("nonce-1", r1, t0);
        assertEquals(1, store.size());

        // 恰好 15 分钟边界有效
        assertNotNull(store.get("nonce-1", t0 + ReplyNonceStore.DEFAULT_TTL_MS));
        // 超过 15 分钟立即过期失效并移除
        assertNull(store.get("nonce-1", t0 + ReplyNonceStore.DEFAULT_TTL_MS + 1L));
        assertEquals(0, store.size());

        // 同一通知刷新补丁：旧 nonce 立即被新 nonce 吊销替换
        ReplyNonceStore.Record r2a = new ReplyNonceStore.Record(
                "com.tencent.mobileqq", 512, null, "张三", "private_1001", 1, t0);
        ReplyNonceStore.Record r2b = new ReplyNonceStore.Record(
                "com.tencent.mobileqq", 512, null, "张三", "private_1001", 1, t0 + 5000L);
        store.put("nonce-old", r2a, t0);
        store.put("nonce-new", r2b, t0 + 5000L);
        assertNull(store.get("nonce-old", t0 + 6000L));
        assertNotNull(store.get("nonce-new", t0 + 6000L));
        assertEquals(1, store.size());

        // 通知移除即时吊销：不影响其他通知
        ReplyNonceStore.Record rOther = new ReplyNonceStore.Record(
                "com.tencent.mobileqq", 513, null, "李四", "private_1002", 1, t0 + 6000L);
        store.put("nonce-other", rOther, t0 + 6000L);
        assertEquals(2, store.size());
        assertEquals(1, store.revokeByNotification("com.tencent.mobileqq", 512, null));
        assertNull(store.get("nonce-new", t0 + 7000L));
        assertNotNull(store.get("nonce-other", t0 + 7000L));
        assertEquals(1, store.size());

        // 容量上限 64 条（LRU 淘汰）
        store.clear();
        for (int i = 0; i < 70; i++) {
            ReplyNonceStore.Record ri = new ReplyNonceStore.Record(
                    "com.tencent.mobileqq", 1000 + i, null, "U" + i, "", 1, t0 + i);
            store.put("n-" + i, ri, t0 + i);
        }
        assertEquals(64, store.size());
        assertNull(store.get("n-0", t0 + 100));
        assertNull(store.get("n-5", t0 + 100));
        assertNotNull(store.get("n-6", t0 + 100));
        assertNotNull(store.get("n-69", t0 + 100));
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
