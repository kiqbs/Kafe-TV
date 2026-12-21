package io.kafetv;

import android.content.Context;
import android.content.pm.PackageManager;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Exports and safely merges Kafe TV user preferences as JSON (for QR code LAN backup/restore).
 * Never logs secrets such as the TMDB API key.
 */
final class ConfigBackup {
    private ConfigBackup() {}

    static final class RestoreResult {
        final boolean ok;
        final String error;
        final BackupRules.RestoreReport report;

        private RestoreResult(boolean ok, String error, BackupRules.RestoreReport report) {
            this.ok = ok;
            this.error = error;
            this.report = report;
        }

        static RestoreResult ok(BackupRules.RestoreReport report) {
            return new RestoreResult(true, null, report);
        }

        static RestoreResult fail(String error) {
            return new RestoreResult(false, error, null);
        }
    }

    static String fileName() {
        String date = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
        return BackupRules.backupFileName(date);
    }

    static String exportJson(Context app, boolean includeTmdbKey) {
        JSONObject root = new JSONObject();
        JSONObject settings = new JSONObject();
        try {
            root.put("app", BackupRules.APP_ID);
            root.put("schemaVersion", BackupRules.SCHEMA_VERSION);
            root.put("appVersion", appVersion(app));
            root.put("exportedAt", new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).format(new Date()));

            settings.put("language", Prefs.language());
            settings.put("theme", Prefs.theme());
            settings.put("temperature", Prefs.temperature());
            settings.put("city", new JSONObject()
                    .put("name", Prefs.city())
                    .put("latitude", Prefs.latitude())
                    .put("longitude", Prefs.longitude())
                    .put("country", Prefs.country()));
            settings.put("sounds", Prefs.sounds());
            settings.put("saverWatch", Prefs.saverWatch());
            settings.put("topContent", Prefs.topContent());
            settings.put("servicesOff", new JSONArray(Prefs.servicesOffList()));
            settings.put("watchOff", new JSONArray(Prefs.watchOff()));
            settings.put("watchHidden", new JSONArray(Prefs.watchHidden()));
            settings.put("weather", Prefs.weather());
            settings.put("calendar", Prefs.calendar());
            settings.put("forecast", Prefs.forecast());
            settings.put("nowPlaying", Prefs.nowPlaying());
            settings.put("photos", Prefs.photos());
            settings.put("largeText", Prefs.largeText());
            settings.put("reduceTransparency", Prefs.reduceTransparency());
            settings.put("highContrastFocus", Prefs.highContrastFocus());
            settings.put("reduceMotion", Prefs.reduceMotion());
            settings.put("openWith", Prefs.openWith());
            settings.put("shelf", new JSONArray(HomeApps.shelfPackages(app)));
            List<String> top = Prefs.topButtons();
            if (top != null) settings.put("topButtons", new JSONArray(top));
            JSONObject cats = new JSONObject();
            for (Map.Entry<String, String> e : Prefs.appCategories().entrySet()) {
                cats.put(e.getKey(), e.getValue());
            }
            settings.put("appCategories", cats);
            settings.put("airplay", Prefs.airplayEnabled());
            settings.put("sleepShown", Prefs.sleepShown());
            settings.put("sleepPlace", Prefs.sleepPlace());
            settings.put("searchHistory", new JSONArray(Prefs.searchHistory()));
            JSONObject keys = new JSONObject();
            for (int code : Prefs.KEYS) {
                keys.put(String.valueOf(code), Prefs.keyApp(code));
            }
            settings.put("remoteKeys", keys);
            if (includeTmdbKey) {
                String tmdb = Prefs.tmdbKey();
                if (!tmdb.isEmpty()) settings.put("tmdbKey", tmdb);
            }
            root.put("settings", settings);
            return root.toString(2);
        } catch (JSONException e) {
            throw new IllegalStateException("Failed to serialize backup", e);
        }
    }

    static RestoreResult importJson(Context app, String jsonText) {
        if (jsonText == null || jsonText.trim().isEmpty()) {
            return RestoreResult.fail(Ui.tr("The backup file is empty."));
        }
        if (jsonText.getBytes(StandardCharsets.UTF_8).length > BackupRules.MAX_BACKUP_BYTES) {
            return RestoreResult.fail(Ui.tr("The backup file is too large."));
        }
        final JSONObject root;
        try {
            root = new JSONObject(jsonText);
        } catch (JSONException e) {
            return RestoreResult.fail(Ui.tr("Invalid backup file."));
        }
        String appId = root.optString("app", "");
        int schema = root.optInt("schemaVersion", -1);
        if (!BackupRules.isSupportedHeader(appId, schema)) {
            return RestoreResult.fail(Ui.tr("This file is not a compatible Kafe TV backup."));
        }
        JSONObject s = root.optJSONObject("settings");
        if (s == null) {
            return RestoreResult.fail(Ui.tr("This file is not a compatible Kafe TV backup."));
        }

        PackageManager pm = app.getPackageManager();
        Set<String> installed = new HashSet<>();
        Set<String> shelfAllowed = new HashSet<>();
        for (String[] cand : HomeApps.shelfCandidates(app)) {
            if (HomeApps.launchIntent(pm, cand[0]) != null) {
                shelfAllowed.add(cand[0]);
                installed.add(cand[0]);
            }
        }
        for (String[] a : HomeApps.launchable(app)) installed.add(a[0]);
        Set<Integer> supportedKeys = new HashSet<>();
        for (int code : Prefs.KEYS) supportedKeys.add(code);
        Set<String> topAllowed = new HashSet<>(HomeApps.TOP_EDITABLE);

        int applied = 0;
        int[] skippedApps = new int[1];
        int[] skippedKeys = new int[1];
        boolean tmdbImported = false;
        boolean nowPlayingChanged = false;
        boolean remoteKeysChanged = false;
        boolean sleepUiChanged = false;
        boolean oldNowPlaying = Prefs.nowPlaying();

        if (s.has("language")) {
            String v = s.optString("language", "");
            if (BackupRules.isValidLanguage(v)) {
                Prefs.setLanguage(v.trim());
                sleepUiChanged = true;
                applied++;
            }
        }
        if (s.has("theme")) {
            String v = s.optString("theme", "");
            if (BackupRules.isValidTheme(v)) {
                Prefs.setTheme(v);
                applied++;
            }
        }
        if (s.has("temperature")) {
            String v = s.optString("temperature", "");
            if (BackupRules.isValidTemperature(v)) {
                Prefs.setTemperature(v);
                applied++;
            }
        }
        if (s.has("city")) {
            JSONObject city = s.optJSONObject("city");
            if (city != null) {
                String name = city.optString("name", "").trim();
                String lat = city.optString("latitude", "");
                String lon = city.optString("longitude", "");
                String cc = city.optString("country", "").trim();
                if (BackupRules.isValidCityName(name) && BackupRules.isValidCoords(lat, lon)
                        && BackupRules.isValidCountryCode(cc)) {
                    Prefs.setCity(name, BackupRules.formatCoord(lat), BackupRules.formatCoord(lon), cc);
                    applied++;
                }
            }
        }
        if (isBool(s, "sounds")) { Prefs.setSounds(s.optBoolean("sounds")); applied++; }
        if (isBool(s, "saverWatch")) { Prefs.setSaverWatch(s.optBoolean("saverWatch")); applied++; }
        if (s.has("topContent")) {
            String v = s.optString("topContent", "");
            if (BackupRules.isValidTopContent(v)) {
                Prefs.setTopContent(v);
                applied++;
            }
        }
        if (s.has("servicesOff")) {
            List<String> list = readStringList(s.optJSONArray("servicesOff"), BackupRules.MAX_LIST_SIZE);
            if (list != null) {
                Prefs.setServicesOffList(list);
                applied++;
            }
        }
        if (s.has("watchOff")) {
            List<String> list = readStringList(s.optJSONArray("watchOff"), BackupRules.MAX_LIST_SIZE);
            if (list != null) {
                Prefs.setWatchOff(new LinkedHashSet<>(list));
                applied++;
            }
        }
        if (s.has("watchHidden")) {
            List<String> list = readStringList(s.optJSONArray("watchHidden"), BackupRules.MAX_LIST_SIZE);
            if (list != null) {
                Prefs.setWatchHidden(new LinkedHashSet<>(list));
                applied++;
            }
        }
        if (isBool(s, "weather")) { Prefs.setWeather(s.optBoolean("weather")); applied++; }
        if (isBool(s, "calendar")) { Prefs.setCalendar(s.optBoolean("calendar")); applied++; }
        if (s.has("forecast")) {
            String v = s.optString("forecast", "");
            if (BackupRules.isValidForecast(v)) {
                Prefs.setForecast(v);
                applied++;
            }
        }
        if (isBool(s, "nowPlaying")) {
            boolean next = s.optBoolean("nowPlaying");
            Prefs.setNowPlaying(next);
            nowPlayingChanged = next != oldNowPlaying;
            applied++;
        }
        if (isBool(s, "photos")) { Prefs.setPhotos(s.optBoolean("photos")); applied++; }
        if (isBool(s, "largeText")) { Prefs.setLargeText(s.optBoolean("largeText")); applied++; }
        if (isBool(s, "reduceTransparency")) { Prefs.setReduceTransparency(s.optBoolean("reduceTransparency")); applied++; }
        if (isBool(s, "highContrastFocus")) { Prefs.setHighContrastFocus(s.optBoolean("highContrastFocus")); applied++; }
        if (isBool(s, "reduceMotion")) { Prefs.setReduceMotion(s.optBoolean("reduceMotion")); applied++; }
        if (s.has("openWith")) {
            String pkg = s.optString("openWith", "").trim();
            if (pkg.isEmpty()) {
                Prefs.setOpenWith("");
                applied++;
            } else if (BackupRules.isValidPackageName(pkg) && !pkg.equals(app.getPackageName())) {
                if (installed.contains(pkg)) {
                    Prefs.setOpenWith(pkg);
                    applied++;
                } else {
                    skippedApps[0]++;
                }
            }
        }
        if (s.has("shelf")) {
            List<String> raw = readStringList(s.optJSONArray("shelf"), BackupRules.MAX_LIST_SIZE);
            if (raw != null) {
                int max = HomeApps.maxShelf(app);
                List<String> filtered = BackupRules.filterInstalled(raw, shelfAllowed, max, skippedApps);
                if (raw.isEmpty() || !filtered.isEmpty()) {
                    Prefs.setShelf(filtered);
                    applied++;
                }
            }
        }
        if (s.has("topButtons")) {
            List<String> raw = readStringList(s.optJSONArray("topButtons"), HomeApps.TOP_EDITABLE.size() + 4);
            if (raw != null) {
                List<String> filtered = BackupRules.filterAllowed(raw, topAllowed, HomeApps.TOP_EDITABLE.size());
                Prefs.setTopButtons(filtered);
                applied++;
            }
        }
        if (s.has("appCategories")) {
            JSONObject cats = s.optJSONObject("appCategories");
            if (cats != null) {
                Map<String, String> next = new LinkedHashMap<>();
                Iterator<String> it = cats.keys();
                int count = 0;
                while (it.hasNext() && count < BackupRules.MAX_APP_CATEGORIES) {
                    String pkg = it.next();
                    String cat = cats.optString(pkg, "").trim();
                    if (BackupRules.isValidPackageName(pkg) && cat.length() <= 64) {
                        next.put(pkg, cat);
                        count++;
                    }
                }
                Prefs.setAppCategories(next);
                applied++;
            }
        }
        if (isBool(s, "airplay")) { Prefs.setAirplayEnabled(s.optBoolean("airplay")); applied++; }
        if (isBool(s, "sleepShown")) { Prefs.setSleepShown(s.optBoolean("sleepShown")); sleepUiChanged = true; applied++; }
        if (s.has("sleepPlace")) {
            int place = s.optInt("sleepPlace", -1);
            if (BackupRules.isValidSleepPlace(place)) {
                Prefs.setSleepPlace(place);
                sleepUiChanged = true;
                applied++;
            }
        }
        if (s.has("searchHistory")) {
            List<String> raw = readStringList(s.optJSONArray("searchHistory"), BackupRules.MAX_SEARCH_HISTORY);
            if (raw != null) {
                Prefs.setSearchHistory(BackupRules.sanitizeSearchHistory(raw));
                applied++;
            }
        }
        if (s.has("remoteKeys")) {
            JSONObject keys = s.optJSONObject("remoteKeys");
            if (keys != null) {
                Map<Integer, String> incoming = new LinkedHashMap<>();
                Iterator<String> it = keys.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    int code = BackupRules.parseKeyCode(k);
                    if (code > 0) incoming.put(code, keys.optString(k, ""));
                    else skippedKeys[0]++;
                }
                Map<Integer, String> filtered = BackupRules.filterRemoteKeys(
                        incoming, supportedKeys, installed, Prefs.ALL_APPS, skippedKeys, skippedApps);
                if (!filtered.isEmpty()) {
                    Prefs.setRemoteKeys(filtered);
                    remoteKeysChanged = true;
                    applied++;
                }
            }
        }
        if (s.has("tmdbKey")) {
            String key = s.optString("tmdbKey", "").trim();
            if (BackupRules.isValidTmdbKey(key)) {
                Prefs.setTmdbKey(key);
                tmdbImported = true;
                applied++;
            }
        }

        if (nowPlayingChanged && !Config.LITE) {
            HomeMode.nowPlayingAccess(app);
        }
        if (remoteKeysChanged && !Config.LITE) {
            HomeMode.ensureRemoteService(app, 3_000);
        }
        if (sleepUiChanged && !Config.LITE) {
            SleepOverlay.update(app);
        }
        try {
            HomeData.get(app).settingsChanged();
        } catch (RuntimeException e) {
            AppLog.w("backup restore: " + e.getMessage());
        }
        return RestoreResult.ok(new BackupRules.RestoreReport(applied, skippedApps[0], skippedKeys[0], tmdbImported));
    }

    static String formatSummary(BackupRules.RestoreReport report) {
        StringBuilder sb = new StringBuilder(Ui.tr("Backup restored."));
        if (report.skippedApps > 0) {
            sb.append(" ").append(Ui.plural(
                    "plural|one:{n} app skipped (not installed).|other:{n} apps skipped (not installed).",
                    report.skippedApps));
        }
        if (report.skippedRemoteKeys > 0) {
            sb.append(" ").append(Ui.plural(
                    "plural|one:{n} remote button skipped (not supported on this TV).|other:{n} remote buttons skipped (not supported on this TV).",
                    report.skippedRemoteKeys));
        }
        if (report.tmdbImported) {
            sb.append(" ").append(Ui.tr("TMDB key included."));
        }
        return sb.toString();
    }

    private static boolean isBool(JSONObject o, String key) {
        if (!o.has(key)) return false;
        Object v = o.opt(key);
        return v instanceof Boolean;
    }

    private static List<String> readStringList(JSONArray arr, int maxSize) {
        if (arr == null) return null;
        List<String> out = new ArrayList<>();
        for (int i = 0; i < arr.length() && i < maxSize; i++) {
            String v = arr.optString(i, "").trim();
            if (!v.isEmpty() && v.length() <= BackupRules.MAX_STRING_LEN) out.add(v);
        }
        return out;
    }

    private static String appVersion(Context app) {
        try {
            return app.getPackageManager().getPackageInfo(app.getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "unknown";
        }
    }
}
