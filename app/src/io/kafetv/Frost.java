package io.kafetv;

import android.graphics.BitmapShader;
import android.os.Build;

/** Isolates BitmapShader.setFilterMode (Android 13+) so callers still verify on Android 8 to 12. */
final class Frost {
    private Frost() {}

    static BitmapShader filter(BitmapShader s, int mode) {
        if (Build.VERSION.SDK_INT >= 33) s.setFilterMode(mode);
        return s;
    }
}
