package com.facepayisland.xposed;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;

import com.islandrelay.BuildConfig;
import com.facepayisland.app.ConfigStore;
import com.facepayisland.core.AuthConstants;
import com.facepayisland.core.AuthStateMachine;
import com.facepayisland.core.FacePayConfig;
import com.facepayisland.core.SilentDialogPolicy;
import com.facepayisland.ui.CompositeFaceRenderer;
import com.facepayisland.ui.FaceRenderer;
import com.facepayisland.ui.OverlayController;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.libxposed.api.XposedModule;

/**
 * Astralshore 人脸支付动效子系统（libxposed API 102，exceptionMode=protective，仅 SystemUI 加载）。
 *
 * 合规边界：
 * - 作用域严格收敛为仅 com.android.systemui（不注入任何支付 App、不接触支付密码）；
 * - 零星流内部逆向：仅通过本应用安全 IPC 调用星河岛官方公开 SDK 0.1.3，或使用基于系统
 *   DisplayCutout 的独立自绘 60/120fps Face ID 动效层；
 * - 全量 Hook 回调补全防御性异常捕获，确保任何 ROM 差异均不影响 SystemUI 稳定性；
 * - 可选高级功能「静默隐藏免确认人脸支付弹窗」默认关闭，开启后具备三重防死锁闭环
 *   （禁止隐身需确认/设备凭据弹窗 + 全错误码自动关窗退场 + 独立硬看门狗与失败解隐兜底）。
 */
public final class FacePayHooker {

    private static final String TAG = BuildConfig.DEBUG ? "FacePayHooker" : "System";
    private final XposedModule hostModule;
    private static final String SYSTEMUI_PKG = "com.android.systemui";
    private static final String AUTH_CONTROLLER_CLS = "com.android.systemui.biometrics.AuthController";
    private static final String AUTH_CONTAINER_CLS = "com.android.systemui.biometrics.AuthContainerView";
    private static final String BIOMETRIC_CALLBACK_CLS =
            "com.android.systemui.biometrics.AuthContainerView$BiometricCallback";
    private static final String SYSUI_RECEIVER_PROXY_CLS =
            "android.hardware.biometrics.IBiometricSysuiReceiver$Stub$Proxy";

    private final AtomicBoolean systemUiInstalled = new AtomicBoolean(false);
    private final AuthStateMachine stateMachine = new AuthStateMachine();
    private final Object stateLock = new Object();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private volatile Context systemUiContext;
    private volatile ClassLoader hostClassLoader;
    private volatile FaceRenderer faceRenderer;
    private volatile CameraFaceMonitor cameraFaceMonitor;
    private volatile SharedPreferences remotePrefs;
    private volatile FacePayConfig cachedConfig = FacePayConfig.defaults();

    // 可选高级功能「静默无弹窗纯人脸」会话状态（默认关闭，仅通过 SilentDialogPolicy 五重红线才非空）
    private long silentRequestId = -1L;
    private Object silentReceiver = null;
    private WeakReference<Object> silentAuthControllerRef = null;
    private Runnable pendingSilentFallbackRunnable = null;
    private Runnable silentHardWatchdogRunnable = null;
    private Runnable silentPostAuthWatchdogRunnable = null;

    public FacePayHooker(XposedModule hostModule) {
        this.hostModule = hostModule;
    }

    /** 仅在 com.android.systemui 进程由 IslandRelayModule 按需调用（QQ 进程零加载）。 */
    public void onSystemUiLoaded(ClassLoader cl) {
        try {
            if (cl == null || hostModule == null) return;
            if (!systemUiInstalled.compareAndSet(false, true)) {
                return;
            }
            this.hostClassLoader = cl;
            initRemoteConfig();
            hookApplicationContext(cl);
            hookAuthController(cl);
            hookAuthContainerSilentLayout(cl);
            hookBiometricCallback(cl);
            hookSysuiReceiverProxy(cl);

            Context curApp = tryReflectCurrentApplication();
            if (curApp != null) {
                ensureRendererAndMonitors(curApp);
            }
            debugLog(Log.INFO, "hooks installed v" + BuildConfig.VERSION_NAME);
        } catch (Throwable t) {
            debugLog(Log.ERROR, "onPackageLoaded err: " + t.getMessage());
        }
    }

    private void debugLog(int priority, String msg) {
        if (BuildConfig.DEBUG) {
            try {
                hostModule.log(priority, TAG, msg);
            } catch (Throwable ignored) {
            }
        }
    }

    public void onHotReloading() {
        try {
            CameraFaceMonitor cam = cameraFaceMonitor;
            if (cam != null) {
                cam.stop();
            }
            synchronized (stateLock) {
                clearSilentSessionLocked();
                stateMachine.forceReset();
            }
            FaceRenderer r = faceRenderer;
            if (r != null) {
                r.forceCleanup();
            }
        } catch (Throwable ignored) {
        }
    }

    private void initRemoteConfig() {
        try {
            SharedPreferences sp = hostModule.getRemotePreferences(FacePayConfig.PREFS_GROUP);
            if (sp != null) {
                remotePrefs = sp;
                cachedConfig = ConfigStore.fromSharedPreferences(sp);
                sp.registerOnSharedPreferenceChangeListener((prefs, key) -> {
                    try {
                        cachedConfig = ConfigStore.fromSharedPreferences(prefs);
                    } catch (Throwable ignored) {
                    }
                });
                debugLog(Log.INFO, "RemotePreferences attached: " + cachedConfig);
            }
        } catch (Throwable t) {
            debugLog(Log.WARN, "RemotePreferences init fallback: " + t.getMessage());
        }
    }

