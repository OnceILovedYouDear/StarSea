package com.facepayisland.core;

/**
 * 模块运行时配置（不可变值对象，纯 Java，零 Android 依赖）。
 *
 * v1.2.0 升级：
 * - 完整保持 v1.1.0 合规边界（零支付密码托管、零星流内部逆向、默认关闭静默隐身）；
 * - 新增独立自绘原创多主题与精细可定制配置：
 *   overlayTheme（5 套原创动效主题）、accentPreset（6 档强调色系）、
 *   cardSize（精致/标准/舒展）、cardCornerDp（0=自动 或 16..36dp）、
 *   cardOffsetYDp（-12..+36dp 纵向微调）、particlesEnabled、shakeEnabled；
 * - 继续维护单调 configVersion，彻底杜绝离线修改在重连后被远端旧值覆盖。
 */
public final class FacePayConfig {

    public static final String PREFS_GROUP = "facepay_config";

    public static final String KEY_ENABLED = "enabled";
    public static final String KEY_RENDER_MODE = "render_mode";
    public static final String KEY_TRIGGER_MODE = "trigger_mode";
    public static final String KEY_POSITION_MODE = "position_mode";
    public static final String KEY_NATIVE_CAMERA_FACE_ENABLED = "native_camera_face_enabled";
    public static final String KEY_HIDE_NATIVE_ICON_PURE_FACE = "hide_native_icon_pure_face";
    public static final String KEY_SILENT_HIDE_FACE_PAY_DIALOG = "silent_hide_face_pay_dialog";
    public static final String KEY_TIMEOUT_MS = "timeout_ms";
    public static final String KEY_CONFIG_VERSION = "config_version";

    // v1.2.0 原创多主题与外观定制配置键
    public static final String KEY_OVERLAY_THEME = "overlay_theme";
    public static final String KEY_ACCENT_PRESET = "accent_preset";
    public static final String KEY_CARD_SIZE = "card_size";
    public static final String KEY_CARD_CORNER_DP = "card_corner_dp";
    public static final String KEY_CARD_OFFSET_Y_DP = "card_offset_y_dp";
    public static final String KEY_PARTICLES_ENABLED = "particles_enabled";
    public static final String KEY_SHAKE_ENABLED = "shake_enabled";

    // 旧版敏感/废弃键名（仅用于升级同步时主动擦除远端与本地遗留，不再读取业务含义）
    public static final String LEGACY_KEY_WECHAT_FACE_PAY = "wechat_face_pay_enabled";
    public static final String LEGACY_KEY_WECHAT_PWD_ENVELOPE = "wechat_pwd_envelope";
    public static final String LEGACY_KEY_PREFER_ASTRA_NATIVE = "prefer_astraflow_native";
    public static final String LEGACY_KEY_FADE_ASTRA_ON_WRAP = "fade_astra_on_wrap";
    public static final String LEGACY_KEY_SILENT_HIDE_SYSTEM_DIALOG = "silent_hide_system_dialog";
    public static final String LEGACY_KEY_SILENT_HIDE_ALL = "silent_hide_all_face_pay_dialog";

    public enum RenderMode {
        /** 默认推荐：优先使用星河岛官方公开 SDK 0.1.3 投岛，未安装/未就绪/未授权时自动回退独立自绘。 */
        OFFICIAL_SDK_WITH_FALLBACK("official_sdk_with_fallback"),
        /** 仅使用星河岛官方公开 SDK 0.1.3 投岛（不挂载 SystemUI 自绘浮层）。 */
        OFFICIAL_SDK_ONLY("official_sdk_only"),
        /** 仅使用基于系统 DisplayCutout 的独立自绘 60/120fps Face ID 多主题动效卡片。 */
        OVERLAY_ONLY("overlay_only");

        public final String wireValue;

        RenderMode(String wireValue) {
            this.wireValue = wireValue;
        }

        public static RenderMode fromWire(String raw) {
            if (OFFICIAL_SDK_ONLY.wireValue.equalsIgnoreCase(raw)) {
                return OFFICIAL_SDK_ONLY;
            }
            if (OVERLAY_ONLY.wireValue.equalsIgnoreCase(raw)) {
                return OVERLAY_ONLY;
            }
            return OFFICIAL_SDK_WITH_FALLBACK;
        }
    }

    public enum TriggerMode {
        /** 支付优先模式（默认）：命中主流支付/银行包名或 PromptInfo 支付关键词。 */
        PAYMENT_FIRST("payment_first"),
        /** 全非系统应用模式：除系统与锁屏外所有用户应用的人脸 BiometricPrompt 均触发。 */
        ALL_NON_SYSTEM("all_non_system");

        public final String wireValue;

