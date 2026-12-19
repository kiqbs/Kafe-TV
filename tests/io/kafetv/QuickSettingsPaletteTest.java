package io.kafetv;

/**
 * Unit tests for QuickSettingsPalette: verifies WCAG contrast ratios so tile icons
 * and active labels stay clearly legible in both dark and light themes.
 */
final class QuickSettingsPaletteTest {
    static void runAll() {
        TestRunner.test("palette arrays cover all 9 quick settings tiles", () -> {
            TestRunner.assertEquals(QuickSettingsPalette.TILE_COUNT, QuickSettingsPalette.ACCENT_DARK.length, "dark accents");
            TestRunner.assertEquals(QuickSettingsPalette.TILE_COUNT, QuickSettingsPalette.ACCENT_LIGHT.length, "light accents");
        });

        TestRunner.test("tile accents keep >= 3:1 icon contrast on rest tile", () -> {
            for (int i = 0; i < QuickSettingsPalette.TILE_COUNT; i++) {
                double darkCr = QuickSettingsPalette.contrast(
                        QuickSettingsPalette.ACCENT_DARK[i], QuickSettingsPalette.TILE_DARK);
                double lightCr = QuickSettingsPalette.contrast(
                        QuickSettingsPalette.ACCENT_LIGHT[i], QuickSettingsPalette.TILE_LIGHT);
                TestRunner.assertTrue(darkCr >= 3.0, "dark accent " + i + " contrast=" + darkCr);
                TestRunner.assertTrue(lightCr >= 3.0, "light accent " + i + " contrast=" + lightCr);
            }
        });

        TestRunner.test("active tiles keep legible text contrast in dark and light themes", () -> {
            for (int i = 0; i < QuickSettingsPalette.TILE_COUNT; i++) {
                double darkCr = QuickSettingsPalette.contrast(
                        QuickSettingsPalette.onActive(true), QuickSettingsPalette.ACCENT_DARK[i]);
                double lightCr = QuickSettingsPalette.contrast(
                        QuickSettingsPalette.onActive(false), QuickSettingsPalette.ACCENT_LIGHT[i]);
                TestRunner.assertTrue(darkCr >= 4.5, "dark active " + i + " contrast=" + darkCr);
                TestRunner.assertTrue(lightCr >= 4.0, "light active " + i + " contrast=" + lightCr);
            }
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
