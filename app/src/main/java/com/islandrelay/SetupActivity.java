package com.islandrelay;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import com.astraisland.sdk.IslandClient;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Astralshore 主界面（白色主题 + 果冻玻璃卡片 + 雾感自适应壁纸，全屏沉浸无边）：
 *   - 严格遵循先告知后授权：未同意「使用前风险与权限告知」前不执行任何 Root 写盘或权限配置；
 *   - 严禁静默授予敏感通知权限（RECEIVE_SENSITIVE_NOTIFICATIONS），严禁干预星流前后台策略；
 *   - 后台防冻结看门狗默认关闭，提供独立开关 + 独立知情同意弹窗，关闭即停即删，卸载自动自检清理；
 *   - 状态区 6 张独立卡片：LSP 模块激活 / LSP API 版本 / Hook QQ / Root 权限 / 星河岛连接（官方 SDK）/ 版本号；
 *   - 全部 Root 命令经 {@link RootShell} 走 stdin，绝不使用 su -c；
 *   - 不申请 INTERNET 权限，软件不允许联网。
 */
public final class SetupActivity extends Activity {

    private static final String TAG = com.islandrelay.BuildConfig.DEBUG ? "IslandRelay" : "System";
    private static final String PREFS = "islandrelay_ui";
    static final String KEY_ACK = "risk_ack_v2";
    static final String KEY_WATCHDOG_ENABLED = "watchdog_enabled";
    static final String WATCHDOG_PATH = "/data/adb/service.d/01-islandrelay-watchdog.sh";

    private static final long ROOT_CMD_TIMEOUT_MS = 8000L;

    // 白色主题配色
    private static final int BG_BASE = 0xFFFFFFFF;
    private static final int CARD_BORDER = 0xFFD6E4F2;
    private static final int TEXT = 0xFF0F172A;
    private static final int TEXT2 = 0xFF475569;
    private static final int TEXT3 = 0xFF64748B;
    private static final int ACCENT = 0xFF0EA5E9;
    private static final int ACCENT_DARK = 0xFF0284C7;
    private static final int OK = 0xFF16A34A;
    private static final int WARN = 0xFFD97706;
    private static final int DANGER = 0xFFDC2626;

