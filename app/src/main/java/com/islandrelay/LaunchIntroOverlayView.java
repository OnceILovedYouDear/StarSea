package com.islandrelay;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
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
import android.graphics.Typeface;
import android.view.View;
import android.view.animation.LinearInterpolator;

/**
 * Astralshore「星海初绽」全屏开启动画浮层（纯 Java Canvas 60/120fps，零 onDraw 分配）。
 * 每次打开应用（冷启动与后台重返前台）自动播放，亦可在设置页手动重播。
 *
 * 动画分三幕（总时长 2100ms，轻点任意处可平滑跳过）：
 *   1. 0.00–0.30：星海暮光背景渐显，中心棱镜星核苏醒，三层天青/紫藤/樱粉星环与 28 颗星尘花瓣放射绽放；
 *   2. 0.30–0.68：双弧星河岛徽标定型并斜向扫过钻石流光，下方弹性浮现 Astralshore 标题与星海之岸副标；
 *   3. 0.68–1.00：整体柔和微放并平滑淡出揭幕，结束后自动回调移除自身，确保主界面待机严格 0 帧空转。
 */
final class LaunchIntroOverlayView extends View {

    static final long DURATION_MS = 2100L;
    private static final int PARTICLE_COUNT = 28;

    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint titlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint subPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sweepPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final Path starPath = new Path();
    private final Path emblemDiamond = new Path();
    private final RectF arcRect = new RectF();
    private final RectF pillRect = new RectF();

    // 预分配粒子参数，保证 onDraw 零对象分配
    private final float[] pAngle = new float[PARTICLE_COUNT];
    private final float[] pDist = new float[PARTICLE_COUNT];
    private final float[] pSize = new float[PARTICLE_COUNT];
    private final float[] pPhase = new float[PARTICLE_COUNT];
    private final int[] pColor = new int[PARTICLE_COUNT];

    private int cachedW = 0;
    private int cachedH = 0;
    private Shader bgShader;
    private Shader centerGlowShader;
    private Shader emblemFillShader;
    private Shader titleShader;

    private float progress = 0f;
    private ValueAnimator animator;
    private Runnable onFinished;
    private boolean finished = false;
    private final float density;

    LaunchIntroOverlayView(Context context) {
        super(context);
        this.density = context.getResources().getDisplayMetrics().density;

        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setStrokeCap(Paint.Cap.ROUND);
        fillPaint.setStyle(Paint.Style.FILL);
        sweepPaint.setStyle(Paint.Style.STROKE);
        sweepPaint.setStrokeCap(Paint.Cap.ROUND);

        titlePaint.setTextAlign(Paint.Align.CENTER);
        titlePaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        titlePaint.setTextSize(30f * density);

        subPaint.setTextAlign(Paint.Align.CENTER);
        subPaint.setTypeface(Typeface.DEFAULT_BOLD);
        subPaint.setTextSize(12.5f * density);

        hintPaint.setTextAlign(Paint.Align.CENTER);
        hintPaint.setTextSize(11.5f * density);
        hintPaint.setColor(0x99E2E8F0);

        int[] palette = {0xFF38BDF8, 0xFFF472B6, 0xFFA78BFA, 0xFF34D399, 0xFFFDE047, 0xFFFFFFFF};
        for (int i = 0; i < PARTICLE_COUNT; i++) {
            pAngle[i] = (float) ((i * 2.399963229728653) % (Math.PI * 2.0));
            pDist[i] = (54f + (i % 7) * 24f + (i / 7) * 14f) * density;
            pSize[i] = (2.4f + (i % 4) * 1.35f) * density;
            pPhase[i] = (i % 5) * 0.045f;
            pColor[i] = palette[i % palette.length];
        }

        setClickable(true);
        setFocusable(true);
        setOnClickListener(v -> skipSmoothly());
    }

