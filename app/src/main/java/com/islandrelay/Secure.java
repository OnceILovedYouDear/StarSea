package com.islandrelay;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * 公共安全工具。
 */
public final class Secure {

    private Secure() {}

    /**
     * 恒定时间字符串比较，直接使用 JDK 标准实现 MessageDigest.isEqual，
     * 避免多份自实现与长度分支时序差异。
     */
    public static boolean equals(String a, String b) {
        if (a == null || b == null) return false;
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8),
                b.getBytes(StandardCharsets.UTF_8));
    }
}
