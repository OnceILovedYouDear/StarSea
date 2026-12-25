package com.facepayisland.app;

import android.content.Context;
import android.content.SharedPreferences;

import com.facepayisland.core.AccentPreset;
import com.facepayisland.core.AuthConstants;
import com.facepayisland.core.CardSizePreset;
import com.facepayisland.core.FacePayConfig;
import com.facepayisland.core.OverlayTheme;

import java.util.HashMap;
import com.islandrelay.XposedServiceHolder;

import java.util.Map;

/**
 * 配置存储与双端同步中心（App ↔ SystemUI 无 Root 安全同步）。
 *
 * 1. 通过单调 configVersion + localDirty 标记，彻底解决离线修改配置在 LSPosed 重连后
 *    被远端旧配置覆盖复活的问题；
 * 2. 升级同步时主动擦除本地与远端可能残留的旧版微信密码相关键名；
 * 3. v1.2.0 同步全部原创多主题与外观定制字段至 SystemUI。
 */
public final class ConfigStore {

    private static final String LOCAL_PREFS_NAME = FacePayConfig.PREFS_GROUP;
    private static final String LOCAL_META_DIRTY = "_local_dirty";

    public static final class SaveResult {
        public final boolean localSaved;
        public final boolean remoteSynced;

        public SaveResult(boolean localSaved, boolean remoteSynced) {
            this.localSaved = localSaved;
            this.remoteSynced = remoteSynced;
        }
    }

    public static final class MergeDecision {
        public final FacePayConfig effectiveConfig;
        public final boolean pushLocalToRemote;

        public MergeDecision(FacePayConfig effectiveConfig, boolean pushLocalToRemote) {
            this.effectiveConfig = effectiveConfig;
            this.pushLocalToRemote = pushLocalToRemote;
        }
    }

    private ConfigStore() {}

    /**
     * 纯 Java 可测的双端配置冲突仲裁规则：
     * - 若本地存在离线未同步修改（localDirty == true）、远端为空，或本地版本号严格更高：
     *   以本地为准，并指示调用方立即回推远端；
     * - 仅当本地无未同步修改且远端版本号 >= 本地版本号时，以远端为准。
     */
    public static MergeDecision resolveMerge(FacePayConfig local,
                                             boolean localDirty,
                                             FacePayConfig remote) {
        FacePayConfig safeLocal = local == null ? FacePayConfig.defaults() : local;
        if (remote == null) {
            return new MergeDecision(safeLocal, true);
        }
        if (localDirty || safeLocal.configVersion > remote.configVersion) {
            return new MergeDecision(safeLocal, true);
        }
        return new MergeDecision(remote, false);
    }

    /** App 侧加载配置：先清理本地旧版遗留敏感键，再按版本号与 dirty 标记安全合并远端。 */
    public static FacePayConfig loadForApp(Context context) {
        scrubLegacyLocalKeys(context);
        FacePayConfig local = loadLocal(context);
        boolean localDirty = isLocalDirty(context);

        if (XposedServiceHolder.available()) {
            Map<String, Object> remoteMap =
                    XposedServiceHolder.readRemotePreferences(FacePayConfig.PREFS_GROUP);
            boolean remoteHasLegacySensitive = hasLegacySensitiveKeys(remoteMap);
            FacePayConfig remote = (remoteMap != null && !remoteMap.isEmpty())
                    ? fromMap(remoteMap)
                    : null;

            MergeDecision decision = resolveMerge(local, localDirty, remote);
            if (decision.pushLocalToRemote || remoteHasLegacySensitive) {
                FacePayConfig toPush = decision.effectiveConfig;
                if (remoteHasLegacySensitive && toPush.configVersion == 0L) {
                    toPush = toPush.withConfigVersion(1L);
                }
                boolean synced = XposedServiceHolder.writeRemotePreferences(
                        FacePayConfig.PREFS_GROUP, toRemoteWireMapWithScrub(toPush));
                saveLocal(context, toPush, !synced);
                return toPush;
            }
            saveLocal(context, decision.effectiveConfig, false);
            return decision.effectiveConfig;
        }
        return local;
    }

