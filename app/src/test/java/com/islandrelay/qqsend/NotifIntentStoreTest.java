package com.islandrelay.qqsend;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

/**
 * NotifIntentStore 纯 JVM 单元测试：
 * 覆盖并发不串话、精确映射防覆盖、短时间窗、id 复用严格标题校验、淘汰同步防泄漏与空标题防御。
 */
public class NotifIntentStoreTest {

    private static final long T0 = 1_700_000_000_000L;

    @Before
    public void setUp() {
        NotifIntentStore.resetForTest();
    }

    @Test
    public void concurrentNotifications_doNotCrossTalk() {
        String alice = "param_notifyid=512;key_peerId=u_alice123;key_peerUin=10001;key_chat_type=1;";
        String bob = "param_notifyid=513;key_peerId=u_bob45678;key_peerUin=10002;key_chat_type=1;";

        // 并发交错：A 与 B 相继调用 rememberIntent，随后 A 先调 bindNotification（此时 sLastExtras 已被 B 刷新）
        NotifIntentStore.rememberIntent(alice, T0);
        NotifIntentStore.rememberIntent(bob, T0 + 20);
        NotifIntentStore.bindNotification(512, "Alice", "你好", T0, T0 + 30);
        NotifIntentStore.bindNotification(513, "Bob", "在吗", T0 + 20, T0 + 40);

        assertEquals(alice, NotifIntentStore.lookup(512, "Alice", "你好"));
        assertEquals(bob, NotifIntentStore.lookup(513, "Bob", "在吗"));
        // 标题查询也必须严格对应各自会话，绝不串话
        assertEquals(alice, NotifIntentStore.lookup("Alice", "你好"));
        assertEquals(bob, NotifIntentStore.lookup("Bob", "在吗"));
    }

    @Test
    public void exactMapping_cannotBeOverwrittenByUnrelatedLastExtras() {
        String alice = "param_notifyid=512;key_peerId=u_alice123;key_chat_type=1;";
        String unrelated = "key_peerId=u_stranger9;key_chat_type=1;";

        NotifIntentStore.rememberIntent(alice, T0);
        NotifIntentStore.bindNotification(512, "Alice", "hi", T0, T0 + 10);

        // 后续捕获一条无 param_notifyid 的不相关 intent，再尝试绑定到 512
        NotifIntentStore.rememberIntent(unrelated, T0 + 100);
        NotifIntentStore.bindNotification(512, "Stranger", "hello", T0 + 100, T0 + 120);

        // 512 的精确映射和已绑定标题必须保持为 Alice，不被覆盖
        assertEquals(alice, NotifIntentStore.lookup(512, "Alice", null));
        assertEquals("Alice", NotifIntentStore.boundTitleForTest(512));
        assertNull(NotifIntentStore.lookup(512, "Stranger", "hello"));
    }

    @Test
    public void unboundId_rejectsLastExtrasBelongingToDifferentNotifyId() {
        String bob = "param_notifyid=513;key_peerId=u_bob45678;key_chat_type=1;";
        NotifIntentStore.rememberIntent(bob, T0);

        // 512 尚未精确建档，但 sLastExtras 明确属于 513 -> 必须拒绝绑定
        NotifIntentStore.bindNotification(512, "Alice", "hi", T0, T0 + 10);

        assertNull(NotifIntentStore.lookup(512, "Alice", "hi"));
        assertNull(NotifIntentStore.lookup("Alice", "hi"));
    }

    @Test
    public void fallbackWithoutNotifyId_enforcesShortWindow() {
        String noIdExtras = "key_peerId=u_fallback1;key_chat_type=1;";
        NotifIntentStore.rememberIntent(noIdExtras, T0);

        // 3000ms 内且目标 id 尚未精确建档：允许兜底绑定
        NotifIntentStore.bindNotification(600, "FriendA", "msg1", T0,
                T0 + NotifIntentStore.FALLBACK_WINDOW_MS);
        assertEquals(noIdExtras, NotifIntentStore.lookup(600, "FriendA", "msg1"));

        // 超过 3000ms：拒绝绑定，防止陈旧 intent 串到新通知
        NotifIntentStore.bindNotification(601, "FriendB", "msg2", T0,
                T0 + NotifIntentStore.FALLBACK_WINDOW_MS + 1);
        assertNull(NotifIntentStore.lookup(601, "FriendB", "msg2"));
        assertNull(NotifIntentStore.lookup("FriendB", "msg2"));
    }

