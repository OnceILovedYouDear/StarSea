package com.facepayisland.core;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * 双触发源仲裁、原生刷脸白名单与乱序到达单元测试。
 */
public class CameraFaceCoordinatorTest {

    @Test
    public void whitelistMatchesAlipayWechatUnionpayAndRejectsOrdinaryCameraPages() {
        assertTrue(NativeFacePayWhitelist.isWhitelisted(
                "com.eg.android.AlipayGphone", "com.alipay.facex.FaceXActivity"));
        assertTrue(NativeFacePayWhitelist.isWhitelisted(
                "com.eg.android.AlipayGphone", "com.alipay.zoloz.toyger.ToygerActivity"));
        assertTrue(NativeFacePayWhitelist.isWhitelisted(
                "com.eg.android.AlipayGphone", "com.alipay.biometrics.GarfieldActivity"));
        assertTrue(NativeFacePayWhitelist.isWhitelisted(
                "com.eg.android.AlipayGphone", "com.alipay.mobile.FaceAuthActivity"));
        assertTrue(NativeFacePayWhitelist.isWhitelisted(
                "com.tencent.mm", "com.tencent.mm.plugin.wallet.WalletFaceIdAuthUI"));
        assertTrue(NativeFacePayWhitelist.isWhitelisted(
                "com.tencent.mm", "com.tencent.mm.plugin.facedetect.FaceFlashUI"));
        assertTrue(NativeFacePayWhitelist.isWhitelisted(
                "com.tencent.mm", "com.tencent.mm.plugin.facedetect.FaceDetectUI"));
        assertTrue(NativeFacePayWhitelist.isWhitelisted(
                "com.unionpay", "com.unionpay.UPActivityFaceMiddlePage"));

        // 严禁误报普通扫一扫、视频通话、系统相机、包名不匹配等
        assertFalse(NativeFacePayWhitelist.isWhitelisted(
                "com.eg.android.AlipayGphone", "com.alipay.mobile.scan.CaptureActivity"));
        assertFalse(NativeFacePayWhitelist.isWhitelisted(
                "com.tencent.mm", "com.tencent.mm.plugin.voip.ui.VideoActivity"));
        assertFalse(NativeFacePayWhitelist.isWhitelisted(
                "com.example.other", "com.alipay.facex.FaceXActivity"));
        assertFalse(NativeFacePayWhitelist.isWhitelisted(
                "com.android.systemui", "FaceXActivity"));
    }

    @Test
    public void normalOrderFaceXActivityThenCameraOpenedStartsAndStopsImmediatelyOnLeave() {
        CameraFaceCoordinator coord = new CameraFaceCoordinator();
        FacePayConfig cfg = FacePayConfig.defaults();

        // 0ms: FaceXActivity 先切到顶层（此时前摄未开 -> 不触发）
        CameraFaceCoordinator.Action a1 = coord.onTopActivityChanged(
                "com.eg.android.AlipayGphone", "com.alipay.facex.FaceXActivity",
                true, false, true, cfg);
        assertEquals(CameraFaceCoordinator.ActionType.NONE, a1.type);
        assertFalse(coord.isActive());

        // +52ms: 支付宝打开前摄 cameraId="1" -> 双向交集命中 -> START_SCAN
        CameraFaceCoordinator.Action a2 = coord.onFrontCameraOpened(
                "1", "com.eg.android.AlipayGphone",
                "com.eg.android.AlipayGphone", "com.alipay.facex.FaceXActivity",
                true, false, true, cfg);
        assertEquals(CameraFaceCoordinator.ActionType.START_SCAN, a2.type);
        assertTrue(coord.isActive());
        long sid = a2.sessionId;
        assertTrue(sid > AuthConstants.CAMERA_FACE_SESSION_BASE);

        // 退场场景（#33 实证）：FaceXActivity 先离顶（1s 后才关前摄）-> 必须立刻优雅收起，不残留 1s！
        CameraFaceCoordinator.Action a3 = coord.onTopActivityChanged(
                "com.android.launcher", "com.android.launcher.Launcher",
                true, false, true, cfg);
        assertEquals(CameraFaceCoordinator.ActionType.STOP_GRACEFUL, a3.type);
        assertEquals(sid, a3.sessionId);
        assertFalse(coord.isActive());

        // 1s 后迟到的 onCameraClosed 不应重复触发收起
        CameraFaceCoordinator.Action a4 = coord.onFrontCameraClosed("1");
        assertEquals(CameraFaceCoordinator.ActionType.NONE, a4.type);
    }

