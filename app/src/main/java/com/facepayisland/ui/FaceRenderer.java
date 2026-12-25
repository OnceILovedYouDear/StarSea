package com.facepayisland.ui;

import android.view.View;

import com.facepayisland.core.AuthStateMachine;
import com.facepayisland.core.FacePayConfig;

import java.util.List;

/**
 * 支付人脸动画渲染统一抽象接口。
 *
 * 合规双引擎实现（CompositeFaceRenderer）：
 * - 星河岛官方公开 SDK 0.1.3（经本应用安全 IPC 桥接调用 IslandClient）；
 * - 纯系统 DisplayCutout 独立自绘 60/120fps Face ID 动效浮层。
 */
public interface FaceRenderer {

    /** 派发触发源 A（BiometricPrompt / AuthController）状态机指令。 */
    void dispatch(List<AuthStateMachine.Command> commands, FacePayConfig config);

    /** 仅纯人脸 [4] 弹窗且开关开启时，将原生 id/biometric_icon 设为 alpha=0f。 */
    void hidePureFaceNativeIcon(View iconView);

    /** 触发源 B（支付宝/微信/云闪付原生刷脸前摄）开启扫描动画。 */
    void startNativeCameraScan(long sessionId, FacePayConfig config);

    /** 触发源 B 优雅收起扫描动画（不造假绿勾）。 */
    void stopNativeCameraScan(long sessionId, FacePayConfig config);

    /** 锁屏/息屏态变化通知，立即安全收起本模块会话。 */
    void onKeyguardOrScreenOff();

    /** 模块热重载或异常退出时的强制清理。 */
    void forceCleanup();
}
