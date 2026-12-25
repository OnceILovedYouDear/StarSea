package com.facepayisland.core;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * 触发策略过滤器（纯 Java，零 Android 依赖）。
 *
 * 规则：
 * 1. 始终排除 com.android.systemui 与锁屏/核心系统验证组件（零干扰锁屏人脸解锁）。
 * 2. PAYMENT_FIRST（默认）：命中主流支付/电商/银行包名，或 PromptInfo 文本含支付/付款/交易/免密等关键词。
 * 3. ALL_NON_SYSTEM：除系统保留包与锁屏外，所有用户应用的人脸弹窗均触发；系统钱包若命中支付关键词亦允许。
 */
public final class PolicyFilter {

    private PolicyFilter() {}

    /** 永远不触发的系统/锁屏核心包名。 */
    private static final Set<String> ALWAYS_EXCLUDED_PACKAGES = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "com.android.systemui",
                    "android",
                    "com.android.keyguard",
                    "com.oplus.keyguard",
                    "com.coloros.keyguard",
                    "com.android.settings",
                    "com.android.providers.settings"
            ))
    );

    /** 全非系统模式下排除的系统包前缀（除非明确命中支付白名单或支付关键词）。 */
    private static final String[] SYSTEM_PACKAGE_PREFIXES = {
            "com.android.",
            "com.oplus.",
            "com.coloros.",
            "com.heytap.",
            "com.nearme.",
            "com.google.android.gms",
            "com.qualcomm."
    };

    /** 支付优先模式默认白名单：主流支付、电商与银行 App。 */
    private static final Set<String> PAYMENT_PACKAGES = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    // 主流支付与电商
                    "com.tencent.mm",                  // 微信
                    "com.eg.android.AlipayGphone",     // 支付宝
                    "com.unionpay",                    // 云闪付
                    "com.taobao.taobao",               // 淘宝
                    "com.tmall.wireless",              // 天猫
                    "com.jingdong.app.mall",           // 京东
                    "com.jd.jrapp",                    // 京东金融
                    "com.xunmeng.pinduoduo",           // 拼多多
                    "com.sankuai.meituan",             // 美团
                    "com.ss.android.ugc.aweme",        // 抖音支付
                    "com.chinatelecom.bestpayclient",  // 翼支付
                    "com.finshell.wallet",             // OPPO/realme 钱包
                    "com.coloros.wallet",              // ColorOS 钱包
                    // 主流银行
                    "com.icbc",                        // 工商银行
                    "com.chinamworld.main",            // 建设银行
                    "com.android.bankabc",             // 农业银行
                    "com.chinamworld.bocmbci",         // 中国银行
                    "com.bankcomm.Bankcomm",           // 交通银行
                    "cmb.pb",                          // 招商银行
                    "com.yitong.mbank.psbc",           // 邮储银行
                    "com.pingan.paces.ccms",           // 平安口袋银行
                    "com.cib.cibmb",                   // 兴业银行
                    "com.ecitic.bank.mobile",          // 中信银行
                    "cn.com.cmbc.newmbank",            // 民生银行
                    "com.cebbank.mobile.cemb",         // 光大银行
                    "cn.com.spdb.mobilebank.per",      // 浦发银行
                    "com.hxb.mobile.client",           // 华夏银行
                    "com.cgbchina.xpt",                // 广发银行
                    "com.mybank.android.phone",        // 网商银行
                    "com.webank.wemoney"               // 微众银行
            ))
    );

    /** PromptInfo 文本中的支付强语义关键词（小写比对）。 */
    private static final String[] PAYMENT_KEYWORDS_LOWER = {
            "支付",
            "付款",
            "交易",
            "免密",
            "转账",
            "收银",
            "刷脸付",
            "面容付"
    };

    public static final class Decision {
        public final boolean allowed;
        public final String reason;

        public Decision(boolean allowed, String reason) {
            this.allowed = allowed;
            this.reason = reason;
        }

        @Override
        public String toString() {
            return "Decision{allowed=" + allowed + ", reason='" + reason + "'}";
        }
    }

    public static Decision evaluate(String opPackageName,
                                    String title,
                                    String subtitle,
                                    String description,
                                    FacePayConfig.TriggerMode mode) {
        if (opPackageName == null || opPackageName.trim().isEmpty()) {
            return new Decision(false, "empty_package");
        }
        String pkg = opPackageName.trim();
        if (isAlwaysExcluded(pkg)) {
            return new Decision(false, "excluded_system_or_keyguard");
        }

        boolean pkgHit = PAYMENT_PACKAGES.contains(pkg);
        boolean keywordHit = matchesPaymentKeyword(title)
                || matchesPaymentKeyword(subtitle)
                || matchesPaymentKeyword(description);

        FacePayConfig.TriggerMode effectiveMode =
                mode == null ? FacePayConfig.TriggerMode.PAYMENT_FIRST : mode;

        if (effectiveMode == FacePayConfig.TriggerMode.PAYMENT_FIRST) {
            if (pkgHit) {
                return new Decision(true, "payment_package");
            }
            if (keywordHit) {
                return new Decision(true, "payment_keyword");
            }
            return new Decision(false, "non_payment_filtered");
        }

        // ALL_NON_SYSTEM 模式
        if (pkgHit || keywordHit) {
            return new Decision(true, pkgHit ? "payment_package" : "payment_keyword");
        }
        if (isSystemPrefix(pkg)) {
            return new Decision(false, "system_package_filtered");
        }
        return new Decision(true, "non_system_app");
    }

    public static boolean isAlwaysExcluded(String pkg) {
        if (pkg == null) return true;
        if (ALWAYS_EXCLUDED_PACKAGES.contains(pkg)) return true;
        String lower = pkg.toLowerCase(Locale.ROOT);
        return lower.contains("keyguard") || lower.contains("lockscreen");
    }

    public static boolean isPaymentPackage(String pkg) {
        return pkg != null && PAYMENT_PACKAGES.contains(pkg);
    }

    public static boolean matchesPaymentKeyword(String text) {
        if (text == null || text.isEmpty()) return false;
        String lower = text.toLowerCase(Locale.ROOT);
        for (String kw : PAYMENT_KEYWORDS_LOWER) {
            if (lower.contains(kw)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSystemPrefix(String pkg) {
        for (String prefix : SYSTEM_PACKAGE_PREFIXES) {
            if (pkg.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }
}
