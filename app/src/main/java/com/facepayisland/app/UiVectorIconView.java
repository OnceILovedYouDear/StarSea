package com.facepayisland.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

/**
 * 统一笔触（1.8dp 圆角描边）的轻量纯 Java 矢量图标视图，零外部依赖、零位图体积。
 */
public final class UiVectorIconView extends View {

    public enum Kind {
        PLAY,
        RETRY,
        DISMISS_WAVE,
        SPARKLE_DICE,
        ISLAND_CAPSULE,
        SHIELD,
        CHEVRON_DOWN,
        CHEVRON_RIGHT,
        BACK_ARROW,
        CHECK,
        RESET,
        FACE_SCAN,
        SETTINGS_GEAR,
        PALETTE,
        SLIDERS,
        REFRESH,
        ACTIVITY_PULSE
    }

    private final float density;
    private final Kind kind;
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF rect = new RectF();
    private int tintColor;

    public UiVectorIconView(Context context, Kind kind, int tintColor) {
        super(context);
        this.density = context.getResources().getDisplayMetrics().density;
        this.kind = kind;
        this.tintColor = tintColor;

        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(1.8f * density);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        strokePaint.setColor(tintColor);

        fillPaint.setStyle(Paint.Style.FILL);
        fillPaint.setColor(tintColor);
    }

