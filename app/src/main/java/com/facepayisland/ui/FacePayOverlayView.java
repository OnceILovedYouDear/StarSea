package com.facepayisland.ui;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathMeasure;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;

import com.facepayisland.core.AccentPreset;
import com.facepayisland.core.AuthConstants;
import com.facepayisland.core.CardSizePreset;
import com.facepayisland.core.FacePayConfig;
import com.facepayisland.core.OverlayTheme;

/**
 * 60/120fps 硬件加速原生 Canvas 20 套差异化原创版式动效引擎（v1.4.0）。
 *
 * 经典方卡系列（11 套，统一 120×96dp，支持精致/标准/舒展与自定义圆角）：
 *  1. OCEAN_PRISM    — 星海棱镜：双层反向流光环 + 双轨星尘 + 液态取景框
 *  2. IRIS_APERTURE  — 虹膜光圈：6 叶机械光圈开合 + 18 纹虹膜放射 + 聚光焦核
 *  3. SOLAR_CORONA   — 日珥日冕：黑曜日食核 + 16 道跃动日珥尖芒 + 暖金流火辉环
 *  4. QUANTUM_CUBE   — 量子晶格：3D 透视自旋双层嵌套立方体 + 顶点星光脉冲
 *  5. DNA_HELIX      — 双螺旋链：3D 立体基因双螺旋横贯 + 7 对碱基深度翻转
 *  6. MORPH_BLOBS    — 流体液滴：4 颗高饱和有机熔球公转聚合 + 中心高光珠
 *  7. ORIGAMI_BLOOM  — 折纸风车：6 片几何花瓣万花筒绽放 + 菱钻星芯
 *  8. HEARTBEAT_ECG  — 脉冲心电：微格示波底纹 + QRS 活体脉冲光迹 + 移动荧光点
 *  9. WARP_PORTAL    — 星门隧道：5 层圆角矩形星门透视涌动 + 交替错角跃迁
 * 10. CYBER_RETICLE  — 赛博取景：动态合焦 L 形视场 + 旋转虚线测距环 + 四向微标尺
 * 11. GRAVITY_GALAXY — 引力星系：±30° 双倾角立体椭圆星轨 + 三星飞驰尾迹
 *
 * 多元异形系列（9 套，独立外形比例与构图）：
 * 12. PILL_CAPSULE / 13. SPLIT_BANNER / 14. ORB_BADGE / 15. MESH_SCAN / 16. MINIMAL_CARD
 * 17. WAVE_BARS / 18. ORBIT_RADAR / 19. LIQUID_AURORA / 20. MECH_HUD
 *
 * 性能硬指标：全程零 onDraw 内存分配；静态预览待机 0 Animator / 0% GPU。
 */
public final class FacePayOverlayView extends View {

    public static final float HORIZONTAL_PAD_DP = 16f;
    public static final float VERTICAL_PAD_DP = 10f;

    // 3D 面部拓扑网格归一化坐标（x ∈ [-1, 1], y ∈ [-1, 1]），16 节点 + 32 拓扑连边
    private static final float[] MESH_X = {
             0.00f, -0.54f,  0.54f, -0.30f,  0.30f, -0.68f,  0.68f, -0.28f,
             0.28f,  0.00f,  0.00f, -0.46f,  0.46f, -0.22f,  0.22f,  0.00f
    };
    private static final float[] MESH_Y = {
            -0.88f, -0.56f, -0.56f, -0.42f, -0.42f, -0.06f, -0.06f, -0.14f,
            -0.14f, -0.18f,  0.18f,  0.48f,  0.48f,  0.44f,  0.44f,  0.88f
    };
    private static final int[] MESH_EDGES = {
            0, 1,  0, 2,  0, 3,  0, 4,
            1, 3,  2, 4,  3, 4,
            1, 5,  2, 6,  3, 7,  4, 8,  3, 9,  4, 9,
            5, 7,  6, 8,  7, 9,  8, 9,  9, 10,
            7, 10, 8, 10,
            5, 11, 6, 12, 7, 11, 8, 12, 10, 13, 10, 14,
            11, 13, 12, 14, 13, 14,
            11, 15, 12, 15, 13, 15, 14, 15
    };

    // 3D 立方体单位顶点与 12 条棱（QUANTUM_CUBE 专用，零分配）
    private static final float[] CUBE_VX = {-1f, 1f, 1f, -1f, -1f, 1f, 1f, -1f};
    private static final float[] CUBE_VY = {-1f, -1f, 1f, 1f, -1f, -1f, 1f, 1f};
    private static final float[] CUBE_VZ = {-1f, -1f, -1f, -1f, 1f, 1f, 1f, 1f};
    private static final int[] CUBE_EDGES = {
            0, 1, 1, 2, 2, 3, 3, 0,
            4, 5, 5, 6, 6, 7, 7, 4,
            0, 4, 1, 5, 2, 6, 3, 7
    };

    public interface Callback {
        void onSuccessAnimationFinished();
        void onDismissAnimationFinished();
    }

    private enum VisualMode {
        HIDDEN,
        DETECTING,
        SUCCESS,
        FAIL_RETRYABLE,
        SHAKE_DISMISSING,
        DISMISSING
    }

    private final float density;
    private final float padXPx;
    private final float padYPx;
    private final float shakeAmplitudePx;

    // 当前版式与定制参数
    private OverlayTheme theme = OverlayTheme.OCEAN_PRISM;
    private AccentPreset accentPreset = AccentPreset.THEME_DEFAULT;
    private CardSizePreset sizePreset = CardSizePreset.STANDARD;
    private float cardWidthPx;
    private float cardHeightPx;
    private float cardCornerPx;
    private float iconScale = AuthConstants.ICON_SCALE;
    private boolean particlesEnabled = true;
    private boolean shakeEnabled = true;

    private int primaryColor;
    private int secondaryColor;
    private int glowColor;
    private int successColor;
    private int failColor;
    private int activeAccentColor;

