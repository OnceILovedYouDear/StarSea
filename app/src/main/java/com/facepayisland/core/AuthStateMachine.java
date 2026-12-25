package com.facepayisland.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 支付人脸动画核心状态机（纯 Java，零 Android 依赖）。
 *
 * 状态流转：
 *   IDLE ─(showDialog 含人脸且过策略)─▶ DETECTING
 *   DETECTING ─(help modality=8)─▶ DETECTING (轻提示)
 *   DETECTING / FAIL_RETRYABLE ─(authenticated modality=8)─▶ SUCCESS (播 1.09s 对勾后卸载)
 *   DETECTING / FAIL_RETRYABLE ─(authenticated modality=2)─▶ DISMISSING (指纹共存静默收起)
 *   DETECTING / FAIL_RETRYABLE ─(error modality=8, 100/3/2/16)─▶ FAIL_RETRYABLE (480ms 阻尼抖动)
 *   FAIL_RETRYABLE ─(retry)─▶ DETECTING
 *   DETECTING / FAIL_RETRYABLE ─(error modality=8, 7/9)─▶ DISMISSING (抖动后退场)
 *   DETECTING / FAIL_RETRYABLE ─(error modality=8, 5/1/8/other)─▶ DISMISSING (立即退场)
 *   SUCCESS ─(onDismissed reason=4/1 或 hideDialog)─▶ SUCCESS (延迟退场，等对勾 1.09s 播完)
 *   SUCCESS ─(onDismissed 其他 reason)─▶ DISMISSING (立即退场)
 *   任意非 IDLE ─(timeout / 动画结束)─▶ DISMISSING / IDLE
 *
 * 线程模型：本类自身不持锁跨外部回调，建议仅在主线程或调用方同步块内驱动。
 */
public final class AuthStateMachine {

    public enum State {
        IDLE,
        DETECTING,
        SUCCESS,
        FAIL_RETRYABLE,
        DISMISSING
    }

    public enum CommandType {
        SHOW_DETECTING,
        SHOW_HELP,
        SHOW_SUCCESS,
        SHOW_FAIL_RETRYABLE,
        RESUME_DETECTING,
        SHAKE_THEN_DISMISS,
        DISMISS_SILENT,
        DISMISS_IMMEDIATE,
        REMOVE_OVERLAY,
        SCHEDULE_TIMEOUT,
        CANCEL_TIMEOUT
    }

    public static final class Command {
        public final CommandType type;
        public final long requestId;
        public final boolean pureFaceSession;
        public final int code;
        public final long delayMs;
        public final String message;

        private Command(CommandType type, long requestId, boolean pureFaceSession,
                        int code, long delayMs, String message) {
            this.type = type;
            this.requestId = requestId;
            this.pureFaceSession = pureFaceSession;
            this.code = code;
            this.delayMs = delayMs;
            this.message = message;
        }

        public static Command showDetecting(long reqId, boolean pureFace, String opPkg) {
            return new Command(CommandType.SHOW_DETECTING, reqId, pureFace, 0, 0L, opPkg);
        }

        public static Command showHelp(long reqId, String msg) {
            return new Command(CommandType.SHOW_HELP, reqId, false, 0, 0L, msg);
        }

        public static Command showSuccess(long reqId) {
            return new Command(CommandType.SHOW_SUCCESS, reqId, false, 0, 0L, null);
        }

        public static Command showFailRetryable(long reqId, int errorCode) {
            return new Command(CommandType.SHOW_FAIL_RETRYABLE, reqId, false, errorCode, 0L, null);
        }

        public static Command resumeDetecting(long reqId) {
            return new Command(CommandType.RESUME_DETECTING, reqId, false, 0, 0L, null);
        }

        public static Command shakeThenDismiss(long reqId, int errorCode) {
            return new Command(CommandType.SHAKE_THEN_DISMISS, reqId, false, errorCode, 0L, null);
        }

