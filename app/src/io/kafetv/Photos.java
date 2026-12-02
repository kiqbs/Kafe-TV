package io.kafetv;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapRegionDecoder;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.media.ExifInterface;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Your own photos, uploaded from a phone (Settings > Screensaver > My Photos) or pushed from a computer
 * (tools/photos.py). Imported once into the app's private folder, turned upright (EXIF), cropped to 16:9 and
 * re-encoded at the screensaver's size (which also drops GPS and other tags). While on, the screensaver shows them
 * instead of the picks' photos, and in clock mode one of them is the home screen's background, a new one every hour.
 */
final class Photos {
    private Photos() {}

    /** The screensaver's reference photo size (10% larger than 1080p for the slow zoom). */
    static final int W = 2112, H = 1188;
    static final int MAX = 100;
    private static final int MIN_SIDE = 640;

    private static File dir(Context c) {
        return new File(c.getFilesDir(), "photos");
    }

    private static File inbox(Context c) {
        return c.getExternalFilesDir("photos");
    }

    static File privateInbox(Context c) {
        return new File(c.getFilesDir(), "inbox");
    }

    private static File[] sent(Context c) {
        List<File> out = new ArrayList<>();
        for (File in : new File[] {inbox(c), privateInbox(c)}) {
            File[] all = in == null ? null : in.listFiles();
            if (all != null) for (File f : all) if (!f.getName().startsWith(".") || f.getName().startsWith(CLAIM)) out.add(f);
        }
        File[] sorted = out.toArray(new File[0]);
        Arrays.sort(sorted, (a, b) -> original(a.getName()).compareTo(original(b.getName())));
        return sorted;
    }

    // MARK: - The imported photos

    private static long listedStamp = -1;
    private static List<File> listed = new ArrayList<>();

    static synchronized List<File> files(Context c) {
        File d = dir(c);
        long stamp = d.exists() ? d.lastModified() : 0;
        if (stamp != listedStamp) {
            List<File> out = new ArrayList<>();
            File[] all = d.listFiles();
            if (all != null) for (File f : all) if (f.getName().endsWith(".jpg")) out.add(f);
            Collections.sort(out);
            listed = out;
            listedStamp = stamp;
        }
        return listed;
    }

    static File file(Context c, String name) {
        if (name == null || name.isEmpty() || name.startsWith(".") || name.contains("/") || name.contains("\\")
                || name.contains("..") || !name.endsWith(".jpg")) {
            return null;
        }
        File f = new File(dir(c), name);
        return f.isFile() ? f : null;
    }

    static synchronized boolean removeOne(Context c, String name) {
        File f = file(c, name);
        if (f == null || !f.delete()) return false;
        listedStamp = -1;
        backdrop = null;
        built = null;
        return true;
    }

    static boolean on(Context c) {
        return Prefs.photos() && !files(c).isEmpty();
    }

    static List<Recs.Pick> picks(Context c) {
        List<Recs.Pick> out = new ArrayList<>();
        if (!on(c)) return out;
        List<File> list = files(c);
        for (int i = 0; i < list.size(); i++) {
            Recs.Pick p = new Recs.Pick();
            p.kind = "photo";
            p.id = i;
            p.photo = list.get(i);
            out.add(p);
        }
        return out;
    }

    // MARK: - The home screen's background

    static final String WALLPAPER_LIGHT = "wallpaper_light.jpg";
    static final String WALLPAPER_DARK = "wallpaper_dark.jpg";

    static String defaultWallpaper(boolean dark) {
        return dark ? WALLPAPER_DARK : WALLPAPER_LIGHT;
    }

    /** Dedicated fast executor for clock backgrounds so slow inbox imports can never stall cold-start wallpapers. */
    private static final ExecutorService bgWorker = Executors.newSingleThreadExecutor();
    private static final ExecutorService importWorker = Executors.newSingleThreadExecutor();
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static File built, building;
    private static Backdrop backdrop;
    private static Backdrop defaultBg;
    private static boolean defaultBgDark;
    private static boolean buildingDefault;
    private static boolean buildingDefaultDark;
    private static int defaultGen;
    private static Runnable defaultReady, photoReady;

    static void warmClock(Context c, boolean dark) {
        clockBackdrop(c, dark, null);
    }

    /** Releases cached clock wallpapers when switching away from clock mode or under memory pressure. */
    static synchronized void trim(boolean keepActive) {
        if (!keepActive) {
            backdrop = null;
            built = null;
            defaultBg = null;
        } else if (backdrop != null) {
            defaultBg = null;
        }
    }

