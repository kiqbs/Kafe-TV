package io.kafetv;

import android.util.Log;

/** The app's log (adb logcat -s KafeTV). Never logs keys. */
final class AppLog {
    private AppLog() {}

    static void w(String message) {
        Log.i("KafeTV", message);
    }
}
