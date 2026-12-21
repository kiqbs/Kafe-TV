package io.kafetv;

import android.content.Context;
import android.os.Build;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Original ⇄ Kafe TV. "free": our home screen and screensaver, and the apps in the lists below turned off
 * (pm disable-user: still installed, back with one button). "original": everything as it came from the factory.
 *
 * It all goes through the TV's own ADB (Adb, 127.0.0.1:5555), which you allow once on the TV. The switches run as
 * background jobs (ModeJob) in the main process; the settings screen (the :home process) asks for them and follows the
 * state file. Only the TV itself asks for switches: nothing here listens to the network.
 */
final class HomeMode {
    private HomeMode() {}

    static final String PKG = HomeModeRules.PKG;
    static final String HOME_ACTIVITY = PKG + "/" + PKG + ".HomeActivity";
    static final String SETTINGS_ACTIVITY = PKG + "/" + PKG + ".SettingsActivity";
    /** Our screensaver: on Android 11 to 12L the copy that runs in the main process (ScreensaverAlone, #10). */
    private static final boolean DREAM_ALONE = Build.VERSION.SDK_INT >= 30 && Build.VERSION.SDK_INT <= 32;
    static final String DREAM = PKG + "/" + PKG + (DREAM_ALONE ? ".ScreensaverAlone" : ".Screensaver");
    /** The other copy: an update (ours or the TV's) moves the setting from it, without a notice. */
    private static final String OTHER_DREAM = PKG + "/" + PKG + (DREAM_ALONE ? ".Screensaver" : ".ScreensaverAlone");
    static final String FREE = "free", ORIGINAL = "original";

    /**
     * Fire TV (Fire OS): Amazon's launcher keeps the Home button (`priority=950` on `CATEGORY_HOME`), so the switch
     * refuses Kafe TV mode while Original and the watchdog still run.
     */
    static final boolean AMAZON = HomeModeRules.isAmazon(Build.MANUFACTURER, Build.BRAND);

    static final String TV_LAUNCHER = HomeModeRules.TV_LAUNCHER;
    static final String TV_RECOMMENDATIONS = HomeModeRules.TV_RECOMMENDATIONS;
    static final String GOOGLE_HOME = HomeModeRules.GOOGLE_HOME;
    static final String GOOGLE_SETUP = HomeModeRules.GOOGLE_SETUP;
    static final String JM_LAUNCHER = HomeModeRules.JM_LAUNCHER, JM_HOME = HomeModeRules.JM_HOME;
    static final String HTC_HOME = HomeModeRules.HTC_HOME;

    static final String[] DEBLOAT = HomeModeRules.DEBLOAT;
    static final String[] ASSISTANT = HomeModeRules.ASSISTANT;

    private static boolean mayTurnOff(String pkg) {
        return HomeModeRules.mayTurnOff(pkg);
    }

    /**
     * Of these, the ones the TV still needs, whatever they look like: the software under its inputs (they ask for
     * TV_INPUT_HARDWARE; off, HDMI shows "No signal" and only a full restore brought it back, CleanYourTV #321), and
     * the receiver of the remote's Input key and Bluetooth pairing (fusion.android.tv.demo on several MediaTek boards).
     * null when the check didn't finish: then none of them goes off this time.
     */
    private static Set<String> neededByTv(Adb adb, Set<String> pkgs) throws IOException {
        if (pkgs.isEmpty()) return new HashSet<>();
        // Only the package's own requested permissions: a shared user's would match by mistake. A line per package keeps
        // the connection's read timeout from running out on a slow TV. A dump that doesn't name the package counts as
        // "couldn't check": after a hang Android turns every dumpsys off ("Service dumps disabled due to hung system
        // process.", #246), and an empty answer must not read as "nothing needed".
        String out = adb.shell("for p in " + String.join(" ", sorted(pkgs)) + "; do d=\"$(dumpsys package $p)\"; "
                + "if ! printf '%s\\n' \"$d\" | grep -q -F \"Package [$p]\"; then echo \"unknown $p\"; "
                + "elif printf '%s\\n' \"$d\" | sed -n -r '/requested permissions:/,/(install|runtime) permissions:|User [0-9]+:/p'"
                + " | grep -q TV_INPUT_HARDWARE || printf '%s\\n' \"$d\" | grep -q -E 'TV_INPUT_BUTTON|CONNECT_INPUT|AddAccessory';"
                + " then echo \"keep $p\"; else echo \"- $p\"; fi; done; echo checked");
        Set<String> keep = HomeModeRules.parseNeededByTv(out);
        if (keep == null) return null;
        if (!keep.isEmpty()) AppLog.w("kept on, the TV's inputs or remote need them: " + String.join(", ", sorted(keep)));
        return keep;
    }

    /** One switch at a time (jobs can overlap: a boot check and a button press). */
    private static final Object RUN = new Object();
    private static final Object FILE_LOCK = new Object();

    // MARK: - Requests (from any process)

    /** Asks the main process to switch (the settings screen calls this). */
    static void request(Context c, String mode) {
        // Back to Kafe TV before Original's revoke ran: it would stop the app mid-switch, and isn't wanted any more.
        if (FREE.equals(mode)) ModeJob.cancel(c, ModeJob.REVOKE_WATCH);
        ModeJob.schedule(c, ModeJob.APPLY, mode, 0);
    }

    /** Our home screen crashed 3 times in 5 minutes: give the home screen back to the TV's own (asked by :home). */
    static void requestRevertHome(Context c) {
        ModeJob.schedule(c, ModeJob.REVERT, null, 0);
    }

    /** After the TV boots (and after a TV update): wait for the system to settle and check Kafe TV mode. */
    static void bootCheck(Context c) {
        if (AMAZON) return;
        ensureRemoteService(c, 30_000);
        ModeJob.schedule(c, ModeJob.VERIFY, null, 45_000);
    }

    /** After an update of this app: complete Kafe TV mode if anything is missing. */
    static void verify(Context c) {
        ModeJob.schedule(c, ModeJob.VERIFY, null, 0);
    }

    /**
     * The remote's app buttons (RemoteKeys) need an accessibility service that only filters those keys. It is on only
     * on TCL, Vestel, KTC, Sony, Xiaomi and Hisense TVs (and Formovie projectors) in Kafe TV mode, and goes off with Original. Android turns it off when this app is updated, so the
     * boot check and an update turn it back on. A change in Remote Buttons asks again: with every button on Nothing,
     * and on TCL's Android 11, it goes off (RemoteKeys.serviceWanted).
     */
    static void ensureRemoteService(Context c, long delayMs) {
        if (RemoteKeys.supported()) ModeJob.schedule(c, ModeJob.REMOTE, null, delayMs);
    }

    static void ensureRemoteServiceNow(Context app) {
        if (!RemoteKeys.supported() || !FREE.equals(state(app).optString("mode"))) return;
        try (Adb adb = Adb.connect(app, 10_000, null)) {
            remoteService(app, adb, RemoteKeys.serviceWanted());
        } catch (IOException e) {
            AppLog.w("remote buttons service: " + e.getMessage());
        }
    }

    private static final String REMOTE_SERVICE = PKG + "/" + PKG + ".RemoteKeyService";
    private static final Pattern SERVICE = HomeModeRules.SERVICE;
    private static final Pattern COMPONENT = HomeModeRules.COMPONENT;

