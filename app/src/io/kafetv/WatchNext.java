package io.kafetv;

import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.media.tv.TvContract;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * What you were watching in your apps, from Android TV's own lists (TvContract, needs READ_TV_LISTINGS): the system
 * Watch Next list, where Prime Video, Disney+, HBO Max, Plex and others note what you left half-way, and the home
 * screen channels some apps publish under the name "Continue Watching" instead (Stremio). Newest first, a few per app,
 * so one show doesn't fill the row.
 */
final class WatchNext {
    private WatchNext() {}

    static final String PERMISSION = "android.permission.READ_TV_LISTINGS";
    /** Declared by apps that write the TV's lists (apps can also write their own rows and Watch Next without it). */
    private static final String WRITE_EPG = "com.android.providers.tv.permission.WRITE_EPG_DATA";
    static final int PER_APP = 3, MAX = 3;
    /** Channel names that mean "continue watching" (apps name their own channel). */
    private static final Set<String> CHANNEL_NAMES = new HashSet<>(java.util.Arrays.asList(
            "continue watching", "seguir viendo", "continuar viendo", "continuar assistindo", "continue assistindo"));

    static final class Item {
        String pkg, title, episode;     // episode: "S2 E5" (in the TV's language) or the episode's title, or null
        String app;                     // the app's name, for the card's details line
        String providerId;              // internal_provider_id from TvContract (sometimes carries IMDb/TMDB id)
        int type = -1;                  // TvContract.PreviewPrograms.COLUMN_TYPE (-1 when unknown)
        long duration, position, engaged;
        String intent;
        final Uri pictureUri;
        final String pictureKey, bannerKey;
        private final String picture;

        Item(String pkg, String poster, String thumbnail) {
            this.pkg = pkg;
            picture = thumbnail != null ? thumbnail : poster;
            Uri uri = picture == null ? null : Uri.parse(picture);
            pictureUri = uri != null && ("content".equalsIgnoreCase(uri.getScheme())
                    || "android.resource".equalsIgnoreCase(uri.getScheme())) ? uri : null;
            pictureKey = pictureUri == null ? null : picture;
            bannerKey = "banner:" + pkg;
        }

        /** True when TvContract says this is a TV series/season/episode, or season/episode info is present. */
        boolean isTv() {
            return type == TvContract.PreviewPrograms.TYPE_TV_SERIES
                    || type == TvContract.PreviewPrograms.TYPE_TV_SEASON
                    || type == TvContract.PreviewPrograms.TYPE_TV_EPISODE
                    || episode != null;
        }

        /** True when TvContract explicitly says this is a movie (and no episode info contradicts it). */
        boolean isMovie() {
            return type == TvContract.PreviewPrograms.TYPE_MOVIE && episode == null;
        }

        /** The picture for a 16:9 card: the thumbnail (usually 16:9) before the poster. */
        String picture() {
            return picture;
        }

        /** 0 to 1, or -1 when there is no position worth showing (not started, or no length). */
        float progress() {
            if (duration <= 0 || position < 1000 || position >= duration) return -1;
            return (float) position / duration;
        }
    }

    /** How a hidden item is remembered: its app and title (apps can't be asked to drop another app's entry). */
    static String hideKey(Item it) {
        return it.pkg + "|" + it.title;
    }

    static boolean allowed(Context c) {
        return c.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED;
    }

