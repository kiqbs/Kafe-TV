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

        TestRunner.test("restoreAfterSearch returns to saved top tab and clamps if tabs shrank", () -> {
            HomeFocusRules.Move m = HomeFocusRules.restoreAfterSearch(
                    HomeFocusRules.Z_TOP, 0, true, 3, 0, 3, 5, 6, 4, 8);
            TestRunner.assertEquals(HomeFocusRules.Z_TOP, m.zone, "zone");
            TestRunner.assertEquals(0, m.index, "saved first tab");

            HomeFocusRules.Move clamped = HomeFocusRules.restoreAfterSearch(
                    HomeFocusRules.Z_TOP, 3, true, 2, 1, 3, 5, 6, 4, 8);
            TestRunner.assertEquals(HomeFocusRules.Z_TOP, clamped.zone, "clamped zone");
            TestRunner.assertEquals(1, clamped.index, "clamped to last available tab");
        });

        TestRunner.test("restoreAfterSearch restores saved top button or falls back to active tab", () -> {
            HomeFocusRules.Move btn = HomeFocusRules.restoreAfterSearch(
                    HomeFocusRules.Z_TOP, 5, true, 3, 1, 3, 5, 6, 4, 8);
            TestRunner.assertEquals(HomeFocusRules.Z_TOP, btn.zone, "button zone");
            TestRunner.assertEquals(5, btn.index, "saved top button index");

            HomeFocusRules.Move gone = HomeFocusRules.restoreAfterSearch(
                    HomeFocusRules.Z_TOP, 6, true, 3, 1, 2, 5, 6, 4, 8);
            TestRunner.assertEquals(HomeFocusRules.Z_TOP, gone.zone, "fallback zone");
            TestRunner.assertEquals(1, gone.index, "fallback active tab");
        });

        TestRunner.test("restoreAfterSearch never returns to search icon and falls back to active tab", () -> {
            HomeFocusRules.Move m = HomeFocusRules.restoreAfterSearch(
                    HomeFocusRules.Z_TOP, 8, true, 3, 2, 3, 5, 6, 4, 8);
            TestRunner.assertEquals(HomeFocusRules.Z_TOP, m.zone, "zone");
            TestRunner.assertEquals(2, m.index, "active tab fallback");
        });

        TestRunner.test("restoreAfterSearch restores cards or shelf with clamping and picksMode fallback", () -> {
            HomeFocusRules.Move card = HomeFocusRules.restoreAfterSearch(
                    HomeFocusRules.Z_CARDS, 2, true, 3, 0, 3, 5, 6, 4, 8);
            TestRunner.assertEquals(HomeFocusRules.Z_CARDS, card.zone, "card zone");
            TestRunner.assertEquals(2, card.index, "saved card index");

            HomeFocusRules.Move cardClamped = HomeFocusRules.restoreAfterSearch(
                    HomeFocusRules.Z_CARDS, 7, true, 3, 0, 3, 3, 6, 4, 8);
            TestRunner.assertEquals(HomeFocusRules.Z_CARDS, cardClamped.zone, "clamped card zone");
            TestRunner.assertEquals(2, cardClamped.index, "clamped to last card");

            HomeFocusRules.Move cardEmpty = HomeFocusRules.restoreAfterSearch(
                    HomeFocusRules.Z_CARDS, 0, true, 3, 1, 3, 0, 6, 4, 8);
            TestRunner.assertEquals(HomeFocusRules.Z_TOP, cardEmpty.zone, "empty cards falls back to top");
            TestRunner.assertEquals(1, cardEmpty.index, "empty cards falls back to active tab");

            HomeFocusRules.Move shelf = HomeFocusRules.restoreAfterSearch(
                    HomeFocusRules.Z_SHELF, 4, true, 3, 0, 3, 5, 6, 4, 8);
            TestRunner.assertEquals(HomeFocusRules.Z_SHELF, shelf.zone, "shelf zone");
            TestRunner.assertEquals(4, shelf.index, "saved shelf index");

            HomeFocusRules.Move shelfClamped = HomeFocusRules.restoreAfterSearch(
                    HomeFocusRules.Z_SHELF, 9, true, 3, 0, 3, 5, 4, 4, 8);
            TestRunner.assertEquals(HomeFocusRules.Z_SHELF, shelfClamped.zone, "clamped shelf zone");
            TestRunner.assertEquals(3, shelfClamped.index, "clamped to last shelf item");

            HomeFocusRules.Move noPicks = HomeFocusRules.restoreAfterSearch(
                    HomeFocusRules.Z_TOP, 0, false, 0, 0, 3, 0, 6, 4, 8);
            TestRunner.assertEquals(HomeFocusRules.Z_SHELF, noPicks.zone, "no picks falls back to shelf");
            TestRunner.assertEquals(0, noPicks.index, "no picks falls back to first shelf item");

            HomeFocusRules.Move unknown = HomeFocusRules.restoreAfterSearch(
                    -1, -1, true, 2, 5, 3, 5, 6, 4, 8);
            TestRunner.assertEquals(HomeFocusRules.Z_TOP, unknown.zone, "unknown zone falls back to top");
            TestRunner.assertEquals(1, unknown.index, "fallback clamps activeTab to last available tab");
        });
    }
}
