package io.kafetv;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

final class HomeAppsRulesTest {
    static void runAll() {
        TestRunner.test("tunerRank prefers digital antenna, then cable, then analog, then lower HW", () -> {
            int antenna0 = HomeAppsRules.tunerRank("com.mediatek.tvinput/.TunerInputService/HW0");
            int antenna1 = HomeAppsRules.tunerRank("com.mediatek.tvinput/.TunerInputService/HW1");
            int cable0 = HomeAppsRules.tunerRank("com.mediatek.tvinput/.CableInputService/HW0");
            int analog0 = HomeAppsRules.tunerRank("com.mediatek.tvinput/.AnalogInputService/HW0");
            int atv0 = HomeAppsRules.tunerRank("com.droidlogic.tvinput/.ATVInputService/HW0");
            int pkgWithAtv = HomeAppsRules.tunerRank("com.example.atv.tv/.TunerInputService/HW0");

            TestRunner.assertTrue(antenna0 < antenna1, "HW0 beats HW1 (Cecotec #312)");
            TestRunner.assertTrue(antenna1 < cable0, "antenna beats cable");
            TestRunner.assertTrue(cable0 < analog0, "cable beats analog (Haier #254)");
            TestRunner.assertTrue(cable0 < atv0, "cable beats Amlogic ATV");
            TestRunner.assertEquals(0, pkgWithAtv, "atv in package name must not count as analog");
        });

        TestRunner.test("fireInputNumber parses trailing /HW<n>", () -> {
            TestRunner.assertEquals(2, HomeAppsRules.fireInputNumber("com.amazon.franktvinput/.HdmiInputService/HW2"), "HW2");
            TestRunner.assertEquals(12, HomeAppsRules.fireInputNumber("pkg/.Svc/HW12"), "HW12");
            TestRunner.assertEquals(-1, HomeAppsRules.fireInputNumber("pkg/.Svc/NO_HW"), "missing HW");
            TestRunner.assertEquals(-1, HomeAppsRules.fireInputNumber("pkg/.Svc/HW2/extra"), "non-trailing HW");
            TestRunner.assertEquals(-1, HomeAppsRules.fireInputNumber(null), "null input");
        });

        TestRunner.test("SHELF table integrity", () -> {
            Set<String> pkgs = new HashSet<>();
            Set<String> validModes = new HashSet<>(Arrays.asList("", "tint", "play", "white"));
            for (String[] row : HomeAppsRules.SHELF) {
                TestRunner.assertEquals(5, row.length, "row length for " + row[0]);
                TestRunner.assertTrue(!row[0].isEmpty() && !row[1].isEmpty() && !row[2].isEmpty(),
                        "key/label/package must be non-empty for " + row[2]);
                TestRunner.assertTrue(pkgs.add(row[2]), "duplicate package in SHELF: " + row[2]);
                TestRunner.assertTrue(validModes.contains(row[3]), "invalid logo mode '" + row[3] + "' for " + row[2]);
                float scale = Float.parseFloat(row[4]);
                TestRunner.assertTrue(scale > 0f, "logoScale must be positive for " + row[2]);
            }
        });

        TestRunner.test("knownShelf, isHidden, and isSystemShown", () -> {
            String[] netflix = HomeAppsRules.knownShelf("com.netflix.ninja");
            TestRunner.assertNotNull(netflix, "Netflix should be in SHELF");
            TestRunner.assertEquals("netflix", netflix[0], "Netflix key");
            TestRunner.assertNull(HomeAppsRules.knownShelf("com.unknown.app"), "unknown app returns null");

            TestRunner.assertTrue(HomeAppsRules.isHidden("com.google.android.play.games"), "Play Games hidden");
            TestRunner.assertFalse(HomeAppsRules.isHidden("com.netflix.ninja"), "Netflix not hidden");
            TestRunner.assertTrue(HomeAppsRules.isSystemShown("com.amazon.venezia"), "Amazon Appstore shown");
            TestRunner.assertFalse(HomeAppsRules.isSystemShown("com.netflix.ninja"), "Netflix not in SYSTEM_SHOWN");
        });

        TestRunner.test("topSettingsIndex lands on settings regardless of editable buttons", () -> {
            TestRunner.assertEquals(2, HomeAppsRules.topSettingsIndex(Arrays.asList("live", "inputs", "settings")), "Live + Inputs + Settings");
            TestRunner.assertEquals(1, HomeAppsRules.topSettingsIndex(Arrays.asList("inputs", "settings")), "Inputs + Settings");
            TestRunner.assertEquals(0, HomeAppsRules.topSettingsIndex(Arrays.asList("settings")), "Settings only");
            TestRunner.assertEquals(1, HomeAppsRules.topSettingsIndex(Arrays.asList("live", "inputs")), "fallback to last when missing");
            TestRunner.assertEquals(-1, HomeAppsRules.topSettingsIndex(Arrays.asList()), "empty list");
            TestRunner.assertEquals(-1, HomeAppsRules.topSettingsIndex(null), "null list");
        });

        TestRunner.test("toggledCategory switches apps cleanly between categories", () -> {
            TestRunner.assertEquals(HomeAppsRules.CAT_STREAMING,
                    HomeAppsRules.toggledCategory(HomeAppsRules.CAT_APPS, HomeAppsRules.CAT_STREAMING),
                    "checking app in Streaming assigns Streaming");
            TestRunner.assertEquals(HomeAppsRules.CAT_GAMES,
                    HomeAppsRules.toggledCategory(HomeAppsRules.CAT_STREAMING, HomeAppsRules.CAT_GAMES),
                    "checking Streaming app in Games moves to Games");
            TestRunner.assertEquals(HomeAppsRules.CAT_APPS,
                    HomeAppsRules.toggledCategory(HomeAppsRules.CAT_STREAMING, HomeAppsRules.CAT_STREAMING),
                    "unchecking from Streaming falls back to Apps");
            TestRunner.assertEquals(HomeAppsRules.CAT_APPS,
                    HomeAppsRules.toggledCategory(HomeAppsRules.CAT_GAMES, HomeAppsRules.CAT_GAMES),
                    "unchecking from Games falls back to Apps");
            TestRunner.assertNull(
                    HomeAppsRules.toggledCategory(HomeAppsRules.CAT_APPS, HomeAppsRules.CAT_APPS),
                    "unchecking from Apps returns null (no change)");
            TestRunner.assertNull(
                    HomeAppsRules.toggledCategory(HomeAppsRules.CAT_APPS, null),
                    "null target returns null");
        });
    }
}
