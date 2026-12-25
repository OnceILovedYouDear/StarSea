package com.facepayisland.ui;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;

import com.islandrelay.BuildConfig;
import com.facepayisland.core.AuthConstants;
import com.facepayisland.core.AuthStateMachine;
import com.facepayisland.core.FacePayConfig;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * 合规双引擎人脸动效渲染编排器（v1.1.0）：
 * - 引擎 1：星河岛官方公开 SDK 0.1.3（OfficialIslandIpcClient → 本应用 OfficialIslandClient），
 *   全程后台线程非阻塞调用，内置 10s 失败冷却缓存，零星流内部逆向；
 * - 引擎 2：纯系统 DisplayCutout 独立自绘 60/120fps Face ID 动效卡片（OverlayController）；
 * - 支持三种用户可选模式：OFFICIAL_SDK_WITH_FALLBACK（默认）/ OFFICIAL_SDK_ONLY / OVERLAY_ONLY。
 */
public final class CompositeFaceRenderer implements FaceRenderer {

    private static final String TAG = BuildConfig.DEBUG ? "FacePayRenderer" : "System";

    private enum ActiveBackend {
        NONE,
        OFFICIAL_SDK_PENDING,
        OFFICIAL_SDK,
        OVERLAY
    }

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final OfficialIslandIpcClient officialSdkIpc;
    private final OverlayController overlayController;
    private final OverlayController.SessionEventSink sink;

    private ActiveBackend sourceABackend = ActiveBackend.NONE;
    private long sourceASessionId = -1L;

    private ActiveBackend cameraBackend = ActiveBackend.NONE;
    private long cameraSessionId = -1L;

    private Runnable sourceATimeoutTask;
    private Runnable sourceAOutroTask;

    public CompositeFaceRenderer(Context systemUiContext, OverlayController.SessionEventSink sink) {
        this.sink = sink;
        this.officialSdkIpc = new OfficialIslandIpcClient(systemUiContext);
        this.overlayController = new OverlayController(systemUiContext, createOverlayProxySink());
    }

    static boolean isCameraFaceSessionId(long requestId) {
        return requestId >= AuthConstants.CAMERA_FACE_SESSION_BASE;
    }

    static List<AuthStateMachine.Command> buildCameraOverlayStopCommands(long sessionId) {
        return Arrays.asList(
                AuthStateMachine.Command.dismissImmediate(sessionId, "camera_face_stop"),
                AuthStateMachine.Command.scheduleTimeout(sessionId, AuthConstants.DISMISS_SAFETY_TIMEOUT_MS)
        );
    }

    static List<AuthStateMachine.Command> buildCameraOverlayCleanupCommands(long sessionId) {
        return Arrays.asList(
                AuthStateMachine.Command.cancelTimeout(sessionId),
                AuthStateMachine.Command.removeOverlay(sessionId)
        );
    }

    enum OverlaySinkRoute {
        FORWARD_TO_SOURCE_A,
        REMOVE_CAMERA_OVERLAY,
        IGNORE_STALE_CAMERA
    }

    static OverlaySinkRoute routeOverlayEvent(long requestId,
                                              boolean sourceAUsingOverlay,
                                              boolean cameraUsingOverlay,
                                              long activeCameraSessionId) {
        if (!isCameraFaceSessionId(requestId)) {
            return OverlaySinkRoute.FORWARD_TO_SOURCE_A;
        }
        if (sourceAUsingOverlay) {
            return OverlaySinkRoute.IGNORE_STALE_CAMERA;
        }
        if (cameraUsingOverlay && activeCameraSessionId >= 0L && activeCameraSessionId != requestId) {
            return OverlaySinkRoute.IGNORE_STALE_CAMERA;
        }
        return OverlaySinkRoute.REMOVE_CAMERA_OVERLAY;
    }

