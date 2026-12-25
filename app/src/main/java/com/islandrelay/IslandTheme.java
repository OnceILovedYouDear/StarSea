package com.islandrelay;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;

/**
 * 回复面板本地主题样式（纯本应用内置默认视觉参数）。
 *
 * 合规约束：
 *   - 零 Root 调用，绝不读取宿主或其他应用的私有 SharedPreferences / 配置文件；
 *   - 不耦合星流内部实现或私有样式格式。
 */
public final class IslandTheme {

    /** 默认强调色。 */
    private static final int DEFAULT_ACCENT = 0xFF0A84FF;

    public final IslandGeometry geometry;
    public final int accentColor;
    /** 面板背景是否深色。 */
    public final boolean dark;

    private IslandTheme(IslandGeometry g, int accent, boolean dark) {
        this.geometry = g;
        this.accentColor = accent;
        this.dark = dark;
    }

    /** 返回本应用内置标准主题（零 I/O、零 Root、零外部耦合）。 */
    public static IslandTheme defaults(Context ctx) {
        int w = ctx.getResources().getDisplayMetrics().widthPixels;
        int h = ctx.getResources().getDisplayMetrics().heightPixels;
        return new IslandTheme(IslandGeometry.defaults(w, h), DEFAULT_ACCENT, true);
    }

    // ───────────────────── 绘制用 ─────────────────────

    /** 面板圆角像素。 */
    public int radiusPx(float density) {
        return Math.round(geometry.radiusDp * density);
    }

    /** 面板背景：顶部圆角深/浅渐变。 */
    public Drawable panelBackground(float density) {
        int r = radiusPx(density);
        int top = dark ? 0xF2161A20 : 0xF7FFFFFF;
        int bottom = dark ? 0xF20B0E12 : 0xFFFFFFFF;
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{top, bottom});
        g.setCornerRadii(new float[]{r, r, r, r, 0f, 0f, 0f, 0f});
        return g;
    }

    /** 主按钮底：标准强调色。 */
    public Drawable accentBackground(float density) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(accentColor);
        g.setCornerRadius(radiusPx(density) * 0.75f);
        return g;
    }

    /** 输入框底：低调内嵌。 */
    public Drawable inputBackground(float density) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(dark ? 0x14FFFFFF : 0x0D000000);
        g.setCornerRadius(radiusPx(density) * 0.6f);
        return g;
    }

    public int textPrimary() {
        return dark ? Color.WHITE : 0xFF101216;
    }

    public int textSecondary() {
        return dark ? 0x99FFFFFF : 0x8A000000;
    }

    /** 顶部细线。 */
    public Drawable hairline() {
        return new ColorDrawable(dark ? 0x22FFFFFF : 0x11000000);
    }
}
