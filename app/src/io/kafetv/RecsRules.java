package io.kafetv;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Pure JVM-testable selection and retry helpers for TMDB home picks.
 */
final class RecsRules {
    static final int MAX_PICK_FAILURES = 2;
    static final long BACKOFF_MS = 10 * 60_000L;

    private RecsRules() {}

    static boolean shouldRetryPick(int failures) {
        return failures < MAX_PICK_FAILURES;
    }

    /**
     * Returns true when a recent fetch failure for the current source stamp should suppress
     * retries for {@link #BACKOFF_MS}. Changing the TMDB key or installed apps changes {@code stamp}
     * and bypasses backoff immediately, while keeping {@code keyStamp} unchanged until a fetch succeeds.
     */
    static boolean shouldBackoff(long stamp, long keyStamp, long attemptedStamp, long failedAt, long now) {
        if (failedAt == 0) return false;
        if (stamp != keyStamp && stamp != attemptedStamp) return false;
        long sinceFail = now - failedAt;
        return sinceFail >= 0 && sinceFail < BACKOFF_MS;
    }

    static String franchise(String title) {
        String t = title == null ? "" : title.toLowerCase(Locale.ROOT);
        int cut = t.indexOf(':');
        if (cut < 0) cut = t.indexOf(" - ");
        return (cut > 0 ? t.substring(0, cut) : t).trim();
    }

    /**
     * Selects up to {@code cards} picks from {@code source} using a rotation start derived from
     * {@code source.size()} and a readiness-independent {@code candidate} predicate. Because the
     * window does not depend on which items have already finished downloading, background loading
     * never shifts or swaps the cards on screen.
     */
    static <T> List<T> select(List<T> source, long hour, int cards,
                              Predicate<T> candidate,
                              Function<T, String> titleOf,
                              Predicate<T> isPlex) {
        List<T> out = new ArrayList<>();
        if (source == null || source.isEmpty() || cards <= 0) return out;
        int size = source.size();
        int start = (int) Math.floorMod(hour * (long) cards, (long) size);
        Set<String> seen = new HashSet<>();
        boolean plex = false;
        for (int i = 0; i < size && out.size() < cards; i++) {
            T item = source.get((start + i) % size);
            if (!candidate.test(item)) continue;
            boolean itemPlex = isPlex.test(item);
            if (itemPlex && plex) continue;
            if (seen.add(franchise(titleOf.apply(item)))) {
                out.add(item);
                plex |= itemPlex;
            }
        }
        return out;
    }

    /**
     * Selects the stable window of {@code cards} candidates and then filters to items matching
     * {@code ready} without pulling in extra items from outside the window.
     */
    static <T> List<T> selectReady(List<T> source, long hour, int cards,
                                   Predicate<T> candidate,
                                   Predicate<T> ready,
                                   Function<T, String> titleOf,
                                   Predicate<T> isPlex) {
        List<T> window = select(source, hour, cards, candidate, titleOf, isPlex);
        List<T> out = new ArrayList<>(window.size());
        for (T item : window) {
            if (ready.test(item)) out.add(item);
        }
        return out;
    }
}
