package com.facepayisland.core;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 触发源 B（前摄原生刷脸支付）精准 Activity 白名单（纯 Java，零 Android 依赖）。
 *
 * 严格要求「包名 + Activity 类名（末尾简单类名）」双匹配，
 * 避免支付宝扫一扫、微信视频通话/自拍/扫一扫等普通相机场景产生任何误报。
 */
public final class NativeFacePayWhitelist {

    private NativeFacePayWhitelist() {}

    private static final Map<String, List<String>> PACKAGE_ACTIVITIES;

    static {
        Map<String, List<String>> map = new HashMap<>();
        // 支付宝原生刷脸支付 / Zoloz / Toyger / Garfield
        map.put("com.eg.android.AlipayGphone", Collections.unmodifiableList(Arrays.asList(
                "FaceXActivity",
                "ToygerActivity",
                "GarfieldActivity",
                "FaceAuthActivity"
        )));
        // 微信原生刷脸支付 / FaceFlash
        map.put("com.tencent.mm", Collections.unmodifiableList(Arrays.asList(
                "WalletFaceIdAuthUI",
                "FaceFlashUI",
                "FaceDetectUI"
        )));
        // 云闪付刷脸核身页
        map.put("com.unionpay", Collections.unmodifiableList(Collections.singletonList(
                "UPActivityFaceMiddlePage"
        )));
        PACKAGE_ACTIVITIES = Collections.unmodifiableMap(map);
    }

    /** 校验给定包名与 Activity 类名是否命中原生刷脸支付白名单。 */
    public static boolean isWhitelisted(String packageName, String className) {
        if (packageName == null || className == null) return false;
        String pkg = packageName.trim();
        String cls = className.trim();
        if (pkg.isEmpty() || cls.isEmpty()) return false;
        if (PolicyFilter.isAlwaysExcluded(pkg)) return false;

        List<String> allowedSimpleNames = PACKAGE_ACTIVITIES.get(pkg);
        if (allowedSimpleNames == null || allowedSimpleNames.isEmpty()) {
            return false;
        }
        String simple = extractSimpleClassName(cls);
        for (String target : allowedSimpleNames) {
            if (target.equals(simple)) {
                return true;
            }
        }
        return false;
    }

    /** 是否为受关注的原生刷脸支付包名（用于快速初筛 onCameraOpened）。 */
    public static boolean isMonitoredPackage(String packageName) {
        return packageName != null && PACKAGE_ACTIVITIES.containsKey(packageName.trim());
    }

    private static String extractSimpleClassName(String className) {
        int slash = className.lastIndexOf('/');
        String s = slash >= 0 ? className.substring(slash + 1) : className;
        int dot = s.lastIndexOf('.');
        String name = dot >= 0 ? s.substring(dot + 1) : s;
        int dollar = name.lastIndexOf('$');
        return dollar >= 0 ? name.substring(dollar + 1) : name;
    }
}
