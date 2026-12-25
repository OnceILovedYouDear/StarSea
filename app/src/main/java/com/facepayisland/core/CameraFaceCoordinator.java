package com.facepayisland.core;

/**
 * 触发源 B（前摄开关 + 顶层 Activity 双向交集）协调状态机（纯 Java，零 Android 依赖）。
 *
 * 严格遵循 #33 / #35 实证规律：
 * 1. 优先级仲裁：触发源 A（BiometricPrompt / AuthController）绝对高优先；
 *    仅当 sourceAIdle == true 时触发源 B 才允许激活；来源 A 一旦激活，来源 B 立刻让路收起。
 * 2. 双向交集（完美兼容乱序到达）：
 *    - 正常序：先切 FaceXActivity (+0ms) → 再 onCameraOpened (+52ms)；
 *    - 乱序：先 onCameraOpened → 再切 FaceXActivity；
 *    仅当 openFrontCameraPkg != null && openFrontCameraPkg.equals(topPkg)
 *    && NativeFacePayWhitelist.isWhitelisted(topPkg, topClassName)
 *    && !keyguardLocked && interactive && config.enabled && config.nativeCameraFaceEnabled 时启动扫描。
 * 3. 零残留立刻收起（不造假绿勾）：
 *    onCameraClosed(frontCamId) 或 topActivity 离开白名单，任一发生即刻发 STOP_GRACEFUL。
 */
public final class CameraFaceCoordinator {

    public enum ActionType {
        NONE,
        START_SCAN,
        STOP_GRACEFUL
    }

    public static final class Action {
        public final ActionType type;
        public final long sessionId;
        public final String packageName;
        public final String reason;

        private Action(ActionType type, long sessionId, String packageName, String reason) {
            this.type = type;
            this.sessionId = sessionId;
            this.packageName = packageName;
            this.reason = reason;
        }

        public static Action none() {
            return new Action(ActionType.NONE, -1L, null, null);
        }

        public static Action startScan(long sessionId, String pkg, String cls) {
            return new Action(ActionType.START_SCAN, sessionId, pkg, cls);
        }

        public static Action stopGraceful(long sessionId, String reason) {
            return new Action(ActionType.STOP_GRACEFUL, sessionId, null, reason);
        }

        @Override
        public String toString() {
            return "Action{" + type + ", sid=" + sessionId
                    + (packageName != null ? ", pkg=" + packageName : "")
                    + (reason != null ? ", reason=" + reason : "") + "}";
        }
    }

    private String openFrontCameraId;
    private String openFrontCameraPkg;
    private String topPkg;
    private String topClassName;

    private boolean active = false;
    private long activeSessionId = -1L;
    private long sessionSeq = 0L;

    public boolean isActive() {
        return active;
    }

    public long getActiveSessionId() {
        return activeSessionId;
    }

    public String getOpenFrontCameraPkg() {
        return openFrontCameraPkg;
    }

    /** 前置摄像头打开（附带当场拉取到的最新顶层 Activity，若拉取失败可传 null 沿用缓存）。 */
    public Action onFrontCameraOpened(String cameraId,
                                      String packageId,
                                      String freshTopPkg,
                                      String freshTopClass,
                                      boolean sourceAIdle,
                                      boolean keyguardLocked,
                                      boolean interactive,
                                      FacePayConfig config) {
        if (cameraId == null || packageId == null || packageId.trim().isEmpty()) {
            return Action.none();
        }
        this.openFrontCameraId = cameraId;
        this.openFrontCameraPkg = packageId.trim();
        if (freshTopPkg != null && !freshTopPkg.trim().isEmpty()) {
            this.topPkg = freshTopPkg.trim();
            this.topClassName = freshTopClass == null ? "" : freshTopClass.trim();
        }
        return evaluate(sourceAIdle, keyguardLocked, interactive, config, "camera_opened");
    }

    /** 前置摄像头关闭。 */
    public Action onFrontCameraClosed(String cameraId) {
        if (openFrontCameraId != null && cameraId != null && !openFrontCameraId.equals(cameraId)) {
            return Action.none();
        }
        this.openFrontCameraId = null;
        this.openFrontCameraPkg = null;
        if (active) {
            return stopActive("camera_closed");
        }
        return Action.none();
    }

    /** 顶层 Activity 变化（来自 TaskStackListener / 主动查询）。 */
    public Action onTopActivityChanged(String newTopPkg,
                                       String newTopClass,
                                       boolean sourceAIdle,
                                       boolean keyguardLocked,
                                       boolean interactive,
                                       FacePayConfig config) {
        this.topPkg = newTopPkg == null ? null : newTopPkg.trim();
        this.topClassName = newTopClass == null ? null : newTopClass.trim();
        return evaluate(sourceAIdle, keyguardLocked, interactive, config, "top_activity_changed");
    }

    /** 触发源 A（BiometricPrompt）激活：绝对高优先，立即让路收起触发源 B。 */
    public Action onSourceAActivated() {
        if (active) {
            return stopActive("preempted_by_biometric_prompt");
        }
        return Action.none();
    }

    /** 锁屏或息屏中断：立刻释放触发源 B，100% 让路锁屏人脸解锁。 */
    public Action onKeyguardOrScreenOff() {
        if (active) {
            return stopActive("keyguard_or_screen_off");
        }
        return Action.none();
    }

    /** 8000ms 超时兜底回收。 */
    public Action onTimeout(long sessionId) {
        if (!active || (sessionId >= 0 && sessionId != activeSessionId)) {
            return Action.none();
        }
        return stopActive("timeout");
    }

    /** 强制复位（热重载或清理时）。 */
    public void forceReset() {
        openFrontCameraId = null;
        openFrontCameraPkg = null;
        topPkg = null;
        topClassName = null;
        active = false;
        activeSessionId = -1L;
    }

    private Action evaluate(boolean sourceAIdle,
                            boolean keyguardLocked,
                            boolean interactive,
                            FacePayConfig config,
                            String triggerReason) {
        FacePayConfig cfg = config == null ? FacePayConfig.defaults() : config;
        boolean eligible = cfg.enabled
                && cfg.nativeCameraFaceEnabled
                && sourceAIdle
                && !keyguardLocked
                && interactive
                && openFrontCameraPkg != null
                && openFrontCameraPkg.equals(topPkg)
                && NativeFacePayWhitelist.isWhitelisted(topPkg, topClassName);

        if (eligible) {
            if (!active) {
                active = true;
                activeSessionId = AuthConstants.CAMERA_FACE_SESSION_BASE + (++sessionSeq);
                return Action.startScan(activeSessionId, topPkg, topClassName);
            }
            return Action.none();
        }

        if (active) {
            return stopActive(triggerReason + "_left_whitelist");
        }
        return Action.none();
    }

    private Action stopActive(String reason) {
        long sid = activeSessionId;
        active = false;
        activeSessionId = -1L;
        return Action.stopGraceful(sid, reason);
    }
}
