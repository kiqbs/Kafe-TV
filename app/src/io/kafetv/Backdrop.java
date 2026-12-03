package io.kafetv;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;

/**
 * Home screen card and background images built off the main thread:
 *  - Card-only mode (`makeCard`): builds only `wide` + `wideShader` (GPU texture) for cards 1..N that never serve as
 *    the screen background, saving ~1.4 MB of heap pixel arrays and two CPU box-blurs per card;
 *  - Full pick mode (`make`): also builds the heavily blurred (`frost`/`nightFrost`, 192×108) and lightly blurred
 *    (`lightGlass`/`nightGlass` and `lightImage`/`nightImage`, 480×270) maps for the featured card (card 0);
 *  - Clock wallpaper mode (`clock`/`clockAsset`): full-bleed scrimmed wallpaper in GPU memory plus `clockFrost` for
 *    `Shaders.GLASS_TEXT` and shelf/drawer glass maps.
 */
final class Backdrop {
    /** The UI's size against 1920×1080 (at most 1): nothing is built bigger than the screen can show. */
    static final float UI_SCALE = uiScale();
    static final int W = ui(1920), H = ui(1080), FW = 192, FH = 108, GW = 480, GH = 270;
    /** The card at its focused size (1.05×) with exact 16:9 banner and 2:3 poster ratios. */
    static final int WIDE_W = ui(859), WIDE_H = ui(483), TALL_W = ui(322), TALL_H = ui(483);
    /** How many times smaller the screensaver/clock photo's frosted version is. */
    static final int PHOTO_FROST = 6;

    private static float uiScale() {
        android.util.DisplayMetrics m = android.content.res.Resources.getSystem().getDisplayMetrics();
        int longest = Math.max(m.widthPixels, m.heightPixels);
        return longest > 0 ? Math.min(1f, longest / 1920f) : 1f;
    }

    static int ui(int px) {
        return Math.max(1, Math.round(px * UI_SCALE));
    }

    final int[] frost;                  // heavily blurred (frosted glass, bottom drawer); null for card-only
    final Bitmap wide;                  // the photo on the cards (GPU memory when supported)
    final BitmapShader wideShader;      // its shader, for the rounded cards
    final int[] lightGlass;             // by day: glass map
    final Bitmap lightImage;            // by day: the background (or full-bleed clock photo)
    final int[] nightFrost, nightGlass; // at night: frosted and glass maps, darkened
    final Bitmap nightImage;            // at night: the background
    final boolean photo;                // true: full-bleed clock wallpaper (white text + Liquid Glass clock)
    final boolean themed;               // true: bundled light/dark wallpaper (already adapted to the active theme)
    final Bitmap clockFrost;            // 1/6 blurred copy of the wallpaper, for Shaders.GLASS_TEXT
    final BitmapShader clockFrostShader;

