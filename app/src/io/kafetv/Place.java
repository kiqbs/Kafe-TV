package io.kafetv;

import android.content.Context;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Where the TV is when config.properties doesn't say (built with --generic): the TV's time zone gives the weather's
 * city and position (assets/zones.json), and its country the TMDB
 * region. A city picked in Home Settings wins over this, and config.properties over both.
 */
final class Place {
    private Place() {}

    private static Context app;
    private static String loadedZone = "";
    private static String country = "", latitude = "40.7128", longitude = "-74.0060", city = "";

    static void init(Context c) {
        app = c.getApplicationContext();
    }

    /** Read on first use (and again if the TV's time zone changes), not in App.onCreate. */
    private static synchronized void load() {
        String zone = TimeZone.getDefault().getID();
        if (app == null || zone.equals(loadedZone)) return;
        loadedZone = zone;
        country = "";
        try (InputStream in = app.getAssets().open("zones.json")) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            JSONObject all = new JSONObject(out.toString("UTF-8"));
            String v = all.optString(zone, "");
            for (int hops = 0; v.startsWith("=") && hops < 3; hops++) {
                zone = v.substring(1);
                v = all.optString(zone, "");
            }
            String[] p = v.split(",", 4);
            if (p.length >= 3) {
                country = p[0];
                latitude = p[1];
                longitude = p[2];
                city = p.length > 3 ? p[3] : zone.substring(zone.lastIndexOf('/') + 1).replace('_', ' ');
            }
        } catch (Exception e) {
            AppLog.w("place: " + zone + ": " + e.getMessage());
        }
    }

    /** Whether config.properties left the place out (a --generic build). */
    static boolean fromZone() {
        return Config.LATITUDE.trim().isEmpty() || Config.LONGITUDE.trim().isEmpty();
    }

    static String city() {
        if (!fromZone()) return Config.CITY;
        load();
        return Config.CITY.trim().isEmpty() ? city : Config.CITY;
    }

    static String latitude() {
        if (!fromZone()) return Config.LATITUDE;
        load();
        return latitude;
    }

    static String longitude() {
        if (!fromZone()) return Config.LONGITUDE;
        load();
        return longitude;
    }

    /** The picks' streaming and holiday region: chosen city's country, config.properties, TV time zone, TV locale, then US. */
    static String region() {
        if (Prefs.context() != null) {
            String pref = Prefs.country();
            if (pref.length() == 2) return pref;
        }
        String v = Config.TMDB_REGION.trim().toUpperCase(Locale.ROOT);
        if (!v.isEmpty()) return v;
        load();
        String z = country.trim().toUpperCase(Locale.ROOT);
        if (z.length() == 2) return z;
        boolean explicitLang = Prefs.context() != null && !"auto".equals(Prefs.language());
        String uiCountry = Ui.locale().getCountry().trim().toUpperCase(Locale.ROOT);
        if (explicitLang && uiCountry.length() == 2) return uiCountry;
        String tvCountry = Locale.getDefault().getCountry().trim().toUpperCase(Locale.ROOT);
        if (tvCountry.length() == 2) return tvCountry;
        if (uiCountry.length() == 2) return uiCountry;
        return "US";
    }
}
