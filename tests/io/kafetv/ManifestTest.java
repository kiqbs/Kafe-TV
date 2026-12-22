package io.kafetv;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.File;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Validates critical invariants in app/AndroidManifest.xml without needing Android SDK tools.
 */
final class ManifestTest {
    private static final String ANDROID_NS = "http://schemas.android.com/apk/res/android";

    static void runAll() throws Exception {
        File manifestFile = new File("app/AndroidManifest.xml");
        TestRunner.assertTrue(manifestFile.isFile(), "app/AndroidManifest.xml must exist");
        Document doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(manifestFile);
        doc.getDocumentElement().normalize();

        Element manifest = doc.getDocumentElement();
        Element app = (Element) manifest.getElementsByTagName("application").item(0);
        Map<String, Element> activities = byAndroidName(app, "activity");
        Map<String, Element> services = byAndroidName(app, "service");
        Map<String, Element> receivers = byAndroidName(app, "receiver");
        Map<String, Element> providers = byAndroidName(app, "provider");
        Set<String> permissions = namesOf(manifest, "uses-permission");
        Set<String> queryPackages = queryPackageNames(manifest);

        TestRunner.test("application package and hardening flags", () -> {
            TestRunner.assertEquals(HomeModeRules.PKG, manifest.getAttribute("package"), "manifest package");
            TestRunner.assertEquals("false", attr(app, "allowBackup"), "allowBackup must be false");
            TestRunner.assertEquals("false", attr(app, "usesCleartextTraffic"), "usesCleartextTraffic must be false");
        });

        TestRunner.test("required permissions are declared", () -> {
            List<String> required = Arrays.asList(
                    "android.permission.INTERNET",
                    "android.permission.ACCESS_NETWORK_STATE",
                    "android.permission.ACCESS_WIFI_STATE",
                    "android.permission.RECEIVE_BOOT_COMPLETED",
                    "android.permission.SYSTEM_ALERT_WINDOW",
                    "android.permission.FOREGROUND_SERVICE",
                    "android.permission.READ_TV_LISTINGS",
                    "android.permission.REQUEST_INSTALL_PACKAGES",
                    "android.permission.BLUETOOTH_CONNECT"
            );
            for (String p : required) {
                TestRunner.assertTrue(permissions.contains(p), "missing permission: " + p);
            }
        });

        TestRunner.test(":home process isolation for UI activities and Screensaver", () -> {
            for (String name : Arrays.asList(".SettingsActivity", ".HomeActivity", ".FireHomeActivity", ".AirPlayActivity")) {
                Element el = activities.get(name);
                TestRunner.assertNotNull(el, "missing activity: " + name);
                TestRunner.assertEquals(":home", attr(el, "process"), name + " must run in :home");
            }
            Element saver = services.get(".Screensaver");
            TestRunner.assertNotNull(saver, "missing service: .Screensaver");
            TestRunner.assertEquals(":home", attr(saver, "process"), ".Screensaver must run in :home");
            TestRunner.assertEquals("android.permission.BIND_DREAM_SERVICE", attr(saver, "permission"),
                    ".Screensaver permission");
        });

        TestRunner.test(":keys and :sleep process isolation and permissions", () -> {
            Element keys = services.get(".RemoteKeyService");
            TestRunner.assertNotNull(keys, "missing service: .RemoteKeyService");
            TestRunner.assertEquals(":keys", attr(keys, "process"), ".RemoteKeyService must run in :keys");
            TestRunner.assertEquals("android.permission.BIND_ACCESSIBILITY_SERVICE", attr(keys, "permission"),
                    ".RemoteKeyService permission");

            Element sleep = services.get(".SleepOverlay");
            TestRunner.assertNotNull(sleep, "missing service: .SleepOverlay");
            TestRunner.assertEquals(":sleep", attr(sleep, "process"), ".SleepOverlay must run in :sleep");
            TestRunner.assertEquals("false", attr(sleep, "exported"), ".SleepOverlay must not be exported");
        });

        TestRunner.test("main process components stay isolated from :home", () -> {
            Element modeJob = services.get(".ModeJob");
            TestRunner.assertNotNull(modeJob, "missing service: .ModeJob");
            TestRunner.assertEquals("", attr(modeJob, "process"), ".ModeJob must run in main process");
            TestRunner.assertEquals("false", attr(modeJob, "exported"), ".ModeJob must not be exported");
            TestRunner.assertEquals("android.permission.BIND_JOB_SERVICE", attr(modeJob, "permission"),
                    ".ModeJob permission");

            Element saverAlone = services.get(".ScreensaverAlone");
            TestRunner.assertNotNull(saverAlone, "missing service: .ScreensaverAlone");
            TestRunner.assertEquals("", attr(saverAlone, "process"), ".ScreensaverAlone must run in main process");
            TestRunner.assertEquals("android.permission.BIND_DREAM_SERVICE", attr(saverAlone, "permission"),
                    ".ScreensaverAlone permission");

            Element nowPlaying = services.get(".NowPlaying");
            TestRunner.assertNotNull(nowPlaying, "missing service: .NowPlaying");
            TestRunner.assertEquals("", attr(nowPlaying, "process"), ".NowPlaying must run in main process");
            TestRunner.assertEquals("android.permission.BIND_NOTIFICATION_LISTENER_SERVICE", attr(nowPlaying, "permission"),
                    ".NowPlaying permission");

            Element receiver = receivers.get(".HomeReceiver");
            TestRunner.assertNotNull(receiver, "missing receiver: .HomeReceiver");
            TestRunner.assertEquals("", attr(receiver, "process"), ".HomeReceiver must run in main process");
            TestRunner.assertEquals("false", attr(receiver, "exported"), ".HomeReceiver must not be exported");
            Set<String> actions = intentActions(receiver);
            TestRunner.assertTrue(actions.contains("android.intent.action.BOOT_COMPLETED"), "missing BOOT_COMPLETED");
            TestRunner.assertTrue(actions.contains("android.intent.action.MY_PACKAGE_REPLACED"), "missing MY_PACKAGE_REPLACED");
        });

        TestRunner.test("ApkProvider is private with grantUriPermissions", () -> {
            Element apk = providers.get(".ApkProvider");
            TestRunner.assertNotNull(apk, "missing provider: .ApkProvider");
            TestRunner.assertEquals("false", attr(apk, "exported"), ".ApkProvider must not be exported");
            TestRunner.assertEquals("true", attr(apk, "grantUriPermissions"),
                    ".ApkProvider must grantUriPermissions");
            TestRunner.assertEquals("io.kafetv.apk", attr(apk, "authorities"),
                    ".ApkProvider authority");
        });

        TestRunner.test("no component sets directBootAware unexpectedly", () -> {
            for (String tag : Arrays.asList("application", "activity", "service", "receiver", "provider")) {
                NodeList nodes = manifest.getElementsByTagName(tag);
                for (int i = 0; i < nodes.getLength(); i++) {
                    Element el = (Element) nodes.item(i);
                    TestRunner.assertFalse("true".equals(attr(el, "directBootAware")),
                            tag + " " + attr(el, "name") + " must not set directBootAware=true");
                }
            }
        });

        TestRunner.test("queries declares all LIVE_TV_APPS", () -> {
            for (String pkg : HomeAppsRules.LIVE_TV_APPS) {
                TestRunner.assertTrue(queryPackages.contains(pkg), "missing <queries> entry for live TV app: " + pkg);
            }
        });

        TestRunner.test("queries declares RECOGNIZE_SPEECH for voice search", () -> {
            NodeList queriesList = manifest.getElementsByTagName("queries");
            boolean found = false;
            for (int i = 0; i < queriesList.getLength(); i++) {
                if (intentActions((Element) queriesList.item(i)).contains("android.speech.action.RECOGNIZE_SPEECH")) {
                    found = true;
                    break;
                }
            }
            TestRunner.assertTrue(found, "missing <queries> intent for android.speech.action.RECOGNIZE_SPEECH");
        });
    }

