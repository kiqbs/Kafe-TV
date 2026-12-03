package io.kafetv;

import android.app.Application;

import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;

/** Gives Prefs a context in every process and pre-warms the home screen's initial art in :home. */
public class App extends Application {
    @Override public void onCreate() {
        super.onCreate();
        Prefs.init(this);
        Place.init(this);
        if (!isHomeProcess()) return;
        if (Prefs.topContent().equals(Prefs.TOP_NONE) || !Recs.hasKey(this)) {
            Photos.warmClock(this, HomeData.get(this).isNight(System.currentTimeMillis()));
        } else {
            Recs.get(this).warmInitial();
        }
    }

    /** True only in the :home process so :keys, :sleep and ModeJob don't warm UI bitmaps. */
    private static boolean isHomeProcess() {
        try (FileInputStream in = new FileInputStream("/proc/self/cmdline")) {
            byte[] buf = new byte[128];
            int n = in.read(buf);
            if (n <= 0) return true;
            int end = 0;
            while (end < n && buf[end] != 0) end++;
            return new String(buf, 0, end, StandardCharsets.US_ASCII).endsWith(":home");
        } catch (Exception e) {
            return true;
        }
    }
}