    /**
     * Same as {@link #clockBackdrop(Context, boolean, Runnable)}, waiting up to 1.2 s on cold start so the first frame
     * in clock mode draws the wallpaper instead of gray, without ever blocking past the deadline.
     */
    static Backdrop clockBackdropNow(Context c, boolean dark, Runnable ready) {
        Backdrop b = clockBackdrop(c, dark, ready);
        if (b != null) return b;
        long deadline = SystemClock.uptimeMillis() + 1200;
        synchronized (Photos.class) {
            while ((buildingDefault && buildingDefaultDark == dark) || (on(c) && backdrop == null && building != null)) {
                long left = deadline - SystemClock.uptimeMillis();
                if (left <= 0) break;
                try {
                    Photos.class.wait(left);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            return on(c) ? backdrop : (defaultBg != null && defaultBgDark == dark ? defaultBg : null);
        }
    }

    static synchronized Backdrop clockBackdrop(Context c, boolean dark, Runnable ready) {
        if (on(c)) {
            defaultBg = null;
            return backdrop(c, ready);
        }
        backdrop = null;
        built = null;
        if (ready != null) defaultReady = ready;
        boolean matches = defaultBg != null && defaultBgDark == dark;
        if (!matches && !(buildingDefault && buildingDefaultDark == dark)) {
            final int gen = ++defaultGen;
            buildingDefault = true;
            buildingDefaultDark = dark;
            Context app = c.getApplicationContext();
            String asset = defaultWallpaper(dark);
            bgWorker.execute(() -> {
                Backdrop b = null;
                try {
                    b = Backdrop.clockAsset(app, asset);
                } catch (Throwable e) {
                    AppLog.w("photos: default wallpaper: " + e.getMessage());
                }
                Runnable tell = null;
                synchronized (Photos.class) {
                    if (gen != defaultGen) return;
                    buildingDefault = false;
                    if (b != null) {
                        defaultBg = b;
                        defaultBgDark = dark;
                    }
                    tell = defaultReady;
                    defaultReady = null;
                    Photos.class.notifyAll();
                }
                if (b != null && tell != null) main.post(tell);
            });
        }
        return matches ? defaultBg : null;
    }

    static synchronized Backdrop backdrop(Context c, Runnable ready) {
        if (!on(c)) {
            backdrop = null;
            built = null;
            return null;
        }
        if (ready != null) photoReady = ready;
        List<File> list = files(c);
        File want = list.get((int) ((System.currentTimeMillis() / 3_600_000L) % list.size()));
        if (!want.equals(built) && !want.equals(building)) {
            building = want;
            bgWorker.execute(() -> {
                Backdrop b = null;
                try {
                    int tw = Backdrop.clockTargetWidth();
                    BitmapFactory.Options bounds = new BitmapFactory.Options();
                    bounds.inJustDecodeBounds = true;
                    BitmapFactory.decodeFile(want.getPath(), bounds);
                    BitmapFactory.Options opts = new BitmapFactory.Options();
                    opts.inSampleSize = 1;
                    while (bounds.outWidth / (opts.inSampleSize * 2) >= tw) opts.inSampleSize *= 2;
                    opts.inMutable = true;
                    Bitmap src = BitmapFactory.decodeFile(want.getPath(), opts);
                    if (src != null) b = Backdrop.clock(src);
                } catch (Throwable e) {
                    AppLog.w("photos: background from " + want.getName() + ": " + e.getMessage());
                }
                Runnable tell;
                synchronized (Photos.class) {
                    building = null;
                    if (b != null) {
                        backdrop = b;
                        built = want;
                    }
                    tell = photoReady;
                    photoReady = null;
                    Photos.class.notifyAll();
                }
                if (b != null && tell != null) main.post(tell);
            });
        }
        return backdrop;
    }

    // MARK: - Importing photos (phone upload and tools/photos.py inbox)

    private static boolean importing;
    private static final List<Runnable> waiting = new ArrayList<>();

    static void importInbox(Context c, Runnable done) {
        Context app = c.getApplicationContext();
        synchronized (Photos.class) {
            if (done != null) waiting.add(done);
            if (importing) return;
            importing = true;
        }
        importWorker.execute(() -> {
            int n = 0;
            try {
                n = importNow(app);
            } catch (Throwable e) {
                AppLog.w("photos: import failed: " + e.getMessage());
            }
            List<Runnable> tell;
            synchronized (Photos.class) {
                importing = false;
                tell = new ArrayList<>(waiting);
                waiting.clear();
            }
            if (n > 0) main.post(() -> { for (Runnable r : tell) r.run(); });
        });
    }

    private static final String CLAIM = ".claim-";
    private static final long CLAIM_MS = 10 * 60_000L;

    private static String original(String name) {
        if (!name.startsWith(CLAIM)) return name;
        int dash = name.indexOf('-', CLAIM.length());
        return dash < 0 ? name : name.substring(dash + 1);
    }

    private static boolean abandoned(String claimed) {
        int dash = claimed.indexOf('-', CLAIM.length());
        if (dash < 0) return false;
        try {
            long when = Long.parseLong(claimed.substring(CLAIM.length(), dash));
            return Math.abs(System.currentTimeMillis() - when) > CLAIM_MS;
        } catch (NumberFormatException e) {
            return true;
        }
    }

    private static final Object IMPORT_LOCK = new Object();

    static final class UploadResult {
        final String name, error;
        UploadResult(String name, String error) {
            this.name = name;
            this.error = error;
        }
    }

    /** Shared decoder + atomic `.part` JPEG writer used by both phone uploads and inbox imports (under IMPORT_LOCK). */
    private static UploadResult encodeToDirLocked(File src, File d, long stampSeed) {
        int offset = 0;
        File out;
        do {
            out = new File(d, String.format(Locale.US, "%013d-%d.jpg", stampSeed + offset++,
                    android.os.Process.myPid()));
        } while (out.exists());
        File part = new File(d, out.getName() + ".part");
        try {
            Bitmap b = decode(src, W, H);
            if (b == null) return new UploadResult(null, Ui.tr("Photo is too small or unreadable."));
            try (OutputStream os = new FileOutputStream(part)) {
                b.compress(Bitmap.CompressFormat.JPEG, 86, os);
            } finally {
                b.recycle();
            }
            if (!part.renameTo(out)) throw new IOException("can't name " + out.getName());
            return new UploadResult(out.getName(), null);
        } catch (Throwable e) {
            part.delete();
            AppLog.w("photos: skipped " + src.getName() + ": " + e.getMessage());
            return new UploadResult(null, Ui.tr("Could not save the photo on the TV."));
        }
    }

    static UploadResult importUploaded(Context c, File src, String originalName) {
        synchronized (IMPORT_LOCK) {
            try {
                if (originalName == null || !isSupported(originalName.toLowerCase(Locale.ROOT))) {
                    return new UploadResult(null, Ui.tr("Unsupported image format."));
                }
                File d = dir(c);
                if (!d.isDirectory() && !d.mkdirs()) {
                    return new UploadResult(null, Ui.tr("Could not save the photo on the TV."));
                }
                File[] imported = d.listFiles((dir, name) -> name.endsWith(".jpg"));
                int have = imported == null ? 0 : imported.length;
                if (have >= MAX) {
                    return new UploadResult(null, Ui.trf("Limit of {n} photos reached.", "n", MAX));
                }
                UploadResult res = encodeToDirLocked(src, d, System.currentTimeMillis());
                if (res.name != null) {
                    synchronized (Photos.class) {
                        listedStamp = -1;
                    }
                    if (!Prefs.photos()) Prefs.setPhotos(true);
                }
                return res;
            } finally {
                src.delete();
            }
        }
    }

    private static int importNow(Context c) {
        synchronized (IMPORT_LOCK) {
            File[] all = sent(c);
            if (all.length == 0) return 0;
            File d = dir(c);
            if (!d.isDirectory() && !d.mkdirs()) {
                AppLog.w("photos: can't create " + d);
                return 0;
            }
            File[] imported = d.listFiles((dir, name) -> name.endsWith(".jpg"));
            int have = imported == null ? 0 : imported.length, count = 0;
            for (File sent : all) {
                if (!sent.isFile()) continue;
                String name = sent.getName();
                if (name.startsWith(CLAIM) && !abandoned(name)) continue;
                String original = original(name);
                if (!isSupported(original.toLowerCase(Locale.ROOT))) {
                    sent.delete();
                    continue;
                }
                if (have + count >= MAX) {
                    AppLog.w("photos: " + MAX + " already, " + original + " waits");
                    continue;
                }
                File src = new File(sent.getParentFile(), CLAIM + System.currentTimeMillis() + "-" + original);
                if (!sent.renameTo(src)) continue;
                try {
                    UploadResult res = encodeToDirLocked(src, d, System.currentTimeMillis() + count);
                    if (res.name != null) count++;
                } finally {
                    src.delete();
                }
            }
            AppLog.w("photos: imported " + count + ", " + (have + count) + " in all");
            if (count > 0) {
                synchronized (Photos.class) {
                    listedStamp = -1;
                }
                if (!Prefs.photos()) Prefs.setPhotos(true);
            }
            return count;
        }
    }

    static void removeAll(Context c) {
        clear(dir(c));
        clear(privateInbox(c));
        File in = inbox(c);
        File[] queued = in == null ? null : in.listFiles();
        if (queued != null) for (File f : queued) f.delete();
        synchronized (Photos.class) {
            listedStamp = -1;
            backdrop = null;
            built = null;
        }
    }

    static boolean isSupported(String name) {
        return name.endsWith(".jpg") || name.endsWith(".jpeg") || name.endsWith(".png") || name.endsWith(".webp")
                || (Build.VERSION.SDK_INT >= 28 && (name.endsWith(".heic") || name.endsWith(".heif")));
    }

    private static Bitmap decode(File f, int w, int h) throws IOException {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getPath(), bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
        if (Math.min(bounds.outWidth, bounds.outHeight) < MIN_SIDE) return null;
        int degrees = rotation(f);
        boolean sideways = degrees == 90 || degrees == 270;
        int tw = sideways ? h : w, th = sideways ? w : h;
        float ratio = (float) tw / th;
        int cw = Math.min(bounds.outWidth, Math.round(bounds.outHeight * ratio));
        int ch = Math.min(bounds.outHeight, Math.round(cw / ratio));
        Rect band = new Rect((bounds.outWidth - cw) / 2, (bounds.outHeight - ch) / 2, (bounds.outWidth + cw) / 2,
                (bounds.outHeight + ch) / 2);
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = 1;
        while (cw / (opts.inSampleSize * 2) >= tw * 0.9f && ch / (opts.inSampleSize * 2) >= th * 0.9f) opts.inSampleSize *= 2;
        Bitmap src = null;
        Rect from;
        try (FileInputStream in = new FileInputStream(f)) {
            BitmapRegionDecoder region = BitmapRegionDecoder.newInstance(in.getFD(), false);
            try {
                src = region.decodeRegion(band, opts);
            } finally {
                region.recycle();
            }
        } catch (IOException | RuntimeException e) {
            AppLog.w("photos: " + f.getName() + " read whole: " + e.getMessage());
        }
        if (src != null) {
            from = new Rect(0, 0, src.getWidth(), src.getHeight());
        } else {
            while ((long) bounds.outWidth * bounds.outHeight > 4_000_000L * opts.inSampleSize * opts.inSampleSize) {
                opts.inSampleSize *= 2;
            }
            src = BitmapFactory.decodeFile(f.getPath(), opts);
            if (src == null) return null;
            float sx = (float) src.getWidth() / bounds.outWidth, sy = (float) src.getHeight() / bounds.outHeight;
            from = new Rect(Math.round(band.left * sx), Math.round(band.top * sy), Math.round(band.right * sx),
                    Math.round(band.bottom * sy));
        }
        Bitmap out = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888);
        new android.graphics.Canvas(out).drawBitmap(src, from, new Rect(0, 0, tw, th),
                new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG | android.graphics.Paint.DITHER_FLAG));
        src.recycle();
        if (degrees == 0) return out;
        Matrix m = new Matrix();
        m.setRotate(degrees);
        Bitmap turned = Bitmap.createBitmap(out, 0, 0, tw, th, m, true);
        if (turned != out) out.recycle();
        return turned;
    }

    private static int rotation(File f) {
        try {
            switch (new ExifInterface(f.getPath()).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                case ExifInterface.ORIENTATION_ROTATE_90: return 90;
                case ExifInterface.ORIENTATION_ROTATE_180: return 180;
                case ExifInterface.ORIENTATION_ROTATE_270: return 270;
                default: return 0;
            }
        } catch (IOException | RuntimeException e) {
            return 0;
        }
    }

    private static void clear(File d) {
        File[] all = d.listFiles();
        if (all != null) for (File f : all) f.delete();
        d.delete();
    }
}