    /** Adds ours to the enabled accessibility services (keeping the others, like TalkBack), or takes it out. */
    private static void remoteService(Context c, Adb adb, boolean on) throws IOException {
        String current = adb.shell("settings get secure enabled_accessibility_services").trim();
        if (current.equals("null")) current = "";
        List<String> others = new ArrayList<>();
        for (String one : current.split(":")) {
            if (one.isEmpty() || one.equals(REMOTE_SERVICE)) continue;
            // Only plain component names go back into the shell command; anything else is left alone.
            if (!SERVICE.matcher(one).matches()) {
                AppLog.w("accessibility services left as they are: unexpected entry");
                return;
            }
            others.add(one);
        }
        if (on == current.contains(REMOTE_SERVICE)) return;
        List<String> list = new ArrayList<>(others);
        if (on) {
            JSONObject s = state(c);
            try { s.put("accessibilityWasOff", !"1".equals(adb.shell("settings get secure accessibility_enabled").trim())); }
            catch (JSONException ignored) {}
            save(c, s);
            list.add(REMOTE_SERVICE);
        }
        adb.shell(list.isEmpty() ? "settings delete secure enabled_accessibility_services"
                : "settings put secure enabled_accessibility_services '" + String.join(":", list) + "'");
        if (on) adb.shell("settings put secure accessibility_enabled 1");
        else if (list.isEmpty() && state(c).optBoolean("accessibilityWasOff")) adb.shell("settings put secure accessibility_enabled 0");
        AppLog.w("remote buttons service " + (on ? "on" : "off"));
    }

    private static final String NOW_PLAYING = PKG + "/" + PKG + ".NowPlaying";

    /**
     * Home Settings' Now Playing widget reads what apps play through our notification listener, which could read every
     * notification (ours never does): it's allowed only while the widget is on, in Kafe TV mode, and taken back when
     * the widget goes off, by Original and by the watchdog's revert. Asked when the widget changes and by a screen that
     * finds it on but not allowed; this process sets it to what the widget says at that moment, so the order the
     * requests run in doesn't matter.
     */
    static void nowPlayingAccess(Context c) {
        ModeJob.schedule(c, ModeJob.PLAYING, null, 0);
    }

    static void nowPlayingAccessNow(Context app) {
        synchronized (RUN) {   // after a switch or a revert, never in the middle of one
            JSONObject s = state(app);
            if (!FREE.equals(s.optString("mode")) || s.optBoolean("homeReverted")) return;   // they took it back
            try (Adb adb = Adb.connect(app, 10_000, null)) {
                nowPlaying(app, adb, nowPlayingOn());
            } catch (IOException e) {
                AppLog.w("now playing: " + e.getMessage());   // ADB didn't answer: asked again next time, not refused
            }
        }
    }

    /** The widget as Home Settings (:home) saved it. */
    private static boolean nowPlayingOn() {
        Prefs.reload();
        return Prefs.nowPlaying();
    }

    /** Allows our listener and proves it took (refused, the widget's row shows Unavailable), or takes it back. */
    private static void nowPlaying(Context c, Adb adb, boolean on) throws IOException {
        String out = adb.shell("cmd notification " + (on ? "allow_listener " : "disallow_listener ") + NOW_PLAYING).trim();
        AppLog.w("now playing " + (on ? "on" : "off") + (out.isEmpty() ? "" : ": " + out));
        if (!on) {
            Capabilities.forget(c, Capabilities.LISTENER);   // tried again when it's next turned on
            return;
        }
        boolean works = NowPlaying.allowed(c);
        for (int i = 0; i < 5 && !works; i++) {   // the system can take a moment to see it
            SystemClock.sleep(200);
            works = NowPlaying.allowed(c);
        }
        Capabilities.prove(c, Capabilities.LISTENER, works);
    }

    // MARK: - Switches (main process, from ModeJob)

    static void applyNow(Context c, String mode) {
        synchronized (RUN) {
            if (FREE.equals(mode)) applyFree(c); else applyOriginal(c);
        }
    }

