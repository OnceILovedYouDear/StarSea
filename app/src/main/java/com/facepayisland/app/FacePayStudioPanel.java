package com.facepayisland.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import com.astraisland.sdk.IslandClient;
import com.facepayisland.core.AccentPreset;
import com.facepayisland.core.AuthConstants;
import com.facepayisland.core.CardSizePreset;
import com.facepayisland.core.FacePayConfig;
import com.facepayisland.core.OverlayTheme;
import com.facepayisland.ui.FacePayOverlayView;
import com.islandrelay.XposedServiceHolder;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import io.github.libxposed.service.IXposedScopeCallback;

/**
 * Astralshore「人脸支付动画（20 套原创版式）」多级原生工作台控制器。
 *
 * 上下级页面拆分：
 * 1. 一级页（底栏「动效」）：主开关摘要 + 深海动态预览舞台 + 20 套原创版式选择器 + 二级钻取入口；
 * 2. 二级页（外观与手感微调）：复用唯一实时舞台 + 6 档宝石色珠调色盘 + 尺寸/圆角/偏移 + 微粒/抖动开关；
 * 3. 二级页（渲染引擎与触发策略）：渲染模式 + 星河岛官方 SDK 0.1.3 6 秒测试卡片 + 原生刷脸/触发/位置 + 高级实验折叠区。
 *
 * 性能与合规红线：
 * - 唯一 {@link FacePayOverlayView} 实例在一级页与外观二级页间无缝复用，切页/退后台立刻归位静态单帧（待机 0% GPU）；
 * - 共享 Astralshore 唯一 {@link XposedServiceHolder} 与唯一 {@link OfficialIslandClient}（官方 SDK 0.1.3）。
 */
public final class FacePayStudioPanel {

    public interface HostCallbacks {
        void onOpenAppearanceSubPage();
        void onOpenEngineSubPage();
        void onFacePayStateChanged();
    }

    private static final int BG_CARD = 0xFFFFFFFF;
    private static final int BORDER_CARD = 0xFFE2ECF5;
    private static final int BG_SUBTLE = 0xFFF4F8FC;
    private static final int TEXT_PRIMARY = 0xFF0F172A;
    private static final int TEXT_SECONDARY = 0xFF475569;
    private static final int TEXT_MUTED = 0xFF64748B;

    private static final int ACCENT = 0xFF0284C7;
    private static final int ACCENT_DEEP = 0xFF0369A1;
    private static final int ACCENT_SOFT = 0xFFE0F2FE;
    private static final int CORAL = 0xFFE11D48;
    private static final int OK = 0xFF15803D;
    private static final int OK_SOFT = 0xFFDCFCE7;
    private static final int WARN = 0xFFB45309;
    private static final int WARN_SOFT = 0xFFFEF3C7;

    private enum FilterTab {
        CLASSIC,
        DIVERSE,
        ALL
    }

    private final Activity activity;
    private final HostCallbacks hostCallbacks;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<Runnable> demoTasks = new ArrayList<>();
    private final Random random = new Random();
    private final Runnable serviceListener = () -> ui.post(this::refreshServiceStatusAndConfig);
    private final Runnable sdkStateListener = () -> ui.post(this::refreshOfficialSdkStatus);

    private final LinearLayout homeView;
    private final LinearLayout appearanceSubView;
    private final LinearLayout engineSubView;

    // 共享唯一 Hero 舞台及其两个插槽（一级页 / 外观二级页）
    private View heroStageView;
    private FrameLayout homeStageSlot;
    private FrameLayout appearanceStageSlot;

    private FacePayConfig currentConfig = FacePayConfig.defaults();
    private FilterTab currentFilter = FilterTab.CLASSIC;
    private boolean bindingUi = false;
    private boolean sdkDemoRunning = false;
    private boolean advancedExpanded = false;

    // 一级页摘要与钻取行副标题
    private Switch enabledSwitch;
    private TextView enabledSummaryText;
    private TextView appearanceNavSub;
    private TextView engineNavSub;

    // Hero 舞台控件
    private VibrantStageBackdropView stageBackdrop;
    private TextView stageSpecBadge;
    private TextView demoStateLabel;
    private FacePayOverlayView previewOverlay;

    // 20 套版式工坊控件
    private TextView filterClassicBtn;
    private TextView filterDiverseBtn;
    private TextView filterAllBtn;
    private TextView themeCountBadge;
    private LinearLayout themeGridContainer;
    private TextView themeDescText;
    private final Map<OverlayTheme, LinearLayout> themeTiles = new EnumMap<>(OverlayTheme.class);
    private final Map<OverlayTheme, TextView> themeTitleViews = new EnumMap<>(OverlayTheme.class);
    private final Map<OverlayTheme, TextView> themeSubViews = new EnumMap<>(OverlayTheme.class);
    private final Map<OverlayTheme, FrameLayout> themeCheckBadges = new EnumMap<>(OverlayTheme.class);

    // 二级页 1：色彩与物理手感控件
    private final Map<AccentPreset, FrameLayout> accentOrbFrames = new EnumMap<>(AccentPreset.class);
    private final Map<AccentPreset, View> accentOrbs = new EnumMap<>(AccentPreset.class);
    private final Map<AccentPreset, TextView> accentLabels = new EnumMap<>(AccentPreset.class);
    private TextView sizeCompactBtn;
    private TextView sizeStandardBtn;
    private TextView sizeLargeBtn;
    private TextView cornerValueText;
    private SeekBar cornerSeekBar;
    private TextView offsetYValueText;
    private SeekBar offsetYSeekBar;
    private Switch particlesSwitch;
    private Switch shakeSwitch;

    // 二级页 2：引擎、官方 SDK 与策略控件
    private TextView statusBadge;
    private TextView statusDetail;
    private TextView syncDetail;
    private TextView requestScopeBtn;
    private TextView sdkBadge;
    private TextView sdkDetail;
    private LinearLayout testSdkBtn;
    private TextView testSdkBtnLabel;

    private TextView renderAutoBtn;
    private TextView renderSdkOnlyBtn;
    private TextView renderOverlayOnlyBtn;
    private TextView engineSummaryText;
    private Switch nativeCameraFaceSwitch;
    private TextView triggerPayBtn;
    private TextView triggerAllBtn;
    private TextView posBelowBtn;
    private TextView posWrapBtn;
    private LinearLayout advancedContentBox;
    private UiVectorIconView advancedChevron;
    private Switch hidePureFaceSwitch;
    private Switch silentHideDialogSwitch;

    public FacePayStudioPanel(Activity activity, HostCallbacks hostCallbacks) {
        this.activity = activity;
        this.hostCallbacks = hostCallbacks;
        this.currentConfig = ConfigStore.loadForApp(activity);
        this.currentFilter = currentConfig.overlayTheme.isClassicSquare()
                ? FilterTab.CLASSIC : FilterTab.DIVERSE;

        this.heroStageView = buildHeroStageCard();
        this.homeView = buildHomeView();
        this.appearanceSubView = buildAppearanceSubView();
        this.engineSubView = buildEngineSubView();

        attachStageToHome();
        bindConfigToUi(false);
        refreshStatus();
        refreshOfficialSdkStatus();
        XposedServiceHolder.addListener(serviceListener);
        OfficialIslandClient.get(activity).addStateListener(sdkStateListener);
        ui.postDelayed(this::refreshStatus, 650L);
        ui.postDelayed(this::refreshOfficialSdkStatus, 750L);
    }

    public View getStudioHomeView() {
        return homeView;
    }

    public View getAppearanceSubView() {
        return appearanceSubView;
    }

    public View getEngineSubView() {
        return engineSubView;
    }

    /** 将共享动效舞台迁入一级「动效」主页。 */
    public void attachStageToHome() {
        moveStageTo(homeStageSlot);
    }

    /** 将共享动效舞台迁入二级「外观与手感微调」页面，确保调色/圆角实时预览。 */
    public void attachStageToAppearance() {
        moveStageTo(appearanceStageSlot);
    }

