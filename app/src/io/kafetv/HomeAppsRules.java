package io.kafetv;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure Java tables and ranking rules for HomeApps, free of android.* imports so they can be unit-tested on the JVM.
 */
final class HomeAppsRules {
    private HomeAppsRules() {}

    /**
     * Apps on the home shelf, in this order, when installed (the first FEW_APPS): key, name, package, how to lift the
     * logo from the app's TV art ("tint" = a white logo takes the art's background color; "play" = the white triangle
     * inside the red button stays white; "white" = only the white of the art, over a busy gradient; empty = the art's
     * colors as they are), and a visual size tweak for the logo. Edit freely.
     */
    static final String[][] SHELF = {
        {"netflix", "Netflix", "com.netflix.ninja", "", "1"},
        {"youtube", "YouTube", "com.google.android.youtube.tv", "play", "1"},
        {"youtube", "YouTube", "com.amazon.firetv.youtube", "play", "1"},
        {"smarttube", "SmartTube", "org.smarttube.stable", "play", "1"},
        {"smarttube", "SmartTube", "com.liskovsoft.smarttubetv.beta", "play", "1"},
        {"prime", "Prime Video", "com.amazon.amazonvideo.livingroom", "tint", "0.96"},
        {"prime", "Prime Video", "com.amazon.firebat", "tint", "0.96"},
        {"prime", "Prime Video", "com.amazon.avod", "tint", "0.96"},
        {"disney", "Disney+", "com.disney.disneyplus", "", "1"},
        {"max", "Max", "com.wbd.stream", "", "1.32"},
        {"max", "HBO Max", "com.hbo.hbonow", "", "1.32"},
        {"appletv", "Apple TV", "com.apple.atve.androidtv.appletv", "", "1.1"},
        {"appletv", "Apple TV", "com.apple.atve.sony.appletv", "", "1.1"},   // Sony's own build
        {"appletv", "Apple TV", "com.apple.atve.amazon.appletv", "", "1.1"},
        {"hulu", "Hulu", "com.hulu.livingroomplus", "", "1"},
        {"hulu", "Hulu", "com.hulu.plus", "", "1"},
        {"paramount", "Paramount+", "com.cbs.ott", "", "1"},
        {"paramount", "Paramount+", "com.cbs.ca", "", "1"},          // Paramount+ outside the US (a Sony in the UK; Canada)
        {"now", "NOW", "com.bskyb.nowtv.beta", "", "1"},              // UK: Sky's NOW
        {"peacock", "Peacock", "com.peacocktv.peacockandroid", "", "1"},
        {"peacock", "Peacock", "com.peacock.peacockfiretv", "", "1"},
        {"globoplay", "Globoplay", "com.globo.globotv", "tint", "1"},
        {"kinopoisk", "Кинопоиск", "ru.kinopoisk.tv", "white", "1"},
        {"okko", "Okko", "ru.more.play", "", "1"},
        {"premier", "Premier", "gpm.tnt_premier", "", "1"},
        {"amediateka", "Амедиатека", "ru.amediateka", "", "1"},
        {"wink", "Wink", "ru.rt.video.app.tv", "", "1"},
        {"spotify", "Spotify", "com.spotify.tv.android", "", "1"},
        {"crunchyroll", "Crunchyroll", "com.crunchyroll.crunchyroid", "", "1"},
        {"nuvio", "Nuvio", "com.nuvio.tv", "", "1"},
        {"nuvio", "Nuvio", "com.nuvio.app", "", "1"},
        {"localsend", "LocalSend", "org.localsend.localsend_app", "", "1"},
    };

    /** Live TV apps of some brands (the antenna's channels open through the standard Android request first). */
    static final String[] LIVE_TV_APPS = {"com.tcl.tv", "com.google.android.tv", "com.mediatek.wwtv.tvcenter", "com.sony.dtv.tvx",
            "com.smartdevice.livetv", "com.mediatek.tv.oneworld.tvcenter", "com.amazon.tv.livetv", "com.amazon.mediatek.livetv"};

