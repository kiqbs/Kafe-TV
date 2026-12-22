package io.kafetv;

import java.util.Set;

/**
 * Pure JVM-testable rules for Trakt.tv authentication, watched-history sync cadence,
 * series completion detection, and TMDB pagination when filtering watched titles.
 */
final class TraktRules {
    static final long SYNC_EVERY_MS = 6 * 3600_000L;
    static final long FAIL_BACKOFF_MS = 10 * 60_000L;
    static final long TOKEN_REFRESH_MARGIN_MS = 5 * 60_000L;
    static final int MAX_TMDB_PAGES = 5;

    private TraktRules() {}

    /** Cleans and validates a Trakt Client ID or Client Secret pasted by the user. */
    static String cleanCredential(String raw) {
        if (raw == null) return "";
        String cleaned = raw.replaceAll("\\s+", "");
        return cleaned.matches("[A-Za-z0-9._-]{16,256}") ? cleaned : "";
    }

    /**
     * A series is considered completed (and hidden from recommendations) when it has at least
     * one aired regular episode and the user has watched at least all aired regular episodes
     * (excluding Season 0 / Specials). If new episodes air later, airedEpisodes increases and
     * the show becomes eligible for recommendations again.
     */
    static boolean isShowCompleted(int watchedRegularEpisodes, int airedEpisodes) {
        return airedEpisodes > 0 && watchedRegularEpisodes >= airedEpisodes;
    }

    /** Returns true when the OAuth access token is expired or within the refresh margin. */
    static boolean isTokenExpiring(long expiresAtMs, long nowMs) {
        return expiresAtMs <= 0L || nowMs >= expiresAtMs - TOKEN_REFRESH_MARGIN_MS;
    }

    /** Returns true when a background sync should run (stale or never synced, and not in failure backoff). */
    static boolean shouldSync(long lastSyncAt, long failedAt, long nowMs) {
        if (failedAt != 0L) {
            long sinceFail = nowMs - failedAt;
            if (sinceFail >= 0L && sinceFail < FAIL_BACKOFF_MS) return false;
        }
        return lastSyncAt == 0L || nowMs < lastSyncAt || (nowMs - lastSyncAt) >= SYNC_EVERY_MS;
    }

    /** Returns true when movies watched history must be downloaded from Trakt. */
    static boolean shouldFetchMovies(String remoteWatchedAt, String cachedWatchedAt, boolean force) {
        if (force) return true;
        if (remoteWatchedAt == null || remoteWatchedAt.isEmpty()) return false;
        return !remoteWatchedAt.equals(cachedWatchedAt == null ? "" : cachedWatchedAt);
    }

    /** Returns true when shows watched history must be downloaded from Trakt. */
    static boolean shouldFetchShows(String remoteWatchedAt, String cachedWatchedAt, boolean force) {
        if (force) return true;
        if (remoteWatchedAt == null || remoteWatchedAt.isEmpty()) return false;
        return !remoteWatchedAt.equals(cachedWatchedAt == null ? "" : cachedWatchedAt);
    }

    /** Returns true if the given TMDB item is already watched/completed according to local Trakt cache. */
    static boolean isWatched(String kind, int tmdbId, Set<Integer> watchedMovies, Set<Integer> watchedShows) {
        if (tmdbId <= 0 || kind == null) return false;
        if ("movie".equals(kind)) return watchedMovies != null && watchedMovies.contains(tmdbId);
        if ("tv".equals(kind)) return watchedShows != null && watchedShows.contains(tmdbId);
        return false;
    }

    /** Computes the next device-token poll interval in milliseconds, backing off on HTTP 429. */
    static long nextPollIntervalMs(int currentIntervalSec, int httpStatus) {
        int sec = Math.max(2, currentIntervalSec);
        if (httpStatus == 429) sec = Math.min(30, sec + 2);
        return sec * 1000L;
    }

    /**
     * Returns true when TMDB list fetching should request another page because filtering watched
     * titles left fewer than {@code targetCount} candidates and we haven't hit {@code maxPages}.
     */
    static boolean needsMorePages(int collectedCount, int targetCount, int currentPage, int maxPages) {
        int limit = Math.max(1, maxPages);
        return collectedCount < targetCount && currentPage < limit;
    }
}
