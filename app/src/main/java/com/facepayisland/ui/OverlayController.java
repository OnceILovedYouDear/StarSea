package com.facepayisland.ui;

import android.content.Context;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.WindowMetrics;

import com.islandrelay.BuildConfig;
import com.facepayisland.core.AuthConstants;
import com.facepayisland.core.AuthStateMachine;
import com.facepayisland.core.CutoutGeometry;
import com.facepayisland.core.FacePayConfig;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.List;

/**
 * SystemUI 进程内独立自绘浮层窗口控制器。
 *
 * 合规与稳定性保证：
 * - 全程在 SystemUI 主线程按需 addView，结束即 removeViewImmediate，绝不常驻；
 * - 仅操作本模块自建的独立浮层窗口（绝不读取任何星流私有配置、绝不反射 WindowManagerGlobal、
 *   绝不篡改星流或任何第三方窗口的透明度）；
 * - 仅基于 Android 系统公开 WindowMetrics / DisplayCutout 计算挖孔位置。
 */
public final class OverlayController {

    private static final String TAG = BuildConfig.DEBUG ? "FacePayOverlay" : "System";
    private static final String WINDOW_TITLE = "AstralshoreFacePay";

    private static final int[] WINDOW_TYPES = {
            AuthConstants.WINDOW_TYPE_NAVIGATION_BAR_PANEL, // 2024
            AuthConstants.WINDOW_TYPE_SYSTEM_ERROR,         // 2010
            AuthConstants.WINDOW_TYPE_STATUS_BAR_SUB_PANEL  // 2017
    };

    public interface SessionEventSink {
        void onTimeoutFired(long requestId);
        void onSuccessAnimFinished(long requestId);
        void onDismissAnimFinished(long requestId);
    }

    private final Context appContext;
    private final WindowManager windowManager;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final SessionEventSink sink;

    private FacePayOverlayView activeView;
    private long attachedRequestId = -1L;
    private Runnable activeTimeoutRunnable;

    // 纯人脸原生图标隐藏恢复状态（仅在用户主动开启纯人脸隐藏选项且为纯人脸 [4] 时非空）
    private WeakReference<View> hiddenNativeIconRef;
    private float hiddenNativeIconOriginalAlpha = 1f;

    public OverlayController(Context systemUiContext, SessionEventSink sink) {
        this.appContext = systemUiContext.getApplicationContext() != null
                ? systemUiContext.getApplicationContext()
                : systemUiContext;
        this.windowManager = (WindowManager) this.appContext.getSystemService(Context.WINDOW_SERVICE);
        this.sink = sink;
    }

    /** 执行状态机输出的一批指令（强制切主线程并隔离异常）。 */
    public void dispatch(List<AuthStateMachine.Command> commands, FacePayConfig config) {
        if (commands == null || commands.isEmpty()) return;
        final FacePayConfig cfg = config == null ? FacePayConfig.defaults() : config;
        runOnMain(() -> {
            for (AuthStateMachine.Command cmd : commands) {
                try {
                    executeCommandOnMain(cmd, cfg);
                } catch (Throwable t) {
                    Log.w(TAG, "executeCommand err: " + t.getMessage());
                }
            }
        });
    }

    /** 仅在纯人脸弹窗且用户开启开关时，将原生 id/biometric_icon alpha 设为 0f。 */
    public void hidePureFaceNativeIcon(View iconView) {
        if (iconView == null) return;
        runOnMain(() -> {
            if (hiddenNativeIconRef != null && hiddenNativeIconRef.get() == iconView) {
                try {
                    iconView.setAlpha(0f);
                } catch (Throwable ignored) {
                }
                return;
            }
            restoreNativeIconOnMain();
            try {
                hiddenNativeIconOriginalAlpha = iconView.getAlpha();
                if (hiddenNativeIconOriginalAlpha <= 0f) {
                    hiddenNativeIconOriginalAlpha = 1f;
                }
                iconView.setAlpha(0f);
                hiddenNativeIconRef = new WeakReference<>(iconView);
            } catch (Throwable t) {
                Log.w(TAG, "hidePureFaceNativeIcon fail", t);
            }
        });
    }

