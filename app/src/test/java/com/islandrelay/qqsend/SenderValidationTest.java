package com.islandrelay.qqsend;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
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
        assertFalse(Sender.isValidPeerUid(1, "StarSeaTestNoSuchConv"));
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
}
