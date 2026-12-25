package com.islandrelay;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 底部弹出回复面板 Activity。
 *
 * 使用本应用内置的 {@link IslandTheme#defaults(Context)} 样式直接渲染，
 * 零 Root 调用，不读取任何宿主或第三方应用的私有配置。
 */
public final class ReplyPanelActivity extends Activity {

    private static final String EXTRA_ID = "activity_id";

    private String activityId;
    private IslandTheme theme;
    private ImageView iconView;
    private TextView appNameView;
    private TextView titleView;
    private TextView bodyView;
    private EditText input;

    static void open(Context ctx, String activityId) {
        Intent i = new Intent(ctx, ReplyPanelActivity.class);
        i.putExtra(EXTRA_ID, activityId);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        try {
            ctx.startActivity(i);
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        activityId = getIntent() == null ? null : getIntent().getStringExtra(EXTRA_ID);
        if (activityId == null) { finish(); return; }

        theme = IslandTheme.defaults(this);
        IslandContent.Item it = IslandBridge.get(this).content().find(activityId);
        if (it == null) { finish(); return; }

        setupWindow();
        setContentView(buildUi(it));
        bindItem(it, false);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        String newId = intent == null ? null : intent.getStringExtra(EXTRA_ID);
        if (newId == null) { finish(); return; }
        IslandContent.Item it = IslandBridge.get(this).content().find(newId);
        if (it == null) { finish(); return; }
        boolean changed = !newId.equals(activityId);
        activityId = newId;
        bindItem(it, changed);
    }

    private void bindItem(IslandContent.Item it, boolean clearInput) {
        if (it == null) return;
        if (iconView != null) {
            try {
                iconView.setImageDrawable(getPackageManager().getApplicationIcon(it.pkg));
            } catch (Throwable ignored) {
                iconView.setImageDrawable(null);
            }
        }
        if (appNameView != null) appNameView.setText(it.appLabel);
        if (titleView != null) titleView.setText(it.title);
        if (bodyView != null) bodyView.setText(it.body);
        if (input != null) {
            input.setHint("回复 " + it.appLabel);
            if (clearInput) input.setText("");
            input.requestFocus();
        }
    }

    private void setupWindow() {
        Window w = getWindow();
        w.setBackgroundDrawableResource(android.R.color.transparent);
        w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        WindowManager.LayoutParams lp = w.getAttributes();
        lp.dimAmount = 0.45f;
        lp.gravity = Gravity.BOTTOM;
        lp.width = WindowManager.LayoutParams.MATCH_PARENT;
        lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
        w.setAttributes(lp);
        w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
    }

    private View buildUi(IslandContent.Item it) {
        final float d = getResources().getDisplayMetrics().density;

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0x66000000);
        root.setOnClickListener(v -> finish());

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        final int padH = px(20, d);
        final int padV = px(16, d);
        final int baseBottom = px(12, d);
        panel.setPadding(padH, padV, padH, baseBottom + navBarInset());
        panel.setOnApplyWindowInsetsListener((v, insets) -> {
            int bottom = extractNavBarInset(insets);
            v.setPadding(padH, padV, padH, baseBottom + Math.max(0, bottom));
            return insets;
        });
        panel.setBackground(theme.panelBackground(d));
        panel.setOnClickListener(v -> { /* 吃掉点击 */ });

        // 头部：图标 + 应用名 + 标题 + 关闭
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        ImageView icon = new ImageView(this);
        this.iconView = icon;
        int isz = px(34, d);
        head.addView(icon, new LinearLayout.LayoutParams(isz, isz));

        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(px(12, d), 0, 0, 0);

        TextView appName = new TextView(this);
        this.appNameView = appName;
        appName.setText(it.appLabel);
        appName.setTextSize(12f);
        appName.setTextColor(theme.textSecondary());
        titles.addView(appName);

        TextView title = new TextView(this);
        this.titleView = title;
        title.setText(it.title);
        title.setTextSize(15f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(theme.textPrimary());
        title.setMaxLines(1);
        title.setEllipsize(TextUtils.TruncateAt.END);
        titles.addView(title);

        head.addView(titles, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView close = new TextView(this);
        close.setText("✕");
        close.setTextSize(18f);
        close.setTextColor(theme.textSecondary());
        close.setPadding(px(12, d), px(4, d), px(4, d), px(4, d));
        close.setOnClickListener(v -> finish());
        head.addView(close);

        panel.addView(head, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 原消息正文
        TextView body = new TextView(this);
        this.bodyView = body;
        body.setText(it.body);
        body.setTextSize(14f);
        body.setTextColor(theme.textSecondary());
        body.setMaxLines(4);
        body.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = px(12, d);
        panel.addView(body, blp);

        // 输入框
        input = new EditText(this);
        input.setHint("回复 " + it.appLabel);
        input.setHintTextColor(theme.textSecondary());
        input.setTextColor(theme.textPrimary());
        input.setTextSize(15f);
        input.setBackground(theme.inputBackground(d));
        input.setPadding(px(14, d), px(12, d), px(14, d), px(12, d));
        input.setMaxLines(5);
        input.setMinLines(1);
        input.setGravity(Gravity.TOP | Gravity.START);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ilp.topMargin = px(12, d);
        panel.addView(input, ilp);

        // 按钮排
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        barLp.topMargin = px(12, d);

        TextView cancel = new TextView(this);
        cancel.setText("取消");
        cancel.setTextSize(14f);
        cancel.setTextColor(theme.textSecondary());
        cancel.setPadding(px(16, d), px(10, d), px(16, d), px(10, d));
        cancel.setOnClickListener(v -> finish());
        bar.addView(cancel);

        TextView send = new TextView(this);
        send.setText("发送");
        send.setTextSize(14f);
        send.setTypeface(Typeface.DEFAULT_BOLD);
        send.setTextColor(Color.WHITE);
        send.setPadding(px(22, d), px(10, d), px(22, d), px(10, d));
        send.setBackground(theme.accentBackground(d));
        send.setOnClickListener(v -> submit());
        bar.addView(send);

        panel.addView(bar, barLp);

        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.gravity = Gravity.BOTTOM;
        root.addView(panel, plp);

        input.requestFocus();
        return root;
    }

    private void submit() {
        if (input == null) { finish(); return; }
        String text = input.getText() == null ? "" : input.getText().toString().trim();
        if (text.isEmpty()) { finish(); return; }
        IslandBridge.get(this).content().onSubmit(activityId, text);
        finish();
    }

    private int px(int dp, float d) {
        return Math.round(dp * d);
    }

    private int navBarInset() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                return Math.max(0, getWindowManager().getCurrentWindowMetrics().getWindowInsets()
                        .getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom);
            }
            WindowInsets insets = getWindow().getDecorView().getRootWindowInsets();
            return Math.max(0, extractNavBarInset(insets));
        } catch (Throwable ignored) {
            return 0;
        }
    }

    @SuppressWarnings("deprecation")
    private int extractNavBarInset(WindowInsets insets) {
        if (insets == null) return 0;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return insets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom;
        }
        return insets.getSystemWindowInsetBottom();
    }
}