    /** 强制清理全部窗口、定时器和临时 alpha 状态（热重载/锁屏/异常兜底）。 */
    public void forceCleanup() {
        runOnMain(() -> {
            cancelTimeoutOnMain();
            removeOverlayOnMain();
        });
    }

    private void executeCommandOnMain(AuthStateMachine.Command cmd, FacePayConfig config) {
        if (cmd == null) return;
        switch (cmd.type) {
            case SHOW_DETECTING:
                showOverlayOnMain(cmd.requestId, config);
                break;
            case SHOW_HELP:
                if (activeView != null && attachedRequestId == cmd.requestId) {
                    activeView.showHelp(cmd.message);
                }
                break;
            case SHOW_SUCCESS:
                if (activeView != null && attachedRequestId == cmd.requestId) {
                    activeView.playSuccess();
                } else {
                    sink.onSuccessAnimFinished(cmd.requestId);
                }
                break;
            case SHOW_FAIL_RETRYABLE:
                if (activeView != null && attachedRequestId == cmd.requestId) {
                    activeView.playFailRetryable();
                }
                break;
            case RESUME_DETECTING:
                if (activeView != null && attachedRequestId == cmd.requestId) {
                    activeView.resumeDetecting();
                }
                break;
            case SHAKE_THEN_DISMISS:
                if (activeView != null && attachedRequestId == cmd.requestId) {
                    activeView.playShakeThenDismiss();
                } else {
                    sink.onDismissAnimFinished(cmd.requestId);
                }
                break;
            case DISMISS_SILENT:
            case DISMISS_IMMEDIATE:
                if (activeView != null && attachedRequestId == cmd.requestId) {
                    activeView.dismissSmooth();
                } else {
                    removeOverlayOnMain();
                    sink.onDismissAnimFinished(cmd.requestId);
                }
                break;
            case REMOVE_OVERLAY:
                removeOverlayOnMain();
                break;
            case SCHEDULE_TIMEOUT:
                scheduleTimeoutOnMain(cmd.requestId, cmd.delayMs);
                break;
            case CANCEL_TIMEOUT:
                cancelTimeoutOnMain();
                break;
            default:
                break;
        }
    }

    private void showOverlayOnMain(long requestId, FacePayConfig config) {
        if (windowManager == null) {
            Log.w(TAG, "WindowManager unavailable");
            return;
        }
        removeOverlayOnMain();

        CutoutGeometry geometry = resolveSystemGeometry();
        CutoutGeometry.CardBounds bounds = geometry.computeCardBounds(config);

        FacePayOverlayView view = new FacePayOverlayView(appContext, config);
        final long sessionId = requestId;
        view.setCallback(new FacePayOverlayView.Callback() {
            @Override
            public void onSuccessAnimationFinished() {
                runOnMain(() -> sink.onSuccessAnimFinished(sessionId));
            }

            @Override
            public void onDismissAnimationFinished() {
                runOnMain(() -> sink.onDismissAnimFinished(sessionId));
            }
        });

        int winX = Math.max(0, bounds.x - view.getHorizontalPadPx());
        int winY = Math.max(0, bounds.y - view.getVerticalPadPx());
        int winW = view.getRecommendedWidthPx();
        int winH = view.getRecommendedHeightPx();

        boolean added = false;
        try {
            for (int type : WINDOW_TYPES) {
                WindowManager.LayoutParams lp = buildLayoutParams(type, winX, winY, winW, winH);
                try {
                    windowManager.addView(view, lp);
                    added = true;
                    Log.d(TAG, "overlay added type=" + type + " req=" + requestId + " bounds=" + bounds);
                    break;
                } catch (Throwable t) {
                    Log.w(TAG, "addView failed for type=" + type + ": " + t.getMessage());
                }
            }

            if (added) {
                activeView = view;
                attachedRequestId = requestId;
                view.showDetecting();
            } else {
                view.destroy();
            }
        } finally {
            if (!added) {
                restoreNativeIconOnMain();
            }
        }
    }

