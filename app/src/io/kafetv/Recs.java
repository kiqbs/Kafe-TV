package io.kafetv;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Shader;
import android.graphics.BitmapFactory;
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Home screen picks ("This morning / afternoon / tonight"): what's trending this week plus recent releases, only from
 * the streaming apps installed on the TV (Netflix, Prime Video, Disney+, Max, Apple TV, Okko, Hulu, Paramount+, Peacock,
 * Globoplay...), via TMDB (an open movie database that knows what streams where in each country). 3 per hour, or up to 6 (Home Settings).
 * "Watch" opens the service's app.
 *
 * Each person uses their own free TMDB key: given on the TV (Home Settings > TMDB key, which the APK on GitHub's
 * releases needs), else config.properties' "tmdb_key", built into the app. It never goes to the log.
 */
final class Recs {
    static final class Pick {
        int id;
        String kind;            // "movie" or "tv"
        String title, backdrop, poster, meta = "", app, pkg;   // poster: the portrait image of the narrow cards
        String link;            // opens the title in its app (looked up with Watchmode), or null: the app's home
        String imdb;            // IMDb id ("tt…") from TMDB, for Nuvio's deep links when available
        boolean detailed;
        java.io.File photo;     // one of your own photos (Photos): no title, no caption
        WatchNext.Item watch;   // non-null for Continue Watching cards (enriched with TMDB)

        Pick copy() {
            Pick c = new Pick();
            c.id = id;
            c.kind = kind;
            c.title = title;
            c.backdrop = backdrop;
            c.poster = poster;
            c.meta = meta;
            c.app = app;
            c.pkg = pkg;
            c.link = link;
            c.imdb = imdb;
            c.detailed = detailed;
            c.photo = photo;
            c.watch = watch;
            return c;
        }
    }

    interface Listener { void onRecs(); }

    // TMDB's own mirror of api.themoviedb.org, on the images' domain: some ISPs block the other name (Jio, #327)
    private static final String API = "https://api.tmdb.org/3";
    /** The most cards per tab and hour (Prefs.cards() picks how many, 3 by default); the home screen shows 3 at a time and scrolls. */
    static final int MAX_CARDS = 6;

    /** The backdrops: on a 720p UI, TMDB's 1280-wide copy shows the same and is lighter to download and decode. */
    private static final String IMAGES = "https://image.tmdb.org/t/p/" + (Backdrop.W <= 1280 ? "w1280" : "original");
    private static final String POSTERS = "https://image.tmdb.org/t/p/w500";
    /** TMDB's Animation genre (movies and shows: cartoons and anime), left out with hide_animation=true. */
    private static final int ANIMATION = 16;
    private static final long LIST_EVERY = 6 * 3600_000L;
    /** Bump when what is saved for each title changes (the saved list is discarded and fetched again). */
    private static final int CACHE_VERSION = 6;
    private static final int MANHA = 0, TARDE = 1, NOITE = 2;
    /** Service name on TMDB (part of the name, lowercase) → TV app (HomeApps key, package). */
    private static final String[][] SERVICES = {
        {"netflix", "netflix", "com.netflix.ninja"},
        {"prime video", "prime", "com.amazon.amazonvideo.livingroom"},
        {"prime video", "prime", "com.amazon.firebat"},
        {"prime video", "prime", "com.amazon.avod"},
        {"disney", "disney", "com.disney.disneyplus"},
        {"hulu", "hulu", "com.hulu.livingroomplus"},
        {"hulu", "hulu", "com.hulu.plus"},
        {"paramount", "paramount", "com.cbs.ott"},
        {"paramount", "paramount", "com.cbs.ca"},      // Paramount+ outside the US (a Sony in the UK; Canada)
        {"peacock", "peacock", "com.peacocktv.peacockandroid"},
        {"peacock", "peacock", "com.peacock.peacockfiretv"},
        {"globoplay", "globoplay", "com.globo.globotv"},
        {"max", "max", "com.wbd.stream"},
        {"max", "max", "com.hbo.hbonow"},
        {"apple tv", "appletv", "com.apple.atve.androidtv.appletv"},
        {"apple tv", "appletv", "com.apple.atve.sony.appletv"},   // Sony's own build
        {"apple tv", "appletv", "com.apple.atve.amazon.appletv"},
        {"hotstar", "hotstar", "in.startv.hotstar"},   // TMDB: "JioHotstar" (earlier "Disney Plus Hotstar")
        {"crunchyroll", "crunchyroll", "com.crunchyroll.crunchyroid"},
        {"now tv", "now", "com.bskyb.nowtv.beta"},     // UK: Sky's NOW (TMDB: "Now TV", "Now TV Cinema")
        {"oneplay", "oneplay", "net.cme.voyo.cz.tvapp"},    // Czechia: Voyo and O2 TV became Oneplay, same app
        // Germany (TMDB's watch providers for DE)
        {"ard mediathek", "ard", "de.swr.avp.ard.tv"},
        {"zdf", "zdf", "com.zdf.android.mediathek"},
        {"arte", "arte", "tv.arte.plus7"},
        {"joyn", "joyn", "de.prosiebensat1digital.seventv"},   // TMDB: "Joyn" and "Joyn Plus", same app
        {"rtl+", "rtl", "de.rtli.tvnow"},
        {"wow", "wow", "de.sky.online"},                       // Sky's WOW (was Sky Ticket)
        {"magenta", "magenta", "de.telekom.magentatv.tv"},     // TMDB: "MagentaTV" and "Magenta TV+"
        // Russia (TMDB's watch providers for RU)
        {"okko", "okko", "ru.more.play"},
        {"kinopoisk", "kinopoisk", "ru.kinopoisk.tv"},
        {"premier", "premier", "gpm.tnt_premier"},
        {"amediateka", "amediateka", "ru.amediateka"},
        {"more tv", "wink", "ru.rt.video.app.tv"},   // TMDB: "More TV" (more.tv is part of Rostelecom's Wink now)
    };
    /** Services matched by their whole name, where a part would catch another: "WOW Presents Plus", "Belas Artes à La Carte". */
    private static final Set<String> WHOLE_NAME = new HashSet<>(Arrays.asList("wow", "arte"));
    private static final Map<String, String> SERVICE_NAME = new HashMap<>();
    static {
        SERVICE_NAME.put("netflix", "Netflix");
        SERVICE_NAME.put("prime", "Prime Video");
        SERVICE_NAME.put("disney", "Disney+");
        SERVICE_NAME.put("hulu", "Hulu");
        SERVICE_NAME.put("paramount", "Paramount+");
        SERVICE_NAME.put("peacock", "Peacock");
        SERVICE_NAME.put("globoplay", "Globoplay");
        SERVICE_NAME.put("max", "Max");
        SERVICE_NAME.put("appletv", "Apple TV");
        SERVICE_NAME.put("hotstar", "JioHotstar");
        SERVICE_NAME.put("okko", "Okko");
        SERVICE_NAME.put("crunchyroll", "Crunchyroll");
        SERVICE_NAME.put("now", "NOW");
        SERVICE_NAME.put("oneplay", "Oneplay");
        SERVICE_NAME.put("ard", "ARD Mediathek");
        SERVICE_NAME.put("zdf", "ZDF");
        SERVICE_NAME.put("arte", "ARTE");
        SERVICE_NAME.put("joyn", "Joyn");
        SERVICE_NAME.put("rtl", "RTL+");
        SERVICE_NAME.put("wow", "WOW");
        SERVICE_NAME.put("magenta", "MagentaTV");
        SERVICE_NAME.put("kinopoisk", "Кинопоиск");
        SERVICE_NAME.put("premier", "Premier");
        SERVICE_NAME.put("amediateka", "Амедиатека");
        SERVICE_NAME.put("wink", "Wink");
        SERVICE_NAME.put("plex", "Plex");
        SERVICE_NAME.put("nuvio", "Nuvio");
    }
    /** Nuvio packages (Android TV release and Play Store build): when installed, all highlights open in Nuvio. */
    private static final String[] NUVIO_PKGS = {"com.nuvio.tv", "com.nuvio.app"};
    /** Country for "what streams where" (config.properties "tmdb_region", e.g. US, GB, BR). */
    static final String REGION = Place.region();
    /** The errors the settings say in words: TMDB lists none of the TV's apps in REGION, or the TV has none we know. */
    static final String NO_APPS = "none of the TV's streaming services are on TMDB";
    static final String NO_KNOWN_APPS = "none of the TV's streaming apps can give picks";

    private static Recs instance;

    static synchronized Recs get(Context c) {
        if (instance == null) instance = new Recs(c.getApplicationContext());
        return instance;
    }

    /** A narrow card's portrait and its shader: the shader holds the bitmap, so they leave together. */
    static final class Poster {
        final Bitmap bitmap;
        final BitmapShader shader;

        Poster(Bitmap bitmap) {
            this.bitmap = bitmap;
            shader = new BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        }
    }

    private static final class ImageTask implements Runnable, Comparable<ImageTask> {
        final int priority;
        final long seq;
        final Runnable task;

        ImageTask(int priority, long seq, Runnable task) {
            this.priority = priority;
            this.seq = seq;
            this.task = task;
        }

        @Override public void run() { task.run(); }