    private static void applyFree(Context c) {
        JSONObject s = state(c);
        if (AMAZON) {
            done(c, Ui.tr("On Fire TV the Home button belongs to Amazon's home screen. Kafe TV stays an app here: open it from your apps."));
            return;
        }
        // Kalley 43G200 turns Google TV's setup app back on at every start: without its home screen the next start
        // looped at the logo, and that TV only came back with a USB reflash (CleanYourTV, examples/kalley-43g200).
        if ("R3_GTV".equals(Build.DEVICE)) {
            done(c, Ui.tr("On this TV model, switching the home screen kept a TV from starting. Kafe TV stays an app here: open it from your apps."));
            return;
        }
        try (Adb adb = connect(c, s)) {
            // The TV's own home screen and screensaver, recorded once (before ours replace them) so "original" restores
            // exactly what was there, on any brand.
            String home = originalHome(s);
            if (home.isEmpty() || home.startsWith(PKG + "/")) {
                String found = currentHome(adb);
                home = found != null ? realHome(found) : "";
                if (home.isEmpty()) AppLog.w("original home screen not recorded (HOME resolves to \"" + homeHolder(adb) + "\"): Original will pick the TV's own");
            }
            String dream = originalDream(s);
            if (dream.isEmpty()) dream = defaultDream(adb);
            JSONObject latest = state(c);
            latest.put("originalHome", home).put("originalDream", dream);
            String saver = adb.shell("settings get secure screensaver_components").trim();
            if (!saver.contains(PKG + "/")) latest.put("originalScreensaver", safeComponents(saver));
            boolean jm = hasJm(adb);
            String jmBefore = jm ? jmHome(adb) : "";
            if (jm && !jmBefore.equals(PKG)) latest.put("originalJmHome", jmBefore.matches("[\\w.]*") ? jmBefore : "");
            save(c, latest);
            // Turning off an app makes Android delete the Wi-Fi networks it saved (#14), and Original can't bring them
            // back. The TV's first setup usually saved the network: then stop here, before anything changes.
            Set<String> owners = wifiOwners(adb);
            if (owners == null) {
                // Nobody can tell who saved the networks: on Wi-Fi, stop before anything changes.
                if (!"0".equals(adb.shell("settings get global wifi_on").trim())) {
                    throw new IOException(Ui.tr("I couldn't check which app saved the Wi-Fi, so nothing changed. Try again in a minute."));
                }
                owners = new HashSet<>();
            }
            boolean setupHome = setupIsHome(adb);
            if ((setupHome && owners.contains(GOOGLE_SETUP)) || owners.contains(packageOf(home))) {
                throw new IOException(Ui.tr("the TV's first setup saved the Wi-Fi, and turning it off would erase those networks. "
                        + "In Settings → Network & Internet, forget the network and connect again (networks out of range don't "
                        + "show there: Claude Code can remove them from your computer), then try once more."));
            }
            if (metrics(latest, ORIGINAL) == null && !home.isEmpty()) {
                putMetric(c, ORIGINAL, "at", System.currentTimeMillis());   // first: a retry after TCL's TGuard killed the job skips it (#277)
                busy(c, Ui.tr("Measuring the original home screen…"));
                measure(c, adb, ORIGINAL, true);
            }
            busy(c, Ui.tr("Switching the home screen and screensaver…"));
            Watchdog.clear(c);
            check(adb.shell("cmd package set-home-activity " + HOME_ACTIVITY), "Success",
                    Ui.tr("Android didn't accept the new home screen"));
            if (Config.SCREENSAVER) adb.shell("settings put secure screensaver_components " + DREAM);
            boolean jmOurs = !jm || setJmHome(adb, PKG);
            if (!jmOurs) AppLog.w("JmLauncher keeps the Home button: " + JM_HOME + " didn't take");
            JSONObject started = state(c);
            started.put("mode", FREE).put("homeReverted", false).put("setupHome", setupHome);
            save(c, started);
            List<String> targets = targets(home, dream, setupHome);
            Set<String> disabled = new HashSet<>(stringList(state(c), "disabled"));
            Set<String> present = packages(adb, "");
            Set<String> keptOff = new HashSet<>(stringList(state(c), "keptOff"));
            // Off now and not on our list: the person turned it off, unless an earlier install of Kafe TV did (its
            // list lives in the TV's settings too, since an uninstall erases our state file).
            Set<String> ours = recorded(adb);
            Set<String> offNow = packages(adb, "-d");
            // A reinstall starts from a fresh state: only the TV's record knows what an older version turned off that's
            // no longer on the list. One that won't turn on stays recorded, so Original tries again.
            disabled.addAll(offTheList(adb, ours, offNow, packageOf(home)));
            for (String pkg : offNow) {
                if (targets(home, dream, true).contains(pkg) && !disabled.contains(pkg) && !ours.contains(pkg)) keptOff.add(pkg);
            }
            keptOff.removeAll(ours);
            JSONObject before = state(c);
            before.put("keptOff", new JSONArray(sorted(keptOff)));
            save(c, before);
            Set<String> candidates = new HashSet<>();
            for (String pkg : targets) if (present.contains(pkg) && mayTurnOff(pkg)) candidates.add(pkg);
            Set<String> needed = neededByTv(adb, candidates);
            if (needed == null) {
                AppLog.w("couldn't check what the TV's inputs need: nothing goes off this time");
                needed = candidates;
            }
            String homePkg = packageOf(home);
            boolean setupOn = setupHome && present.contains(GOOGLE_SETUP) && !keptOff.contains(GOOGLE_SETUP);
            int done = 0;
            for (String pkg : targets) {
                done++;
                busy(c, Ui.trf("Turning off apps ({done}/{total})…", "done", done, "total", targets.size()));
                if (!candidates.contains(pkg) || needed.contains(pkg) || owners.contains(pkg) || keptOff.contains(pkg)) continue;
                // The TV's home screen only once Google TV's setup app is off: its recovery screen would take Home.
                if (pkg.equals(homePkg) && setupOn) {
                    AppLog.w("kept the TV's home screen on: Google TV's setup app is still on");
                    continue;
                }
                if (pkg.equals(HTC_HOME) && !jmOurs) continue;
                String out = adb.shell("pm disable-user --user 0 " + pkg);
                if (out.contains("disabled-user")) {
                    if (pkg.equals(GOOGLE_SETUP)) setupOn = false;
                    disabled.add(pkg);
                    JSONObject now = state(c);
                    now.put("disabled", new JSONArray(sorted(disabled)));
                    save(c, now);
                } else {
                    AppLog.w("could not turn off " + pkg + ": " + out.trim());
                }
            }
            record(adb, disabled);
            s = state(c);
            s.put("mode", FREE).put("since", System.currentTimeMillis()).put("homeReverted", false)
                    .put("disabled", new JSONArray(sorted(disabled))).put("setupHome", setupHome);
            save(c, s);
            if (RemoteKeys.supported()) {
                try {
                    remoteService(c, adb, RemoteKeys.serviceWanted());
                } catch (IOException e) {
                    AppLog.w("remote buttons service: " + e.getMessage());
                }
            }
            Prefs.reload();
            if (!WatchNext.allowed(c) && Prefs.topContent().equals(Prefs.TOP_PICKS)) {
                adb.shell("pm grant " + PKG + " " + WatchNext.PERMISSION);
            }
            notice(c, Ui.trf("Kafe TV is on: new home screen and screensaver, {n} apps turned off.", "n", disabled.size()));
            busy(c, Ui.tr("Measuring Kafe TV…"));
            measure(c, adb, FREE, false);
            done(c, null);
            homeAfter(adb);
            ModeJob.schedule(c, ModeJob.MEMORY, FREE, 120_000);
        } catch (Exception e) {
            done(c, Ui.trf("Couldn't turn on Kafe TV: {error}", "error", e.getMessage()));
        }
    }

    private static void applyOriginal(Context c) {
        JSONObject s = state(c);
        try (Adb adb = connect(c, s)) {
            busy(c, Ui.tr("Turning the apps back on…"));
            String home = originalHome(s);
            Set<String> toEnable = new HashSet<>(stringList(s, "disabled"));
            for (String pkg : targets(home, originalDream(s), true)) {
                if (!Arrays.asList(DEBLOAT).contains(pkg) && !Arrays.asList(ASSISTANT).contains(pkg)) toEnable.add(pkg);
            }
            toEnable.removeAll(stringList(s, "keptOff"));
            Set<String> present = packages(adb, "");
            // The TV's home screen first and Google TV's setup app last, after the home screen is back: alone, its
            // recovery screen would take the Home button.
            boolean setupBack = toEnable.remove(GOOGLE_SETUP) && packages(adb, "-d").contains(GOOGLE_SETUP);
            List<String> order = sorted(toEnable);
            String homePkg = packageOf(home);
            if (order.remove(homePkg)) order.add(0, homePkg);
            int done = 0;
            List<String> failed = new ArrayList<>();
            for (String pkg : order) {
                done++;
                busy(c, Ui.trf("Turning apps back on ({done}/{total})…", "done", done, "total", order.size()));
                if (!present.contains(pkg)) continue;
                // Checked: whatever didn't come back stays on the list (and in the notice); nothing disappears silently.
                String out = adb.shell("pm enable " + pkg);
                if (!out.contains("new state: enabled")) failed.add(pkg);
            }
            busy(c, Ui.tr("Restoring the original home screen…"));
            boolean homeOk = restoreHome(adb, home);
            if (hasJm(adb) && !setJmHome(adb, s.optString("originalJmHome", ""))) homeOk = false;
            if (setupBack) {
                if (homeOk && adb.shell("pm enable " + GOOGLE_SETUP).contains("new state: enabled")) {
                    homeOk = restoreHome(adb, home);    // a new home screen candidate can drop the default one
                } else {
                    failed.add(GOOGLE_SETUP);
                }
            }
            record(adb, new HashSet<>(failed));
            restoreScreensaver(adb, s);
            try {
                remoteService(c, adb, false);
            } catch (IOException e) {
                AppLog.w("remote buttons service: " + e.getMessage());
            }
            SleepTimer.stop(c);
            adb.shell("appops set " + PKG + " SYSTEM_ALERT_WINDOW default");   // SleepOverlay's, if it was allowed
            Capabilities.forget(c, Capabilities.OVERLAY);                       // asked again next time
            try {
                nowPlaying(c, adb, false);
            } catch (IOException e) {
                AppLog.w("now playing: " + e.getMessage());
            }
            s = state(c);
            s.put("mode", ORIGINAL).put("since", System.currentTimeMillis()).put("homeReverted", false)
                    .put("disabled", new JSONArray(failed)).remove("keptOff");
            save(c, s);
            if (failed.isEmpty() && homeOk) {
                notice(c, Ui.tr("Original mode: the factory home screen, screensaver and apps are back."));
            } else {
                List<String> problems = new ArrayList<>(failed);
                if (!homeOk) problems.add(Ui.tr("the original home screen"));
                notice(c, Ui.trf("Original mode, but I couldn't turn back on: {list}.", "list", String.join(", ", problems)));
            }
            busy(c, Ui.tr("Measuring the original home screen…"));
            measure(c, adb, ORIGINAL, false);
            done(c, null);
            homeAfter(adb);
            ModeJob.schedule(c, ModeJob.MEMORY, ORIGINAL, 120_000);
            if (WatchNext.allowed(c)) ModeJob.schedule(c, ModeJob.REVOKE_WATCH, null, 5_000);
        } catch (Exception e) {
            done(c, Ui.trf("Couldn't go back to the original: {error}", "error", e.getMessage()));
        }
    }

