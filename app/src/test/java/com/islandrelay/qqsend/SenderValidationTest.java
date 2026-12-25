package com.islandrelay.qqsend;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;

public class SenderValidationTest {

    @Test
    public void acceptsFriendUid() {
        assertTrue(Sender.isValidPeerUid(1, "u_abcdef123456"));
        assertTrue(Sender.isValidPeerUid(1, "u_A1b2_C3-d4"));
        assertTrue(Sender.isValidPeerUid(1, "u_ab+c/d="));
        // 最小合法长度：u_ + 4 字符 = 6 字符
        assertTrue(Sender.isValidPeerUid(1, "u_abcd"));
        // 最大合法长度：128 字符（u_ + 126 字符）
        StringBuilder maxUid = new StringBuilder("u_");
        for (int i = 0; i < 126; i++) maxUid.append('a');
        assertEquals(128, maxUid.length());
        assertTrue(Sender.isValidPeerUid(1, maxUid.toString()));
    }

    @Test
    public void acceptsGroupNumber() {
        assertTrue(Sender.isValidPeerUid(2, "12345"));
        assertTrue(Sender.isValidPeerUid(2, "123456789012345"));
    }

    @Test
    public void rejectsRawTitlesAndMalformedUid() {
        assertFalse(Sender.isValidPeerUid(1, null));
        assertFalse(Sender.isValidPeerUid(1, ""));
        assertFalse(Sender.isValidPeerUid(1, "张三"));
        assertFalse(Sender.isValidPeerUid(1, "AstralshoreTestNoSuchConv"));
        assertFalse(Sender.isValidPeerUid(1, "1234567890"));
        assertFalse(Sender.isValidPeerUid(1, "u_"));
        assertFalse(Sender.isValidPeerUid(1, "u_ab"));
        assertFalse(Sender.isValidPeerUid(1, "u_abc"));
        assertFalse(Sender.isValidPeerUid(1, "u_abc def"));
        assertFalse(Sender.isValidPeerUid(1, "u_abc\ndef"));
        assertFalse(Sender.isValidPeerUid(1, "u_abc\n"));
        assertFalse(Sender.isValidPeerUid(1, "u_abc\r"));
        assertFalse(Sender.isValidPeerUid(1, "u_abc\tdef"));
        // 超过 128 字符上限（129 字符）
        StringBuilder tooLong = new StringBuilder("u_");
        for (int i = 0; i < 127; i++) tooLong.append('a');
        assertEquals(129, tooLong.length());
        assertFalse(Sender.isValidPeerUid(1, tooLong.toString()));

        assertFalse(Sender.isValidPeerUid(2, null));
        assertFalse(Sender.isValidPeerUid(2, ""));
        assertFalse(Sender.isValidPeerUid(2, "abcde"));
        assertFalse(Sender.isValidPeerUid(2, "1234"));
        assertFalse(Sender.isValidPeerUid(2, "1234567890123456"));
        assertFalse(Sender.isValidPeerUid(2, "12345 "));
        assertFalse(Sender.isValidPeerUid(2, "12345\n"));
        assertFalse(Sender.isValidPeerUid(2, "u_abcdef123456"));
    }

    @Test
    public void rejectsUnknownChatTypes() {
        assertFalse(Sender.isValidPeerUid(-1, "u_abcdef123456"));
        assertFalse(Sender.isValidPeerUid(0, "u_abcdef123456"));
        assertFalse(Sender.isValidPeerUid(0, "123456"));
        assertFalse(Sender.isValidPeerUid(3, "123456"));
    }

    @Test
    public void callbackWaiter_succeedsOnlyOnExplicitZeroResult() throws Exception {
        Sender.CallbackWaiter okWaiter = new Sender.CallbackWaiter();
        Thread t = new Thread(() -> {
            try { Thread.sleep(20); } catch (InterruptedException ignored) {}
            okWaiter.onCallback(new Object[]{0, "success"});
        });
        t.start();
        assertTrue(okWaiter.await(1000));
        t.join(1000);
        assertTrue(okWaiter.isCompleted());
        assertEquals(0, okWaiter.resultCode());
        assertEquals("success", okWaiter.errMsg());
        assertTrue(okWaiter.isSuccess());

        // 明确非 0 内核错误码必须判失败，不能被吞掉
        Sender.CallbackWaiter errWaiter = new Sender.CallbackWaiter();
        errWaiter.onCallback(new Object[]{5, "invalid msgId"});
        assertTrue(errWaiter.await(100));
        assertTrue(errWaiter.isCompleted());
        assertEquals(5, errWaiter.resultCode());
        assertEquals("invalid msgId", errWaiter.errMsg());
        assertFalse(errWaiter.isSuccess());

        // 二次回调不覆盖首次结果
        errWaiter.onCallback(new Object[]{0, "late-ok"});
        assertEquals(5, errWaiter.resultCode());
        assertFalse(errWaiter.isSuccess());

        // 无整型错误码的异常回调 fail-closed
        Sender.CallbackWaiter malformedWaiter = new Sender.CallbackWaiter();
        malformedWaiter.onCallback(new Object[]{"only-string"});
        assertTrue(malformedWaiter.isCompleted());
        assertFalse(malformedWaiter.isSuccess());

        // 超时未收到回调返回 false 且判失败
        Sender.CallbackWaiter timeoutWaiter = new Sender.CallbackWaiter();
        assertFalse(timeoutWaiter.await(40));
        assertFalse(timeoutWaiter.isCompleted());
        assertFalse(timeoutWaiter.isSuccess());
    }

