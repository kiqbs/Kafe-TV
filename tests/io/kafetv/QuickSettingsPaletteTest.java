package io.kafetv;

/**
 * Unit tests for QuickSettingsPalette: verifies WCAG contrast ratios so monochrome
 * tile icons and active cyan labels stay clearly legible in both dark and light themes.
 */
final class QuickSettingsPaletteTest {
    static void runAll() {
        TestRunner.test("palette defines all 9 quick settings tiles", () -> {
            TestRunner.assertEquals(9, QuickSettingsPalette.TILE_COUNT, "tile count");
        });

        TestRunner.test("monochrome rest icons keep >= 4.5:1 contrast on rest tile", () -> {
            double darkCr = QuickSettingsPalette.contrast(
                    QuickSettingsPalette.restIcon(true), QuickSettingsPalette.TILE_DARK);
            double lightCr = QuickSettingsPalette.contrast(
                    QuickSettingsPalette.restIcon(false), QuickSettingsPalette.TILE_LIGHT);
            TestRunner.assertTrue(darkCr >= 4.5, "dark rest icon contrast=" + darkCr);
            TestRunner.assertTrue(lightCr >= 4.5, "light rest icon contrast=" + lightCr);
        });

        TestRunner.test("active cyan tiles keep >= 4.5:1 text and icon contrast in dark and light themes", () -> {
            double darkCr = QuickSettingsPalette.contrast(
                    QuickSettingsPalette.onActive(true), QuickSettingsPalette.activeFill(true));
            double lightCr = QuickSettingsPalette.contrast(
                    QuickSettingsPalette.onActive(false), QuickSettingsPalette.activeFill(false));
            TestRunner.assertTrue(darkCr >= 4.5, "dark active contrast=" + darkCr);
            TestRunner.assertTrue(lightCr >= 4.5, "light active contrast=" + lightCr);
        });

        TestRunner.test("rest tile text keeps >= 4.5:1 contrast", () -> {
            double darkTitle = QuickSettingsPalette.contrast(
                    QuickSettingsPalette.INK_DARK, QuickSettingsPalette.TILE_DARK);
            double darkSub = QuickSettingsPalette.contrast(
                    QuickSettingsPalette.LAVENDER_INK, QuickSettingsPalette.TILE_DARK);
            double lightTitle = QuickSettingsPalette.contrast(
                    QuickSettingsPalette.INK_LIGHT, QuickSettingsPalette.TILE_LIGHT);
            TestRunner.assertTrue(darkTitle >= 4.5, "dark title contrast=" + darkTitle);
            TestRunner.assertTrue(darkSub >= 4.5, "dark sub contrast=" + darkSub);
            TestRunner.assertTrue(lightTitle >= 4.5, "light title contrast=" + lightTitle);
        });
    }
}