    private static volatile boolean sGranting = false;
    private static volatile boolean sSelfGranted = false;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView modVal, apiVal, hookVal, rootVal, islandVal, verVal, actionResult;
    private TextView watchdogStatus;
    private Switch watchdogSwitch;
    private Button cleanLegacyWatchdogBtn;
    private Button restartBtn;
    private boolean updatingWatchdogUi = false;
    private boolean rootGateShown = false;
    private boolean rootDialogShowing = false;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setupWindow();
        handleExtra(getIntent());
        buildUi();
        refresh();
        ui.postDelayed(this::refresh, 2500);
        checkRootGate();
    }

    private void setupWindow() {
        Window w = getWindow();
        w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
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
        int vis = w.getDecorView().getSystemUiVisibility();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            vis |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vis |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        w.getDecorView().setSystemUiVisibility(vis);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            w.setAttributes(lp);
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleExtra(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
        if (!rootGateShown) checkRootGate();
        if (isRiskAcked()) {
            applySelfPermissionsIfAgreed(false);
        }
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private SharedPreferences uiPrefs() {
        return getSharedPreferences(PREFS, MODE_PRIVATE);
    }

    private boolean isRiskAcked() {
        return uiPrefs().getBoolean(KEY_ACK, false);
    }

    private boolean isWatchdogPrefEnabled() {
        return uiPrefs().getBoolean(KEY_WATCHDOG_ENABLED, false);
    }

    // ───────────────────── Root 进入检测弹窗 ─────────────────────

    private void checkRootGate() {
        new Thread(() -> {
            boolean root = RootUi.available();
            ui.post(() -> {
                if (!rootGateShown) {
                    rootGateShown = true;
                    showRootDialog(root);
                }
            });
        }).start();
    }

    private void showRootDialog(boolean granted) {
        if (rootDialogShowing || isFinishing() || isDestroyed()) return;
        rootDialogShowing = true;
        final Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        d.setCancelable(false);

        LinearLayout box = makeDialogCard();

        TextView title = new TextView(this);
        title.setText(granted ? "已获取 Root 权限" : "未获取 Root 权限");
        title.setTextSize(18f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(TEXT);
        box.addView(title);

        TextView body = new TextView(this);
        body.setText(granted
                ? "已检测到 Root 权限。阅读并同意「风险与权限告知」后即可开始使用。"
                : "未检测到 Root 权限，无法正常使用该软件。请在 Root 管理器中给予该软件 Root 权限。");
        body.setTextSize(13.5f);
        body.setTextColor(TEXT2);
        body.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(12);
        box.addView(body, blp);

        final Button ok = makePrimaryDialogButton(granted ? "继续" : "退出", granted ? ACCENT : DANGER);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.topMargin = dp(16);
        box.addView(ok, alp);

        ok.setOnClickListener(v -> {
            d.dismiss();
            rootDialogShowing = false;
            if (granted) {
                if (!isRiskAcked()) {
                    showRiskDisclosureDialog(true);
                } else {
                    applySelfPermissionsIfAgreed(false);
                    refresh();
                }
            } else {
                finishAffinity();
            }
        });

        showCenteredDialog(d, box);
        d.setOnDismissListener(x -> rootDialogShowing = false);
        d.show();
    }

    // ───────────────────── 使用前风险与权限告知弹窗 ─────────────────────

    /** 完整风控与权限边界告知正文（首次必读 + 主界面随时可复阅）。 */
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
                + "本应用绝不在未经你同意时写入开机脚本，亦不干预星流前后台策略。如需缓解系统冻结，可在主界面手动开启「后台防冻结看门狗」并单独确认授权；关闭开关将立即删除脚本，卸载应用后脚本亦会自动自检清理。";
    }

    private void showRiskDisclosureDialog(boolean requireAgree) {
        if (isFinishing() || isDestroyed()) return;
        final Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        d.setCancelable(!requireAgree);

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
        box.setPadding(dp(20), dp(20), dp(20), dp(18));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xF7FFFFFF);
        bg.setCornerRadius(dp(18));
        bg.setStroke(dp(1), CARD_BORDER);
        box.setBackground(bg);
        box.setElevation(dp(6));
        return box;
    }

    private Button makePrimaryDialogButton(String label, int color) {
        Button b = new Button(this);
        b.setAllCaps(false);
        b.setTextSize(14f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(Color.WHITE);
        GradientDrawable abg = new GradientDrawable();
        abg.setColor(color);
        abg.setCornerRadius(dp(10));
        b.setBackground(abg);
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

    // ───────────────────── 主界面（果冻玻璃卡片 + 雾感壁纸全屏） ─────────────────────

    private void buildUi() {
        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(BG_BASE);

        ImageView bg = new ImageView(this);
        bg.setImageResource(R.drawable.bg_wallpaper);
        bg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        bg.setAlpha(0.98f);
        frame.addView(bg, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        View mist = new View(this);
        GradientDrawable mg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x2AFFFFFF, 0x44FFFFFF, 0x60FFFFFF});
        mist.setBackground(mg);
        frame.addView(mist, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setPadding(0, statusBarHeight(), 0, navBarHeight());
        scroll.setOnApplyWindowInsetsListener((v, insets) -> {
            int top = extractStatusBarInset(insets);
            int bottom = extractNavBarInset(insets);
            v.setPadding(0, top > 0 ? top : statusBarHeight(), 0, bottom);
            return insets;
        });

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        root.setPadding(pad, dp(10), pad, dp(20));

        // ── 顶栏 ──
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);

        ImageView brand = new ImageView(this);
        brand.setImageResource(R.mipmap.ic_launcher);
        brand.setScaleType(ImageView.ScaleType.CENTER_CROP);
        GradientDrawable bbg = new GradientDrawable();
        bbg.setColor(ACCENT);
        bbg.setCornerRadius(dp(11));
        brand.setBackground(bbg);
        brand.setClipToOutline(true);
        topBar.addView(brand, new LinearLayout.LayoutParams(dp(38), dp(38)));

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tclp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tclp.leftMargin = dp(10);
        topBar.addView(titleCol, tclp);

        TextView title = new TextView(this);
        title.setText("Astralshore");
        title.setTextSize(21f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(TEXT);
        titleCol.addView(title);

        TextView sub = new TextView(this);
        sub.setText("ASTRALSHORE · QQ ONLY");
        sub.setTextSize(9.5f);
        sub.setTypeface(Typeface.DEFAULT_BOLD);
        sub.setTextColor(ACCENT_DARK);
        sub.setLetterSpacing(0.12f);
        sub.setPadding(0, dp(1), 0, 0);
        titleCol.addView(sub);

        TextView pill = new TextView(this);
        pill.setText("LOCAL");
        pill.setTextSize(10f);
        pill.setTypeface(Typeface.DEFAULT_BOLD);
        pill.setTextColor(ACCENT_DARK);
        pill.setGravity(Gravity.CENTER);
        GradientDrawable pbg = new GradientDrawable();
        pbg.setColor(0xCCFFFFFF);
        pbg.setCornerRadius(dp(20));
        pbg.setStroke(dp(1), CARD_BORDER);
        pill.setBackground(pbg);
        pill.setPadding(dp(10), dp(5), dp(10), dp(5));
        topBar.addView(pill);
        root.addView(topBar);

        // ── 系统状态 · STATUS（6 张独立卡片，每行 2 张） ──
        addSectionHeader(root, "系统状态 · STATUS", dp(14));

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        modVal = addGridCard(row1, true, "MODULE", "LSP 模块激活");
        apiVal = addGridCard(row1, false, "API", "LSP API 版本");
        root.addView(row1);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams r2lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r2lp.topMargin = dp(10);
        root.addView(row2, r2lp);
        hookVal = addGridCard(row2, true, "HOOK", "Hook QQ");
        rootVal = addGridCard(row2, false, "ROOT", "Root 权限");

        LinearLayout row3 = new LinearLayout(this);
        row3.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams r3lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r3lp.topMargin = dp(10);
        root.addView(row3, r3lp);
        islandVal = addGridCard(row3, true, "ISLAND", "星河岛连接");
        verVal = addGridCard(row3, false, "VERSION", "应用版本号");

        // ── 后台防冻结看门狗 · WATCHDOG（默认关闭，用户同意后授权） ──
        addSectionHeader(root, "后台保活 · WATCHDOG", dp(16));

        LinearLayout wdCard = makeGlassCard();
        LinearLayout wdRow = new LinearLayout(this);
        wdRow.setOrientation(LinearLayout.HORIZONTAL);
        wdRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams wrlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wrlp.topMargin = dp(6);

        LinearLayout wdTextCol = new LinearLayout(this);
        wdTextCol.setOrientation(LinearLayout.VERTICAL);
        TextView wdTitle = new TextView(this);
        wdTitle.setText("后台防冻结看门狗（可选）");
        wdTitle.setTextSize(14f);
        wdTitle.setTypeface(Typeface.DEFAULT_BOLD);
        wdTitle.setTextColor(TEXT);
        wdTextCol.addView(wdTitle);

        watchdogStatus = new TextView(this);
        watchdogStatus.setText("检测中…");
        watchdogStatus.setTextSize(11.5f);
        watchdogStatus.setTextColor(TEXT2);
        watchdogStatus.setPadding(0, dp(3), 0, 0);
        wdTextCol.addView(watchdogStatus);

        wdRow.addView(wdTextCol, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        watchdogSwitch = new Switch(this);
        watchdogSwitch.setChecked(isWatchdogPrefEnabled());
        watchdogSwitch.setOnCheckedChangeListener((btn, isChecked) -> {
            if (updatingWatchdogUi) return;
            if (!isRiskAcked()) {
                setWatchdogSwitchChecked(false);
                showRiskDisclosureDialog(true);
                return;
            }
            if (isChecked) {
                // 未点击知情同意弹窗「同意并开启」前不生效
                setWatchdogSwitchChecked(false);
                showWatchdogConsentDialog();
            } else {
                disableWatchdog();
            }
        });
        wdRow.addView(watchdogSwitch);
        wdCard.addView(wdRow, wrlp);

        TextView wdDesc = new TextView(this);
        wdDesc.setText("仅维持本应用不被冻结并在回复时按需解冻 QQ；绝不干预星流前后台与任务栈；关闭即立即删除脚本，卸载应用后自动自检清理。");
        wdDesc.setTextSize(11.5f);
        wdDesc.setTextColor(TEXT3);
        wdDesc.setLineSpacing(dp(2f), 1f);
        LinearLayout.LayoutParams wdlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wdlp.topMargin = dp(8);
        wdCard.addView(wdDesc, wdlp);

        cleanLegacyWatchdogBtn = makeSecondaryButton("清除残留看门狗脚本");
        cleanLegacyWatchdogBtn.setTextColor(DANGER);
        cleanLegacyWatchdogBtn.setVisibility(View.GONE);
        cleanLegacyWatchdogBtn.setOnClickListener(v -> disableWatchdog());
        LinearLayout.LayoutParams cllp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cllp.topMargin = dp(10);
        wdCard.addView(cleanLegacyWatchdogBtn, cllp);
        root.addView(wdCard);

        // ── 快捷操作 · ACTIONS（重启作用域） ──
        addSectionHeader(root, "快捷操作 · ACTIONS", dp(16));

        LinearLayout actionCard = makeGlassCard();
        restartBtn = makeSecondaryButton("重启作用域（SystemUI / QQ）");
        restartBtn.setOnClickListener(v -> restartScope());
        actionCard.addView(restartBtn);

        actionResult = new TextView(this);
        actionResult.setTextSize(12f);
        actionResult.setTextColor(TEXT2);
        actionResult.setGravity(Gravity.CENTER);
        actionResult.setPadding(0, dp(10), 0, 0);
        actionCard.addView(actionResult);
        root.addView(actionCard);

        // ── 风险与合规说明 · NOTICE ──
        addSectionHeader(root, "风险告知与说明 · NOTICE", dp(16));

        LinearLayout noticeCard = makeGlassCard();
        TextView notice = new TextView(this);
        notice.setText("Astralshore 仅适配 QQ 通知，不申请 INTERNET 权限，无联网或数据外传。模块通过 Root 与 LSPosed 对 SystemUI 与 QQ 进行本机 Hook，具备读取 QQ 通知、内核代发消息与环境伪装能力，使用前请评估第三方应用条款与账号风控风险。");
        notice.setTextSize(12f);
        notice.setTextColor(TEXT2);
        notice.setLineSpacing(dp(2.5f), 1f);
        noticeCard.addView(notice);

        Button viewNoticeBtn = makeSecondaryButton("查看完整风险与权限告知");
        viewNoticeBtn.setOnClickListener(v -> showRiskDisclosureDialog(false));
        LinearLayout.LayoutParams vnlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vnlp.topMargin = dp(10);
        noticeCard.addView(viewNoticeBtn, vnlp);
        root.addView(noticeCard);

        scroll.addView(root);
        frame.addView(scroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(frame);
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

    private void addSectionHeader(LinearLayout root, String label, int topMargin) {
        TextView h = new TextView(this);
        h.setText(label);
        h.setTextSize(11f);
        h.setTypeface(Typeface.DEFAULT_BOLD);
        h.setTextColor(ACCENT_DARK);
        h.setLetterSpacing(0.10f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = topMargin;
        lp.bottomMargin = dp(8);
        root.addView(h, lp);
    }

    /** 果冻玻璃质感卡片：更透明渐变 + 高光边 + 柔和投影。 */
    private LinearLayout makeGlassCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable cg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xD9FFFFFF, 0xB8F5FAFF, 0x99ECF5FD});
        cg.setCornerRadius(dp(18));
        cg.setStroke(dp(1), 0xCCFFFFFF);
        card.setBackground(cg);
        card.setElevation(dp(3.5f));
        card.setPadding(dp(15), dp(14), dp(15), dp(14));
        card.setClipToOutline(true);

        View highlight = new View(this);
        GradientDrawable hg = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0x00FFFFFF, 0xE6FFFFFF, 0x00FFFFFF});
        highlight.setBackground(hg);
        card.addView(highlight, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1.4f)));
        return card;
    }

    private TextView addGridCard(LinearLayout row, boolean left, String eyebrow, String label) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable cg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xD4FFFFFF, 0xB0F5FAFF, 0x90ECF5FD});
        cg.setCornerRadius(dp(16));
        cg.setStroke(dp(1), 0xCCFFFFFF);
        card.setBackground(cg);
        card.setElevation(dp(3));
        card.setPadding(dp(12), dp(10), dp(12), dp(10));
        card.setClipToOutline(true);

        View highlight = new View(this);
        GradientDrawable hg = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0x00FFFFFF, 0xE0FFFFFF, 0x00FFFFFF});
        highlight.setBackground(hg);
        card.addView(highlight, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1.2f)));

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        if (left) lp.rightMargin = dp(5);
        else lp.leftMargin = dp(5);
        row.addView(card, lp);

        TextView e = new TextView(this);
        e.setText(eyebrow);
        e.setTextSize(9f);
        e.setTypeface(Typeface.DEFAULT_BOLD);
        e.setTextColor(ACCENT_DARK);
        e.setLetterSpacing(0.12f);
        e.setPadding(0, dp(6), 0, 0);
        card.addView(e);

        TextView l = new TextView(this);
        l.setText(label);
        l.setTextSize(11.5f);
        l.setTextColor(TEXT3);
        l.setPadding(0, dp(3), 0, dp(3));
        card.addView(l);

        TextView v = new TextView(this);
        v.setText("检测中…");
        v.setTextSize(13f);
        v.setTypeface(Typeface.DEFAULT_BOLD);
        v.setTextColor(TEXT);
        v.setSingleLine(true);
        v.setEllipsize(android.text.TextUtils.TruncateAt.END);
        card.addView(v);
        return v;
    }

    private Button makeSecondaryButton(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(14f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(ACCENT_DARK);
        GradientDrawable rbg = new GradientDrawable();
        rbg.setColor(0xCCFFFFFF);
        rbg.setCornerRadius(dp(12));
        rbg.setStroke(dp(1), CARD_BORDER);
        b.setBackground(rbg);
        b.setPadding(dp(18), dp(12), dp(18), dp(12));
        b.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return b;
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
                setVal(rootVal, root ? "已获取" : "未获取", root ? OK : DANGER);
                setVal(modVal, modState, modActive ? OK : (modState.startsWith("已启用") ? WARN : DANGER));
                setVal(apiVal, api, api.startsWith("未检测") ? WARN : OK);
                setVal(hookVal, hook[0], "1".equals(hook[1]) ? OK : ("2".equals(hook[1]) ? WARN : DANGER));
                renderIslandState(hostInstalled, islandState);
                setVal(verVal, "v" + ver, ACCENT_DARK);
                renderWatchdogState(wdPref, wdInstalled);
            });
        }).start());
    }

    private void renderIslandState(boolean hostInstalled, IslandClient.State state) {
        if (!hostInstalled || state == IslandClient.State.NOT_INSTALLED) {
            setVal(islandVal, "未安装/不兼容", DANGER);
        } else if (state == IslandClient.State.READY) {
            setVal(islandVal, "READY", OK);
        } else if (state == IslandClient.State.REJECTED) {
            setVal(islandVal, "连接被拒", DANGER);
        } else {
            setVal(islandVal, "等待连接", WARN);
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

    /**
     * 构造本应用自身最小必要权限配置脚本（纯静态，便于单元测试核验边界）：
     *   - 仅作用于本应用自身（pkg）；
     *   - 严禁静默授予 RECEIVE_SENSITIVE_NOTIFICATIONS；
     *   - 严禁触碰星流（com.astraflow.tool）或其他无关应用；
     *   - 严禁静默写入看门狗脚本。
     */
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
                // 仅当用户此前在开关中明确知情同意开启了看门狗，才同步更新看门狗中的当前 UID。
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
        actionResult.setText("正在按授权写入并启动后台防冻结看门狗…");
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
                actionResult.setText(fok
                        ? "后台防冻结看门狗已启用（可随时关闭清除）"
                        : "看门狗启用失败，请确认 Root 权限后重试");
                refresh();
            });
        }).start();
    }

    private void disableWatchdog() {
        watchdogSwitch.setEnabled(false);
        cleanLegacyWatchdogBtn.setEnabled(false);
        actionResult.setText("正在停止并清除后台看门狗脚本…");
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
                actionResult.setText(fok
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

    /** 从应用 UID 推导 Android userId（主空间为 0，分身/多用户为 uid / 100000）。 */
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

    /**
     * 构造最小化防冻结看门狗脚本（纯静态方法，便于单元测试核验安全与合规不变式）：
     *   - 仅管理本应用（pkg / APP_UID）防冻结与回复触发时的 QQ_UID 按需解冻；
     *   - 绝不包含星流（com.astraflow.tool）任何保活、代理探测、模拟 HOME 键或任务栈清理逻辑；
     *   - 内置卸载自检清理：检测到本应用目录不存在且 pm path 无安装记录时，立即自删脚本并退出；
     *   - 所有 uid_ 路径展开受 [ -n "$..._UID" ] 保护，pidof 逐 PID 遍历设置 oom_score_adj。
     */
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

    /**
     * 构造写入并重启看门狗的 shell 脚本（经 RootShell stdin 执行，base64 内容走 heredoc 不进命令行参数）：
     *   - 先写 .tmp 并 chmod 755 后 mv -f 原子替换；
     *   - 停掉旧看门狗进程后通过 setsid 脱离终端与标准流启动。
     */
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

    /** 构造停止运行中的看门狗进程并彻底删除脚本与临时文件的 shell 脚本。 */
    static String buildWatchdogRemoveCmd(String wd) {
        String tmp = wd + ".tmp";
        return "OLD=$(ps -A -o PID,ARGS | awk -v wd=\"" + wd + "\" -v self=\"$$\" "
                + "'index($0, wd)>0 && $1!=self && index($0, \"awk\")==0 {print $1}')\n"
                + "[ -n \"$OLD\" ] && kill $OLD 2>/dev/null\n"
                + "rm -f " + wd + " " + tmp + " 2>/dev/null\n"
                + "true";
    }

    /** 校验应用 UID 是否有效：排除 0 / 999 私有 mount namespace 假 UID，兼容多用户 7 位 UID。 */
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
        actionResult.setText("正在重启作用域（SystemUI / QQ）…");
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
                actionResult.setText(fup
                        ? "作用域已重启，QQ 服务已恢复"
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