    public void setTintColor(int color) {
        if (this.tintColor == color) return;
        this.tintColor = color;
        strokePaint.setColor(color);
        fillPaint.setColor(color);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;
        float cx = w * 0.5f;
        float cy = h * 0.5f;
        float r = Math.min(w, h) * 0.36f;

        path.reset();
        switch (kind) {
            case PLAY:
                path.moveTo(cx - r * 0.55f, cy - r * 0.78f);
                path.lineTo(cx + r * 0.82f, cy);
                path.lineTo(cx - r * 0.55f, cy + r * 0.78f);
                path.close();
                canvas.drawPath(path, fillPaint);
                break;

            case RETRY:
                rect.set(cx - r, cy - r, cx + r, cy + r);
                canvas.drawArc(rect, -60f, 275f, false, strokePaint);
                path.moveTo(cx + r * 0.25f, cy - r * 1.08f);
                path.lineTo(cx + r * 0.65f, cy - r * 0.82f);
                path.lineTo(cx + r * 0.30f, cy - r * 0.42f);
                canvas.drawPath(path, strokePaint);
                break;

            case DISMISS_WAVE:
                rect.set(cx - r, cy - r * 0.55f, cx + r, cy + r * 0.55f);
                canvas.drawArc(rect, 200f, 140f, false, strokePaint);
                canvas.drawLine(cx, cy - r * 0.1f, cx, cy + r * 0.82f, strokePaint);
                path.moveTo(cx - r * 0.44f, cy + r * 0.42f);
                path.lineTo(cx, cy + r * 0.86f);
                path.lineTo(cx + r * 0.44f, cy + r * 0.42f);
                canvas.drawPath(path, strokePaint);
                break;

            case SPARKLE_DICE:
                drawStar(canvas, cx - r * 0.16f, cy + r * 0.08f, r * 0.82f);
                drawStar(canvas, cx + r * 0.66f, cy - r * 0.62f, r * 0.38f);
                break;

            case ISLAND_CAPSULE:
                rect.set(cx - r * 1.05f, cy - r * 0.52f, cx + r * 1.05f, cy + r * 0.52f);
                canvas.drawRoundRect(rect, r * 0.52f, r * 0.52f, strokePaint);
                canvas.drawCircle(cx - r * 0.48f, cy, r * 0.20f, fillPaint);
                canvas.drawLine(cx - r * 0.05f, cy, cx + r * 0.62f, cy, strokePaint);
                break;

            case SHIELD:
                path.moveTo(cx, cy - r * 1.02f);
                path.lineTo(cx + r * 0.84f, cy - r * 0.62f);
                path.lineTo(cx + r * 0.84f, cy + r * 0.06f);
                path.quadTo(cx + r * 0.80f, cy + r * 0.72f, cx, cy + r * 1.04f);
                path.quadTo(cx - r * 0.80f, cy + r * 0.72f, cx - r * 0.84f, cy + r * 0.06f);
                path.lineTo(cx - r * 0.84f, cy - r * 0.62f);
                path.close();
                canvas.drawPath(path, strokePaint);
                path.reset();
                path.moveTo(cx - r * 0.32f, cy + r * 0.04f);
                path.lineTo(cx - r * 0.06f, cy + r * 0.30f);
                path.lineTo(cx + r * 0.36f, cy - r * 0.22f);
                canvas.drawPath(path, strokePaint);
                break;

            case CHEVRON_DOWN:
                path.moveTo(cx - r * 0.68f, cy - r * 0.26f);
                path.lineTo(cx, cy + r * 0.42f);
                path.lineTo(cx + r * 0.68f, cy - r * 0.26f);
                canvas.drawPath(path, strokePaint);
                break;

            case CHEVRON_RIGHT:
                path.moveTo(cx - r * 0.28f, cy - r * 0.68f);
                path.lineTo(cx + r * 0.40f, cy);
                path.lineTo(cx - r * 0.28f, cy + r * 0.68f);
                canvas.drawPath(path, strokePaint);
                break;

            case BACK_ARROW:
                path.moveTo(cx + r * 0.20f, cy - r * 0.70f);
                path.lineTo(cx - r * 0.56f, cy);
                path.lineTo(cx + r * 0.20f, cy + r * 0.70f);
                canvas.drawPath(path, strokePaint);
                canvas.drawLine(cx - r * 0.52f, cy, cx + r * 0.78f, cy, strokePaint);
                break;

            case CHECK:
                path.moveTo(cx - r * 0.62f, cy + r * 0.04f);
                path.lineTo(cx - r * 0.14f, cy + r * 0.52f);
                path.lineTo(cx + r * 0.68f, cy - r * 0.46f);
                canvas.drawPath(path, strokePaint);
                break;

            case RESET:
                rect.set(cx - r * 0.88f, cy - r * 0.88f, cx + r * 0.88f, cy + r * 0.88f);
                canvas.drawArc(rect, 35f, 285f, false, strokePaint);
                path.moveTo(cx + r * 0.46f, cy - r * 0.96f);
                path.lineTo(cx + r * 0.84f, cy - r * 0.50f);
                path.lineTo(cx + r * 0.32f, cy - r * 0.42f);
                canvas.drawPath(path, strokePaint);
                break;

            case FACE_SCAN: {
                float b = r * 0.96f;
                float arm = r * 0.42f;
                // 四角取景框
                path.moveTo(cx - b, cy - b + arm);
                path.lineTo(cx - b, cy - b);
                path.lineTo(cx - b + arm, cy - b);
                path.moveTo(cx + b - arm, cy - b);
                path.lineTo(cx + b, cy - b);
                path.lineTo(cx + b, cy - b + arm);
                path.moveTo(cx + b, cy + b - arm);
                path.lineTo(cx + b, cy + b);
                path.lineTo(cx + b - arm, cy + b);
                path.moveTo(cx - b + arm, cy + b);
                path.lineTo(cx - b, cy + b);
                path.lineTo(cx - b, cy + b - arm);
                canvas.drawPath(path, strokePaint);
                // 双眼与微笑弧
                canvas.drawCircle(cx - r * 0.34f, cy - r * 0.18f, r * 0.11f, fillPaint);
                canvas.drawCircle(cx + r * 0.34f, cy - r * 0.18f, r * 0.11f, fillPaint);
                rect.set(cx - r * 0.44f, cy - r * 0.12f, cx + r * 0.44f, cy + r * 0.52f);
                canvas.drawArc(rect, 20f, 140f, false, strokePaint);
                break;
            }

            case SETTINGS_GEAR: {
                canvas.drawCircle(cx, cy, r * 0.34f, strokePaint);
                canvas.drawCircle(cx, cy, r * 0.76f, strokePaint);
                for (int i = 0; i < 6; i++) {
                    double rad = Math.toRadians(i * 60.0);
                    float cos = (float) Math.cos(rad);
                    float sin = (float) Math.sin(rad);
                    canvas.drawLine(
                            cx + cos * r * 0.78f, cy + sin * r * 0.78f,
                            cx + cos * r * 1.04f, cy + sin * r * 1.04f,
                            strokePaint);
                }
                break;
            }

            case PALETTE:
                canvas.drawCircle(cx, cy, r * 0.92f, strokePaint);
                canvas.drawCircle(cx - r * 0.36f, cy - r * 0.22f, r * 0.14f, fillPaint);
                canvas.drawCircle(cx + r * 0.04f, cy - r * 0.42f, r * 0.14f, fillPaint);
                canvas.drawCircle(cx + r * 0.38f, cy - r * 0.08f, r * 0.14f, fillPaint);
                canvas.drawCircle(cx - r * 0.12f, cy + r * 0.34f, r * 0.18f, strokePaint);
                break;

            case SLIDERS:
                canvas.drawLine(cx - r * 0.92f, cy - r * 0.44f, cx + r * 0.92f, cy - r * 0.44f, strokePaint);
                canvas.drawLine(cx - r * 0.92f, cy + r * 0.44f, cx + r * 0.92f, cy + r * 0.44f, strokePaint);
                canvas.drawCircle(cx - r * 0.28f, cy - r * 0.44f, r * 0.24f, fillPaint);
                canvas.drawCircle(cx + r * 0.32f, cy + r * 0.44f, r * 0.24f, fillPaint);
                break;

            case REFRESH:
                rect.set(cx - r * 0.84f, cy - r * 0.84f, cx + r * 0.84f, cy + r * 0.84f);
                canvas.drawArc(rect, -35f, 290f, false, strokePaint);
                path.moveTo(cx + r * 0.44f, cy - r * 0.86f);
                path.lineTo(cx + r * 0.84f, cy - r * 0.42f);
                path.lineTo(cx + r * 0.34f, cy - r * 0.34f);
                canvas.drawPath(path, strokePaint);
                break;

            case ACTIVITY_PULSE:
                path.moveTo(cx - r * 1.00f, cy + r * 0.08f);
                path.lineTo(cx - r * 0.50f, cy + r * 0.08f);
                path.lineTo(cx - r * 0.22f, cy - r * 0.72f);
                path.lineTo(cx + r * 0.18f, cy + r * 0.74f);
                path.lineTo(cx + r * 0.48f, cy - r * 0.12f);
                path.lineTo(cx + r * 1.00f, cy - r * 0.12f);
                canvas.drawPath(path, strokePaint);
                break;
        }
    }

    private void drawStar(Canvas canvas, float cx, float cy, float outer) {
        float in = outer * 0.28f;
        path.reset();
        path.moveTo(cx, cy - outer);
        path.quadTo(cx + in * 0.4f, cy - in * 0.4f, cx + outer, cy);
        path.quadTo(cx + in * 0.4f, cy + in * 0.4f, cx, cy + outer);
        path.quadTo(cx - in * 0.4f, cy + in * 0.4f, cx - outer, cy);
        path.quadTo(cx - in * 0.4f, cy - in * 0.4f, cx, cy - outer);
        path.close();
        canvas.drawPath(path, fillPaint);
    }
}