    private FacePayConfig readCurrentConfig() {
        SharedPreferences sp = remotePrefs;
        if (sp != null) {
            try {
                FacePayConfig fresh = ConfigStore.fromSharedPreferences(sp);
                cachedConfig = fresh;
                return fresh;
            } catch (Throwable ignored) {
            }
        }
        return cachedConfig;
    }

    private void hookApplicationContext(ClassLoader cl) {
        try {
            Method attach = Application.class.getDeclaredMethod("attach", Context.class);
            attach.setAccessible(true);
            hostModule.hook(attach).intercept(chain -> {
                Object ret = chain.proceed();
                try {
                    Object arg0 = chain.getArg(0);
                    if (arg0 instanceof Context) {
                        ensureRendererAndMonitors((Context) arg0);
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "Application.attach hook err: " + t.getMessage());
                }
                return ret;
            });
        } catch (Throwable t) {
            debugLog(Log.WARN, "hook Application.attach failed: " + t.getMessage());
        }
    }

    private FaceRenderer ensureRendererAndMonitors(Context ctx) {
        try {
            if (ctx != null && systemUiContext == null) {
                systemUiContext = ctx.getApplicationContext() != null
                        ? ctx.getApplicationContext() : ctx;
            }
            FaceRenderer existing = faceRenderer;
            if (existing != null) return existing;

            Context resolved = systemUiContext;
            if (resolved == null) {
                resolved = tryReflectCurrentApplication();
                if (resolved != null) {
                    systemUiContext = resolved;
                }
            }
            if (resolved == null) return null;

            synchronized (this) {
                if (faceRenderer == null) {
                    faceRenderer = new CompositeFaceRenderer(resolved, new OverlayController.SessionEventSink() {
                        @Override
                        public void onTimeoutFired(long requestId) {
                            try {
                                FacePayConfig cfg = readCurrentConfig();
                                List<AuthStateMachine.Command> cmds;
                                boolean needCloseSilent;
                                synchronized (stateLock) {
                                    // 不再限制状态机具体状态：只要仍是当前静默会话，超时一律强制关窗防死锁
                                    needCloseSilent = (requestId >= 0L && requestId == silentRequestId);
                                    cmds = stateMachine.onTimeout(requestId);
                                }
                                if (needCloseSilent) {
                                    closeSilentDialogOnMain(requestId, "timeout");
                                }
                                dispatchIfReady(cmds, cfg);
                            } catch (Throwable t) {
                                Log.w(TAG, "onTimeoutFired err: " + t.getMessage());
                            }
                        }

                        @Override
                        public void onSuccessAnimFinished(long requestId) {
                            try {
                                FacePayConfig cfg = readCurrentConfig();
                                List<AuthStateMachine.Command> cmds;
                                synchronized (stateLock) {
                                    cmds = stateMachine.onSuccessAnimationFinished(requestId);
                                }
                                dispatchIfReady(cmds, cfg);
                            } catch (Throwable t) {
                                Log.w(TAG, "onSuccessAnimFinished err: " + t.getMessage());
                            }
                        }

                        @Override
                        public void onDismissAnimFinished(long requestId) {
                            try {
                                FacePayConfig cfg = readCurrentConfig();
                                List<AuthStateMachine.Command> cmds;
                                synchronized (stateLock) {
                                    cmds = stateMachine.onDismissAnimationFinished(requestId);
                                }
                                dispatchIfReady(cmds, cfg);
                            } catch (Throwable t) {
                                Log.w(TAG, "onDismissAnimFinished err: " + t.getMessage());
                            }
                        }
                    });
                }
                if (cameraFaceMonitor == null) {
                    cameraFaceMonitor = new CameraFaceMonitor(resolved, hostClassLoader,
                            new CameraFaceMonitor.Host() {
                                @Override
                                public FacePayConfig getCurrentConfig() {
                                    return readCurrentConfig();
                                }

                                @Override
                                public boolean isSourceAIdle() {
                                    synchronized (stateLock) {
                                        return stateMachine.getState() == AuthStateMachine.State.IDLE;
                                    }
                                }

                                @Override
                                public void onCameraFaceStart(long sessionId, FacePayConfig config) {
                                    try {
                                        FaceRenderer r = faceRenderer;
                                        if (r != null) {
                                            r.startNativeCameraScan(sessionId, config);
                                        }
                                    } catch (Throwable ignored) {
                                    }
                                }

                                @Override
                                public void onCameraFaceStop(long sessionId, FacePayConfig config) {
                                    try {
                                        FaceRenderer r = faceRenderer;
                                        if (r != null) {
                                            r.stopNativeCameraScan(sessionId, config);
                                        }
                                    } catch (Throwable ignored) {
                                    }
                                }

                                @Override
                                public void onKeyguardOrScreenOff() {
                                    try {
                                        long activeSilentToClose = -1L;
                                        synchronized (stateLock) {
                                            if (silentRequestId >= 0L) {
                                                activeSilentToClose = silentRequestId;
                                            }
                                        }
                                        if (activeSilentToClose >= 0L) {
                                            closeSilentDialogOnMain(activeSilentToClose, "screen_off");
                                        }
                                        FaceRenderer r = faceRenderer;
                                        if (r != null) {
                                            r.onKeyguardOrScreenOff();
                                        }
                                    } catch (Throwable ignored) {
                                    }
                                }
                            });
                    cameraFaceMonitor.start();
                }
                return faceRenderer;
            }
        } catch (Throwable t) {
            Log.w(TAG, "ensureRendererAndMonitors err: " + t.getMessage());
            return null;
        }
    }