    /** Last loaded items from SharedPreferences, for instant cold start before TvContract is queried. */
    static List<Item> cached(Context c) {
        if (!allowed(c)) return Collections.emptyList();
        String raw = c.getSharedPreferences("watchnext", Context.MODE_PRIVATE).getString("items", null);
        if (raw == null || raw.isEmpty()) return Collections.emptyList();
        Set<String> off = Prefs.watchOff(), hidden = Prefs.watchHidden();
        List<Item> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(raw);
            for (int i = 0; i < a.length() && out.size() < MAX; i++) {
                JSONObject o = a.optJSONObject(i);
                if (o == null) continue;
                String pkg = o.optString("pkg", ""), title = o.optString("title", "");
                if (pkg.isEmpty() || title.isEmpty()) continue;
                String pic = o.optString("picture", "");
                Item it = new Item(pkg, null, pic.isEmpty() ? null : pic);
                it.title = title;
                String ep = o.optString("episode", "");
                it.episode = ep.isEmpty() ? null : ep;
                it.app = o.optString("app", "");
                String pid = o.optString("providerId", "");
                it.providerId = pid.isEmpty() ? null : pid;
                it.type = o.optInt("type", -1);
                it.duration = o.optLong("duration", 0);
                it.position = o.optLong("position", 0);
                it.engaged = o.optLong("engaged", 0);
                String intent = o.optString("intent", "");
                it.intent = intent.isEmpty() ? null : intent;
                if (off.contains(it.pkg) || hidden.contains(hideKey(it))) continue;
                out.add(it);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    /** Persists the current Continue Watching items (up to MAX) so the next cold start opens on Continue directly. */
    static void saveCache(Context c, List<Item> items) {
        try {
            JSONArray a = new JSONArray();
            if (items != null) {
                for (int i = 0; i < items.size() && i < MAX; i++) {
                    Item it = items.get(i);
                    a.put(new JSONObject()
                            .put("pkg", it.pkg)
                            .put("title", it.title)
                            .put("episode", it.episode == null ? "" : it.episode)
                            .put("app", it.app == null ? "" : it.app)
                            .put("providerId", it.providerId == null ? "" : it.providerId)
                            .put("type", it.type)
                            .put("duration", it.duration)
                            .put("position", it.position)
                            .put("engaged", it.engaged)
                            .put("intent", it.intent == null ? "" : it.intent)
                            .put("picture", it.picture() == null ? "" : it.picture()));
                }
            }
            SharedPreferences sp = c.getSharedPreferences("watchnext", Context.MODE_PRIVATE);
            sp.edit().putString("items", a.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    /** Everything to show, newest first (off the main thread: these are content provider queries). */
    static List<Item> load(Context c) {
        List<Item> out = loadFresh(c);
        return out == null ? Collections.emptyList() : out;
    }

    /**
     * Same as {@link #load(Context)}, but returns null when TvProvider couldn't be read (e.g. still starting right
     * after boot), so the caller can keep the cached items and retry shortly instead of flashing Explore.
     */
    static List<Item> loadFresh(Context c) {
        if (!allowed(c)) return Collections.emptyList();
        ContentResolver cr = c.getContentResolver();
        boolean[] ok = new boolean[1];
        List<Item> all = new ArrayList<>(read(cr, TvContract.WatchNextPrograms.CONTENT_URI, ok));
        boolean anyOk = ok[0];
        for (long channel : continueChannels(cr, c.getPackageName())) {
            ok[0] = false;
            all.addAll(read(cr, TvContract.buildPreviewProgramsUriForChannel(channel), ok));
            anyOk |= ok[0];
        }
        if (!anyOk) return null;
        Set<String> off = Prefs.watchOff(), hidden = Prefs.watchHidden();
        for (java.util.Iterator<Item> i = all.iterator(); i.hasNext(); ) {
            Item it = i.next();
            if (off.contains(it.pkg) || hidden.contains(hideKey(it))) i.remove();
        }
        Collections.sort(all, (a, b) -> Long.compare(b.engaged, a.engaged));
        List<Item> out = new ArrayList<>();
        Map<String, Integer> perApp = new HashMap<>();
        Set<String> seen = new HashSet<>();
        for (Item it : all) {
            String key = it.pkg + "|" + (it.intent != null ? it.intent : it.title);
            int n = perApp.containsKey(it.pkg) ? perApp.get(it.pkg) : 0;
            if (n >= PER_APP || !seen.add(key)) continue;
            perApp.put(it.pkg, n + 1);
            it.app = appName(c, it.pkg);
            out.add(it);
            if (out.size() >= MAX) break;
        }
        saveCache(c, out);
        return out;
    }

    /**
     * The apps that can feed Continue Watching (Settings, off the main thread): those allowed to write Android TV's
     * lists, plus any publishing right now. As {package, name}, sorted by name, without Kafe TV.
     */
    static List<String[]> sources(Context c) {
        Set<String> pkgs = new HashSet<>();
        PackageManager pm = c.getPackageManager();
        try {
            for (android.content.pm.PackageInfo p : pm.getInstalledPackages(PackageManager.GET_PERMISSIONS)) {
                if (p.requestedPermissions == null) continue;
                for (String perm : p.requestedPermissions) {
                    if (WRITE_EPG.equals(perm)) { pkgs.add(p.packageName); break; }
                }
            }
        } catch (RuntimeException e) {
            AppLog.w("continue watching apps: " + e.getMessage());
        }
        if (allowed(c)) {
            ContentResolver cr = c.getContentResolver();
            packages(cr, TvContract.WatchNextPrograms.CONTENT_URI, TvContract.WatchNextPrograms.COLUMN_PACKAGE_NAME, null, pkgs);
            // Home screen rows (not the tuner's channels): apps write these, and Watch Next, without any permission.
            packages(cr, TvContract.Channels.CONTENT_URI, TvContract.Channels.COLUMN_PACKAGE_NAME, TvContract.Channels.COLUMN_TYPE, pkgs);
        }
        pkgs.remove(c.getPackageName());
        // Only apps you can open from the TV: leaves out system pieces (Shell) and home screens (other launchers),
        // which ask for the permission but have nothing to resume.
        Set<String> homes = new HashSet<>();
        for (android.content.pm.ResolveInfo ri : pm.queryIntentActivities(
                new android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME), 0)) {
            homes.add(ri.activityInfo.packageName);
        }
        List<String[]> out = new ArrayList<>();
        for (String p : pkgs) {
            if (homes.contains(p) || HomeApps.launchIntent(pm, p) == null) continue;
            String name = appName(c, p);
            out.add(new String[] {p, name.isEmpty() ? p : name});
        }
        Collections.sort(out, (a, b) -> a[1].toLowerCase(Locale.ROOT).compareTo(b[1].toLowerCase(Locale.ROOT)));
        return out;
    }

    /** The packages in a TvContract table (only preview channels when typeColumn is given). */
    private static void packages(ContentResolver cr, Uri uri, String column, String typeColumn, Set<String> out) {
        String[] projection = typeColumn == null ? new String[] {column} : new String[] {column, typeColumn};
        try (Cursor cur = cr.query(uri, projection, null, null, null)) {
            if (cur == null) return;
            while (cur.moveToNext()) {
                if (typeColumn != null && !TvContract.Channels.TYPE_PREVIEW.equals(cur.getString(1))) continue;
                String p = cur.isNull(0) ? null : cur.getString(0);
                if (p != null) out.add(p);
            }
        } catch (RuntimeException e) {
            AppLog.w("continue watching apps " + uri + ": " + e.getMessage());
        }
    }

    private static String appName(Context c, String pkg) {
        try {
            PackageManager pm = c.getPackageManager();
            return String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)));
        } catch (PackageManager.NameNotFoundException e) {
            return "";
        }
    }

    private static List<Long> continueChannels(ContentResolver cr, String self) {
        List<Long> ids = new ArrayList<>();
        try (Cursor cur = cr.query(TvContract.Channels.CONTENT_URI,
                new String[] {TvContract.Channels._ID, TvContract.Channels.COLUMN_DISPLAY_NAME,
                        TvContract.Channels.COLUMN_PACKAGE_NAME}, null, null, null)) {
            if (cur == null) return ids;
            int id = cur.getColumnIndex(TvContract.Channels._ID);
            int name = cur.getColumnIndex(TvContract.Channels.COLUMN_DISPLAY_NAME);
            int pkg = cur.getColumnIndex(TvContract.Channels.COLUMN_PACKAGE_NAME);
            while (cur.moveToNext()) {
                String n = name < 0 ? null : cur.getString(name), p = pkg < 0 ? null : cur.getString(pkg);
                if (n != null && CHANNEL_NAMES.contains(n.trim().toLowerCase(Locale.ROOT)) && !self.equals(p)) {
                    ids.add(cur.getLong(id));
                }
            }
        } catch (RuntimeException e) {
            AppLog.w("continue watching channels: " + e.getMessage());
        }
        return ids;
    }

    private static List<Item> read(ContentResolver cr, Uri uri, boolean[] ok) {
        List<Item> out = new ArrayList<>();
        List<String> projection = new ArrayList<>(java.util.Arrays.asList(
                TvContract.WatchNextPrograms.COLUMN_BROWSABLE,
                TvContract.WatchNextPrograms.COLUMN_TITLE,
                TvContract.WatchNextPrograms.COLUMN_PACKAGE_NAME,
                TvContract.WatchNextPrograms.COLUMN_SEASON_DISPLAY_NUMBER,
                TvContract.WatchNextPrograms.COLUMN_EPISODE_DISPLAY_NUMBER,
                TvContract.WatchNextPrograms.COLUMN_EPISODE_TITLE,
                TvContract.WatchNextPrograms.COLUMN_DURATION_MILLIS,
                TvContract.WatchNextPrograms.COLUMN_LAST_PLAYBACK_POSITION_MILLIS,
                TvContract.WatchNextPrograms.COLUMN_POSTER_ART_URI,
                TvContract.WatchNextPrograms.COLUMN_THUMBNAIL_URI,
                TvContract.WatchNextPrograms.COLUMN_INTENT_URI,
                TvContract.WatchNextPrograms.COLUMN_TYPE,
                TvContract.WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID));
        // Preview programs have no engagement time or Watch Next type.
        if (TvContract.WatchNextPrograms.CONTENT_URI.equals(uri)) {
            projection.add(TvContract.WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS);
            projection.add(TvContract.WatchNextPrograms.COLUMN_WATCH_NEXT_TYPE);
        }
        try (Cursor cur = cr.query(uri, projection.toArray(new String[0]), null, null, null)) {
            if (cur == null) return out;
            if (ok != null) ok[0] = true;
            while (cur.moveToNext()) {
                if ("0".equals(text(cur, TvContract.WatchNextPrograms.COLUMN_BROWSABLE))) continue;
                // Saved for later, not something you're in the middle of.
                if (number(cur, TvContract.WatchNextPrograms.COLUMN_WATCH_NEXT_TYPE)
                        == TvContract.WatchNextPrograms.WATCH_NEXT_TYPE_WATCHLIST) continue;
                String title = text(cur, TvContract.WatchNextPrograms.COLUMN_TITLE);
                String pkg = text(cur, TvContract.WatchNextPrograms.COLUMN_PACKAGE_NAME);
                if (title == null || pkg == null) continue;
                Item it = new Item(pkg, text(cur, TvContract.WatchNextPrograms.COLUMN_POSTER_ART_URI),
                        text(cur, TvContract.WatchNextPrograms.COLUMN_THUMBNAIL_URI));
                it.title = title;
                String season = text(cur, TvContract.WatchNextPrograms.COLUMN_SEASON_DISPLAY_NUMBER);
                String episode = text(cur, TvContract.WatchNextPrograms.COLUMN_EPISODE_DISPLAY_NUMBER);
                // Season and episode as each language writes them: "S2 E5", "T2 E5" (temporada), "St. 2 F. 5".
                it.episode = season != null && episode != null
                        ? Ui.trf("S{season} E{episode}", "season", season, "episode", episode)
                        : text(cur, TvContract.WatchNextPrograms.COLUMN_EPISODE_TITLE);
                if (it.episode != null && (it.episode.isEmpty() || it.title.contains(it.episode))) it.episode = null;
                it.duration = number(cur, TvContract.WatchNextPrograms.COLUMN_DURATION_MILLIS);
                it.position = number(cur, TvContract.WatchNextPrograms.COLUMN_LAST_PLAYBACK_POSITION_MILLIS);
                it.engaged = number(cur, TvContract.WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS);
                it.intent = text(cur, TvContract.WatchNextPrograms.COLUMN_INTENT_URI);
                int typeCol = cur.getColumnIndex(TvContract.WatchNextPrograms.COLUMN_TYPE);
                it.type = typeCol < 0 || cur.isNull(typeCol) ? -1 : cur.getInt(typeCol);
                it.providerId = text(cur, TvContract.WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID);
                out.add(it);
            }
        } catch (RuntimeException e) {   // a provider that refuses (no permission on some firmware) means nothing to show
            AppLog.w("continue watching " + uri + ": " + e.getMessage());
        }
        return out;
    }

    private static String text(Cursor c, String column) {
        int i = c.getColumnIndex(column);
        return i < 0 || c.isNull(i) ? null : c.getString(i);
    }

    private static long number(Cursor c, String column) {
        int i = c.getColumnIndex(column);
        return i < 0 || c.isNull(i) ? 0 : c.getLong(i);
    }
}