    private Backdrop(int[] frost, Bitmap wide, int[] lightBg, int[] nightBg, int[] lightGlass, int[] night, int[] nightGlass) {
        this.frost = frost;
        this.wide = wide;
        wideShader = wide == null ? null : new BitmapShader(wide, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        this.lightGlass = lightGlass;
        this.nightFrost = night;
        this.nightGlass = nightGlass;
        lightImage = lightBg == null ? null : Bitmap.createBitmap(lightBg, GW, GH, Bitmap.Config.ARGB_8888);
        nightImage = nightBg == null ? null : Bitmap.createBitmap(nightBg, GW, GH, Bitmap.Config.ARGB_8888);
        photo = false;
        themed = false;
        clockFrost = null;
        clockFrostShader = null;
    }

    /** Full-bleed wallpaper for the home screen's clock mode (sharp photo + frosted copy for the glass clock). */
    private Backdrop(Bitmap full, Bitmap clockFrost, int[] frost, int[] dayGlass, int[] night, int[] nightGlass, boolean themed) {
        this.frost = frost;
        this.wide = null;
        this.wideShader = null;
        this.lightGlass = dayGlass;
        this.nightFrost = night;
        this.nightGlass = nightGlass;
        this.lightImage = full;
        this.nightImage = null;
        this.photo = true;
        this.themed = themed;
        this.clockFrost = clockFrost;
        this.clockFrostShader = new BitmapShader(clockFrost, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        Frost.filter(this.clockFrostShader, BitmapShader.FILTER_MODE_LINEAR);
    }

    private Backdrop(Bitmap wide, BitmapShader wideShader) {
        this.frost = null;
        this.wide = wide;
        this.wideShader = wideShader;
        this.lightGlass = null;
        this.nightFrost = null;
        this.nightGlass = null;
        this.lightImage = null;
        this.nightImage = null;
        this.photo = false;
        this.themed = false;
        this.clockFrost = null;
        this.clockFrostShader = null;
    }

    boolean hasBackground() {
        return frost != null;
    }

    /** Drops the screen-background and glass maps while keeping the card texture (`wide` / `wideShader`). */
    Backdrop withoutBackground() {
        return frost == null ? this : new Backdrop(wide, wideShader);
    }

    /** Lightweight card-only Backdrop (no background blur arrays) for non-featured cards. */
    static Backdrop makeCard(Bitmap src) {
        Bitmap wide = card(src, WIDE_W, WIDE_H);
        if (wide != src && !src.isRecycled()) src.recycle();
        return new Backdrop((int[]) null, wide, null, null, null, null, null);
    }

    /** Full pick Backdrop with both the card texture and the day/night background & glass maps. */
    static Backdrop make(Bitmap src) {
        Bitmap crop = center(src, (float) W / H);
        if (crop != src) src.recycle();
        int lw = WIDE_W, lh = Math.round(WIDE_W * 9f / 16f);
        Bitmap out = Ui.downscale(crop, lw, lh);
        if (out != crop) crop.recycle();
        Bitmap wide = card(out, WIDE_W, WIDE_H);
        Bitmap scaled = stepDown(out, GW, GH);
        int[] frost = reduce(scaled, FW, FH, 3, 3);
        int[] night = darken(frost.clone(), 0.76f);
        int[] glass = reduce(scaled, GW, GH, 2, 2);
        int[] lightBg = whiten(glass.clone(), 0.70f);
        int[] nightBg = darken(glass.clone(), 0.64f);
        int[] lightGlass = whiten(glass.clone(), 0.74f);
        int[] nightGlass = darken(glass, 0.56f);
        if (scaled != out) scaled.recycle();
        out.recycle();
        return new Backdrop(frost, wide, lightBg, nightBg, lightGlass, night, nightGlass);
    }

    /** Target width for a full-bleed clock wallpaper: 720p on Lite, up to 1080p (UI size) otherwise. */
    static int clockTargetWidth() {
        return Config.LITE ? Math.min(W, 1280) : W;
    }

    static Backdrop clock(Bitmap src) {
        return clock(src, false);
    }

    static Backdrop clock(Bitmap src, boolean themed) {
        int tw = clockTargetWidth(), th = Math.round(tw * 9f / 16f);
        Bitmap crop = center(src, (float) tw / th);
        if (crop != src) src.recycle();
        Bitmap out = Ui.downscale(crop, tw, th);
        if (out != crop) crop.recycle();
        if (!out.isMutable()) {
            Bitmap copy = out.copy(Bitmap.Config.ARGB_8888, true);
            out.recycle();
            out = copy;
        }
        int fw = W / PHOTO_FROST, fh = H / PHOTO_FROST;
        Bitmap clockFrost = Bitmap.createBitmap(reduce(out, fw, fh, 3, 2), fw, fh, Bitmap.Config.ARGB_8888);
        float leftLight = luminance(out, 0.02f, 0.16f, 0.52f, 0.68f);
        float leftStrength = Math.max(0.18f, Math.min(0.56f, 0.24f + (leftLight - 0.25f) * 0.72f));
        Canvas c = new Canvas(out);
        Paint scrim = new Paint(Paint.DITHER_FLAG);
        scrim.setShader(new LinearGradient(0, 0, tw * 0.62f, 0,
                new int[] {black(leftStrength), black(leftStrength * 0.72f), black(leftStrength * 0.28f), 0},
                new float[] {0, 0.34f, 0.68f, 1}, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, tw * 0.62f, th, scrim);
        scrim.setShader(new LinearGradient(0, th, 0, th * 0.62f,
                new int[] {black(0.36f), black(0.18f), 0}, new float[] {0, 0.45f, 1}, Shader.TileMode.CLAMP));
        c.drawRect(0, th * 0.62f, tw, th, scrim);
        scrim.setShader(new LinearGradient(0, 0, 0, th * 0.22f,
                new int[] {black(0.24f), black(0.06f), 0}, new float[] {0, 0.5f, 1}, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, tw, th * 0.22f, scrim);

        Bitmap scaled = stepDown(out, GW, GH);
        int[] frost = reduce(scaled, FW, FH, 3, 3);
        int[] glass = reduce(scaled, GW, GH, 2, 2);
        if (scaled != out) scaled.recycle();
        int[] dayGlass = darken(glass.clone(), 0.14f);
        int[] night = darken(frost.clone(), 0.68f);
        int[] nightGlass = darken(glass, 0.46f);
        return new Backdrop(gpu(out), clockFrost, frost, dayGlass, night, nightGlass, themed);
    }

    static Backdrop clockAsset(Context c, String asset) throws IOException {
        int tw = clockTargetWidth(), th = Math.round(tw * 9f / 16f);
        Bitmap src = decodeAsset(c, asset, tw, th);
        if (src == null) throw new IOException("unreadable asset " + asset);
        return clock(src, true);
    }

    static Bitmap[] photo(File f, int w, int h, float[] light) throws IOException {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getPath(), bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw new IOException("unreadable image");
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = 1;
        while (bounds.outWidth / (opts.inSampleSize * 2) >= w && bounds.outHeight / (opts.inSampleSize * 2) >= h) opts.inSampleSize *= 2;
        opts.inMutable = true;
        Bitmap src = BitmapFactory.decodeFile(f.getPath(), opts);
        if (src == null) throw new IOException("unreadable image");
        return processPhoto(src, w, h, light);
    }

    static Bitmap[] photoAsset(Context c, String asset, int w, int h, float[] light) throws IOException {
        Bitmap src = decodeAsset(c, asset, w, h);
        if (src == null) throw new IOException("unreadable asset " + asset);
        return processPhoto(src, w, h, light);
    }

    static Bitmap decodeAsset(Context c, String asset, int w, int h) throws IOException {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream in = c.getAssets().open(asset)) {
            BitmapFactory.decodeStream(in, null, bounds);
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = 1;
        while (bounds.outWidth / (opts.inSampleSize * 2) >= w * 0.85f
                && bounds.outHeight / (opts.inSampleSize * 2) >= h * 0.85f) {
            opts.inSampleSize *= 2;
        }
        opts.inMutable = true;
        try (InputStream in = c.getAssets().open(asset)) {
            return BitmapFactory.decodeStream(in, null, opts);
        }
    }

    private static Bitmap[] processPhoto(Bitmap src, int w, int h, float[] light) {
        Bitmap crop = center(src, (float) w / h);
        if (crop != src) src.recycle();
        Bitmap out = Ui.downscale(crop, w, h);
        if (out != crop) crop.recycle();
        if (light != null && light.length >= 2) {
            light[0] = luminance(out, 0, 0.6f, 0.5f, 0.95f);
            light[1] = luminance(out, 0.62f, 0.04f, 0.96f, 0.36f);
        }
        int fw = Math.max(1, w / PHOTO_FROST), fh = Math.max(1, h / PHOTO_FROST);
        Bitmap frost = Bitmap.createBitmap(reduce(out, fw, fh, 3, 2), fw, fh, Bitmap.Config.ARGB_8888);
        if (!out.isMutable()) {
            Bitmap copy = out.copy(Bitmap.Config.ARGB_8888, true);
            out.recycle();
            out = copy;
        }
        return new Bitmap[] {out, frost};
    }

    static Bitmap card(Bitmap full, int w, int h) {
        Bitmap b = center(full, (float) w / h);
        Bitmap out = Ui.downscale(b, w, h);
        if (b != full && b != out) b.recycle();
        return out == full ? gpu(full.copy(Bitmap.Config.ARGB_8888, false)) : gpu(out);
    }

    private static Bitmap center(Bitmap b, float ratio) {
        int cw = Math.min(b.getWidth(), Math.round(b.getHeight() * ratio));
        int ch = Math.min(b.getHeight(), Math.round(cw / ratio));
        if (cw == b.getWidth() && ch == b.getHeight()) return b;
        return Bitmap.createBitmap(b, (b.getWidth() - cw) / 2, (b.getHeight() - ch) / 2, cw, ch);
    }

    static Bitmap gpu(Bitmap b) {
        if (android.os.Build.VERSION.SDK_INT < 26) return b;
        Bitmap g = b.copy(Bitmap.Config.HARDWARE, false);
        if (g == null) return b;
        b.recycle();
        return g;
    }

    private static int[] darken(int[] px, float amount) {
        float keep = 1 - amount, base = 11 * amount;
        for (int i = 0; i < px.length; i++) {
            int p = px[i];
            int r = Math.round(((p >> 16) & 255) * keep + base);
            int g = Math.round(((p >> 8) & 255) * keep + base);
            int b = Math.round((p & 255) * keep + base + 2 * amount);
            px[i] = 0xFF000000 | (r << 16) | (g << 8) | b;
        }
        return px;
    }

    private static int[] whiten(int[] px, float amount) {
        for (int i = 0; i < px.length; i++) {
            int p = px[i];
            int r = Math.round(((p >> 16) & 255) * (1 - amount) + 255 * amount);
            int g = Math.round(((p >> 8) & 255) * (1 - amount) + 255 * amount);
            int b = Math.round((p & 255) * (1 - amount) + 255 * amount);
            px[i] = 0xFF000000 | (r << 16) | (g << 8) | b;
        }
        return px;
    }

    private static Bitmap stepDown(Bitmap full, int w, int h) {
        Bitmap b = full;
        while (b.getWidth() / 2 >= w * 1.5f) {
            Bitmap half = Bitmap.createScaledBitmap(b, b.getWidth() / 2, b.getHeight() / 2, true);
            if (b != full) b.recycle();
            b = half;
        }
        if (b.getWidth() == w && b.getHeight() == h) return b;
        Bitmap small = Bitmap.createScaledBitmap(b, w, h, true);
        if (b != full) b.recycle();
        return small;
    }

    private static int[] reduce(Bitmap full, int w, int h, int radius, int passes) {
        Bitmap small = stepDown(full, w, h);
        int[] px = new int[w * h];
        small.getPixels(px, 0, w, 0, 0, w, h);
        if (small != full) small.recycle();
        int[] tmp = new int[px.length];
        for (int pass = 0; pass < passes; pass++) {
            box(px, tmp, w, h, radius, true);
            box(tmp, px, w, h, radius, false);
        }
        return px;
    }

    private static void box(int[] in, int[] out, int w, int h, int r, boolean horizontal) {
        int n = horizontal ? w : h, lines = horizontal ? h : w, step = horizontal ? 1 : w, lineStep = horizontal ? w : 1;
        float k = 1f / (2 * r + 1);
        for (int line = 0; line < lines; line++) {
            int base = line * lineStep;
            float sr = 0, sg = 0, sb = 0;
            for (int i = -r; i <= r; i++) {
                int p = in[base + Math.max(0, Math.min(n - 1, i)) * step];
                sr += (p >> 16) & 255;
                sg += (p >> 8) & 255;
                sb += p & 255;
            }
            for (int i = 0; i < n; i++) {
                out[base + i * step] = 0xFF000000 | (Math.round(sr * k) << 16) | (Math.round(sg * k) << 8) | Math.round(sb * k);
                int add = in[base + Math.min(n - 1, i + r + 1) * step], sub = in[base + Math.max(0, i - r) * step];
                sr += ((add >> 16) & 255) - ((sub >> 16) & 255);
                sg += ((add >> 8) & 255) - ((sub >> 8) & 255);
                sb += (add & 255) - (sub & 255);
            }
        }
    }

    private static float luminance(Bitmap b, float x0, float y0, float x1, float y1) {
        float sum = 0;
        int count = 0;
        for (int j = 0; j < 24; j++) {
            for (int i = 0; i < 32; i++) {
                int x = Math.round((x0 + (x1 - x0) * (i + 0.5f) / 32) * (b.getWidth() - 1));
                int y = Math.round((y0 + (y1 - y0) * (j + 0.5f) / 24) * (b.getHeight() - 1));
                int p = b.getPixel(x, y);
                sum += (0.2126f * ((p >> 16) & 255) + 0.7152f * ((p >> 8) & 255) + 0.0722f * (p & 255)) / 255f;
                count++;
            }
        }
        return sum / count;
    }

    static int black(float a) {
        return Math.round(Math.max(0, Math.min(1, a)) * 255) << 24;
    }
}
