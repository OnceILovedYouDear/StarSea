package com.facepayisland.core;

/**
 * SystemUI 静默隐身系统底部原生弹窗策略门控（纯 Java，零 Android 依赖）。
 *
 * v1.1.0 全面防死锁加固：
 * 1. 默认关闭（silentHideFacePayDialog=false），仅用户阅读风险提示并主动开启后生效；
 * 2. 纯指纹 [1]（sensorIds 不含人脸 ID）永远 100% 原样放行；
 * 3. 锁屏 / SystemUI 永远不激活静默模式；
 * 4. 硬红线：requireConfirmation == true 或 credentialAllowed == true 绝对禁止隐身！
 *    防止需要用户点击“确认”或切“设备密码”的弹窗因隐身不可见、不可点而发生交互死锁；
 * 5. 全错误码退场闭环：静默模式下收到任何生物识别报错（含可重试、锁定、硬件不可用、
 *    取消、厂商码、其他 modality 错误）均强制触发关窗退回，杜绝报错死锁。
 */
public final class SilentDialogPolicy {

    public enum ErrorFallbackAction {
        /** 非静默模式，不做额外关窗干预。 */
        NONE,
        /** 人脸可重试/锁定错误：等待播完 480ms 失败抖动后（550ms）关闭隐身弹窗退回原界面。 */
        DELAYED_CLOSE_AFTER_SHAKE,
        /** 其他任意硬错误/非人脸错误：立刻关闭隐身弹窗，绝不滞留死锁。 */
        IMMEDIATE_CLOSE
    }

    private SilentDialogPolicy() {}

    public static boolean shouldSilenceDialog(int[] sensorIds,
                                              int[] faceSensorIds,
                                              boolean credentialAllowed,
                                              boolean requireConfirmation,
                                              String opPackageName,
                                              String title,
                                              String subtitle,
                                              String description,
                                              FacePayConfig config) {
        FacePayConfig cfg = config == null ? FacePayConfig.defaults() : config;
        if (!cfg.enabled || !cfg.silentHideFacePayDialog) {
            return false;
        }
        if (opPackageName == null || PolicyFilter.isAlwaysExcluded(opPackageName.trim())) {
            return false;
        }
        if (!containsFaceSensor(sensorIds, faceSensorIds)) {
            // 红线：纯指纹 [1] 弹窗永远 100% 原样放行，绝不隐身！
            return false;
        }
        if (requireConfirmation || credentialAllowed) {
            // 红线：需要用户点击确认或支持切换设备凭据的弹窗绝对禁止隐身，防止死锁！
            return false;
        }

        PolicyFilter.Decision d = PolicyFilter.evaluate(
                opPackageName.trim(), title, subtitle, description, cfg.triggerMode);
        return d.allowed;
    }

    /**
     * 静默模式下的全错误码防死锁退场决策：
     * - 非静默模式：NONE；
     * - 静默模式 + 人脸可重试/锁定错误（100/3/2/16/7/9）：先播抖动再 550ms 关窗；
     * - 静默模式 + 其他任意错误码或任意 modality 错误：立刻关窗，杜绝死锁。
     */
    public static ErrorFallbackAction evaluateErrorFallback(boolean silentMode,
                                                            int modality,
                                                            int errorCode) {
        if (!silentMode) {
            return ErrorFallbackAction.NONE;
        }
        if (modality == AuthConstants.MODALITY_FACE
                && (AuthConstants.isRetryableFaceError(errorCode)
                || AuthConstants.isLockoutFaceError(errorCode))) {
            return ErrorFallbackAction.DELAYED_CLOSE_AFTER_SHAKE;
        }
        return ErrorFallbackAction.IMMEDIATE_CLOSE;
    }

    /** 静默模式下收敛最大扫描超时至 6000ms，防隐形弹窗久等卡死。 */
    public static long effectiveScanTimeoutMs(boolean silentMode, FacePayConfig config) {
        long base = config == null ? AuthConstants.DETECTING_TIMEOUT_MS : config.timeoutMs;
        return silentMode ? Math.min(base, AuthConstants.SILENT_FACE_SCAN_TIMEOUT_MS) : base;
    }

    /** 独立于状态机的硬看门狗时限（总比扫描超时多 600ms，确保异常时仍必闭环）。 */
    public static long hardWatchdogTimeoutMs(FacePayConfig config) {
        return effectiveScanTimeoutMs(true, config) + AuthConstants.SILENT_HARD_WATCHDOG_EXTRA_MS;
    }

    public static boolean containsFaceSensor(int[] sensorIds, int[] faceSensorIds) {
        if (sensorIds == null || sensorIds.length == 0) return false;
        int[] effectiveFaceIds = (faceSensorIds != null && faceSensorIds.length > 0)
                ? faceSensorIds
                : new int[]{AuthConstants.DEFAULT_FACE_SENSOR_ID};
        for (int sid : sensorIds) {
            for (int fid : effectiveFaceIds) {
                if (sid == fid) return true;
            }
        }
        return false;
    }
}