    /**
     * The recorded home screen; without one, Google TV's; without that, the TV's own (stockHome); and as the last
     * resort the system picks (we leave the role, which Android 9 and older can't do: they have no `cmd role`).
     */
    private static boolean restoreHome(Adb adb, String home) throws IOException {
        if (home.isEmpty() && adb.shell("pm path " + packageOf(GOOGLE_HOME)).contains("package:")) home = GOOGLE_HOME;
        if (!home.isEmpty()) {
            adb.shell("pm enable " + packageOf(home));
            if (adb.shell("cmd package set-home-activity '" + home + "'").contains("Success")) return true;
        }
        String stock = stockHome(adb);
        if (stock != null && !stock.equals(home)) {
            adb.shell("pm enable " + packageOf(stock));
            if (adb.shell("cmd package set-home-activity '" + stock + "'").contains("Success")) return true;
        }
        adb.shell("cmd role remove-role-holder --user 0 android.app.role.HOME " + PKG);
        return !homeHolder(adb).contains(PKG);
    }

    /**
     * The TV's own home screen when none was recorded (seen on a Philips TPM171E, Android 8, at the first switch): a
     * system app that opens HOME, other than ours, Google TV's setup app (it opens HOME through its recovery activity)
     * and Android's bare "fallback home". Never a launcher the person installed. null when there isn't exactly one.
     */
    private static String stockHome(Adb adb) throws IOException {
        Set<String> system = new HashSet<>();
        for (String line : adb.shell("pm list packages -s").split("\n")) {
            line = line.trim();
            if (line.startsWith("package:")) system.add(line.substring(8));
        }
        String found = null;
        for (String line : adb.shell("cmd package query-activities --brief --user 0 -a android.intent.action.MAIN"
                + " -c android.intent.category.HOME").split("\n")) {
            line = line.trim();
            if (!COMPONENT.matcher(line).matches() || line.startsWith(PKG + "/") || line.startsWith(GOOGLE_SETUP + "/")
                    || line.contains("FallbackHome")) continue;
            if (!system.contains(packageOf(line))) continue;
            if (found != null) return null;      // two system home screens: don't guess
            found = line;
        }
        return found;
    }

    /** Safety net: our home screen crashed 3 times in a row. The home screen and the screensaver go back; the rest stays. */
    static void revertHomeNow(Context app) {
        synchronized (RUN) {
            JSONObject s = state(app);
            try (Adb adb = Adb.connect(app, 10_000, null)) {
                boolean ours = homeHolder(adb).contains(PKG);
                if (!ours && (!FREE.equals(s.optString("mode")) || s.optBoolean("homeReverted"))) return;
                String home = originalHome(s);
                List<String> keptOff = stringList(s, "keptOff");
                if (!restoreHome(adb, home)) {
                    AppLog.w("could not give the home screen back");
                    return;
                }
                // Google TV's setup app only now, with its home screen back (alone, its recovery screen takes Home).
                if (!keptOff.contains(GOOGLE_SETUP) && adb.shell("pm path " + GOOGLE_SETUP).contains("package:")) {
                    adb.shell("pm enable " + GOOGLE_SETUP);
                    restoreHome(adb, home);
                }
                String homePkg = packageOf(home), dreamPkg = packageOf(originalDream(s));
                if (dreamPkg != null && !keptOff.contains(dreamPkg)) adb.shell("pm enable " + dreamPkg);
                // With JmLauncher, Home opens the HTC home screen once the property is back: both, or a black screen.
                boolean jm = hasJm(adb);
                if (jm) {
                    adb.shell("pm enable " + HTC_HOME);
                    setJmHome(adb, s.optString("originalJmHome", ""));
                }
                JSONArray kept = new JSONArray();
                Set<String> stillOff = new HashSet<>();
                for (String pkg : stringList(s, "disabled")) {
                    if (!pkg.equals(GOOGLE_SETUP) && !pkg.equals(homePkg) && !pkg.equals(dreamPkg) && !(jm && pkg.equals(HTC_HOME))) {
                        kept.put(pkg);
                        stillOff.add(pkg);
                    }
                }
                record(adb, stillOff);
                // The screensaver first: if that fails, the revert isn't marked done and the next try does it again.
                restoreScreensaver(adb, s);
                SleepTimer.stop(app);   // its row shows Unavailable from now on
                try {
                    nowPlaying(app, adb, false);   // and so does Now Playing's
                } catch (IOException e) {
                    AppLog.w("now playing: " + e.getMessage());
                }
                s.put("homeReverted", true).put("disabled", kept);
                save(app, s);
                notice(app, Ui.tr("Kafe TV's home screen crashed 3 times in a row; I switched back to the original one."));
                adb.shell("am start -a android.intent.action.MAIN -c android.intent.category.HOME");
            } catch (Exception e) {
                AppLog.w("could not give the home screen back: " + e.getMessage());
            }
        }
    }