    @Test
    public void idReuse_strictlyVerifiesTitleBeforeUsingIdMap() {
        String alice = "param_notifyid=512;key_peerId=u_alice123;key_chat_type=1;";
        String bob = "param_notifyid=514;key_peerId=u_bob45678;key_chat_type=1;";

        NotifIntentStore.rememberIntent(alice, T0);
        NotifIntentStore.bindNotification(512, "Alice", "hello", T0, T0 + 10);
        NotifIntentStore.rememberIntent(bob, T0 + 50);
        NotifIntentStore.bindNotification(514, "Bob", "world", T0 + 50, T0 + 60);

        // 同标题（含未读后缀归一化）命中 id 映射
        assertEquals(alice, NotifIntentStore.lookup(512, "Alice(2条新消息)", null));

        // 512 被 QQ 复用给 Bob：标题不一致，严格跳过 id=512 映射，转走标题查找命中 Bob
        assertEquals(bob, NotifIntentStore.lookup(512, "Bob", "world"));

        // 512 被复用给未记录的 Charlie：跳过 id=512，返回 null（绝不误发给 Alice）
        assertNull(NotifIntentStore.lookup(512, "Charlie", "hi"));

        // id=512 已有标题记录，但查询标题为空：严格比对不通过，直接跳过且不回退模糊匹配
        assertNull(NotifIntentStore.lookup(512, "", null));
        assertNull(NotifIntentStore.lookup(512, null, "hello"));
    }

    @Test
    public void emptyTitle_neverFallsBackToPrefixPipeWildcard() {
        String alice = "param_notifyid=512;key_peerId=u_alice123;key_chat_type=1;";
        NotifIntentStore.rememberIntent(alice, T0);
        NotifIntentStore.bindNotification(512, "Alice", "好的", T0, T0 + 10);

        // 也尝试绑定空标题通知，确认不会在 sByNotif 中留下 "|" 污染条目
        String emptyNotif = "key_peerId=u_empty001;key_chat_type=1;";
        NotifIntentStore.rememberIntent(emptyNotif, T0 + 20);
        NotifIntentStore.bindNotification(515, "", "系统消息", T0 + 20, T0 + 30);

        assertNull(NotifIntentStore.lookup("", "好的"));
        assertNull(NotifIntentStore.lookup("   ", "系统消息"));
        assertNull(NotifIntentStore.lookup(null, "好的"));
        assertNull(NotifIntentStore.lookup(0, "", ""));
        assertNull(NotifIntentStore.lookup(0, null, null));
    }

    @Test
    public void eviction_removesEvictedIdsFromTitleMapToo() {
        int total = NotifIntentStore.MAX + 36;
        for (int i = 1; i <= total; i++) {
            long ts = T0 + i * 10L;
            String extras = "param_notifyid=" + i + ";key_peerId=u_user00" + i + ";key_chat_type=1;";
            NotifIntentStore.rememberIntent(extras, ts);
            NotifIntentStore.bindNotification(i, "User" + i, "msg" + i, ts, ts + 1);
        }

        assertEquals(NotifIntentStore.MAX, NotifIntentStore.byIdSizeForTest());
        assertEquals(NotifIntentStore.MAX, NotifIntentStore.titleByIdSizeForTest());

        // 最早的 36 个 id 已被淘汰，sTitleById 必须同步清理无残留
        for (int i = 1; i <= 36; i++) {
            assertNull("evicted id " + i + " should be removed from sTitleById",
                    NotifIntentStore.boundTitleForTest(i));
        }
        // 最近保留的 64 个 id 仍可正常命中
        for (int i = 37; i <= total; i++) {
            assertEquals("User" + i, NotifIntentStore.boundTitleForTest(i));
            String hit = NotifIntentStore.lookup(i, "User" + i, "msg" + i);
            assertTrue(hit != null && hit.contains("u_user00" + i));
        }
    }
}