    // ───────────────────── SystemUI AuthController 6 方法 ─────────────────────

    private void hookAuthController(ClassLoader cl) {
        try {
            Class<?> authCls = cl.loadClass(AUTH_CONTROLLER_CLS);
            int hooked = 0;

            for (Method m : authCls.getDeclaredMethods()) {
                String name = m.getName();
                Class<?>[] p = m.getParameterTypes();

                if ("showAuthenticationDialog".equals(name)
                        && p.length == 9
                        && p[2] == int[].class
                        && p[3] == boolean.class
                        && p[4] == boolean.class
                        && p[5] == int.class
                        && p[6] == long.class
                        && p[7] == String.class
                        && p[8] == long.class) {
                    hookShowAuthenticationDialog(m);
                    hooked++;
                } else if ("onBiometricHelp".equals(name)
                        && p.length == 2
                        && p[0] == int.class
                        && p[1] == String.class) {
                    hookOnBiometricHelp(m);
                    hooked++;
                } else if ("onBiometricAuthenticated".equals(name)
                        && p.length == 1
                        && p[0] == int.class) {
                    hookOnBiometricAuthenticated(m);
                    hooked++;
                } else if ("onBiometricError".equals(name)
                        && p.length == 3
                        && p[0] == int.class
                        && p[1] == int.class
                        && p[2] == int.class) {
                    hookOnBiometricError(m);
                    hooked++;
                } else if ("onDismissed".equals(name)
                        && p.length == 3
                        && p[0] == long.class
                        && p[1] == int.class
                        && p[2] == byte[].class) {
                    hookOnDismissed(m);
                    hooked++;
                } else if ("hideAuthenticationDialog".equals(name)
                        && p.length == 1
                        && p[0] == long.class) {
                    hookHideAuthenticationDialog(m);
                    hooked++;
                }
            }
            debugLog(Log.INFO, "AuthController hooked=" + hooked);
        } catch (Throwable t) {
            debugLog(Log.ERROR, "hookAuthController failed: " + t.getMessage());
        }
    }

    private void hookShowAuthenticationDialog(Method method) {
        method.setAccessible(true);
        hostModule.hook(method).intercept(chain -> {
            Object authController = null;
            int[] sensorIds = null;
            String opPkg = null;
            long requestId = -1L;
            String title = null;
            String subtitle = null;
            String desc = null;
            int[] faceSensorIds = null;
            FacePayConfig cfg = FacePayConfig.defaults();
            boolean silentMode = false;

            // 前置判定全量隔离异常：任何参数异常都安全降级为不静默，绝不影响宿主 proceed()
            try {
                authController = chain.getThisObject();
                Object promptObj = chain.getArg(0);
                Object receiverObj = chain.getArg(1);
                sensorIds = (chain.getArg(2) instanceof int[]) ? (int[]) chain.getArg(2) : null;
                boolean credentialAllowed = (chain.getArg(3) instanceof Boolean) && (Boolean) chain.getArg(3);
                boolean requireConfirmation = (chain.getArg(4) instanceof Boolean) && (Boolean) chain.getArg(4);
                opPkg = (chain.getArg(7) instanceof String) ? (String) chain.getArg(7) : null;
                requestId = (chain.getArg(8) instanceof Long) ? (Long) chain.getArg(8) : -1L;

                title = extractPromptText(promptObj, "getTitle");
                subtitle = extractPromptText(promptObj, "getSubtitle");
                desc = extractPromptText(promptObj, "getDescription");
                faceSensorIds = extractFaceSensorIds(authController);
                cfg = readCurrentConfig();

                silentMode = SilentDialogPolicy.shouldSilenceDialog(
                        sensorIds, faceSensorIds, credentialAllowed, requireConfirmation,
                        opPkg, title, subtitle, desc, cfg);

                synchronized (stateLock) {
                    if (silentMode) {
                        cancelSilentTimersLocked();
                        silentRequestId = requestId;
                        silentReceiver = receiverObj;
                        silentAuthControllerRef = new WeakReference<>(authController);
                        // 防线 3：无论状态机后续如何流转，独立硬看门狗到点必解锁
                        scheduleSilentHardWatchdogLocked(
                                requestId, SilentDialogPolicy.hardWatchdogTimeoutMs(cfg));
                    } else {
                        clearSilentSessionLocked();
                    }
                }
            } catch (Throwable t) {
                silentMode = false;
                synchronized (stateLock) {
                    clearSilentSessionLocked();
                }
                Log.w(TAG, "showAuthenticationDialog pre-hook err: " + t.getMessage());
            }

            Object ret;
            try {
                ret = chain.proceed();
            } catch (Throwable t) {
                if (silentMode) {
                    synchronized (stateLock) {
                        if (silentRequestId == requestId) {
                            clearSilentSessionLocked();
                        }
                    }
                }
                throw t;
            }

            try {
                ensureContextFromAuthController(authController);

                FacePayConfig effectiveCfg = silentMode
                        ? cfg.withTimeoutMs(SilentDialogPolicy.effectiveScanTimeoutMs(true, cfg))
                        : cfg;

                List<AuthStateMachine.Command> cmds;
                boolean pureFaceTriggered;
                synchronized (stateLock) {
                    cmds = stateMachine.onShowDialog(
                            requestId, sensorIds, faceSensorIds, opPkg, title, subtitle, desc, effectiveCfg);
                    pureFaceTriggered = !cmds.isEmpty() && stateMachine.isPureFaceSession();
                }

                if (!cmds.isEmpty()) {
                    Log.d(TAG, "showDialog triggered req=" + requestId
                            + " pkg=" + opPkg + " pureFace=" + pureFaceTriggered
                            + " silent=" + silentMode);
                    CameraFaceMonitor cam = cameraFaceMonitor;
                    if (cam != null) {
                        cam.onSourceAActivated();
                    }
                    dispatchIfReady(cmds, effectiveCfg);

                    if (!silentMode && pureFaceTriggered && cfg.hideNativeIconPureFace) {
                        scheduleHidePureFaceIcon(authController, requestId);
                    }
                } else if (silentMode) {
                    // 若状态机未启动（异常边缘场景），立刻撤销静默并关闭防悬空
                    closeSilentDialogOnMain(requestId, "not_started");
                }
            } catch (Throwable t) {
                Log.w(TAG, "showAuthenticationDialog post-hook err: " + t.getMessage());
                if (silentMode) {
                    closeSilentDialogOnMain(requestId, "hook_error");
                }
            }
            return ret;
        });
    }