    /**
     * In Kafe TV mode, checks that everything is still as we left it (the listed apps off, our home screen and
     * screensaver) and completes whatever is missing, with a notice. Runs after the TV boots (TV updates can turn
     * things back on) and after an update of this app.
     */
    static void verifyNow(Context app) {
        synchronized (RUN) {
            JSONObject s = state(app);
            String fingerprint = Build.FINGERPRINT;
            boolean updated = !fingerprint.equals(s.optString("fingerprint", fingerprint));
            try {
                s.put("fingerprint", fingerprint);
                s.remove("busy");
                save(app, s);
            } catch (JSONException ignored) {}
            if (!FREE.equals(s.optString("mode")) || AMAZON) return;
            List<String> fixed = new ArrayList<>();
            try (Adb adb = Adb.connect(app, 10_000, null)) {
                try {   // as the widget says: a TV update can take it back, and a take-back can have failed
                    nowPlaying(app, adb, !s.optBoolean("homeReverted") && nowPlayingOn());
                } catch (IOException e) {
                    AppLog.w("now playing: " + e.getMessage());
                }
                Set<String> present = packages(adb, "");
                Set<String> disabledNow = packages(adb, "-d");
                Set<String> owners = wifiOwners(adb);
                boolean reverted = s.optBoolean("homeReverted");
                String home = originalHome(s);
                String homePkg = packageOf(home);
                // Who saved the Wi-Fi unknown: the setup app and the home screen wait for the next check.
                Set<String> wait = new HashSet<>();
                if (owners == null) {
                    owners = new HashSet<>();
                    wait.add(GOOGLE_SETUP);
                    if (homePkg != null) wait.add(homePkg);
                }
                Set<String> wanted = new HashSet<>(stringList(s, "disabled"));
                String dream = originalDream(s);
                // In the switch's order (Google TV's setup app before its home screen), then the rest.
                List<String> order = new ArrayList<>();
                for (String pkg : targets(home, dream, s.optBoolean("setupHome", true))) {
                    if (!reverted || !(pkg.equals(homePkg) || pkg.equals(GOOGLE_SETUP) || pkg.equals(packageOf(dream)))) {
                        wanted.add(pkg);
                        order.add(pkg);
                    }
                }
                for (String pkg : sorted(wanted)) if (!order.contains(pkg)) order.add(pkg);
                Set<String> disabled = new HashSet<>(stringList(s, "disabled"));
                Set<String> gone = new HashSet<>(disabled);
                offTheList(adb, disabled, disabledNow, homePkg);
                gone.removeAll(disabled);
                wanted.removeAll(gone);
                order.removeAll(gone);
                // screensaver=false after a switch with ours: the TV's own screensaver app comes back on.
                String dreamPkg = packageOf(dream);
                if (!Config.SCREENSAVER && dreamPkg != null && disabled.remove(dreamPkg)) {
                    wanted.remove(dreamPkg);
                    order.remove(dreamPkg);
                    if (disabledNow.remove(dreamPkg)) adb.shell("pm enable " + dreamPkg);
                }
                // Off before Kafe TV: turned off again if a TV update brings one back, but never handed to
                // Original to turn on.
                List<String> keptOff = stringList(s, "keptOff");
                Set<String> candidates = new HashSet<>();
                for (String pkg : wanted) {
                    if (present.contains(pkg) && !keptOff.contains(pkg) && mayTurnOff(pkg)) candidates.add(pkg);
                }
                Set<String> found = neededByTv(adb, candidates);
                Set<String> needed = found == null ? candidates : found;
                // One an earlier version turned off, that the TV turns out to need: back on (never Google TV's setup
                // app here: with its home screen off, its recovery screen would take Home).
                List<String> back = new ArrayList<>();
                if (found != null) {
                    for (String pkg : sorted(found)) {
                        if (!pkg.equals(GOOGLE_SETUP) && disabledNow.contains(pkg) && disabled.contains(pkg)
                                && adb.shell("pm enable " + pkg).contains("new state: enabled")) {
                            disabled.remove(pkg);
                            disabledNow.remove(pkg);
                            back.add(pkg);
                        }
                    }
                }
                if (!back.isEmpty()) notice(app, Ui.trf("Turned back on {list}: the TV's inputs or remote need it.", "list", String.join(", ", back)));
                // JmLauncher: the HTC home screen goes off only while the Home button opens ours.
                boolean jmOurs = true;
                if (hasJm(adb)) {
                    jmOurs = !reverted && (PKG.equals(jmHome(adb)) || setJmHome(adb, PKG));
                    if (!jmOurs && disabledNow.contains(HTC_HOME) && adb.shell("pm enable " + HTC_HOME).contains("new state: enabled")) {
                        disabled.remove(HTC_HOME);
                        disabledNow.remove(HTC_HOME);
                    }
                }
                boolean setupOn = present.contains(GOOGLE_SETUP) && !disabledNow.contains(GOOGLE_SETUP)
                        && s.optBoolean("setupHome", true);
                for (String pkg : order) {
                    if (!mayTurnOff(pkg) || !present.contains(pkg) || owners.contains(pkg) || wait.contains(pkg)) continue;
                    if (pkg.equals(HTC_HOME) && !jmOurs) continue;
                    if (disabledNow.contains(pkg)) {
                        if (!keptOff.contains(pkg)) disabled.add(pkg);
                        continue;
                    }
                    if (needed.contains(pkg)) continue;
                    if (pkg.equals(homePkg) && setupOn) {
                        AppLog.w("kept the TV's home screen on: Google TV's setup app is still on");
                        continue;
                    }
                    if (adb.shell("pm disable-user --user 0 " + pkg).contains("disabled-user")) {
                        if (pkg.equals(GOOGLE_SETUP)) setupOn = false;
                        if (!keptOff.contains(pkg)) disabled.add(pkg);
                        fixed.add(pkg);
                    }
                }
                // The switch's own rule, at every check: the TV's home screen stays on while Google TV's setup app is
                // on. With the home off, the setup app's recovery screen takes Home, and a TV that turns the setup app
                // back on at every start may not start at all (#269). Versions before 1.2 could leave it that way.
                if (setupOn && homePkg != null && !homePkg.equals(PKG) && disabledNow.contains(homePkg)
                        && adb.shell("pm enable " + homePkg).contains("new state: enabled")) {
                    disabled.remove(homePkg);
                    disabledNow.remove(homePkg);
                    AppLog.w("turned the TV's home screen back on: Google TV's setup app is on");
                }
                if (!reverted && !homeHolder(adb).contains(PKG)) {
                    adb.shell("cmd package set-home-activity " + HOME_ACTIVITY);
                    fixed.add(Ui.tr("the home screen"));
                }
                // Whole component names: ".ScreensaverAlone" (Android 11 to 12L) contains ".Screensaver" (the others).
                List<String> savers = Arrays.asList(adb.shell("settings get secure screensaver_components").trim().split(","));
                if (Config.SCREENSAVER && !reverted && !savers.contains(DREAM)) {
                    adb.shell("settings put secure screensaver_components " + DREAM);
                    if (!savers.contains(OTHER_DREAM)) fixed.add(Ui.tr("the screensaver"));   // ours, moved: not the TV
                } else if (!Config.SCREENSAVER && !reverted && (savers.contains(DREAM) || savers.contains(OTHER_DREAM))) {
                    restoreScreensaver(adb, s);   // screensaver=false since the switch: the TV's own again
                }
                record(adb, disabled);
                JSONObject latest = state(app);
                latest.put("disabled", new JSONArray(sorted(disabled)));
                save(app, latest);
            } catch (Exception e) {
                notice(app, Ui.trf("Couldn't check Kafe TV: {error}", "error", e.getMessage()));
                return;
            }
            if (!fixed.isEmpty()) {
                notice(app, updated ? Ui.trf("The TV update turned back on {list}.", "list", String.join(", ", fixed))
                        : Ui.trf("Turned off what was missing: {list}.", "list", String.join(", ", fixed)));
            } else if (updated) {
                notice(app, Ui.tr("The TV was updated; Kafe TV is still on."));
            }
        }
    }

    /**
     * What to turn off, in this order: Google TV's recovery home (when setupHome: the setup app is one of the TV's home
     * screens), the TV's own home screen and screensaver, and the lists above. The setup app goes first: with the home
     * screen off and it still on, its RecoveryActivity takes the Home button, and a restart there factory-reset a Xiaomi
     * (CleanYourTV, MiTV-MOSR4). Android's bare "fallback home" is never turned off.
     */
    private static List<String> targets(String home, String dream, boolean setupHome) {
        return HomeModeRules.targets(home, dream, setupHome, Config.SCREENSAVER, Config.DISABLE_ASSISTANT);
    }

