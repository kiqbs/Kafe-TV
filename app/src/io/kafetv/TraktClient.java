package io.kafetv;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Trakt.tv client for TV-friendly OAuth Device Authentication and background watched-history sync.
 * Persists watched TMDB IDs locally so the home screen filters instantly without blocking on network.
 * Secrets and OAuth tokens are never logged.
 */
final class TraktClient {
    private static final String API = "https://api.trakt.tv";
    private static final String CACHE_FILE = "trakt-watched.json";
    private static final int TIMEOUT_MS = 10_000;

    interface Listener { void onTraktUpdated(); }

    static final class DeviceCode {
        final String deviceCode;
        final String userCode;
        final String verificationUrl;
        final int expiresIn;
        final int interval;

        DeviceCode(String deviceCode, String userCode, String verificationUrl, int expiresIn, int interval) {
            this.deviceCode = deviceCode;
            this.userCode = userCode;
            this.verificationUrl = verificationUrl;
            this.expiresIn = expiresIn;
            this.interval = interval;
        }
    }

    static final class PollResult {
        static final int OK = 0, PENDING = 1, SLOW_DOWN = 2, EXPIRED = 3, DENIED = 4, ERROR = 5;
        final int status;
        final String message;

        PollResult(int status, String message) {
            this.status = status;
            this.message = message == null ? "" : message;
        }
    }

    private static final class HttpResult {
        final int code;
        final String body;

        HttpResult(int code, String body) {
            this.code = code;
            this.body = body;
        }
    }

    private static TraktClient instance;

    static synchronized TraktClient get(Context c) {
        if (instance == null) instance = new TraktClient(c.getApplicationContext());
        return instance;
    }

    private final Context context;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Listener> listeners = new ArrayList<>();

    private volatile Set<Integer> watchedMovies = Collections.emptySet();
    private volatile Set<Integer> watchedShows = Collections.emptySet();
    private volatile String moviesWatchedAt = "";
    private volatile String showsWatchedAt = "";
    private volatile long lastSyncAt;
    private volatile long failedAt;
    private volatile long cacheStamp = -1L;
    private volatile boolean syncing;
    private volatile String lastError = "";

    private TraktClient(Context c) {
        this.context = c;
        loadCache();
    }

    void addListener(Listener l) {
        if (l != null && !listeners.contains(l)) listeners.add(l);
    }

    void removeListener(Listener l) {
        listeners.remove(l);
    }

    boolean hasCredentials() {
        return !Config.LITE && !Prefs.traktClientId().isEmpty() && !Prefs.traktClientSecret().isEmpty();
    }

    boolean isConnected() {
        return hasCredentials() && !Prefs.traktAccessToken().isEmpty();
    }

    boolean isSyncing() { return syncing; }
    long lastSyncAt() { return lastSyncAt; }
    String lastError() { return lastError; }
    int watchedMovieCount() { return watchedMovies.size(); }
    int watchedShowCount() { return watchedShows.size(); }

    boolean isWatched(String kind, int tmdbId) {
        if (!isConnected()) return false;
        return TraktRules.isWatched(kind, tmdbId, watchedMovies, watchedShows);
    }

    /** Reloads the local watched cache if another process (:home) updated or deleted it. */
    void reloadCacheIfChanged() {
        File f = cacheFile();
        long stamp = f.exists() ? f.lastModified() * 31L + f.length() : 0L;
        if (stamp == cacheStamp) return;
        if (stamp == 0L) {
            watchedMovies = Collections.emptySet();
            watchedShows = Collections.emptySet();
            moviesWatchedAt = "";
            showsWatchedAt = "";
            lastSyncAt = 0L;
            cacheStamp = 0L;
        } else {
            loadCache();
        }
    }

    /** Checks local cache first and triggers a background sync only when stale. Never blocks UI. */
    void syncIfStale() {
        if (!isConnected() || syncing) return;
        long now = System.currentTimeMillis();
        if (!TraktRules.shouldSync(lastSyncAt, failedAt, now)) return;
        syncAsync(false, null);
    }

    /** Runs a background sync immediately (e.g., after connecting or clicking "Sync now"). */
    void syncNow(Runnable onDone) {
        if (!isConnected()) {
            if (onDone != null) main.post(onDone);
            return;
        }
        syncAsync(true, onDone);
    }