    /**
     * 可选高级功能（默认关闭）：仅在命中 SilentDialogPolicy 五重红线时隐身系统底部原生弹窗，
     * 纯指纹 [1] / 需确认 / 允许设备凭据弹窗 100% 原样放行。
     */
    private void hookAuthContainerSilentLayout(ClassLoader cl) {
        try {
            Class<?> containerCls = cl.loadClass(AUTH_CONTAINER_CLS);
            Method target = null;
            for (Method m : containerCls.getDeclaredMethods()) {
                if (!"getLayoutParams".equals(m.getName())) continue;
                Class<?>[] p = m.getParameterTypes();
                if (p.length == 3
                        && p[0] == IBinder.class
                        && p[1] == CharSequence.class
                        && p[2] == boolean.class) {
                    target = m;
                    break;
                }
            }
            if (target == null) {
                debugLog(Log.WARN, "AuthContainerView.getLayoutParams not found");
                return;
            }
            target.setAccessible(true);
            hostModule.hook(target).intercept(chain -> {
                Object ret = chain.proceed();
                try {
                    if (ret instanceof WindowManager.LayoutParams) {
                        long dialogReqId = extractDialogRequestId(chain.getThisObject());
                        boolean isSilent;
                        synchronized (stateLock) {
                            isSilent = (silentRequestId >= 0L && dialogReqId == silentRequestId);
                        }
                        if (isSilent) {
                            WindowManager.LayoutParams lp = (WindowManager.LayoutParams) ret;
                            lp.flags &= ~WindowManager.LayoutParams.FLAG_DIM_BEHIND;
                            lp.dimAmount = 0f;
                            lp.alpha = 0f;
                            lp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                                    | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
                            lp.width = 1;
                            lp.height = 1;
                            Log.d(TAG, "AuthContainerView silenced via LayoutParams req=" + dialogReqId);
                        }
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "getLayoutParams hook err: " + t.getMessage());
                }
                return ret;
            });
            debugLog(Log.INFO, "AuthContainerView.getLayoutParams hooked");
        } catch (Throwable t) {
            debugLog(Log.WARN, "hookAuthContainerSilentLayout failed: " + t.getMessage());
        }
    }

    /** 静默模式（默认关）下阻断 UDFPS 屏下指纹光斑，全路径异常兜底回退原方法。 */
    private void hookSysuiReceiverProxy(ClassLoader cl) {
        try {
            Class<?> proxyCls = cl.loadClass(SYSUI_RECEIVER_PROXY_CLS);
            int hooked = 0;

            for (Method m : proxyCls.getDeclaredMethods()) {
                String name = m.getName();
                Class<?>[] p = m.getParameterTypes();
                if ("onDialogAnimatedIn".equals(name) && p.length == 1 && p[0] == boolean.class) {
                    m.setAccessible(true);
                    hostModule.hook(m).intercept(chain -> {
                        boolean isSilent = false;
                        try {
                            synchronized (stateLock) {
                                isSilent = (silentReceiver != null && chain.getThisObject() == silentReceiver);
                            }
                        } catch (Throwable ignored) {
                        }
                        if (isSilent) {
                            Log.d(TAG, "UDFPS guard #1: force onDialogAnimatedIn(false)");
                            return chain.proceed(new Object[]{Boolean.FALSE});
                        }
                        return chain.proceed();
                    });
                    hooked++;
                } else if ("onStartFingerprintNow".equals(name) && p.length == 0) {
                    m.setAccessible(true);
                    hostModule.hook(m).intercept(chain -> {
                        boolean isSilent = false;
                        try {
                            synchronized (stateLock) {
                                isSilent = (silentReceiver != null && chain.getThisObject() == silentReceiver);
                            }
                        } catch (Throwable ignored) {
                        }
                        if (isSilent) {
                            Log.d(TAG, "UDFPS guard #2b: blocked onStartFingerprintNow()");
                            return null;
                        }
                        return chain.proceed();
                    });
                    hooked++;
                }
            }
            debugLog(Log.INFO, "SysuiReceiverProxy hooked=" + hooked);
        } catch (Throwable t) {
            debugLog(Log.WARN, "hookSysuiReceiverProxy failed: " + t.getMessage());
        }
    }