        public static Command dismissSilent(long reqId) {
            return new Command(CommandType.DISMISS_SILENT, reqId, false, 0, 0L, "fingerprint_coex");
        }

        public static Command dismissImmediate(long reqId, String reason) {
            return new Command(CommandType.DISMISS_IMMEDIATE, reqId, false, 0, 0L, reason);
        }

        public static Command removeOverlay(long reqId) {
            return new Command(CommandType.REMOVE_OVERLAY, reqId, false, 0, 0L, null);
        }

        public static Command scheduleTimeout(long reqId, long delayMs) {
            return new Command(CommandType.SCHEDULE_TIMEOUT, reqId, false, 0, delayMs, null);
        }

        public static Command cancelTimeout(long reqId) {
            return new Command(CommandType.CANCEL_TIMEOUT, reqId, false, 0, 0L, null);
        }

        @Override
        public String toString() {
            return "Command{" + type + ", reqId=" + requestId
                    + (pureFaceSession ? ", pureFace" : "")
                    + (code != 0 ? ", code=" + code : "")
                    + (delayMs != 0 ? ", delayMs=" + delayMs : "")
                    + (message != null ? ", msg=" + message : "")
                    + "}";
        }
    }

    private State state = State.IDLE;
    private long activeRequestId = -1L;
    private boolean pureFaceSession = false;
    private boolean deferredDismissPending = false;
    private boolean pendingShakeDismiss = false;
    private long activeTimeoutMs = AuthConstants.DETECTING_TIMEOUT_MS;

    public State getState() {
        return state;
    }

    public long getActiveRequestId() {
        return activeRequestId;
    }

    public boolean isPureFaceSession() {
        return pureFaceSession;
    }

    public boolean isDeferredDismissPending() {
        return deferredDismissPending;
    }

    /**
     * 处理 AuthController.showAuthenticationDialog。
     *
     * @param requestId     系统会话 requestId
     * @param sensorIds     本次弹窗激活的传感器 ID 数组（如 [4] 或 [1, 4]）
     * @param faceSensorIds 设备所有人脸传感器 ID（至少含 1 个；空时兜底 [4]）
     */
    public List<Command> onShowDialog(long requestId,
                                      int[] sensorIds,
                                      int[] faceSensorIds,
                                      String opPackageName,
                                      String title,
                                      String subtitle,
                                      String description,
                                      FacePayConfig config) {
        FacePayConfig cfg = config == null ? FacePayConfig.defaults() : config;
        if (!cfg.enabled) {
            return Collections.emptyList();
        }
        if (sensorIds == null || sensorIds.length == 0) {
            return Collections.emptyList();
        }

        int[] effectiveFaceIds = (faceSensorIds != null && faceSensorIds.length > 0)
                ? faceSensorIds
                : new int[]{AuthConstants.DEFAULT_FACE_SENSOR_ID};

        int faceMatchedCount = 0;
        for (int sid : sensorIds) {
            if (containsInt(effectiveFaceIds, sid)) {
                faceMatchedCount++;
            }
        }
        if (faceMatchedCount == 0) {
            return Collections.emptyList();
        }

        PolicyFilter.Decision decision = PolicyFilter.evaluate(
                opPackageName, title, subtitle, description, cfg.triggerMode);
        if (!decision.allowed) {
            return Collections.emptyList();
        }

        List<Command> cmds = new ArrayList<>(3);
        if (state != State.IDLE && activeRequestId != -1L) {
            cmds.add(Command.cancelTimeout(activeRequestId));
        }

        boolean isPureFace = (sensorIds.length == faceMatchedCount);
        this.state = State.DETECTING;
        this.activeRequestId = requestId;
        this.pureFaceSession = isPureFace;
        this.deferredDismissPending = false;
        this.pendingShakeDismiss = false;
        this.activeTimeoutMs = cfg.timeoutMs;

        cmds.add(Command.showDetecting(requestId, isPureFace, opPackageName));
        cmds.add(Command.scheduleTimeout(requestId, activeTimeoutMs));
        return cmds;
    }

