package io.kafetv;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

final class RecsRulesTest {
    private static final class Item {
        final String title;
        final boolean plex;
        boolean ready;
        boolean available;

        Item(String title, boolean plex, boolean ready, boolean available) {
            this.title = title;
            this.plex = plex;
            this.ready = ready;
            this.available = available;
        }
    }

    static void runAll() {
        TestRunner.test("shouldRetryPick stops after MAX_PICK_FAILURES", () -> {
            TestRunner.assertTrue(RecsRules.shouldRetryPick(0), "0 failures should retry");
            TestRunner.assertTrue(RecsRules.shouldRetryPick(1), "1 failure should retry");
            TestRunner.assertFalse(RecsRules.shouldRetryPick(RecsRules.MAX_PICK_FAILURES), "at max should stop");
            TestRunner.assertFalse(RecsRules.shouldRetryPick(RecsRules.MAX_PICK_FAILURES + 3), "above max should stop");
        });

        TestRunner.test("shouldBackoff enforces 10-min backoff even on fresh install with keyStamp=0", () -> {
            long failedAt = 100_000L;
            // Fresh install: keyStamp=0, attemptedStamp=42, same stamp fails -> must back off for 10 min
            TestRunner.assertTrue(RecsRules.shouldBackoff(42L, 0L, 42L, failedAt, failedAt + 15_000L),
                    "fresh install persistent error must back off");
            TestRunner.assertFalse(RecsRules.shouldBackoff(42L, 0L, 42L, failedAt, failedAt + RecsRules.BACKOFF_MS),
                    "backoff expires after 10 min");
            // User changes TMDB key or installs an app -> stamp changes -> immediate retry
            TestRunner.assertFalse(RecsRules.shouldBackoff(99L, 0L, 42L, failedAt, failedAt + 15_000L),
                    "new source stamp must bypass backoff");
            // Network reconnect clears failedAt -> immediate retry
            TestRunner.assertFalse(RecsRules.shouldBackoff(42L, 0L, 42L, 0L, failedAt + 15_000L),
                    "cleared failedAt must not back off");
            // Clock jump backwards -> do not get stuck
            TestRunner.assertFalse(RecsRules.shouldBackoff(42L, 0L, 42L, failedAt, failedAt - 1000L),
                    "negative elapsed time must not back off");
        });

        TestRunner.test("franchise strips subtitles after colon or spaced hyphen", () -> {
            TestRunner.assertEquals("dune", RecsRules.franchise("Dune: Part Two"), "colon");
            TestRunner.assertEquals("mission impossible", RecsRules.franchise("Mission Impossible - Fallout"), "hyphen");
            TestRunner.assertEquals("spider-man", RecsRules.franchise("Spider-Man"), "inline hyphen kept");
            TestRunner.assertEquals("", RecsRules.franchise(null), "null safe");
        });

        TestRunner.test("selectReady does not pull items outside window when interleaved items are unready", () -> {
            List<Item> source = new ArrayList<>();
            for (int i = 0; i < 24; i++) {
                boolean ready = (i != 13 && i != 15);
                source.add(new Item("Title " + i, false, ready, true));
            }
            long hour = 490_002L; // (490002 * 6) % 24 = 12 -> window is [12..17]
            List<Item> before = RecsRules.selectReady(source, hour, 6,
                    it -> it.available, it -> it.ready, it -> it.title, it -> it.plex);
            TestRunner.assertEquals(4, before.size(), "only ready items from fixed window");
            TestRunner.assertEquals("Title 12", before.get(0).title, "slot 0");
            TestRunner.assertEquals("Title 14", before.get(1).title, "slot 1");
            TestRunner.assertEquals("Title 16", before.get(2).title, "slot 2");
            TestRunner.assertEquals("Title 17", before.get(3).title, "slot 3 (never pulls Title 18)");

            // Interleaved items become ready and items outside window become unavailable
            source.get(13).ready = true;
            source.get(15).ready = true;
            source.get(2).available = false;
            source.get(20).available = false;

            List<Item> after = RecsRules.selectReady(source, hour, 6,
                    it -> it.available, it -> it.ready, it -> it.title, it -> it.plex);
            TestRunner.assertEquals(6, after.size(), "full 6-card window once ready");
            for (int i = 0; i < 6; i++) {
                TestRunner.assertEquals("Title " + (12 + i), after.get(i).title, "card " + i);
            }
        });

        TestRunner.test("select deduplicates franchises and caps Plex to one item", () -> {
            List<Item> source = Arrays.asList(
                    new Item("Dune: Part One", true, true, true),
                    new Item("Dune: Part Two", false, true, true),
                    new Item("Local Movie", true, true, true),
                    new Item("Arrival", false, true, true),
                    new Item("Interstellar", false, true, true)
            );
            List<Item> picked = RecsRules.select(source, 0L, 4, it -> it.available, it -> it.title, it -> it.plex);
            TestRunner.assertEquals(3, picked.size(), "deduped franchise and second plex skipped");
            TestRunner.assertEquals("Dune: Part One", picked.get(0).title, "first");
            TestRunner.assertEquals("Arrival", picked.get(1).title, "second");
            TestRunner.assertEquals("Interstellar", picked.get(2).title, "third");
        });

        TestRunner.test("select rotates cleanly across hours and wraps around", () -> {
            List<Item> source = new ArrayList<>();
            for (int i = 0; i < 10; i++) source.add(new Item("Movie " + i, false, true, true));
            List<Item> h0 = RecsRules.select(source, 0L, 4, it -> true, it -> it.title, it -> false);
            List<Item> h1 = RecsRules.select(source, 1L, 4, it -> true, it -> it.title, it -> false);
            List<Item> h2 = RecsRules.select(source, 2L, 4, it -> true, it -> it.title, it -> false);
            TestRunner.assertEquals("Movie 0", h0.get(0).title, "hour 0 start");
            TestRunner.assertEquals("Movie 4", h1.get(0).title, "hour 1 start");
            TestRunner.assertEquals("Movie 8", h2.get(0).title, "hour 2 start");
            TestRunner.assertEquals("Movie 1", h2.get(3).title, "hour 2 wrap");
        });

        TestRunner.test("select handles empty or zero cards", () -> {
            List<Item> empty = new ArrayList<>();
            TestRunner.assertEquals(0, RecsRules.select(empty, 1L, 6, it -> true, it -> it.title, it -> false).size(), "empty");
            TestRunner.assertEquals(0, RecsRules.<Item>select(null, 1L, 6, it -> true, it -> it.title, it -> false).size(), "null");
            List<Item> one = Arrays.asList(new Item("A", false, true, true));
            TestRunner.assertEquals(0, RecsRules.select(one, 1L, 0, it -> true, it -> it.title, it -> false).size(), "zero cards");
        });
    }
}