    private void hookOnBiometricHelp(Method method) {
        method.setAccessible(true);
        hostModule.hook(method).intercept(chain -> {
            Object ret = chain.proceed();
            try {
                int modality = (chain.getArg(0) instanceof Integer) ? (Integer) chain.getArg(0) : -1;
                String msg = (chain.getArg(1) instanceof String) ? (String) chain.getArg(1) : null;
                FacePayConfig cfg = readCurrentConfig();
                List<AuthStateMachine.Command> cmds;
                synchronized (stateLock) {
                    cmds = stateMachine.onBiometricHelp(modality, msg);
                }
                dispatchIfReady(cmds, cfg);
            } catch (Throwable t) {
                Log.w(TAG, "onBiometricHelp hook err: " + t.getMessage());
            }
            return ret;
        });
    }

    private void hookOnBiometricAuthenticated(Method method) {
        method.setAccessible(true);
        hostModule.hook(method).intercept(chain -> {
            Object ret = chain.proceed();
            try {
                int modality = (chain.getArg(0) instanceof Integer) ? (Integer) chain.getArg(0) : -1;
                FacePayConfig cfg = readCurrentConfig();
                List<AuthStateMachine.Command> cmds;
                synchronized (stateLock) {
                    long activeId = stateMachine.getActiveRequestId();
                    if (activeId >= 0L && activeId == silentRequestId) {
                        cancelSilentFallbackLocked();
                        // 防线 3b：认证通过后若特定 ROM 仍未自动关闭隐身弹窗，2s 后强制兜底解锁
                        scheduleSilentPostAuthWatchdogLocked(activeId);
                    }
                    cmds = stateMachine.onBiometricAuthenticated(modality);
                }
                dispatchIfReady(cmds, cfg);
            } catch (Throwable t) {
                Log.w(TAG, "onBiometricAuthenticated hook err: " + t.getMessage());
            }
            return ret;
        });
    }

    private void hookOnBiometricError(Method method) {
        method.setAccessible(true);
        hostModule.hook(method).intercept(chain -> {
            Object ret = chain.proceed();
            try {
                int modality = (chain.getArg(0) instanceof Integer) ? (Integer) chain.getArg(0) : -1;
                int error = (chain.getArg(1) instanceof Integer) ? (Integer) chain.getArg(1) : -1;
                int vendor = (chain.getArg(2) instanceof Integer) ? (Integer) chain.getArg(2) : 0;
                FacePayConfig cfg = readCurrentConfig();
                List<AuthStateMachine.Command> cmds;
                SilentDialogPolicy.ErrorFallbackAction fallbackAction;
                long targetSilentId = -1L;
                synchronized (stateLock) {
                    long activeId = stateMachine.getActiveRequestId();
                    long effectiveSilentId = (activeId >= 0L && activeId == silentRequestId)
                            ? activeId : silentRequestId;
                    boolean isSilent = (effectiveSilentId >= 0L);
                    cmds = stateMachine.onBiometricError(modality, error, vendor);
                    fallbackAction = SilentDialogPolicy.evaluateErrorFallback(isSilent, modality, error);
                    if (fallbackAction == SilentDialogPolicy.ErrorFallbackAction.DELAYED_CLOSE_AFTER_SHAKE) {
                        targetSilentId = effectiveSilentId;
                        scheduleSilentFallbackLocked(effectiveSilentId, "error_" + error);
                    } else if (fallbackAction == SilentDialogPolicy.ErrorFallbackAction.IMMEDIATE_CLOSE) {
                        targetSilentId = effectiveSilentId;
                    }
                }
                if (fallbackAction == SilentDialogPolicy.ErrorFallbackAction.IMMEDIATE_CLOSE
                        && targetSilentId >= 0L) {
                    Log.d(TAG, "Silent immediate close on error=" + error
                            + " modality=" + modality + " req=" + targetSilentId);
                    closeSilentDialogOnMain(targetSilentId, "error_" + error);
                }
                dispatchIfReady(cmds, cfg);
            } catch (Throwable t) {
                Log.w(TAG, "onBiometricError hook err: " + t.getMessage());
            }
            return ret;
        });
    }

    private void hookOnDismissed(Method method) {
        method.setAccessible(true);
        hostModule.hook(method).intercept(chain -> {
            Object ret = chain.proceed();
            try {
                long requestId = (chain.getArg(0) instanceof Long) ? (Long) chain.getArg(0) : -1L;
                int reason = (chain.getArg(1) instanceof Integer) ? (Integer) chain.getArg(1) : -1;
                FacePayConfig cfg = readCurrentConfig();
                List<AuthStateMachine.Command> cmds;
                synchronized (stateLock) {
                    if (requestId == silentRequestId) {
                        clearSilentSessionLocked();
                    }
                    cmds = stateMachine.onDismissed(requestId, reason);
                }
                dispatchIfReady(cmds, cfg);
            } catch (Throwable t) {
                Log.w(TAG, "onDismissed hook err: " + t.getMessage());
            }
            return ret;
        });
    }

