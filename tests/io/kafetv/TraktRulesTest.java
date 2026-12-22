package io.kafetv;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Pure JVM unit tests for TraktRules (credential validation, series completion,
 * token refresh margin, sync cadence, watched filtering, and TMDB pagination).
 */
final class TraktRulesTest {
    private TraktRulesTest() {}

    static void runAll() {
        TestRunner.test("cleanCredential trims whitespace and validates format", () -> {
            String valid = "a1b2c3d4e5f6g7h8i9j0";
            TestRunner.assertEquals(valid, TraktRules.cleanCredential("  a1b2c3d4 e5f6g7h8\ni9j0  "),
                    "whitespace should be stripped from valid credential");
            TestRunner.assertEquals("", TraktRules.cleanCredential("short"), "too short credential must be rejected");
            TestRunner.assertEquals("", TraktRules.cleanCredential("invalid!@#$%^&*()_+-="),
                    "invalid characters must be rejected");
            TestRunner.assertEquals("", TraktRules.cleanCredential(null), "null must return empty");
        });

        TestRunner.test("isShowCompleted distinguishes completed from in-progress series", () -> {
            TestRunner.assertTrue(TraktRules.isShowCompleted(62, 62), "all aired episodes watched -> completed");
            TestRunner.assertTrue(TraktRules.isShowCompleted(65, 62), "watched >= aired -> completed");
            TestRunner.assertFalse(TraktRules.isShowCompleted(61, 62), "missing 1 aired episode -> in progress");
            TestRunner.assertFalse(TraktRules.isShowCompleted(0, 10), "no episodes watched -> not completed");
            TestRunner.assertFalse(TraktRules.isShowCompleted(0, 0), "0 aired episodes -> not completed");
            TestRunner.assertFalse(TraktRules.isShowCompleted(5, 0), "unknown/0 aired episodes -> not completed");
        });

        TestRunner.test("isTokenExpiring triggers before expiry margin", () -> {
            long now = 1_700_000_000_000L;
            TestRunner.assertTrue(TraktRules.isTokenExpiring(0L, now), "missing expiry must refresh");
            TestRunner.assertTrue(TraktRules.isTokenExpiring(now - 1000L, now), "already expired must refresh");
            TestRunner.assertTrue(TraktRules.isTokenExpiring(now + 4 * 60_000L, now),
                    "within 5 min margin must refresh");
            TestRunner.assertFalse(TraktRules.isTokenExpiring(now + 10 * 60_000L, now),
                    "outside margin should not refresh");
        });

        TestRunner.test("shouldSync respects 6h cadence and 10min failure backoff", () -> {
            long now = 1_700_000_000_000L;
            TestRunner.assertTrue(TraktRules.shouldSync(0L, 0L, now), "never synced should sync");
            TestRunner.assertFalse(TraktRules.shouldSync(now - 3600_000L, 0L, now),
                    "synced 1h ago should not sync");
            TestRunner.assertTrue(TraktRules.shouldSync(now - TraktRules.SYNC_EVERY_MS, 0L, now),
                    "synced 6h ago should sync");
            TestRunner.assertTrue(TraktRules.shouldSync(now + 60_000L, 0L, now),
                    "clock moved backwards should sync");
            TestRunner.assertFalse(TraktRules.shouldSync(0L, now - 5 * 60_000L, now),
                    "recent failure must back off");
            TestRunner.assertTrue(TraktRules.shouldSync(0L, now - TraktRules.FAIL_BACKOFF_MS, now),
                    "failure older than backoff should retry");
        });

        TestRunner.test("shouldFetchMovies and shouldFetchShows detect timestamp changes", () -> {
            TestRunner.assertTrue(TraktRules.shouldFetchMovies("2026-01-01T10:00:00Z", "", false),
                    "first fetch when remote timestamp present");
            TestRunner.assertFalse(TraktRules.shouldFetchMovies("2026-01-01T10:00:00Z", "2026-01-01T10:00:00Z", false),
                    "unchanged timestamp should skip");
            TestRunner.assertTrue(TraktRules.shouldFetchMovies("2026-01-02T10:00:00Z", "2026-01-01T10:00:00Z", false),
                    "newer timestamp should fetch");
            TestRunner.assertFalse(TraktRules.shouldFetchMovies("", "", false),
                    "empty remote timestamp without force should skip");
            TestRunner.assertTrue(TraktRules.shouldFetchMovies("", "", true),
                    "force sync must always fetch");
            TestRunner.assertTrue(TraktRules.shouldFetchShows("2026-01-02T10:00:00Z", "2026-01-01T10:00:00Z", false),
                    "newer episode timestamp should fetch shows");
            TestRunner.assertFalse(TraktRules.shouldFetchShows("2026-01-01T10:00:00Z", "2026-01-01T10:00:00Z", false),
                    "unchanged episode timestamp should skip shows");
        });

        TestRunner.test("isWatched checks kind-specific TMDB ID sets safely", () -> {
            Set<Integer> movies = new HashSet<>(Arrays.asList(550, 603));
            Set<Integer> shows = new HashSet<>(Collections.singletonList(1396));
            TestRunner.assertTrue(TraktRules.isWatched("movie", 550, movies, shows), "watched movie must match");
            TestRunner.assertFalse(TraktRules.isWatched("movie", 1396, movies, shows), "show ID must not match movie");
            TestRunner.assertTrue(TraktRules.isWatched("tv", 1396, movies, shows), "completed show must match");
            TestRunner.assertFalse(TraktRules.isWatched("tv", 550, movies, shows), "movie ID must not match tv");
            TestRunner.assertFalse(TraktRules.isWatched("movie", -1, movies, shows), "Plex negative ID must not match");
            TestRunner.assertFalse(TraktRules.isWatched("movie", 550, null, null), "null sets must not throw");
            TestRunner.assertFalse(TraktRules.isWatched(null, 550, movies, shows), "null kind must return false");
        });

        TestRunner.test("nextPollIntervalMs handles normal and 429 slowdown", () -> {
            TestRunner.assertEquals(5000L, TraktRules.nextPollIntervalMs(5, 400), "normal poll interval");
            TestRunner.assertEquals(7000L, TraktRules.nextPollIntervalMs(5, 429), "429 adds 2 seconds");
            TestRunner.assertEquals(30000L, TraktRules.nextPollIntervalMs(29, 429), "429 caps at 30 seconds");
            TestRunner.assertEquals(2000L, TraktRules.nextPollIntervalMs(0, 200), "minimum poll interval is 2s");
        });

        TestRunner.test("needsMorePages stops when target filled or maxPages reached", () -> {
            TestRunner.assertTrue(TraktRules.needsMorePages(8, 16, 1, 5), "fewer than target and pages left");
            TestRunner.assertFalse(TraktRules.needsMorePages(16, 16, 1, 5), "target reached should stop");
            TestRunner.assertFalse(TraktRules.needsMorePages(8, 16, 5, 5), "maxPages reached should stop");
            TestRunner.assertFalse(TraktRules.needsMorePages(0, 16, 1, 1), "single page limit should stop");
        });
    }
}
