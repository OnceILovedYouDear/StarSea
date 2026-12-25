package com.facepayisland.app;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/**
 * Astralshore 液态星海霓虹玻璃材质 Drawable（纯硬件加速 Canvas，仅在尺寸变化时构建 Shader，draw 零分配）：
 *   1. 半透明斜向星海暮光彩透渐变基底（让背后二次元夜樱壁纸流光透出，告别发白塑料板）；
 *   2. 左上/右下双色内部漫射棱镜极光斑（赋予液态水晶通透折射层次）；
 *   3. 顶部镜面高光弧带（模拟微曲玻璃切面反光）；
 *   4. 全周真渐变霓虹描边（突破 GradientDrawable 单色描边限制）。
 */
public final class VibrantGlassDrawable extends Drawable {

    private final float cornerRadiusPx;
    private final float strokeWidthPx;
    private final int[] fillColors;
    private final int[] borderColors;
    private final int topLeftGlowColor;
    private final int bottomRightGlowColor;
    private final boolean drawSpecularTop;

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint specularPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF boundsF = new RectF();
    private final RectF strokeF = new RectF();
    private final Path clipPath = new Path();

    private Shader fillShader;
    private Shader borderShader;
    private Shader tlGlowShader;
    private Shader brGlowShader;
    private Shader specularShader;

    public VibrantGlassDrawable(float cornerRadiusPx,
                                float strokeWidthPx,
                                int[] fillColors,
                                int[] borderColors,
                                int topLeftGlowColor,
                                int bottomRightGlowColor,
                                boolean drawSpecularTop) {
        this.cornerRadiusPx = cornerRadiusPx;
        this.strokeWidthPx = strokeWidthPx;
        this.fillColors = fillColors;
        this.borderColors = borderColors;
        this.topLeftGlowColor = topLeftGlowColor;
        this.bottomRightGlowColor = bottomRightGlowColor;
        this.drawSpecularTop = drawSpecularTop;

        fillPaint.setStyle(Paint.Style.FILL);
        glowPaint.setStyle(Paint.Style.FILL);
        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(strokeWidthPx);
        specularPaint.setStyle(Paint.Style.STROKE);
        specularPaint.setStrokeCap(Paint.Cap.ROUND);
        specularPaint.setStrokeWidth(Math.max(1.5f, strokeWidthPx * 1.05f));
    }

    /** 标准内容卡片：天青×紫藤×夜樱半透明液态棱镜玻璃。 */
    public static VibrantGlassDrawable card(float density, int glowA, int glowB) {
        return new VibrantGlassDrawable(
                22f * density,
                1.35f * density,
                new int[]{0xAD0F1D3F, 0xA624184E, 0xAC381952},
                new int[]{0xD038BDF8, 0xC4A78BFA, 0xD0F472B6},
                glowA,
                glowB,
                true);
    }

    /** 悬浮玻璃胶囊底栏 Dock：星海流光霓虹液态水晶。 */
    public static VibrantGlassDrawable floatingDock(float density) {
        return new VibrantGlassDrawable(
                28f * density,
                1.5f * density,
                new int[]{0xC80D1838, 0xC2231650, 0xC814274E},
                new int[]{0xE038BDF8, 0xD0C084FC, 0xE0F472B6, 0xD034D399},
                0x4A38BDF8,
                0x46EC4899,
                true);
    }

    /** 顶部导航玻璃栏（无圆角，下沿由彩虹流光条收口）。 */
    public static VibrantGlassDrawable topBar(float density) {
        return new VibrantGlassDrawable(
                0f,
                0f,
                new int[]{0xBF0B1633, 0xB8211748, 0xBF152246},
                new int[]{0x00000000, 0x00000000},
                0x3A38BDF8,
                0x36F472B6,
                false);
    }

    /** 弹窗深空水晶卡（高不透明度保证长文清晰阅读，同时保持霓虹棱镜光泽）。 */
    public static VibrantGlassDrawable dialog(float density) {
        return new VibrantGlassDrawable(
                24f * density,
                1.5f * density,
                new int[]{0xF00E1836, 0xED22174A, 0xF018254A},
                new int[]{0xDE38BDF8, 0xCCA855F7, 0xDEF472B6},
                0x4238BDF8,
                0x3AF472B6,
                true);
    }

    /** 分组小标题霓虹玻璃胶囊。 */
    public static VibrantGlassDrawable sectionPill(float density) {
        return new VibrantGlassDrawable(
                99f * density,
                1.1f * density,
                new int[]{0xBA111E42, 0xB42D1B54},
                new int[]{0xCC38BDF8, 0xCCF472B6},
                0x3338BDF8,
                0x2EF472B6,
                false);
    }

