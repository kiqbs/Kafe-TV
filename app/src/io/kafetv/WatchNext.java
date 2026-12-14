package io.kafetv;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.media.tv.TvContract;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * What you were watching in your apps, from Android TV's own lists (TvContract, needs READ_TV_LISTINGS): the system
 * Watch Next list and the home screen channels some apps publish under "Continue Watching" instead (Stremio).
 */
final class WatchNext {
    private WatchNext() {}

    static final String PERMISSION = "android.permission.READ_TV_LISTINGS";
    private static final String WRITE_EPG = "com.android.providers.tv.permission.WRITE_EPG_DATA";
    static final int PER_APP = 4, MAX = 4;
    private static final Set<String> CHANNEL_NAMES = new HashSet<>(Arrays.asList(
            "continue watching", "seguir viendo", "continuar viendo", "continuar assistindo", "continue assistindo"));

    static final class Item {
        String pkg, title, episode;
        String app;
        String providerId;
        int type = -1;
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

        boolean isTv() {
            return type == TvContract.PreviewPrograms.TYPE_TV_SERIES
                    || type == TvContract.PreviewPrograms.TYPE_TV_SEASON
                    || type == TvContract.PreviewPrograms.TYPE_TV_EPISODE
                    || episode != null;
        }

        boolean isMovie() {
            return type == TvContract.PreviewPrograms.TYPE_MOVIE && episode == null;
        }

        String picture() {
            return picture;
        }
    }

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

    /**
     * Queries Watch Next + Continue Watching preview channels off the main thread. Returns null when TvProvider
     * couldn't be read yet (e.g. right after boot), so the caller can keep cached items and retry shortly.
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
        all.removeIf(it -> off.contains(it.pkg) || hidden.contains(hideKey(it)));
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
            packages(cr, TvContract.Channels.CONTENT_URI, TvContract.Channels.COLUMN_PACKAGE_NAME, TvContract.Channels.COLUMN_TYPE, pkgs);
        }
        pkgs.remove(c.getPackageName());
        Set<String> homes = new HashSet<>();
        try {
            for (android.content.pm.ResolveInfo ri : pm.queryIntentActivities(
                    new android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME), 0)) {
                if (ri.activityInfo != null) homes.add(ri.activityInfo.packageName);
            }
        } catch (RuntimeException e) {
            AppLog.w("continue watching homes: " + e.getMessage());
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

    static String appName(Context c, String pkg) {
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
        boolean isWatchNext = TvContract.WatchNextPrograms.CONTENT_URI.equals(uri);
        List<String> projection = new ArrayList<>(Arrays.asList(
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
        if (isWatchNext) {
            projection.add(TvContract.WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS);
            projection.add(TvContract.WatchNextPrograms.COLUMN_WATCH_NEXT_TYPE);
        }
        try (Cursor cur = cr.query(uri, projection.toArray(new String[0]), null, null, null)) {
            if (cur == null) return out;
            if (ok != null) ok[0] = true;
            int colBrowsable = cur.getColumnIndex(TvContract.WatchNextPrograms.COLUMN_BROWSABLE);
            int colTitle = cur.getColumnIndex(TvContract.WatchNextPrograms.COLUMN_TITLE);
            int colPkg = cur.getColumnIndex(TvContract.WatchNextPrograms.COLUMN_PACKAGE_NAME);
            int colSeason = cur.getColumnIndex(TvContract.WatchNextPrograms.COLUMN_SEASON_DISPLAY_NUMBER);
            int colEpisode = cur.getColumnIndex(TvContract.WatchNextPrograms.COLUMN_EPISODE_DISPLAY_NUMBER);
            int colEpTitle = cur.getColumnIndex(TvContract.WatchNextPrograms.COLUMN_EPISODE_TITLE);
            int colDuration = cur.getColumnIndex(TvContract.WatchNextPrograms.COLUMN_DURATION_MILLIS);
            int colPosition = cur.getColumnIndex(TvContract.WatchNextPrograms.COLUMN_LAST_PLAYBACK_POSITION_MILLIS);
            int colPoster = cur.getColumnIndex(TvContract.WatchNextPrograms.COLUMN_POSTER_ART_URI);
            int colThumb = cur.getColumnIndex(TvContract.WatchNextPrograms.COLUMN_THUMBNAIL_URI);
            int colIntent = cur.getColumnIndex(TvContract.WatchNextPrograms.COLUMN_INTENT_URI);
            int colType = cur.getColumnIndex(TvContract.WatchNextPrograms.COLUMN_TYPE);
            int colProvider = cur.getColumnIndex(TvContract.WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID);
            int colEngaged = isWatchNext ? cur.getColumnIndex(TvContract.WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS) : -1;
            int colWnType = isWatchNext ? cur.getColumnIndex(TvContract.WatchNextPrograms.COLUMN_WATCH_NEXT_TYPE) : -1;

            while (cur.moveToNext()) {
                if ("0".equals(textAt(cur, colBrowsable))) continue;
                if (numberAt(cur, colWnType) == TvContract.WatchNextPrograms.WATCH_NEXT_TYPE_WATCHLIST) continue;
                String title = textAt(cur, colTitle);
                String pkg = textAt(cur, colPkg);
                if (title == null || pkg == null) continue;
                Item it = new Item(pkg, textAt(cur, colPoster), textAt(cur, colThumb));
                it.title = title;
                String season = textAt(cur, colSeason);
                String episode = textAt(cur, colEpisode);
                it.episode = season != null && episode != null
                        ? Ui.trf("S{season} E{episode}", "season", season, "episode", episode)
                        : textAt(cur, colEpTitle);
                if (it.episode != null && (it.episode.isEmpty() || it.title.contains(it.episode))) it.episode = null;
                it.duration = numberAt(cur, colDuration);
                it.position = numberAt(cur, colPosition);
                it.engaged = numberAt(cur, colEngaged);
                it.intent = textAt(cur, colIntent);
                it.type = colType < 0 || cur.isNull(colType) ? -1 : cur.getInt(colType);
                it.providerId = textAt(cur, colProvider);
                out.add(it);
            }
        } catch (RuntimeException e) {
            AppLog.w("continue watching " + uri + ": " + e.getMessage());
        }
        return out;
    }

    private static String textAt(Cursor c, int i) {
        return i < 0 || c.isNull(i) ? null : c.getString(i);
    }

    private static long numberAt(Cursor c, int i) {
        return i < 0 || c.isNull(i) ? 0 : c.getLong(i);
    }

    static boolean sameList(List<Item> a, List<Item> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            Item x = a.get(i), y = b.get(i);
            if (!x.pkg.equals(y.pkg) || !x.title.equals(y.title) || x.position != y.position || x.duration != y.duration
                    || !java.util.Objects.equals(x.episode, y.episode) || !java.util.Objects.equals(x.intent, y.intent)
                    || !java.util.Objects.equals(x.picture(), y.picture())) return false;
        }
        return true;
    }

    static Intent linkIntent(String uri, String pkg) {
        if (HomeMode.PKG.equals(pkg)) return null;
        Intent intent;
        try {
            intent = uri.startsWith("intent:") ? Intent.parseUri(uri, Intent.URI_INTENT_SCHEME)
                    : new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(uri));
        } catch (java.net.URISyntaxException | RuntimeException e) {
            AppLog.w("continue watching link: " + e.getMessage());
            return null;
        }
        if (intent.getComponent() != null && !intent.getComponent().getPackageName().equals(pkg)) return null;
        intent.setSelector(null);
        intent.setPackage(pkg);
        intent.setFlags(intent.getFlags() & ~(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION));
        return intent;
    }
}
