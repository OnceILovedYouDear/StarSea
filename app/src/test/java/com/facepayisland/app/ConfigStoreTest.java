package com.facepayisland.app;

import com.facepayisland.core.AccentPreset;
import com.facepayisland.core.AuthConstants;
import com.facepayisland.core.CardSizePreset;
import com.facepayisland.core.FacePayConfig;
import com.facepayisland.core.OverlayTheme;

import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * ConfigStore Map 往返序列化、离线冲突仲裁与旧版敏感键清理单测。
 */
public class ConfigStoreTest {

    @Test
    public void defaultsMatchCompliantSpec() {
        FacePayConfig def = FacePayConfig.defaults();
        assertTrue(def.enabled);
        assertEquals(FacePayConfig.RenderMode.OFFICIAL_SDK_WITH_FALLBACK, def.renderMode);
        assertEquals(FacePayConfig.TriggerMode.PAYMENT_FIRST, def.triggerMode);
        assertEquals(FacePayConfig.PositionMode.BELOW_CUTOUT, def.positionMode);
        assertTrue(def.nativeCameraFaceEnabled);
        assertFalse("Pure-face hide icon must default OFF", def.hideNativeIconPureFace);
        assertFalse("Silent hide system dialog must default OFF", def.silentHideFacePayDialog);
        assertEquals(AuthConstants.DETECTING_TIMEOUT_MS, def.timeoutMs);
        assertEquals(0L, def.configVersion);
        assertEquals(OverlayTheme.OCEAN_PRISM, def.overlayTheme);
        assertEquals(AccentPreset.THEME_DEFAULT, def.accentPreset);
        assertEquals(CardSizePreset.STANDARD, def.cardSize);
        assertEquals(0, def.cardCornerDp);
        assertEquals(26f, def.effectiveCornerDp(), 0.01f);
        assertEquals(0, def.cardOffsetYDp);
        assertTrue(def.particlesEnabled);
        assertTrue(def.shakeEnabled);
    }

    @Test
    public void mapRoundTripPreservesAllFields() {
        FacePayConfig custom = new FacePayConfig(
                false,
                FacePayConfig.RenderMode.OVERLAY_ONLY,
                FacePayConfig.TriggerMode.ALL_NON_SYSTEM,
                FacePayConfig.PositionMode.WRAP_CUTOUT,
                false,
                true,
                true,
                12000L,
                42L,
                OverlayTheme.MECH_HUD,
                AccentPreset.AMBER_GOLD,
                CardSizePreset.LARGE,
                34,
                18,
                false,
                false
        );
        HashMap<String, Object> wire = ConfigStore.toMap(custom);
        FacePayConfig restored = ConfigStore.fromMap(wire);

        assertFalse(restored.enabled);
        assertEquals(FacePayConfig.RenderMode.OVERLAY_ONLY, restored.renderMode);
        assertEquals(FacePayConfig.TriggerMode.ALL_NON_SYSTEM, restored.triggerMode);
        assertEquals(FacePayConfig.PositionMode.WRAP_CUTOUT, restored.positionMode);
        assertFalse(restored.nativeCameraFaceEnabled);
        assertTrue(restored.hideNativeIconPureFace);
        assertTrue(restored.silentHideFacePayDialog);
        assertEquals(12000L, restored.timeoutMs);
        assertEquals(42L, restored.configVersion);
        assertEquals(OverlayTheme.MECH_HUD, restored.overlayTheme);
        assertEquals(AccentPreset.AMBER_GOLD, restored.accentPreset);
        assertEquals(CardSizePreset.LARGE, restored.cardSize);
        assertEquals(34, restored.cardCornerDp);
        assertEquals(18, restored.cardOffsetYDp);
        assertFalse(restored.particlesEnabled);
        assertFalse(restored.shakeEnabled);
    }

    @Test
    public void customizationFieldsClampToSafeBounds() {
        FacePayConfig clampedLow = FacePayConfig.defaults()
                .withCardCornerDp(-5)
                .withCardOffsetYDp(-999);
        assertEquals(0, clampedLow.cardCornerDp);
        assertEquals(AuthConstants.CARD_OFFSET_Y_MIN_DP, clampedLow.cardOffsetYDp);

        FacePayConfig clampedMinManual = FacePayConfig.defaults().withCardCornerDp(5);
        assertEquals(AuthConstants.CARD_CORNER_MIN_DP, clampedMinManual.cardCornerDp);

        FacePayConfig clampedHigh = FacePayConfig.defaults()
                .withCardCornerDp(120)
                .withCardOffsetYDp(999);
        assertEquals(AuthConstants.CARD_CORNER_MAX_DP, clampedHigh.cardCornerDp);
        assertEquals(AuthConstants.CARD_OFFSET_Y_MAX_DP, clampedHigh.cardOffsetYDp);
    }