    @Test
    public void matchUniqueRecentPeer_requiresExactUniqueMatch() {
        List<String[]> rows = Arrays.asList(
                new String[]{"张三", "", "u_zhangsan01"},
                new String[]{"张三丰", "", "u_zhangsanfeng"},
                new String[]{"大张三", "", "u_dazhangsan"},
                new String[]{"昵称A", "备注甲", "u_remark001"},
                new String[]{"重名会话", "", "u_dup000001"},
                new String[]{"重名会话", "", "u_dup000002"}
        );

        // 精确命中 peerName，不被“张三丰”/“大张三”前缀后缀干扰
        assertEquals("u_zhangsan01", Sender.matchUniqueRecentPeer(rows, "张三"));
        // 精确命中 remark
        assertEquals("u_remark001", Sender.matchUniqueRecentPeer(rows, "备注甲"));
        // 子串不模糊匹配
        assertNull(Sender.matchUniqueRecentPeer(rows, "张"));
        assertNull(Sender.matchUniqueRecentPeer(rows, "三丰"));
        // 多命中 fail-closed 返回 null
        assertNull(Sender.matchUniqueRecentPeer(rows, "重名会话"));
        // 同一 uid 重复出现不视为冲突
        List<String[]> dupSameUid = Arrays.asList(
                new String[]{"唯一人", "", "u_same00001"},
                new String[]{"唯一人", "唯一人", "u_same00001"}
        );
        assertEquals("u_same00001", Sender.matchUniqueRecentPeer(dupSameUid, "唯一人"));
        // 空列表与空 peer
        assertNull(Sender.matchUniqueRecentPeer(Collections.emptyList(), "张三"));
        assertNull(Sender.matchUniqueRecentPeer(rows, ""));
        assertNull(Sender.matchUniqueRecentPeer(rows, null));
    }

    @Test
    public void entryFromPiExtras_supportsDirectGroupAndPrivateLock() {
        // 群聊：key_chat_type=2 + key_peerId=群号（即使不在 recent 列表也能直接锁定）
        RecentProbe.Entry grpByPeerId = RecentProbe.entryFromPiExtras(
                "param_notifyid=520;key_chat_type=2;key_peerId=987654321;key_peerUin=987654321;",
                "测试群", 1700000000000L);
        assertNotNull(grpByPeerId);
        assertEquals(2, grpByPeerId.chatType);
        assertEquals("987654321", grpByPeerId.peerUid);
        assertEquals("987654321", grpByPeerId.contactId);
        assertEquals(987654321L, grpByPeerId.peerUin);
        assertEquals("测试群", grpByPeerId.peerName);
        assertEquals(1700000000000L, grpByPeerId.lastTime);

        // 群聊：只有 troop_uin（无 key_peerId / key_peerUin）
        RecentProbe.Entry grpByTroop = RecentProbe.entryFromPiExtras(
                "key_chat_type=2;troop_uin=12345678;",
                "开发群", 1700000001000L);
        assertNotNull(grpByTroop);
        assertEquals(2, grpByTroop.chatType);
        assertEquals("12345678", grpByTroop.peerUid);
        assertEquals(12345678L, grpByTroop.peerUin);

        // 群聊：群号非法（过短）fail-closed 返回 null
        assertNull(RecentProbe.entryFromPiExtras(
                "key_chat_type=2;key_peerId=123;", "短群号", 1700000002000L));

        // 私聊：合法 u_xxx
        RecentProbe.Entry priv = RecentProbe.entryFromPiExtras(
                "key_chat_type=1;key_peerId=u_alice12345;key_peerUin=10001;",
                "Alice", 1700000003000L);
        assertNotNull(priv);
        assertEquals(1, priv.chatType);
        assertEquals("u_alice12345", priv.peerUid);
        assertEquals(10001L, priv.peerUin);

        // 私聊：非合法 uid（如裸数字或畸形 u_）拒绝
        assertNull(RecentProbe.entryFromPiExtras(
                "key_chat_type=1;key_peerId=u_ab;key_peerUin=10001;", "Alice", 0L));
        assertNull(RecentProbe.entryFromPiExtras(
                "key_chat_type=1;key_peerId=10001;key_peerUin=10001;", "Alice", 0L));
    }

