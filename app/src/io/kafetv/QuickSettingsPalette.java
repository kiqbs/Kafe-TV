package io.kafetv;

/**
 * Pure-Java Kafe visual identity color tokens and WCAG contrast helpers for QuickSettingsPanel.
 * Kept free of android.* imports so JVM unit tests in tools/check.sh can guard contrast regressions.
 */
final class QuickSettingsPalette {
    private QuickSettingsPalette() {}

    static final int TILE_COUNT = 9;

    // Surfaces (aligned with SettingsActivity Kafe identity)
    static final int INDIGO_TOP = 0xFF141933;
    static final int INDIGO_BOTTOM = 0xFF23284D;
    static final int LAV_TOP = 0xFFF4F5FA;
    static final int LAV_BOTTOM = 0xFFE3E5F1;
    static final int TILE_DARK = 0xFF2F3665;
    static final int TILE_LIGHT = 0xFFDFE2F2;

    // Accents & ink
    static final int CYAN = 0xFF48BFE3;
    static final int CYAN_LIGHT = 0xFF0E7FA8;
    static final int VIOLET = 0xFF6B7BB8;
    static final int LAVENDER_INK = 0xFFB8C1E0;
    static final int INK_LIGHT = 0xFF1D1D1F;
    static final int INK_DARK = 0xFFFFFFFF;

    // Per-tile accents in order: Theme, Sleep, AirPlay, Screensaver, Network, Bluetooth, Close Apps, TV Settings, Kafe Settings
    static final int[] ACCENT_DARK = {
        0xFFF47D42, // Theme (luminous orange)
        0xFF8F9CF0, // Sleep Timer (violet)
        0xFF48BFE3, // AirPlay (cyan)
        0xFFB6D94C, // Screensaver (cat-eye green)
        0xFF48BFE3, // Network (cyan)
        0xFF6BA0FF, // Bluetooth (blue)
        0xFFF47D42, // Close Apps (luminous orange)
        0xFF9FB0D0, // TV Settings (slate blue)
        0xFFF47D42, // Kafe TV Settings (luminous orange)
    };

    static final int[] ACCENT_LIGHT = {
        0xFFC8551E, // Theme
        0xFF4F58C2, // Sleep Timer
        0xFF0E7FA8, // AirPlay
        0xFF4F7A0A, // Screensaver
        0xFF0E7FA8, // Network
        0xFF1F5FD6, // Bluetooth
        0xFFC8551E, // Close Apps
        0xFF55658A, // TV Settings
        0xFFC8551E, // Kafe TV Settings
    };

    static int onActive(boolean night) {
        return night ? INDIGO_TOP : INK_DARK;
    }

    /** Relative luminance per WCAG 2.1 (opaque RGB channels). */
    static double luminance(int argb) {
        double r = linear(((argb >> 16) & 0xFF) / 255.0);
        double g = linear(((argb >> 8) & 0xFF) / 255.0);
        double b = linear((argb & 0xFF) / 255.0);
        return 0.2126 * r + 0.7152 * g + 0.0722 * b;
    }

    private static double linear(double c) {
        return c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }

    /** WCAG 2.1 contrast ratio between two opaque colors (1.0 .. 21.0). */
    static double contrast(int a, int b) {
        double la = luminance(a);
        double lb = luminance(b);
        if (la < lb) {
            double t = la;
            la = lb;
            lb = t;
        }
        return (la + 0.05) / (lb + 0.05);
    }
}
