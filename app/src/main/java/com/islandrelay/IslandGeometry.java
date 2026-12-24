package com.islandrelay;

import android.util.Log;

/**
 * 岛的几何复刻参数。
 *
 * 星流（AstraFlow v2.3.1.4）把它的岛参数存在
 * /data/data/com.astraflow.tool/shared_prefs/island_app.xml 的
 * feature_status_style 里，形如：
 *
 *   v1;floor=0.71524614;thickness=0.8135826;text=13.0;radius=24.0;
 *   icon=0.82500005;widthmax=0.8;cutout=1;speed=1.0;precisecutout=1;
 *   camera=0.5,0.026618704,0.058544304,0.026618704,TOP;
 *   screen=panel:local:4630946767305636995;legacy=0:1264x2780;rotation=0;
 *   role=SINGLE;automatic=0.5,0.026618704,0.058544304,0.026618704,TOP;
 *   landscape=false;side=false
 *
 * 实测窗口：Window{AstraIsland} ty=STATUS_BAR_SUB_PANEL
 *           attrs=(0,0)(fillx164) gr=TOP START CENTER
 *           mBaseLayer=181000
 *
 * 本类把这些数字解析出来，供我们的浮层复刻：同样的圆角、同样的挖孔中心、
 * 同样的胶囊厚度比例、同样的屏宽基准。
 */
public final class IslandGeometry {

    private static final String TAG = com.islandrelay.BuildConfig.DEBUG ? "IslandRelay" : "System";

    /** 实测星流岛窗口高度（1264x2780 屏）。 */
    public static final int OBSERVED_BAND_PX = 164;
    public static final int OBSERVED_SCREEN_W = 1264;
    public static final int OBSERVED_SCREEN_H = 2780;

    /** 当前设备真实屏幕。 */
    public final int screenW;
    public final int screenH;

    /** 星流记录的基准屏（legacy=0:WxH），用于换算比例。 */
    public final int legacyW;
    public final int legacyH;

    /** 圆角，dp。 */
    public final float radiusDp;
    /** 胶囊厚度占总高比例。 */
    public final float thickness;
    /** 挖孔中心横坐标比例（0..1）。 */
    public final float cutoutCenterX;
    /** 挖孔顶部纵向比例（0..1）。 */
    public final float cutoutTop;

    private IslandGeometry(int screenW, int screenH, int legacyW, int legacyH,
                           float radiusDp, float thickness,
                           float cutoutCenterX, float cutoutTop) {
        this.screenW = screenW;
        this.screenH = screenH;
        this.legacyW = legacyW;
        this.legacyH = legacyH;
        this.radiusDp = radiusDp;
        this.thickness = thickness;
        this.cutoutCenterX = cutoutCenterX;
        this.cutoutTop = cutoutTop;
    }

    /** 默认值 = 星流实测值。 */
    public static IslandGeometry defaults(int screenW, int screenH) {
        return new IslandGeometry(screenW, screenH,
                OBSERVED_SCREEN_W, OBSERVED_SCREEN_H,
                24f, 0.8135826f, 0.5f, 0.026618704f);
    }

    /**
     * 解析星流的 feature_status_style 串。
     * 任何字段缺失都回落到实测默认值，不抛异常。
     */
    public static IslandGeometry parse(String style, int screenW, int screenH) {
        float radius = 24f;
        float thickness = 0.8135826f;
        float cutX = 0.5f;
        float cutTop = 0.026618704f;
        int lw = OBSERVED_SCREEN_W;
        int lh = OBSERVED_SCREEN_H;

        if (style != null && !style.isEmpty()) {
            for (String kv : style.split(";")) {
                int eq = kv.indexOf('=');
                if (eq <= 0) continue;
                String k = kv.substring(0, eq).trim();
                String v = kv.substring(eq + 1).trim();
                try {
                    switch (k) {
                        case "radius":
                            radius = Float.parseFloat(v);
                            break;
                        case "thickness":
                            thickness = Float.parseFloat(v);
                            break;
                        case "camera": {
                            // cutoutX,cutoutTop,cutoutBottom,width,edge
                            String[] p = v.split(",");
                            if (p.length >= 2) {
                                cutX = Float.parseFloat(p[0]);
                                cutTop = Float.parseFloat(p[1]);
                            }
                            break;
                        }
                        case "legacy": {
                            // "0:1264x2780"
                            int colon = v.indexOf(':');
                            String wh = colon >= 0 ? v.substring(colon + 1) : v;
                            String[] a = wh.split("x");
                            if (a.length == 2) {
                                lw = Integer.parseInt(a[0]);
                                lh = Integer.parseInt(a[1]);
                            }
                            break;
                        }
                        default:
                            break;
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "geometry parse field " + k + " fail: " + v);
                }
            }
        }
        return new IslandGeometry(screenW, screenH, lw, lh, radius, thickness, cutX, cutTop);
    }

    /**
     * 星流岛窗口的实际像素高度，按屏高比例从基准屏换算。
     * 1264x2780 → 164px。其它设备同比缩放，并有下限保护。
     */
    public int bandHeightPx(float density) {
        float ratio = (float) OBSERVED_BAND_PX / OBSERVED_SCREEN_H;
        int byRatio = Math.round(screenH * ratio);
        int min = Math.round(density * 52f);   // 不低于 52dp，保证图标可读
        return Math.max(min, byRatio);
    }

    /** 挖孔中心 X 像素。 */
    public int cutoutCenterPx() {
        return Math.round(screenW * cutoutCenterX);
    }

    /** 挖孔顶边 Y 像素。 */
    public int cutoutTopPx() {
        return Math.round(screenH * cutoutTop);
    }

    /** 星流的宽度上限比例（widthmax=0.8）。 */
    public float widthMaxFrac() {
        return 0.8f;
    }

    @Override
    public String toString() {
        return "IslandGeometry{" + screenW + "x" + screenH
                + ", radius=" + radiusDp
                + ", thickness=" + thickness
                + ", cutout=(" + cutoutCenterX + "," + cutoutTop + ")"
                + ", legacy=" + legacyW + "x" + legacyH + "}";
    }
}