    private void removeOverlayOnMain() {
        try {
            FacePayOverlayView v = activeView;
            activeView = null;
            attachedRequestId = -1L;
            if (v != null) {
                v.destroy();
                if (windowManager != null) {
                    try {
                        windowManager.removeViewImmediate(v);
                    } catch (Throwable t) {
                        try {
                            windowManager.removeView(v);
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        } finally {
            restoreNativeIconOnMain();
        }
    }

    private void scheduleTimeoutOnMain(long requestId, long delayMs) {
        cancelTimeoutOnMain();
        long safeDelay = Math.max(500L, delayMs);
        activeTimeoutRunnable = () -> {
            activeTimeoutRunnable = null;
            try {
                sink.onTimeoutFired(requestId);
            } catch (Throwable ignored) {
            }
        };
        mainHandler.postDelayed(activeTimeoutRunnable, safeDelay);
    }

    private void cancelTimeoutOnMain() {
        if (activeTimeoutRunnable != null) {
            mainHandler.removeCallbacks(activeTimeoutRunnable);
            activeTimeoutRunnable = null;
        }
    }

    private WindowManager.LayoutParams buildLayoutParams(int type, int x, int y, int w, int h) {
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                w, h, type, AuthConstants.OVERLAY_WINDOW_FLAGS, PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = x;
        lp.y = y;
        lp.setTitle(WINDOW_TITLE);
        lp.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        try {
            Method setTrusted = WindowManager.LayoutParams.class.getMethod("setTrustedOverlay");
            setTrusted.invoke(lp);
        } catch (Throwable ignored) {
        }
        return lp;
    }

    /** 严格仅使用 Android 系统公开 DisplayMetrics / WindowMetrics / DisplayCutout 获取几何。 */
    private CutoutGeometry resolveSystemGeometry() {
        DisplayMetrics dm = appContext.getResources().getDisplayMetrics();
        int screenW = dm.widthPixels;
        int screenH = dm.heightPixels;
        float density = dm.density;
        int cutCenterX = -1;
        int cutTop = -1;
        int cutBottom = -1;

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && windowManager != null) {
            try {
                WindowMetrics metrics = windowManager.getCurrentWindowMetrics();
                Rect b = metrics.getBounds();
                if (b.width() > 0 && b.height() > 0) {
                    screenW = b.width();
                    screenH = b.height();
                }
                WindowInsets insets = metrics.getWindowInsets();
                DisplayCutout cutout = insets.getDisplayCutout();
                if (cutout != null && !cutout.getBoundingRects().isEmpty()) {
                    Rect first = cutout.getBoundingRects().get(0);
                    cutCenterX = first.centerX();
                    cutTop = first.top;
                    cutBottom = first.bottom;
                }
            } catch (Throwable ignored) {
            }
        }

        return CutoutGeometry.fromDisplayCutout(
                screenW, screenH, density, cutCenterX, cutTop, cutBottom);
    }

    private void restoreNativeIconOnMain() {
        WeakReference<View> ref = hiddenNativeIconRef;
        hiddenNativeIconRef = null;
        if (ref == null) return;
        View v = ref.get();
        if (v != null) {
            try {
                v.setAlpha(hiddenNativeIconOriginalAlpha > 0f ? hiddenNativeIconOriginalAlpha : 1f);
            } catch (Throwable ignored) {
            }
        }
        hiddenNativeIconOriginalAlpha = 1f;
    }

    private void runOnMain(Runnable r) {
        Runnable safe = () -> {
            try {
                r.run();
            } catch (Throwable t) {
                Log.w(TAG, "overlay main task err: " + t.getMessage());
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            safe.run();
        } else {
            mainHandler.post(safe);
        }
    }
}
