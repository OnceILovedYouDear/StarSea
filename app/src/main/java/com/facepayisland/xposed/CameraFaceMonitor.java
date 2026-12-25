package com.facepayisland.xposed;

import android.app.ActivityManager;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;

import com.islandrelay.BuildConfig;
import com.facepayisland.core.CameraFaceCoordinator;
import com.facepayisland.core.FacePayConfig;
import com.facepayisland.core.NativeFacePayWhitelist;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 触发源 B：在 com.android.systemui 进程内零侵入监听「前置摄像头开关 + 顶层刷脸 Activity」。
 *
 * v1.1.0 性能与合规加固（停止未开前摄时高频查顶层页面）：
 * 1. 启动时绝不注册常驻 TaskStackChangeListeners，日常使用期间 0 次顶层 Activity 查询、0 IPC；
 * 2. 仅在受监控白名单支付应用真正打开前置摄像头（onCameraOpened）时，才查 1 次顶层页面
 *    并按需临时注册 TaskStackChangeListener（带 80ms 去抖合并），用于捕捉乱序到达或离顶瞬间收起；
 * 3. 前摄关闭、触发源 A 抢占、锁屏/息屏或超时结束时，立即反注册 TaskStackChangeListener 并清零定时器；
 * 4. 全路径补齐防御性异常捕获，确保在任何 ROM 差异下绝不向 SystemUI 抛出未捕获异常。
 */
public final class CameraFaceMonitor {

    private static final String TAG = BuildConfig.DEBUG ? "FacePayCamMon" : "System";
    private static final long TOP_REFRESH_DEBOUNCE_MS = 80L;

    public interface Host {
        FacePayConfig getCurrentConfig();
        boolean isSourceAIdle();
        void onCameraFaceStart(long sessionId, FacePayConfig config);
        void onCameraFaceStop(long sessionId, FacePayConfig config);
        void onKeyguardOrScreenOff();
    }

    private final Context appContext;
    private final ClassLoader hostClassLoader;
    private final Host host;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final CameraFaceCoordinator coordinator = new CameraFaceCoordinator();
    private final Object lock = new Object();

    private final Set<String> frontCameraIds = new HashSet<>();
    private CameraManager cameraManager;
    private KeyguardManager keyguardManager;
    private PowerManager powerManager;

    private FrontCameraCallback cameraCallback;
    private Object registeredTaskListener;
    private Object taskStackChangeListenersInstance;
    private BroadcastReceiver screenOffReceiver;
    private Runnable activeTimeoutRunnable;
    private Runnable fallbackPollRunnable;
    private Runnable pendingTopRefreshRunnable;
    private boolean started = false;

    public CameraFaceMonitor(Context systemUiContext, ClassLoader hostClassLoader, Host host) {
        this.appContext = systemUiContext.getApplicationContext() != null
                ? systemUiContext.getApplicationContext() : systemUiContext;
        this.hostClassLoader = hostClassLoader;
        this.host = host;
    }

    public void start() {
        runOnMainSafe(() -> {
            if (started) return;
            started = true;
            cameraManager = (CameraManager) appContext.getSystemService(Context.CAMERA_SERVICE);
            keyguardManager = (KeyguardManager) appContext.getSystemService(Context.KEYGUARD_SERVICE);
            powerManager = (PowerManager) appContext.getSystemService(Context.POWER_SERVICE);

            discoverFrontCameras();
            registerCameraCallback();
            registerScreenOffReceiver();
            // 关键：启动时绝不注册常驻 TaskStackChangeListener，仅在受监控前摄打开时按需挂接！
            Log.d(TAG, "CameraFaceMonitor started (on-demand task tracking), frontCams=" + frontCameraIds);
        });
    }

    public void stop() {
        runOnMainSafe(() -> {
            if (!started) return;
            started = false;
            cancelTimeout();
            cancelPendingTopRefresh();
            unregisterTaskStackListenerOnMain();
            synchronized (lock) {
                coordinator.forceReset();
            }
            if (cameraManager != null && cameraCallback != null) {
                try {
                    cameraManager.unregisterAvailabilityCallback(cameraCallback);
                } catch (Throwable ignored) {
                }
                cameraCallback = null;
            }
            if (screenOffReceiver != null) {
                try {
                    appContext.unregisterReceiver(screenOffReceiver);
                } catch (Throwable ignored) {
                }
                screenOffReceiver = null;
            }
        });
    }

