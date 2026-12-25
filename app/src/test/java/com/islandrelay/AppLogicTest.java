package com.islandrelay;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * 纯 JVM 逻辑单元测试：
 * 覆盖 PendingReplyQueue 容量与 TTL、ChannelAuth 探查解析、IslandTheme XML 解析与看门狗脚本安全不变式。
 */
public class AppLogicTest {

    @Test
    public void pendingReplyQueue_storesAndPreservesNullCharText() {
        IslandContent.PendingReplyQueue q = new IslandContent.PendingReplyQueue(
                IslandContent.MAX_PENDING_REPLIES, IslandContent.PENDING_REPLY_TTL_MS);
        long t0 = 1_000_000L;
        String textWithNul = "你好\u0000世界";
        q.put("relay-qq-1", new IslandContent.PendingReply(textWithNul, "张三", "private_123", 1, t0), t0);
        assertEquals(1, q.size());

        IslandContent.PendingReply got = q.poll("relay-qq-1", t0 + 1000L);
        assertNotNull(got);
        assertEquals(textWithNul, got.text);
        assertEquals("张三", got.conv);
        assertEquals("private_123", got.hint);
        assertEquals(1, got.chatTypeHint);
        assertEquals(0, q.size());
        assertNull(q.poll("relay-qq-1", t0 + 2000L));
    }

    @Test
    public void pendingReplyQueue_enforcesCapacityEvictingOldest() {
        IslandContent.PendingReplyQueue q = new IslandContent.PendingReplyQueue(16, 60_000L);
        long t0 = 10_000L;
        for (int i = 0; i < 20; i++) {
            q.put("id-" + i, new IslandContent.PendingReply("msg-" + i, "conv-" + i, null, 0, t0 + i), t0 + i);
        }
        assertEquals(16, q.size());
        // 最旧的 id-0..id-3 应已被淘汰
        for (int i = 0; i < 4; i++) {
            assertNull(q.poll("id-" + i, t0 + 25));
        }
        // 最新的 id-4..id-19 仍在队列中
        IslandContent.PendingReply kept = q.poll("id-4", t0 + 25);
        assertNotNull(kept);
        assertEquals("msg-4", kept.text);
        IslandContent.PendingReply newest = q.poll("id-19", t0 + 25);
        assertNotNull(newest);
        assertEquals("msg-19", newest.text);
    }

    @Test
    public void pendingReplyQueue_expiresEntriesAfterTtl() {
        IslandContent.PendingReplyQueue q = new IslandContent.PendingReplyQueue(16, 60_000L);
        long t0 = 50_000L;
        q.put("a", new IslandContent.PendingReply("hello", "A", null, 1, t0), t0);
        q.put("b", new IslandContent.PendingReply("world", "B", null, 2, t0 + 30_000L), t0 + 30_000L);

        // 恰好 60s 边界未过期
        assertNotNull(q.poll("a", t0 + 60_000L));

        // 超过 60s 自动过期
        q.put("c", new IslandContent.PendingReply("late", "C", null, 1, t0), t0);
        assertNull(q.poll("c", t0 + 60_001L));
        // b 此时仅过了 30_001ms，仍然有效
        IslandContent.PendingReply b = q.poll("b", t0 + 60_001L);
        assertNotNull(b);
        assertEquals("world", b.text);
    }

    @Test
    public void channelAuth_parseProbeAndPort() {
        String tok = "abc123XYZ_-0123456789abcdefghijklmnopqrstuv";
        ChannelAuth.ProbeState st = ChannelAuth.parseProbe(tok + "|47722|" + tok + "|47722|");
        assertNotNull(st);
        assertEquals(tok, st.qqToken);
        assertEquals(47722, st.qqPort);
        assertTrue(st.matchesSysui(tok, 47722));
        assertFalse(st.matchesSysui(tok, 47721));
        assertFalse(st.matchesSysui("other", 47722));

        // SystemUI 缺失或含多余脏行均视为不匹配
        ChannelAuth.ProbeState missing = ChannelAuth.parseProbe(tok + "|47721|||");
        assertNotNull(missing);
        assertFalse(missing.matchesSysui(tok, 47721));

        ChannelAuth.ProbeState extra = ChannelAuth.parseProbe(tok + "|47721|" + tok + "|47721|junk");
        assertNotNull(extra);
        assertFalse(extra.matchesSysui(tok, 47721));

        assertNull(ChannelAuth.parseProbe(null));
        assertNull(ChannelAuth.parseProbe("broken-line"));

        // 端口解析与非法值回落
        assertEquals(47721, ChannelAuth.parsePort(null));
        assertEquals(47721, ChannelAuth.parsePort(""));
        assertEquals(47721, ChannelAuth.parsePort("abc"));
        assertEquals(47721, ChannelAuth.parsePort("70000"));
        assertEquals(47723, ChannelAuth.parsePort(" 47723 "));
    }

    @Test
    public void islandTheme_parseXmlStringUnescapesEntities() {
        String xml = "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n"
                + "<map>\n"
                + "    <string name=\"feature_status_style\">v1;radius=24.0&amp;tag=&quot;&lt;ok&gt;&quot;</string>\n"
                + "</map>\n";
        assertEquals("v1;radius=24.0&tag=\"<ok>\"",
                IslandTheme.parseXmlString(xml, "feature_status_style"));
        assertNull(IslandTheme.parseXmlString(xml, "missing_key"));
        assertNull(IslandTheme.parseXmlString("", "feature_status_style"));
        assertNull(IslandTheme.parseXmlString(null, "feature_status_style"));
    }

    @Test
    public void watchdogScript_guardsEmptyUidMultiPidAndAstraTaskRemoval() {
        String script = SetupActivity.buildWatchdogScript("com.islandrelay", "10045", "", "");
        assertTrue(script.contains("[ -n \"$APP_UID\" ]"));
        assertTrue(script.contains("[ -n \"$QQ_UID\" ]"));
        assertTrue(script.contains("[ -n \"$ASTRA_UID\" ]"));
        assertTrue(script.contains("for p in $P; do echo -900 > /proc/$p/oom_score_adj 2>/dev/null; done"));
        assertTrue(script.contains("for p in $AP; do echo -900 > /proc/$p/oom_score_adj 2>/dev/null; done"));
        assertFalse(script.contains("/proc/$P/oom_score_adj"));
        assertFalse(script.contains("/proc/$AP/oom_score_adj"));
        assertTrue(script.contains("if content query --uri content://com.astraflow.tool.proxy"));
        assertTrue(script.contains("PREV_TID="));
        assertTrue(script.contains("if [ -z \"$PREV_TID\" ]"));

        String wd = "/data/adb/service.d/01-islandrelay-watchdog.sh";
        String install = SetupActivity.buildWatchdogInstallCmd(wd, "ZHVtbXk=");
        assertTrue(install.contains("$2==\"sh\" || $2==\"/system/bin/sh\""));
        assertTrue(install.contains("$1!=self"));
    }
}
