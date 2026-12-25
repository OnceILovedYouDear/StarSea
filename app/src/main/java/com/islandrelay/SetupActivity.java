package com.islandrelay;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import com.astraisland.sdk.IslandClient;
import com.facepayisland.app.FacePayStudioPanel;
import com.facepayisland.app.UiVectorIconView;
import com.facepayisland.app.VibrantGlassDrawable;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * Astralshore 主界面（固定顶栏 + 3 项固定底栏 + 清晰一/二级钻取页面，待机 0% GPU）：
 *   - 一级底栏：中继（运行概览与快捷操作）/ 动效（20 套原创人脸动画工坊）/ 设置（保活、隐私保护与合规）；
 *   - 二级页面：运行链路与 QQ 隐藏详情 / 外观与手感微调 / 渲染引擎与触发策略（带返回顶栏与返回键支持）；
 *   - 严格遵循先告知后授权：未同意「使用前风险与权限告知」前不执行任何 Root 写盘或权限配置；
 *   - 严禁静默授予敏感通知权限（RECEIVE_SENSITIVE_NOTIFICATIONS），严禁干预星流前后台策略；
 *   - 后台防冻结看门狗默认关闭，提供独立开关 + 独立知情同意弹窗，关闭即停即删，卸载自动自检清理；
 *   - 全部 Root 命令经 {@link RootShell} 走 stdin，绝不使用 su -c；不申请 INTERNET 权限。
 */
public final class SetupActivity extends Activity {

    private static final String TAG = com.islandrelay.BuildConfig.DEBUG ? "IslandRelay" : "System";
    private static final String PREFS = "islandrelay_ui";
    static final String KEY_ACK = "risk_ack_v2";
    static final String KEY_WATCHDOG_ENABLED = "watchdog_enabled";
    static final String WATCHDOG_PATH = "/data/adb/service.d/01-islandrelay-watchdog.sh";

    private static final long ROOT_CMD_TIMEOUT_MS = 8000L;
    static final String OFFICIAL_CERT_SHA256 =
            "87:E3:FD:4E:4C:A5:F6:C3:2A:0D:E2:4D:9C:C2:C5:2D:6A:C0:C1:7A:B6:86:A1:D6:0A:18:97:D3:BC:75:DA:24";

    // 星海夜樱 · 液态霓虹玻璃色板（高通透彩透暮光玻璃 + 荧光星辉文字 + 多巴胺霓虹渐变）
    private static final int BG_TOP = 0xFF0C1530;
    private static final int BG_BOTTOM = 0xFF1A153E;
    private static final int BAR_BG = 0xBF0B1633;
    private static final int CARD_BG = 0xAD0F1D3F;
    private static final int CARD_BORDER = 0x55BAE6FD;
    private static final int DIVIDER = 0x2EFFFFFF;
    private static final int TEXT = 0xFFF8FAFC;
    private static final int TEXT2 = 0xFFDCE7F7;
    private static final int TEXT3 = 0xFFA5B8D6;
    private static final int ACCENT = 0xFF38BDF8;
    private static final int ACCENT_DARK = 0xFF7DD3FC;
    private static final int ACCENT_SOFT = 0x3838BDF8;
    private static final int VIOLET = 0xFFA855F7;
    private static final int SAKURA = 0xFFF472B6;
    private static final int OK = 0xFF34D399;
    private static final int OK_SOFT = 0x3610B981;
    private static final int WARN = 0xFFFBBF24;
    private static final int WARN_SOFT = 0x38F59E0B;
    private static final int DANGER = 0xFFFB7185;
    private static final int DANGER_SOFT = 0x3AF43F5E;

    // 导航页面标识：0..2 为底栏一级页；10..12 为二级子页
    private static final int PAGE_RELAY = 0;
    private static final int PAGE_FACEPAY = 1;
    private static final int PAGE_SETTINGS = 2;
    private static final int SUB_DIAGNOSTICS = 10;
    private static final int SUB_APPEARANCE = 11;
    private static final int SUB_ENGINE = 12;

    private static volatile boolean sGranting = false;
    private static volatile boolean sSelfGranted = false;

    private final Handler ui = new Handler(Looper.getMainLooper());

    // 根沉浸画布、开启动画浮层、顶栏与底栏容器
    private FrameLayout rootHost;
    private LinearLayout mainShell;
    private LaunchIntroOverlayView introOverlay;
    private LinearLayout topBarShell;
    private LinearLayout topBarPrimaryRow;
    private LinearLayout topBarSubRow;
    private TextView topBarTitle;
    private TextView topBarSubtitle;
    private TextView topBarVersionPill;
    private FrameLayout topBarRefreshBtn;
    private TextView subBarTitle;
    private TextView subBarParentHint;

    private LinearLayout bottomNavShell;
    private final FrameLayout[] navIconPills = new FrameLayout[3];
    private final UiVectorIconView[] navIcons = new UiVectorIconView[3];
    private final TextView[] navLabels = new TextView[3];

    // 页面容器（各自独立 ScrollView，保持滚动位置互不干扰）
    private ScrollView pageRelayScroll;
    private ScrollView pageFacePayScroll;
    private ScrollView pageSettingsScroll;
    private ScrollView subDiagnosticsScroll;
    private ScrollView subAppearanceScroll;
    private ScrollView subEngineScroll;

    private int activeTab = PAGE_RELAY;
    private int currentPage = PAGE_RELAY;
    private int subParentTab = PAGE_RELAY;

    // 人脸动画多级面板控制器
    private FacePayStudioPanel facePayPanel;

    // 一级页「中继」控件
    private View healthDot;
    private TextView healthHeadline;
    private TextView healthBadge;
    private TextView ovModVal, ovHookVal, ovIslandVal, ovRootVal;
    private TextView relayFacePaySub;
    private TextView relaySdkSub;
    private Button restartBtn;
    private TextView actionResult;

    // 二级页「运行链路与 QQ 隐藏」6 项明细
    private TextView detModVal, detApiVal, detHookVal, detRootVal, detIslandVal, detVerVal;

    // 一级页「设置」控件
    private TextView watchdogStatus;
    private Switch watchdogSwitch;
    private Button cleanLegacyWatchdogBtn;
    private TextView settingsSysUiBadge;
    private TextView settingsSysUiSub;
    private Button settingsRequestScopeBtn;

    private boolean updatingWatchdogUi = false;
    private boolean rootGateChecked = false;
    private boolean rootGateChecking = false;
    private boolean rootDialogShowing = false;
    private boolean riskDialogShowing = false;
    private boolean introPlaying = false;
    private boolean returnedFromBackground = false;

    /** 冷启动/新打开页面是否播放开启动画：非系统配置重建时每次打开均播放（纯静态可测）。 */
    static boolean shouldPlayLaunchIntroOnCreate(boolean isRestoredFromState) {
        return !isRestoredFromState;
    }

    /** 退后台后重新打开前台是否播放开启动画：避免重入或覆盖门禁弹窗（纯静态可测）。 */
    static boolean shouldPlayLaunchIntroOnStart(boolean returnedFromBackground,
                                                boolean introPlaying,
                                                boolean hasBlockingDialog) {
        return returnedFromBackground && !introPlaying && !hasBlockingDialog;
    }

    /** 启动门禁决策动作（纯静态可测）。 */
    enum StartupGateAction {
        /** 未获取到 Root 权限：弹窗阻断并提示退出。 */
        BLOCK_NO_ROOT,
        /** 已获取 Root 且尚未同意风险告知：直接弹出必读风险与权限告知弹窗。 */
        SHOW_RISK_DISCLOSURE,
        /** 已获取 Root 且已同意过风险告知：静默直达主界面，不再重复弹窗。 */
        ENTER_SILENTLY
    }

    static StartupGateAction resolveStartupGate(boolean rootGranted, boolean riskAcked) {
        if (!rootGranted) return StartupGateAction.BLOCK_NO_ROOT;
        return riskAcked ? StartupGateAction.ENTER_SILENTLY : StartupGateAction.SHOW_RISK_DISCLOSURE;
    }

