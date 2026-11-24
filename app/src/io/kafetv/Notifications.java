package io.kafetv;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Persistent history of Kafe TV notices and home toasts (newest first, up to MAX entries), owned by the :home process.
 * Merges mode/system notices from HomeMode.state() without duplicating them when they also appear as toasts.
 */
final class Notifications {
    private Notifications() {}

    static final int MAX = 20;
    private static final String KEY_HISTORY = "notifHistory", KEY_READ_AT = "notifReadAt",
            KEY_IMPORTED_AT = "notifImportedAt", KEY_SEEN_NOTICE = "seenNotice";

    static final class Entry {
        final long at;
        final String text;

        Entry(long at, String text) {
            this.at = at;
            this.text = text;
        }
    }

    private static List<Entry> cache;

    private static List<Entry> load(SharedPreferences ui) {
        if (cache != null) return cache;
        List<Entry> list = new ArrayList<>();
        String raw = ui.getString(KEY_HISTORY, null);
        if (raw != null && !raw.isEmpty()) {
            try {
                JSONArray a = new JSONArray(raw);
                for (int i = 0; i < a.length() && list.size() < MAX; i++) {
                    JSONObject o = a.optJSONObject(i);
                    if (o == null) continue;
                    String text = o.optString("text");
                    if (!text.isEmpty()) list.add(new Entry(o.optLong("at"), text));
                }
            } catch (JSONException ignored) {}
        }
        sortAndTrim(list);
        cache = list;
        return cache;
    }

    private static void sortAndTrim(List<Entry> list) {
        Collections.sort(list, (a, b) -> Long.compare(b.at, a.at));
        while (list.size() > MAX) list.remove(list.size() - 1);
    }

    private static String serialize(List<Entry> list) {
        JSONArray a = new JSONArray();
        for (Entry e : list) {
            try {
                a.put(new JSONObject().put("at", e.at).put("text", e.text));
            } catch (JSONException ignored) {}
        }
        return a.toString();
    }

    static synchronized List<Entry> list(SharedPreferences ui) {
        return new ArrayList<>(load(ui));
    }

    static synchronized long readAt(SharedPreferences ui) {
        return ui.getLong(KEY_READ_AT, 0);
    }

    static synchronized int unreadCount(SharedPreferences ui) {
        long read = ui.getLong(KEY_READ_AT, 0);
        int count = 0;
        for (Entry e : load(ui)) {
            if (e.at > read) count++;
        }
        return count;
    }

    /** Records a home screen toast in history, returning true if saved. */
    static synchronized boolean add(SharedPreferences ui, String text) {
        if (text == null || text.trim().isEmpty()) return false;
        List<Entry> list = load(ui);
        long now = System.currentTimeMillis();
        if (!list.isEmpty() && now <= list.get(0).at) now = list.get(0).at + 1;
        list.add(0, new Entry(now, text.trim()));
        if (list.size() > MAX) list.remove(list.size() - 1);
        ui.edit().putString(KEY_HISTORY, serialize(list)).apply();
        return true;
    }

    /**
     * Imports new notices written by the main process (HomeMode.state) into history and returns the fresh ones from the
     * last 24 h that haven't been shown as toasts yet.
     */
    static synchronized List<String> syncNotices(Context c, SharedPreferences ui) {
        List<String> fresh = new ArrayList<>();
        JSONArray notices = HomeMode.state(c).optJSONArray("notices");
        if (notices == null || notices.length() == 0) return fresh;
        List<Entry> list = load(ui);
        long seen = ui.getLong(KEY_SEEN_NOTICE, 0), newestSeen = seen;
        long imported = ui.getLong(KEY_IMPORTED_AT, 0), newestImported = imported;
        long read = ui.getLong(KEY_READ_AT, 0), newestRead = read;
        boolean firstSync = imported == 0;
        long cutoff = System.currentTimeMillis() - 24 * 3600_000L;
        boolean changed = false;
        for (int i = notices.length() - 1; i >= 0; i--) {   // notices come newest first
            JSONObject o = notices.optJSONObject(i);
            if (o == null) continue;
            long at = o.optLong("at");
            String text = o.optString("text").trim();
            if (text.isEmpty()) continue;
            if (at > imported) {
                boolean dup = false;
                for (Entry e : list) {
                    if (e.at == at && e.text.equals(text)) { dup = true; break; }
                }
                if (!dup) {
                    list.add(new Entry(at, text));
                    changed = true;
                }
                newestImported = Math.max(newestImported, at);
                if (firstSync && at <= seen) newestRead = Math.max(newestRead, at);
            }
            if (at > seen && at >= cutoff) {
                fresh.add(text);
                newestSeen = Math.max(newestSeen, at);
            }
        }
        if (changed) sortAndTrim(list);
        if (changed || newestSeen > seen || newestImported > imported || newestRead > read) {
            SharedPreferences.Editor ed = ui.edit();
            if (changed) ed.putString(KEY_HISTORY, serialize(list));
            if (newestSeen > seen) ed.putLong(KEY_SEEN_NOTICE, newestSeen);
            if (newestImported > imported) ed.putLong(KEY_IMPORTED_AT, newestImported);
            if (newestRead > read) ed.putLong(KEY_READ_AT, newestRead);
            ed.apply();
        }
        return fresh;
    }

    /** Marks all notifications currently in history as read. */
    static synchronized void markAllRead(SharedPreferences ui) {
        List<Entry> list = load(ui);
        long newest = System.currentTimeMillis();
        if (!list.isEmpty()) newest = Math.max(newest, list.get(0).at);
        if (newest > ui.getLong(KEY_READ_AT, 0)) ui.edit().putLong(KEY_READ_AT, newest).apply();
    }

    /** Clears all stored notifications; already-imported HomeMode notices stay skipped. */
    static synchronized void clear(SharedPreferences ui) {
        List<Entry> list = load(ui);
        long newest = System.currentTimeMillis();
        if (!list.isEmpty()) newest = Math.max(newest, list.get(0).at);
        list.clear();
        long read = Math.max(newest, ui.getLong(KEY_READ_AT, 0));
        ui.edit().putString(KEY_HISTORY, "[]").putLong(KEY_READ_AT, read).apply();
    }

    /** Relative time label for a notification timestamp. */
    static String ago(long at) {
        long minutes = Math.max(0, (System.currentTimeMillis() - at) / 60_000);
        if (minutes < 1) return Ui.tr("now");
        if (minutes < 60) return Ui.trf("{n} min ago", "n", minutes);
        if (minutes < 48 * 60) return Ui.trf("{n} h ago", "n", minutes / 60);
        return Ui.plural("plural|one:{n} day ago|other:{n} days ago", minutes / 1440);
    }
}
