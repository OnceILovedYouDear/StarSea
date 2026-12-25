package com.facepayisland.core;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * AuthStateMachine 全分支单测：
 * 覆盖纯人脸/共存判定、延迟防闪断、指纹共存静默收起、Soft-fail 重试、
 * Lockout 抖动退场、硬错误/取消/切凭据立即退场、requestId 防串会话与超时回收。
 */
public class AuthStateMachineTest {

    private static boolean hasCmd(List<AuthStateMachine.Command> cmds,
                                  AuthStateMachine.CommandType type) {
        for (AuthStateMachine.Command c : cmds) {
            if (c.type == type) return true;
        }
        return false;
    }

    private static AuthStateMachine.Command findCmd(List<AuthStateMachine.Command> cmds,
                                                    AuthStateMachine.CommandType type) {
        for (AuthStateMachine.Command c : cmds) {
            if (c.type == type) return c;
        }
        return null;
    }

    @Test
    public void pureFaceSuccessWithDeferredDismissPreventsCutOff() {
        AuthStateMachine sm = new AuthStateMachine();
        FacePayConfig cfg = FacePayConfig.defaults();

        // 1. 纯人脸 [4] 触发微信支付
        List<AuthStateMachine.Command> c1 = sm.onShowDialog(
                1001L, new int[]{4}, new int[]{4},
                "com.tencent.mm", "支付验证", null, null, cfg);
        assertEquals(AuthStateMachine.State.DETECTING, sm.getState());
        assertTrue(sm.isPureFaceSession());
        assertTrue(hasCmd(c1, AuthStateMachine.CommandType.SHOW_DETECTING));
        assertTrue(hasCmd(c1, AuthStateMachine.CommandType.SCHEDULE_TIMEOUT));
        assertTrue(findCmd(c1, AuthStateMachine.CommandType.SHOW_DETECTING).pureFaceSession);

        // 2. Help 轻提示
        List<AuthStateMachine.Command> cHelp = sm.onBiometricHelp(AuthConstants.MODALITY_FACE, "请正对屏幕");
        assertEquals(AuthStateMachine.State.DETECTING, sm.getState());
        assertTrue(hasCmd(cHelp, AuthStateMachine.CommandType.SHOW_HELP));
        // 非人脸 Help 忽略
        assertTrue(sm.onBiometricHelp(AuthConstants.MODALITY_FINGERPRINT, "请重按指纹").isEmpty());

        // 3. 人脸验证通过 (modality=8)
        List<AuthStateMachine.Command> cAuth = sm.onBiometricAuthenticated(AuthConstants.MODALITY_FACE);
        assertEquals(AuthStateMachine.State.SUCCESS, sm.getState());
        assertTrue(hasCmd(cAuth, AuthStateMachine.CommandType.CANCEL_TIMEOUT));
        assertTrue(hasCmd(cAuth, AuthStateMachine.CommandType.SHOW_SUCCESS));

        // 4. 系统紧随其后下发 onDismissed(reason=4) 与 hideAuthenticationDialog：
        // 必须延迟退场，绝不立即销毁窗口！
        List<AuthStateMachine.Command> cDismiss = sm.onDismissed(
                1001L, AuthConstants.DISMISSED_REASON_BIOMETRIC_CONFIRM_NOT_REQUIRED);
        assertTrue("SUCCESS + reason=4 must defer dismiss", cDismiss.isEmpty());
        assertEquals(AuthStateMachine.State.SUCCESS, sm.getState());
        assertTrue(sm.isDeferredDismissPending());

        List<AuthStateMachine.Command> cHide = sm.onHideDialog(1001L);
        assertTrue("SUCCESS + hideDialog must defer dismiss", cHide.isEmpty());
        assertEquals(AuthStateMachine.State.SUCCESS, sm.getState());

        // 5. 1.09s 绿色对勾完整播完后正式卸载归位 IDLE
        List<AuthStateMachine.Command> cDone = sm.onSuccessAnimationFinished(1001L);
        assertEquals(AuthStateMachine.State.IDLE, sm.getState());
        assertTrue(hasCmd(cDone, AuthStateMachine.CommandType.REMOVE_OVERLAY));
        assertTrue(hasCmd(cDone, AuthStateMachine.CommandType.CANCEL_TIMEOUT));
    }

