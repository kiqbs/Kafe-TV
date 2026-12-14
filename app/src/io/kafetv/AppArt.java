package io.kafetv;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;
import android.util.DisplayMetrics;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Renders and caches app shelf logos (official assets or lifted from Android TV banners) and 16:9 All Apps tiles.
 */
final class AppArt {
    private AppArt() {}

    /** Bump when the way logos are lifted changes (the ones saved on disk are redone). */
    private static final int LOGO_VERSION = 5;
    private static final int TILE_W = 384, TILE_H = 216;

    private static final Map<String, Bitmap> TILES = new HashMap<>();       // key → ready card
    private static final Map<String, Bitmap> LOGOS = new HashMap<>();       // key → colored logo with no background
    private static final Map<String, Float> LOGO_INKS = new HashMap<>();    // key → sampled ink fraction

    static void trim(Set<String> keepKeys) {
        synchronized (TILES) {
            if (keepKeys == null || keepKeys.isEmpty()) TILES.clear();
            else TILES.keySet().retainAll(keepKeys);
        }
        synchronized (LOGOS) {
            if (keepKeys == null || keepKeys.isEmpty()) LOGOS.clear();
            else LOGOS.keySet().retainAll(keepKeys);
        }
    }

    static void trimOtherTiles(Set<String> seen) {
        synchronized (TILES) {
            TILES.keySet().removeIf(k -> k.contains(".") && !seen.contains(k));
        }
    }

    // MARK: - Colored logos (shelf)

    static Bitmap shelfLogo(Context c, String key, String pkg, String mode, boolean extract) {
        synchronized (LOGOS) {
            if (LOGOS.containsKey(key)) return LOGOS.get(key);
        }
        Bitmap logo = ownLogo(c, key);
        File file = logoFile(c, key, pkg), none = new File(file.getPath() + ".none");
        if (logo == null && file.exists()) logo = BitmapFactory.decodeFile(file.getPath());
        if (logo == null) {
            if (none.exists()) {
                logo = null;
            } else if (!extract) {
                return null;
            } else {
                logo = bannerLogo(c, pkg, mode.equals("tint"), mode.equals("play"), mode.equals("white"));
                saveLogo(logo, file, none);
            }
        }
        if (logo != null) logo.setHasMipMap(true);
        synchronized (LOGOS) {
            LOGOS.put(key, logo);
        }
        return logo;
    }

    /** File for the logo lifted from the TV art: it changes when the app is updated (the art may have changed). */
    private static File logoFile(Context c, String key, String pkg) {
        long updated = 0;
        try {
            updated = c.getPackageManager().getPackageInfo(pkg, 0).lastUpdateTime;
        } catch (PackageManager.NameNotFoundException ignored) {
        }
        return new File(new File(c.getCacheDir(), "logos"), key + "-" + updated + "-v" + LOGO_VERSION + ".png");
    }

    private static void saveLogo(Bitmap logo, File file, File none) {
        File dir = file.getParentFile();
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        String key = file.getName().substring(0, file.getName().lastIndexOf('-', file.getName().lastIndexOf("-v") - 1));
        File[] old = dir.listFiles((d, name) -> name.matches(Pattern.quote(key) + "-\\d+-v\\d+\\.png(\\.none)?"));
        if (old != null) {
            for (File f : old) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        }
        try (FileOutputStream out = new FileOutputStream(logo != null ? file : none)) {
            if (logo != null) logo.compress(Bitmap.CompressFormat.PNG, 100, out);
        } catch (IOException e) {
            AppLog.w("logo not saved: " + e.getMessage());
        }
    }

    /** Cached fraction (0 to 1) of the logo's pixels that have ink, computed once per logo key. */
    static float logoInk(String key, Bitmap logo) {
        synchronized (LOGO_INKS) {
            Float cached = LOGO_INKS.get(key);
            if (cached != null) return cached;
        }
        float v = ink(logo);
        synchronized (LOGO_INKS) {
            LOGO_INKS.put(key, v);
        }
        return v;
    }

    private static float ink(Bitmap logo) {
        int w = logo.getWidth(), h = logo.getHeight(), hits = 0, total = 0;
        int stepY = Math.max(1, h / 48), stepX = Math.max(1, w / 96);
        int[] row = new int[w];
        for (int y = 0; y < h; y += stepY) {
            logo.getPixels(row, 0, w, 0, y, w, 1);
            for (int x = 0; x < w; x += stepX) {
                if ((row[x] >>> 24) > 128) hits++;
                total++;
            }
        }
        return total == 0 ? 0.4f : Math.max(0.08f, (float) hits / total);
    }

