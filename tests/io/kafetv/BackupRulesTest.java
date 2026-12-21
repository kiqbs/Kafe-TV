package io.kafetv;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class BackupRulesTest {
    private BackupRulesTest() {}

    static void runAll() {
        TestRunner.test("accepts supported header and rejects others", () -> {
            TestRunner.assertTrue(BackupRules.isSupportedHeader("kafetv", 1), "kafetv v1 supported");
            TestRunner.assertFalse(BackupRules.isSupportedHeader("other", 1), "wrong app rejected");
            TestRunner.assertFalse(BackupRules.isSupportedHeader("kafetv", 0), "v0 rejected");
            TestRunner.assertFalse(BackupRules.isSupportedHeader("kafetv", 99), "future schema rejected");
        });

        TestRunner.test("validates enum and primitive settings", () -> {
            TestRunner.assertTrue(BackupRules.isValidTheme("auto"), "auto theme");
            TestRunner.assertTrue(BackupRules.isValidTheme("light"), "light theme");
            TestRunner.assertTrue(BackupRules.isValidTheme("dark"), "dark theme");
            TestRunner.assertFalse(BackupRules.isValidTheme("neon"), "invalid theme");

            TestRunner.assertTrue(BackupRules.isValidTemperature("auto"), "auto temp");
            TestRunner.assertTrue(BackupRules.isValidTemperature("C"), "C temp");
            TestRunner.assertTrue(BackupRules.isValidTemperature("F"), "F temp");
            TestRunner.assertFalse(BackupRules.isValidTemperature("K"), "invalid temp");

            TestRunner.assertTrue(BackupRules.isValidForecast("hours"), "hours forecast");
            TestRunner.assertTrue(BackupRules.isValidForecast("days"), "days forecast");
            TestRunner.assertFalse(BackupRules.isValidForecast("months"), "invalid forecast");

            TestRunner.assertTrue(BackupRules.isValidTopContent("picks"), "picks top");
            TestRunner.assertTrue(BackupRules.isValidTopContent("none"), "none top");
            TestRunner.assertFalse(BackupRules.isValidTopContent("ads"), "invalid top");

            TestRunner.assertTrue(BackupRules.isValidLanguage("auto"), "auto lang");
            TestRunner.assertTrue(BackupRules.isValidLanguage("pt"), "pt lang");
            TestRunner.assertTrue(BackupRules.isValidLanguage("zh-CN"), "zh-CN lang");
            TestRunner.assertFalse(BackupRules.isValidLanguage(""), "empty lang");
            TestRunner.assertFalse(BackupRules.isValidLanguage("english!"), "bad lang");
        });

        TestRunner.test("validates coordinates, city name, country, sleep place", () -> {
            TestRunner.assertTrue(BackupRules.isValidCityName("Lisbon"), "Lisbon valid");
            TestRunner.assertFalse(BackupRules.isValidCityName("  "), "blank city invalid");
            TestRunner.assertTrue(BackupRules.isValidCountryCode("PT"), "PT valid");
            TestRunner.assertTrue(BackupRules.isValidCountryCode(""), "empty country valid");
            TestRunner.assertFalse(BackupRules.isValidCountryCode("PORT"), "long country invalid");
            TestRunner.assertFalse(BackupRules.isValidCountryCode("12"), "numeric country invalid");
            TestRunner.assertFalse(BackupRules.isValidCountryCode("P!"), "symbol country invalid");
            TestRunner.assertTrue(BackupRules.isValidCoords("-23.5505", "-46.6333"), "valid coords");
            TestRunner.assertFalse(BackupRules.isValidCoords("95", "0"), "lat out of range");
            TestRunner.assertFalse(BackupRules.isValidCoords("0", "200"), "lon out of range");
            TestRunner.assertFalse(BackupRules.isValidCoords("NaN", "0"), "NaN invalid");
            TestRunner.assertTrue(BackupRules.isValidSleepPlace(0), "sleep place 0");
            TestRunner.assertTrue(BackupRules.isValidSleepPlace(8), "sleep place 8");
            TestRunner.assertFalse(BackupRules.isValidSleepPlace(-1), "sleep place -1");
            TestRunner.assertFalse(BackupRules.isValidSleepPlace(99), "sleep place 99");
        });

        TestRunner.test("filters installed apps and counts skipped packages", () -> {
            Set<String> installed = new HashSet<>(Arrays.asList("com.netflix.ninja", "com.google.android.youtube.tv"));
            List<String> incoming = Arrays.asList(
                    "com.netflix.ninja",
                    "com.missing.app",
                    "com.netflix.ninja",
                    "com.google.android.youtube.tv",
                    "bad pkg!"
            );
            int[] skipped = new int[1];
            List<String> result = BackupRules.filterInstalled(incoming, installed, 10, skipped);
            TestRunner.assertEquals(Arrays.asList("com.netflix.ninja", "com.google.android.youtube.tv"), result, "kept installed unique apps");
            TestRunner.assertEquals(1, skipped[0], "counted missing valid app");
        });

        TestRunner.test("filters remote keys by supported keycodes and installed apps", () -> {
            Map<Integer, String> incoming = new LinkedHashMap<>();
            incoming.put(4062, "com.netflix.ninja");
            incoming.put(4063, "com.missing.app");
            incoming.put(4020, "io.kafetv#all");
            incoming.put(9999, "com.netflix.ninja");
            incoming.put(4099, "");

            Set<Integer> supported = new HashSet<>(Arrays.asList(4062, 4063, 4020, 4099));
            Set<String> installed = new HashSet<>(Collections.singletonList("com.netflix.ninja"));
            int[] skippedKeys = new int[1];
            int[] skippedApps = new int[1];

            Map<Integer, String> out = BackupRules.filterRemoteKeys(
                    incoming, supported, installed, "io.kafetv#all", skippedKeys, skippedApps);
            TestRunner.assertEquals(3, out.size(), "kept supported valid entries");
            TestRunner.assertEquals("com.netflix.ninja", out.get(4062), "kept installed app");
            TestRunner.assertEquals("io.kafetv#all", out.get(4020), "kept ALL_APPS sentinel");
            TestRunner.assertEquals("", out.get(4099), "kept empty mapping");
            TestRunner.assertEquals(1, skippedKeys[0], "counted unsupported key");
            TestRunner.assertEquals(1, skippedApps[0], "counted missing app");
        });

        TestRunner.test("sanitizes search history and deduplicates case-insensitively", () -> {
            List<String> out = BackupRules.sanitizeSearchHistory(Arrays.asList(
                    "Dune", "dune", "  ", "Matrix", "Interstellar", "Blade Runner", "Arrival", "Extra"));
            TestRunner.assertEquals(Arrays.asList("Dune", "Matrix", "Interstellar", "Blade Runner", "Arrival"),
                    out, "capped at 5 unique terms");
        });

        TestRunner.test("generates safe backup filenames", () -> {
            TestRunner.assertEquals("kafetv-backup-2026-12-20.json", BackupRules.backupFileName("2026-12-20"), "valid date");
            TestRunner.assertEquals("kafetv-backup-export.json", BackupRules.backupFileName("../../bad"), "unsafe date fallback");
        });

        TestRunner.test("parses positive numeric key codes only", () -> {
            TestRunner.assertEquals(4062, BackupRules.parseKeyCode("4062"), "valid keycode");
            TestRunner.assertEquals(-1, BackupRules.parseKeyCode("0"), "zero rejected");
            TestRunner.assertEquals(-1, BackupRules.parseKeyCode("-5"), "negative rejected");
            TestRunner.assertEquals(-1, BackupRules.parseKeyCode("key1"), "non-numeric rejected");
        });

        TestRunner.test("validates TMDB keys against whitespace and control chars", () -> {
            TestRunner.assertTrue(BackupRules.isValidTmdbKey("eyJhbGciOiJIUzI1NiJ9.abc_123-XYZ"), "valid JWT token");
            TestRunner.assertTrue(BackupRules.isValidTmdbKey("a1b2c3d4e5f6"), "valid v3 key");
            TestRunner.assertFalse(BackupRules.isValidTmdbKey(""), "empty rejected");
            TestRunner.assertFalse(BackupRules.isValidTmdbKey("abc\r\nX-Injected: 1"), "CRLF rejected");
            TestRunner.assertFalse(BackupRules.isValidTmdbKey("abc def"), "space rejected");
        });
    }
}
