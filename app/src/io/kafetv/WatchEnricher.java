package io.kafetv;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Enriches Android TV Watch Next / Continue Watching items with clean TMDB titles, metadata, and high-res backdrops,
 * keeping a bounded persistent lookup cache (`cw:*`) so cold starts resolve immediately without hitting the network.
 */
final class WatchEnricher {
    private static final Pattern IMDB_ID = Pattern.compile("(?:^|[^a-zA-Z0-9])(tt\\d{6,10})(?:[^0-9]|$)");
    private static final Pattern TMDB_ID = Pattern.compile("tmdb[/=:](movie|tv|series)[/=: ](\\d+)", Pattern.CASE_INSENSITIVE);

    private final Recs recs;
    private final Context context;
    private final SharedPreferences cache;
    private final ExecutorService watchIo = Executors.newSingleThreadExecutor();
    private final Object lock = new Object();
    private final Map<String, Recs.Pick> memCache = new HashMap<>();
    private final Set<String> pending = new HashSet<>();
    private final Set<String> miss = new HashSet<>();
    private List<WatchNext.Item> source = new ArrayList<>();
    private String cacheLang = "";
    private volatile List<Recs.Pick> picks = new ArrayList<>();
    volatile long failedAt;

    WatchEnricher(Recs recs, Context context, SharedPreferences cache) {
        this.recs = recs;
        this.context = context;
        this.cache = cache;
    }

    List<Recs.Pick> picks() {
        return picks;
    }

    void retry() {
        List<WatchNext.Item> src;
        synchronized (lock) {
            src = new ArrayList<>(source);
        }
        if (!src.isEmpty()) setWatching(src);
    }

    void setWatching(List<WatchNext.Item> items) {
        List<WatchNext.Item> src = new ArrayList<>();
        if (items != null) {
            for (int i = 0; i < items.size() && i < WatchNext.MAX; i++) src.add(items.get(i));
        }
        List<Recs.Pick> built;
        List<WatchNext.Item> toFetch = new ArrayList<>();
        List<String> toFetchKeys = new ArrayList<>();
        synchronized (lock) {
            if (!Ui.language.equals(cacheLang)) {
                memCache.clear();
                miss.clear();
                cacheLang = Ui.language;
            }
            source = src;
            built = buildLocked(src, toFetch, toFetchKeys);
        }
        picks = built;
        for (int i = 0; i < built.size(); i++) {
            Recs.Pick p = built.get(i);
            if (p.backdrop != null) {
                if (i == 0) recs.backdrop(p, true);
                else recs.cardBackdrop(p, true);
            }
        }
        for (int i = 0; i < toFetch.size(); i++) {
            final WatchNext.Item item = toFetch.get(i);
            final String lookupKey = toFetchKeys.get(i);
            watchIo.execute(() -> enrich(item, lookupKey));
        }
    }

    private List<Recs.Pick> buildLocked(List<WatchNext.Item> src, List<WatchNext.Item> toFetch, List<String> toFetchKeys) {
        List<Recs.Pick> out = new ArrayList<>(src.size());
        boolean canLookup = Recs.hasKey(context);
        for (WatchNext.Item it : src) {
            String lookupKey = lookupKey(it);
            Recs.Pick cached = memCache.get(lookupKey);
            if (cached == null) {
                cached = loadCached(lookupKey);
                if (cached != null) memCache.put(lookupKey, cached);
            }
            if (cached != null) {
                out.add(attach(cached, it));
            } else {
                Recs.Pick fallback = new Recs.Pick();
                fallback.title = it.title;
                fallback.meta = it.app == null ? "" : it.app;
                fallback.app = it.app;
                fallback.pkg = it.pkg;
                fallback.watch = it;
                fallback.detailed = true;
                out.add(fallback);
                if (canLookup && !miss.contains(lookupKey) && pending.add(lookupKey)) {
                    toFetch.add(it);
                    toFetchKeys.add(lookupKey);
                }
            }
        }
        return out;
    }

    private static Recs.Pick attach(Recs.Pick template, WatchNext.Item it) {
        Recs.Pick p = template.copy();
        p.watch = it;
        p.pkg = it.pkg;
        p.app = it.app;
        if (it.app != null && !it.app.isEmpty()) {
            p.meta = p.meta == null || p.meta.isEmpty() ? it.app : p.meta + " · " + it.app;
        }
        return p;
    }

