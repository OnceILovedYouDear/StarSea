package com.islandrelay;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * EnvSpoof 纯 JVM 单元测试：验证属性判定、路径规范化与绕过拦截、maps 行过滤，
 * 不触发任何 Android 运行时或 Log 调用。
 */
public class EnvSpoofPureTest {

    // ── 1. SystemProperties ──

    @Test
    public void shouldSpoofProp_doesNotBreakNormalSystemServices() {
        String[] systemServices = {
                "init.svc.surfaceflinger",
                "init.svc.zygote",
                "init.svc.zygote_secondary",
                "init.svc.servicemanager",
                "init.svc.hwservicemanager",
                "init.svc.netd",
                "init.svc.vold",
                "init.svc.logd",
                "init.svc.audioserver"
        };
        for (String svc : systemServices) {
            assertFalse("normal service must not be spoofed: " + svc,
                    EnvSpoof.shouldSpoofProp(svc, "running"));
            assertNull("normal service spoof value must be null: " + svc,
                    EnvSpoof.spoofPropValue(svc, "running"));
        }
    }

    @Test
    public void shouldSpoofProp_blocksEmulatorAndExplicitBlacklistedServices() {
        assertTrue(EnvSpoof.shouldSpoofProp("init.svc.qemud", "running"));
        assertEquals("stopped", EnvSpoof.spoofPropValue("init.svc.qemud", "running"));
        assertEquals("stopped", EnvSpoof.spoofPropValue("init.svc.nemuinit", ""));

        String[] blacklisted = {
                "init.svc.adbd",
                "init.svc.magiskd",
                "init.svc.magisk_service",
                "init.svc.ksud",
                "init.svc.ksu_daemon",
                "init.svc.frida-server",
                "init.svc.zygiskd",
                "init.svc.lspd",
                "init.svc.lsposed"
        };
        for (String svc : blacklisted) {
            assertTrue("blacklisted running service must be spoofed: " + svc,
                    EnvSpoof.shouldSpoofProp(svc, "running"));
            assertEquals("stopped", EnvSpoof.spoofPropValue(svc, "running"));
            assertEquals("stopped", EnvSpoof.spoofPropValue(svc, "restarting"));
            // 非运行态不画蛇添足
            assertFalse("non-running blacklisted service should pass through: " + svc,
                    EnvSpoof.shouldSpoofProp(svc, ""));
            assertFalse(EnvSpoof.shouldSpoofProp(svc, "stopped"));
        }
    }

    @Test
    public void shouldSpoofProp_overridesKnownRootPropsAndLeavesNormalProps() {
        assertTrue(EnvSpoof.shouldSpoofProp("ro.debuggable", "1"));
        assertEquals("0", EnvSpoof.spoofPropValue("ro.debuggable", "1"));
        assertEquals("green", EnvSpoof.spoofPropValue("ro.boot.verifiedbootstate", "orange"));
        assertEquals("locked", EnvSpoof.spoofPropValue("ro.secureboot.lockstate", "unlocked"));
        assertEquals("", EnvSpoof.spoofPropValue("ro.lineage.device", "custom"));

        assertFalse(EnvSpoof.shouldSpoofProp("ro.product.model", "CPH2581"));
        assertNull(EnvSpoof.spoofPropValue("ro.product.model", "CPH2581"));
        assertFalse(EnvSpoof.shouldSpoofProp(null, "running"));
        assertFalse(EnvSpoof.shouldSpoofProp("", "running"));
    }

    // ── 2. 路径规范化与绕过防御 ──

