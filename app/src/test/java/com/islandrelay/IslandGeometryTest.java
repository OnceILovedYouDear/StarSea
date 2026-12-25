package com.islandrelay;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * IslandGeometry 纯 JVM 单元测试：
 * 验证纯本地屏幕几何默认值、负尺寸保护与 bandHeightPx 下限换算（无任何宿主私有配置耦合）。
 */
public class IslandGeometryTest {

    private static final float EPS = 1e-5f;

    @Test
    public void defaults_usesPureLocalGeometry() {
        IslandGeometry g = IslandGeometry.defaults(1264, 2780);
        assertEquals(1264, g.screenW);
        assertEquals(2780, g.screenH);
        assertEquals(IslandGeometry.DEFAULT_RADIUS_DP, g.radiusDp, EPS);
        assertEquals(IslandGeometry.DEFAULT_WIDTH_MAX_FRAC, g.widthMaxFrac(), EPS);
        assertTrue(g.toString().contains("1264x2780"));
    }

    @Test
    public void defaults_clampsNegativeScreenDimensions() {
        IslandGeometry g = IslandGeometry.defaults(-100, -200);
        assertEquals(0, g.screenW);
        assertEquals(0, g.screenH);
        assertEquals(Math.round(3.0f * IslandGeometry.DEFAULT_MIN_BAND_DP), g.bandHeightPx(3.0f));
    }

    @Test
    public void bandHeightPx_scalesWithScreenHeightAndEnforcesMin() {
        IslandGeometry tall = IslandGeometry.defaults(1440, 3200);
        int expectedTall = Math.round(3200 * IslandGeometry.DEFAULT_BAND_HEIGHT_RATIO);
        assertEquals(expectedTall, tall.bandHeightPx(3.0f));

        // 矮屏 + 高密度时命中 52dp 下限保护
        IslandGeometry shortHighDensity = IslandGeometry.defaults(720, 1280);
        assertEquals(Math.round(3.0f * IslandGeometry.DEFAULT_MIN_BAND_DP),
                shortHighDensity.bandHeightPx(3.0f));

        // 矮屏 + 低密度时按比例计算
        int expectedShortLow = Math.round(1280 * IslandGeometry.DEFAULT_BAND_HEIGHT_RATIO);
        assertEquals(expectedShortLow, shortHighDensity.bandHeightPx(1.0f));
    }
}
