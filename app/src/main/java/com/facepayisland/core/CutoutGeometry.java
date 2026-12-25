package com.facepayisland.core;

/**
 * 挖孔与独立自绘卡片几何计算（纯 Java，零 Android 依赖）。
 *
 * 严格基于 Android 系统公开 DisplayCutout 与屏幕尺寸/密度计算，
 * 支持自定义卡片尺寸档位、圆角半径与纵向微调偏移（均带屏幕安全边界裁剪），
 * 不读取任何第三方应用私有配置文件，不耦合任何第三方窗口几何。
 */
public final class CutoutGeometry {

    public static final int DEFAULT_BAND_REF_PX = 164;
    public static final int DEFAULT_BAND_REF_SCREEN_H = 2780;

    public final int screenW;
    public final int screenH;
    public final float density;
    public final float cardCornerDp;
    public final float cutoutCenterXFrac;
    public final float cutoutTopFrac;
    public final float cutoutBottomFrac;

    public static final class CardBounds {
        public final int x;
        public final int y;
        public final int width;
        public final int height;
        public final int cornerRadiusPx;
        public final boolean landscape;

        public CardBounds(int x, int y, int width, int height, int cornerRadiusPx, boolean landscape) {
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
            this.cornerRadiusPx = cornerRadiusPx;
            this.landscape = landscape;
        }

        @Override
        public String toString() {
            return "CardBounds{x=" + x + ", y=" + y + ", w=" + width
                    + ", h=" + height + ", r=" + cornerRadiusPx + ", land=" + landscape + "}";
        }
    }

    private CutoutGeometry(int screenW, int screenH, float density,
                           float cardCornerDp,
                           float cutoutCenterXFrac, float cutoutTopFrac, float cutoutBottomFrac) {
        this.screenW = Math.max(1, screenW);
        this.screenH = Math.max(1, screenH);
        this.density = density <= 0f ? 3f : density;
        this.cardCornerDp = cardCornerDp;
        this.cutoutCenterXFrac = clamp01(cutoutCenterXFrac);
        this.cutoutTopFrac = clamp01(cutoutTopFrac);
        this.cutoutBottomFrac = clamp01(cutoutBottomFrac);
    }

    /** 基于 Android 系统标准 DisplayCutout 坐标构建几何（无挖孔信息时自动屏宽居中并保留安全顶距）。 */
    public static CutoutGeometry fromDisplayCutout(int screenW, int screenH, float density,
                                                   int cutoutCenterXPx,
                                                   int cutoutTopPx,
                                                   int cutoutBottomPx) {
        int safeW = Math.max(1, screenW);
        int safeH = Math.max(1, screenH);
        float d = density <= 0f ? 3f : density;

        float cxFrac = cutoutCenterXPx > 0
                ? (float) cutoutCenterXPx / safeW
                : 0.5f;
        float topFrac = cutoutTopPx >= 0
                ? (float) cutoutTopPx / safeH
                : (12f * d) / safeH;
        int baseTop = Math.max(0, cutoutTopPx);
        float botFrac = cutoutBottomPx > baseTop
                ? (float) cutoutBottomPx / safeH
                : (36f * d) / safeH;

        return new CutoutGeometry(safeW, safeH, d, AuthConstants.CARD_CORNER_DP,
                cxFrac, topFrac, botFrac);
    }

    public int cutoutCenterPx() {
        return Math.round(screenW * cutoutCenterXFrac);
    }

    public int cutoutTopPx() {
        return Math.round(screenH * cutoutTopFrac);
    }

    public int cutoutBottomPx() {
        return Math.round(screenH * cutoutBottomFrac);
    }

    /** 估算顶部状态栏/挖孔安全带高度（按屏幕长边比例缩放并保底 52dp）。 */
    public int bandHeightPx() {
        float ratio = (float) DEFAULT_BAND_REF_PX / DEFAULT_BAND_REF_SCREEN_H;
        int byRatio = Math.round(Math.max(screenW, screenH) * ratio);
        int minPx = Math.round(density * 52f);
        return Math.max(minPx, byRatio);
    }