    /** App 侧保存配置：递增版本号先落本地并标 dirty，若 IXposedService 已连则实时推送并清 dirty。 */
    public static SaveResult saveForApp(Context context, FacePayConfig config) {
        FacePayConfig base = config == null ? FacePayConfig.defaults() : config;
        FacePayConfig currentLocal = loadLocal(context);
        long nextVer = Math.max(base.configVersion, currentLocal.configVersion) + 1L;
        FacePayConfig stamped = base.withConfigVersion(nextVer);

        boolean localOk = saveLocal(context, stamped, true);
        boolean remoteOk = false;
        if (XposedServiceHolder.available()) {
            remoteOk = XposedServiceHolder.writeRemotePreferences(
                    FacePayConfig.PREFS_GROUP, toRemoteWireMapWithScrub(stamped));
            if (remoteOk) {
                saveLocal(context, stamped, false);
            }
        }
        return new SaveResult(localOk, remoteOk);
    }

    /** SystemUI 侧（或本地）从 SharedPreferences 读取不可变配置。 */
    public static FacePayConfig fromSharedPreferences(SharedPreferences sp) {
        if (sp == null) return FacePayConfig.defaults();
        FacePayConfig def = FacePayConfig.defaults();
        boolean enabled = sp.getBoolean(FacePayConfig.KEY_ENABLED, def.enabled);
        String renderRaw = sp.getString(FacePayConfig.KEY_RENDER_MODE, def.renderMode.wireValue);
        String triggerRaw = sp.getString(FacePayConfig.KEY_TRIGGER_MODE, def.triggerMode.wireValue);
        String posRaw = sp.getString(FacePayConfig.KEY_POSITION_MODE, def.positionMode.wireValue);
        boolean camFace = sp.getBoolean(
                FacePayConfig.KEY_NATIVE_CAMERA_FACE_ENABLED, def.nativeCameraFaceEnabled);
        boolean hidePureFace = sp.getBoolean(
                FacePayConfig.KEY_HIDE_NATIVE_ICON_PURE_FACE, def.hideNativeIconPureFace);
        boolean silentDlg = sp.getBoolean(
                FacePayConfig.KEY_SILENT_HIDE_FACE_PAY_DIALOG, def.silentHideFacePayDialog);
        long timeoutMs = sp.getLong(FacePayConfig.KEY_TIMEOUT_MS, AuthConstants.DETECTING_TIMEOUT_MS);
        long version = sp.getLong(FacePayConfig.KEY_CONFIG_VERSION, 0L);

        String themeRaw = sp.getString(FacePayConfig.KEY_OVERLAY_THEME, def.overlayTheme.wireValue);
        String accentRaw = sp.getString(FacePayConfig.KEY_ACCENT_PRESET, def.accentPreset.wireValue);
        String sizeRaw = sp.getString(FacePayConfig.KEY_CARD_SIZE, def.cardSize.wireValue);
        int cornerDp = sp.getInt(FacePayConfig.KEY_CARD_CORNER_DP, def.cardCornerDp);
        int offsetYDp = sp.getInt(FacePayConfig.KEY_CARD_OFFSET_Y_DP, def.cardOffsetYDp);
        boolean particles = sp.getBoolean(FacePayConfig.KEY_PARTICLES_ENABLED, def.particlesEnabled);
        boolean shake = sp.getBoolean(FacePayConfig.KEY_SHAKE_ENABLED, def.shakeEnabled);

        return new FacePayConfig(
                enabled,
                FacePayConfig.RenderMode.fromWire(renderRaw),
                FacePayConfig.TriggerMode.fromWire(triggerRaw),
                FacePayConfig.PositionMode.fromWire(posRaw),
                camFace,
                hidePureFace,
                silentDlg,
                timeoutMs,
                version,
                OverlayTheme.fromWire(themeRaw),
                AccentPreset.fromWire(accentRaw),
                CardSizePreset.fromWire(sizeRaw),
                cornerDp,
                offsetYDp,
                particles,
                shake
        );
    }

