package io.kafetv;

import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Pure-Java classification, sorting, and formatting rules for Bluetooth & Audio devices.
 * Kept free of android.* imports so JVM unit tests in tools/check.sh can run it directly.
 */
final class BluetoothAudioRules {
    private BluetoothAudioRules() {}

    static final int KIND_AUDIO = 0;
    static final int KIND_REMOTE = 1;
    static final int KIND_GAMEPAD = 2;
    static final int KIND_OTHER = 3;

    // Standard Bluetooth Assigned Numbers (Class of Device)
    static final int MAJOR_AUDIO_VIDEO = 0x0400;
    static final int MAJOR_PERIPHERAL = 0x0500;
    static final int PERIPHERAL_JOYSTICK = 0x0504;
    static final int PERIPHERAL_GAMEPAD = 0x0508;
    static final int PERIPHERAL_REMOTE = 0x050C;
    static final int PERIPHERAL_KEYBOARD = 0x0540;
    static final int PERIPHERAL_POINTING = 0x0580;
    static final int PERIPHERAL_COMBO = 0x05C0;

    // Standard Bluetooth audio service UUID short prefixes (16-bit assigned numbers)
    static final String UUID_A2DP_SINK = "0000110b";
    static final String UUID_HEADSET = "00001108";
    static final String UUID_HANDSFREE = "0000111e";
    static final String UUID_LE_AUDIO = "0000184e";
    static final String UUID_LE_AUDIO_PACS = "00001850";
    static final String UUID_LE_AUDIO_CSIS = "00001846";
    static final String UUID_HEARING_AID = "0000fdf0";

    /** Immutable snapshot of a paired or active Bluetooth device. */
    static final class Device {
        final String name;
        final String address;
        final int kind;
        final int battery;          // 0..100 or -1 if unknown
        final boolean connected;
        final boolean activeAudio;
        final boolean leAudio;

        Device(String name, String address, int kind, int battery,
               boolean connected, boolean activeAudio, boolean leAudio) {
            this.name = displayName(name, address);
            this.address = address == null ? "" : address;
            this.kind = kind;
            this.battery = validBattery(battery);
            this.connected = connected || activeAudio;
            this.activeAudio = activeAudio;
            this.leAudio = leAudio;
        }

        boolean isAudio() {
            return kind == KIND_AUDIO;
        }
    }

    static boolean isAudioUuid(String uuid) {
        if (uuid == null) return false;
        String low = uuid.toLowerCase(Locale.ROOT);
        return low.startsWith(UUID_A2DP_SINK)
                || low.startsWith(UUID_HEADSET)
                || low.startsWith(UUID_HANDSFREE)
                || low.startsWith(UUID_LE_AUDIO)
                || low.startsWith(UUID_LE_AUDIO_PACS)
                || low.startsWith(UUID_LE_AUDIO_CSIS)
                || low.startsWith(UUID_HEARING_AID);
    }

    static boolean isLeAudioUuid(String uuid) {
        if (uuid == null) return false;
        String low = uuid.toLowerCase(Locale.ROOT);
        return low.startsWith(UUID_LE_AUDIO)
                || low.startsWith(UUID_LE_AUDIO_PACS)
                || low.startsWith(UUID_LE_AUDIO_CSIS);
    }

    /** Classifies a Bluetooth device into Audio, Gamepad, Remote, or Other. */
    static int classify(int majorClass, int deviceClass, boolean hasAudioUuid, boolean isActiveAudio, String name) {
        if (isActiveAudio || hasAudioUuid || majorClass == MAJOR_AUDIO_VIDEO) return KIND_AUDIO;
        if (majorClass == MAJOR_PERIPHERAL) {
            int minor = deviceClass & 0x05FC;
            if (minor == PERIPHERAL_GAMEPAD || minor == PERIPHERAL_JOYSTICK) return KIND_GAMEPAD;
            if (minor == PERIPHERAL_REMOTE || minor == PERIPHERAL_KEYBOARD
                    || minor == PERIPHERAL_POINTING || minor == PERIPHERAL_COMBO) {
                return KIND_REMOTE;
            }
            if (looksLikeGamepad(name)) return KIND_GAMEPAD;
            return KIND_REMOTE;
        }
        if (looksLikeGamepad(name)) return KIND_GAMEPAD;
        if (looksLikeRemote(name)) return KIND_REMOTE;
        if (looksLikeAudio(name)) return KIND_AUDIO;
        return KIND_OTHER;
    }

    private static boolean looksLikeGamepad(String name) {
        if (name == null) return false;
        String low = name.toLowerCase(Locale.ROOT);
        return low.contains("gamepad") || low.contains("controller") || low.contains("xbox")
                || low.contains("dualshock") || low.contains("dualsense") || low.contains("8bitdo")
                || low.contains("joy-con") || low.contains("pro controller");
    }

    private static boolean looksLikeRemote(String name) {
        if (name == null) return false;
        String low = name.toLowerCase(Locale.ROOT);
        return low.contains("remote") || low.contains("controle") || low.contains("rc-")
                || low.contains("tv rc") || low.contains("voice remote");
    }

    private static boolean looksLikeAudio(String name) {
        if (name == null) return false;
        String low = name.toLowerCase(Locale.ROOT);
        return low.contains("airpods") || low.contains("buds") || low.contains("headphone")
                || low.contains("earbud") || low.contains("speaker") || low.contains("soundbar")
                || low.contains("jbl") || low.contains("bose") || low.contains("wh-1000")
                || low.contains("wf-1000") || low.contains("beats") || low.contains("audio");
    }

    /** Returns 0..100 when valid, otherwise -1. */
    static int validBattery(int raw) {
        return raw >= 0 && raw <= 100 ? raw : -1;
    }

    /** Clamped 0..100 volume percentage for media stream display. */
    static int volumePercent(int current, int max) {
        if (max <= 0 || current <= 0) return 0;
        if (current >= max) return 100;
        return Math.round(current * 100f / max);
    }

    static String displayName(String name, String address) {
        if (name != null) {
            String trimmed = name.trim();
            if (!trimmed.isEmpty()) return trimmed;
        }
        if (address != null) {
            String trimmed = address.trim();
            if (!trimmed.isEmpty()) return trimmed;
        }
        return "Bluetooth";
    }

    /** Priority rank: active audio (0), connected audio (1), disconnected audio (2), connected other (3), rest (4). */
    static int sortRank(Device d) {
        if (d.activeAudio) return 0;
        if (d.isAudio() && d.connected) return 1;
        if (d.isAudio()) return 2;
        if (d.connected) return 3;
        return 4;
    }

    static int compareDevices(Device a, Device b) {
        int r = Integer.compare(sortRank(a), sortRank(b));
        if (r != 0) return r;
        int n = a.name.toLowerCase(Locale.ROOT).compareTo(b.name.toLowerCase(Locale.ROOT));
        if (n != 0) return n;
        return a.address.compareToIgnoreCase(b.address);
    }

    static void sortDevices(List<Device> devices) {
        Collections.sort(devices, BluetoothAudioRules::compareDevices);
    }

    /** Returns the primary active Bluetooth audio device name, or empty string if none. */
    static String activeAudioName(List<Device> devices) {
        for (Device d : devices) {
            if (d.activeAudio) return d.name;
        }
        for (Device d : devices) {
            if (d.isAudio() && d.connected) return d.name;
        }
        return "";
    }
}