    private static String lookupKey(WatchNext.Item it) {
        String imdb = findImdb(it);
        if (imdb != null) return Recs.lang() + "|" + imdb;
        String[] tmdb = findTmdb(it);
        if (tmdb != null) return Recs.lang() + "|" + tmdb[0] + ":" + tmdb[1];
        String kind = it.isTv() ? "tv" : it.isMovie() ? "movie" : "any";
        return Recs.lang() + "|" + kind + ":" + cleanTitle(it.title).toLowerCase(Locale.ROOT);
    }

    private static String findImdb(WatchNext.Item it) {
        for (String s : new String[] {it.intent, it.providerId}) {
            if (s == null || s.isEmpty()) continue;
            Matcher m = IMDB_ID.matcher(s);
            if (m.find()) return m.group(1);
        }
        return null;
    }

    private static String[] findTmdb(WatchNext.Item it) {
        for (String s : new String[] {it.intent, it.providerId}) {
            if (s == null || s.isEmpty()) continue;
            Matcher m = TMDB_ID.matcher(s);
            if (m.find()) {
                String k = "series".equalsIgnoreCase(m.group(1)) ? "tv" : m.group(1).toLowerCase(Locale.ROOT);
                return new String[] {k, m.group(2)};
            }
        }
        return null;
    }

    private static String cleanTitle(String raw) {
        if (raw == null) return "";
        String s = raw.replaceAll("\\s*[-:·]?\\s*[SsTt]\\d{1,2}\\s*[EeXx]\\d{1,3}.*$", "").trim();
        return s.isEmpty() ? raw.trim() : s;
    }

    private void enrich(WatchNext.Item it, String lookupKey) {
        Recs.Pick resolved = null;
        boolean networkError = false;
        try {
            resolved = resolveOnTmdb(it);
            if (resolved != null && resolved.backdrop != null) {
                recs.downloadPick(resolved);
                boolean first = !picks.isEmpty() && picks.get(0).watch == it;
                recs.decodePick(resolved, first, false);
            }
        } catch (IOException e) {
            networkError = true;
            failedAt = System.currentTimeMillis();
            AppLog.w("continue watching TMDB: " + e.getMessage());
        } catch (Throwable e) {
            AppLog.w("continue watching TMDB: " + e.getMessage());
        }
        List<Recs.Pick> updated = null;
        synchronized (lock) {
            pending.remove(lookupKey);
            if (resolved != null) {
                memCache.put(lookupKey, resolved);
                saveCached(lookupKey, resolved);
                updated = buildLocked(source, new ArrayList<>(), new ArrayList<>());
            } else if (!networkError) {
                miss.add(lookupKey);
            }
        }
        if (updated != null) {
            picks = updated;
            for (int i = 0; i < updated.size(); i++) {
                Recs.Pick p = updated.get(i);
                if (p.backdrop != null) {
                    if (i == 0) recs.backdrop(p, true);
                    else recs.cardBackdrop(p, true);
                }
            }
            recs.notifyListeners();
        }
    }