    private void moveStageTo(FrameLayout targetSlot) {
        if (heroStageView == null || targetSlot == null) return;
        if (heroStageView.getParent() == targetSlot) return;
        stopPreviewMotionToIdle();
        detachFromParent(heroStageView);
        targetSlot.removeAllViews();
        targetSlot.addView(heroStageView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    public String getCurrentThemeSummary() {
        return currentConfig.overlayTheme.displayName
                + " · " + Math.round(currentConfig.effectiveWidthDp())
                + "×" + Math.round(currentConfig.effectiveHeightDp()) + "dp";
    }

    public String getRelayOverviewSummary() {
        String state = currentConfig.enabled ? "已开启" : "已暂停";
        return state + " · " + currentConfig.overlayTheme.displayName + " · " + shortRenderModeLabel();
    }

    public String getSystemUiStatusLabel() {
        boolean connected = XposedServiceHolder.available();
        boolean sysUiInScope = connected && XposedServiceHolder.isSystemUiInScope();
        if (connected && sysUiInScope) return "已激活";
        if (connected) return "待授权作用域";
        return "本地回退";
    }

    public boolean isSystemUiActivated() {
        return XposedServiceHolder.available() && XposedServiceHolder.isSystemUiInScope();
    }

    public String getSystemUiDetailSummary() {
        boolean connected = XposedServiceHolder.available();
        boolean sysUiInScope = connected && XposedServiceHolder.isSystemUiInScope();
        if (connected && sysUiInScope) {
            return XposedServiceHolder.getFrameworkSummary() + " · RemotePreferences 实时同步";
        }
        if (connected) {
            return XposedServiceHolder.getFrameworkSummary() + " · 尚未勾选 SystemUI 作用域";
        }
        return "未连接 LSPosed 服务 · 已离线保存本地配置";
    }

    public void requestSystemUiScopeFromExternal() {
        triggerRequestSystemUiScope();
    }

    public void onResume() {
        refreshServiceStatusAndConfig();
        if (!sdkDemoRunning) {
            refreshOfficialSdkStatus();
        }
    }

    public void onTabHidden() {
        stopPreviewMotionToIdle();
    }

    public void onPause() {
        stopPreviewMotionToIdle();
    }

    public void onDestroy() {
        XposedServiceHolder.removeListener(serviceListener);
        OfficialIslandClient.get(activity).removeStateListener(sdkStateListener);
        cancelDemoSequence();
        ui.removeCallbacksAndMessages(null);
        if (stageBackdrop != null) {
            stageBackdrop.cancelPulse();
        }
        if (previewOverlay != null) {
            previewOverlay.destroy();
        }
    }

    private void stopPreviewMotionToIdle() {
        cancelDemoSequence();
        if (stageBackdrop != null) {
            stageBackdrop.cancelPulse();
        }
        if (previewOverlay != null) {
            previewOverlay.showStaticIdleForPreview();
        }
        if (demoStateLabel != null) {
            demoStateLabel.setText("轻触试播");
        }
    }

    // ═══════════════════════ 一级页：动效工坊主页 ═══════════════════════

    private LinearLayout buildHomeView() {
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);

        // 1. 精简总开关卡
        LinearLayout masterCard = makeCleanCard();
        enabledSwitch = makeVibrantSwitch();
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout texts = new LinearLayout(activity);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(activity);
        title.setText("启用人脸支付动画");
        title.setTextColor(TEXT_PRIMARY);
        title.setTextSize(15f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        texts.addView(title);

        enabledSummaryText = new TextView(activity);
        enabledSummaryText.setTextColor(TEXT_SECONDARY);
        enabledSummaryText.setTextSize(12f);
        enabledSummaryText.setPadding(0, dp(3), dp(10), 0);
        texts.addView(enabledSummaryText);

        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(enabledSwitch);
        masterCard.addView(row);

        enabledSwitch.setOnCheckedChangeListener((b, checked) -> {
            if (!bindingUi) updateConfig(currentConfig.withEnabled(checked));
        });
        root.addView(masterCard);
        addSpacer(root, 12);

        // 2. 共享动态舞台插槽
        homeStageSlot = new FrameLayout(activity);
        root.addView(homeStageSlot, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        addSpacer(root, 12);

        // 3. 20 套原创版式选择器
        root.addView(buildThemeWorkshopCard());
        addSpacer(root, 14);

        // 4. 清晰的二级页面钻取入口分组
        root.addView(makeGroupLabel("更多定制与策略"));
        LinearLayout subNavCard = makeCleanCard();
        subNavCard.setPadding(dp(15), dp(4), dp(15), dp(4));

        appearanceNavSub = addDrillRow(
                subNavCard,
                UiVectorIconView.Kind.PALETTE,
                ACCENT,
                "外观与手感微调",
                "色彩调色盘 · 尺寸缩放 · 圆角偏移 · 微粒抖动",
                () -> {
                    if (hostCallbacks != null) hostCallbacks.onOpenAppearanceSubPage();
                });

        subNavCard.addView(makeHairlineDivider());

        engineNavSub = addDrillRow(
                subNavCard,
                UiVectorIconView.Kind.SLIDERS,
                0xFF0D9488,
                "渲染引擎与触发策略",
                "官方 SDK 6 秒推岛测试 · 原生刷脸 · 触发范围 · 高级项",
                () -> {
                    if (hostCallbacks != null) hostCallbacks.onOpenEngineSubPage();
                });

        root.addView(subNavCard);
        return root;
    }

    // ═══════════════════════ 共享深海动态预览舞台 ═══════════════════════

    private View buildHeroStageCard() {
        FrameLayout wrapper = new FrameLayout(activity);
        wrapper.setElevation(dp(4));

        stageBackdrop = new VibrantStageBackdropView(activity, 20f);
        wrapper.addView(stageBackdrop, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(14), dp(12), dp(14), dp(13));
        wrapper.addView(content, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 顶部元信息条
        FrameLayout topBar = new FrameLayout(activity);

        stageSpecBadge = new TextView(activity);
        stageSpecBadge.setTextColor(0xFFE2E8F0);
        stageSpecBadge.setTextSize(11f);
        stageSpecBadge.setTypeface(Typeface.DEFAULT_BOLD);
        stageSpecBadge.setPadding(dp(9), dp(4), dp(9), dp(4));
        GradientDrawable specBg = new GradientDrawable();
        specBg.setColor(0x24FFFFFF);
        specBg.setCornerRadius(dp(99));
        specBg.setStroke(dp(1), 0x20FFFFFF);
        stageSpecBadge.setBackground(specBg);
        FrameLayout.LayoutParams specLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        specLp.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
        topBar.addView(stageSpecBadge, specLp);

        View cameraHole = new View(activity);
        GradientDrawable holeBg = new GradientDrawable();
        holeBg.setShape(GradientDrawable.OVAL);
        holeBg.setColor(0xFF030712);
        holeBg.setStroke(dp(1), 0xFF334155);
        cameraHole.setBackground(holeBg);
        FrameLayout.LayoutParams holeLp = new FrameLayout.LayoutParams(dp(13), dp(13));
        holeLp.gravity = Gravity.CENTER;
        topBar.addView(cameraHole, holeLp);

        demoStateLabel = new TextView(activity);
        demoStateLabel.setText("轻触试播");
        demoStateLabel.setTextColor(0xFF7DD3FC);
        demoStateLabel.setTextSize(11f);
        demoStateLabel.setTypeface(Typeface.DEFAULT_BOLD);
        demoStateLabel.setPadding(dp(9), dp(4), dp(9), dp(4));
        GradientDrawable stateBg = new GradientDrawable();
        stateBg.setColor(0x2438BDF8);
        stateBg.setCornerRadius(dp(99));
        stateBg.setStroke(dp(1), 0x4038BDF8);
        demoStateLabel.setBackground(stateBg);
        FrameLayout.LayoutParams stLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stLp.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
        topBar.addView(demoStateLabel, stLp);

        content.addView(topBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 中央动效卡片展台
        FrameLayout centerArena = new FrameLayout(activity);
        centerArena.setMinimumHeight(dp(144));
        centerArena.setPadding(0, dp(8), 0, dp(8));

        previewOverlay = new FacePayOverlayView(activity, currentConfig);
        previewOverlay.setPreviewMode(true);
        previewOverlay.showStaticIdleForPreview();
        FrameLayout.LayoutParams overlayLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        overlayLp.gravity = Gravity.CENTER;
        centerArena.addView(previewOverlay, overlayLp);

        centerArena.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            playDemoSuccess();
        });
        attachSpringTouch(centerArena);
        content.addView(centerArena, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 底部紧凑 4 键（演练 3 键 + 随缘换款，一行收口不臃肿）
        LinearLayout demoRow = new LinearLayout(activity);
        demoRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams demoRowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        demoRowLp.topMargin = dp(4);

        LinearLayout btnOk = makeStageGlassButton(
                UiVectorIconView.Kind.PLAY, "成功", 0xFF34D399, 0x2610B981, 0x5034D399);
        btnOk.setOnClickListener(v -> playDemoSuccess());

        LinearLayout btnRetry = makeStageGlassButton(
                UiVectorIconView.Kind.RETRY, "重试", 0xFFFBBF24, 0x26F59E0B, 0x50FBBF24);
        btnRetry.setOnClickListener(v -> playDemoFailRetrySuccess());

        LinearLayout btnDismiss = makeStageGlassButton(
                UiVectorIconView.Kind.DISMISS_WAVE, "收起", 0xFFCBD5E1, 0x1EFFFFFF, 0x36FFFFFF);
        btnDismiss.setOnClickListener(v -> playDemoFingerprintDismiss());

        LinearLayout btnShuffle = makeStageGlassButton(
                UiVectorIconView.Kind.SPARKLE_DICE, "换款", 0xFF7DD3FC, 0x300284C7, 0x7038BDF8);
        btnShuffle.setOnClickListener(v -> triggerShuffleTheme());

        LinearLayout.LayoutParams p1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        p1.rightMargin = dp(3);
        LinearLayout.LayoutParams p2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        p2.leftMargin = dp(3);
        p2.rightMargin = dp(3);
        LinearLayout.LayoutParams p3 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        p3.leftMargin = dp(3);
        p3.rightMargin = dp(3);
        LinearLayout.LayoutParams p4 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        p4.leftMargin = dp(3);

        demoRow.addView(btnOk, p1);
        demoRow.addView(btnRetry, p2);
        demoRow.addView(btnDismiss, p3);
        demoRow.addView(btnShuffle, p4);
        content.addView(demoRow, demoRowLp);

        return wrapper;
    }

    private LinearLayout makeStageGlassButton(UiVectorIconView.Kind iconKind,
                                              String label,
                                              int fgColor,
                                              int bgColor,
                                              int borderColor) {
        LinearLayout btn = new LinearLayout(activity);
        btn.setOrientation(LinearLayout.HORIZONTAL);
        btn.setGravity(Gravity.CENTER);
        btn.setPadding(dp(6), dp(8), dp(6), dp(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(dp(11));
        bg.setStroke(dp(1), borderColor);
        btn.setBackground(bg);

        UiVectorIconView icon = new UiVectorIconView(activity, iconKind, fgColor);
        LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(dp(13), dp(13));
        iLp.rightMargin = dp(4);
        btn.addView(icon, iLp);

        TextView tv = new TextView(activity);
        tv.setText(label);
        tv.setTextColor(fgColor);
        tv.setTextSize(11.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setSingleLine(true);
        btn.addView(tv);

        attachSpringTouch(btn);
        return btn;
    }

    private void triggerShuffleTheme() {
        List<OverlayTheme> pool = getFilteredThemes();
        if (pool.size() <= 1) {
            pool = OverlayTheme.valuesByCategory(null);
        }
        OverlayTheme pick = currentConfig.overlayTheme;
        for (int tries = 0; tries < 8 && pick == currentConfig.overlayTheme; tries++) {
            pick = pool.get(random.nextInt(pool.size()));
        }
        updateConfigWithPulse(currentConfig.withOverlayTheme(pick));
        playQuickPreviewBurst();
    }

    // ═══════════════════════ 20 套原创版式选择器 ═══════════════════════

    private View buildThemeWorkshopCard() {
        LinearLayout card = makeCleanCard();

        LinearLayout titleRow = new LinearLayout(activity);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.addView(makeCardTitle("原创动效版式"), new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        themeCountBadge = new TextView(activity);
        themeCountBadge.setTextColor(ACCENT_DEEP);
        themeCountBadge.setTextSize(11f);
        themeCountBadge.setTypeface(Typeface.DEFAULT_BOLD);
        themeCountBadge.setPadding(dp(9), dp(3), dp(9), dp(3));
        GradientDrawable cntBg = new GradientDrawable();
        cntBg.setColor(ACCENT_SOFT);
        cntBg.setCornerRadius(dp(99));
        themeCountBadge.setBackground(cntBg);
        titleRow.addView(themeCountBadge);
        card.addView(titleRow);

        LinearLayout filterBar = makeSegmentContainer();
        filterClassicBtn = makeSegmentButton("经典方卡 (11)");
        filterDiverseBtn = makeSegmentButton("多元异形 (9)");
        filterAllBtn = makeSegmentButton("全部 (20)");

        filterClassicBtn.setOnClickListener(v -> selectFilterTab(FilterTab.CLASSIC));
        filterDiverseBtn.setOnClickListener(v -> selectFilterTab(FilterTab.DIVERSE));
        filterAllBtn.setOnClickListener(v -> selectFilterTab(FilterTab.ALL));

        filterBar.addView(filterClassicBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        filterBar.addView(filterDiverseBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        filterBar.addView(filterAllBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams fbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fbLp.topMargin = dp(10);
        card.addView(filterBar, fbLp);

        for (OverlayTheme t : OverlayTheme.values()) {
            makeThemeVisualTile(t);
        }

        themeGridContainer = new LinearLayout(activity);
        themeGridContainer.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams gridLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        gridLp.topMargin = dp(10);
        card.addView(themeGridContainer, gridLp);

        themeDescText = new TextView(activity);
        themeDescText.setTextColor(TEXT_SECONDARY);
        themeDescText.setTextSize(11.8f);
        themeDescText.setLineSpacing(dp(2), 1.05f);
        themeDescText.setPadding(dp(11), dp(9), dp(11), dp(9));
        GradientDrawable descBg = new GradientDrawable();
        descBg.setColor(BG_SUBTLE);
        descBg.setCornerRadius(dp(12));
        descBg.setStroke(dp(1), BORDER_CARD);
        themeDescText.setBackground(descBg);
        LinearLayout.LayoutParams descLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        descLp.topMargin = dp(10);
        card.addView(themeDescText, descLp);

        rebuildThemeGrid();
        return card;
    }

    private void selectFilterTab(FilterTab tab) {
        if (currentFilter == tab) return;
        currentFilter = tab;
        rebuildThemeGrid();
        updateFilterTabStyles();
    }

    private List<OverlayTheme> getFilteredThemes() {
        if (currentFilter == FilterTab.CLASSIC) {
            return OverlayTheme.valuesByCategory(OverlayTheme.ThemeCategory.CLASSIC_SQUARE);
        }
        if (currentFilter == FilterTab.DIVERSE) {
            return OverlayTheme.valuesByCategory(OverlayTheme.ThemeCategory.DIVERSE_SHAPE);
        }
        return OverlayTheme.valuesByCategory(null);
    }

    private void rebuildThemeGrid() {
        if (themeGridContainer == null) return;
        themeGridContainer.removeAllViews();

        List<OverlayTheme> items = getFilteredThemes();
        if (themeCountBadge != null) {
            String label = currentFilter == FilterTab.CLASSIC ? "11 套经典方卡"
                    : (currentFilter == FilterTab.DIVERSE ? "9 套多元异形" : "共 20 套");
            themeCountBadge.setText(label);
        }

        for (int i = 0; i < items.size(); i += 2) {
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rowLp.topMargin = (i == 0) ? 0 : dp(8);

            LinearLayout left = themeTiles.get(items.get(i));
            detachFromParent(left);
            LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lLp.rightMargin = dp(4);
            row.addView(left, lLp);

            if (i + 1 < items.size()) {
                LinearLayout right = themeTiles.get(items.get(i + 1));
                detachFromParent(right);
                LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                rLp.leftMargin = dp(4);
                row.addView(right, rLp);
            } else {
                View blank = new View(activity);
                LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                bLp.leftMargin = dp(4);
                row.addView(blank, bLp);
            }
            themeGridContainer.addView(row, rowLp);
        }
    }

    private void makeThemeVisualTile(OverlayTheme t) {
        LinearLayout tile = new LinearLayout(activity);
        tile.setOrientation(LinearLayout.HORIZONTAL);
        tile.setGravity(Gravity.CENTER_VERTICAL);
        tile.setPadding(dp(8), dp(8), dp(8), dp(8));

        ThemeMiniIconView mini = new ThemeMiniIconView(activity, t);
        LinearLayout.LayoutParams miniLp = new LinearLayout.LayoutParams(dp(36), dp(36));
        miniLp.rightMargin = dp(8);
        tile.addView(mini, miniLp);

        LinearLayout textCol = new LinearLayout(activity);
        textCol.setOrientation(LinearLayout.VERTICAL);

        TextView title = new TextView(activity);
        title.setText(t.displayName);
        title.setTextSize(12.8f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setSingleLine(true);
        textCol.addView(title);

        TextView sub = new TextView(activity);
        sub.setText(t.isNewInV14 ? "NEW · 方卡" : t.layoutBadge);
        sub.setTextSize(10f);
        sub.setSingleLine(true);
        sub.setPadding(0, dp(2), 0, 0);
        textCol.addView(sub);

        tile.addView(textCol, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        FrameLayout checkBadge = new FrameLayout(activity);
        UiVectorIconView checkIcon = new UiVectorIconView(activity, UiVectorIconView.Kind.CHECK, Color.WHITE);
        FrameLayout.LayoutParams cLp = new FrameLayout.LayoutParams(dp(11), dp(11));
        cLp.gravity = Gravity.CENTER;
        checkBadge.addView(checkIcon, cLp);
        LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(dp(18), dp(18));
        cbLp.leftMargin = dp(4);
        tile.addView(checkBadge, cbLp);

        tile.setOnClickListener(v -> updateConfigWithPulse(currentConfig.withOverlayTheme(t)));
        attachSpringTouch(tile);

        themeTiles.put(t, tile);
        themeTitleViews.put(t, title);
        themeSubViews.put(t, sub);
        themeCheckBadges.put(t, checkBadge);
    }

    private void styleThemeVisualTile(OverlayTheme t, boolean active) {
        LinearLayout tile = themeTiles.get(t);
        TextView title = themeTitleViews.get(t);
        TextView sub = themeSubViews.get(t);
        FrameLayout checkBadge = themeCheckBadges.get(t);
        if (tile == null || title == null || sub == null || checkBadge == null) return;

        int tint = t.defaultPrimaryColor == 0xFFFFFFFF ? ACCENT : t.defaultPrimaryColor;
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(13));
        if (active) {
            bg.setColor(blendWithWhite(tint, 0.90f));
            bg.setStroke(dp(1.8f), tint);
            title.setTextColor(darkenColor(tint, 0.38f));
            sub.setTextColor(darkenColor(tint, 0.28f));
            sub.setTypeface(Typeface.DEFAULT_BOLD);

            GradientDrawable cbBg = new GradientDrawable();
            cbBg.setShape(GradientDrawable.OVAL);
            cbBg.setColor(tint);
            checkBadge.setBackground(cbBg);
            checkBadge.setVisibility(View.VISIBLE);
        } else {
            bg.setColor(BG_SUBTLE);
            bg.setStroke(dp(1), BORDER_CARD);
            title.setTextColor(TEXT_PRIMARY);
            sub.setTextColor(t.isNewInV14 ? CORAL : TEXT_MUTED);
            sub.setTypeface(t.isNewInV14 ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            checkBadge.setVisibility(View.INVISIBLE);
        }
        tile.setBackground(bg);
    }

    private void updateFilterTabStyles() {
        styleSegment(filterClassicBtn, currentFilter == FilterTab.CLASSIC);
        styleSegment(filterDiverseBtn, currentFilter == FilterTab.DIVERSE);
        styleSegment(filterAllBtn, currentFilter == FilterTab.ALL);
    }

    // ═══════════════════════ 二级页 1：外观与手感微调 ═══════════════════════

    private LinearLayout buildAppearanceSubView() {
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);

        // 顶部实时预览舞台插槽
        appearanceStageSlot = new FrameLayout(activity);
        root.addView(appearanceStageSlot, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        addSpacer(root, 12);

        // 卡片 1：强调色系
        LinearLayout paletteCard = makeCleanCard();
        LinearLayout head = new LinearLayout(activity);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(makeCardTitle("强调色系"), new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout resetPill = new LinearLayout(activity);
        resetPill.setOrientation(LinearLayout.HORIZONTAL);
        resetPill.setGravity(Gravity.CENTER_VERTICAL);
        resetPill.setPadding(dp(10), dp(5), dp(10), dp(5));
        GradientDrawable rBg = new GradientDrawable();
        rBg.setColor(BG_SUBTLE);
        rBg.setCornerRadius(dp(99));
        rBg.setStroke(dp(1), BORDER_CARD);
        resetPill.setBackground(rBg);

        UiVectorIconView rIcon = new UiVectorIconView(activity, UiVectorIconView.Kind.RESET, TEXT_SECONDARY);
        LinearLayout.LayoutParams riLp = new LinearLayout.LayoutParams(dp(12), dp(12));
        riLp.rightMargin = dp(4);
        resetPill.addView(rIcon, riLp);

        TextView rText = new TextView(activity);
        rText.setText("重置外观");
        rText.setTextColor(TEXT_SECONDARY);
        rText.setTextSize(11.5f);
        rText.setTypeface(Typeface.DEFAULT_BOLD);
        resetPill.addView(rText);

        resetPill.setOnClickListener(v -> {
            if (currentFilter != FilterTab.CLASSIC) {
                currentFilter = FilterTab.CLASSIC;
                rebuildThemeGrid();
            }
            updateConfigWithPulse(currentConfig
                    .withOverlayTheme(OverlayTheme.OCEAN_PRISM)
                    .withAccentPreset(AccentPreset.THEME_DEFAULT)
                    .withCardSize(CardSizePreset.STANDARD)
                    .withCardCornerDp(0)
                    .withCardOffsetYDp(0)
                    .withParticlesEnabled(true)
                    .withShakeEnabled(true));
        });
        attachSpringTouch(resetPill);
        head.addView(resetPill);
        paletteCard.addView(head);

        TextView palSub = new TextView(activity);
        palSub.setText("保留各版式原生双色，或混搭 6 档高对比色板");
        palSub.setTextColor(TEXT_MUTED);
        palSub.setTextSize(12f);
        palSub.setPadding(0, dp(4), 0, dp(10));
        paletteCard.addView(palSub);

        LinearLayout orbRow = new LinearLayout(activity);
        orbRow.setOrientation(LinearLayout.HORIZONTAL);
        orbRow.setGravity(Gravity.CENTER);

        for (AccentPreset p : AccentPreset.values()) {
            LinearLayout col = new LinearLayout(activity);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(Gravity.CENTER_HORIZONTAL);
            col.setPadding(dp(2), dp(2), dp(2), dp(2));

            FrameLayout ringWrap = new FrameLayout(activity);
            ringWrap.setPadding(dp(3), dp(3), dp(3), dp(3));

            View orb = new View(activity);
            GradientDrawable orbBg;
            if (p == AccentPreset.THEME_DEFAULT) {
                orbBg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                        new int[]{0xFF38BDF8, 0xFF818CF8, 0xFFF472B6});
            } else {
                orbBg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                        new int[]{p.primaryColor, p.secondaryColor});
            }
            orbBg.setShape(GradientDrawable.OVAL);
            orbBg.setStroke(dp(1), 0x260F172A);
            orb.setBackground(orbBg);
            FrameLayout.LayoutParams orbLp = new FrameLayout.LayoutParams(dp(28), dp(28));
            orbLp.gravity = Gravity.CENTER;
            ringWrap.addView(orb, orbLp);

            col.addView(ringWrap, new LinearLayout.LayoutParams(dp(36), dp(36)));

            TextView lbl = new TextView(activity);
            lbl.setText(p.displayName);
            lbl.setTextSize(10.8f);
            lbl.setGravity(Gravity.CENTER);
            lbl.setPadding(0, dp(4), 0, 0);
            col.addView(lbl);

            col.setOnClickListener(v -> updateConfigWithPulse(currentConfig.withAccentPreset(p)));
            attachSpringTouch(col);

            accentOrbFrames.put(p, ringWrap);
            accentOrbs.put(p, orb);
            accentLabels.put(p, lbl);
            orbRow.addView(col, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        paletteCard.addView(orbRow);
        root.addView(paletteCard);
        addSpacer(root, 12);

        // 卡片 2：尺寸与几何微调
        LinearLayout geomCard = makeCleanCard();
        geomCard.addView(makeCardTitle("尺寸与几何"));

        geomCard.addView(makeOptionLabel("卡片尺寸档位", "经典方卡精确切换 108×84 / 120×96 / 142×112dp"));
        LinearLayout sizeSeg = makeSegmentContainer();
        sizeCompactBtn = makeSegmentButton("精致 0.88×");
        sizeStandardBtn = makeSegmentButton("标准 1.0×");
        sizeLargeBtn = makeSegmentButton("舒展 1.16×");
        sizeCompactBtn.setOnClickListener(v -> updateConfigWithPulse(
                currentConfig.withCardSize(CardSizePreset.COMPACT)));
        sizeStandardBtn.setOnClickListener(v -> updateConfigWithPulse(
                currentConfig.withCardSize(CardSizePreset.STANDARD)));
        sizeLargeBtn.setOnClickListener(v -> updateConfigWithPulse(
                currentConfig.withCardSize(CardSizePreset.LARGE)));
        sizeSeg.addView(sizeCompactBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        sizeSeg.addView(sizeStandardBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        sizeSeg.addView(sizeLargeBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        geomCard.addView(sizeSeg);

        geomCard.addView(makeDivider());
        LinearLayout cornerHead = new LinearLayout(activity);
        cornerHead.setOrientation(LinearLayout.HORIZONTAL);
        cornerHead.setGravity(Gravity.CENTER_VERTICAL);
        cornerHead.setPadding(0, dp(4), 0, dp(2));
        TextView cornerTitle = new TextView(activity);
        cornerTitle.setText("卡片圆角半径");
        cornerTitle.setTextColor(TEXT_PRIMARY);
        cornerTitle.setTextSize(13.5f);
        cornerTitle.setTypeface(Typeface.DEFAULT_BOLD);
        cornerHead.addView(cornerTitle, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        cornerValueText = makeValueChip();
        cornerHead.addView(cornerValueText);
        geomCard.addView(cornerHead);

        cornerSeekBar = makeVibrantSeekBar(
                AuthConstants.CARD_CORNER_MAX_DP - AuthConstants.CARD_CORNER_MIN_DP + 1);
        cornerSeekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser || bindingUi) return;
                int dpVal = progress == 0 ? 0 : (AuthConstants.CARD_CORNER_MIN_DP + progress - 1);
                currentConfig = currentConfig.withCardCornerDp(dpVal);
                updateCornerLabel();
                if (previewOverlay != null) {
                    previewOverlay.applyStyle(currentConfig);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {}

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                if (!bindingUi) {
                    updateDerivedSummaries();
                    persistCurrentConfig();
                }
            }
        });
        geomCard.addView(cornerSeekBar);

        geomCard.addView(makeDivider());
        LinearLayout offHead = new LinearLayout(activity);
        offHead.setOrientation(LinearLayout.HORIZONTAL);
        offHead.setGravity(Gravity.CENTER_VERTICAL);
        offHead.setPadding(0, dp(4), 0, dp(2));
        TextView offTitle = new TextView(activity);
        offTitle.setText("竖屏纵向微调偏移");
        offTitle.setTextColor(TEXT_PRIMARY);
        offTitle.setTextSize(13.5f);
        offTitle.setTypeface(Typeface.DEFAULT_BOLD);
        offHead.addView(offTitle, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        offsetYValueText = makeValueChip();
        offHead.addView(offsetYValueText);
        geomCard.addView(offHead);

        offsetYSeekBar = makeVibrantSeekBar(
                AuthConstants.CARD_OFFSET_Y_MAX_DP - AuthConstants.CARD_OFFSET_Y_MIN_DP);
        offsetYSeekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser || bindingUi) return;
                int dpOff = AuthConstants.CARD_OFFSET_Y_MIN_DP + progress;
                currentConfig = currentConfig.withCardOffsetYDp(dpOff);
                updateOffsetYLabel();
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {}

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                if (!bindingUi) {
                    updateDerivedSummaries();
                    persistCurrentConfig();
                }
            }
        });
        geomCard.addView(offsetYSeekBar);
        root.addView(geomCard);
        addSpacer(root, 12);

        // 卡片 3：物理动效手感
        LinearLayout motionCard = makeCleanCard();
        motionCard.addView(makeCardTitle("动效手感"));

        particlesSwitch = makeVibrantSwitch();
        motionCard.addView(makeSwitchRow("微粒、星云与柔和光晕",
                "关闭后保留纯矢量线条与对勾描边，更克制省电", particlesSwitch));

        motionCard.addView(makeDivider());
        shakeSwitch = makeVibrantSwitch();
        motionCard.addView(makeSwitchRow("识别失败阻尼抖动",
                "验证未匹配时播放 5 半周期阻尼正弦横向轻颤", shakeSwitch));

        particlesSwitch.setOnCheckedChangeListener((b, checked) -> {
            if (!bindingUi) updateConfig(currentConfig.withParticlesEnabled(checked));
        });
        shakeSwitch.setOnCheckedChangeListener((b, checked) -> {
            if (!bindingUi) updateConfig(currentConfig.withShakeEnabled(checked));
        });
        root.addView(motionCard);

        return root;
    }

    // ═══════════════════════ 二级页 2：渲染引擎与触发策略 ═══════════════════════

    private LinearLayout buildEngineSubView() {
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);

        // 分组 1：渲染引擎与官方星河岛 SDK 联调
        root.addView(makeGroupLabel("渲染引擎与官方 SDK"));
        LinearLayout engineCard = makeCleanCard();

        engineCard.addView(makeOptionLabel("渲染引擎选择",
                "展示 20 套原创版式请选「仅独立自绘」；官方 SDK 复用 Astralshore 唯一星河岛连接"));
        LinearLayout renderSeg = makeSegmentContainer();
        renderAutoBtn = makeSegmentButton("官方 SDK 优先");
        renderSdkOnlyBtn = makeSegmentButton("仅官方 SDK");
        renderOverlayOnlyBtn = makeSegmentButton("仅独立自绘");
        renderAutoBtn.setOnClickListener(v -> updateConfig(
                currentConfig.withRenderMode(FacePayConfig.RenderMode.OFFICIAL_SDK_WITH_FALLBACK)));
        renderSdkOnlyBtn.setOnClickListener(v -> updateConfig(
                currentConfig.withRenderMode(FacePayConfig.RenderMode.OFFICIAL_SDK_ONLY)));
        renderOverlayOnlyBtn.setOnClickListener(v -> updateConfig(
                currentConfig.withRenderMode(FacePayConfig.RenderMode.OVERLAY_ONLY)));
        renderSeg.addView(renderAutoBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        renderSeg.addView(renderSdkOnlyBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        renderSeg.addView(renderOverlayOnlyBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        engineCard.addView(renderSeg);

        engineSummaryText = new TextView(activity);
        engineSummaryText.setTextColor(ACCENT_DEEP);
        engineSummaryText.setTextSize(12f);
        engineSummaryText.setPadding(0, dp(8), 0, dp(2));
        engineCard.addView(engineSummaryText);

        // 官方星河岛 SDK 0.1.3 联调面板
        engineCard.addView(makeDivider());
        LinearLayout sdkHead = new LinearLayout(activity);
        sdkHead.setOrientation(LinearLayout.HORIZONTAL);
        sdkHead.setGravity(Gravity.CENTER_VERTICAL);
        sdkHead.setPadding(0, dp(4), 0, 0);

        UiVectorIconView islIcon = new UiVectorIconView(activity, UiVectorIconView.Kind.ISLAND_CAPSULE, ACCENT);
        LinearLayout.LayoutParams islLp = new LinearLayout.LayoutParams(dp(18), dp(18));
        islLp.rightMargin = dp(7);
        sdkHead.addView(islIcon, islLp);

        TextView sdkTitle = new TextView(activity);
        sdkTitle.setText("星河岛官方公开 SDK 0.1.3");
        sdkTitle.setTextColor(TEXT_PRIMARY);
        sdkTitle.setTextSize(13.5f);
        sdkTitle.setTypeface(Typeface.DEFAULT_BOLD);
        sdkHead.addView(sdkTitle, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        sdkBadge = new TextView(activity);
        sdkBadge.setTextSize(11f);
        sdkBadge.setTypeface(Typeface.DEFAULT_BOLD);
        sdkBadge.setPadding(dp(8), dp(3), dp(8), dp(3));
        sdkHead.addView(sdkBadge);
        engineCard.addView(sdkHead);

        sdkDetail = new TextView(activity);
        sdkDetail.setTextColor(TEXT_SECONDARY);
        sdkDetail.setTextSize(12f);
        sdkDetail.setLineSpacing(dp(2), 1.05f);
        sdkDetail.setPadding(0, dp(6), 0, 0);
        engineCard.addView(sdkDetail);

        testSdkBtn = new LinearLayout(activity);
        testSdkBtn.setOrientation(LinearLayout.HORIZONTAL);
        testSdkBtn.setGravity(Gravity.CENTER);
        testSdkBtn.setPadding(dp(12), dp(11), dp(12), dp(11));
        GradientDrawable testBg = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xFF0D9488, 0xFF0284C7});
        testBg.setCornerRadius(dp(12));
        testSdkBtn.setBackground(testBg);

        UiVectorIconView sendIcon = new UiVectorIconView(activity, UiVectorIconView.Kind.PLAY, Color.WHITE);
        LinearLayout.LayoutParams siLp = new LinearLayout.LayoutParams(dp(13), dp(13));
        siLp.rightMargin = dp(6);
        testSdkBtn.addView(sendIcon, siLp);

        testSdkBtnLabel = new TextView(activity);
        testSdkBtnLabel.setText("发送官方星河岛人脸测试卡片（留存 6 秒）");
        testSdkBtnLabel.setTextColor(Color.WHITE);
        testSdkBtnLabel.setTextSize(12.5f);
        testSdkBtnLabel.setTypeface(Typeface.DEFAULT_BOLD);
        testSdkBtn.addView(testSdkBtnLabel);

        testSdkBtn.setOnClickListener(v -> runOfficialSdkDemo());
        attachSpringTouch(testSdkBtn);
        LinearLayout.LayoutParams lpTest = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lpTest.topMargin = dp(10);
        engineCard.addView(testSdkBtn, lpTest);

        // SystemUI 作用域同步行
        engineCard.addView(makeDivider());
        LinearLayout modRow = new LinearLayout(activity);
        modRow.setOrientation(LinearLayout.HORIZONTAL);
        modRow.setGravity(Gravity.CENTER_VERTICAL);
        modRow.setPadding(0, dp(4), 0, 0);

        TextView modTitle = new TextView(activity);
        modTitle.setText("SystemUI 作用域与配置同步");
        modTitle.setTextColor(TEXT_PRIMARY);
        modTitle.setTextSize(13.5f);
        modTitle.setTypeface(Typeface.DEFAULT_BOLD);
        modRow.addView(modTitle, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        statusBadge = new TextView(activity);
        statusBadge.setTextSize(11f);
        statusBadge.setTypeface(Typeface.DEFAULT_BOLD);
        statusBadge.setPadding(dp(8), dp(3), dp(8), dp(3));
        modRow.addView(statusBadge);
        engineCard.addView(modRow);

        statusDetail = new TextView(activity);
        statusDetail.setTextColor(TEXT_SECONDARY);
        statusDetail.setTextSize(12f);
        statusDetail.setPadding(0, dp(4), 0, 0);
        engineCard.addView(statusDetail);

        syncDetail = new TextView(activity);
        syncDetail.setTextColor(TEXT_MUTED);
        syncDetail.setTextSize(11.5f);
        syncDetail.setPadding(0, dp(3), 0, 0);
        engineCard.addView(syncDetail);

        requestScopeBtn = makeActionPill("申请 com.android.systemui 作用域", ACCENT, Color.WHITE);
        requestScopeBtn.setVisibility(View.GONE);
        LinearLayout.LayoutParams lpBtn = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lpBtn.topMargin = dp(8);
        requestScopeBtn.setOnClickListener(v -> triggerRequestSystemUiScope());
        attachSpringTouch(requestScopeBtn);
        engineCard.addView(requestScopeBtn, lpBtn);

        root.addView(engineCard);
        addSpacer(root, 14);

        // 分组 2：触发场景与位置
        root.addView(makeGroupLabel("触发场景与自绘位置"));
        LinearLayout triggerCard = makeCleanCard();

        nativeCameraFaceSwitch = makeVibrantSwitch();
        triggerCard.addView(makeSwitchRow("监听支付宝/微信/云闪付原生刷脸",
                "零侵入支付进程；仅白名单应用开启前摄时按需核对顶层页，平时 0 查询",
                nativeCameraFaceSwitch));

        triggerCard.addView(makeDivider());
        triggerCard.addView(makeOptionLabel("BiometricPrompt 触发范围",
                "支付优先：命中主流支付/银行包名或支付关键词；始终排除系统与锁屏"));
        LinearLayout triggerSeg = makeSegmentContainer();
        triggerPayBtn = makeSegmentButton("仅支付优先（推荐）");
        triggerAllBtn = makeSegmentButton("全非系统应用");
        triggerPayBtn.setOnClickListener(v -> updateConfig(
                currentConfig.withTriggerMode(FacePayConfig.TriggerMode.PAYMENT_FIRST)));
        triggerAllBtn.setOnClickListener(v -> updateConfig(
                currentConfig.withTriggerMode(FacePayConfig.TriggerMode.ALL_NON_SYSTEM)));
        triggerSeg.addView(triggerPayBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        triggerSeg.addView(triggerAllBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        triggerCard.addView(triggerSeg);

        triggerCard.addView(makeDivider());
        triggerCard.addView(makeOptionLabel("独立自绘展开位置",
                "摄像头下方：位于系统 DisplayCutout 下方；居中包孔：贴近前摄挖孔"));
        LinearLayout posSeg = makeSegmentContainer();
        posBelowBtn = makeSegmentButton("摄像头下方（默认）");
        posWrapBtn = makeSegmentButton("居中包孔");
        posBelowBtn.setOnClickListener(v -> updateConfig(
                currentConfig.withPositionMode(FacePayConfig.PositionMode.BELOW_CUTOUT)));
        posWrapBtn.setOnClickListener(v -> updateConfig(
                currentConfig.withPositionMode(FacePayConfig.PositionMode.WRAP_CUTOUT)));
        posSeg.addView(posBelowBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        posSeg.addView(posWrapBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        triggerCard.addView(posSeg);

        root.addView(triggerCard);
        addSpacer(root, 14);

        // 分组 3：高级实验项（默认折叠收口，避免与基础项混杂）
        root.addView(makeGroupLabel("高级实验选项"));
        LinearLayout advCard = makeCleanCard();

        LinearLayout advHead = new LinearLayout(activity);
        advHead.setOrientation(LinearLayout.HORIZONTAL);
        advHead.setGravity(Gravity.CENTER_VERTICAL);

        UiVectorIconView shield = new UiVectorIconView(activity, UiVectorIconView.Kind.SHIELD, WARN);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(dp(18), dp(18));
        sLp.rightMargin = dp(8);
        advHead.addView(shield, sLp);

        LinearLayout advCol = new LinearLayout(activity);
        advCol.setOrientation(LinearLayout.VERTICAL);
        TextView advTitle = new TextView(activity);
        advTitle.setText("系统原生弹窗干预（默认关闭）");
        advTitle.setTextColor(TEXT_PRIMARY);
        advTitle.setTextSize(13.5f);
        advTitle.setTypeface(Typeface.DEFAULT_BOLD);
        advCol.addView(advTitle);

        TextView advBrief = new TextView(activity);
        advBrief.setText("纯人脸隐藏图标 / 静默隐身免确认弹窗 · 点击展开");
        advBrief.setTextColor(TEXT_MUTED);
        advBrief.setTextSize(11.5f);
        advCol.addView(advBrief);

        advHead.addView(advCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        advancedChevron = new UiVectorIconView(activity, UiVectorIconView.Kind.CHEVRON_DOWN, TEXT_MUTED);
        advHead.addView(advancedChevron, new LinearLayout.LayoutParams(dp(18), dp(18)));
        advHead.setOnClickListener(v -> toggleAdvancedSection());
        advCard.addView(advHead);

        advancedContentBox = new LinearLayout(activity);
        advancedContentBox.setOrientation(LinearLayout.VERTICAL);
        advancedContentBox.setVisibility(View.GONE);
        advancedContentBox.addView(makeDivider());

        hidePureFaceSwitch = makeVibrantSwitch();
        advancedContentBox.addView(makeSwitchRow("纯人脸弹窗隐藏系统原生图标",
                "仅对纯人脸传感器弹窗隐藏 id/biometric_icon；指纹共存弹窗永不隐藏",
                hidePureFaceSwitch));

        advancedContentBox.addView(makeDivider());
        silentHideDialogSwitch = makeVibrantSwitch();
        advancedContentBox.addView(makeSwitchRow("静默隐藏免确认人脸支付弹窗",
                "隐身免确认非凭据系统弹窗并抑制屏下指纹光斑；内置全错误码与硬超时防死锁",
                silentHideDialogSwitch));

        advCard.addView(advancedContentBox);
        root.addView(advCard);

        nativeCameraFaceSwitch.setOnCheckedChangeListener((b, checked) -> {
            if (!bindingUi) updateConfig(currentConfig.withNativeCameraFaceEnabled(checked));
        });
        hidePureFaceSwitch.setOnCheckedChangeListener((b, checked) -> {
            if (!bindingUi) updateConfig(currentConfig.withHideNativeIconPureFace(checked));
        });
        silentHideDialogSwitch.setOnCheckedChangeListener((b, checked) -> {
            if (bindingUi) return;
            if (checked) {
                confirmEnableSilentDialog();
            } else {
                updateConfig(currentConfig.withSilentHideFacePayDialog(false));
            }
        });

        return root;
    }

    private void toggleAdvancedSection() {
        advancedExpanded = !advancedExpanded;
        advancedContentBox.setVisibility(advancedExpanded ? View.VISIBLE : View.GONE);
        advancedChevron.animate()
                .rotation(advancedExpanded ? 180f : 0f)
                .setDuration(180L)
                .start();
    }

    // ═══════════════════════ 官方 SDK 实测与风险弹窗 ═══════════════════════

    private void runOfficialSdkDemo() {
        sdkDemoRunning = true;
        testSdkBtn.setEnabled(false);
        testSdkBtn.setAlpha(0.75f);
        testSdkBtnLabel.setText("正在通过官方 SDK 推送...");
        sdkDetail.setText("正在向星河岛提交人脸测试卡片，请稍候...");

        OfficialIslandClient.get(activity).runDemoFromUi(new OfficialIslandClient.DemoCallback() {
            @Override
            public void onStarted(OfficialIslandClient.DispatchOutcome out) {
                ui.post(() -> {
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    if (out != null && out.accepted) {
                        testSdkBtnLabel.setText("卡片已上岛（6 秒后自动播对勾收尾）");
                        sdkDetail.setText("推送成功（" + out.resultName + "）！若星流开启了默认的「进入对应应用时隐藏」，"
                                + "请现在切回桌面即可在顶部星河岛看到卡片（6 秒后自动播原生对勾收尾）。");
                    } else {
                        String code = out == null ? "UNKNOWN" : out.resultName;
                        String desc = (out != null && out.detail != null && !out.detail.isEmpty())
                                ? out.detail : "星河岛未受理本次提交";
                        sdkDetail.setText("推送未受理（" + code + "）：" + desc);
                    }
                });
            }

            @Override
            public void onFinished(OfficialIslandClient.DispatchOutcome endOut) {
                ui.post(() -> {
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    sdkDemoRunning = false;
                    testSdkBtn.setEnabled(true);
                    testSdkBtn.setAlpha(1f);
                    testSdkBtnLabel.setText("发送官方星河岛人脸测试卡片（留存 6 秒）");
                    if (endOut != null && endOut.accepted) {
                        sdkDetail.setText("测试卡片已完成对勾收尾（" + endOut.resultName
                                + "）。支付场景下本应用不在前台，星河岛会直接正常弹出。");
                    }
                });
            }
        });
    }

    private void confirmEnableSilentDialog() {
        bindingUi = true;
        silentHideDialogSwitch.setChecked(false);
        bindingUi = false;

        new AlertDialog.Builder(activity)
                .setTitle("确认开启高级静默隐身弹窗？")
                .setMessage("开启后，会在命中支付人脸验证时反射修改 SystemUI AuthContainerView 布局参数以隐身底部系统弹窗，并抑制屏下指纹光斑。\n\n"
                        + "安全红线：纯指纹弹窗、需要点击“确认”的弹窗、以及允许切换设备凭据的弹窗均 100% 原样放行绝不隐身；"
                        + "任意报错或超时将自动关闭隐身弹窗（反射失败时强制恢复可见）。\n\n"
                        + "风险提示：跨版本定制 ROM 仍存在系统弹窗适配异常风险，请确认后再开启。")
                .setNegativeButton("取消", null)
                .setPositiveButton("已知晓风险并开启", (d, w) ->
                        updateConfig(currentConfig.withSilentHideFacePayDialog(true)))
                .show();
    }

    // ═══════════════════════ 状态与配置双向绑定 ═══════════════════════

    private void refreshServiceStatusAndConfig() {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        currentConfig = ConfigStore.loadForApp(activity);
        bindConfigToUi(false);
        refreshStatus();
        notifyHostChanged();
    }

    private void refreshStatus() {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        boolean connected = XposedServiceHolder.available();
        boolean sysUiInScope = connected && XposedServiceHolder.isSystemUiInScope();

        if (connected && sysUiInScope) {
            setBadge(statusBadge, "已激活", OK, OK_SOFT);
            statusDetail.setText("框架：" + XposedServiceHolder.getFrameworkSummary()
                    + " · SystemUI 作用域已授权");
            syncDetail.setText("配置同步：libxposed API 102 RemotePreferences 实时生效");
            requestScopeBtn.setVisibility(View.GONE);
        } else if (connected) {
            setBadge(statusBadge, "待授权作用域", WARN, WARN_SOFT);
            statusDetail.setText("框架：" + XposedServiceHolder.getFrameworkSummary()
                    + " · 尚未勾选 com.android.systemui 作用域");
            syncDetail.setText("请点击下方按钮或在 LSPosed 管理器中勾选「系统界面」");
            requestScopeBtn.setVisibility(View.VISIBLE);
        } else {
            setBadge(statusBadge, "本地回退", WARN, WARN_SOFT);
            statusDetail.setText("未收到 LSPosed 服务连接；离线改动将在重连后自动同步且不被覆盖");
            syncDetail.setText("配置同步：已安全保存至本地 SharedPreferences");
            requestScopeBtn.setVisibility(View.GONE);
        }
        updateDerivedSummaries();
        notifyHostChanged();
    }

    private void refreshOfficialSdkStatus() {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        OfficialIslandClient sdk = OfficialIslandClient.get(activity);
        IslandClient.State st = sdk.getState();
        if (st == IslandClient.State.READY) {
            setBadge(sdkBadge, "已连接 READY", OK, OK_SOFT);
            if (!sdkDemoRunning) {
                sdkDetail.setText("官方通信版本 7 已就绪（与 QQ 岛中继共享同一连接）；请确认星流「外部应用接入」页已开启 Astralshore。");
                testSdkBtn.setEnabled(true);
                testSdkBtn.setAlpha(1f);
            }
        } else if (st == IslandClient.State.WAITING) {
            setBadge(sdkBadge, "等待连接", WARN, WARN_SOFT);
            if (!sdkDemoRunning) {
                sdkDetail.setText("等待星河岛响应；未就绪时按策略自动回退纯系统独立自绘。");
                testSdkBtn.setEnabled(true);
                testSdkBtn.setAlpha(0.85f);
            }
        } else if (st == IslandClient.State.REJECTED) {
            setBadge(sdkBadge, "连接被拒绝", WARN, WARN_SOFT);
            sdkDetail.setText("星河岛拒绝了连接，将回退纯系统独立自绘 20 套原创版式。");
            testSdkBtn.setEnabled(false);
            testSdkBtn.setAlpha(0.45f);
        } else {
            setBadge(sdkBadge, "未检测到星流", WARN, WARN_SOFT);
            sdkDetail.setText("未检测到支持通信版本 7 的星流宿主；可直接使用纯系统独立自绘 20 套原创版式。");
            testSdkBtn.setEnabled(false);
            testSdkBtn.setAlpha(0.45f);
        }
        updateDerivedSummaries();
        notifyHostChanged();
    }

    private void bindConfigToUi(boolean animateStage) {
        bindingUi = true;
        try {
            int pCol = currentConfig.accentPreset.resolvePrimary(currentConfig.overlayTheme);
            int sCol = currentConfig.accentPreset.resolveSecondary(currentConfig.overlayTheme);
            if (stageBackdrop != null) {
                if (animateStage) {
                    stageBackdrop.animatePalettePulse(pCol, sCol);
                } else {
                    stageBackdrop.setPaletteImmediate(pCol, sCol);
                }
            }
            if (previewOverlay != null) {
                previewOverlay.applyStyle(currentConfig);
            }
            if (stageSpecBadge != null) {
                stageSpecBadge.setText(getCurrentThemeSummary());
            }

            updateFilterTabStyles();
            for (OverlayTheme t : OverlayTheme.values()) {
                styleThemeVisualTile(t, t == currentConfig.overlayTheme);
            }
            themeDescText.setText(currentConfig.overlayTheme.displayName
                    + "（" + currentConfig.overlayTheme.layoutBadge + "，"
                    + Math.round(currentConfig.effectiveWidthDp()) + "×"
                    + Math.round(currentConfig.effectiveHeightDp()) + "dp）— "
                    + currentConfig.overlayTheme.description);

            for (AccentPreset p : AccentPreset.values()) {
                boolean active = (p == currentConfig.accentPreset);
                FrameLayout wrap = accentOrbFrames.get(p);
                View orb = accentOrbs.get(p);
                TextView lbl = accentLabels.get(p);
                if (wrap != null && orb != null && lbl != null) {
                    GradientDrawable ring = new GradientDrawable();
                    ring.setShape(GradientDrawable.OVAL);
                    ring.setColor(Color.TRANSPARENT);
                    if (active) {
                        int ringCol = p == AccentPreset.THEME_DEFAULT ? ACCENT
                                : (p == AccentPreset.PURE_WHITE ? 0xFF64748B : p.primaryColor);
                        ring.setStroke(dp(2), ringCol);
                        lbl.setTextColor(TEXT_PRIMARY);
                        lbl.setTypeface(Typeface.DEFAULT_BOLD);
                        orb.setScaleX(1.08f);
                        orb.setScaleY(1.08f);
                    } else {
                        ring.setStroke(dp(1), Color.TRANSPARENT);
                        lbl.setTextColor(TEXT_MUTED);
                        lbl.setTypeface(Typeface.DEFAULT);
                        orb.setScaleX(1.0f);
                        orb.setScaleY(1.0f);
                    }
                    wrap.setBackground(ring);
                }
            }

            styleSegment(sizeCompactBtn, currentConfig.cardSize == CardSizePreset.COMPACT);
            styleSegment(sizeStandardBtn, currentConfig.cardSize == CardSizePreset.STANDARD);
            styleSegment(sizeLargeBtn, currentConfig.cardSize == CardSizePreset.LARGE);

            boolean cornerEditable = currentConfig.overlayTheme.shapeKind == OverlayTheme.ShapeKind.ROUNDED_RECT;
            cornerSeekBar.setEnabled(cornerEditable);
            cornerSeekBar.setAlpha(cornerEditable ? 1f : 0.42f);
            int cornerProgress = currentConfig.cardCornerDp == 0
                    ? 0
                    : (currentConfig.cardCornerDp - AuthConstants.CARD_CORNER_MIN_DP + 1);
            cornerSeekBar.setProgress(Math.max(0, Math.min(cornerSeekBar.getMax(), cornerProgress)));
            updateCornerLabel();

            int offsetProgress = currentConfig.cardOffsetYDp - AuthConstants.CARD_OFFSET_Y_MIN_DP;
            offsetYSeekBar.setProgress(Math.max(0, Math.min(offsetYSeekBar.getMax(), offsetProgress)));
            updateOffsetYLabel();

            particlesSwitch.setChecked(currentConfig.particlesEnabled);
            shakeSwitch.setChecked(currentConfig.shakeEnabled);

            enabledSwitch.setChecked(currentConfig.enabled);
            nativeCameraFaceSwitch.setChecked(currentConfig.nativeCameraFaceEnabled);
            hidePureFaceSwitch.setChecked(currentConfig.hideNativeIconPureFace);
            silentHideDialogSwitch.setChecked(currentConfig.silentHideFacePayDialog);

            FacePayConfig.RenderMode rm = currentConfig.renderMode;
            styleSegment(renderAutoBtn, rm == FacePayConfig.RenderMode.OFFICIAL_SDK_WITH_FALLBACK);
            styleSegment(renderSdkOnlyBtn, rm == FacePayConfig.RenderMode.OFFICIAL_SDK_ONLY);
            styleSegment(renderOverlayOnlyBtn, rm == FacePayConfig.RenderMode.OVERLAY_ONLY);

            if (rm == FacePayConfig.RenderMode.OFFICIAL_SDK_WITH_FALLBACK) {
                engineSummaryText.setText("当前策略：优先星河岛官方公开 SDK 0.1.3，未就绪自动回退独立自绘");
            } else if (rm == FacePayConfig.RenderMode.OFFICIAL_SDK_ONLY) {
                engineSummaryText.setText("当前策略：仅通过星河岛官方公开 SDK 0.1.3 投岛（不挂自绘浮层）");
            } else {
                engineSummaryText.setText("当前策略：始终使用原创独立自绘（当前版式："
                        + currentConfig.overlayTheme.displayName + "）");
            }

            boolean isPay = currentConfig.triggerMode == FacePayConfig.TriggerMode.PAYMENT_FIRST;
            styleSegment(triggerPayBtn, isPay);
            styleSegment(triggerAllBtn, !isPay);

            boolean isBelow = currentConfig.positionMode == FacePayConfig.PositionMode.BELOW_CUTOUT;
            styleSegment(posBelowBtn, isBelow);
            styleSegment(posWrapBtn, !isBelow);

            updateDerivedSummaries();
        } finally {
            bindingUi = false;
        }
    }

    private String shortRenderModeLabel() {
        if (currentConfig.renderMode == FacePayConfig.RenderMode.OFFICIAL_SDK_ONLY) {
            return "仅官方 SDK";
        }
        if (currentConfig.renderMode == FacePayConfig.RenderMode.OVERLAY_ONLY) {
            return "仅独立自绘";
        }
        return "官方 SDK 优先";
    }

    private void updateDerivedSummaries() {
        if (enabledSummaryText != null) {
            String base = currentConfig.enabled
                    ? shortRenderModeLabel() + " · " + currentConfig.overlayTheme.displayName
                    : "已暂停 · 仅 SystemUI 作用域生效";
            enabledSummaryText.setText(base + " · " + getSystemUiStatusLabel());
        }
        if (appearanceNavSub != null) {
            String sizeText = currentConfig.cardSize == CardSizePreset.COMPACT ? "精致 0.88×"
                    : (currentConfig.cardSize == CardSizePreset.LARGE ? "舒展 1.16×" : "标准 1.0×");
            String pText = currentConfig.particlesEnabled ? "微粒开" : "纯线条";
            appearanceNavSub.setText(currentConfig.accentPreset.displayName
                    + " · " + sizeText + " · " + pText);
        }
        if (engineNavSub != null) {
            String trig = currentConfig.triggerMode == FacePayConfig.TriggerMode.PAYMENT_FIRST
                    ? "支付优先" : "全非系统";
            String pos = currentConfig.positionMode == FacePayConfig.PositionMode.BELOW_CUTOUT
                    ? "摄像头下方" : "居中包孔";
            IslandClient.State st = OfficialIslandClient.get(activity).getState();
            String sdkText = (st == IslandClient.State.READY) ? "SDK READY" : "SDK 待联";
            engineNavSub.setText(shortRenderModeLabel() + " · " + trig + " · " + pos + " · " + sdkText);
        }
    }

    private void updateCornerLabel() {
        OverlayTheme.ShapeKind kind = currentConfig.overlayTheme.shapeKind;
        if (kind == OverlayTheme.ShapeKind.CIRCLE) {
            cornerValueText.setText("正圆固定");
        } else if (kind == OverlayTheme.ShapeKind.FULL_PILL) {
            cornerValueText.setText("药丸固定");
        } else if (kind == OverlayTheme.ShapeKind.CHAMFERED_HUD) {
            cornerValueText.setText("斜切自动");
        } else if (currentConfig.cardCornerDp == 0) {
            cornerValueText.setText("自动 " + Math.round(currentConfig.effectiveCornerDp()) + "dp");
        } else {
            cornerValueText.setText(currentConfig.cardCornerDp + "dp");
        }
    }

    private void updateOffsetYLabel() {
        int v = currentConfig.cardOffsetYDp;
        offsetYValueText.setText((v > 0 ? "+" : "") + v + "dp");
    }

    private void updateConfig(FacePayConfig next) {
        currentConfig = next;
        bindConfigToUi(false);
        persistCurrentConfig();
        notifyHostChanged();
    }

    private void updateConfigWithPulse(FacePayConfig next) {
        currentConfig = next;
        bindConfigToUi(true);
        persistCurrentConfig();
        notifyHostChanged();
    }

    private void notifyHostChanged() {
        if (hostCallbacks != null) {
            hostCallbacks.onFacePayStateChanged();
        }
    }

    private void persistCurrentConfig() {
        ConfigStore.SaveResult res = ConfigStore.saveForApp(activity, currentConfig);
        if (syncDetail != null) {
            if (res.remoteSynced) {
                syncDetail.setText("配置已实时同步至 LSPosed RemotePreferences（SystemUI 即刻生效）");
            } else if (res.localSaved) {
                syncDetail.setText("已离线保存至本地，LSPosed 连接后将优先推送本次改动");
            }
        }
    }

    private void triggerRequestSystemUiScope() {
        try {
            XposedServiceHolder.requestSystemUiScope(new IXposedScopeCallback.Stub() {
                @Override
                public void onScopeRequestApproved(List<String> approved) {
                    ui.post(() -> {
                        if (syncDetail != null) {
                            syncDetail.setText("SystemUI 作用域已获批：" + approved);
                        }
                        refreshStatus();
                    });
                }

                @Override
                public void onScopeRequestFailed(String message) {
                    ui.post(() -> {
                        if (syncDetail != null) {
                            syncDetail.setText("作用域申请未通过：" + message);
                        }
                    });
                }
            });
        } catch (Throwable t) {
            if (syncDetail != null) {
                syncDetail.setText("请在 LSPosed 管理器中手动勾选「系统界面」作用域");
            }
        }
    }

    // ═══════════════════════ 动效预览编排 ═══════════════════════

    private void playQuickPreviewBurst() {
        cancelDemoSequence();
        demoStateLabel.setText(currentConfig.overlayTheme.displayName + " · 预览");
        previewOverlay.showDetecting();

        scheduleDemo(950L, () -> {
            demoStateLabel.setText("验证通过");
            previewOverlay.playSuccess();
        });
        scheduleDemo(2200L, () -> {
            demoStateLabel.setText("轻触试播");
            previewOverlay.showStaticIdleForPreview();
        });
    }

    private void playDemoSuccess() {
        cancelDemoSequence();
        demoStateLabel.setText(currentConfig.overlayTheme.displayName + " · 扫描");
        previewOverlay.showDetecting();

        scheduleDemo(650L, () -> {
            demoStateLabel.setText("请正对屏幕");
            previewOverlay.showHelp("请正对屏幕");
        });
        scheduleDemo(1350L, () -> {
            demoStateLabel.setText("验证成功");
            previewOverlay.playSuccess();
        });
        scheduleDemo(2750L, () -> {
            demoStateLabel.setText("轻触试播");
            previewOverlay.showStaticIdleForPreview();
        });
    }

    private void playDemoFailRetrySuccess() {
        cancelDemoSequence();
        demoStateLabel.setText(currentConfig.overlayTheme.displayName + " · 扫描");
        previewOverlay.showDetecting();

        scheduleDemo(900L, () -> {
            demoStateLabel.setText(currentConfig.shakeEnabled ? "未匹配 · 抖动" : "未匹配");
            previewOverlay.playFailRetryable();
        });
        scheduleDemo(1850L, () -> {
            demoStateLabel.setText("重试扫描");
            previewOverlay.resumeDetecting();
        });
        scheduleDemo(2950L, () -> {
            demoStateLabel.setText("重试成功");
            previewOverlay.playSuccess();
        });
        scheduleDemo(4350L, () -> {
            demoStateLabel.setText("轻触试播");
            previewOverlay.showStaticIdleForPreview();
        });
    }

    private void playDemoFingerprintDismiss() {
        cancelDemoSequence();
        demoStateLabel.setText("扫描中");
        previewOverlay.showDetecting();

        scheduleDemo(1050L, () -> {
            demoStateLabel.setText("指纹收起");
            previewOverlay.dismissSmooth();
        });
        scheduleDemo(1650L, () -> {
            demoStateLabel.setText("轻触试播");
            previewOverlay.showStaticIdleForPreview();
        });
    }

    private void scheduleDemo(long delayMs, Runnable task) {
        demoTasks.add(task);
        ui.postDelayed(task, delayMs);
    }

    private void cancelDemoSequence() {
        for (Runnable r : demoTasks) {
            ui.removeCallbacks(r);
        }
        demoTasks.clear();
    }

    // ═══════════════════════ UI 构建辅助 ═══════════════════════

    private LinearLayout makeCleanCard() {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(15), dp(14), dp(15), dp(14));
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xE6FFFFFF, 0xD6F0F9FF, 0xDCFDF2F8});
        bg.setCornerRadius(dp(20));
        bg.setStroke(dp(1.2f), 0xD9FFFFFF);
        card.setBackground(bg);
        card.setElevation(dp(4));
        return card;
    }

    private View makeGroupLabel(String text) {
        LinearLayout wrap = new LinearLayout(activity);
        wrap.setOrientation(LinearLayout.HORIZONTAL);
        wrap.setGravity(Gravity.CENTER_VERTICAL);
        wrap.setPadding(dp(10), dp(4.5f), dp(12), dp(4.5f));
        GradientDrawable pillBg = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xCCFFFFFF, 0xB8F5F3FF});
        pillBg.setCornerRadius(dp(99));
        pillBg.setStroke(dp(1), 0xCCFFFFFF);
        wrap.setBackground(pillBg);

        View bar = new View(activity);
        GradientDrawable barBg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xFF8B5CF6, 0xFFEC4899, 0xFF38BDF8});
        barBg.setCornerRadius(dp(99));
        bar.setBackground(barBg);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(dp(3.5f), dp(12));
        bLp.rightMargin = dp(7);
        wrap.addView(bar, bLp);

        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextColor(TEXT_PRIMARY);
        tv.setTextSize(12.2f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        wrap.addView(tv);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(2);
        lp.bottomMargin = dp(8);
        wrap.setLayoutParams(lp);
        return wrap;
    }

    private TextView makeCardTitle(String text) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextColor(TEXT_PRIMARY);
        tv.setTextSize(15f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        return tv;
    }

    private TextView addDrillRow(LinearLayout parent,
                                 UiVectorIconView.Kind iconKind,
                                 int iconColor,
                                 String title,
                                 String initialSub,
                                 Runnable onClick) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(12), 0, dp(12));

        FrameLayout iconWrap = new FrameLayout(activity);
        int endCol = (iconColor == 0xFF0D9488 || iconColor == OK) ? 0xFF0EA5E9 : 0xFFEC4899;
        GradientDrawable ibg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{iconColor, endCol});
        ibg.setCornerRadius(dp(11));
        ibg.setStroke(dp(1), 0x66FFFFFF);
        iconWrap.setBackground(ibg);
        iconWrap.setElevation(dp(2));
        UiVectorIconView icon = new UiVectorIconView(activity, iconKind, Color.WHITE);
        FrameLayout.LayoutParams iLp = new FrameLayout.LayoutParams(dp(18), dp(18));
        iLp.gravity = Gravity.CENTER;
        iconWrap.addView(icon, iLp);
        LinearLayout.LayoutParams wLp = new LinearLayout.LayoutParams(dp(36), dp(36));
        wLp.rightMargin = dp(11);
        row.addView(iconWrap, wLp);

        LinearLayout col = new LinearLayout(activity);
        col.setOrientation(LinearLayout.VERTICAL);

        TextView t = new TextView(activity);
        t.setText(title);
        t.setTextColor(TEXT_PRIMARY);
        t.setTextSize(14f);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        col.addView(t);

        TextView s = new TextView(activity);
        s.setText(initialSub);
        s.setTextColor(TEXT_MUTED);
        s.setTextSize(11.8f);
        s.setPadding(0, dp(2), dp(8), 0);
        s.setSingleLine(true);
        s.setEllipsize(android.text.TextUtils.TruncateAt.END);
        col.addView(s);

        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        UiVectorIconView chevron = new UiVectorIconView(activity, UiVectorIconView.Kind.CHEVRON_RIGHT, TEXT_MUTED);
        row.addView(chevron, new LinearLayout.LayoutParams(dp(16), dp(16)));

        row.setOnClickListener(v -> onClick.run());
        attachSpringTouch(row);
        parent.addView(row);
        return s;
    }

    private TextView makeValueChip() {
        TextView tv = new TextView(activity);
        tv.setTextColor(ACCENT_DEEP);
        tv.setTextSize(11.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dp(9), dp(3), dp(9), dp(3));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(ACCENT_SOFT);
        bg.setCornerRadius(dp(99));
        tv.setBackground(bg);
        return tv;
    }

    private SeekBar makeVibrantSeekBar(int max) {
        SeekBar bar = new SeekBar(activity);
        bar.setMax(max);
        bar.setProgressTintList(ColorStateList.valueOf(ACCENT));
        bar.setThumbTintList(ColorStateList.valueOf(ACCENT));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(0xFFCBD5E1));
        return bar;
    }

    private Switch makeVibrantSwitch() {
        Switch sw = new Switch(activity);
        int[][] states = new int[][]{
                new int[]{android.R.attr.state_checked},
                new int[]{-android.R.attr.state_checked}
        };
        sw.setThumbTintList(new ColorStateList(states, new int[]{0xFF7C3AED, 0xFFF8FAFC}));
        sw.setTrackTintList(new ColorStateList(states, new int[]{0xFFF472B6, 0xFFCBD5E1}));
        return sw;
    }

    private View makeSwitchRow(String title, String subtitle, Switch sw) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(8), 0, dp(6));

        LinearLayout texts = new LinearLayout(activity);
        texts.setOrientation(LinearLayout.VERTICAL);

        TextView t = new TextView(activity);
        t.setText(title);
        t.setTextColor(TEXT_PRIMARY);
        t.setTextSize(13.8f);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        texts.addView(t);

        TextView s = new TextView(activity);
        s.setText(subtitle);
        s.setTextColor(TEXT_MUTED);
        s.setTextSize(11.8f);
        s.setPadding(0, dp(2), dp(10), 0);
        texts.addView(s);

        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(sw);
        return row;
    }

    private View makeOptionLabel(String title, String subtitle) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(6), 0, dp(7));

        TextView t = new TextView(activity);
        t.setText(title);
        t.setTextColor(TEXT_PRIMARY);
        t.setTextSize(13.8f);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(t);

        TextView s = new TextView(activity);
        s.setText(subtitle);
        s.setTextColor(TEXT_MUTED);
        s.setTextSize(11.8f);
        s.setPadding(0, dp(2), 0, 0);
        box.addView(s);
        return box;
    }

    private LinearLayout makeSegmentContainer() {
        LinearLayout seg = new LinearLayout(activity);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        seg.setPadding(dp(4), dp(4), dp(4), dp(4));
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xB8E0F2FE, 0xB8F3E8FF});
        bg.setCornerRadius(dp(13));
        bg.setStroke(dp(1), 0xB3FFFFFF);
        seg.setBackground(bg);
        return seg;
    }

    private TextView makeSegmentButton(String text) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(12f);
        tv.setPadding(dp(6), dp(9), dp(6), dp(9));
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        attachSpringTouch(tv);
        return tv;
    }

    private void styleSegment(TextView tv, boolean active) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(9));
        if (active) {
            bg.setColor(Color.WHITE);
            bg.setStroke(dp(1), 0xFFBAE6FD);
            tv.setTextColor(ACCENT_DEEP);
            tv.setElevation(dp(1.5f));
        } else {
            bg.setColor(Color.TRANSPARENT);
            tv.setTextColor(TEXT_SECONDARY);
            tv.setElevation(0f);
        }
        tv.setBackground(bg);
    }

