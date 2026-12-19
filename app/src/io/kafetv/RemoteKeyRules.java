package io.kafetv;

/**
 * Pure Java rules for remote control app buttons, free of android.* imports so they can be unit-tested on the JVM.
 */
final class RemoteKeyRules {
    private RemoteKeyRules() {}

    /** Android API constants mirrored here so rules compile without android.jar. */
    static final int SDK_R = 30;
    static final int SOURCE_GAMEPAD = 0x00000401;
    static final int SOURCE_JOYSTICK = 0x01000010;
    static final int KEYCODE_BUTTON_4 = 191;
    static final int KEYCODE_BUTTON_8 = 195;
    static final int KEYCODE_BUTTON_9 = 196;

    /** Some TCL remotes (BT_RC833) send TCL's own YouTube key instead of BUTTON_3: the same button. */
    static final int KEY_YOUTUBE_TCL = 4065;
    static final int KEY_YOUTUBE = 190;
    static final int SONY_KEY = 100_000;

    /** Xiaomi's remote sends one press as a burst of separate presses: a press this soon after the last one is the same. */
    static final long BURST_MS = 1000;

    static final class Profile {
        final boolean tcl;
        final boolean vestel;
        final boolean ktc;
        final boolean sony;
        final boolean formovie;
        final boolean hisense;
        final boolean dcolor;
        final boolean xiaomiPatchwallOnly;
        final boolean xiaomi;
        final boolean stemNetflix;
        final boolean filterSafe;
        final boolean supported;

        private Profile(boolean tcl, boolean vestel, boolean ktc, boolean sony, boolean formovie,
                        boolean hisense, boolean dcolor, boolean xiaomiPatchwallOnly, boolean xiaomi,
                        boolean stemNetflix, boolean filterSafe) {
            this.tcl = tcl;
            this.vestel = vestel;
            this.ktc = ktc;
            this.sony = sony;
            this.formovie = formovie;
            this.hisense = hisense;
            this.dcolor = dcolor;
            this.xiaomiPatchwallOnly = xiaomiPatchwallOnly;
            this.xiaomi = xiaomi;
            this.stemNetflix = stemNetflix;
            this.filterSafe = filterSafe;
            this.supported = tcl || stemNetflix || ktc || sony || xiaomi || hisense || dcolor;
        }

        static Profile detect(String manufacturer, String brand, String model, int sdkInt) {
            String safeModel = model == null ? "" : model;
            boolean tcl = is("TCL", manufacturer, brand);
            boolean vestel = is("Vestel", manufacturer, brand);
            boolean ktc = is("KTC", manufacturer, brand);
            boolean sony = is("Sony", manufacturer, brand);
            boolean formovie = is("Formovie", manufacturer, brand);
            boolean hisense = is("Hisense", manufacturer, brand);
            boolean dcolor = is("Dcolor", manufacturer, brand) || is("SDMC", manufacturer, brand);
            boolean isXiaomi = is("Xiaomi", manufacturer, brand);
            boolean xiaomiPatchwallOnly = isXiaomi && safeModel.equals("MiTV-AXSO2");
            boolean xiaomi = isXiaomi && !formovie && (safeModel.startsWith("MiTV-M") || xiaomiPatchwallOnly);
            boolean stemNetflix = vestel || formovie;
            // With a key filter on, TCL's Android 11 changes the volume twice for one press (#325).
            boolean filterSafe = !(tcl && sdkInt == SDK_R);
            return new Profile(tcl, vestel, ktc, sony, formovie, hisense, dcolor,
                    xiaomiPatchwallOnly, xiaomi, stemNetflix, filterSafe);
        }
    }

    static boolean is(String maker, String manufacturer, String brand) {
        return maker.equalsIgnoreCase(manufacturer) || maker.equalsIgnoreCase(brand);
    }

    static boolean isGamepadOrJoystick(int source) {
        return (source & SOURCE_GAMEPAD) == SOURCE_GAMEPAD
                || (source & SOURCE_JOYSTICK) == SOURCE_JOYSTICK;
    }

    static int normalizeKeyCode(Profile profile, int keyCode, int scanCode) {
        int code = keyCode == KEY_YOUTUBE_TCL ? KEY_YOUTUBE : keyCode;
        // Sony sends BUTTON_9 for five app buttons (BUTTON_4 for Netflix, BUTTON_8 for Google Play): only the scan code
        // tells them apart.
        if (profile.sony && (code == KEYCODE_BUTTON_4 || code == KEYCODE_BUTTON_8 || code == KEYCODE_BUTTON_9)) {
            code = SONY_KEY + scanCode;
        }
        return code;
    }

    static boolean isBurst(Profile profile, int keyCode, int lastKey, long eventTime, long lastDown) {
        return profile.xiaomi && keyCode == lastKey && eventTime - lastDown < BURST_MS;
    }
}
