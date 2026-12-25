package com.facepayisland.core;

/**
 * 生物识别支付动画核心常量与阻尼抖动曲线（纯 Java，零 Android 依赖）。
 * 彻底零星流内部逆向常量、零支付密码常量。
 */
public final class AuthConstants {

    private AuthConstants() {}

    // ── BiometricAuthenticator Modality ──
    public static final int MODALITY_FINGERPRINT = 2;
    public static final int MODALITY_FACE = 8;

    // ── 真机默认 Face 传感器 ID（动态读取 mFaceProps 失败时兜底） ──
    public static final int DEFAULT_FACE_SENSOR_ID = 4;

    // ── BiometricConstants Error Codes（SystemUI AuthController.onBiometricError） ──
    public static final int ERROR_HW_UNAVAILABLE = 1;
    public static final int ERROR_UNABLE_TO_PROCESS = 2;
    public static final int ERROR_TIMEOUT = 3;
    public static final int ERROR_CANCELED = 5;
    public static final int ERROR_LOCKOUT = 7;
    public static final int ERROR_VENDOR = 8;
    public static final int ERROR_LOCKOUT_PERMANENT = 9;
    public static final int ERROR_RE_ENROLL = 16;
    public static final int ERROR_BIOMETRIC_PAUSED_REJECTED = 100;

    // ── BiometricPrompt Dismissed Reasons ──
    public static final int DISMISSED_REASON_BIOMETRIC_CONFIRMED = 1;
    public static final int DISMISSED_REASON_NEGATIVE = 2;
    public static final int DISMISSED_REASON_USER_CANCEL = 3;
    public static final int DISMISSED_REASON_BIOMETRIC_CONFIRM_NOT_REQUIRED = 4;
    public static final int DISMISSED_REASON_ERROR = 5;
    public static final int DISMISSED_REASON_SERVER_REQUESTED = 6;
    public static final int DISMISSED_REASON_CREDENTIAL_CONFIRMED = 7;
    public static final int DISMISSED_REASON_CONTENT_VIEW_MORE_OPTIONS = 8;
    public static final int DISMISSED_REASON_ERROR_NO_WM = 9;
    public static final int DISMISSED_REASON_FALLBACK_OPTION_BASE = 20;
    public static final int DISMISSED_REASON_FALLBACK_OPTION_MAX = 24;

    // ── SystemUI 独立自绘浮层窗口常量（仅操作本模块自有窗口，不触碰星流窗口） ──
    public static final int WINDOW_TYPE_NAVIGATION_BAR_PANEL = 2024;
    public static final int WINDOW_TYPE_SYSTEM_ERROR = 2010;
    public static final int WINDOW_TYPE_STATUS_BAR_SUB_PANEL = 2017;
    /** 透传触摸、不抢焦点、铺满含状态栏区域、硬件加速。 */
    public static final int OVERLAY_WINDOW_FLAGS = 0x01080338;

    // ── 星河岛官方公开 SDK 0.1.3 本地状态桥接常量（纯公开接口，零逆向） ──
    public static final String ISLAND_BRIDGE_AUTHORITY = "com.islandrelay.IslandBridge";
    public static final String ISLAND_ACTIVITY_ID = "facepay_auth";
    public static final String BRIDGE_METHOD_START = "start";
    public static final String BRIDGE_METHOD_HELP = "help";
    public static final String BRIDGE_METHOD_FAIL_RETRY = "fail_retry";
    public static final String BRIDGE_METHOD_SUCCESS = "success";
    public static final String BRIDGE_METHOD_FAIL_DISMISS = "fail_dismiss";
    public static final String BRIDGE_METHOD_DISMISS = "dismiss";
    public static final String BRIDGE_METHOD_PING = "ping";
    public static final String BRIDGE_EXTRA_SESSION_ID = "session_id";
    public static final String BRIDGE_EXTRA_MESSAGE = "message";
    public static final String BRIDGE_EXTRA_TIMEOUT_MS = "timeout_ms";
    public static final String BRIDGE_RESULT_ACCEPTED = "accepted";
    public static final String BRIDGE_RESULT_STATE = "state";
    public static final String BRIDGE_RESULT_CODE = "result_code";
    /** 官方 SDK Outro 收尾在星河岛展示约 1.6s，用于状态机安全释放窗口期。 */
    public static final long OFFICIAL_SDK_OUTRO_RESET_MS = 1600L;

    /** 触发源 B（前摄原生刷脸）独立会话 ID 基址，避免与系统 BiometricPrompt requestId 冲突。 */
    public static final long CAMERA_FACE_SESSION_BASE = 0x4650_0000_0000L;