    /**
     * Logo lifted from the app's TV art: the background is removed (estimated from the edges, gradients are fine), the
     * brand colors stay and black turns white (the card is dark). With `tint`, a white logo on a colored background
     * takes the background's color; with `holes`, holes inside colored shapes (the play triangle) turn white; with
     * `white`, only what is white is kept (anything colored or dark is background). The edges are "decontaminated" (no
     * halo from the background).
     */
    private static Bitmap bannerLogo(Context c, String pkg, boolean tint, boolean holes, boolean white) {
        Drawable d = bannerDrawable(c, pkg);
        if (d == null) return null;
        final int w = 768, h = 432;
        // The art at its own resolution, then filtered down: the lifting below works at 768×432.
        float k = detail(d, w, h);
        Bitmap big = Bitmap.createBitmap(Math.round(w * k), Math.round(h * k), Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(big);
        canvas.drawColor(0xFF15161C);
        d.setBounds(0, 0, big.getWidth(), big.getHeight());
        d.draw(canvas);
        Bitmap src = shrink(big, w, h);
        int[] px = new int[w * h];
        src.getPixels(px, 0, w, 0, 0, w, h);
        src.recycle();
        // Edge profiles (a 3% band), smoothed: the background at any point is the "patch" spanning the four sides.
        int band = Math.round(h * 0.03f);
        float[][] left = new float[h][3], right = new float[h][3], top = new float[w][3], bottom = new float[w][3];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < band; x++) {
                add(left[y], px[y * w + x], 1f / band);
                add(right[y], px[y * w + w - 1 - x], 1f / band);
            }
        }
        for (int x = 0; x < w; x++) {
            for (int y = 0; y < band; y++) {
                add(top[x], px[y * w + x], 1f / band);
                add(bottom[x], px[(h - 1 - y) * w + x], 1f / band);
            }
        }
        smooth(left, 25);
        smooth(right, 25);
        smooth(top, 41);
        smooth(bottom, 41);
        float[] p00 = top[0], p10 = top[w - 1], p01 = bottom[0], p11 = bottom[w - 1];
        float[] mean = new float[3];
        for (int i = 0; i < 3; i++) mean[i] = (p00[i] + p10[i] + p01[i] + p11[i] + top[w / 2][i] + bottom[w / 2][i] + left[h / 2][i] + right[h / 2][i]) / 8;
        float bgLum = lum(mean), bgSat = sat(mean);
        // Distance of each pixel from the background, then the largest one within 2 px: the ink beside an edge pixel.
        float[] dist = new float[w * h], near = new float[w * h], tmp = new float[w * h];
        float[] bg = new float[3], col = new float[3];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                background(bg, x, y, w, h, top, bottom, left, right);
                dist[y * w + x] = distance(px[y * w + x], bg);
            }
        }
        maxFilter(dist, tmp, w, h, 2, true);
        maxFilter(tmp, near, w, h, 2, false);
        int[] out = new int[w * h];
        int opaque = 0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int idx = y * w + x;
                int p = px[idx];
                col[0] = ((p >> 16) & 255) / 255f;
                col[1] = ((p >> 8) & 255) / 255f;
                col[2] = (p & 255) / 255f;
                float a;
                if (white) {
                    // Only what is white is ink: on a busy gradient the distance from the background says nothing.
                    a = Ui.smoothstep(0.55f, 0.85f, lum(col)) * (1 - Ui.smoothstep(0.12f, 0.3f, sat(col)));
                    if (a <= 0.004f) continue;
                    col[0] = col[1] = col[2] = 1f;
                } else {
                    // Is there ink here (the old thresholds, on the nearby ink), and how much of this pixel it covers
                    // (its distance against that ink's): solid parts stay opaque, edges keep their anti-aliasing.
                    float gate = Ui.smoothstep(0.07f, 0.22f, near[idx]);
                    if (gate <= 0.004f) continue;
                    a = gate * Ui.clamp((dist[idx] - 0.04f) / (0.85f * (near[idx] - 0.04f)));
                    if (a <= 0.004f) continue;
                    background(bg, x, y, w, h, top, bottom, left, right);
                    for (int i = 0; i < 3; i++) col[i] = Ui.clamp((col[i] - (1 - a) * bg[i]) / a);   // no background halo
                    float l = lum(col), s = sat(col);
                    if (bgLum > 0.6f && darkOnLight(col, bg, l)) {
                        col[0] = col[1] = col[2] = 1f;                  // black text on a light background → white
                    } else if (tint && bgLum <= 0.6f && bgLum > 0.1f && bgSat > 0.35f && l > 0.7f && s < 0.25f) {
                        vivid(bg, col);                                 // white logo on brand color → that color, vivid
                    }
                }
                out[idx] = (Math.round(a * 255) << 24) | (Math.round(col[0] * 255) << 16) | (Math.round(col[1] * 255) << 8) | Math.round(col[2] * 255);
                if (a > 0.5f) opaque++;
            }
        }
        float area = (float) opaque / (w * h);
        if (area < 0.01f || area > 0.6f) return null;    // couldn't split the logo from the background: keep the card
        if (holes) fillHoles(out, w, h);
        return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888);
    }

    private static Drawable bannerDrawable(Context c, String pkg) {
        PackageManager pm = c.getPackageManager();
        try {
            Intent launch = HomeApps.launchIntent(pm, pkg);
            if (launch != null && launch.getComponent() != null) {
                ActivityInfo ai = pm.getActivityInfo(launch.getComponent(), 0);
                int res = ai.getBannerResource();
                if (res != 0) {
                    android.content.res.Resources r = pm.getResourcesForApplication(ai.applicationInfo);
                    android.util.TypedValue value = new android.util.TypedValue();
                    r.getValue(res, value, true);
                    Drawable d = r.getDrawableForDensity(res, DisplayMetrics.DENSITY_XXXHIGH, null);
                    if (d != null) AppLog.w("TV banner for " + pkg + ": " + value.string + " (" + d.getIntrinsicWidth() + "×" + d.getIntrinsicHeight() + ")");
                    return d;
                }
            }
            return pm.getApplicationBanner(pkg);
        } catch (PackageManager.NameNotFoundException | RuntimeException e) {
            return null;
        }
    }

    /** The background at (x, y): the patch spanning the four smoothed edge profiles (gradients are fine). */
    private static void background(float[] bg, int x, int y, int w, int h, float[][] top, float[][] bottom,
                                   float[][] left, float[][] right) {
        float u = (float) x / (w - 1), v = (float) y / (h - 1);
        float[] p00 = top[0], p10 = top[w - 1], p01 = bottom[0], p11 = bottom[w - 1];
        for (int i = 0; i < 3; i++) {
            bg[i] = (1 - v) * top[x][i] + v * bottom[x][i] + (1 - u) * left[y][i] + u * right[y][i]
                    - ((1 - u) * (1 - v) * p00[i] + u * (1 - v) * p10[i] + (1 - u) * v * p01[i] + u * v * p11[i]);
        }
    }

    /** Color distance (0 to 1, RMS of the channels) between a pixel and the background. */
    private static float distance(int p, float[] bg) {
        float r = ((p >> 16) & 255) / 255f - bg[0], g = ((p >> 8) & 255) / 255f - bg[1], b = (p & 255) / 255f - bg[2];
        return (float) Math.sqrt((r * r + g * g + b * b) / 3);
    }

    /** Largest value within r in one direction. */
    private static void maxFilter(float[] in, float[] out, int w, int h, int r, boolean horizontal) {
        int n = horizontal ? w : h, lines = horizontal ? h : w, step = horizontal ? 1 : w, lineStep = horizontal ? w : 1;
        for (int line = 0; line < lines; line++) {
            int base = line * lineStep;
            for (int i = 0; i < n; i++) {
                float m = 0;
                for (int j = Math.max(0, i - r); j <= Math.min(n - 1, i + r); j++) m = Math.max(m, in[base + j * step]);
                out[base + i * step] = m;
            }
        }
    }

    /** Closed holes inside colored shapes (the play triangle) turn white; the ones in letters don't. */
    private static void fillHoles(int[] px, int w, int h) {
        byte[] mark = new byte[w * h];   // 1 = outside (reached from the border), 2 = hole already visited
        int[] queue = new int[w * h];
        int head = 0, tail = 0;
        for (int x = 0; x < w; x++) {
            for (int y : new int[] {0, h - 1}) {
                int i = y * w + x;
                if (mark[i] == 0 && (px[i] >>> 24) < 128) { mark[i] = 1; queue[tail++] = i; }
            }
        }
        for (int y = 0; y < h; y++) {
            int left = y * w;
            if (mark[left] == 0 && (px[left] >>> 24) < 128) { mark[left] = 1; queue[tail++] = left; }
            int right = left + w - 1;
            if (mark[right] == 0 && (px[right] >>> 24) < 128) { mark[right] = 1; queue[tail++] = right; }
        }
        while (head < tail) {
            int i = queue[head++], x = i % w, y = i / w;
            if (x > 0) { int n = i - 1; if (mark[n] == 0 && (px[n] >>> 24) < 128) { mark[n] = 1; queue[tail++] = n; } }
            if (x < w - 1) { int n = i + 1; if (mark[n] == 0 && (px[n] >>> 24) < 128) { mark[n] = 1; queue[tail++] = n; } }
            if (y > 0) { int n = i - w; if (mark[n] == 0 && (px[n] >>> 24) < 128) { mark[n] = 1; queue[tail++] = n; } }
            if (y < h - 1) { int n = i + w; if (mark[n] == 0 && (px[n] >>> 24) < 128) { mark[n] = 1; queue[tail++] = n; } }
        }
        float[] hsvTmp = new float[3];
        for (int start = 0; start < w * h; start++) {
            if (mark[start] != 0 || (px[start] >>> 24) >= 128) continue;
            head = 0;
            tail = 0;
            queue[tail++] = start;
            mark[start] = 2;
            float satSum = 0;
            int border = 0;
            while (head < tail) {
                int i = queue[head++], x = i % w, y = i / w;
                for (int d = 0; d < 4; d++) {
                    int n = d == 0 ? (x > 0 ? i - 1 : -1)
                            : d == 1 ? (x < w - 1 ? i + 1 : -1)
                            : d == 2 ? (y > 0 ? i - w : -1)
                            : (y < h - 1 ? i + w : -1);
                    if (n < 0) continue;
                    if ((px[n] >>> 24) >= 128) {
                        hsvTmp[0] = ((px[n] >> 16) & 255) / 255f;
                        hsvTmp[1] = ((px[n] >> 8) & 255) / 255f;
                        hsvTmp[2] = (px[n] & 255) / 255f;
                        satSum += sat(hsvTmp);
                        border++;
                    } else if (mark[n] == 0) {
                        mark[n] = 2;
                        queue[tail++] = n;
                    }
                }
            }
            if (border > 0 && satSum / border > 0.45f && tail < w * h / 20) {
                for (int k = 0; k < tail; k++) px[queue[k]] = 0xFFFFFFFF;
            }
        }
    }

    private static void add(float[] acc, int p, float k) {
        acc[0] += ((p >> 16) & 255) / 255f * k;
        acc[1] += ((p >> 8) & 255) / 255f * k;
        acc[2] += (p & 255) / 255f * k;
    }

    /** Moving average (odd window) on each channel of the profile. */
    private static void smooth(float[][] profile, int window) {
        int n = profile.length, r = window / 2;
        float[][] copy = new float[n][];
        for (int i = 0; i < n; i++) copy[i] = profile[i].clone();
        for (int i = 0; i < n; i++) {
            float[] sum = new float[3];
            int count = 0;
            for (int j = Math.max(0, i - r); j <= Math.min(n - 1, i + r); j++) {
                for (int k = 0; k < 3; k++) sum[k] += copy[j][k];
                count++;
            }
            for (int k = 0; k < 3; k++) profile[i][k] = sum[k] / count;
        }
    }

    private static float lum(float[] c) {
        return 0.2126f * c[0] + 0.7152f * c[1] + 0.0722f * c[2];
    }

    private static float sat(float[] c) {
        float max = Math.max(c[0], Math.max(c[1], c[2])), min = Math.min(c[0], Math.min(c[1], c[2]));
        return max <= 0 ? 0 : (max - min) / max;
    }

    /** Dark ink on a light background (including black anti-aliased against a bright colored background like yellow). */
    private static boolean darkOnLight(float[] col, float[] bg, float l) {
        float max = Math.max(col[0], Math.max(col[1], col[2]));
        float min = Math.min(col[0], Math.min(col[1], col[2]));
        if (l < 0.42f && (max - min) < 0.18f) return true;
        float bg2 = bg[0] * bg[0] + bg[1] * bg[1] + bg[2] * bg[2];
        if (bg2 <= 0.01f) return false;
        float t = (col[0] * bg[0] + col[1] * bg[1] + col[2] * bg[2]) / bg2;
        if (t < 0f || t > 0.65f) return false;
        float dr = col[0] - t * bg[0], dg = col[1] - t * bg[1], db = col[2] - t * bg[2];
        return dr * dr + dg * dg + db * db < 0.015f;
    }

    /** The local background color (gradients included), vivid and bright: the logo stands out on the dark card. */
    private static void vivid(float[] bg, float[] out) {
        float[] hsv = new float[3];
        android.graphics.Color.RGBToHSV(Math.round(bg[0] * 255), Math.round(bg[1] * 255), Math.round(bg[2] * 255), hsv);
        hsv[1] = Math.max(hsv[1], 0.55f);
        hsv[2] = 1f;
        int c = android.graphics.Color.HSVToColor(hsv);
        out[0] = ((c >> 16) & 255) / 255f;
        out[1] = ((c >> 8) & 255) / 255f;
        out[2] = (c & 255) / 255f;
    }

    // MARK: - Cards

    static Bitmap appTile(Context c, String key, String pkg) {
        String cacheKey = key != null ? key : pkg;
        synchronized (TILES) {
            Bitmap cached = TILES.get(cacheKey);
            if (cached != null) return cached;
        }
        Bitmap tile = bannerTile(c, pkg);
        if (tile == null) tile = iconTile(c, pkg);
        tile.setHasMipMap(true);
        synchronized (TILES) {
            Bitmap existing = TILES.get(cacheKey);
            if (existing != null) {
                tile.recycle();
                return existing;
            }
            TILES.put(cacheKey, tile);
        }
        return tile;
    }

    /** The app's official TV art (the Android TV banner), at the highest density the app has. */
    private static Bitmap bannerTile(Context c, String pkg) {
        PackageManager pm = c.getPackageManager();
        Drawable d = null;
        try {
            Intent launch = HomeApps.launchIntent(pm, pkg);
            if (launch != null && launch.getComponent() != null) {
                ActivityInfo ai = pm.getActivityInfo(launch.getComponent(), 0);
                int res = ai.getBannerResource();
                if (res != 0) d = pm.getResourcesForApplication(ai.applicationInfo).getDrawableForDensity(res, DisplayMetrics.DENSITY_XXXHIGH, null);
            }
            if (d == null) d = pm.getApplicationBanner(pkg);
        } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
        }
        if (d == null) return null;
        float k = detail(d, TILE_W, TILE_H);
        int w = Math.round(TILE_W * k), h = Math.round(TILE_H * k);
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(b);
        canvas.drawColor(0xFF15161C);   // banners with transparency sit on a dark background
        d.setBounds(0, 0, w, h);
        d.draw(canvas);
        return shrink(b, TILE_W, TILE_H);
    }

    /** No banner: the app's icon (in its proper shape, with some margin) on a dark card. */
    private static Bitmap iconTile(Context c, String pkg) {
        Drawable icon = null;
        try {
            PackageManager pm = c.getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            if (ai.icon != 0) {
                try {
                    icon = pm.getResourcesForApplication(ai).getDrawableForDensity(ai.icon, DisplayMetrics.DENSITY_XXXHIGH, null);
                } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
                }
            }
            if (icon == null) icon = pm.getApplicationIcon(ai);
        } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
        }
        if (icon == null) return darkTile(TILE_W, TILE_H);
        boolean adaptive = android.os.Build.VERSION.SDK_INT >= 26 && icon instanceof AdaptiveIconDrawable;
        // Drawn at the icon's own resolution (the whole tile, so the squircle's edge is smooth too), then filtered down.
        float drawn = TILE_H * (adaptive ? 0.56f * 1.5f : 0.46f);
        float k = detail(icon, drawn, drawn);
        int tw = Math.round(TILE_W * k), th = Math.round(TILE_H * k);
        Bitmap b = darkTile(tw, th);
        Canvas canvas = new Canvas(b);
        int size = Math.round(th * 0.56f);
        float left = (tw - size) / 2f, top = (th - size) / 2f;
        if (adaptive) {
            Adaptive.draw(icon, canvas, size, left, top);
        } else {
            // Legacy icon (a free-form drawing with transparency): smaller, no frame.
            int s = Math.round(th * 0.46f);
            icon.setBounds((tw - s) / 2, (th - s) / 2, (tw + s) / 2, (th + s) / 2);
            icon.draw(canvas);
        }
        return shrink(b, TILE_W, TILE_H);
    }

    /** Only this class touches AdaptiveIconDrawable (API 26), so HomeApps still verifies on Android 7.1. */
    private static final class Adaptive {
        static void draw(Drawable icon, Canvas canvas, int size, float left, float top) {
            AdaptiveIconDrawable a = (AdaptiveIconDrawable) icon;
            Bitmap layers = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas lc = new Canvas(layers);
            int pad = size / 4;
            for (Drawable layer : new Drawable[] {a.getBackground(), a.getForeground()}) {
                if (layer == null) continue;
                layer.setBounds(-pad, -pad, size + pad, size + pad);
                layer.draw(lc);
            }
            int x = Math.round(left), y = Math.round(top);
            BitmapShader shader = new BitmapShader(layers, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            Matrix m = new Matrix();
            m.setTranslate(x, y);
            shader.setLocalMatrix(m);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setShader(shader);
            canvas.drawRoundRect(x, y, x + size, y + size, size * 0.2237f, size * 0.2237f, p);
            p.setShader(null);
            layers.recycle();
        }
    }

    /**
     * How much bigger than w × h to draw d so it's near its own resolution (vectors: 2×), at most 2×: after an update
     * every tile is made again, some on the UI thread.
     */
    private static float detail(Drawable d, float w, float h) {
        int iw = d.getIntrinsicWidth(), ih = d.getIntrinsicHeight();
        float k = iw > 0 && ih > 0 ? Math.max(iw / w, ih / h) : 2f;
        return Math.max(1f, Math.min(2f, k));
    }

    /** Filtered down to w × h (Ui.downscale); the big one is recycled. */
    private static Bitmap shrink(Bitmap big, int w, int h) {
        Bitmap out = Ui.downscale(big, w, h);
        if (out != big) big.recycle();
        return out;
    }

    private static Bitmap darkTile(int w, int h) {
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Paint bg = new Paint();
        bg.setShader(new LinearGradient(0, 0, 0, h, 0xFF2B2E3A, 0xFF17191F, Shader.TileMode.CLAMP));
        new Canvas(b).drawRect(0, 0, w, h, bg);
        return b;
    }

    /** Official logo (tools/logos.py): trims the transparent margins and scales it down to at most 512 px. */
    private static Bitmap ownLogo(Context c, String key) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream in = c.getAssets().open("logos/" + key + ".png")) {
                BitmapFactory.decodeStream(in, null, bounds);
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = 1;
            int largest = Math.max(bounds.outWidth, bounds.outHeight);
            while (largest / (opts.inSampleSize * 2) >= 640) opts.inSampleSize *= 2;
            Bitmap b;
            try (InputStream in = c.getAssets().open("logos/" + key + ".png")) {
                b = BitmapFactory.decodeStream(in, null, opts);
            }
            if (b == null) return null;
            Bitmap trimmed = trim(b);
            if (trimmed != b) b.recycle();
            b = trimmed;
            float scale = Math.min(1f, 512f / Math.max(b.getWidth(), b.getHeight()));
            if (scale < 1f) {
                Bitmap scaled = Bitmap.createScaledBitmap(b, Math.max(1, Math.round(b.getWidth() * scale)),
                        Math.max(1, Math.round(b.getHeight() * scale)), true);
                if (scaled != b) b.recycle();
                b = scaled;
            }
            return b;
        } catch (IOException e) {
            return null;
        }
    }

    private static Bitmap trim(Bitmap b) {
        int w = b.getWidth(), h = b.getHeight();
        int[] row = new int[w];
        int top = h, bottom = -1, left = w, right = -1;
        for (int y = 0; y < h; y++) {
            b.getPixels(row, 0, w, 0, y, w, 1);
            for (int x = 0; x < w; x++) {
                if ((row[x] >>> 24) > 10) {
                    if (y < top) top = y;
                    bottom = y;
                    if (x < left) left = x;
                    if (x > right) right = x;
                }
            }
        }
        if (bottom < 0) return b;
        return Bitmap.createBitmap(b, left, top, right - left + 1, bottom - top + 1);
    }
}