    private static String attr(Element el, String localName) {
        String v = el.getAttribute("android:" + localName);
        if (v != null && !v.isEmpty()) return v;
        return el.getAttributeNS(ANDROID_NS, localName);
    }

    private static Map<String, Element> byAndroidName(Element parent, String tag) {
        Map<String, Element> map = new HashMap<>();
        NodeList list = parent.getElementsByTagName(tag);
        for (int i = 0; i < list.getLength(); i++) {
            Element el = (Element) list.item(i);
            map.put(attr(el, "name"), el);
        }
        return map;
    }

    private static Set<String> namesOf(Element parent, String tag) {
        Set<String> set = new HashSet<>();
        NodeList list = parent.getElementsByTagName(tag);
        for (int i = 0; i < list.getLength(); i++) {
            set.add(attr((Element) list.item(i), "name"));
        }
        return set;
    }

    private static Set<String> queryPackageNames(Element manifest) {
        Set<String> set = new HashSet<>();
        NodeList queriesList = manifest.getElementsByTagName("queries");
        for (int i = 0; i < queriesList.getLength(); i++) {
            Element queries = (Element) queriesList.item(i);
            NodeList pkgs = queries.getElementsByTagName("package");
            for (int j = 0; j < pkgs.getLength(); j++) {
                set.add(attr((Element) pkgs.item(j), "name"));
            }
        }
        return set;
    }

    private static Set<String> intentActions(Element component) {
        Set<String> set = new HashSet<>();
        NodeList actions = component.getElementsByTagName("action");
        for (int i = 0; i < actions.getLength(); i++) {
            set.add(attr((Element) actions.item(i), "name"));
        }
        return set;
    }
}