    private TextView makeActionPill(String text, int bgColor, int textColor) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextColor(textColor);
        tv.setTextSize(12.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(12), dp(10), dp(12), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(dp(12));
        tv.setBackground(bg);
        return tv;
    }

    private void setBadge(TextView tv, String text, int fg, int bg) {
        tv.setText(text);
        tv.setTextColor(fg);
        GradientDrawable d = new GradientDrawable();
        d.setColor(bg);
        d.setCornerRadius(dp(99));
        tv.setBackground(d);
    }

    private View makeDivider() {
        View v = new View(activity);
        v.setBackgroundColor(0xFFEBF2F9);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        lp.topMargin = dp(10);
        lp.bottomMargin = dp(6);
        v.setLayoutParams(lp);
        return v;
    }

    private View makeHairlineDivider() {
        View v = new View(activity);
        v.setBackgroundColor(0xFFEBF2F9);
        v.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
        return v;
    }

    private void addSpacer(LinearLayout parent, int heightDp) {
        View v = new View(activity);
        parent.addView(v, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(heightDp)));
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private void attachSpringTouch(View target) {
        target.setOnTouchListener((v, event) -> {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                v.animate().cancel();
                v.animate().scaleX(0.965f).scaleY(0.965f).setDuration(85L).start();
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                v.animate().cancel();
                v.animate().scaleX(1f).scaleY(1f)
                        .setDuration(140L)
                        .setInterpolator(new OvershootInterpolator(1.6f))
                        .start();
            }
            return false;
        });
    }

    private static void detachFromParent(View v) {
        if (v == null) return;
        if (v.getParent() instanceof ViewGroup) {
            ((ViewGroup) v.getParent()).removeView(v);
        }
    }

    private static int blendWithWhite(int color, float whiteRatio) {
        float inv = 1f - whiteRatio;
        int r = Math.round(Color.red(color) * inv + 255f * whiteRatio);
        int g = Math.round(Color.green(color) * inv + 255f * whiteRatio);
        int b = Math.round(Color.blue(color) * inv + 255f * whiteRatio);
        return Color.rgb(Math.min(255, r), Math.min(255, g), Math.min(255, b));
    }

    private static int darkenColor(int color, float factor) {
        float keep = Math.max(0f, 1f - factor);
        int r = Math.round(Color.red(color) * keep);
        int g = Math.round(Color.green(color) * keep);
        int b = Math.round(Color.blue(color) * keep);
        return Color.rgb(r, g, b);
    }

    private int dp(float value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }
}
