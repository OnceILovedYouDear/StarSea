package com.facepayisland.ui;

import com.facepayisland.core.AuthConstants;
import com.facepayisland.core.AuthStateMachine;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * CompositeFaceRenderer 代理 Sink 路由与触发源 B 降级自绘清理单测。
 */
public class CompositeFaceRendererTest {

    @Test
    public void cameraOverlayStopIncludesImmediateDismissAndSafetyTimeout() {
        long sid = AuthConstants.CAMERA_FACE_SESSION_BASE + 1L;
        assertTrue(CompositeFaceRenderer.isCameraFaceSessionId(sid));
        assertFalse(CompositeFaceRenderer.isCameraFaceSessionId(1001L));

        List<AuthStateMachine.Command> stopCmds =
                CompositeFaceRenderer.buildCameraOverlayStopCommands(sid);
        assertEquals(2, stopCmds.size());
        assertEquals(AuthStateMachine.CommandType.DISMISS_IMMEDIATE, stopCmds.get(0).type);
        assertEquals(sid, stopCmds.get(0).requestId);
        assertEquals(AuthStateMachine.CommandType.SCHEDULE_TIMEOUT, stopCmds.get(1).type);
        assertEquals(AuthConstants.DISMISS_SAFETY_TIMEOUT_MS, stopCmds.get(1).delayMs);

        List<AuthStateMachine.Command> cleanupCmds =
                CompositeFaceRenderer.buildCameraOverlayCleanupCommands(sid);
        assertEquals(2, cleanupCmds.size());
        assertEquals(AuthStateMachine.CommandType.CANCEL_TIMEOUT, cleanupCmds.get(0).type);
        assertEquals(AuthStateMachine.CommandType.REMOVE_OVERLAY, cleanupCmds.get(1).type);
    }

    @Test
    public void proxySinkRoutesCameraEventsToCleanupWithoutTouchingSourceA() {
        long camSid1 = AuthConstants.CAMERA_FACE_SESSION_BASE + 1L;
        long camSid2 = AuthConstants.CAMERA_FACE_SESSION_BASE + 2L;

        // 触发源 A 的会话 ID 始终转发给触发源 A 状态机
        assertEquals(
                CompositeFaceRenderer.OverlaySinkRoute.FORWARD_TO_SOURCE_A,
                CompositeFaceRenderer.routeOverlayEvent(9001L, true, false, -1L));

        // 触发源 B 退场/超时回调直接走 REMOVE_CAMERA_OVERLAY（绝不丢进 IDLE 的触发源 A 状态机导致泄漏）
        assertEquals(
                CompositeFaceRenderer.OverlaySinkRoute.REMOVE_CAMERA_OVERLAY,
                CompositeFaceRenderer.routeOverlayEvent(camSid1, false, false, -1L));
        assertEquals(
                CompositeFaceRenderer.OverlaySinkRoute.REMOVE_CAMERA_OVERLAY,
                CompositeFaceRenderer.routeOverlayEvent(camSid1, false, true, camSid1));

        // 若触发源 A 已接管 OVERLAY 或更新的触发源 B 已接管，旧 B 迟到回调必须忽略，不误删新窗口
        assertEquals(
                CompositeFaceRenderer.OverlaySinkRoute.IGNORE_STALE_CAMERA,
                CompositeFaceRenderer.routeOverlayEvent(camSid1, true, false, -1L));
        assertEquals(
                CompositeFaceRenderer.OverlaySinkRoute.IGNORE_STALE_CAMERA,
                CompositeFaceRenderer.routeOverlayEvent(camSid1, false, true, camSid2));
    }
}
