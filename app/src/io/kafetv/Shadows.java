package io.kafetv;

import android.graphics.Bitmap;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Blurred rounded-rectangle shadows for older GPUs (`Ui.LEGACY`). Caches small nine-slice alpha bitmaps in a bounded
 * LRU map so evicting old sizes never flushes all active screen shadows at once.
 */
final class Shadows {
    private static final int MAX_CACHE = 64;
    private final Map<Long, Bitmap> cache = new LinkedHashMap<Long, Bitmap>(32, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Long, Bitmap> eldest) {
            return size() > MAX_CACHE;
        }
    };
    private final Paint tint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Rect src = new Rect();
    private final RectF dst = new RectF();
    private final float[] xs = new float[4], ys = new float[4];
    private final int[] sx = new int[4], sy = new int[4];
    boolean dither;

    void trim() {
        cache.clear();
    }

    void draw(Canvas c, RectF shape, float r, float blur, Paint paint) {
        if (Config.LITE || !Ui.LEGACY) {
            c.drawRoundRect(shape, r, r, paint);
            return;
        }
        int radius = Math.max(0, Math.round(r)), b = Math.max(1, Math.round(blur));
        int m = (int) Math.ceil(b * 1.8f) + 1;
        int corner = radius + 2 * m;
        int w = slices(shape.left - m, shape.right + m, corner, xs, sx);
        int h = slices(shape.top - m, shape.bottom + m, corner, ys, sy);
        Bitmap mask = mask(radius, b, m, w, h, dither);
        tint.setColor(paint.getColor());
        tint.setFilterBitmap(!dither);
        for (int i = 0; i < 3; i++) {
            if (sy[i + 1] == sy[i]) continue;
            for (int j = 0; j < 3; j++) {
                if (sx[j + 1] == sx[j]) continue;
                src.set(sx[j], sy[i], sx[j + 1], sy[i + 1]);
                dst.set(xs[j], ys[i], xs[j + 1], ys[i + 1]);
                c.drawBitmap(mask, src, dst, tint);
            }
        }
    }

    private static int slices(float from, float to, int corner, float[] out, int[] src) {
        if (to - from >= 2 * corner + 1) {
            int size = 2 * corner + 1;
            out[0] = from; out[1] = from + corner; out[2] = to - corner; out[3] = to;
            src[0] = 0; src[1] = corner; src[2] = corner + 1; src[3] = size;
            return size;
        }
        int size = Math.max(8, Math.round((to - from) / 8) * 8);
        out[0] = from; out[1] = from; out[2] = to; out[3] = to;
        src[0] = 0; src[1] = 0; src[2] = size; src[3] = size;
        return size;
    }

    private Bitmap mask(int radius, int b, int m, int w, int h, boolean dither) {
        long key = (long) radius << 48 | (long) b << 32 | (long) w << 16 | h | (dither ? Long.MIN_VALUE : 0);
        Bitmap mask = cache.get(key);
        if (mask != null && !mask.isRecycled()) return mask;
        Bitmap full = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xFF000000);
        p.setMaskFilter(new BlurMaskFilter(b, BlurMaskFilter.Blur.NORMAL));
        new Canvas(full).drawRoundRect(m, m, w - m, h - m, radius, radius, p);
        if (dither) {
            int[] px = new int[w * h];
            full.getPixels(px, 0, w, 0, 0, w, h);
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int a = px[y * w + x] >>> 24;
                    float d = (Ui.BAYER[(y & 3) * 4 + (x & 3)] + 0.5f) / 16f - 0.5f;
                    px[y * w + x] = Math.max(0, Math.min(255, Math.round(a + d * Math.min(64, 2 * a)))) << 24;
                }
            }
            full.setPixels(px, 0, w, 0, 0, w, h);
        }
        mask = full.extractAlpha();
        full.recycle();
        cache.put(key, mask);
        return mask;
    }
}