    private void syncAsync(boolean force, Runnable onDone) {
        if (syncing) {
            if (onDone != null) main.post(onDone);
            return;
        }
        syncing = true;
        lastError = "";
        notifyListeners();
        io.execute(() -> {
            boolean changed = false;
            try {
                String token = ensureFreshToken();
                if (token == null || token.isEmpty()) {
                    throw new IOException(Ui.tr("Trakt session expired. Please reconnect."));
                }
                String clientId = Prefs.traktClientId();
                HttpResult actRes = request("GET", "/sync/last_activities", null, clientId, token);
                if (actRes.code == 401) {
                    token = refreshToken();
                    if (token == null || token.isEmpty()) {
                        throw new IOException(Ui.tr("Trakt session expired. Please reconnect."));
                    }
                    actRes = request("GET", "/sync/last_activities", null, clientId, token);
                }
                if (actRes.code != 200) {
                    throw new IOException("HTTP " + actRes.code);
                }
                JSONObject activities = new JSONObject(actRes.body);
                JSONObject moviesObj = activities.optJSONObject("movies");
                JSONObject episodesObj = activities.optJSONObject("episodes");
                String remoteMoviesAt = moviesObj == null || moviesObj.isNull("watched_at")
                        ? "" : moviesObj.optString("watched_at", "");
                String remoteShowsAt = episodesObj == null || episodesObj.isNull("watched_at")
                        ? "" : episodesObj.optString("watched_at", "");

                Set<Integer> nextMovies = watchedMovies;
                Set<Integer> nextShows = watchedShows;
                String nextMoviesAt = moviesWatchedAt;
                String nextShowsAt = showsWatchedAt;

                if (TraktRules.shouldFetchMovies(remoteMoviesAt, moviesWatchedAt, force)) {
                    HttpResult mRes = request("GET", "/sync/watched/movies", null, clientId, token);
                    if (mRes.code != 200) throw new IOException("HTTP " + mRes.code);
                    Set<Integer> parsed = parseWatchedMovies(new JSONArray(mRes.body));
                    if (!parsed.equals(nextMovies)) changed = true;
                    nextMovies = parsed;
                    nextMoviesAt = remoteMoviesAt;
                }

                if (TraktRules.shouldFetchShows(remoteShowsAt, showsWatchedAt, force)) {
                    HttpResult sRes = request("GET", "/sync/watched/shows?extended=full", null, clientId, token);
                    if (sRes.code != 200) throw new IOException("HTTP " + sRes.code);
                    Set<Integer> parsed = parseCompletedShows(new JSONArray(sRes.body));
                    if (!parsed.equals(nextShows)) changed = true;
                    nextShows = parsed;
                    nextShowsAt = remoteShowsAt;
                }

                watchedMovies = Collections.unmodifiableSet(nextMovies);
                watchedShows = Collections.unmodifiableSet(nextShows);
                moviesWatchedAt = nextMoviesAt;
                showsWatchedAt = nextShowsAt;
                lastSyncAt = System.currentTimeMillis();
                failedAt = 0L;
                lastError = "";
                saveCache();

                if (changed) {
                    Recs.get(context).onTraktChanged();
                }
            } catch (Throwable e) {
                failedAt = System.currentTimeMillis();
                lastError = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                AppLog.w("trakt sync: " + lastError);
            } finally {
                syncing = false;
                notifyListeners();
                if (onDone != null) main.post(onDone);
            }
        });
    }

    /** Disconnects the Trakt account (clears OAuth tokens and local watched cache, keeps Client ID/Secret). */
    void disconnect() {
        Prefs.clearTraktTokens();
        clearLocalCache();
        Recs.get(context).onTraktChanged();
        notifyListeners();
    }

    /** Removes Trakt Client ID/Secret as well as tokens and cache. */
    void clearAll() {
        Prefs.clearTraktCredentials();
        clearLocalCache();
        Recs.get(context).onTraktChanged();
        notifyListeners();
    }

    private void clearLocalCache() {
        watchedMovies = Collections.emptySet();
        watchedShows = Collections.emptySet();
        moviesWatchedAt = "";
        showsWatchedAt = "";
        lastSyncAt = 0L;
        failedAt = 0L;
        lastError = "";
        try {
            File f = cacheFile();
            if (f.exists()) f.delete();
        } catch (Exception ignored) {
        }
        cacheStamp = 0L;
    }

    // MARK: - Device Auth Flow

    /** Requests a new TV device activation code from Trakt. Must be called off the UI thread. */
    DeviceCode requestDeviceCode() throws Exception {
        String clientId = Prefs.traktClientId();
        if (clientId.isEmpty()) throw new IOException(Ui.tr("Trakt credentials not set."));
        JSONObject payload = new JSONObject().put("client_id", clientId);
        HttpResult res = request("POST", "/oauth/device/code", payload.toString(), clientId, null);
        if (res.code == 401 || res.code == 403) {
            throw new IOException(Ui.tr("Trakt refused the Client ID or Client Secret."));
        }
        if (res.code != 200) throw new IOException("HTTP " + res.code);
        JSONObject o = new JSONObject(res.body);
        String deviceCode = o.getString("device_code");
        String userCode = o.getString("user_code");
        String url = o.optString("verification_url", "https://trakt.tv/activate");
        int expiresIn = o.optInt("expires_in", 600);
        int interval = Math.max(2, o.optInt("interval", 5));
        return new DeviceCode(deviceCode, userCode, url, expiresIn, interval);
    }