    // 全量预分配绘制对象（严格零 onDraw 分配）
    private final Paint cardBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cardBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint innerRingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bracketPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint facePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint checkPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint particlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint scanBeamPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint blobPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint titleTextPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint subTextPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint helpPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);

    private final RectF cardRect = new RectF();
    private final RectF ringRect = new RectF();
    private final RectF innerRingRect = new RectF();
    private final RectF beamRect = new RectF();
    private final Path cardClipPath = new Path();
    private final Path tempPath = new Path();
    private final Path auxPath = new Path();
    private final Path checkFullPath = new Path();
    private final Path checkSegmentPath = new Path();
    private final PathMeasure checkMeasure = new PathMeasure();
    private final Matrix shaderMatrix = new Matrix();

    // 预分配 3D 立方体投影缓冲（零分配）
    private final float[] cubeProjX = new float[8];
    private final float[] cubeProjY = new float[8];
    private final float[] cubeProjZ = new float[8];
    private final float[] innerCubeX = new float[8];
    private final float[] innerCubeY = new float[8];

    // 预构建复用的 Shader（仅主题/配色/尺寸变更时懒重建）
    private boolean shadersDirty = true;
    private SweepGradient ringSweepShader;
    private SweepGradient radarFanShader;
    private LinearGradient borderSheenShader;
    private LinearGradient scanBeamShader;
    private LinearGradient horizBeamShader;
    private RadialGradient blobPrimaryShader;
    private RadialGradient blobSecondaryShader;
    private RadialGradient blobGlowShader;
    private RadialGradient blobSuccessShader;
    private RadialGradient blobFailShader;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private Callback callback;
    private boolean previewMode = false;

    private VisualMode mode = VisualMode.HIDDEN;
    private float expandScaleX = 0f;
    private float expandScaleY = 0f;
    private float cardAlpha = 0f;
    private float contentAlpha = 0f;
    private float scanAngleDeg = 0f;
    private float pulsePhase = 0f;
    private float resultProgress = 0f;
    private float morphProgress = 0f;
    private float shakeOffsetPx = 0f;
    private float colorMix = 0f;

    private String helpText = null;
    private float helpAlpha = 0f;
    private final Runnable clearHelpTask = () -> {
        helpText = null;
        helpAlpha = 0f;
        invalidate();
    };

    private ValueAnimator expandAnimator;
    private ValueAnimator scanLoopAnimator;
    private ValueAnimator resultAnimator;
    private ValueAnimator shakeAnimator;
    private ValueAnimator dismissAnimator;
    private Runnable pendingHoldRunnable;

    public FacePayOverlayView(Context context) {
        this(context, FacePayConfig.defaults());
    }

    public FacePayOverlayView(Context context, float cornerDp) {
        this(context, FacePayConfig.defaults().withCardCornerDp(Math.round(cornerDp)));
    }

    public FacePayOverlayView(Context context, FacePayConfig config) {
        super(context);
        this.density = context.getResources().getDisplayMetrics().density;
        this.padXPx = HORIZONTAL_PAD_DP * density;
        this.padYPx = VERTICAL_PAD_DP * density;
        this.shakeAmplitudePx = AuthConstants.SHAKE_AMPLITUDE_DP * density;

        setLayerType(LAYER_TYPE_HARDWARE, null);
        setWillNotDraw(false);
        initPaints();
        applyStyle(config);
    }

    private void initPaints() {
        cardBgPaint.setStyle(Paint.Style.FILL);
        cardBgPaint.setColor(AuthConstants.COLOR_CARD_BG);

        cardBorderPaint.setStyle(Paint.Style.STROKE);
        cardBorderPaint.setStrokeWidth(1.1f * density);

        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setStrokeWidth(2.6f * density);
        ringPaint.setStrokeCap(Paint.Cap.ROUND);

        innerRingPaint.setStyle(Paint.Style.STROKE);
        innerRingPaint.setStrokeWidth(1.5f * density);
        innerRingPaint.setStrokeCap(Paint.Cap.ROUND);

        glowPaint.setStyle(Paint.Style.STROKE);
        glowPaint.setStrokeWidth(5.5f * density);

        bracketPaint.setStyle(Paint.Style.STROKE);
        bracketPaint.setStrokeWidth(2.5f * density);
        bracketPaint.setStrokeCap(Paint.Cap.ROUND);
        bracketPaint.setStrokeJoin(Paint.Join.ROUND);

        facePaint.setStyle(Paint.Style.STROKE);
        facePaint.setStrokeWidth(2.2f * density);
        facePaint.setStrokeCap(Paint.Cap.ROUND);
        facePaint.setStrokeJoin(Paint.Join.ROUND);

        checkPaint.setStyle(Paint.Style.STROKE);
        checkPaint.setStrokeWidth(3.2f * density);
        checkPaint.setStrokeCap(Paint.Cap.ROUND);
        checkPaint.setStrokeJoin(Paint.Join.ROUND);

        particlePaint.setStyle(Paint.Style.FILL);
        scanBeamPaint.setStyle(Paint.Style.FILL);
        blobPaint.setStyle(Paint.Style.FILL);
        fillPaint.setStyle(Paint.Style.FILL);

        tickPaint.setStyle(Paint.Style.STROKE);
        tickPaint.setStrokeWidth(1.7f * density);
        tickPaint.setStrokeCap(Paint.Cap.ROUND);

        titleTextPaint.setColor(0xFFFFFFFF);
        titleTextPaint.setTypeface(Typeface.DEFAULT_BOLD);
        titleTextPaint.setTextSize(12.5f * density);

        subTextPaint.setColor(0xB8CBD5E1);
        subTextPaint.setTextSize(10.0f * density);

        helpPaint.setColor(0xE0F1F5F9);
        helpPaint.setTextSize(9.5f * density);
        helpPaint.setTextAlign(Paint.Align.CENTER);
    }

    /** 实时应用版式、配色、尺寸、圆角与动效开关（零额外动画开销）。 */
    public void applyStyle(FacePayConfig config) {
        FacePayConfig cfg = config == null ? FacePayConfig.defaults() : config;
        OverlayTheme nextTheme = cfg.overlayTheme;
        AccentPreset nextAccent = cfg.accentPreset;
        CardSizePreset nextSize = cfg.cardSize;
        float nextW = cfg.effectiveWidthDp() * density;
        float nextH = cfg.effectiveHeightDp() * density;
        float nextCornerPx = cfg.effectiveCornerDp() * density;

        boolean sizeChanged = Math.abs(nextW - cardWidthPx) > 0.5f
                || Math.abs(nextH - cardHeightPx) > 0.5f
                || Math.abs(nextCornerPx - cardCornerPx) > 0.5f;
        boolean paletteChanged = nextTheme != this.theme || nextAccent != this.accentPreset;

        this.theme = nextTheme;
        this.accentPreset = nextAccent;
        this.sizePreset = nextSize;
        this.cardWidthPx = nextW;
        this.cardHeightPx = nextH;
        this.cardCornerPx = nextCornerPx;
        this.iconScale = nextSize.iconScale;
        this.particlesEnabled = cfg.particlesEnabled;
        this.shakeEnabled = cfg.shakeEnabled;

        this.primaryColor = nextAccent.resolvePrimary(nextTheme);
        this.secondaryColor = nextAccent.resolveSecondary(nextTheme);
        this.glowColor = nextAccent.resolveGlow(nextTheme);
        this.successColor = nextTheme.successColor;
        this.failColor = nextTheme.failColor;

        if (mode == VisualMode.SUCCESS) {
            this.activeAccentColor = successColor;
        } else if (mode == VisualMode.FAIL_RETRYABLE || mode == VisualMode.SHAKE_DISMISSING) {
            this.activeAccentColor = failColor;
        } else {
            this.activeAccentColor = primaryColor;
        }

        if (sizeChanged || paletteChanged) {
            shadersDirty = true;
        }
        if (sizeChanged) {
            requestLayout();
        }
        invalidate();
    }

    public void setCallback(Callback callback) {
        this.callback = callback;
    }

    public void setPreviewMode(boolean previewMode) {
        this.previewMode = previewMode;
    }

    public int getRecommendedWidthPx() {
        return Math.round(cardWidthPx + padXPx * 2f);
    }

    public int getRecommendedHeightPx() {
        return Math.round(cardHeightPx + padYPx * 2f);
    }

    public int getHorizontalPadPx() {
        return Math.round(padXPx);
    }

    public int getVerticalPadPx() {
        return Math.round(padYPx);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int desiredW = getRecommendedWidthPx();
        int desiredH = getRecommendedHeightPx();
        int w = resolveSize(desiredW, widthMeasureSpec);
        int h = resolveSize(desiredH, heightMeasureSpec);
        setMeasuredDimension(w, h);
    }

    public void showDetecting() {
        cancelAllAnimators();
        mode = VisualMode.DETECTING;
        activeAccentColor = primaryColor;
        resultProgress = 0f;
        morphProgress = 0f;
        shakeOffsetPx = 0f;
        colorMix = 0f;
        helpText = null;
        helpAlpha = 0f;

        expandAnimator = ValueAnimator.ofFloat(0f, 1f);
        expandAnimator.setDuration(AuthConstants.EXPAND_DURATION_MS);
        expandAnimator.setInterpolator(new LinearInterpolator());
        expandAnimator.addUpdateListener(anim -> {
            float t = (Float) anim.getAnimatedValue();
            float spring = AuthConstants.computeSpringExpand(t);
            expandScaleX = 0.44f + 0.56f * spring;
            expandScaleY = 0.36f + 0.64f * spring;
            cardAlpha = Math.min(1f, t * 2.6f);
            float elapsedMs = t * AuthConstants.EXPAND_DURATION_MS;
            contentAlpha = clamp01((elapsedMs - 40f) / (float) AuthConstants.CONTENT_FADE_MS);
            invalidate();
        });
        expandAnimator.start();

        startScanLoop();
    }

    public void resumeDetecting() {
        cancelTransitionAnimators();
        mode = VisualMode.DETECTING;
        activeAccentColor = primaryColor;
        expandScaleX = 1f;
        expandScaleY = 1f;
        cardAlpha = 1f;
        contentAlpha = 1f;
        shakeOffsetPx = 0f;
        resultProgress = 0f;
        morphProgress = 0f;
        colorMix = 0f;
        helpText = null;
        helpAlpha = 0f;
        startScanLoop();
        invalidate();
    }

    public void showHelp(String message) {
        if (mode != VisualMode.DETECTING || message == null || message.trim().isEmpty()) {
            return;
        }
        mainHandler.removeCallbacks(clearHelpTask);
        float maxW = Math.max(60f * density, cardWidthPx - 18f * density);
        CharSequence ellipsized = TextUtils.ellipsize(
                message.trim(), helpPaint, maxW, TextUtils.TruncateAt.END);
        helpText = ellipsized.toString();
        helpAlpha = 1f;
        invalidate();
        mainHandler.postDelayed(clearHelpTask, 1400L);
    }

    public void playSuccess() {
        cancelAllAnimators();
        mode = VisualMode.SUCCESS;
        activeAccentColor = successColor;
        expandScaleX = 1f;
        expandScaleY = 1f;
        cardAlpha = 1f;
        contentAlpha = 1f;
        shakeOffsetPx = 0f;
        helpText = null;
        helpAlpha = 0f;

        resultAnimator = ValueAnimator.ofFloat(0f, 1f);
        resultAnimator.setDuration(AuthConstants.RESULT_DURATION_MS);
        resultAnimator.setInterpolator(new LinearInterpolator());
        resultAnimator.addUpdateListener(anim -> {
            float rawT = (Float) anim.getAnimatedValue();
            float elapsedMs = rawT * AuthConstants.RESULT_DURATION_MS;
            morphProgress = AuthConstants.easeOutCubic(
                    elapsedMs / (float) AuthConstants.STATE_MORPH_DURATION_MS);
            resultProgress = AuthConstants.easeOutCubic((rawT - 0.08f) / 0.92f);
            colorMix = Math.min(1f, rawT * 2.8f);
            float bump = (float) Math.sin(rawT * Math.PI) * 0.045f;
            expandScaleX = 1f + bump;
            expandScaleY = 1f + bump;
            invalidate();
        });
        resultAnimator.addListener(new AnimatorListenerAdapter() {
            private boolean cancelled = false;

            @Override
            public void onAnimationCancel(Animator animation) {
                cancelled = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (cancelled) return;
                expandScaleX = 1f;
                expandScaleY = 1f;
                morphProgress = 1f;
                resultProgress = 1f;
                colorMix = 1f;
                invalidate();
                pendingHoldRunnable = () -> startShrinkOut(true);
                mainHandler.postDelayed(pendingHoldRunnable, AuthConstants.RESULT_HOLD_MS);
            }
        });
        resultAnimator.start();
    }

    public void playFailRetryable() {
        startShakeInternal(false);
    }

    public void playShakeThenDismiss() {
        startShakeInternal(true);
    }

    public void dismissSmooth() {
        cancelAllAnimators();
        if (mode == VisualMode.HIDDEN && cardAlpha <= 0.01f) {
            notifyDismissFinished();
            return;
        }
        mode = VisualMode.DISMISSING;
        startShrinkOut(false);
    }

    /** 绘制一帧精选静态构图预览（0 Animator，待机 0% GPU）。 */
    public void showStaticIdleForPreview() {
        cancelAllAnimators();
        mode = VisualMode.DETECTING;
        activeAccentColor = primaryColor;
        expandScaleX = 1f;
        expandScaleY = 1f;
        cardAlpha = 1f;
        contentAlpha = 1f;
        scanAngleDeg = 52f;
        pulsePhase = 1.05f;
        shakeOffsetPx = 0f;
        resultProgress = 0f;
        morphProgress = 0f;
        colorMix = 0f;
        helpText = null;
        helpAlpha = 0f;
        invalidate();
    }

    public void destroy() {
        cancelAllAnimators();
        callback = null;
        mode = VisualMode.HIDDEN;
        cardAlpha = 0f;
        expandScaleX = 0f;
        expandScaleY = 0f;
    }

    private void startScanLoop() {
        if (scanLoopAnimator != null) {
            scanLoopAnimator.cancel();
        }
        scanLoopAnimator = ValueAnimator.ofFloat(0f, 360f);
        scanLoopAnimator.setDuration(1500L);
        scanLoopAnimator.setRepeatCount(ValueAnimator.INFINITE);
        scanLoopAnimator.setInterpolator(new LinearInterpolator());
        scanLoopAnimator.addUpdateListener(anim -> {
            scanAngleDeg = (Float) anim.getAnimatedValue();
            pulsePhase = (scanAngleDeg / 360f) * (float) (Math.PI * 2.0);
            invalidate();
        });
        scanLoopAnimator.start();
    }

    private void startShakeInternal(boolean dismissAfterShake) {
        cancelAllAnimators();
        mode = dismissAfterShake ? VisualMode.SHAKE_DISMISSING : VisualMode.FAIL_RETRYABLE;
        activeAccentColor = failColor;
        expandScaleX = 1f;
        expandScaleY = 1f;
        cardAlpha = 1f;
        contentAlpha = 1f;
        resultProgress = 1f;
        morphProgress = 0f;
        colorMix = 1f;
        helpText = null;
        helpAlpha = 0f;

        shakeAnimator = ValueAnimator.ofFloat(0f, 1f);
        shakeAnimator.setDuration(AuthConstants.SHAKE_DURATION_MS);
        shakeAnimator.setInterpolator(new LinearInterpolator());
        shakeAnimator.addUpdateListener(anim -> {
            float t = (Float) anim.getAnimatedValue();
            morphProgress = Math.min(1f, t * 2.5f);
            shakeOffsetPx = shakeEnabled
                    ? AuthConstants.computeShakeOffset(t, shakeAmplitudePx)
                    : 0f;
            invalidate();
        });
        shakeAnimator.addListener(new AnimatorListenerAdapter() {
            private boolean cancelled = false;

            @Override
            public void onAnimationCancel(Animator animation) {
                cancelled = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                shakeOffsetPx = 0f;
                morphProgress = 1f;
                invalidate();
                if (!cancelled && dismissAfterShake) {
                    startShrinkOut(false);
                }
            }
        });
        shakeAnimator.start();
    }

    private void startShrinkOut(boolean isSuccessOutro) {
        final float startScaleX = expandScaleX <= 0.1f ? 1f : expandScaleX;
        final float startScaleY = expandScaleY <= 0.1f ? 1f : expandScaleY;
        final float startAlpha = cardAlpha <= 0.05f ? 1f : cardAlpha;

        dismissAnimator = ValueAnimator.ofFloat(0f, 1f);
        dismissAnimator.setDuration(AuthConstants.DISMISS_CONTENT_MS);
        dismissAnimator.setInterpolator(new DecelerateInterpolator(1.6f));
        dismissAnimator.addUpdateListener(anim -> {
            float t = (Float) anim.getAnimatedValue();
            expandScaleX = startScaleX * (1f - 0.54f * t);
            expandScaleY = startScaleY * (1f - 0.60f * t);
            cardAlpha = startAlpha * (1f - t);
            contentAlpha = Math.max(0f, 1f - t * 1.6f);
            invalidate();
        });
        dismissAnimator.addListener(new AnimatorListenerAdapter() {
            private boolean cancelled = false;

            @Override
            public void onAnimationCancel(Animator animation) {
                cancelled = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (cancelled) return;
                if (!previewMode) {
                    mode = VisualMode.HIDDEN;
                }
                cardAlpha = 0f;
                contentAlpha = 0f;
                expandScaleX = 0.45f;
                expandScaleY = 0.45f;
                invalidate();
                if (isSuccessOutro) {
                    notifySuccessFinished();
                } else {
                    notifyDismissFinished();
                }
            }
        });
        dismissAnimator.start();
    }

    private void notifySuccessFinished() {
        Callback cb = callback;
        if (cb != null) cb.onSuccessAnimationFinished();
    }

    private void notifyDismissFinished() {
        Callback cb = callback;
        if (cb != null) cb.onDismissAnimationFinished();
    }

    private void cancelTransitionAnimators() {
        if (pendingHoldRunnable != null) {
            mainHandler.removeCallbacks(pendingHoldRunnable);
            pendingHoldRunnable = null;
        }
        mainHandler.removeCallbacks(clearHelpTask);
        if (resultAnimator != null) {
            resultAnimator.cancel();
            resultAnimator = null;
        }
        if (shakeAnimator != null) {
            shakeAnimator.cancel();
            shakeAnimator = null;
        }
        if (dismissAnimator != null) {
            dismissAnimator.cancel();
            dismissAnimator = null;
        }
    }

    private void cancelAllAnimators() {
        cancelTransitionAnimators();
        if (expandAnimator != null) {
            expandAnimator.cancel();
            expandAnimator = null;
        }
        if (scanLoopAnimator != null) {
            scanLoopAnimator.cancel();
            scanLoopAnimator = null;
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelAllAnimators();
        super.onDetachedFromWindow();
    }

    private void ensureShaders() {
        if (!shadersDirty) return;
        shadersDirty = false;

        ringSweepShader = new SweepGradient(
                0f, 0f,
                new int[]{
                        withAlpha(primaryColor, 0x16),
                        primaryColor,
                        0xFFFFFFFF,
                        secondaryColor,
                        withAlpha(primaryColor, 0x16)
                },
                new float[]{0f, 0.24f, 0.42f, 0.68f, 1f}
        );

        radarFanShader = new SweepGradient(
                0f, 0f,
                new int[]{
                        withAlpha(primaryColor, 0x00),
                        withAlpha(primaryColor, 0x00),
                        withAlpha(primaryColor, 0x18),
                        withAlpha(primaryColor, 0x62)
                },
                new float[]{0f, 0.78f, 0.90f, 1f}
        );

        borderSheenShader = new LinearGradient(
                0f, -cardHeightPx * 0.5f,
                0f, cardHeightPx * 0.5f,
                new int[]{0x52FFFFFF, withAlpha(primaryColor, 0x42), 0x18FFFFFF},
                new float[]{0f, 0.46f, 1f},
                Shader.TileMode.CLAMP
        );

        scanBeamShader = new LinearGradient(
                0f, -14f * density,
                0f, 14f * density,
                new int[]{
                        withAlpha(primaryColor, 0x00),
                        withAlpha(primaryColor, 0x40),
                        withAlpha(0xFFFFFFFF, 0xBE),
                        withAlpha(secondaryColor, 0x2A),
                        withAlpha(secondaryColor, 0x00)
                },
                new float[]{0f, 0.35f, 0.50f, 0.68f, 1f},
                Shader.TileMode.CLAMP
        );

        horizBeamShader = new LinearGradient(
                -18f * density, 0f,
                18f * density, 0f,
                new int[]{
                        withAlpha(primaryColor, 0x00),
                        withAlpha(primaryColor, 0x48),
                        withAlpha(0xFFFFFFFF, 0xCC),
                        withAlpha(secondaryColor, 0x38),
                        withAlpha(secondaryColor, 0x00)
                },
                new float[]{0f, 0.32f, 0.50f, 0.70f, 1f},
                Shader.TileMode.CLAMP
        );

        float blobR = Math.max(cardWidthPx, cardHeightPx) * 0.52f;
        blobPrimaryShader = new RadialGradient(0f, 0f, blobR,
                withAlpha(primaryColor, 0x66), withAlpha(primaryColor, 0x00), Shader.TileMode.CLAMP);
        blobSecondaryShader = new RadialGradient(0f, 0f, blobR,
                withAlpha(secondaryColor, 0x58), withAlpha(secondaryColor, 0x00), Shader.TileMode.CLAMP);
        blobGlowShader = new RadialGradient(0f, 0f, blobR * 0.85f,
                withAlpha(glowColor, 0x48), withAlpha(glowColor, 0x00), Shader.TileMode.CLAMP);
        blobSuccessShader = new RadialGradient(0f, 0f, blobR * 0.95f,
                withAlpha(successColor, 0x70), withAlpha(successColor, 0x00), Shader.TileMode.CLAMP);
        blobFailShader = new RadialGradient(0f, 0f, blobR * 0.95f,
                withAlpha(failColor, 0x6C), withAlpha(failColor, 0x00), Shader.TileMode.CLAMP);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (cardAlpha <= 0.005f || mode == VisualMode.HIDDEN) {
            return;
        }
        ensureShaders();

        float cx = getWidth() * 0.5f + shakeOffsetPx;
        float cy = getHeight() * 0.5f;

        canvas.save();
        canvas.scale(expandScaleX, expandScaleY, cx, cy);

        float left = cx - cardWidthPx * 0.5f;
        float top = cy - cardHeightPx * 0.5f;
        float right = cx + cardWidthPx * 0.5f;
        float bottom = cy + cardHeightPx * 0.5f;
        cardRect.set(left, top, right, bottom);

        // 1. 构建当前版式专属外轮廓 Path（圆角矩形 / 全药丸 / 正圆 / 八边形斜切）
        buildCardShapePath(cardClipPath, cardRect, cardCornerPx, theme.shapeKind);

        int bgAlpha = clamp255(Math.round(cardAlpha * 255f));
        cardBgPaint.setAlpha(bgAlpha);
        canvas.drawPath(cardClipPath, cardBgPaint);

        // 2. 卡片裁剪内部底纹氛围（绝不溢出外框）
        VisualMode em = resolveEffectiveVisualMode();
        if (theme == OverlayTheme.LIQUID_AURORA) {
            canvas.save();
            canvas.clipPath(cardClipPath);
            drawLiquidNebulaBackdrop(canvas, cx, cy, em);
            canvas.restore();
        } else if (theme == OverlayTheme.SOLAR_CORONA
                || theme == OverlayTheme.MORPH_BLOBS
                || theme == OverlayTheme.GRAVITY_GALAXY) {
            canvas.save();
            canvas.clipPath(cardClipPath);
            drawSoftCenterGlowBackdrop(canvas, cx, cy, em);
            canvas.restore();
        }

        // 3. 卡片镜面边框（或机甲双色护角）
        drawCardBorder(canvas, cx, cy, bgAlpha);

        // 4. 分发到 20 套差异化版式渲染管线
        if (contentAlpha > 0.01f) {
            switch (theme) {
                // —— 经典方卡新增 10 套 ——
                case IRIS_APERTURE:
                    drawClassicIrisAperture(canvas, cx, cy, em);
                    break;
                case SOLAR_CORONA:
                    drawClassicSolarCorona(canvas, cx, cy, em);
                    break;
                case QUANTUM_CUBE:
                    drawClassicQuantumCube(canvas, cx, cy, em);
                    break;
                case DNA_HELIX:
                    drawClassicDnaHelix(canvas, cx, cy, em);
                    break;
                case MORPH_BLOBS:
                    drawClassicMorphBlobs(canvas, cx, cy, em);
                    break;
                case ORIGAMI_BLOOM:
                    drawClassicOrigamiBloom(canvas, cx, cy, em);
                    break;
                case HEARTBEAT_ECG:
                    drawClassicHeartbeatEcg(canvas, cx, cy, em);
                    break;
                case WARP_PORTAL:
                    drawClassicWarpPortal(canvas, cx, cy, em);
                    break;
                case CYBER_RETICLE:
                    drawClassicCyberReticle(canvas, cx, cy, em);
                    break;
                case GRAVITY_GALAXY:
                    drawClassicGravityGalaxy(canvas, cx, cy, em);
                    break;
                // —— 多元异形 9 套 ——
                case PILL_CAPSULE:
                    drawLayoutPillCapsule(canvas, cx, cy, em);
                    break;
                case SPLIT_BANNER:
                    drawLayoutSplitBanner(canvas, cx, cy, em);
                    break;
                case ORB_BADGE:
                    drawLayoutOrbBadge(canvas, cx, cy, em);
                    break;
                case MESH_SCAN:
                    drawLayoutMeshScan(canvas, cx, cy, em);
                    break;
                case MINIMAL_CARD:
                    drawLayoutMinimalCard(canvas, cx, cy, em);
                    break;
                case WAVE_BARS:
                    drawLayoutWaveBars(canvas, cx, cy, em);
                    break;
                case ORBIT_RADAR:
                    drawLayoutOrbitRadar(canvas, cx, cy, em);
                    break;
                case LIQUID_AURORA:
                    drawLayoutLiquidAurora(canvas, cx, cy, em);
                    break;
                case MECH_HUD:
                    drawLayoutMechHud(canvas, cx, cy, em);
                    break;
                // —— 经典方卡默认 ——
                case OCEAN_PRISM:
                default:
                    drawLayoutOceanPrism(canvas, cx, cy, em);
                    break;
            }
        }

        canvas.restore();
    }

    private void buildCardShapePath(Path dst, RectF r, float corner, OverlayTheme.ShapeKind kind) {
        dst.reset();
        if (kind == OverlayTheme.ShapeKind.CHAMFERED_HUD) {
            float c = Math.min(corner, Math.min(r.width(), r.height()) * 0.34f);
            dst.moveTo(r.left + c, r.top);
            dst.lineTo(r.right - c, r.top);
            dst.lineTo(r.right, r.top + c);
            dst.lineTo(r.right, r.bottom - c);
            dst.lineTo(r.right - c, r.bottom);
            dst.lineTo(r.left + c, r.bottom);
            dst.lineTo(r.left, r.bottom - c);
            dst.lineTo(r.left, r.top + c);
            dst.close();
        } else {
            float rad = (kind == OverlayTheme.ShapeKind.CIRCLE || kind == OverlayTheme.ShapeKind.FULL_PILL)
                    ? Math.min(r.width(), r.height()) * 0.5f
                    : corner;
            dst.addRoundRect(r, rad, rad, Path.Direction.CW);
        }
    }

    private void drawCardBorder(Canvas canvas, float cx, float cy, int bgAlpha) {
        shaderMatrix.reset();
        shaderMatrix.setTranslate(cx, cy);
        borderSheenShader.setLocalMatrix(shaderMatrix);
        cardBorderPaint.setStrokeWidth((theme == OverlayTheme.MECH_HUD ? 1.35f : 1.1f) * density);
        if (colorMix > 0.02f) {
            cardBorderPaint.setShader(null);
            int borderColor = blendColor(withAlpha(primaryColor, 0x42),
                    withAlpha(activeAccentColor, 0x90), colorMix);
            cardBorderPaint.setColor(withAlpha(borderColor,
                    clamp255(Math.round(Color.alpha(borderColor) * cardAlpha))));
        } else {
            cardBorderPaint.setShader(borderSheenShader);
            cardBorderPaint.setAlpha(bgAlpha);
        }
        canvas.drawPath(cardClipPath, cardBorderPaint);
        cardBorderPaint.setShader(null);

        // 机甲版式额外叠加四角加粗斜切护角高光
        if (theme == OverlayTheme.MECH_HUD) {
            float c = Math.min(cardCornerPx, Math.min(cardRect.width(), cardRect.height()) * 0.34f);
            float arm = 10f * density;
            int accent = (mode == VisualMode.SUCCESS) ? successColor
                    : ((mode == VisualMode.FAIL_RETRYABLE || mode == VisualMode.SHAKE_DISMISSING)
                    ? failColor : primaryColor);
            bracketPaint.setStrokeWidth(2.2f * density);
            bracketPaint.setColor(withAlpha(accent, bgAlpha));
            tempPath.reset();
            tempPath.moveTo(cardRect.left, cardRect.top + c + arm * 0.6f);
            tempPath.lineTo(cardRect.left, cardRect.top + c);
            tempPath.lineTo(cardRect.left + c, cardRect.top);
            tempPath.lineTo(cardRect.left + c + arm, cardRect.top);
            tempPath.moveTo(cardRect.right, cardRect.bottom - c - arm * 0.6f);
            tempPath.lineTo(cardRect.right, cardRect.bottom - c);
            tempPath.lineTo(cardRect.right - c, cardRect.bottom);
            tempPath.lineTo(cardRect.right - c - arm, cardRect.bottom);
            canvas.drawPath(tempPath, bracketPaint);
        }
    }

    private void drawSoftCenterGlowBackdrop(Canvas canvas, float cx, float cy, VisualMode em) {
        if (!particlesEnabled && em == VisualMode.DETECTING) return;
        int alpha = clamp255(Math.round(cardAlpha * 175f));
        shaderMatrix.reset();
        shaderMatrix.setTranslate(cx, cy);
        if (em == VisualMode.SUCCESS) {
            blobSuccessShader.setLocalMatrix(shaderMatrix);
            blobPaint.setShader(blobSuccessShader);
        } else if (em == VisualMode.FAIL_RETRYABLE || em == VisualMode.SHAKE_DISMISSING) {
            blobFailShader.setLocalMatrix(shaderMatrix);
            blobPaint.setShader(blobFailShader);
        } else {
            blobPrimaryShader.setLocalMatrix(shaderMatrix);
            blobPaint.setShader(blobPrimaryShader);
        }
        blobPaint.setAlpha(alpha);
        canvas.drawRect(cardRect, blobPaint);
        blobPaint.setShader(null);
    }

    private VisualMode resolveEffectiveVisualMode() {
        if (mode != VisualMode.DISMISSING) return mode;
        if (activeAccentColor == successColor) return VisualMode.SUCCESS;
        if (activeAccentColor == failColor) return VisualMode.FAIL_RETRYABLE;
        return VisualMode.DETECTING;
    }

    // ═══════════════════════ 经典方卡 #1：星海棱镜 ═══════════════════════

    private void drawLayoutOceanPrism(Canvas canvas, float cx, float cy, VisualMode em) {
        int alpha = clamp255(Math.round(255f * contentAlpha));
        float iconCy = (helpText != null && helpAlpha > 0.05f) ? cy - 6.5f * density : cy;
        float r = Math.min(cardWidthPx, cardHeightPx) * iconScale * 0.52f;

        if (em == VisualMode.DETECTING) {
            float breath = 1f + 0.036f * (float) Math.sin(pulsePhase);
            float ringR = r * 1.20f * breath;
            ringRect.set(cx - ringR, iconCy - ringR, cx + ringR, iconCy + ringR);

            if (particlesEnabled) {
                glowPaint.setStrokeWidth(5.8f * density);
                glowPaint.setColor(withAlpha(glowColor, clamp255(Math.round(44f * contentAlpha))));
                canvas.drawOval(ringRect, glowPaint);
            }
            drawSweepRing(canvas, cx, iconCy, ringRect, scanAngleDeg, 2.6f * density, alpha);

            float innerR = r * 1.04f;
            innerRingRect.set(cx - innerR, iconCy - innerR, cx + innerR, iconCy + innerR);
            innerRingPaint.setStrokeWidth(1.4f * density);
            innerRingPaint.setColor(withAlpha(secondaryColor, clamp255(Math.round(165f * contentAlpha))));
            canvas.drawArc(innerRingRect, -scanAngleDeg * 1.3f, 88f, false, innerRingPaint);
            canvas.drawArc(innerRingRect, -scanAngleDeg * 1.3f + 180f, 88f, false, innerRingPaint);

            if (particlesEnabled) {
                for (int i = 0; i < 8; i++) {
                    double rad = Math.toRadians(scanAngleDeg * 0.65f + i * 45.0);
                    float orbitShift = (i % 2 == 0) ? 4.4f : 6.6f;
                    float orbit = ringR + (orbitShift + 1.6f * (float) Math.sin(pulsePhase + i * 0.9f)) * density;
                    float px = cx + (float) Math.cos(rad) * orbit;
                    float py = iconCy + (float) Math.sin(rad) * orbit;
                    float pAlpha = (0.28f + 0.52f * (0.5f + 0.5f * (float) Math.sin(pulsePhase * 1.2f + i * 1.1f)))
                            * contentAlpha;
                    particlePaint.setColor(withAlpha((i % 2 == 0) ? primaryColor : secondaryColor,
                            clamp255(Math.round(pAlpha * 255f))));
                    canvas.drawCircle(px, py, ((i % 2 == 0) ? 1.5f : 1.15f) * density, particlePaint);
                }
            }
            bracketPaint.setStrokeWidth(2.4f * density);
            bracketPaint.setColor(withAlpha(primaryColor, alpha));
            drawFaceBrackets(canvas, cx, iconCy, r * 0.80f, 0.44f, 0.30f);

            facePaint.setStrokeWidth(2.2f * density);
            facePaint.setColor(withAlpha(0xFFFFFFFF, alpha));
            drawFaceFeatures(canvas, cx, iconCy, r * 0.80f, 0f, 0f, false);
            drawBottomHelpIfPresent(canvas, cx);
        } else if (em == VisualMode.SUCCESS) {
            drawStandardSuccessRingCheck(canvas, cx, iconCy, r, alpha, successColor, true);
        } else {
            drawStandardFailFace(canvas, cx, iconCy, r, alpha);
        }
    }

    // ═══════════════════════ 经典方卡 #2：虹膜光圈（6 叶快门 + 虹膜放射） ═══════════════════════

    private void drawClassicIrisAperture(Canvas canvas, float cx, float cy, VisualMode em) {
        int alpha = clamp255(Math.round(255f * contentAlpha));
        float iconCy = (helpText != null && helpAlpha > 0.05f) ? cy - 6.5f * density : cy;
        float r = Math.min(cardWidthPx, cardHeightPx) * 0.34f;

        if (em == VisualMode.DETECTING) {
            float openFrac = 0.42f + 0.14f * (float) Math.sin(pulsePhase);
            float innerR = r * openFrac;

            // 外光圈护环
            ringRect.set(cx - r, iconCy - r, cx + r, iconCy + r);
            drawSweepRing(canvas, cx, iconCy, ringRect, scanAngleDeg, 2.1f * density, alpha);

            // 18 道精密虹膜放射纹（在内外圈之间流动高亮）
            for (int i = 0; i < 18; i++) {
                float deg = i * 20f + scanAngleDeg * 0.25f;
                double rad = Math.toRadians(deg);
                float cos = (float) Math.cos(rad);
                float sin = (float) Math.sin(rad);
                float hi = 0.5f + 0.5f * (float) Math.sin(pulsePhase * 2f + i * 0.65f);
                int col = blendColor(withAlpha(primaryColor, 0x50), secondaryColor, hi);
                tickPaint.setStrokeWidth(1.1f * density);
                tickPaint.setColor(withAlpha(col, clamp255(Math.round((75f + 135f * hi) * contentAlpha))));
                canvas.drawLine(cx + cos * (innerR + 2f * density), iconCy + sin * (innerR + 2f * density),
                        cx + cos * (r - 2.5f * density), iconCy + sin * (r - 2.5f * density), tickPaint);
            }

            // 6 片切线机械快门叶片（剪裁在光圈圆内）
            canvas.save();
            auxPath.reset();
            auxPath.addCircle(cx, iconCy, r - 1.4f * density, Path.Direction.CW);
            canvas.clipPath(auxPath);
            float rotBase = scanAngleDeg * 0.4f;
            for (int i = 0; i < 6; i++) {
                double a0 = Math.toRadians(rotBase + i * 60.0);
                double a1 = Math.toRadians(rotBase + i * 60.0 + 48.0);
                float ix = cx + (float) Math.cos(a0) * innerR;
                float iy = iconCy + (float) Math.sin(a0) * innerR;
                // 从内圆切点拉向圆外缘形成真实快门刃线
                float ox = cx + (float) Math.cos(a1) * r * 1.06f;
                float oy = iconCy + (float) Math.sin(a1) * r * 1.06f;
                float ox2 = cx + (float) Math.cos(a0 + 0.22) * r * 1.06f;
                float oy2 = iconCy + (float) Math.sin(a0 + 0.22) * r * 1.06f;

                tempPath.reset();
                tempPath.moveTo(ix, iy);
                tempPath.lineTo(ox, oy);
                tempPath.lineTo(ox2, oy2);
                tempPath.close();

                int bladeFill = (i % 2 == 0) ? primaryColor : secondaryColor;
                fillPaint.setColor(withAlpha(bladeFill, clamp255(Math.round(52f * contentAlpha))));
                canvas.drawPath(tempPath, fillPaint);

                innerRingPaint.setStrokeWidth(1.5f * density);
                innerRingPaint.setColor(withAlpha(bladeFill, clamp255(Math.round(225f * contentAlpha))));
                canvas.drawLine(ix, iy, ox, oy, innerRingPaint);
            }
            canvas.restore();

            // 中心高光瞳孔环 + 聚光亮点
            innerRingPaint.setStrokeWidth(1.8f * density);
            innerRingPaint.setColor(withAlpha(0xFFFFFFFF, clamp255(Math.round(215f * contentAlpha))));
            canvas.drawCircle(cx, iconCy, innerR, innerRingPaint);
            if (particlesEnabled) {
                particlePaint.setColor(withAlpha(primaryColor, clamp255(Math.round(160f * contentAlpha))));
                canvas.drawCircle(cx, iconCy, innerR * 0.42f, particlePaint);
            }
            particlePaint.setColor(withAlpha(0xFFFFFFFF, alpha));
            canvas.drawCircle(cx + innerR * 0.26f, iconCy - innerR * 0.24f, 1.8f * density, particlePaint);
            drawBottomHelpIfPresent(canvas, cx);
        } else if (em == VisualMode.SUCCESS) {
            // 光圈叶片顺滑外扩淡出，居中浮现翡翠光环与对勾
            if (morphProgress < 0.9f) {
                float fade = (1f - morphProgress / 0.9f) * contentAlpha;
                float openR = r * (0.48f + 0.46f * morphProgress);
                innerRingPaint.setStrokeWidth(1.6f * density);
                innerRingPaint.setColor(withAlpha(successColor, clamp255(Math.round(180f * fade))));
                for (int i = 0; i < 6; i++) {
                    double a0 = Math.toRadians(i * 60.0 + morphProgress * 35f);
                    double a1 = a0 + 0.78;
                    canvas.drawLine(cx + (float) Math.cos(a0) * openR, iconCy + (float) Math.sin(a0) * openR,
                            cx + (float) Math.cos(a1) * r, iconCy + (float) Math.sin(a1) * r, innerRingPaint);
                }
            }
            drawStandardSuccessRingCheck(canvas, cx, iconCy, r * 0.88f, alpha, successColor, true);
        } else {
            ringPaint.setShader(null);
            ringPaint.setStrokeWidth(2.3f * density);
            ringPaint.setColor(withAlpha(failColor, alpha));
            canvas.drawCircle(cx, iconCy, r, ringPaint);
            float tightR = r * 0.34f;
            innerRingPaint.setStrokeWidth(1.6f * density);
            innerRingPaint.setColor(withAlpha(failColor, clamp255(Math.round(205f * contentAlpha))));
            for (int i = 0; i < 6; i++) {
                double a0 = Math.toRadians(i * 60.0);
                double a1 = a0 + 0.88;
                canvas.drawLine(cx + (float) Math.cos(a0) * tightR, iconCy + (float) Math.sin(a0) * tightR,
                        cx + (float) Math.cos(a1) * r, iconCy + (float) Math.sin(a1) * r, innerRingPaint);
            }
            drawCrossMark(canvas, cx, iconCy, tightR * 0.56f, 2.3f * density, failColor, alpha);
        }
    }

    // ═══════════════════════ 经典方卡 #3：日珥日冕（黑曜日食 + 16 尖芒） ═══════════════════════

    private void drawClassicSolarCorona(Canvas canvas, float cx, float cy, VisualMode em) {
        int alpha = clamp255(Math.round(255f * contentAlpha));
        float iconCy = (helpText != null && helpAlpha > 0.05f) ? cy - 6.5f * density : cy;
        float coreR = Math.min(cardWidthPx, cardHeightPx) * 0.21f;

        if (em == VisualMode.DETECTING) {
            // 16 道双频跃动日珥火焰尖刺
            int rays = 16;
            for (int i = 0; i < rays; i++) {
                double rad = Math.toRadians(scanAngleDeg * 0.35f + i * (360.0 / rays));
                float wave = 0.5f + 0.5f * (float) Math.sin(pulsePhase * 2.0f + i * 1.15f);
                float baseLen = (i % 2 == 0) ? coreR * 0.72f : coreR * 0.44f;
                float spikeR = coreR + baseLen * (0.55f + 0.55f * wave);
                float halfSpread = (i % 2 == 0) ? 0.14f : 0.10f;

                tempPath.reset();
                tempPath.moveTo(cx + (float) Math.cos(rad - halfSpread) * (coreR * 0.96f),
                        iconCy + (float) Math.sin(rad - halfSpread) * (coreR * 0.96f));
                tempPath.lineTo(cx + (float) Math.cos(rad) * spikeR,
                        iconCy + (float) Math.sin(rad) * spikeR);
                tempPath.lineTo(cx + (float) Math.cos(rad + halfSpread) * (coreR * 0.96f),
                        iconCy + (float) Math.sin(rad + halfSpread) * (coreR * 0.96f));
                tempPath.close();

                int rayCol = (i % 2 == 0) ? primaryColor : secondaryColor;
                fillPaint.setColor(withAlpha(rayCol, clamp255(Math.round((135f + 115f * wave) * contentAlpha))));
                canvas.drawPath(tempPath, fillPaint);
            }

            // 逆向双段金辉外环
            float haloR = coreR * 1.48f;
            innerRingRect.set(cx - haloR, iconCy - haloR, cx + haloR, iconCy + haloR);
            innerRingPaint.setStrokeWidth(1.6f * density);
            innerRingPaint.setColor(withAlpha(secondaryColor, clamp255(Math.round(185f * contentAlpha))));
            canvas.drawArc(innerRingRect, -scanAngleDeg * 1.1f, 110f, false, innerRingPaint);
            canvas.drawArc(innerRingRect, -scanAngleDeg * 1.1f + 180f, 110f, false, innerRingPaint);

            // 中央黑曜日食圆盘 + 炽亮边缘光圈
            fillPaint.setColor(withAlpha(0xFF06080F, alpha));
            canvas.drawCircle(cx, iconCy, coreR * 0.98f, fillPaint);
            ringRect.set(cx - coreR, iconCy - coreR, cx + coreR, iconCy + coreR);
            drawSweepRing(canvas, cx, iconCy, ringRect, scanAngleDeg * 1.2f, 2.4f * density, alpha);

            // 4 颗日冕游离星火
            if (particlesEnabled) {
                for (int i = 0; i < 4; i++) {
                    double rad = Math.toRadians(-scanAngleDeg * 0.8f + i * 90.0 + 35.0);
                    float dist = haloR + (3.2f + 2.0f * (float) Math.sin(pulsePhase + i)) * density;
                    particlePaint.setColor(withAlpha(i % 2 == 0 ? secondaryColor : 0xFFFFFFFF,
                            clamp255(Math.round(210f * contentAlpha))));
                    canvas.drawCircle(cx + (float) Math.cos(rad) * dist,
                            iconCy + (float) Math.sin(rad) * dist, 1.6f * density, particlePaint);
                }
            }
            drawBottomHelpIfPresent(canvas, cx);
        } else if (em == VisualMode.SUCCESS) {
            drawStandardSuccessRingCheck(canvas, cx, iconCy, coreR * 1.25f, alpha, successColor, true);
        } else {
            fillPaint.setColor(withAlpha(0xFF0A0608, alpha));
            canvas.drawCircle(cx, iconCy, coreR, fillPaint);
            ringRect.set(cx - coreR * 1.15f, iconCy - coreR * 1.15f, cx + coreR * 1.15f, iconCy + coreR * 1.15f);
            ringPaint.setShader(null);
            ringPaint.setStrokeWidth(2.6f * density);
            ringPaint.setColor(withAlpha(failColor, alpha));
            canvas.drawArc(ringRect, -160f, 130f, false, ringPaint);
            canvas.drawArc(ringRect, 20f, 130f, false, ringPaint);
            drawCrossMark(canvas, cx, iconCy, coreR * 0.45f, 2.5f * density, failColor, alpha);
        }
    }

    // ═══════════════════════ 经典方卡 #4：量子晶格（真 3D 旋转双层立方体） ═══════════════════════

    private void drawClassicQuantumCube(Canvas canvas, float cx, float cy, VisualMode em) {
        int alpha = clamp255(Math.round(255f * contentAlpha));
        float iconCy = (helpText != null && helpAlpha > 0.05f) ? cy - 6.5f * density : cy;
        float scale = Math.min(cardWidthPx, cardHeightPx) * 0.25f;

        if (em == VisualMode.DETECTING) {
            double ry = Math.toRadians(scanAngleDeg);
            double rx = 0.54 + 0.20 * Math.sin(pulsePhase);
            projectCube(cx, iconCy, scale, rx, ry, cubeProjX, cubeProjY, cubeProjZ);

            // 绘制反向旋转的内核半尺寸晶核
            projectCube(cx, iconCy, scale * 0.48f, -rx * 0.85, -ry * 1.35, innerCubeX, innerCubeY, null);
            innerRingPaint.setStrokeWidth(1.3f * density);
            innerRingPaint.setColor(withAlpha(secondaryColor, clamp255(Math.round(185f * contentAlpha))));
            for (int e = 0; e < CUBE_EDGES.length; e += 2) {
                int a = CUBE_EDGES[e];
                int b = CUBE_EDGES[e + 1];
                canvas.drawLine(innerCubeX[a], innerCubeY[a], innerCubeX[b], innerCubeY[b], innerRingPaint);
            }

            // 绘制外层 12 条 3D 棱（按 Z 深度调节透明度与高亮，立体感极强）
            for (int e = 0; e < CUBE_EDGES.length; e += 2) {
                int a = CUBE_EDGES[e];
                int b = CUBE_EDGES[e + 1];
                float depth = clamp01(((cubeProjZ[a] + cubeProjZ[b]) * 0.5f + 1.5f) / 3.0f);
                int edgeCol = blendColor(primaryColor, 0xFFFFFFFF, depth * 0.45f);
                ringPaint.setShader(null);
                ringPaint.setStrokeWidth((1.35f + 1.05f * depth) * density);
                ringPaint.setColor(withAlpha(edgeCol,
                        clamp255(Math.round((85f + 170f * depth) * contentAlpha))));
                canvas.drawLine(cubeProjX[a], cubeProjY[a], cubeProjX[b], cubeProjY[b], ringPaint);
            }

            // 8 个顶点星光能量节点
            if (particlesEnabled) {
                for (int i = 0; i < 8; i++) {
                    float depth = clamp01((cubeProjZ[i] + 1.5f) / 3.0f);
                    int dotCol = (i % 2 == 0) ? 0xFFFFFFFF : secondaryColor;
                    particlePaint.setColor(withAlpha(dotCol,
                            clamp255(Math.round((120f + 135f * depth) * contentAlpha))));
                    canvas.drawCircle(cubeProjX[i], cubeProjY[i], (1.5f + 1.1f * depth) * density, particlePaint);
                }
            }
            drawBottomHelpIfPresent(canvas, cx);
        } else if (em == VisualMode.SUCCESS) {
            float hexR = scale * 1.18f;
            if (particlesEnabled && resultProgress < 0.95f) {
                float ripR = hexR * (1.0f + 0.35f * resultProgress);
                drawHexagon(canvas, cx, iconCy, ripR, 1.4f * density, successColor,
                        clamp255(Math.round((1f - resultProgress) * 140f * contentAlpha)));
            }
            fillPaint.setColor(withAlpha(successColor, clamp255(Math.round(34f * contentAlpha * colorMix))));
            buildHexagonPath(tempPath, cx, iconCy, hexR);
            canvas.drawPath(tempPath, fillPaint);
            drawHexagon(canvas, cx, iconCy, hexR, 2.5f * density, successColor, alpha);
            drawCheckmark(canvas, cx, iconCy, hexR * 0.85f, 3.1f * density, successColor, alpha, resultProgress);
        } else {
            projectCube(cx, iconCy, scale, 0.55, 0.65, cubeProjX, cubeProjY, cubeProjZ);
            ringPaint.setShader(null);
            ringPaint.setStrokeWidth(1.9f * density);
            ringPaint.setColor(withAlpha(failColor, clamp255(Math.round(210f * contentAlpha))));
            for (int e = 0; e < CUBE_EDGES.length; e += 2) {
                int a = CUBE_EDGES[e];
                int b = CUBE_EDGES[e + 1];
                canvas.drawLine(cubeProjX[a], cubeProjY[a], cubeProjX[b], cubeProjY[b], ringPaint);
            }
            drawCrossMark(canvas, cx, iconCy, scale * 0.42f, 2.5f * density, failColor, alpha);
        }
    }

    private void projectCube(float cx, float cy, float scale, double rx, double ry,
                             float[] outX, float[] outY, float[] outZ) {
        float cosY = (float) Math.cos(ry);
        float sinY = (float) Math.sin(ry);
        float cosX = (float) Math.cos(rx);
        float sinX = (float) Math.sin(rx);
        for (int i = 0; i < 8; i++) {
            float x = CUBE_VX[i];
            float y = CUBE_VY[i];
            float z = CUBE_VZ[i];
            float x1 = x * cosY - z * sinY;
            float z1 = x * sinY + z * cosY;
            float y2 = y * cosX - z1 * sinX;
            float z2 = y * sinX + z1 * cosX;
            float persp = 3.4f / (3.4f - z2);
            outX[i] = cx + x1 * scale * persp;
            outY[i] = cy + y2 * scale * persp;
            if (outZ != null) outZ[i] = z2;
        }
    }

    // ═══════════════════════ 经典方卡 #5：双螺旋链（3D 基因螺旋 + 碱基桥） ═══════════════════════

    private void drawClassicDnaHelix(Canvas canvas, float cx, float cy, VisualMode em) {
        int alpha = clamp255(Math.round(255f * contentAlpha));
        float iconCy = (helpText != null && helpAlpha > 0.05f) ? cy - 6.5f * density : cy;
        float spanW = cardWidthPx * 0.68f;
        float ampY = cardHeightPx * 0.22f;
        float leftX = cx - spanW * 0.5f;

        if (em == VisualMode.DETECTING) {
            // 7 对垂直碱基连接桥（按 3D 深度分层）
            int rungs = 7;
            for (int i = 0; i < rungs; i++) {
                float u = (i + 0.5f) / rungs;
                float x = leftX + u * spanW;
                float ph = u * (float) (Math.PI * 2.2) - pulsePhase;
                float yA = iconCy + (float) Math.sin(ph) * ampY;
                float yB = iconCy - (float) Math.sin(ph) * ampY;
                float depthA = 0.5f + 0.5f * (float) Math.cos(ph); // 0..1

                // 碱基连杆
                innerRingPaint.setStrokeWidth(1.5f * density);
                int bridgeCol = blendColor(primaryColor, secondaryColor, u);
                innerRingPaint.setColor(withAlpha(bridgeCol, clamp255(Math.round(135f * contentAlpha))));
                canvas.drawLine(x, yA, x, yB, innerRingPaint);

                // 链 A / 链 B 核苷酸圆球（近大远小）
                float rA = (2.0f + 1.6f * depthA) * density;
                float rB = (2.0f + 1.6f * (1f - depthA)) * density;
                particlePaint.setColor(withAlpha(primaryColor,
                        clamp255(Math.round((115f + 140f * depthA) * contentAlpha))));
                canvas.drawCircle(x, yA, rA, particlePaint);

                particlePaint.setColor(withAlpha(secondaryColor,
                        clamp255(Math.round((115f + 140f * (1f - depthA)) * contentAlpha))));
                canvas.drawCircle(x, yB, rB, particlePaint);
            }

            // 两条平滑正弦骨干曲线
            tempPath.reset();
            auxPath.reset();
            int steps = 28;
            for (int i = 0; i <= steps; i++) {
                float u = (float) i / steps;
                float x = leftX + u * spanW;
                float ph = u * (float) (Math.PI * 2.2) - pulsePhase;
                float s = (float) Math.sin(ph) * ampY;
                if (i == 0) {
                    tempPath.moveTo(x, iconCy + s);
                    auxPath.moveTo(x, iconCy - s);
                } else {
                    tempPath.lineTo(x, iconCy + s);
                    auxPath.lineTo(x, iconCy - s);
                }
            }
            ringPaint.setShader(null);
            ringPaint.setStrokeWidth(2.2f * density);
            ringPaint.setColor(withAlpha(primaryColor, alpha));
            canvas.drawPath(tempPath, ringPaint);
            ringPaint.setColor(withAlpha(secondaryColor, clamp255(Math.round(230f * contentAlpha))));
            canvas.drawPath(auxPath, ringPaint);
            drawBottomHelpIfPresent(canvas, cx);
        } else if (em == VisualMode.SUCCESS) {
            drawStandardSuccessRingCheck(canvas, cx, iconCy, Math.min(cardWidthPx, cardHeightPx) * 0.28f,
                    alpha, successColor, true);
        } else {
            // 故障断链红闪
            float halfW = spanW * 0.44f;
            ringPaint.setShader(null);
            ringPaint.setStrokeWidth(2.3f * density);
            ringPaint.setColor(withAlpha(failColor, alpha));
            canvas.drawLine(cx - halfW, iconCy - 7f * density, cx - 8f * density, iconCy + 7f * density, ringPaint);
            canvas.drawLine(cx + 8f * density, iconCy - 7f * density, cx + halfW, iconCy + 7f * density, ringPaint);
            drawCrossMark(canvas, cx, iconCy, 9f * density, 2.5f * density, failColor, alpha);
        }
    }

    // ═══════════════════════ 经典方卡 #6：流体液滴（活力有机熔球公转） ═══════════════════════

    private void drawClassicMorphBlobs(Canvas canvas, float cx, float cy, VisualMode em) {
        int alpha = clamp255(Math.round(255f * contentAlpha));
        float iconCy = (helpText != null && helpAlpha > 0.05f) ? cy - 6.5f * density : cy;
        float baseR = Math.min(cardWidthPx, cardHeightPx) * 0.27f;

        if (em == VisualMode.DETECTING) {
            // 外圈轻盈扩散波纹
            if (particlesEnabled) {
                float wT = (scanAngleDeg / 360f);
                float wr = baseR * (0.95f + 0.72f * wT);
                innerRingPaint.setStrokeWidth(1.5f * density);
                innerRingPaint.setColor(withAlpha(glowColor,
                        clamp255(Math.round((1f - wT) * 145f * contentAlpha))));
                canvas.drawCircle(cx, iconCy, wr, innerRingPaint);
            }

            // 4 颗有机活力液滴绕核公转吞吐
            for (int i = 0; i < 4; i++) {
                double ang = Math.toRadians(scanAngleDeg + i * 90.0);
                float radialWave = 0.72f + 0.36f * (float) Math.sin(pulsePhase * 2f + i * 1.57f);
                float orbit = baseR * 0.86f * radialWave;
                float bx = cx + (float) Math.cos(ang) * orbit;
                float by = iconCy + (float) Math.sin(ang) * orbit;
                float dropR = baseR * (0.38f + 0.10f * (float) Math.cos(pulsePhase * 2f + i));
                int col = (i % 2 == 0) ? primaryColor : secondaryColor;

                // 液态胶连桥线
                ringPaint.setShader(null);
                ringPaint.setStrokeWidth(dropR * 0.72f);
                ringPaint.setColor(withAlpha(col, clamp255(Math.round(135f * contentAlpha))));
                canvas.drawLine(cx, iconCy, bx, by, ringPaint);

                // 外发光圈 + 饱满液滴体 + 镜面高光点
                fillPaint.setColor(withAlpha(col, clamp255(Math.round(235f * contentAlpha))));
                canvas.drawCircle(bx, by, dropR, fillPaint);
                particlePaint.setColor(withAlpha(0xFFFFFFFF, clamp255(Math.round(170f * contentAlpha))));
                canvas.drawCircle(bx - dropR * 0.28f, by - dropR * 0.28f, dropR * 0.24f, particlePaint);
            }

            // 中心呼吸主珠核
            float coreR = baseR * (0.48f + 0.08f * (float) Math.sin(pulsePhase * 2f));
            fillPaint.setColor(withAlpha(blendColor(primaryColor, 0xFFFFFFFF, 0.28f), alpha));
            canvas.drawCircle(cx, iconCy, coreR, fillPaint);
            particlePaint.setColor(withAlpha(0xFFFFFFFF, clamp255(Math.round(215f * contentAlpha))));
            canvas.drawCircle(cx - coreR * 0.28f, iconCy - coreR * 0.28f, coreR * 0.24f, particlePaint);
            drawBottomHelpIfPresent(canvas, cx);
        } else if (em == VisualMode.SUCCESS) {
            // 4 颗液滴顺滑向心汇聚融合成饱满翠绿圆珠 + 内部纯白清脆对勾
            if (morphProgress < 0.9f) {
                float pull = 1f - morphProgress / 0.9f;
                for (int i = 0; i < 4; i++) {
                    double ang = Math.toRadians(scanAngleDeg + i * 90.0 + morphProgress * 60f);
                    float orbit = baseR * 0.85f * pull;
                    fillPaint.setColor(withAlpha(successColor, clamp255(Math.round(190f * pull * contentAlpha))));
                    canvas.drawCircle(cx + (float) Math.cos(ang) * orbit,
                            iconCy + (float) Math.sin(ang) * orbit, baseR * 0.34f * pull, fillPaint);
                }
            }
            float pearlR = baseR * (0.98f + 0.12f * (float) Math.sin(resultProgress * Math.PI));
            if (particlesEnabled) {
                glowPaint.setStrokeWidth(6.0f * density);
                glowPaint.setColor(withAlpha(successColor, clamp255(Math.round(75f * contentAlpha))));
                canvas.drawCircle(cx, iconCy, pearlR, glowPaint);
            }
            fillPaint.setColor(withAlpha(successColor, alpha));
            canvas.drawCircle(cx, iconCy, pearlR, fillPaint);
            drawCheckmark(canvas, cx, iconCy, pearlR * 0.88f, 3.2f * density, 0xFFFFFFFF, alpha, resultProgress);
        } else {
            for (int i = 0; i < 4; i++) {
                double ang = Math.toRadians(45.0 + i * 90.0);
                float orbit = baseR * 0.95f;
                fillPaint.setColor(withAlpha(failColor, clamp255(Math.round(150f * contentAlpha))));
                canvas.drawCircle(cx + (float) Math.cos(ang) * orbit,
                        iconCy + (float) Math.sin(ang) * orbit, baseR * 0.26f, fillPaint);
            }
            drawCrossMark(canvas, cx, iconCy, baseR * 0.45f, 2.7f * density, failColor, alpha);
        }
    }

    // ═══════════════════════ 经典方卡 #7：折纸风车（6 瓣万花筒花瓣绽放） ═══════════════════════

    private void drawClassicOrigamiBloom(Canvas canvas, float cx, float cy, VisualMode em) {
        int alpha = clamp255(Math.round(255f * contentAlpha));
        float iconCy = (helpText != null && helpAlpha > 0.05f) ? cy - 6.5f * density : cy;
        float petalLen = Math.min(cardWidthPx, cardHeightPx) * 0.35f;

        if (em == VisualMode.DETECTING) {
            float bloom = 0.86f + 0.14f * (float) Math.sin(pulsePhase);
            float baseRot = scanAngleDeg * 0.5f;

            for (int i = 0; i < 6; i++) {
                float deg = baseRot + i * 60f;
                int petalCol = (i % 2 == 0) ? primaryColor : secondaryColor;

                canvas.save();
                canvas.rotate(deg, cx, iconCy);
                float tipY = iconCy - petalLen * bloom;
                float midY = iconCy - petalLen * bloom * 0.48f;
                float halfW = petalLen * 0.24f;

                tempPath.reset();
                tempPath.moveTo(cx, iconCy - 3.5f * density);
                tempPath.lineTo(cx + halfW, midY);
                tempPath.lineTo(cx, tipY);
                tempPath.lineTo(cx - halfW, midY);
                tempPath.close();

                // 半透明柔光填充 + 精致亮边 + 折痕脊线
                fillPaint.setColor(withAlpha(petalCol, clamp255(Math.round(78f * contentAlpha))));
                canvas.drawPath(tempPath, fillPaint);

                innerRingPaint.setStrokeWidth(1.45f * density);
                innerRingPaint.setColor(withAlpha(petalCol, clamp255(Math.round(225f * contentAlpha))));
                canvas.drawPath(tempPath, innerRingPaint);

                innerRingPaint.setStrokeWidth(0.9f * density);
                innerRingPaint.setColor(withAlpha(0xFFFFFFFF, clamp255(Math.round(135f * contentAlpha))));
                canvas.drawLine(cx, iconCy - 4f * density, cx, tipY + 2f * density, innerRingPaint);
                canvas.restore();
            }

            // 中央菱钻星核
            canvas.save();
            canvas.rotate(-scanAngleDeg * 0.7f, cx, iconCy);
            drawFourPointStar(canvas, cx, iconCy, 7.5f * density, 2.3f * density, alpha);
            canvas.restore();
            drawBottomHelpIfPresent(canvas, cx);
        } else if (em == VisualMode.SUCCESS) {
            if (morphProgress < 0.92f) {
                float fade = (1f - morphProgress / 0.92f) * contentAlpha;
                float shift = 8f * density * morphProgress;
                for (int i = 0; i < 6; i++) {
                    canvas.save();
                    canvas.rotate(scanAngleDeg * 0.5f + i * 60f + morphProgress * 30f, cx, iconCy);
                    tempPath.reset();
                    tempPath.moveTo(cx, iconCy - 4f * density - shift);
                    tempPath.lineTo(cx + petalLen * 0.22f, iconCy - petalLen * 0.48f - shift);
                    tempPath.lineTo(cx, iconCy - petalLen - shift);
                    tempPath.lineTo(cx - petalLen * 0.22f, iconCy - petalLen * 0.48f - shift);
                    tempPath.close();
                    innerRingPaint.setStrokeWidth(1.4f * density);
                    innerRingPaint.setColor(withAlpha(successColor, clamp255(Math.round(180f * fade))));
                    canvas.drawPath(tempPath, innerRingPaint);
                    canvas.restore();
                }
            }
            drawStandardSuccessRingCheck(canvas, cx, iconCy, petalLen * 0.80f, alpha, successColor, true);
        } else {
            for (int i = 0; i < 6; i++) {
                canvas.save();
                canvas.rotate(i * 60f, cx, iconCy);
                tempPath.reset();
                tempPath.moveTo(cx, iconCy - 3f * density);
                tempPath.lineTo(cx + petalLen * 0.16f, iconCy - petalLen * 0.42f);
                tempPath.lineTo(cx, iconCy - petalLen * 0.78f);
                tempPath.lineTo(cx - petalLen * 0.16f, iconCy - petalLen * 0.42f);
                tempPath.close();
                fillPaint.setColor(withAlpha(failColor, clamp255(Math.round(62f * contentAlpha))));
                canvas.drawPath(tempPath, fillPaint);
                innerRingPaint.setStrokeWidth(1.4f * density);
                innerRingPaint.setColor(withAlpha(failColor, clamp255(Math.round(215f * contentAlpha))));
                canvas.drawPath(tempPath, innerRingPaint);
                canvas.restore();
            }
            drawCrossMark(canvas, cx, iconCy, 7.5f * density, 2.3f * density, 0xFFFFFFFF, alpha);
        }
    }

    // ═══════════════════════ 经典方卡 #8：脉冲心电（生物示波器 + QRS 活体波形） ═══════════════════════

    private void drawClassicHeartbeatEcg(Canvas canvas, float cx, float cy, VisualMode em) {
        int alpha = clamp255(Math.round(255f * contentAlpha));
        float waveCy = (helpText != null && helpAlpha > 0.05f) ? cy - 5.5f * density : cy;
        float leftX = cardRect.left + 12f * density;
        float rightX = cardRect.right - 12f * density;
        float waveW = rightX - leftX;
        float waveAmp = cardHeightPx * 0.28f;

        // 内部柔和示波微格底纹（零分配）
        if (particlesEnabled) {
            innerRingPaint.setStrokeWidth(0.75f * density);
            int gridCol = (em == VisualMode.SUCCESS) ? successColor
                    : (em == VisualMode.DETECTING ? primaryColor : failColor);
            innerRingPaint.setColor(withAlpha(gridCol, clamp255(Math.round(32f * contentAlpha))));
            for (int r = -1; r <= 1; r++) {
                float gy = waveCy + r * (cardHeightPx * 0.22f);
                canvas.drawLine(leftX, gy, rightX, gy, innerRingPaint);
            }
            for (int c = 1; c <= 4; c++) {
                float gx = leftX + waveW * (c / 5f);
                canvas.drawLine(gx, cardRect.top + 14f * density, gx, cardRect.bottom - 14f * density, innerRingPaint);
            }
        }

        // 右上角微型活体呼吸指示灯
        float dotPulse = (em == VisualMode.DETECTING)
                ? (0.4f + 0.6f * (0.5f + 0.5f * (float) Math.sin(pulsePhase * 2f))) : 1f;
        int dotCol = (em == VisualMode.SUCCESS) ? successColor
                : (em == VisualMode.DETECTING ? primaryColor : failColor);
        particlePaint.setColor(withAlpha(dotCol, clamp255(Math.round(dotPulse * 255f * contentAlpha))));
        canvas.drawCircle(cardRect.right - 16f * density, cardRect.top + 15f * density, 2.5f * density, particlePaint);

        if (em == VisualMode.DETECTING) {
            // 实时向右推进的 QRS 心电示波折线（44 采样点）
            float phaseOffset = scanAngleDeg / 360f;
            int samples = 44;
            tempPath.reset();
            float headU = phaseOffset;
            float headX = leftX + headU * waveW;
            float headY = waveCy;

            for (int i = 0; i <= samples; i++) {
                float u = (float) i / samples;
                float x = leftX + u * waveW;
                // 让 QRS 波形沿轨道循环平移，静态 52° 帧也能清晰看到经典尖峰
                float cyc = ((u - phaseOffset * 0.55f + 0.35f) % 1f + 1f) % 1f;
                float y = waveCy - sampleEcgWave(cyc) * waveAmp;
                if (i == 0) tempPath.moveTo(x, y);
                else tempPath.lineTo(x, y);
                if (Math.abs(u - headU) <= 1.1f / samples) {
                    headX = x;
                    headY = y;
                }
            }

            if (particlesEnabled) {
                glowPaint.setStrokeWidth(5.2f * density);
                glowPaint.setColor(withAlpha(primaryColor, clamp255(Math.round(62f * contentAlpha))));
                canvas.drawPath(tempPath, glowPaint);
            }
            ringPaint.setShader(null);
            ringPaint.setStrokeWidth(2.3f * density);
            ringPaint.setColor(withAlpha(primaryColor, alpha));
            canvas.drawPath(tempPath, ringPaint);

            // 前沿移动荧光追踪点
            particlePaint.setColor(withAlpha(secondaryColor, clamp255(Math.round(130f * contentAlpha))));
            canvas.drawCircle(headX, headY, 5.2f * density, particlePaint);
            particlePaint.setColor(withAlpha(0xFFFFFFFF, alpha));
            canvas.drawCircle(headX, headY, 2.4f * density, particlePaint);
            drawBottomHelpIfPresent(canvas, cx);
        } else if (em == VisualMode.SUCCESS) {
            // 左右稳态翡翠水平基线 + 居中圆环对勾
            float ringR = Math.min(cardWidthPx, cardHeightPx) * 0.27f;
            innerRingPaint.setStrokeWidth(1.8f * density);
            innerRingPaint.setColor(withAlpha(successColor, clamp255(Math.round(150f * contentAlpha))));
            canvas.drawLine(leftX, waveCy, cx - ringR - 5f * density, waveCy, innerRingPaint);
            canvas.drawLine(cx + ringR + 5f * density, waveCy, rightX, waveCy, innerRingPaint);
            drawStandardSuccessRingCheck(canvas, cx, waveCy, ringR, alpha, successColor, true);
        } else {
            // 剧烈锯齿红警波形
            tempPath.reset();
            int segs = 12;
            for (int i = 0; i <= segs; i++) {
                float u = (float) i / segs;
                float x = leftX + u * waveW;
                float y = waveCy + ((i == 0 || i == segs) ? 0f : ((i % 2 == 0 ? 1f : -1f) * waveAmp * 0.42f));
                if (i == 0) tempPath.moveTo(x, y);
                else tempPath.lineTo(x, y);
            }
            ringPaint.setShader(null);
            ringPaint.setStrokeWidth(2.3f * density);
            ringPaint.setColor(withAlpha(failColor, alpha));
            canvas.drawPath(tempPath, ringPaint);
        }
    }

    /** 规范化单周期生物 P-QRS-T 波形函数（返回值约 [-0.45, +1.0]）。 */
    private static float sampleEcgWave(float t) {
        if (t > 0.16f && t < 0.28f) {
            // P 波（轻缓圆隆）
            float p = (t - 0.16f) / 0.12f;
            return 0.20f * (float) Math.sin(p * Math.PI);
        }
        if (t >= 0.34f && t < 0.39f) {
            // Q 谷
            float q = (t - 0.34f) / 0.05f;
            return -0.26f * (float) Math.sin(q * Math.PI);
        }
        if (t >= 0.39f && t < 0.47f) {
            // R 主尖峰
            float r = (t - 0.39f) / 0.08f;
            return 1.0f * (float) Math.sin(r * Math.PI);
        }
        if (t >= 0.47f && t < 0.53f) {
            // S 谷
            float s = (t - 0.47f) / 0.06f;
            return -0.40f * (float) Math.sin(s * Math.PI);
        }
        if (t >= 0.62f && t < 0.78f) {
            // T 波（柔和回升）
            float tw = (t - 0.62f) / 0.16f;
            return 0.28f * (float) Math.sin(tw * Math.PI);
        }
        return 0f;
    }

    // ═══════════════════════ 经典方卡 #9：星门隧道（5 层透视圆角星门跃迁） ═══════════════════════

    private void drawClassicWarpPortal(Canvas canvas, float cx, float cy, VisualMode em) {
        int alpha = clamp255(Math.round(255f * contentAlpha));
        float iconCy = (helpText != null && helpAlpha > 0.05f) ? cy - 5.5f * density : cy;
        float maxW = cardWidthPx * 0.80f;
        float maxH = cardHeightPx * 0.76f;

        if (em == VisualMode.DETECTING) {
            canvas.save();
            canvas.clipPath(cardClipPath);
            float progress = scanAngleDeg / 360f;
            int layers = 5;
            for (int i = 0; i < layers; i++) {
                float depth = (progress + (float) i / layers) % 1f;
                // 二次透视扩张：远处紧凑、近处加速扑面而来
                float persp = 0.18f + 0.90f * depth * depth;
                float w = maxW * persp;
                float h = maxH * persp;
                float rad = Math.min(w, h) * 0.28f;
                // 淡入再淡出，边缘无缝循环
                float layerAlpha = (depth < 0.22f ? (depth / 0.22f) : (depth > 0.82f ? ((1f - depth) / 0.18f) : 1f));
                int col = blendColor(secondaryColor, primaryColor, depth);

                canvas.save();
                float twist = ((i % 2 == 0) ? 1f : -1f) * 9f * (1f - depth);
                canvas.rotate(twist, cx, iconCy);
                ringRect.set(cx - w * 0.5f, iconCy - h * 0.5f, cx + w * 0.5f, iconCy + h * 0.5f);
                ringPaint.setShader(null);
                ringPaint.setStrokeWidth((1.1f + 1.5f * depth) * density);
                ringPaint.setColor(withAlpha(col, clamp255(Math.round(layerAlpha * 245f * contentAlpha))));
                canvas.drawRoundRect(ringRect, rad, rad, ringPaint);
                canvas.restore();
            }

            // 隧道深处星核脉冲
            float corePulse = 2.5f + 1.4f * (float) Math.sin(pulsePhase * 2f);
            particlePaint.setColor(withAlpha(0xFFFFFFFF, alpha));
            canvas.drawCircle(cx, iconCy, corePulse * density, particlePaint);
            if (particlesEnabled) {
                particlePaint.setColor(withAlpha(primaryColor, clamp255(Math.round(90f * contentAlpha))));
                canvas.drawCircle(cx, iconCy, corePulse * 2.3f * density, particlePaint);
            }
            canvas.restore();
            drawBottomHelpIfPresent(canvas, cx);
        } else if (em == VisualMode.SUCCESS) {
            float lockW = maxW * 0.68f;
            float lockH = maxH * 0.74f;
            ringRect.set(cx - lockW * 0.5f, iconCy - lockH * 0.5f, cx + lockW * 0.5f, iconCy + lockH * 0.5f);
            float rad = Math.min(lockW, lockH) * 0.30f;
            if (particlesEnabled) {
                glowPaint.setStrokeWidth(5.8f * density);
                glowPaint.setColor(withAlpha(successColor, clamp255(Math.round(62f * contentAlpha))));
                canvas.drawRoundRect(ringRect, rad, rad, glowPaint);
            }
            ringPaint.setShader(null);
            ringPaint.setStrokeWidth(2.6f * density);
            ringPaint.setColor(withAlpha(successColor, alpha));
            canvas.drawRoundRect(ringRect, rad, rad, ringPaint);
            drawCheckmark(canvas, cx, iconCy, lockH * 0.44f, 3.2f * density, successColor, alpha, resultProgress);
        } else {
            for (int i = 0; i < 3; i++) {
                float p = 0.40f + i * 0.24f;
                float w = maxW * p;
                float h = maxH * p;
                ringRect.set(cx - w * 0.5f, iconCy - h * 0.5f, cx + w * 0.5f, iconCy + h * 0.5f);
                ringPaint.setShader(null);
                ringPaint.setStrokeWidth(1.8f * density);
                ringPaint.setColor(withAlpha(failColor, clamp255(Math.round((220f - i * 55f) * contentAlpha))));
                canvas.drawRoundRect(ringRect, Math.min(w, h) * 0.28f, Math.min(w, h) * 0.28f, ringPaint);
            }
            drawCrossMark(canvas, cx, iconCy, 8.5f * density, 2.5f * density, failColor, alpha);
        }
    }

    // ═══════════════════════ 经典方卡 #10：赛博取景（自动合焦视场 + 旋转测距环） ═══════════════════════

    private void drawClassicCyberReticle(Canvas canvas, float cx, float cy, VisualMode em) {
        int alpha = clamp255(Math.round(255f * contentAlpha));
        float iconCy = (helpText != null && helpAlpha > 0.05f) ? cy - 6.0f * density : cy;
        float boxHalfW = cardWidthPx * 0.33f;
        float boxHalfH = cardHeightPx * 0.31f;

        if (em == VisualMode.DETECTING) {
            // 自动合焦 L 形尖角取景框（随心跳微幅收放合焦）
            float focus = 1.0f - 0.08f * (0.5f + 0.5f * (float) Math.sin(pulsePhase * 2f));
            float hw = boxHalfW * focus;
            float hh = boxHalfH * focus;
            float arm = 9.5f * density;

            bracketPaint.setStrokeWidth(2.3f * density);
            bracketPaint.setColor(withAlpha(primaryColor, alpha));
            drawSharpReticleCorners(canvas, cx, iconCy, hw, hh, arm);

            // 中央旋转 6 段断续测距环
            float dialR = Math.min(hw, hh) * 0.66f;
            ringRect.set(cx - dialR, iconCy - dialR, cx + dialR, iconCy + dialR);
            innerRingPaint.setStrokeWidth(1.7f * density);
            for (int i = 0; i < 6; i++) {
                innerRingPaint.setColor(withAlpha((i % 2 == 0) ? secondaryColor : primaryColor,
                        clamp255(Math.round(210f * contentAlpha))));
                canvas.drawArc(ringRect, scanAngleDeg + i * 60f, 34f, false, innerRingPaint);
            }

            // 四向短标尺刻度
            tickPaint.setStrokeWidth(1.25f * density);
            tickPaint.setColor(withAlpha(secondaryColor, clamp255(Math.round(160f * contentAlpha))));
            float tickOff = dialR + 4.5f * density;
            float tickLen = 4.5f * density;
            canvas.drawLine(cx - tickOff - tickLen, iconCy, cx - tickOff, iconCy, tickPaint);
            canvas.drawLine(cx + tickOff, iconCy, cx + tickOff + tickLen, iconCy, tickPaint);
            canvas.drawLine(cx, iconCy - tickOff - tickLen, cx, iconCy - tickOff, tickPaint);
            canvas.drawLine(cx, iconCy + tickOff, cx, iconCy + tickOff + tickLen, tickPaint);

            // 中心活体追踪双准星
            float aimX = cx + (float) Math.sin(pulsePhase) * 2.2f * density;
            float aimY = iconCy + (float) Math.cos(pulsePhase * 0.7f) * 1.4f * density;
            float cArm = 5.2f * density;
            tickPaint.setStrokeWidth(1.5f * density);
            tickPaint.setColor(withAlpha(0xFFFFFFFF, alpha));
            canvas.drawLine(aimX - cArm, aimY, aimX - 1.8f * density, aimY, tickPaint);
            canvas.drawLine(aimX + 1.8f * density, aimY, aimX + cArm, aimY, tickPaint);
            canvas.drawLine(aimX, aimY - cArm, aimX, aimY - 1.8f * density, tickPaint);
            canvas.drawLine(aimX, aimY + 1.8f * density, aimX, aimY + cArm, tickPaint);
            particlePaint.setColor(withAlpha(primaryColor, alpha));
            canvas.drawCircle(aimX, aimY, 1.8f * density, particlePaint);
            drawBottomHelpIfPresent(canvas, cx);
        } else if (em == VisualMode.SUCCESS) {
            float lockScale = 0.84f + 0.06f * (1f - morphProgress);
            bracketPaint.setStrokeWidth(2.6f * density);
            bracketPaint.setColor(withAlpha(successColor, alpha));
            drawSharpReticleCorners(canvas, cx, iconCy, boxHalfW * lockScale, boxHalfH * lockScale, 11f * density);
            drawCheckmark(canvas, cx, iconCy, boxHalfH * 0.72f, 3.2f * density, successColor, alpha, resultProgress);
        } else {
            bracketPaint.setStrokeWidth(2.5f * density);
            bracketPaint.setColor(withAlpha(failColor, alpha));
            drawSharpReticleCorners(canvas, cx, iconCy, boxHalfW * 1.04f, boxHalfH * 1.04f, 10f * density);
            drawCrossMark(canvas, cx, iconCy, boxHalfH * 0.36f, 2.6f * density, failColor, alpha);
        }
    }

    private void drawSharpReticleCorners(Canvas canvas, float cx, float cy,
                                         float hw, float hh, float arm) {
        tempPath.reset();
        // 左上
        tempPath.moveTo(cx - hw, cy - hh + arm);
        tempPath.lineTo(cx - hw, cy - hh);
        tempPath.lineTo(cx - hw + arm, cy - hh);
        // 右上
        tempPath.moveTo(cx + hw - arm, cy - hh);
        tempPath.lineTo(cx + hw, cy - hh);
        tempPath.lineTo(cx + hw, cy - hh + arm);
        // 右下
        tempPath.moveTo(cx + hw, cy + hh - arm);
        tempPath.lineTo(cx + hw, cy + hh);
        tempPath.lineTo(cx + hw - arm, cy + hh);
        // 左下
        tempPath.moveTo(cx - hw + arm, cy + hh);
        tempPath.lineTo(cx - hw, cy + hh);
        tempPath.lineTo(cx - hw, cy + hh - arm);
        canvas.drawPath(tempPath, bracketPaint);
    }

    // ═══════════════════════ 经典方卡 #11：引力星系（双倾角椭圆星轨 + 飞驰三星） ═══════════════════════

    private void drawClassicGravityGalaxy(Canvas canvas, float cx, float cy, VisualMode em) {
        int alpha = clamp255(Math.round(255f * contentAlpha));
        float iconCy = (helpText != null && helpAlpha > 0.05f) ? cy - 6.0f * density : cy;
        float rx = cardWidthPx * 0.35f;
        float ry = rx * 0.42f;

        if (em == VisualMode.DETECTING) {
            // 轨道 1（+28°）与轨道 2（-28°）
            drawTiltedOrbitEllipse(canvas, cx, iconCy, rx, ry, 28f, primaryColor, 150, contentAlpha);
            drawTiltedOrbitEllipse(canvas, cx, iconCy, rx * 0.94f, ry * 0.94f, -28f, secondaryColor, 145, contentAlpha);

            // 中心脉动恒星核
            float starR = (5.0f + 1.0f * (float) Math.sin(pulsePhase * 2f)) * density;
            if (particlesEnabled) {
                particlePaint.setColor(withAlpha(glowColor, clamp255(Math.round(78f * contentAlpha))));
                canvas.drawCircle(cx, iconCy, starR * 2.1f, particlePaint);
            }
            fillPaint.setColor(withAlpha(blendColor(primaryColor, 0xFFFFFFFF, 0.55f), alpha));
            canvas.drawCircle(cx, iconCy, starR, fillPaint);

            // 3 颗绕轨飞驰行星 + 渐隐星尘光尾
            drawOrbitPlanet(canvas, cx, iconCy, rx, ry, 28f, scanAngleDeg, primaryColor, alpha);
            drawOrbitPlanet(canvas, cx, iconCy, rx * 0.94f, ry * 0.94f, -28f, -scanAngleDeg * 1.25f + 120f, secondaryColor, alpha);
            drawOrbitPlanet(canvas, cx, iconCy, rx * 0.72f, ry * 0.72f, 28f, scanAngleDeg * 1.6f + 220f, 0xFFFFFFFF, alpha);
            drawBottomHelpIfPresent(canvas, cx);
        } else if (em == VisualMode.SUCCESS) {
            drawStandardSuccessRingCheck(canvas, cx, iconCy, Math.min(cardWidthPx, cardHeightPx) * 0.29f,
                    alpha, successColor, true);
        } else {
            drawTiltedOrbitEllipse(canvas, cx, iconCy, rx, ry, 28f, failColor, 200, contentAlpha);
            drawTiltedOrbitEllipse(canvas, cx, iconCy, rx * 0.94f, ry * 0.94f, -28f, failColor, 140, contentAlpha);
            drawCrossMark(canvas, cx, iconCy, 8.0f * density, 2.5f * density, failColor, alpha);
        }
    }

    private void drawTiltedOrbitEllipse(Canvas canvas, float cx, float cy,
                                        float rx, float ry, float tiltDeg,
                                        int color, int baseAlpha, float cAlpha) {
        canvas.save();
        canvas.rotate(tiltDeg, cx, cy);
        ringRect.set(cx - rx, cy - ry, cx + rx, cy + ry);
        innerRingPaint.setStrokeWidth(1.45f * density);
        innerRingPaint.setColor(withAlpha(color, clamp255(Math.round(baseAlpha * cAlpha))));
        canvas.drawOval(ringRect, innerRingPaint);
        canvas.restore();
    }

    private void drawOrbitPlanet(Canvas canvas, float cx, float cy,
                                 float rx, float ry, float tiltDeg,
                                 float angleDeg, int color, int alpha) {
        double tiltRad = Math.toRadians(tiltDeg);
        float cosT = (float) Math.cos(tiltRad);
        float sinT = (float) Math.sin(tiltRad);

        // 先画 4 颗衰减光尾微粒，再画主行星
        if (particlesEnabled) {
            for (int t = 4; t >= 1; t--) {
                double a = Math.toRadians(angleDeg - t * 11.0);
                float lx = (float) Math.cos(a) * rx;
                float ly = (float) Math.sin(a) * ry;
                float px = cx + lx * cosT - ly * sinT;
                float py = cy + lx * sinT + ly * cosT;
                float frac = (5 - t) / 5f;
                particlePaint.setColor(withAlpha(color, clamp255(Math.round(frac * 155f * contentAlpha))));
                canvas.drawCircle(px, py, (0.9f + 1.1f * frac) * density, particlePaint);
            }
        }
        double a = Math.toRadians(angleDeg);
        float lx = (float) Math.cos(a) * rx;
        float ly = (float) Math.sin(a) * ry;
        float px = cx + lx * cosT - ly * sinT;
        float py = cy + lx * sinT + ly * cosT;
        particlePaint.setColor(withAlpha(color, alpha));
        canvas.drawCircle(px, py, 2.8f * density, particlePaint);
        particlePaint.setColor(withAlpha(0xFFFFFFFF, clamp255(Math.round(220f * contentAlpha))));
        canvas.drawCircle(px, py, 1.3f * density, particlePaint);
    }

    // ═══════════════════════ 异形 #12：灵动胶囊（横长药丸） ═══════════════════════

    private void drawLayoutPillCapsule(Canvas canvas, float cx, float cy, VisualMode em) {
        int alpha = clamp255(Math.round(255f * contentAlpha));
        float h = cardRect.height();
        float pad = h * 0.5f;
        float leftCx = cardRect.left + pad;
        float rightCx = cardRect.right - pad;
        float slotR = h * 0.31f;

        int leftTint = (em == VisualMode.SUCCESS) ? successColor
                : (em == VisualMode.DETECTING ? primaryColor : failColor);
        fillPaint.setColor(withAlpha(leftTint, clamp255(Math.round(42f * contentAlpha))));
        canvas.drawCircle(leftCx, cy, slotR * 1.18f, fillPaint);

        bracketPaint.setStrokeWidth(1.6f * density);
        bracketPaint.setColor(withAlpha(leftTint, alpha));
        drawFaceBrackets(canvas, leftCx, cy, slotR * 0.74f, 0.46f, 0.28f);

        facePaint.setStrokeWidth(1.4f * density);
        facePaint.setColor(withAlpha(0xFFFFFFFF, alpha));
        drawFaceFeatures(canvas, leftCx, cy, slotR * 0.66f, 0f, 0f, em != VisualMode.DETECTING && em != VisualMode.SUCCESS);

        String centerLabel;
        if (em == VisualMode.SUCCESS) {
            centerLabel = "验证通过";
        } else if (em != VisualMode.DETECTING) {
            centerLabel = "面容未匹配";
        } else if (helpText != null && helpAlpha > 0.05f) {
            centerLabel = helpText;
        } else {
            centerLabel = "面容验证";
        }
        float textScale = sizePreset.scaleFactor;
        titleTextPaint.setTextAlign(Paint.Align.CENTER);
        titleTextPaint.setTextSize(12.2f * density * textScale);
        titleTextPaint.setColor(withAlpha(
                em == VisualMode.SUCCESS ? successColor : (em == VisualMode.DETECTING ? 0xFFFFFFFF : failColor),
                alpha));
        float maxMidW = Math.max(40f * density, (rightCx - leftCx) - slotR * 3.0f);
        CharSequence clipped = TextUtils.ellipsize(centerLabel, titleTextPaint, maxMidW, TextUtils.TruncateAt.END);
        float textY = cy - (titleTextPaint.descent() + titleTextPaint.ascent()) * 0.5f;
        canvas.drawText(clipped.toString(), cx, textY, titleTextPaint);

        if (em == VisualMode.DETECTING) {
            ringRect.set(rightCx - slotR * 0.85f, cy - slotR * 0.85f,
                    rightCx + slotR * 0.85f, cy + slotR * 0.85f);
            innerRingPaint.setStrokeWidth(2.0f * density);
            innerRingPaint.setColor(withAlpha(primaryColor, clamp255(Math.round(55f * contentAlpha))));
            canvas.drawOval(ringRect, innerRingPaint);

            ringPaint.setShader(null);
            ringPaint.setStrokeWidth(2.2f * density);
            ringPaint.setColor(withAlpha(primaryColor, alpha));
            canvas.drawArc(ringRect, scanAngleDeg, 130f, false, ringPaint);
            if (particlesEnabled) {
                ringPaint.setColor(withAlpha(secondaryColor, clamp255(Math.round(180f * contentAlpha))));
                canvas.drawArc(ringRect, scanAngleDeg + 180f, 65f, false, ringPaint);
            }
        } else if (em == VisualMode.SUCCESS) {
            fillPaint.setColor(withAlpha(successColor, alpha));
            canvas.drawCircle(rightCx, cy, slotR * (0.95f + 0.08f * (float) Math.sin(resultProgress * Math.PI)), fillPaint);
            drawCheckmark(canvas, rightCx, cy, slotR * 0.92f, 2.2f * density, 0xFFFFFFFF, alpha, resultProgress);
        } else {
            fillPaint.setColor(withAlpha(failColor, clamp255(Math.round(48f * contentAlpha))));
            canvas.drawCircle(rightCx, cy, slotR * 0.95f, fillPaint);
            drawCrossMark(canvas, rightCx, cy, slotR * 0.44f, 2.1f * density, failColor, alpha);
        }
    }

    // ═══════════════════════ 异形 #13：生物横幅（宽幅双区横条） ═══════════════════════

    private void drawLayoutSplitBanner(Canvas canvas, float cx, float cy, VisualMode em) {
        int alpha = clamp255(Math.round(255f * contentAlpha));
        float s = sizePreset.scaleFactor;
        float iconCx = cardRect.left + 30f * density * s;
        float contentCy = cy - 3.5f * density * s;
        float slotR = 16.5f * density * s;

        if (em == VisualMode.DETECTING) {
            ringRect.set(iconCx - slotR, contentCy - slotR, iconCx + slotR, contentCy + slotR);
            drawSweepRing(canvas, iconCx, contentCy, ringRect, scanAngleDeg, 2.2f * density, alpha);
            facePaint.setStrokeWidth(1.6f * density);
            facePaint.setColor(withAlpha(0xFFFFFFFF, alpha));
            drawFaceFeatures(canvas, iconCx, contentCy, slotR * 0.58f, 0f, 0f, false);
        } else if (em == VisualMode.SUCCESS) {
            fillPaint.setColor(withAlpha(successColor, clamp255(Math.round(44f * contentAlpha))));
            canvas.drawCircle(iconCx, contentCy, slotR * 1.05f, fillPaint);
            ringPaint.setShader(null);
            ringPaint.setStrokeWidth(2.1f * density);
            ringPaint.setColor(withAlpha(successColor, alpha));
            canvas.drawCircle(iconCx, contentCy, slotR, ringPaint);
            drawCheckmark(canvas, iconCx, contentCy, slotR * 0.85f, 2.5f * density, successColor, alpha, resultProgress);
        } else {
            fillPaint.setColor(withAlpha(failColor, clamp255(Math.round(44f * contentAlpha))));
            canvas.drawCircle(iconCx, contentCy, slotR, fillPaint);
            drawCrossMark(canvas, iconCx, contentCy, slotR * 0.44f, 2.2f * density, failColor, alpha);
        }

        float textLeft = iconCx + slotR + 12f * density * s;
        float textMaxW = Math.max(60f * density, cardRect.right - textLeft - 14f * density * s);
        String mainTitle = (em == VisualMode.SUCCESS) ? "生物验证已通过"
                : (em == VisualMode.DETECTING ? "支付面容核验" : "面容核验未匹配");
        String subTitle = (em == VisualMode.SUCCESS) ? "正在安全完成付款"
                : (em == VisualMode.DETECTING
                ? (helpText != null && helpAlpha > 0.05f ? helpText : "请正对前置摄像头")
                : "请调整角度后重试");

        titleTextPaint.setTextAlign(Paint.Align.LEFT);
        titleTextPaint.setTextSize(12.6f * density * s);
        titleTextPaint.setColor(withAlpha(
                em == VisualMode.SUCCESS ? successColor : (em == VisualMode.DETECTING ? 0xFFFFFFFF : failColor),
                alpha));
        CharSequence clipMain = TextUtils.ellipsize(mainTitle, titleTextPaint, textMaxW, TextUtils.TruncateAt.END);
        canvas.drawText(clipMain.toString(), textLeft, contentCy - 2.5f * density * s, titleTextPaint);

        subTextPaint.setTextAlign(Paint.Align.LEFT);
        subTextPaint.setTextSize(10.0f * density * s);
        subTextPaint.setColor(withAlpha(0xCBD5E1, clamp255(Math.round(200f * contentAlpha))));
        CharSequence clipSub = TextUtils.ellipsize(subTitle, subTextPaint, textMaxW, TextUtils.TruncateAt.END);
        canvas.drawText(clipSub.toString(), textLeft, contentCy + 11.5f * density * s, subTextPaint);

        float barLeft = cardRect.left + 16f * density * s;
        float barRight = cardRect.right - 16f * density * s;
        float barBottom = cardRect.bottom - 5.5f * density * s;
        float barH = 2.8f * density;
        beamRect.set(barLeft, barBottom - barH, barRight, barBottom);
        fillPaint.setColor(withAlpha(0xFFFFFFFF, clamp255(Math.round(34f * contentAlpha))));
        canvas.drawRoundRect(beamRect, barH, barH, fillPaint);

        if (em == VisualMode.DETECTING) {
            float barW = barRight - barLeft;
            float segW = barW * 0.34f;
            float travel = 0.5f + 0.5f * (float) Math.sin(pulsePhase);
            float sx = barLeft + travel * (barW - segW);
            beamRect.set(sx, barBottom - barH, sx + segW, barBottom);
            fillPaint.setColor(withAlpha(primaryColor, alpha));
            canvas.drawRoundRect(beamRect, barH, barH, fillPaint);
        } else if (em == VisualMode.SUCCESS) {
            float fillW = (barRight - barLeft) * clamp01(resultProgress);
            beamRect.set(barLeft, barBottom - barH, barLeft + fillW, barBottom);
            fillPaint.setColor(withAlpha(successColor, alpha));
            canvas.drawRoundRect(beamRect, barH, barH, fillPaint);
        } else {
            fillPaint.setColor(withAlpha(failColor, alpha));
            canvas.drawRoundRect(beamRect, barH, barH, fillPaint);
        }
    }

    // ═══════════════════════ 异形 #14：极光圆章（纯正圆悬浮徽章） ═══════════════════════

    private void drawLayoutOrbBadge(Canvas canvas, float cx, float cy, VisualMode em) {
        int alpha = clamp255(Math.round(255f * contentAlpha));
        float r = Math.min(cardWidthPx, cardHeightPx) * 0.33f;

        if (em == VisualMode.DETECTING) {
            float breath = 1f + 0.04f * (float) Math.sin(pulsePhase);
            float outerR = r * 1.26f * breath;
            ringRect.set(cx - outerR, cy - outerR, cx + outerR, cy + outerR);

            if (particlesEnabled) {
                glowPaint.setStrokeWidth(6.5f * density);
                glowPaint.setColor(withAlpha(glowColor, clamp255(Math.round(46f * contentAlpha))));
                canvas.drawOval(ringRect, glowPaint);
            }
            drawSweepRing(canvas, cx, cy, ringRect, scanAngleDeg, 2.7f * density, alpha);

            float midR = r * 1.04f;
            innerRingRect.set(cx - midR, cy - midR, cx + midR, cy + midR);
            innerRingPaint.setStrokeWidth(1.9f * density);
            innerRingPaint.setColor(withAlpha(secondaryColor, clamp255(Math.round(215f * contentAlpha))));
            canvas.drawArc(innerRingRect, -scanAngleDeg * 1.4f, 115f, false, innerRingPaint);
            innerRingPaint.setColor(withAlpha(primaryColor, clamp255(Math.round(180f * contentAlpha))));
            canvas.drawArc(innerRingRect, -scanAngleDeg * 1.4f + 180f, 115f, false, innerRingPaint);

            float coreR = r * 0.84f;
            canvas.save();
            tempPath.reset();
            tempPath.addCircle(cx, cy, coreR, Path.Direction.CW);
            canvas.clipPath(tempPath);
            float beamY = cy + (float) Math.sin(pulsePhase) * coreR * 0.68f;
            shaderMatrix.reset();
            shaderMatrix.setTranslate(cx, beamY);
            scanBeamShader.setLocalMatrix(shaderMatrix);
            scanBeamPaint.setShader(scanBeamShader);
            scanBeamPaint.setAlpha(clamp255(Math.round(215f * contentAlpha)));
            beamRect.set(cx - coreR, beamY - 14f * density, cx + coreR, beamY + 14f * density);
            canvas.drawRect(beamRect, scanBeamPaint);
            scanBeamPaint.setShader(null);
            canvas.restore();

            facePaint.setStrokeWidth(2.1f * density);
            facePaint.setColor(withAlpha(0xFFFFFFFF, alpha));
            drawFaceFeatures(canvas, cx, cy, r * 0.68f, 0f, 0f, false);
        } else if (em == VisualMode.SUCCESS) {
            drawStandardSuccessRingCheck(canvas, cx, cy, r * 1.05f, alpha, successColor, true);
        } else {
            ringRect.set(cx - r * 1.15f, cy - r * 1.15f, cx + r * 1.15f, cy + r * 1.15f);
            ringPaint.setShader(null);
            ringPaint.setStrokeWidth(2.6f * density);
            ringPaint.setColor(withAlpha(failColor, alpha));
            canvas.drawArc(ringRect, -155f, 130f, false, ringPaint);
            canvas.drawArc(ringRect, 25f, 130f, false, ringPaint);
            facePaint.setStrokeWidth(2.1f * density);
            facePaint.setColor(withAlpha(failColor, alpha));
            drawFaceFeatures(canvas, cx, cy, r * 0.72f, 0f, 0f, true);
        }
    }

    // ═══════════════════════ 异形 #15：拓扑网格（16:9 宽屏 3D 点阵窗） ═══════════════════════

    private void drawLayoutMeshScan(Canvas canvas, float cx, float cy, VisualMode em) {
        int alpha = clamp255(Math.round(255f * contentAlpha));
        float meshRx = cardWidthPx * 0.23f;
        float meshRy = cardHeightPx * 0.36f;
        float meshCy = (helpText != null && helpAlpha > 0.05f) ? cy - 5.5f * density : cy;

        float sideLeft = cardRect.left + 12f * density;
        float sideRight = cardRect.right - 12f * density;
        tickPaint.setStrokeWidth(1.2f * density);
        int rulerColor = (em == VisualMode.SUCCESS) ? successColor
                : (em == VisualMode.DETECTING ? primaryColor : failColor);
        for (int i = -2; i <= 2; i++) {
            float y = meshCy + i * 10f * density;
            float len = (i == 0 ? 7f : 4f) * density;
            tickPaint.setColor(withAlpha(rulerColor, clamp255(Math.round((i == 0 ? 185f : 90f) * contentAlpha))));
            canvas.drawLine(sideLeft, y, sideLeft + len, y, tickPaint);
            canvas.drawLine(sideRight - len, y, sideRight, y, tickPaint);
        }

        if (em == VisualMode.DETECTING) {
            float scanX = cx + (float) Math.sin(pulsePhase) * (meshRx * 1.35f);

            canvas.save();
            canvas.clipPath(cardClipPath);
            shaderMatrix.reset();
            shaderMatrix.setTranslate(scanX, meshCy);
            horizBeamShader.setLocalMatrix(shaderMatrix);
            scanBeamPaint.setShader(horizBeamShader);
            scanBeamPaint.setAlpha(clamp255(Math.round(200f * contentAlpha)));
            beamRect.set(scanX - 18f * density, cardRect.top, scanX + 18f * density, cardRect.bottom);
            canvas.drawRect(beamRect, scanBeamPaint);
            scanBeamPaint.setShader(null);
            canvas.restore();

            innerRingPaint.setStrokeWidth(1.1f * density);
            for (int e = 0; e < MESH_EDGES.length; e += 2) {
                int a = MESH_EDGES[e];
                int b = MESH_EDGES[e + 1];
                float x1 = cx + MESH_X[a] * meshRx;
                float y1 = meshCy + MESH_Y[a] * meshRy;
                float x2 = cx + MESH_X[b] * meshRx;
                float y2 = meshCy + MESH_Y[b] * meshRy;
                float midX = (x1 + x2) * 0.5f;
                float proximity = clamp01(1f - Math.abs(midX - scanX) / (meshRx * 0.9f));
                int edgeCol = blendColor(withAlpha(primaryColor, 0x62), 0xFFFFFFFF, proximity * 0.7f);
                innerRingPaint.setColor(withAlpha(edgeCol, clamp255(Math.round(Color.alpha(edgeCol) * contentAlpha))));
                canvas.drawLine(x1, y1, x2, y2, innerRingPaint);
            }

            for (int i = 0; i < MESH_X.length; i++) {
                float px = cx + MESH_X[i] * meshRx;
                float py = meshCy + MESH_Y[i] * meshRy;
                float prox = clamp01(1f - Math.abs(px - scanX) / (meshRx * 0.72f));
                int dotCol = blendColor(primaryColor, 0xFFFFFFFF, prox);
                particlePaint.setColor(withAlpha(dotCol, clamp255(Math.round((130f + 125f * prox) * contentAlpha))));
                canvas.drawCircle(px, py, (1.45f + 1.15f * prox) * density, particlePaint);
            }
            drawBottomHelpIfPresent(canvas, cx);
        } else if (em == VisualMode.SUCCESS) {
            if (morphProgress < 0.95f) {
                float fade = (1f - morphProgress) * contentAlpha;
                innerRingPaint.setStrokeWidth(1.15f * density);
                innerRingPaint.setColor(withAlpha(successColor, clamp255(Math.round(160f * fade))));
                for (int e = 0; e < MESH_EDGES.length; e += 2) {
                    int a = MESH_EDGES[e];
                    int b = MESH_EDGES[e + 1];
                    canvas.drawLine(cx + MESH_X[a] * meshRx, meshCy + MESH_Y[a] * meshRy,
                            cx + MESH_X[b] * meshRx, meshCy + MESH_Y[b] * meshRy, innerRingPaint);
                }
            }
            drawStandardSuccessRingCheck(canvas, cx, meshCy, cardHeightPx * 0.27f, alpha, successColor, true);
        } else {
            innerRingPaint.setStrokeWidth(1.2f * density);
            innerRingPaint.setColor(withAlpha(failColor, clamp255(Math.round(180f * contentAlpha))));
            for (int e = 0; e < MESH_EDGES.length; e += 2) {
                int a = MESH_EDGES[e];
                int b = MESH_EDGES[e + 1];
                canvas.drawLine(cx + MESH_X[a] * meshRx, meshCy + MESH_Y[a] * meshRy,
                        cx + MESH_X[b] * meshRx, meshCy + MESH_Y[b] * meshRy, innerRingPaint);
            }
            for (int i = 0; i < MESH_X.length; i++) {
                particlePaint.setColor(withAlpha(failColor, alpha));
                canvas.drawCircle(cx + MESH_X[i] * meshRx, meshCy + MESH_Y[i] * meshRy, 1.7f * density, particlePaint);
            }
        }
    }

    // ═══════════════════════ 异形 #16：瑞士极简（修长竖版极简卡） ═══════════════════════

    private void drawLayoutMinimalCard(Canvas canvas, float cx, float cy, VisualMode em) {
        int alpha = clamp255(Math.round(255f * contentAlpha));
        float s = sizePreset.scaleFactor;
        float topAreaCy = cardRect.top + cardRect.height() * 0.40f;
        float divY = cardRect.bottom - 29f * density * s;
        float r = cardRect.width() * 0.27f;

        if (em == VisualMode.DETECTING) {
            float breath = 1f + 0.032f * (float) Math.sin(pulsePhase);
            bracketPaint.setStrokeWidth(2.5f * density);
            bracketPaint.setColor(withAlpha(primaryColor, alpha));
            drawFaceBrackets(canvas, cx, topAreaCy, r * breath, 0.46f, 0.34f);

            float lookX = (float) Math.sin(pulsePhase) * 1.7f * density;
            float lookY = (float) Math.cos(pulsePhase * 0.5f) * 1.0f * density;
            facePaint.setStrokeWidth(2.2f * density);
            facePaint.setColor(withAlpha(primaryColor, alpha));
            drawFaceFeatures(canvas, cx, topAreaCy, r * 0.88f, lookX, lookY, false);

            if (particlesEnabled) {
                float dotA = (0.35f + 0.65f * (0.5f + 0.5f * (float) Math.sin(pulsePhase))) * contentAlpha;
                particlePaint.setColor(withAlpha(primaryColor, clamp255(Math.round(dotA * 255f))));
                canvas.drawCircle(cx, topAreaCy - r * 1.32f, 1.7f * density, particlePaint);
            }
        } else if (em == VisualMode.SUCCESS) {
            float ringR = r * 1.05f;
            ringPaint.setShader(null);
            ringPaint.setStrokeWidth(2.5f * density);
            ringPaint.setColor(withAlpha(successColor, alpha));
            if (morphProgress < 0.99f) {
                float sweep = 36f + 54f * morphProgress;
                ringRect.set(cx - ringR, topAreaCy - ringR, cx + ringR, topAreaCy + ringR);
                for (int q = 0; q < 4; q++) {
                    canvas.drawArc(ringRect, q * 90f - 45f - sweep * 0.5f, sweep, false, ringPaint);
                }
            } else {
                canvas.drawCircle(cx, topAreaCy, ringR, ringPaint);
            }
            drawCheckmark(canvas, cx, topAreaCy, ringR * 0.90f, 2.9f * density, successColor, alpha, resultProgress);
        } else {
            bracketPaint.setStrokeWidth(2.5f * density);
            bracketPaint.setColor(withAlpha(failColor, alpha));
            drawFaceBrackets(canvas, cx, topAreaCy, r, 0.44f, 0.30f);
            facePaint.setStrokeWidth(2.2f * density);
            facePaint.setColor(withAlpha(failColor, alpha));
            drawFaceFeatures(canvas, cx, topAreaCy, r * 0.86f, 0f, 0f, true);
        }

        innerRingPaint.setStrokeWidth(0.8f * density);
        innerRingPaint.setColor(withAlpha(0xFFFFFFFF, clamp255(Math.round(38f * contentAlpha))));
        canvas.drawLine(cardRect.left + 14f * density, divY, cardRect.right - 14f * density, divY, innerRingPaint);

        String tag = (em == VisualMode.SUCCESS) ? "已确认"
                : (em == VisualMode.DETECTING
                ? (helpText != null && helpAlpha > 0.05f ? helpText : "FACE ID")
                : "未匹配");
        subTextPaint.setTextAlign(Paint.Align.CENTER);
        subTextPaint.setTextSize(9.8f * density * s);
        subTextPaint.setTypeface(Typeface.DEFAULT_BOLD);
        subTextPaint.setColor(withAlpha(
                em == VisualMode.SUCCESS ? successColor : (em == VisualMode.DETECTING ? primaryColor : failColor),
                clamp255(Math.round(230f * contentAlpha))));
        CharSequence clipTag = TextUtils.ellipsize(tag, subTextPaint, cardRect.width() - 16f * density, TextUtils.TruncateAt.END);
        float tagCy = (divY + cardRect.bottom) * 0.5f - (subTextPaint.descent() + subTextPaint.ascent()) * 0.5f;
        canvas.drawText(clipTag.toString(), cx, tagCy, subTextPaint);
        subTextPaint.setTypeface(Typeface.DEFAULT);
    }

    // ═══════════════════════ 异形 #17：声波脉动（极致纤薄律动条） ═══════════════════════

    private void drawLayoutWaveBars(Canvas canvas, float cx, float cy, VisualMode em) {
        int alpha = clamp255(Math.round(255f * contentAlpha));
        float h = cardRect.height();
        float leftDotX = cardRect.left + h * 0.48f;
        float rightDotX = cardRect.right - h * 0.48f;

        int sideColor = (em == VisualMode.SUCCESS) ? successColor
                : (em == VisualMode.DETECTING ? primaryColor : failColor);
        float dotPulse = (em == VisualMode.DETECTING)
                ? (0.45f + 0.55f * (0.5f + 0.5f * (float) Math.sin(pulsePhase * 1.5f))) : 1f;
        particlePaint.setColor(withAlpha(sideColor, clamp255(Math.round(dotPulse * 255f * contentAlpha))));
        canvas.drawCircle(leftDotX, cy, 3.0f * density, particlePaint);
        canvas.drawCircle(rightDotX, cy, 3.0f * density, particlePaint);

        if (em == VisualMode.DETECTING) {
            int bars = 9;
            float span = (rightDotX - leftDotX) - 26f * density;
            float step = span / (bars - 1);
            float barW = Math.max(2.6f * density, Math.min(4.2f * density, step * 0.38f));
            float maxHalfH = h * 0.34f;
            float minHalfH = 3.0f * density;

            for (int i = 0; i < bars; i++) {
                float normDist = Math.abs(i - 4f) / 4f;
                float env = 1.0f - 0.52f * normDist * normDist;
                float wave = 0.5f + 0.5f * (float) Math.sin(pulsePhase * 1.8f + i * 0.72f);
                float halfH = minHalfH + (maxHalfH - minHalfH) * env * (0.28f + 0.72f * wave);
                float bx = cx + (i - 4f) * step;
                int barCol = blendColor(primaryColor, secondaryColor, i / 8f);
                fillPaint.setColor(withAlpha(barCol, alpha));
                beamRect.set(bx - barW * 0.5f, cy - halfH, bx + barW * 0.5f, cy + halfH);
                canvas.drawRoundRect(beamRect, barW, barW, fillPaint);
            }
        } else if (em == VisualMode.SUCCESS) {
            if (morphProgress < 0.85f) {
                float shrink = 1f - morphProgress / 0.85f;
                float span = ((rightDotX - leftDotX) - 26f * density) * shrink;
                float step = span / 8f;
                float barW = 3.0f * density;
                fillPaint.setColor(withAlpha(successColor, clamp255(Math.round(180f * shrink * contentAlpha))));
                for (int i = 0; i < 9; i++) {
                    float bx = cx + (i - 4f) * step;
                    float hh = (2.5f + 6f * shrink) * density;
                    beamRect.set(bx - barW * 0.5f, cy - hh, bx + barW * 0.5f, cy + hh);
                    canvas.drawRoundRect(beamRect, barW, barW, fillPaint);
                }
            }
            drawCheckmark(canvas, cx, cy, h * 0.36f, 2.8f * density, successColor, alpha, resultProgress);
        } else {
            int bars = 9;
            float span = (rightDotX - leftDotX) - 26f * density;
            float step = span / (bars - 1);
            float barW = 3.2f * density;
            for (int i = 0; i < bars; i++) {
                float bx = cx + (i - 4f) * step;
                float hh = ((i % 2 == 0) ? 5.5f : 3.2f) * density;
                fillPaint.setColor(withAlpha(failColor, alpha));
                beamRect.set(bx - barW * 0.5f, cy - hh, bx + barW * 0.5f, cy + hh);
                canvas.drawRoundRect(beamRect, barW, barW, fillPaint);
            }
        }
    }

    // ═══════════════════════ 异形 #18：星轨雷达（正圆精密仪表盘） ═══════════════════════

    private void drawLayoutOrbitRadar(Canvas canvas, float cx, float cy, VisualMode em) {
        int alpha = clamp255(Math.round(255f * contentAlpha));
        float outerR = Math.min(cardWidthPx, cardHeightPx) * 0.41f;
        float tickInR = outerR * 0.84f;

        if (em == VisualMode.DETECTING) {
            if (particlesEnabled) {
                shaderMatrix.reset();
                shaderMatrix.setRotate(scanAngleDeg - 90f);
                shaderMatrix.postTranslate(cx, cy);
                radarFanShader.setLocalMatrix(shaderMatrix);
                fillPaint.setShader(radarFanShader);
                fillPaint.setAlpha(clamp255(Math.round(235f * contentAlpha)));
                canvas.drawCircle(cx, cy, tickInR, fillPaint);
                fillPaint.setShader(null);
            }

            for (int i = 0; i < 32; i++) {
                float deg = i * 11.25f;
                float diff = ((scanAngleDeg - deg) % 360f + 360f) % 360f;
                float hi = diff < 68f ? (1f - diff / 68f) : 0f;
                boolean major = (i % 8 == 0);
                float rIn = tickInR - (major ? 2.5f * density : 0f);
                float rOut = outerR + hi * 2.0f * density;
                double rad = Math.toRadians(deg - 90f);
                float cos = (float) Math.cos(rad);
                float sin = (float) Math.sin(rad);
                int c = blendColor(withAlpha(primaryColor, 0x55),
                        hi > 0.65f ? 0xFFFFFFFF : blendColor(primaryColor, secondaryColor, 0.35f), hi);
                tickPaint.setStrokeWidth((major ? 1.9f : 1.25f) * density);
                tickPaint.setColor(withAlpha(c, clamp255(Math.round(Color.alpha(c) * contentAlpha))));
                canvas.drawLine(cx + cos * rIn, cy + sin * rIn, cx + cos * rOut, cy + sin * rOut, tickPaint);
            }

            innerRingPaint.setStrokeWidth(1.0f * density);
            innerRingPaint.setColor(withAlpha(primaryColor, clamp255(Math.round(92f * contentAlpha))));
            canvas.drawCircle(cx, cy, outerR * 0.56f, innerRingPaint);
            canvas.drawCircle(cx, cy, outerR * 0.26f, innerRingPaint);

            float crossR = outerR * 0.64f;
            canvas.drawLine(cx - crossR, cy, cx - outerR * 0.16f, cy, innerRingPaint);
            canvas.drawLine(cx + outerR * 0.16f, cy, cx + crossR, cy, innerRingPaint);
            canvas.drawLine(cx, cy - crossR, cx, cy - outerR * 0.16f, innerRingPaint);
            canvas.drawLine(cx, cy + outerR * 0.16f, cx, cy + crossR, innerRingPaint);

            double needleRad = Math.toRadians(scanAngleDeg - 90f);
            ringPaint.setShader(null);
            ringPaint.setStrokeWidth(1.7f * density);
            ringPaint.setColor(withAlpha(secondaryColor, alpha));
            canvas.drawLine(cx, cy,
                    cx + (float) Math.cos(needleRad) * tickInR,
                    cy + (float) Math.sin(needleRad) * tickInR, ringPaint);
            particlePaint.setColor(withAlpha(0xFFFFFFFF, alpha));
            canvas.drawCircle(cx, cy, 2.4f * density, particlePaint);
        } else if (em == VisualMode.SUCCESS) {
            float exp = 1.6f * density * morphProgress;
            for (int i = 0; i < 32; i++) {
                double rad = Math.toRadians(i * 11.25f - 90f);
                float cos = (float) Math.cos(rad);
                float sin = (float) Math.sin(rad);
                tickPaint.setStrokeWidth((i % 8 == 0 ? 1.9f : 1.2f) * density);
                tickPaint.setColor(withAlpha(successColor, clamp255(Math.round(190f * contentAlpha))));
                canvas.drawLine(cx + cos * tickInR, cy + sin * tickInR,
                        cx + cos * (outerR + exp), cy + sin * (outerR + exp), tickPaint);
            }
            drawStandardSuccessRingCheck(canvas, cx, cy, outerR * 0.68f, alpha, successColor, false);
        } else {
            for (int i = 0; i < 32; i++) {
                double rad = Math.toRadians(i * 11.25f - 90f);
                float cos = (float) Math.cos(rad);
                float sin = (float) Math.sin(rad);
                tickPaint.setStrokeWidth(1.4f * density);
                tickPaint.setColor(withAlpha(failColor, clamp255(Math.round((i % 2 == 0 ? 255f : 110f) * contentAlpha))));
                canvas.drawLine(cx + cos * tickInR, cy + sin * tickInR,
                        cx + cos * outerR, cy + sin * outerR, tickPaint);
            }
            drawCrossMark(canvas, cx, cy, outerR * 0.34f, 2.8f * density, failColor, alpha);
        }
    }

    // ═══════════════════════ 异形 #19：液态星云（琉璃横卡 + 水波星芒） ═══════════════════════

    private void drawLayoutLiquidAurora(Canvas canvas, float cx, float cy, VisualMode em) {
        int alpha = clamp255(Math.round(255f * contentAlpha));
        float iconCy = (helpText != null && helpAlpha > 0.05f) ? cy - 5.5f * density : cy;
        float baseR = Math.min(cardWidthPx, cardHeightPx) * 0.34f;

        if (em == VisualMode.DETECTING) {
            for (int i = 0; i < 3; i++) {
                float waveT = ((scanAngleDeg / 360f) + i / 3f) % 1f;
                float wr = baseR * (0.48f + 0.96f * waveT);
                float wa = (1f - waveT) * (1f - waveT) * 0.85f * contentAlpha;
                innerRingPaint.setStrokeWidth((1.8f - 0.8f * waveT) * density);
                innerRingPaint.setColor(withAlpha(0xFFFFFFFF, clamp255(Math.round(wa * 255f))));
                canvas.drawCircle(cx, iconCy, wr, innerRingPaint);
            }

            float starR = baseR * (0.44f + 0.08f * (float) Math.sin(pulsePhase * 2f));
            canvas.save();
            canvas.rotate(scanAngleDeg * 0.5f, cx, iconCy);
            drawFourPointStar(canvas, cx, iconCy, starR, starR * 0.28f, alpha);
            canvas.restore();
            drawBottomHelpIfPresent(canvas, cx);
        } else if (em == VisualMode.SUCCESS) {
            innerRingPaint.setStrokeWidth(1.6f * density);
            innerRingPaint.setColor(withAlpha(0xFFFFFFFF, clamp255(Math.round(140f * contentAlpha))));
            canvas.drawCircle(cx, iconCy, baseR * 0.96f, innerRingPaint);
            drawCheckmark(canvas, cx, iconCy, baseR * 0.92f, 3.1f * density, 0xFFFFFFFF, alpha, resultProgress);
        } else {
            innerRingPaint.setStrokeWidth(1.8f * density);
            innerRingPaint.setColor(withAlpha(0xFFFFFFFF, clamp255(Math.round(170f * contentAlpha))));
            canvas.drawCircle(cx, iconCy, baseR * 0.88f, innerRingPaint);
            drawCrossMark(canvas, cx, iconCy, baseR * 0.36f, 2.6f * density, 0xFFFFFFFF, alpha);
        }
    }

    private void drawLiquidNebulaBackdrop(Canvas canvas, float cx, float cy, VisualMode em) {
        if (!particlesEnabled && em == VisualMode.DETECTING) return;
        float spreadX = cardWidthPx * 0.25f;
        float spreadY = cardHeightPx * 0.22f;
        int alpha = clamp255(Math.round(cardAlpha * 238f));

        if (em == VisualMode.SUCCESS) {
            shaderMatrix.reset();
            shaderMatrix.setTranslate(cx, cy);
            blobSuccessShader.setLocalMatrix(shaderMatrix);
            blobPaint.setShader(blobSuccessShader);
            blobPaint.setAlpha(alpha);
            canvas.drawRect(cardRect, blobPaint);
            blobPaint.setShader(null);
            return;
        }
        if (em == VisualMode.FAIL_RETRYABLE || em == VisualMode.SHAKE_DISMISSING) {
            shaderMatrix.reset();
            shaderMatrix.setTranslate(cx, cy);
            blobFailShader.setLocalMatrix(shaderMatrix);
            blobPaint.setShader(blobFailShader);
            blobPaint.setAlpha(alpha);
            canvas.drawRect(cardRect, blobPaint);
            blobPaint.setShader(null);
            return;
        }

        float x1 = cx + (float) Math.cos(pulsePhase) * spreadX;
        float y1 = cy + (float) Math.sin(pulsePhase * 0.8f) * spreadY;
        shaderMatrix.reset();
        shaderMatrix.setTranslate(x1, y1);
        blobPrimaryShader.setLocalMatrix(shaderMatrix);
        blobPaint.setShader(blobPrimaryShader);
        blobPaint.setAlpha(alpha);
        canvas.drawRect(cardRect, blobPaint);

        float x2 = cx + (float) Math.cos(pulsePhase + 2.2f) * spreadX;
        float y2 = cy + (float) Math.sin(pulsePhase * 1.1f + 1.4f) * spreadY;
        shaderMatrix.reset();
        shaderMatrix.setTranslate(x2, y2);
        blobSecondaryShader.setLocalMatrix(shaderMatrix);
        blobPaint.setShader(blobSecondaryShader);
        blobPaint.setAlpha(alpha);
        canvas.drawRect(cardRect, blobPaint);

        float x3 = cx + (float) Math.sin(pulsePhase * 0.7f + 4.1f) * spreadX * 0.8f;
        float y3 = cy + (float) Math.cos(pulsePhase * 0.9f + 3.2f) * spreadY * 0.8f;
        shaderMatrix.reset();
        shaderMatrix.setTranslate(x3, y3);
        blobGlowShader.setLocalMatrix(shaderMatrix);
        blobPaint.setShader(blobGlowShader);
        blobPaint.setAlpha(alpha);
        canvas.drawRect(cardRect, blobPaint);
        blobPaint.setShader(null);
    }

    // ═══════════════════════ 异形 #20：机甲切角（八边形战术 HUD） ═══════════════════════

    private void drawLayoutMechHud(Canvas canvas, float cx, float cy, VisualMode em) {
        int alpha = clamp255(Math.round(255f * contentAlpha));
        float s = sizePreset.scaleFactor;
        float hexCx = cardRect.left + 34f * density * s;
        float hexR = 17f * density * s;
        int accent = (em == VisualMode.SUCCESS) ? successColor
                : (em == VisualMode.DETECTING ? primaryColor : failColor);

        canvas.save();
        if (em == VisualMode.DETECTING) {
            canvas.rotate(scanAngleDeg * 0.5f, hexCx, cy);
        }
        drawHexagon(canvas, hexCx, cy, hexR, 2.0f * density, accent, alpha);
        canvas.restore();

        if (em == VisualMode.DETECTING) {
            canvas.save();
            canvas.rotate(-scanAngleDeg * 0.8f, hexCx, cy);
            drawHexagon(canvas, hexCx, cy, hexR * 0.54f, 1.3f * density, secondaryColor,
                    clamp255(Math.round(210f * contentAlpha)));
            canvas.restore();
            particlePaint.setColor(withAlpha(0xFFFFFFFF, alpha));
            canvas.drawCircle(hexCx, cy, 2.4f * density, particlePaint);
        } else if (em == VisualMode.SUCCESS) {
            drawCheckmark(canvas, hexCx, cy, hexR * 0.82f, 2.6f * density, successColor, alpha, resultProgress);
        } else {
            drawCrossMark(canvas, hexCx, cy, hexR * 0.42f, 2.3f * density, failColor, alpha);
        }

        float rightStart = hexCx + hexR + 13f * density * s;
        float rightEnd = cardRect.right - 16f * density * s;

        String hudTag = (em == VisualMode.SUCCESS) ? "VERIFIED"
                : (em == VisualMode.DETECTING ? "BIO · SCAN" : "RETRY");
        titleTextPaint.setTextAlign(Paint.Align.LEFT);
        titleTextPaint.setTextSize(11.5f * density * s);
        titleTextPaint.setColor(withAlpha(accent, alpha));
        canvas.drawText(hudTag, rightStart, cy - 3.5f * density * s, titleTextPaint);

        int cells = 5;
        float totalW = Math.max(52f * density, rightEnd - rightStart);
        float gap = 4.2f * density * s;
        float cellW = (totalW - gap * (cells - 1)) / cells;
        float cellTop = cy + 4.5f * density * s;
        float cellBot = cellTop + 9.5f * density * s;
        float skew = 3.2f * density * s;
        float activePos = (scanAngleDeg / 360f) * cells;

        for (int i = 0; i < cells; i++) {
            float x0 = rightStart + i * (cellW + gap);
            tempPath.reset();
            tempPath.moveTo(x0 + skew, cellTop);
            tempPath.lineTo(x0 + cellW + skew, cellTop);
            tempPath.lineTo(x0 + cellW, cellBot);
            tempPath.lineTo(x0, cellBot);
            tempPath.close();

            int cellCol;
            if (em == VisualMode.SUCCESS) {
                cellCol = withAlpha(successColor, alpha);
            } else if (em != VisualMode.DETECTING) {
                cellCol = withAlpha(failColor, clamp255(Math.round((i % 2 == 0 ? 240f : 90f) * contentAlpha)));
            } else {
                float d = ((activePos - i) % cells + cells) % cells;
                float lit = d < 2.1f ? (1f - d / 2.1f) : 0f;
                int base = withAlpha(accent, 0x36);
                int hi = blendColor(accent, 0xFFFFFFFF, 0.35f);
                cellCol = withAlpha(blendColor(base, hi, lit),
                        clamp255(Math.round((64f + 191f * lit) * contentAlpha)));
            }
            fillPaint.setColor(cellCol);
            canvas.drawPath(tempPath, fillPaint);
        }
    }

    // ───────────────────── 通用矢量组件（零分配） ─────────────────────

    private void drawSweepRing(Canvas canvas, float cx, float cy, RectF rect,
                               float angleDeg, float strokePx, int alpha) {
        shaderMatrix.reset();
        shaderMatrix.setRotate(angleDeg);
        shaderMatrix.postTranslate(cx, cy);
        ringSweepShader.setLocalMatrix(shaderMatrix);
        ringPaint.setStrokeWidth(strokePx);
        ringPaint.setShader(ringSweepShader);
        ringPaint.setAlpha(alpha);
        canvas.drawOval(rect, ringPaint);
        ringPaint.setShader(null);
    }

    private void drawStandardSuccessRingCheck(Canvas canvas, float cx, float cy, float r,
                                              int alpha, int col, boolean withRipple) {
        float ringR = r * 1.08f;
        if (withRipple && particlesEnabled && resultProgress > 0.05f && resultProgress < 0.95f) {
            float rippleR = ringR * (1.0f + 0.42f * resultProgress);
            float rippleA = (1f - resultProgress) * 0.45f * contentAlpha;
            innerRingPaint.setStrokeWidth(1.6f * density);
            innerRingPaint.setColor(withAlpha(col, clamp255(Math.round(rippleA * 255f))));
            canvas.drawCircle(cx, cy, rippleR, innerRingPaint);
        }
        if (particlesEnabled) {
            glowPaint.setStrokeWidth(6.0f * density);
            glowPaint.setColor(withAlpha(col, clamp255(Math.round(62f * contentAlpha * colorMix))));
            canvas.drawCircle(cx, cy, ringR, glowPaint);
        }
        ringPaint.setShader(null);
        ringPaint.setStrokeWidth(2.6f * density);
        ringPaint.setColor(withAlpha(col, alpha));
        canvas.drawCircle(cx, cy, ringR, ringPaint);
        drawCheckmark(canvas, cx, cy, r, 3.2f * density, col, alpha, resultProgress);
    }

    private void drawStandardFailFace(Canvas canvas, float cx, float cy, float r, int alpha) {
        if (particlesEnabled) {
            glowPaint.setStrokeWidth(5.5f * density);
            glowPaint.setColor(withAlpha(failColor, clamp255(Math.round(52f * contentAlpha))));
            canvas.drawCircle(cx, cy, r * 1.10f, glowPaint);
        }
        bracketPaint.setStrokeWidth(2.5f * density);
        bracketPaint.setColor(withAlpha(failColor, alpha));
        drawFaceBrackets(canvas, cx, cy, r * 0.84f, 0.42f, 0.28f);
        facePaint.setStrokeWidth(2.2f * density);
        facePaint.setColor(withAlpha(failColor, alpha));
        drawFaceFeatures(canvas, cx, cy, r * 0.80f, 0f, 0f, true);
    }

    private void drawCheckmark(Canvas canvas, float cx, float cy, float r,
                               float strokePx, int color, int alpha, float progress) {
        checkFullPath.reset();
        checkFullPath.moveTo(cx - r * 0.44f, cy + r * 0.03f);
        checkFullPath.lineTo(cx - r * 0.11f, cy + r * 0.36f);
        checkFullPath.lineTo(cx + r * 0.48f, cy - r * 0.31f);

        checkMeasure.setPath(checkFullPath, false);
        float drawLen = checkMeasure.getLength() * clamp01(progress);
        checkSegmentPath.reset();
        if (drawLen > 0.5f) {
            checkMeasure.getSegment(0f, drawLen, checkSegmentPath, true);
            checkPaint.setStrokeWidth(strokePx);
            checkPaint.setColor(withAlpha(color, alpha));
            canvas.drawPath(checkSegmentPath, checkPaint);
        }
    }

    private void drawCrossMark(Canvas canvas, float cx, float cy, float half,
                               float strokePx, int color, int alpha) {
        checkPaint.setStrokeWidth(strokePx);
        checkPaint.setColor(withAlpha(color, alpha));
        canvas.drawLine(cx - half, cy - half, cx + half, cy + half, checkPaint);
        canvas.drawLine(cx + half, cy - half, cx - half, cy + half, checkPaint);
    }

    private void drawFourPointStar(Canvas canvas, float cx, float cy, float outer, float inner, int alpha) {
        tempPath.reset();
        tempPath.moveTo(cx, cy - outer);
        tempPath.quadTo(cx + inner * 0.4f, cy - inner * 0.4f, cx + outer, cy);
        tempPath.quadTo(cx + inner * 0.4f, cy + inner * 0.4f, cx, cy + outer);
        tempPath.quadTo(cx - inner * 0.4f, cy + inner * 0.4f, cx - outer, cy);
        tempPath.quadTo(cx - inner * 0.4f, cy - inner * 0.4f, cx, cy - outer);
        tempPath.close();
        fillPaint.setColor(withAlpha(0xFFFFFFFF, alpha));
        canvas.drawPath(tempPath, fillPaint);
    }

    private void buildHexagonPath(Path dst, float cx, float cy, float r) {
        dst.reset();
        for (int i = 0; i < 6; i++) {
            double rad = Math.toRadians(i * 60.0 - 30.0);
            float x = cx + (float) Math.cos(rad) * r;
            float y = cy + (float) Math.sin(rad) * r;
            if (i == 0) dst.moveTo(x, y);
            else dst.lineTo(x, y);
        }
        dst.close();
    }

    private void drawHexagon(Canvas canvas, float cx, float cy, float r,
                             float strokePx, int color, int alpha) {
        buildHexagonPath(tempPath, cx, cy, r);
        bracketPaint.setStrokeWidth(strokePx);
        bracketPaint.setColor(withAlpha(color, alpha));
        canvas.drawPath(tempPath, bracketPaint);
    }

    private void drawBottomHelpIfPresent(Canvas canvas, float cx) {
        if (helpText != null && helpAlpha > 0.01f) {
            helpPaint.setAlpha(clamp255(Math.round(225f * helpAlpha * contentAlpha)));
            canvas.drawText(helpText, cx, cardRect.bottom - 8.5f * density, helpPaint);
        }
    }

    private void drawFaceBrackets(Canvas canvas, float cx, float cy,
                                  float half, float armFrac, float cornerFrac) {
        float arm = half * armFrac;
        float corner = half * cornerFrac;
        tempPath.reset();

        tempPath.moveTo(cx - half, cy - half + arm);
        tempPath.lineTo(cx - half, cy - half + corner);
        tempPath.quadTo(cx - half, cy - half, cx - half + corner, cy - half);
        tempPath.lineTo(cx - half + arm, cy - half);

        tempPath.moveTo(cx + half - arm, cy - half);
        tempPath.lineTo(cx + half - corner, cy - half);
        tempPath.quadTo(cx + half, cy - half, cx + half, cy - half + corner);
        tempPath.lineTo(cx + half, cy - half + arm);

        tempPath.moveTo(cx + half, cy + half - arm);
        tempPath.lineTo(cx + half, cy + half - corner);
        tempPath.quadTo(cx + half, cy + half, cx + half - corner, cy + half);
        tempPath.lineTo(cx + half - arm, cy + half);

        tempPath.moveTo(cx - half + arm, cy + half);
        tempPath.lineTo(cx - half + corner, cy + half);
        tempPath.quadTo(cx - half, cy + half, cx - half, cy + half - corner);
        tempPath.lineTo(cx - half, cy + half - arm);

        canvas.drawPath(tempPath, bracketPaint);
    }

    private void drawFaceFeatures(Canvas canvas, float cx, float cy, float half,
                                  float lookDx, float lookDy, boolean sad) {
        float fx = cx + lookDx;
        float fy = cy + lookDy;
        float eyeX = half * 0.36f;
        float eyeTop = fy - half * 0.30f;
        float eyeBot = fy - half * 0.06f;

        canvas.drawLine(fx - eyeX, eyeTop, fx - eyeX, eyeBot, facePaint);
        canvas.drawLine(fx + eyeX, eyeTop, fx + eyeX, eyeBot, facePaint);

        tempPath.reset();
        tempPath.moveTo(fx, fy - half * 0.24f);
        tempPath.lineTo(fx, fy + half * 0.14f);
        tempPath.lineTo(fx - half * 0.12f, fy + half * 0.14f);
        canvas.drawPath(tempPath, facePaint);

        tempPath.reset();
        float mouthW = half * 0.38f;
        float mouthY = fy + half * 0.36f;
        if (!sad) {
            tempPath.moveTo(fx - mouthW, mouthY);
            tempPath.quadTo(fx, mouthY + half * 0.26f, fx + mouthW, mouthY);
        } else {
            tempPath.moveTo(fx - mouthW * 0.85f, mouthY + half * 0.12f);
            tempPath.quadTo(fx, mouthY - half * 0.12f, fx + mouthW * 0.85f, mouthY + half * 0.12f);
        }
        canvas.drawPath(tempPath, facePaint);
    }

    private static float clamp01(float v) {
        return Math.max(0f, Math.min(1f, v));
    }

    private static int clamp255(int v) {
        return Math.max(0, Math.min(255, v));
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | (clamp255(alpha) << 24);
    }

    private static int blendColor(int c1, int c2, float ratio) {
        float r = clamp01(ratio);
        float inv = 1f - r;
        int a = Math.round(Color.alpha(c1) * inv + Color.alpha(c2) * r);
        int red = Math.round(Color.red(c1) * inv + Color.red(c2) * r);
        int g = Math.round(Color.green(c1) * inv + Color.green(c2) * r);
        int b = Math.round(Color.blue(c1) * inv + Color.blue(c2) * r);
        return Color.argb(clamp255(a), clamp255(red), clamp255(g), clamp255(b));
    }
}