    @Test
    public void offlineEditsNeverResurrectStaleRemoteValuesOnReconnect() {
        FacePayConfig staleRemote = FacePayConfig.defaults()
                .withSilentHideFacePayDialog(true)
                .withConfigVersion(5L);

        // 场景 1：离线把开关关掉（localDirty=true，版本号更高）→ 重连必须以本地为准并回推远端
        FacePayConfig localChanged = FacePayConfig.defaults()
                .withSilentHideFacePayDialog(false)
                .withConfigVersion(6L);
        ConfigStore.MergeDecision d1 = ConfigStore.resolveMerge(localChanged, true, staleRemote);
        assertFalse("Local offline edit must win", d1.effectiveConfig.silentHideFacePayDialog);
        assertTrue("Must push local change to remote", d1.pushLocalToRemote);

        // 场景 2：即使远端版本号看似相同但本地标了 dirty → 本地仍胜出
        ConfigStore.MergeDecision d2 = ConfigStore.resolveMerge(
                localChanged.withConfigVersion(5L), true, staleRemote);
        assertFalse(d2.effectiveConfig.silentHideFacePayDialog);
        assertTrue(d2.pushLocalToRemote);

        // 场景 3：本地无脏标记且远端版本更新 → 采用远端
        ConfigStore.MergeDecision d3 = ConfigStore.resolveMerge(
                FacePayConfig.defaults().withConfigVersion(3L), false, staleRemote);
        assertTrue(d3.effectiveConfig.silentHideFacePayDialog);
        assertFalse(d3.pushLocalToRemote);

        // 场景 4：远端为空 → 回推本地
        ConfigStore.MergeDecision d4 = ConfigStore.resolveMerge(localChanged, false, null);
        assertEquals(localChanged.configVersion, d4.effectiveConfig.configVersion);
        assertTrue(d4.pushLocalToRemote);
    }

    @Test
    public void legacySensitiveKeysAreDetectedAndScrubbedOnSync() {
        Map<String, Object> oldRemote = new HashMap<>();
        oldRemote.put(FacePayConfig.LEGACY_KEY_WECHAT_PWD_ENVELOPE, "v1:legacy_cipher");
        oldRemote.put(FacePayConfig.LEGACY_KEY_WECHAT_FACE_PAY, Boolean.TRUE);
        assertTrue(ConfigStore.hasLegacySensitiveKeys(oldRemote));

        HashMap<String, Object> scrubbed =
                ConfigStore.toRemoteWireMapWithScrub(FacePayConfig.defaults());
        assertEquals("", scrubbed.get(FacePayConfig.LEGACY_KEY_WECHAT_PWD_ENVELOPE));
        assertEquals(Boolean.FALSE, scrubbed.get(FacePayConfig.LEGACY_KEY_WECHAT_FACE_PAY));
        assertFalse(ConfigStore.hasLegacySensitiveKeys(scrubbed));
    }

    @Test
    public void timeoutClampsToSafeBoundsAndNullMapFallsBack() {
        FacePayConfig low = new FacePayConfig(true, null, null, null, true, false, false, 100L, -5L);
        assertEquals(2000L, low.timeoutMs);
        assertEquals(0L, low.configVersion);
        assertEquals(FacePayConfig.RenderMode.OFFICIAL_SDK_WITH_FALLBACK, low.renderMode);
        assertEquals(FacePayConfig.TriggerMode.PAYMENT_FIRST, low.triggerMode);
        assertEquals(FacePayConfig.PositionMode.BELOW_CUTOUT, low.positionMode);

        FacePayConfig high = new FacePayConfig(true, null, null, null, true, false, false, 999999L, 1L);
        assertEquals(30000L, high.timeoutMs);

        FacePayConfig fallback = ConfigStore.fromMap(null);
        assertTrue(fallback.enabled);
        assertEquals(AuthConstants.DETECTING_TIMEOUT_MS, fallback.timeoutMs);
    }
}