    private void hookHideAuthenticationDialog(Method method) {
        method.setAccessible(true);
        hostModule.hook(method).intercept(chain -> {
            Object ret = chain.proceed();
            try {
                long requestId = (chain.getArg(0) instanceof Long) ? (Long) chain.getArg(0) : -1L;
                FacePayConfig cfg = readCurrentConfig();
                List<AuthStateMachine.Command> cmds;
                synchronized (stateLock) {
                    if (requestId == silentRequestId) {
                        clearSilentSessionLocked();
                    }
                    cmds = stateMachine.onHideDialog(requestId);
                }
                dispatchIfReady(cmds, cfg);
            } catch (Throwable t) {
                Log.w(TAG, "hideAuthenticationDialog hook err: " + t.getMessage());
            }
            return ret;
        });
    }

    private void hookBiometricCallback(ClassLoader cl) {
        try {
            Class<?> cbCls = cl.loadClass(BIOMETRIC_CALLBACK_CLS);
            int hooked = 0;

            for (Method m : cbCls.getDeclaredMethods()) {
                if (m.getParameterCount() != 0) continue;
                String name = m.getName();
                if ("onStartDelayedFingerprintSensor".equals(name)) {
                    m.setAccessible(true);
                    hostModule.hook(m).intercept(chain -> {
                        boolean isSilent = false;
                        try {
                            long reqId = extractCallbackRequestId(chain.getThisObject());
                            synchronized (stateLock) {
                                isSilent = (silentRequestId >= 0L
                                        && reqId >= 0L
                                        && reqId == silentRequestId);
                            }
                        } catch (Throwable ignored) {
                        }
                        if (isSilent) {
                            Log.d(TAG, "UDFPS guard #2a: blocked onStartDelayedFingerprintSensor()");
                            return null;
                        }
                        return chain.proceed();
                    });
                    hooked++;
                } else if ("onButtonTryAgain".equals(name) || "onResumeAuthentication".equals(name)) {
                    m.setAccessible(true);
                    hostModule.hook(m).intercept(chain -> {
                        Object ret = chain.proceed();
                        try {
                            long reqId = extractCallbackRequestId(chain.getThisObject());
                            FacePayConfig cfg = readCurrentConfig();
                            List<AuthStateMachine.Command> cmds;
                            synchronized (stateLock) {
                                cmds = stateMachine.onRetryAuthentication(reqId);
                            }
                            dispatchIfReady(cmds, cfg);
                        } catch (Throwable t) {
                            Log.w(TAG, name + " hook err: " + t.getMessage());
                        }
                        return ret;
                    });
                    hooked++;
                } else if ("onUseDeviceCredential".equals(name)) {
                    m.setAccessible(true);
                    hostModule.hook(m).intercept(chain -> {
                        Object ret = chain.proceed();
                        try {
                            long reqId = extractCallbackRequestId(chain.getThisObject());
                            FacePayConfig cfg = readCurrentConfig();
                            List<AuthStateMachine.Command> cmds;
                            synchronized (stateLock) {
                                cmds = stateMachine.onUseDeviceCredential(reqId);
                            }
                            dispatchIfReady(cmds, cfg);
                        } catch (Throwable t) {
                            Log.w(TAG, "onUseDeviceCredential hook err: " + t.getMessage());
                        }
                        return ret;
                    });
                    hooked++;
                }
            }
            debugLog(Log.INFO, "BiometricCallback hooked=" + hooked);
        } catch (Throwable t) {
            debugLog(Log.WARN, "hookBiometricCallback failed: " + t.getMessage());
        }
    }

    // ───────────────────── 静默模式防死锁自动退场闭环 ─────────────────────

    private void scheduleSilentFallbackLocked(final long targetRequestId, final String reason) {
        cancelSilentFallbackLocked();
        pendingSilentFallbackRunnable = () -> closeSilentDialogOnMain(targetRequestId, reason);
        mainHandler.postDelayed(pendingSilentFallbackRunnable,
                AuthConstants.SILENT_FAIL_FALLBACK_DELAY_MS);
    }

    private void scheduleSilentHardWatchdogLocked(final long targetRequestId, long delayMs) {
        if (silentHardWatchdogRunnable != null) {
            mainHandler.removeCallbacks(silentHardWatchdogRunnable);
            silentHardWatchdogRunnable = null;
        }
        silentHardWatchdogRunnable = () -> closeSilentDialogOnMain(targetRequestId, "watchdog");
        mainHandler.postDelayed(silentHardWatchdogRunnable, Math.max(2500L, delayMs));
    }