    @Test
    public void confirmedDismissReason1AlsoDefersInSuccess() {
        AuthStateMachine sm = new AuthStateMachine();
        sm.onShowDialog(2002L, new int[]{1, 4}, new int[]{4},
                "com.eg.android.AlipayGphone", "支付宝付款", null, null, FacePayConfig.defaults());
        assertFalse("Coex [1,4] must NOT be pureFace", sm.isPureFaceSession());
        sm.onBiometricAuthenticated(AuthConstants.MODALITY_FACE);

        List<AuthStateMachine.Command> cDismiss = sm.onDismissed(
                2002L, AuthConstants.DISMISSED_REASON_BIOMETRIC_CONFIRMED);
        assertTrue(cDismiss.isEmpty());
        assertEquals(AuthStateMachine.State.SUCCESS, sm.getState());
        assertTrue(sm.isDeferredDismissPending());
    }

    @Test
    public void coexFingerprintAuthenticatedDismissesSilently() {
        AuthStateMachine sm = new AuthStateMachine();
        List<AuthStateMachine.Command> show = sm.onShowDialog(
                3003L, new int[]{1, 4}, new int[]{4},
                "com.tencent.mm", "支付验证", null, null, FacePayConfig.defaults());
        assertEquals(AuthStateMachine.State.DETECTING, sm.getState());
        assertFalse(findCmd(show, AuthStateMachine.CommandType.SHOW_DETECTING).pureFaceSession);

        // 用户改按屏下指纹通过 (modality=2) → 立刻静默平滑收起，绝不播对勾也不播失败抖动
        List<AuthStateMachine.Command> fp = sm.onBiometricAuthenticated(AuthConstants.MODALITY_FINGERPRINT);
        assertEquals(AuthStateMachine.State.DISMISSING, sm.getState());
        assertTrue(hasCmd(fp, AuthStateMachine.CommandType.DISMISS_SILENT));
        assertFalse(hasCmd(fp, AuthStateMachine.CommandType.SHOW_SUCCESS));
        assertFalse(hasCmd(fp, AuthStateMachine.CommandType.SHOW_FAIL_RETRYABLE));

        // 随后的 onDismissed(4) 不应重触发或报错
        assertTrue(sm.onDismissed(3003L, AuthConstants.DISMISSED_REASON_BIOMETRIC_CONFIRM_NOT_REQUIRED).isEmpty());

        // 收缩播完归位 IDLE
        List<AuthStateMachine.Command> done = sm.onDismissAnimationFinished(3003L);
        assertEquals(AuthStateMachine.State.IDLE, sm.getState());
        assertTrue(hasCmd(done, AuthStateMachine.CommandType.REMOVE_OVERLAY));
    }