    /** The home screen in use now ("package/activity"): the HOME role holder, among the TV's home screens. */
    private static String currentHome(Adb adb) throws IOException {
        String holder = homeHolder(adb);
        if (holder.isEmpty() || holder.contains(PKG)) return null;
        String list = adb.shell("cmd package query-activities --brief --user 0 -a android.intent.action.MAIN"
                + " -c android.intent.category.HOME");
        for (String line : list.split("\n")) {
            line = line.trim();
            if (line.startsWith(holder + "/")) return line;
        }
        return null;
    }

    /**
     * The package that is the home screen now, or "". Some Android 12 TVs have no `cmd role get-role-holders` (it
     * answers "Unknown command"), so then we ask which activity opens HOME.
     */
    private static String homeHolder(Adb adb) throws IOException {
        String holder = adb.shell("cmd role get-role-holders --user 0 android.app.role.HOME").trim();
        if (holder.matches("[\\w.]+(;[\\w.]+)*")) return holder;
        String[] lines = adb.shell("cmd package resolve-activity --brief --user 0 -a android.intent.action.MAIN"
                + " -c android.intent.category.HOME").trim().split("\n");
        String component = lines[lines.length - 1].trim();
        // With no default home yet, the system's chooser answers ("android/...ResolverActivity"): unknown.
        return component.contains("/") && !component.startsWith("android/") ? packageOf(component) : "";
    }

    /** Whether the Home button goes through JmLauncher (see JM_HOME). */
    private static boolean hasJm(Adb adb) throws IOException {
        return adb.shell("pm path " + JM_LAUNCHER).contains("package:");
    }

    private static String jmHome(Adb adb) throws IOException {
        return adb.shell("getprop " + JM_HOME).trim();
    }

    /** Sets JM_HOME ("" empties it); whether it took. */
    private static boolean setJmHome(Adb adb, String pkg) throws IOException {
        if (!pkg.matches("[\\w.]*")) pkg = "";
        adb.shell("setprop " + JM_HOME + " '" + pkg + "'");
        return pkg.equals(jmHome(adb));
    }

    // MARK: - Continue Watching's permission

    /**
     * Continue Watching reads Android TV's Watch Next list, which needs READ_TV_LISTINGS. It is granted only when you
     * pick Continue Watching (Home Settings asks this from :home), through the TV's own ADB so the TV doesn't ask;
     * if that fails, Home Settings falls back to Android's own permission dialog.
     */
    static void requestWatchGrant(Context c) {
        ModeJob.schedule(c, ModeJob.GRANT_WATCH, null, 0);
    }

    static void grantWatchNow(Context app) {
        if (WatchNext.allowed(app)) return;
        try (Adb adb = Adb.connect(app, 8_000, null)) {
            adb.shell("pm grant " + PKG + " " + WatchNext.PERMISSION);
            AppLog.w("continue watching permission " + (WatchNext.allowed(app) ? "granted" : "not granted"));
        } catch (IOException e) {
            AppLog.w("continue watching permission: " + e.getMessage());
        }
    }

    /**
     * Original takes the permission back. Android stops the app's processes when a permission is revoked, so this runs
     * as its own job once the switch is over (if the job is run again after that, it finds nothing left to revoke). It
     * holds the switch lock, so a switch never runs under it, and does nothing if Kafe TV is back by then.
     */
    static void revokeWatchNow(Context app) {
        synchronized (RUN) {
            if (!WatchNext.allowed(app) || !ORIGINAL.equals(state(app).optString("mode", ORIGINAL))) return;
            try (Adb adb = Adb.connect(app, 10_000, null)) {
                AppLog.w("continue watching permission: revoking");
                adb.shell("pm revoke " + PKG + " " + WatchNext.PERMISSION);
            } catch (IOException e) {
                AppLog.w("continue watching permission: " + e.getMessage());
            }
        }
    }

    /** Whether Google TV's setup app is one of the home screens (its RecoveryActivity), so it must go off too. */
    private static boolean setupIsHome(Adb adb) throws IOException {
        return adb.shell("cmd package query-activities --brief --user 0 -a android.intent.action.MAIN"
                + " -c android.intent.category.HOME").contains(GOOGLE_SETUP + "/");
    }

    /**
     * Apps that saved a Wi-Fi network ("cname" in the Wi-Fi service's list of saved networks), or null when the Wi-Fi
     * service didn't answer (some firmware turns its dumps off): then nobody can tell.
     */
    private static Set<String> wifiOwners(Adb adb) throws IOException {
        String out = adb.shell("dumpsys wifi | grep -o -E 'cname=[^ ]*|^Wi-Fi is [a-z]+'");
        return HomeModeRules.parseWifiOwners(out);
    }

    /** The recorded home screen of the TV, as {@link #realHome}. */
    private static String originalHome(JSONObject s) {
        return realHome(s.optString("originalHome", ""));
    }

    private static String realHome(String home) {
        return HomeModeRules.realHome(home);
    }

    private static String originalDream(JSONObject s) {
        return safeComponent(s.optString("originalDream", ""));
    }

    private static String safeComponent(String component) {
        return HomeModeRules.safeComponent(component);
    }

    private static String safeComponents(String components) {
        return HomeModeRules.safeComponents(components);
    }

    private static void restoreScreensaver(Adb adb, JSONObject s) throws IOException {
        // screensaver=false: the TV kept its own, so only ours (set before that) gives way, not one picked meanwhile.
        if (!Config.SCREENSAVER && !adb.shell("settings get secure screensaver_components").contains(PKG + "/")) return;
        String saver = safeComponents(s.optString("originalScreensaver", ""));
        if (saver.isEmpty()) adb.shell("settings delete secure screensaver_components");
        else adb.shell("settings put secure screensaver_components '" + saver + "'");
    }

    /** The system's default screensaver ("package/service"), or "". */
    private static String defaultDream(Adb adb) throws IOException {
        String d = adb.shell("settings get secure screensaver_default_component").trim();
        return d.contains("/") && !d.startsWith(PKG + "/") ? safeComponent(d) : "";
    }

    private static String packageOf(String component) {
        return HomeModeRules.packageOf(component);
    }

    /** Packages the shell sees (all; "-d" = only the disabled ones). The app alone can't see the ones it doesn't declare. */
    private static Set<String> packages(Adb adb, String flags) throws IOException {
        Set<String> out = new HashSet<>();
        for (String line : adb.shell("pm list packages " + flags).split("\n")) {
            line = line.trim();
            if (line.startsWith("package:")) out.add(line.substring(8));
        }
        return out;
    }

    private static Adb connect(Context c, JSONObject s) throws IOException {
        busy(c, Ui.tr("Connecting…"));
        Adb adb = Adb.connect(c, 120_000, () -> busy(c, Ui.tr("Accept “Allow USB debugging?” on the TV (tick “Always allow”).")));
        if (!s.optBoolean("adbAuthorized")) {
            JSONObject latest = state(c);
            try { latest.put("adbAuthorized", true); } catch (JSONException ignored) {}
            save(c, latest);
        }
        return adb;
    }

