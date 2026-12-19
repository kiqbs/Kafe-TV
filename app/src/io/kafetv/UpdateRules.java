package io.kafetv;

import java.util.List;
import java.util.Locale;

/**
 * Pure-Java rules for GitHub Releases update checking, semantic version comparison,
 * and APK asset selection. Kept free of Android framework dependencies so JVM tests
 * can exercise it directly.
 */
final class UpdateRules {
    private UpdateRules() {}

    static final String REPO_LATEST_URL = "https://api.github.com/repos/kiqbs/Kafe-TV/releases/latest";
    static final String ASSET_FULL = "KafeTV.apk";
    static final String ASSET_LITE = "KafeTV-Lite.apk";
    static final long CHECK_INTERVAL_MS = 24L * 60L * 60L * 1000L;

    static final class Asset {
        final String name;
        final String url;
        final long size;

        Asset(String name, String url, long size) {
            this.name = name == null ? "" : name;
            this.url = url == null ? "" : url;
            this.size = Math.max(0L, size);
        }
    }

    static String expectedAssetName(boolean lite) {
        return lite ? ASSET_LITE : ASSET_FULL;
    }

    static boolean shouldAutoCheck(long lastCheckMs, long nowMs) {
        return lastCheckMs <= 0L || nowMs - lastCheckMs >= CHECK_INTERVAL_MS;
    }

    static boolean isSafeHttpsUrl(String url) {
        return url != null && url.startsWith("https://") && url.length() > "https://".length();
    }

    /** Strips a leading 'v'/'V' and any pre-release/build suffix (e.g. "v1.0.2-beta" -> "1.0.2"). */
    static String normalizeVersion(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.startsWith("v") || s.startsWith("V")) {
            s = s.substring(1).trim();
        }
        int dash = s.indexOf('-');
        if (dash >= 0) s = s.substring(0, dash);
        int plus = s.indexOf('+');
        if (plus >= 0) s = s.substring(0, plus);
        return s.trim();
    }

    /**
     * Compares two dot-separated numeric version strings (e.g. "v1.0.10" vs "1.0.2").
     * Returns > 0 if a > b, < 0 if a < b, 0 if equal.
     */
    static int compareVersions(String a, String b) {
        int[] pa = parseParts(normalizeVersion(a));
        int[] pb = parseParts(normalizeVersion(b));
        int len = Math.max(pa.length, pb.length);
        for (int i = 0; i < len; i++) {
            int va = i < pa.length ? pa[i] : 0;
            int vb = i < pb.length ? pb[i] : 0;
            if (va != vb) return Integer.compare(va, vb);
        }
        return 0;
    }

    static boolean isNewer(String currentVersion, String latestTag) {
        String normLatest = normalizeVersion(latestTag);
        if (normLatest.isEmpty()) return false;
        return compareVersions(normLatest, currentVersion) > 0;
    }

    static Asset selectAsset(List<Asset> assets, boolean lite) {
        if (assets == null || assets.isEmpty()) return null;
        String wanted = expectedAssetName(lite);
        for (Asset a : assets) {
            if (a != null && wanted.equals(a.name) && isSafeHttpsUrl(a.url)) {
                return a;
            }
        }
        return null;
    }

    static String formatSize(long bytes) {
        if (bytes <= 0L) return "";
        double mb = bytes / (1024.0 * 1024.0);
        return String.format(Locale.US, "%.1f MB", mb);
    }

    private static int[] parseParts(String norm) {
        if (norm.isEmpty()) return new int[0];
        String[] tokens = norm.split("\\.");
        int[] out = new int[tokens.length];
        for (int i = 0; i < tokens.length; i++) {
            String t = tokens[i].trim();
            int val = 0;
            for (int j = 0; j < t.length(); j++) {
                char ch = t.charAt(j);
                if (ch >= '0' && ch <= '9') {
                    val = val * 10 + (ch - '0');
                } else {
                    break;
                }
            }
            out[i] = val;
        }
        return out;
    }
}