        @Override public int compareTo(ImageTask o) {
            int c = Integer.compare(priority, o.priority);
            return c != 0 ? c : Long.compare(seq, o.seq);
        }
    }

    private final Context context;
    private final SharedPreferences cache;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    /** Local disk image decoding only (priority 0 = visible tab, 1 = background tabs); never blocked by network I/O. */
    private final ExecutorService decodeIo;
    /** Network downloads for missing backdrops/posters, separated from local disk decoding. */
    private final ExecutorService downloadIo = Executors.newSingleThreadExecutor();
    private final ExecutorService watchIo = Executors.newSingleThreadExecutor();
    private final AtomicLong imageSeq = new AtomicLong();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Listener> listeners = new ArrayList<>();
    private final Map<String, Poster> posters = new LinkedHashMap<>();   // narrow-card portraits, same keys as images
    private final Map<String, Backdrop> images = new LinkedHashMap<>(16, 0.75f, true);   // this hour's, built and ready to draw
    private final java.util.Set<String> pending = new java.util.HashSet<>();
    private final java.util.Set<String> posterPending = new java.util.HashSet<>();
    private volatile List<Pick> picks = new ArrayList<>();
    private volatile List<Pick> watchingPicks = new ArrayList<>();
    private final Object watchLock = new Object();
    private final Map<String, Pick> watchCache = new HashMap<>();
    private final Set<String> watchPending = new HashSet<>();
    private final Set<String> watchMiss = new HashSet<>();
    private List<WatchNext.Item> watchSource = new ArrayList<>();
    private String watchCacheLang = "";
    private volatile int period = -1;
    private volatile long listAt;
    private volatile boolean fetching;
    private volatile String error = "";
    private volatile boolean light = true;     // light design: builds only the cards (all three tabs' cards fit in memory)
    private volatile long failedAt, watchFailedAt, keyStamp, linkRetryAt;
    private volatile String listLanguage = "";   // language used for the saved titles, genres and texts