    /** 供 callSendMsg 反射单测用的假 MsgService（不依赖 QQ 宿主类）。 */
    public static final class FakeMsgService {
        private final Runnable onSend;
        private final boolean throwOnSend;

        FakeMsgService(Runnable onSend, boolean throwOnSend) {
            this.onSend = onSend;
            this.throwOnSend = throwOnSend;
        }

        public void sendMsg(long msgId, Object contact, ArrayList<Object> elements,
                            HashMap<Integer, Object> extra, Object callback) {
            if (throwOnSend) {
                throw new IllegalStateException("kernel boom");
            }
            if (onSend != null) {
                onSend.run();
            }
        }
    }

    public static final class NoSendMsgService {
        public void sendOther(long msgId) {}
    }

    @Test
    public void callSendMsg_distinguishesSuccessErrorAndTimeoutUnknown() {
        assertEquals(-2L, Sender.RESULT_TIMEOUT_UNKNOWN);
        ArrayList<Object> elems = new ArrayList<>();
        Object dummyContact = new Object();
        Object dummyCb = new Object();

        // 1) 回调返回 0 -> 返回 msgId
        Sender.CallbackWaiter okWaiter = new Sender.CallbackWaiter();
        FakeMsgService okSvc = new FakeMsgService(
                () -> okWaiter.onCallback(new Object[]{0, "ok"}), false);
        assertEquals(778899L, Sender.callSendMsg(okSvc, 778899L, dummyContact, elems, dummyCb, okWaiter, 200L));

        // 2) 回调明确返回非 0 -> 返回明确失败 -1L
        Sender.CallbackWaiter errWaiter = new Sender.CallbackWaiter();
        FakeMsgService errSvc = new FakeMsgService(
                () -> errWaiter.onCallback(new Object[]{5, "invalid"}), false);
        assertEquals(-1L, Sender.callSendMsg(errSvc, 778899L, dummyContact, elems, dummyCb, errWaiter, 200L));

        // 3) sendMsg 已调用但回调超时未回传 -> 返回 RESULT_TIMEOUT_UNKNOWN (-2L)，绝不坍缩为 -1L
        Sender.CallbackWaiter timeoutWaiter = new Sender.CallbackWaiter();
        FakeMsgService timeoutSvc = new FakeMsgService(null, false);
        assertEquals(Sender.RESULT_TIMEOUT_UNKNOWN,
                Sender.callSendMsg(timeoutSvc, 778899L, dummyContact, elems, dummyCb, timeoutWaiter, 40L));

        // 4) sendMsg 反射调用抛异常 -> 明确失败 -1L
        Sender.CallbackWaiter throwWaiter = new Sender.CallbackWaiter();
        FakeMsgService throwSvc = new FakeMsgService(null, true);
        assertEquals(-1L, Sender.callSendMsg(throwSvc, 778899L, dummyContact, elems, dummyCb, throwWaiter, 40L));

        // 5) 未找到 5 参 sendMsg 方法 -> 明确失败 -1L
        Sender.CallbackWaiter missingWaiter = new Sender.CallbackWaiter();
        assertEquals(-1L, Sender.callSendMsg(new NoSendMsgService(), 778899L, dummyContact, elems, dummyCb, missingWaiter, 40L));
    }

    @Test
    public void normalizeConvName_stripsUnreadSuffixAndPreservesColons() {
        assertEquals("张三", Sender.normalizeConvName("张三(2条新消息)"));
        assertEquals("项目组:前端", Sender.normalizeConvName("项目组:前端(12条新消息)"));
        assertEquals("研发：后端", Sender.normalizeConvName("  研发：后端（3条新消息） "));
        assertEquals("", Sender.normalizeConvName(null));
    }

    private static RecentProbe.Entry entry(int chatType, String peerName, String remark,
                                           String peerUid, long peerUin, long id, String contactId) {
        RecentProbe.Entry e = new RecentProbe.Entry();
        e.chatType = chatType;
        e.peerName = peerName;
        e.remark = remark;
        e.peerUid = peerUid;
        e.peerUin = peerUin;
        e.id = id;
        e.contactId = contactId;
        return e;
    }