    @Test
    public void normalizePath_resolvesSlashesDotAndParentSegments() {
        assertNull(EnvSpoof.normalizePath(null));
        assertEquals("", EnvSpoof.normalizePath(""));
        assertEquals("/", EnvSpoof.normalizePath("/"));
        assertEquals("/", EnvSpoof.normalizePath("///"));
        assertEquals("/system/bin/su", EnvSpoof.normalizePath("//system///bin//su/"));
        assertEquals("/system/bin/su", EnvSpoof.normalizePath("/system/./bin/./su"));
        assertEquals("/system/bin/su", EnvSpoof.normalizePath("/system/lib/../bin/su"));
        assertEquals("/system/bin/su", EnvSpoof.normalizePath("/../../../system/bin/su"));
        assertEquals("/", EnvSpoof.normalizePath("/a/b/../.."));
        assertEquals("/data/user/0/com.tencent.mobileqq/files/.ilr_t",
                EnvSpoof.normalizePath("/data/user/0/com.tencent.mobileqq/files/sub/../.ilr_t"));
        assertEquals("/data/user/0/com.tencent.mobileqq/files",
                EnvSpoof.normalizePath("/data/user/0/com.tencent.mobileqq/files//."));
        assertEquals("sc4-500", EnvSpoof.normalizePath("./sc4-500"));
        assertEquals("sc4-500", EnvSpoof.normalizePath("././a/../sc4-500/"));
        assertEquals("../a", EnvSpoof.normalizePath("../a"));
        assertEquals(".", EnvSpoof.normalizePath("./"));
    }

    @Test
    public void isHiddenPath_blocksTraversalAndVariantBypass() {
        assertTrue(EnvSpoof.isHiddenPath("/system/bin/su"));
        assertTrue(EnvSpoof.isHiddenPath("//system//bin//su"));
        assertTrue(EnvSpoof.isHiddenPath("/system/./bin/su"));
        assertTrue(EnvSpoof.isHiddenPath("/system/xbin/../bin/su"));
        assertTrue(EnvSpoof.isHiddenPath("/system/bin/su/"));
        assertTrue(EnvSpoof.isHiddenPath("/data//adb/./magisk/modules"));
        assertTrue(EnvSpoof.isHiddenPath("/data/adb/ksu/../magisk"));
        assertTrue(EnvSpoof.isHiddenPath("/data/.bluestacks.prop"));
        assertTrue(EnvSpoof.isHiddenPath("./sc4-500"));
        assertTrue(EnvSpoof.isHiddenPath("sc4-500"));

        // 自身通道文件（含变形绕过、.tmp 与多用户 /data/user/<N>/）
        assertTrue(EnvSpoof.isOwnPath("/data/user/0/com.tencent.mobileqq/files/.ilr_t"));
        assertTrue(EnvSpoof.isOwnPath("//data//user/0/com.tencent.mobileqq/files/./.ilr_p"));
        assertTrue(EnvSpoof.isOwnPath("/data/data/com.tencent.mobileqq/files/sub/../.ilr_t.tmp"));
        assertTrue(EnvSpoof.isHiddenPath("/data/user/0/com.tencent.mobileqq/files/sub/../.ilr_t"));
        assertTrue(EnvSpoof.isHiddenPath("//data/user/0/com.tencent.mobileqq/files/.ilr_p/"));
        assertTrue(EnvSpoof.isOwnPath("/data/user/10/com.tencent.mobileqq/files/.ilr_t"));
        assertTrue(EnvSpoof.isHiddenPath("/data/user/10/com.tencent.mobileqq/files/.ilr_t"));
        assertTrue(EnvSpoof.isOwnPath("/data/user/999/com.tencent.mobileqq/files/sub/../.ilr_p.tmp"));
        assertTrue(EnvSpoof.isHiddenPath("/data/user/999/com.tencent.mobileqq/files/.ilr_p"));

        // 通道目录与敏感目录同样先规范化
        assertTrue(EnvSpoof.isOurChannelDir("/data//user/0/com.tencent.mobileqq/files/."));
        assertTrue(EnvSpoof.isOurChannelDir("/data/user/10/com.tencent.mobileqq/files"));
        assertTrue(EnvSpoof.isOurChannelDir("/data/user/10/com.tencent.mobileqq/files/."));
        assertTrue(EnvSpoof.isOurChannelDir("/data/data/com.tencent.mobileqq/files/sub/.."));
        assertFalse(EnvSpoof.isOurChannelDir("/data/user/abc/com.tencent.mobileqq/files"));
        assertFalse(EnvSpoof.isOwnPath("/data/user/abc/com.tencent.mobileqq/files/.ilr_t"));
        assertFalse(EnvSpoof.isOwnPath("/data/user/10/com.tencent.mobileqq/files/normal.dat"));
        assertFalse(EnvSpoof.isHiddenPath("/data/user/10/com.tencent.mobileqq/files/normal.dat"));
        assertTrue(EnvSpoof.isSensitiveDataDir("/data//adb/."));
        assertTrue(EnvSpoof.isSensitiveDataDir("/data/user/../../data/adb"));
        assertFalse(EnvSpoof.isSensitiveDataDir("/data/app"));
    }