    private static void check(String output, String expected, String error) throws IOException {
        if (!output.contains(expected)) throw new IOException(error + " (" + output.trim() + ")");
    }

    // MARK: - Measurements (without opening apps: memory and the home button)

    /** A failed measurement only logs: the switch itself went through (or is about to), and a TV may cut it short
     *  (a TCL's TGuard kills the job once the original launcher is in front, and the error read as a failed switch, #277). */
    private static void measure(Context c, Adb adb, String mode, boolean memory) {
        try {
            measureHomeTime(c, adb, mode);
            if (memory) measureMemory(c, adb, mode);
        } catch (Exception e) {
            AppLog.w("measurement of " + mode + " failed: " + e.getMessage());
        }
    }

    private static void measureHomeTime(Context c, Adb adb, String mode) throws IOException, JSONException {
        List<Integer> samples = new ArrayList<>();
        Pattern total = Pattern.compile("TotalTime: (\\d+)");
        for (int i = 0; i < 3; i++) {
            adb.shell("am start -W -n " + SETTINGS_ACTIVITY);
            SystemClock.sleep(500);
            Matcher m = total.matcher(adb.shell("am start -W -a android.intent.action.MAIN -c android.intent.category.HOME"));
            if (m.find()) samples.add(Integer.parseInt(m.group(1)));
            SystemClock.sleep(600);
        }
        adb.shell("am start -W -n " + SETTINGS_ACTIVITY);
        if (samples.isEmpty()) return;
        Collections.sort(samples);
        putMetric(c, mode, "homeMs", samples.get(samples.size() / 2));
    }

    /** Two minutes after a switch (the home screen settled, caches trimmed). */
    static void measureMemoryNow(Context c, String mode) {
        synchronized (RUN) {
            if (!mode.equals(state(c).optString("mode"))) return;
            try (Adb adb = Adb.connect(c, 10_000, null)) {
                measureMemory(c, adb, mode);
            } catch (Exception e) {
                AppLog.w("memory measurement failed: " + e.getMessage());
            }
        }
    }

    private static void measureMemory(Context c, Adb adb, String mode) throws IOException, JSONException {
        Matcher avail = Pattern.compile("MemAvailable:\\s+(\\d+) kB").matcher(adb.shell("cat /proc/meminfo"));
        if (avail.find()) putMetric(c, mode, "memAvailableMB", Long.parseLong(avail.group(1)) / 1024);
        long pss = 0;
        String home = packageOf(originalHome(state(c)));
        String[] processes = FREE.equals(mode) ? new String[] {PKG + ":home"}
                : home == null ? new String[0] : new String[] {home, home + ":coreservices"};
        Pattern total = Pattern.compile("TOTAL PSS:\\s+(\\d+)");
        for (String p : processes) {
            Matcher m = total.matcher(adb.shell("dumpsys meminfo " + p));
            if (m.find()) pss += Long.parseLong(m.group(1));
        }
        if (pss > 0) putMetric(c, mode, "homePssMB", pss / 1024);
    }

    /** The home screen after a finished switch: if ADB went away meanwhile, the switch still reads as done. */
    private static void homeAfter(Adb adb) {
        try {
            adb.shell("am start -a android.intent.action.MAIN -c android.intent.category.HOME");
        } catch (IOException e) {
            AppLog.w("home after the switch: " + e.getMessage());
        }
    }

    private static void putMetric(Context c, String mode, String key, long value) throws JSONException {
        JSONObject s = state(c);
        JSONObject metrics = s.optJSONObject("metrics");
        if (metrics == null) metrics = new JSONObject();
        JSONObject m = metrics.optJSONObject(mode);
        if (m == null) m = new JSONObject();
        m.put(key, value).put("at", System.currentTimeMillis());
        metrics.put(mode, m);
        s.put("metrics", metrics);
        save(c, s);
    }

    private static JSONObject metrics(JSONObject s, String mode) {
        JSONObject metrics = s.optJSONObject("metrics");
        return metrics == null ? null : metrics.optJSONObject(mode);
    }

    // MARK: - State (a file shared by the two processes; atomic writes)

    static JSONObject state(Context c) {
        synchronized (FILE_LOCK) {
            File f = new File(c.getFilesDir(), "home-state.json");
            if (!f.exists()) return defaults();
            try (FileInputStream in = new FileInputStream(f)) {
                byte[] data = new byte[(int) f.length()];
                int read = 0;
                while (read < data.length) {
                    int n = in.read(data, read, data.length - read);
                    if (n < 0) break;
                    read += n;
                }
                return new JSONObject(new String(data, 0, read, StandardCharsets.UTF_8));
            } catch (IOException | JSONException e) {
                return defaults();
            }
        }
    }

    private static JSONObject defaults() {
        try {
            return new JSONObject().put("mode", ORIGINAL);
        } catch (JSONException e) {
            return new JSONObject();
        }
    }

    static void save(Context c, JSONObject s) {
        synchronized (FILE_LOCK) {
            File dir = c.getFilesDir();
            File tmp = new File(dir, "home-state.json.tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(s.toString().getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            } catch (IOException e) {
                AppLog.w("could not save the state: " + e.getMessage());
                return;
            }
            if (!tmp.renameTo(new File(dir, "home-state.json"))) AppLog.w("could not replace the state file");
        }
    }

    private static void busy(Context c, String text) {
        JSONObject s = state(c);
        try { s.put("busy", text).put("busyAt", SystemClock.elapsedRealtime()).put("error", ""); } catch (JSONException ignored) {}
        save(c, s);
    }

    private static void done(Context c, String error) {
        JSONObject s = state(c);
        s.remove("busy");
        try { s.put("error", error == null ? "" : error); } catch (JSONException ignored) {}
        save(c, s);
        if (error != null) {
            AppLog.w(error);
            notice(c, error);
        }
    }

    /** A notice for the home screen (a bubble) and the settings screen. Keeps the last 20. */
    static void notice(Context c, String text) {
        AppLog.w("notice: " + text);
        JSONObject s = state(c);
        JSONArray old = s.optJSONArray("notices");
        JSONArray list = new JSONArray();
        try {
            list.put(new JSONObject().put("at", System.currentTimeMillis()).put("text", text));
            if (old != null) for (int i = 0; i < old.length() && list.length() < 20; i++) list.put(old.get(i));
            s.put("notices", list);
        } catch (JSONException ignored) {}
        save(c, s);
    }

    // MARK: - Helpers

    static List<String> stringList(JSONObject s, String key) {
        List<String> out = new ArrayList<>();
        JSONArray a = s.optJSONArray(key);
        if (a != null) for (int i = 0; i < a.length(); i++) out.add(a.optString(i));
        return out;
    }

    /**
     * What Kafe TV turned off, kept in the TV's own settings too: an uninstall or Clear data erases our state file,
     * and a new install must still tell its own work from what the person had turned off (#142).
     */
    private static final String RECORD = "kafe_tv_disabled";

    private static Set<String> recorded(Adb adb) {
        Set<String> out = new HashSet<>();
        try {
            String v = adb.shell("settings get global " + RECORD).trim();
            if (!v.isEmpty() && !v.equals("null")) for (String pkg : v.split(",")) if (pkg.matches("[\\w.]+")) out.add(pkg);
        } catch (IOException e) {
            AppLog.w("could not read the record of what we turned off: " + e.getMessage());
        }
        return out;
    }