    private OverlayController.SessionEventSink createOverlayProxySink() {
        return new OverlayController.SessionEventSink() {
            @Override
            public void onTimeoutFired(long requestId) {
                OverlaySinkRoute route = routeOverlayEvent(
                        requestId,
                        sourceABackend == ActiveBackend.OVERLAY,
                        cameraBackend == ActiveBackend.OVERLAY,
                        cameraSessionId);
                if (route == OverlaySinkRoute.FORWARD_TO_SOURCE_A) {
                    sink.onTimeoutFired(requestId);
                } else if (route == OverlaySinkRoute.REMOVE_CAMERA_OVERLAY) {
                    cleanupCameraOverlayOnMain(requestId);
                }
            }

            @Override
            public void onSuccessAnimFinished(long requestId) {
                OverlaySinkRoute route = routeOverlayEvent(
                        requestId,
                        sourceABackend == ActiveBackend.OVERLAY,
                        cameraBackend == ActiveBackend.OVERLAY,
                        cameraSessionId);
                if (route == OverlaySinkRoute.FORWARD_TO_SOURCE_A) {
                    sink.onSuccessAnimFinished(requestId);
                } else if (route == OverlaySinkRoute.REMOVE_CAMERA_OVERLAY) {
                    cleanupCameraOverlayOnMain(requestId);
                }
            }

            @Override
            public void onDismissAnimFinished(long requestId) {
                OverlaySinkRoute route = routeOverlayEvent(
                        requestId,
                        sourceABackend == ActiveBackend.OVERLAY,
                        cameraBackend == ActiveBackend.OVERLAY,
                        cameraSessionId);
                if (route == OverlaySinkRoute.FORWARD_TO_SOURCE_A) {
                    sink.onDismissAnimFinished(requestId);
                } else if (route == OverlaySinkRoute.REMOVE_CAMERA_OVERLAY) {
                    cleanupCameraOverlayOnMain(requestId);
                }
            }
        };
    }

    private void cleanupCameraOverlayOnMain(long sessionId) {
        if (cameraBackend == ActiveBackend.OVERLAY && cameraSessionId == sessionId) {
            cameraBackend = ActiveBackend.NONE;
            cameraSessionId = -1L;
        }
        overlayController.dispatch(buildCameraOverlayCleanupCommands(sessionId), FacePayConfig.defaults());
    }

    @Override
    public void dispatch(List<AuthStateMachine.Command> commands, FacePayConfig config) {
        if (commands == null || commands.isEmpty()) return;
        final FacePayConfig cfg = config == null ? FacePayConfig.defaults() : config;
        runOnMain(() -> {
            for (AuthStateMachine.Command cmd : commands) {
                try {
                    handleSourceACommandOnMain(cmd, cfg);
                } catch (Throwable t) {
                    Log.w(TAG, "handleSourceACommand err: " + t.getMessage());
                }
            }
        });
    }

    @Override
    public void hidePureFaceNativeIcon(View iconView) {
        overlayController.hidePureFaceNativeIcon(iconView);
    }

    @Override
    public void startNativeCameraScan(long sessionId, FacePayConfig config) {
        final FacePayConfig cfg = config == null ? FacePayConfig.defaults() : config;
        runOnMain(() -> {
            stopNativeCameraScanInternal(cameraSessionId, cfg);

            if (cfg.renderMode == FacePayConfig.RenderMode.OVERLAY_ONLY) {
                startCameraOverlayOnMain(sessionId, cfg);
                return;
            }

            // 优先通过星河岛官方公开 SDK 0.1.3 后台异步投递
            cameraBackend = ActiveBackend.OFFICIAL_SDK_PENDING;
            cameraSessionId = sessionId;
            officialSdkIpc.startAsync(sessionId, "支付面容识别中", cfg.timeoutMs, (accepted, state) ->
                    runOnMain(() -> {
                        if (cameraSessionId != sessionId
                                || cameraBackend != ActiveBackend.OFFICIAL_SDK_PENDING) {
                            if (accepted) {
                                // 会话已结束或已被新会话替换，补发收起避免卡片滞留
                                officialSdkIpc.sendEventAsync(
                                        AuthConstants.BRIDGE_METHOD_DISMISS, sessionId, null, 0L);
                            }
                            return;
                        }
                        if (accepted) {
                            cameraBackend = ActiveBackend.OFFICIAL_SDK;
                            Log.d(TAG, "SourceB started via OFFICIAL_SDK sid=" + sessionId);
                        } else if (cfg.renderMode == FacePayConfig.RenderMode.OFFICIAL_SDK_WITH_FALLBACK) {
                            Log.d(TAG, "SourceB OFFICIAL_SDK fallback(" + state + ") -> OVERLAY");
                            startCameraOverlayOnMain(sessionId, cfg);
                        } else {
                            cameraBackend = ActiveBackend.NONE;
                            cameraSessionId = -1L;
                        }
                    }));
        });
    }

    private void startCameraOverlayOnMain(long sessionId, FacePayConfig cfg) {
        cameraBackend = ActiveBackend.OVERLAY;
        cameraSessionId = sessionId;
        overlayController.dispatch(
                Collections.singletonList(
                        AuthStateMachine.Command.showDetecting(sessionId, false, "native_camera")),
                cfg);
    }

