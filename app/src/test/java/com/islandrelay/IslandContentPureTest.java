package com.islandrelay;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * v2.17：IslandContent 的纯静态截断工具单测（不构造实例、不触发 Android Handler/Looper）。
 */
public class IslandContentPureTest {

    @Test
    public void clip_handlesNullShortExactAndOverflow() {
        assertEquals("", IslandContent.clip(null, 8));
        assertEquals("abc", IslandContent.clip("abc", 8));
        assertEquals("12345678", IslandContent.clip("12345678", 8));
        String over = IslandContent.clip("123456789", 8);
        assertEquals(8, over.length());
        assertTrue(over.endsWith("…"));
        assertEquals("1234567…", over);
    }

    @Test
    public void shorten_respectsLimitAndEllipsis() {
        assertEquals("", IslandContent.shorten(null, 5));
        assertEquals("hello", IslandContent.shorten("hello", 5));
        assertEquals("hell…", IslandContent.shorten("hello!", 5));
    }

    @Test
    public void shorten_doesNotSplitSurrogatePair() {
        // 4 个 ASCII + 1 个 emoji（2 个 UTF-16 code unit）+ "tail"；上限 5 时 end=4，不能把 emoji 的高位留下。
        String s = "abcd\uD83D\uDE00tail";
        String r = IslandContent.shorten(s, 5);
        assertEquals("abcd…", r);
        for (int i = 0; i < r.length(); i++) {
            char c = r.charAt(i);
            assertTrue("lone surrogate at " + i, !Character.isHighSurrogate(c) || (i + 1 < r.length() && Character.isLowSurrogate(r.charAt(i + 1))));
        }
    }
}