    /**
     * Turned off by an earlier version and protected now (TCL's Live TV source and TCL Channel): back on, and out of
     * {@code record} (with {@code offNow}). Only those: one that is merely not a target this time (the old home screen
     * after a reinstall that recorded another) stays as it is, since turned on here it could take the Home button.
     * Never Google TV's setup app or the TV's home screen here. Returns the ones still off that wouldn't turn on; they
     * stay in {@code record}.
     */
    private static Set<String> offTheList(Adb adb, Set<String> record, Set<String> offNow, String homePkg)
            throws IOException {
        Set<String> stuck = new HashSet<>();
        for (String pkg : sorted(record)) {
            if (pkg.equals(GOOGLE_SETUP) || pkg.equals(homePkg) || mayTurnOff(pkg)) continue;
            if (!offNow.contains(pkg)) {
                AppLog.w("dropped " + pkg + " from the record: no longer on the list");
            } else if (adb.shell("pm enable " + pkg).contains("new state: enabled")) {
                offNow.remove(pkg);
                AppLog.w("turned back on " + pkg + ": no longer on the list");
            } else {
                AppLog.w("could not turn back on " + pkg);
                stuck.add(pkg);
                continue;
            }
            record.remove(pkg);
        }
        return stuck;
    }

    private static void record(Adb adb, Set<String> disabled) {
        List<String> list = new ArrayList<>();
        for (String pkg : sorted(disabled)) if (pkg.matches("[\\w.]+")) list.add(pkg);
        try {
            adb.shell(list.isEmpty() ? "settings delete global " + RECORD
                    : "settings put global " + RECORD + " " + String.join(",", list));
        } catch (IOException e) {
            AppLog.w("could not save the record of what we turned off: " + e.getMessage());
        }
    }

    private static List<String> sorted(Set<String> set) {
        List<String> list = new ArrayList<>(set);
        Collections.sort(list);
        return list;
    }

    // MARK: - HDMI-CEC wake and auto-unmute (Amlogic TVs/projectors where /dev/cec is writable by ADB shell)

    /** The newest HDMI input opened from Kafe TV: an older input's CEC threads stop automatically. */
    private static final AtomicInteger INPUT_OPEN = new AtomicInteger();

    /**
     * Called when an HDMI input is opened (HomeApps.open, on the UI thread: only cheap checks before starting threads).
     * Runs only in Kafe TV mode (where local ADB is already authorized) and only when cec_wake or cec_unmute is set.
     */
    static void inputOpened(Context c) {
        String wake = cecWakeFrame();
        if (wake == null && !Config.CEC_UNMUTE) return;
        Context app = c.getApplicationContext();
        if (!Capabilities.adb(app)) return;
        int open = INPUT_OPEN.incrementAndGet();
        if (wake != null) new Thread(() -> sendCecWake(app, wake, open), "cec-wake").start();
        if (Config.CEC_UNMUTE) new Thread(() -> keepAudioSystemUnmuted(app, 60_000, open), "cec-unmute").start();
    }

    /** cec_wake's <Set Stream Path> as printf escapes ("\x0f\x86\x11\x00" for 1.1.0.0), or null when unset/invalid. */
    static String cecWakeFrame() {
        return Cec.streamPath(Cec.address(Config.CEC_WAKE));
    }

    /**
     * Sends <Set Stream Path> after a short delay so it arrives after the TV's own input routing, waking a box
     * behind a soundbar that sleeps out of the TV's CEC reach. Retries briefly if local ADB is contended.
     */
    private static void sendCecWake(Context app, String wake, int open) {
        SystemClock.sleep(1_500);
        for (int attempt = 0; attempt < 3 && open == INPUT_OPEN.get(); attempt++) {
            try (Adb adb = Adb.connect(app, 10_000, null)) {
                if (open != INPUT_OPEN.get()) return;
                if (!adb.shell("[ -w /dev/cec ] && echo yes").contains("yes")) {
                    AppLog.w("input: cec_wake: this TV's /dev/cec isn't open to ADB's shell");
                    return;
                }
                adb.shell("printf '" + wake + "' > /dev/cec");
                AppLog.w("input: CEC <Set Stream Path> " + Config.CEC_WAKE.trim() + ", to wake the box there");
                return;
            } catch (IOException | RuntimeException e) {
                AppLog.w("input: cec_wake: " + e.getMessage());
                if (attempt < 2) SystemClock.sleep(1_000);
            }
        }
    }

    /**
     * Undoes the CEC Mute (0x43) that some Amlogic TVs/projectors send to a soundbar on startup. Checks once via
     * <Give Audio Status> right after opening the input, then watches `dumpsys hdmi_control` for `windowMs`.
     */
    private static void keepAudioSystemUnmuted(Context app, long windowMs, int open) {
        long until = SystemClock.elapsedRealtime() + windowMs;
        String handled = "";
        boolean first = true;
        boolean said = false;
        Adb adb = null;
        try {
            while (open == INPUT_OPEN.get() && SystemClock.elapsedRealtime() < until) {
                try {
                    if (adb == null) {
                        adb = Adb.connect(app, 10_000, null);
                        if (!adb.shell("[ -w /dev/cec ] && echo yes").contains("yes")) {
                            AppLog.w("input: cec_unmute: this TV's /dev/cec isn't open to ADB's shell");
                            break;
                        }
                    }
                    if (first) {
                        adb.shell("printf '\\x05\\x71' > /dev/cec; sleep 1.5");
                    }
                    String history = adb.shell("dumpsys hdmi_control | grep -E 'Report Audio Status|User Control Pressed'");
                    String lastMute = Cec.lastTvMute(history);
                    int status = Cec.audioStatus(history);
                    boolean news = first || lastMute.compareTo(handled) > 0;
                    if (status >= 0x80 && news) {
                        unmuteAudioSystem(adb, status & 0x7F);
                        AppLog.w(first ? "input: the soundbar was muted; unmuted it"
                                : "input: the TV muted the soundbar over CEC (" + lastMute + "); unmuted it");
                    }
                    if (news) handled = lastMute;
                    first = false;
                } catch (IOException | RuntimeException e) {
                    if (!said) AppLog.w("input: soundbar mute: " + e.getMessage() + "; trying again");
                    said = true;
                    if (adb != null) adb.close();
                    adb = null;
                }
                SystemClock.sleep(1_500);
            }
        } finally {
            if (adb != null) adb.close();
        }
    }

    /** Volume Up unmutes reliably across soundbars; Volume Down restores the previous level if volume increased. */
    private static void unmuteAudioSystem(Adb adb, int volume) throws IOException {
        adb.shell("printf '\\x05\\x44\\x41' > /dev/cec; sleep 0.15; printf '\\x05\\x45' > /dev/cec; sleep 1;"
                + " printf '\\x05\\x71' > /dev/cec; sleep 1.5");
        int now = Cec.audioStatus(adb.shell("dumpsys hdmi_control | grep 'Report Audio Status'"));
        if (now >= 0 && (now & 0x7F) > volume) {
            adb.shell("printf '\\x05\\x44\\x42' > /dev/cec; sleep 0.15; printf '\\x05\\x45' > /dev/cec");
        }
    }
}
