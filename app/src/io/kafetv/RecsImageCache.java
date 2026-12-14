package io.kafetv;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Disk download, pruning, and sampled bitmap decoding for TMDB/Plex pick backdrops and posters.
 */
final class RecsImageCache {
    private static final String IMAGES = "https://image.tmdb.org/t/p/"
            + (Backdrop.W <= 1280 || Ui.SMALL_MEMORY ? "w1280" : "original");
    private static final String POSTERS = "https://image.tmdb.org/t/p/w500";

    private final Context context;

    RecsImageCache(Context context) {
        this.context = context;
    }

    File dir() {
        return new File(context.getCacheDir(), "recs");
    }

    File imageFile(Recs.Pick p) {
        return new File(dir(), p.backdrop.replace("/", ""));
    }

    File posterFile(Recs.Pick p) {
        return p.poster == null || p.poster.isEmpty() ? null : new File(dir(), "p" + p.poster.replace("/", ""));
    }

    void downloadPick(Recs.Pick p, List<Recs.Pick> watching) throws IOException {
        File f = imageFile(p);
        if (!f.exists()) fetchFile(f, p.id < 0
                ? PlexClient.open("/photo/:/transcode?width=1920&height=1080&minSize=1&url=" + URLEncoder.encode(p.backdrop, "UTF-8"))
                : (HttpURLConnection) new URL(IMAGES + p.backdrop).openConnection(), watching);
        File poster = posterFile(p);
        if (poster == null || poster.exists()) return;
        try {
            fetchFile(poster, p.id < 0
                    ? PlexClient.open("/photo/:/transcode?width=500&height=750&minSize=1&url=" + URLEncoder.encode(p.poster, "UTF-8"))
                    : (HttpURLConnection) new URL(POSTERS + p.poster).openConnection(), watching);
        } catch (IOException e) {
            AppLog.w("poster: " + e.getMessage());
        }
    }

    private void fetchFile(File f, HttpURLConnection c, List<Recs.Pick> watching) throws IOException {
        //noinspection ResultOfMethodCallIgnored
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
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            throw e;
        } finally {
            c.disconnect();
        }
        if (!part.renameTo(f)) throw new IOException("couldn't save the image");
        prune(f.getParentFile(), watching);
    }

    Backdrop decodeBackdrop(Recs.Pick p, boolean wantBackground) throws IOException {
        File f = imageFile(p);
        if (!f.exists()) return null;
        int targetW = Backdrop.WIDE_W;
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getPath(), bounds);
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = 1;
        while (bounds.outWidth / (opts.inSampleSize * 2) >= targetW) opts.inSampleSize *= 2;
        Bitmap b = BitmapFactory.decodeFile(f.getPath(), opts);
        if (b == null) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
            throw new IOException("unreadable image");
        }
        return wantBackground ? Backdrop.make(b) : Backdrop.makeCard(b);
    }

    Recs.Poster loadPoster(Recs.Pick p) {
        File f = posterFile(p);
        if (f == null || !f.exists()) return null;
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getPath(), opts);
        int sample = 1;
        while (opts.outWidth / (sample * 2) >= Backdrop.TALL_W && opts.outHeight / (sample * 2) >= Backdrop.TALL_H) {
            sample *= 2;
        }
        opts.inJustDecodeBounds = false;
        opts.inSampleSize = sample;
        Bitmap full = BitmapFactory.decodeFile(f.getPath(), opts);
        if (full == null) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
            return null;
        }
        Bitmap card = Backdrop.card(full, Backdrop.TALL_W, Backdrop.TALL_H);
        if (card != full && !full.isRecycled()) full.recycle();
        return new Recs.Poster(card);
    }

    void prune(File dir, List<Recs.Pick> watching) {
        long stale = System.currentTimeMillis() - 10 * 60_000L;
        File[] parts = dir.listFiles((d, name) -> name.endsWith(".part"));
        for (int i = 0; parts != null && i < parts.length; i++) {
            //noinspection ResultOfMethodCallIgnored
            if (parts[i].lastModified() < stale) parts[i].delete();
        }
        File[] files = dir.listFiles((d, name) -> !name.endsWith(".part"));
        if (files == null || files.length <= 60) return;
        Set<String> keep = new HashSet<>();
        for (Recs.Pick p : watching) {
            if (p.backdrop != null) keep.add(imageFile(p).getName());
            File pf = posterFile(p);
            if (pf != null) keep.add(pf.getName());
        }
        Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        int remove = files.length - 60;
        for (int i = 0; i < files.length && remove > 0; i++) {
            if (keep.contains(files[i].getName())) continue;
            if (files[i].delete()) remove--;
        }
    }
}