    private final Runnable islandStateListener = () -> ui.post(() -> {
        if (isFinishing() || isDestroyed()) return;
        IslandBridge bridge = IslandBridge.get(this);
        renderIslandState(bridge.isHostInstalled(), bridge.state());
        refresh();
    });

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setupWindow();
        handleExtra(getIntent());
        buildUi();
        IslandBridge.get(this).addStateListener(islandStateListener);
        refresh();
        ui.postDelayed(this::refresh, 2500);
        if (shouldPlayLaunchIntroOnCreate(b != null)) {
            playLaunchIntro(true);
        } else {
            checkRootGate();
        }
    }

    private void setupWindow() {
        Window w = getWindow();
        w.setBackgroundDrawable(new ColorDrawable(BG_TOP));
        w.setStatusBarColor(Color.TRANSPARENT);
        w.setNavigationBarColor(Color.TRANSPARENT);
        w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            w.setDecorFitsSystemWindows(false);
        } else {
            w.getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
        // 深邃夜樱星海顶栏与底栏配亮白高对比系统状态栏/导航栏图标
        int vis = w.getDecorView().getSystemUiVisibility()
                & ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                & ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        w.getDecorView().setSystemUiVisibility(vis);
        WindowManager.LayoutParams lp = w.getAttributes();
        lp.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        w.setAttributes(lp);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleExtra(intent);
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (returnedFromBackground) {
            boolean shouldPlay = shouldPlayLaunchIntroOnStart(
                    true, introPlaying, rootDialogShowing || riskDialogShowing);
            returnedFromBackground = false;
            if (shouldPlay) {
                playLaunchIntro(!rootGateChecked);
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
        if (facePayPanel != null) {
            facePayPanel.onResume();
            syncFacePaySummaries();
        }
        if (!introPlaying && !rootGateChecked && !rootGateChecking) checkRootGate();
        if (isRiskAcked()) {
            applySelfPermissionsIfAgreed(false);
        }
    }

    @Override
    protected void onPause() {
        if (facePayPanel != null) {
            facePayPanel.onPause();
        }
        super.onPause();
    }

    @Override
    protected void onStop() {
        if (!isChangingConfigurations() && !isFinishing()) {
            returnedFromBackground = true;
        }
        if (introOverlay != null) {
            introOverlay.stopAndRelease();
            if (rootHost != null) {
                rootHost.removeView(introOverlay);
            }
            introOverlay = null;
            introPlaying = false;
            if (mainShell != null) {
                mainShell.animate().cancel();
                mainShell.setScaleX(1f);
                mainShell.setScaleY(1f);
            }
        }
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        if (introOverlay != null) {
            introOverlay.stopAndRelease();
            introOverlay = null;
        }
        IslandBridge.get(this).removeStateListener(islandStateListener);
        if (facePayPanel != null) {
            facePayPanel.onDestroy();
            facePayPanel = null;
        }
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        if (isSubPage(currentPage)) {
            navigateBackFromSubPage();
            return;
        }
        if (activeTab != PAGE_RELAY) {
            selectBottomTab(PAGE_RELAY);
            return;
        }
        super.onBackPressed();
    }

    private SharedPreferences uiPrefs() {
        return getSharedPreferences(PREFS, MODE_PRIVATE);
    }

    private boolean isRiskAcked() {
        return isRiskAcked(this);
    }

    static boolean isRiskAcked(android.content.Context ctx) {
        if (ctx == null) return false;
        try {
            return ctx.getApplicationContext()
                    .getSharedPreferences(PREFS, MODE_PRIVATE)
                    .getBoolean(KEY_ACK, false);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private boolean isWatchdogPrefEnabled() {
        return uiPrefs().getBoolean(KEY_WATCHDOG_ENABLED, false);
    }

    /** 播放每次打开（或用户手动重播）的星海初绽开启动画，结束后自动移除视图确保待机 0 帧。 */
    private void playLaunchIntro(boolean runGateAfter) {
        if (rootHost == null || isFinishing() || isDestroyed()) {
            if (runGateAfter) checkRootGate();
            return;
        }
        if (introOverlay != null) {
            introOverlay.stopAndRelease();
            rootHost.removeView(introOverlay);
            introOverlay = null;
        }
        introPlaying = true;
        final LaunchIntroOverlayView overlay = new LaunchIntroOverlayView(this);
        overlay.setElevation(dp(24));
        introOverlay = overlay;
        rootHost.addView(overlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        if (mainShell != null) {
            mainShell.setScaleX(0.975f);
            mainShell.setScaleY(0.975f);
        }

        overlay.play(() -> {
            introPlaying = false;
            if (introOverlay == overlay) {
                introOverlay = null;
            }
            if (rootHost != null) {
                rootHost.removeView(overlay);
            }
            if (mainShell != null && !isFinishing() && !isDestroyed()) {
                mainShell.animate().cancel();
                mainShell.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(240L)
                        .setInterpolator(new DecelerateInterpolator(1.6f))
                        .start();
            }
            if (runGateAfter && !isFinishing() && !isDestroyed()) {
                checkRootGate();
            }
        });
    }

    // ───────────────────── 启动门禁（无 Root 阻断 / 未同意直达风险告知 / 已同意静默进入） ─────────────────────

    private void checkRootGate() {
        if (rootGateChecked || rootGateChecking) return;
        rootGateChecking = true;
        new Thread(() -> {
            boolean root = RootUi.available();
            ui.post(() -> {
                rootGateChecking = false;
                if (isFinishing() || isDestroyed() || rootGateChecked) return;
                rootGateChecked = true;
                StartupGateAction action = resolveStartupGate(root, isRiskAcked());
                if (action == StartupGateAction.BLOCK_NO_ROOT) {
                    showNoRootDialog();
                } else if (action == StartupGateAction.SHOW_RISK_DISCLOSURE) {
                    showRiskDisclosureDialog(true);
                } else {
                    applySelfPermissionsIfAgreed(false);
                    refresh();
                }
            });
        }).start();
    }

    private void showNoRootDialog() {
        if (rootDialogShowing || isFinishing() || isDestroyed()) return;
        rootDialogShowing = true;
        final Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        d.setCancelable(false);

        LinearLayout box = makeDialogCard();

        TextView title = new TextView(this);
        title.setText("未获取 Root 权限");
        title.setTextSize(18f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(TEXT);
        box.addView(title);

        TextView body = new TextView(this);
        body.setText("未检测到 Root 权限，无法正常使用该软件。请在 Root 管理器中给予该软件 Root 权限。");
        body.setTextSize(13.5f);
        body.setTextColor(TEXT2);
        body.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(12);
        box.addView(body, blp);

        final Button ok = makePrimaryDialogButton("退出", DANGER);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.topMargin = dp(16);
        box.addView(ok, alp);

        ok.setOnClickListener(v -> {
            d.dismiss();
            rootDialogShowing = false;
            finishAffinity();
        });

        showCenteredDialog(d, box);
        d.setOnDismissListener(x -> rootDialogShowing = false);
        d.show();
    }

    // ───────────────────── 使用前风险与权限告知弹窗 ─────────────────────

    /** 完整风控与权限边界告知正文（首次必读 + 设置页随时可复阅）。 */
    static String riskDisclosureText() {
        return "1. 严格作用范围（仅 QQ）：\n"
                + "Astralshore 仅适配 QQ（com.tencent.mobileqq）通知，不监听也不修改微信、短信、Telegram 等其他应用的通知。本应用通过星河岛官方公开 SDK（https://astraflow.cc/island/）检测并连接宿主，不耦合星流内部实现。\n\n"
                + "2. 高权限与敏感能力透明告知：\n"
                + "本模块基于 Root 与 LSPosed 深度 Hook com.android.systemui 与 QQ，具备读取本机 QQ 通知、经 QQ 内核通道代发回复消息及在 QQ 进程内执行环境伪装（反 Root/Hook 检测）的能力。\n\n"
                + "3. 隐私与本地运行承诺：\n"
                + "本应用不申请 INTERNET 网络权限，所有通知解析、回复路由与鉴权仅在本机完成，无任何对外联网或数据外传行为。系统「敏感通知权限」不会被静默授予。\n\n"
                + "4. 账号风控与免责提示：\n"
                + "对第三方应用（QQ）执行 Hook、内核代发与环境伪装可能违反该应用的服务条款，存在触发账号风控、安全限制或随系统/客户端版本更新失效的风险。请充分评估后自愿使用，个人承担相关风险。\n\n"
                + "5. 后台看门狗（可选，默认关闭）：\n"
                + "本应用绝不在未经你同意时写入开机脚本，亦不干预星流前后台策略。如需缓解系统冻结，可在设置页手动开启「后台防冻结看门狗」并单独确认授权；关闭开关将立即删除脚本，卸载应用后脚本亦会自动自检清理。\n\n"
                + "6. 人脸支付动画增强（仅 SystemUI，零支付 App 注入）：\n"
                + "本模块同时内置 20 套原创 60/120fps 人脸支付动效与星河岛官方公开 SDK 0.1.3 双引擎，仅在 com.android.systemui 进程内运行，绝不注入任何支付 App、不接触支付密码；官方 SDK 卡片锁屏隐藏，仅展示应用内支付验证状态而不冒充系统锁屏解锁提示；高级「静默隐藏免确认人脸支付弹窗」默认关闭并内置防死锁兜底。\n\n"
                + "7. 开源许可与第三方 SDK 声明：\n"
                + "Astralshore 原创源码遵循 Apache License 2.0（https://www.apache.org/licenses/LICENSE-2.0）开源。\n"
                + "本应用内嵌星河岛官方公开 SDK（astraisland-sdk-0.1.3.aar），依 PolyForm Noncommercial License 1.0.0（https://polyformproject.org/licenses/noncommercial/1.0.0）仅限非商业用途授权。\n"
                + "Required Notice: Copyright 2026 MuYuanXing / AstraIsland\n"
                + "另含 libxposed 与 Kotlin Standard Library（Apache License 2.0，https://www.apache.org/licenses/LICENSE-2.0）。完整声明见安装包 assets/THIRD_PARTY_NOTICES.txt。";
    }

    private void showRiskDisclosureDialog(boolean requireAgree) {
        if (riskDialogShowing || isFinishing() || isDestroyed()) return;
        riskDialogShowing = true;
        final Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        d.setCancelable(!requireAgree);
        d.setOnDismissListener(x -> riskDialogShowing = false);

        LinearLayout box = makeDialogCard();

        TextView title = new TextView(this);
        title.setText("使用前风险与权限告知");
        title.setTextSize(18f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(TEXT);
        box.addView(title);

        ScrollView sv = new ScrollView(this);
        TextView body = new TextView(this);
        body.setText(riskDisclosureText());
        body.setTextSize(12.8f);
        body.setTextColor(TEXT2);
        body.setLineSpacing(dp(3), 1f);
        sv.addView(body);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(300));
        slp.topMargin = dp(12);
        box.addView(sv, slp);

        if (requireAgree) {
            final Button agree = makePrimaryDialogButton("请阅读风险告知（15s）", ACCENT);
            agree.setEnabled(false);
            agree.setAlpha(0.45f);
            LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            alp.topMargin = dp(14);
            box.addView(agree, alp);

            final Button decline = makeSecondaryButton("不同意并退出");
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dlp.topMargin = dp(8);
            box.addView(decline, dlp);

            final int[] remain = {15};
            final Runnable tick = new Runnable() {
                @Override public void run() {
                    if (isFinishing() || isDestroyed() || !d.isShowing()) return;
                    if (remain[0] > 0) {
                        agree.setText("请阅读风险告知（" + remain[0] + "s）");
                        remain[0]--;
                        ui.postDelayed(this, 1000);
                    } else {
                        agree.setText("我已知悉风险并同意使用");
                        agree.setEnabled(true);
                        agree.setAlpha(1f);
                    }
                }
            };
            agree.setOnClickListener(v -> {
                uiPrefs().edit().putBoolean(KEY_ACK, true).apply();
                d.dismiss();
                applySelfPermissionsIfAgreed(true);
                refresh();
            });
            decline.setOnClickListener(v -> {
                d.dismiss();
                finishAffinity();
            });
            showCenteredDialog(d, box);
            d.show();
            ui.postDelayed(tick, 1000);
        } else {
            final Button close = makePrimaryDialogButton("我知道了", ACCENT);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.topMargin = dp(14);
            box.addView(close, clp);
            close.setOnClickListener(v -> d.dismiss());
            showCenteredDialog(d, box);
            d.show();
        }
    }

    private void showFacePayComplianceDialog() {
        if (isFinishing() || isDestroyed()) return;
        final Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        d.setCancelable(true);

        LinearLayout box = makeDialogCard();
        TextView title = new TextView(this);
        title.setText("人脸支付动效合规边界");
        title.setTextSize(17.5f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(TEXT);
        box.addView(title);

        TextView body = new TextView(this);
        body.setText("1. 进程隔离与零密码承诺：\n"
                + "人脸支付动效子系统仅在 com.android.systemui 进程内运行，绝不注入任何支付 App，不读取、不保存、不代填任何支付密码，QQ 进程字节码层零加载人脸动画类。\n\n"
                + "2. 原创自绘与官方 SDK 合规边界：\n"
                + "20 套版式（11 套经典方卡 + 9 套多元异形）均为 100% 原创矢量绘制，不逆向耦合星流内部实现；星河岛投岛严格经官方公开 SDK 0.1.3（共享连接）完成，锁屏强制隐藏（不冒充系统锁屏人脸解锁提示）。\n\n"
                + "3. 高级弹窗静默选项默认关闭：\n"
                + "内置纯指纹 / 需确认 / 设备凭据 100% 放行红线、全错误码自动退回与硬超时显形防死锁兜底。\n\n"
                + "4. 上游 SDK 许可声明（仅限非商业用途）：\n"
                + "astraisland-sdk-0.1.3.aar 遵循 PolyForm Noncommercial License 1.0.0（https://polyformproject.org/licenses/noncommercial/1.0.0）。\n"
                + "Required Notice: Copyright 2026 MuYuanXing / AstraIsland");
        body.setTextSize(13f);
        body.setTextColor(TEXT2);
        body.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(12);
        box.addView(body, blp);

        Button close = makePrimaryDialogButton("我知道了", ACCENT);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(16);
        box.addView(close, clp);
        close.setOnClickListener(v -> d.dismiss());

        showCenteredDialog(d, box);
        d.show();
    }

    // ───────────────────── 看门狗独立知情同意弹窗 ─────────────────────

    private void showWatchdogConsentDialog() {
        if (isFinishing() || isDestroyed()) return;
        final Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        d.setCancelable(true);

        LinearLayout box = makeDialogCard();

        TextView title = new TextView(this);
        title.setText("开启后台防冻结看门狗");
        title.setTextSize(17.5f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(TEXT);
        box.addView(title);

        TextView body = new TextView(this);
        body.setText("开启后将使用 Root 权限执行以下操作：\n\n"
                + "• 写入路径：" + WATCHDOG_PATH + "\n"
                + "• 作用范围：仅对本应用（com.islandrelay）执行防冻结与存活维护，并在你回复 QQ 时按需短暂解冻 QQ。\n"
                + "• 边界承诺：不干预星流（AstraFlow）或任何其他应用的前后台策略、不模拟按键、不操作任务栈。\n"
                + "• 可控清理：随时关闭本开关可立即终止进程并删除脚本；若本应用被卸载，脚本也会自动检测并自删退出。");
        body.setTextSize(13f);
        body.setTextColor(TEXT2);
        body.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(12);
        box.addView(body, blp);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = dp(16);

        Button cancel = makeSecondaryButton("取消");
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clp.rightMargin = dp(6);
        btnRow.addView(cancel, clp);

        Button confirm = makePrimaryDialogButton("同意并开启", ACCENT);
        LinearLayout.LayoutParams okLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        okLp.leftMargin = dp(6);
        btnRow.addView(confirm, okLp);

        box.addView(btnRow, rlp);

        cancel.setOnClickListener(v -> {
            d.dismiss();
            setWatchdogSwitchChecked(false);
        });
        confirm.setOnClickListener(v -> {
            d.dismiss();
            enableWatchdog();
        });
        d.setOnCancelListener(x -> setWatchdogSwitchChecked(false));

        showCenteredDialog(d, box);
        d.show();
    }

    private LinearLayout makeDialogCard() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(18), dp(20), dp(18));
        box.setBackground(VibrantGlassDrawable.dialog(getResources().getDisplayMetrics().density));
        box.setElevation(dp(14));

        // 顶部柔和星海彩虹微光条
        View accentStrip = new View(this);
        GradientDrawable stripBg = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xFF38BDF8, 0xFFA855F7, 0xFFF472B6});
        stripBg.setCornerRadius(dp(99));
        accentStrip.setBackground(stripBg);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(dp(48), dp(4));
        slp.gravity = Gravity.CENTER_HORIZONTAL;
        slp.bottomMargin = dp(12);
        box.addView(accentStrip, slp);
        return box;
    }

    private Button makePrimaryDialogButton(String label, int color) {
        Button b = new Button(this);
        b.setAllCaps(false);
        b.setTextSize(14f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(Color.WHITE);
        int[] grad;
        if (color == DANGER) {
            grad = new int[]{0xFFE11D48, 0xFFFB7185};
        } else if (color == OK) {
            grad = new int[]{0xFF059669, 0xFF06B6D4};
        } else {
            grad = new int[]{0xFF06B6D4, 0xFF6366F1, 0xFFEC4899};
        }
        GradientDrawable abg = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT, grad);
        abg.setCornerRadius(dp(15));
        abg.setStroke(dp(1.2f), 0x80FFFFFF);
        b.setBackground(abg);
        b.setElevation(dp(6));
        b.setText(label);
        return b;
    }

    private void showCenteredDialog(Dialog d, View content) {
        d.setContentView(content);
        Window dw = d.getWindow();
        if (dw != null) {
            dw.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            dw.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT);
            dw.setGravity(Gravity.CENTER);
        }
    }

    // ───────────────────── 主框架：全屏二次元壁纸 + 星海氛围幕 + 玻璃顶栏/内容/悬浮底栏 ─────────────────────

    private void buildUi() {
        rootHost = new FrameLayout(this);

        // 0. 底层全屏二次元夜樱星海壁纸（仅主 App 进程加载，QQ/SystemUI 零加载）
        ImageView wallpaper = new ImageView(this);
        wallpaper.setImageResource(R.drawable.bg_wallpaper);
        wallpaper.setScaleType(ImageView.ScaleType.CENTER_CROP);
        rootHost.addView(wallpaper, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 0.5 极轻暮光紫蓝暗角晕（保持二次元夜樱与少女 100% 清晰明艳，绝不发白发灰）
        View scrim = new View(this);
        GradientDrawable scrimBg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x220A1228, 0x0A131B3A, 0x1A1B1438, 0x42090F22});
        scrim.setBackground(scrimBg);
        rootHost.addView(scrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout shell = new LinearLayout(this);
        shell.setOrientation(LinearLayout.VERTICAL);
        shell.setBackgroundColor(Color.TRANSPARENT);
        mainShell = shell;

        // 1. 固定通透冰晶玻璃顶栏（自动保护 statusBar 安全区）
        topBarShell = buildTopAppBar();
        shell.addView(topBarShell, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 2. 中间独立页面容器
        FrameLayout pageContainer = new FrameLayout(this);

        facePayPanel = new FacePayStudioPanel(this, new FacePayStudioPanel.HostCallbacks() {
            @Override
            public void onOpenAppearanceSubPage() {
                openSubPage(SUB_APPEARANCE, PAGE_FACEPAY);
            }

            @Override
            public void onOpenEngineSubPage() {
                openSubPage(SUB_ENGINE, activeTab);
            }

            @Override
            public void onFacePayStateChanged() {
                syncFacePaySummaries();
            }
        });

        pageRelayScroll = wrapInScroll(buildRelayHomePage());
        pageFacePayScroll = wrapInScroll(facePayPanel.getStudioHomeView());
        pageSettingsScroll = wrapInScroll(buildSettingsPage());
        subDiagnosticsScroll = wrapInScroll(buildDiagnosticsSubPage());
        subAppearanceScroll = wrapInScroll(facePayPanel.getAppearanceSubView());
        subEngineScroll = wrapInScroll(facePayPanel.getEngineSubView());

        FrameLayout.LayoutParams match = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        pageContainer.addView(pageRelayScroll, match);
        pageContainer.addView(pageFacePayScroll, match);
        pageContainer.addView(pageSettingsScroll, match);
        pageContainer.addView(subDiagnosticsScroll, match);
        pageContainer.addView(subAppearanceScroll, match);
        pageContainer.addView(subEngineScroll, match);

        shell.addView(pageContainer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // 3. 悬浮玻璃胶囊底栏（自动保护手势条/导航栏安全区，进入二级页时自动隐藏）
        bottomNavShell = buildBottomNavigationBar();
        shell.addView(bottomNavShell, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        rootHost.addView(shell, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 统一监听系统 Insets，实时刷新顶栏与悬浮底栏安全区内边距
        rootHost.setOnApplyWindowInsetsListener((v, insets) -> {
            int top = extractStatusBarInset(insets);
            int bottom = extractNavBarInset(insets);
            applySystemBarInsets(top > 0 ? top : statusBarHeight(), bottom >= 0 ? bottom : navBarHeight());
            return insets;
        });
        applySystemBarInsets(statusBarHeight(), navBarHeight());

        syncFacePaySummaries();
        renderNavigationState();
        setContentView(rootHost);
    }

    private void applySystemBarInsets(int topInset, int bottomInset) {
        if (topBarShell != null) {
            topBarShell.setPadding(0, topInset, 0, 0);
        }
        if (bottomNavShell != null) {
            bottomNavShell.setPadding(dp(14), dp(4), dp(14), bottomInset + dp(10));
        }
    }

    private LinearLayout buildTopAppBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setBackground(VibrantGlassDrawable.topBar(getResources().getDisplayMetrics().density));
        bar.setElevation(dp(4));

        // 一级页顶栏内容
        topBarPrimaryRow = new LinearLayout(this);
        topBarPrimaryRow.setOrientation(LinearLayout.HORIZONTAL);
        topBarPrimaryRow.setGravity(Gravity.CENTER_VERTICAL);
        topBarPrimaryRow.setPadding(dp(16), dp(10), dp(16), dp(10));

        // 品牌图标外层炫彩微光环
        FrameLayout brandRing = new FrameLayout(this);
        GradientDrawable ringBg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF38BDF8, 0xFFA855F7, 0xFFF472B6});
        ringBg.setCornerRadius(dp(12));
        brandRing.setBackground(ringBg);
        brandRing.setPadding(dp(2), dp(2), dp(2), dp(2));

        ImageView brand = new ImageView(this);
        brand.setImageResource(R.mipmap.ic_launcher);
        brand.setScaleType(ImageView.ScaleType.CENTER_CROP);
        GradientDrawable bbg = new GradientDrawable();
        bbg.setColor(ACCENT);
        bbg.setCornerRadius(dp(10));
        brand.setBackground(bbg);
        brand.setClipToOutline(true);
        brandRing.addView(brand, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        topBarPrimaryRow.addView(brandRing, new LinearLayout.LayoutParams(dp(38), dp(38)));

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tclp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tclp.leftMargin = dp(10);
        topBarPrimaryRow.addView(titleCol, tclp);

        topBarTitle = new TextView(this);
        topBarTitle.setText("Astralshore");
        topBarTitle.setTextSize(18.5f);
        topBarTitle.setTypeface(Typeface.DEFAULT_BOLD);
        topBarTitle.setTextColor(TEXT);
        titleCol.addView(topBarTitle);

        topBarSubtitle = new TextView(this);
        topBarSubtitle.setText("QQ 岛中继与人脸支付动效");
        topBarSubtitle.setTextSize(11.5f);
        topBarSubtitle.setTextColor(0xFFBAE6FD);
        titleCol.addView(topBarSubtitle);

        topBarRefreshBtn = new FrameLayout(this);
        GradientDrawable rbg = new GradientDrawable();
        rbg.setColor(0x36FFFFFF);
        rbg.setShape(GradientDrawable.OVAL);
        rbg.setStroke(dp(1.2f), 0x8838BDF8);
        topBarRefreshBtn.setBackground(rbg);
        UiVectorIconView refIcon = new UiVectorIconView(this, UiVectorIconView.Kind.REFRESH, 0xFFE0F2FE);
        FrameLayout.LayoutParams rIconLp = new FrameLayout.LayoutParams(dp(16), dp(16));
        rIconLp.gravity = Gravity.CENTER;
        topBarRefreshBtn.addView(refIcon, rIconLp);
        topBarRefreshBtn.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            refresh();
        });
        attachSpringTouch(topBarRefreshBtn);
        LinearLayout.LayoutParams refLp = new LinearLayout.LayoutParams(dp(34), dp(34));
        refLp.rightMargin = dp(8);
        topBarPrimaryRow.addView(topBarRefreshBtn, refLp);

        topBarVersionPill = new TextView(this);
        topBarVersionPill.setText("v" + getVersionName());
        topBarVersionPill.setTextSize(11f);
        topBarVersionPill.setTypeface(Typeface.DEFAULT_BOLD);
        topBarVersionPill.setTextColor(Color.WHITE);
        topBarVersionPill.setPadding(dp(11), dp(4.5f), dp(11), dp(4.5f));
        GradientDrawable pbg = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xFF06B6D4, 0xFF8B5CF6, 0xFFEC4899});
        pbg.setCornerRadius(dp(99));
        pbg.setStroke(dp(1), 0x66FFFFFF);
        topBarVersionPill.setBackground(pbg);
        topBarPrimaryRow.addView(topBarVersionPill);

        bar.addView(topBarPrimaryRow);

        // 二级页返回顶栏
        topBarSubRow = new LinearLayout(this);
        topBarSubRow.setOrientation(LinearLayout.HORIZONTAL);
        topBarSubRow.setGravity(Gravity.CENTER_VERTICAL);
        topBarSubRow.setPadding(dp(12), dp(8), dp(16), dp(8));
        topBarSubRow.setVisibility(View.GONE);

        FrameLayout backBtn = new FrameLayout(this);
        GradientDrawable backBg = new GradientDrawable();
        backBg.setColor(0x33FFFFFF);
        backBg.setShape(GradientDrawable.OVAL);
        backBg.setStroke(dp(1.2f), 0x99A855F7);
        backBtn.setBackground(backBg);
        UiVectorIconView backIcon = new UiVectorIconView(this, UiVectorIconView.Kind.BACK_ARROW, Color.WHITE);
        FrameLayout.LayoutParams bIconLp = new FrameLayout.LayoutParams(dp(18), dp(18));
        bIconLp.gravity = Gravity.CENTER;
        backBtn.addView(backIcon, bIconLp);
        backBtn.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            navigateBackFromSubPage();
        });
        attachSpringTouch(backBtn);
        topBarSubRow.addView(backBtn, new LinearLayout.LayoutParams(dp(38), dp(38)));

        LinearLayout subTitleCol = new LinearLayout(this);
        subTitleCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams stlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        stlp.leftMargin = dp(11);
        topBarSubRow.addView(subTitleCol, stlp);

        subBarTitle = new TextView(this);
        subBarTitle.setTextSize(17f);
        subBarTitle.setTypeface(Typeface.DEFAULT_BOLD);
        subBarTitle.setTextColor(TEXT);
        subTitleCol.addView(subBarTitle);

        subBarParentHint = new TextView(this);
        subBarParentHint.setTextSize(11.5f);
        subBarParentHint.setTextColor(0xFFBAE6FD);
        subTitleCol.addView(subBarParentHint);

        bar.addView(topBarSubRow);

        // 底部彩虹极光流光分隔线
        View bottomLine = new View(this);
        GradientDrawable lineGrad = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xCC38BDF8, 0xCCA855F7, 0xCCF472B6, 0xAA34D399});
        bottomLine.setBackground(lineGrad);
        bar.addView(bottomLine, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1.8f)));
        return bar;
    }

    private LinearLayout buildBottomNavigationBar() {
        // 外层透明安全区包装，内部为深海星云液态霓虹玻璃悬浮 Dock
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackgroundColor(Color.TRANSPARENT);

        LinearLayout dock = new LinearLayout(this);
        dock.setOrientation(LinearLayout.HORIZONTAL);
        dock.setPadding(dp(8), dp(7), dp(8), dp(7));
        dock.setBackground(VibrantGlassDrawable.floatingDock(getResources().getDisplayMetrics().density));
        dock.setElevation(dp(12));

        addBottomNavItem(dock, PAGE_RELAY, UiVectorIconView.Kind.ISLAND_CAPSULE, "中继");
        addBottomNavItem(dock, PAGE_FACEPAY, UiVectorIconView.Kind.FACE_SCAN, "动效");
        addBottomNavItem(dock, PAGE_SETTINGS, UiVectorIconView.Kind.SETTINGS_GEAR, "设置");

        outer.addView(dock, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return outer;
    }

    private void addBottomNavItem(LinearLayout row, int tabIndex, UiVectorIconView.Kind iconKind, String label) {
        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.VERTICAL);
        item.setGravity(Gravity.CENTER);
        item.setPadding(dp(6), dp(4), dp(6), dp(4));
        item.setMinimumHeight(dp(52));

        FrameLayout pill = new FrameLayout(this);
        UiVectorIconView icon = new UiVectorIconView(this, iconKind, TEXT3);
        FrameLayout.LayoutParams iLp = new FrameLayout.LayoutParams(dp(20), dp(20));
        iLp.gravity = Gravity.CENTER;
        pill.addView(icon, iLp);
        item.addView(pill, new LinearLayout.LayoutParams(dp(54), dp(30)));

        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(11.5f);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(0, dp(3), 0, 0);
        item.addView(tv);

        item.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            selectBottomTab(tabIndex);
        });
        attachSpringTouch(item);

        navIconPills[tabIndex] = pill;
        navIcons[tabIndex] = icon;
        navLabels[tabIndex] = tv;
        row.addView(item, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
    }

    private ScrollView wrapInScroll(View content) {
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        LinearLayout padWrap = new LinearLayout(this);
        padWrap.setOrientation(LinearLayout.VERTICAL);
        padWrap.setPadding(dp(16), dp(14), dp(16), dp(22));
        padWrap.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sv.addView(padWrap, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return sv;
    }

    // ───────────────────── 导航切换与上下级状态机 ─────────────────────

    private static boolean isSubPage(int page) {
        return page >= SUB_DIAGNOSTICS;
    }

    private void selectBottomTab(int tab) {
        if (currentPage == tab && activeTab == tab) return;
        activeTab = tab;
        currentPage = tab;
        if (facePayPanel != null) {
            if (tab == PAGE_FACEPAY) {
                facePayPanel.attachStageToHome();
                facePayPanel.onResume();
            } else {
                facePayPanel.onTabHidden();
            }
        }
        renderNavigationState();
        animatePageEnter(scrollForPage(currentPage));
        if (tab == PAGE_RELAY || tab == PAGE_SETTINGS) {
            syncFacePaySummaries();
        }
    }

    private void openSubPage(int subPage, int parentTab) {
        subParentTab = parentTab;
        currentPage = subPage;
        if (facePayPanel != null) {
            if (subPage == SUB_APPEARANCE) {
                facePayPanel.attachStageToAppearance();
                facePayPanel.onResume();
            } else {
                facePayPanel.onTabHidden();
                if (subPage == SUB_ENGINE) {
                    facePayPanel.onResume();
                }
            }
        }
        renderNavigationState();
        ScrollView target = scrollForPage(subPage);
        if (target != null) {
            target.scrollTo(0, 0);
            animatePageEnter(target);
        }
    }

    private void navigateBackFromSubPage() {
        int backTab = subParentTab;
        activeTab = backTab;
        currentPage = backTab;
        if (facePayPanel != null) {
            if (backTab == PAGE_FACEPAY) {
                facePayPanel.attachStageToHome();
                facePayPanel.onResume();
            } else {
                facePayPanel.attachStageToHome();
                facePayPanel.onTabHidden();
            }
        }
        renderNavigationState();
        animatePageEnter(scrollForPage(currentPage));
        syncFacePaySummaries();
    }

    /** 一次性轻快淡入上浮入场（190ms 结束，不产生常驻帧渲染）。 */
    private void animatePageEnter(View page) {
        if (page == null) return;
        page.animate().cancel();
        page.setAlpha(0f);
        page.setTranslationY(dp(10));
        page.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(190L)
                .setInterpolator(new DecelerateInterpolator(1.6f))
                .start();
    }

    private ScrollView scrollForPage(int page) {
        switch (page) {
            case PAGE_RELAY: return pageRelayScroll;
            case PAGE_FACEPAY: return pageFacePayScroll;
            case PAGE_SETTINGS: return pageSettingsScroll;
            case SUB_DIAGNOSTICS: return subDiagnosticsScroll;
            case SUB_APPEARANCE: return subAppearanceScroll;
            case SUB_ENGINE: return subEngineScroll;
            default: return pageRelayScroll;
        }
    }

    private void renderNavigationState() {
        pageRelayScroll.setVisibility(currentPage == PAGE_RELAY ? View.VISIBLE : View.GONE);
        pageFacePayScroll.setVisibility(currentPage == PAGE_FACEPAY ? View.VISIBLE : View.GONE);
        pageSettingsScroll.setVisibility(currentPage == PAGE_SETTINGS ? View.VISIBLE : View.GONE);
        subDiagnosticsScroll.setVisibility(currentPage == SUB_DIAGNOSTICS ? View.VISIBLE : View.GONE);
        subAppearanceScroll.setVisibility(currentPage == SUB_APPEARANCE ? View.VISIBLE : View.GONE);
        subEngineScroll.setVisibility(currentPage == SUB_ENGINE ? View.VISIBLE : View.GONE);

        boolean sub = isSubPage(currentPage);
        topBarPrimaryRow.setVisibility(sub ? View.GONE : View.VISIBLE);
        topBarSubRow.setVisibility(sub ? View.VISIBLE : View.GONE);
        bottomNavShell.setVisibility(sub ? View.GONE : View.VISIBLE);

        if (!sub) {
            if (currentPage == PAGE_RELAY) {
                topBarTitle.setText("Astralshore");
                topBarSubtitle.setText("QQ 岛中继与核心链路");
                topBarRefreshBtn.setVisibility(View.VISIBLE);
            } else if (currentPage == PAGE_FACEPAY) {
                topBarTitle.setText("人脸支付动画");
                topBarSubtitle.setText("20 套原创版式与实时预览");
                topBarRefreshBtn.setVisibility(View.GONE);
            } else {
                topBarTitle.setText("系统与安全");
                topBarSubtitle.setText("保活策略 · 隐蔽保护 · 合规告知");
                topBarRefreshBtn.setVisibility(View.GONE);
            }
            int[][] tabPillGrads = new int[][]{
                    new int[]{0xFF06B6D4, 0xFF3B82F6}, // 中继：霓虹天青→电光蓝
                    new int[]{0xFF8B5CF6, 0xFFEC4899}, // 动效：星云紫藤→炫彩樱粉
                    new int[]{0xFF10B981, 0xFF06B6D4}, // 设置：翡翠薄荷→极光青
            };
            int[] tabLabelColors = new int[]{0xFF7DD3FC, 0xFFF9A8D4, 0xFF6EE7B7};
            for (int i = 0; i < 3; i++) {
                boolean selected = (i == activeTab);
                if (selected) {
                    GradientDrawable pbg = new GradientDrawable(
                            GradientDrawable.Orientation.LEFT_RIGHT,
                            tabPillGrads[i]);
                    pbg.setCornerRadius(dp(99));
                    pbg.setStroke(dp(1), 0x80FFFFFF);
                    navIconPills[i].setBackground(pbg);
                    navIconPills[i].setElevation(dp(4));
                } else {
                    navIconPills[i].setBackground(null);
                    navIconPills[i].setElevation(0f);
                }
                navIcons[i].setTintColor(selected ? Color.WHITE : 0xB8CBD5E1);
                navLabels[i].setTextColor(selected ? tabLabelColors[i] : 0xB8CBD5E1);
                navLabels[i].setTypeface(selected ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            }
        } else {
            if (currentPage == SUB_DIAGNOSTICS) {
                subBarTitle.setText("运行链路与 QQ 隐藏");
                subBarParentHint.setText(subParentTab == PAGE_SETTINGS ? "返回 系统与安全" : "返回 中继");
            } else if (currentPage == SUB_APPEARANCE) {
                subBarTitle.setText("外观与手感微调");
                subBarParentHint.setText("返回 动效工坊");
            } else {
                subBarTitle.setText("渲染引擎与触发策略");
                subBarParentHint.setText(subParentTab == PAGE_RELAY ? "返回 中继" : "返回 动效工坊");
            }
        }
    }

    // ───────────────────── 一级页 0：中继（QQ 岛中继首页） ─────────────────────

    private View buildRelayHomePage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        // 1. 运行健康总览卡（星海彩虹流光顶条 + 高透水晶亚克力材质）
        LinearLayout overviewCard = makeCleanCard();

        View heroStrip = new View(this);
        GradientDrawable heroStripBg = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xFF38BDF8, 0xFF8B5CF6, 0xFFEC4899, 0xFFF59E0B});
        heroStripBg.setCornerRadius(dp(99));
        heroStrip.setBackground(heroStripBg);
        LinearLayout.LayoutParams stripLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(3.5f));
        stripLp.bottomMargin = dp(12);
        overviewCard.addView(heroStrip, stripLp);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        healthDot = new View(this);
        setCircleColor(healthDot, WARN);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(10), dp(10));
        dotLp.rightMargin = dp(8);
        head.addView(healthDot, dotLp);

        healthHeadline = new TextView(this);
        healthHeadline.setText("正在检测服务状态");
        healthHeadline.setTextSize(15.5f);
        healthHeadline.setTypeface(Typeface.DEFAULT_BOLD);
        healthHeadline.setTextColor(TEXT);
        head.addView(healthHeadline, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        healthBadge = new TextView(this);
        healthBadge.setTextSize(11f);
        healthBadge.setTypeface(Typeface.DEFAULT_BOLD);
        healthBadge.setPadding(dp(9), dp(3), dp(9), dp(3));
        setBadge(healthBadge, "检测中", WARN, WARN_SOFT);
        head.addView(healthBadge);
        overviewCard.addView(head);

        overviewCard.addView(makeDivider(12, 6));
        ovModVal = addStatusKvRow(overviewCard, "LSPosed 模块");
        overviewCard.addView(makeHairlineDivider());
        ovHookVal = addStatusKvRow(overviewCard, "QQ 内核通道");
        overviewCard.addView(makeHairlineDivider());
        ovIslandVal = addStatusKvRow(overviewCard, "星河岛官方 SDK");
        overviewCard.addView(makeHairlineDivider());
        ovRootVal = addStatusKvRow(overviewCard, "Root 权限");

        overviewCard.addView(makeDivider(6, 4));
        LinearLayout detailLink = new LinearLayout(this);
        detailLink.setOrientation(LinearLayout.HORIZONTAL);
        detailLink.setGravity(Gravity.CENTER_VERTICAL);
        detailLink.setPadding(0, dp(8), 0, dp(2));

        UiVectorIconView pulse = new UiVectorIconView(this, UiVectorIconView.Kind.ACTIVITY_PULSE, ACCENT);
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(dp(16), dp(16));
        pLp.rightMargin = dp(8);
        detailLink.addView(pulse, pLp);

        TextView detailText = new TextView(this);
        detailText.setText("查看完整链路明细与 QQ 隐藏保护");
        detailText.setTextSize(13f);
        detailText.setTypeface(Typeface.DEFAULT_BOLD);
        detailText.setTextColor(ACCENT_DARK);
        detailLink.addView(detailText, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        UiVectorIconView chev = new UiVectorIconView(this, UiVectorIconView.Kind.CHEVRON_RIGHT, ACCENT_DARK);
        detailLink.addView(chev, new LinearLayout.LayoutParams(dp(15), dp(15)));

        detailLink.setOnClickListener(v -> openSubPage(SUB_DIAGNOSTICS, PAGE_RELAY));
        attachSpringTouch(detailLink);
        overviewCard.addView(detailLink);

        page.addView(overviewCard);

        // 2. 常用操作（蔚蓝×紫藤双色折射光晕玻璃）
        page.addView(makeGroupLabel("作用域维护", 16));
        LinearLayout actionCard = makeGlassCard(0x4E06B6D4, 0x488B5CF6);

        restartBtn = makePrimaryDialogButton("重启作用域（SystemUI / QQ）", ACCENT);
        restartBtn.setPadding(dp(16), dp(12), dp(16), dp(12));
        restartBtn.setOnClickListener(v -> restartScope());
        attachSpringTouch(restartBtn);
        actionCard.addView(restartBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView restartHint = new TextView(this);
        restartHint.setText("仅重启 SystemUI 与 QQ 并同步通道密钥，绝不干预星流前后台");
        restartHint.setTextSize(11.8f);
        restartHint.setTextColor(TEXT3);
        restartHint.setGravity(Gravity.CENTER);
        restartHint.setPadding(0, dp(8), 0, 0);
        actionCard.addView(restartHint);

        actionResult = new TextView(this);
        actionResult.setTextSize(12.2f);
        actionResult.setTypeface(Typeface.DEFAULT_BOLD);
        actionResult.setTextColor(ACCENT_DARK);
        actionResult.setGravity(Gravity.CENTER);
        actionResult.setPadding(dp(10), dp(8), dp(10), dp(8));
        GradientDrawable arBg = new GradientDrawable();
        arBg.setColor(ACCENT_SOFT);
        arBg.setCornerRadius(dp(10));
        actionResult.setBackground(arBg);
        actionResult.setVisibility(View.GONE);
        LinearLayout.LayoutParams arLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        arLp.topMargin = dp(10);
        actionCard.addView(actionResult, arLp);

        page.addView(actionCard);

        // 3. 模块联动快捷入口（樱粉×翡翠极光玻璃）
        page.addView(makeGroupLabel("联动功能", 16));
        LinearLayout quickCard = makeGlassCard(0x4AF472B6, 0x4610B981);
        quickCard.setPadding(dp(15), dp(4), dp(15), dp(4));

        relayFacePaySub = addNavListRow(
                quickCard,
                UiVectorIconView.Kind.FACE_SCAN,
                0xFF6366F1,
                "人脸支付动画工坊",
                "20 套原创版式 · 双引擎实时预览",
                () -> selectBottomTab(PAGE_FACEPAY));

        quickCard.addView(makeHairlineDivider());

        relaySdkSub = addNavListRow(
                quickCard,
                UiVectorIconView.Kind.ISLAND_CAPSULE,
                0xFF0D9488,
                "星河岛官方 SDK 测试与策略",
                "共享官方公开 SDK 0.1.3 · 发送 6 秒测试卡片",
                () -> openSubPage(SUB_ENGINE, PAGE_RELAY));

        page.addView(quickCard);
        return page;
    }

    // ───────────────────── 一级页 2：设置（系统、隐蔽保护与合规） ─────────────────────

    private View buildSettingsPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        // 分组 1：后台保活与作用域
        page.addView(makeGroupLabel("后台保活与作用域", 0));
        LinearLayout sysCard = makeCleanCard();

        LinearLayout wdRow = new LinearLayout(this);
        wdRow.setOrientation(LinearLayout.HORIZONTAL);
        wdRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout wdTextCol = new LinearLayout(this);
        wdTextCol.setOrientation(LinearLayout.VERTICAL);
        TextView wdTitle = new TextView(this);
        wdTitle.setText("后台防冻结看门狗（可选）");
        wdTitle.setTextSize(14.2f);
        wdTitle.setTypeface(Typeface.DEFAULT_BOLD);
        wdTitle.setTextColor(TEXT);
        wdTextCol.addView(wdTitle);

        watchdogStatus = new TextView(this);
        watchdogStatus.setText("检测中…");
        watchdogStatus.setTextSize(12f);
        watchdogStatus.setTextColor(TEXT2);
        watchdogStatus.setPadding(0, dp(3), dp(8), 0);
        wdTextCol.addView(watchdogStatus);

        wdRow.addView(wdTextCol, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        watchdogSwitch = makeStyledSwitch();
        watchdogSwitch.setChecked(isWatchdogPrefEnabled());
        watchdogSwitch.setOnCheckedChangeListener((btn, isChecked) -> {
            if (updatingWatchdogUi) return;
            if (!isRiskAcked()) {
                setWatchdogSwitchChecked(false);
                showRiskDisclosureDialog(true);
                return;
            }
            if (isChecked) {
                setWatchdogSwitchChecked(false);
                showWatchdogConsentDialog();
            } else {
                disableWatchdog();
            }
        });
        wdRow.addView(watchdogSwitch);
        sysCard.addView(wdRow);

        TextView wdDesc = new TextView(this);
        wdDesc.setText("仅维持本应用不被冻结并在回复时按需解冻 QQ；绝不干预星流前后台与任务栈；关闭即删脚本，卸载后自动自检清理。");
        wdDesc.setTextSize(11.8f);
        wdDesc.setTextColor(TEXT3);
        wdDesc.setLineSpacing(dp(2f), 1f);
        LinearLayout.LayoutParams wdlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wdlp.topMargin = dp(8);
        sysCard.addView(wdDesc, wdlp);

        cleanLegacyWatchdogBtn = makeSecondaryButton("清除残留看门狗脚本");
        cleanLegacyWatchdogBtn.setTextColor(DANGER);
        cleanLegacyWatchdogBtn.setVisibility(View.GONE);
        cleanLegacyWatchdogBtn.setOnClickListener(v -> disableWatchdog());
        LinearLayout.LayoutParams cllp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cllp.topMargin = dp(10);
        sysCard.addView(cleanLegacyWatchdogBtn, cllp);

        // SystemUI 作用域同步状态
        sysCard.addView(makeDivider(12, 10));
        LinearLayout sysUiRow = new LinearLayout(this);
        sysUiRow.setOrientation(LinearLayout.HORIZONTAL);
        sysUiRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout sysUiCol = new LinearLayout(this);
        sysUiCol.setOrientation(LinearLayout.VERTICAL);
        TextView sysUiTitle = new TextView(this);
        sysUiTitle.setText("SystemUI 作用域与配置同步");
        sysUiTitle.setTextSize(14f);
        sysUiTitle.setTypeface(Typeface.DEFAULT_BOLD);
        sysUiTitle.setTextColor(TEXT);
        sysUiCol.addView(sysUiTitle);

        settingsSysUiSub = new TextView(this);
        settingsSysUiSub.setText("检测中…");
        settingsSysUiSub.setTextSize(11.8f);
        settingsSysUiSub.setTextColor(TEXT3);
        settingsSysUiSub.setPadding(0, dp(3), dp(8), 0);
        sysUiCol.addView(settingsSysUiSub);

        sysUiRow.addView(sysUiCol, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        settingsSysUiBadge = new TextView(this);
        settingsSysUiBadge.setTextSize(11f);
        settingsSysUiBadge.setTypeface(Typeface.DEFAULT_BOLD);
        settingsSysUiBadge.setPadding(dp(8), dp(3), dp(8), dp(3));
        sysUiRow.addView(settingsSysUiBadge);
        sysCard.addView(sysUiRow);

        settingsRequestScopeBtn = makePrimaryDialogButton("申请 com.android.systemui 作用域", ACCENT);
        settingsRequestScopeBtn.setVisibility(View.GONE);
        settingsRequestScopeBtn.setOnClickListener(v -> {
            if (facePayPanel != null) facePayPanel.requestSystemUiScopeFromExternal();
        });
        LinearLayout.LayoutParams srLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        srLp.topMargin = dp(10);
        sysCard.addView(settingsRequestScopeBtn, srLp);

        page.addView(sysCard);

        // 分组 2：隐蔽保护与合规
        page.addView(makeGroupLabel("隐蔽保护与合规告知", 16));
        LinearLayout secCard = makeCleanCard();
        secCard.setPadding(dp(15), dp(4), dp(15), dp(4));

        addNavListRow(
                secCard,
                UiVectorIconView.Kind.SHIELD,
                OK,
                "QQ 环境隐藏（EnvSpoof）与链路明细",
                "6 组反检测 · Provider 隐匿 · QQ 进程零加载人脸代码",
                () -> openSubPage(SUB_DIAGNOSTICS, PAGE_SETTINGS));

        secCard.addView(makeHairlineDivider());

        addNavListRow(
                secCard,
                UiVectorIconView.Kind.ACTIVITY_PULSE,
                ACCENT,
                "人脸支付动效合规边界",
                "仅运行于 SystemUI · 零支付 App 注入 · 零密码托管",
                this::showFacePayComplianceDialog);

        secCard.addView(makeHairlineDivider());

        addNavListRow(
                secCard,
                UiVectorIconView.Kind.SLIDERS,
                WARN,
                "使用前风险与权限告知",
                "严格仅 QQ · 不申请 INTERNET 权限 · 查阅完整 7 条声明",
                () -> showRiskDisclosureDialog(false));

        page.addView(secCard);

        // 分组 3：关于
        page.addView(makeGroupLabel("关于", 16));
        LinearLayout aboutCard = makeCleanCard();
        addStaticKvRow(aboutCard, "应用版本", "Astralshore v" + getVersionName() + " (" + BuildConfig.VERSION_CODE + ")");
        aboutCard.addView(makeHairlineDivider());
        addStaticKvRow(aboutCard, "应用包名", getPackageName());
        aboutCard.addView(makeHairlineDivider());
        addStaticKvRow(aboutCard, "开源许可", "Apache-2.0（源码）/ PolyForm NC（SDK）");
        aboutCard.addView(makeHairlineDivider());
        addStaticKvRow(aboutCard, "网络权限", "零 INTERNET 权限（纯本机运行）");
        aboutCard.addView(makeHairlineDivider());
        addStaticKvRow(aboutCard, "安装包签名", formatSignatureSummary(readCurrentApkCertSha256()));
        aboutCard.addView(makeHairlineDivider());
        addNavListRow(
                aboutCard,
                UiVectorIconView.Kind.SPARKLE_DICE,
                SAKURA,
                "重播开启动画",
                "每次打开自动播放 · 欣赏「星海初绽」60/120fps 全屏开屏动效（轻触可跳过）",
                () -> playLaunchIntro(false));
        page.addView(aboutCard);

        return page;
    }

    /** 读取当前已安装 APK 签名证书的 SHA-256 指纹（冒号分隔大写十六进制），失败返回 null。 */
    @SuppressWarnings("deprecation")
    private String readCurrentApkCertSha256() {
        try {
            PackageManager pm = getPackageManager();
            PackageInfo pi = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                    ? pm.getPackageInfo(getPackageName(),
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES))
                    : pm.getPackageInfo(getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES);
            SigningInfo si = pi == null ? null : pi.signingInfo;
            if (si == null) return null;
            Signature[] sigs = si.hasMultipleSigners()
                    ? si.getApkContentsSigners()
                    : si.getSigningCertificateHistory();
            if (sigs == null || sigs.length == 0 || sigs[0] == null) return null;
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(sigs[0].toByteArray());
            StringBuilder sb = new StringBuilder(digest.length * 3);
            for (int i = 0; i < digest.length; i++) {
                if (i > 0) sb.append(':');
                sb.append(String.format(Locale.US, "%02X", digest[i] & 0xFF));
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 格式化当前安装包签名摘要，明确区分官方预编译包与开源社区自编译包（纯静态可测）。 */
    static String formatSignatureSummary(String certSha256Colon) {
        if (certSha256Colon == null) return "未知";
        String norm = certSha256Colon.trim().toUpperCase(Locale.US);
        if (norm.isEmpty()) return "未知";
        String abbr = norm.length() > 20
                ? norm.substring(0, 11) + "…" + norm.substring(norm.length() - 8)
                : norm;
        if (OFFICIAL_CERT_SHA256.equals(norm)) {
            return "官方构建 (" + abbr + ")";
        }
        return "自编译构建 (" + abbr + ")";
    }

    // ───────────────────── 二级页 A：运行链路与 QQ 隐藏详情 ─────────────────────

    private View buildDiagnosticsSubPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        page.addView(makeGroupLabel("系统与模块运行明细", 0));
        LinearLayout detailCard = makeCleanCard();
        detModVal = addStatusKvRow(detailCard, "LSPosed 模块激活");
        detailCard.addView(makeHairlineDivider());
        detApiVal = addStatusKvRow(detailCard, "LSP API 版本");
        detailCard.addView(makeHairlineDivider());
        detHookVal = addStatusKvRow(detailCard, "Hook QQ 内核通道");
        detailCard.addView(makeHairlineDivider());
        detRootVal = addStatusKvRow(detailCard, "Root 权限");
        detailCard.addView(makeHairlineDivider());
        detIslandVal = addStatusKvRow(detailCard, "星河岛官方 SDK");
        detailCard.addView(makeHairlineDivider());
        detVerVal = addStatusKvRow(detailCard, "应用版本号");
        page.addView(detailCard);

        page.addView(makeGroupLabel("QQ 进程隐藏隔离保护（EnvSpoof）", 16));
        LinearLayout guardCard = makeCleanCard();

        addGuardCheckItem(guardCard,
                "QQ 进程字节码层零加载人脸模块",
                "IslandRelayModule 仅在 com.android.systemui 进程经静态桥接懒加载人脸动效，QQ 进程零类引用、零附加 Hook、零额外线程。");
        guardCard.addView(makeHairlineDivider());
        addGuardCheckItem(guardCard,
                "包名与 ContentProvider 全量隐匿",
                "拦截 PackageManager 枚举与直查，隐藏 com.islandrelay / com.facepayisland / com.astraflow.tool，并阻断 queryContentProviders / resolveContentProvider / getProviderInfo 探测 IslandBridge 与 XposedService。");
        guardCard.addView(makeHairlineDivider());
        addGuardCheckItem(guardCard,
                "6 组系统属性、路径与 Turing maps 清洗",
                "覆盖 SystemProperties、规范化路径与 .ilr_t/.ilr_p 通道文件隐藏、Settings/Debug、Runtime.exec 及 Turing 209311 环境 Map 与 maps 文本过滤。");
        guardCard.addView(makeHairlineDivider());
        addGuardCheckItem(guardCard,
                "Release 零日志与包名扁平化",
                "生产包经 R8 物理移除 android.util.Log 与调试日志，内部类全部扁平化至 a.* 且抹除源文件名，防止 QQ 侧栈回溯与 logcat 探测。");

        page.addView(guardCard);
        return page;
    }

    // ───────────────────── UI 组件工厂 ─────────────────────

    private LinearLayout makeCleanCard() {
        return makeGlassCard(0x4638BDF8, 0x42F472B6);
    }

    private LinearLayout makeGlassCard(int glowA, int glowB) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(15), dp(14), dp(15), dp(14));
        card.setBackground(VibrantGlassDrawable.card(
                getResources().getDisplayMetrics().density, glowA, glowB));
        card.setElevation(dp(6));
        return card;
    }

    private View makeGroupLabel(String label, int topMarginDp) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.HORIZONTAL);
        wrap.setGravity(Gravity.CENTER_VERTICAL);
        wrap.setPadding(dp(10), dp(5), dp(12), dp(5));
        wrap.setBackground(VibrantGlassDrawable.sectionPill(getResources().getDisplayMetrics().density));

        View bar = new View(this);
        GradientDrawable barBg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xFF38BDF8, 0xFFA855F7, 0xFFF472B6});
        barBg.setCornerRadius(dp(99));
        bar.setBackground(barBg);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(dp(3.5f), dp(12));
        bLp.rightMargin = dp(7);
        wrap.addView(bar, bLp);

        TextView h = new TextView(this);
        h.setText(label);
        h.setTextSize(12.2f);
        h.setTypeface(Typeface.DEFAULT_BOLD);
        h.setTextColor(TEXT);
        wrap.addView(h);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(2);
        lp.topMargin = dp(topMarginDp);
        lp.bottomMargin = dp(8);
        wrap.setLayoutParams(lp);
        return wrap;
    }

    private TextView addStatusKvRow(LinearLayout parent, String label) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(10), 0, dp(10));

        TextView k = new TextView(this);
        k.setText(label);
        k.setTextSize(13.5f);
        k.setTextColor(TEXT2);
        row.addView(k, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView v = new TextView(this);
        v.setText("检测中…");
        v.setTextSize(13.5f);
        v.setTypeface(Typeface.DEFAULT_BOLD);
        v.setTextColor(TEXT);
        v.setSingleLine(true);
        v.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(v);

        parent.addView(row);
        return v;
    }

    private void addStaticKvRow(LinearLayout parent, String label, String value) {
        TextView v = addStatusKvRow(parent, label);
        v.setText(value);
        v.setTextColor(TEXT);
        v.setTypeface(Typeface.DEFAULT);
    }

    private TextView addNavListRow(LinearLayout parent,
                                   UiVectorIconView.Kind iconKind,
                                   int iconColor,
                                   String title,
                                   String subtitle,
                                   Runnable onClick) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(12), 0, dp(12));

        FrameLayout iconBox = new FrameLayout(this);
        int endIconColor;
        if (iconColor == 0xFF6366F1 || iconColor == VIOLET) {
            endIconColor = 0xFFEC4899;
        } else if (iconColor == 0xFF0D9488 || iconColor == OK) {
            endIconColor = 0xFF0EA5E9;
        } else if (iconColor == WARN) {
            endIconColor = 0xFFF97316;
        } else if (iconColor == SAKURA) {
            endIconColor = 0xFF8B5CF6;
        } else {
            endIconColor = 0xFF6366F1;
        }
        GradientDrawable ibg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{iconColor, endIconColor});
        ibg.setCornerRadius(dp(11));
        ibg.setStroke(dp(1), 0x66FFFFFF);
        iconBox.setBackground(ibg);
        iconBox.setElevation(dp(2));
        UiVectorIconView icon = new UiVectorIconView(this, iconKind, Color.WHITE);
        FrameLayout.LayoutParams iLp = new FrameLayout.LayoutParams(dp(18), dp(18));
        iLp.gravity = Gravity.CENTER;
        iconBox.addView(icon, iLp);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(dp(36), dp(36));
        bLp.rightMargin = dp(11);
        row.addView(iconBox, bLp);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(14f);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(TEXT);
        col.addView(t);

        TextView s = new TextView(this);
        s.setText(subtitle);
        s.setTextSize(11.8f);
        s.setTextColor(TEXT3);
        s.setPadding(0, dp(2), dp(8), 0);
        s.setSingleLine(true);
        s.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(s);

        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        UiVectorIconView chev = new UiVectorIconView(this, UiVectorIconView.Kind.CHEVRON_RIGHT, TEXT3);
        row.addView(chev, new LinearLayout.LayoutParams(dp(16), dp(16)));

        row.setOnClickListener(v -> onClick.run());
        attachSpringTouch(row);
        parent.addView(row);
        return s;
    }

    private void addGuardCheckItem(LinearLayout parent, String title, String desc) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(10), 0, dp(10));

        FrameLayout iconWrap = new FrameLayout(this);
        GradientDrawable ibg = new GradientDrawable();
        ibg.setShape(GradientDrawable.OVAL);
        ibg.setColor(OK_SOFT);
        iconWrap.setBackground(ibg);
        UiVectorIconView check = new UiVectorIconView(this, UiVectorIconView.Kind.CHECK, OK);
        FrameLayout.LayoutParams cLp = new FrameLayout.LayoutParams(dp(12), dp(12));
        cLp.gravity = Gravity.CENTER;
        iconWrap.addView(check, cLp);
        LinearLayout.LayoutParams wLp = new LinearLayout.LayoutParams(dp(22), dp(22));
        wLp.topMargin = dp(2);
        wLp.rightMargin = dp(10);
        row.addView(iconWrap, wLp);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(13.8f);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(TEXT);
        col.addView(t);

        TextView d = new TextView(this);
        d.setText(desc);
        d.setTextSize(12f);
        d.setTextColor(TEXT2);
        d.setLineSpacing(dp(2), 1.05f);
        d.setPadding(0, dp(3), 0, 0);
        col.addView(d);

        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        parent.addView(row);
    }

    private Switch makeStyledSwitch() {
        Switch sw = new Switch(this);
        int[][] states = new int[][]{
                new int[]{android.R.attr.state_checked},
                new int[]{-android.R.attr.state_checked}
        };
        sw.setThumbTintList(new ColorStateList(states, new int[]{0xFFF472B6, 0xFFE2E8F0}));
        sw.setTrackTintList(new ColorStateList(states, new int[]{0x99A855F7, 0x55FFFFFF}));
        return sw;
    }

    private Button makeSecondaryButton(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(13.8f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(0xFFE0F2FE);
        GradientDrawable rbg = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0x3838BDF8, 0x388B5CF6});
        rbg.setCornerRadius(dp(13));
        rbg.setStroke(dp(1.2f), 0x8838BDF8);
        b.setBackground(rbg);
        b.setPadding(dp(16), dp(11), dp(16), dp(11));
        b.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return b;
    }

    private View makeDivider(int topDp, int bottomDp) {
        View v = new View(this);
        v.setBackgroundColor(DIVIDER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        lp.topMargin = dp(topDp);
        lp.bottomMargin = dp(bottomDp);
        v.setLayoutParams(lp);
        return v;
    }

    private View makeHairlineDivider() {
        View v = new View(this);
        v.setBackgroundColor(DIVIDER);
        v.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
        return v;
    }

    private void setBadge(TextView tv, String text, int fg, int bg) {
        if (tv == null) return;
        tv.setText(text);
        tv.setTextColor(fg);
        GradientDrawable d = new GradientDrawable();
        d.setColor(bg);
        d.setCornerRadius(dp(99));
        tv.setBackground(d);
    }

    private void setCircleColor(View v, int color) {
        if (v == null) return;
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        v.setBackground(d);
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private void attachSpringTouch(View target) {
        target.setOnTouchListener((v, event) -> {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                v.animate().cancel();
                v.animate().scaleX(0.97f).scaleY(0.97f).setDuration(80L).start();
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                v.animate().cancel();
                v.animate().scaleX(1f).scaleY(1f)
                        .setDuration(130L)
                        .setInterpolator(new OvershootInterpolator(1.5f))
                        .start();
            }
            return false;
        });
    }

    private static int blendWithWhite(int color, float whiteRatio) {
        float inv = 1f - whiteRatio;
        int r = Math.round(Color.red(color) * inv + 255f * whiteRatio);
        int g = Math.round(Color.green(color) * inv + 255f * whiteRatio);
        int b = Math.round(Color.blue(color) * inv + 255f * whiteRatio);
        return Color.rgb(Math.min(255, r), Math.min(255, g), Math.min(255, b));
    }

    private void setWatchdogSwitchChecked(boolean checked) {
        if (watchdogSwitch == null) return;
        updatingWatchdogUi = true;
        try {
            watchdogSwitch.setChecked(checked);
        } finally {
            updatingWatchdogUi = false;
        }
    }

    private void syncFacePaySummaries() {
        if (facePayPanel == null) return;
        if (relayFacePaySub != null) {
            relayFacePaySub.setText(facePayPanel.getRelayOverviewSummary());
        }
        if (settingsSysUiBadge != null && settingsSysUiSub != null) {
            boolean active = facePayPanel.isSystemUiActivated();
            setBadge(settingsSysUiBadge,
                    facePayPanel.getSystemUiStatusLabel(),
                    active ? OK : WARN,
                    active ? OK_SOFT : WARN_SOFT);
            settingsSysUiSub.setText(facePayPanel.getSystemUiDetailSummary());
            if (settingsRequestScopeBtn != null) {
                boolean showBtn = XposedServiceHolder.available() && !XposedServiceHolder.isSystemUiInScope();
                settingsRequestScopeBtn.setVisibility(showBtn ? View.VISIBLE : View.GONE);
            }
        }
    }

    private void showActionMessage(String msg) {
        if (actionResult == null) return;
        if (msg == null || msg.isEmpty()) {
            actionResult.setVisibility(View.GONE);
        } else {
            actionResult.setText(msg);
            actionResult.setVisibility(View.VISIBLE);
        }
    }

    private int statusBarHeight() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                int top = getWindowManager().getCurrentWindowMetrics().getWindowInsets()
                        .getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top;
                if (top > 0) return top;
            } else {
                WindowInsets insets = getWindow().getDecorView().getRootWindowInsets();
                int top = extractStatusBarInset(insets);
                if (top > 0) return top;
            }
        } catch (Throwable ignored) {}
        return dp(24);
    }

    private int navBarHeight() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                int bottom = getWindowManager().getCurrentWindowMetrics().getWindowInsets()
                        .getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom;
                if (bottom >= 0) return bottom;
            } else {
                WindowInsets insets = getWindow().getDecorView().getRootWindowInsets();
                int bottom = extractNavBarInset(insets);
                if (bottom >= 0) return bottom;
            }
        } catch (Throwable ignored) {}
        return dp(24);
    }

    @SuppressWarnings("deprecation")
    private int extractStatusBarInset(WindowInsets insets) {
        if (insets == null) return 0;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return insets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top;
        }
        return insets.getSystemWindowInsetTop();
    }

    @SuppressWarnings("deprecation")
    private int extractNavBarInset(WindowInsets insets) {
        if (insets == null) return -1;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return insets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom;
        }
        return insets.getSystemWindowInsetBottom();
    }

    private void setVal(TextView tv, String text, int color) {
        if (tv == null) return;
        tv.setText(text);
        tv.setTextColor(color);
    }

    // ───────────────────── 检测与状态刷新 ─────────────────────

    private void refresh() {
        ui.post(() -> new Thread(() -> {
            boolean root = RootUi.available();
            String modState = root ? detectModuleState() : "需 Root 检测";
            boolean modActive = "已激活".equals(modState);
            String api = root ? detectLspApiVersion() : readModulePropApi();
            String[] hook = root ? detectHookQq() : new String[]{"未检测", "2"};
            IslandBridge bridge = IslandBridge.get(this);
            boolean hostInstalled = bridge.isHostInstalled();
            IslandClient.State islandState = bridge.state();
            String ver = getVersionName();
            boolean wdInstalled = root && isWatchdogInstalled();
            boolean wdPref = isWatchdogPrefEnabled();

            ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                int modColor = modActive ? OK : (modState.startsWith("已启用") ? WARN : DANGER);
                int apiColor = api.startsWith("未检测") ? WARN : OK;
                int hookColor = "1".equals(hook[1]) ? OK : ("2".equals(hook[1]) ? WARN : DANGER);
                int rootColor = root ? OK : DANGER;

                String modCombined = modState + (api.startsWith("未检测") ? "" : " · API " + api);
                setVal(ovModVal, modCombined, modColor);
                setVal(ovHookVal, hook[0], hookColor);
                setVal(ovRootVal, root ? "已获取" : "未获取", rootColor);

                setVal(detModVal, modState, modColor);
                setVal(detApiVal, api, apiColor);
                setVal(detHookVal, hook[0], hookColor);
                setVal(detRootVal, root ? "已获取" : "未获取", rootColor);
                setVal(detVerVal, "v" + ver, ACCENT_DARK);

                renderIslandState(hostInstalled, islandState);
                renderOverallHealth(root, modActive, "1".equals(hook[1]),
                        hostInstalled && islandState == IslandClient.State.READY);
                renderWatchdogState(wdPref, wdInstalled);
                syncFacePaySummaries();
            });
        }).start());
    }

    private void renderOverallHealth(boolean rootOk, boolean modOk, boolean hookOk, boolean islandOk) {
        if (rootOk && modOk && hookOk && islandOk) {
            setCircleColor(healthDot, OK);
            healthHeadline.setText("全部核心链路运行正常");
            setBadge(healthBadge, "全部就绪", OK, OK_SOFT);
        } else if (!rootOk) {
            setCircleColor(healthDot, DANGER);
            healthHeadline.setText("未获取 Root 权限");
            setBadge(healthBadge, "需授权", DANGER, DANGER_SOFT);
        } else {
            setCircleColor(healthDot, WARN);
            healthHeadline.setText("部分链路待加载或等待连接");
            setBadge(healthBadge, "待就绪", WARN, WARN_SOFT);
        }
    }

    private void renderIslandState(boolean hostInstalled, IslandClient.State state) {
        String text;
        int color;
        if (!hostInstalled || state == IslandClient.State.NOT_INSTALLED) {
            text = "未安装/不兼容";
            color = DANGER;
        } else if (state == IslandClient.State.READY) {
            text = "已连接 READY";
            color = OK;
        } else if (state == IslandClient.State.REJECTED) {
            text = "连接被拒";
            color = DANGER;
        } else {
            text = "等待连接";
            color = WARN;
        }
        setVal(ovIslandVal, text, color);
        setVal(detIslandVal, text, color);
        if (relaySdkSub != null) {
            relaySdkSub.setText(text + " · 共享官方 SDK 0.1.3 · 6 秒测试卡片");
        }
    }

    private void renderWatchdogState(boolean prefEnabled, boolean scriptExists) {
        if (prefEnabled && scriptExists) {
            setWatchdogSwitchChecked(true);
            setVal(watchdogStatus, "已启用（含卸载自检清理）", OK);
            cleanLegacyWatchdogBtn.setVisibility(View.GONE);
        } else if (prefEnabled) {
            setWatchdogSwitchChecked(true);
            setVal(watchdogStatus, "已授权（脚本未部署，可重新开关或重启作用域）", WARN);
            cleanLegacyWatchdogBtn.setVisibility(View.GONE);
        } else if (scriptExists) {
            setWatchdogSwitchChecked(false);
            setVal(watchdogStatus, "检测到旧版或残留脚本，建议清除或重新同意开启", WARN);
            cleanLegacyWatchdogBtn.setVisibility(View.VISIBLE);
        } else {
            setWatchdogSwitchChecked(false);
            setVal(watchdogStatus, "未启用（默认关闭）", TEXT2);
            cleanLegacyWatchdogBtn.setVisibility(View.GONE);
        }
    }

    private String getVersionName() {
        try {
            String v = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            if (v != null && !v.isEmpty()) return v;
        } catch (Throwable ignored) {}
        return BuildConfig.VERSION_NAME;
    }

    private boolean isWatchdogInstalled() {
        String out = execRoot("test -f " + WATCHDOG_PATH + " && echo yes || echo no");
        return out != null && out.contains("yes");
    }

    private String detectLspApiVersion() {
        String hit = execRoot("grep -a -o 'libxposed api [0-9]*' /data/adb/lspd/log/modules_*.log 2>/dev/null | tail -1");
        if (hit != null) {
            hit = hit.trim();
            if (hit.startsWith("libxposed api ")) {
                return hit.substring("libxposed api ".length()).trim();
            }
        }
        return readModulePropApi();
    }

    private String readModulePropApi() {
        try (java.io.InputStream is = getClassLoader().getResourceAsStream("META-INF/xposed/module.prop")) {
            if (is != null) {
                BufferedReader r = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8));
                String line;
                while ((line = r.readLine()) != null) {
                    line = line.trim();
                    if (line.startsWith("targetApiVersion=") || line.startsWith("minApiVersion=")) {
                        return line.substring(line.indexOf('=') + 1).trim();
                    }
                }
            }
        } catch (Throwable ignored) {}
        return "未检测";
    }

    /** 检测 QQ 进程内 CommandServer 是否在线（优先读 .ilr_p，否则检查候选端口）。 */
    private String detectQqPort() {
        String pf = execRoot("cat " + ChannelAuth.qqPortFile() + " 2>/dev/null; true");
        if (pf != null) {
            String p = pf.trim();
            if (p.matches("\\d{2,5}")) {
                int port = Integer.parseInt(p);
                String hex = String.format(Locale.ROOT, "%04X", port);
                String hit = execRoot("grep -i :" + hex + " /proc/net/tcp /proc/net/tcp6 2>/dev/null | head -1");
                if (hit != null && !hit.trim().isEmpty()) return hit.trim();
            }
        }
        String all = execRoot("grep -i -E ':BA69|:BA6A|:BA6B|:BA6C' /proc/net/tcp /proc/net/tcp6 2>/dev/null | head -1");
        return all == null ? null : all.trim();
    }

    /** 返回 {短文本, 级别(1=成功 2=待定 0=失败)} */
    private String[] detectHookQq() {
        String logHit = execRoot("grep -a 'com.tencent.mobileqq' /data/adb/lspd/log/modules_*.log 2>/dev/null | "
                + "grep -a 'com.islandrelay' | tail -1");
        boolean inLog = logHit != null && !logHit.trim().isEmpty();
        String port = detectQqPort();
        boolean qqUp = port != null && !port.trim().isEmpty();
        String maps = execRoot("P=$(pidof com.tencent.mobileqq | awk '{print $1}'); "
                + "[ -n \"$P\" ] && grep -a -c islandrelay /proc/$P/maps 2>/dev/null; true");
        boolean inMaps = maps != null && !maps.trim().equals("0") && !maps.trim().isEmpty();
        if (qqUp || inMaps) return new String[]{"已成功", "1"};
        if (inLog) return new String[]{"待加载", "2"};
        return new String[]{"未成功", "0"};
    }

    /** 短状态文本：已激活 / 已启用未加载 / 未激活 / 未检测到LSPosed */
    private String detectModuleState() {
        String lsp = execRoot("test -d /data/adb/lspd && echo yes || echo no");
        boolean hasLspd = lsp != null && lsp.contains("yes");
        if (!hasLspd) {
            return "未检测到LSPosed";
        }
        String db = execRoot("grep -a -c 'com.islandrelay' /data/adb/lspd/config/modules_config.db 2>/dev/null; true");
        boolean inConfig = db != null && !db.trim().equals("0") && !db.trim().isEmpty();
        String logHit = execRoot("L=$(ls -t /data/adb/lspd/log/modules_*.log 2>/dev/null | head -1); "
                + "grep -a 'com.islandrelay' \"$L\" 2>/dev/null | grep -a -E "
                + "'module loaded|hook installed|hookPendingIntent installed|installing notify hook|package loaded' | tail -1");
        boolean loaded = logHit != null && !logHit.trim().isEmpty();
        String port = detectQqPort();
        boolean qqSideUp = port != null && !port.trim().isEmpty();
        boolean serviceUp = XposedServiceHolder.available();
        String sysCh = ChannelAuth.sysuiChannelFile();
        String sysuiHit = execRoot(
                "if [ -f " + sysCh + " ]; then "
                + "dumpsys activity broadcasts 2>/dev/null | grep -m 1 -F '" + ReplyKeys.ACTION_REPLY_EXEC + "'; "
                + "fi; true");
        boolean sysuiSideUp = sysuiHit != null && !sysuiHit.trim().isEmpty();

        Log.i(TAG, "detectModuleState inConfig=" + inConfig + " loaded=" + loaded
                + " qqSideUp=" + qqSideUp + " sysuiSideUp=" + sysuiSideUp + " serviceUp=" + serviceUp);

        return resolveModuleState(true, inConfig, loaded, qqSideUp, sysuiSideUp, serviceUp);
    }

    /** 模块激活状态综合判定（纯静态方法，便于单元测试；适配 release 零日志）。 */
    static String resolveModuleState(boolean hasLspd, boolean inConfig, boolean logLoaded,
                                     boolean qqSideUp, boolean sysuiSideUp, boolean xposedServiceUp) {
        if (!hasLspd) return "未检测到LSPosed";
        if (logLoaded || qqSideUp || sysuiSideUp || xposedServiceUp) return "已激活";
        if (inConfig) return "已启用未加载";
        return "未激活";
    }

    // ───────────────────── 同意后的本应用自身授权（零敏感通知静默赋权 · 零星流干预 · 零静默看门狗） ─────────────────────

    static String buildSelfGrantCmd(String pkg) {
        return "cmd notification allow_listener " + pkg + "/" + pkg + ".RelayListener; "
                + "pm grant " + pkg + " android.permission.POST_NOTIFICATIONS; "
                + "dumpsys deviceidle whitelist +" + pkg + "; "
                + "cmd appops set " + pkg + " RUN_IN_BACKGROUND allow; "
                + "cmd appops set " + pkg + " RUN_ANY_IN_BACKGROUND allow; "
                + "cmd appops set " + pkg + " WAKE_LOCK allow; "
                + "am set-standby-bucket " + pkg + " active; "
                + "cmd activity unfreeze --sticky " + pkg + "; true";
    }

    private void applySelfPermissionsIfAgreed(boolean force) {
        if (!isRiskAcked()) return;
        synchronized (SetupActivity.class) {
            if (sGranting) return;
            if (!force && sSelfGranted) return;
            sGranting = true;
        }
        new Thread(() -> {
            try {
                if (!RootUi.available()) return;
                String pkg = getPackageName();
                execRoot(buildSelfGrantCmd(pkg));
                QqSocketSender.syncChannelIfAgreed(getApplicationContext());
                if (isWatchdogPrefEnabled()) {
                    deployWatchdogInternal(pkg);
                }
                sSelfGranted = true;
                Log.i(TAG, "applySelfPermissions completed pkg=" + pkg);
            } catch (Throwable t) {
                Log.w(TAG, "applySelfPermissions fail: " + t);
            } finally {
                sGranting = false;
                ui.post(this::refresh);
            }
        }).start();
    }

    // ───────────────────── 可控看门狗：同意后安装 / 随时关闭清除 / 卸载自检自删 ─────────────────────

    private void enableWatchdog() {
        watchdogSwitch.setEnabled(false);
        setVal(watchdogStatus, "正在按授权写入并启动…", ACCENT_DARK);
        new Thread(() -> {
            boolean ok = false;
            try {
                if (RootUi.available()) {
                    ok = deployWatchdogInternal(getPackageName());
                    if (ok) {
                        uiPrefs().edit().putBoolean(KEY_WATCHDOG_ENABLED, true).apply();
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "enableWatchdog fail: " + t);
            }
            final boolean fok = ok;
            ui.post(() -> {
                watchdogSwitch.setEnabled(true);
                showActionMessage(fok
                        ? "后台防冻结看门狗已启用（可随时在设置页关闭清除）"
                        : "看门狗启用失败，请确认 Root 权限后重试");
                refresh();
            });
        }).start();
    }

    private void disableWatchdog() {
        watchdogSwitch.setEnabled(false);
        cleanLegacyWatchdogBtn.setEnabled(false);
        setVal(watchdogStatus, "正在停止并清除脚本…", WARN);
        new Thread(() -> {
            boolean ok = false;
            try {
                uiPrefs().edit().putBoolean(KEY_WATCHDOG_ENABLED, false).apply();
                if (RootUi.available()) {
                    ok = execRoot(buildWatchdogRemoveCmd(WATCHDOG_PATH)) != null;
                }
            } catch (Throwable t) {
                Log.w(TAG, "disableWatchdog fail: " + t);
            }
            final boolean fok = ok;
            ui.post(() -> {
                watchdogSwitch.setEnabled(true);
                cleanLegacyWatchdogBtn.setEnabled(true);
                showActionMessage(fok
                        ? "后台看门狗已停止并彻底删除"
                        : "看门狗清理命令执行异常，请重试");
                refresh();
            });
        }).start();
    }

    private boolean deployWatchdogInternal(String pkg) {
        String appUid = String.valueOf(android.os.Process.myUid());
        String qqUid = detectUid(ReplyKeys.QQ_PACKAGE);
        String script = buildWatchdogScript(pkg, appUid, qqUid);
        String b64 = android.util.Base64.encodeToString(
                script.getBytes(StandardCharsets.UTF_8),
                android.util.Base64.NO_WRAP);
        return execRoot(buildWatchdogInstallCmd(WATCHDOG_PATH, b64)) != null;
    }

    static int parseUserIdFromUid(String uidStr) {
        if (uidStr != null) {
            String s = uidStr.trim();
            if (s.matches("\\d{1,9}")) {
                try {
                    int uid = Integer.parseInt(s);
                    if (uid >= 0) return uid / 100000;
                } catch (Throwable ignored) {}
            }
        }
        return 0;
    }

    static String buildWatchdogScript(String pkg, String appUid, String qqUid) {
        String safeApp = appUid == null ? "" : appUid.trim();
        String safeQq = qqUid == null ? "" : qqUid.trim();
        int userId = parseUserIdFromUid(safeApp);
        String appDir = String.join("/", "", "data", "user", String.valueOf(userId), pkg);
        String wakePath = appDir + "/files/wake_qq";
        return "#!/system/bin/sh\n"
                + "WD=" + WATCHDOG_PATH + "\n"
                + "PKG=" + pkg + "\n"
                + "APP_DIR=" + appDir + "\n"
                + "WAKE=" + wakePath + "\n"
                + "APP_UID=" + safeApp + "\n"
                + "QQ_UID=" + safeQq + "\n"
                + "while [ \"$(getprop sys.boot_completed 2>/dev/null)\" != \"1\" ]; do sleep 2; done\n"
                + "self_cleanup_if_uninstalled() {\n"
                + "  if [ ! -d \"$APP_DIR\" ]; then\n"
                + "    sleep 2\n"
                + "    if [ ! -d \"$APP_DIR\" ] && ! pm path \"$PKG\" 2>/dev/null | grep -q '^package:'; then\n"
                + "      rm -f \"$WD\" \"${WD}.tmp\" 2>/dev/null\n"
                + "      exit 0\n"
                + "    fi\n"
                + "  fi\n"
                + "}\n"
                + "self_cleanup_if_uninstalled\n"
                + "TICK=0\n"
                + "while true; do\n"
                + "  if [ -n \"$APP_UID\" ]; then\n"
                + "    for f in /sys/fs/cgroup/apps/uid_${APP_UID}/pid_*/cgroup.freeze; do [ -f \"$f\" ] && echo 0 > \"$f\" 2>/dev/null; done\n"
                + "  fi\n"
                + "  if [ -f \"$WAKE\" ]; then\n"
                + "    rm -f \"$WAKE\" 2>/dev/null\n"
                + "    if [ -n \"$QQ_UID\" ]; then\n"
                + "      for f in /sys/fs/cgroup/apps/uid_${QQ_UID}/pid_*/cgroup.freeze; do [ -f \"$f\" ] && echo 0 > \"$f\" 2>/dev/null; done\n"
                + "    fi\n"
                + "  fi\n"
                + "  if [ $((TICK % 10)) -eq 0 ]; then\n"
                + "    self_cleanup_if_uninstalled\n"
                + "    cmd activity unfreeze --sticky \"$PKG\" >/dev/null 2>&1\n"
                + "    P=$(pidof \"$PKG\" 2>/dev/null)\n"
                + "    if [ -z \"$P\" ]; then\n"
                + "      am start-foreground-service -n \"$PKG/.KeepAlive\" >/dev/null 2>&1\n"
                + "    else\n"
                + "      for p in $P; do echo -900 > /proc/$p/oom_score_adj 2>/dev/null; done\n"
                + "    fi\n"
                + "  fi\n"
                + "  TICK=$(( (TICK + 1) % 10 ))\n"
                + "  sleep 1\n"
                + "done\n";
    }

    static String buildWatchdogInstallCmd(String wd, String b64) {
        String tmp = wd + ".tmp";
        return "mkdir -p /data/adb/service.d || exit 1\n"
                + "base64 -d <<'__ILR_WD_EOF__' > " + tmp + "\n"
                + b64 + "\n"
                + "__ILR_WD_EOF__\n"
                + "[ $? -eq 0 ] || exit 1\n"
                + "chmod 755 " + tmp + " && mv -f " + tmp + " " + wd + " || exit 1\n"
                + "OLD=$(ps -A -o PID,ARGS | awk -v wd=\"" + wd + "\" -v self=\"$$\" "
                + "'index($0, wd)>0 && $1!=self && index($0, \"awk\")==0 "
                + "&& index($0, \"base64\")==0 && index($0, \"setsid\")==0 {print $1}')\n"
                + "[ -n \"$OLD\" ] && kill $OLD 2>/dev/null\n"
                + "setsid /system/bin/sh " + wd + " </dev/null >/dev/null 2>&1 &\n"
                + "true";
    }

    static String buildWatchdogRemoveCmd(String wd) {
        String tmp = wd + ".tmp";
        return "OLD=$(ps -A -o PID,ARGS | awk -v wd=\"" + wd + "\" -v self=\"$$\" "
                + "'index($0, wd)>0 && $1!=self && index($0, \"awk\")==0 {print $1}')\n"
                + "[ -n \"$OLD\" ] && kill $OLD 2>/dev/null\n"
                + "rm -f " + wd + " " + tmp + " 2>/dev/null\n"
                + "true";
    }

    static boolean isValidUid(String raw) {
        if (raw == null) return false;
        String s = raw.trim();
        if (!s.matches("\\d{4,7}") || "999".equals(s)) return false;
        try {
            int u = Integer.parseInt(s);
            return u >= 1000 && u != 999;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private String detectUid(String pkg) {
        try {
            int uid = getPackageManager().getPackageUid(pkg, 0);
            if (uid >= 1000 && uid != 999) return String.valueOf(uid);
        } catch (Throwable ignored) {}
        String pkgDir = ChannelAuth.pkgDataDir(ChannelAuth.currentUserId(), pkg);
        String out = execRoot("stat -c %u " + pkgDir + " 2>/dev/null");
        if (out != null && isValidUid(out)) {
            return out.trim();
        }
        Log.w(TAG, "detectUid fail pkg=" + pkg);
        return "";
    }

    // ───────────────────── 重启作用域（仅 SystemUI 与 QQ，绝不拉起星流内部组件） ─────────────────────

    static String buildRestartScopeCmd() {
        return "P=$(pidof com.android.systemui); [ -n \"$P\" ] && kill $P; "
                + "am force-stop com.tencent.mobileqq; sleep 1; "
                + "am start -n com.tencent.mobileqq/.activity.SplashActivity >/dev/null 2>&1; true";
    }

    private void restartScope() {
        if (!isRiskAcked()) {
            showRiskDisclosureDialog(true);
            return;
        }
        restartBtn.setEnabled(false);
        showActionMessage("正在重启作用域（SystemUI / QQ）…");
        new Thread(() -> {
            execRoot(buildRestartScopeCmd());
            boolean up = false;
            for (int i = 0; i < 15; i++) {
                sleep(1000);
                String port = detectQqPort();
                if (port != null && !port.trim().isEmpty()) {
                    up = true;
                    break;
                }
            }
            Log.i(TAG, "restartScope: QQ restarted, portUp=" + up);
            applySelfPermissionsIfAgreed(true);
            final boolean fup = up;
            ui.postDelayed(() -> {
                restartBtn.setEnabled(true);
                showActionMessage(fup
                        ? "作用域已重启，QQ 内核通道已恢复"
                        : "作用域已重启，QQ 服务加载中，请稍候或打开 QQ 后重试");
                refresh();
            }, 1200);
        }).start();
    }

    private void sleep(long ms) {
        try { Thread.sleep(ms); } catch (Throwable ignored) {}
    }

    // ───────────────────── 工具 ─────────────────────

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    /** 全部通过 {@link RootShell} 经 su stdin 执行（优先全局 mount namespace -M），绝不使用 -c 参数。 */
    private String execRoot(String cmd) {
        return RootShell.execForOutput(cmd, ROOT_CMD_TIMEOUT_MS, true, true, true);
    }

    private void send(String action, boolean foreground) {
        Intent i = new Intent(this, KeepAlive.class).setAction(action);
        try {
            if (foreground) startForegroundService(i);
            else startService(i);
        } catch (Throwable ignored) {
        }
    }

    private void handleExtra(Intent it) {
        if (!BuildConfig.DEBUG) return;
        String cmd = it == null ? null : it.getStringExtra("cmd");
        if (cmd == null) return;
        if ("test".equals(cmd)) send(KeepAlive.ACTION_TEST, true);
        else if ("testri".equals(cmd)) send(KeepAlive.ACTION_TEST_RI, true);
        else if ("probe".equals(cmd)) send(KeepAlive.ACTION_PROBE, true);
        else if ("sweep".equals(cmd)) send(KeepAlive.ACTION_SWEEP, true);
        else if ("dump".equals(cmd)) {
            Intent i = new Intent(this, KeepAlive.class).setAction(KeepAlive.ACTION_DUMP);
            i.putExtra("target", it.getStringExtra("target"));
            i.putExtra("text", it.getStringExtra("text"));
            try { startForegroundService(i); } catch (Throwable ignored) {}
        } else if ("send".equals(cmd)) {
            Intent i = new Intent(this, KeepAlive.class).setAction(KeepAlive.ACTION_SEND);
            i.putExtra("target", it.getStringExtra("target"));
            i.putExtra("text", it.getStringExtra("text"));
            i.putExtra("conv", it.getStringExtra("conv"));
            try { startForegroundService(i); } catch (Throwable ignored) {}
        }
    }
}
