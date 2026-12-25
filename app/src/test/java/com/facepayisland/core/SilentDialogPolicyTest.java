package com.facepayisland.core;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * SilentDialogPolicy 单元测试（v1.1.0 防死锁加固版）：
 * 验证默认关闭、纯指纹红线、requireConfirmation / credentialAllowed 绝对禁止隐身、
 * 锁屏排除，以及全错误码防死锁退场策略。
 */
public class SilentDialogPolicyTest {

    @Test
    public void defaultConfigNeverSilencesAnyDialog() {
        FacePayConfig def = FacePayConfig.defaults();
        assertFalse(def.silentHideFacePayDialog);
        assertFalse(SilentDialogPolicy.shouldSilenceDialog(
                new int[]{4}, new int[]{4},
                false, false,
                "com.eg.android.AlipayGphone", "支付宝付款", null, null, def));
        assertFalse(SilentDialogPolicy.shouldSilenceDialog(
                new int[]{1, 4}, new int[]{4},
                false, false,
                "com.tencent.mm", "支付验证", null, null, def));
    }

    @Test
    public void pureFingerprintDialogIsNeverSilencedUnderAnyConfig() {
        FacePayConfig aggressive = FacePayConfig.defaults()
                .withSilentHideFacePayDialog(true)
                .withTriggerMode(FacePayConfig.TriggerMode.ALL_NON_SYSTEM);

        assertFalse("Pure fingerprint [1] must NEVER be silenced",
                SilentDialogPolicy.shouldSilenceDialog(
                        new int[]{1}, new int[]{4},
                        false, false,
                        "com.eg.android.AlipayGphone", "支付宝付款", null, null, aggressive));

        assertFalse(SilentDialogPolicy.shouldSilenceDialog(
                new int[0], new int[]{4},
                false, false,
                "com.eg.android.AlipayGphone", "支付宝付款", null, null, aggressive));
    }

    @Test
    public void requireConfirmationAndCredentialAllowedNeverSilenceToPreventDeadlock() {
        FacePayConfig silentOn = FacePayConfig.defaults()
                .withSilentHideFacePayDialog(true)
                .withTriggerMode(FacePayConfig.TriggerMode.ALL_NON_SYSTEM);

        // 无确认、无凭据、含人脸、命中支付策略 → 允许隐身
        assertTrue(SilentDialogPolicy.shouldSilenceDialog(
                new int[]{1, 4}, new int[]{4},
                false, false,
                "com.eg.android.AlipayGphone", "支付宝付款", null, null, silentOn));

        // 硬红线：requireConfirmation == true 绝对禁止隐身（防止看不到确认按钮死锁）
        assertFalse("requireConfirmation=true must NEVER silence",
                SilentDialogPolicy.shouldSilenceDialog(
                        new int[]{1, 4}, new int[]{4},
                        false, true,
                        "com.eg.android.AlipayGphone", "支付宝付款", null, null, silentOn));
        assertFalse("requireConfirmation=true pure face must NEVER silence",
                SilentDialogPolicy.shouldSilenceDialog(
                        new int[]{4}, new int[]{4},
                        false, true,
                        "com.tencent.mm", "支付验证", null, null, silentOn));

        // 硬红线：credentialAllowed == true 绝对禁止隐身（防止无法点击使用设备密码）
        assertFalse("credentialAllowed=true must NEVER silence",
                SilentDialogPolicy.shouldSilenceDialog(
                        new int[]{1, 4}, new int[]{4},
                        true, false,
                        "com.eg.android.AlipayGphone", "支付宝付款", null, null, silentOn));

        // 锁屏/SystemUI 永远不隐身
        assertFalse(SilentDialogPolicy.shouldSilenceDialog(
                new int[]{4}, new int[]{4},
                false, false,
                "com.android.systemui", "面容验证", null, null, silentOn));

        // PAYMENT_FIRST 模式下非支付应用不隐身
        FacePayConfig payOnly = FacePayConfig.defaults().withSilentHideFacePayDialog(true);
        assertFalse(SilentDialogPolicy.shouldSilenceDialog(
                new int[]{4}, new int[]{4},
                false, false,
                "com.example.notes", "解锁私密笔记", null, null, payOnly));
    }

    @Test
    public void everyBiometricErrorInSilentModeTriggersFallbackToPreventDeadlock() {
        // 非静默模式不做关窗干预
        assertEquals(SilentDialogPolicy.ErrorFallbackAction.NONE,
                SilentDialogPolicy.evaluateErrorFallback(false, AuthConstants.MODALITY_FACE, 100));
        assertEquals(SilentDialogPolicy.ErrorFallbackAction.NONE,
                SilentDialogPolicy.evaluateErrorFallback(false, AuthConstants.MODALITY_FACE, 1));

        // 静默模式下人脸可重试与锁定错误 → 播完抖动后 550ms 关闭
        int[] delayedCodes = {100, 3, 2, 16, 7, 9};
        for (int code : delayedCodes) {
            assertEquals("Silent face error " + code + " must delay-close after shake",
                    SilentDialogPolicy.ErrorFallbackAction.DELAYED_CLOSE_AFTER_SHAKE,
                    SilentDialogPolicy.evaluateErrorFallback(true, AuthConstants.MODALITY_FACE, code));
        }

        // 静默模式下任意其他硬错误/厂商码/非人脸错误 → 立刻关闭，绝不死锁
        int[] immediateCodes = {
                AuthConstants.ERROR_HW_UNAVAILABLE, // 1
                AuthConstants.ERROR_CANCELED,       // 5
                AuthConstants.ERROR_VENDOR,         // 8
                11,                                 // ERROR_NO_BIOMETRICS
                12,                                 // ERROR_HW_NOT_PRESENT
                999                                 // 未知厂商码
        };
        for (int code : immediateCodes) {
            assertEquals("Silent face hard error " + code + " must close immediately",
                    SilentDialogPolicy.ErrorFallbackAction.IMMEDIATE_CLOSE,
                    SilentDialogPolicy.evaluateErrorFallback(true, AuthConstants.MODALITY_FACE, code));
        }
        assertEquals("Silent non-face error must also close immediately",
                SilentDialogPolicy.ErrorFallbackAction.IMMEDIATE_CLOSE,
                SilentDialogPolicy.evaluateErrorFallback(true, AuthConstants.MODALITY_FINGERPRINT, 7));

        assertEquals(6000L, SilentDialogPolicy.effectiveScanTimeoutMs(true, FacePayConfig.defaults()));
        assertEquals(8000L, SilentDialogPolicy.effectiveScanTimeoutMs(false, FacePayConfig.defaults()));
        assertEquals(6600L, SilentDialogPolicy.hardWatchdogTimeoutMs(FacePayConfig.defaults()));
    }
}