    /** 将 RemotePreferences 返回的 Map 反序列化为 FacePayConfig。 */
    public static FacePayConfig fromMap(Map<String, Object> map) {
        if (map == null || map.isEmpty()) return FacePayConfig.defaults();
        FacePayConfig def = FacePayConfig.defaults();
        boolean enabled = readBool(map, FacePayConfig.KEY_ENABLED, def.enabled);
        String renderRaw = readString(map, FacePayConfig.KEY_RENDER_MODE, def.renderMode.wireValue);
        String triggerRaw = readString(map, FacePayConfig.KEY_TRIGGER_MODE, def.triggerMode.wireValue);
        String posRaw = readString(map, FacePayConfig.KEY_POSITION_MODE, def.positionMode.wireValue);
        boolean camFace = readBool(map,
                FacePayConfig.KEY_NATIVE_CAMERA_FACE_ENABLED, def.nativeCameraFaceEnabled);
        boolean hidePureFace = readBool(map,
                FacePayConfig.KEY_HIDE_NATIVE_ICON_PURE_FACE, def.hideNativeIconPureFace);
        boolean silentDlg = readBool(map,
                FacePayConfig.KEY_SILENT_HIDE_FACE_PAY_DIALOG, def.silentHideFacePayDialog);
        long timeoutMs = readLong(map, FacePayConfig.KEY_TIMEOUT_MS, def.timeoutMs);
        long version = readLong(map, FacePayConfig.KEY_CONFIG_VERSION, 0L);

        String themeRaw = readString(map, FacePayConfig.KEY_OVERLAY_THEME, def.overlayTheme.wireValue);
        String accentRaw = readString(map, FacePayConfig.KEY_ACCENT_PRESET, def.accentPreset.wireValue);
        String sizeRaw = readString(map, FacePayConfig.KEY_CARD_SIZE, def.cardSize.wireValue);
        int cornerDp = readInt(map, FacePayConfig.KEY_CARD_CORNER_DP, def.cardCornerDp);
        int offsetYDp = readInt(map, FacePayConfig.KEY_CARD_OFFSET_Y_DP, def.cardOffsetYDp);
        boolean particles = readBool(map, FacePayConfig.KEY_PARTICLES_ENABLED, def.particlesEnabled);
        boolean shake = readBool(map, FacePayConfig.KEY_SHAKE_ENABLED, def.shakeEnabled);

        return new FacePayConfig(
                enabled,
                FacePayConfig.RenderMode.fromWire(renderRaw),
                FacePayConfig.TriggerMode.fromWire(triggerRaw),
                FacePayConfig.PositionMode.fromWire(posRaw),
                camFace,
                hidePureFace,
                silentDlg,
                timeoutMs,
                version,
                OverlayTheme.fromWire(themeRaw),
                AccentPreset.fromWire(accentRaw),
                CardSizePreset.fromWire(sizeRaw),
                cornerDp,
                offsetYDp,
                particles,
                shake
        );
    }