    /** 处理 AuthController.onBiometricHelp(modality, message)。 */
    public List<Command> onBiometricHelp(int modality, String message) {
        if (modality != AuthConstants.MODALITY_FACE) {
            return Collections.emptyList();
        }
        if (state != State.DETECTING) {
            return Collections.emptyList();
        }
        if (message == null || message.trim().isEmpty()) {
            return Collections.emptyList();
        }
        return Collections.singletonList(Command.showHelp(activeRequestId, message.trim()));
    }

    /** 处理 AuthController.onBiometricAuthenticated(modality)。 */
    public List<Command> onBiometricAuthenticated(int modality) {
        if (state == State.IDLE || state == State.DISMISSING) {
            return Collections.emptyList();
        }

        if (modality == AuthConstants.MODALITY_FACE) {
            if (state != State.DETECTING && state != State.FAIL_RETRYABLE) {
                return Collections.emptyList();
            }
            List<Command> cmds = new ArrayList<>(3);
            cmds.add(Command.cancelTimeout(activeRequestId));
            this.state = State.SUCCESS;
            this.deferredDismissPending = false;
            this.pendingShakeDismiss = false;
            cmds.add(Command.showSuccess(activeRequestId));
            cmds.add(Command.scheduleTimeout(activeRequestId, AuthConstants.SUCCESS_SAFETY_TIMEOUT_MS));
            return cmds;
        }

        if (modality == AuthConstants.MODALITY_FINGERPRINT) {
            // 共存弹窗下用户改按指纹通过：静默平滑收起人脸扫描态，严禁播人脸对勾或抖动
            List<Command> cmds = new ArrayList<>(3);
            cmds.add(Command.cancelTimeout(activeRequestId));
            this.state = State.DISMISSING;
            this.deferredDismissPending = false;
            this.pendingShakeDismiss = false;
            cmds.add(Command.dismissSilent(activeRequestId));
            cmds.add(Command.scheduleTimeout(activeRequestId, AuthConstants.DISMISS_SAFETY_TIMEOUT_MS));
            return cmds;
        }

        return Collections.emptyList();
    }

    /** 处理 AuthController.onBiometricError(modality, error, vendorCode)。 */
    public List<Command> onBiometricError(int modality, int error, int vendorCode) {
        if (modality != AuthConstants.MODALITY_FACE) {
            return Collections.emptyList();
        }
        if (state != State.DETECTING && state != State.FAIL_RETRYABLE) {
            return Collections.emptyList();
        }

        List<Command> cmds = new ArrayList<>(3);
        if (AuthConstants.isRetryableFaceError(error)) {
            this.state = State.FAIL_RETRYABLE;
            this.pendingShakeDismiss = false;
            cmds.add(Command.showFailRetryable(activeRequestId, error));
            cmds.add(Command.scheduleTimeout(activeRequestId, activeTimeoutMs));
            return cmds;
        }

        cmds.add(Command.cancelTimeout(activeRequestId));
        this.state = State.DISMISSING;
        this.deferredDismissPending = false;

        if (AuthConstants.isLockoutFaceError(error)) {
            this.pendingShakeDismiss = true;
            cmds.add(Command.shakeThenDismiss(activeRequestId, error));
            cmds.add(Command.scheduleTimeout(activeRequestId,
                    AuthConstants.SHAKE_DISMISS_SAFETY_TIMEOUT_MS));
            return cmds;
        }

        // ERROR_CANCELED (5), ERROR_HW_UNAVAILABLE (1), ERROR_VENDOR (8) 等硬错误立即退场
        this.pendingShakeDismiss = false;
        cmds.add(Command.dismissImmediate(activeRequestId, "error_" + error));
        cmds.add(Command.scheduleTimeout(activeRequestId, AuthConstants.DISMISS_SAFETY_TIMEOUT_MS));
        return cmds;
    }

