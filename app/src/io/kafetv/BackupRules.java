package io.kafetv;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Pure JVM-testable validation and filtering rules for Kafe TV configuration backups.
 * Contains no Android or org.json dependencies so `tools/check.sh tests` runs it directly.
 */
final class BackupRules {
    private BackupRules() {}

    static final String APP_ID = "kafetv";
    static final int SCHEMA_VERSION = 1;
    static final int MAX_BACKUP_BYTES = 256 * 1024;
    static final int MAX_STRING_LEN = 2048;
    static final int MAX_LIST_SIZE = 200;
    static final int MAX_APP_CATEGORIES = 500;
    static final int MAX_SEARCH_HISTORY = 5;
    static final int MAX_CITY_NAME_LEN = 80;
    static final int MAX_COUNTRY_CODE_LEN = 3;
    static final int MAX_SLEEP_PLACE = 8;
    static final int MAX_TMDB_KEY_LEN = 512;

    private static final Pattern LANG_PATTERN = Pattern.compile("^[a-zA-Z]{2,3}(-[a-zA-Z0-9]{2,4})?$");
    private static final Pattern PKG_PATTERN = Pattern.compile("^[a-zA-Z0-9._#-]{1,150}$");
    private static final Pattern COUNTRY_PATTERN = Pattern.compile("^[a-zA-Z]{2,3}$");
    private static final Pattern DATE_PATTERN = Pattern.compile("^[0-9]{4}-[0-9]{2}-[0-9]{2}$");

    static final class RestoreReport {
        final int appliedSettings;
        final int skippedApps;
        final int skippedRemoteKeys;
        final boolean tmdbImported;

        RestoreReport(int appliedSettings, int skippedApps, int skippedRemoteKeys, boolean tmdbImported) {
            this.appliedSettings = appliedSettings;
            this.skippedApps = skippedApps;
            this.skippedRemoteKeys = skippedRemoteKeys;
            this.tmdbImported = tmdbImported;
        }
    }

    static boolean isSupportedHeader(String appId, int schemaVersion) {
        return APP_ID.equals(appId) && schemaVersion >= 1 && schemaVersion <= SCHEMA_VERSION;
    }

    static boolean isValidTheme(String v) {
        return "auto".equals(v) || "light".equals(v) || "dark".equals(v);
    }

    static boolean isValidTemperature(String v) {
        return "auto".equals(v) || "C".equals(v) || "F".equals(v);
    }

    static boolean isValidForecast(String v) {
        return "hours".equals(v) || "days".equals(v);
    }

    static boolean isValidTopContent(String v) {
        return "picks".equals(v) || "none".equals(v);
    }

    static boolean isValidLanguage(String v) {
        if (v == null) return false;
        String t = v.trim();
        return t.equalsIgnoreCase("auto") || LANG_PATTERN.matcher(t).matches();
    }

    static boolean isValidPackageName(String pkg) {
        return pkg != null && PKG_PATTERN.matcher(pkg).matches();
    }

    static boolean isValidCityName(String name) {
        if (name == null) return false;
        String t = name.trim();
        return !t.isEmpty() && t.length() <= MAX_CITY_NAME_LEN;
    }

    static boolean isValidCountryCode(String cc) {
        if (cc == null) return true;
        String t = cc.trim();
        return t.isEmpty() || COUNTRY_PATTERN.matcher(t).matches();
    }

