package com.islandrelay;

import com.astraisland.sdk.BuiltinSymbol;
import com.astraisland.sdk.IslandActivity;
import com.astraisland.sdk.IslandImage;
import com.astraisland.sdk.Outro;

import org.junit.Test;

import java.nio.charset.StandardCharsets;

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
    public void rootShell_neverUsesDashCAndUsesStdinHeredoc() {
        String[][][] allSets = {
                RootShell.suCandidates(true, true),
                RootShell.suCandidates(true, false),
                RootShell.suCandidates(false, false),
        };
        for (String[][] cands : allSets) {
            assertTrue(cands.length >= 2);
            for (String[] argv : cands) {
                for (String arg : argv) {
                    assertFalse("su argv must never contain -c", "-c".equals(arg));
                }
            }
        }
        assertEquals("echo ok\nexit $?\n", RootShell.wrapScript("echo ok"));
        assertEquals("echo ok\nexit $?\n", RootShell.wrapScript("echo ok\n"));

        String tok = "abc123XYZ_-0123456789abcdefghijklmnopqrstuv";
        String qqWrite = ChannelAuth.buildWriteQqTokenScript(
                "/data/user/0/com.tencent.mobileqq/files",
                "/data/user/0/com.tencent.mobileqq/files/.ilr_t",
                tok, "10375");
        assertTrue(qqWrite.contains("<<'__ILR_VAL_EOF__'"));
        assertFalse("token must not be passed to printf argv", qqWrite.contains("printf"));
        assertTrue(qqWrite.contains("chown 10375:10375"));
        assertTrue(qqWrite.contains("chmod 600"));

        String sysWrite = ChannelAuth.buildWriteSysuiChannelScript(
                "/data/user_de/0/com.android.systemui/files",
                "/data/user_de/0/com.android.systemui/files/.islandrelay_channel",
                tok, 47721, "10158");
        assertTrue(sysWrite.contains("<<'__ILR_TXT_EOF__'"));
        assertFalse("channel payload must not be passed to printf argv", sysWrite.contains("printf"));
        assertTrue(sysWrite.contains(tok + "\n47721\n"));

        String talkScript = QqSocketSender.buildRootTalkScript("ZHVtbXk=", 10, 8, 47721);
        assertTrue(talkScript.contains("base64 -d <<'__ILR_REQ_EOF__' | timeout 10 nc -w 8 127.0.0.1 47721"));
        assertFalse(talkScript.contains("printf"));
    }

    @Test
    public void watchdogScript_hasSelfCleanupNoAstraCouplingAndGuardsEmptyUid() {
        String script = SetupActivity.buildWatchdogScript("com.islandrelay", "10045", "10375");
        assertTrue(script.contains("WD=/data/adb/service.d/01-islandrelay-watchdog.sh"));
        assertTrue(script.contains("APP_DIR=/data/user/0/com.islandrelay"));
        assertTrue(script.contains("WAKE=/data/user/0/com.islandrelay/files/wake_qq"));
        assertTrue(script.contains("[ -n \"$APP_UID\" ]"));
        assertTrue(script.contains("[ -n \"$QQ_UID\" ]"));
        // 卸载自检自删不变式
        assertTrue(script.contains("self_cleanup_if_uninstalled()"));
        assertTrue(script.contains("[ ! -d \"$APP_DIR\" ]"));
        assertTrue(script.contains("pm path \"$PKG\""));
        assertTrue(script.contains("rm -f \"$WD\" \"${WD}.tmp\""));
        assertTrue(script.contains("exit 0"));
        assertTrue(script.contains("for p in $P; do echo -900 > /proc/$p/oom_score_adj 2>/dev/null; done"));
        assertFalse(script.contains("/proc/$P/oom_score_adj"));

        // 严禁任何星流前后台干预、私有代理探测、模拟 HOME 键或删任务栈逻辑
        assertFalse(script.contains("com.astraflow.tool"));
        assertFalse(script.contains("ASTRA_UID"));
        assertFalse(script.contains("content://"));
        assertFalse(script.contains("proxy"));
        assertFalse(script.contains("KEYCODE_HOME"));
        assertFalse(script.contains("keyevent"));
        assertFalse(script.contains("am stack"));
        assertFalse(script.contains("dumpsys window"));

        // 多用户 UID 动态推导 APP_DIR 与 WAKE 路径
        String multiUserScript = SetupActivity.buildWatchdogScript("com.islandrelay", "1010045", "");
        assertTrue(multiUserScript.contains("APP_DIR=/data/user/10/com.islandrelay"));
        assertTrue(multiUserScript.contains("WAKE=/data/user/10/com.islandrelay/files/wake_qq"));

        // 安装命令：heredoc + .tmp + mv -f 原子写 + 停旧进程
        String wd = SetupActivity.WATCHDOG_PATH;
        String install = SetupActivity.buildWatchdogInstallCmd(wd, "ZHVtbXk=");
        assertTrue(install.contains("base64 -d <<'__ILR_WD_EOF__' > " + wd + ".tmp"));
        assertFalse(install.contains("echo 'ZHVtbXk='"));
        assertTrue(install.contains("mv -f " + wd + ".tmp " + wd));
        assertTrue(install.contains("index($0, wd)>0"));
        assertTrue(install.contains("$1!=self"));
        assertTrue(install.contains("index($0, \"awk\")==0"));

        // 移除命令：停旧进程并删除脚本与临时文件
        String remove = SetupActivity.buildWatchdogRemoveCmd(wd);
        assertTrue(remove.contains("kill $OLD"));
        assertTrue(remove.contains("rm -f " + wd + " " + wd + ".tmp"));
    }

    @Test
    public void setupActivity_permissionAndScopeCompliance() {
        // 自身基础权限：绝不静默授敏感通知、绝不碰星流、绝不静默写看门狗
        String selfGrant = SetupActivity.buildSelfGrantCmd("com.islandrelay");
        assertTrue(selfGrant.contains("allow_listener com.islandrelay/com.islandrelay.RelayListener"));
        assertFalse(selfGrant.contains("RECEIVE_SENSITIVE_NOTIFICATIONS"));
        assertFalse(selfGrant.contains("com.astraflow.tool"));
        assertFalse(selfGrant.contains("watchdog"));
        assertFalse(selfGrant.contains("/data/adb/service.d"));

        // 重启作用域：仅 SystemUI 与 QQ，绝不硬编码拉起 .LauncherBlueLight 或星流
        String restart = SetupActivity.buildRestartScopeCmd();
        assertTrue(restart.contains("com.android.systemui"));
        assertTrue(restart.contains("com.tencent.mobileqq"));
        assertFalse(restart.contains("LauncherBlueLight"));
        assertFalse(restart.contains("com.astraflow.tool"));

        // 风险与权限告知正文覆盖核心合规披露
        String disclosure = SetupActivity.riskDisclosureText();
        assertTrue(disclosure.contains("com.tencent.mobileqq"));
        assertTrue(disclosure.contains("https://astraflow.cc/island/"));
        assertTrue(disclosure.contains("Root"));
        assertTrue(disclosure.contains("LSPosed"));
        assertTrue(disclosure.contains("环境伪装"));
        assertTrue(disclosure.contains("INTERNET"));
        assertTrue(disclosure.contains("敏感通知权限"));
        assertTrue(disclosure.contains("看门狗"));
        assertTrue(disclosure.contains("人脸支付动画"));
        assertTrue(disclosure.contains("20 套原创"));
        // Apache-2.0 原创开源 + PolyForm Noncommercial 1.0.0 必需声明与 APK 随包告知
        assertTrue(disclosure.contains("Apache License 2.0"));
        assertTrue(disclosure.contains("https://www.apache.org/licenses/LICENSE-2.0"));
        assertTrue(disclosure.contains("Required Notice: Copyright 2026 MuYuanXing / AstraIsland"));
        assertTrue(disclosure.contains("https://polyformproject.org/licenses/noncommercial/1.0.0"));
        assertTrue(disclosure.contains("THIRD_PARTY_NOTICES.txt"));

        // 安装包签名摘要区分官方构建与社区自编译构建
        assertEquals("官方构建 (87:E3:FD:4E…75:DA:24)",
                SetupActivity.formatSignatureSummary(SetupActivity.OFFICIAL_CERT_SHA256));
        assertEquals("官方构建 (87:E3:FD:4E…75:DA:24)",
                SetupActivity.formatSignatureSummary(SetupActivity.OFFICIAL_CERT_SHA256.toLowerCase(java.util.Locale.US)));
        assertEquals("自编译构建 (AA:BB:CC:DD…11:22:33)",
                SetupActivity.formatSignatureSummary("AA:BB:CC:DD:EE:FF:00:11:22:33"));
        assertEquals("未知", SetupActivity.formatSignatureSummary(null));
        assertEquals("未知", SetupActivity.formatSignatureSummary("   "));

        // 启动门禁：无 Root 阻断；有 Root 未同意直达风险告知；有 Root 已同意静默进入不重复弹窗
        assertEquals(SetupActivity.StartupGateAction.BLOCK_NO_ROOT,
                SetupActivity.resolveStartupGate(false, false));
        assertEquals(SetupActivity.StartupGateAction.BLOCK_NO_ROOT,
                SetupActivity.resolveStartupGate(false, true));
        assertEquals(SetupActivity.StartupGateAction.SHOW_RISK_DISCLOSURE,
                SetupActivity.resolveStartupGate(true, false));
        assertEquals(SetupActivity.StartupGateAction.ENTER_SILENTLY,
                SetupActivity.resolveStartupGate(true, true));

        // 每次打开自动播放开启动画：冷启动与后台重返均播放，配置变更重建/重入/存在门禁弹窗时不误播
        assertTrue(SetupActivity.shouldPlayLaunchIntroOnCreate(false));
        assertFalse(SetupActivity.shouldPlayLaunchIntroOnCreate(true));
        assertTrue(SetupActivity.shouldPlayLaunchIntroOnStart(true, false, false));
        assertFalse(SetupActivity.shouldPlayLaunchIntroOnStart(false, false, false));
        assertFalse(SetupActivity.shouldPlayLaunchIntroOnStart(true, true, false));
        assertFalse(SetupActivity.shouldPlayLaunchIntroOnStart(true, false, true));

        // 未同意风险告知前绝不执行 Root 写盘同步通道凭据
        assertFalse(QqSocketSender.shouldSyncChannelToDisk(false));
        assertTrue(QqSocketSender.shouldSyncChannelToDisk(true));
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

    @Test
    public void islandBridge_sdk013LimitsUtf8BlankSurrogateAndQuota() {
        // 合并后为 facepay_auth 预留 1 个名额，QQ 通知中继最多占 2 条（2 + 1 = 3）
        assertEquals(2, IslandContent.MAX_CONCURRENT);

        // 1. 5000 汉字超长消息（原 15,000B UTF-8 > 8192B 上限）经 buildActivity 必须合法且零异常
        StringBuilder bigCjk = new StringBuilder();
        for (int i = 0; i < 5000; i++) bigCjk.append('星');
        IslandContent.Item longItem = new IslandContent.Item();
        longItem.activityId = "relay-com_tencent_mobileqq-9001";
        longItem.pkg = "com.tencent.mobileqq";
        longItem.appLabel = "QQ";
        longItem.title = "测试群聊";
        longItem.body = bigCjk.toString();
        longItem.postedAt = 1_700_000_000_000L;
        IslandActivity actLong = IslandBridge.buildActivity(
                longItem, IslandImage.symbol(BuiltinSymbol.MESSAGE));
        assertNotNull(actLong);
        String clippedBody = IslandContent.clipUtf8Safe(
                bigCjk.toString(), IslandContent.MAX_BODY, IslandContent.MAX_BODY_UTF8_BYTES);
        assertTrue(clippedBody.getBytes(StandardCharsets.UTF_8).length <= IslandContent.MAX_BODY_UTF8_BYTES);

        // 2. 空白字符串输入必须被保底填充，绝不触发 SDK ChecksKt IllegalArgumentException
        IslandContent.Item blankItem = new IslandContent.Item();
        blankItem.activityId = "   ";
        blankItem.pkg = "com.tencent.mobileqq";
        blankItem.appLabel = "   ";
        blankItem.title = "";
        blankItem.body = "  \n\t ";
        IslandActivity actBlank = IslandBridge.buildActivity(blankItem, null);
        assertNotNull(actBlank);

        // 3. Emoji 代理对截断不得切出孤立高代理
        StringBuilder emojis = new StringBuilder();
        for (int i = 0; i < 30; i++) emojis.append("\uD83D\uDE00");
        String cutEmoji = IslandContent.clipUtf8Safe(emojis.toString(), 11, 20);
        for (int i = 0; i < cutEmoji.length(); i++) {
            char ch = cutEmoji.charAt(i);
            if (Character.isHighSurrogate(ch)) {
                assertTrue("lone high surrogate",
                        i + 1 < cutEmoji.length() && Character.isLowSurrogate(cutEmoji.charAt(i + 1)));
            }
        }

        // 4. Outro 摘要对空白与超长文本均满足官方 Outro 构造约束
        Outro outroOk = new Outro(true, IslandBridge.buildOutroSummary(true, "   "));
        Outro outroLong = new Outro(true, IslandBridge.buildOutroSummary(true, bigCjk.toString()));
        Outro outroFail = new Outro(false, IslandBridge.buildOutroSummary(false, null));
        assertNotNull(outroOk);
        assertNotNull(outroLong);
        assertNotNull(outroFail);

        // 5. 宿主 onEnded 同步清理本地槽位，且不越界影响其他条目
        IslandContent content = new IslandContent(null);
        IslandBridge.Pending p = new IslandBridge.Pending();
        p.pkg = "com.tencent.mobileqq";
        p.id = 888;
        p.key = "0|com.tencent.mobileqq|888|null|10375";
        p.title = "测试好友";
        p.text = "在吗";
        p.postedAt = 1000L;
        content.ingest(p);
        String aid = IslandContent.idOf(p);
        assertNotNull(content.find(aid));
        assertTrue(content.onHostEnded(aid));
        assertNull(content.find(aid));
        assertFalse(content.onHostEnded(aid));
    }
}