    private void scheduleSilentPostAuthWatchdogLocked(final long targetRequestId) {
        if (silentPostAuthWatchdogRunnable != null) {
            mainHandler.removeCallbacks(silentPostAuthWatchdogRunnable);
            silentPostAuthWatchdogRunnable = null;
        }
        silentPostAuthWatchdogRunnable = () -> {
            // 若认证通过 2s 后弹窗仍未关闭（极端 ROM 忽略免确认），先尝试显形恢复再关闭防死锁
            Object authCtrl;
            synchronized (stateLock) {
                if (targetRequestId != silentRequestId) return;
                authCtrl = silentAuthControllerRef != null ? silentAuthControllerRef.get() : null;
            }
            if (authCtrl != null) {
                try {
                    Object curDialog = readField(authCtrl, "mCurrentDialog");
                    long curReqId = extractDialogRequestId(curDialog);
                    if (curDialog instanceof View && (curReqId < 0L || curReqId == targetRequestId)) {
                        restoreSilentDialogVisibility((View) curDialog);
                    }
                } catch (Throwable ignored) {
                }
            }
            synchronized (stateLock) {
                if (targetRequestId == silentRequestId) {
                    clearSilentSessionLocked();
                }
            }
        };
        mainHandler.postDelayed(silentPostAuthWatchdogRunnable, AuthConstants.SILENT_POST_AUTH_WATCHDOG_MS);
    }

    private void cancelSilentFallbackLocked() {
        if (pendingSilentFallbackRunnable != null) {
            mainHandler.removeCallbacks(pendingSilentFallbackRunnable);
            pendingSilentFallbackRunnable = null;
        }
    }

    private void cancelSilentTimersLocked() {
        cancelSilentFallbackLocked();
        if (silentHardWatchdogRunnable != null) {
            mainHandler.removeCallbacks(silentHardWatchdogRunnable);
            silentHardWatchdogRunnable = null;
        }
        if (silentPostAuthWatchdogRunnable != null) {
            mainHandler.removeCallbacks(silentPostAuthWatchdogRunnable);
            silentPostAuthWatchdogRunnable = null;
        }
    }

    private void clearSilentSessionLocked() {
        cancelSilentTimersLocked();
        silentRequestId = -1L;
        silentReceiver = null;
        silentAuthControllerRef = null;
    }

