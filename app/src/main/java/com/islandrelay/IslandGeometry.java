package com.islandrelay;

/**
 * 本地回复面板几何参数（基于当前设备屏幕尺寸的纯本地默认比例，不读取也不解析外部应用私有配置）。
 */
public final class IslandGeometry {

    public static final float DEFAULT_RADIUS_DP = 24f;
    public static final float DEFAULT_BAND_HEIGHT_RATIO = 0.059f;
    public static final float DEFAULT_MIN_BAND_DP = 52f;
    public static final float DEFAULT_WIDTH_MAX_FRAC = 0.8f;

    /** 当前设备屏幕宽高（px）。 */
    public final int screenW;
    public final int screenH;
    /** 面板圆角（dp）。 */
    public final float radiusDp;

    private IslandGeometry(int screenW, int screenH, float radiusDp) {
        this.screenW = Math.max(0, screenW);
        this.screenH = Math.max(0, screenH);
        this.radiusDp = radiusDp;
    }

    /** 基于设备屏幕返回本应用默认几何参数。 */
    public static IslandGeometry defaults(int screenW, int screenH) {
        return new IslandGeometry(screenW, screenH, DEFAULT_RADIUS_DP);
    }

    /** 按屏高比例估算顶部留白高度，并保留 52dp 下限保护。 */
    public int bandHeightPx(float density) {
        int byRatio = Math.round(screenH * DEFAULT_BAND_HEIGHT_RATIO);
        int min = Math.round(density * DEFAULT_MIN_BAND_DP);
        return Math.max(min, byRatio);
    }

    /** 面板最大宽度比例。 */
    public float widthMaxFrac() {
        return DEFAULT_WIDTH_MAX_FRAC;
    }

    @Override
    public String toString() {
        return "IslandGeometry{" + screenW + "x" + screenH + ", radius=" + radiusDp + "}";
    }
}
