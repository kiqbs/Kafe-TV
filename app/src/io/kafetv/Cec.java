package io.kafetv;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * HDMI-CEC helpers for Amlogic TVs whose /dev/cec is writable by the ADB shell (cec_wake and cec_unmute, HomeMode):
 * raw frame printf escapes and parsing of `dumpsys hdmi_control`. Plain Java so JVM unit tests run it directly.
 */
final class Cec {
    private Cec() {}

    /** cec_wake as a CEC physical address (1.1.0.0 -> 0x1100), or -1 when empty or not four hex digits with dots. */
    static int address(String config) {
        String[] parts = config == null ? new String[0] : config.trim().split("\\.", -1);
        if (parts.length != 4) return -1;
        int address = 0;
        for (String p : parts) {
            if (!p.matches("[0-9a-fA-F]")) return -1;
            address = (address << 4) | Integer.parseInt(p, 16);
        }
        return address == 0 ? -1 : address;   // 0.0.0.0 is the TV itself
    }

    /** The TV's broadcast <Set Stream Path> to that address, as printf escapes ("\x0f\x86\x11\x00"); null for invalid. */
    static String streamPath(int address) {
        if (address <= 0 || address > 0xFFFF) return null;
        return String.format(Locale.ROOT, "\\x0f\\x86\\x%02x\\x%02x", address >> 8, address & 0xFF);
    }

    /** The address formatted as `dumpsys hdmi_control` writes it ("0x1100"). */
    static String hex(int address) {
        return String.format(Locale.ROOT, "0x%04x", address);
    }

    private static final Pattern AUDIO_STATUS =
            Pattern.compile("<Report Audio Status> src: 5, dst: 0, params: ([0-9A-Fa-f]{2})");
    private static final Pattern TV_MUTE =
            Pattern.compile("time=(\\S+ \\S+) message=<User Control Pressed> src: 0, dst: 5, params: 43");
    private static final Pattern DISPLAY_NAME =
            Pattern.compile("display_name: (.+?) power_status");
    private static final Pattern STANDBY =
            Pattern.compile("power_status:\\s*1\\b");

    /** The audio system's last <Report Audio Status> to the TV in the CEC history (high bit is mute), or -1. */
    static int audioStatus(String history) {
        if (history == null || history.isEmpty()) return -1;
        int status = -1;
        for (String line : history.split("\n")) {
            Matcher m = AUDIO_STATUS.matcher(line);
            if (m.find()) status = Integer.parseInt(m.group(1), 16);
        }
        return status;
    }

    /** Timestamp of when the TV last pressed Mute on the audio system ("2026-11-20 02:16:23"), or "". */
    static String lastTvMute(String history) {
        if (history == null || history.isEmpty()) return "";
        String last = "";
        for (String line : history.split("\n")) {
            Matcher m = TV_MUTE.matcher(line);
            if (m.find()) last = m.group(1);
        }
        return last;
    }

    /**
     * Whether the device's line in the TV's CEC list shows it present and not in standby. Asleep, a box behind a
     * soundbar isn't listed at all; awake, it appears with power_status -1 (unknown) until polled as 0. 1 is standby.
     */
    static boolean awake(String device) {
        return device != null && device.contains("physical_address") && !STANDBY.matcher(device).find();
    }

    /** The display name the device reported over CEC ("Xiaomi TV Box"), or "" when absent. */
    static String name(String device) {
        if (device == null || device.isEmpty()) return "";
        Matcher m = DISPLAY_NAME.matcher(device);
        return m.find() ? m.group(1).trim() : "";
    }
}