    @Test
    public void isHiddenPath_allowsNormalAppAndSystemPaths() {
        assertFalse(EnvSpoof.isHiddenPath(null));
        assertFalse(EnvSpoof.isHiddenPath(""));
        assertFalse(EnvSpoof.isHiddenPath("/system/bin/sh"));
        assertFalse(EnvSpoof.isHiddenPath("/data/app/com.tencent.mobileqq/base.apk"));
        assertFalse(EnvSpoof.isHiddenPath("/data/user/0/com.tencent.mobileqq/files"));
        assertFalse(EnvSpoof.isHiddenPath("/data/user/0/com.tencent.mobileqq/files/normal.dat"));
        assertFalse(EnvSpoof.isOwnPath("/data/user/0/com.tencent.mobileqq/files/normal.dat"));
    }

    // ── 3. Maps 过滤 ──

    @Test
    public void shouldHideMapsLine_keepsTencentLibsAndHidesInjectedLibs() {
        String turingLine = "7a10000000-7a10100000 r-xp 00000000 fd:01 123 /data/app/com.tencent.mobileqq/lib/arm64/libturingxq.so";
        String qsecLine = "7a20000000-7a20100000 r-xp 00000000 fd:01 124 /data/app/com.tencent.mobileqq/lib/arm64/libQSec.so";
        String fekitLine = "7a30000000-7a30100000 r-xp 00000000 fd:01 125 /data/app/com.tencent.mobileqq/lib/arm64/libfekit.so";
        String libcLine = "7a40000000-7a40100000 r-xp 00000000 fd:01 126 /apex/com.android.runtime/lib64/bionic/libc.so";

        assertFalse(EnvSpoof.shouldHideMapsLine(turingLine));
        assertFalse(EnvSpoof.shouldHideMapsLine(qsecLine));
        assertFalse(EnvSpoof.shouldHideMapsLine(fekitLine));
        assertFalse(EnvSpoof.shouldHideMapsLine(libcLine));

        String lspdLine = "7b10000000-7b10100000 r-xp 00000000 fd:01 201 /data/adb/lspd/liblsposed.so";
        String fridaLine = "7b20000000-7b20100000 r-xp 00000000 fd:01 202 /data/local/tmp/frida-agent.so";
        String memfdLine = "7b30000000-7b30100000 r-xp 00000000 00:01 203 /memfd:jit-zygisk (deleted)";
        String selfLine = "7b40000000-7b40100000 r-xp 00000000 fd:01 204 /data/app/com.islandrelay/base.apk";

        assertTrue(EnvSpoof.shouldHideMapsLine(lspdLine));
        assertTrue(EnvSpoof.shouldHideMapsLine(fridaLine));
        assertTrue(EnvSpoof.shouldHideMapsLine(memfdLine));
        assertTrue(EnvSpoof.shouldHideMapsLine(selfLine));

        String rawMaps = turingLine + "\n\n" + lspdLine + "\n" + qsecLine + "\n"
                + fridaLine + "\n" + libcLine + "\n" + selfLine + "\n";
        String cleaned = EnvSpoof.cleanMapsText(rawMaps);
        assertEquals(turingLine + "\n" + qsecLine + "\n" + libcLine, cleaned);
    }

    // ── 4. Settings 与命令匹配 ──

