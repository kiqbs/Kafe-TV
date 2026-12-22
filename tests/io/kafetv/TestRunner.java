package io.kafetv;

import java.util.Objects;

/**
 * Minimal pure-Java JVM test runner (no Gradle, no JUnit, Java 8 compatible).
 */
final class TestRunner {
    private static int passed;
    private static int failed;

    @FunctionalInterface
    interface TestBody {
        void run() throws Throwable;
    }

    static void test(String name, TestBody body) {
        try {
            body.run();
            passed++;
            System.out.println("  PASS  " + name);
        } catch (Throwable t) {
            failed++;
            System.out.println("  FAIL  " + name + " -> " + t.getMessage());
            for (StackTraceElement el : t.getStackTrace()) {
                if (el.getClassName().startsWith("io.kafetv.") && !el.getClassName().equals(TestRunner.class.getName())) {
                    System.out.println("        at " + el);
                    break;
                }
            }
        }
    }

    static void assertTrue(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    static void assertFalse(boolean condition, String message) {
        if (condition) throw new AssertionError(message);
    }

    static void assertEquals(Object expected, Object actual, String message) {
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError(message + " (expected=" + expected + ", actual=" + actual + ")");
        }
    }

    static void assertNull(Object value, String message) {
        if (value != null) throw new AssertionError(message + " (expected=null, actual=" + value + ")");
    }

    static void assertNotNull(Object value, String message) {
        if (value == null) throw new AssertionError(message + " (expected non-null)");
    }

    static void assertContains(String haystack, String needle, String message) {
        if (haystack == null || !haystack.contains(needle)) {
            throw new AssertionError(message + " (missing \"" + needle + "\")");
        }
    }

    private static void runSuite(String name, TestBody suite) {
        System.out.println(name);
        try {
            suite.run();
        } catch (Throwable t) {
            failed++;
            System.out.println("  FAIL  <suite setup> -> " + t.getMessage());
        }
    }

    public static void main(String[] args) {
        runSuite("ManifestTest", ManifestTest::runAll);
        runSuite("HomeModeRulesTest", HomeModeRulesTest::runAll);
        runSuite("RemoteKeyRulesTest", RemoteKeyRulesTest::runAll);
        runSuite("HomeAppsRulesTest", HomeAppsRulesTest::runAll);
        runSuite("HomeFocusRulesTest", HomeFocusRulesTest::runAll);
        runSuite("UpdateRulesTest", UpdateRulesTest::runAll);
        runSuite("QuickSettingsPaletteTest", QuickSettingsPaletteTest::runAll);
        runSuite("BluetoothAudioRulesTest", BluetoothAudioRulesTest::runAll);
        runSuite("BackupRulesTest", BackupRulesTest::runAll);
        runSuite("CecTest", CecTest::runAll);
        runSuite("RecsRulesTest", RecsRulesTest::runAll);
        runSuite("TraktRulesTest", TraktRulesTest::runAll);

        System.out.println();
        System.out.println("Results: " + passed + " passed, " + failed + " failed.");
        if (failed > 0) System.exit(1);
    }
}
