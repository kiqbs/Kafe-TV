package io.kafetv;

final class HomeFocusRulesTest {
    static void runAll() {
        TestRunner.test("down from top buttons (gear) lands on first card when cards exist", () -> {
            HomeFocusRules.Move m = HomeFocusRules.verticalMove(
                    HomeFocusRules.Z_TOP, 1, true, true, true, false, 1, 6);
            TestRunner.assertNotNull(m, "move should not be null");
            TestRunner.assertEquals(HomeFocusRules.Z_CARDS, m.zone, "target zone");
            TestRunner.assertEquals(0, m.index, "must focus first card");
        });

        TestRunner.test("down from top tabs or search lands on first card when cards exist", () -> {
            HomeFocusRules.Move m = HomeFocusRules.verticalMove(
                    HomeFocusRules.Z_TOP, 1, true, true, true, true, 2, 6);
            TestRunner.assertNotNull(m, "move should not be null");
            TestRunner.assertEquals(HomeFocusRules.Z_CARDS, m.zone, "target zone");
            TestRunner.assertEquals(0, m.index, "must focus first card");
        });

        TestRunner.test("down from top lands on first shelf item when no cards or not picks mode", () -> {
            HomeFocusRules.Move noCards = HomeFocusRules.verticalMove(
                    HomeFocusRules.Z_TOP, 1, true, false, true, false, 0, 6);
            TestRunner.assertNotNull(noCards, "noCards move should not be null");
            TestRunner.assertEquals(HomeFocusRules.Z_SHELF, noCards.zone, "noCards zone");
            TestRunner.assertEquals(0, noCards.index, "noCards must focus first shelf item");

            HomeFocusRules.Move clockMode = HomeFocusRules.verticalMove(
                    HomeFocusRules.Z_TOP, 1, false, false, true, false, 0, 6);
            TestRunner.assertNotNull(clockMode, "clockMode move should not be null");
            TestRunner.assertEquals(HomeFocusRules.Z_SHELF, clockMode.zone, "clockMode zone");
            TestRunner.assertEquals(0, clockMode.index, "clockMode must focus first shelf item");
        });

        TestRunner.test("down from cards always lands on first shelf item", () -> {
            HomeFocusRules.Move m = HomeFocusRules.verticalMove(
                    HomeFocusRules.Z_CARDS, 1, true, true, true, false, 1, 6);
            TestRunner.assertNotNull(m, "move should not be null");
            TestRunner.assertEquals(HomeFocusRules.Z_SHELF, m.zone, "target zone");
            TestRunner.assertEquals(0, m.index, "must focus first shelf item");
        });

        TestRunner.test("up from shelf lands on first card when cards exist", () -> {
            HomeFocusRules.Move m = HomeFocusRules.verticalMove(
                    HomeFocusRules.Z_SHELF, -1, true, true, true, false, 2, 6);
            TestRunner.assertNotNull(m, "move should not be null");
            TestRunner.assertEquals(HomeFocusRules.Z_CARDS, m.zone, "target zone");
            TestRunner.assertEquals(0, m.index, "must focus first card");
        });

        TestRunner.test("up from shelf without cards focuses active tab or settings", () -> {
            HomeFocusRules.Move picksNoCards = HomeFocusRules.verticalMove(
                    HomeFocusRules.Z_SHELF, -1, true, false, true, false, 2, 6);
            TestRunner.assertNotNull(picksNoCards, "picksNoCards move");
            TestRunner.assertEquals(HomeFocusRules.Z_TOP, picksNoCards.zone, "picksNoCards zone");
            TestRunner.assertEquals(2, picksNoCards.index, "picksNoCards active tab");

            HomeFocusRules.Move clockMode = HomeFocusRules.verticalMove(
                    HomeFocusRules.Z_SHELF, -1, false, false, true, false, 0, 6);
            TestRunner.assertNotNull(clockMode, "clockMode move");
            TestRunner.assertEquals(HomeFocusRules.Z_TOP, clockMode.zone, "clockMode zone");
            TestRunner.assertEquals(6, clockMode.index, "clockMode settings index");

            HomeFocusRules.Move clockNoButtons = HomeFocusRules.verticalMove(
                    HomeFocusRules.Z_SHELF, -1, false, false, false, false, 0, 6);
            TestRunner.assertNull(clockNoButtons, "clockMode with no buttons returns null");
        });

        TestRunner.test("up from cards focuses active tab and up from tabs focuses settings", () -> {
            HomeFocusRules.Move fromCards = HomeFocusRules.verticalMove(
                    HomeFocusRules.Z_CARDS, -1, true, true, true, false, 1, 6);
            TestRunner.assertNotNull(fromCards, "fromCards move");
            TestRunner.assertEquals(HomeFocusRules.Z_TOP, fromCards.zone, "fromCards zone");
            TestRunner.assertEquals(1, fromCards.index, "fromCards active tab");

            HomeFocusRules.Move fromTab = HomeFocusRules.verticalMove(
                    HomeFocusRules.Z_TOP, -1, true, true, true, true, 1, 6);
            TestRunner.assertNotNull(fromTab, "fromTab move");
            TestRunner.assertEquals(HomeFocusRules.Z_TOP, fromTab.zone, "fromTab zone");
            TestRunner.assertEquals(6, fromTab.index, "fromTab settings index");

            HomeFocusRules.Move fromGear = HomeFocusRules.verticalMove(
                    HomeFocusRules.Z_TOP, -1, true, true, true, false, 1, 6);
            TestRunner.assertNull(fromGear, "up from gear returns null");
        });

        TestRunner.test("no-op and drawer-delegated moves return null", () -> {
            TestRunner.assertNull(
                    HomeFocusRules.verticalMove(HomeFocusRules.Z_TOP, 0, true, true, true, false, 0, 6),
                    "dy == 0 returns null");
            TestRunner.assertNull(
                    HomeFocusRules.verticalMove(HomeFocusRules.Z_SHELF, 1, true, true, true, false, 0, 6),
                    "down from shelf delegates to drawer");
            TestRunner.assertNull(
                    HomeFocusRules.verticalMove(HomeFocusRules.Z_DRAWER, -1, true, true, true, false, 0, 6),
                    "drawer zone is handled outside verticalMove");
        });
    }
}