    public static HashMap<String, Object> toMap(FacePayConfig config) {
        FacePayConfig c = config == null ? FacePayConfig.defaults() : config;
        HashMap<String, Object> m = new HashMap<>();
        m.put(FacePayConfig.KEY_ENABLED, c.enabled);
        m.put(FacePayConfig.KEY_RENDER_MODE, c.renderMode.wireValue);
        m.put(FacePayConfig.KEY_TRIGGER_MODE, c.triggerMode.wireValue);
        m.put(FacePayConfig.KEY_POSITION_MODE, c.positionMode.wireValue);
        m.put(FacePayConfig.KEY_NATIVE_CAMERA_FACE_ENABLED, c.nativeCameraFaceEnabled);
        m.put(FacePayConfig.KEY_HIDE_NATIVE_ICON_PURE_FACE, c.hideNativeIconPureFace);
        m.put(FacePayConfig.KEY_SILENT_HIDE_FACE_PAY_DIALOG, c.silentHideFacePayDialog);
        m.put(FacePayConfig.KEY_TIMEOUT_MS, c.timeoutMs);
        m.put(FacePayConfig.KEY_CONFIG_VERSION, c.configVersion);
        m.put(FacePayConfig.KEY_OVERLAY_THEME, c.overlayTheme.wireValue);
        m.put(FacePayConfig.KEY_ACCENT_PRESET, c.accentPreset.wireValue);
        m.put(FacePayConfig.KEY_CARD_SIZE, c.cardSize.wireValue);
        m.put(FacePayConfig.KEY_CARD_CORNER_DP, c.cardCornerDp);
        m.put(FacePayConfig.KEY_CARD_OFFSET_Y_DP, c.cardOffsetYDp);
        m.put(FacePayConfig.KEY_PARTICLES_ENABLED, c.particlesEnabled);
        m.put(FacePayConfig.KEY_SHAKE_ENABLED, c.shakeEnabled);
        return m;
    }

    /** 构造推送至 LSPosed RemotePreferences 的 Map，并顺带擦除旧版本可能残留的敏感/废弃键。 */
    static HashMap<String, Object> toRemoteWireMapWithScrub(FacePayConfig config) {
        HashMap<String, Object> m = toMap(config);
        m.put(FacePayConfig.LEGACY_KEY_WECHAT_PWD_ENVELOPE, "");
        m.put(FacePayConfig.LEGACY_KEY_WECHAT_FACE_PAY, Boolean.FALSE);
        m.put(FacePayConfig.LEGACY_KEY_PREFER_ASTRA_NATIVE, Boolean.FALSE);
        m.put(FacePayConfig.LEGACY_KEY_FADE_ASTRA_ON_WRAP, Boolean.FALSE);
        m.put(FacePayConfig.LEGACY_KEY_SILENT_HIDE_SYSTEM_DIALOG, Boolean.FALSE);
        m.put(FacePayConfig.LEGACY_KEY_SILENT_HIDE_ALL, Boolean.FALSE);
        return m;
    }

    static boolean hasLegacySensitiveKeys(Map<String, Object> map) {
        if (map == null || map.isEmpty()) return false;
        Object pwd = map.get(FacePayConfig.LEGACY_KEY_WECHAT_PWD_ENVELOPE);
        if (pwd instanceof String && !((String) pwd).isEmpty()) {
            return true;
        }
        Object wxEnabled = map.get(FacePayConfig.LEGACY_KEY_WECHAT_FACE_PAY);
        return Boolean.TRUE.equals(wxEnabled);
    }

    private static void scrubLegacyLocalKeys(Context context) {
        try {
            SharedPreferences sp = context.getSharedPreferences(LOCAL_PREFS_NAME, Context.MODE_PRIVATE);
            if (sp.contains(FacePayConfig.LEGACY_KEY_WECHAT_PWD_ENVELOPE)
                    || sp.contains(FacePayConfig.LEGACY_KEY_WECHAT_FACE_PAY)
                    || sp.contains(FacePayConfig.LEGACY_KEY_PREFER_ASTRA_NATIVE)
                    || sp.contains(FacePayConfig.LEGACY_KEY_FADE_ASTRA_ON_WRAP)
                    || sp.contains(FacePayConfig.LEGACY_KEY_SILENT_HIDE_SYSTEM_DIALOG)
                    || sp.contains(FacePayConfig.LEGACY_KEY_SILENT_HIDE_ALL)) {
                sp.edit()
                        .remove(FacePayConfig.LEGACY_KEY_WECHAT_PWD_ENVELOPE)
                        .remove(FacePayConfig.LEGACY_KEY_WECHAT_FACE_PAY)
                        .remove(FacePayConfig.LEGACY_KEY_PREFER_ASTRA_NATIVE)
                        .remove(FacePayConfig.LEGACY_KEY_FADE_ASTRA_ON_WRAP)
                        .remove(FacePayConfig.LEGACY_KEY_SILENT_HIDE_SYSTEM_DIALOG)
                        .remove(FacePayConfig.LEGACY_KEY_SILENT_HIDE_ALL)
                        .apply();
            }
        } catch (Throwable ignored) {
        }
    }

