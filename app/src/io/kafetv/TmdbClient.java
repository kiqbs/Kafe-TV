package io.kafetv;

import android.content.Context;
import android.content.pm.PackageManager;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;

/**
 * TMDB REST client, metadata formatting, and multi-search resolution for {@link Recs}.
 */
final class TmdbClient {
    private TmdbClient() {}

    private static final String API = "https://api.tmdb.org/3";
    static final String REJECTED = "TMDB rejected the key";
    private static final int MAX_SEARCH_RESULTS = 20;

    static JSONObject request(String path, String key) throws IOException, JSONException {
        boolean bearer = key.startsWith("eyJ");
        String url = API + path + (bearer ? "" : (path.contains("?") ? "&" : "?") + "api_key=" + URLEncoder.encode(key, "UTF-8"));
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(8000);
        c.setRequestProperty("Accept", "application/json");
        if (bearer) c.setRequestProperty("Authorization", "Bearer " + key);
        try {
            int code = c.getResponseCode();
            if (code == 401) throw new IOException(REJECTED);
            if (code != 200) throw new IOException("TMDB returned HTTP " + code);
            try (InputStream in = c.getInputStream()) {
                return new JSONObject(Ui.readUtf8(in));
            }
        } finally {
            c.disconnect();
        }
    }

    static String lang() {
        String lang = Ui.language;
        if (lang.equals("en")) return "en-US";
        if (lang.equals("pt")) return "pt-BR";
        if (lang.equals("es")) return "ES".equals(Locale.getDefault().getCountry()) ? "es-ES" : "es-MX";
        if (lang.equals("de")) return "de-DE";
        if (lang.indexOf('-') > 0) return lang;
        return lang + "-" + Ui.locale().getCountry();
    }