    @Override
    public void stopNativeCameraScan(long sessionId, FacePayConfig config) {
        final FacePayConfig cfg = config == null ? FacePayConfig.defaults() : config;
        runOnMain(() -> stopNativeCameraScanInternal(sessionId, cfg));
    }

    @Override
    public void onKeyguardOrScreenOff() {
        runOnMain(() -> {
            cancelSourceATimeout();
            cancelSourceAOutro();
            if (isSdkBackend(sourceABackend)) {
                officialSdkIpc.sendEventAsync(
                        AuthConstants.BRIDGE_METHOD_DISMISS, sourceASessionId, null, 0L);
                sourceABackend = ActiveBackend.NONE;
                sourceASessionId = -1L;
            }
            if (isSdkBackend(cameraBackend)) {
                officialSdkIpc.sendEventAsync(
                        AuthConstants.BRIDGE_METHOD_DISMISS, cameraSessionId, null, 0L);
                cameraBackend = ActiveBackend.NONE;
                cameraSessionId = -1L;
            } else if (cameraBackend == ActiveBackend.OVERLAY) {
                cameraBackend = ActiveBackend.NONE;
                cameraSessionId = -1L;
            }
            overlayController.forceCleanup();
        });
    }

    @Override
    public void forceCleanup() {
        runOnMain(() -> {
            cancelSourceATimeout();
            cancelSourceAOutro();
            if (isSdkBackend(sourceABackend)) {
                officialSdkIpc.sendEventAsync(
                        AuthConstants.BRIDGE_METHOD_DISMISS, sourceASessionId, null, 0L);
            }
            if (isSdkBackend(cameraBackend)) {
                officialSdkIpc.sendEventAsync(
                        AuthConstants.BRIDGE_METHOD_DISMISS, cameraSessionId, null, 0L);
            }
            officialSdkIpc.resetCooldown();
            sourceABackend = ActiveBackend.NONE;
            sourceASessionId = -1L;
            cameraBackend = ActiveBackend.NONE;
            cameraSessionId = -1L;
            overlayController.forceCleanup();
        });
    }

    private void stopNativeCameraScanInternal(long sessionId, FacePayConfig cfg) {
        if (cameraBackend == ActiveBackend.NONE) return;
        if (sessionId >= 0L && cameraSessionId >= 0L && sessionId != cameraSessionId) return;

        long sid = cameraSessionId;
        ActiveBackend prev = cameraBackend;
        cameraBackend = ActiveBackend.NONE;
        cameraSessionId = -1L;

        if (isSdkBackend(prev)) {
            officialSdkIpc.sendEventAsync(AuthConstants.BRIDGE_METHOD_DISMISS, sid, null, 0L);
        } else if (prev == ActiveBackend.OVERLAY) {
            overlayController.dispatch(buildCameraOverlayStopCommands(sid), cfg);
        }
    }