    private static FacePayConfig loadLocal(Context context) {
        try {
            SharedPreferences sp = context.getSharedPreferences(LOCAL_PREFS_NAME, Context.MODE_PRIVATE);
            return fromSharedPreferences(sp);
        } catch (Throwable ignored) {
            return FacePayConfig.defaults();
        }
    }

    private static boolean isLocalDirty(Context context) {
        try {
            SharedPreferences sp = context.getSharedPreferences(LOCAL_PREFS_NAME, Context.MODE_PRIVATE);
            return sp.getBoolean(LOCAL_META_DIRTY, false);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean saveLocal(Context context, FacePayConfig config, boolean dirty) {
        try {
            SharedPreferences sp = context.getSharedPreferences(LOCAL_PREFS_NAME, Context.MODE_PRIVATE);
            sp.edit()
                    .putBoolean(FacePayConfig.KEY_ENABLED, config.enabled)
                    .putString(FacePayConfig.KEY_RENDER_MODE, config.renderMode.wireValue)
                    .putString(FacePayConfig.KEY_TRIGGER_MODE, config.triggerMode.wireValue)
                    .putString(FacePayConfig.KEY_POSITION_MODE, config.positionMode.wireValue)
                    .putBoolean(FacePayConfig.KEY_NATIVE_CAMERA_FACE_ENABLED, config.nativeCameraFaceEnabled)
                    .putBoolean(FacePayConfig.KEY_HIDE_NATIVE_ICON_PURE_FACE, config.hideNativeIconPureFace)
                    .putBoolean(FacePayConfig.KEY_SILENT_HIDE_FACE_PAY_DIALOG, config.silentHideFacePayDialog)
                    .putLong(FacePayConfig.KEY_TIMEOUT_MS, config.timeoutMs)
                    .putLong(FacePayConfig.KEY_CONFIG_VERSION, config.configVersion)
                    .putString(FacePayConfig.KEY_OVERLAY_THEME, config.overlayTheme.wireValue)
                    .putString(FacePayConfig.KEY_ACCENT_PRESET, config.accentPreset.wireValue)
                    .putString(FacePayConfig.KEY_CARD_SIZE, config.cardSize.wireValue)
                    .putInt(FacePayConfig.KEY_CARD_CORNER_DP, config.cardCornerDp)
                    .putInt(FacePayConfig.KEY_CARD_OFFSET_Y_DP, config.cardOffsetYDp)
                    .putBoolean(FacePayConfig.KEY_PARTICLES_ENABLED, config.particlesEnabled)
                    .putBoolean(FacePayConfig.KEY_SHAKE_ENABLED, config.shakeEnabled)
                    .putBoolean(LOCAL_META_DIRTY, dirty)
                    .remove(FacePayConfig.LEGACY_KEY_WECHAT_PWD_ENVELOPE)
                    .remove(FacePayConfig.LEGACY_KEY_WECHAT_FACE_PAY)
                    .apply();
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean readBool(Map<String, Object> m, String key, boolean fallback) {
        Object v = m.get(key);
        return v instanceof Boolean ? (Boolean) v : fallback;
    }

    private static String readString(Map<String, Object> m, String key, String fallback) {
        Object v = m.get(key);
        return v instanceof String ? (String) v : fallback;
    }

    private static int readInt(Map<String, Object> m, String key, int fallback) {
        Object v = m.get(key);
        if (v instanceof Number) return ((Number) v).intValue();
        return fallback;
    }

    private static long readLong(Map<String, Object> m, String key, long fallback) {
        Object v = m.get(key);
        if (v instanceof Number) return ((Number) v).longValue();
        return fallback;
    }
}
