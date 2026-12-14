package io.kafetv;

import android.app.Activity;
import android.app.ActivityOptions;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.View;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What shows up on the home screen and in the "All Apps" sheet, and how to open each thing.
 *
 * On the home shelf, each app is its colored logo on a dark card: the official logo in assets/logos/<key>.png
 * (downloaded from Wikimedia Commons by tools/logos.py) or, without one, the logo lifted from the app's TV art (the
 * Android TV "banner"), saved to disk after the first time. In "All Apps", 16:9 cards with the whole TV art (or the
 * icon on a dark card). Shortcuts (live TV, inputs, All Apps, settings) are icon buttons.
 */
final class HomeApps {
    private HomeApps() {}

    static final int APP = 0, LIVE_TV = 1, INPUT = 2, ALL_APPS = 3, SETTINGS = 4, ANDROID_SETTINGS = 5, DEVICE = 6;
    /** The "HDMI Inputs" button: opens the bottom drawer on the inputs (the home screen handles it). */
    static final int INPUTS = 7;
    /** The "Notifications" button: opens the notification center overlay on the home screen. */
    static final int NOTIFICATIONS = 8;
    /** The "Close Apps" shortcut in the bottom drawer: stops running user apps to free RAM. */
    static final int CLOSE_APPS = 9;
    /** Image size of each card (16:9; on screen it shows up to ~330 px wide). */
    static final int TILE_W = 384, TILE_H = 216;

    static final class Item {
        int kind;
        String key, label, pkg, inputId, number, category;
        String uri;         // opens this address in the app instead of the app's home (a title's page)
        Intent intent;      // DEVICE: the TV maker's own screen it opens
        String symbol;      // icon for the shortcuts and special cards
        Bitmap tile;        // 16:9 card (apps and specials): set with setTile
        BitmapShader tileShader;   // the card's, for its rounded corners (made with the card, never while drawing)
        Bitmap logo;        // colored logo with no background (shelf); null = use the card
        Bitmap logoRest, logoFocused; // cached downscaled logos for the current shelf tile width
        int logoTileW;
        float logoInk;      // fraction of the logo with ink (thin logos are drawn larger, with the same "weight")
        float logoScale = 1; // size tweak by eye (compact logos need more)
        boolean connected = true;

        void setTile(Bitmap b) {
            tile = b;
            tileShader = b == null ? null : new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        }
    }

    /**
     * Apps on the home shelf, in this order, when installed (the first FEW_APPS): key, name, package, how to lift the
     * logo from the app's TV art ("tint" = a white logo takes the art's background color; "play" = the white triangle
     * inside the red button stays white; "white" = only the white of the art, over a busy gradient; empty = the art's
     * colors as they are), and a visual size tweak for the logo. Edit freely.
     */
    private static final String[][] SHELF = {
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
    /**
     * Apps the shelf shows at once (it scrolls for the rest): 8, today's smallest tiles (178 wide in HomeView's 1760 of
     * content), so a shelf of up to 8 looks as it always did. The built-in list keeps 8, and low-memory TVs hold 8 at
     * most, without scrolling: every app on the shelf keeps its logo in memory, at two sizes.
     */
    private static final int SHELF_VISIBLE = 8, FEW_APPS = 8;

    /** Low memory (TCL's 1 GB models): every MB counts. */
    static boolean lowRam(Context c) {
        return c.getSystemService(android.app.ActivityManager.class).isLowRamDevice();
    }

    static int shelfVisible(Context c) {
        return lowRam(c) ? FEW_APPS : SHELF_VISIBLE;
    }

    static int maxShelf(Context c) {
        return lowRam(c) ? FEW_APPS : Integer.MAX_VALUE;
    }
    /** Live TV apps of some brands (the antenna's channels open through the standard Android request first). */
    static final String[] LIVE_TV_APPS = {"com.tcl.tv", "com.google.android.tv", "com.mediatek.wwtv.tvcenter", "com.sony.dtv.tvx",
            "com.smartdevice.livetv", "com.mediatek.tv.oneworld.tvcenter", "com.amazon.tv.livetv", "com.amazon.mediatek.livetv"};
    /** Kept out of "All Apps" (only hidden, still installed). Add the ones your TV shows that you never use. */
    private static final Set<String> HIDDEN = new HashSet<>(java.util.Arrays.asList(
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
            "com.tcl.exhibit"));                    // TCL: T-Exhibition

    /**
     * System apps with only a phone launcher entry that still belong in "All Apps". Fire TV's Appstore has no TV banner
     * (no LEANBACK_LAUNCHER entry), so without this a Fire TV had no way to its app store from this home screen.
     */
    private static final Set<String> SYSTEM_SHOWN = new HashSet<>(java.util.Arrays.asList(
            "com.amazon.venezia"));                 // Amazon Appstore

    private static final Map<String, Bitmap> TILES = new HashMap<>();       // key → ready card
    private static final Map<String, Bitmap> LOGOS = new HashMap<>();       // key → colored logo with no background
    private static final Map<String, Float> LOGO_INKS = new HashMap<>();    // key → sampled ink fraction

    static void trim(Set<String> keepKeys) {
        synchronized (TILES) {
            if (keepKeys == null || keepKeys.isEmpty()) TILES.clear();
            else TILES.keySet().retainAll(keepKeys);
        }
        synchronized (LOGOS) {
            if (keepKeys == null || keepKeys.isEmpty()) LOGOS.clear();
            else LOGOS.keySet().retainAll(keepKeys);
        }
    }

    /**
     * Home screen apps. `extract`: also lifts the logos that are not on disk yet (slow: background only); without it,
     * those apps keep their TV art until the next load.
     */
    static List<Item> shelf(Context c, boolean extract) {
        List<Item> items = new ArrayList<>();
        PackageManager pm = c.getPackageManager();
        int max = maxShelf(c);
        for (String pkg : shelfPackages(c)) {
            if (items.size() >= max) break;
            Intent launch = launchIntent(pm, pkg);
            if (launch == null) continue;
            ResolveInfo ri = pm.resolveActivity(launch, 0);
            String[] d = known(pkg);
            Item it = new Item();
            it.kind = APP;
            it.pkg = pkg;
            if (d == null) {
                // An app picked in Settings > Shelf that isn't in SHELF: its own name and TV art, plus a lifted logo
                // for dark mode (falls back to the card when the banner can't be split cleanly).
                it.key = pkg;
                it.label = ri != null ? String.valueOf(ri.loadLabel(pm)) : pkg;
                it.setTile(appTile(c, null, pkg));
                it.logo = shelfLogo(c, pkg, pkg, "tint", extract);
                if (it.logo != null) it.logoInk = logoInk(pkg, it.logo);
            } else {
                it.key = d[0];
                it.label = d[1];
                it.setTile(appTile(c, null, d[2]));
                it.logo = shelfLogo(c, d[0], d[2], d[3], extract);
                if (it.logo != null) it.logoInk = logoInk(d[0], it.logo);
                it.logoScale = Float.parseFloat(d[4]);
            }
            items.add(it);
        }
        return items;
    }

    private static String[] known(String pkg) {
        for (String[] d : SHELF) if (d[2].equals(pkg)) return d;
        return null;
    }

    /** The shelf's packages in order: the user's list (Settings > Shelf), or the built-in one. */
    static List<String> shelfPackages(Context c) {
        List<String> custom = Prefs.shelf();
        if (custom != null) return custom;
        List<String> out = new ArrayList<>();
        Set<String> keys = new HashSet<>();
        PackageManager pm = c.getPackageManager();
        for (String[] d : SHELF) {
            if (out.size() < FEW_APPS && !keys.contains(d[0]) && launchIntent(pm, d[2]) != null) {
                keys.add(d[0]);
                out.add(d[2]);
            }
        }
        return out;
    }

    /** Every app the shelf could hold, as {package, name}: the ones from SHELF first, then the other TV apps by name. */
    static List<String[]> shelfCandidates(Context c) {
        PackageManager pm = c.getPackageManager();
        List<String[]> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String[] d : SHELF) if (launchIntent(pm, d[2]) != null && seen.add(d[2])) out.add(new String[] {d[2], d[1]});
        List<String[]> more = new ArrayList<>();
        for (String[] app : launchable(c)) {
            if (app[0].equals(c.getPackageName()) || HIDDEN.contains(app[0]) || !seen.add(app[0])) continue;
            more.add(app);
        }
        Collections.sort(more, (a, b) -> a[1].toLowerCase(Locale.ROOT).compareTo(b[1].toLowerCase(Locale.ROOT)));
        out.addAll(more);
        return out;
    }