    /** Polls Trakt once for device code approval. Must be called off the UI thread. */
    PollResult pollDeviceToken(String deviceCode) {
        String clientId = Prefs.traktClientId();
        String clientSecret = Prefs.traktClientSecret();
        if (clientId.isEmpty() || clientSecret.isEmpty()) {
            return new PollResult(PollResult.ERROR, Ui.tr("Trakt credentials not set."));
        }
        try {
            JSONObject payload = new JSONObject()
                    .put("code", deviceCode)
                    .put("client_id", clientId)
                    .put("client_secret", clientSecret);
            HttpResult res = request("POST", "/oauth/device/token", payload.toString(), clientId, null);
            if (res.code == 200) {
                JSONObject o = new JSONObject(res.body);
                String access = o.getString("access_token");
                String refresh = o.optString("refresh_token", "");
                long expiresInSec = o.optLong("expires_in", 86400L);
                long createdAtSec = o.optLong("created_at", System.currentTimeMillis() / 1000L);
                long expiresAtMs = (createdAtSec + expiresInSec) * 1000L;
                String username = fetchUsername(clientId, access);
                Prefs.setTraktTokens(access, refresh, expiresAtMs, username);
                return new PollResult(PollResult.OK, username);
            }
            if (res.code == 400) return new PollResult(PollResult.PENDING, "");
            if (res.code == 429) return new PollResult(PollResult.SLOW_DOWN, "");
            if (res.code == 409 || res.code == 410) return new PollResult(PollResult.EXPIRED, Ui.tr("This code has expired."));
            if (res.code == 418) return new PollResult(PollResult.DENIED, Ui.tr("Authorization was denied."));
            if (res.code == 401 || res.code == 403) {
                return new PollResult(PollResult.ERROR, Ui.tr("Trakt refused the Client ID or Client Secret."));
            }
            return new PollResult(PollResult.ERROR, "HTTP " + res.code);
        } catch (Throwable e) {
            return new PollResult(PollResult.ERROR, e.getMessage());
        }
    }

    private String fetchUsername(String clientId, String accessToken) {
        try {
            HttpResult res = request("GET", "/users/settings", null, clientId, accessToken);
            if (res.code == 200) {
                JSONObject user = new JSONObject(res.body).optJSONObject("user");
                if (user != null) {
                    String name = user.optString("username", "").trim();
                    if (!name.isEmpty()) return name;
                }
            }
        } catch (Exception ignored) {
        }
        return "";
    }

    private String ensureFreshToken() throws Exception {
        String access = Prefs.traktAccessToken();
        if (access.isEmpty()) return "";
        if (!TraktRules.isTokenExpiring(Prefs.traktExpiresAt(), System.currentTimeMillis())) {
            return access;
        }
        return refreshToken();
    }

    private String refreshToken() throws Exception {
        String refresh = Prefs.traktRefreshToken();
        String clientId = Prefs.traktClientId();
        String clientSecret = Prefs.traktClientSecret();
        if (refresh.isEmpty() || clientId.isEmpty() || clientSecret.isEmpty()) {
            Prefs.clearTraktTokens();
            return "";
        }
        JSONObject payload = new JSONObject()
                .put("refresh_token", refresh)
                .put("client_id", clientId)
                .put("client_secret", clientSecret)
                .put("redirect_uri", "urn:ietf:wg:oauth:2.0:oob")
                .put("grant_type", "refresh_token");
        HttpResult res = request("POST", "/oauth/token", payload.toString(), clientId, null);
        if (res.code == 200) {
            JSONObject o = new JSONObject(res.body);
            String newAccess = o.getString("access_token");
            String newRefresh = o.optString("refresh_token", refresh);
            long expiresInSec = o.optLong("expires_in", 86400L);
            long createdAtSec = o.optLong("created_at", System.currentTimeMillis() / 1000L);
            long expiresAtMs = (createdAtSec + expiresInSec) * 1000L;
            Prefs.setTraktTokens(newAccess, newRefresh, expiresAtMs, Prefs.traktUsername());
            return newAccess;
        }
        if (res.code == 400 || res.code == 401) {
            Prefs.clearTraktTokens();
            return "";
        }
        throw new IOException("HTTP " + res.code);
    }

    // MARK: - Parsing & Cache