    private void handleSourceACommandOnMain(AuthStateMachine.Command cmd, FacePayConfig cfg) {
        switch (cmd.type) {
            case SHOW_DETECTING:
                startSourceADetectingOnMain(cmd, cfg);
                break;

            case SHOW_HELP:
                if (sourceABackend == ActiveBackend.OFFICIAL_SDK) {
                    officialSdkIpc.sendEventAsync(
                            AuthConstants.BRIDGE_METHOD_HELP, cmd.requestId, cmd.message, cfg.timeoutMs);
                } else if (sourceABackend == ActiveBackend.OVERLAY) {
                    overlayController.dispatch(Collections.singletonList(cmd), cfg);
                }
                break;

            case SHOW_SUCCESS:
                if (isSdkBackend(sourceABackend)) {
                    final long sid = cmd.requestId;
                    officialSdkIpc.sendEventAsync(
                            AuthConstants.BRIDGE_METHOD_SUCCESS, sid, null, 0L);
                    scheduleSourceAOutro(AuthConstants.OFFICIAL_SDK_OUTRO_RESET_MS, () -> {
                        if (sourceASessionId == sid && isSdkBackend(sourceABackend)) {
                            sourceABackend = ActiveBackend.NONE;
                            sourceASessionId = -1L;
                        }
                        sink.onSuccessAnimFinished(sid);
                    });
                } else if (sourceABackend == ActiveBackend.OVERLAY) {
                    overlayController.dispatch(Collections.singletonList(cmd), cfg);
                } else {
                    postSuccessFinished(cmd.requestId);
                }
                break;

            case SHOW_FAIL_RETRYABLE:
                if (sourceABackend == ActiveBackend.OFFICIAL_SDK) {
                    officialSdkIpc.sendEventAsync(
                            AuthConstants.BRIDGE_METHOD_FAIL_RETRY,
                            cmd.requestId, "请正对屏幕重试", cfg.timeoutMs);
                } else if (sourceABackend == ActiveBackend.OVERLAY) {
                    overlayController.dispatch(Collections.singletonList(cmd), cfg);
                }
                break;

            case RESUME_DETECTING:
                if (isSdkBackend(sourceABackend)) {
                    officialSdkIpc.startAsync(
                            cmd.requestId, "正在重新识别面容", cfg.timeoutMs, (accepted, state) -> {
                                if (!accepted && cfg.renderMode == FacePayConfig.RenderMode.OFFICIAL_SDK_WITH_FALLBACK) {
                                    runOnMain(() -> {
                                        if (sourceASessionId == cmd.requestId && isSdkBackend(sourceABackend)) {
                                            sourceABackend = ActiveBackend.OVERLAY;
                                            overlayController.dispatch(
                                                    Collections.singletonList(
                                                            AuthStateMachine.Command.showDetecting(
                                                                    cmd.requestId, false, "retry_fallback")),
                                                    cfg);
                                        }
                                    });
                                }
                            });
                } else if (sourceABackend == ActiveBackend.OVERLAY) {
                    overlayController.dispatch(Collections.singletonList(cmd), cfg);
                }
                break;

            case SHAKE_THEN_DISMISS:
                if (isSdkBackend(sourceABackend)) {
                    final long sid = cmd.requestId;
                    officialSdkIpc.sendEventAsync(
                            AuthConstants.BRIDGE_METHOD_FAIL_DISMISS, sid, null, 0L);
                    scheduleSourceAOutro(AuthConstants.OFFICIAL_SDK_OUTRO_RESET_MS, () -> {
                        if (sourceASessionId == sid && isSdkBackend(sourceABackend)) {
                            sourceABackend = ActiveBackend.NONE;
                            sourceASessionId = -1L;
                        }
                        sink.onDismissAnimFinished(sid);
                    });
                } else if (sourceABackend == ActiveBackend.OVERLAY) {
                    overlayController.dispatch(Collections.singletonList(cmd), cfg);
                } else {
                    postDismissFinished(cmd.requestId);
                }
                break;

            case DISMISS_SILENT:
            case DISMISS_IMMEDIATE:
                if (isSdkBackend(sourceABackend)) {
                    cancelSourceAOutro();
                    officialSdkIpc.sendEventAsync(
                            AuthConstants.BRIDGE_METHOD_DISMISS, cmd.requestId, null, 0L);
                    sourceABackend = ActiveBackend.NONE;
                    sourceASessionId = -1L;
                    postDismissFinished(cmd.requestId);
                } else if (sourceABackend == ActiveBackend.OVERLAY) {
                    overlayController.dispatch(Collections.singletonList(cmd), cfg);
                } else {
                    postDismissFinished(cmd.requestId);
                }
                break;

            case REMOVE_OVERLAY:
                cancelSourceAOutro();
                if (isSdkBackend(sourceABackend)) {
                    if (sourceASessionId == cmd.requestId) {
                        officialSdkIpc.sendEventAsync(
                                AuthConstants.BRIDGE_METHOD_DISMISS, cmd.requestId, null, 0L);
                    }
                    sourceABackend = ActiveBackend.NONE;
                    sourceASessionId = -1L;
                }
                overlayController.dispatch(Collections.singletonList(cmd), cfg);
                if (sourceABackend == ActiveBackend.OVERLAY) {
                    sourceABackend = ActiveBackend.NONE;
                    sourceASessionId = -1L;
                }
                break;

            case SCHEDULE_TIMEOUT:
                if (isSdkBackend(sourceABackend)) {
                    scheduleSourceATimeout(cmd.requestId, cmd.delayMs);
                } else {
                    cancelSourceATimeout();
                    overlayController.dispatch(Collections.singletonList(cmd), cfg);
                }
                break;

            case CANCEL_TIMEOUT:
                cancelSourceATimeout();
                overlayController.dispatch(Collections.singletonList(cmd), cfg);
                break;

            default:
                break;
        }
    }

