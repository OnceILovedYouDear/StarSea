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
        ChannelAuth.ProbeState st = ChannelAuth.parseProbe(
                tok + "|47722|" + tok + "|47722||10375:600|10158:600");
        assertNotNull(st);
        assertEquals(tok, st.qqToken);
        assertEquals(47722, st.qqPort);
        assertTrue(st.matchesQq(tok, "10375"));
        assertFalse(st.matchesQq(tok, "10376"));
        assertTrue(st.matchesSysui(tok, 47722));
        assertTrue(st.matchesSysui(tok, 47722, "10158"));
        assertFalse(st.matchesSysui(tok, 47722, "10000"));
        assertFalse(st.matchesSysui(tok, 47721));
        assertFalse(st.matchesSysui("other", 47722));

        // 权限非 600 或属主不符均触发重写自愈
        ChannelAuth.ProbeState badMode = ChannelAuth.parseProbe(
                tok + "|47721|" + tok + "|47721||10375:644|10158:666");
        assertNotNull(badMode);
        assertFalse(badMode.matchesQq(tok, "10375"));
        assertFalse(badMode.matchesSysui(tok, 47721, "10158"));

        // 0600 同样被视为合法 600 权限
        ChannelAuth.ProbeState octalMode = ChannelAuth.parseProbe(
                tok + "|47721|" + tok + "|47721||10375:0600|10158:0600");
        assertNotNull(octalMode);
        assertTrue(octalMode.matchesQq(tok, "10375"));
        assertTrue(octalMode.matchesSysui(tok, 47721, "10158"));

        // SystemUI 缺失或含多余脏行均视为不匹配
        ChannelAuth.ProbeState missing = ChannelAuth.parseProbe(tok + "|47721|||");
        assertNotNull(missing);
        assertFalse(missing.matchesQq(tok, "10375"));
        assertFalse(missing.matchesSysui(tok, 47721));
        assertFalse(missing.matchesSysui(tok, 47721, "10158"));

        ChannelAuth.ProbeState extra = ChannelAuth.parseProbe(
                tok + "|47721|" + tok + "|47721|junk|10375:600|10158:600");
        assertNotNull(extra);
        assertFalse(extra.matchesSysui(tok, 47721));
        assertFalse(extra.matchesSysui(tok, 47721, "10158"));

        assertNull(ChannelAuth.parseProbe(null));
        assertNull(ChannelAuth.parseProbe("broken-line"));

        // 端口解析与非法值回落
        assertEquals(47721, ChannelAuth.parsePort(null));
        assertEquals(47721, ChannelAuth.parsePort(""));
        assertEquals(47721, ChannelAuth.parsePort("abc"));
        assertEquals(47721, ChannelAuth.parsePort("70000"));
        assertEquals(47723, ChannelAuth.parsePort(" 47723 "));

        // 动态多用户路径与探查命令 stat -c '%u:%a' 校验
        assertEquals("/data/user/0/com.tencent.mobileqq/files", ChannelAuth.qqFiles(0));
        assertEquals("/data/user/10/com.tencent.mobileqq/files", ChannelAuth.qqFiles(10));
        assertEquals("/data/user_de/0/com.android.systemui/files", ChannelAuth.sysuiFiles(0));
        assertEquals("/data/user_de/10/com.android.systemui/files", ChannelAuth.sysuiFiles(10));
        assertEquals("/data/user/10/com.islandrelay/files", ChannelAuth.appFilesDir(10));
        String probeCmd = ChannelAuth.buildProbeCmd(10);
        assertTrue(probeCmd.contains("/data/user/10/com.tencent.mobileqq/files/.ilr_t"));
        assertTrue(probeCmd.contains("/data/user_de/10/com.android.systemui/files/.islandrelay_channel"));
        assertTrue(probeCmd.contains("stat -c '%u:%a'"));
    }

    @Test
    public void islandTheme_parseXmlStringUnescapesEntities() {
        String xml = "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n"
                + "<map>\n"
                + "    <string name=\"feature_status_style\">v1;radius=24.0&amp;tag=&quot;&lt;ok&gt;&quot;&amp;note=&apos;hi&apos;</string>\n"
                + "    <string name=\"double_encoded\">&amp;lt;stay&amp;gt;&amp;quot;&amp;apos;</string>\n"
                + "</map>\n";
        assertEquals("v1;radius=24.0&tag=\"<ok>\"&note='hi'",
                IslandTheme.parseXmlString(xml, "feature_status_style"));
        // &amp; 最后解码，绝不把 &amp;lt; 二次解码成 <
        assertEquals("&lt;stay&gt;&quot;&apos;",
                IslandTheme.parseXmlString(xml, "double_encoded"));
        assertNull(IslandTheme.parseXmlString(xml, "missing_key"));
        assertNull(IslandTheme.parseXmlString("", "feature_status_style"));
        assertNull(IslandTheme.parseXmlString(null, "feature_status_style"));

        assertEquals("/data/user/0/com.astraflow.tool/shared_prefs/", IslandTheme.hostPrefsDir(0));
        assertEquals("/data/user/10/com.astraflow.tool/shared_prefs/", IslandTheme.hostPrefsDir(10));
    }

    @Test
    public void watchdogScript_guardsEmptyUidMultiPidAndAstraTaskRemoval() {
        String script = SetupActivity.buildWatchdogScript("com.islandrelay", "10045", "10375", "10365");
        assertTrue(script.contains("WAKE=/data/user/0/com.islandrelay/files/wake_qq"));
        assertTrue(script.contains("[ -n \"$APP_UID\" ]"));
        assertTrue(script.contains("[ -n \"$QQ_UID\" ]"));
        assertTrue(script.contains("[ -n \"$ASTRA_UID\" ]"));
        // ASTRA_UID 的 cgroup.freeze=0 必须在每 1s 快检区（位于 TICK % 10 慢检分支之前）
        int slowBranchIdx = script.indexOf("TICK % 10");
        int astraFastIdx = script.indexOf("uid_${ASTRA_UID}/pid_*/cgroup.freeze");
        assertTrue("ASTRA_UID freeze unguard must be in 1s fast loop",
                astraFastIdx > 0 && astraFastIdx < slowBranchIdx);
        // 慢检区星流保活/拉起（含 dumpsys window）必须受 [ -n "$ASTRA_UID" ] 守卫
        String slowPart = script.substring(slowBranchIdx);
        int slowAstraGuard = slowPart.indexOf("if [ -n \"$ASTRA_UID\" ]; then");
        int dumpsysIdx = slowPart.indexOf("dumpsys window");
        assertTrue("slow-path astra branch must be guarded by ASTRA_UID",
                slowAstraGuard > 0 && dumpsysIdx > slowAstraGuard);

        assertTrue(script.contains("for p in $P; do echo -900 > /proc/$p/oom_score_adj 2>/dev/null; done"));
        assertTrue(script.contains("for p in $AP; do echo -900 > /proc/$p/oom_score_adj 2>/dev/null; done"));
        assertFalse(script.contains("/proc/$P/oom_score_adj"));
        assertFalse(script.contains("/proc/$AP/oom_score_adj"));
        assertTrue(script.contains("if content query --uri content://com.astraflow.tool.proxy"));
        assertTrue(script.contains("PREV_TID="));
        assertTrue(script.contains("if [ -z \"$PREV_TID\" ]"));

        // 多用户 UID 动态推导 WAKE 路径
        String multiUserScript = SetupActivity.buildWatchdogScript("com.islandrelay", "1010045", "", "");
        assertTrue(multiUserScript.contains("WAKE=/data/user/10/com.islandrelay/files/wake_qq"));

        // 安装命令：.tmp + mv -f 原子写 + 按整行匹配覆盖 busybox sh 等并排除 self 与 awk 自身
        String wd = "/data/adb/service.d/01-islandrelay-watchdog.sh";
        String install = SetupActivity.buildWatchdogInstallCmd(wd, "ZHVtbXk=");
        assertTrue(install.contains(wd + ".tmp"));
        assertTrue(install.contains("mv -f " + wd + ".tmp " + wd));
        assertTrue(install.contains("index($0, wd)>0"));
        assertTrue(install.contains("$1!=self"));
        assertTrue(install.contains("index($0, \"awk\")==0"));
    }

    @Test
    public void setupActivity_uidValidationAndZeroLogModuleState() {
        assertFalse(SetupActivity.isValidUid(null));
        assertFalse(SetupActivity.isValidUid(""));
        assertFalse(SetupActivity.isValidUid("0"));
        assertFalse(SetupActivity.isValidUid("999"));
        assertFalse(SetupActivity.isValidUid("abc"));
        assertTrue(SetupActivity.isValidUid("1000"));
        assertTrue(SetupActivity.isValidUid("10045"));
        assertTrue(SetupActivity.isValidUid("10375"));
        assertTrue(SetupActivity.isValidUid("1010375"));

        assertEquals("未检测到LSPosed",
                SetupActivity.resolveModuleState(false, true, true, true, true, true));
        // Release 零日志场景：logLoaded=false，仅凭 SystemUI 或 XposedService 或 QQ 端口均可判已激活
        assertEquals("已激活",
                SetupActivity.resolveModuleState(true, true, false, false, true, false));
        assertEquals("已激活",
                SetupActivity.resolveModuleState(true, true, false, false, false, true));
        assertEquals("已激活",
                SetupActivity.resolveModuleState(true, true, false, true, false, false));
        assertEquals("已启用未加载",
                SetupActivity.resolveModuleState(true, true, false, false, false, false));
        assertEquals("未激活",
                SetupActivity.resolveModuleState(true, false, false, false, false, false));
    }

    @Test
    public void qqSocketSender_sanitizesFieldsAndClassifiesUnknownWithoutRetry() {
        assertEquals("项目组:前端", QqSocketSender.cleanField(" 项目组:前端\t\r\n "));
        assertEquals("abc123", QqSocketSender.cleanField("a\tb\nc\r123"));
        assertEquals("", QqSocketSender.cleanField(null));

        // 未知 chatType 传 0，不再强行写死 1
        assertEquals(0, QqSocketSender.resolveChatTypeOut(0, 0));
        assertEquals(1, QqSocketSender.resolveChatTypeOut(0, 1));
        assertEquals(2, QqSocketSender.resolveChatTypeOut(0, 2));
        assertEquals(2, QqSocketSender.resolveChatTypeOut(2, 1));
        assertEquals(0, QqSocketSender.resolveChatTypeOut(99, -1));

        assertTrue(QqSocketSender.isUnknownOutcome("UNKNOWN\tcallback-timeout"));
        assertTrue(QqSocketSender.isUnknownOutcome("UNKNOWN\tread-timeout"));
        assertFalse(QqSocketSender.isUnknownOutcome("OK\t12345"));
        assertFalse(QqSocketSender.isUnknownOutcome("ERR\tsend-failed"));
        assertFalse(QqSocketSender.isUnknownOutcome(null));

        // 各种超时/回调未知均归类为 UNKNOWN，明确拒绝二次解冻重发
        assertTrue(QqSocketSender.isUnknownOutcome(
                QqSocketSender.classifyTalkOutcome(false, -1, false, null, null, 12000, 8)));
        assertEquals("UNKNOWN\tcallback-timeout",
                QqSocketSender.classifyTalkOutcome(true, 0, true, "OK\tauthed", "UNKNOWN\tcallback-timeout", 3100, 8));
        assertTrue(QqSocketSender.isUnknownOutcome(
                QqSocketSender.classifyTalkOutcome(true, 1, true, "OK\tauthed", null, 8000, 8)));
        assertTrue(QqSocketSender.isUnknownOutcome(
                QqSocketSender.classifyTalkOutcome(true, 124, false, null, null, 10000, 8)));
        assertTrue(QqSocketSender.isUnknownOutcome(
                QqSocketSender.classifyTalkOutcome(true, 1, false, null, null, 7500, 8)));
        // 明确成功与明确快速失败
        assertEquals("OK\t9988",
                QqSocketSender.classifyTalkOutcome(true, 0, true, "OK\tauthed", "OK\t9988", 120, 8));
        assertEquals("ERR\tsend-failed",
                QqSocketSender.classifyTalkOutcome(true, 0, true, "OK\tauthed", "ERR\tsend-failed", 200, 8));
        assertNull(QqSocketSender.classifyTalkOutcome(true, 1, false, null, null, 50, 8));
    }

    @Test
    public void islandContent_versionedSnapshotPreventsAbaRemoval() {
        IslandContent content = new IslandContent(null);
        IslandBridge.Pending p1 = new IslandBridge.Pending();
        p1.pkg = "com.tencent.mobileqq";
        p1.id = 512;
        p1.key = "0|com.tencent.mobileqq|512|null|10375";
        p1.title = "项目组:前端";
        p1.text = "第一条消息";
        p1.peerHint = "group_1001";
        p1.chatTypeHint = 2;
        p1.postedAt = 1000L;
        content.ingest(p1);

        String activityId = IslandContent.idOf(p1);
        IslandContent.Item item1 = content.find(activityId);
        assertNotNull(item1);
        long ver1 = item1.version;
        assertTrue(ver1 >= 1L);
        IslandContent.SubmitSnapshot snap1 = new IslandContent.SubmitSnapshot(item1);

        // 同 activityId 收到新消息（模拟通知 id 复用），版本号递增且旧快照隔离不受污染
        IslandBridge.Pending p2 = new IslandBridge.Pending();
        p2.pkg = "com.tencent.mobileqq";
        p2.id = 512;
        p2.key = p1.key;
        p2.title = "项目组:后端";
        p2.text = "第二条消息";
        p2.peerHint = "group_2002";
        p2.chatTypeHint = 2;
        p2.postedAt = 2000L;
        content.ingest(p2);

        IslandContent.Item updated = content.find(activityId);
        assertNotNull(updated);
        assertTrue(updated.version > ver1);
        assertEquals("项目组:前端", snap1.title);
        assertEquals("group_1001", snap1.peerHint);
        assertEquals(ver1, snap1.version);
        assertEquals("项目组:后端", updated.title);
        assertFalse(IslandContent.inflightKey(activityId, ver1)
                .equals(IslandContent.inflightKey(activityId, updated.version)));

        // 旧提交完成后尝试清理：因版本已变化，必须拒绝删除新消息
        assertFalse(content.removeIfVersionMatches(activityId, item1, ver1));
        assertNotNull(content.find(activityId));

        // 模拟 ABA：原槽位被删后再新建同 activityId 条目，旧对象/旧版本不得误删新对象
        content.remove(activityId);
        assertNull(content.find(activityId));
        content.ingest(p1);
        IslandContent.Item recreated = content.find(activityId);
        assertNotNull(recreated);
        assertTrue(recreated.version > updated.version);
        assertFalse(content.removeIfVersionMatches(activityId, item1, ver1));
        assertNotNull(content.find(activityId));

        // 仅当对象与版本号精确匹配时允许删除
        assertTrue(content.removeIfVersionMatches(activityId, recreated, recreated.version));
        assertNull(content.find(activityId));
    }
}
