package com.islandrelay.qqsend;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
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
        String conflict = "param_notifyid=513;key_peerId=u_bob45678;key_chat_type=1;";

        NotifIntentStore.rememberIntent(alice, T0);
        NotifIntentStore.bindNotification(512, "Alice", "hi", T0, T0 + 10);

        // 1) 同标题后续通知期间穿插无 param_notifyid 的不相关 intent -> 不覆盖 512 的精确映射
        NotifIntentStore.rememberIntent(unrelated, T0 + 100);
        NotifIntentStore.bindNotification(512, "Alice", "second", T0 + 100, T0 + 120);
        assertEquals(alice, NotifIntentStore.lookup(512, "Alice", null, T0 + 130));
        assertEquals("Alice", NotifIntentStore.boundTitleForTest(512));
        assertTrue(NotifIntentStore.isExactIdForTest(512));

        // 2) 新标题但 sLastExtras 携带冲突 param_notifyid=513 -> 不覆盖 512
        NotifIntentStore.rememberIntent(conflict, T0 + 200);
        NotifIntentStore.bindNotification(512, "Stranger", "hello", T0 + 200, T0 + 220);
        assertEquals(alice, NotifIntentStore.lookup(512, "Alice", null, T0 + 230));
        assertEquals("Alice", NotifIntentStore.boundTitleForTest(512));
        assertNull(NotifIntentStore.lookup(512, "Stranger", "hello", T0 + 230));

        // 3) 新标题且 sLastExtras 无 param_notifyid，但超过 3s 短窗 -> 不覆盖 512
        NotifIntentStore.rememberIntent(unrelated, T0 + 300);
        NotifIntentStore.bindNotification(512, "Stranger", "late",
                T0 + 300, T0 + 300 + NotifIntentStore.FALLBACK_WINDOW_MS + 1);
        assertEquals(alice, NotifIntentStore.lookup(512, "Alice", null, T0 + 5000));
        assertEquals("Alice", NotifIntentStore.boundTitleForTest(512));
        assertTrue(NotifIntentStore.isExactIdForTest(512));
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

    @Test
    public void colonTitles_doNotCrossTalkBetweenGroups() {
        String fe = "param_notifyid=701;key_peerId=11111111;key_chat_type=2;";
        String be = "param_notifyid=702;key_peerId=22222222;key_chat_type=2;";

        NotifIntentStore.rememberIntent(fe, T0);
        NotifIntentStore.bindNotification(701, "项目组:前端(2条新消息)", "提测了", T0, T0 + 10);
        NotifIntentStore.rememberIntent(be, T0 + 20);
        NotifIntentStore.bindNotification(702, "项目组:后端(5条新消息)", "接口好了", T0 + 20, T0 + 30);

        assertEquals("项目组:前端", NotifIntentStore.boundTitleForTest(701));
        assertEquals("项目组:后端", NotifIntentStore.boundTitleForTest(702));
        assertEquals(fe, NotifIntentStore.lookup(701, "项目组:前端", null, T0 + 40));
        assertEquals(be, NotifIntentStore.lookup(702, "项目组:后端", null, T0 + 40));
        assertEquals(fe, NotifIntentStore.lookup("项目组:前端(1条新消息)", "提测了"));
        assertEquals(be, NotifIntentStore.lookup("项目组:后端", "接口好了"));
        // id 701 查「项目组:后端」不应命中前端，而应走标题匹配到后端
        assertEquals(be, NotifIntentStore.lookup(701, "项目组:后端", "接口好了", T0 + 40));
    }

    @Test
    public void exactMapping_backfillsTitleWithin60sWindowUnlessReuseSign() {
        String alice = "param_notifyid=801;key_peerId=u_alice801;key_chat_type=1;";
        String bob = "param_notifyid=802;key_peerId=u_bob80200;key_chat_type=1;";

        // 1) 中途被另一条带不同 param_notifyid 的 intent 刷走 sLastExtras，45s 后仍允许在 60s 精确窗补录标题
        NotifIntentStore.rememberIntent(alice, T0);
        NotifIntentStore.rememberIntent(bob, T0 + 20);
        NotifIntentStore.bindNotification(801, "Alice", "迟到的通知", T0, T0 + 45_000L);
        assertEquals("Alice", NotifIntentStore.boundTitleForTest(801));
        assertEquals(alice, NotifIntentStore.lookup(801, "Alice", "迟到的通知", T0 + 45_010L));

        // 2) 超过 60s 精确窗：不再补录标题
        String late = "param_notifyid=803;key_peerId=u_late8030;key_chat_type=1;";
        NotifIntentStore.rememberIntent(late, T0);
        NotifIntentStore.rememberIntent(bob, T0 + 20);
        NotifIntentStore.bindNotification(803, "LateUser", "msg", T0,
                T0 + NotifIntentStore.EXACT_WINDOW_MS + 1);
        assertNull(NotifIntentStore.boundTitleForTest(803));

        // 3) 建档后出现无 param_notifyid 的新会话复用迹象（at > idAt 且在 3s 短窗内）：拒绝把新标题误贴到旧精确建档
        String orig = "param_notifyid=804;key_peerId=u_orig8040;key_chat_type=1;";
        String unboundNew = "key_peerId=u_new80400;key_chat_type=1;";
        NotifIntentStore.rememberIntent(orig, T0);
        NotifIntentStore.rememberIntent(unboundNew, T0 + 10_000L);
        NotifIntentStore.bindNotification(804, "NewConv", "hi", T0 + 10_000L, T0 + 10_050L);
        assertNull(NotifIntentStore.boundTitleForTest(804));
    }

    @Test
    public void unboundLookup_trustsOnlyFreshExactIdAndSkipsAfterWindow() {
        String alice = "param_notifyid=901;key_peerId=u_alice901;key_chat_type=1;";
        String bob = "param_notifyid=902;key_peerId=u_bob90200;key_chat_type=1;";

        // 901 仅通过 rememberIntent 精确建档，尚未 bindNotification（sTitleById[901] == null）
        NotifIntentStore.rememberIntent(alice, T0);
        // 902 正常建档绑定 Bob（供超窗后验证标题匹配回退）
        NotifIntentStore.rememberIntent(bob, T0 + 10);
        NotifIntentStore.bindNotification(902, "Bob", "hello", T0 + 10, T0 + 20);

        // 5000ms 短窗内允许采信精确建档的 901
        assertEquals(alice, NotifIntentStore.lookup(901, "Alice", null,
                T0 + NotifIntentStore.UNBOUND_EXACT_LOOKUP_WINDOW_MS));

        // 超过 5000ms 仍无标题确认：不再盲信 sById[901]，跳过 id 分支走标题匹配
        assertNull(NotifIntentStore.lookup(901, "Alice", null,
                T0 + NotifIntentStore.UNBOUND_EXACT_LOOKUP_WINDOW_MS + 1));
        assertEquals(bob, NotifIntentStore.lookup(901, "Bob", "hello",
                T0 + NotifIntentStore.UNBOUND_EXACT_LOOKUP_WINDOW_MS + 1));

        // 非精确建档且无标题的 id（如空标题兜底绑定 903）绝不允许在 lookup 中被盲信
        String noId = "key_peerId=u_noid9030;key_chat_type=1;";
        NotifIntentStore.rememberIntent(noId, T0 + 100);
        NotifIntentStore.bindNotification(903, "", "sys", T0 + 100, T0 + 110);
        assertNull(NotifIntentStore.boundTitleForTest(903));
        assertNull(NotifIntentStore.lookup(903, "AnyOne", null, T0 + 120));
    }

    @Test
    public void exactIdReusedByNewTitleWithoutNotifyId_clearsExactAndUpdatesMapping() {
        String alice = "param_notifyid=512;key_peerId=u_alice512;key_chat_type=1;";
        String charlie = "key_peerId=u_charlie5;key_chat_type=1;";
        String dave = "key_peerId=u_dave5120;key_chat_type=1;";

        // 512 最初属于精确建档的 Alice
        NotifIntentStore.rememberIntent(alice, T0);
        NotifIntentStore.bindNotification(512, "Alice", "hi", T0, T0 + 10);
        assertTrue(NotifIntentStore.isExactIdForTest(512));
        assertEquals("Alice", NotifIntentStore.boundTitleForTest(512));

        // QQ 将 512 复用给无 param_notifyid 的新会话 Charlie（3s 短窗内）
        NotifIntentStore.rememberIntent(charlie, T0 + 5_000L);
        NotifIntentStore.bindNotification(512, "Charlie", "你好", T0 + 5_000L, T0 + 5_050L);

        // 必须清除 sExactIds 并更新为 Charlie，绝不永久阻塞
        assertFalse(NotifIntentStore.isExactIdForTest(512));
        assertEquals("Charlie", NotifIntentStore.boundTitleForTest(512));
        assertEquals(charlie, NotifIntentStore.lookup(512, "Charlie", "你好", T0 + 5_100L));
        // 原 Alice 仍可通过标题匹配找回
        assertEquals(alice, NotifIntentStore.lookup(512, "Alice", "hi", T0 + 5_100L));

        // 后续 512 再次被无 param_notifyid 的 Dave 复用，也应正常更新
        NotifIntentStore.rememberIntent(dave, T0 + 10_000L);
        NotifIntentStore.bindNotification(512, "Dave", "在吗", T0 + 10_000L, T0 + 10_030L);
        assertFalse(NotifIntentStore.isExactIdForTest(512));
        assertEquals("Dave", NotifIntentStore.boundTitleForTest(512));
        assertEquals(dave, NotifIntentStore.lookup(512, "Dave", "在吗", T0 + 10_050L));
    }
}
