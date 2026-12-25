package com.facepayisland.core;

/**
 * 独立自绘卡片尺寸档位预设（纯 Java，零 Android 依赖）。
 * 兼顾经典方卡的精确 dp 尺寸与其他 9 套差异化版式的等比缩放倍率。
 */
public enum CardSizePreset {

    /** 精致小巧（0.88×）：减少顶部遮挡，适合轻量化提示。 */
    COMPACT("compact", "精致", 108f, 84f, 24, 0.48f, 0.88f),
    /** 经典均衡（1.00×，默认）：与既有 120×96dp / 26dp 几何保持完全一致。 */
    STANDARD("standard", "标准", 120f, 96f, 26, 0.46f, 1.00f),
    /** 舒展大卡（1.16×）：更开阔的动效展示舞台，视觉存在感更强。 */
    LARGE("large", "舒展", 142f, 112f, 32, 0.45f, 1.16f);

    public final String wireValue;
    public final String displayName;
    public final float widthDp;
    public final float heightDp;
    public final int defaultCornerDp;
    public final float iconScale;
    public final float scaleFactor;

    CardSizePreset(String wireValue,
                   String displayName,
                   float widthDp,
                   float heightDp,
                   int defaultCornerDp,
                   float iconScale,
                   float scaleFactor) {
        this.wireValue = wireValue;
        this.displayName = displayName;
        this.widthDp = widthDp;
        this.heightDp = heightDp;
        this.defaultCornerDp = defaultCornerDp;
        this.iconScale = iconScale;
        this.scaleFactor = scaleFactor;
    }

    public static CardSizePreset fromWire(String raw) {
        if (raw == null || raw.isEmpty()) {
            return STANDARD;
        }
        for (CardSizePreset s : values()) {
            if (s.wireValue.equalsIgnoreCase(raw)) {
                return s;
            }
        }
        return STANDARD;
    }
}
