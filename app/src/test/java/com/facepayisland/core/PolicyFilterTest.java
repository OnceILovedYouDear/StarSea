package com.facepayisland.core;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * PolicyFilter 单元测试：覆盖支付白名单、关键词匹配、锁屏/SystemUI 强排除、双模式切换。
 */
public class PolicyFilterTest {

    @Test
    public void alwaysExcludesSystemUiAndKeyguardInBothModes() {
        String[] excluded = {
                null, "", "   ",
                "com.android.systemui",
                "android",
                "com.android.keyguard",
                "com.oplus.keyguard",
                "com.coloros.keyguard",
                "com.android.settings",
                "com.custom.lockscreen.service"
        };
        for (String pkg : excluded) {
            assertFalse("PAYMENT_FIRST must reject " + pkg,
                    PolicyFilter.evaluate(pkg, "支付验证", "付款", "交易",
                            FacePayConfig.TriggerMode.PAYMENT_FIRST).allowed);
            assertFalse("ALL_NON_SYSTEM must reject " + pkg,
                    PolicyFilter.evaluate(pkg, "支付验证", "付款", "交易",
                            FacePayConfig.TriggerMode.ALL_NON_SYSTEM).allowed);
        }
    }

    @Test
    public void paymentFirstMatchesKnownPaymentAndBankPackages() {
        String[] paymentPkgs = {
                "com.tencent.mm",
                "com.eg.android.AlipayGphone",
                "com.unionpay",
                "com.taobao.taobao",
                "com.jingdong.app.mall",
                "com.xunmeng.pinduoduo",
                "cmb.pb",
                "com.icbc",
                "com.chinamworld.main",
                "com.android.bankabc",
                "com.finshell.wallet"
        };
        for (String pkg : paymentPkgs) {
            PolicyFilter.Decision d = PolicyFilter.evaluate(
                    pkg, "身份验证", null, null, FacePayConfig.TriggerMode.PAYMENT_FIRST);
            assertTrue("Expected allow for " + pkg, d.allowed);
            assertEquals("payment_package", d.reason);
        }
    }

    @Test
    public void paymentFirstMatchesKeywordsAcrossTitleSubtitleDescription() {
        assertTrue(PolicyFilter.evaluate(
                "com.example.wallet", "确认支付", null, null,
                FacePayConfig.TriggerMode.PAYMENT_FIRST).allowed);
        assertTrue(PolicyFilter.evaluate(
                "com.example.shop", "验证", "确认付款 ¥88.00", null,
                FacePayConfig.TriggerMode.PAYMENT_FIRST).allowed);
        assertTrue(PolicyFilter.evaluate(
                "com.example.app", "安全检查", null, "开通小额免密交易",
                FacePayConfig.TriggerMode.PAYMENT_FIRST).allowed);
        assertTrue(PolicyFilter.evaluate(
                "com.example.app", "刷脸付验证", null, null,
                FacePayConfig.TriggerMode.PAYMENT_FIRST).allowed);
    }

    @Test
    public void paymentFirstRejectsNonPaymentThirdPartyApp() {
        PolicyFilter.Decision d = PolicyFilter.evaluate(
                "com.example.notes", "解锁私密笔记", "请验证身份", null,
                FacePayConfig.TriggerMode.PAYMENT_FIRST);
        assertFalse(d.allowed);
        assertEquals("non_payment_filtered", d.reason);
    }

    @Test
    public void allNonSystemModeAllowsThirdPartyButFiltersSystemPrefixes() {
        PolicyFilter.Decision thirdParty = PolicyFilter.evaluate(
                "com.example.notes", "解锁笔记", null, null,
                FacePayConfig.TriggerMode.ALL_NON_SYSTEM);
        assertTrue(thirdParty.allowed);
        assertEquals("non_system_app", thirdParty.reason);

        PolicyFilter.Decision sysApp = PolicyFilter.evaluate(
                "com.oplus.safecenter", "安全中心", null, null,
                FacePayConfig.TriggerMode.ALL_NON_SYSTEM);
        assertFalse(sysApp.allowed);
        assertEquals("system_package_filtered", sysApp.reason);

        PolicyFilter.Decision sysWithPay = PolicyFilter.evaluate(
                "com.oplus.payhelper", "确认支付", null, null,
                FacePayConfig.TriggerMode.ALL_NON_SYSTEM);
        assertTrue(sysWithPay.allowed);
        assertEquals("payment_keyword", sysWithPay.reason);
    }
}
