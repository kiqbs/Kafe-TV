package io.kafetv;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RuntimeShader;
import android.graphics.Shader;

/**
 * The Liquid Glass clock digits, rendered once a minute off the UI thread: the sharp coverage mask, the blurred surface
 * height and slope (for refraction and specular edges in Shaders.GLASS_TEXT), and the soft drop shadow.
 * Shared by the home screen's clock mode and the screensaver.
 */
final class GlassClock {
    final Bitmap slope, cover, shadow;
    final int x, y;
    final float inkTop, inkHeight;

    private GlassClock(Bitmap slope, Bitmap cover, Bitmap shadow, int x, int y, float inkTop, float inkHeight) {
        this.slope = slope;
        this.cover = cover;
        this.shadow = shadow;
        this.x = x;
        this.y = y;
        this.inkTop = inkTop;
        this.inkHeight = inkHeight;
    }

    void recycle() {
        if (!slope.isRecycled()) slope.recycle();
        if (!cover.isRecycled()) cover.recycle();
        if (!shadow.isRecycled()) shadow.recycle();
    }

    static RuntimeShader shader() {
        try {
            return new RuntimeShader(Shaders.GLASS_TEXT);
        } catch (RuntimeException | LinkageError e) {
            AppLog.w("glass clock unavailable: " + e.getMessage());
            return null;
        }
    }

    static BitmapShader nearest(Bitmap b) {
        BitmapShader s = new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        Frost.filter(s, BitmapShader.FILTER_MODE_NEAREST);
        return s;
    }

    /**
     * Builds the slope, cover and shadow bitmaps for `text`, reusing 3 `int[]` buffers in-place instead of allocating
     * 8 separate full-size arrays per minute.
     */
    static GlassClock make(String text, Paint paint, float anchorX, float top, float k, boolean alignRight) {
        Rect ink = new Rect();
        paint.getTextBounds(text, 0, text.length(), ink);
        int pad = Math.round(40 * k);
        int w = Math.max(1, ink.width()) + 2 * pad;
        int h = Math.max(1, ink.height()) + 2 * pad;
        Bitmap cover = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        new Canvas(cover).drawText(text, pad - ink.left, pad - ink.top, paint);

        int len = w * h;
        int[] alpha = new int[len];
        int[] height = new int[len];
        int[] scratch = new int[len];

        cover.getPixels(alpha, 0, w, 0, 0, w, h);
        for (int i = 0; i < len; i++) {
            int a = (alpha[i] >>> 24) * 16;
            alpha[i] = a;
            height[i] = a;
        }
        blurInPlace(height, scratch, w, h, Math.max(2, Math.round(6 * k)), 3);
        blurInPlace(alpha, scratch, w, h, Math.max(3, Math.round(12 * k)), 3); // alpha now holds soft shadow

        float max = 1;
        for (int y = 1; y < h - 1; y++) {
            int row = y * w;
            for (int x = 1; x < w - 1; x++) {
                int i = row + x;
                float gx = height[i + 1] - height[i - 1], gy = height[i + w] - height[i - w];
                max = Math.max(max, (float) Math.sqrt(gx * gx + gy * gy));
            }
        }
        float invMax = 127f / max;
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                int i = row + x;
                float gx = x > 0 && x < w - 1 ? height[i + 1] - height[i - 1] : 0;
                float gy = y > 0 && y < h - 1 ? height[i + w] - height[i - w] : 0;
                int r = 128 + Math.round(gx * invMax), g = 128 + Math.round(gy * invMax);
                int b = Math.min(255, height[i] / 16);
                scratch[i] = 0xFF000000 | (r << 16) | (g << 8) | b;
                alpha[i] = Math.min(255, alpha[i] / 16) << 24;
            }
        }
        int x = Math.round(alignRight ? anchorX - ink.width() : anchorX) - pad;
        int y = Math.round(top) - pad;
        return new GlassClock(Bitmap.createBitmap(scratch, w, h, Bitmap.Config.ARGB_8888), cover,
                Bitmap.createBitmap(alpha, w, h, Bitmap.Config.ARGB_8888), x, y, pad, Math.max(1, ink.height()));
    }

    private static void blurInPlace(int[] buf, int[] tmp, int w, int h, int r, int passes) {
        for (int pass = 0; pass < passes; pass++) {
            box(buf, tmp, w, h, r, true);
            box(tmp, buf, w, h, r, false);
        }
    }

    private static void box(int[] in, int[] out, int w, int h, int r, boolean horizontal) {
        int n = horizontal ? w : h, lines = horizontal ? h : w, step = horizontal ? 1 : w, lineStep = horizontal ? w : 1;
        int div = 2 * r + 1, half = div / 2;
        for (int line = 0; line < lines; line++) {
            int base = line * lineStep, sum = 0;
            for (int i = 0; i <= r && i < n; i++) sum += in[base + i * step];
            for (int i = 0; i < n; i++) {
                out[base + i * step] = (sum + half) / div;
                int add = i + r + 1, sub = i - r;
                if (add < n) sum += in[base + add * step];
                if (sub >= 0) sum -= in[base + sub * step];
            }
        }
    }
}