    /** Kept out of "All Apps" (only hidden, still installed). Add the ones your TV shows that you never use. */
    static final Set<String> HIDDEN = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "com.google.android.play.games",        // Google Play Games
            "com.tcl.t_solo",                       // TCL: T-Solo
            "com.tcl.waterfall.overseas",           // TCL Channel
            "com.tcl.dashboard",                    // TCL Home
            "com.tcl.ocean.instructions",           // TCL: User Guide
            "com.tcl.guard",                        // TCL: Safety Guard
            "com.homwee.factory",                   // Philco: factory menu
            "com.mstar.android.tv.disclaimercustomization",   // Philco: disclaimer
            "com.homwee.chtvmanager",               // Philco: TV Manager (cleaner)
            "com.homwee.multiscreenshare",          // Philco: Midiacast (Chromecast still works)
            "com.xiaomi.mitv.manualhelp",           // Xiaomi: user manual
            "com.Smartdevice.emanual",              // Skyworth: user manual
            "com.google.android.videos",            // Google Play Movies (discontinued)
            "com.disney.starplus",                  // Star+ (merged into Disney+)
            "com.tcl.exhibit")));                   // TCL: T-Exhibition

    /**
     * System apps with only a phone launcher entry that still belong in "All Apps". Fire TV's Appstore has no TV banner
     * (no LEANBACK_LAUNCHER entry), so without this a Fire TV had no way to its app store from this home screen.
     */
    static final Set<String> SYSTEM_SHOWN = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "com.amazon.venezia")));                // Amazon Appstore

    static final Pattern HW = Pattern.compile("/HW(\\d+)$");

    static String[] knownShelf(String pkg) {
        if (pkg == null) return null;
        for (String[] d : SHELF) if (d[2].equals(pkg)) return d;
        return null;
    }

    static boolean isHidden(String pkg) {
        return pkg != null && HIDDEN.contains(pkg);
    }

    static boolean isSystemShown(String pkg) {
        return pkg != null && SYSTEM_SHOWN.contains(pkg);
    }

    /** Extracts the hardware port number from ".../HW<n>", or -1 when absent/invalid. */
    static int fireInputNumber(String inputId) {
        if (inputId == null) return -1;
        Matcher m = HW.matcher(inputId);
        if (!m.find()) return -1;
        try {
            return Integer.parseInt(m.group(1));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * Live TV's tuner: the digital antenna first, then cable, then analog, by the input's name (Haier H32S80EFX's
     * Tuner/Cable/AnalogInputService, #254); between inputs of one name, the lowest hardware number (a Cecotec on a
     * Vestel base: TunerInputService/HW0 is the antenna and HW1 analog, listed first, #312). "atv" only in the
     * service's class name (Amlogic's ATVInputService), so a package with it in its name doesn't count as analog.
     */
    static int tunerRank(String id) {
        String s = id.toLowerCase(Locale.ROOT), cls = s.substring(Math.max(0, s.indexOf('/')));   // the service's class
        int kind = s.contains("analog") || cls.contains(".atv") ? 2 : s.contains("cable") ? 1 : 0;
        Matcher m = HW.matcher(id);
        int hw = m.find() && m.group(1).length() <= 3 ? Integer.parseInt(m.group(1)) : 999;
        return kind * 1000 + hw;
    }

    static final String CAT_STREAMING = "streaming", CAT_GAMES = "games", CAT_APPS = "apps";
    static final String[] CATEGORIES = {CAT_STREAMING, CAT_GAMES, CAT_APPS};

    /**
     * Resolves the new category when toggling an app inside a bulk category editor:
     * checking adds it to {@code targetCat}; unchecking from Streaming/Games moves it back to Apps;
     * unchecking from Apps returns {@code null} (no change, since every app belongs to a category).
     */
    static String toggledCategory(String currentCat, String targetCat) {
        if (targetCat == null) return null;
        if (!targetCat.equals(currentCat)) return targetCat;
        return CAT_APPS.equals(targetCat) ? null : CAT_APPS;
    }

    /**
     * Index of the Settings button within the top-right button list (for focusing Settings first when pressing UP),
     * falling back to the last item or -1 when empty.
     */
    static int topSettingsIndex(List<String> keys) {
        if (keys == null || keys.isEmpty()) return -1;
        for (int i = 0; i < keys.size(); i++) {
            if ("settings".equals(keys.get(i))) return i;
        }
        return keys.size() - 1;
    }
}
