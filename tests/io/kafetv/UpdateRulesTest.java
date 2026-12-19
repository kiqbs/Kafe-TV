package io.kafetv;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Unit tests for UpdateRules: semantic version comparison, GitHub asset selection,
 * auto-check throttling, and URL safety.
 */
final class UpdateRulesTest {
    static void runAll() {
        TestRunner.test("normalizeVersion strips v prefix and suffixes", () -> {
            TestRunner.assertEquals("1.0.2", UpdateRules.normalizeVersion("v1.0.2"), "lowercase v");
            TestRunner.assertEquals("1.0.2", UpdateRules.normalizeVersion("V1.0.2"), "uppercase V");
            TestRunner.assertEquals("1.0.3", UpdateRules.normalizeVersion(" v1.0.3-beta "), "suffix");
            TestRunner.assertEquals("", UpdateRules.normalizeVersion(null), "null");
        });

        TestRunner.test("compareVersions handles numeric segments", () -> {
            TestRunner.assertTrue(UpdateRules.compareVersions("v1.0.3", "1.0.2") > 0, "1.0.3 > 1.0.2");
            TestRunner.assertTrue(UpdateRules.compareVersions("v1.0.10", "1.0.2") > 0, "1.0.10 > 1.0.2");
            TestRunner.assertTrue(UpdateRules.compareVersions("v1.1.0", "1.0.99") > 0, "1.1.0 > 1.0.99");
            TestRunner.assertEquals(0, UpdateRules.compareVersions("v1.0.2", "1.0.2"), "equal");
            TestRunner.assertTrue(UpdateRules.compareVersions("1.0.1", "v1.0.2") < 0, "1.0.1 < 1.0.2");
        });

        TestRunner.test("isNewer detects updates and rejects empty tags", () -> {
            TestRunner.assertTrue(UpdateRules.isNewer("1.0.2", "v1.0.3"), "newer tag");
            TestRunner.assertFalse(UpdateRules.isNewer("1.0.2", "v1.0.2"), "same tag");
            TestRunner.assertFalse(UpdateRules.isNewer("1.0.2", "v1.0.1"), "older tag");
            TestRunner.assertFalse(UpdateRules.isNewer("1.0.2", ""), "empty tag");
        });

        TestRunner.test("selectAsset picks full or lite HTTPS APK", () -> {
            List<UpdateRules.Asset> assets = Arrays.asList(
                    new UpdateRules.Asset("KafeTV-Lite.apk", "https://github.com/kiqbs/Kafe-TV/releases/download/v1.0.3/KafeTV-Lite.apk", 2_000_000L),
                    new UpdateRules.Asset("KafeTV.apk", "https://github.com/kiqbs/Kafe-TV/releases/download/v1.0.3/KafeTV.apk", 4_500_000L)
            );
            UpdateRules.Asset full = UpdateRules.selectAsset(assets, false);
            TestRunner.assertNotNull(full, "full asset");
            TestRunner.assertEquals("KafeTV.apk", full.name, "full name");

            UpdateRules.Asset lite = UpdateRules.selectAsset(assets, true);
            TestRunner.assertNotNull(lite, "lite asset");
            TestRunner.assertEquals("KafeTV-Lite.apk", lite.name, "lite name");

            List<UpdateRules.Asset> insecure = Collections.singletonList(
                    new UpdateRules.Asset("KafeTV.apk", "http://example.com/KafeTV.apk", 100L)
            );
            TestRunner.assertNull(UpdateRules.selectAsset(insecure, false), "reject http url");
        });

        TestRunner.test("shouldAutoCheck respects 24h interval", () -> {
            long now = 1_700_000_000_000L;
            TestRunner.assertTrue(UpdateRules.shouldAutoCheck(0L, now), "never checked");
            TestRunner.assertFalse(UpdateRules.shouldAutoCheck(now - 60_000L, now), "checked 1 min ago");
            TestRunner.assertTrue(UpdateRules.shouldAutoCheck(now - UpdateRules.CHECK_INTERVAL_MS, now), "checked 24h ago");
        });
    }
}