    @Test
    public void retryableErrorsTransitionAndResumeThenSucceed() {
        int[] retryableCodes = {
                AuthConstants.ERROR_BIOMETRIC_PAUSED_REJECTED, // 100
                AuthConstants.ERROR_TIMEOUT,                   // 3
                AuthConstants.ERROR_UNABLE_TO_PROCESS,         // 2
                AuthConstants.ERROR_RE_ENROLL                  // 16
        };
        for (int code : retryableCodes) {
            AuthStateMachine sm = new AuthStateMachine();
            sm.onShowDialog(4000L + code, new int[]{1, 4}, new int[]{4},
                    "com.tencent.mm", "支付验证", null, null, FacePayConfig.defaults());

            // 非人脸错误忽略
            assertTrue(sm.onBiometricError(AuthConstants.MODALITY_FINGERPRINT, code, 0).isEmpty());
            assertEquals(AuthStateMachine.State.DETECTING, sm.getState());

            // 人脸可重试失败 → FAIL_RETRYABLE
            List<AuthStateMachine.Command> failCmds =
                    sm.onBiometricError(AuthConstants.MODALITY_FACE, code, 0);
            assertEquals(AuthStateMachine.State.FAIL_RETRYABLE, sm.getState());
            assertTrue(hasCmd(failCmds, AuthStateMachine.CommandType.SHOW_FAIL_RETRYABLE));
            assertEquals(code, findCmd(failCmds, AuthStateMachine.CommandType.SHOW_FAIL_RETRYABLE).code);

            // 错 requestId 的重试忽略
            assertTrue(sm.onRetryAuthentication(999999L).isEmpty());
            assertEquals(AuthStateMachine.State.FAIL_RETRYABLE, sm.getState());

            // 正确重试恢复 → DETECTING
            List<AuthStateMachine.Command> retryCmds = sm.onRetryAuthentication(4000L + code);
            assertEquals(AuthStateMachine.State.DETECTING, sm.getState());
            assertTrue(hasCmd(retryCmds, AuthStateMachine.CommandType.RESUME_DETECTING));
            assertTrue(hasCmd(retryCmds, AuthStateMachine.CommandType.SCHEDULE_TIMEOUT));

            // 再次刷脸成功
            List<AuthStateMachine.Command> okCmds =
                    sm.onBiometricAuthenticated(AuthConstants.MODALITY_FACE);
            assertEquals(AuthStateMachine.State.SUCCESS, sm.getState());
            assertTrue(hasCmd(okCmds, AuthStateMachine.CommandType.SHOW_SUCCESS));
        }
    }

    @Test
    public void lockoutErrorsShakeThenDismissAndCanBeInterruptedByCancel() {
        for (int code : new int[]{AuthConstants.ERROR_LOCKOUT, AuthConstants.ERROR_LOCKOUT_PERMANENT}) {
            AuthStateMachine sm = new AuthStateMachine();
            sm.onShowDialog(5000L + code, new int[]{4}, new int[]{4},
                    "com.eg.android.AlipayGphone", "支付", null, null, FacePayConfig.defaults());

            List<AuthStateMachine.Command> cmds =
                    sm.onBiometricError(AuthConstants.MODALITY_FACE, code, 0);
            assertEquals(AuthStateMachine.State.DISMISSING, sm.getState());
            assertTrue(hasCmd(cmds, AuthStateMachine.CommandType.SHAKE_THEN_DISMISS));

            // 期间用户点取消 (reason=2) 立刻打断并收缩退场
            List<AuthStateMachine.Command> cancelCmds =
                    sm.onDismissed(5000L + code, AuthConstants.DISMISSED_REASON_NEGATIVE);
            assertTrue(hasCmd(cancelCmds, AuthStateMachine.CommandType.DISMISS_IMMEDIATE));
        }
    }

    @Test
    public void hardErrorsAndAllCancelReasonsDismissImmediately() {
        int[] hardErrors = {
                AuthConstants.ERROR_CANCELED,       // 5
                AuthConstants.ERROR_HW_UNAVAILABLE, // 1
                AuthConstants.ERROR_VENDOR          // 8
        };
        for (int err : hardErrors) {
            AuthStateMachine sm = new AuthStateMachine();
            sm.onShowDialog(6000L + err, new int[]{4}, new int[]{4},
                    "com.unionpay", "云闪付", null, null, FacePayConfig.defaults());
            List<AuthStateMachine.Command> cmds =
                    sm.onBiometricError(AuthConstants.MODALITY_FACE, err, 0);
            assertEquals(AuthStateMachine.State.DISMISSING, sm.getState());
            assertTrue(hasCmd(cmds, AuthStateMachine.CommandType.DISMISS_IMMEDIATE));
        }

        int[] immediateDismissReasons = {2, 3, 5, 6, 7, 8, 9, 20, 21, 22, 23, 24};
        for (int reason : immediateDismissReasons) {
            AuthStateMachine sm = new AuthStateMachine();
            sm.onShowDialog(7000L + reason, new int[]{1, 4}, new int[]{4},
                    "com.tencent.mm", "微信支付", null, null, FacePayConfig.defaults());
            List<AuthStateMachine.Command> cmds = sm.onDismissed(7000L + reason, reason);
            assertEquals("reason=" + reason + " must dismiss", AuthStateMachine.State.DISMISSING, sm.getState());
            assertTrue(hasCmd(cmds, AuthStateMachine.CommandType.DISMISS_IMMEDIATE));
        }
    }