        TriggerMode(String wireValue) {
            this.wireValue = wireValue;
        }

        public static TriggerMode fromWire(String raw) {
            if (ALL_NON_SYSTEM.wireValue.equalsIgnoreCase(raw)) {
                return ALL_NON_SYSTEM;
            }
            return PAYMENT_FIRST;
        }
    }

    public enum PositionMode {
        /** 摄像头下方居中展开（默认，避免遮挡前置挖孔与顶部状态带）。 */
        BELOW_CUTOUT("below_cutout"),
        /** 居中包孔模式（包裹前置摄像头挖孔，不修改任何第三方窗口透明度）。 */
        WRAP_CUTOUT("wrap_cutout");

        public final String wireValue;

        PositionMode(String wireValue) {
            this.wireValue = wireValue;
        }

        public static PositionMode fromWire(String raw) {
            if (WRAP_CUTOUT.wireValue.equalsIgnoreCase(raw)) {
                return WRAP_CUTOUT;
            }
            return BELOW_CUTOUT;
        }
    }

    public final boolean enabled;
    public final RenderMode renderMode;
    public final TriggerMode triggerMode;
    public final PositionMode positionMode;
    public final boolean nativeCameraFaceEnabled;
    public final boolean hideNativeIconPureFace;
    public final boolean silentHideFacePayDialog;
    public final long timeoutMs;
    public final long configVersion;

    public final OverlayTheme overlayTheme;
    public final AccentPreset accentPreset;
    public final CardSizePreset cardSize;
    /** 0 表示自动跟随 cardSize 推荐圆角，否则为 16..36dp。 */
    public final int cardCornerDp;
    /** 竖屏卡片纵向偏移微调（-12..36dp）。 */
    public final int cardOffsetYDp;
    public final boolean particlesEnabled;
    public final boolean shakeEnabled;

    /** 兼容既有 9 参构造：视觉定制字段采用默认主题配置。 */
    public FacePayConfig(boolean enabled,
                         RenderMode renderMode,
                         TriggerMode triggerMode,
                         PositionMode positionMode,
                         boolean nativeCameraFaceEnabled,
                         boolean hideNativeIconPureFace,
                         boolean silentHideFacePayDialog,
                         long timeoutMs,
                         long configVersion) {
        this(enabled, renderMode, triggerMode, positionMode,
                nativeCameraFaceEnabled, hideNativeIconPureFace,
                silentHideFacePayDialog, timeoutMs, configVersion,
                OverlayTheme.OCEAN_PRISM, AccentPreset.THEME_DEFAULT,
                CardSizePreset.STANDARD, 0, 0, true, true);
    }

    public FacePayConfig(boolean enabled,
                         RenderMode renderMode,
                         TriggerMode triggerMode,
                         PositionMode positionMode,
                         boolean nativeCameraFaceEnabled,
                         boolean hideNativeIconPureFace,
                         boolean silentHideFacePayDialog,
                         long timeoutMs,
                         long configVersion,
                         OverlayTheme overlayTheme,
                         AccentPreset accentPreset,
                         CardSizePreset cardSize,
                         int cardCornerDp,
                         int cardOffsetYDp,
                         boolean particlesEnabled,
                         boolean shakeEnabled) {
        this.enabled = enabled;
        this.renderMode = renderMode == null ? RenderMode.OFFICIAL_SDK_WITH_FALLBACK : renderMode;
        this.triggerMode = triggerMode == null ? TriggerMode.PAYMENT_FIRST : triggerMode;
        this.positionMode = positionMode == null ? PositionMode.BELOW_CUTOUT : positionMode;
        this.nativeCameraFaceEnabled = nativeCameraFaceEnabled;
        this.hideNativeIconPureFace = hideNativeIconPureFace;
        this.silentHideFacePayDialog = silentHideFacePayDialog;
        this.timeoutMs = clampTimeout(timeoutMs);
        this.configVersion = Math.max(0L, configVersion);
        this.overlayTheme = overlayTheme == null ? OverlayTheme.OCEAN_PRISM : overlayTheme;
        this.accentPreset = accentPreset == null ? AccentPreset.THEME_DEFAULT : accentPreset;
        this.cardSize = cardSize == null ? CardSizePreset.STANDARD : cardSize;
        this.cardCornerDp = clampCornerDp(cardCornerDp);
        this.cardOffsetYDp = clampOffsetYDp(cardOffsetYDp);
        this.particlesEnabled = particlesEnabled;
        this.shakeEnabled = shakeEnabled;
    }