    @Test
    public void settingsAndCommands_matchExpectedTargets() {
        assertTrue(EnvSpoof.isHiddenSetting("adb_enabled"));
        assertTrue(EnvSpoof.isHiddenSetting("development_settings_enabled"));
        assertTrue(EnvSpoof.isHiddenSetting("mock_location"));
        assertFalse(EnvSpoof.isHiddenSetting("screen_brightness"));
        assertFalse(EnvSpoof.isHiddenSetting(null));

        assertTrue(EnvSpoof.matchRootCmd("su"));
        assertTrue(EnvSpoof.matchRootCmd("/system/bin/su"));
        assertTrue(EnvSpoof.matchRootCmd("/system/bin/su -c id"));
        assertTrue(EnvSpoof.matchRootCmd("which su"));
        assertTrue(EnvSpoof.matchRootCmd("/system/bin/which su"));
        assertTrue(EnvSpoof.matchRootCmd("sh -c su"));
        assertTrue(EnvSpoof.matchRootCmd("sh -c \"/system/bin/su -c id\""));
        assertTrue(EnvSpoof.matchRootCmd("sh -c 'which su'"));
        assertTrue(EnvSpoof.matchRootCmd("sh -c id;su"));
        assertTrue(EnvSpoof.matchRootCmd("/data/adb/ksud module list"));
        assertTrue(EnvSpoof.matchRootCmd("magisk --version"));
        assertTrue(EnvSpoof.matchRootCmd("/data/local/tmp/frida-server -D"));

        // 含 su 子串的正常词及常规命令不得误伤
        assertFalse(EnvSpoof.matchRootCmd("surfaceflinger"));
        assertFalse(EnvSpoof.matchRootCmd("/system/bin/surfaceflinger"));
        assertFalse(EnvSpoof.matchRootCmd("dumpsys suspend"));
        assertFalse(EnvSpoof.matchRootCmd("echo result"));
        assertFalse(EnvSpoof.matchRootCmd("echo issue"));
        assertFalse(EnvSpoof.matchRootCmd("which sh"));
        assertFalse(EnvSpoof.matchRootCmd("ls -la /data"));
        assertFalse(EnvSpoof.matchRootCmd(""));
        assertFalse(EnvSpoof.matchRootCmd("   "));
        assertFalse(EnvSpoof.matchRootCmd(null));

        assertEquals("com.islandrelay", EnvSpoof.extractLookupPackageName("com.islandrelay"));
        assertNull(EnvSpoof.extractLookupPackageName(null));
    }

    // ── 5. 合并后包名、ContentProvider Authority 与 maps 隐匿 ──

    @Test
    public void mergedFacePayArtifacts_areHiddenFromQqProbes() {
        assertTrue(EnvSpoof.isHiddenPackage("com.islandrelay"));
        assertTrue(EnvSpoof.isHiddenPackage("com.facepayisland"));
        assertTrue(EnvSpoof.isHiddenPackage("com.astraflow.tool"));
        assertFalse(EnvSpoof.isHiddenPackage("com.tencent.mobileqq"));

        assertTrue(EnvSpoof.isHiddenAuthority("com.islandrelay.XposedService"));
        assertTrue(EnvSpoof.isHiddenAuthority("com.islandrelay.IslandBridge"));
        assertTrue(EnvSpoof.isHiddenAuthority("com.facepayisland.IslandBridge"));
        assertTrue(EnvSpoof.isHiddenAuthority("com.islandrelay.anyFutureProvider"));
        assertFalse(EnvSpoof.isHiddenAuthority("com.tencent.mobileqq.provider"));
        assertFalse(EnvSpoof.isHiddenAuthority(null));
        assertFalse(EnvSpoof.isHiddenAuthority(""));

        String fpApkLine = "7b50000000-7b50100000 r-xp 00000000 fd:01 205 /data/app/com.facepayisland/base.apk";
        assertTrue(EnvSpoof.shouldHideMapsLine(fpApkLine));
    }
}