    // ── 静默隐身系统弹窗防死锁超时常量（仅在用户主动开启高级开关时生效） ──
    /** 静默模式下收敛最大扫描超时至 6s，超时自动退回原支付界面防卡死。 */
    public static final long SILENT_FACE_SCAN_TIMEOUT_MS = 6000L;
    /** 静默模式下扫脸可重试/锁定失败播完 480ms 抖动后的退场延迟。 */
    public static final long SILENT_FAIL_FALLBACK_DELAY_MS = 550L;
    /** 独立于状态机的硬看门狗裕量（确保即便状态机切换或异常也必闭环）。 */
    public static final long SILENT_HARD_WATCHDOG_EXTRA_MS = 600L;
    /** 静默模式下认证通过后若系统弹窗未自动关闭的最终硬保护超时。 */
    public static final long SILENT_POST_AUTH_WATCHDOG_MS = 2000L;

    // ── 独立自绘 Face ID 动效视觉与时间轴基线 ──
    public static final float CARD_WIDTH_DP = 120f;
    public static final float CARD_HEIGHT_DP = 96f;
    public static final float CARD_CORNER_DP = 26f;
    public static final int CARD_CORNER_MIN_DP = 16;
    public static final int CARD_CORNER_MAX_DP = 36;
    public static final int CARD_OFFSET_Y_MIN_DP = -12;
    public static final int CARD_OFFSET_Y_MAX_DP = 36;
    public static final float CARD_TOP_DP = 50f;
    public static final float ICON_SCALE = 0.46f;
    public static final float SPRING_BOUNCE = 55f;
    public static final float SPRING_DAMPING_RATIO = 0.64f;
    public static final float SPRING_ANGULAR_FREQ = 9.2f;
    public static final long EXPAND_DURATION_MS = 340L;
    public static final long STATE_MORPH_DURATION_MS = 180L;

    public static final long DETECTING_TIMEOUT_MS = 8000L;
    public static final long CONTENT_FADE_MS = 120L;
    public static final long RESULT_DURATION_MS = 670L;
    public static final long RESULT_HOLD_MS = 240L;
    public static final long DISMISS_CONTENT_MS = 180L;
    public static final long SUCCESS_TOTAL_MS =
            RESULT_DURATION_MS + RESULT_HOLD_MS + DISMISS_CONTENT_MS; // 1090ms
    public static final long SUCCESS_SAFETY_TIMEOUT_MS = 1600L;

    public static final long SHAKE_DURATION_MS = 480L;
    public static final float SHAKE_AMPLITUDE_DP = 10f;
    public static final long SHAKE_DISMISS_SAFETY_TIMEOUT_MS = 1200L;
    public static final long DISMISS_SAFETY_TIMEOUT_MS = 600L;

    // ── 配色（ARGB） ──
    public static final int COLOR_CARD_BG = 0xFF000000;
    public static final int COLOR_DETECT_CYAN = 0xFF38BDF8;
    public static final int COLOR_DETECT_BLUE = 0xFF60A5FA;
    public static final int COLOR_DETECT_WHITE = 0xFFFFFFFF;
    public static final int COLOR_SUCCESS_GREEN = 0xFF30D158;
    public static final int COLOR_FAIL_PINK = 0xFFF18F9E;

    public static boolean isRetryableFaceError(int error) {
        return error == ERROR_BIOMETRIC_PAUSED_REJECTED
                || error == ERROR_TIMEOUT
                || error == ERROR_UNABLE_TO_PROCESS
                || error == ERROR_RE_ENROLL;
    }

    public static boolean isLockoutFaceError(int error) {
        return error == ERROR_LOCKOUT || error == ERROR_LOCKOUT_PERMANENT;
    }

    public static boolean isSuccessDismissReason(int reason) {
        return reason == DISMISSED_REASON_BIOMETRIC_CONFIRM_NOT_REQUIRED
                || reason == DISMISSED_REASON_BIOMETRIC_CONFIRMED;
    }

    /**
     * 5 半周期阻尼正弦抖动曲线：sin(t * 5π) * amplitude * (1 - t)。
     */
    public static float computeShakeOffset(float progress, float amplitudePx) {
        float t = Math.max(0f, Math.min(1f, progress));
        return (float) (Math.sin(t * 5.0 * Math.PI) * amplitudePx * (1.0f - t));
    }

    /**
     * 端点精确归一化的欠阻尼物理弹簧曲线（0 → 轻过冲 → 1），用于丝滑展开动画。
     */
    public static float computeSpringExpand(float progress) {
        if (progress <= 0f) return 0f;
        if (progress >= 1f) return 1f;
        double zeta = SPRING_DAMPING_RATIO;
        double omega = SPRING_ANGULAR_FREQ;
        double omegaD = omega * Math.sqrt(1.0 - zeta * zeta);
        double factor = zeta / Math.sqrt(1.0 - zeta * zeta);

        double valT = 1.0 - Math.exp(-zeta * omega * progress)
                * (Math.cos(omegaD * progress) + factor * Math.sin(omegaD * progress));
        double valEnd = 1.0 - Math.exp(-zeta * omega)
                * (Math.cos(omegaD) + factor * Math.sin(omegaD));
        if (Math.abs(valEnd) < 1e-6) {
            return progress;
        }
        return (float) (valT / valEnd);
    }

    public static float easeOutCubic(float t) {
        float c = Math.max(0f, Math.min(1f, t));
        float inv = 1f - c;
        return 1f - inv * inv * inv;
    }
}
