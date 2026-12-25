package com.islandrelay;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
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
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.InputStreamReader;
import java.util.Locale;

/**
 * Astralshore 主界面（白色主题 + 果冻玻璃卡片 + 雾感自适应壁纸，全屏沉浸无边）：
 *   - 进入时先检测 Root：无 Root 弹窗提示并退出；有 Root 弹窗「好」后进入，再弹公告（15 秒倒计时同意）
 *   - 状态区 6 张独立卡片，每行 2 张：LSP 模块激活 / LSP API 版本 / Hook QQ / Root 权限 / 星河岛连接 / 版本号
 *   - 操作：仅保留「重启作用域」
 *   - 壁纸延伸至状态栏与导航栏后方，内容区按系统栏高度留白，消除上下白边且不重叠
 *   - 不申请 INTERNET 权限，软件不允许联网
 */
public final class SetupActivity extends Activity {

    private static final String TAG = com.islandrelay.BuildConfig.DEBUG ? "IslandRelay" : "System";
    private static final String PREFS = "islandrelay_ui";
    private static final String KEY_ACK = "risk_ack";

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
    private static volatile boolean sAutoGranted = false;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView modVal, apiVal, hookVal, rootVal, islandVal, verVal, actionResult;
    private Button restartBtn;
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
        autoGrantIfRoot(false);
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
        autoGrantIfRoot(false);
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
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

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(20), dp(20), dp(18));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xF7FFFFFF);
        bg.setCornerRadius(dp(18));
        bg.setStroke(dp(1), CARD_BORDER);
        box.setBackground(bg);
        box.setElevation(dp(6));

        TextView title = new TextView(this);
        title.setText(granted ? "已获取 Root 权限" : "未获取 Root 权限");
        title.setTextSize(18f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(TEXT);
        box.addView(title);

        TextView body = new TextView(this);
        body.setText(granted
                ? "已经检测到 Root 权限，您可以正常使用该软件了。"
                : "未检测到 Root 权限，无法正常使用该软件。请在 Root 管理器中给予该软件 Root 权限。");
        body.setTextSize(13.5f);
        body.setTextColor(TEXT2);
        body.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(12);
        box.addView(body, blp);

        final Button ok = new Button(this);
        ok.setAllCaps(false);
        ok.setTextSize(14f);
        ok.setTypeface(Typeface.DEFAULT_BOLD);
        ok.setTextColor(Color.WHITE);
        GradientDrawable abg = new GradientDrawable();
        abg.setColor(granted ? ACCENT : DANGER);
        abg.setCornerRadius(dp(10));
        ok.setBackground(abg);
        ok.setText(granted ? "好" : "退出");
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.topMargin = dp(16);
        box.addView(ok, alp);

        ok.setOnClickListener(v -> {
            d.dismiss();
            rootDialogShowing = false;
            if (granted) {
                if (!getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_ACK, false)) {
                    showAnnouncementDialog();
                }
                autoGrantIfRoot(false);
                refresh();
            } else {
                finishAffinity();
            }
        });

        d.setContentView(box);
        Window dw = d.getWindow();
        if (dw != null) {
            dw.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            dw.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT);
            dw.setGravity(Gravity.CENTER);
        }
        d.setOnDismissListener(x -> rootDialogShowing = false);
        d.show();
    }

    // ───────────────────── 公告弹窗（15 秒倒计时） ─────────────────────

    private void showAnnouncementDialog() {
        if (isFinishing() || isDestroyed()) return;
        final Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        d.setCancelable(false);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(20), dp(20), dp(18));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xF7FFFFFF);
        bg.setCornerRadius(dp(18));
        bg.setStroke(dp(1), CARD_BORDER);
        box.setBackground(bg);
        box.setElevation(dp(6));

        TextView title = new TextView(this);
        title.setText("使用前公告");
        title.setTextSize(18f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(TEXT);
        box.addView(title);

        TextView body = new TextView(this);
        body.setText("1. Astralshore 用于把手机通知同步展示到星河岛，方便你直接在岛上查看与回复。\n\n"
                + "2. 为提供该功能，软件会通过 LSPosed 对系统界面与 QQ 进行本地适配，所有数据仅在本机处理，不申请联网权限。\n\n"
                + "3. 第三方环境修改可能随系统或应用版本更新而变化，请保持软件与系统环境更新，并根据自身情况合理使用。\n\n"
                + "4. 使用过程中如遇到问题，可随时重启作用域后重试。\n\n"
                + "5. 请确认以上说明无误后，点击下方「同意」即可开始使用。");
        body.setTextSize(13f);
        body.setTextColor(TEXT2);
        body.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(12);
        box.addView(body, blp);

        final Button agree = new Button(this);
        agree.setAllCaps(false);
        agree.setTextSize(14f);
        agree.setTypeface(Typeface.DEFAULT_BOLD);
        agree.setTextColor(Color.WHITE);
        GradientDrawable abg = new GradientDrawable();
        abg.setColor(ACCENT);
        abg.setCornerRadius(dp(10));
        agree.setBackground(abg);
        agree.setEnabled(false);
        agree.setAlpha(0.45f);
        agree.setText("请阅读公告（15s）");
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.topMargin = dp(16);
        box.addView(agree, alp);

        d.setContentView(box);
        Window dw = d.getWindow();
        if (dw != null) {
            dw.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            dw.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT);
            dw.setGravity(Gravity.CENTER);
        }

        final int[] remain = {15};
        final Runnable tick = new Runnable() {
            @Override public void run() {
                if (isFinishing() || isDestroyed() || !d.isShowing()) return;
                if (remain[0] > 0) {
                    agree.setText("请阅读公告（" + remain[0] + "s）");
                    remain[0]--;
                    ui.postDelayed(this, 1000);
                } else {
                    agree.setText("同意");
                    agree.setEnabled(true);
                    agree.setAlpha(1f);
                }
            }
        };
        agree.setOnClickListener(v -> {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_ACK, true).apply();
            d.dismiss();
        });
        d.show();
        ui.postDelayed(tick, 1000);
    }

    // ───────────────────── 主界面（果冻玻璃卡片 + 雾感壁纸全屏） ─────────────────────

    private void buildUi() {
        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(BG_BASE);

        // 壁纸底层：铺满整个屏幕（含状态栏/导航栏区域），自适应裁剪无黑边
        ImageView bg = new ImageView(this);
        bg.setImageResource(R.drawable.bg_wallpaper);
        bg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        bg.setAlpha(0.98f);
        frame.addView(bg, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 轻薄雾感蒙层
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
        sub.setText("ASTRALSHORE · SIGNAL DESK");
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

        // ── 快捷操作 · ACTIONS（仅保留重启作用域） ──
        addSectionHeader(root, "快捷操作 · ACTIONS", dp(16));

        LinearLayout actionCard = makeGlassCard();
        restartBtn = makeSecondaryButton("重启作用域");
        restartBtn.setOnClickListener(v -> restartScope());
        actionCard.addView(restartBtn);

        actionResult = new TextView(this);
        actionResult.setTextSize(12f);
        actionResult.setTextColor(TEXT2);
        actionResult.setGravity(Gravity.CENTER);
        actionResult.setPadding(0, dp(10), 0, 0);
        actionCard.addView(actionResult);
        root.addView(actionCard);

        // ── 说明 · NOTICE ──
        addSectionHeader(root, "说明 · NOTICE", dp(16));

        LinearLayout noticeCard = makeGlassCard();
        TextView notice = new TextView(this);
        notice.setText("Astralshore 仅在本机处理通知，不申请联网权限。通过 LSPosed 对系统界面与 QQ 进行本地适配，方便在星河岛查看与回复消息；如系统或应用更新后出现异常，可点击「重启作用域」后重试。");
        notice.setTextSize(12f);
        notice.setTextColor(TEXT2);
        notice.setLineSpacing(dp(2.5f), 1f);
        noticeCard.addView(notice);
        root.addView(noticeCard);

        scroll.addView(root);
        frame.addView(scroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(frame);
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

    // ───────────────────── 检测与自动授权 ─────────────────────

    private void refresh() {
        ui.post(() -> {
            new Thread(() -> {
                boolean root = RootUi.available();
                String modState = detectModuleState();
                boolean modActive = "已激活".equals(modState);
                String api = detectLspApiVersion();
                String[] hook = detectHookQq();
                boolean island = isIslandInstalled() && IslandBridge.get(this).ready();
                String ver = getVersionName();
                ui.post(() -> {
                    setVal(rootVal, root ? "已获取" : "未获取", root ? OK : DANGER);
                    setVal(modVal, modState, modActive ? OK : (modState.startsWith("已启用") ? WARN : DANGER));
                    setVal(apiVal, api, api.startsWith("未检测") ? WARN : OK);
                    setVal(hookVal, hook[0], "1".equals(hook[1]) ? OK : ("2".equals(hook[1]) ? WARN : DANGER));
                    setVal(islandVal, island ? "READY" : (isIslandInstalled() ? "未连接" : "未安装"),
                            island ? OK : (isIslandInstalled() ? WARN : DANGER));
                    setVal(verVal, "v" + ver, ACCENT_DARK);
                });
            }).start();
        });
    }

    private String getVersionName() {
        try {
            String v = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            if (v != null && !v.isEmpty()) return v;
        } catch (Throwable ignored) {}
        return BuildConfig.VERSION_NAME;
    }

    private boolean isIslandInstalled() {
        try {
            getPackageManager().getPackageInfo("com.astraflow.tool", 0);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private String detectLspApiVersion() {
        String hit = execRoot("grep -a -o 'libxposed api [0-9]*' /data/adb/lspd/log/modules_*.log 2>/dev/null | tail -1");
        if (hit != null) {
            hit = hit.trim();
            if (hit.startsWith("libxposed api ")) {
                return hit.substring("libxposed api ".length()).trim();
            }
        }
        try (java.io.InputStream is = getClassLoader().getResourceAsStream("META-INF/xposed/module.prop")) {
            if (is != null) {
                BufferedReader r = new BufferedReader(new InputStreamReader(is));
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
        // 兜底：扫候选端口（47721~47724）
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

    private void autoGrantIfRoot(boolean force) {
        synchronized (SetupActivity.class) {
            if (sGranting) return;
            if (!force && sAutoGranted) return;
            sGranting = true;
        }
        new Thread(() -> {
            try {
                if (!RootUi.available()) return;
                String pkg = getPackageName();
                execRoot("cmd notification allow_listener " + pkg + "/" + pkg + ".RelayListener");
                execRoot("pm grant " + pkg + " android.permission.POST_NOTIFICATIONS");
                execRoot("dumpsys deviceidle whitelist +" + pkg);
                execRoot("cmd appops set " + pkg + " RUN_IN_BACKGROUND allow; "
                        + "cmd appops set " + pkg + " RUN_ANY_IN_BACKGROUND allow; "
                        + "cmd appops set " + pkg + " WAKE_LOCK allow; "
                        + "cmd appops set " + pkg + " RECEIVE_SENSITIVE_NOTIFICATIONS allow");
                execRoot("am set-standby-bucket " + pkg + " active");
                // 星流（AstraFlow）保活授权：ColorOS OplusAppStartupManager 会拦截
                // systemui 经 PushSessionProvider 拉起星流（prevent start com.astraflow.tool），
                // 星流进程一死，岛上回复会话就断，通知回复无法返回 QQ。
                String astra = "com.astraflow.tool";
                String appUid = String.valueOf(android.os.Process.myUid());
                String qqUid = detectUid("com.tencent.mobileqq");
                String astraUid = detectUid(astra);
                if (!astraUid.isEmpty()) {
                    execRoot("dumpsys deviceidle whitelist +" + astra);
                    execRoot("cmd appops set " + astra + " RUN_IN_BACKGROUND allow; "
                            + "cmd appops set " + astra + " RUN_ANY_IN_BACKGROUND allow; "
                            + "cmd appops set " + astra + " WAKE_LOCK allow");
                    execRoot("am set-standby-bucket " + astra + " active; am set-inactive " + astra + " false");
                    // ColorOS Hans 会把后台进程标记 FROZEN，AMS 随之 DEFER_BY_OPLUS 无限期
                    // 挂起发往本应用的 manifest 广播（REPLY_RESULT 回复广播首当其冲）。
                    // cgroup.freeze=0 解不了这个状态位，必须用 AMS 的 sticky unfreeze。
                    execRoot("cmd activity unfreeze --sticky " + pkg + "; "
                            + "cmd activity unfreeze --sticky " + astra);
                } else {
                    execRoot("cmd activity unfreeze --sticky " + pkg);
                }
                // 看门狗脚本：动态读取本应用与 QQ 的 UID，每次启动重写并重启看门狗，
                // 避免重装后 UID 变化（如 10035 → 10045）导致解冻失效。
                String wd = "/data/adb/service.d/01-islandrelay-watchdog.sh";
                String script = buildWatchdogScript(pkg, appUid, qqUid, astraUid);
                String b64 = android.util.Base64.encodeToString(
                        script.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                        android.util.Base64.NO_WRAP);
                execRoot(buildWatchdogInstallCmd(wd, b64));
                sAutoGranted = true;
                Log.i(TAG, "autoGrant completed appUid=" + appUid + " qqUid=" + qqUid + " astraUid=" + astraUid);
            } catch (Throwable t) {
                Log.w(TAG, "autoGrant fail: " + t);
            } finally {
                sGranting = false;
                ui.post(this::refresh);
            }
        }).start();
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
     * 构造 root 保活看门狗脚本（纯静态方法，便于单元测试校验安全不变式）：
     *   - 所有 uid_ 路径展开均受 [ -n "$..._UID" ] 保护，防止空 UID 误展开为 uid_；
     *   - APP_UID 与 ASTRA_UID 均纳入每 1s 快速 cgroup.freeze=0，消除星流 10s 拉锯抖动；
     *   - 未装星流（-z "$ASTRA_UID"）时跳过整个星流保活/拉起分支，避免每 10s 白跑 dumpsys window；
     *   - pidof 结果按空白逐 PID 遍历设置 oom_score_adj；
     *   - 星流拉起后仅当原本明确不在前台、确实由本次 content query 成功拉起并误弹前景时才切回桌面，
     *     且仅在确认原本无星流任务栈且已退居后台后才移除新建任务栈，避免误杀正在使用的任务。
     */
    static String buildWatchdogScript(String pkg, String appUid, String qqUid, String astraUid) {
        String astra = "com.astraflow.tool";
        String safeApp = appUid == null ? "" : appUid.trim();
        String safeQq = qqUid == null ? "" : qqUid.trim();
        String safeAstra = astraUid == null ? "" : astraUid.trim();
        int userId = parseUserIdFromUid(safeApp);
        String wakePath = String.join("/", "", "data", "user", String.valueOf(userId),
                pkg, "files", "wake_qq");
        return "#!/system/bin/sh\n"
                + "WAKE=" + wakePath + "\n"
                + "APP_UID=" + safeApp + "\n"
                + "QQ_UID=" + safeQq + "\n"
                + "ASTRA_UID=" + safeAstra + "\n"
                // v2.27：boot 等待必须在 while 之外。放在循环体内等于每秒 fork 一次
                // getprop（开机阶段 AMS 未就绪，unfreeze 也没意义）。
                + "while [ \"$(getprop sys.boot_completed 2>/dev/null)\" != \"1\" ]; do sleep 2; done\n"
                // 快检（1s）：wake_qq 需要秒级响应，APP_UID 与 ASTRA_UID 同步每 1s 解冻消除拉锯抖动。
                // 慢检（10s）：cmd activity unfreeze 与保活巡检会 fork 多个进程。
                + "TICK=0\n"
                + "while true; do\n"
                + "  if [ -n \"$APP_UID\" ]; then\n"
                + "    for f in /sys/fs/cgroup/apps/uid_${APP_UID}/pid_*/cgroup.freeze; do [ -f \"$f\" ] && echo 0 > \"$f\" 2>/dev/null; done\n"
                + "  fi\n"
                + "  if [ -n \"$ASTRA_UID\" ]; then\n"
                + "    for f in /sys/fs/cgroup/apps/uid_${ASTRA_UID}/pid_*/cgroup.freeze; do [ -f \"$f\" ] && echo 0 > \"$f\" 2>/dev/null; done\n"
                + "  fi\n"
                + "  if [ -f \"$WAKE\" ]; then\n"
                + "    rm -f \"$WAKE\" 2>/dev/null\n"
                + "    if [ -n \"$QQ_UID\" ]; then\n"
                + "      for f in /sys/fs/cgroup/apps/uid_${QQ_UID}/pid_*/cgroup.freeze; do [ -f \"$f\" ] && echo 0 > \"$f\" 2>/dev/null; done\n"
                + "    fi\n"
                + "  fi\n"
                + "  if [ $((TICK % 10)) -eq 0 ]; then\n"
                // 每轮重申 sticky unfreeze：Hans 会随进程状态重新冻结，不重申广播会被挂起。
                + "    cmd activity unfreeze --sticky " + pkg + " >/dev/null 2>&1\n"
                + "    P=$(pidof " + pkg + " 2>/dev/null)\n"
                + "    if [ -z \"$P\" ]; then\n"
                + "      am start-foreground-service -n " + pkg + "/.KeepAlive >/dev/null 2>&1\n"
                + "    else\n"
                + "      for p in $P; do echo -900 > /proc/$p/oom_score_adj 2>/dev/null; done\n"
                + "    fi\n"
                // 星流保活：仅在已安装星流（-n "$ASTRA_UID"）时执行，避免未装星流每 10s 白跑 dumpsys window。
                + "    if [ -n \"$ASTRA_UID\" ]; then\n"
                + "      cmd activity unfreeze --sticky " + astra + " >/dev/null 2>&1\n"
                + "      AP=$(pidof " + astra + " 2>/dev/null)\n"
                + "      if [ -z \"$AP\" ]; then\n"
                + "        FOCUS=$(dumpsys window 2>/dev/null | grep mCurrentFocus)\n"
                + "        case \"$FOCUS\" in\n"
                + "          \"\"|*com.astraflow.tool*) ;;\n"
                + "          *)\n"
                + "            PREV_TID=$(am stack list 2>/dev/null | grep com.astraflow.tool | grep -o 'taskId=[0-9]*' | head -1 | cut -d= -f2)\n"
                + "            if content query --uri content://com.astraflow.tool.proxy >/dev/null 2>&1; then\n"
                + "              sleep 1\n"
                + "              FOCUS2=$(dumpsys window 2>/dev/null | grep mCurrentFocus)\n"
                + "              case \"$FOCUS2\" in\n"
                + "                *com.astraflow.tool*)\n"
                + "                  input keyevent KEYCODE_HOME\n"
                + "                  sleep 1\n"
                + "                  FOCUS3=$(dumpsys window 2>/dev/null | grep mCurrentFocus)\n"
                + "                  case \"$FOCUS3\" in\n"
                + "                    *com.astraflow.tool*) ;;\n"
                + "                    *)\n"
                + "                      if [ -z \"$PREV_TID\" ]; then\n"
                + "                        TID=$(am stack list 2>/dev/null | grep com.astraflow.tool | grep -o 'taskId=[0-9]*' | head -1 | cut -d= -f2)\n"
                + "                        [ -n \"$TID\" ] && am stack remove \"$TID\" >/dev/null 2>&1\n"
                + "                      fi\n"
                + "                      ;;\n"
                + "                  esac\n"
                + "                  ;;\n"
                + "              esac\n"
                + "            fi\n"
                + "            ;;\n"
                + "        esac\n"
                + "      else\n"
                + "        for p in $AP; do echo -900 > /proc/$p/oom_score_adj 2>/dev/null; done\n"
                + "      fi\n"
                + "    fi\n"
                + "  fi\n"
                + "  TICK=$(( (TICK + 1) % 10 ))\n"
                + "  sleep 1\n"
                + "done\n";
    }

    /**
     * 构造写入并重启看门狗的 shell 命令：
     *   - 先写 .tmp 并 chmod 755 后 mv -f 原子替换，避免半写窗口；
     *   - awk 按整行 $0 包含脚本路径匹配（覆盖 sh / /system/bin/sh / busybox sh / 直接执行），
     *     并排除当前执行壳（$1!=self）、awk 自身与安装器命令本身。
     */
    static String buildWatchdogInstallCmd(String wd, String b64) {
        String tmp = wd + ".tmp";
        return "mkdir -p /data/adb/service.d && "
                + "echo '" + b64 + "' | base64 -d > " + tmp + " && "
                + "chmod 755 " + tmp + " && "
                + "mv -f " + tmp + " " + wd + " || exit 1; "
                + "OLD=$(ps -A -o PID,ARGS | awk -v wd=\"" + wd + "\" -v self=\"$$\" "
                + "'index($0, wd)>0 && $1!=self && index($0, \"awk\")==0 "
                + "&& index($0, \"base64\")==0 && index($0, \"setsid\")==0 {print $1}'); "
                + "[ -n \"$OLD\" ] && kill $OLD 2>/dev/null; "
                + "setsid /system/bin/sh " + wd + " </dev/null >/dev/null 2>&1 &";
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

    /**
     * v2.17：改用 PackageManager 取真实 app UID。旧实现用 root stat /data/data/<pkg>，
     * 在 app 私有 mount namespace 下解析成 0（QQ）/ 999（星流系统用户号），导致看门狗
     * 拿 uid_0 / uid_999 去解冻 cgroup，对 QQ 与星流完全无效。同时删除硬编码兜底并排除 999。
     */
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

    // ───────────────────── 重启作用域 ─────────────────────

    private void restartScope() {
        restartBtn.setEnabled(false);
        actionResult.setText("正在重启作用域（QQ / SystemUI）…");
        new Thread(() -> {
            // 先重启 SystemUI（ColorOS 会自动拉起）
            execRoot("P=$(pidof com.android.systemui); [ -n \"$P\" ] && kill $P; true");
            // 重启 QQ：force-stop 后必须重新拉起，否则 QQ 进入 stopped 状态收不到推送、CommandServer 也不会监听
            // ColorOS 上 am start -a MAIN -c LAUNCHER -p <pkg> 解析失败（unable to
            // resolve Intent，实测 2026-12-24），必须用显式组件。
            execRoot("am force-stop com.tencent.mobileqq; sleep 1; "
                    + "am start -n com.tencent.mobileqq/.activity.SplashActivity >/dev/null 2>&1");
            // 等待 QQ 进程与本地回环端口恢复（最多 15 秒）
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
            // SystemUI 重启会断开星流的 PushSessionProvider 连接；重新拉起星流，
            // 避免岛内回复会话失效（回复无法返回 QQ）。
            execRoot("am start -n com.astraflow.tool/.LauncherBlueLight >/dev/null 2>&1; true");
            autoGrantIfRoot(true);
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

    /**
     * v2.17：优先 su -M -c（全局 mount namespace；看门狗写 /data/adb、app 读 QQ/systemui 文件都在真实视图），
     * 并对子进程加 8s 超时 + destroyForcibly；v2.31：仅在 exitValue()==0 时采信输出，失败尝试下一候选 su。
     */
    private String execRoot(String cmd) {
        String[][] cands = {
                {"/system/bin/su", "-M", "-c", cmd},
                {"/system/bin/su", "-c", cmd},
                {"su", "-M", "-c", cmd},
                {"su", "-c", cmd},
        };
        for (String[] c : cands) {
            Process p = null;
            try {
                p = new ProcessBuilder(c).redirectErrorStream(true).start();
                final Process fp = p;
                final StringBuilder sb = new StringBuilder();
                Thread reader = new Thread(() -> {
                    try (BufferedReader r = new BufferedReader(new InputStreamReader(fp.getInputStream()))) {
                        String line;
                        while ((line = r.readLine()) != null) sb.append(line).append('\n');
                    } catch (Throwable ignored) {}
                });
                reader.setDaemon(true);
                reader.start();
                boolean done = p.waitFor(8, java.util.concurrent.TimeUnit.SECONDS);
                if (!done) {
                    p.destroyForcibly();
                    Log.w(TAG, "execRoot timeout, killed");
                    reader.join(300);
                    continue;
                }
                reader.join(600);
                if (p.exitValue() == 0) {
                    return sb.toString();
                }
            } catch (Throwable t) {
                // try next candidate
            } finally {
                if (p != null) {
                    closeQuietly(p.getOutputStream());
                    closeQuietly(p.getInputStream());
                    closeQuietly(p.getErrorStream());
                    try {
                        if (p.isAlive()) p.destroyForcibly();
                        else p.destroy();
                    } catch (Throwable ignored) {}
                }
            }
        }
        return null;
    }

    private static void closeQuietly(Closeable c) {
        if (c == null) return;
        try { c.close(); } catch (Throwable ignored) {}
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
        // 安全：SetupActivity 是 exported=true，本机任意第三方应用都能 startActivity 传 cmd。
        // 这些命令（send/dump/test）会借用本应用 Token 驱动 QQ 内核发消息，属越权通道。
        // release 包一律不处理，只在 debug 构建保留自测能力。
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