    static Set<Integer> parseWatchedMovies(JSONArray arr) {
        Set<Integer> out = new HashSet<>();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject entry = arr.optJSONObject(i);
            if (entry == null) continue;
            JSONObject movie = entry.optJSONObject("movie");
            JSONObject ids = movie == null ? null : movie.optJSONObject("ids");
            int tmdb = ids == null ? 0 : ids.optInt("tmdb", 0);
            if (tmdb > 0) out.add(tmdb);
        }
        return out;
    }

    static Set<Integer> parseCompletedShows(JSONArray arr) {
        Set<Integer> out = new HashSet<>();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject entry = arr.optJSONObject(i);
            if (entry == null) continue;
            JSONObject show = entry.optJSONObject("show");
            if (show == null) continue;
            JSONObject ids = show.optJSONObject("ids");
            int tmdb = ids == null ? 0 : ids.optInt("tmdb", 0);
            if (tmdb <= 0) continue;
            int aired = show.optInt("aired_episodes", 0);
            int watchedRegular = 0;
            JSONArray seasons = entry.optJSONArray("seasons");
            if (seasons != null) {
                for (int s = 0; s < seasons.length(); s++) {
                    JSONObject season = seasons.optJSONObject(s);
                    if (season == null || season.optInt("number", 0) <= 0) continue;
                    JSONArray episodes = season.optJSONArray("episodes");
                    if (episodes != null) watchedRegular += episodes.length();
                }
            }
            if (TraktRules.isShowCompleted(watchedRegular, aired)) {
                out.add(tmdb);
            }
        }
        return out;
    }

    private File cacheFile() {
        return new File(context.getFilesDir(), CACHE_FILE);
    }

    private void loadCache() {
        File f = cacheFile();
        if (!f.exists()) {
            cacheStamp = 0L;
            return;
        }
        try (FileInputStream in = new FileInputStream(f)) {
            JSONObject o = new JSONObject(Ui.readUtf8(in));
            Set<Integer> movies = new HashSet<>();
            JSONArray mArr = o.optJSONArray("movies");
            if (mArr != null) {
                for (int i = 0; i < mArr.length(); i++) {
                    int id = mArr.optInt(i, 0);
                    if (id > 0) movies.add(id);
                }
            }
            Set<Integer> shows = new HashSet<>();
            JSONArray sArr = o.optJSONArray("shows");
            if (sArr != null) {
                for (int i = 0; i < sArr.length(); i++) {
                    int id = sArr.optInt(i, 0);
                    if (id > 0) shows.add(id);
                }
            }
            watchedMovies = Collections.unmodifiableSet(movies);
            watchedShows = Collections.unmodifiableSet(shows);
            moviesWatchedAt = o.optString("moviesWatchedAt", "");
            showsWatchedAt = o.optString("showsWatchedAt", "");
            lastSyncAt = o.optLong("lastSyncAt", 0L);
            cacheStamp = f.lastModified() * 31L + f.length();
        } catch (Exception e) {
            AppLog.w("trakt cache read: " + e.getMessage());
        }
    }

    private void saveCache() {
        try {
            JSONArray mArr = new JSONArray();
            for (int id : watchedMovies) mArr.put(id);
            JSONArray sArr = new JSONArray();
            for (int id : watchedShows) sArr.put(id);
            JSONObject o = new JSONObject()
                    .put("movies", mArr)
                    .put("shows", sArr)
                    .put("moviesWatchedAt", moviesWatchedAt)
                    .put("showsWatchedAt", showsWatchedAt)
                    .put("lastSyncAt", lastSyncAt);
            File f = cacheFile();
            Ui.writeAtomic(f, o.toString().getBytes(StandardCharsets.UTF_8), false);
            cacheStamp = f.lastModified() * 31L + f.length();
        } catch (Exception e) {
            AppLog.w("trakt cache write: " + e.getMessage());
        }
    }

    private void notifyListeners() {
        main.post(() -> {
            for (Listener l : new ArrayList<>(listeners)) l.onTraktUpdated();
        });
    }

    private static HttpResult request(String method, String path, String jsonBody, String clientId, String bearerToken) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(API + path).openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(TIMEOUT_MS);
        c.setReadTimeout(TIMEOUT_MS);
        c.setRequestProperty("User-Agent", "KafeTV");
        c.setRequestProperty("Content-Type", "application/json");
        c.setRequestProperty("trakt-api-version", "2");
        c.setRequestProperty("trakt-api-key", clientId);
        if (bearerToken != null && !bearerToken.isEmpty()) {
            c.setRequestProperty("Authorization", "Bearer " + bearerToken);
        }
        try {
            if (jsonBody != null) {
                byte[] bytes = jsonBody.getBytes(StandardCharsets.UTF_8);
                c.setDoOutput(true);
                c.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream out = c.getOutputStream()) {
                    out.write(bytes);
                }
            }
            int code = c.getResponseCode();
            InputStream stream = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String body = "";
            if (stream != null) {
                try (InputStream in = stream) {
                    body = Ui.readUtf8(in);
                }
            }
            return new HttpResult(code, body);
        } finally {
            c.disconnect();
        }
    }
}
