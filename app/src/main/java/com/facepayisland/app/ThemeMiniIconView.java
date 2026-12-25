package com.facepayisland.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

import com.facepayisland.core.OverlayTheme;

/**
 * 20 套原创版式专属微缩矢量缩略图（纯 Java Canvas，静态零帧消耗）。
 * 在版式网格中一眼直观呈现每一款的专属几何造型与双色主调。
 */
public final class ThemeMiniIconView extends View {

    private final float density;
    private final OverlayTheme theme;
    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Path path = new Path();

    public ThemeMiniIconView(Context context, OverlayTheme theme) {
        super(context);
        this.density = context.getResources().getDisplayMetrics().density;
        this.theme = theme == null ? OverlayTheme.OCEAN_PRISM : theme;

        bgPaint.setStyle(Paint.Style.FILL);
        bgPaint.setColor(0xFF0A1222);

        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);

        fillPaint.setStyle(Paint.Style.FILL);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;
        float cx = w * 0.5f;
        float cy = h * 0.5f;
        float s = Math.min(w, h);
        int c1 = theme.defaultPrimaryColor;
        int c2 = theme.defaultSecondaryColor;

        // 暗夜微缩舞台底座
        rect.set(0f, 0f, w, h);
        float bgRad = 10f * density;
        canvas.drawRoundRect(rect, bgRad, bgRad, bgPaint);

        // 微妙主色内框
        strokePaint.setStrokeWidth(0.9f * density);
        strokePaint.setColor(withAlpha(c1, 0x50));
        rect.inset(0.6f * density, 0.6f * density);
        canvas.drawRoundRect(rect, bgRad, bgRad, strokePaint);