    @Override
    protected void onBoundsChange(Rect bounds) {
        super.onBoundsChange(bounds);
        float w = bounds.width();
        float h = bounds.height();
        if (w <= 0f || h <= 0f) return;

        boundsF.set(bounds.left, bounds.top, bounds.right, bounds.bottom);
        float halfStroke = strokeWidthPx * 0.5f;
        strokeF.set(bounds.left + halfStroke, bounds.top + halfStroke,
                bounds.right - halfStroke, bounds.bottom - halfStroke);

        clipPath.reset();
        if (cornerRadiusPx > 0f) {
            clipPath.addRoundRect(boundsF, cornerRadiusPx, cornerRadiusPx, Path.Direction.CW);
        } else {
            clipPath.addRect(boundsF, Path.Direction.CW);
        }

        fillShader = new LinearGradient(
                boundsF.left, boundsF.top, boundsF.right, boundsF.bottom,
                fillColors, null, Shader.TileMode.CLAMP);

        if (strokeWidthPx > 0f && borderColors != null && borderColors.length >= 2) {
            borderShader = new LinearGradient(
                    boundsF.left, boundsF.top, boundsF.right, boundsF.bottom,
                    borderColors, null, Shader.TileMode.CLAMP);
        } else {
            borderShader = null;
        }

        float glowR = Math.max(w, h) * 0.62f;
        tlGlowShader = topLeftGlowColor != 0
                ? new RadialGradient(boundsF.left + w * 0.10f, boundsF.top + h * 0.08f, glowR,
                new int[]{topLeftGlowColor, 0x00000000}, null, Shader.TileMode.CLAMP)
                : null;
        brGlowShader = bottomRightGlowColor != 0
                ? new RadialGradient(boundsF.right - w * 0.10f, boundsF.bottom - h * 0.08f, glowR * 0.92f,
                new int[]{bottomRightGlowColor, 0x00000000}, null, Shader.TileMode.CLAMP)
                : null;

        if (drawSpecularTop) {
            specularShader = new LinearGradient(
                    boundsF.left + cornerRadiusPx, boundsF.top,
                    boundsF.right - cornerRadiusPx, boundsF.top,
                    new int[]{0x00FFFFFF, 0x85FFFFFF, 0x9AE0F2FE, 0x78FBCFE8, 0x00FFFFFF},
                    new float[]{0f, 0.25f, 0.5f, 0.78f, 1f},
                    Shader.TileMode.CLAMP);
        } else {
            specularShader = null;
        }
    }

    @Override
    public void draw(Canvas canvas) {
        if (boundsF.isEmpty() || fillShader == null) return;

        canvas.save();
        canvas.clipPath(clipPath);

        // 1. 液态玻璃彩透基底
        fillPaint.setShader(fillShader);
        canvas.drawRect(boundsF, fillPaint);

        // 2. 左上与右下双色内部折射极光斑
        if (tlGlowShader != null) {
            glowPaint.setShader(tlGlowShader);
            canvas.drawRect(boundsF, glowPaint);
        }
        if (brGlowShader != null) {
            glowPaint.setShader(brGlowShader);
            canvas.drawRect(boundsF, glowPaint);
        }

        // 3. 顶部微曲玻璃镜面反光高光线
        if (specularShader != null) {
            specularPaint.setShader(specularShader);
            float y = boundsF.top + Math.max(2f, strokeWidthPx * 1.15f);
            float pad = Math.max(cornerRadiusPx * 0.75f, 12f);
            if (boundsF.right - pad > boundsF.left + pad) {
                canvas.drawLine(boundsF.left + pad, y, boundsF.right - pad, y, specularPaint);
            }
        }
        canvas.restore();

        // 4. 全周真渐变霓虹棱边
        if (borderShader != null && strokeWidthPx > 0f) {
            borderPaint.setShader(borderShader);
            if (cornerRadiusPx > 0f) {
                float r = Math.max(0f, cornerRadiusPx - strokeWidthPx * 0.5f);
                canvas.drawRoundRect(strokeF, r, r, borderPaint);
            } else {
                canvas.drawRect(strokeF, borderPaint);
            }
        }
    }

    @Override
    public void setAlpha(int alpha) {
        fillPaint.setAlpha(alpha);
        glowPaint.setAlpha(alpha);
        borderPaint.setAlpha(alpha);
        specularPaint.setAlpha(alpha);
        invalidateSelf();
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        fillPaint.setColorFilter(colorFilter);
        borderPaint.setColorFilter(colorFilter);
        invalidateSelf();
    }

    @SuppressWarnings("deprecation")
    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