    public static FacePayConfig defaults() {
        return new FacePayConfig(
                true,
                RenderMode.OFFICIAL_SDK_WITH_FALLBACK,
                TriggerMode.PAYMENT_FIRST,
                PositionMode.BELOW_CUTOUT,
                true,
                false,
                false,
                AuthConstants.DETECTING_TIMEOUT_MS,
                0L,
                OverlayTheme.OCEAN_PRISM,
                AccentPreset.THEME_DEFAULT,
                CardSizePreset.STANDARD,
                0,
                0,
                true,
                true
        );
    }

    /** 计算当前版式在当前尺寸档位下的实际宽度（dp）。 */
    public float effectiveWidthDp() {
        return overlayTheme.scaledWidthDp(cardSize);
    }

    /** 计算当前版式在当前尺寸档位下的实际高度（dp）。 */
    public float effectiveHeightDp() {
        return overlayTheme.scaledHeightDp(cardSize);
    }

    /** 计算生效后的卡片圆角（dp），自动按版式形状与尺寸档位解析。 */
    public float effectiveCornerDp() {
        return overlayTheme.resolveCornerDp(cardSize, cardCornerDp);
    }

    public FacePayConfig withEnabled(boolean v) {
        return new FacePayConfig(v, renderMode, triggerMode, positionMode,
                nativeCameraFaceEnabled, hideNativeIconPureFace,
                silentHideFacePayDialog, timeoutMs, configVersion,
                overlayTheme, accentPreset, cardSize, cardCornerDp, cardOffsetYDp,
                particlesEnabled, shakeEnabled);
    }

    public FacePayConfig withRenderMode(RenderMode v) {
        return new FacePayConfig(enabled, v, triggerMode, positionMode,
                nativeCameraFaceEnabled, hideNativeIconPureFace,
                silentHideFacePayDialog, timeoutMs, configVersion,
                overlayTheme, accentPreset, cardSize, cardCornerDp, cardOffsetYDp,
                particlesEnabled, shakeEnabled);
    }

    public FacePayConfig withTriggerMode(TriggerMode v) {
        return new FacePayConfig(enabled, renderMode, v, positionMode,
                nativeCameraFaceEnabled, hideNativeIconPureFace,
                silentHideFacePayDialog, timeoutMs, configVersion,
                overlayTheme, accentPreset, cardSize, cardCornerDp, cardOffsetYDp,
                particlesEnabled, shakeEnabled);
    }

    public FacePayConfig withPositionMode(PositionMode v) {
        return new FacePayConfig(enabled, renderMode, triggerMode, v,
                nativeCameraFaceEnabled, hideNativeIconPureFace,
                silentHideFacePayDialog, timeoutMs, configVersion,
                overlayTheme, accentPreset, cardSize, cardCornerDp, cardOffsetYDp,
                particlesEnabled, shakeEnabled);
    }

    public FacePayConfig withNativeCameraFaceEnabled(boolean v) {
        return new FacePayConfig(enabled, renderMode, triggerMode, positionMode,
                v, hideNativeIconPureFace,
                silentHideFacePayDialog, timeoutMs, configVersion,
                overlayTheme, accentPreset, cardSize, cardCornerDp, cardOffsetYDp,
                particlesEnabled, shakeEnabled);
    }

    public FacePayConfig withHideNativeIconPureFace(boolean v) {
        return new FacePayConfig(enabled, renderMode, triggerMode, positionMode,
                nativeCameraFaceEnabled, v,
                silentHideFacePayDialog, timeoutMs, configVersion,
                overlayTheme, accentPreset, cardSize, cardCornerDp, cardOffsetYDp,
                particlesEnabled, shakeEnabled);
    }

    public FacePayConfig withSilentHideFacePayDialog(boolean v) {
        return new FacePayConfig(enabled, renderMode, triggerMode, positionMode,
                nativeCameraFaceEnabled, hideNativeIconPureFace,
                v, timeoutMs, configVersion,
                overlayTheme, accentPreset, cardSize, cardCornerDp, cardOffsetYDp,
                particlesEnabled, shakeEnabled);
    }

    public FacePayConfig withTimeoutMs(long v) {
        return new FacePayConfig(enabled, renderMode, triggerMode, positionMode,
                nativeCameraFaceEnabled, hideNativeIconPureFace,
                silentHideFacePayDialog, v, configVersion,
                overlayTheme, accentPreset, cardSize, cardCornerDp, cardOffsetYDp,
                particlesEnabled, shakeEnabled);
    }

    public FacePayConfig withConfigVersion(long v) {
        return new FacePayConfig(enabled, renderMode, triggerMode, positionMode,
                nativeCameraFaceEnabled, hideNativeIconPureFace,
                silentHideFacePayDialog, timeoutMs, v,
                overlayTheme, accentPreset, cardSize, cardCornerDp, cardOffsetYDp,
                particlesEnabled, shakeEnabled);
    }

