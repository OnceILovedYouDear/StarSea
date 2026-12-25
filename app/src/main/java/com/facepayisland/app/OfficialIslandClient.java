package com.facepayisland.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.SystemClock;
import android.util.Log;

import com.astraisland.sdk.BuiltinSymbol;
import com.astraisland.sdk.Capsule;
import com.astraisland.sdk.CapsuleTrailing;
import com.astraisland.sdk.DismissPolicy;
import com.astraisland.sdk.IslandActivity;
import com.astraisland.sdk.IslandClient;
import com.astraisland.sdk.IslandImage;
import com.astraisland.sdk.IslandResult;
import com.astraisland.sdk.LockScreenVisibility;
import com.astraisland.sdk.Outro;
import com.astraisland.sdk.Priority;
import com.astraisland.sdk.StatusCard;
import com.astraisland.sdk.StatusValue;
import com.facepayisland.core.AuthConstants;
import com.islandrelay.BuildConfig;
import com.islandrelay.IslandBridge;

import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * 星河岛官方公开 SDK 0.1.3 人脸支付投岛客户端（运行于 com.islandrelay 主进程）。
 *
 * 合并架构要点：
 * 1. 直接复用 {@link IslandBridge} 持有的全应用唯一 {@link IslandClient} 单例，
 *    避免同进程双连接竞争；QQ 通知卡片与人脸支付卡片（facepay_auth）完全隔离互不干扰；
 * 2. 严格遵守 SDK 0.1.3 约束：仅 BuiltinSymbol 可设 leadingTint，glyph 绝不设 tint；
 * 3. 支持 6 秒实测推岛与精确中文结果回显。
 */
public final class OfficialIslandClient {

    private static final String TAG = BuildConfig.DEBUG ? "OfficialIslandSdk" : "System";
    private static final long CONNECT_WAIT_TIMEOUT_MS = 600L;
    private static final long HELP_MIN_INTERVAL_MS = 260L;
    private static final long DEMO_HOLD_MS = 6000L;

    public static final class DispatchOutcome {
        public final boolean accepted;
        public final String stateName;
        public final String resultName;
        public final String detail;

        public DispatchOutcome(boolean accepted, String stateName, String resultName) {
            this(accepted, stateName, resultName, null);
        }

        public DispatchOutcome(boolean accepted, String stateName, String resultName, String detail) {
            this.accepted = accepted;
            this.stateName = stateName;
            this.resultName = resultName;
            this.detail = detail;
        }
    }

    public interface DemoCallback {
        void onStarted(DispatchOutcome startOutcome);
        void onFinished(DispatchOutcome endOutcome);
    }

    private static volatile OfficialIslandClient sInstance;