    /** 处理重试恢复回调（onButtonTryAgain / onResumeAuthentication）。 */
    public List<Command> onRetryAuthentication() {
        return onRetryAuthentication(-1L);
    }

    /** 处理带 requestId 校验的重试恢复回调（防串会话）。 */
    public List<Command> onRetryAuthentication(long requestId) {
        if (state != State.FAIL_RETRYABLE) {
            return Collections.emptyList();
        }
        if (isMismatchedRequest(requestId)) {
            return Collections.emptyList();
        }
        this.state = State.DETECTING;
        this.pendingShakeDismiss = false;
        List<Command> cmds = new ArrayList<>(2);
        cmds.add(Command.resumeDetecting(activeRequestId));
        cmds.add(Command.scheduleTimeout(activeRequestId, activeTimeoutMs));
        return cmds;
    }

    /**
     * 处理用户点击切系统锁屏凭据/PIN（AuthContainerView$BiometricCallback.onUseDeviceCredential）。
     * 弹窗此时切换视图而非立即 onDismissed，需主动平滑收起顶部 Face ID 卡片。
     */
    public List<Command> onUseDeviceCredential(long requestId) {
        if (state == State.IDLE || state == State.DISMISSING || state == State.SUCCESS) {
            return Collections.emptyList();
        }
        if (isMismatchedRequest(requestId)) {
            return Collections.emptyList();
        }
        List<Command> cmds = new ArrayList<>(3);
        cmds.add(Command.cancelTimeout(activeRequestId));
        this.state = State.DISMISSING;
        this.deferredDismissPending = false;
        this.pendingShakeDismiss = false;
        cmds.add(Command.dismissImmediate(activeRequestId, "use_device_credential"));
        cmds.add(Command.scheduleTimeout(activeRequestId, AuthConstants.DISMISS_SAFETY_TIMEOUT_MS));
        return cmds;
    }

    /** 处理 AuthController.onDismissed(requestId, reason, credentialAttestation)。 */
    public List<Command> onDismissed(long requestId, int reason) {
        if (state == State.IDLE) {
            return Collections.emptyList();
        }
        if (isMismatchedRequest(requestId)) {
            return Collections.emptyList();
        }

        // 防闪断核心：成功通过 (reason=4/1) 且当前在播绿色对勾，延迟到对勾 1.09s 播完再销毁窗口
        if (state == State.SUCCESS && AuthConstants.isSuccessDismissReason(reason)) {
            this.deferredDismissPending = true;
            return Collections.emptyList();
        }

        // 若已在退场中：用户明确取消(2/3)可立刻打断抖动退场；其余避免重复发指令
        if (state == State.DISMISSING) {
            if (pendingShakeDismiss && (reason == AuthConstants.DISMISSED_REASON_NEGATIVE
                    || reason == AuthConstants.DISMISSED_REASON_USER_CANCEL)) {
                this.pendingShakeDismiss = false;
                List<Command> cmds = new ArrayList<>(3);
                cmds.add(Command.cancelTimeout(activeRequestId));
                cmds.add(Command.dismissImmediate(activeRequestId, "cancel_during_shake_" + reason));
                cmds.add(Command.scheduleTimeout(activeRequestId, AuthConstants.DISMISS_SAFETY_TIMEOUT_MS));
                return cmds;
            }
            return Collections.emptyList();
        }

        List<Command> cmds = new ArrayList<>(3);
        cmds.add(Command.cancelTimeout(activeRequestId));
        this.state = State.DISMISSING;
        this.deferredDismissPending = false;
        this.pendingShakeDismiss = false;
        cmds.add(Command.dismissImmediate(activeRequestId, "dismissed_" + reason));
        cmds.add(Command.scheduleTimeout(activeRequestId, AuthConstants.DISMISS_SAFETY_TIMEOUT_MS));
        return cmds;
    }

