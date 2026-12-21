package io.kafetv;

/**
 * Unit tests for Cec: physical address parsing, shell-safe printf escapes,
 * and dumpsys hdmi_control audio status / mute / device parsing.
 */
final class CecTest {
    static void runAll() {
        TestRunner.test("address parses valid four-nibble CEC physical addresses", () -> {
            TestRunner.assertEquals(0x1100, Cec.address("1.1.0.0"), "1.1.0.0");
            TestRunner.assertEquals(0x2300, Cec.address(" 2.3.0.0 "), "trimmed spaces");
            TestRunner.assertEquals(0xAF12, Cec.address("a.F.1.2"), "hex digits");
        });

        TestRunner.test("address rejects empty, TV-self, malformed, and shell injection inputs", () -> {
            TestRunner.assertEquals(-1, Cec.address(""), "empty");
            TestRunner.assertEquals(-1, Cec.address(null), "null");
            TestRunner.assertEquals(-1, Cec.address("0.0.0.0"), "TV itself");
            TestRunner.assertEquals(-1, Cec.address("1.1.0"), "three parts");
            TestRunner.assertEquals(-1, Cec.address("1.1.0.0.0"), "five parts");
            TestRunner.assertEquals(-1, Cec.address("1.1.0.0."), "trailing dot");
            TestRunner.assertEquals(-1, Cec.address("10.1.0.0"), "two-digit part");
            TestRunner.assertEquals(-1, Cec.address("1..0.0"), "empty part");
            TestRunner.assertEquals(-1, Cec.address("g.1.0.0"), "non-hex digit");
            TestRunner.assertEquals(-1, Cec.address("1.1.0.0'; reboot; '"), "shell quote injection");
            TestRunner.assertEquals(-1, Cec.address("1.1.0.$(id)"), "command substitution injection");
        });

        TestRunner.test("streamPath and hex format valid addresses safely", () -> {
            TestRunner.assertEquals("\\x0f\\x86\\x11\\x00", Cec.streamPath(0x1100), "<Set Stream Path> 1.1.0.0");
            TestRunner.assertEquals("\\x0f\\x86\\xaf\\x12", Cec.streamPath(0xAF12), "<Set Stream Path> a.f.1.2");
            TestRunner.assertNull(Cec.streamPath(-1), "negative");
            TestRunner.assertNull(Cec.streamPath(0), "zero");
            TestRunner.assertNull(Cec.streamPath(0x10000), "out of range");
            String frame = Cec.streamPath(Cec.address("1.1.0.0"));
            TestRunner.assertTrue(frame != null && frame.matches("(\\\\x[0-9a-f]{2}){4}"), "only printf escapes");
            TestRunner.assertEquals("0x1100", Cec.hex(0x1100), "hex 0x1100");
            TestRunner.assertEquals("0x0200", Cec.hex(0x200), "hex padded 0x0200");
        });

        TestRunner.test("audioStatus and lastTvMute parse dumpsys hdmi_control history", () -> {
            String history = "[R] time=2026-11-20 02:16:05 message=<Report Audio Status> src: 5, dst: 0, params: 14\n"
                    + "[S] time=2026-11-20 02:16:16 message=<User Control Pressed> src: 0, dst: 5, params: 43\n"
                    + "[S] time=2026-11-20 02:16:16 message=<User Control Released> src: 0, dst: 5\n"
                    + "[S] time=2026-11-20 02:16:20 message=<User Control Pressed> src: 0, dst: 5, params: 41\n"
                    + "[R] time=2026-11-20 02:16:21 message=<User Control Pressed> src: 4, dst: 5, params: 43\n"
                    + "[S] time=2026-11-20 02:16:23 message=<User Control Pressed> src: 0, dst: 5, params: 43\n"
                    + "[R] time=2026-11-20 02:16:24 message=<Report Audio Status> src: 5, dst: 0, params: 94\n";
            int status = Cec.audioStatus(history);
            TestRunner.assertEquals(0x94, status, "latest audio status wins");
            TestRunner.assertTrue(status >= 0x80, "mute high bit set");
            TestRunner.assertEquals(20, status & 0x7F, "volume 20");
            TestRunner.assertEquals("2026-11-20 02:16:23", Cec.lastTvMute(history), "TV's latest Mute timestamp");
            TestRunner.assertTrue(Cec.lastTvMute(history).compareTo("2026-11-20 02:16:16") > 0, "timestamps sort lexicographically");

            TestRunner.assertEquals(-1, Cec.audioStatus(""), "empty history status");
            TestRunner.assertEquals(-1, Cec.audioStatus(null), "null history status");
            TestRunner.assertEquals("", Cec.lastTvMute(""), "empty history mute");
            TestRunner.assertEquals("", Cec.lastTvMute(null), "null history mute");
            TestRunner.assertEquals(-1, Cec.audioStatus("message=<Report Audio Status> src: 5, dst: 4, params: 94"),
                    "status addressed to non-TV ignored");
            TestRunner.assertEquals("", Cec.lastTvMute("time=2026-11-20 02:16:21 message=<User Control Pressed> src: 4, dst: 5, params: 43"),
                    "mute from another source ignored");
        });

        TestRunner.test("awake and name parse CEC device list lines", () -> {
            String box = "CEC: logical_address: 0x04 device_type: 4 vendor_id: 0 display_name: Xiaomi TV Box power_status: ";
            TestRunner.assertTrue(Cec.awake(box + "0 physical_address: 0x1100 port_id: 1"), "power_status 0 is awake");
            TestRunner.assertTrue(Cec.awake(box + "-1 physical_address: 0x1100 port_id: 1"), "power_status -1 is awake");
            TestRunner.assertFalse(Cec.awake(box + "1 physical_address: 0x1100 port_id: 1"), "power_status 1 is standby");
            TestRunner.assertFalse(Cec.awake("physical_address: 0x1100 power_status: 1"), "power_status 1 at end of line");
            TestRunner.assertFalse(Cec.awake(""), "empty line not awake");
            TestRunner.assertFalse(Cec.awake(null), "null line not awake");
            TestRunner.assertEquals("Xiaomi TV Box", Cec.name(box + "0 physical_address: 0x1100 port_id: 1"), "device name");
            TestRunner.assertEquals("", Cec.name("physical_address: 0x1100"), "missing display_name");
            TestRunner.assertEquals("", Cec.name(null), "null display_name");
        });
    }
}