    // MARK: - Top buttons (the round ones at the top right)

    static final String TOP_LIVE = "live", TOP_INPUTS = "inputs", TOP_SETTINGS = "settings",
            TOP_NOTIFICATIONS = "notifications";
    static final List<String> TOP_DEFAULT = Collections.unmodifiableList(java.util.Arrays.asList(TOP_LIVE, TOP_INPUTS));
    static final List<String> TOP_EDITABLE = Collections.unmodifiableList(java.util.Arrays.asList(
            TOP_LIVE, TOP_INPUTS));
    /** Always shown at the far right, in order: Notifications to the left of Settings. */
    static final List<String> TOP_FIXED = Collections.unmodifiableList(java.util.Arrays.asList(
            TOP_NOTIFICATIONS, TOP_SETTINGS));
    static final int MAX_TOP = TOP_EDITABLE.size() + TOP_FIXED.size();

    static boolean hasInputs(Context c) {
        return !inputs(c, true).isEmpty();
    }

    /** The keys of the editable top buttons, in order (Settings > Top Buttons; by default Live TV and HDMI Inputs, where available). */
    static List<String> topEditableKeys(Context c) {
        List<String> saved = Prefs.topButtons();
        if (saved == null) {
            List<String> keys = new ArrayList<>();
            for (String key : TOP_DEFAULT) {
                if (TOP_LIVE.equals(key) ? liveTv(c) != null : !TOP_INPUTS.equals(key) || hasInputs(c)) {
                    keys.add(key);
                }
            }
            return keys;
        }
        List<String> keys = new ArrayList<>();
        for (String key : saved) if (TOP_EDITABLE.contains(key) && !keys.contains(key)) keys.add(key);
        return keys;
    }

    /** All top button keys, in order: user-picked buttons first, then Notifications and Settings fixed on the right. */
    static List<String> topButtonKeys(Context c) {
        List<String> keys = new ArrayList<>(topEditableKeys(c));
        keys.addAll(TOP_FIXED);
        return keys;
    }

    /** The top buttons, ready to draw (editable ones + fixed Notifications and Settings on the right). */
    static List<Item> topButtons(Context c) {
        List<Item> items = new ArrayList<>();
        for (String key : topButtonKeys(c)) items.add(topButton(key));
        return items;
    }

    private static Item topButton(String key) {
        switch (key) {
            case TOP_LIVE: return action(LIVE_TV, TOP_LIVE, Ui.tr("light|Live TV"), "live_tv");
            case TOP_INPUTS: return action(INPUTS, TOP_INPUTS, Ui.tr("HDMI Inputs"), "hdmi");
            case TOP_NOTIFICATIONS: return action(NOTIFICATIONS, TOP_NOTIFICATIONS, Ui.tr("Notifications"), "bell");
            default: return action(SETTINGS, TOP_SETTINGS, Ui.tr("light|Settings"), "settings");
        }
    }

    /** Editable top buttons, as {key, name}. Fixed buttons stay outside the editable list. */
    static List<String[]> topCandidates() {
        List<String[]> out = new ArrayList<>();
        for (String key : TOP_EDITABLE) out.add(new String[] {key, topButton(key).label});
        return out;
    }

    /** Fixed top buttons always shown on the right, as {key, name}. */
    static List<String[]> topFixed() {
        List<String[]> out = new ArrayList<>();
        for (String key : TOP_FIXED) out.add(new String[] {key, topButton(key).label});
        return out;
    }

    private static Item shortcut(int kind, String key, String label, String symbol) {
        Item it = new Item();
        it.kind = kind;
        it.key = key;
        it.label = label;
        it.symbol = symbol;
        return it;
    }

    /** Icon button (the ones in the corner of the home screen). */
    static Item action(int kind, String key, String label, String symbol) {
        return shortcut(kind, key, label, symbol);
    }

    /** The TV's own settings (android.settings.SETTINGS). */
    static Item tvSettings() {
        return shortcut(ANDROID_SETTINGS, "tv-settings", Ui.tr("TV Settings"), "tv_settings");
    }

