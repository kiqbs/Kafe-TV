package io.kafetv;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

final class HomeModeRulesTest {
    static void runAll() {
        TestRunner.test("mayTurnOff refuses every PROTECTED package and self", () -> {
            TestRunner.assertFalse(HomeModeRules.mayTurnOff(HomeModeRules.PKG), "must never turn off self");
            TestRunner.assertFalse(HomeModeRules.mayTurnOff(null), "must refuse null");
            TestRunner.assertFalse(HomeModeRules.mayTurnOff(""), "must refuse empty");
            for (String pkg : HomeModeRules.PROTECTED) {
                TestRunner.assertFalse(HomeModeRules.mayTurnOff(pkg), "PROTECTED package must be refused: " + pkg);
            }
        });

        TestRunner.test("mayTurnOff refuses Amazon, CORE, and FACTORY patterns", () -> {
            for (String pkg : Arrays.asList(
                    "com.amazon.anything",
                    "com.amazon.tv.launcher",
                    "android",
                    "com.android.systemui",
                    "com.android.shell",
                    "com.android.phone",
                    "com.android.settings",
                    "com.android.tv.settings",
                    "com.google.android.permissioncontroller",
                    "com.android.packageinstaller",
                    "com.android.providers.settings",
                    "com.google.android.overlay.modules.ext.services",
                    "com.tcl.factory.view",
                    "com.cvte.tv.fac.aging",
                    "mediatek.factorymenu.ui",
                    "com.example.testpq",
                    "com.example.facmenu",
                    "com.example.hkcfac"
            )) {
                TestRunner.assertFalse(HomeModeRules.mayTurnOff(pkg), "must refuse critical/factory package: " + pkg);
            }
        });

        TestRunner.test("every DEBLOAT entry is allowed by mayTurnOff", () -> {
            for (String pkg : HomeModeRules.DEBLOAT) {
                TestRunner.assertTrue(HomeModeRules.mayTurnOff(pkg), "DEBLOAT conflicts with protection rules: " + pkg);
            }
        });

        TestRunner.test("targets puts setupwraith strictly before stock home", () -> {
            List<String> list = HomeModeRules.targets(
                    "com.google.android.apps.tv.launcherx/.home.HomeActivity",
                    "com.google.android.apps.tv.dreamx/.DreamService",
                    true,
                    true,
                    false
            );
            int setupIdx = list.indexOf(HomeModeRules.GOOGLE_SETUP);
            int homeIdx = list.indexOf("com.google.android.apps.tv.launcherx");
            TestRunner.assertTrue(setupIdx == 0, "setupwraith must be first");
            TestRunner.assertTrue(homeIdx > setupIdx, "stock home must come after setupwraith");
            TestRunner.assertTrue(list.contains("com.google.android.apps.tv.dreamx"), "dream package must be included");
            TestRunner.assertFalse(list.contains(HomeModeRules.ASSISTANT[0]), "assistant must not be included when disabled");
        });

        TestRunner.test("targets handles FallbackHome, TV_LAUNCHER, screensaver=false, and assistant", () -> {
            List<String> list = HomeModeRules.targets(
                    "com.android.tv.settings/.FallbackHome",
                    "com.example.saver/.Saver",
                    false,
                    false,
                    true
            );
            TestRunner.assertFalse(list.contains("com.android.tv.settings"), "FallbackHome must not be turned off");
            TestRunner.assertFalse(list.contains("com.example.saver"), "screensaver=false must keep TV screensaver");
            TestRunner.assertTrue(list.contains(HomeModeRules.ASSISTANT[0]), "assistant must be included when requested");

            List<String> classic = HomeModeRules.targets(
                    HomeModeRules.TV_LAUNCHER + "/.MainActivity",
                    HomeModeRules.PKG + "/.Screensaver",
                    false,
                    true,
                    false
            );
            int tvIdx = classic.indexOf(HomeModeRules.TV_LAUNCHER);
            int recIdx = classic.indexOf(HomeModeRules.TV_RECOMMENDATIONS);
            TestRunner.assertTrue(tvIdx >= 0 && recIdx == tvIdx + 1, "TV_RECOMMENDATIONS must follow TV_LAUNCHER");
            TestRunner.assertFalse(classic.contains(HomeModeRules.PKG), "self must never be targeted");
        });

        TestRunner.test("realHome, safeComponent, safeComponents, and packageOf", () -> {
            TestRunner.assertEquals(
                    HomeModeRules.GOOGLE_HOME,
                    HomeModeRules.realHome(HomeModeRules.GOOGLE_SETUP + "/.RecoveryActivity"),
                    "setupwraith home maps to GOOGLE_HOME"
            );
            TestRunner.assertEquals(
                    "com.example.app/.Main$Inner",
                    HomeModeRules.safeComponent("com.example.app/.Main$Inner"),
                    "nested class component allowed"
            );
            TestRunner.assertEquals(
                    "",
                    HomeModeRules.safeComponent("com.example.app/.Main; rm -rf /"),
                    "shell injection rejected"
            );
            TestRunner.assertEquals(
                    "com.a/.One,com.b/.Two",
                    HomeModeRules.safeComponents("com.a/.One,com.b/.Two"),
                    "valid component list allowed"
            );
            TestRunner.assertEquals(
                    "",
                    HomeModeRules.safeComponents("com.a/.One,bad'value"),
                    "invalid entry rejects whole list"
            );
            TestRunner.assertEquals(
                    "",
                    HomeModeRules.safeComponents("com.a/.One,"),
                    "trailing comma rejects whole list"
            );
            TestRunner.assertEquals("com.example.app", HomeModeRules.packageOf("com.example.app/.Main"), "packageOf");
            TestRunner.assertNull(HomeModeRules.packageOf(""), "packageOf empty");
        });

        TestRunner.test("parseWifiOwners and parseNeededByTv handle normal and missing dumps", () -> {
            TestRunner.assertNull(HomeModeRules.parseWifiOwners(""), "empty wifi output means unknown");
            TestRunner.assertNull(HomeModeRules.parseWifiOwners("service unavailable"), "missing markers means unknown");
            Set<String> emptyOwners = HomeModeRules.parseWifiOwners("Wi-Fi is enabled");
            TestRunner.assertEquals(Collections.emptySet(), emptyOwners, "no cname with Wi-Fi status yields empty set");
            Set<String> owners = HomeModeRules.parseWifiOwners(
                    "Wi-Fi is enabled\ncname=com.google.android.tungsten.setupwraith\ncname=android.uid.system"
            );
            TestRunner.assertEquals(
                    new HashSet<>(Arrays.asList("com.google.android.tungsten.setupwraith", "android.uid.system")),
                    owners,
                    "parsed wifi owners"
            );

            TestRunner.assertNull(HomeModeRules.parseNeededByTv("timeout"), "missing checked marker");
            TestRunner.assertNull(HomeModeRules.parseNeededByTv("unknown com.foo\nchecked"), "unknown package");
            Set<String> keep = HomeModeRules.parseNeededByTv("- com.a\nkeep com.b.input\nchecked");
            TestRunner.assertEquals(Collections.singleton("com.b.input"), keep, "parsed neededByTv");
        });

        TestRunner.test("isAmazon matches manufacturer or brand case-insensitively", () -> {
            TestRunner.assertTrue(HomeModeRules.isAmazon("amazon", "other"), "manufacturer amazon");
            TestRunner.assertTrue(HomeModeRules.isAmazon("other", "Amazon"), "brand Amazon");
            TestRunner.assertFalse(HomeModeRules.isAmazon("TCL", "TCL"), "non-Amazon");
        });
    }
}