    static String day(int offset) {
        Calendar cal = Calendar.getInstance();
        cal.add(Calendar.DAY_OF_YEAR, offset);
        return String.format(Locale.US, "%04d-%02d-%02d", cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH));
    }

    static String runtime(int minutes) {
        if (minutes <= 0) return null;
        return minutes >= 60 ? Ui.trf("{h}h {m}m", "h", minutes / 60, "m", minutes % 60) : Ui.trf("{m}m", "m", minutes);
    }

    static String seasons(int n) {
        return n <= 0 ? null : Ui.plural("plural|one:{n} season|other:{n} seasons", n);
    }

    static String ratingText(double voteAverage) {
        return voteAverage > 0.05 ? String.format(Locale.US, "★ %.1f", voteAverage) : null;
    }

    static String cleanOverview(String s) {
        if (s == null || s.isEmpty()) return "";
        return s.replace('\n', ' ').replace('\r', ' ').replaceAll("\\s+", " ").trim();
    }

    static String genre(String name) {
        switch (name) {
            case "Action & Adventure": return Ui.tr("genre|Action & Adventure");
            case "Sci-Fi & Fantasy": return Ui.tr("genre|Sci-Fi & Fantasy");
            case "War & Politics": return Ui.tr("genre|War & Politics");
            case "Kids": return Ui.tr("genre|Kids");
            case "News": return Ui.tr("genre|News");
            case "Soap": return Ui.tr("genre|Soap");
            case "Talk": return Ui.tr("genre|Talk");
            default: return name;
        }
    }

    static boolean hasStreamOrRent(JSONObject region) {
        if (region == null) return false;
        for (String k : new String[] {"flatrate", "rent", "free", "ads"}) {
            JSONArray a = region.optJSONArray(k);
            if (a != null && a.length() > 0) return true;
        }
        return false;
    }

    static String bestBackdrop(JSONObject images) {
        JSONArray list = images == null ? null : images.optJSONArray("backdrops");
        String best = null;
        double bestScore = -1;
        for (int i = 0; list != null && i < list.length(); i++) {
            JSONObject b = list.optJSONObject(i);
            if (b == null || b.optString("file_path", "").isEmpty()) continue;
            boolean textless = b.isNull("iso_639_1");
            int width = b.optInt("width");
            double score = (textless ? 1e7 : 0) + Math.min(width, 1920) * 100 - Math.max(0, width - 1920) + b.optDouble("vote_average", 0);
            if (score > bestScore) {
                bestScore = score;
                best = b.optString("file_path");
            }
        }
        return best;
    }

    static String localizedTitle(Recs recs, Recs.Pick p, JSONObject o) {
        String field = p.kind.equals("movie") ? "title" : "name";
        String own = o.optString(field, p.title);
        String original = o.optString("original_language");
        String lang = Ui.language.replaceAll("-.*", "");
        if (lang.equals("en") || own.isEmpty() || !own.equals(o.optString("original_" + field))
                || lang.equals(original) || "en".equals(original)) return own;
        try {
            String english = recs.tmdbGet("/" + p.kind + "/" + p.id + "?language=en-US").optString(field);
            return english.isEmpty() ? own : english;
        } catch (Exception e) {
            return own;
        }
    }

    static List<Recs.SearchResult> search(Recs recs, String query) throws IOException, JSONException {
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) return new ArrayList<>();
        JSONObject root = recs.tmdbGet("/search/multi?query=" + URLEncoder.encode(q, "UTF-8")
                + "&language=" + lang() + "&include_adult=false");
        JSONArray results = root.optJSONArray("results");
        List<Recs.SearchResult> out = new ArrayList<>();
        if (results == null) return out;
        for (int i = 0; i < results.length() && out.size() < MAX_SEARCH_RESULTS; i++) {
            JSONObject o = results.optJSONObject(i);
            if (o == null) continue;
            String kind = o.optString("media_type", "");
            if (!"movie".equals(kind) && !"tv".equals(kind)) continue;
            int id = o.optInt("id", 0);
            String title = o.optString("movie".equals(kind) ? "title" : "name", "").trim();
            if (id <= 0 || title.isEmpty()) continue;
            Recs.Pick p = new Recs.Pick();
            p.id = id;
            p.kind = kind;
            p.title = title;
            String poster = o.optString("poster_path", "");
            if (!poster.isEmpty() && !"null".equals(poster)) p.poster = poster;
            String date = o.optString("movie".equals(kind) ? "release_date" : "first_air_date", "");
            String overview = o.optString("overview", "").trim();
            double voteAverage = o.optDouble("vote_average", 0);
            out.add(new Recs.SearchResult(p, date, overview, voteAverage));
        }
        return out;
    }

    static void resolveSearch(Recs recs, Context context, Recs.SearchResult r) {
        Recs.Pick p = r.pick;
        try {
            Recs.GenericPlayer gp = Recs.activePlayer(context);
            String append = gp != null ? "external_ids" : "external_ids,watch/providers";
            JSONObject o = recs.tmdbGet("/" + p.kind + "/" + p.id
                    + "?language=" + lang() + "&append_to_response=" + append);
            p.title = localizedTitle(recs, p, o);
            JSONObject ext = o.optJSONObject("external_ids");
            String imdb = ext != null ? ext.optString("imdb_id", "") : o.optString("imdb_id", "");
            if (imdb.startsWith("tt")) p.imdb = imdb;

            if (gp != null) {
                p.app = "generic";
                p.pkg = gp.pkg;
                p.link = null;
                return;
            }

            JSONObject wp = o.optJSONObject("watch/providers");
            JSONObject results = wp == null ? null : wp.optJSONObject("results");
            JSONObject region = results == null ? null : results.optJSONObject(Recs.REGION);
            if (region != null) {
                PackageManager pm = context.getPackageManager();
                List<String> availableNames = new ArrayList<>();
                for (String bucket : new String[] {"flatrate", "free", "ads", "rent"}) {
                    JSONArray arr = region.optJSONArray(bucket);
                    if (arr == null) continue;
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject prov = arr.optJSONObject(i);
                        if (prov == null) continue;
                        String pName = prov.optString("provider_name", "").trim();
                        int pId = prov.optInt("provider_id", 0);
                        String[] s = recs.service(pName, pId);
                        if (s != null && HomeApps.launchIntent(pm, s[2]) != null) {
                            p.app = s[1];
                            p.pkg = s[2];
                            p.link = null;
                            return;
                        }
                        String display = s != null && Recs.SERVICE_NAME.containsKey(s[1]) ? Recs.SERVICE_NAME.get(s[1]) : pName;
                        if (!display.isEmpty() && !availableNames.contains(display) && availableNames.size() < 2) {
                            availableNames.add(display);
                        }
                    }
                }
                if (!availableNames.isEmpty()) r.unavailable = String.join(", ", availableNames);
            }
        } catch (Exception e) {
            AppLog.w("search resolve: " + e.getMessage());
        }
    }

    static String searchStatus(Context c, Recs.SearchResult r) {
        if (r == null) return "";
        if (r.pick.pkg != null) return Ui.trf("Open in {app}", "app", Recs.targetName(c, r.pick));
        if (r.unavailable != null && !r.unavailable.isEmpty()) {
            return Ui.trf("Available on {app} · app not installed", "app", r.unavailable);
        }
        return Ui.tr("No compatible app available");
    }
}
