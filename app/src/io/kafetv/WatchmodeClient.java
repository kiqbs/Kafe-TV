package io.kafetv;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.Locale;

/**
 * Resolves deep links to streaming apps' title pages via Watchmode (`watchmode_key` in `config.properties`).
 * Skipped automatically when Nuvio is installed (which opens titles via its own `nuvio://` deep links).
 */
final class WatchmodeClient {
    private final Context context;
    private final SharedPreferences cache;
    private volatile long retryAt;

    WatchmodeClient(Context context, SharedPreferences cache) {
        this.context = context;
        this.cache = cache;
    }

    static String linkKey(Recs.Pick p) {
        return "wm2:" + p.kind + p.id + p.app;
    }

    boolean needsLink(Recs.Pick p) {
        return linksOn() && p.id > 0 && p.pkg != null && p.link == null
                && cache.getString(linkKey(p), null) == null && System.currentTimeMillis() >= retryAt;
    }

    private boolean linksOn() {
        if (Recs.activePlayer(context) != null) return false;
        String key = Config.WATCHMODE_KEY.trim();
        return !key.isEmpty() && cache.getInt("wm:refused", 0) != key.hashCode() && Prefs.topContent().equals(Prefs.TOP_PICKS);
    }

    void findLink(Recs.Pick p) {
        if (!linksOn() || p.id < 0 || p.pkg == null || p.link != null) return;
        String saved = cache.getString(linkKey(p), null);
        if (saved != null) {
            p.link = saved.isEmpty() ? null : saved;
            return;
        }
        if (System.currentTimeMillis() < retryAt) return;
        try {
            String link = "";
            JSONArray found = new JSONObject(request("/search/?search_field=tmdb_" + p.kind + "_id&search_value=" + p.id))
                    .optJSONArray("title_results");
            if (found != null && found.length() > 0) {
                JSONArray sources = new JSONArray(request("/title/" + found.getJSONObject(0).getInt("id") + "/sources/?regions=" + Recs.REGION));
                String[] service = Recs.serviceByApp(p.app);
                for (int i = 0; service != null && i < sources.length() && link.isEmpty(); i++) {
                    JSONObject s = sources.getJSONObject(i);
                    String name = s.optString("name").toLowerCase(Locale.ROOT).replace(" ", "");
                    String want = service[0].replace(" ", "");
                    boolean resold = name.contains("channel") || name.contains("(via");
                    boolean same = !resold && (want.equals("max") || Recs.WHOLE_NAME.contains(want) ? name.equals(want) : name.contains(want));
                    if (same && s.optString("type").equals("sub") && s.optString("web_url").startsWith("https://")) {
                        link = s.optString("web_url");
                    }
                }
            }
            cache.edit().putString(linkKey(p), link).apply();
            p.link = link.isEmpty() ? null : link;
        } catch (Exception e) {
            if ("Watchmode returned HTTP 401".equals(e.getMessage())) {
                cache.edit().putInt("wm:refused", Config.WATCHMODE_KEY.trim().hashCode()).apply();
            }
            retryAt = System.currentTimeMillis() + 10 * 60_000L;
            String msg = e.getMessage();
            if (msg != null && msg.contains("apiKey=")) msg = e.getClass().getSimpleName();
            AppLog.w("watchmode: " + (msg != null ? msg : e.getClass().getSimpleName()));
        }
    }

    private static String request(String path) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL("https://api.watchmode.com/v1" + path + (path.contains("?") ? "&" : "?")
                + "apiKey=" + URLEncoder.encode(Config.WATCHMODE_KEY.trim(), "UTF-8")).openConnection();
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(8000);
        c.setReadTimeout(10000);
        try {
            int code = c.getResponseCode();
            if (code != 200) throw new IOException("Watchmode returned HTTP " + code);
            try (InputStream in = c.getInputStream()) {
                return Ui.readUtf8(in);
            }
        } finally {
            c.disconnect();
        }
    }
}