    public FacePayConfig withOverlayTheme(OverlayTheme v) {
        return new FacePayConfig(enabled, renderMode, triggerMode, positionMode,
                nativeCameraFaceEnabled, hideNativeIconPureFace,
                silentHideFacePayDialog, timeoutMs, configVersion,
                v, accentPreset, cardSize, cardCornerDp, cardOffsetYDp,
                particlesEnabled, shakeEnabled);
    }

    public FacePayConfig withAccentPreset(AccentPreset v) {
        return new FacePayConfig(enabled, renderMode, triggerMode, positionMode,
                nativeCameraFaceEnabled, hideNativeIconPureFace,
                silentHideFacePayDialog, timeoutMs, configVersion,
                overlayTheme, v, cardSize, cardCornerDp, cardOffsetYDp,
                particlesEnabled, shakeEnabled);
    }

    public FacePayConfig withCardSize(CardSizePreset v) {
        return new FacePayConfig(enabled, renderMode, triggerMode, positionMode,
                nativeCameraFaceEnabled, hideNativeIconPureFace,
                silentHideFacePayDialog, timeoutMs, configVersion,
                overlayTheme, accentPreset, v, cardCornerDp, cardOffsetYDp,
                particlesEnabled, shakeEnabled);
    }

    public FacePayConfig withCardCornerDp(int v) {
        return new FacePayConfig(enabled, renderMode, triggerMode, positionMode,
                nativeCameraFaceEnabled, hideNativeIconPureFace,
                silentHideFacePayDialog, timeoutMs, configVersion,
                overlayTheme, accentPreset, cardSize, v, cardOffsetYDp,
                particlesEnabled, shakeEnabled);
    }

    public FacePayConfig withCardOffsetYDp(int v) {
        return new FacePayConfig(enabled, renderMode, triggerMode, positionMode,
                nativeCameraFaceEnabled, hideNativeIconPureFace,
                silentHideFacePayDialog, timeoutMs, configVersion,
                overlayTheme, accentPreset, cardSize, cardCornerDp, v,
                particlesEnabled, shakeEnabled);
    }

    public FacePayConfig withParticlesEnabled(boolean v) {
        return new FacePayConfig(enabled, renderMode, triggerMode, positionMode,
                nativeCameraFaceEnabled, hideNativeIconPureFace,
                silentHideFacePayDialog, timeoutMs, configVersion,
                overlayTheme, accentPreset, cardSize, cardCornerDp, cardOffsetYDp,
                v, shakeEnabled);
    }

    public FacePayConfig withShakeEnabled(boolean v) {
        return new FacePayConfig(enabled, renderMode, triggerMode, positionMode,
                nativeCameraFaceEnabled, hideNativeIconPureFace,
                silentHideFacePayDialog, timeoutMs, configVersion,
                overlayTheme, accentPreset, cardSize, cardCornerDp, cardOffsetYDp,
                particlesEnabled, v);
    }

    private static long clampTimeout(long ms) {
        if (ms < 2000L) return 2000L;
        if (ms > 30000L) return 30000L;
        return ms;
    }

    private static int clampCornerDp(int dp) {
        if (dp <= 0) return 0; // 自动跟随尺寸预设
        if (dp < AuthConstants.CARD_CORNER_MIN_DP) return AuthConstants.CARD_CORNER_MIN_DP;
        if (dp > AuthConstants.CARD_CORNER_MAX_DP) return AuthConstants.CARD_CORNER_MAX_DP;
        return dp;
    }

    private static int clampOffsetYDp(int dp) {
        if (dp < AuthConstants.CARD_OFFSET_Y_MIN_DP) return AuthConstants.CARD_OFFSET_Y_MIN_DP;
        if (dp > AuthConstants.CARD_OFFSET_Y_MAX_DP) return AuthConstants.CARD_OFFSET_Y_MAX_DP;
        return dp;
    }

    @Override
    public String toString() {
        return "FacePayConfig{enabled=" + enabled
                + ", render=" + renderMode.wireValue
                + ", theme=" + overlayTheme.wireValue
                + ", accent=" + accentPreset.wireValue
                + ", size=" + cardSize.wireValue
                + ", corner=" + cardCornerDp
                + ", offY=" + cardOffsetYDp
                + ", particles=" + particlesEnabled
                + ", shake=" + shakeEnabled
                + ", trigger=" + triggerMode.wireValue
                + ", pos=" + positionMode.wireValue
                + ", camFace=" + nativeCameraFaceEnabled
                + ", hidePureFace=" + hideNativeIconPureFace
                + ", silentDlg=" + silentHideFacePayDialog
                + ", timeoutMs=" + timeoutMs
                + ", ver=" + configVersion + "}";
    }
}
