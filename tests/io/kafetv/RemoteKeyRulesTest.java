package io.kafetv;

final class RemoteKeyRulesTest {
    static void runAll() {
        TestRunner.test("TCL Android 11 disables key filter; Android 12+ enables it", () -> {
            RemoteKeyRules.Profile tcl11 = RemoteKeyRules.Profile.detect("TCL", "TCL", "BeyondTV", RemoteKeyRules.SDK_R);
            TestRunner.assertTrue(tcl11.tcl, "tcl detected");
            TestRunner.assertTrue(tcl11.supported, "tcl supported");
            TestRunner.assertFalse(tcl11.filterSafe, "TCL Android 11 must have filterSafe=false (#325)");

            RemoteKeyRules.Profile tcl12 = RemoteKeyRules.Profile.detect("TCL", "TCL", "SmartTV", 31);
            TestRunner.assertTrue(tcl12.filterSafe, "TCL Android 12+ must have filterSafe=true");
        });

        TestRunner.test("Xiaomi model detection rules", () -> {
            RemoteKeyRules.Profile mssp3 = RemoteKeyRules.Profile.detect("Xiaomi", "Xiaomi", "MiTV-MSSP3", 28);
            TestRunner.assertTrue(mssp3.xiaomi, "MiTV-MSSP3 is Xiaomi TV");
            TestRunner.assertFalse(mssp3.xiaomiPatchwallOnly, "MiTV-MSSP3 is full Xiaomi");
            TestRunner.assertTrue(mssp3.supported, "MiTV-MSSP3 supported");

            RemoteKeyRules.Profile axso2 = RemoteKeyRules.Profile.detect("Xiaomi", "Xiaomi", "MiTV-AXSO2", 30);
            TestRunner.assertTrue(axso2.xiaomi, "MiTV-AXSO2 is Xiaomi");
            TestRunner.assertTrue(axso2.xiaomiPatchwallOnly, "MiTV-AXSO2 is patchwall-only");

            RemoteKeyRules.Profile mibox = RemoteKeyRules.Profile.detect("Xiaomi", "Xiaomi", "MIBOX3", 28);
            TestRunner.assertFalse(mibox.xiaomi, "Mi Box must not be treated as Xiaomi TV");
            TestRunner.assertFalse(mibox.supported, "Mi Box not supported");

            RemoteKeyRules.Profile formovie = RemoteKeyRules.Profile.detect("Xiaomi", "Formovie", "MiTV-L1", 34);
            TestRunner.assertTrue(formovie.formovie, "Formovie detected");
            TestRunner.assertTrue(formovie.stemNetflix, "Formovie uses STEM_NETFLIX");
            TestRunner.assertFalse(formovie.xiaomi, "Formovie excludes Xiaomi TV rules");
        });

        TestRunner.test("other supported and unsupported brands", () -> {
            RemoteKeyRules.Profile vestel = RemoteKeyRules.Profile.detect("Vestel", "F&U", "TV", 34);
            TestRunner.assertTrue(vestel.vestel && vestel.stemNetflix && vestel.supported, "Vestel via manufacturer");

            RemoteKeyRules.Profile ktc = RemoteKeyRules.Profile.detect("KTC", "NextStar", "TV", 34);
            TestRunner.assertTrue(ktc.ktc && ktc.supported, "KTC detected");

            RemoteKeyRules.Profile sony = RemoteKeyRules.Profile.detect("Sony", "Sony", "BRAVIA", 31);
            TestRunner.assertTrue(sony.sony && sony.supported, "Sony detected");

            RemoteKeyRules.Profile hisense = RemoteKeyRules.Profile.detect("Hisense", "Hisense", "Q6N", 31);
            TestRunner.assertTrue(hisense.hisense && hisense.supported, "Hisense detected");

            RemoteKeyRules.Profile sdmc = RemoteKeyRules.Profile.detect("SDMC", "Dcolor", "GD1", 34);
            TestRunner.assertTrue(sdmc.dcolor && sdmc.supported, "Dcolor/SDMC detected");

            RemoteKeyRules.Profile unknown = RemoteKeyRules.Profile.detect("Acme", "Acme", "Box", 33);
            TestRunner.assertFalse(unknown.supported, "unknown brand unsupported");
        });

        TestRunner.test("normalizeKeyCode maps TCL YouTube and Sony scan codes", () -> {
            RemoteKeyRules.Profile tcl = RemoteKeyRules.Profile.detect("TCL", "TCL", "TV", 31);
            TestRunner.assertEquals(
                    RemoteKeyRules.KEY_YOUTUBE,
                    RemoteKeyRules.normalizeKeyCode(tcl, RemoteKeyRules.KEY_YOUTUBE_TCL, 0),
                    "TCL 4065 maps to KEY_YOUTUBE"
            );
            TestRunner.assertEquals(4062, RemoteKeyRules.normalizeKeyCode(tcl, 4062, 0), "TCL Netflix unchanged");

            RemoteKeyRules.Profile sony = RemoteKeyRules.Profile.detect("Sony", "Sony", "BRAVIA", 31);
            TestRunner.assertEquals(
                    RemoteKeyRules.SONY_KEY + 496,
                    RemoteKeyRules.normalizeKeyCode(sony, RemoteKeyRules.KEYCODE_BUTTON_9, 496),
                    "Sony BUTTON_9 uses scan code"
            );
            TestRunner.assertEquals(
                    RemoteKeyRules.SONY_KEY + 583,
                    RemoteKeyRules.normalizeKeyCode(sony, RemoteKeyRules.KEYCODE_BUTTON_4, 583),
                    "Sony BUTTON_4 uses scan code"
            );
            TestRunner.assertEquals(
                    RemoteKeyRules.SONY_KEY + 587,
                    RemoteKeyRules.normalizeKeyCode(sony, RemoteKeyRules.KEYCODE_BUTTON_8, 587),
                    "Sony BUTTON_8 uses scan code"
            );
            TestRunner.assertEquals(190, RemoteKeyRules.normalizeKeyCode(sony, 190, 485), "other Sony keys unchanged");
        });

        TestRunner.test("isGamepadOrJoystick ignores controllers only", () -> {
            TestRunner.assertTrue(RemoteKeyRules.isGamepadOrJoystick(RemoteKeyRules.SOURCE_GAMEPAD), "gamepad ignored");
            TestRunner.assertTrue(RemoteKeyRules.isGamepadOrJoystick(RemoteKeyRules.SOURCE_JOYSTICK), "joystick ignored");
            TestRunner.assertFalse(RemoteKeyRules.isGamepadOrJoystick(0x00000101), "keyboard allowed");
            TestRunner.assertFalse(RemoteKeyRules.isGamepadOrJoystick(0), "zero source allowed");
        });

        TestRunner.test("isBurst debounces Xiaomi only within BURST_MS", () -> {
            RemoteKeyRules.Profile xiaomi = RemoteKeyRules.Profile.detect("Xiaomi", "Xiaomi", "MiTV-MOOR0", 30);
            RemoteKeyRules.Profile tcl = RemoteKeyRules.Profile.detect("TCL", "TCL", "TV", 31);

            TestRunner.assertTrue(RemoteKeyRules.isBurst(xiaomi, 190, 190, 1500, 1000), "same key < 1000ms is burst");
            TestRunner.assertFalse(RemoteKeyRules.isBurst(xiaomi, 190, 190, 2000, 1000), "same key == 1000ms is not burst");
            TestRunner.assertFalse(RemoteKeyRules.isBurst(xiaomi, 191, 190, 1100, 1000), "different key is not burst");
            TestRunner.assertFalse(RemoteKeyRules.isBurst(tcl, 190, 190, 1100, 1000), "non-Xiaomi never debounced");
        });
    }
}