    private Recs.Pick resolveOnTmdb(WatchNext.Item it) throws Exception {
        String kind = null;
        int id = 0;
        String imdb = findImdb(it);
        if (imdb != null) {
            JSONObject found = recs.tmdbGet("/find/" + imdb + "?external_source=imdb_id&language=" + Recs.lang());
            JSONArray movies = found.optJSONArray("movie_results");
            JSONArray shows = found.optJSONArray("tv_results");
            if (it.isTv() && shows != null && shows.length() > 0) {
                kind = "tv";
                id = shows.getJSONObject(0).optInt("id");
            } else if (movies != null && movies.length() > 0) {
                kind = "movie";
                id = movies.getJSONObject(0).optInt("id");
            } else if (shows != null && shows.length() > 0) {
                kind = "tv";
                id = shows.getJSONObject(0).optInt("id");
            }
        }
        if (id <= 0) {
            String[] tmdb = findTmdb(it);
            if (tmdb != null) {
                kind = tmdb[0];
                id = Integer.parseInt(tmdb[1]);
            }
        }
        if (id <= 0) {
            String query = cleanTitle(it.title);
            if (query.isEmpty()) return null;
            String q = URLEncoder.encode(query, "UTF-8");
            if (it.isTv()) {
                id = firstResultId(recs.tmdbGet("/search/tv?query=" + q + "&language=" + Recs.lang() + "&include_adult=false").optJSONArray("results"));
                if (id > 0) kind = "tv";
            } else if (it.isMovie()) {
                id = firstResultId(recs.tmdbGet("/search/movie?query=" + q + "&language=" + Recs.lang() + "&include_adult=false").optJSONArray("results"));
                if (id > 0) kind = "movie";
            }
            if (id <= 0) {
                JSONArray multi = recs.tmdbGet("/search/multi?query=" + q + "&language=" + Recs.lang() + "&include_adult=false").optJSONArray("results");
                for (int i = 0; multi != null && i < multi.length(); i++) {
                    JSONObject r = multi.optJSONObject(i);
                    if (r == null) continue;
                    String mt = r.optString("media_type");
                    if ("movie".equals(mt) || "tv".equals(mt)) {
                        kind = mt;
                        id = r.optInt("id");
                        break;
                    }
                }
            }
        }
        if (id <= 0 || kind == null) return null;
        JSONObject o = recs.tmdbGet("/" + kind + "/" + id + "?language=" + Recs.lang()
                + "&append_to_response=images&include_image_language=null," + Ui.language.replaceAll("-.*", "") + ",en");
        Recs.Pick p = new Recs.Pick();
        p.id = id;
        p.kind = kind;
        p.title = TmdbClient.localizedTitle(recs, p, o);
        String best = TmdbClient.bestBackdrop(o.optJSONObject("images"));
        String back = best != null ? best : o.optString("backdrop_path", "");
        p.backdrop = back.isEmpty() || "null".equals(back) ? null : back;
        String poster = o.optString("poster_path", "");
        p.poster = poster.isEmpty() || "null".equals(poster) ? "" : poster;
        List<String> parts = new ArrayList<>();
        if (kind.equals("tv")) parts.add(Ui.tr("Series"));
        JSONArray genres = o.optJSONArray("genres");
        if (genres != null && genres.length() > 0) parts.add(Recs.genre(genres.getJSONObject(0).optString("name")));
        String date = o.optString(kind.equals("movie") ? "release_date" : "first_air_date", "");
        if (date.length() >= 4) parts.add(date.substring(0, 4));
        String length = kind.equals("movie") ? Recs.runtime(o.optInt("runtime")) : Recs.seasons(o.optInt("number_of_seasons"));
        if (length != null) parts.add(length);
        String rating = Recs.ratingText(o.optDouble("vote_average", 0));
        if (rating != null) parts.add(rating);
        p.meta = String.join(" · ", parts);
        p.overview = Recs.cleanOverview(o.optString("overview", ""));
        p.detailed = true;
        return p;
    }

    private static int firstResultId(JSONArray results) {
        if (results == null || results.length() == 0) return 0;
        JSONObject first = results.optJSONObject(0);
        return first == null ? 0 : first.optInt("id");
    }

    private Recs.Pick loadCached(String lookupKey) {
        String raw = cache.getString("cw:" + lookupKey, null);
        if (raw == null || raw.isEmpty()) return null;
        try {
            JSONObject o = new JSONObject(raw);
            Recs.Pick p = new Recs.Pick();
            p.id = o.optInt("id");
            p.kind = o.optString("kind");
            p.title = o.optString("title");
            String back = o.optString("backdrop", "");
            p.backdrop = back.isEmpty() ? null : back;
            p.poster = o.optString("poster", "");
            p.meta = o.optString("meta", "");
            p.overview = o.optString("overview", "");
            p.detailed = true;
            return p.title.isEmpty() ? null : p;
        } catch (Exception e) {
            return null;
        }
    }

    private void saveCached(String lookupKey, Recs.Pick p) {
        try {
            JSONObject o = new JSONObject()
                    .put("id", p.id)
                    .put("kind", p.kind)
                    .put("title", p.title)
                    .put("backdrop", p.backdrop == null ? "" : p.backdrop)
                    .put("poster", p.poster == null ? "" : p.poster)
                    .put("meta", p.meta == null ? "" : p.meta)
                    .put("overview", p.overview == null ? "" : p.overview);
            SharedPreferences.Editor e = cache.edit().putString("cw:" + lookupKey, o.toString());
            int cwCount = 0;
            Map<String, ?> all = cache.getAll();
            for (String k : all.keySet()) if (k.startsWith("cw:")) cwCount++;
            if (cwCount > 30) {
                for (String k : all.keySet()) {
                    if (k.startsWith("cw:") && !k.equals("cw:" + lookupKey)) {
                        e.remove(k);
                        if (--cwCount <= 20) break;
                    }
                }
            }
            e.apply();
        } catch (Exception ignored) {
        }
    }
}
