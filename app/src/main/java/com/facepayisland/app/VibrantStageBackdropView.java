package com.facepayisland.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/**
 * 沉浸式活力星海舞台背景画布（纯 Java Canvas，待机 0% GPU）。
 *
 * 特性：
 * - 深海渐变底色 + 随当前版式主副色实时联动的双径向柔光氛围球 + 精密微点阵与星芒点缀；
 * - 切换版式或色板时播放一次 360ms 光波涟漪并平滑过渡背景色调，结束后彻底停驻（0 常驻帧消耗）。
 */
public final class VibrantStageBackdropView extends View {

    private final float density;
    private final float cornerRadiusPx;

    private int primaryColor = 0xFF38BDF8;
    private int secondaryColor = 0xFF6366F1;
    private int fromPrimary = 0xFF38BDF8;
    private int fromSecondary = 0xFF6366F1;
    private int targetPrimary = 0xFF38BDF8;
    private int targetSecondary = 0xFF6366F1;

    private float pulseProgress = 1f;
    private boolean shadersDirty = true;

    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ripplePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint starPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final RectF bounds = new RectF();
    private final Path clipPath = new Path();
    private final Path starPath = new Path();

    private LinearGradient baseBgShader;
    private RadialGradient leftOrbShader;
    private RadialGradient rightOrbShader;
    private LinearGradient borderShader;

    private ValueAnimator pulseAnimator;

    // 精选静态星芒坐标（归一化 [0..1]）
    private static final float[] STAR_X = {0.11f, 0.21f, 0.83f, 0.90f, 0.14f, 0.86f};
    private static final float[] STAR_Y = {0.22f, 0.78f, 0.19f, 0.72f, 0.56f, 0.44f};
    private static final float[] STAR_R = {3.8f, 2.5f, 4.2f, 2.8f, 2.0f, 3.0f};

    public VibrantStageBackdropView(Context context, float cornerDp) {
        super(context);
        this.density = context.getResources().getDisplayMetrics().density;
        this.cornerRadiusPx = cornerDp * density;
        setWillNotDraw(false);

        dotPaint.setStyle(Paint.Style.FILL);
        dotPaint.setColor(0x1EFFFFFF);

        ripplePaint.setStyle(Paint.Style.STROKE);
        ripplePaint.setStrokeWidth(2.0f * density);

        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(1.2f * density);

        starPaint.setStyle(Paint.Style.FILL);
    }

    /** 静默设定氛围色彩（不触发脉冲动画，用于首帧与绑定初始化）。 */
    public void setPaletteImmediate(int primary, int secondary) {
        cancelPulse();
        this.primaryColor = primary;
        this.secondaryColor = secondary;
        this.fromPrimary = primary;
        this.fromSecondary = secondary;
        this.targetPrimary = primary;
        this.targetSecondary = secondary;
        this.pulseProgress = 1f;
        this.shadersDirty = true;
        invalidate();
    }

    /** 切换版式或强调色时触发一次 360ms 色彩过渡 + 扩散光波涟漪，结束后彻底停止。 */
    public void animatePalettePulse(int nextPrimary, int nextSecondary) {
        cancelPulse();
        this.fromPrimary = this.primaryColor;
        this.fromSecondary = this.secondaryColor;
        this.targetPrimary = nextPrimary;
        this.targetSecondary = nextSecondary;
        this.pulseProgress = 0f;

        pulseAnimator = ValueAnimator.ofFloat(0f, 1f);
        pulseAnimator.setDuration(360L);
        pulseAnimator.setInterpolator(new DecelerateInterpolator(1.8f));
        pulseAnimator.addUpdateListener(anim -> {
            float t = (Float) anim.getAnimatedValue();
            pulseProgress = t;
            primaryColor = blendColor(fromPrimary, targetPrimary, t);
            secondaryColor = blendColor(fromSecondary, targetSecondary, t);
            shadersDirty = true;
            invalidate();
        });
        pulseAnimator.start();
    }