    /** 启动一次完整的开启动画，结束或被跳过后保证恰好触发一次 onDone。 */
    void play(Runnable onDone) {
        this.onFinished = onDone;
        this.finished = false;
        this.progress = 0f;
        cancelAnimator();

        animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(DURATION_MS);
        animator.setInterpolator(new LinearInterpolator());
        animator.addUpdateListener(a -> {
            progress = (Float) a.getAnimatedValue();
            invalidate();
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                notifyDoneOnce();
            }
        });
        animator.start();
    }

    /** 用户轻点时加速进入尾声揭幕（保留 220ms 柔和淡出，避免生硬闪切）。 */
    void skipSmoothly() {
        if (finished) return;
        float startP = Math.max(progress, 0.72f);
        cancelAnimator();
        animator = ValueAnimator.ofFloat(startP, 1f);
        animator.setDuration(220L);
        animator.setInterpolator(new LinearInterpolator());
        animator.addUpdateListener(a -> {
            progress = (Float) a.getAnimatedValue();
            invalidate();
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                notifyDoneOnce();
            }
        });
        animator.start();
    }

    void stopAndRelease() {
        cancelAnimator();
        onFinished = null;
        finished = true;
    }

    private void cancelAnimator() {
        if (animator != null) {
            animator.removeAllListeners();
            animator.removeAllUpdateListeners();
            animator.cancel();
            animator = null;
        }
    }

    private void notifyDoneOnce() {
        if (finished) return;
        finished = true;
        Runnable cb = onFinished;
        onFinished = null;
        if (cb != null) cb.run();
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelAnimator();
        super.onDetachedFromWindow();
    }

    private void ensureShaders(int w, int h) {
        if (w <= 0 || h <= 0 || (w == cachedW && h == cachedH)) return;
        cachedW = w;
        cachedH = h;
        float cx = w * 0.5f;
        float cy = h * 0.43f;

        bgShader = new LinearGradient(
                0f, 0f, w * 0.85f, h,
                new int[]{0xFF0E1733, 0xFF1F1846, 0xFF391C57, 0xFF122645},
                new float[]{0f, 0.36f, 0.70f, 1f},
                Shader.TileMode.CLAMP);

        centerGlowShader = new RadialGradient(
                cx, cy, Math.max(w, h) * 0.44f,
                new int[]{0x9938BDF8, 0x55EC4899, 0x228B5CF6, 0x00000000},
                new float[]{0f, 0.35f, 0.68f, 1f},
                Shader.TileMode.CLAMP);

        float r = 46f * density;
        emblemFillShader = new LinearGradient(
                cx - r, cy - r, cx + r, cy + r,
                new int[]{0xFF38BDF8, 0xFF8B5CF6, 0xFFF472B6},
                new float[]{0f, 0.52f, 1f},
                Shader.TileMode.CLAMP);

        titleShader = new LinearGradient(
                cx - 110f * density, cy, cx + 110f * density, cy,
                new int[]{0xFFBAE6FD, 0xFFFFFFFF, 0xFFFBCFE8},
                new float[]{0f, 0.5f, 1f},
                Shader.TileMode.CLAMP);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;
        ensureShaders(w, h);

        float p = clamp01(progress);
        float exitT = clamp01((p - 0.72f) / 0.28f);
        float globalAlpha = 1f - smoothstep(exitT);
        if (globalAlpha <= 0.002f) return;

        float cx = w * 0.5f;
        float cy = h * 0.43f;

        // 1. 暮光星海背景幕布
        bgPaint.setShader(bgShader);
        bgPaint.setAlpha(Math.round(255 * globalAlpha));
        canvas.drawRect(0f, 0f, w, h, bgPaint);

        // 2. 中心极光呼吸光晕
        float glowEnter = easeOutCubic(clamp01(p / 0.32f));
        float glowScale = 0.55f + 0.55f * glowEnter + 0.18f * exitT;
        canvas.save();
        canvas.scale(glowScale, glowScale, cx, cy);
        glowPaint.setShader(centerGlowShader);
        glowPaint.setAlpha(Math.round(235 * glowEnter * globalAlpha));
        canvas.drawCircle(cx, cy, Math.max(w, h) * 0.42f, glowPaint);
        canvas.restore();

        // 3. 28 颗四芒星尘与樱花光点放射绽放
        float burstT = easeOutCubic(clamp01((p - 0.04f) / 0.58f));
        for (int i = 0; i < PARTICLE_COUNT; i++) {
            float localT = clamp01((burstT - pPhase[i]) / (1f - pPhase[i]));
            if (localT <= 0.01f) continue;
            float angle = pAngle[i] + p * 0.42f * ((i % 2 == 0) ? 1f : -1f);
            float dist = pDist[i] * (0.18f + 0.88f * localT + 0.22f * exitT);
            float px = cx + (float) Math.cos(angle) * dist;
            float py = cy + (float) Math.sin(angle) * dist;
            float sz = pSize[i] * (0.45f + 0.65f * (float) Math.sin(localT * Math.PI * 0.85));
            float pa = Math.min(1f, localT * 2.2f) * (1f - 0.35f * localT) * globalAlpha;
            drawFourPointStar(canvas, px, py, sz, pColor[i], Math.round(235 * pa));
        }

        // 4. 三层旋转霓虹星轨环（天青 / 樱粉 / 紫藤）
        float ringT = easeOutBack(clamp01((p - 0.03f) / 0.36f));
        float revealScale = 1f + 0.08f * smoothstep(exitT);
        canvas.save();
        canvas.scale(revealScale, revealScale, cx, cy);

        drawOrbitArc(canvas, cx, cy, 76f * density * ringT,
                -40f + p * 210f, 128f, 3.0f * density, 0xFF38BDF8, 0.88f * globalAlpha);
        drawOrbitArc(canvas, cx, cy, 62f * density * ringT,
                145f - p * 240f, 115f, 2.6f * density, 0xFFF472B6, 0.84f * globalAlpha);
        drawOrbitArc(canvas, cx, cy, 90f * density * ringT,
                75f + p * 150f, 82f, 2.0f * density, 0xFFA78BFA, 0.65f * globalAlpha);

        // 5. 中心星海棱镜菱晶徽标
        float emblemScale = easeOutBack(clamp01((p - 0.08f) / 0.32f));
        if (emblemScale > 0.01f) {
            float er = 42f * density * emblemScale;
            // 外圈半透明玻璃圆章
            fillPaint.setShader(null);
            fillPaint.setColor(0x2EFFFFFF);
            fillPaint.setAlpha(Math.round(74 * globalAlpha));
            canvas.drawCircle(cx, cy, er * 1.15f, fillPaint);

            ringPaint.setColor(0xCCFFFFFF);
            ringPaint.setStrokeWidth(1.5f * density);
            ringPaint.setAlpha(Math.round(180 * globalAlpha));
            canvas.drawCircle(cx, cy, er * 1.15f, ringPaint);

            // 内部流光菱晶星核
            emblemDiamond.reset();
            emblemDiamond.moveTo(cx, cy - er * 0.86f);
            emblemDiamond.quadTo(cx + er * 0.16f, cy - er * 0.16f, cx + er * 0.86f, cy);
            emblemDiamond.quadTo(cx + er * 0.16f, cy + er * 0.16f, cx, cy + er * 0.86f);
            emblemDiamond.quadTo(cx - er * 0.16f, cy + er * 0.16f, cx - er * 0.86f, cy);
            emblemDiamond.quadTo(cx - er * 0.16f, cy - er * 0.16f, cx, cy - er * 0.86f);
            emblemDiamond.close();

            fillPaint.setShader(emblemFillShader);
            fillPaint.setAlpha(Math.round(255 * globalAlpha));
            canvas.drawPath(emblemDiamond, fillPaint);

            // 核心高光亮点
            fillPaint.setShader(null);
            fillPaint.setColor(Color.WHITE);
            fillPaint.setAlpha(Math.round(230 * globalAlpha));
            canvas.drawCircle(cx, cy, er * 0.19f, fillPaint);

            // 斜向流光扫掠（0.38–0.66）
            float sweepT = clamp01((p - 0.36f) / 0.30f);
            if (sweepT > 0f && sweepT < 1f) {
                float sx = cx + (-1.3f + 2.6f * sweepT) * er;
                float sy = cy + (-0.9f + 1.8f * sweepT) * er;
                sweepPaint.setColor(Color.WHITE);
                sweepPaint.setStrokeWidth(6f * density);
                sweepPaint.setAlpha(Math.round(165 * (float) Math.sin(sweepT * Math.PI) * globalAlpha));
                canvas.drawLine(sx - 12f * density, sy + 12f * density,
                        sx + 12f * density, sy - 12f * density, sweepPaint);
            }
        }

        // 6. 品牌大字 Astralshore 与活力副标胶囊
        float textT = easeOutCubic(clamp01((p - 0.24f) / 0.26f));
        if (textT > 0.01f) {
            float ty = cy + 126f * density + (1f - textT) * 18f * density;
            titlePaint.setShader(titleShader);
            titlePaint.setAlpha(Math.round(255 * textT * globalAlpha));
            canvas.drawText("Astralshore", cx, ty, titlePaint);

            float subT = easeOutCubic(clamp01((p - 0.34f) / 0.24f));
            if (subT > 0.01f) {
                float pillY = ty + 28f * density + (1f - subT) * 10f * density;
                float pw = 114f * density;
                float ph = 14.5f * density;
                pillRect.set(cx - pw, pillY - ph, cx + pw, pillY + ph);

                fillPaint.setShader(null);
                fillPaint.setColor(0x36FFFFFF);
                fillPaint.setAlpha(Math.round(62 * subT * globalAlpha));
                canvas.drawRoundRect(pillRect, ph, ph, fillPaint);

                ringPaint.setColor(0x88BAE6FD);
                ringPaint.setStrokeWidth(1f * density);
                ringPaint.setAlpha(Math.round(145 * subT * globalAlpha));
                canvas.drawRoundRect(pillRect, ph, ph, ringPaint);

                subPaint.setColor(0xFFF8FAFC);
                subPaint.setAlpha(Math.round(245 * subT * globalAlpha));
                canvas.drawText("星海之岸 · 通知中继与人脸动效", cx, pillY + 4.5f * density, subPaint);
            }
        }
        canvas.restore();

        // 7. 底部轻点跳过提示
        float hintAlpha = easeOutCubic(clamp01((p - 0.20f) / 0.18f)) * (1f - smoothstep(exitT));
        if (hintAlpha > 0.02f) {
            hintPaint.setAlpha(Math.round(165 * hintAlpha));
            canvas.drawText("轻触屏幕跳过", cx, h - 54f * density, hintPaint);
        }
    }

    private void drawOrbitArc(Canvas canvas, float cx, float cy, float radius,
                              float startAngle, float sweepAngle, float strokeW, int color, float alpha) {
        if (radius <= 1f || alpha <= 0.01f) return;
        arcRect.set(cx - radius, cy - radius, cx + radius, cy + radius);
        ringPaint.setColor(color);
        ringPaint.setStrokeWidth(strokeW);
        ringPaint.setAlpha(Math.round(255 * clamp01(alpha)));
        canvas.drawArc(arcRect, startAngle, sweepAngle, false, ringPaint);
    }

    private void drawFourPointStar(Canvas canvas, float cx, float cy, float sz, int color, int alpha) {
        if (sz <= 0.5f || alpha <= 1) return;
        starPath.reset();
        float inner = sz * 0.28f;
        starPath.moveTo(cx, cy - sz);
        starPath.lineTo(cx + inner, cy - inner);
        starPath.lineTo(cx + sz, cy);
        starPath.lineTo(cx + inner, cy + inner);
        starPath.lineTo(cx, cy + sz);
        starPath.lineTo(cx - inner, cy + inner);
        starPath.lineTo(cx - sz, cy);
        starPath.lineTo(cx - inner, cy - inner);
        starPath.close();
        fillPaint.setShader(null);
        fillPaint.setColor(color);
        fillPaint.setAlpha(alpha);
        canvas.drawPath(starPath, fillPaint);
    }

    private static float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }

    private static float smoothstep(float t) {
        return t * t * (3f - 2f * t);
    }

    private static float easeOutCubic(float t) {
        float inv = 1f - t;
        return 1f - inv * inv * inv;
    }

    private static float easeOutBack(float t) {
        float c1 = 1.70158f;
        float c3 = c1 + 1f;
        float tm = t - 1f;
        return 1f + c3 * tm * tm * tm + c1 * tm * tm;
    }
}