    /** 兼容既有签名：以标准卡片尺寸与 0 偏移计算位置。 */
    public CardBounds computeCardBounds(FacePayConfig.PositionMode positionMode) {
        return computeCardBounds(positionMode, OverlayTheme.OCEAN_PRISM, CardSizePreset.STANDARD, 0, 0);
    }

    /** 根据完整配置计算独立自绘人脸卡片最终位置与尺寸（完整适配 10 套差异化版式宽高）。 */
    public CardBounds computeCardBounds(FacePayConfig config) {
        FacePayConfig c = config == null ? FacePayConfig.defaults() : config;
        return computeCardBounds(c.positionMode, c.overlayTheme, c.cardSize, c.cardCornerDp, c.cardOffsetYDp);
    }

    /** 兼容 4 参数签名（默认使用星海棱镜基准比例）。 */
    public CardBounds computeCardBounds(FacePayConfig.PositionMode positionMode,
                                        CardSizePreset sizePreset,
                                        int cornerDpOverride,
                                        int offsetYDp) {
        return computeCardBounds(positionMode, OverlayTheme.OCEAN_PRISM, sizePreset, cornerDpOverride, offsetYDp);
    }

    /**
     * 计算独立自绘人脸卡片最终位置与尺寸（单位 px）。
     *
     * - 竖屏 BELOW_CUTOUT（默认）：居中于挖孔与顶部状态带下方，留出 10dp 呼吸间隙，再叠加用户纵向微调；
     * - 竖屏 WRAP_CUTOUT：居中包裹前摄挖孔顶部，再叠加用户纵向微调；
     * - 横屏（screenW > screenH）：固定顶部居中、顶距 12dp，避免遮挡底部验证弹窗。
     */
    public CardBounds computeCardBounds(FacePayConfig.PositionMode positionMode,
                                        OverlayTheme theme,
                                        CardSizePreset sizePreset,
                                        int cornerDpOverride,
                                        int offsetYDp) {
        OverlayTheme t = theme == null ? OverlayTheme.OCEAN_PRISM : theme;
        CardSizePreset size = sizePreset == null ? CardSizePreset.STANDARD : sizePreset;
        int cardW = Math.round(t.scaledWidthDp(size) * density);
        int cardH = Math.round(t.scaledHeightDp(size) * density);
        int cornerPx = Math.round(t.resolveCornerDp(size, cornerDpOverride) * density);
        int marginPx = Math.round(8f * density);
        boolean landscape = screenW > screenH;

        int centerX;
        int topY;

        if (landscape) {
            centerX = screenW / 2;
            topY = Math.round(12f * density);
        } else {
            centerX = cutoutCenterPx();
            FacePayConfig.PositionMode mode = positionMode == null
                    ? FacePayConfig.PositionMode.BELOW_CUTOUT
                    : positionMode;
            if (mode == FacePayConfig.PositionMode.WRAP_CUTOUT) {
                topY = Math.max(Math.round(4f * density),
                        cutoutTopPx() - Math.round(6f * density));
            } else {
                int gapPx = Math.round(10f * density);
                int belowBand = bandHeightPx() + gapPx;
                int belowCutout = cutoutBottomPx() + gapPx;
                int minTop = Math.round(AuthConstants.CARD_TOP_DP * density);
                topY = Math.max(minTop, Math.max(belowBand, belowCutout));
            }
            int clampedOffDp = Math.max(AuthConstants.CARD_OFFSET_Y_MIN_DP,
                    Math.min(AuthConstants.CARD_OFFSET_Y_MAX_DP, offsetYDp));
            topY += Math.round(clampedOffDp * density);
        }

        int x = centerX - cardW / 2;
        int maxX = Math.max(marginPx, screenW - cardW - marginPx);
        if (x < marginPx) x = marginPx;
        if (x > maxX) x = maxX;

        int minY = Math.round(4f * density);
        int maxY = Math.max(minY, screenH - cardH - marginPx);
        if (topY < minY) topY = minY;
        if (topY > maxY) topY = maxY;

        return new CardBounds(x, topY, cardW, cardH, cornerPx, landscape);
    }

    private static float clamp01(float v) {
        if (Float.isNaN(v) || Float.isInfinite(v)) return 0.5f;
        if (v < 0f) return 0f;
        if (v > 1f) return 1f;
        return v;
    }
}