    @Test
    public void useDeviceCredentialDismissesImmediately() {
        AuthStateMachine sm = new AuthStateMachine();
        sm.onShowDialog(7500L, new int[]{1, 4}, new int[]{4},
                "com.tencent.mm", "支付验证", null, null, FacePayConfig.defaults());
        List<AuthStateMachine.Command> cmds = sm.onUseDeviceCredential(7500L);
        assertEquals(AuthStateMachine.State.DISMISSING, sm.getState());
        assertTrue(hasCmd(cmds, AuthStateMachine.CommandType.DISMISS_IMMEDIATE));
    }

    @Test
    public void requestIdPreventsCrossSessionInterference() {
        AuthStateMachine sm = new AuthStateMachine();
        sm.onShowDialog(100L, new int[]{4}, new int[]{4},
                "com.tencent.mm", "支付", null, null, FacePayConfig.defaults());
        // 新会话 200L 接管
        List<AuthStateMachine.Command> next = sm.onShowDialog(200L, new int[]{1, 4}, new int[]{4},
                "com.eg.android.AlipayGphone", "支付宝", null, null, FacePayConfig.defaults());
        assertEquals(200L, sm.getActiveRequestId());
        assertTrue(hasCmd(next, AuthStateMachine.CommandType.CANCEL_TIMEOUT));

        // 迟到的旧会话 100L dismiss/hide/timeout 全部必须被忽略
        assertTrue(sm.onDismissed(100L, AuthConstants.DISMISSED_REASON_USER_CANCEL).isEmpty());
        assertTrue(sm.onHideDialog(100L).isEmpty());
        assertTrue(sm.onTimeout(100L).isEmpty());
        assertEquals(AuthStateMachine.State.DETECTING, sm.getState());
    }

    @Test
    public void timeoutAndDisabledAndNonFaceSensorBehaveSafely() {
        AuthStateMachine sm = new AuthStateMachine();

        // 开关关闭不触发
        assertTrue(sm.onShowDialog(1L, new int[]{4}, new int[]{4},
                "com.tencent.mm", "支付", null, null,
                FacePayConfig.defaults().withEnabled(false)).isEmpty());
        assertEquals(AuthStateMachine.State.IDLE, sm.getState());

        // 纯指纹 [1] 弹窗不触发
        assertTrue(sm.onShowDialog(2L, new int[]{1}, new int[]{4},
                "com.tencent.mm", "支付", null, null, FacePayConfig.defaults()).isEmpty());
        assertEquals(AuthStateMachine.State.IDLE, sm.getState());

        // 动态 mFaceProps 传感器 ID（如 9）可正确匹配，为空时兜底 4
        assertFalse(sm.onShowDialog(3L, new int[]{9}, new int[]{9},
                "com.tencent.mm", "支付", null, null, FacePayConfig.defaults()).isEmpty());
        assertEquals(AuthStateMachine.State.DETECTING, sm.getState());

        // 8s 超时触发平滑退场，并追加 600ms 退场安全兜底超时
        List<AuthStateMachine.Command> to1 = sm.onTimeout(3L);
        assertEquals(AuthStateMachine.State.DISMISSING, sm.getState());
        assertTrue(hasCmd(to1, AuthStateMachine.CommandType.DISMISS_IMMEDIATE));
        AuthStateMachine.Command dismissSafe = findCmd(to1, AuthStateMachine.CommandType.SCHEDULE_TIMEOUT);
        assertTrue(dismissSafe != null && dismissSafe.delayMs == AuthConstants.DISMISS_SAFETY_TIMEOUT_MS);

        // 退场期间二次兜底超时强制卸载归位 IDLE
        List<AuthStateMachine.Command> to2 = sm.onTimeout(3L);
        assertEquals(AuthStateMachine.State.IDLE, sm.getState());
        assertTrue(hasCmd(to2, AuthStateMachine.CommandType.REMOVE_OVERLAY));
    }