    public void cancelPulse() {
        if (pulseAnimator != null) {
            pulseAnimator.cancel();
            pulseAnimator = null;
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        bounds.set(0f, 0f, w, h);
        clipPath.reset();
        clipPath.addRoundRect(bounds, cornerRadiusPx, cornerRadiusPx, Path.Direction.CW);
        shadersDirty = true;
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelPulse();
        super.onDetachedFromWindow();
    }

    private void ensureShaders(int w, int h) {
        if (!shadersDirty || w <= 0 || h <= 0) return;
        shadersDirty = false;

        baseBgShader = new LinearGradient(
                0f, 0f, w, h,
                new int[]{0xFF071124, 0xFF0C1A34, 0xFF091428},
                new float[]{0f, 0.52f, 1f},
                Shader.TileMode.CLAMP
        );
        float orbR = Math.max(w, h) * 0.62f;
        leftOrbShader = new RadialGradient(
                w * 0.14f, h * 0.88f, orbR,
                withAlpha(primaryColor, 0x4A), withAlpha(primaryColor, 0x00),
                Shader.TileMode.CLAMP
        );
        rightOrbShader = new RadialGradient(
                w * 0.88f, h * 0.14f, orbR * 0.92f,
                withAlpha(secondaryColor, 0x44), withAlpha(secondaryColor, 0x00),
                Shader.TileMode.CLAMP
        );
        borderShader = new LinearGradient(
                0f, 0f, w, h,
                new int[]{withAlpha(primaryColor, 0x68), 0x26FFFFFF, withAlpha(secondaryColor, 0x58)},
                new float[]{0f, 0.5f, 1f},
                Shader.TileMode.CLAMP
        );
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;
        ensureShaders(w, h);

        canvas.save();
        canvas.clipPath(clipPath);

        // 1. 深海渐变底
        bgPaint.setShader(baseBgShader);
        canvas.drawRect(bounds, bgPaint);

        // 2. 双角联动氛围极光球
        glowPaint.setShader(leftOrbShader);
        canvas.drawRect(bounds, glowPaint);
        glowPaint.setShader(rightOrbShader);
        canvas.drawRect(bounds, glowPaint);
        glowPaint.setShader(null);

        // 3. 精致坐标微点阵（仅绘在舞台中段，保持轻盈科技感）
        float step = 22f * density;
        float dotR = 1.0f * density;
        for (float x = step * 0.8f; x < w - step * 0.5f; x += step) {
            for (float y = step * 0.8f; y < h - step * 0.5f; y += step) {
                canvas.drawCircle(x, y, dotR, dotPaint);
            }
        }

        // 4. 精选角落四芒星点缀（随当前主题主副色呼应）
        for (int i = 0; i < STAR_X.length; i++) {
            float sx = w * STAR_X[i];
            float sy = h * STAR_Y[i];
            float sr = STAR_R[i] * density;
            int col = (i % 3 == 0) ? primaryColor : ((i % 3 == 1) ? 0xFFFFFFFF : secondaryColor);
            starPaint.setColor(withAlpha(col, i % 2 == 0 ? 0x90 : 0x58));
            drawTinyStar(canvas, sx, sy, sr, sr * 0.28f);
        }

        // 5. 切换主题时的瞬时扩散光波涟漪（仅 0 < pulseProgress < 1 时绘制）
        if (pulseProgress > 0.01f && pulseProgress < 0.99f) {
            float maxR = Math.max(w, h) * 0.65f;
            float r = maxR * (0.14f + 0.86f * pulseProgress);
            float fade = (1f - pulseProgress) * (1f - pulseProgress);
            ripplePaint.setStrokeWidth((2.4f - 1.2f * pulseProgress) * density);
            ripplePaint.setColor(withAlpha(targetPrimary, clamp255(Math.round(fade * 195f))));
            canvas.drawCircle(w * 0.5f, h * 0.48f, r, ripplePaint);
        }

        canvas.restore();

        // 6. 外圈轻盈星海流光描边
        borderPaint.setShader(borderShader);
        float inset = 0.6f * density;
        bounds.inset(inset, inset);
        canvas.drawRoundRect(bounds, cornerRadiusPx, cornerRadiusPx, borderPaint);
        bounds.inset(-inset, -inset);
        borderPaint.setShader(null);
    }

    private void drawTinyStar(Canvas canvas, float cx, float cy, float outer, float inner) {
        starPath.reset();
        starPath.moveTo(cx, cy - outer);
        starPath.quadTo(cx + inner * 0.4f, cy - inner * 0.4f, cx + outer, cy);
        starPath.quadTo(cx + inner * 0.4f, cy + inner * 0.4f, cx, cy + outer);
        starPath.quadTo(cx - inner * 0.4f, cy + inner * 0.4f, cx - outer, cy);
        starPath.quadTo(cx - inner * 0.4f, cy - inner * 0.4f, cx, cy - outer);
        starPath.close();
        canvas.drawPath(starPath, starPaint);
    }

    private static int clamp255(int v) {
        return Math.max(0, Math.min(255, v));
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | (clamp255(alpha) << 24);
    }

    private static int blendColor(int c1, int c2, float t) {
        float r = Math.max(0f, Math.min(1f, t));
        float inv = 1f - r;
        int a = Math.round(Color.alpha(c1) * inv + Color.alpha(c2) * r);
        int red = Math.round(Color.red(c1) * inv + Color.red(c2) * r);
        int g = Math.round(Color.green(c1) * inv + Color.green(c2) * r);
        int b = Math.round(Color.blue(c1) * inv + Color.blue(c2) * r);
        return Color.argb(clamp255(a), clamp255(red), clamp255(g), clamp255(b));
    }
}