    /** 触发源 A（BiometricPrompt）激活时同步抢占并收起触发源 B。 */
    public void onSourceAActivated() {
        runOnMainSafe(() -> {
            CameraFaceCoordinator.Action act;
            synchronized (lock) {
                act = coordinator.onSourceAActivated();
            }
            unregisterTaskStackListenerOnMain();
            cancelPendingTopRefresh();
            applyActionOnMain(act, safeGetConfig());
        });
    }

    /**
     * 纯静态判定：是否允许触发一次顶层页面查询。
     * 未打开受监控前摄且触发源 B 未激活时，永远返回 false（彻底消除日常高频查顶层）。
     */
    public static boolean shouldAllowTopActivityQuery(String openFrontCameraPkg, boolean coordinatorActive) {
        return coordinatorActive || (openFrontCameraPkg != null && !openFrontCameraPkg.isEmpty());
    }

    private boolean isTrackingNeededLocked() {
        return shouldAllowTopActivityQuery(coordinator.getOpenFrontCameraPkg(), coordinator.isActive());
    }

    private void discoverFrontCameras() {
        frontCameraIds.clear();
        if (cameraManager != null) {
            try {
                String[] ids = cameraManager.getCameraIdList();
                if (ids != null) {
                    for (String id : ids) {
                        try {
                            CameraCharacteristics chars = cameraManager.getCameraCharacteristics(id);
                            Integer facing = chars.get(CameraCharacteristics.LENS_FACING);
                            if (facing != null && facing == CameraCharacteristics.LENS_FACING_FRONT) {
                                frontCameraIds.add(id);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (frontCameraIds.isEmpty()) {
            frontCameraIds.add("1");
        }
    }

    private void registerCameraCallback() {
        if (cameraManager == null) return;
        cameraCallback = new FrontCameraCallback();
        try {
            cameraManager.registerAvailabilityCallback(cameraCallback, mainHandler);
        } catch (Throwable t) {
            Log.w(TAG, "registerAvailabilityCallback failed: " + t.getMessage());
        }
    }

    /** 按需注册 TaskStackChangeListener：仅在受监控应用打开前置摄像头期间挂载。 */
    private void ensureTaskStackListenerRegisteredOnMain() {
        if (!started || registeredTaskListener != null) return;
        ClassLoader cl = hostClassLoader != null ? hostClassLoader : appContext.getClassLoader();
        try {
            Class<?> mgrCls = cl.loadClass("com.android.systemui.shared.system.TaskStackChangeListeners");
            Class<?> listenerIface = cl.loadClass("com.android.systemui.shared.system.TaskStackChangeListener");
            Method getInst = mgrCls.getMethod("getInstance");
            Object mgr = getInst.invoke(null);
            if (mgr == null) return;

            Object proxy = Proxy.newProxyInstance(cl, new Class<?>[]{listenerIface}, (p, m, args) -> {
                try {
                    String n = m.getName();
                    if ("onTaskStackChanged".equals(n)
                            || "onTaskMovedToFront".equals(n)
                            || "onTaskRemoved".equals(n)) {
                        boolean needTrack;
                        synchronized (lock) {
                            needTrack = isTrackingNeededLocked();
                        }
                        if (needTrack) {
                            scheduleDebouncedTopRefresh();
                        }
                    } else if ("hashCode".equals(n)) {
                        return System.identityHashCode(p);
                    } else if ("equals".equals(n)) {
                        return args != null && args.length == 1 && args[0] == p;
                    } else if ("toString".equals(n)) {
                        return "TaskStackProxy";
                    }
                } catch (Throwable ignored) {
                }
                return null;
            });

            Method reg = mgrCls.getMethod("registerTaskStackListener", listenerIface);
            reg.invoke(mgr, proxy);
            taskStackChangeListenersInstance = mgr;
            registeredTaskListener = proxy;
            Log.d(TAG, "TaskStackChangeListeners registered on demand");
        } catch (Throwable t) {
            Log.w(TAG, "TaskStackChangeListeners register skipped: " + t.getMessage());
        }
    }

    /** 前摄关闭/会话结束时立即反注册，确保非刷脸期间 0 回调、0 IPC。 */
    private void unregisterTaskStackListenerOnMain() {
        cancelPendingTopRefresh();
        if (taskStackChangeListenersInstance != null && registeredTaskListener != null) {
            try {
                Method unreg = findSingleArgMethod(
                        taskStackChangeListenersInstance.getClass(),
                        "unregisterTaskStackListener");
                if (unreg != null) {
                    unreg.invoke(taskStackChangeListenersInstance, registeredTaskListener);
                }
            } catch (Throwable ignored) {
            }
        }
        registeredTaskListener = null;
        taskStackChangeListenersInstance = null;
    }

    private void scheduleDebouncedTopRefresh() {
        mainHandler.post(() -> {
            if (!started) return;
            if (pendingTopRefreshRunnable != null) {
                mainHandler.removeCallbacks(pendingTopRefreshRunnable);
            }
            pendingTopRefreshRunnable = () -> {
                pendingTopRefreshRunnable = null;
                refreshTopActivityIfNeededOnMain();
            };
            mainHandler.postDelayed(pendingTopRefreshRunnable, TOP_REFRESH_DEBOUNCE_MS);
        });
    }

    private void cancelPendingTopRefresh() {
        if (pendingTopRefreshRunnable != null) {
            mainHandler.removeCallbacks(pendingTopRefreshRunnable);
            pendingTopRefreshRunnable = null;
        }
    }

    private void registerScreenOffReceiver() {
        screenOffReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                try {
                    if (intent == null) return;
                    if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) {
                        runOnMainSafe(() -> {
                            CameraFaceCoordinator.Action a;
                            synchronized (lock) {
                                a = coordinator.onKeyguardOrScreenOff();
                            }
                            cancelTimeout();
                            unregisterTaskStackListenerOnMain();
                            try {
                                host.onKeyguardOrScreenOff();
                            } catch (Throwable ignored) {
                            }
                            applyActionOnMain(a, safeGetConfig());
                        });
                    }
                } catch (Throwable ignored) {
                }
            }
        };
        IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.registerReceiver(screenOffReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                appContext.registerReceiver(screenOffReceiver, filter);
            }
        } catch (Throwable ignored) {
        }
    }

    private void refreshTopActivityIfNeededOnMain() {
        try {
            boolean needTrack;
            synchronized (lock) {
                needTrack = isTrackingNeededLocked();
            }
            if (!needTrack) {
                // 前摄已关闭且会话非活跃：绝不调用 queryTopActivity()，顺带卸载监听
                unregisterTaskStackListenerOnMain();
                return;
            }
            ComponentName top = queryTopActivity();
            String pkg = top != null ? top.getPackageName() : null;
            String cls = top != null ? top.getClassName() : null;
            FacePayConfig cfg = safeGetConfig();
            CameraFaceCoordinator.Action act;
            synchronized (lock) {
                act = coordinator.onTopActivityChanged(
                        pkg, cls, safeIsSourceAIdle(), isKeyguardLocked(), isInteractive(), cfg);
            }
            applyActionOnMain(act, cfg);
        } catch (Throwable t) {
            Log.w(TAG, "refreshTopActivity err: " + t.getMessage());
        }
    }

    private void handleFrontCameraOpenedOnMain(String cameraId, String packageId) {
        try {
            if (cameraId == null || !frontCameraIds.contains(cameraId)) return;
            if (!NativeFacePayWhitelist.isMonitoredPackage(packageId)) {
                return;
            }
            FacePayConfig cfg = safeGetConfig();
            if (!cfg.enabled || !cfg.nativeCameraFaceEnabled || isKeyguardLocked() || !isInteractive()) {
                return;
            }
            // 仅在受监控应用开启前摄这一刻按需查 1 次顶层页，并临时挂接 TaskStack 监听离顶/乱序到达
            ComponentName top = queryTopActivity();
            String topPkg = top != null ? top.getPackageName() : null;
            String topCls = top != null ? top.getClassName() : null;

            CameraFaceCoordinator.Action act;
            boolean needTrack;
            synchronized (lock) {
                act = coordinator.onFrontCameraOpened(
                        cameraId, packageId, topPkg, topCls,
                        safeIsSourceAIdle(), isKeyguardLocked(), isInteractive(), cfg);
                needTrack = isTrackingNeededLocked();
            }
            if (needTrack) {
                ensureTaskStackListenerRegisteredOnMain();
            }
            applyActionOnMain(act, cfg);
        } catch (Throwable t) {
            Log.w(TAG, "handleFrontCameraOpened err: " + t.getMessage());
        }
    }

    private void handleFrontCameraClosedOnMain(String cameraId) {
        try {
            if (cameraId == null || !frontCameraIds.contains(cameraId)) return;
            CameraFaceCoordinator.Action act;
            boolean needTrack;
            synchronized (lock) {
                act = coordinator.onFrontCameraClosed(cameraId);
                needTrack = isTrackingNeededLocked();
            }
            if (!needTrack) {
                unregisterTaskStackListenerOnMain();
            }
            applyActionOnMain(act, safeGetConfig());
        } catch (Throwable t) {
            Log.w(TAG, "handleFrontCameraClosed err: " + t.getMessage());
        }
    }

    private void applyActionOnMain(CameraFaceCoordinator.Action act, FacePayConfig cfg) {
        if (act == null || act.type == CameraFaceCoordinator.ActionType.NONE) return;
        try {
            if (act.type == CameraFaceCoordinator.ActionType.START_SCAN) {
                Log.d(TAG, "SourceB START_SCAN sid=" + act.sessionId + " pkg=" + act.packageName);
                scheduleTimeout(act.sessionId, cfg != null ? cfg.timeoutMs : 8000L);
                if (registeredTaskListener == null) {
                    startFallbackTopPoll();
                }
                host.onCameraFaceStart(act.sessionId, cfg);
            } else if (act.type == CameraFaceCoordinator.ActionType.STOP_GRACEFUL) {
                Log.d(TAG, "SourceB STOP_GRACEFUL sid=" + act.sessionId + " reason=" + act.reason);
                cancelTimeout();
                stopFallbackTopPoll();
                boolean stillNeedTrack;
                synchronized (lock) {
                    stillNeedTrack = isTrackingNeededLocked();
                }
                if (!stillNeedTrack) {
                    unregisterTaskStackListenerOnMain();
                }
                host.onCameraFaceStop(act.sessionId, cfg);
            }
        } catch (Throwable t) {
            Log.w(TAG, "applyAction err: " + t.getMessage());
        }
    }

    private void scheduleTimeout(long sessionId, long timeoutMs) {
        cancelTimeout();
        long delay = Math.max(2000L, timeoutMs);
        activeTimeoutRunnable = () -> {
            activeTimeoutRunnable = null;
            try {
                CameraFaceCoordinator.Action act;
                synchronized (lock) {
                    act = coordinator.onTimeout(sessionId);
                }
                applyActionOnMain(act, safeGetConfig());
            } catch (Throwable ignored) {
            }
        };
        mainHandler.postDelayed(activeTimeoutRunnable, delay);
    }

    private void cancelTimeout() {
        stopFallbackTopPoll();
        if (activeTimeoutRunnable != null) {
            mainHandler.removeCallbacks(activeTimeoutRunnable);
            activeTimeoutRunnable = null;
        }
    }

    /** 仅当系统不支持 TaskStackChangeListener 且当前确实处于活跃刷脸态时启用短时兜底轮询。 */
    private void startFallbackTopPoll() {
        stopFallbackTopPoll();
        fallbackPollRunnable = new Runnable() {
            @Override
            public void run() {
                try {
                    if (!started) return;
                    boolean stillActive;
                    synchronized (lock) {
                        stillActive = coordinator.isActive();
                    }
                    if (!stillActive) {
                        fallbackPollRunnable = null;
                        return;
                    }
                    refreshTopActivityIfNeededOnMain();
                    synchronized (lock) {
                        stillActive = coordinator.isActive();
                    }
                    if (stillActive && fallbackPollRunnable == this) {
                        mainHandler.postDelayed(this, 250L);
                    }
                } catch (Throwable ignored) {
                    fallbackPollRunnable = null;
                }
            }
        };
        mainHandler.postDelayed(fallbackPollRunnable, 250L);
    }

    private void stopFallbackTopPoll() {
        if (fallbackPollRunnable != null) {
            mainHandler.removeCallbacks(fallbackPollRunnable);
            fallbackPollRunnable = null;
        }
    }

    private FacePayConfig safeGetConfig() {
        try {
            FacePayConfig c = host.getCurrentConfig();
            return c == null ? FacePayConfig.defaults() : c;
        } catch (Throwable ignored) {
            return FacePayConfig.defaults();
        }
    }

    private boolean safeIsSourceAIdle() {
        try {
            return host.isSourceAIdle();
        } catch (Throwable ignored) {
            return true;
        }
    }

    private boolean isKeyguardLocked() {
        try {
            return keyguardManager != null && keyguardManager.isKeyguardLocked();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private boolean isInteractive() {
        try {
            return powerManager == null || powerManager.isInteractive();
        } catch (Throwable ignored) {
            return true;
        }
    }

    private void runOnMainSafe(Runnable r) {
        Runnable wrapped = () -> {
            try {
                r.run();
            } catch (Throwable t) {
                Log.w(TAG, "cam monitor main err: " + t.getMessage());
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            wrapped.run();
        } else {
            mainHandler.post(wrapped);
        }
    }

    /** 主动拉取当前顶层 Activity（仅在前摄已打开时按需调用）。 */
    private static ComponentName queryTopActivity() {
        try {
            Class<?> atmCls = Class.forName("android.app.ActivityTaskManager");
            try {
                Method getInst = atmCls.getMethod("getInstance");
                Object atm = getInst.invoke(null);
                if (atm != null) {
                    Method getTasks = atmCls.getMethod("getTasks", int.class);
                    Object listObj = getTasks.invoke(atm, 1);
                    if (listObj instanceof List) {
                        List<?> tasks = (List<?>) listObj;
                        if (!tasks.isEmpty()) {
                            Object first = tasks.get(0);
                            if (first instanceof ActivityManager.RunningTaskInfo) {
                                return ((ActivityManager.RunningTaskInfo) first).topActivity;
                            }
                            ComponentName cn = readTopActivityField(first);
                            if (cn != null) return cn;
                        }
                    }
                }
            } catch (Throwable ignored) {
            }

            Method getSvc = atmCls.getMethod("getService");
            Object svc = getSvc.invoke(null);
            if (svc != null) {
                Method getFocused = svc.getClass().getMethod("getFocusedRootTaskInfo");
                Object info = getFocused.invoke(svc);
                return readTopActivityField(info);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static ComponentName readTopActivityField(Object taskInfo) {
        if (taskInfo == null) return null;
        try {
            Field f = taskInfo.getClass().getField("topActivity");
            Object v = f.get(taskInfo);
            if (v instanceof ComponentName) {
                return (ComponentName) v;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Method findSingleArgMethod(Class<?> cls, String name) {
        for (Method m : cls.getMethods()) {
            if (name.equals(m.getName()) && m.getParameterCount() == 1) {
                return m;
            }
        }
        return null;
    }

    Set<String> getFrontCameraIdsSnapshot() {
        return Collections.unmodifiableSet(new HashSet<>(frontCameraIds));
    }

    private final class FrontCameraCallback extends CameraManager.AvailabilityCallback {

        public void onCameraOpened(String cameraId, String packageId) {
            runOnMainSafe(() -> handleFrontCameraOpenedOnMain(cameraId, packageId));
        }

        public void onCameraClosed(String cameraId) {
            runOnMainSafe(() -> handleFrontCameraClosedOnMain(cameraId));
        }

        @Override
        public void onCameraUnavailable(String cameraId) {
            // 仅作占位，真实包名由 onCameraOpened 提供
        }

        @Override
        public void onCameraAvailable(String cameraId) {
            runOnMainSafe(() -> handleFrontCameraClosedOnMain(cameraId));
        }
    }
}