    @Test
    public void dismissSafetyTimeoutAndSuccessTimeoutPreventDeadlock() {
        // 1. SUCCESS 状态 1600ms 安全超时到期：直接强制 REMOVE_OVERLAY 归位 IDLE，绝不再转 DISMISSING
        AuthStateMachine smSuccess = new AuthStateMachine();
        smSuccess.onShowDialog(8001L, new int[]{4}, new int[]{4},
                "com.tencent.mm", "微信支付", null, null, FacePayConfig.defaults());
        smSuccess.onBiometricAuthenticated(AuthConstants.MODALITY_FACE);
        assertEquals(AuthStateMachine.State.SUCCESS, smSuccess.getState());

        List<AuthStateMachine.Command> successTimeout = smSuccess.onTimeout(8001L);
        assertEquals(AuthStateMachine.State.IDLE, smSuccess.getState());
        assertTrue(hasCmd(successTimeout, AuthStateMachine.CommandType.REMOVE_OVERLAY));
        assertFalse(hasCmd(successTimeout, AuthStateMachine.CommandType.DISMISS_IMMEDIATE));

        // 2. 共存指纹静默收起 / 硬错误 / 切凭据 / onDismissed / onHideDialog 均必须附带 600ms 退场安全超时
        AuthStateMachine smFp = new AuthStateMachine();
        smFp.onShowDialog(8002L, new int[]{1, 4}, new int[]{4},
                "com.tencent.mm", "支付验证", null, null, FacePayConfig.defaults());
        List<AuthStateMachine.Command> fpCmds =
                smFp.onBiometricAuthenticated(AuthConstants.MODALITY_FINGERPRINT);
        assertTrue(hasCmd(fpCmds, AuthStateMachine.CommandType.DISMISS_SILENT));
        AuthStateMachine.Command fpSafe = findCmd(fpCmds, AuthStateMachine.CommandType.SCHEDULE_TIMEOUT);
        assertTrue(fpSafe != null && fpSafe.delayMs == AuthConstants.DISMISS_SAFETY_TIMEOUT_MS);
        // 模拟动画回调丢失 → 600ms 兜底超时强制清理归位 IDLE
        List<AuthStateMachine.Command> fpTimeout = smFp.onTimeout(8002L);
        assertEquals(AuthStateMachine.State.IDLE, smFp.getState());
        assertTrue(hasCmd(fpTimeout, AuthStateMachine.CommandType.REMOVE_OVERLAY));

        AuthStateMachine smHide = new AuthStateMachine();
        smHide.onShowDialog(8003L, new int[]{4}, new int[]{4},
                "com.eg.android.AlipayGphone", "支付宝", null, null, FacePayConfig.defaults());
        List<AuthStateMachine.Command> hideCmds = smHide.onHideDialog(8003L);
        assertTrue(hasCmd(hideCmds, AuthStateMachine.CommandType.DISMISS_IMMEDIATE));
        AuthStateMachine.Command hideSafe = findCmd(hideCmds, AuthStateMachine.CommandType.SCHEDULE_TIMEOUT);
        assertTrue(hideSafe != null && hideSafe.delayMs == AuthConstants.DISMISS_SAFETY_TIMEOUT_MS);

        AuthStateMachine smCred = new AuthStateMachine();
        smCred.onShowDialog(8004L, new int[]{1, 4}, new int[]{4},
                "com.tencent.mm", "支付验证", null, null, FacePayConfig.defaults());
        List<AuthStateMachine.Command> credCmds = smCred.onUseDeviceCredential(8004L);
        AuthStateMachine.Command credSafe = findCmd(credCmds, AuthStateMachine.CommandType.SCHEDULE_TIMEOUT);
        assertTrue(credSafe != null && credSafe.delayMs == AuthConstants.DISMISS_SAFETY_TIMEOUT_MS);
    }
}