    private void startSourceADetectingOnMain(AuthStateMachine.Command cmd, FacePayConfig cfg) {
        // 触发源 A 拥有绝对高优先级：同步清理触发源 B
        if (cameraBackend != ActiveBackend.NONE) {
            stopNativeCameraScanInternal(cameraSessionId, cfg);
        }
        if (isSdkBackend(sourceABackend) && sourceASessionId != cmd.requestId) {
            officialSdkIpc.sendEventAsync(
                    AuthConstants.BRIDGE_METHOD_DISMISS, sourceASessionId, null, 0L);
        }
        cancelSourceATimeout();
        cancelSourceAOutro();

        if (cfg.renderMode == FacePayConfig.RenderMode.OVERLAY_ONLY) {
            startSourceAOverlayOnMain(cmd, cfg);
            return;
        }

        final long sid = cmd.requestId;
        sourceABackend = ActiveBackend.OFFICIAL_SDK_PENDING;
        sourceASessionId = sid;

        officialSdkIpc.startAsync(sid, "正在进行面容识别", cfg.timeoutMs, (accepted, state) ->
                runOnMain(() -> {
                    if (sourceASessionId != sid
                            || sourceABackend != ActiveBackend.OFFICIAL_SDK_PENDING) {
                        if (accepted) {
                            officialSdkIpc.sendEventAsync(
                                    AuthConstants.BRIDGE_METHOD_DISMISS, sid, null, 0L);
                        }
                        return;
                    }
                    if (accepted) {
                        sourceABackend = ActiveBackend.OFFICIAL_SDK;
                        Log.d(TAG, "SourceA started via OFFICIAL_SDK req=" + sid);
                    } else if (cfg.renderMode == FacePayConfig.RenderMode.OFFICIAL_SDK_WITH_FALLBACK) {
                        Log.d(TAG, "SourceA OFFICIAL_SDK fallback(" + state + ") -> OVERLAY");
                        startSourceAOverlayOnMain(cmd, cfg);
                    } else {
                        sourceABackend = ActiveBackend.NONE;
                        sourceASessionId = -1L;
                    }
                }));
    }

    private void startSourceAOverlayOnMain(AuthStateMachine.Command cmd, FacePayConfig cfg) {
        sourceABackend = ActiveBackend.OVERLAY;
        sourceASessionId = cmd.requestId;
        overlayController.dispatch(Collections.singletonList(cmd), cfg);
    }

    private static boolean isSdkBackend(ActiveBackend backend) {
        return backend == ActiveBackend.OFFICIAL_SDK || backend == ActiveBackend.OFFICIAL_SDK_PENDING;
    }

    private void scheduleSourceATimeout(long requestId, long delayMs) {
        cancelSourceATimeout();
        long safeDelay = Math.max(500L, delayMs);
        sourceATimeoutTask = () -> {
            sourceATimeoutTask = null;
            try {
                sink.onTimeoutFired(requestId);
            } catch (Throwable ignored) {
            }
        };
        mainHandler.postDelayed(sourceATimeoutTask, safeDelay);
    }

    private void cancelSourceATimeout() {
        if (sourceATimeoutTask != null) {
            mainHandler.removeCallbacks(sourceATimeoutTask);
            sourceATimeoutTask = null;
        }
    }

    private void scheduleSourceAOutro(long delayMs, Runnable action) {
        cancelSourceAOutro();
        sourceAOutroTask = () -> {
            sourceAOutroTask = null;
            try {
                action.run();
            } catch (Throwable ignored) {
            }
        };
        mainHandler.postDelayed(sourceAOutroTask, Math.max(200L, delayMs));
    }

    private void cancelSourceAOutro() {
        if (sourceAOutroTask != null) {
            mainHandler.removeCallbacks(sourceAOutroTask);
            sourceAOutroTask = null;
        }
    }

    private void postSuccessFinished(long sid) {
        mainHandler.post(() -> {
            try {
                sink.onSuccessAnimFinished(sid);
            } catch (Throwable ignored) {
            }
        });
    }

    private void postDismissFinished(long sid) {
        mainHandler.post(() -> {
            try {
                sink.onDismissAnimFinished(sid);
            } catch (Throwable ignored) {
            }
        });
    }

    private void runOnMain(Runnable r) {
        Runnable safe = () -> {
            try {
                r.run();
            } catch (Throwable t) {
                Log.w(TAG, "renderer main task err: " + t.getMessage());
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            safe.run();
        } else {
            mainHandler.post(safe);
        }
    }
}
