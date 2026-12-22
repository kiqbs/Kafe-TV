package io.kafetv;

/**
 * Pure-Java vertical D-pad navigation rules for the home screen, free of android.* imports so they can be
 * unit-tested on the JVM. Vertical transitions between horizontal strips always target index 0.
 */
final class HomeFocusRules {
    static final int Z_SHELF = 2, Z_DRAWER = 3, Z_TOP = 4, Z_CARDS = 5;

    private HomeFocusRules() {}

    static final class Move {
        final int zone;
        final int index;

        Move(int zone, int index) {
            this.zone = zone;
            this.index = index;
        }
    }

    /**
     * Resolves a vertical D-pad step ({@code dy > 0} down, {@code dy < 0} up) for the top bar, cards row, and shelf.
     * Returns {@code null} when no vertical transition is available in that direction.
     */
    static Move verticalMove(int zone, int dy, boolean picksMode, boolean hasCards,
                             boolean hasButtons, boolean topIsTabOrSearch, int activeTab, int settingsTopIndex) {
        if (dy == 0) return null;
        switch (zone) {
            case Z_TOP:
                if (dy > 0) {
                    if (!picksMode || !hasCards) return new Move(Z_SHELF, 0);
                    return new Move(Z_CARDS, 0);
                }
                if (topIsTabOrSearch && hasButtons) return new Move(Z_TOP, settingsTopIndex);
                return null;
            case Z_CARDS:
                if (dy < 0) return new Move(Z_TOP, activeTab);
                return new Move(Z_SHELF, 0);
            case Z_SHELF:
                if (dy > 0) return null;
                if (!picksMode) return hasButtons ? new Move(Z_TOP, settingsTopIndex) : null;
                if (!hasCards) return new Move(Z_TOP, activeTab);
                return new Move(Z_CARDS, 0);
            default:
                return null;
        }
    }
}