    private final Context appContext;
    private final Object lock = new Object();
    private final CopyOnWriteArrayList<Runnable> stateListeners = new CopyOnWriteArrayList<>();
    private final ExecutorService demoExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "island-sdk-demo");
        t.setDaemon(true);
        return t;
    });

    private volatile boolean attachedToBridge = false;
    private volatile IslandClient.State currentState = IslandClient.State.WAITING;
    private volatile CountDownLatch readyLatch = new CountDownLatch(1);
    private volatile Bitmap cachedPayShieldGlyphBitmap;
    private long activeSessionId = -1L;
    private long lastHelpUpdateAtMs = 0L;

    /**
     * 复用 IslandBridge 进程级共享 IPC 锁，串行化同一 IslandClient 实例的全部 Binder IPC，
     * 避免 IslandBridge 后台线程、demoExecutor 与 SystemUI Binder 线程并发造成乱序。
     * 锁序约定：始终先 ipcLock() 后 lock，且 waitBrieflyIfWaiting 绝不在 ipcLock() 内执行。
     */
    private Object ipcLock() {
        return IslandBridge.get(appContext).clientIpcLock();
    }

    private OfficialIslandClient(Context context) {
        this.appContext = context.getApplicationContext() != null
                ? context.getApplicationContext()
                : context;
    }

    public static OfficialIslandClient get(Context context) {
        OfficialIslandClient inst = sInstance;
        if (inst != null) return inst;
        synchronized (OfficialIslandClient.class) {
            if (sInstance == null) {
                sInstance = new OfficialIslandClient(context);
            }
            return sInstance;
        }
    }

    public void addStateListener(Runnable listener) {
        if (listener != null) {
            stateListeners.addIfAbsent(listener);
        }
    }

    public void removeStateListener(Runnable listener) {
        if (listener != null) {
            stateListeners.remove(listener);
        }
    }

    public IslandClient.State getState() {
        ensureBridgeAttached();
        return currentState;
    }

    public boolean isHostInstalled() {
        try {
            ensureBridgeAttached();
            return IslandBridge.get(appContext).isHostInstalled();
        } catch (Throwable ignored) {
            return false;
        }
    }

    public DispatchOutcome ping() {
        try {
            ensureBridgeAttached();
            waitBrieflyIfWaiting(240L);
            IslandClient.State st = currentState;
            return new DispatchOutcome(st == IslandClient.State.READY, st.name(), "PING");
        } catch (Throwable t) {
            Log.w(TAG, "ping err: " + t.getMessage());
            return new DispatchOutcome(false, "ERROR", "ERROR", t.getMessage());
        }
    }

    static Capsule buildCapsule(IslandImage leading,
                                boolean isSymbol,
                                String label,
                                boolean breathing,
                                CapsuleTrailing trailing,
                                int tintColor) {
        Capsule.Builder capBuilder = new Capsule.Builder(leading)
                .setLabel(label)
                .setBreathing(breathing)
                .setTrailing(trailing);
        if (isSymbol) {
            capBuilder.setLeadingTint(tintColor);
        }
        return capBuilder.build();
    }

    static IslandActivity buildDetectingActivity(IslandImage iconOrNull,
                                                 String subtitle,
                                                 long timeoutMs) {
        long safeTimeout = clampTimeout(timeoutMs);
        String safeSub = sanitizeShort(subtitle, "正在进行面容识别", 48);
        boolean isSymbol = (iconOrNull == null);
        IslandImage leading = isSymbol ? IslandImage.symbol(BuiltinSymbol.INFO) : iconOrNull;

        Capsule capsule = buildCapsule(
                leading, isSymbol, "面容验证", true,
                CapsuleTrailing.busy(AuthConstants.COLOR_DETECT_CYAN),
                AuthConstants.COLOR_DETECT_CYAN);

        StatusCard card = new StatusCard.Builder("面容验证")
                .setSubtitle(safeSub)
                .setImage(leading)
                .setValue(StatusValue.text("识别中"))
                .build();

        return new IslandActivity.Builder(
                AuthConstants.ISLAND_ACTIVITY_ID, capsule, card)
                .setPriority(Priority.HIGH)
                .setAlertOnStart(true)
                .setAlertOnUpdate(false)
                .setLockScreenVisibility(LockScreenVisibility.HIDDEN)
                .setAccentColor(AuthConstants.COLOR_DETECT_CYAN)
                .setDismissPolicy(DismissPolicy.afterMillis(safeTimeout))
                .setLandscapeText("面容验证")
                .setContentDescription("面容支付验证中")
                .build();
    }

    static IslandActivity buildHelpActivity(IslandImage iconOrNull, String helpText) {
        String safeHelp = sanitizeShort(helpText, "请正对屏幕", 48);
        boolean isSymbol = (iconOrNull == null);
        IslandImage leading = isSymbol ? IslandImage.symbol(BuiltinSymbol.INFO) : iconOrNull;

        Capsule capsule = buildCapsule(
                leading, isSymbol, "面容验证", true,
                CapsuleTrailing.busy(AuthConstants.COLOR_DETECT_CYAN),
                AuthConstants.COLOR_DETECT_CYAN);

        StatusCard card = new StatusCard.Builder("面容验证")
                .setSubtitle(safeHelp)
                .setImage(leading)
                .setValue(StatusValue.text("识别中"))
                .build();

        return new IslandActivity.Builder(
                AuthConstants.ISLAND_ACTIVITY_ID, capsule, card)
                .setPriority(Priority.HIGH)
                .setAlertOnStart(false)
                .setAlertOnUpdate(false)
                .setLockScreenVisibility(LockScreenVisibility.HIDDEN)
                .setAccentColor(AuthConstants.COLOR_DETECT_CYAN)
                .setDismissPolicy(DismissPolicy.afterMillis(AuthConstants.DETECTING_TIMEOUT_MS))
                .setLandscapeText("面容验证")
                .setContentDescription("面容支付提示：" + safeHelp)
                .build();
    }

    static IslandActivity buildFailRetryActivity(IslandImage iconOrNull, String msg) {
        String safeSub = sanitizeShort(msg, "请正对屏幕重试", 48);
        boolean isSymbol = (iconOrNull == null);
        IslandImage leading = isSymbol ? IslandImage.symbol(BuiltinSymbol.CLOSE) : iconOrNull;

        Capsule capsule = buildCapsule(
                leading, isSymbol, "面容未匹配", false,
                CapsuleTrailing.text("请重试", AuthConstants.COLOR_FAIL_PINK),
                AuthConstants.COLOR_FAIL_PINK);

        StatusCard card = new StatusCard.Builder("面容未匹配")
                .setSubtitle(safeSub)
                .setImage(leading)
                .setValue(StatusValue.text("请重试"))
                .build();

        return new IslandActivity.Builder(
                AuthConstants.ISLAND_ACTIVITY_ID, capsule, card)
                .setPriority(Priority.HIGH)
                .setAlertOnStart(false)
                .setAlertOnUpdate(false)
                .setLockScreenVisibility(LockScreenVisibility.HIDDEN)
                .setAccentColor(AuthConstants.COLOR_FAIL_PINK)
                .setDismissPolicy(DismissPolicy.afterMillis(AuthConstants.DETECTING_TIMEOUT_MS))
                .setLandscapeText("请重试")
                .setContentDescription("面容支付未匹配，请重试")
                .build();
    }

    public DispatchOutcome startOrResume(long sessionId, String subtitle, long timeoutMs) {
        try {
            ensureBridgeAttached();
            if (!waitBrieflyIfWaiting(CONNECT_WAIT_TIMEOUT_MS)) {
                return new DispatchOutcome(false, currentState.name(), "NOT_READY",
                        "星河岛未就绪（当前状态：" + currentState.name() + "）");
            }
            synchronized (ipcLock()) {
                IslandClient c = sharedClient();
                if (c == null || !c.isReady()) {
                    return new DispatchOutcome(false, currentState.name(), "NOT_CONNECTED",
                            "尚未连接到星河岛服务");
                }

                IslandImage glyph = createPayShieldGlyphImageSafe();
                IslandActivity activity = buildDetectingActivity(glyph, subtitle, timeoutMs);
                IslandResult result = c.start(activity);
                boolean ok = isAccepted(result);
                synchronized (lock) {
                    if (ok) {
                        activeSessionId = sessionId;
                        lastHelpUpdateAtMs = 0L;
                    }
                }
                String rName = result == null ? "NULL" : result.name();
                return new DispatchOutcome(ok, currentState.name(), rName, explainResult(result));
            }
        } catch (Throwable t) {
            Log.w(TAG, "startOrResume err: " + t.getMessage());
            return new DispatchOutcome(false, currentState.name(), "EXCEPTION", t.getMessage());
        }
    }

    public DispatchOutcome updateHelp(long sessionId, String helpText) {
        try {
            synchronized (ipcLock()) {
                synchronized (lock) {
                    if (activeSessionId != sessionId) {
                        return new DispatchOutcome(false, currentState.name(), "STALE");
                    }
                    long now = SystemClock.uptimeMillis();
                    if (now - lastHelpUpdateAtMs < HELP_MIN_INTERVAL_MS) {
                        return new DispatchOutcome(true, currentState.name(), "THROTTLED");
                    }
                    lastHelpUpdateAtMs = now;
                }

                IslandClient c = sharedClient();
                if (c == null || !c.isReady()) {
                    return new DispatchOutcome(false, currentState.name(), "NOT_CONNECTED");
                }

                IslandActivity activity = buildHelpActivity(createPayShieldGlyphImageSafe(), helpText);
                IslandResult result = c.update(activity);
                return new DispatchOutcome(isAccepted(result), currentState.name(),
                        result == null ? "NULL" : result.name(), explainResult(result));
            }
        } catch (Throwable t) {
            Log.w(TAG, "updateHelp err: " + t.getMessage());
            return new DispatchOutcome(false, currentState.name(), "EXCEPTION", t.getMessage());
        }
    }

    public DispatchOutcome showFailRetry(long sessionId, String msg) {
        try {
            synchronized (ipcLock()) {
                synchronized (lock) {
                    if (activeSessionId != sessionId) {
                        return new DispatchOutcome(false, currentState.name(), "STALE");
                    }
                }
                IslandClient c = sharedClient();
                if (c == null || !c.isReady()) {
                    return new DispatchOutcome(false, currentState.name(), "NOT_CONNECTED");
                }

                IslandActivity activity = buildFailRetryActivity(createPayShieldGlyphImageSafe(), msg);
                IslandResult result = c.update(activity);
                return new DispatchOutcome(isAccepted(result), currentState.name(),
                        result == null ? "NULL" : result.name(), explainResult(result));
            }
        } catch (Throwable t) {
            Log.w(TAG, "showFailRetry err: " + t.getMessage());
            return new DispatchOutcome(false, currentState.name(), "EXCEPTION", t.getMessage());
        }
    }

    public DispatchOutcome endSuccess(long sessionId) {
        return endInternal(sessionId, new Outro(true, "验证通过"));
    }

    public DispatchOutcome endFailDismiss(long sessionId) {
        return endInternal(sessionId, new Outro(false, "验证未通过"));
    }

    public DispatchOutcome endSilent(long sessionId) {
        return endInternal(sessionId, null);
    }

    public void runDemoFromUi(DemoCallback callback) {
        demoExecutor.execute(() -> {
            long demoSid = nextDemoSessionId(SystemClock.uptimeMillis());
            DispatchOutcome startOut = startOrResume(demoSid, "官方 SDK 0.1.3 测试卡片", 9000L);
            if (callback != null) {
                try {
                    callback.onStarted(startOut);
                } catch (Throwable ignored) {
                }
            }
            DispatchOutcome endOut = startOut;
            if (startOut.accepted) {
                try {
                    Thread.sleep(DEMO_HOLD_MS);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
                endOut = endSuccess(demoSid);
            }
            if (callback != null) {
                try {
                    callback.onFinished(endOut);
                } catch (Throwable ignored) {
                }
            }
        });
    }

    /** 生成演示测试专用负数会话 ID，永不与 -1L（无活跃会话/强制清理哨兵）碰撞。 */
    static long nextDemoSessionId(long uptimeMs) {
        return -Math.max(2L, Math.abs(uptimeMs));
    }

    /**
     * 判断本次结束/更新请求是否属于过期会话（纯静态可测）：
     * - 无论真实会话（>=0）还是测试会话（<=-2），只要当前存在其他活跃会话且 ID 不匹配均判 STALE，
     *   彻底防止 6 秒测试卡片延迟到期误杀期间发起的真实刷脸支付卡片；
     * - 仅当 sessionId == -1L（显式无会话强制清理，如锁屏/热重载）时允许跳过匹配直接清理。
     */
    static boolean isStaleSession(long activeSessionId, long sessionId) {
        return activeSessionId != -1L && sessionId != -1L && activeSessionId != sessionId;
    }

    private DispatchOutcome endInternal(long sessionId, Outro outro) {
        try {
            synchronized (ipcLock()) {
                synchronized (lock) {
                    if (isStaleSession(activeSessionId, sessionId)) {
                        return new DispatchOutcome(false, currentState.name(), "STALE");
                    }
                    activeSessionId = -1L;
                }
                IslandClient c = sharedClient();
                if (c == null || !c.isReady()) {
                    return new DispatchOutcome(false, currentState.name(), "NOT_CONNECTED");
                }
                IslandResult result = c.end(AuthConstants.ISLAND_ACTIVITY_ID, outro);
                return new DispatchOutcome(isAccepted(result), currentState.name(),
                        result == null ? "NULL" : result.name(), explainResult(result));
            }
        } catch (Throwable t) {
            Log.w(TAG, "endInternal err: " + t.getMessage());
            return new DispatchOutcome(false, currentState.name(), "EXCEPTION", t.getMessage());
        }
    }

    private IslandClient sharedClient() {
        ensureBridgeAttached();
        return IslandBridge.get(appContext).client();
    }

    private void ensureBridgeAttached() {
        IslandBridge bridge = IslandBridge.get(appContext);
        if (!attachedToBridge) {
            synchronized (lock) {
                if (!attachedToBridge) {
                    attachedToBridge = true;
                    readyLatch = new CountDownLatch(1);
                    bridge.addStateListener(() -> {
                        IslandClient.State live = bridge.state();
                        IslandClient.State next = live == null ? IslandClient.State.WAITING : live;
                        synchronized (lock) {
                            currentState = next;
                            if (next == IslandClient.State.WAITING) {
                                // 宿主重启重连回到 WAITING 时必须重建 Latch，避免 waitBrieflyIfWaiting 0ms 穿透
                                readyLatch = new CountDownLatch(1);
                                activeSessionId = -1L;
                            } else {
                                readyLatch.countDown();
                                if (next != IslandClient.State.READY) {
                                    activeSessionId = -1L;
                                }
                            }
                        }
                        notifyListeners();
                    });
                    bridge.addEndedListener((activityId, reason) -> {
                        if (AuthConstants.ISLAND_ACTIVITY_ID.equals(activityId)) {
                            synchronized (lock) {
                                activeSessionId = -1L;
                            }
                        }
                    });
                    bridge.addReadyMineListener(mine -> {
                        // 按官方 SDK 0.1.3 规范：重连 READY 后核对 listMine()，若无活跃会话但宿主残留旧卡片则安静清理
                        if (mine == null || !mine.contains(AuthConstants.ISLAND_ACTIVITY_ID)) return;
                        synchronized (ipcLock()) {
                            boolean orphan;
                            synchronized (lock) {
                                orphan = (activeSessionId == -1L);
                            }
                            if (orphan) {
                                try {
                                    IslandClient c = bridge.client();
                                    if (c != null && c.isReady()) {
                                        c.end(AuthConstants.ISLAND_ACTIVITY_ID, null);
                                    }
                                } catch (Throwable ignored) {
                                }
                            }
                        }
                    });
                }
            }
        }
        bridge.ensureConnected();
        IslandClient.State live = bridge.state();
        IslandClient.State next = live == null ? IslandClient.State.WAITING : live;
        synchronized (lock) {
            currentState = next;
            if (next == IslandClient.State.WAITING) {
                if (readyLatch.getCount() == 0L) {
                    readyLatch = new CountDownLatch(1);
                }
            } else {
                readyLatch.countDown();
            }
        }
    }

    private boolean waitBrieflyIfWaiting(long maxWaitMs) {
        CountDownLatch latch;
        synchronized (lock) {
            IslandClient.State st = currentState;
            if (st == IslandClient.State.READY) return true;
            if (st == IslandClient.State.NOT_INSTALLED || st == IslandClient.State.REJECTED) {
                return false;
            }
            latch = readyLatch;
        }
        try {
            latch.await(maxWaitMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        return currentState == IslandClient.State.READY;
    }

    private void notifyListeners() {
        for (Runnable r : stateListeners) {
            try {
                r.run();
            } catch (Throwable ignored) {
            }
        }
    }

    private static boolean isAccepted(IslandResult result) {
        return result != null && result.getAccepted();
    }

    static String explainResult(IslandResult result) {
        if (result == null) return "未收到星河岛响应";
        switch (result) {
            case OK:
                return "星河岛已受理（OK）";
            case IMAGE_REJECTED:
                return "星河岛已受理，但图标被忽略（IMAGE_REJECTED）";
            case SOURCE_DISABLED:
                return "已被星流关闭：请到星流「外部应用接入」页开启 Astralshore";
            case NO_PERMISSION:
                return "缺少 PUBLISH_ACTIVITY 权限，请重装应用";
            case QUOTA_EXCEEDED:
                return "本应用星河岛名额已满（最多 3 条）";
            case RATE_LIMITED:
                return "提交过于频繁（每秒上限 10 次）";
            case BUSY:
                return "星河岛正忙，请稍后重试";
            case INVALID:
                return "卡片参数无效或连接未就绪";
            case NOT_CONNECTED:
                return "星河岛未连接（请确认星流与星河岛已启用）";
            default:
                return result.name();
        }
    }

    private static long clampTimeout(long ms) {
        if (ms < 2000L) return 2000L;
        if (ms > 30000L) return 30000L;
        return ms;
    }

    static String sanitizeShort(String raw, String fallback, int maxChars) {
        if (raw == null) return fallback;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return fallback;
        if (maxChars <= 0) return fallback;
        if (trimmed.length() <= maxChars) return trimmed;
        int end = maxChars;
        if (end > 0 && Character.isHighSurrogate(trimmed.charAt(end - 1))) {
            end--;
        }
        String clipped = trimmed.substring(0, Math.max(0, end)).trim();
        return clipped.isEmpty() ? fallback : clipped;
    }

    /**
     * 原创纯白单色「星海支付盾牌」64×64 glyph（圆角安全盾牌 + 中央四芒星棱镜星核）。
     * 严格遵守星河岛官方设计边界，不冒充系统内置人脸/解锁符号，且与 Astralshore 品牌视觉统一。
     */
    private IslandImage createPayShieldGlyphImageSafe() {
        try {
            Bitmap bmp = getOrCreatePayShieldGlyph();
            return bmp != null ? IslandImage.glyph(bmp) : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private Bitmap getOrCreatePayShieldGlyph() {
        Bitmap bmp = cachedPayShieldGlyphBitmap;
        if (bmp != null && !bmp.isRecycled()) {
            return bmp;
        }
        synchronized (lock) {
            if (cachedPayShieldGlyphBitmap != null && !cachedPayShieldGlyphBitmap.isRecycled()) {
                return cachedPayShieldGlyphBitmap;
            }
            int size = 64;
            Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(out);

            Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
            stroke.setColor(Color.WHITE);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeWidth(4.4f);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            stroke.setStrokeJoin(Paint.Join.ROUND);

            // 圆角安全支付盾牌轮廓
            Path shield = new Path();
            shield.moveTo(32f, 8f);
            shield.cubicTo(40f, 11.5f, 47f, 13.5f, 51f, 14.5f);
            shield.lineTo(51f, 30.5f);
            shield.cubicTo(51f, 43.5f, 42.5f, 51.5f, 32f, 56f);
            shield.cubicTo(21.5f, 51.5f, 13f, 43.5f, 13f, 30.5f);
            shield.lineTo(13f, 14.5f);
            shield.cubicTo(17f, 13.5f, 24f, 11.5f, 32f, 8f);
            shield.close();
            canvas.drawPath(shield, stroke);

            // 中央实心四芒星棱镜星核（Astralshore 品牌徽记）
            Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
            fill.setColor(Color.WHITE);
            fill.setStyle(Paint.Style.FILL);
            float cx = 32f;
            float cy = 31.5f;
            float r = 11.5f;
            float q = 2.4f;
            Path star = new Path();
            star.moveTo(cx, cy - r);
            star.quadTo(cx + q, cy - q, cx + r, cy);
            star.quadTo(cx + q, cy + q, cx, cy + r);
            star.quadTo(cx - q, cy + q, cx - r, cy);
            star.quadTo(cx - q, cy - q, cx, cy - r);
            star.close();
            canvas.drawPath(star, fill);

            cachedPayShieldGlyphBitmap = out;
            return out;
        }
    }
}