        float r = s * 0.30f;
        switch (theme) {
            case IRIS_APERTURE:
                drawIrisMini(canvas, cx, cy, r, c1, c2);
                break;
            case SOLAR_CORONA:
                drawCoronaMini(canvas, cx, cy, r, c1, c2);
                break;
            case QUANTUM_CUBE:
                drawCubeMini(canvas, cx, cy, r, c1, c2);
                break;
            case DNA_HELIX:
                drawDnaMini(canvas, cx, cy, s, c1, c2);
                break;
            case MORPH_BLOBS:
                drawBlobsMini(canvas, cx, cy, r, c1, c2);
                break;
            case ORIGAMI_BLOOM:
                drawOrigamiMini(canvas, cx, cy, r, c1, c2);
                break;
            case HEARTBEAT_ECG:
                drawEcgMini(canvas, cx, cy, s, c1, c2);
                break;
            case WARP_PORTAL:
                drawPortalMini(canvas, cx, cy, s, c1, c2);
                break;
            case CYBER_RETICLE:
                drawReticleMini(canvas, cx, cy, r, c1, c2);
                break;
            case GRAVITY_GALAXY:
                drawGalaxyMini(canvas, cx, cy, r, c1, c2);
                break;
            case PILL_CAPSULE:
                drawPillMini(canvas, cx, cy, s, c1, c2);
                break;
            case SPLIT_BANNER:
                drawBannerMini(canvas, cx, cy, s, c1, c2);
                break;
            case ORB_BADGE:
                drawOrbMini(canvas, cx, cy, r, c1, c2);
                break;
            case MESH_SCAN:
                drawMeshMini(canvas, cx, cy, r, c1, c2);
                break;
            case MINIMAL_CARD:
                drawMinimalMini(canvas, cx, cy, s, c1, c2);
                break;
            case WAVE_BARS:
                drawWaveMini(canvas, cx, cy, s, c1, c2);
                break;
            case ORBIT_RADAR:
                drawRadarMini(canvas, cx, cy, r, c1, c2);
                break;
            case LIQUID_AURORA:
                drawAuroraMini(canvas, cx, cy, r, c1, c2);
                break;
            case MECH_HUD:
                drawMechMini(canvas, cx, cy, s, c1, c2);
                break;
            case OCEAN_PRISM:
            default:
                drawPrismMini(canvas, cx, cy, r, c1, c2);
                break;
        }
    }

    private void drawPrismMini(Canvas canvas, float cx, float cy, float r, int c1, int c2) {
        strokePaint.setStrokeWidth(1.8f * density);
        strokePaint.setColor(c1);
        rect.set(cx - r, cy - r, cx + r, cy + r);
        canvas.drawArc(rect, -60f, 220f, false, strokePaint);
        strokePaint.setColor(c2);
        strokePaint.setStrokeWidth(1.3f * density);
        canvas.drawArc(rect, 175f, 100f, false, strokePaint);
        fillPaint.setColor(0xFFFFFFFF);
        canvas.drawCircle(cx - r * 0.25f, cy - r * 0.12f, 1.3f * density, fillPaint);
        canvas.drawCircle(cx + r * 0.25f, cy - r * 0.12f, 1.3f * density, fillPaint);
        strokePaint.setColor(0xFFFFFFFF);
        strokePaint.setStrokeWidth(1.3f * density);
        rect.set(cx - r * 0.34f, cy - r * 0.1f, cx + r * 0.34f, cy + r * 0.36f);
        canvas.drawArc(rect, 20f, 140f, false, strokePaint);
    }

    private void drawIrisMini(Canvas canvas, float cx, float cy, float r, int c1, int c2) {
        strokePaint.setStrokeWidth(1.5f * density);
        strokePaint.setColor(c1);
        canvas.drawCircle(cx, cy, r, strokePaint);
        float inR = r * 0.46f;
        strokePaint.setStrokeWidth(1.2f * density);
        for (int i = 0; i < 6; i++) {
            double a0 = Math.toRadians(i * 60.0);
            double a1 = a0 + 0.85;
            strokePaint.setColor(i % 2 == 0 ? c1 : c2);
            canvas.drawLine(cx + (float) Math.cos(a0) * inR, cy + (float) Math.sin(a0) * inR,
                    cx + (float) Math.cos(a1) * r, cy + (float) Math.sin(a1) * r, strokePaint);
        }
        strokePaint.setColor(0xFFFFFFFF);
        canvas.drawCircle(cx, cy, inR, strokePaint);
    }

    private void drawCoronaMini(Canvas canvas, float cx, float cy, float r, int c1, int c2) {
        float core = r * 0.62f;
        strokePaint.setStrokeWidth(1.4f * density);
        for (int i = 0; i < 10; i++) {
            double a = Math.toRadians(i * 36.0);
            float out = (i % 2 == 0) ? r * 1.16f : r * 0.92f;
            strokePaint.setColor(i % 2 == 0 ? c1 : c2);
            canvas.drawLine(cx + (float) Math.cos(a) * core, cy + (float) Math.sin(a) * core,
                    cx + (float) Math.cos(a) * out, cy + (float) Math.sin(a) * out, strokePaint);
        }
        fillPaint.setColor(0xFF06080F);
        canvas.drawCircle(cx, cy, core, fillPaint);
        strokePaint.setColor(c2);
        strokePaint.setStrokeWidth(1.6f * density);
        canvas.drawCircle(cx, cy, core, strokePaint);
    }

    private void drawCubeMini(Canvas canvas, float cx, float cy, float r, int c1, int c2) {
        float rx = r * 0.92f;
        float ry = r * 0.52f;
        path.reset();
        path.moveTo(cx, cy - r * 1.02f);
        path.lineTo(cx + rx, cy - ry);
        path.lineTo(cx + rx, cy + ry);
        path.lineTo(cx, cy + r * 1.02f);
        path.lineTo(cx - rx, cy + ry);
        path.lineTo(cx - rx, cy - ry);
        path.close();
        fillPaint.setColor(withAlpha(c1, 0x36));
        canvas.drawPath(path, fillPaint);
        strokePaint.setStrokeWidth(1.5f * density);
        strokePaint.setColor(c1);
        canvas.drawPath(path, strokePaint);
        strokePaint.setColor(c2);
        strokePaint.setStrokeWidth(1.25f * density);
        canvas.drawLine(cx, cy, cx, cy + r * 1.02f, strokePaint);
        canvas.drawLine(cx, cy, cx - rx, cy - ry, strokePaint);
        canvas.drawLine(cx, cy, cx + rx, cy - ry, strokePaint);
    }

    private void drawDnaMini(Canvas canvas, float cx, float cy, float s, int c1, int c2) {
        float w = s * 0.64f;
        float left = cx - w * 0.5f;
        float amp = s * 0.18f;
        strokePaint.setStrokeWidth(1.1f * density);
        strokePaint.setColor(withAlpha(0xFFFFFFFF, 0x88));
        for (int i = 1; i <= 4; i++) {
            float u = i / 5f;
            float x = left + u * w;
            float dy = (float) Math.sin(u * Math.PI * 2.0) * amp;
            canvas.drawLine(x, cy + dy, x, cy - dy, strokePaint);
        }
        path.reset();
        for (int i = 0; i <= 14; i++) {
            float u = i / 14f;
            float x = left + u * w;
            float y = cy + (float) Math.sin(u * Math.PI * 2.0) * amp;
            if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
        }
        strokePaint.setStrokeWidth(1.7f * density);
        strokePaint.setColor(c1);
        canvas.drawPath(path, strokePaint);
        path.reset();
        for (int i = 0; i <= 14; i++) {
            float u = i / 14f;
            float x = left + u * w;
            float y = cy - (float) Math.sin(u * Math.PI * 2.0) * amp;
            if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
        }
        strokePaint.setColor(c2);
        canvas.drawPath(path, strokePaint);
    }

    private void drawBlobsMini(Canvas canvas, float cx, float cy, float r, int c1, int c2) {
        float orb = r * 0.68f;
        for (int i = 0; i < 4; i++) {
            double a = Math.toRadians(35.0 + i * 90.0);
            fillPaint.setColor(i % 2 == 0 ? c1 : c2);
            canvas.drawCircle(cx + (float) Math.cos(a) * orb, cy + (float) Math.sin(a) * orb, r * 0.36f, fillPaint);
        }
        fillPaint.setColor(0xFFFFFFFF);
        canvas.drawCircle(cx, cy, r * 0.40f, fillPaint);
    }

    private void drawOrigamiMini(Canvas canvas, float cx, float cy, float r, int c1, int c2) {
        for (int i = 0; i < 6; i++) {
            canvas.save();
            canvas.rotate(i * 60f + 15f, cx, cy);
            path.reset();
            path.moveTo(cx, cy - r * 0.12f);
            path.lineTo(cx + r * 0.28f, cy - r * 0.56f);
            path.lineTo(cx, cy - r * 1.08f);
            path.lineTo(cx - r * 0.28f, cy - r * 0.56f);
            path.close();
            int col = i % 2 == 0 ? c1 : c2;
            fillPaint.setColor(withAlpha(col, 0x66));
            canvas.drawPath(path, fillPaint);
            strokePaint.setStrokeWidth(1.1f * density);
            strokePaint.setColor(col);
            canvas.drawPath(path, strokePaint);
            canvas.restore();
        }
        fillPaint.setColor(0xFFFFFFFF);
        canvas.drawCircle(cx, cy, 1.8f * density, fillPaint);
    }

    private void drawEcgMini(Canvas canvas, float cx, float cy, float s, int c1, int c2) {
        float l = cx - s * 0.34f;
        float r = cx + s * 0.34f;
        float w = r - l;
        path.reset();
        path.moveTo(l, cy);
        path.lineTo(l + w * 0.24f, cy);
        path.lineTo(l + w * 0.34f, cy + s * 0.10f);
        path.lineTo(l + w * 0.46f, cy - s * 0.24f);
        path.lineTo(l + w * 0.58f, cy + s * 0.16f);
        path.lineTo(l + w * 0.70f, cy);
        path.lineTo(r, cy);
        strokePaint.setStrokeWidth(1.8f * density);
        strokePaint.setColor(c1);
        canvas.drawPath(path, strokePaint);
        fillPaint.setColor(c2);
        canvas.drawCircle(l + w * 0.46f, cy - s * 0.24f, 1.8f * density, fillPaint);
    }

    private void drawPortalMini(Canvas canvas, float cx, float cy, float s, int c1, int c2) {
        for (int i = 0; i < 3; i++) {
            float f = 0.28f + i * 0.20f;
            float hw = s * f * 0.55f;
            float hh = s * f * 0.44f;
            canvas.save();
            canvas.rotate((i - 1) * 7f, cx, cy);
            rect.set(cx - hw, cy - hh, cx + hw, cy + hh);
            strokePaint.setStrokeWidth((1.1f + i * 0.3f) * density);
            strokePaint.setColor(i == 2 ? c1 : (i == 1 ? c2 : 0xFFFFFFFF));
            canvas.drawRoundRect(rect, 3f * density, 3f * density, strokePaint);
            canvas.restore();
        }
    }

    private void drawReticleMini(Canvas canvas, float cx, float cy, float r, int c1, int c2) {
        float arm = r * 0.44f;
        path.reset();
        path.moveTo(cx - r, cy - r + arm); path.lineTo(cx - r, cy - r); path.lineTo(cx - r + arm, cy - r);
        path.moveTo(cx + r - arm, cy - r); path.lineTo(cx + r, cy - r); path.lineTo(cx + r, cy - r + arm);
        path.moveTo(cx + r, cy + r - arm); path.lineTo(cx + r, cy + r); path.lineTo(cx + r - arm, cy + r);
        path.moveTo(cx - r + arm, cy + r); path.lineTo(cx - r, cy + r); path.lineTo(cx - r, cy + r - arm);
        strokePaint.setStrokeWidth(1.6f * density);
        strokePaint.setColor(c1);
        canvas.drawPath(path, strokePaint);
        strokePaint.setStrokeWidth(1.2f * density);
        strokePaint.setColor(c2);
        canvas.drawCircle(cx, cy, r * 0.46f, strokePaint);
        fillPaint.setColor(0xFFFFFFFF);
        canvas.drawCircle(cx, cy, 1.5f * density, fillPaint);
    }

    private void drawGalaxyMini(Canvas canvas, float cx, float cy, float r, int c1, int c2) {
        strokePaint.setStrokeWidth(1.3f * density);
        canvas.save();
        canvas.rotate(28f, cx, cy);
        rect.set(cx - r * 1.12f, cy - r * 0.46f, cx + r * 1.12f, cy + r * 0.46f);
        strokePaint.setColor(c1);
        canvas.drawOval(rect, strokePaint);
        canvas.restore();

        canvas.save();
        canvas.rotate(-28f, cx, cy);
        strokePaint.setColor(c2);
        canvas.drawOval(rect, strokePaint);
        canvas.restore();

        fillPaint.setColor(0xFFFFFFFF);
        canvas.drawCircle(cx, cy, 2.6f * density, fillPaint);
        fillPaint.setColor(c1);
        canvas.drawCircle(cx + r * 0.85f, cy + r * 0.36f, 1.8f * density, fillPaint);
        fillPaint.setColor(c2);
        canvas.drawCircle(cx - r * 0.82f, cy + r * 0.30f, 1.7f * density, fillPaint);
    }

    private void drawPillMini(Canvas canvas, float cx, float cy, float s, int c1, int c2) {
        rect.set(cx - s * 0.37f, cy - s * 0.14f, cx + s * 0.37f, cy + s * 0.14f);
        strokePaint.setStrokeWidth(1.5f * density);
        strokePaint.setColor(c1);
        canvas.drawRoundRect(rect, s * 0.14f, s * 0.14f, strokePaint);
        fillPaint.setColor(c1);
        canvas.drawCircle(cx - s * 0.22f, cy, 2.2f * density, fillPaint);
        strokePaint.setColor(c2);
        canvas.drawCircle(cx + s * 0.22f, cy, 2.4f * density, strokePaint);
    }

    private void drawBannerMini(Canvas canvas, float cx, float cy, float s, int c1, int c2) {
        rect.set(cx - s * 0.37f, cy - s * 0.17f, cx + s * 0.37f, cy + s * 0.17f);
        strokePaint.setStrokeWidth(1.4f * density);
        strokePaint.setColor(c1);
        canvas.drawRoundRect(rect, 4f * density, 4f * density, strokePaint);
        strokePaint.setColor(c2);
        canvas.drawCircle(cx - s * 0.20f, cy - 1f * density, 3.2f * density, strokePaint);
        strokePaint.setColor(0xFFFFFFFF);
        canvas.drawLine(cx - s * 0.05f, cy - 2.5f * density, cx + s * 0.25f, cy - 2.5f * density, strokePaint);
        strokePaint.setColor(c1);
        canvas.drawLine(cx - s * 0.26f, cy + s * 0.11f, cx + s * 0.26f, cy + s * 0.11f, strokePaint);
    }

    private void drawOrbMini(Canvas canvas, float cx, float cy, float r, int c1, int c2) {
        strokePaint.setStrokeWidth(1.8f * density);
        strokePaint.setColor(c1);
        canvas.drawCircle(cx, cy, r * 1.02f, strokePaint);
        strokePaint.setStrokeWidth(1.3f * density);
        strokePaint.setColor(c2);
        canvas.drawCircle(cx, cy, r * 0.68f, strokePaint);
        fillPaint.setColor(0xFFFFFFFF);
        canvas.drawCircle(cx, cy, 2.0f * density, fillPaint);
    }

    private void drawMeshMini(Canvas canvas, float cx, float cy, float r, int c1, int c2) {
        strokePaint.setStrokeWidth(1.1f * density);
        strokePaint.setColor(c1);
        path.reset();
        path.moveTo(cx, cy - r); path.lineTo(cx + r * 0.78f, cy); path.lineTo(cx, cy + r);
        path.lineTo(cx - r * 0.78f, cy); path.close();
        canvas.drawPath(path, strokePaint);
        strokePaint.setColor(c2);
        canvas.drawLine(cx - r * 0.78f, cy, cx + r * 0.78f, cy, strokePaint);
        canvas.drawLine(cx, cy - r, cx, cy + r, strokePaint);
        fillPaint.setColor(0xFFFFFFFF);
        canvas.drawCircle(cx, cy, 1.8f * density, fillPaint);
    }

    private void drawMinimalMini(Canvas canvas, float cx, float cy, float s, int c1, int c2) {
        rect.set(cx - s * 0.20f, cy - s * 0.30f, cx + s * 0.20f, cy + s * 0.30f);
        strokePaint.setStrokeWidth(1.4f * density);
        strokePaint.setColor(c1);
        canvas.drawRoundRect(rect, 4.5f * density, 4.5f * density, strokePaint);
        strokePaint.setColor(c2);
        canvas.drawLine(cx - s * 0.11f, cy + s * 0.14f, cx + s * 0.11f, cy + s * 0.14f, strokePaint);
        fillPaint.setColor(c1);
        canvas.drawCircle(cx, cy - s * 0.06f, 2.3f * density, fillPaint);
    }

    private void drawWaveMini(Canvas canvas, float cx, float cy, float s, int c1, int c2) {
        float[] heights = {0.10f, 0.20f, 0.28f, 0.18f, 0.11f};
        strokePaint.setStrokeWidth(2.0f * density);
        for (int i = 0; i < 5; i++) {
            float x = cx + (i - 2) * (s * 0.13f);
            float hh = s * heights[i];
            strokePaint.setColor(i % 2 == 0 ? c1 : c2);
            canvas.drawLine(x, cy - hh, x, cy + hh, strokePaint);
        }
    }

    private void drawRadarMini(Canvas canvas, float cx, float cy, float r, int c1, int c2) {
        strokePaint.setStrokeWidth(1.4f * density);
        strokePaint.setColor(c1);
        canvas.drawCircle(cx, cy, r, strokePaint);
        strokePaint.setStrokeWidth(1.0f * density);
        strokePaint.setColor(withAlpha(c1, 0x80));
        canvas.drawCircle(cx, cy, r * 0.55f, strokePaint);
        strokePaint.setStrokeWidth(1.6f * density);
        strokePaint.setColor(c2);
        canvas.drawLine(cx, cy, cx + r * 0.72f, cy - r * 0.58f, strokePaint);
        fillPaint.setColor(0xFFFFFFFF);
        canvas.drawCircle(cx, cy, 1.7f * density, fillPaint);
    }

    private void drawAuroraMini(Canvas canvas, float cx, float cy, float r, int c1, int c2) {
        fillPaint.setColor(withAlpha(c1, 0x70));
        canvas.drawCircle(cx - r * 0.38f, cy - r * 0.12f, r * 0.65f, fillPaint);
        fillPaint.setColor(withAlpha(c2, 0x70));
        canvas.drawCircle(cx + r * 0.36f, cy + r * 0.18f, r * 0.58f, fillPaint);
        path.reset();
        float o = r * 0.62f;
        float in = o * 0.28f;
        path.moveTo(cx, cy - o);
        path.quadTo(cx + in * 0.4f, cy - in * 0.4f, cx + o, cy);
        path.quadTo(cx + in * 0.4f, cy + in * 0.4f, cx, cy + o);
        path.quadTo(cx - in * 0.4f, cy + in * 0.4f, cx - o, cy);
        path.quadTo(cx - in * 0.4f, cy - in * 0.4f, cx, cy - o);
        path.close();
        fillPaint.setColor(0xFFFFFFFF);
        canvas.drawPath(path, fillPaint);
    }

    private void drawMechMini(Canvas canvas, float cx, float cy, float s, int c1, int c2) {
        float hw = s * 0.36f;
        float hh = s * 0.21f;
        float cut = 4f * density;
        path.reset();
        path.moveTo(cx - hw + cut, cy - hh);
        path.lineTo(cx + hw - cut, cy - hh);
        path.lineTo(cx + hw, cy - hh + cut);
        path.lineTo(cx + hw, cy + hh - cut);
        path.lineTo(cx + hw - cut, cy + hh);
        path.lineTo(cx - hw + cut, cy + hh);
        path.lineTo(cx - hw, cy + hh - cut);
        path.lineTo(cx - hw, cy - hh + cut);
        path.close();
        strokePaint.setStrokeWidth(1.5f * density);
        strokePaint.setColor(c1);
        canvas.drawPath(path, strokePaint);
        fillPaint.setColor(c2);
        for (int i = 0; i < 3; i++) {
            float bx = cx - s * 0.14f + i * (s * 0.12f);
            canvas.drawRect(bx, cy - 2f * density, bx + s * 0.08f, cy + 3f * density, fillPaint);
        }
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | (Math.max(0, Math.min(255, alpha)) << 24);
    }
}