    @Test
    public void outOfOrderCameraOpenedBeforeFaceXActivityStillTriggersAndCameraCloseStops() {
        CameraFaceCoordinator coord = new CameraFaceCoordinator();
        FacePayConfig cfg = FacePayConfig.defaults();

        // 乱序：先开前摄，此时顶层还是前一个 Activity
        CameraFaceCoordinator.Action a1 = coord.onFrontCameraOpened(
                "1", "com.eg.android.AlipayGphone",
                "com.eg.android.AlipayGphone", "com.alipay.MspContainerActivity",
                true, false, true, cfg);
        assertEquals(CameraFaceCoordinator.ActionType.NONE, a1.type);
        assertFalse(coord.isActive());

        // 随后切入 FaceXActivity -> 立刻补触发 START_SCAN
        CameraFaceCoordinator.Action a2 = coord.onTopActivityChanged(
                "com.eg.android.AlipayGphone", "com.alipay.facex.FaceXActivity",
                true, false, true, cfg);
        assertEquals(CameraFaceCoordinator.ActionType.START_SCAN, a2.type);
        assertTrue(coord.isActive());

        // 先关前摄 -> 立刻优雅收起
        CameraFaceCoordinator.Action a3 = coord.onFrontCameraClosed("1");
        assertEquals(CameraFaceCoordinator.ActionType.STOP_GRACEFUL, a3.type);
        assertEquals(a2.sessionId, a3.sessionId);
        assertFalse(coord.isActive());
    }

    @Test
    public void sourceAHasAbsolutePriorityAndPreemptsSourceB() {
        CameraFaceCoordinator coord = new CameraFaceCoordinator();
        FacePayConfig cfg = FacePayConfig.defaults();

        // 触发源 A 非 IDLE 时，触发源 B 禁止激活
        CameraFaceCoordinator.Action blocked = coord.onFrontCameraOpened(
                "1", "com.eg.android.AlipayGphone",
                "com.eg.android.AlipayGphone", "com.alipay.facex.FaceXActivity",
                false, false, true, cfg);
        assertEquals(CameraFaceCoordinator.ActionType.NONE, blocked.type);
        assertFalse(coord.isActive());

        // 触发源 B 正在运行时，触发源 A 一旦激活立刻抢占收起触发源 B
        CameraFaceCoordinator.Action started = coord.onTopActivityChanged(
                "com.eg.android.AlipayGphone", "com.alipay.facex.FaceXActivity",
                true, false, true, cfg);
        assertEquals(CameraFaceCoordinator.ActionType.START_SCAN, started.type);

        CameraFaceCoordinator.Action preempted = coord.onSourceAActivated();
        assertEquals(CameraFaceCoordinator.ActionType.STOP_GRACEFUL, preempted.type);
        assertEquals(started.sessionId, preempted.sessionId);
        assertFalse(coord.isActive());
    }

    @Test
    public void keyguardScreenOffDisabledAndTimeoutGuardsWork() {
        CameraFaceCoordinator coord = new CameraFaceCoordinator();
        FacePayConfig cfg = FacePayConfig.defaults();

        // 锁屏态绝不触发
        assertEquals(CameraFaceCoordinator.ActionType.NONE,
                coord.onFrontCameraOpened("1", "com.eg.android.AlipayGphone",
                        "com.eg.android.AlipayGphone", "com.alipay.facex.FaceXActivity",
                        true, true, true, cfg).type);

        // 息屏态绝不触发
        assertEquals(CameraFaceCoordinator.ActionType.NONE,
                coord.onFrontCameraOpened("1", "com.eg.android.AlipayGphone",
                        "com.eg.android.AlipayGphone", "com.alipay.facex.FaceXActivity",
                        true, false, false, cfg).type);

        // 关闭开关不触发
        assertEquals(CameraFaceCoordinator.ActionType.NONE,
                coord.onFrontCameraOpened("1", "com.eg.android.AlipayGphone",
                        "com.eg.android.AlipayGphone", "com.alipay.facex.FaceXActivity",
                        true, false, true, cfg.withNativeCameraFaceEnabled(false)).type);

        // 正常触发后收到超时 -> STOP_GRACEFUL
        CameraFaceCoordinator.Action start = coord.onFrontCameraOpened(
                "1", "com.tencent.mm",
                "com.tencent.mm", "com.tencent.mm.plugin.wallet.WalletFaceIdAuthUI",
                true, false, true, cfg);
        assertEquals(CameraFaceCoordinator.ActionType.START_SCAN, start.type);

        // 错 sessionId 超时忽略
        assertEquals(CameraFaceCoordinator.ActionType.NONE, coord.onTimeout(start.sessionId + 99).type);
        assertTrue(coord.isActive());

        // 正确 sessionId 超时立即收起
        CameraFaceCoordinator.Action to = coord.onTimeout(start.sessionId);
        assertEquals(CameraFaceCoordinator.ActionType.STOP_GRACEFUL, to.type);
        assertFalse(coord.isActive());

        // 锁屏中断立刻收起
        CameraFaceCoordinator.Action s2 = coord.onTopActivityChanged(
                "com.tencent.mm", "com.tencent.mm.plugin.wallet.WalletFaceIdAuthUI",
                true, false, true, cfg);
        assertEquals(CameraFaceCoordinator.ActionType.START_SCAN, s2.type);
        assertEquals(CameraFaceCoordinator.ActionType.STOP_GRACEFUL,
                coord.onKeyguardOrScreenOff().type);
        assertFalse(coord.isActive());
    }
}