    @Test
    public void recentProbeFindIn_failClosedOnAmbiguousAndMatchesPrivatePeerUin() {
        RecentProbe.Entry f1 = entry(1, "重名好友", "", "u_friend_001", 10001001L, 0L, "9001");
        RecentProbe.Entry f2 = entry(1, "重名好友", "", "u_friend_002", 10002002L, 0L, "9002");
        RecentProbe.Entry g1 = entry(2, "重名会话", "", "88880001", 88880001L, 88880001L, "88880001");
        RecentProbe.Entry f3 = entry(1, "重名会话", "", "u_friend_003", 10003003L, 0L, "9003");
        RecentProbe.Entry remarkOnly = entry(1, "昵称X", "备注老王", "u_laowang01", 10004004L, 0L, "9004");
        List<RecentProbe.Entry> list = Arrays.asList(f1, f2, g1, f3, remarkOnly);

        // 1) 重名且无 hint，即使给 chatTypeHint=1 仍剩 2 条 -> 必须 fail-closed 返回 null（绝不 return matches.get(0)）
        assertNull(RecentProbe.findIn(list, "重名好友", null, 0));
        assertNull(RecentProbe.findIn(list, "重名好友", null, 1));
        assertNull(RecentProbe.findIn(list, "重名好友", "private_99999999", 1));
        assertNull(RecentProbe.findIn(list, "重名好友", "private_0", 1));

        // 2) private_<uin> 必须能命中 e.peerUin（即使 e.id == 0 且 peerUid 为 u_xxx）
        RecentProbe.Entry hitF2 = RecentProbe.findIn(list, "重名好友", "private_10002002", 1);
        assertNotNull(hitF2);
        assertEquals("u_friend_002", hitF2.peerUid);

        // 3) group_<群号> 精准命中群聊
        RecentProbe.Entry hitG1 = RecentProbe.findIn(list, "重名会话", "group_88880001", 0);
        assertNotNull(hitG1);
        assertEquals(2, hitG1.chatType);
        assertEquals("88880001", hitG1.peerUid);

        // 4) 同名一私聊一群聊：chatTypeHint 过滤后唯一命中
        RecentProbe.Entry hitF3 = RecentProbe.findIn(list, "重名会话", null, 1);
        assertNotNull(hitF3);
        assertEquals("u_friend_003", hitF3.peerUid);

        // 5) 备注名唯一命中
        RecentProbe.Entry hitRemark = RecentProbe.findIn(list, "备注老王", null, 0);
        assertNotNull(hitRemark);
        assertEquals("u_laowang01", hitRemark.peerUid);
    }

    @Test
    public void recentProbeMatchByPiUin_enforcesChatTypeSanity() {
        RecentProbe.Entry grp = entry(2, "某群", "", "12345678", 12345678L, 12345678L, "12345678");
        RecentProbe.Entry priv = entry(1, "某好友", "", "u_same_num01", 12345678L, 12345678L, "9999");

        // 私聊 peerUin 绝不误匹群聊
        assertNull(RecentProbe.matchByPiUin(
                Collections.singletonList(grp),
                "key_chat_type=1;key_peerUin=12345678;"));
        // 无 key_chat_type 但带私聊 key_peerId=u_xxx，同样绝不误匹群聊
        assertNull(RecentProbe.matchByPiUin(
                Collections.singletonList(grp),
                "key_peerId=u_same_num01;key_peerUin=12345678;"));
        // 群聊 peerUin 绝不误匹私聊
        assertNull(RecentProbe.matchByPiUin(
                Collections.singletonList(priv),
                "key_chat_type=2;key_peerUin=12345678;"));

        // 同时存在同号私聊和群聊时，各自按 chatType 精准命中
        List<RecentProbe.Entry> both = Arrays.asList(grp, priv);
        RecentProbe.Entry gotPriv = RecentProbe.matchByPiUin(both, "key_chat_type=1;key_peerUin=12345678;");
        assertNotNull(gotPriv);
        assertEquals(1, gotPriv.chatType);
        assertEquals("u_same_num01", gotPriv.peerUid);

        RecentProbe.Entry gotGrp = RecentProbe.matchByPiUin(both, "key_chat_type=2;key_peerUin=12345678;");
        assertNotNull(gotGrp);
        assertEquals(2, gotGrp.chatType);
        assertEquals("12345678", gotGrp.peerUid);

        // 既无 chatType 又无 uid 线索且同时存在私聊/群聊 -> 歧义 fail-closed
        assertNull(RecentProbe.matchByPiUin(both, "key_peerUin=12345678;"));
    }

    public static final class FakeResolvableLazy {
        private final Object target;
        FakeResolvableLazy(Object target) { this.target = target; }
        public Object getValue() { return target; }
    }

    public static final class FakeBrokenLazy {
        @SuppressWarnings("unused")
        private final Object value = null;
    }

    @Test
    public void lazyUnwrap_returnsNullWhenUnwrapFails() {
        assertNull(Lazy.unwrap(null));

        String plain = "real-service";
        assertEquals(plain, Lazy.unwrap(plain));
        assertEquals(plain, Lazy.unwrap(new FakeResolvableLazy(plain)));
        assertNull(Lazy.unwrap(new FakeBrokenLazy()));
    }
}
