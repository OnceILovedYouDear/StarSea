package com.facepayisland.core;

import org.junit.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

/**
 * 20 套差异化原创版式（11 套经典方卡 + 9 套多元异形）、配色预设、尺寸缩放与物理弹簧展开曲线单测。
 */
public class OverlayThemePresetTest {

    @Test
    public void overlayThemeHasTwentyDistinctLayoutsIncludingElevenClassicSquares() {
        assertEquals(20, OverlayTheme.values().length);
        List<OverlayTheme> classics = OverlayTheme.valuesByCategory(OverlayTheme.ThemeCategory.CLASSIC_SQUARE);
        List<OverlayTheme> diverse = OverlayTheme.valuesByCategory(OverlayTheme.ThemeCategory.DIVERSE_SHAPE);
        assertEquals(11, classics.size());
        assertEquals(9, diverse.size());
        assertEquals(20, OverlayTheme.valuesByCategory(null).size());

        Set<String> wireValues = new HashSet<>();
        Set<String> displayNames = new HashSet<>();
        Set<OverlayTheme.ShapeKind> shapes = new HashSet<>();
        int newV14Count = 0;

        for (OverlayTheme t : OverlayTheme.values()) {
            assertTrue("duplicate wireValue: " + t.wireValue, wireValues.add(t.wireValue));
            assertTrue("duplicate displayName: " + t.displayName, displayNames.add(t.displayName));
            assertEquals(t, OverlayTheme.fromWire(t.wireValue));
            assertEquals(t, OverlayTheme.fromWire(t.wireValue.toUpperCase()));
            assertTrue(t.displayName != null && !t.displayName.isEmpty());
            assertTrue(t.layoutBadge != null && !t.layoutBadge.isEmpty());
            assertTrue(t.description != null && !t.description.isEmpty());
            assertTrue(t.baseWidthDp > 60f && t.baseHeightDp >= 38f);
            shapes.add(t.shapeKind);
            if (t.isNewInV14) {
                newV14Count++;
                assertTrue("All 10 new v1.4 themes must be classic square", t.isClassicSquare());
            }
        }

        assertEquals(10, newV14Count);
        assertEquals(4, shapes.size());

        // 11 套经典方卡在 3 档尺寸下全部与经典方卡精确 dp 尺寸与默认圆角完全一致
        for (OverlayTheme t : classics) {
            assertEquals(120f, t.baseWidthDp, 0.01f);
            assertEquals(96f, t.baseHeightDp, 0.01f);
            assertEquals(26, t.defaultCornerDp);
            assertEquals(OverlayTheme.ShapeKind.ROUNDED_RECT, t.shapeKind);
            for (CardSizePreset s : CardSizePreset.values()) {
                assertEquals(s.widthDp, t.scaledWidthDp(s), 0.01f);
                assertEquals(s.heightDp, t.scaledHeightDp(s), 0.01f);
                assertEquals(s.defaultCornerDp, t.resolveCornerDp(s, 0), 0.01f);
                assertEquals(22f, t.resolveCornerDp(s, 22), 0.01f);
            }
        }

        // 验证 v1.2.0 旧 wire 名向后兼容迁移
        assertEquals(OverlayTheme.ORB_BADGE, OverlayTheme.fromWire("aurora_ring"));
        assertEquals(OverlayTheme.MINIMAL_CARD, OverlayTheme.fromWire("minimal_biometric"));
        assertEquals(OverlayTheme.ORBIT_RADAR, OverlayTheme.fromWire("cyber_matrix"));
        assertEquals(OverlayTheme.LIQUID_AURORA, OverlayTheme.fromWire("liquid_silk"));
        assertEquals(OverlayTheme.OCEAN_PRISM, OverlayTheme.fromWire(null));
        assertEquals(OverlayTheme.OCEAN_PRISM, OverlayTheme.fromWire("unknown_theme"));
    }

    @Test
    public void accentPresetResolvesThemeDefaultAndCustomColors() {
        assertEquals(6, AccentPreset.values().length);
        for (AccentPreset p : AccentPreset.values()) {
            assertEquals(p, AccentPreset.fromWire(p.wireValue));
        }
        assertEquals(AccentPreset.THEME_DEFAULT, AccentPreset.fromWire("bad"));

        for (OverlayTheme t : OverlayTheme.values()) {
            assertEquals(t.defaultPrimaryColor, AccentPreset.THEME_DEFAULT.resolvePrimary(t));
            assertEquals(t.defaultSecondaryColor, AccentPreset.THEME_DEFAULT.resolveSecondary(t));
            assertEquals(t.defaultGlowColor, AccentPreset.THEME_DEFAULT.resolveGlow(t));
        }

        assertEquals(AccentPreset.AMBER_GOLD.primaryColor,
                AccentPreset.AMBER_GOLD.resolvePrimary(OverlayTheme.IRIS_APERTURE));
        assertNotEquals(OverlayTheme.IRIS_APERTURE.defaultPrimaryColor,
                AccentPreset.AMBER_GOLD.resolvePrimary(OverlayTheme.IRIS_APERTURE));
    }

    @Test
    public void cardSizePresetScalesDiverseLayoutsCorrectly() {
        assertEquals(3, CardSizePreset.values().length);
        for (CardSizePreset s : CardSizePreset.values()) {
            assertEquals(s, CardSizePreset.fromWire(s.wireValue));
        }
        assertEquals(CardSizePreset.STANDARD, CardSizePreset.fromWire("invalid"));

        assertTrue(OverlayTheme.SPLIT_BANNER.scaledWidthDp(CardSizePreset.STANDARD)
                > OverlayTheme.SPLIT_BANNER.scaledHeightDp(CardSizePreset.STANDARD) * 3f);
        assertTrue(OverlayTheme.MINIMAL_CARD.scaledHeightDp(CardSizePreset.STANDARD)
                > OverlayTheme.MINIMAL_CARD.scaledWidthDp(CardSizePreset.STANDARD));
        assertEquals(OverlayTheme.ORB_BADGE.scaledWidthDp(CardSizePreset.STANDARD),
                OverlayTheme.ORB_BADGE.scaledHeightDp(CardSizePreset.STANDARD), 0.01f);
        assertEquals(OverlayTheme.ORB_BADGE.scaledHeightDp(CardSizePreset.STANDARD) * 0.5f,
                OverlayTheme.ORB_BADGE.resolveCornerDp(CardSizePreset.STANDARD, 16), 0.01f);
    }

    @Test
    public void springExpandCurveConvergesPreciselyWithGentleOvershoot() {
        assertEquals(0f, AuthConstants.computeSpringExpand(-0.2f), 0.0001f);
        assertEquals(0f, AuthConstants.computeSpringExpand(0f), 0.0001f);
        assertEquals(1f, AuthConstants.computeSpringExpand(1f), 0.0001f);
        assertEquals(1f, AuthConstants.computeSpringExpand(1.5f), 0.0001f);

        float maxVal = 0f;
        for (int i = 1; i < 100; i++) {
            float v = AuthConstants.computeSpringExpand(i / 100f);
            assertTrue("Spring value must be finite and positive", v > 0f && v < 1.25f);
            if (v > maxVal) maxVal = v;
        }
        assertTrue(maxVal > 1.02f && maxVal < 1.15f);
        assertEquals(0.875f, AuthConstants.easeOutCubic(0.5f), 0.0001f);
    }
}
