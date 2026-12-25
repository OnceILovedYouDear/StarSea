package com.facepayisland.core;

/**
 * 独立自绘动效主色调预设（纯 Java，零 Android 依赖）。
 * 允许用户在保留主题几何结构与物理动效的前提下，自由混搭强调色系。
 */
public enum AccentPreset {

    THEME_DEFAULT("theme_default", "跟随主题", 0, 0, 0),
    OCEAN_CYAN("ocean_cyan", "星海青", 0xFF38BDF8, 0xFF6366F1, 0xFF38BDF8),
    MINT_EMERALD("mint_emerald", "翡翠绿", 0xFF34D399, 0xFF06B6D4, 0xFF34D399),
    AMBER_GOLD("amber_gold", "琥珀金", 0xFFF59E0B, 0xFFFBBF24, 0xFFF59E0B),
    SAKURA_ROSE("sakura_rose", "樱霞粉", 0xFFF472B6, 0xFFC084FC, 0xFFF472B6),
    PURE_WHITE("pure_white", "纯粹白", 0xFFFFFFFF, 0xFFCBD5E1, 0xFFE2E8F0);

    public final String wireValue;
    public final String displayName;
    public final int primaryColor;
    public final int secondaryColor;
    public final int glowColor;

    AccentPreset(String wireValue,
                 String displayName,
                 int primaryColor,
                 int secondaryColor,
                 int glowColor) {
        this.wireValue = wireValue;
        this.displayName = displayName;
        this.primaryColor = primaryColor;
        this.secondaryColor = secondaryColor;
        this.glowColor = glowColor;
    }

    public int resolvePrimary(OverlayTheme theme) {
        OverlayTheme t = theme == null ? OverlayTheme.OCEAN_PRISM : theme;
        return this == THEME_DEFAULT ? t.defaultPrimaryColor : primaryColor;
    }

    public int resolveSecondary(OverlayTheme theme) {
        OverlayTheme t = theme == null ? OverlayTheme.OCEAN_PRISM : theme;
        return this == THEME_DEFAULT ? t.defaultSecondaryColor : secondaryColor;
    }

    public int resolveGlow(OverlayTheme theme) {
        OverlayTheme t = theme == null ? OverlayTheme.OCEAN_PRISM : theme;
        return this == THEME_DEFAULT ? t.defaultGlowColor : glowColor;
    }

    public static AccentPreset fromWire(String raw) {
        if (raw == null || raw.isEmpty()) {
            return THEME_DEFAULT;
        }
        for (AccentPreset p : values()) {
            if (p.wireValue.equalsIgnoreCase(raw)) {
                return p;
            }
        }
        return THEME_DEFAULT;
    }
}