    /**
     * 主线程安全关闭静默弹窗：优先反射调 AuthController.closeDialog(2, reason)，
     * 若反射失败或不可用，则立即恢复弹窗可见与可触摸状态，100% 杜绝死锁。
     */
    private void closeSilentDialogOnMain(final long targetRequestId, final String reason) {
        Runnable task = () -> {
            Object authCtrl;
            synchronized (stateLock) {
                if (targetRequestId != silentRequestId) return;
                authCtrl = silentAuthControllerRef != null ? silentAuthControllerRef.get() : null;
                clearSilentSessionLocked();
            }
            if (authCtrl == null) return;
            Object curDialog = null;
            boolean closed = false;
            try {
                curDialog = readField(authCtrl, "mCurrentDialog");
                long curReqId = extractDialogRequestId(curDialog);
                if (curDialog != null && curReqId >= 0L && curReqId != targetRequestId) {
                    return;
                }
                Method closeM = authCtrl.getClass().getDeclaredMethod("closeDialog", int.class, String.class);
                closeM.setAccessible(true);
                closeM.invoke(authCtrl, AuthConstants.DISMISSED_REASON_NEGATIVE, reason);
                closed = true;
                Log.d(TAG, "AuthController.closeDialog(2, " + reason + ") invoked req=" + targetRequestId);
            } catch (Throwable t) {
                Log.w(TAG, "closeDialog fallback err: " + t.getMessage());
            }

            // 最终防死锁底线：若 closeDialog 反射失败，立刻将隐身弹窗显形还给用户
            if (!closed && curDialog instanceof View) {
                restoreSilentDialogVisibility((View) curDialog);
            }

            try {
                FacePayConfig cfg = readCurrentConfig();
                List<AuthStateMachine.Command> cmds;
                synchronized (stateLock) {
                    cmds = stateMachine.onDismissed(targetRequestId, AuthConstants.DISMISSED_REASON_NEGATIVE);
                }
                dispatchIfReady(cmds, cfg);
            } catch (Throwable ignored) {
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            task.run();
        } else {
            mainHandler.post(task);
        }
    }

    /** 将被隐身的 AuthContainerView 恢复可见与可点击，作为 closeDialog 失败的最终防死锁兜底。 */
    private void restoreSilentDialogVisibility(View dialogView) {
        try {
            if (dialogView == null || !dialogView.isAttachedToWindow()) return;
            ViewGroup.LayoutParams rawLp = dialogView.getLayoutParams();
            if (!(rawLp instanceof WindowManager.LayoutParams)) return;
            WindowManager.LayoutParams lp = (WindowManager.LayoutParams) rawLp;
            lp.alpha = 1f;
            lp.flags &= ~(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                    | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
            lp.width = WindowManager.LayoutParams.MATCH_PARENT;
            lp.height = WindowManager.LayoutParams.MATCH_PARENT;
            Context ctx = dialogView.getContext();
            WindowManager wm = ctx != null
                    ? (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE)
                    : null;
            if (wm != null) {
                wm.updateViewLayout(dialogView, lp);
            }
        } catch (Throwable ignored) {
        }
    }

    private void dispatchIfReady(List<AuthStateMachine.Command> cmds, FacePayConfig cfg) {
        if (cmds == null || cmds.isEmpty()) return;
        try {
            FaceRenderer r = ensureRendererAndMonitors(systemUiContext);
            if (r != null) {
                r.dispatch(cmds, cfg);
            }
        } catch (Throwable t) {
            Log.w(TAG, "dispatchIfReady err: " + t.getMessage());
        }
    }

    private static int[] extractFaceSensorIds(Object authController) {
        if (authController == null) {
            return new int[]{AuthConstants.DEFAULT_FACE_SENSOR_ID};
        }
        try {
            Object propsObj = readField(authController, "mFaceProps");
            if (propsObj instanceof List) {
                List<?> list = (List<?>) propsObj;
                List<Integer> ids = new ArrayList<>(list.size());
                for (Object item : list) {
                    if (item == null) continue;
                    try {
                        Field f = item.getClass().getField("sensorId");
                        ids.add(f.getInt(item));
                    } catch (Throwable ignored) {
                    }
                }
                if (!ids.isEmpty()) {
                    int[] arr = new int[ids.size()];
                    for (int i = 0; i < ids.size(); i++) {
                        arr[i] = ids.get(i);
                    }
                    return arr;
                }
            }
        } catch (Throwable ignored) {
        }
        return new int[]{AuthConstants.DEFAULT_FACE_SENSOR_ID};
    }

    private void scheduleHidePureFaceIcon(Object authController, final long requestId) {
        try {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                if (tryHidePureFaceIconIfStillValid(authController, requestId)) {
                    return;
                }
            }
            mainHandler.post(() -> {
                try {
                    if (!tryHidePureFaceIconIfStillValid(authController, requestId)) {
                        mainHandler.postDelayed(() -> {
                            try {
                                tryHidePureFaceIconIfStillValid(authController, requestId);
                            } catch (Throwable ignored) {
                            }
                        }, 80L);
                    }
                } catch (Throwable ignored) {
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private boolean tryHidePureFaceIconIfStillValid(Object authController, long requestId) {
        synchronized (stateLock) {
            AuthStateMachine.State st = stateMachine.getState();
            if (stateMachine.getActiveRequestId() != requestId
                    || !stateMachine.isPureFaceSession()
                    || (st != AuthStateMachine.State.DETECTING
                    && st != AuthStateMachine.State.FAIL_RETRYABLE)) {
                return true;
            }
        }
        try {
            Object dialogObj = readField(authController, "mCurrentDialog");
            if (!(dialogObj instanceof View)) return false;

            long dialogReqId = extractDialogRequestId(dialogObj);
            if (dialogReqId >= 0L && dialogReqId != requestId) {
                return true;
            }

            View dialogView = (View) dialogObj;
            int iconId = dialogView.getResources().getIdentifier(
                    "biometric_icon", "id", SYSTEMUI_PKG);
            if (iconId == 0) return true;
            View iconView = dialogView.findViewById(iconId);
            if (iconView == null) return false;

            FaceRenderer r = ensureRendererAndMonitors(dialogView.getContext());
            if (r != null) {
                r.hidePureFaceNativeIcon(iconView);
                return true;
            }
        } catch (Throwable t) {
            Log.w(TAG, "hide biometric_icon fail: " + t.getMessage());
        }
        return false;
    }

    private static long extractDialogRequestId(Object dialogObj) {
        if (dialogObj == null) return -1L;
        try {
            Method getReqId = dialogObj.getClass().getMethod("getRequestId");
            Object val = getReqId.invoke(dialogObj);
            if (val instanceof Long) {
                return (Long) val;
            }
        } catch (Throwable ignored) {
        }
        try {
            Object cfgObj = readField(dialogObj, "mConfig");
            if (cfgObj != null) {
                Object reqVal = readField(cfgObj, "mRequestId");
                if (reqVal instanceof Long) {
                    return (Long) reqVal;
                }
            }
        } catch (Throwable ignored) {
        }
        return -1L;
    }

    private static long extractCallbackRequestId(Object callbackObj) {
        if (callbackObj == null) return -1L;
        try {
            Object outer = readField(callbackObj, "this$0");
            return extractDialogRequestId(outer);
        } catch (Throwable ignored) {
        }
        return -1L;
    }

    private void ensureContextFromAuthController(Object authController) {
        if (systemUiContext != null || authController == null) return;
        Object ctx = readField(authController, "mContext");
        if (ctx instanceof Context) {
            ensureRendererAndMonitors((Context) ctx);
        }
    }

    private static String extractPromptText(Object promptObj, String getter) {
        if (promptObj == null) return null;
        try {
            Method m = promptObj.getClass().getMethod(getter);
            Object r = m.invoke(promptObj);
            return r instanceof CharSequence ? r.toString() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object readField(Object obj, String fieldName) {
        if (obj == null) return null;
        Class<?> c = obj.getClass();
        int guard = 0;
        while (c != null && guard++ < 6) {
            try {
                Field f = c.getDeclaredField(fieldName);
                f.setAccessible(true);
                return f.get(obj);
            } catch (NoSuchFieldException e) {
                c = c.getSuperclass();
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }

    private static Context tryReflectCurrentApplication() {
        try {
            Class<?> atCls = Class.forName("android.app.ActivityThread");
            Method curApp = atCls.getDeclaredMethod("currentApplication");
            curApp.setAccessible(true);
            Object app = curApp.invoke(null);
            if (app instanceof Context) {
                return (Context) app;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }
}
