package com.islandrelay;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.util.Log;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/**
 * 从星流（AstraFlow）读取视觉参数，让我们的回复面板跟着星流的风格走。
 *
 * 读两处（按当前 Android userId 动态拼路径）：
 *   island_app.xml → feature_status_style（岛几何：圆角 / 挖孔 / 厚度）
 *   astraflow_ui.xml → 主题相关键
 *
 * 需要 root 才能跨应用读；没有 root 时全部回落默认值，功能不降级。
 * 只读，不写、不注入星流进程。
 */
public final class IslandTheme {

    private static final String TAG = com.islandrelay.BuildConfig.DEBUG ? "IslandRelay" : "System";
    private static final long READ_TIMEOUT_MS = 2000L;

    /** 星流岛默认强调色（与 AstraIsland 深色卡匹配）。 */
    private static final int DEFAULT_ACCENT = 0xFF0A84FF;

    static String hostPrefsDir() {
        return hostPrefsDir(ChannelAuth.currentUserId());
    }

    static String hostPrefsDir(int userId) {
        return String.join("/", "", "data", "user", String.valueOf(Math.max(0, userId)),
                "com.astraflow.tool", "shared_prefs", "");
    }

    public final IslandGeometry geometry;
    public final int accentColor;
    /** 星流背景是否深色（决定我们面板用深底还是浅底）。 */
    public final boolean dark;
    /** 原始风格串，调试用。 */
    public final String rawStyle;

    private IslandTheme(IslandGeometry g, int accent, boolean dark, String raw) {
        this.geometry = g;
        this.accentColor = accent;
        this.dark = dark;
        this.rawStyle = raw;
    }

    /** 无 root / 读失败时的默认主题。 */
    public static IslandTheme defaults(Context ctx) {
        int w = ctx.getResources().getDisplayMetrics().widthPixels;
        int h = ctx.getResources().getDisplayMetrics().heightPixels;
        return new IslandTheme(IslandGeometry.defaults(w, h), DEFAULT_ACCENT, true, null);
    }

    public static IslandTheme load(Context ctx) {
        int w = ctx.getResources().getDisplayMetrics().widthPixels;
        int h = ctx.getResources().getDisplayMetrics().heightPixels;
        try {
            String style = readPrefKey("island_app.xml", "feature_status_style");
            if (style == null) return defaults(ctx);
            IslandGeometry g = IslandGeometry.parse(style, w, h);
            return new IslandTheme(g, DEFAULT_ACCENT, true, style);
        } catch (Throwable t) {
            Log.w(TAG, "theme load fail", t);
            return defaults(ctx);
        }
    }

    /** 用 /system/bin/su -M 读单个 pref 值（2s 超时 + destroyForcibly）。读不到返回 null。 */
    private static String readPrefKey(String file, String key) {
        Process p = null;
        try {
            p = new ProcessBuilder("/system/bin/su", "-M", "-c", "cat " + hostPrefsDir() + file)
                    .start();
            final Process fp = p;
            final StringBuilder sb = new StringBuilder();
            Thread reader = new Thread(() -> {
                try (BufferedReader r = new BufferedReader(
                        new InputStreamReader(fp.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = r.readLine()) != null) sb.append(line).append('\n');
                } catch (Throwable ignored) {}
            });
            reader.setDaemon(true);
            reader.start();

            Thread errDrainer = new Thread(() -> {
                try (InputStream err = fp.getErrorStream()) {
                    byte[] buf = new byte[256];
                    while (err.read(buf) != -1) { /* drain stderr */ }
                } catch (Throwable ignored) {}
            });
            errDrainer.setDaemon(true);
            errDrainer.start();

            if (!p.waitFor(READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                p.destroyForcibly();
                Log.w(TAG, "readPrefKey timeout: " + file + "/" + key);
                return null;
            }
            reader.join(300);
            errDrainer.join(200);
            String xml = sb.toString();
            if (xml.isEmpty()) return null;
            return parseXmlString(xml, key);
        } catch (Throwable t) {
            Log.w(TAG, "readPrefKey " + file + "/" + key + " fail", t);
            return null;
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

    private static void closeQuietly(Closeable c) {
        if (c == null) return;
        try { c.close(); } catch (Throwable ignored) {}
    }

    /** 从 Android SharedPreferences XML 中提取指定 string 键值（纯静态方法，便于单测）。 */
    static String parseXmlString(String xml, String key) {
        if (xml == null || xml.isEmpty() || key == null || key.isEmpty()) return null;
        String open = "<string name=\"" + key + "\">";
        int i = xml.indexOf(open);
        if (i < 0) return null;
        int s = i + open.length();
        int e = xml.indexOf("</string>", s);
        if (e < 0) return null;
        // &amp; 必须最后解码，避免 &amp;lt; 被误二次解码为 <
        return xml.substring(s, e)
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&apos;", "'")
                .replace("&amp;", "&");
    }

    // ───────────────────── 绘制用 ─────────────────────

    /** 面板圆角像素，跟星流岛一致。 */
    public int radiusPx(float density) {
        return Math.round(geometry.radiusDp * density);
    }

    /** 面板背景：与星流呼应的深/浅渐变，顶部圆角对齐岛的 radius。 */
    public Drawable panelBackground(float density) {
        int r = radiusPx(density);
        int top = dark ? 0xF2161A20 : 0xF7FFFFFF;
        int bottom = dark ? 0xF20B0E12 : 0xFFFFFFFF;
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{top, bottom});
        g.setCornerRadii(new float[]{r, r, r, r, 0f, 0f, 0f, 0f});
        return g;
    }

    /** 主按钮底：星流强调色。 */
    public Drawable accentBackground(float density) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(accentColor);
        g.setCornerRadius(radiusPx(density) * 0.75f);
        return g;
    }

    /** 输入框底：低调内嵌。 */
    public Drawable inputBackground(float density) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(dark ? 0x14FFFFFF : 0x0D000000);
        g.setCornerRadius(radiusPx(density) * 0.6f);
        return g;
    }

    public int textPrimary() {
        return dark ? Color.WHITE : 0xFF101216;
    }

    public int textSecondary() {
        return dark ? 0x99FFFFFF : 0x8A000000;
    }

    /** 顶部细线，分隔岛与面板。 */
    public Drawable hairline() {
        return new ColorDrawable(dark ? 0x22FFFFFF : 0x11000000);
    }
}
