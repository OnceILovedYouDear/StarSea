package com.facepayisland.app;

import com.astraisland.sdk.BuiltinSymbol;
import com.astraisland.sdk.Capsule;
import com.astraisland.sdk.CapsuleTrailing;
import com.astraisland.sdk.IslandActivity;
import com.astraisland.sdk.IslandImage;
import com.astraisland.sdk.IslandResult;
import com.astraisland.sdk.LockScreenVisibility;
import com.facepayisland.core.AuthConstants;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * 星河岛官方公开 SDK 0.1.3 卡片与胶囊构造防回归单测：
 * 真实执行 SDK Builder 规则校验，确保对非 BuiltinSymbol 图像绝不再触发
 * “只有内置符号可以设置颜色。” 异常，并覆盖并发会话防误杀校验。
 */
public class OfficialIslandClientTest {

    @Test
    public void capsuleBuilderOmitsTintForNonSymbolImagesAndAppliesForBuiltinSymbols() {
        // 非内置符号（isSymbol=false）不得设 leadingTint，否则 SDK 抛 IllegalArgumentException
        Capsule nonSymCap = OfficialIslandClient.buildCapsule(
                IslandImage.appIcon(), false, "面容验证", true,
                CapsuleTrailing.busy(AuthConstants.COLOR_DETECT_CYAN),
                AuthConstants.COLOR_DETECT_CYAN);
        assertNotNull(nonSymCap);
        assertNull(nonSymCap.getLeadingTint());

        // 内置符号（isSymbol=true）允许设 leadingTint
        Capsule symCap = OfficialIslandClient.buildCapsule(
                IslandImage.symbol(BuiltinSymbol.INFO), true, "面容验证", true,
                CapsuleTrailing.busy(AuthConstants.COLOR_DETECT_CYAN),
                AuthConstants.COLOR_DETECT_CYAN);
        assertNotNull(symCap);
        assertNotNull(symCap.getLeadingTint());
    }

    @Test
    public void officialSdkActivityBuildersPassValidation() {
        IslandActivity detectSym = OfficialIslandClient.buildDetectingActivity(null, "测试卡片", 9000L);
        assertNotNull(detectSym);
        assertNotNull(detectSym.getContentDescription());
        assertEquals(LockScreenVisibility.HIDDEN, detectSym.getLockScreenVisibility());
        IslandActivity helpSym = OfficialIslandClient.buildHelpActivity(null, "请正对屏幕");
        assertNotNull(helpSym);
        assertNotNull(helpSym.getContentDescription());
        assertEquals(LockScreenVisibility.HIDDEN, helpSym.getLockScreenVisibility());
        IslandActivity failSym = OfficialIslandClient.buildFailRetryActivity(null, "请重试");
        assertNotNull(failSym);
        assertNotNull(failSym.getContentDescription());
        assertEquals(LockScreenVisibility.HIDDEN, failSym.getLockScreenVisibility());

        // sanitizeShort 不得在 UTF-16 代理对中间切半（emoji 安全）
        StringBuilder emojis = new StringBuilder();
        for (int i = 0; i < 30; i++) emojis.append("\uD83D\uDE00");
        String cut = OfficialIslandClient.sanitizeShort(emojis.toString(), "回退", 11);
        assertTrue(cut.length() <= 11);
        for (int i = 0; i < cut.length(); i++) {
            char ch = cut.charAt(i);
            if (Character.isHighSurrogate(ch)) {
                assertTrue("lone high surrogate",
                        i + 1 < cut.length() && Character.isLowSurrogate(cut.charAt(i + 1)));
            }
        }
    }

    @Test
    public void explainResultCoversAllEnumValuesWithReadableMessages() {
        for (IslandResult r : IslandResult.values()) {
            String msg = OfficialIslandClient.explainResult(r);
            assertNotNull(msg);
            assertTrue("Message must not be empty for " + r, !msg.trim().isEmpty());
        }
        assertTrue(OfficialIslandClient.explainResult(IslandResult.SOURCE_DISABLED).contains("外部应用接入"));
        assertNotNull(OfficialIslandClient.explainResult(null));
    }

    @Test
    public void sessionGuardPreventsDemoFromEndingRealSessionAndViceVersa() {
        // demoSid 永不为 -1L 强制清理哨兵
        assertNotEquals(-1L, OfficialIslandClient.nextDemoSessionId(0L));
        assertNotEquals(-1L, OfficialIslandClient.nextDemoSessionId(1L));
        assertNotEquals(-1L, OfficialIslandClient.nextDemoSessionId(123456L));
        assertTrue(OfficialIslandClient.nextDemoSessionId(123456L) <= -2L);

        long demo1 = OfficialIslandClient.nextDemoSessionId(1000L);
        long demo2 = OfficialIslandClient.nextDemoSessionId(2000L);
        long realPay = 42L;

        // 演示 6 秒到期时若真实支付已接管，必须判 STALE 绝不误杀
        assertTrue(OfficialIslandClient.isStaleSession(realPay, demo1));
        // 真实支付结束旧会话也不得误杀已启动的新测试/新支付
        assertTrue(OfficialIslandClient.isStaleSession(demo2, demo1));
        assertTrue(OfficialIslandClient.isStaleSession(demo2, realPay));
        // 自身会话匹配放行
        assertFalse(OfficialIslandClient.isStaleSession(demo1, demo1));
        assertFalse(OfficialIslandClient.isStaleSession(realPay, realPay));
        // 显式无会话强制清理（sessionId == -1L）与无活跃会话（active == -1L）放行
        assertFalse(OfficialIslandClient.isStaleSession(realPay, -1L));
        assertFalse(OfficialIslandClient.isStaleSession(-1L, demo1));
    }
}
