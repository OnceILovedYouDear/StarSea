package com.islandrelay;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

/**
 * IslandGeometry 纯 JVM 单元测试：
 * 验证 feature_status_style 解析、默认值回落、异常字段容错及 bandHeightPx 换算。
 */
public class IslandGeometryTest {

    private static final float EPS = 1e-5f;

    @Test
    public void defaults_usesObservedMeasurements() {
        IslandGeometry g = IslandGeometry.defaults(1264, 2780);
        assertEquals(1264, g.screenW);
        assertEquals(2780, g.screenH);
        assertEquals(IslandGeometry.OBSERVED_SCREEN_W, g.legacyW);
        assertEquals(IslandGeometry.OBSERVED_SCREEN_H, g.legacyH);
        assertEquals(24f, g.radiusDp, EPS);
        assertEquals(0.8135826f, g.thickness, EPS);
        assertEquals(0.5f, g.cutoutCenterX, EPS);
        assertEquals(0.026618704f, g.cutoutTop, EPS);
        assertEquals(632, g.cutoutCenterPx());
        assertEquals(Math.round(2780 * 0.026618704f), g.cutoutTopPx());
        assertEquals(0.8f, g.widthMaxFrac(), EPS);
    }

    @Test
    public void parse_fullFeatureStatusStyle() {
        String style = "v1;floor=0.71524614;thickness=0.75;text=13.0;radius=28.5;"
                + "icon=0.825;widthmax=0.8;cutout=1;speed=1.0;precisecutout=1;"
                + "camera=0.48,0.031,0.058,0.026,TOP;"
                + "screen=panel:local:12345;legacy=0:1080x2400;rotation=0;"
                + "role=SINGLE;landscape=false;side=false";

        IslandGeometry g = IslandGeometry.parse(style, 1080, 2400);
        assertEquals(1080, g.screenW);
        assertEquals(2400, g.screenH);
        assertEquals(1080, g.legacyW);
        assertEquals(2400, g.legacyH);
        assertEquals(28.5f, g.radiusDp, EPS);
        assertEquals(0.75f, g.thickness, EPS);
        assertEquals(0.48f, g.cutoutCenterX, EPS);
        assertEquals(0.031f, g.cutoutTop, EPS);
        assertEquals(Math.round(1080 * 0.48f), g.cutoutCenterPx());
        assertEquals(Math.round(2400 * 0.031f), g.cutoutTopPx());
    }

    @Test
    public void parse_nullAndEmptyFallBackToDefaults() {
        IslandGeometry gNull = IslandGeometry.parse(null, 1080, 2340);
        assertEquals(1080, gNull.screenW);
        assertEquals(2340, gNull.screenH);
        assertEquals(24f, gNull.radiusDp, EPS);
        assertEquals(0.8135826f, gNull.thickness, EPS);
        assertEquals(0.5f, gNull.cutoutCenterX, EPS);
        assertEquals(0.026618704f, gNull.cutoutTop, EPS);
        assertEquals(IslandGeometry.OBSERVED_SCREEN_W, gNull.legacyW);
        assertEquals(IslandGeometry.OBSERVED_SCREEN_H, gNull.legacyH);

        IslandGeometry gEmpty = IslandGeometry.parse("", 1440, 3200);
        assertEquals(1440, gEmpty.screenW);
        assertEquals(3200, gEmpty.screenH);
        assertEquals(24f, gEmpty.radiusDp, EPS);
        assertEquals(IslandGeometry.OBSERVED_SCREEN_W, gEmpty.legacyW);
        assertEquals(IslandGeometry.OBSERVED_SCREEN_H, gEmpty.legacyH);
    }

    @Test
    public void parse_partialFieldsFallBackForMissingOnes() {
        IslandGeometry g = IslandGeometry.parse("radius=18.0;legacy=1440x3200", 1440, 3200);
        assertEquals(18.0f, g.radiusDp, EPS);
        assertEquals(1440, g.legacyW);
        assertEquals(3200, g.legacyH);
        assertEquals(0.8135826f, g.thickness, EPS);
        assertEquals(0.5f, g.cutoutCenterX, EPS);
        assertEquals(0.026618704f, g.cutoutTop, EPS);
    }

    @Test
    public void parse_malformedFieldsToleratedAndValidFieldsPreserved() {
        String style = "v1;;=nokey;noequals;radius=abc;thickness=0.68;"
                + "camera=onlyone;legacy=0:notanintx2400;unknown=123";
        IslandGeometry g = IslandGeometry.parse(style, 1200, 2600);
        assertEquals(24f, g.radiusDp, EPS);
        assertEquals(0.68f, g.thickness, EPS);
        assertEquals(0.5f, g.cutoutCenterX, EPS);
        assertEquals(0.026618704f, g.cutoutTop, EPS);
        assertEquals(IslandGeometry.OBSERVED_SCREEN_W, g.legacyW);
        assertEquals(IslandGeometry.OBSERVED_SCREEN_H, g.legacyH);

        String badCamera = "camera=bad,num;legacy=broken;radius=20.0";
        IslandGeometry g2 = IslandGeometry.parse(badCamera, 1200, 2600);
        assertEquals(20.0f, g2.radiusDp, EPS);
        assertEquals(0.5f, g2.cutoutCenterX, EPS);
        assertEquals(0.026618704f, g2.cutoutTop, EPS);
        assertEquals(IslandGeometry.OBSERVED_SCREEN_W, g2.legacyW);
        assertEquals(IslandGeometry.OBSERVED_SCREEN_H, g2.legacyH);
    }

    @Test
    public void bandHeightPx_scalesWithScreenHeightAndEnforcesMin() {
        IslandGeometry observed = IslandGeometry.defaults(1264, 2780);
        assertEquals(IslandGeometry.OBSERVED_BAND_PX, observed.bandHeightPx(3.0f));

        IslandGeometry tall = IslandGeometry.defaults(1440, 3200);
        int expectedTall = Math.round(3200 * ((float) IslandGeometry.OBSERVED_BAND_PX
                / IslandGeometry.OBSERVED_SCREEN_H));
        assertEquals(expectedTall, tall.bandHeightPx(3.0f));

        // 矮屏 + 高密度时命中 52dp 下限保护
        IslandGeometry shortHighDensity = IslandGeometry.defaults(720, 1280);
        assertEquals(Math.round(3.0f * 52f), shortHighDensity.bandHeightPx(3.0f));

        // 矮屏 + 低密度时走比例高度
        int expectedShortLow = Math.round(1280 * ((float) IslandGeometry.OBSERVED_BAND_PX
                / IslandGeometry.OBSERVED_SCREEN_H));
        assertEquals(expectedShortLow, shortHighDensity.bandHeightPx(1.0f));
    }
}