    /** 处理 AuthController.hideAuthenticationDialog(requestId)。 */
    public List<Command> onHideDialog(long requestId) {
        if (state == State.IDLE) {
            return Collections.emptyList();
        }
        if (isMismatchedRequest(requestId)) {
            return Collections.emptyList();
        }

        // 成功动画收尾期间同样延迟防闪断（由 1600ms 安全超时兜底，永不滞留）
        if (state == State.SUCCESS) {
            this.deferredDismissPending = true;
            return Collections.emptyList();
        }
        if (state == State.DISMISSING) {
            return Collections.emptyList();
        }

        List<Command> cmds = new ArrayList<>(3);
        cmds.add(Command.cancelTimeout(activeRequestId));
        this.state = State.DISMISSING;
        this.deferredDismissPending = false;
        this.pendingShakeDismiss = false;
        cmds.add(Command.dismissImmediate(activeRequestId, "hide_dialog"));
        cmds.add(Command.scheduleTimeout(activeRequestId, AuthConstants.DISMISS_SAFETY_TIMEOUT_MS));
        return cmds;
    }

    /** 处理扫描超时或成功/抖动/退场安全兜底超时。 */
    public List<Command> onTimeout(long requestId) {
        if (state == State.IDLE) {
            return Collections.emptyList();
        }
        if (isMismatchedRequest(requestId)) {
            return Collections.emptyList();
        }

        long id = activeRequestId;
        // SUCCESS (1600ms) 或 DISMISSING (600ms/1200ms) 安全超时已到期：
        // 不再等待动画回调，直接强制卸载窗口、恢复星流 alpha 并归位 IDLE，杜绝永久卡死。
        if (state == State.SUCCESS || state == State.DISMISSING) {
            resetInternal();
            List<Command> cmds = new ArrayList<>(2);
            cmds.add(Command.cancelTimeout(id));
            cmds.add(Command.removeOverlay(id));
            return cmds;
        }

        this.state = State.DISMISSING;
        this.deferredDismissPending = false;
        this.pendingShakeDismiss = false;
        List<Command> cmds = new ArrayList<>(3);
        cmds.add(Command.cancelTimeout(id));
        cmds.add(Command.dismissImmediate(id, "timeout"));
        cmds.add(Command.scheduleTimeout(id, AuthConstants.DISMISS_SAFETY_TIMEOUT_MS));
        return cmds;
    }

    /** 成功 1.09s 动画（670+240+180ms）完整播完后的回调。 */
    public List<Command> onSuccessAnimationFinished(long requestId) {
        if (state != State.SUCCESS) {
            return Collections.emptyList();
        }
        if (isMismatchedRequest(requestId)) {
            return Collections.emptyList();
        }
        long id = activeRequestId;
        resetInternal();
        List<Command> cmds = new ArrayList<>(2);
        cmds.add(Command.cancelTimeout(id));
        cmds.add(Command.removeOverlay(id));
        return cmds;
    }

    /** 收缩 / 抖动退场动画播完后的回调。 */
    public List<Command> onDismissAnimationFinished(long requestId) {
        if (state != State.DISMISSING) {
            return Collections.emptyList();
        }
        if (isMismatchedRequest(requestId)) {
            return Collections.emptyList();
        }
        long id = activeRequestId;
        resetInternal();
        List<Command> cmds = new ArrayList<>(2);
        cmds.add(Command.cancelTimeout(id));
        cmds.add(Command.removeOverlay(id));
        return cmds;
    }

    /** 强制重置（例如模块热重载或窗口移除异常时）。 */
    public void forceReset() {
        resetInternal();
    }

    private void resetInternal() {
        this.state = State.IDLE;
        this.activeRequestId = -1L;
        this.pureFaceSession = false;
        this.deferredDismissPending = false;
        this.pendingShakeDismiss = false;
    }

    private boolean isMismatchedRequest(long requestId) {
        return activeRequestId >= 0 && requestId >= 0 && requestId != activeRequestId;
    }

    private static boolean containsInt(int[] arr, int target) {
        for (int v : arr) {
            if (v == target) return true;
        }
        return false;
    }
}
