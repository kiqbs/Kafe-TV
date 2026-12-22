package io.kafetv;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Shader;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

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
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Home screen picks ("This morning / afternoon / tonight"): what's trending this week plus recent releases, only from
 * the streaming apps installed on the TV via TMDB. Each person uses their own free TMDB key (Settings > Picks > TMDB
 * key, else config.properties' "tmdb_key"). Never logged.
 */
final class Recs {
    static final class Pick {
        int id;
        String kind;            // "movie" or "tv"
        String title, backdrop, poster, meta = "", overview = "", app, pkg;
        String link;
        String imdb;
        boolean detailed;
        File photo;
        WatchNext.Item watch;

        Pick copy() {
            Pick c = new Pick();
            c.id = id;
            c.kind = kind;
            c.title = title;
            c.backdrop = backdrop;
            c.poster = poster;
            c.meta = meta;
            c.overview = overview;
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

    static final class SearchResult {
        final Pick pick;
        final String date;
        final String year;
        final String overview;
        final double voteAverage;
        String unavailable;

        SearchResult(Pick pick, String date, String overview, double voteAverage) {
            this.pick = pick;
            this.date = date == null ? "" : date;
            this.year = this.date.length() >= 4 ? this.date.substring(0, 4) : "";
            this.overview = overview == null ? "" : overview.trim();
            this.voteAverage = voteAverage;
        }
    }

    private static final int MAX_SEARCH_RESULTS = 20;

    private static final String API = "https://api.tmdb.org/3";
    static final int MAX_CARDS = 10;
    private static final String IMAGES = "https://image.tmdb.org/t/p/" + (Backdrop.W <= 1280 ? "w1280" : "original");
    private static final String POSTERS = "https://image.tmdb.org/t/p/w500";
    private static final int ANIMATION = 16;
    private static final long LIST_EVERY = 6 * 3600_000L;
    private static final int CACHE_VERSION = 7;
    private static final int MANHA = 0, TARDE = 1, NOITE = 2;

    private static final String[][] SERVICES = {
        {"netflix", "netflix", "com.netflix.ninja"},
        {"prime video", "prime", "com.amazon.amazonvideo.livingroom"},
        {"prime video", "prime", "com.amazon.firebat"},
        {"prime video", "prime", "com.amazon.avod"},
        {"disney", "disney", "com.disney.disneyplus"},
        {"hulu", "hulu", "com.hulu.livingroomplus"},
        {"hulu", "hulu", "com.hulu.plus"},
        {"paramount", "paramount", "com.cbs.ott"},
        {"paramount", "paramount", "com.cbs.ca"},
        {"peacock", "peacock", "com.peacocktv.peacockandroid"},
        {"peacock", "peacock", "com.peacock.peacockfiretv"},
        {"globoplay", "globoplay", "com.globo.globotv"},
        {"max", "max", "com.wbd.stream"},
        {"max", "max", "com.hbo.hbonow"},
        {"apple tv", "appletv", "com.apple.atve.androidtv.appletv"},
        {"apple tv", "appletv", "com.apple.atve.sony.appletv"},
        {"apple tv", "appletv", "com.apple.atve.amazon.appletv"},
        {"hotstar", "hotstar", "in.startv.hotstar"},
        {"crunchyroll", "crunchyroll", "com.crunchyroll.crunchyroid"},
        {"now tv", "now", "com.bskyb.nowtv.beta"},
        {"oneplay", "oneplay", "net.cme.voyo.cz.tvapp"},
        {"ard mediathek", "ard", "de.swr.avp.ard.tv"},
        {"zdf", "zdf", "com.zdf.android.mediathek"},
        {"arte", "arte", "tv.arte.plus7"},
        {"joyn", "joyn", "de.prosiebensat1digital.seventv"},
        {"rtl+", "rtl", "de.rtli.tvnow"},
        {"wow", "wow", "de.sky.online"},
        {"magenta", "magenta", "de.telekom.magentatv.tv"},
        {"okko", "okko", "ru.more.play"},
        {"kinopoisk", "kinopoisk", "ru.kinopoisk.tv"},
        {"premier", "premier", "gpm.tnt_premier"},
        {"amediateka", "amediateka", "ru.amediateka"},
        {"more tv", "wink", "ru.rt.video.app.tv"},
    };
    static final Set<String> WHOLE_NAME = new HashSet<>(Arrays.asList("wow", "arte"));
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

    /** Generic player apps (e.g. Nuvio, Nuvio Arc, Nuvio Legacy, Stremio) detected by URI scheme and fallback packages. */
    static final class GenericPlayer {
        final String pkg;
        final String label;
        final String scheme;   // "nuvio" or "stremio"

        GenericPlayer(String pkg, String label, String scheme) {
            this.pkg = pkg;
            this.label = label;
            this.scheme = scheme;
        }
    }

    private static final String[][] GENERIC_SCHEMES = {
        {"nuvio", "nuvio://movie/tt0111161", "Nuvio"},
        {"stremio", "stremio:///detail/movie/tt0111161/tt0111161", "Stremio"},
    };
    private static final String[][] GENERIC_FALLBACK_PKGS = {
        {"com.nuvio.tv", "nuvio", "Nuvio"},
        {"com.nuvio.app", "nuvio", "Nuvio"},
        {"com.nuvio.media", "nuvio", "Nuvio"},
        {"com.nuvio.arc", "nuvio", "Nuvio Arc"},
        {"com.nuvio.legacy", "nuvio", "Nuvio Legacy"},
        {"space.nuvio.nativelegacy", "stremio", "Nuvio Legacy"},
        {"com.stremio.one", "stremio", "Stremio"},
    };
    private static volatile List<GenericPlayer> cachedPlayers;
    private static final ConcurrentHashMap<String, Boolean> installedPkgs = new ConcurrentHashMap<>();

    static final String REGION = Place.region();
    static final String NO_APPS = "none of the TV's streaming services are on TMDB";
    static final String NO_KNOWN_APPS = "none of the TV's streaming apps can give picks";

    private static Recs instance;

    static synchronized Recs get(Context c) {
        if (instance == null) instance = new Recs(c.getApplicationContext());
        return instance;
    }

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

        @Override public void run() {
            try {
                task.run();
            } catch (Throwable e) {
                AppLog.w("recs image task: " + e.getMessage());
            }
        }

        @Override public int compareTo(ImageTask o) {
            int c = Integer.compare(priority, o.priority);
            return c != 0 ? c : Long.compare(seq, o.seq);
        }
    }

    private final Context context;
    private final SharedPreferences cache;
    private final WatchmodeClient watchmode;
    private final WatchEnricher watchEnricher;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final ExecutorService decodeIo;
    private final ExecutorService downloadIo = Executors.newSingleThreadExecutor();
    private final AtomicLong imageSeq = new AtomicLong();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Listener> listeners = new ArrayList<>();
    private final Map<String, Poster> posters = new LinkedHashMap<>();
    private final Map<String, Backdrop> images = new LinkedHashMap<>(16, 0.75f, true);
    private final Set<String> pending = new HashSet<>();
    private final Set<String> posterPending = new HashSet<>();
    private final ConcurrentHashMap<String, Integer> pickFailures = new ConcurrentHashMap<>();
    private volatile List<Pick> picks = new ArrayList<>();
    private volatile int period = -1;
    private volatile long listAt;
    private volatile boolean fetching, pendingRefresh;
    private volatile String error = "";
    private volatile long failedAt, keyStamp, attemptedStamp;
    private volatile String listLanguage = "";

    private Recs(Context c) {
        context = c;
        int decodeThreads = HomeApps.lowRam(c) ? 1 : 2;
        decodeIo = new ThreadPoolExecutor(decodeThreads, decodeThreads, 0L, TimeUnit.MILLISECONDS,
                new PriorityBlockingQueue<>());
        cache = c.getSharedPreferences("recs", Context.MODE_PRIVATE);
        if (cache.getInt("version", 0) != CACHE_VERSION) cache.edit().clear().putInt("version", CACHE_VERSION).apply();
        watchmode = new WatchmodeClient(c, cache);
        watchEnricher = new WatchEnricher(this, c, cache);
        try {
            String saved = cache.getString("picks", null);
            if (saved != null) picks = parse(new JSONArray(saved));
            period = cache.getInt("period", -1);
            listAt = cache.getLong("listAt", 0);
            listLanguage = cache.getString("language", cache.getBoolean("english", false) ? "en" : "pt");
            keyStamp = cache.getLong("keyStamp", 0);
            attemptedStamp = keyStamp;
        } catch (Exception ignored) {
        }
        if (Prefs.topContent().equals(Prefs.TOP_PICKS) && WatchNext.allowed(c)) {
            List<WatchNext.Item> cached = WatchNext.cached(c);
            if (!cached.isEmpty()) watchEnricher.setWatching(cached);
        }
        try {
            ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
            if (cm != null) cm.registerDefaultNetworkCallback(new ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(Network network) {
                    boolean retryPicks = failedAt != 0 || !pickFailures.isEmpty();
                    boolean retryWatch = watchEnricher.failedAt != 0;
                    if (!retryPicks && !retryWatch) return;
                    if (retryPicks) {
                        failedAt = 0;
                        pickFailures.clear();
                    }
                    if (retryWatch) watchEnricher.failedAt = 0;
                    main.postDelayed(() -> {
                        if (listeners.isEmpty()) return;
                        if (retryPicks) {
                            AppLog.w("recommendations: network up, fetching again");
                            refreshIfStale();
                        }
                        if (retryWatch) watchEnricher.retry();
                    }, 2000);
                }
            });
        } catch (RuntimeException e) {
            AppLog.w("recommendations: no network callback: " + e.getMessage());
        }
        warmInitial();
    }

    void warmInitial() {
        List<Pick> list = !watchEnricher.picks().isEmpty() ? watchEnricher.picks() : now(null);
        int limit = Math.min(3, list.size());
        for (int i = 0; i < limit; i++) {
            Pick p = list.get(i);
            if (p.backdrop != null && hasImage(p)) {
                if (i == 0) backdrop(p, true);
                else cardBackdrop(p, true);
            }
        }
    }

    private int failCount(Pick p) {
        Integer n = pickFailures.get(key(p));
        return n == null ? 0 : n;
    }

    private void recordFailure(Pick p) {
        pickFailures.merge(key(p), 1, Integer::sum);
    }

    private void clearFailure(Pick p) {
        pickFailures.remove(key(p));
    }

    void addListener(Listener l) { if (!listeners.contains(l)) listeners.add(l); }
    void removeListener(Listener l) { listeners.remove(l); }

    static boolean hasKey(Context c) {
        return !key().isEmpty();
    }

    private static volatile String cachedKey = "";
    private static volatile int keyVersion = -1;

    static String key() {
        if (Config.LITE) return "";
        int version = Prefs.version;
        if (version != keyVersion) {
            String given = Prefs.tmdbKey();
            cachedKey = given.isEmpty() ? Config.TMDB_KEY.trim() : given;
            keyVersion = version;
        }
        return cachedKey;
    }

    static String cleanKey(String pasted) {
        String key = pasted == null ? "" : pasted.replaceAll("\\s+", "");
        return key.matches("[A-Za-z0-9._-]{16,1024}") ? key : "";
    }

    static String checkKey(String key) {
        try {
            request("/configuration", key);
            return null;
        } catch (IOException e) {
            if (REJECTED.equals(e.getMessage())) return Ui.tr("TMDB refused this key.");
            return Ui.trf("Couldn't reach TMDB: {error}", "error", e.getMessage() == null ? e.toString() : e.getMessage());
        } catch (org.json.JSONException e) {
            return Ui.trf("Couldn't reach TMDB: {error}", "error", e.getMessage());
        } catch (RuntimeException e) {
            return Ui.trf("Couldn't reach TMDB: {error}", "error", e.getClass().getSimpleName());
        }
    }

    static JSONObject status(Context c) {
        File f = new File(c.getFilesDir(), "recs-status.json");
        if (!f.exists() || !hasKey(c)) return new JSONObject();
        try (FileInputStream in = new FileInputStream(f)) {
            return new JSONObject(Ui.readUtf8(in));
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private void writeStatus() {
        try {
            byte[] data = new JSONObject()
                    .put("count", picks.size())
                    .put("error", error)
                    .put("at", System.currentTimeMillis())
                    .toString()
                    .getBytes(StandardCharsets.UTF_8);
            Ui.writeAtomic(new File(context.getFilesDir(), "recs-status.json"), data, false);
        } catch (Exception ignored) {
        }
    }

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

    List<Pick> now(String kind) {
        return nowFrom(picks, kind, true);
    }

    List<Pick> watching() {
        return watchEnricher.picks();
    }

    void setWatching(List<WatchNext.Item> items) {
        watchEnricher.setWatching(items);
    }

    private static List<Pick> copyPicks(List<Pick> src) {
        List<Pick> out = new ArrayList<>(src.size());
        for (Pick p : src) out.add(p.copy());
        return out;
    }

    private List<Pick> nowFrom(List<Pick> source, String kind, boolean onlyReady) {
        if (!hasKey(context) || source == null || source.isEmpty()) return new ArrayList<>();
        TraktClient trakt = TraktClient.get(context);
        boolean hasPlayer = activePlayer(context) != null;
        Map<String, Boolean> have = new HashMap<>();
        long hour = System.currentTimeMillis() / 3600_000L;
        int cards = Prefs.cards();
        if (!onlyReady) {
            return RecsRules.select(source, hour, cards,
                    p -> (kind == null || kind.equals(p.kind))
                            && !trakt.isWatched(p.kind, p.id)
                            && (p.detailed || RecsRules.shouldRetryPick(failCount(p)))
                            && (!p.detailed || (p.pkg != null && ((hasPlayer && p.id > 0)
                                    || (!isGenericApp(p.app) && have.computeIfAbsent(p.pkg, this::installed))))),
                    p -> p.title,
                    p -> p.id < 0);
        }
        return RecsRules.selectReady(source, hour, cards,
                p -> (kind == null || kind.equals(p.kind))
                        && !trakt.isWatched(p.kind, p.id)
                        && (p.detailed || RecsRules.shouldRetryPick(failCount(p)))
                        && (!p.detailed || (p.pkg != null && ((hasPlayer && p.id > 0)
                                || (!isGenericApp(p.app) && have.computeIfAbsent(p.pkg, this::installed))))),
                p -> p.detailed && p.pkg != null,
                p -> p.title,
                p -> p.id < 0);
    }

    private static String franchise(String title) {
        return RecsRules.franchise(title);
    }

    static String serviceName(Pick p) {
        if (p == null || p.app == null) return "";
        String name = SERVICE_NAME.get(p.app);
        return name == null ? "" : name;
    }

    static String[] serviceByApp(String app) {
        for (String[] s : SERVICES) if (s[1].equals(app)) return s;
        return null;
    }

    private static boolean isGenericApp(String app) {
        return "generic".equals(app) || "nuvio".equals(app);
    }

    /** Clears cached installed-app lookups when packages are added/removed or home reloads. */
    static void invalidateApps() {
        cachedPlayers = null;
        installedPkgs.clear();
    }

    private static String appLabel(PackageManager pm, String pkg, String fallback) {
        try {
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            CharSequence cs = pm.getApplicationLabel(ai);
            String s = cs == null ? "" : cs.toString().trim();
            if (!s.isEmpty() && !s.equals(pkg)) return s;
        } catch (Exception ignored) {
        }
        return fallback;
    }

    /** Installed generic players (Nuvio, Nuvio Arc, Nuvio Legacy, Stremio, etc.), cached until packages change. */
    static List<GenericPlayer> genericPlayers(Context c) {
        List<GenericPlayer> cached = cachedPlayers;
        if (cached != null) return cached;
        PackageManager pm = c.getPackageManager();
        Map<String, GenericPlayer> found = new LinkedHashMap<>();
        for (String[] spec : GENERIC_SCHEMES) {
            String scheme = spec[0], probe = spec[1], fallback = spec[2];
            try {
                Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(probe));
                List<ResolveInfo> matches = pm.queryIntentActivities(intent, 0);
                if (matches != null) {
                    for (ResolveInfo ri : matches) {
                        if (ri.activityInfo == null || ri.activityInfo.packageName == null) continue;
                        String pkg = ri.activityInfo.packageName;
                        if (HomeMode.PKG.equals(pkg) || found.containsKey(pkg)) continue;
                        if (HomeApps.launchIntent(pm, pkg) == null) continue;
                        found.put(pkg, new GenericPlayer(pkg, appLabel(pm, pkg, fallback), scheme));
                    }
                }
            } catch (Exception ignored) {
            }
        }
        for (String[] fb : GENERIC_FALLBACK_PKGS) {
            String pkg = fb[0], scheme = fb[1], fallback = fb[2];
            if (found.containsKey(pkg)) continue;
            if (HomeApps.launchIntent(pm, pkg) != null) {
                found.put(pkg, new GenericPlayer(pkg, appLabel(pm, pkg, fallback), scheme));
            }
        }
        List<GenericPlayer> list = new ArrayList<>(found.values());
        list.sort((a, b) -> a.label.compareToIgnoreCase(b.label));
        cachedPlayers = list;
        return list;
    }

    /** Active generic player chosen in Picks > Open with, or null when using original streaming apps. */
    static GenericPlayer activePlayer(Context c) {
        String chosen = Prefs.openWith();
        if (chosen.isEmpty()) return null;
        for (GenericPlayer gp : genericPlayers(c)) {
            if (gp.pkg.equals(chosen)) return gp;
        }
        return null;
    }

    static String playerLink(GenericPlayer player, Pick p) {
        if (player == null || p == null || p.id <= 0) return null;
        boolean tv = "tv".equals(p.kind);
        boolean hasImdb = p.imdb != null && !p.imdb.isEmpty();
        if ("stremio".equals(player.scheme)) {
            if (hasImdb) {
                return tv ? "stremio:///detail/series/" + p.imdb
                        : "stremio:///detail/movie/" + p.imdb + "/" + p.imdb;
            }
            return "stremio:///detail/" + (tv ? "series" : "movie") + "/tmdb:" + p.id;
        }
        if (hasImdb) return "nuvio://" + (tv ? "series" : "movie") + "/" + p.imdb;
        return "nuvio://tmdb/" + (tv ? "tv" : "movie") + "/" + p.id;
    }

    static boolean canOpen(Context c, Pick p) {
        if (p == null || p.photo != null || p.pkg == null) return false;
        return (p.id > 0 && activePlayer(c) != null) || !isGenericApp(p.app);
    }

    static String targetName(Context c, Pick p) {
        if (p == null) return "";
        if (p.id > 0) {
            GenericPlayer gp = activePlayer(c);
            if (gp != null) return gp.label;
        }
        return serviceName(p);
    }

    static HomeApps.Item openItem(Context c, Pick p) {
        if (!canOpen(c, p)) return null;
        if (p.id > 0) {
            GenericPlayer gp = activePlayer(c);
            if (gp != null) return HomeApps.app(gp.pkg, gp.label, playerLink(gp, p));
        }
        return HomeApps.app(p.pkg, serviceName(p), p.link);
    }

    /** Featured card (card 0): builds both the card texture and the background/glass maps. */
    Backdrop backdrop(Pick p) {
        return requestBackdrop(p, false, true);
    }

    Backdrop backdrop(Pick p, boolean highPriority) {
        return requestBackdrop(p, highPriority, true);
    }

    /** Non-featured card (cards 1..N): builds only the card texture (no background blur arrays). */
    Backdrop cardBackdrop(Pick p, boolean highPriority) {
        return requestBackdrop(p, highPriority, false);
    }

    private Backdrop requestBackdrop(Pick p, boolean highPriority, boolean wantBackground) {
        if (p == null || p.backdrop == null) return null;
        final String key = p.backdrop;
        synchronized (images) {
            Backdrop b = images.get(key);
            if (b != null && (!wantBackground || b.hasBackground())) return b;
            if (!pending.add(key)) return wantBackground ? null : b;
        }
        final int prio = highPriority ? 0 : 1;
        if (hasImage(p)) {
            decodeIo.execute(new ImageTask(prio, imageSeq.incrementAndGet(), () -> {
                try {
                    decodePick(p, wantBackground, true);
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
                    downloadPick(p);
                    downloaded = true;
                } catch (Throwable e) {
                    if (p.watch != null) watchEnricher.failedAt = System.currentTimeMillis();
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
                        decodePick(p, wantBackground, true);
                    } finally {
                        synchronized (images) {
                            pending.remove(key);
                            images.notifyAll();
                        }
                    }
                }));
            });
        }
        synchronized (images) {
            Backdrop b = images.get(key);
            return wantBackground && b != null && !b.hasBackground() ? null : b;
        }
    }

    private boolean hasImage(Pick p) {
        return p.backdrop != null && imageFile(p).exists();
    }

    private File imageFile(Pick p) {
        return new File(new File(context.getCacheDir(), "recs"), p.backdrop.replace("/", ""));
    }

    void refreshIfStale() {
        if (Config.LITE || !hasKey(context)) return;
        TraktClient.get(context).syncIfStale();
        if (fetching) {
            pendingRefresh = true;
            return;
        }
        long now = System.currentTimeMillis();
        long stamp = sourceStamp();
        boolean newKey = stamp != keyStamp;
        if (RecsRules.shouldBackoff(stamp, keyStamp, attemptedStamp, failedAt, now)) return;
        int p = period(now);
        boolean stale = newKey || p != period || now - listAt > LIST_EVERY || now < listAt || picks.isEmpty()
                || !listLanguage.equals(Ui.language);
        boolean missing = false;
        for (Pick pick : wantedFrom(picks, false)) {
            if (RecsRules.shouldRetryPick(failCount(pick))
                    && (!pick.detailed || !hasImage(pick) || watchmode.needsLink(pick))) {
                missing = true;
                break;
            }
        }
        if (!missing) {
            for (Pick pick : picks) {
                if (RecsRules.shouldRetryPick(failCount(pick))
                        && (!pick.detailed || (pick.pkg != null && !hasImage(pick)))) {
                    missing = true;
                    break;
                }
            }
        }
        if (!stale && !missing) return;
        final long nextStamp = stamp;
        attemptedStamp = nextStamp;
        fetching = true;
        io.execute(() -> {
            boolean notified = false;
            try {
                List<Pick> staged = stale ? fetchList() : copyPicks(picks);
                if (stale) pickFailures.clear();
                int failures = 0, tried = 0;
                String last = "";
                Set<String> attempted = new HashSet<>();
                for (int pass = 0; pass < 3; pass++) {
                    boolean more = false;
                    Set<String> featuredKeys = featuredKeysFrom(staged);
                    for (Pick pick : wantedFrom(staged, false)) {
                        if (!attempted.add(key(pick))) continue;
                        more = true;
                        tried++;
                        try {
                            if (!pick.detailed) fetchDetails(pick);
                            if (pick.pkg != null) {
                                downloadPick(pick);
                                decodePick(pick, featuredKeys.contains(key(pick)), false);
                            }
                            clearFailure(pick);
                        } catch (Exception e) {
                            failures++;
                            recordFailure(pick);
                            last = e.getMessage() == null ? e.toString() : e.getMessage();
                        }
                        watchmode.findLink(pick);
                    }
                    if (!more) break;
                }
                if (tried > 0 && failures == tried) throw new IOException(last);
                picks = staged;
                keyStamp = nextStamp;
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
                List<Pick> rest = copyPicks(picks);
                boolean updatedRest = false;
                for (Pick pick : rest) {
                    if (!RecsRules.shouldRetryPick(failCount(pick))) continue;
                    if (!pick.detailed || (pick.pkg != null && !hasImage(pick))) {
                        try {
                            if (!pick.detailed) fetchDetails(pick);
                            if (pick.pkg != null) downloadPick(pick);
                            clearFailure(pick);
                            updatedRest = true;
                        } catch (Exception ignored) {
                            recordFailure(pick);
                        }
                    }
                }
                if (updatedRest) {
                    picks = rest;
                    save();
                    notifyListeners();
                }
            } catch (Throwable e) {
                error = e.getMessage() == null ? e.toString() : e.getMessage();
                failedAt = System.currentTimeMillis();
                AppLog.w("recommendations: " + error);
            } finally {
                fetching = false;
                writeStatus();
                if (!notified) notifyListeners();
                if (pendingRefresh) {
                    pendingRefresh = false;
                    main.post(this::refreshIfStale);
                }
            }
        });
    }

    private Set<String> featuredKeysFrom(List<Pick> source) {
        Set<String> out = new HashSet<>();
        for (String kind : new String[] {null, "movie", "tv"}) {
            List<Pick> tab = nowFrom(source, kind, false);
            if (!tab.isEmpty()) out.add(key(tab.get(0)));
        }
        return out;
    }

    private int imageCacheLimit(int activeCount) {
        int base = Ui.SMALL_MEMORY ? Prefs.cards() * 2 + 4 : Prefs.cards() * 4 + 6;
        return Math.max(activeCount, base);
    }

    /** Caps how many cached entries retain full background/glass arrays; older ones downgrade to card-only. */
    private void trimFullBackdrops(String keepKey) {
        int maxFull = Ui.SMALL_MEMORY ? 2 : 3;
        int full = 0;
        for (Backdrop b : images.values()) if (b.hasBackground()) full++;
        if (full <= maxFull) return;
        for (Map.Entry<String, Backdrop> e : images.entrySet()) {
            if (full <= maxFull) break;
            if (!e.getKey().equals(keepKey) && e.getValue().hasBackground()) {
                e.setValue(e.getValue().withoutBackground());
                full--;
            }
        }
    }

    private void retainActiveImages() {
        Set<String> active = new HashSet<>();
        for (Pick p : watchEnricher.picks()) if (p.backdrop != null) active.add(p.backdrop);
        for (Pick p : wanted()) if (p.backdrop != null) active.add(p.backdrop);
        synchronized (images) {
            int limit = imageCacheLimit(active.size());
            java.util.Iterator<String> it = images.keySet().iterator();
            while (images.size() > limit && it.hasNext()) {
                if (!active.contains(it.next())) it.remove();
            }
            posters.keySet().retainAll(images.keySet());
        }
    }

    void onTraktChanged() {
        notifyListeners();
        if (Config.LITE || !hasKey(context)) return;
        main.post(() -> {
            int need = Prefs.cards();
            if (nowFrom(picks, "movie", false).size() < need || nowFrom(picks, "tv", false).size() < need) {
                listAt = 0;
                failedAt = 0;
                refreshIfStale();
            }
        });
    }

    List<Pick> showcase() {
        List<Pick> out = new ArrayList<>();
        if (!hasKey(context)) return out;
        TraktClient trakt = TraktClient.get(context);
        Set<String> seen = new HashSet<>();
        for (Pick p : wanted()) if (hasImage(p) && seen.add(franchise(p.title))) out.add(p);
        boolean hasPlayer = activePlayer(context) != null;
        Map<String, Boolean> have = new HashMap<>();
        for (Pick p : picks) {
            if (!trakt.isWatched(p.kind, p.id) && p.detailed && p.pkg != null
                    && ((hasPlayer && p.id > 0) || (!isGenericApp(p.app) && have.computeIfAbsent(p.pkg, this::installed)))
                    && hasImage(p) && seen.add(franchise(p.title))) {
                out.add(p);
            }
        }
        return out;
    }

    File readyImage(Pick p) {
        return hasImage(p) ? imageFile(p) : null;
    }

    void prefetchAll() {
        if (!hasKey(context) || fetching) return;
        long sinceFail = System.currentTimeMillis() - failedAt;
        if (failedAt != 0 && sinceFail >= 0 && sinceFail < 10 * 60_000L) return;
        boolean needAny = false;
        for (Pick p : picks) {
            if (RecsRules.shouldRetryPick(failCount(p))
                    && (!p.detailed || (p.pkg != null && !hasImage(p)))) {
                needAny = true;
                break;
            }
        }
        if (!needAny) return;
        fetching = true;
        io.execute(() -> {
            int failures = 0, tried = 0;
            String last = "";
            try {
                List<Pick> staged = copyPicks(picks);
                for (Pick p : staged) {
                    if (!RecsRules.shouldRetryPick(failCount(p))) continue;
                    if (!p.detailed || (p.pkg != null && !hasImage(p))) {
                        tried++;
                        try {
                            if (!p.detailed) fetchDetails(p);
                            if (p.pkg != null) downloadPick(p);
                            clearFailure(p);
                        } catch (Exception e) {
                            failures++;
                            recordFailure(p);
                            last = e.getMessage() == null ? e.toString() : e.getMessage();
                        }
                    }
                }
                picks = staged;
                save();
                if (tried > 0 && failures == tried) {
                    error = last;
                    failedAt = System.currentTimeMillis();
                    AppLog.w("recommendations (screensaver): " + last);
                }
            } catch (Throwable e) {
                AppLog.w("recommendations (screensaver): " + e.getMessage());
            } finally {
                fetching = false;
                notifyListeners();
            }
        });
    }

    List<Pick> wanted() {
        return wantedFrom(picks, true);
    }

    private List<Pick> wantedFrom(List<Pick> source, boolean onlyReady) {
        List<Pick> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String kind : new String[] {null, "movie", "tv"}) {
            for (Pick p : nowFrom(source, kind, onlyReady)) if (seen.add(key(p))) out.add(p);
        }
        return out;
    }

    static String key(Pick p) {
        return p.kind + ":" + p.id;
    }

    void notifyListeners() {
        main.post(() -> { for (Listener l : new ArrayList<>(listeners)) l.onRecs(); });
    }

    // MARK: - TMDB

    private List<Pick> fetchList() throws Exception {
        GenericPlayer player = activePlayer(context);
        boolean any = player != null;
        for (String[] s : SERVICES) any |= installed(s[2]);
        if (!any) throw new IOException(NO_KNOWN_APPS);
        Map<Integer, String[]> services = new HashMap<>();
        JSONArray providers = tmdbGet("/watch/providers/movie?language=" + lang() + "&watch_region=" + REGION).getJSONArray("results");
        for (int i = 0; i < providers.length(); i++) {
            JSONObject o = providers.getJSONObject(i);
            String[] s = service(o.optString("provider_name"), o.optInt("provider_id"));
            if (s != null && installed(s[2])) services.put(o.getInt("provider_id"), s);
        }
        if (services.isEmpty() && player == null) throw new IOException(NO_APPS);
        StringBuilder ids = new StringBuilder();
        for (int id : services.keySet()) ids.append(ids.length() == 0 ? "" : "|").append(id);
        String common = "&language=" + lang() + "&watch_region=" + REGION
                + "&with_watch_monetization_types=" + (player != null ? URLEncoder.encode("flatrate|rent|free|ads", "UTF-8") : "flatrate")
                + "&include_adult=false&sort_by=popularity.desc"
                + (player == null ? "&with_watch_providers=" + URLEncoder.encode(ids.toString(), "UTF-8") : "")
                + (Config.HIDE_ANIMATION ? "&without_genres=" + ANIMATION : "");

        TraktClient trakt = TraktClient.get(context);
        boolean filterWatched = trakt.isConnected();
        int maxPages = filterWatched ? TraktRules.MAX_TMDB_PAGES : 1;
        int trendingMaxPages = filterWatched ? Math.min(3, maxPages) : 1;
        int trendingTarget = Prefs.cards();

        List<Pick> hotMovies = new ArrayList<>(), hotShows = new ArrayList<>();
        int detailThreads = HomeApps.lowRam(context) ? 2 : 4;
        ExecutorService detailPool = Executors.newFixedThreadPool(detailThreads);
        try {
            for (String kind : new String[] {"movie", "tv"}) {
                List<Pick> target = kind.equals("movie") ? hotMovies : hotShows;
                Set<Integer> seenTrending = new HashSet<>();
                for (int page = 1; page <= trendingMaxPages; page++) {
                    JSONObject hotPage = tmdbGet("/trending/" + kind + "/week?language=" + lang() + "&page=" + page);
                    JSONArray hot = hotPage.getJSONArray("results");
                    int totalPages = Math.max(1, hotPage.optInt("total_pages", 1));
                    List<Pick> candidates = new ArrayList<>();
                    int filteredOnPage = 0;
                    for (int i = 0; i < hot.length() && i < 20; i++) {
                        JSONObject item = hot.getJSONObject(i);
                        int id = item.optInt("id", 0);
                        if (id <= 0 || !seenTrending.add(id)) continue;
                        if (filterWatched && trakt.isWatched(kind, id)) {
                            filteredOnPage++;
                            continue;
                        }
                        add(candidates, item, kind);
                    }
                    // Stop after 16 valid trending items per kind (alternate() caps the combined list at 24).
                    for (int i = 0; i < candidates.size() && target.size() < 16; i += detailThreads) {
                        int end = Math.min(candidates.size(), i + detailThreads);
                        List<Future<Pick>> futures = new ArrayList<>(end - i);
                        for (int j = i; j < end; j++) {
                            final Pick pick = candidates.get(j);
                            futures.add(detailPool.submit(() -> {
                                try {
                                    fetchDetails(pick);
                                    return pick.pkg != null ? pick : null;
                                } catch (Exception e) {
                                    return null;
                                }
                            }));
                        }
                        for (Future<Pick> f : futures) {
                            try {
                                Pick resolved = f.get();
                                if (resolved != null && target.size() < 16) target.add(resolved);
                            } catch (Exception ignored) {
                            }
                        }
                    }
                    if (filteredOnPage == 0
                            || !TraktRules.needsMorePages(target.size(), trendingTarget, page, Math.min(trendingMaxPages, totalPages))) {
                        break;
                    }
                }
            }
        } finally {
            detailPool.shutdownNow();
        }
        List<Pick> newMovies = fetchDiscoverPages(
                "/discover/movie?vote_count.gte=30&primary_release_date.gte=" + day(-365)
                        + "&primary_release_date.lte=" + day(0) + common,
                "movie", 20, maxPages, filterWatched, trakt);
        List<Pick> newShows = fetchDiscoverPages(
                "/discover/tv?vote_count.gte=20&first_air_date.lte=" + day(0)
                        + "&air_date.gte=" + day(-90) + "&air_date.lte=" + day(0) + common,
                "tv", 20, maxPages, filterWatched, trakt);

        if (PlexClient.enabled()) {
            try {
                long turn = System.currentTimeMillis() / 3600_000L;
                hotMovies = interleave(hotMovies, withImages(oneOf(PlexClient.picks("movie"), (int) turn)));
                hotShows = interleave(hotShows, withImages(oneOf(PlexClient.picks("tv"), (int) turn)));
            } catch (Exception e) {
                AppLog.w("plex: " + e);
            }
        } else if (!Config.PLEX_URL.trim().isEmpty()) {
            AppLog.w("plex: plex_url must be an https://….plex.direct address (and plex_token set): ignored");
        }
        List<Pick> list = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        alternate(list, seen, hotMovies, hotShows, 24);
        alternate(list, seen, newMovies, newShows, 24);
        if (list.isEmpty()) throw new IOException("TMDB returned no recommendations");
        return list;
    }

    private List<Pick> fetchDiscoverPages(String basePath, String kind, int targetCount, int maxPages,
                                          boolean filterWatched, TraktClient trakt) throws Exception {
        List<Pick> out = new ArrayList<>();
        Set<Integer> seenIds = new HashSet<>();
        for (int page = 1; page <= maxPages; page++) {
            JSONObject resp = tmdbGet(basePath + "&page=" + page);
            JSONArray results = resp.getJSONArray("results");
            int totalPages = Math.max(1, resp.optInt("total_pages", 1));
            for (int i = 0; i < results.length(); i++) {
                JSONObject item = results.getJSONObject(i);
                int id = item.optInt("id", 0);
                if (id <= 0 || !seenIds.add(id)) continue;
                if (filterWatched && trakt.isWatched(kind, id)) continue;
                add(out, item, kind);
            }
            if (!TraktRules.needsMorePages(out.size(), targetCount, page, Math.min(maxPages, totalPages))) break;
        }
        return out;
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

    private static List<Pick> oneOf(List<Pick> list, int period) {
        List<Pick> out = new ArrayList<>();
        if (!list.isEmpty()) out.add(list.get(Math.floorMod(period, list.size())));
        return out;
    }

    private List<Pick> withImages(List<Pick> list) {
        List<Pick> out = new ArrayList<>();
        for (Pick pick : list) {
            try {
                downloadPick(pick);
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

    private static void alternate(List<Pick> out, Set<String> seen, List<Pick> a, List<Pick> b, int max) {
        for (int i = 0; i < Math.max(a.size(), b.size()) && out.size() < max; i++) {
            if (i < a.size() && seen.add(key(a.get(i)))) out.add(a.get(i));
            if (i < b.size() && out.size() < max && seen.add(key(b.get(i)))) out.add(b.get(i));
        }
    }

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
        p.overview = o.optString("overview", "").trim();
        list.add(p);
    }

    private static boolean animated(JSONObject o) {
        JSONArray genres = o.optJSONArray("genre_ids");
        for (int i = 0; genres != null && i < genres.length(); i++) if (genres.optInt(i) == ANIMATION) return true;
        return false;
    }

    static String runtime(int minutes) {
        if (minutes <= 0) return null;
        return minutes >= 60 ? Ui.trf("{h}h {m}m", "h", minutes / 60, "m", minutes % 60) : Ui.trf("{m}m", "m", minutes);
    }

    static String seasons(int n) {
        return n <= 0 ? null : Ui.plural("plural|one:{n} season|other:{n} seasons", n);
    }

    private static boolean hasStreamOrRent(JSONObject region) {
        if (region == null) return false;
        for (String k : new String[] {"flatrate", "rent", "free", "ads"}) {
            JSONArray a = region.optJSONArray(k);
            if (a != null && a.length() > 0) return true;
        }
        return false;
    }

    private void fetchDetails(Pick p) throws Exception {
        JSONObject o = tmdbGet("/" + p.kind + "/" + p.id
                + "?language=" + lang() + "&append_to_response=watch/providers,images,external_ids&include_image_language=null,"
                + Ui.language.replaceAll("-.*", "") + ",en");
        p.title = localizedTitle(p, o);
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
            parts.add(genre(genres.getJSONObject(0).optString("name")));
        }
        String date = o.optString(p.kind.equals("movie") ? "release_date" : "first_air_date", "");
        if (date.length() >= 4) parts.add(date.substring(0, 4));
        String length = p.kind.equals("movie") ? runtime(o.optInt("runtime")) : seasons(o.optInt("number_of_seasons"));
        if (length != null) parts.add(length);
        String rating = ratingText(o.optDouble("vote_average", 0));
        if (rating != null) parts.add(rating);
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
                GenericPlayer gp = activePlayer(context);
                if (gp != null) {
                    p.app = "generic";
                    p.pkg = gp.pkg;
                }
            }
        }
        if (p.app != null) {
            String name = isGenericApp(p.app) ? targetName(context, p) : serviceName(p);
            if (!name.isEmpty()) parts.add(name);
        }
        p.meta = String.join(" · ", parts);
        p.overview = cleanOverview(o.optString("overview", ""));
        p.detailed = true;
    }

    static String ratingText(double voteAverage) {
        return voteAverage > 0.05 ? String.format(Locale.US, "★ %.1f", voteAverage) : null;
    }

    static String cleanOverview(String s) {
        if (s == null || s.isEmpty()) return "";
        return s.replace('\n', ' ').replace('\r', ' ').replaceAll("\\s+", " ").trim();
    }

    String localizedTitle(Pick p, JSONObject o) {
        String field = p.kind.equals("movie") ? "title" : "name";
        String own = o.optString(field, p.title);
        String original = o.optString("original_language");
        String lang = Ui.language.replaceAll("-.*", "");
        if (lang.equals("en") || own.isEmpty() || !own.equals(o.optString("original_" + field))
                || lang.equals(original) || "en".equals(original)) return own;
        try {
            String english = tmdbGet("/" + p.kind + "/" + p.id + "?language=en-US").optString(field);
            return english.isEmpty() ? own : english;
        } catch (Exception e) {
            return own;
        }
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

    private String[] service(String name, int providerId) {
        String n = name.toLowerCase(Locale.ROOT);
        String[] first = null;
        if (n.contains(" channel")) return null;
        for (String[] s : SERVICES) {
            if (s[1].equals("appletv") && providerId != 350) continue;
            if (!(s[0].equals("max") ? n.matches(".*\\bmax\\b.*") : WHOLE_NAME.contains(s[0]) ? n.equals(s[0]) : n.contains(s[0]))) continue;
            if (installed(s[2])) return s;
            if (first == null) first = s;
        }
        return first;
    }

    static List<String[]> installedServices(Context c) {
        List<String[]> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String[] s : SERVICES) {
            if (HomeApps.launchIntent(c.getPackageManager(), s[2]) != null && seen.add(s[1])) {
                out.add(new String[] {s[1], SERVICE_NAME.get(s[1])});
            }
        }
        return out;
    }

    private boolean installed(String pkg) {
        for (String[] s : SERVICES) if (s[2].equals(pkg) && Prefs.serviceOff(s[1])) return false;
        return installedPkgs.computeIfAbsent(pkg, p -> HomeApps.launchIntent(context.getPackageManager(), p) != null);
    }

    private long sourceStamp() {
        GenericPlayer gp = activePlayer(context);
        long stamp = (((key().hashCode() * 31L + REGION.hashCode()) * 31L + (Config.HIDE_ANIMATION ? 1 : 0)) * 31L
                + Config.PLEX_URL.hashCode()) * 31L + (gp == null ? 0 : gp.pkg.hashCode());
        for (String[] service : SERVICES) stamp = stamp * 31L + (installed(service[2]) ? service[2].hashCode() : 0);
        return stamp;
    }

    JSONObject tmdbGet(String path) throws IOException, org.json.JSONException {
        String key = key();
        if (key.isEmpty()) throw new IOException("no TMDB key");
        return request(path, key);
    }

    List<SearchResult> search(String query) throws IOException, org.json.JSONException {
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) return new ArrayList<>();
        JSONObject root = tmdbGet("/search/multi?query=" + URLEncoder.encode(q, "UTF-8")
                + "&language=" + lang() + "&include_adult=false");
        JSONArray results = root.optJSONArray("results");
        List<SearchResult> out = new ArrayList<>();
        if (results == null) return out;
        for (int i = 0; i < results.length() && out.size() < MAX_SEARCH_RESULTS; i++) {
            JSONObject o = results.optJSONObject(i);
            if (o == null) continue;
            String kind = o.optString("media_type", "");
            if (!"movie".equals(kind) && !"tv".equals(kind)) continue;
            int id = o.optInt("id", 0);
            String title = o.optString("movie".equals(kind) ? "title" : "name", "").trim();
            if (id <= 0 || title.isEmpty()) continue;
            Pick p = new Pick();
            p.id = id;
            p.kind = kind;
            p.title = title;
            String poster = o.optString("poster_path", "");
            if (!poster.isEmpty() && !"null".equals(poster)) p.poster = poster;
            String date = o.optString("movie".equals(kind) ? "release_date" : "first_air_date", "");
            String overview = o.optString("overview", "").trim();
            double voteAverage = o.optDouble("vote_average", 0);
            out.add(new SearchResult(p, date, overview, voteAverage));
        }
        return out;
    }

    void resolveSearch(SearchResult r) {
        Pick p = r.pick;
        try {
            GenericPlayer gp = activePlayer(context);
            String append = gp != null ? "external_ids" : "external_ids,watch/providers";
            JSONObject o = tmdbGet("/" + p.kind + "/" + p.id
                    + "?language=" + lang() + "&append_to_response=" + append);
            p.title = localizedTitle(p, o);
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
            JSONObject region = results == null ? null : results.optJSONObject(REGION);
            if (region != null) {
                android.content.pm.PackageManager pm = context.getPackageManager();
                List<String> availableNames = new ArrayList<>();
                for (String bucket : new String[] {"flatrate", "free", "ads", "rent"}) {
                    JSONArray arr = region.optJSONArray(bucket);
                    if (arr == null) continue;
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject prov = arr.optJSONObject(i);
                        if (prov == null) continue;
                        String pName = prov.optString("provider_name", "").trim();
                        int pId = prov.optInt("provider_id", 0);
                        String[] s = service(pName, pId);
                        if (s != null && HomeApps.launchIntent(pm, s[2]) != null) {
                            p.app = s[1];
                            p.pkg = s[2];
                            p.link = null;
                            return;
                        }
                        String display = s != null && SERVICE_NAME.containsKey(s[1]) ? SERVICE_NAME.get(s[1]) : pName;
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

    static String searchStatus(Context c, SearchResult r) {
        if (r == null) return "";
        if (r.pick.pkg != null) return Ui.trf("Open in {app}", "app", targetName(c, r.pick));
        if (r.unavailable != null && !r.unavailable.isEmpty()) {
            return Ui.trf("Available on {app} · app not installed", "app", r.unavailable);
        }
        return Ui.tr("No compatible app available");
    }

    private static final String REJECTED = "TMDB rejected the key";

    private static JSONObject request(String path, String key) throws IOException, org.json.JSONException {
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

    // MARK: - Images

    void downloadPick(Pick p) throws IOException {
        File f = imageFile(p);
        if (!f.exists()) fetchFile(f, p.id < 0
                ? PlexClient.open("/photo/:/transcode?width=1920&height=1080&minSize=1&url=" + URLEncoder.encode(p.backdrop, "UTF-8"))
                : (HttpURLConnection) new URL(IMAGES + p.backdrop).openConnection());
        File poster = posterFile(p);
        if (poster == null || poster.exists()) return;
        try {
            fetchFile(poster, p.id < 0
                    ? PlexClient.open("/photo/:/transcode?width=500&height=750&minSize=1&url=" + URLEncoder.encode(p.poster, "UTF-8"))
                    : (HttpURLConnection) new URL(POSTERS + p.poster).openConnection());
        } catch (IOException e) {
            AppLog.w("poster: " + e.getMessage());
        }
    }

    private File posterFile(Pick p) {
        return p.poster == null || p.poster.isEmpty() ? null : new File(new File(context.getCacheDir(), "recs"), "p" + p.poster.replace("/", ""));
    }

    private void fetchFile(File f, HttpURLConnection c) throws IOException {
        f.getParentFile().mkdirs();
        File part = new File(f.getPath() + ".part");
        c.setConnectTimeout(8000);
        c.setReadTimeout(20000);
        try {
            int code = c.getResponseCode();
            if (code != 200) throw new IOException("HTTP " + code);
            try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(part)) {
                byte[] buffer = new byte[16384];
                int n;
                while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
            }
        } catch (IOException e) {
            part.delete();
            throw e;
        } finally {
            c.disconnect();
        }
        if (!part.renameTo(f)) throw new IOException("couldn't save the image");
        prune(f.getParentFile());
    }

    void decodePick(Pick p, boolean wantBackground, boolean notify) {
        final String key = p.backdrop;
        if (key == null) return;
        synchronized (images) {
            Backdrop existing = images.get(key);
            if (existing != null && (!wantBackground || existing.hasBackground())) return;
        }
        File f = imageFile(p);
        if (!f.exists()) return;
        try {
            int targetW = Backdrop.WIDE_W;
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getPath(), bounds);
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = 1;
            while (bounds.outWidth / (opts.inSampleSize * 2) >= targetW) opts.inSampleSize *= 2;
            Bitmap b = BitmapFactory.decodeFile(f.getPath(), opts);
            if (b == null) throw new IOException("unreadable image");
            Backdrop backdrop = wantBackground ? Backdrop.make(b) : Backdrop.makeCard(b);
            Poster poster = loadPoster(p);
            synchronized (images) {
                Backdrop current = images.get(key);
                if (current == null || !current.hasBackground() || backdrop.hasBackground()) {
                    images.put(key, backdrop);
                }
                if (backdrop.hasBackground()) trimFullBackdrops(key);
                if (poster != null) posters.put(key, poster);
                int maxImages = imageCacheLimit(0);
                while (images.size() > maxImages) images.remove(images.keySet().iterator().next());
                posters.keySet().retainAll(images.keySet());
                images.notifyAll();
            }
            if (notify) notifyListeners();
            if (poster == null) fetchMissingPoster(p, key);
        } catch (Throwable e) {
            f.delete();
            AppLog.w("recommendation image: " + e.getMessage());
        }
    }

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
                            ? PlexClient.open("/photo/:/transcode?width=500&height=750&minSize=1&url=" + URLEncoder.encode(p.poster, "UTF-8"))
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
            } catch (Throwable e) {
                AppLog.w("poster: " + e.getMessage());
            } finally {
                synchronized (posterPending) { posterPending.remove(key); }
            }
        });
    }

    private Poster loadPoster(Pick p) {
        File f = posterFile(p);
        if (f == null || !f.exists()) return null;
        Bitmap full = BitmapFactory.decodeFile(f.getPath());
        if (full == null) {
            f.delete();
            return null;
        }
        Bitmap card = Backdrop.card(full, Backdrop.TALL_W, Backdrop.TALL_H);
        if (card != full && !full.isRecycled()) full.recycle();
        return new Poster(card);
    }

    Poster poster(Pick p) {
        synchronized (images) {
            return p == null || p.backdrop == null ? null : posters.get(p.backdrop);
        }
    }

    void trim() {
        Set<String> keep = new HashSet<>();
        for (Pick p : watchEnricher.picks()) if (p.backdrop != null) keep.add(p.backdrop);
        for (Pick p : now(null)) if (p.backdrop != null) keep.add(p.backdrop);
        synchronized (images) {
            images.keySet().retainAll(keep);
            posters.keySet().retainAll(keep);
        }
    }

    private void prune(File dir) {
        long stale = System.currentTimeMillis() - 10 * 60_000L;
        File[] parts = dir.listFiles((d, name) -> name.endsWith(".part"));
        for (int i = 0; parts != null && i < parts.length; i++) {
            if (parts[i].lastModified() < stale) parts[i].delete();
        }
        File[] files = dir.listFiles((d, name) -> !name.endsWith(".part"));
        if (files == null || files.length <= 60) return;
        Set<String> keep = new HashSet<>();
        for (Pick p : watchEnricher.picks()) {
            if (p.backdrop != null) keep.add(imageFile(p).getName());
            File pf = posterFile(p);
            if (pf != null) keep.add(pf.getName());
        }
        for (Pick p : picks) {
            if (p.backdrop != null) keep.add(imageFile(p).getName());
            File pf = posterFile(p);
            if (pf != null) keep.add(pf.getName());
        }
        int limit = Math.max(60, keep.size() + 12);
        if (files.length <= limit) return;
        Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        int remove = files.length - limit;
        for (int i = 0; i < files.length && remove > 0; i++) {
            if (keep.contains(files[i].getName())) continue;
            if (files[i].delete()) remove--;
        }
    }

    private void save() {
        try {
            JSONArray a = new JSONArray();
            for (Pick p : picks) {
                a.put(new JSONObject().put("id", p.id).put("kind", p.kind).put("title", p.title).put("backdrop", p.backdrop)
                        .put("poster", p.poster == null ? "" : p.poster).put("imdb", p.imdb == null ? "" : p.imdb)
                        .put("link", p.link == null ? "" : p.link)
                        .put("meta", p.meta).put("overview", p.overview == null ? "" : p.overview)
                        .put("app", p.app == null ? "" : p.app).put("pkg", p.pkg == null ? "" : p.pkg)
                        .put("detailed", p.detailed));
            }
            SharedPreferences.Editor e = cache.edit().putString("picks", a.toString()).putInt("period", period).putLong("listAt", listAt)
                    .putString("language", listLanguage)
                    .putLong("keyStamp", keyStamp).putInt("version", CACHE_VERSION);
            Set<String> keep = new HashSet<>();
            for (Pick p : picks) keep.add(WatchmodeClient.linkKey(p));
            for (String k : cache.getAll().keySet()) {
                if ((k.startsWith("wm:") || k.startsWith("wm2:")) && !k.equals("wm:refused") && !keep.contains(k)) e.remove(k);
            }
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
            p.overview = o.optString("overview", "");
            p.app = o.optString("app").isEmpty() ? null : o.optString("app");
            p.pkg = o.optString("pkg").isEmpty() ? null : o.optString("pkg");
            p.detailed = o.optBoolean("detailed");
            out.add(p);
        }
        return out;
    }
}
