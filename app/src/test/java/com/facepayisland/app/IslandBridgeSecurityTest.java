package com.facepayisland.app;

import com.facepayisland.core.AuthConstants;
import com.facepayisland.ui.OfficialIslandIpcClient;
import com.facepayisland.xposed.CameraFaceMonitor;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * 合规安全边界专项单测：
 * 1. IslandBridgeProvider 仅放行本应用 UID 或 com.android.systemui；
 * 2. OfficialIslandIpcClient 失败冷却门控；
 * 3. CameraFaceMonitor 未开前摄期间严格禁止查询顶层 Activity。
 */
public class IslandBridgeSecurityTest {

    @Test
    public void bridgeProviderAllowsOnlySelfAndSystemUi() {
        assertTrue(IslandBridgeProvider.isAuthorizedPackageList(10200, 10200, null));
        assertTrue(IslandBridgeProvider.isAuthorizedPackageList(
                10050, 10200, new String[]{"com.android.systemui"}));
        assertTrue(IslandBridgeProvider.isAuthorizedPackageList(
                10050, 10200, new String[]{"com.oplus.systemui.ext", "com.android.systemui"}));

        // 严禁任何普通第三方 App 或支付 App 伪造状态事件
        assertFalse(IslandBridgeProvider.isAuthorizedPackageList(
                10300, 10200, new String[]{"com.tencent.mm"}));
        assertFalse(IslandBridgeProvider.isAuthorizedPackageList(
                10301, 10200, new String[]{"com.eg.android.AlipayGphone"}));
        assertFalse(IslandBridgeProvider.isAuthorizedPackageList(
                10302, 10200, new String[]{"com.evil.spoof"}));
        assertFalse(IslandBridgeProvider.isAuthorizedPackageList(10303, 10200, null));
        assertFalse(IslandBridgeProvider.isAuthorizedPackageList(10303, 10200, new String[0]));
    }

    @Test
    public void officialSdkIpcEntersCooldownOnUnavailableStates() {
        assertTrue(OfficialIslandIpcClient.shouldEnterCooldown(null));
        assertTrue(OfficialIslandIpcClient.shouldEnterCooldown("NOT_INSTALLED"));
        assertTrue(OfficialIslandIpcClient.shouldEnterCooldown("REJECTED"));
        assertTrue(OfficialIslandIpcClient.shouldEnterCooldown("UNAVAILABLE"));
        assertTrue(OfficialIslandIpcClient.shouldEnterCooldown("ERROR"));
        assertFalse(OfficialIslandIpcClient.shouldEnterCooldown("READY"));
        assertFalse(OfficialIslandIpcClient.shouldEnterCooldown("WAITING"));

        // 官方规范：SOURCE_DISABLED / NO_PERMISSION 即使 state=READY 也必须进入 30s 冷却停止提交
        assertTrue(OfficialIslandIpcClient.shouldEnterCooldown("READY", "SOURCE_DISABLED"));
        assertTrue(OfficialIslandIpcClient.shouldEnterCooldown("READY", "NO_PERMISSION"));
        assertTrue(OfficialIslandIpcClient.shouldEnterCooldown("READY", "RATE_LIMITED"));
        assertFalse(OfficialIslandIpcClient.shouldEnterCooldown("READY", "BUSY"));
        assertFalse(OfficialIslandIpcClient.shouldEnterCooldown("READY", "QUOTA_EXCEEDED"));
        assertEquals(30_000L, OfficialIslandIpcClient.cooldownDurationMs("READY", "SOURCE_DISABLED"));
        assertEquals(30_000L, OfficialIslandIpcClient.cooldownDurationMs("READY", "NO_PERMISSION"));
        assertEquals(10_000L, OfficialIslandIpcClient.cooldownDurationMs("READY", "RATE_LIMITED"));
        assertEquals(10_000L, OfficialIslandIpcClient.cooldownDurationMs("NOT_INSTALLED", null));

        // 冷却期后续事件门控：刷新类事件一律拦截；禁用态收尾拦截；瞬时限流态放行收尾防卡片滞留
        assertTrue(OfficialIslandIpcClient.shouldSkipEventInCooldown(
                AuthConstants.BRIDGE_METHOD_HELP, "RATE_LIMITED"));
        assertTrue(OfficialIslandIpcClient.shouldSkipEventInCooldown(
                AuthConstants.BRIDGE_METHOD_FAIL_RETRY, "SOURCE_DISABLED"));
        assertTrue(OfficialIslandIpcClient.shouldSkipEventInCooldown(
                AuthConstants.BRIDGE_METHOD_SUCCESS, "SOURCE_DISABLED"));
        assertTrue(OfficialIslandIpcClient.shouldSkipEventInCooldown(
                AuthConstants.BRIDGE_METHOD_DISMISS, "NO_PERMISSION"));
        assertTrue(OfficialIslandIpcClient.shouldSkipEventInCooldown(
                AuthConstants.BRIDGE_METHOD_FAIL_DISMISS, "NOT_INSTALLED"));
        assertFalse(OfficialIslandIpcClient.shouldSkipEventInCooldown(
                AuthConstants.BRIDGE_METHOD_SUCCESS, "RATE_LIMITED"));
        assertFalse(OfficialIslandIpcClient.shouldSkipEventInCooldown(
                AuthConstants.BRIDGE_METHOD_DISMISS, "RATE_LIMITED"));
        assertFalse(OfficialIslandIpcClient.shouldSkipEventInCooldown(
                AuthConstants.BRIDGE_METHOD_FAIL_DISMISS, "UNAVAILABLE"));
    }

    @Test
    public void topActivityQueryIsBlockedWhenFrontCameraIsClosed() {
        // 未开前摄且协调器未激活 → 必须返回 false（0 查询）
        assertFalse(CameraFaceMonitor.shouldAllowTopActivityQuery(null, false));
        assertFalse(CameraFaceMonitor.shouldAllowTopActivityQuery("", false));

        // 受监控前摄已打开或刷脸会话活跃 → 允许按需查询
        assertTrue(CameraFaceMonitor.shouldAllowTopActivityQuery("com.eg.android.AlipayGphone", false));
        assertTrue(CameraFaceMonitor.shouldAllowTopActivityQuery(null, true));
        assertTrue(CameraFaceMonitor.shouldAllowTopActivityQuery("com.eg.android.AlipayGphone", true));
    }
}
