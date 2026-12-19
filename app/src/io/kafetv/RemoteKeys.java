package io.kafetv;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.view.KeyEvent;

/**
 * The remote's app buttons on TCL TVs. The stock home screen opens the apps for Netflix, YouTube and Prime (and TCL
 * Channel); with it off, the keys still arrive, so we open the app the person picked (Settings > Remote Buttons).
 * Disney and Globoplay are opened by the system itself, so they are not listed. The YouTube button (BUTTON_3) never
 * reaches an app's window; only the accessibility service's key filter (RemoteKeyService) sees it.
 * On Vestel TVs and Formovie (Xiaomi) projectors only the Netflix button is ours: the system opens Netflix itself (a
 * global key, after the filter).
 * On KTC TVs (NextStar) only the Tabii button is ours, a global key too: the TV's hot-key receiver opens Tabii with it.
 * On Sony TVs, the app buttons (and the Google Play button of older remotes) are global keys for Sony's own receiver;
 * the filter sees them first, the same way.
 * On Xiaomi TVs whose remote has no Home button, its Mi button is BUTTON_4, a global key that Xiaomi's GlobalKeyReceiver
 * (partnercustomizer) turns into PatchWall. The filter sees it first, and by default it opens the home screen.
 * On Xiaomi TVs the YouTube button is ours too: BUTTON_3, a global key for the stock home screen (launcherx), which
 * Kafe TV turns off. So is the PatchWall button (BUTTON_5, which that receiver would open PatchWall with); Netflix
 * goes to the receiver, which stays on. Their remote sends one press as a burst of presses: the app opens once.
 * On Xiaomi TVs sold in Russia, the Okko, VK, Rutube, KION, Wink and IVI buttons are global keys too, for Xiaomi's
 * hot-key receiver (partnercustomizer's GlobalKeyReceiver).
 * On Hisense TVs, the Prime Video, YouTube, Disney+, All Apps, Settings (gear) and profile buttons go to Google TV's
 * home app, which Kafe TV mode turns off: without the filter they do nothing. Netflix stays with the system.
 */
final class RemoteKeys {
    private RemoteKeys() {}

    private static final RemoteKeyRules.Profile PROFILE =
            RemoteKeyRules.Profile.detect(Build.MANUFACTURER, Build.BRAND, Build.MODEL, Build.VERSION.SDK_INT);

    static final boolean TCL = PROFILE.tcl, VESTEL = PROFILE.vestel, KTC = PROFILE.ktc, SONY = PROFILE.sony,
            FORMOVIE = PROFILE.formovie, HISENSE = PROFILE.hisense, DCOLOR = PROFILE.dcolor;
    static final boolean XIAOMI_PATCHWALL_ONLY = PROFILE.xiaomiPatchwallOnly;
    static final boolean XIAOMI = PROFILE.xiaomi;
    static final boolean STEM_NETFLIX = PROFILE.stemNetflix;
    static final boolean FILTER_SAFE = PROFILE.filterSafe;

    private static int lastKey;
    private static long lastDown;

    static boolean supported() {
        return PROFILE.supported;
    }

    /** The key service is on only where the filter is safe, and while a button opens something (else it has no work). */
    static boolean serviceWanted() {
        if (!supported() || !FILTER_SAFE) return false;
        for (int key : Prefs.KEYS) if (!Prefs.keyApp(key).isEmpty()) return true;
        return false;
    }

    /** Opens the app for this key on its first press. True if the key is ours and in use (it is then consumed). */
    static boolean onKey(Context c, KeyEvent e) {
        if (!supported()) return false;
        // BUTTON_3 is also a game controller's button: keys from a gamepad or a joystick are left alone.
        if (RemoteKeyRules.isGamepadOrJoystick(e.getSource())) return false;
        int keyCode = RemoteKeyRules.normalizeKeyCode(PROFILE, e.getKeyCode(), e.getScanCode());
        boolean ours = false;
        for (int key : Prefs.KEYS) ours |= key == keyCode;
        if (!ours) return false;
        String pkg = Prefs.keyApp(keyCode);
        if (pkg.isEmpty()) return false;   // "Nothing": the key goes on as if we weren't here
        if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) {
            // Only on Xiaomi, where the bursts are: everywhere else a second press opens the app again, as before.
            boolean burst = RemoteKeyRules.isBurst(PROFILE, keyCode, lastKey, e.getEventTime(), lastDown);
            lastKey = keyCode;
            lastDown = e.getEventTime();
            if (burst) return true;
            // Our own package means the home screen in use (Xiaomi's Mi button): ours, or the TV's own after the
            // watchdog handed it back. Not the settings app our launcher icon opens.
            Intent intent = pkg.equals(HomeMode.PKG) || pkg.equals(Prefs.ALL_APPS)
                    ? new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                    : launchIntent(c.getPackageManager(), pkg);
            if (pkg.equals(Prefs.ALL_APPS)) intent.putExtra(HomeActivity.EXTRA_ALL_APPS, true);
            AppLog.w("remote key " + e.getKeyCode() + " -> " + pkg + (intent == null ? " (not installed)" : ""));
            if (intent != null) c.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }
        return true;
    }

    /** The app's TV launcher, or its plain one (kept here, not in HomeApps, so the key process stays small). */
    private static Intent launchIntent(PackageManager pm, String pkg) {
        Intent intent = pm.getLeanbackLaunchIntentForPackage(pkg);
        return intent != null ? intent : pm.getLaunchIntentForPackage(pkg);
    }
}
