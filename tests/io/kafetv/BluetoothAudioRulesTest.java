package io.kafetv;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Pure-Java JVM unit tests for BluetoothAudioRules.
 */
final class BluetoothAudioRulesTest {
    static void runAll() {
        TestRunner.test("classify identifies audio, gamepad, remote, and fallback devices", () -> {
            TestRunner.assertEquals(BluetoothAudioRules.KIND_AUDIO,
                    BluetoothAudioRules.classify(BluetoothAudioRules.MAJOR_AUDIO_VIDEO, 0x0418, false, false, "Headphones"),
                    "audio/video major class");
            TestRunner.assertEquals(BluetoothAudioRules.KIND_AUDIO,
                    BluetoothAudioRules.classify(0, 0, true, false, "Unknown"),
                    "audio UUID");
            TestRunner.assertEquals(BluetoothAudioRules.KIND_AUDIO,
                    BluetoothAudioRules.classify(0, 0, false, true, "Unknown"),
                    "active audio output");
            TestRunner.assertEquals(BluetoothAudioRules.KIND_GAMEPAD,
                    BluetoothAudioRules.classify(BluetoothAudioRules.MAJOR_PERIPHERAL,
                            BluetoothAudioRules.PERIPHERAL_GAMEPAD, false, false, "Gamepad"),
                    "peripheral gamepad");
            TestRunner.assertEquals(BluetoothAudioRules.KIND_REMOTE,
                    BluetoothAudioRules.classify(BluetoothAudioRules.MAJOR_PERIPHERAL,
                            BluetoothAudioRules.PERIPHERAL_REMOTE, false, false, "TV Remote"),
                    "peripheral remote");
            TestRunner.assertEquals(BluetoothAudioRules.KIND_GAMEPAD,
                    BluetoothAudioRules.classify(0, 0, false, false, "Xbox Wireless Controller"),
                    "name fallback gamepad");
            TestRunner.assertEquals(BluetoothAudioRules.KIND_AUDIO,
                    BluetoothAudioRules.classify(0, 0, false, false, "AirPods Pro"),
                    "name fallback audio");
            TestRunner.assertEquals(BluetoothAudioRules.KIND_OTHER,
                    BluetoothAudioRules.classify(0, 0, false, false, "Mystery Device"),
                    "unknown device");
        });

        TestRunner.test("UUID helpers recognize A2DP and LE Audio", () -> {
            TestRunner.assertTrue(BluetoothAudioRules.isAudioUuid("0000110b-0000-1000-8000-00805f9b34fb"), "A2DP sink");
            TestRunner.assertTrue(BluetoothAudioRules.isAudioUuid("0000184e-0000-1000-8000-00805f9b34fb"), "LE Audio");
            TestRunner.assertTrue(BluetoothAudioRules.isLeAudioUuid("0000184E-0000-1000-8000-00805F9B34FB"), "LE Audio uppercase");
            TestRunner.assertFalse(BluetoothAudioRules.isLeAudioUuid("0000110b-0000-1000-8000-00805f9b34fb"), "A2DP is not LE Audio");
            TestRunner.assertFalse(BluetoothAudioRules.isAudioUuid(null), "null UUID");
        });

        TestRunner.test("battery and volume helpers clamp invalid values", () -> {
            TestRunner.assertEquals(85, BluetoothAudioRules.validBattery(85), "valid battery");
            TestRunner.assertEquals(0, BluetoothAudioRules.validBattery(0), "zero battery");
            TestRunner.assertEquals(100, BluetoothAudioRules.validBattery(100), "full battery");
            TestRunner.assertEquals(-1, BluetoothAudioRules.validBattery(-1), "negative battery");
            TestRunner.assertEquals(-1, BluetoothAudioRules.validBattery(101), "over 100 battery");

            TestRunner.assertEquals(0, BluetoothAudioRules.volumePercent(0, 15), "0% volume");
            TestRunner.assertEquals(53, BluetoothAudioRules.volumePercent(8, 15), "mid volume");
            TestRunner.assertEquals(100, BluetoothAudioRules.volumePercent(15, 15), "100% volume");
            TestRunner.assertEquals(100, BluetoothAudioRules.volumePercent(20, 15), "clamped max");
            TestRunner.assertEquals(0, BluetoothAudioRules.volumePercent(5, 0), "zero max safe");
        });

        TestRunner.test("displayName falls back cleanly", () -> {
            TestRunner.assertEquals("JBL Flip 6", BluetoothAudioRules.displayName("  JBL Flip 6 ", "AA:BB"), "trimmed name");
            TestRunner.assertEquals("AA:BB:CC", BluetoothAudioRules.displayName("   ", "AA:BB:CC"), "address fallback");
            TestRunner.assertEquals("Bluetooth", BluetoothAudioRules.displayName(null, ""), "default fallback");
        });

        TestRunner.test("sortDevices prioritizes active audio, then audio, then connected accessories", () -> {
            BluetoothAudioRules.Device remote = new BluetoothAudioRules.Device(
                    "TCL Remote", "11:11", BluetoothAudioRules.KIND_REMOTE, 90, true, false, false);
            BluetoothAudioRules.Device gamepadOff = new BluetoothAudioRules.Device(
                    "DualSense", "22:22", BluetoothAudioRules.KIND_GAMEPAD, -1, false, false, false);
            BluetoothAudioRules.Device budsOff = new BluetoothAudioRules.Device(
                    "Galaxy Buds", "33:33", BluetoothAudioRules.KIND_AUDIO, -1, false, false, true);
            BluetoothAudioRules.Device airpodsActive = new BluetoothAudioRules.Device(
                    "AirPods Pro", "44:44", BluetoothAudioRules.KIND_AUDIO, 80, true, true, false);
            BluetoothAudioRules.Device speakerConn = new BluetoothAudioRules.Device(
                    "Bose SoundLink", "55:55", BluetoothAudioRules.KIND_AUDIO, 60, true, false, false);

            List<BluetoothAudioRules.Device> list = new ArrayList<>(
                    Arrays.asList(gamepadOff, remote, budsOff, speakerConn, airpodsActive));
            BluetoothAudioRules.sortDevices(list);

            TestRunner.assertEquals("AirPods Pro", list.get(0).name, "active audio first");
            TestRunner.assertEquals("Bose SoundLink", list.get(1).name, "connected audio second");
            TestRunner.assertEquals("Galaxy Buds", list.get(2).name, "disconnected audio third");
            TestRunner.assertEquals("TCL Remote", list.get(3).name, "connected remote fourth");
            TestRunner.assertEquals("DualSense", list.get(4).name, "disconnected gamepad last");
            TestRunner.assertEquals("AirPods Pro", BluetoothAudioRules.activeAudioName(list), "active audio name");
        });
    }
}