    /**
     * Closes running user-launchable apps to free memory. Uses local ADB (`am force-stop` + `am kill-all`) when
     * available, falling back to `ActivityManager.killBackgroundProcesses` otherwise. Never touches Kafe TV, Live TV,
     * TV Settings, or persistent system processes. Returns the number of running apps stopped via ADB (0 on fallback).
     */
    static int closeOpenApps(Context c) {
        Context app = c.getApplicationContext();
        PackageManager pm = app.getPackageManager();
        Set<String> skip = new HashSet<>();
        skip.add(app.getPackageName());
        skip.addAll(java.util.Arrays.asList(LIVE_TV_APPS));
        skip.add("com.android.tv.settings");
        skip.add("com.android.settings");
        List<String> pkgs = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String[] entry : launchable(app)) {
            String pkg = entry[0];
            if (pkg == null || skip.contains(pkg) || !seen.add(pkg)) continue;
            if (!pkg.matches("[A-Za-z0-9._]+")) continue;
            try {
                ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                if ((ai.flags & ApplicationInfo.FLAG_PERSISTENT) != 0) continue;
            } catch (PackageManager.NameNotFoundException ignored) {
                continue;
            }
            pkgs.add(pkg);
        }
        if (Capabilities.adb(app)) {
            try (Adb adb = Adb.connect(app, 3_000, null)) {
                StringBuilder cmd = new StringBuilder();
                if (!pkgs.isEmpty()) {
                    cmd.append("for p in");
                    for (String pkg : pkgs) cmd.append(' ').append(pkg);
                    cmd.append("; do pidof \"$p\" >/dev/null 2>&1 && am force-stop \"$p\" && echo \"STOP:$p\"; done; ");
                }
                cmd.append("am kill-all");
                String out = adb.shell(cmd.toString());
                int count = 0;
                for (String line : out.split("\n")) {
                    if (line.trim().startsWith("STOP:")) count++;
                }
                AppLog.w("closeOpenApps: stopped " + count + " running app(s) via ADB");
                return count;
            } catch (Throwable e) {
                AppLog.w("closeOpenApps via ADB failed, using fallback: " + e.getMessage());
            }
        }
        android.app.ActivityManager am = (android.app.ActivityManager) app.getSystemService(Context.ACTIVITY_SERVICE);
        if (am != null) {
            for (String pkg : pkgs) {
                try {
                    am.killBackgroundProcesses(pkg);
                } catch (RuntimeException ignored) {
                }
            }
        }
        return 0;
    }

    /** Shortcuts in the bottom drawer. */
    static List<Item> drawerShortcuts(Context c) {
        List<Item> items = new ArrayList<>();
        items.add(shortcut(ALL_APPS, "all", Ui.tr("All Apps"), "apps"));
        items.add(shortcut(SETTINGS, "settings", Ui.tr("Home Settings"), "settings"));
        items.add(shortcut(CLOSE_APPS, "close-apps", Ui.tr("Close Apps"), "sparkles"));
        // HY300 projectors (Hotack, Allwinner H713): keystone and focus live in the maker's settings app, and the
        // stock home screen was the only way to its Miracast receiver. Each shows only where the TV has it.
        // The Amlogic ones (txhd2) carry the HTC app too, but its keystone crashes there (SurfaceFlinger refuses code
        // 1050): their own is com.softwinner.tcorrection, so that one wins where it's installed.
        Intent tcorrection = new Intent().setComponent(new ComponentName("com.softwinner.tcorrection",
                "com.softwinner.tcorrection.projection.ProjectionSettingActivity"));
        device(c, items, "keystone", Ui.tr("Keystone"), "keystone",
                c.getPackageManager().resolveActivity(tcorrection, 0) != null ? tcorrection : new Intent("action.htcsettings.prjsettings"));
        device(c, items, "mirroring", Ui.tr("Screen Mirroring"), "cast",
                new Intent().setComponent(new ComponentName("com.softwinner.miracastReceiver", "com.softwinner.miracastReceiver.Miracast")));
        return items;
    }

    private static void device(Context c, List<Item> items, String key, String label, String symbol, Intent intent) {
        if (c.getPackageManager().resolveActivity(intent, 0) == null) return;
        Item it = shortcut(DEVICE, key, label, symbol);
        it.intent = intent;
        items.add(it);
    }

    /** A streaming service's app (the "Watch" button of the featured pick). */
    static Item app(String pkg, String label, String uri) {
        Item it = app(pkg, label);
        it.uri = uri;
        return it;
    }

    static Item app(String pkg, String label) {
        Item it = new Item();
        it.kind = APP;
        it.key = pkg;
        it.pkg = pkg;
        it.label = label;
        return it;
    }

    /** For the bottom drawer: live TV and every HDMI input (the ones with no device are shown dimmed). */
    static List<Item> allInputs(Context c) {
        List<Item> items = new ArrayList<>();
        if (liveTv(c) != null) items.add(shortcut(LIVE_TV, "live", Ui.tr("Live TV"), "tv"));
        items.addAll(inputs(c, true));
        return items;
    }

    /**
     * HDMI inputs: only the ones with a device sending a signal (or all of them, with `all`). A name you gave the input
     * in the TV's settings is used as the label; without one, the name the device reports over HDMI-CEC ("PlayStation 5").
     * The icon follows what that name says the device is (see deviceSymbol).
     */
    private static List<Item> inputs(Context c, boolean all) {
        List<Item> out = new ArrayList<>();
        TvInputManager tim = (TvInputManager) c.getSystemService(Context.TV_INPUT_SERVICE);
        if (tim == null) return out;
        List<TvInputInfo> list = new ArrayList<>();
        // A device that talks HDMI-CEC gets its own input, a child of the port's, named after the device: port input id
        // -> that name.
        Map<String, String> devices = new HashMap<>();
        try {
            for (TvInputInfo info : tim.getTvInputList()) {
                if (info.getType() != TvInputInfo.TYPE_HDMI) continue;
                if (info.getParentId() == null) {
                    list.add(info);
                } else {
                    devices.put(info.getParentId(), String.valueOf(info.loadLabel(c)).trim());
                }
            }
        } catch (RuntimeException e) {
            return out;
        }
        Collections.sort(list, (a, b) -> a.getId().compareTo(b.getId()));
        Pattern digit = Pattern.compile("(\\d)");
        for (int i = 0; i < list.size(); i++) {
            TvInputInfo info = list.get(i);
            int number = i + 1;
            Matcher m = digit.matcher(String.valueOf(info.loadLabel(c)));
            if (m.find()) number = Integer.parseInt(m.group(1));
            // TCL TVs report "connected standby" for every port, with or without a device; only truly "connected"
            // (a device that is on and sending a signal) makes the input show up.
            int state = TvInputManager.INPUT_STATE_DISCONNECTED;
            try {
                state = tim.getInputState(info.getId());
            } catch (RuntimeException ignored) {
            }
            if (!all && state != TvInputManager.INPUT_STATE_CONNECTED) continue;
            CharSequence custom = null;
            try {
                custom = info.loadCustomLabel(c);
            } catch (RuntimeException ignored) {
            }
            String reported = devices.containsKey(info.getId()) ? devices.get(info.getId()) : "";
            String label = custom != null && custom.length() > 0 ? custom.toString()
                    : !reported.isEmpty() && state == TvInputManager.INPUT_STATE_CONNECTED ? reported : "HDMI " + number;
            String symbol = state == TvInputManager.INPUT_STATE_CONNECTED || custom != null
                    ? deviceSymbol(label) : "hdmi";
            Item it = shortcut(INPUT, "hdmi" + number, label, symbol);
            it.inputId = info.getId();
            it.number = String.valueOf(number);
            it.connected = state == TvInputManager.INPUT_STATE_CONNECTED;
            out.add(it);
        }
        Collections.sort(out, (a, b) -> a.number.compareTo(b.number));
        // Allwinner's player opens only HDMI 1 (HY300: one port, though the board lists three)
        if (allwinnerInputs(c)) out.removeIf(it -> !"1".equals(it.number));
        // MIUI TV knows three HDMI ports; a board reporting a fourth leaves it with no way to be opened (a Redmi TV
        // lists HDMI 4 and answers no number for it), so it isn't shown.
        else if (xiaomiInputs(c)) out.removeIf(it -> !xiaomiPort(it));
        return out;
    }

    /** Allwinner's live TV player (HY300 projectors), the stock home screen's way to HDMI: it ignores the input asked for. */
    private static final ComponentName ALLWINNER_TV = new ComponentName("com.softwinner.awlivetv", "com.softwinner.awlivetv.MainActivity");
    /** Xiaomi's own source player (MIUI TV, the Chinese firmware): it takes the port as a number of its own. */
    private static final ComponentName XIAOMI_SOURCES = new ComponentName("com.xiaomi.mitv.tvplayer", "com.xiaomi.mitv.tvplayer.ExternalSourceActivity");
    private static final String XIAOMI_SOURCES_ACTION = "com.xiaomi.mitv.tvplayer.EXTSRC_PLAY";
    /** MIUI TV's numbers for HDMI 1 to 3 (VGA is 0 and AV 2). A number it doesn't know drops the TV to no source at all. */
    private static final int[] XIAOMI_HDMI = {23, 24, 25};

    /** Whether the activity is really there: Intent.resolveActivity hands an explicit component back without looking. */
    private static boolean exists(Context c, ComponentName component) {
        return new Intent().setComponent(component).resolveActivityInfo(c.getPackageManager(), 0) != null;
    }

    /** No app opens a passthrough input, so only the maker's own player can reach the TV's inputs. */
    private static boolean noPassthrough(Context c) {
        Intent view = new Intent(Intent.ACTION_VIEW, TvContract.buildChannelUriForPassthroughInput("x"));
        return view.resolveActivity(c.getPackageManager()) == null;
    }

    /** No app opens a passthrough input, but Allwinner's player is there. */
    private static boolean allwinnerInputs(Context c) {
        return noPassthrough(c) && exists(c, ALLWINNER_TV);
    }

    /** No app opens a passthrough input, but Xiaomi's source player is there (MIUI TV, a Redmi TV on Android 9 tested). */
    private static boolean xiaomiInputs(Context c) {
        return noPassthrough(c) && exists(c, XIAOMI_SOURCES);
    }

    /** The port's number, from the digit in its name, or 0 when it had none. */
    private static int port(Item it) {
        try {
            return Integer.parseInt(it.number);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** A port MIUI TV has a number for: the others can't be opened at all, so they aren't shown. */
    private static boolean xiaomiPort(Item it) {
        return port(it) >= 1 && port(it) <= XIAOMI_HDMI.length;
    }

    /**
     * How to open an HDMI input: the standard passthrough request, or, where no app answers it, the maker's own
     * player. Xiaomi's takes the port as its own "input" number.
     */
    private static Intent inputIntent(Context c, Item it) {
        if (allwinnerInputs(c)) return new Intent().setComponent(ALLWINNER_TV);
        if (xiaomiInputs(c) && xiaomiPort(it)) {
            return new Intent(XIAOMI_SOURCES_ACTION).setComponent(XIAOMI_SOURCES)
                    .putExtra("input", XIAOMI_HDMI[port(it) - 1]);
        }
        return new Intent(Intent.ACTION_VIEW, TvContract.buildChannelUriForPassthroughInput(it.inputId));
    }

    /** Words in a device's name, by the icon they pick: a game console, a streaming box, a sound system, a TV box. */
    private static final String[][] DEVICE_WORDS = {
        {"gamepad", "playstation", "ps5", "ps4", "ps3", "xbox", "nintendo", "switch", "steam deck", "console", "game"},
        {"play", "apple tv", "chromecast", "fire tv", "firetv", "roku", "shield", "mi box", "tv box", "tvbox", "stick", "streaming", "google tv", "android tv"},
        {"speaker", "soundbar", "sound bar", "receiver", "denon", "yamaha", "marantz", "onkyo", "bose", "sonos", "jbl", "audio", "home theater"},
        {"tv", "cable", "set-top", "decoder", "decodificador", "tuner", "sky", "claro", "vivo"},
    };

    /** The icon for an HDMI device, from the words in its name; a name that says nothing (or a plain port) is the HDMI plug. */
    static String deviceSymbol(String name) {
        String n = name == null ? "" : name.toLowerCase(Locale.ROOT);
        for (String[] group : DEVICE_WORDS) {
            for (int i = 1; i < group.length; i++) if (n.contains(group[i])) return group[0];
        }
        return "hdmi";
    }

    /** Installed, enabled TV apps (including those on the shelf and the TV's Settings), plus our own. */
    static final String CAT_STREAMING = "streaming", CAT_GAMES = "games", CAT_APPS = "apps";

    static String categoryFor(Context c, String pkg) {
        if (pkg == null) return CAT_APPS;
        String saved = Prefs.appCategory(pkg);
        if (CAT_STREAMING.equals(saved) || CAT_GAMES.equals(saved) || CAT_APPS.equals(saved)) return saved;
        try {
            ApplicationInfo info = c.getPackageManager().getApplicationInfo(pkg, 0);
            if ((info.flags & ApplicationInfo.FLAG_IS_GAME) != 0 || info.category == ApplicationInfo.CATEGORY_GAME) {
                return CAT_GAMES;
            }
            if (known(pkg) != null || info.category == ApplicationInfo.CATEGORY_VIDEO
                    || info.category == ApplicationInfo.CATEGORY_AUDIO) {
                return CAT_STREAMING;
            }
        } catch (PackageManager.NameNotFoundException ignored) {
        }
        return CAT_APPS;
    }

    static String categoryLabel(String cat) {
        if (CAT_STREAMING.equals(cat)) return Ui.tr("Streaming");
        if (CAT_GAMES.equals(cat)) return Ui.tr("Games");
        return Ui.tr("Apps");
    }

    static String nextCategory(String cat) {
        if (CAT_STREAMING.equals(cat)) return CAT_GAMES;
        if (CAT_GAMES.equals(cat)) return CAT_APPS;
        return CAT_STREAMING;
    }

    private static int categoryRank(String cat) {
        if (CAT_STREAMING.equals(cat)) return 0;
        if (CAT_GAMES.equals(cat)) return 1;
        return 2;
    }

    static List<Item> others(Context c) {
        Set<String> skip = new HashSet<>();
        skip.addAll(java.util.Arrays.asList(LIVE_TV_APPS));
        skip.add(c.getPackageName());
        skip.addAll(HIDDEN);
        List<Item> items = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String[] app : launchable(c)) {
            String pkg = app[0];
            if (skip.contains(pkg) || !seen.add(pkg)) continue;
            Item it = new Item();
            it.kind = APP;
            it.pkg = pkg;
            it.key = pkg;
            it.label = app[1];
            it.category = categoryFor(c, pkg);
            it.setTile(appTile(c, null, pkg));
            items.add(it);
        }
        Collections.sort(items, (a, b) -> {
            int cmp = Integer.compare(categoryRank(a.category), categoryRank(b.category));
            return cmp != 0 ? cmp : a.label.toLowerCase(Locale.ROOT).compareTo(b.label.toLowerCase(Locale.ROOT));
        });
        synchronized (TILES) {
            TILES.keySet().removeIf(k -> k.contains(".") && !seen.contains(k));
        }
        Item own = shortcut(SETTINGS, "kafetv-settings", "Kafe TV", null);
        own.category = CAT_APPS;
        own.setTile(appTile(c, "kafetv-settings", c.getPackageName()));
        items.add(own);
        return items;
    }

    /** Whether the package is currently shown on the home shelf (installed and within the shelf limit). */
    static boolean isOnShelf(Context c, String pkg) {
        PackageManager pm = c.getPackageManager();
        int max = maxShelf(c), shown = 0;
        for (String p : shelfPackages(c)) {
            if (shown >= max) break;
            if (launchIntent(pm, p) == null) continue;
            shown++;
            if (p.equals(pkg)) return true;
        }
        return false;
    }

    static Intent appInfoIntent(String pkg) {
        return new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                android.net.Uri.fromParts("package", pkg, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    static Intent uninstallIntent(String pkg) {
        return new Intent(Intent.ACTION_DELETE,
                android.net.Uri.fromParts("package", pkg, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    /** Only user-installed apps can be uninstalled (never system apps), and only if the TV handles ACTION_DELETE. */
    static boolean canUninstall(Context c, String pkg) {
        PackageManager pm = c.getPackageManager();
        try {
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            if ((ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0) return false;
            return uninstallIntent(pkg).resolveActivity(pm) != null;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    /** Opens the item with the system zoom transition growing out of the card (the app starts opening right away). */
    static boolean open(Activity a, Item it, View from, int x, int y, int w, int h) {
        return open(a, it, ActivityOptions.makeScaleUpAnimation(from, x, y, Math.max(w, 1), Math.max(h, 1)).toBundle());
    }

    /** Opens the item; `options` for the transition, or null (the screensaver has no card to grow out of). */
    static boolean open(Context a, Item it, android.os.Bundle options) {
        Intent intent, plain = null;   // plain: the app's own home, when it won't take the title's address
        switch (it.kind) {
            case APP:
                intent = launchIntent(a.getPackageManager(), it.pkg);
                plain = intent;
                if (plain != null) plain.addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                if (intent != null && it.uri != null) {
                    intent = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(it.uri)).addCategory(Intent.CATEGORY_BROWSABLE).setPackage(it.pkg);
                }
                break;
            case LIVE_TV:
                intent = liveTv(a);
                break;
            case INPUT:
                if (HomeMode.AMAZON && fireInput(a, it)) return true;
                intent = inputIntent(a, it);
                break;
            case SETTINGS:
                intent = new Intent().setComponent(new ComponentName(a, SettingsActivity.class));
                break;
            case ANDROID_SETTINGS:
                intent = tvSettingsIntent(a);
                break;
            case DEVICE:
                // A fresh task: else Back walks through whatever the maker's settings app had open before
                intent = new Intent(it.intent).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK);
                break;
            default:
                return false;
        }
        if (intent == null) return false;
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            a.startActivity(intent, options);
            return true;
        } catch (ActivityNotFoundException | SecurityException e) {
            AppLog.w("couldn't open " + it.label + ": " + e.getMessage());
            if (plain == null || plain == intent) return false;
            plain.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                a.startActivity(plain);
                return true;
            } catch (ActivityNotFoundException | SecurityException e2) {
                return false;
            }
        }
    }

    /**
     * Fire TV (a TV with Fire OS built in): an HDMI input through Amazon's own input switch, as its home screen does.
     * The standard request goes to Vewd's HbbTV player or to Amazon's Live TV, which both play the antenna's last
     * channel (an app's, like RaiPlay's) instead, and Amazon's input player wants a permission only Amazon's apps have.
     * The switch takes the port's hardware number: HW2 is HDMI 1. Tested on a Xiaomi Fire TV (MediaTek, Fire OS 8).
     */
    private static final Pattern HW = Pattern.compile("/HW(\\d+)$");

    private static boolean fireInput(Context c, Item it) {
        Matcher m = HW.matcher(it.inputId);
        if (!m.find()) return false;
        Intent sw = new Intent().setComponent(new ComponentName("com.amazon.tv.inputpreference.service",
                "com.amazon.tv.inputpreference.service.KaminoInputSwitchService"));
        if (c.getPackageManager().resolveService(sw, 0) == null) return false;
        try {
            if (c.startService(sw.putExtra("inputType", Integer.parseInt(m.group(1)))) == null) return false;
            AppLog.w("Fire TV input: HW" + m.group(1) + " for " + it.label);   // another board may number its ports differently
            return true;
        } catch (RuntimeException e) {
            AppLog.w("Amazon's input switch: " + e.getMessage());
            return false;
        }
    }

    /**
     * Live TV: tune the antenna input directly. MediaTek TV Center otherwise restores the last source used, which can
     * be HDMI, so its explicit activity receives the tuner URI. Other TV apps keep the standard channel-list request.
     */
    static Intent liveTv(Context c) {
        PackageManager pm = c.getPackageManager();
        // Fire TV: the antenna (digital terrestrial) entry of Amazon's Live TV, which plays the antenna's channels or
        // opens the channel scan when there are none yet. The channels request would also offer Vewd's HbbTV player,
        // and Live TV on its own plays the last channel, which can be an app's (RaiPlay's).
        if (HomeMode.AMAZON) {
            ComponentName dtt = new ComponentName("com.amazon.tv.livetv", "com.amazon.tv.livetv.DttIconWrapperActivity");
            // exists(), not resolveActivity: that hands an explicit component back without looking (the sticks have none)
            if (exists(c, dtt)) return new Intent().setComponent(dtt);
        }
        // MediaTek OneWorld TV Center (KTC/NextStar) has one input per tuner mode (antenna, cable, satellite): tuning one
        // switches the TV to that mode and hides the other channel lists, so it opens as it is, on its own last channel.
        Intent oneWorld = launchIntent(pm, "com.mediatek.tv.oneworld.tvcenter");
        if (oneWorld != null) return oneWorld;
        String tuner = tunerInput(c);
        Intent mediaTek = launchIntent(pm, "com.mediatek.wwtv.tvcenter");
        if (mediaTek != null && tuner != null) {
            return new Intent(Intent.ACTION_VIEW, TvContract.buildChannelUriForPassthroughInput(tuner))
                    .setComponent(mediaTek.getComponent());
        }
        if (tuner != null) {
            Intent channels = new Intent(Intent.ACTION_VIEW, TvContract.buildChannelsUriForInput(tuner));
            if (channels.resolveActivity(pm) != null) return channels;
        }
        if (mediaTek != null) return mediaTek;
        for (String pkg : LIVE_TV_APPS) {
            Intent app = launchIntent(pm, pkg);
            if (app != null) return app;
        }
        return null;
    }

    /**
     * The TV's antenna (tuner) input, or null. The TV maker's hardware tuner comes first: system apps also declare
     * tuner inputs (TCL: AirPlay), and Android names the hardware ones "…/HW<id>".
     */
    static String tunerInput(Context c) {
        TvInputManager tim = (TvInputManager) c.getSystemService(Context.TV_INPUT_SERVICE);
        if (tim == null) return null;
        String hardware = null, system = null, fallback = null;
        try {
            for (TvInputInfo info : tim.getTvInputList()) {
                if (info.getType() != TvInputInfo.TYPE_TUNER || info.isPassthroughInput()) continue;
                if (info.getServiceInfo() != null && info.getServiceInfo().applicationInfo != null
                        && (info.getServiceInfo().applicationInfo.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0) {
                    // Several hardware tuners (MediaTek: Tuner, Cable, Analog): digital antenna first, analog last.
                    // Haier H32S80EFX lists AnalogInputService/HW1 first, which opens on no channels in DVB-T2 countries;
                    // a Cecotec lists two TunerInputService ones, HW1 (analog) first.
                    if (info.getId().contains("/HW") && (hardware == null || tunerRank(info.getId()) < tunerRank(hardware))) {
                        hardware = info.getId();
                    }
                    if (system == null) system = info.getId();
                }
                if (fallback == null) fallback = info.getId();
            }
        } catch (RuntimeException ignored) {
        }
        return hardware != null ? hardware : system != null ? system : fallback;
    }

    /**
     * Live TV's tuner: the digital antenna first, then cable, then analog, by the input's name (Haier H32S80EFX's
     * Tuner/Cable/AnalogInputService, #254); between inputs of one name, the lowest hardware number (a Cecotec on a
     * Vestel base: TunerInputService/HW0 is the antenna and HW1 analog, listed first, #312). "atv" only in the
     * service's class name (Amlogic's ATVInputService), so a package with it in its name doesn't count as analog.
     */
    private static int tunerRank(String id) {
        String s = id.toLowerCase(Locale.ROOT), cls = s.substring(Math.max(0, s.indexOf('/')));   // the service's class
        int kind = s.contains("analog") || cls.contains(".atv") ? 2 : s.contains("cable") ? 1 : 0;
        Matcher m = HW.matcher(id);
        int hw = m.find() && m.group(1).length() <= 3 ? Integer.parseInt(m.group(1)) : 999;
        return kind * 1000 + hw;
    }

    static List<String[]> launchable(Context c) {
        PackageManager pm = c.getPackageManager();
        List<String[]> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        try {
            Intent tv = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
            for (ResolveInfo ri : pm.queryIntentActivities(tv, 0)) {
                String pkg = ri.activityInfo.packageName;
                if (seen.add(pkg)) out.add(new String[] {pkg, String.valueOf(ri.loadLabel(pm))});
            }
            Intent phone = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
            for (ResolveInfo ri : pm.queryIntentActivities(phone, 0)) {
                String pkg = ri.activityInfo.packageName;
                boolean system = (ri.activityInfo.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                if ((system && !SYSTEM_SHOWN.contains(pkg)) || !seen.add(pkg)) continue;
                out.add(new String[] {pkg, String.valueOf(ri.loadLabel(pm))});
            }
        } catch (RuntimeException e) {
            AppLog.w("launchable apps: " + e.getMessage());
        }
        return out;
    }

    static Intent launchIntent(PackageManager pm, String pkg) {
        try {
            Intent intent = pm.getLeanbackLaunchIntentForPackage(pkg);
            return intent != null ? intent : pm.getLaunchIntentForPackage(pkg);
        } catch (RuntimeException e) {
            return null;
        }
    }

    // MARK: - Colored logos (shelf)

    /** Bump when the way logos are lifted changes (the ones saved on disk are redone). */
    private static final int LOGO_VERSION = 5;

    private static Bitmap shelfLogo(Context c, String key, String pkg, String mode, boolean extract) {
        synchronized (LOGOS) {
            if (LOGOS.containsKey(key)) return LOGOS.get(key);
        }
        Bitmap logo = ownLogo(c, key);
        File file = logoFile(c, key, pkg), none = new File(file.getPath() + ".none");
        if (logo == null && file.exists()) logo = BitmapFactory.decodeFile(file.getPath());
        if (logo == null) {
            if (none.exists()) {
                logo = null;
            } else if (!extract) {
                return null;
            } else {
                logo = bannerLogo(c, pkg, mode.equals("tint"), mode.equals("play"), mode.equals("white"));
                saveLogo(logo, file, none);
            }
        }
        if (logo != null) logo.setHasMipMap(true);
        synchronized (LOGOS) {
            LOGOS.put(key, logo);
        }
        return logo;
    }

    /** File for the logo lifted from the TV art: it changes when the app is updated (the art may have changed). */
    private static File logoFile(Context c, String key, String pkg) {
        long updated = 0;
        try {
            updated = c.getPackageManager().getPackageInfo(pkg, 0).lastUpdateTime;
        } catch (PackageManager.NameNotFoundException ignored) {
        }
        return new File(new File(c.getCacheDir(), "logos"), key + "-" + updated + "-v" + LOGO_VERSION + ".png");
    }

    private static void saveLogo(Bitmap logo, File file, File none) {
        File dir = file.getParentFile();
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        String key = file.getName().substring(0, file.getName().lastIndexOf('-', file.getName().lastIndexOf("-v") - 1));
        File[] old = dir.listFiles((d, name) -> name.matches(java.util.regex.Pattern.quote(key) + "-\\d+-v\\d+\\.png(\\.none)?"));
        if (old != null) {
            for (File f : old) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        }
        try (FileOutputStream out = new FileOutputStream(logo != null ? file : none)) {
            if (logo != null) logo.compress(Bitmap.CompressFormat.PNG, 100, out);
        } catch (IOException e) {
            AppLog.w("logo not saved: " + e.getMessage());
        }
    }

    /** Cached fraction (0 to 1) of the logo's pixels that have ink, computed once per logo key. */
    private static float logoInk(String key, Bitmap logo) {
        synchronized (LOGO_INKS) {
            Float cached = LOGO_INKS.get(key);
            if (cached != null) return cached;
        }
        float v = ink(logo);
        synchronized (LOGO_INKS) {
            LOGO_INKS.put(key, v);
        }
        return v;
    }

    private static float ink(Bitmap logo) {
        int w = logo.getWidth(), h = logo.getHeight(), hits = 0, total = 0;
        int stepY = Math.max(1, h / 48), stepX = Math.max(1, w / 96);
        int[] row = new int[w];
        for (int y = 0; y < h; y += stepY) {
            logo.getPixels(row, 0, w, 0, y, w, 1);
            for (int x = 0; x < w; x += stepX) {
                if ((row[x] >>> 24) > 128) hits++;
                total++;
            }
        }
        return total == 0 ? 0.4f : Math.max(0.08f, (float) hits / total);
    }

    /**
     * Logo lifted from the app's TV art: the background is removed (estimated from the edges, gradients are fine), the
     * brand colors stay and black turns white (the card is dark). With `tint`, a white logo on a colored background
     * takes the background's color; with `holes`, holes inside colored shapes (the play triangle) turn white; with
     * `white`, only what is white is kept (anything colored or dark is background). The edges are "decontaminated" (no
     * halo from the background).
     */
    private static Bitmap bannerLogo(Context c, String pkg, boolean tint, boolean holes, boolean white) {
        Drawable d = bannerDrawable(c, pkg);
        if (d == null) return null;
        final int w = 768, h = 432;
        // The art at its own resolution, then filtered down: the lifting below works at 768×432.
        float k = detail(d, w, h);
        Bitmap big = Bitmap.createBitmap(Math.round(w * k), Math.round(h * k), Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(big);
        canvas.drawColor(0xFF15161C);
        d.setBounds(0, 0, big.getWidth(), big.getHeight());
        d.draw(canvas);
        Bitmap src = shrink(big, w, h);
        int[] px = new int[w * h];
        src.getPixels(px, 0, w, 0, 0, w, h);
        src.recycle();
        // Edge profiles (a 3% band), smoothed: the background at any point is the "patch" spanning the four sides.
        int band = Math.round(h * 0.03f);
        float[][] left = new float[h][3], right = new float[h][3], top = new float[w][3], bottom = new float[w][3];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < band; x++) {
                add(left[y], px[y * w + x], 1f / band);
                add(right[y], px[y * w + w - 1 - x], 1f / band);
            }
        }
        for (int x = 0; x < w; x++) {
            for (int y = 0; y < band; y++) {
                add(top[x], px[y * w + x], 1f / band);
                add(bottom[x], px[(h - 1 - y) * w + x], 1f / band);
            }
        }
        smooth(left, 25);
        smooth(right, 25);
        smooth(top, 41);
        smooth(bottom, 41);
        float[] p00 = top[0], p10 = top[w - 1], p01 = bottom[0], p11 = bottom[w - 1];
        float[] mean = new float[3];
        for (int i = 0; i < 3; i++) mean[i] = (p00[i] + p10[i] + p01[i] + p11[i] + top[w / 2][i] + bottom[w / 2][i] + left[h / 2][i] + right[h / 2][i]) / 8;
        float bgLum = lum(mean), bgSat = sat(mean);
        // Distance of each pixel from the background, then the largest one within 2 px: the ink beside an edge pixel.
        float[] dist = new float[w * h], near = new float[w * h], tmp = new float[w * h];
        float[] bg = new float[3], col = new float[3];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                background(bg, x, y, w, h, top, bottom, left, right);
                dist[y * w + x] = distance(px[y * w + x], bg);
            }
        }
        maxFilter(dist, tmp, w, h, 2, true);
        maxFilter(tmp, near, w, h, 2, false);
        int[] out = new int[w * h];
        int opaque = 0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int idx = y * w + x;
                int p = px[idx];
                col[0] = ((p >> 16) & 255) / 255f;
                col[1] = ((p >> 8) & 255) / 255f;
                col[2] = (p & 255) / 255f;
                float a;
                if (white) {
                    // Only what is white is ink: on a busy gradient the distance from the background says nothing.
                    a = Ui.smoothstep(0.55f, 0.85f, lum(col)) * (1 - Ui.smoothstep(0.12f, 0.3f, sat(col)));
                    if (a <= 0.004f) continue;
                    col[0] = col[1] = col[2] = 1f;
                } else {
                    // Is there ink here (the old thresholds, on the nearby ink), and how much of this pixel it covers
                    // (its distance against that ink's): solid parts stay opaque, edges keep their anti-aliasing.
                    float gate = Ui.smoothstep(0.07f, 0.22f, near[idx]);
                    if (gate <= 0.004f) continue;
                    a = gate * Ui.clamp((dist[idx] - 0.04f) / (0.85f * (near[idx] - 0.04f)));
                    if (a <= 0.004f) continue;
                    background(bg, x, y, w, h, top, bottom, left, right);
                    for (int i = 0; i < 3; i++) col[i] = Ui.clamp((col[i] - (1 - a) * bg[i]) / a);   // no background halo
                    float l = lum(col), s = sat(col);
                    if (bgLum > 0.6f && darkOnLight(col, bg, l)) {
                        col[0] = col[1] = col[2] = 1f;                  // black text on a light background → white
                    } else if (tint && bgLum <= 0.6f && bgLum > 0.1f && bgSat > 0.35f && l > 0.7f && s < 0.25f) {
                        vivid(bg, col);                                 // white logo on brand color → that color, vivid
                    }
                }
                out[idx] = (Math.round(a * 255) << 24) | (Math.round(col[0] * 255) << 16) | (Math.round(col[1] * 255) << 8) | Math.round(col[2] * 255);
                if (a > 0.5f) opaque++;
            }
        }
        float area = (float) opaque / (w * h);
        if (area < 0.01f || area > 0.6f) return null;    // couldn't split the logo from the background: keep the card
        if (holes) fillHoles(out, w, h);
        return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888);
    }

    private static Drawable bannerDrawable(Context c, String pkg) {
        PackageManager pm = c.getPackageManager();
        try {
            Intent launch = launchIntent(pm, pkg);
            if (launch != null && launch.getComponent() != null) {
                ActivityInfo ai = pm.getActivityInfo(launch.getComponent(), 0);
                int res = ai.getBannerResource();
                if (res != 0) {
                    android.content.res.Resources r = pm.getResourcesForApplication(ai.applicationInfo);
                    android.util.TypedValue value = new android.util.TypedValue();
                    r.getValue(res, value, true);
                    Drawable d = r.getDrawableForDensity(res, DisplayMetrics.DENSITY_XXXHIGH, null);
                    if (d != null) AppLog.w("TV banner for " + pkg + ": " + value.string + " (" + d.getIntrinsicWidth() + "×" + d.getIntrinsicHeight() + ")");
                    return d;
                }
            }
            return pm.getApplicationBanner(pkg);
        } catch (PackageManager.NameNotFoundException | RuntimeException e) {
            return null;
        }
    }

    /** The background at (x, y): the patch spanning the four smoothed edge profiles (gradients are fine). */
    private static void background(float[] bg, int x, int y, int w, int h, float[][] top, float[][] bottom,
                                   float[][] left, float[][] right) {
        float u = (float) x / (w - 1), v = (float) y / (h - 1);
        float[] p00 = top[0], p10 = top[w - 1], p01 = bottom[0], p11 = bottom[w - 1];
        for (int i = 0; i < 3; i++) {
            bg[i] = (1 - v) * top[x][i] + v * bottom[x][i] + (1 - u) * left[y][i] + u * right[y][i]
                    - ((1 - u) * (1 - v) * p00[i] + u * (1 - v) * p10[i] + (1 - u) * v * p01[i] + u * v * p11[i]);
        }
    }

    /** Color distance (0 to 1, RMS of the channels) between a pixel and the background. */
    private static float distance(int p, float[] bg) {
        float r = ((p >> 16) & 255) / 255f - bg[0], g = ((p >> 8) & 255) / 255f - bg[1], b = (p & 255) / 255f - bg[2];
        return (float) Math.sqrt((r * r + g * g + b * b) / 3);
    }

    /** Largest value within r in one direction. */
    private static void maxFilter(float[] in, float[] out, int w, int h, int r, boolean horizontal) {
        int n = horizontal ? w : h, lines = horizontal ? h : w, step = horizontal ? 1 : w, lineStep = horizontal ? w : 1;
        for (int line = 0; line < lines; line++) {
            int base = line * lineStep;
            for (int i = 0; i < n; i++) {
                float m = 0;
                for (int j = Math.max(0, i - r); j <= Math.min(n - 1, i + r); j++) m = Math.max(m, in[base + j * step]);
                out[base + i * step] = m;
            }
        }
    }

    /** Closed holes inside colored shapes (the play triangle) turn white; the ones in letters don't. */
    private static void fillHoles(int[] px, int w, int h) {
        byte[] mark = new byte[w * h];   // 1 = outside (reached from the border), 2 = hole already visited
        int[] queue = new int[w * h];
        int head = 0, tail = 0;
        for (int x = 0; x < w; x++) {
            for (int y : new int[] {0, h - 1}) {
                int i = y * w + x;
                if (mark[i] == 0 && (px[i] >>> 24) < 128) { mark[i] = 1; queue[tail++] = i; }
            }
        }
        for (int y = 0; y < h; y++) {
            int left = y * w;
            if (mark[left] == 0 && (px[left] >>> 24) < 128) { mark[left] = 1; queue[tail++] = left; }
            int right = left + w - 1;
            if (mark[right] == 0 && (px[right] >>> 24) < 128) { mark[right] = 1; queue[tail++] = right; }
        }
        while (head < tail) {
            int i = queue[head++], x = i % w, y = i / w;
            if (x > 0) { int n = i - 1; if (mark[n] == 0 && (px[n] >>> 24) < 128) { mark[n] = 1; queue[tail++] = n; } }
            if (x < w - 1) { int n = i + 1; if (mark[n] == 0 && (px[n] >>> 24) < 128) { mark[n] = 1; queue[tail++] = n; } }
            if (y > 0) { int n = i - w; if (mark[n] == 0 && (px[n] >>> 24) < 128) { mark[n] = 1; queue[tail++] = n; } }
            if (y < h - 1) { int n = i + w; if (mark[n] == 0 && (px[n] >>> 24) < 128) { mark[n] = 1; queue[tail++] = n; } }
        }
        float[] hsvTmp = new float[3];
        for (int start = 0; start < w * h; start++) {
            if (mark[start] != 0 || (px[start] >>> 24) >= 128) continue;
            head = 0;
            tail = 0;
            queue[tail++] = start;
            mark[start] = 2;
            float satSum = 0;
            int border = 0;
            while (head < tail) {
                int i = queue[head++], x = i % w, y = i / w;
                for (int d = 0; d < 4; d++) {
                    int n = d == 0 ? (x > 0 ? i - 1 : -1)
                            : d == 1 ? (x < w - 1 ? i + 1 : -1)
                            : d == 2 ? (y > 0 ? i - w : -1)
                            : (y < h - 1 ? i + w : -1);
                    if (n < 0) continue;
                    if ((px[n] >>> 24) >= 128) {
                        hsvTmp[0] = ((px[n] >> 16) & 255) / 255f;
                        hsvTmp[1] = ((px[n] >> 8) & 255) / 255f;
                        hsvTmp[2] = (px[n] & 255) / 255f;
                        satSum += sat(hsvTmp);
                        border++;
                    } else if (mark[n] == 0) {
                        mark[n] = 2;
                        queue[tail++] = n;
                    }
                }
            }
            if (border > 0 && satSum / border > 0.45f && tail < w * h / 20) {
                for (int k = 0; k < tail; k++) px[queue[k]] = 0xFFFFFFFF;
            }
        }
    }

    private static Bitmap trimLogo(Bitmap b) {
        Bitmap t = trim(b);
        if (t != b) b.recycle();
        int pad = Math.max(2, Math.round(Math.max(t.getWidth(), t.getHeight()) * 0.02f));
        Bitmap out = Bitmap.createBitmap(t.getWidth() + 2 * pad, t.getHeight() + 2 * pad, Bitmap.Config.ARGB_8888);
        new Canvas(out).drawBitmap(t, pad, pad, null);
        t.recycle();
        return out;
    }

    private static void add(float[] acc, int p, float k) {
        acc[0] += ((p >> 16) & 255) / 255f * k;
        acc[1] += ((p >> 8) & 255) / 255f * k;
        acc[2] += (p & 255) / 255f * k;
    }

    /** Moving average (odd window) on each channel of the profile. */
    private static void smooth(float[][] profile, int window) {
        int n = profile.length, r = window / 2;
        float[][] copy = new float[n][];
        for (int i = 0; i < n; i++) copy[i] = profile[i].clone();
        for (int i = 0; i < n; i++) {
            float[] sum = new float[3];
            int count = 0;
            for (int j = Math.max(0, i - r); j <= Math.min(n - 1, i + r); j++) {
                for (int k = 0; k < 3; k++) sum[k] += copy[j][k];
                count++;
            }
            for (int k = 0; k < 3; k++) profile[i][k] = sum[k] / count;
        }
    }

    private static float lum(float[] c) {
        return 0.2126f * c[0] + 0.7152f * c[1] + 0.0722f * c[2];
    }

    private static float sat(float[] c) {
        float max = Math.max(c[0], Math.max(c[1], c[2])), min = Math.min(c[0], Math.min(c[1], c[2]));
        return max <= 0 ? 0 : (max - min) / max;
    }

    /** Dark ink on a light background (including black anti-aliased against a bright colored background like yellow). */
    private static boolean darkOnLight(float[] col, float[] bg, float l) {
        float max = Math.max(col[0], Math.max(col[1], col[2]));
        float min = Math.min(col[0], Math.min(col[1], col[2]));
        if (l < 0.42f && (max - min) < 0.18f) return true;
        float bg2 = bg[0] * bg[0] + bg[1] * bg[1] + bg[2] * bg[2];
        if (bg2 <= 0.01f) return false;
        float t = (col[0] * bg[0] + col[1] * bg[1] + col[2] * bg[2]) / bg2;
        if (t < 0f || t > 0.65f) return false;
        float dr = col[0] - t * bg[0], dg = col[1] - t * bg[1], db = col[2] - t * bg[2];
        return dr * dr + dg * dg + db * db < 0.015f;
    }

    /** The local background color (gradients included), vivid and bright: the logo stands out on the dark card. */
    private static void vivid(float[] bg, float[] out) {
        float[] hsv = new float[3];
        android.graphics.Color.RGBToHSV(Math.round(bg[0] * 255), Math.round(bg[1] * 255), Math.round(bg[2] * 255), hsv);
        hsv[1] = Math.max(hsv[1], 0.55f);
        hsv[2] = 1f;
        int c = android.graphics.Color.HSVToColor(hsv);
        out[0] = ((c >> 16) & 255) / 255f;
        out[1] = ((c >> 8) & 255) / 255f;
        out[2] = (c & 255) / 255f;
    }

    // MARK: - Cards

    private static Bitmap appTile(Context c, String key, String pkg) {
        String cacheKey = key != null ? key : pkg;
        synchronized (TILES) {
            Bitmap cached = TILES.get(cacheKey);
            if (cached != null) return cached;
        }
        Bitmap tile = bannerTile(c, pkg);
        if (tile == null) tile = iconTile(c, pkg);
        tile.setHasMipMap(true);
        synchronized (TILES) {
            Bitmap existing = TILES.get(cacheKey);
            if (existing != null) {
                tile.recycle();
                return existing;
            }
            TILES.put(cacheKey, tile);
        }
        return tile;
    }

    /** The app's official TV art (the Android TV banner), at the highest density the app has. */
    private static Bitmap bannerTile(Context c, String pkg) {
        PackageManager pm = c.getPackageManager();
        Drawable d = null;
        try {
            Intent launch = launchIntent(pm, pkg);
            if (launch != null && launch.getComponent() != null) {
                ActivityInfo ai = pm.getActivityInfo(launch.getComponent(), 0);
                int res = ai.getBannerResource();
                if (res != 0) d = pm.getResourcesForApplication(ai.applicationInfo).getDrawableForDensity(res, DisplayMetrics.DENSITY_XXXHIGH, null);
            }
            if (d == null) d = pm.getApplicationBanner(pkg);
        } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
        }
        if (d == null) return null;
        float k = detail(d, TILE_W, TILE_H);
        int w = Math.round(TILE_W * k), h = Math.round(TILE_H * k);
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(b);
        canvas.drawColor(0xFF15161C);   // banners with transparency sit on a dark background
        d.setBounds(0, 0, w, h);
        d.draw(canvas);
        return shrink(b, TILE_W, TILE_H);
    }

    /** No banner: the app's icon (in its proper shape, with some margin) on a dark card. */
    private static Bitmap iconTile(Context c, String pkg) {
        Drawable icon = null;
        try {
            PackageManager pm = c.getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            if (ai.icon != 0) {
                try {
                    icon = pm.getResourcesForApplication(ai).getDrawableForDensity(ai.icon, DisplayMetrics.DENSITY_XXXHIGH, null);
                } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
                }
            }
            if (icon == null) icon = pm.getApplicationIcon(ai);
        } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
        }
        if (icon == null) return darkTile(TILE_W, TILE_H);
        boolean adaptive = android.os.Build.VERSION.SDK_INT >= 26 && icon instanceof AdaptiveIconDrawable;
        // Drawn at the icon's own resolution (the whole tile, so the squircle's edge is smooth too), then filtered down.
        float drawn = TILE_H * (adaptive ? 0.56f * 1.5f : 0.46f);
        float k = detail(icon, drawn, drawn);
        int tw = Math.round(TILE_W * k), th = Math.round(TILE_H * k);
        Bitmap b = darkTile(tw, th);
        Canvas canvas = new Canvas(b);
        int size = Math.round(th * 0.56f);
        float left = (tw - size) / 2f, top = (th - size) / 2f;
        if (adaptive) {
            Adaptive.draw(icon, canvas, size, left, top);
        } else {
            // Legacy icon (a free-form drawing with transparency): smaller, no frame.
            int s = Math.round(th * 0.46f);
            icon.setBounds((tw - s) / 2, (th - s) / 2, (tw + s) / 2, (th + s) / 2);
            icon.draw(canvas);
        }
        return shrink(b, TILE_W, TILE_H);
    }

    /** Opens TV Settings (`com.android.tv.settings`) when present, else falls back to the system Settings intent. */
    static Intent tvSettingsIntent(Context c) {
        Intent tv = new Intent(Settings.ACTION_SETTINGS).setPackage("com.android.tv.settings");
        if (tv.resolveActivity(c.getPackageManager()) != null) return tv;
        return new Intent(Settings.ACTION_SETTINGS);
    }

    /** Only this class touches AdaptiveIconDrawable (API 26), so HomeApps still verifies on Android 7.1. */
    private static final class Adaptive {
        static void draw(Drawable icon, Canvas canvas, int size, float left, float top) {
            AdaptiveIconDrawable a = (AdaptiveIconDrawable) icon;
            Bitmap layers = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas lc = new Canvas(layers);
            int pad = size / 4;
            for (Drawable layer : new Drawable[] {a.getBackground(), a.getForeground()}) {
                if (layer == null) continue;
                layer.setBounds(-pad, -pad, size + pad, size + pad);
                layer.draw(lc);
            }
            int x = Math.round(left), y = Math.round(top);
            BitmapShader shader = new BitmapShader(layers, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            Matrix m = new Matrix();
            m.setTranslate(x, y);
            shader.setLocalMatrix(m);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setShader(shader);
            canvas.drawRoundRect(x, y, x + size, y + size, size * 0.2237f, size * 0.2237f, p);
            p.setShader(null);
            layers.recycle();
        }
    }

    /**
     * How much bigger than w × h to draw d so it's near its own resolution (vectors: 2×), at most 2×: after an update
     * every tile is made again, some on the UI thread.
     */
    private static float detail(Drawable d, float w, float h) {
        int iw = d.getIntrinsicWidth(), ih = d.getIntrinsicHeight();
        float k = iw > 0 && ih > 0 ? Math.max(iw / w, ih / h) : 2f;
        return Math.max(1f, Math.min(2f, k));
    }

    /** Filtered down to w × h (Ui.downscale); the big one is recycled. */
    private static Bitmap shrink(Bitmap big, int w, int h) {
        Bitmap out = Ui.downscale(big, w, h);
        if (out != big) big.recycle();
        return out;
    }

    private static Bitmap darkTile(int w, int h) {
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Paint bg = new Paint();
        bg.setShader(new LinearGradient(0, 0, 0, h, 0xFF2B2E3A, 0xFF17191F, Shader.TileMode.CLAMP));
        new Canvas(b).drawRect(0, 0, w, h, bg);
        return b;
    }

    /** Official logo (tools/logos.py): trims the transparent margins and scales it down to at most 512 px. */
    private static Bitmap ownLogo(Context c, String key) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream in = c.getAssets().open("logos/" + key + ".png")) {
                BitmapFactory.decodeStream(in, null, bounds);
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = 1;
            int largest = Math.max(bounds.outWidth, bounds.outHeight);
            while (largest / (opts.inSampleSize * 2) >= 640) opts.inSampleSize *= 2;
            Bitmap b;
            try (InputStream in = c.getAssets().open("logos/" + key + ".png")) {
                b = BitmapFactory.decodeStream(in, null, opts);
            }
            if (b == null) return null;
            Bitmap trimmed = trim(b);
            if (trimmed != b) b.recycle();
            b = trimmed;
            float scale = Math.min(1f, 512f / Math.max(b.getWidth(), b.getHeight()));
            if (scale < 1f) {
                Bitmap scaled = Bitmap.createScaledBitmap(b, Math.max(1, Math.round(b.getWidth() * scale)),
                        Math.max(1, Math.round(b.getHeight() * scale)), true);
                if (scaled != b) b.recycle();
                b = scaled;
            }
            return b;
        } catch (IOException e) {
            return null;
        }
    }

    private static Bitmap trim(Bitmap b) {
        int w = b.getWidth(), h = b.getHeight();
        int[] row = new int[w];
        int top = h, bottom = -1, left = w, right = -1;
        for (int y = 0; y < h; y++) {
            b.getPixels(row, 0, w, 0, y, w, 1);
            for (int x = 0; x < w; x++) {
                if ((row[x] >>> 24) > 10) {
                    if (y < top) top = y;
                    bottom = y;
                    if (x < left) left = x;
                    if (x > right) right = x;
                }
            }
        }
        if (bottom < 0) return b;
        return Bitmap.createBitmap(b, left, top, right - left + 1, bottom - top + 1);
    }
}