    private Recs(Context c) {
        context = c;
        int decodeThreads = HomeApps.lowRam(c) ? 1 : 2;
        decodeIo = new ThreadPoolExecutor(decodeThreads, decodeThreads, 0L, TimeUnit.MILLISECONDS,
                new PriorityBlockingQueue<>());
        cache = c.getSharedPreferences("recs", Context.MODE_PRIVATE);
        if (cache.getInt("version", 0) != CACHE_VERSION) cache.edit().clear().putInt("version", CACHE_VERSION).apply();
        try {
            String saved = cache.getString("picks", null);
            if (saved != null) picks = parse(new JSONArray(saved));
            period = cache.getInt("period", -1);
            listAt = cache.getLong("listAt", 0);
            listLanguage = cache.getString("language", cache.getBoolean("english", false) ? "en" : "pt");
            keyStamp = cache.getLong("keyStamp", 0);
        } catch (Exception ignored) {
        }
        // Restore last Continue Watching items immediately so cold start opens on Continue with its images queued first.
        if (Prefs.topContent().equals(Prefs.TOP_PICKS) && WatchNext.allowed(c)) {
            List<WatchNext.Item> cached = WatchNext.cached(c);
            if (!cached.isEmpty()) setWatching(cached);
        }
        // Right after the TV starts, the first fetch runs before the Wi-Fi is up and fails, which would hold the old
        // picks for the 10 minutes after a failure: as soon as the network comes, try again.
        try {
            ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
            if (cm != null) cm.registerDefaultNetworkCallback(new ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(Network network) {
                    boolean retryPicks = failedAt != 0, retryWatch = watchFailedAt != 0;
                    if (!retryPicks && !retryWatch) return;
                    if (retryPicks) failedAt = 0;   // the next screen to show fetches at once
                    if (retryWatch) watchFailedAt = 0;
                    main.postDelayed(() -> {
                        if (listeners.isEmpty()) return;   // nothing showing: no downloads under another app
                        if (retryPicks) {
                            AppLog.w("recommendations: network up, fetching again");
                            refreshIfStale();
                        }
                        if (retryWatch) retryWatching();
                    }, 2000);   // the routes and DNS settle just after
                }
            });
        } catch (RuntimeException e) {
            AppLog.w("recommendations: no network callback: " + e.getMessage());
        }
        warmInitial();
    }

    /** Pre-warms the first screen's visible cards (Continue Watching when present, else Explore) from local disk. */
    void warmInitial() {
        List<Pick> list = !watchingPicks.isEmpty() ? watchingPicks : now(null);
        int limit = Math.min(3, list.size());
        for (int i = 0; i < limit; i++) {
            Pick p = list.get(i);
            if (p.backdrop != null && hasImage(p)) backdrop(p, true);
        }
    }

    /**
     * Waits briefly on cold start for the visible tab's already-cached disk images to finish decoding so the first
     * frame draws real art instead of gray cards. Never waits on network downloads.
     */
    void waitInitial(List<Pick> visible, long maxMs) {
        if (visible == null || visible.isEmpty() || maxMs <= 0) return;
        List<String> keys = new ArrayList<>(3);
        int limit = Math.min(3, visible.size());
        for (int i = 0; i < limit; i++) {
            Pick p = visible.get(i);
            if (p.backdrop != null && hasImage(p)) {
                backdrop(p, true);
                keys.add(p.backdrop);
            }
        }
        if (keys.isEmpty()) return;
        long deadline = SystemClock.uptimeMillis() + maxMs;
        synchronized (images) {
            while (true) {
                boolean waiting = false;
                for (String key : keys) {
                    if (!images.containsKey(key) && pending.contains(key)) {
                        waiting = true;
                        break;
                    }
                }
                if (!waiting) return;
                long left = deadline - SystemClock.uptimeMillis();
                if (left <= 0) return;
                try {
                    images.wait(left);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    void addListener(Listener l) { if (!listeners.contains(l)) listeners.add(l); }
    void removeListener(Listener l) { listeners.remove(l); }

    static boolean hasKey(Context c) {
        return !key().isEmpty();
    }

    private static volatile String cachedKey = "";
    private static volatile int keyVersion = -1;

    /**
     * The key given on the TV, else the one built in from config.properties ("" for neither). The home screen asks
     * while drawing: read again only when a setting changed (Prefs.version).
     */
    static String key() {
        int version = Prefs.version;
        if (version != keyVersion) {
            String given = Prefs.tmdbKey();
            cachedKey = given.isEmpty() ? Config.TMDB_KEY.trim() : given;
            keyVersion = version;
        }
        return cachedKey;
    }

    /**
     * A key as pasted (spaces, line breaks taken out), or "" when it can't be one: an API key (32 hex digits) or an API
     * Read Access Token (a JWT, "eyJ…").
     */
    static String cleanKey(String pasted) {
        String key = pasted == null ? "" : pasted.replaceAll("\\s+", "");
        return key.matches("[A-Za-z0-9._-]{16,1024}") ? key : "";
    }

    /** Asks TMDB whether a key works, before it's saved: null if it does, else why not, for the screen. Never logged. */
    static String checkKey(String key) {
        try {
            request("/configuration", key);
            return null;
        } catch (IOException e) {
            if (REJECTED.equals(e.getMessage())) return Ui.tr("TMDB refused this key.");
            return Ui.trf("Couldn't reach TMDB: {error}", "error", e.getMessage() == null ? e.toString() : e.getMessage());
        } catch (org.json.JSONException e) {
            return Ui.trf("Couldn't reach TMDB: {error}", "error", e.getMessage());
        } catch (RuntimeException e) {   // never out of KeyPage's thread (the watchdog counts it); the name only: no header value
            return Ui.trf("Couldn't reach TMDB: {error}", "error", e.getClass().getSimpleName());
        }
    }

    /** Last fetch, for the settings screen: {count, error, at}. Written by the home screen (another process). */
    static JSONObject status(Context c) {
        File f = new File(c.getFilesDir(), "recs-status.json");
        if (!f.exists() || !hasKey(c)) return new JSONObject();
        try (FileInputStream in = new FileInputStream(f)) {
            return new JSONObject(read(in));
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private void writeStatus() {
        try (FileOutputStream out = new FileOutputStream(new File(context.getFilesDir(), "recs-status.json"))) {
            out.write(new JSONObject().put("count", picks.size()).put("error", error).put("at", System.currentTimeMillis())
                    .toString().getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {
        }
    }

    String error() { return error; }

    static String periodLabel() {
        int p = period(System.currentTimeMillis());
        return p == MANHA ? Ui.tr("THIS MORNING") : p == TARDE ? Ui.tr("THIS AFTERNOON") : Ui.tr("TONIGHT");
    }

    private static int period(long now) {
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(now);
        int hour = cal.get(Calendar.HOUR_OF_DAY);
        return hour >= 5 && hour < 12 ? MANHA : hour >= 12 && hour < 18 ? TARDE : NOITE;
    }

    /** This hour's picks (the first is the featured one; the arrows switch to the others). */
    List<Pick> now() {
        return now(null);
    }

    /** This hour's picks, movies only ("movie") or shows only ("tv"); null = both (the home screen tabs). */
    List<Pick> now(String kind) {
        return nowFrom(picks, kind, true);
    }

    // MARK: - Continue Watching (WatchNext items enriched with TMDB art and metadata)

    private static final java.util.regex.Pattern IMDB_ID = java.util.regex.Pattern.compile("(?:^|[^a-zA-Z0-9])(tt\\d{6,10})(?:[^0-9]|$)");
    private static final java.util.regex.Pattern TMDB_ID = java.util.regex.Pattern.compile(
            "tmdb[/=:](movie|tv|series)[/=: ](\\d+)", java.util.regex.Pattern.CASE_INSENSITIVE);

    /** Current Continue Watching cards (up to WatchNext.MAX), enriched with TMDB when matched. */
    List<Pick> watching() {
        return watchingPicks;
    }

    /** Updates the WatchNext items and resolves any uncached titles on TMDB in the background. */
    void setWatching(List<WatchNext.Item> items) {
        List<WatchNext.Item> src = new ArrayList<>();
        if (items != null) {
            for (int i = 0; i < items.size() && i < WatchNext.MAX; i++) src.add(items.get(i));
        }
        List<Pick> built;
        List<WatchNext.Item> toFetch = new ArrayList<>();
        List<String> toFetchKeys = new ArrayList<>();
        synchronized (watchLock) {
            if (!Ui.language.equals(watchCacheLang)) {
                watchCache.clear();
                watchMiss.clear();
                watchCacheLang = Ui.language;
            }
            watchSource = src;
            built = buildWatchingLocked(src, toFetch, toFetchKeys);
        }
        watchingPicks = built;
        for (Pick p : built) if (p.backdrop != null) backdrop(p, true);
        for (int i = 0; i < toFetch.size(); i++) {
            final WatchNext.Item item = toFetch.get(i);
            final String lookupKey = toFetchKeys.get(i);
            watchIo.execute(() -> enrichWatch(item, lookupKey));
        }
    }

    /** Retries Continue Watching TMDB lookups and missing images once the network comes up after boot. */
    private void retryWatching() {
        List<WatchNext.Item> src;
        synchronized (watchLock) {
            src = new ArrayList<>(watchSource);
        }
        if (!src.isEmpty()) setWatching(src);
    }

    private List<Pick> buildWatchingLocked(List<WatchNext.Item> src, List<WatchNext.Item> toFetch, List<String> toFetchKeys) {
        List<Pick> out = new ArrayList<>(src.size());
        boolean canLookup = hasKey(context);
        for (WatchNext.Item it : src) {
            String lookupKey = watchLookupKey(it);
            Pick cached = watchCache.get(lookupKey);
            if (cached == null) {
                cached = loadWatchCached(lookupKey);
                if (cached != null) watchCache.put(lookupKey, cached);
            }
            if (cached != null) {
                out.add(attachWatch(cached, it));
            } else {
                Pick fallback = new Pick();
                fallback.title = it.title;
                fallback.meta = it.app == null ? "" : it.app;
                fallback.app = it.app;
                fallback.pkg = it.pkg;
                fallback.watch = it;
                fallback.detailed = true;
                out.add(fallback);
                if (canLookup && !watchMiss.contains(lookupKey) && watchPending.add(lookupKey)) {
                    toFetch.add(it);
                    toFetchKeys.add(lookupKey);
                }
            }
        }
        return out;
    }

    private static Pick attachWatch(Pick template, WatchNext.Item it) {
        Pick p = template.copy();
        p.watch = it;
        p.pkg = it.pkg;
        p.app = it.app;
        if (it.app != null && !it.app.isEmpty()) {
            p.meta = p.meta == null || p.meta.isEmpty() ? it.app : p.meta + " · " + it.app;
        }
        return p;
    }

    private static String watchLookupKey(WatchNext.Item it) {
        String imdb = findImdb(it);
        if (imdb != null) return lang() + "|" + imdb;
        String[] tmdb = findTmdb(it);
        if (tmdb != null) return lang() + "|" + tmdb[0] + ":" + tmdb[1];
        String kind = it.isTv() ? "tv" : it.isMovie() ? "movie" : "any";
        return lang() + "|" + kind + ":" + cleanWatchTitle(it.title).toLowerCase(Locale.ROOT);
    }

    private static String findImdb(WatchNext.Item it) {
        for (String s : new String[] {it.intent, it.providerId}) {
            if (s == null || s.isEmpty()) continue;
            java.util.regex.Matcher m = IMDB_ID.matcher(s);
            if (m.find()) return m.group(1);
        }
        return null;
    }

    private static String[] findTmdb(WatchNext.Item it) {
        for (String s : new String[] {it.intent, it.providerId}) {
            if (s == null || s.isEmpty()) continue;
            java.util.regex.Matcher m = TMDB_ID.matcher(s);
            if (m.find()) {
                String k = "series".equalsIgnoreCase(m.group(1)) ? "tv" : m.group(1).toLowerCase(Locale.ROOT);
                return new String[] {k, m.group(2)};
            }
        }
        return null;
    }

    private static String cleanWatchTitle(String raw) {
        if (raw == null) return "";
        // Strip trailing episode codes apps sometimes append to the title ("Show - S01E02", "Show S1 E2").
        String s = raw.replaceAll("\\s*[-:·]?\\s*[SsTt]\\d{1,2}\\s*[EeXx]\\d{1,3}.*$", "").trim();
        return s.isEmpty() ? raw.trim() : s;
    }

    private void enrichWatch(WatchNext.Item it, String lookupKey) {
        Pick resolved = null;
        boolean networkError = false;
        try {
            resolved = resolveWatchOnTmdb(it);
            if (resolved != null && resolved.backdrop != null) {
                download(resolved);
                decodeLocal(resolved, false);   // decode before exposing so the card swaps straight from fallback to TMDB art
            }
        } catch (IOException e) {
            networkError = true;
            watchFailedAt = System.currentTimeMillis();
            AppLog.w("continue watching TMDB: " + e.getMessage());
        } catch (Exception e) {
            AppLog.w("continue watching TMDB: " + e.getMessage());
        }
        List<Pick> updated = null;
        synchronized (watchLock) {
            watchPending.remove(lookupKey);
            if (resolved != null) {
                watchCache.put(lookupKey, resolved);
                saveWatchCached(lookupKey, resolved);
            } else if (!networkError) {
                watchMiss.add(lookupKey);
            }
            if (resolved != null) {
                updated = buildWatchingLocked(watchSource, new ArrayList<>(), new ArrayList<>());
            }
        }
        if (updated != null) {
            watchingPicks = updated;
            for (Pick p : updated) if (p.backdrop != null) backdrop(p, true);
            notifyListeners();
        }
    }

    private Pick resolveWatchOnTmdb(WatchNext.Item it) throws Exception {
        String kind = null;
        int id = 0;
        String imdb = findImdb(it);
        if (imdb != null) {
            JSONObject found = get("/find/" + imdb + "?external_source=imdb_id&language=" + lang());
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
            String query = cleanWatchTitle(it.title);
            if (query.isEmpty()) return null;
            String q = URLEncoder.encode(query, "UTF-8");
            if (it.isTv()) {
                id = firstResultId(get("/search/tv?query=" + q + "&language=" + lang() + "&include_adult=false").optJSONArray("results"));
                if (id > 0) kind = "tv";
            } else if (it.isMovie()) {
                id = firstResultId(get("/search/movie?query=" + q + "&language=" + lang() + "&include_adult=false").optJSONArray("results"));
                if (id > 0) kind = "movie";
            }
            if (id <= 0) {
                JSONArray multi = get("/search/multi?query=" + q + "&language=" + lang() + "&include_adult=false").optJSONArray("results");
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
        JSONObject o = get("/" + kind + "/" + id + "?language=" + lang()
                + "&append_to_response=images&include_image_language=null," + Ui.language.replaceAll("-.*", "") + ",en");
        Pick p = new Pick();
        p.id = id;
        p.kind = kind;
        p.title = title(p, o);
        String best = bestBackdrop(o.optJSONObject("images"));
        String back = best != null ? best : o.optString("backdrop_path", "");
        p.backdrop = back.isEmpty() || "null".equals(back) ? null : back;
        String poster = o.optString("poster_path", "");
        p.poster = poster.isEmpty() || "null".equals(poster) ? "" : poster;
        List<String> parts = new ArrayList<>();
        if (kind.equals("tv")) parts.add(Ui.tr("Series"));
        JSONArray genres = o.optJSONArray("genres");
        if (genres != null && genres.length() > 0) parts.add(genre(genres.getJSONObject(0).optString("name")));
        String length = kind.equals("movie") ? runtime(o.optInt("runtime")) : seasons(o.optInt("number_of_seasons"));
        if (length != null) parts.add(length);
        p.meta = String.join(" · ", parts);
        p.detailed = true;
        return p;
    }

    private static int firstResultId(JSONArray results) {
        if (results == null || results.length() == 0) return 0;
        JSONObject first = results.optJSONObject(0);
        return first == null ? 0 : first.optInt("id");
    }

    private Pick loadWatchCached(String lookupKey) {
        String raw = cache.getString("cw:" + lookupKey, null);
        if (raw == null || raw.isEmpty()) return null;
        try {
            JSONObject o = new JSONObject(raw);
            Pick p = new Pick();
            p.id = o.optInt("id");
            p.kind = o.optString("kind");
            p.title = o.optString("title");
            String back = o.optString("backdrop", "");
            p.backdrop = back.isEmpty() ? null : back;
            p.poster = o.optString("poster", "");
            p.meta = o.optString("meta", "");
            p.detailed = true;
            return p.title.isEmpty() ? null : p;
        } catch (Exception e) {
            return null;
        }
    }

    private void saveWatchCached(String lookupKey, Pick p) {
        try {
            JSONObject o = new JSONObject()
                    .put("id", p.id)
                    .put("kind", p.kind)
                    .put("title", p.title)
                    .put("backdrop", p.backdrop == null ? "" : p.backdrop)
                    .put("poster", p.poster == null ? "" : p.poster)
                    .put("meta", p.meta == null ? "" : p.meta);
            SharedPreferences.Editor e = cache.edit().putString("cw:" + lookupKey, o.toString());
            // Keep the cache bounded so old Continue Watching lookups don't accumulate forever.
            int cwCount = 0;
            for (String k : cache.getAll().keySet()) if (k.startsWith("cw:")) cwCount++;
            if (cwCount > 30) {
                for (String k : cache.getAll().keySet()) {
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

    private static List<Pick> copyPicks(List<Pick> src) {
        List<Pick> out = new ArrayList<>(src.size());
        for (Pick p : src) out.add(p.copy());
        return out;
    }

    /**
     * Picks for this hour from `source`. When `onlyReady` is true (for the UI), only returns picks whose details and
     * backdrop file are already on disk, so the screen never shows empty metadata or blank cards while a refresh runs.
     */
    private List<Pick> nowFrom(List<Pick> source, String kind, boolean onlyReady) {
        List<Pick> list = new ArrayList<>();
        if (!hasKey(context)) return list;    // no TMDB key: no recommendations
        boolean hasNuvio = nuvioPkg(context) != null;
        Map<String, Boolean> have = new HashMap<>();   // one look per app, not per title (this runs every 15 s)
        for (Pick p : source) {
            if ((kind == null || kind.equals(p.kind)) && (!onlyReady || (p.detailed && hasImage(p)))
                    && (!p.detailed || (p.pkg != null && ((hasNuvio && p.id > 0) || (!"nuvio".equals(p.app) && have.computeIfAbsent(p.pkg, this::installed)))))) list.add(p);   // app missing or switched off: skip
        }
        if (list.isEmpty()) return list;
        long hour = System.currentTimeMillis() / 3600_000L;
        // Prefs.cards() per hour, never two from the same franchise ("Law & Order" and "Law & Order: Special…").
        List<Pick> out = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        int cards = Prefs.cards();
        boolean plex = false;
        for (int i = 0; i < list.size() && out.size() < cards; i++) {
            Pick p = list.get((int) ((hour * cards + i) % list.size()));
            if (p.id < 0 && plex) continue;   // a Plex title is the surprise: one per tab, not the movie and the show together
            if (seen.add(franchise(p.title))) {
                out.add(p);
                plex |= p.id < 0;
            }
        }
        return out;
    }

    /** "Law & Order: Special Victims Unit" → "law & order" (what comes before ":" or " - "). */
    private static String franchise(String title) {
        String t = title == null ? "" : title.toLowerCase(Locale.ROOT);
        int cut = t.indexOf(':');
        if (cut < 0) cut = t.indexOf(" - ");
        return (cut > 0 ? t.substring(0, cut) : t).trim();
    }

    /** Name of the service the pick is on ("Netflix"), or empty. */
    static String serviceName(Pick p) {
        return p == null || p.app == null ? "" : SERVICE_NAME.get(p.app);
    }

    /** Installed Nuvio package ("com.nuvio.tv" or "com.nuvio.app"), or null when Nuvio is not installed. */
    static String nuvioPkg(Context c) {
        android.content.pm.PackageManager pm = c.getPackageManager();
        for (String pkg : NUVIO_PKGS) if (HomeApps.launchIntent(pm, pkg) != null) return pkg;
        return null;
    }

    /** Deep link that opens the pick's movie or series details in Nuvio. */
    static String nuvioLink(Pick p) {
        if (p == null || p.id <= 0) return null;
        boolean tv = "tv".equals(p.kind);
        if (p.imdb != null && !p.imdb.isEmpty()) return "nuvio://" + (tv ? "series" : "movie") + "/" + p.imdb;
        return "nuvio://tmdb/" + (tv ? "tv" : "movie") + "/" + p.id;
    }

    /** Whether the pick can open an app right now (Nuvio when installed for TMDB titles, else its streaming app). */
    static boolean canOpen(Context c, Pick p) {
        if (p == null || p.photo != null || p.pkg == null) return false;
        return (p.id > 0 && nuvioPkg(c) != null) || !"nuvio".equals(p.app);
    }

    /** Name of the app that opens the pick right now ("Nuvio" when Nuvio is installed, else the streaming service). */
    static String targetName(Context c, Pick p) {
        if (p == null) return "";
        if (p.id > 0 && nuvioPkg(c) != null) return "Nuvio";
        return serviceName(p);
    }

    /** Item to open when a highlight is selected: Nuvio when installed, else the corresponding streaming service. */
    static HomeApps.Item openItem(Context c, Pick p) {
        if (!canOpen(c, p)) return null;
        if (p.id > 0) {
            String nuvio = nuvioPkg(c);
            if (nuvio != null) return HomeApps.app(nuvio, "Nuvio", nuvioLink(p));
        }
        return HomeApps.app(p.pkg, serviceName(p), p.link);
    }

    /** The pick's ready backdrop (or null: builds it in the background and notifies when it's ready). */
    Backdrop backdrop(Pick p) {
        return backdrop(p, false);
    }

    /** Same as {@link #backdrop(Pick)}, putting visible-tab decodes ahead of background tabs. */
    Backdrop backdrop(Pick p, boolean highPriority) {
        if (p == null || p.backdrop == null) return null;
        final String key = p.backdrop;    // the details may swap the image midway
        synchronized (images) {
            Backdrop b = images.get(key);
            if (b != null) return b;
            if (!pending.add(key)) return null;
        }
        final int prio = highPriority ? 0 : 1;
        if (hasImage(p)) {
            decodeIo.execute(new ImageTask(prio, imageSeq.incrementAndGet(), () -> {
                try {
                    decodeLocal(p, true);
                } finally {
                    synchronized (images) {
                        pending.remove(key);
                        images.notifyAll();
                    }
                }
            }));
        } else {
            downloadIo.execute(() -> {
                boolean downloaded = false;
                try {
                    download(p);
                    downloaded = true;
                } catch (IOException | RuntimeException e) {
                    if (p.watch != null) watchFailedAt = System.currentTimeMillis();
                    AppLog.w("recommendation image: " + e.getMessage());
                }
                if (!downloaded) {
                    synchronized (images) {
                        pending.remove(key);
                        images.notifyAll();
                    }
                    return;
                }
                decodeIo.execute(new ImageTask(prio, imageSeq.incrementAndGet(), () -> {
                    try {
                        decodeLocal(p, true);
                    } finally {
                        synchronized (images) {
                            pending.remove(key);
                            images.notifyAll();
                        }
                    }
                }));
            });
        }
        return null;
    }

    private boolean hasImage(Pick p) {
        return p.backdrop != null && imageFile(p).exists();
    }

    private File imageFile(Pick p) {
        return new File(new File(context.getCacheDir(), "recs"), p.backdrop.replace("/", ""));
    }

    /** With a key: fetches the list if stale or the time of day (morning/afternoon/night) changed; then the details. */
    void refreshIfStale() {
        if (!hasKey(context) || fetching) return;
        long now = System.currentTimeMillis();
        long stamp = sourceStamp();   // a new key, country, animation choice or installed streaming-app set refetches
        boolean newKey = stamp != keyStamp;
        long sinceFail = now - failedAt;    // negative = the clock went back: don't wait
        if (!newKey && failedAt != 0 && sinceFail >= 0 && sinceFail < 10 * 60_000L) return;
        int p = period(now);
        boolean stale = newKey || p != period || now - listAt > LIST_EVERY || now < listAt || picks.isEmpty()
                || !listLanguage.equals(Ui.language);
        boolean missing = false;
        for (Pick pick : wantedFrom(picks, false)) missing |= !pick.detailed || !hasImage(pick) || needsLink(pick);
        for (Pick pick : picks) missing |= !pick.detailed || (pick.pkg != null && !hasImage(pick));
        if (!stale && !missing) return;
        keyStamp = stamp;
        fetching = true;
        io.execute(() -> {
            boolean notified = false;
            try {
                List<Pick> staged = stale ? fetchList() : copyPicks(picks);
                // One failing title doesn't stop the others; whatever has no app on the TV is not downloaded.
                int failures = 0, tried = 0;
                String last = "";
                java.util.Set<String> attempted = new java.util.HashSet<>();
                for (int pass = 0; pass < 3; pass++) {
                    boolean more = false;
                    for (Pick pick : wantedFrom(staged, false)) {
                        if (!attempted.add(key(pick))) continue;
                        more = true;
                        tried++;
                        try {
                            if (!pick.detailed) fetchDetails(pick);
                            if (pick.pkg != null) {
                                download(pick);
                                decodeLocal(pick, false);
                            }
                        } catch (Exception e) {
                            failures++;
                            last = e.getMessage() == null ? e.toString() : e.getMessage();
                        }
                        findLink(pick);
                    }
                    if (!more) break;
                }
                if (tried > 0 && failures == tried) throw new IOException(last);
                picks = staged;
                if (stale) {
                    period = p;
                    listAt = System.currentTimeMillis();
                    listLanguage = Ui.language;
                }
                retainActiveImages();
                save();
                error = "";
                failedAt = 0;
                writeStatus();
                notifyListeners();
                notified = true;
                // Complete the remaining items in the background so future hours already have their details and images on disk.
                List<Pick> rest = copyPicks(picks);
                boolean updatedRest = false;
                for (Pick pick : rest) {
                    if (!pick.detailed || (pick.pkg != null && !hasImage(pick))) {
                        try {
                            if (!pick.detailed) fetchDetails(pick);
                            if (pick.pkg != null) download(pick);
                            updatedRest = true;
                        } catch (Exception ignored) {
                        }
                    }
                }
                if (updatedRest) {
                    picks = rest;
                    save();
                    notifyListeners();
                }
            } catch (Exception e) {
                error = e.getMessage() == null ? e.toString() : e.getMessage();
                failedAt = System.currentTimeMillis();
                AppLog.w("recommendations: " + error);
            } finally {
                fetching = false;
                writeStatus();
                if (!notified) notifyListeners();
            }
        });
    }

    private void retainActiveImages() {
        java.util.Set<String> active = new java.util.HashSet<>();
        for (Pick p : watchingPicks) if (p.backdrop != null) active.add(p.backdrop);
        for (Pick p : wanted()) if (p.backdrop != null) active.add(p.backdrop);
        synchronized (images) {
            int limit = light ? Math.max(active.size(), Prefs.cards() + 10) : 4;
            java.util.Iterator<String> it = images.keySet().iterator();
            while (images.size() > limit && it.hasNext()) {
                if (!active.contains(it.next())) it.remove();
            }
            posters.keySet().retainAll(images.keySet());
        }
    }

    /** Home screen design: the ready images are rebuilt for it (the light design uses cards, not the whole photo). */
    void setLight(boolean value) {
        if (value == light) return;
        light = value;
        synchronized (images) {
            images.clear();
            posters.clear();
        }
    }

    /**
     * Screensaver: the picks with an app on the TV and an image already on disk, starting with this hour's (the
     * featured one first), never two from the same franchise.
     */
    List<Pick> showcase() {
        List<Pick> out = new ArrayList<>();
        if (!hasKey(context)) return out;
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (Pick p : wanted()) if (hasImage(p) && seen.add(franchise(p.title))) out.add(p);
        boolean hasNuvio = nuvioPkg(context) != null;
        Map<String, Boolean> have = new HashMap<>();
        for (Pick p : picks) {
            if (p.detailed && p.pkg != null && ((hasNuvio && p.id > 0) || (!"nuvio".equals(p.app) && have.computeIfAbsent(p.pkg, this::installed)))
                    && hasImage(p) && seen.add(franchise(p.title))) out.add(p);
        }
        return out;
    }

    /** The pick's original image if it's already on disk (the screensaver loads it in its own way), or null. */
    File readyImage(Pick p) {
        return hasImage(p) ? imageFile(p) : null;
    }

    /**
     * While the screensaver is showing: details and image for every pick in the list (not just this hour's), one at a
     * time in the background, so it has more photos. Not used otherwise.
     */
    void prefetchAll() {
        if (!hasKey(context) || fetching) return;
        long sinceFail = System.currentTimeMillis() - failedAt;
        if (failedAt != 0 && sinceFail >= 0 && sinceFail < 10 * 60_000L) return;
        List<Pick> todo = new ArrayList<>();
        for (Pick p : picks) if (!p.detailed || (p.pkg != null && !hasImage(p))) todo.add(p);
        if (todo.isEmpty()) return;
        fetching = true;
        io.execute(() -> {
            int failures = 0;
            String last = "";
            try {
                // One failing title (gone from TMDB, an image that won't download) doesn't stop the others.
                for (Pick p : todo) {
                    try {
                        if (!p.detailed) fetchDetails(p);
                        if (p.pkg != null) download(p);
                    } catch (Exception e) {
                        failures++;
                        last = e.getMessage() == null ? e.toString() : e.getMessage();
                    }
                }
                save();
                if (failures == todo.size()) {
                    error = last;
                    failedAt = System.currentTimeMillis();
                    AppLog.w("recommendations (screensaver): " + last);
                }
            } finally {
                fetching = false;
                notifyListeners();
            }
        });
    }

    /** This hour's picks for the three tabs (Explore, Movies, Shows), without repeats. */
    List<Pick> wanted() {
        return wantedFrom(picks, true);
    }

    private List<Pick> wantedFrom(List<Pick> source, boolean onlyReady) {
        List<Pick> out = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (String kind : new String[] {null, "movie", "tv"}) {
            for (Pick p : nowFrom(source, kind, onlyReady)) if (seen.add(key(p))) out.add(p);
        }
        return out;
    }

    /** Movies and shows are numbered separately on TMDB: a pick is identified by type + number. */
    static String key(Pick p) {
        return p.kind + ":" + p.id;
    }

    private void notifyListeners() {
        main.post(() -> { for (Listener l : new ArrayList<>(listeners)) l.onRecs(); });
    }

    // MARK: - TMDB

    private List<Pick> fetchList() throws Exception {
        // None of the services we know is on the TV (or hide_services hides them all): no region would change that.
        String nuvio = nuvioPkg(context);
        boolean any = nuvio != null;
        for (String[] s : SERVICES) any |= installed(s[2]);
        if (!any) throw new IOException(NO_KNOWN_APPS);
        // The services the TV has, by their TMDB ids in your region.
        Map<Integer, String[]> services = new HashMap<>();
        JSONArray providers = get("/watch/providers/movie?language=" + lang() + "&watch_region=" + REGION).getJSONArray("results");
        for (int i = 0; i < providers.length(); i++) {
            JSONObject o = providers.getJSONObject(i);
            String[] s = service(o.optString("provider_name"), o.optInt("provider_id"));
            if (s != null && installed(s[2])) services.put(o.getInt("provider_id"), s);
        }
        if (services.isEmpty() && nuvio == null) throw new IOException(NO_APPS);
        StringBuilder ids = new StringBuilder();
        for (int id : services.keySet()) ids.append(ids.length() == 0 ? "" : "|").append(id);
        String common = "&language=" + lang() + "&watch_region=" + REGION
                + "&with_watch_monetization_types=" + (nuvio != null ? URLEncoder.encode("flatrate|rent|free|ads", "UTF-8") : "flatrate")
                + "&include_adult=false&sort_by=popularity.desc"
                + (nuvio == null ? "&with_watch_providers=" + URLEncoder.encode(ids.toString(), "UTF-8") : "")
                + (Config.HIDE_ANIMATION ? "&without_genres=" + ANIMATION : "");
        // 1. Trending this week (TMDB goes by what people are watching and searching for right now), only what is
        //    on one of the TV's services (or already available on streaming/rental when Nuvio is installed).
        List<Pick> hotMovies = new ArrayList<>(), hotShows = new ArrayList<>();
        for (String kind : new String[] {"movie", "tv"}) {
            JSONArray hot = get("/trending/" + kind + "/week?language=" + lang()).getJSONArray("results");
            List<Pick> candidates = new ArrayList<>();
            for (int i = 0; i < hot.length() && i < 20; i++) add(candidates, hot.getJSONObject(i), kind);
            for (Pick pick : candidates) {
                try {
                    fetchDetails(pick);
                } catch (Exception e) {
                    continue;
                }
                if (pick.pkg != null) (kind.equals("movie") ? hotMovies : hotShows).add(pick);
            }
        }
        // 2. Recent releases on the TV's services (or any streaming/rental when Nuvio is installed): movies from the
        //    past year and shows with a new episode in the past 3 months.
        JSONArray movies = get("/discover/movie?vote_count.gte=30&primary_release_date.gte=" + day(-365)
                + "&primary_release_date.lte=" + day(0) + common).getJSONArray("results");
        JSONArray shows = get("/discover/tv?vote_count.gte=20&first_air_date.lte=" + day(0)
                + "&air_date.gte=" + day(-90) + "&air_date.lte=" + day(0) + common).getJSONArray("results");
        List<Pick> newMovies = new ArrayList<>(), newShows = new ArrayList<>();
        for (int i = 0; i < movies.length(); i++) add(newMovies, movies.getJSONObject(i), "movie");
        for (int i = 0; i < shows.length(); i++) add(newShows, shows.getJSONObject(i), "tv");
        // One title of your Plex library per kind (one of the newest 8, another each time the list is made) among the
        // trending ones: a surprise, not half the row. Its images come now, so a server that sleeps later leaves no gray card.
        if (plexOn()) {
            try {
                long turn = System.currentTimeMillis() / 3600_000L;
                hotMovies = interleave(hotMovies, withImages(oneOf(plexPicks("movie"), (int) turn)));
                hotShows = interleave(hotShows, withImages(oneOf(plexPicks("tv"), (int) turn)));
            } catch (Exception e) {
                AppLog.w("plex: " + e);
            }
        } else if (!Config.PLEX_URL.trim().isEmpty()) {
            AppLog.w("plex: plex_url must be an https://….plex.direct address (and plex_token set): ignored");
        }
        // Trending first, then the new releases; movies and shows alternating, without repeats, up to 24.
        List<Pick> list = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        alternate(list, seen, hotMovies, hotShows, 24);
        alternate(list, seen, newMovies, newShows, 24);
        if (list.isEmpty()) throw new IOException("TMDB returned no recommendations");
        return list;
    }

    /** Language of titles and genres (TMDB's "fr-FR", "zh-CN"…); the services come from the region. */
    private static String lang() {
        String lang = Ui.language;
        if (lang.equals("en")) return "en-US";
        if (lang.equals("pt")) return "pt-BR";
        if (lang.equals("es")) return "ES".equals(java.util.Locale.getDefault().getCountry()) ? "es-ES" : "es-MX";
        if (lang.equals("de")) return "de-DE";   // TMDB's de-AT and de-CH have few translations of their own
        if (lang.indexOf('-') > 0) return lang;
        return lang + "-" + Ui.locale().getCountry();
    }

    /** A list of just one of `list`, the one this hour's period points at (empty for an empty list). */
    private static List<Pick> oneOf(List<Pick> list, int period) {
        List<Pick> out = new ArrayList<>();
        if (!list.isEmpty()) out.add(list.get(Math.floorMod(period, list.size())));
        return out;
    }

    /** The picks whose backdrop could be downloaded (the poster is a bonus: without it the card crops the backdrop). */
    private List<Pick> withImages(List<Pick> list) {
        List<Pick> out = new ArrayList<>();
        for (Pick pick : list) {
            try {
                download(pick);
                out.add(pick);
            } catch (IOException e) {
                AppLog.w("plex image: " + e.getMessage());
            }
        }
        return out;
    }

    private static List<Pick> interleave(List<Pick> a, List<Pick> b) {
        List<Pick> out = new ArrayList<>();
        for (int i = 0; i < Math.max(a.size(), b.size()); i++) {
            if (i < a.size()) out.add(a.get(i));
            if (i < b.size()) out.add(b.get(i));
        }
        return out;
    }

    private static void alternate(List<Pick> out, java.util.Set<String> seen, List<Pick> a, List<Pick> b, int max) {
        for (int i = 0; i < Math.max(a.size(), b.size()) && out.size() < max; i++) {
            if (i < a.size() && seen.add(key(a.get(i)))) out.add(a.get(i));
            if (i < b.size() && out.size() < max && seen.add(key(b.get(i)))) out.add(b.get(i));
        }
    }

    /** The date `offset` days from today, as "2026-10-19" (negative = in the past). */
    private static String day(int offset) {
        Calendar cal = Calendar.getInstance();
        cal.add(Calendar.DAY_OF_YEAR, offset);
        return String.format(Locale.US, "%04d-%02d-%02d", cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH));
    }

    private static void add(List<Pick> list, JSONObject o, String kind) {
        String backdrop = o.optString("backdrop_path", "");
        if (backdrop.isEmpty() || "null".equals(backdrop)) return;
        String date = o.optString(kind.equals("movie") ? "release_date" : "first_air_date", "");
        if (date.isEmpty() || date.compareTo(day(0)) > 0) return;
        if (Config.HIDE_ANIMATION && animated(o)) return;
        Pick p = new Pick();
        p.id = o.optInt("id");
        p.kind = kind;
        p.title = o.optString(kind.equals("movie") ? "title" : "name");
        p.backdrop = backdrop;
        p.poster = o.isNull("poster_path") ? "" : o.optString("poster_path");
        list.add(p);
    }

    private static boolean animated(JSONObject o) {
        JSONArray genres = o.optJSONArray("genre_ids");
        for (int i = 0; genres != null && i < genres.length(); i++) if (genres.optInt(i) == ANIMATION) return true;
        return false;
    }

    private static String runtime(int minutes) {
        if (minutes <= 0) return null;
        return minutes >= 60 ? Ui.trf("{h}h {m}m", "h", minutes / 60, "m", minutes % 60) : Ui.trf("{m}m", "m", minutes);
    }

    private static String seasons(int n) {
        return n <= 0 ? null : Ui.plural("plural|one:{n} season|other:{n} seasons", n);
    }

    /** Whether TMDB lists any streaming ("flatrate", "free", "ads") or rental ("rent") option in the region. */
    private static boolean hasStreamOrRent(JSONObject region) {
        if (region == null) return false;
        for (String k : new String[] {"flatrate", "rent", "free", "ads"}) {
            JSONArray a = region.optJSONArray(k);
            if (a != null && a.length() > 0) return true;
        }
        return false;
    }

    /** Genre, runtime (or seasons) and the service it's on, among the ones the TV has. */
    private void fetchDetails(Pick p) throws Exception {
        JSONObject o = get("/" + p.kind + "/" + p.id
                + "?language=" + lang() + "&append_to_response=watch/providers,images,external_ids&include_image_language=null," + Ui.language.replaceAll("-.*", "") + ",en");
        p.title = title(p, o);
        JSONObject ext = o.optJSONObject("external_ids");
        String imdb = ext != null ? ext.optString("imdb_id", "") : o.optString("imdb_id", "");
        if (imdb.startsWith("tt")) p.imdb = imdb;
        String poster = o.optString("poster_path", "");
        if (!poster.isEmpty() && !"null".equals(poster)) p.poster = poster;
        String best = bestBackdrop(o.optJSONObject("images"));
        if (best != null) p.backdrop = best;
        List<String> parts = new ArrayList<>();
        JSONArray genres = o.optJSONArray("genres");
        if (p.kind.equals("tv")) parts.add(Ui.tr("Series"));
        if (genres != null && genres.length() > 0) {
            String name = genres.getJSONObject(0).optString("name");
            parts.add(genre(name));
        }
        String length = p.kind.equals("movie") ? runtime(o.optInt("runtime")) : seasons(o.optInt("number_of_seasons"));
        if (length != null) parts.add(length);
        String date = o.optString(p.kind.equals("movie") ? "release_date" : "first_air_date", "");
        boolean released = !date.isEmpty() && date.compareTo(day(0)) <= 0
                && (!p.kind.equals("movie") || "Released".equals(o.optString("status", "Released")));
        JSONObject wp = o.optJSONObject("watch/providers");
        JSONObject br = wp == null ? null : wp.optJSONObject("results") == null ? null : wp.optJSONObject("results").optJSONObject(REGION);
        JSONArray flat = br == null ? null : br.optJSONArray("flatrate");
        if (released) {
            for (int i = 0; flat != null && i < flat.length() && p.app == null; i++) {
                String[] s = service(flat.getJSONObject(i).optString("provider_name"), flat.getJSONObject(i).optInt("provider_id"));
                if (s != null && installed(s[2])) {
                    p.app = s[1];
                    p.pkg = s[2];
                }
            }
            if (p.app == null && hasStreamOrRent(br)) {
                String nuvio = nuvioPkg(context);
                if (nuvio != null) {
                    p.app = "nuvio";
                    p.pkg = nuvio;
                }
            }
        }
        if (p.app != null) parts.add(SERVICE_NAME.get(p.app));
        p.meta = String.join(" · ", parts);
        p.detailed = true;
    }

    /**
     * Without a title in the TV's language TMDB answers with the original one, so a Korean series on a German TV reads
     * "닥터X: 하얀 마피아의 시대". Then the English title, when TMDB has one (one more request, only for those).
     */
    private String title(Pick p, JSONObject o) {
        String field = p.kind.equals("movie") ? "title" : "name";
        String own = o.optString(field, p.title);
        String original = o.optString("original_language");
        String lang = Ui.language.replaceAll("-.*", "");   // TMDB's original_language has no country: "zh", not "zh-CN"
        if (lang.equals("en") || own.isEmpty() || !own.equals(o.optString("original_" + field))
                || lang.equals(original) || "en".equals(original)) return own;
        try {
            String english = get("/" + p.kind + "/" + p.id + "?language=en-US").optString(field);
            return english.isEmpty() ? own : english;
        } catch (Exception e) {
            return own;
        }
    }

    /** TV genres that TMDB returns in English even in other languages (pt-BR, es, de…). */
    private static String genre(String name) {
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

    /**
     * The title's best backdrop: no text written over it (our own text goes on top of it), the closest to 1920 wide
     * (larger only costs download, disk and decoding) and, on a tie, the highest rated.
     */
    private static String bestBackdrop(JSONObject images) {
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

    /** The SERVICES row for a TMDB name: the installed one first, when a service has more than one package. */
    private String[] service(String name, int providerId) {
        String n = name.toLowerCase(Locale.ROOT);
        String[] first = null;
        // "HBO Max Amazon Channel", "Apple TV Amazon Channel"...: a subscription sold inside another app, not this one.
        if (n.contains(" channel")) return null;
        for (String[] s : SERVICES) {
            // Apple TV: only the streaming service (TMDB provider 350); provider 2 is the Apple TV Store (rent or buy).
            if (s[1].equals("appletv") && providerId != 350) continue;
            if (!(s[0].equals("max") ? n.matches(".*\\bmax\\b.*") : WHOLE_NAME.contains(s[0]) ? n.equals(s[0]) : n.contains(s[0]))) continue;
            if (installed(s[2])) return s;
            if (first == null) first = s;
        }
        return first;
    }

    /** The streaming services whose app is on this TV, as {key, name}, for Home Settings (Picks from). */
    static List<String[]> installedServices(Context c) {
        List<String[]> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String[] s : SERVICES) {
            if (HomeApps.launchIntent(c.getPackageManager(), s[2]) != null && seen.add(s[1])) out.add(new String[] {s[1], SERVICE_NAME.get(s[1])});
        }
        return out;
    }

    /**
     * The service's app is on the TV, and the person hasn't switched the service off (Home Settings > Picks from; the
     * hide_services line of config.properties is where those switches start: an app the TV ships without a subscription).
     */
    private boolean installed(String pkg) {
        for (String[] s : SERVICES) if (s[2].equals(pkg) && Prefs.serviceOff(s[1])) return false;
        return HomeApps.launchIntent(context.getPackageManager(), pkg) != null;
    }

    private long sourceStamp() {
        String nuvio = nuvioPkg(context);
        long stamp = (((key().hashCode() * 31L + REGION.hashCode()) * 31L + (Config.HIDE_ANIMATION ? 1 : 0)) * 31L
                + Config.PLEX_URL.hashCode()) * 31L + (nuvio == null ? 0 : nuvio.hashCode());
        for (String[] service : SERVICES) stamp = stamp * 31L + (installed(service[2]) ? service[2].hashCode() : 0);
        return stamp;
    }

    // MARK: - Watchmode (the title's own page in its app; the free plan's web addresses are what the apps open)

    private static String linkKey(Pick p) {
        return "wm2:" + p.kind + p.id + p.app;   // wm2: links found before the channel check are looked up again
    }

    private boolean needsLink(Pick p) {
        return linksOn() && p.id > 0 && p.pkg != null && p.link == null
                && cache.getString(linkKey(p), null) == null && System.currentTimeMillis() >= linkRetryAt;
    }

    /**
     * A key is set, Watchmode hasn't refused it (a refused key isn't tried again until it changes) and the picks are on
     * the home screen: with Continue Watching or the clock there, nothing opens them, so no lookups spend the quota.
     */
    private boolean linksOn() {
        if (nuvioPkg(context) != null) return false;
        String key = Config.WATCHMODE_KEY.trim();
        return !key.isEmpty() && cache.getInt("wm:refused", 0) != key.hashCode() && Prefs.topContent().equals(Prefs.TOP_PICKS);
    }

    /** Sets p.link from what was looked up before, or looks it up (2 requests of the free plan's 2,500 a month). */
    private void findLink(Pick p) {
        if (!linksOn() || p.id < 0 || p.pkg == null || p.link != null) return;
        String saved = cache.getString(linkKey(p), null);
        if (saved != null) {
            p.link = saved.isEmpty() ? null : saved;
            return;
        }
        if (System.currentTimeMillis() < linkRetryAt) return;
        try {
            String link = "";
            JSONArray found = new JSONObject(watchmode("/search/?search_field=tmdb_" + p.kind + "_id&search_value=" + p.id))
                    .optJSONArray("title_results");
            if (found != null && found.length() > 0) {
                JSONArray sources = new JSONArray(watchmode("/title/" + found.getJSONObject(0).getInt("id") + "/sources/?regions=" + REGION));
                String[] service = null;
                for (String[] s : SERVICES) if (s[1].equals(p.app)) service = s;
                for (int i = 0; service != null && i < sources.length() && link.isEmpty(); i++) {
                    JSONObject s = sources.getJSONObject(i);
                    String name = s.optString("name").toLowerCase(Locale.ROOT).replace(" ", "");
                    String want = service[0].replace(" ", "");
                    // Not a channel sold inside another app ("AppleTV+ Amazon Channel", "Paramount+ (Via Amazon Prime)"):
                    // that link opens Amazon or Apple's app, not the one the pick is for.
                    boolean resold = name.contains("channel") || name.contains("(via");
                    boolean same = !resold && (want.equals("max") || WHOLE_NAME.contains(want) ? name.equals(want) : name.contains(want));
                    if (same && s.optString("type").equals("sub") && s.optString("web_url").startsWith("https://")) link = s.optString("web_url");
                }
            }
            cache.edit().putString(linkKey(p), link).apply();
            p.link = link.isEmpty() ? null : link;
        } catch (Exception e) {
            if ("Watchmode returned HTTP 401".equals(e.getMessage())) {
                cache.edit().putInt("wm:refused", Config.WATCHMODE_KEY.trim().hashCode()).apply();
            }
            linkRetryAt = System.currentTimeMillis() + 10 * 60_000L;   // quota or network: not again right away
            AppLog.w("watchmode: " + e.getMessage());
        }
    }

    private static String watchmode(String path) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL("https://api.watchmode.com/v1" + path + (path.contains("?") ? "&" : "?")
                + "apiKey=" + URLEncoder.encode(Config.WATCHMODE_KEY.trim(), "UTF-8")).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(10000);
        try {
            int code = c.getResponseCode();
            if (code != 200) throw new IOException("Watchmode returned HTTP " + code);
            return read(c.getInputStream());
        } finally {
            c.disconnect();
        }
    }

    private JSONObject get(String path) throws IOException, org.json.JSONException {
        String key = key();
        if (key.isEmpty()) throw new IOException("no TMDB key");
        return request(path, key);
    }

    private static final String REJECTED = "TMDB rejected the key";

    private static JSONObject request(String path, String key) throws IOException, org.json.JSONException {
        boolean bearer = key.startsWith("eyJ");   // read access token (v4) or API key (v3)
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
            return new JSONObject(read(c.getInputStream()));
        } finally {
            c.disconnect();
        }
    }

    // MARK: - Plex (your own library: config.properties "plex_url" and "plex_token")

    /** Only Plex's own https://….plex.direct address (it has a valid certificate): a typo never gets the account token. */
    private static boolean plexOn() {
        String url = Config.PLEX_URL.trim();
        if (Config.PLEX_TOKEN.trim().isEmpty() || !url.startsWith("https://")) return false;
        try {
            String host = new java.net.URI(url).getHost();
            return host != null && host.endsWith(".plex.direct");
        } catch (java.net.URISyntaxException e) {
            return false;
        }
    }

    /** The connection to the server, with the usual certificate checks: plex_url is Plex's own https://...plex.direct address. */
    private static HttpURLConnection plexOpen(String path) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(Config.PLEX_URL.trim().replaceAll("/+$", "") + path).openConnection();
        c.setConnectTimeout(5000);
        c.setReadTimeout(15000);
        c.setInstanceFollowRedirects(false);   // HttpURLConnection keeps custom headers across hosts: the token must not follow a redirect
        c.setRequestProperty("Accept", "application/json");
        c.setRequestProperty("X-Plex-Token", Config.PLEX_TOKEN.trim());
        return c;
    }

    private static JSONObject plexGet(String path) throws Exception {
        HttpURLConnection c = plexOpen(path);
        try {
            int code = c.getResponseCode();
            if (code != 200) throw new IOException("Plex returned HTTP " + code);
            return new JSONObject(read(c.getInputStream())).getJSONObject("MediaContainer");
        } finally {
            c.disconnect();
        }
    }

    /** The newest movies ("movie") or shows ("tv") in the Plex libraries, up to 8. Negative id: apart from TMDB's. */
    private List<Pick> plexPicks(String kind) throws Exception {
        List<Pick> out = new ArrayList<>();
        String server = plexGet("/identity").getString("machineIdentifier");
        JSONArray sections = plexGet("/library/sections").getJSONArray("Directory");
        for (int i = 0; i < sections.length(); i++) {
            JSONObject sec = sections.getJSONObject(i);
            if (!sec.optString("type").equals(kind.equals("movie") ? "movie" : "show")) continue;
            JSONArray items = plexGet("/library/sections/" + sec.getString("key")
                    + "/all?sort=addedAt:desc&X-Plex-Container-Start=0&X-Plex-Container-Size=8").optJSONArray("Metadata");
            for (int j = 0; items != null && j < items.length(); j++) {
                JSONObject m = items.getJSONObject(j);
                if (m.optString("art").isEmpty()) continue;
                Pick p = new Pick();
                p.id = -m.getInt("ratingKey");
                p.kind = kind;
                p.title = m.optString("title");
                p.backdrop = m.getString("art");     // the path carries a version: a new image is a new file
                p.poster = m.optString("thumb");
                // Plex's own route to the title page (a movie's info, a show's seasons); the slug only decorates it.
                p.link = "plex://libraries/" + server + "/" + (kind.equals("movie") ? "movie" : "show") + "/"
                        + p.title.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-") + "/" + m.getInt("ratingKey");
                p.app = "plex";
                p.pkg = "com.plexapp.android";
                List<String> parts = new ArrayList<>();
                if (kind.equals("tv")) parts.add(Ui.tr("Series"));
                JSONArray genres = m.optJSONArray("Genre");
                if (genres != null && genres.length() > 0) {
                    String name = genres.getJSONObject(0).optString("tag");
                    parts.add(genre(name));
                }
                String length = kind.equals("movie") ? runtime(m.optInt("duration") / 60000) : seasons(m.optInt("childCount"));
                if (length != null) parts.add(length);
                parts.add("Plex");
                p.meta = String.join(" · ", parts);
                p.detailed = true;
                out.add(p);
            }
        }
        return out.size() > 8 ? out.subList(0, 8) : out;
    }

    // MARK: - Images (TMDB originals on disk, up to 24 so the whole list fits; this hour's kept ready in memory)

    private void download(Pick p) throws IOException {
        File f = imageFile(p);
        if (!f.exists()) fetchFile(f, p.id < 0
                ? plexOpen("/photo/:/transcode?width=1920&height=1080&minSize=1&url=" + URLEncoder.encode(p.backdrop, "UTF-8"))
                : (HttpURLConnection) new URL(IMAGES + p.backdrop).openConnection());
        File poster = posterFile(p);
        if (poster == null || poster.exists()) return;
        try {   // the narrow cards: without a poster they crop the backdrop
            fetchFile(poster, p.id < 0
                    ? plexOpen("/photo/:/transcode?width=500&height=750&minSize=1&url=" + URLEncoder.encode(p.poster, "UTF-8"))
                    : (HttpURLConnection) new URL(POSTERS + p.poster).openConnection());
        } catch (IOException e) {
            AppLog.w("poster: " + e.getMessage());
        }
    }

    private File posterFile(Pick p) {
        return p.poster == null || p.poster.isEmpty() ? null : new File(new File(context.getCacheDir(), "recs"), "p" + p.poster.replace("/", ""));
    }

    private void fetchFile(File f, HttpURLConnection c) throws IOException {
        //noinspection ResultOfMethodCallIgnored
        f.getParentFile().mkdirs();
        File part = new File(f.getPath() + ".part");
        c.setConnectTimeout(8000);
        c.setReadTimeout(20000);
        try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(part)) {
            byte[] buffer = new byte[16384];
            int n;
            while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            throw e;
        } finally {
            c.disconnect();
        }
        if (!part.renameTo(f)) throw new IOException("couldn't save the image");
        prune(f.getParentFile());
    }

    /** Reads the already-downloaded photo from disk (no network) and builds the backdrop and poster. */
    private void decodeLocal(Pick p, boolean notify) {
        final String key = p.backdrop;
        if (key == null) return;
        synchronized (images) {
            if (images.containsKey(key)) return;
        }
        File f = imageFile(p);
        if (!f.exists()) return;
        try {
            boolean forLight = light;
            int targetW = forLight ? Backdrop.WIDE_W : Backdrop.W;
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getPath(), bounds);
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = 1;
            while (bounds.outWidth / (opts.inSampleSize * 2) >= targetW) opts.inSampleSize *= 2;
            Bitmap b = BitmapFactory.decodeFile(f.getPath(), opts);
            if (b == null) throw new IOException("unreadable image");
            AppLog.w("backdrop \u201c" + p.title + "\u201d: " + bounds.outWidth + "×" + bounds.outHeight + " → " + targetW);
            Backdrop backdrop = Backdrop.make(b, forLight);
            if (forLight != light) return;   // the design changed midway: this one is stale
            Poster poster = forLight ? loadPoster(p) : null;
            synchronized (images) {
                images.put(key, backdrop);
                if (poster != null) posters.put(key, poster);
                while (images.size() > (forLight ? Prefs.cards() * 4 + 6 : 4)) images.remove(images.keySet().iterator().next());
                posters.keySet().retainAll(images.keySet());
                images.notifyAll();
            }
            if (notify) notifyListeners();
            if (forLight && poster == null) fetchMissingPoster(p, key);
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
            AppLog.w("recommendation image: " + e.getMessage());
        }
    }

    /** Downloads only a missing poster in the background without delaying the already-decoded backdrop. */
    private void fetchMissingPoster(Pick p, String key) {
        File pf = posterFile(p);
        if (pf == null || pf.exists()) return;
        synchronized (posterPending) {
            if (!posterPending.add(key)) return;
        }
        downloadIo.execute(() -> {
            try {
                if (!pf.exists()) {
                    fetchFile(pf, p.id < 0
                            ? plexOpen("/photo/:/transcode?width=500&height=750&minSize=1&url=" + URLEncoder.encode(p.poster, "UTF-8"))
                            : (HttpURLConnection) new URL(POSTERS + p.poster).openConnection());
                }
                Poster poster = loadPoster(p);
                if (poster != null) {
                    boolean added;
                    synchronized (images) {
                        added = images.containsKey(key);
                        if (added) posters.put(key, poster);
                    }
                    if (added) notifyListeners();
                }
            } catch (IOException | RuntimeException e) {
                AppLog.w("poster: " + e.getMessage());
            } finally {
                synchronized (posterPending) { posterPending.remove(key); }
            }
        });
    }

    /** The poster at the narrow card's size, or null (not downloaded yet or unreadable). */
    private Poster loadPoster(Pick p) {
        File f = posterFile(p);
        if (f == null || !f.exists()) return null;
        Bitmap full = BitmapFactory.decodeFile(f.getPath());
        if (full == null) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
            return null;
        }
        Bitmap card = Backdrop.card(full, Backdrop.TALL_W, Backdrop.TALL_H);
        if (card != full && !full.isRecycled()) full.recycle();   // the decoded 500 × 750 poster is 1.5 MB
        return new Poster(card);
    }

    Poster poster(Pick p) {
        synchronized (images) {
            return p == null || p.backdrop == null ? null : posters.get(p.backdrop);
        }
    }

    void trim() {
        // Explore's picks (and Continue Watching when present) stay: the home screen opens there, so cards aren't gray.
        java.util.Set<String> keep = new java.util.HashSet<>();
        for (Pick p : watchingPicks) if (p.backdrop != null) keep.add(p.backdrop);
        for (Pick p : now(null)) if (p.backdrop != null) keep.add(p.backdrop);
        synchronized (images) {
            images.keySet().retainAll(keep);
            posters.keySet().retainAll(keep);
        }
    }

    private void prune(File dir) {
        // A download cut off when the system stopped the app leaves its .part behind.
        long stale = System.currentTimeMillis() - 10 * 60_000L;
        File[] parts = dir.listFiles((d, name) -> name.endsWith(".part"));
        for (int i = 0; parts != null && i < parts.length; i++) {
            //noinspection ResultOfMethodCallIgnored
            if (parts[i].lastModified() < stale) parts[i].delete();
        }
        File[] files = dir.listFiles((d, name) -> !name.endsWith(".part"));
        if (files == null || files.length <= 60) return;
        // Active Continue Watching art stays on disk so cold start never has to re-download it.
        Set<String> keep = new HashSet<>();
        for (Pick p : watchingPicks) {
            if (p.backdrop != null) keep.add(imageFile(p).getName());
            File pf = posterFile(p);
            if (pf != null) keep.add(pf.getName());
        }
        Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        int remove = files.length - 60;
        for (int i = 0; i < files.length && remove > 0; i++) {
            if (keep.contains(files[i].getName())) continue;
            //noinspection ResultOfMethodCallIgnored
            if (files[i].delete()) remove--;
        }
    }

    // MARK: - List cache

    private void save() {
        try {
            JSONArray a = new JSONArray();
            for (Pick p : picks) {
                a.put(new JSONObject().put("id", p.id).put("kind", p.kind).put("title", p.title).put("backdrop", p.backdrop)
                        .put("poster", p.poster == null ? "" : p.poster).put("imdb", p.imdb == null ? "" : p.imdb)
                        .put("link", p.link == null ? "" : p.link)
                        .put("meta", p.meta).put("app", p.app == null ? "" : p.app).put("pkg", p.pkg == null ? "" : p.pkg)
                        .put("detailed", p.detailed));
            }
            SharedPreferences.Editor e = cache.edit().putString("picks", a.toString()).putInt("period", period).putLong("listAt", listAt)
                    .putString("language", listLanguage)
                    .putLong("keyStamp", keyStamp).putInt("version", CACHE_VERSION);
            // Watchmode links of titles no longer in the list go (the refused-key mark stays).
            Set<String> keep = new HashSet<>();
            for (Pick p : picks) keep.add(linkKey(p));
            for (String k : cache.getAll().keySet()) if ((k.startsWith("wm:") || k.startsWith("wm2:")) && !k.equals("wm:refused") && !keep.contains(k)) e.remove(k);
            e.apply();
        } catch (Exception ignored) {
        }
    }

    private static List<Pick> parse(JSONArray a) {
        List<Pick> out = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            Pick p = new Pick();
            p.id = o.optInt("id");
            p.kind = o.optString("kind");
            p.title = o.optString("title");
            p.backdrop = o.optString("backdrop");
            p.poster = o.optString("poster");
            p.imdb = o.optString("imdb").isEmpty() ? null : o.optString("imdb");
            p.link = o.optString("link").isEmpty() ? null : o.optString("link");
            p.meta = o.optString("meta");
            p.app = o.optString("app").isEmpty() ? null : o.optString("app");
            p.pkg = o.optString("pkg").isEmpty() ? null : o.optString("pkg");
            p.detailed = o.optBoolean("detailed");
            out.add(p);
        }
        return out;
    }

    private static String read(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int n;
        while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
        return out.toString(StandardCharsets.UTF_8.name());
    }
}