    static boolean isValidTmdbKey(String key) {
        if (key == null) return false;
        String t = key.trim();
        if (t.isEmpty() || t.length() > MAX_TMDB_KEY_LEN) return false;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c < 0x21 || c > 0x7E) return false;
        }
        return true;
    }

    static boolean isValidCoords(String latStr, String lonStr) {
        if (latStr == null || lonStr == null) return false;
        try {
            double lat = Double.parseDouble(latStr.trim());
            double lon = Double.parseDouble(lonStr.trim());
            return !Double.isNaN(lat) && !Double.isNaN(lon)
                    && !Double.isInfinite(lat) && !Double.isInfinite(lon)
                    && Math.abs(lat) <= 90.0 && Math.abs(lon) <= 180.0;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    static boolean isValidSleepPlace(int place) {
        return place >= 0 && place <= MAX_SLEEP_PLACE;
    }

    static int parseKeyCode(String raw) {
        if (raw == null || raw.isEmpty()) return -1;
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (ch < '0' || ch > '9') return -1;
        }
        try {
            int code = Integer.parseInt(raw);
            return code > 0 ? code : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    static String backupFileName(String isoDate) {
        String safe = isoDate != null && DATE_PATTERN.matcher(isoDate).matches() ? isoDate : "export";
        return "kafetv-backup-" + safe + ".json";
    }

    /**
     * Filters a package list to unique, valid packages present in `installed`.
     * Counts valid packages that were skipped because they are not installed.
     */
    static List<String> filterInstalled(List<String> packages, Set<String> installed, int maxSize, int[] skippedOut) {
        List<String> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        int skipped = 0;
        if (packages != null) {
            for (String raw : packages) {
                if (raw == null) continue;
                String pkg = raw.trim();
                if (!isValidPackageName(pkg) || !seen.add(pkg)) continue;
                if (installed != null && !installed.contains(pkg)) {
                    skipped++;
                    continue;
                }
                if (out.size() < maxSize) out.add(pkg);
            }
        }
        if (skippedOut != null && skippedOut.length > 0) skippedOut[0] += skipped;
        return out;
    }

    /**
     * Filters an ordered list of top button keys against the allowed set.
     */
    static List<String> filterAllowed(List<String> items, Set<String> allowed, int maxSize) {
        List<String> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        if (items != null) {
            for (String raw : items) {
                if (raw == null) continue;
                String item = raw.trim();
                if (item.isEmpty() || !allowed.contains(item) || !seen.add(item)) continue;
                if (out.size() < maxSize) out.add(item);
            }
        }
        return out;
    }

    /**
     * Filters remote button mappings to keys supported by the target TV and apps installed on it
     * (empty string and `allAppsValue` are always allowed).
     */
    static Map<Integer, String> filterRemoteKeys(Map<Integer, String> incoming, Set<Integer> supportedKeys,
                                                 Set<String> installed, String allAppsValue,
                                                 int[] skippedKeysOut, int[] skippedAppsOut) {
        Map<Integer, String> out = new LinkedHashMap<>();
        int skippedKeys = 0;
        int skippedApps = 0;
        if (incoming != null) {
            for (Map.Entry<Integer, String> e : incoming.entrySet()) {
                int code = e.getKey() == null ? -1 : e.getKey();
                if (code <= 0 || !supportedKeys.contains(code)) {
                    skippedKeys++;
                    continue;
                }
                String pkg = e.getValue() == null ? "" : e.getValue().trim();
                if (pkg.isEmpty() || pkg.equals(allAppsValue)) {
                    out.put(code, pkg);
                    continue;
                }
                if (!isValidPackageName(pkg)) continue;
                if (installed != null && !installed.contains(pkg)) {
                    skippedApps++;
                    continue;
                }
                out.put(code, pkg);
            }
        }
        if (skippedKeysOut != null && skippedKeysOut.length > 0) skippedKeysOut[0] += skippedKeys;
        if (skippedAppsOut != null && skippedAppsOut.length > 0) skippedAppsOut[0] += skippedApps;
        return out;
    }

    static List<String> sanitizeSearchHistory(List<String> items) {
        List<String> out = new ArrayList<>();
        if (items == null) return out;
        for (String raw : items) {
            if (raw == null) continue;
            String term = raw.trim();
            if (term.isEmpty() || term.length() > MAX_STRING_LEN) continue;
            boolean dup = false;
            for (String existing : out) {
                if (existing.equalsIgnoreCase(term)) {
                    dup = true;
                    break;
                }
            }
            if (!dup) out.add(term);
            if (out.size() >= MAX_SEARCH_HISTORY) break;
        }
        return out;
    }

    static String formatCoord(String raw) {
        double v = Double.parseDouble(raw.trim());
        return String.format(Locale.US, "%.4f", v);
    }
}
