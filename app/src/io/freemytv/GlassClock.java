package io.freemytv;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RuntimeShader;
import android.graphics.Shader;

/**
 * The Liquid Glass clock digits, rendered once a minute in the background: the sharp coverage mask, the blurred
 * surface height and slope (for refraction and specular edges in Shaders.GLASS_TEXT), and the soft drop shadow.
 * Shared by the home screen's clock mode and the screensaver.
 */
final class GlassClock {
    final String text;
    final Bitmap slope, cover, shadow;
    final int x, y;
    final float inkTop, inkHeight;

    private GlassClock(String text, Bitmap slope, Bitmap cover, Bitmap shadow, int x, int y,
                       float inkTop, float inkHeight) {
        this.text = text;
        this.slope = slope;
        this.cover = cover;
        this.shadow = shadow;
        this.x = x;
        this.y = y;
        this.inkTop = inkTop;
        this.inkHeight = inkHeight;
    }

    /** Creates the AGSL glass-text shader, or null on Android 8 to 12. */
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
     * Builds the slope, cover and shadow bitmaps for `text`. `anchorX` is the right ink edge when `alignRight` is
     * true (screensaver), or the left ink edge when false (home screen); `top` is the top ink edge.
     */
    static GlassClock make(String text, Paint paint, float anchorX, float top, float k, boolean alignRight) {
        Rect ink = new Rect();
        paint.getTextBounds(text, 0, text.length(), ink);
        int pad = Math.round(40 * k);
        int w = Math.max(1, ink.width()) + 2 * pad;
        int h = Math.max(1, ink.height()) + 2 * pad;
        Bitmap cover = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        new Canvas(cover).drawText(text, pad - ink.left, pad - ink.top, paint);
        int[] px = new int[w * h];
        cover.getPixels(px, 0, w, 0, 0, w, h);
        int[] alpha = new int[px.length];
        for (int i = 0; i < px.length; i++) alpha[i] = (px[i] >>> 24) * 16;
        int[] height = blur(alpha, w, h, Math.max(2, Math.round(6 * k)), 3);
        int[] soft = blur(alpha, w, h, Math.max(3, Math.round(12 * k)), 3);
        float max = 1;
        for (int y = 1; y < h - 1; y++) {
            for (int x = 1; x < w - 1; x++) {
                int i = y * w + x;
                float gx = height[i + 1] - height[i - 1], gy = height[i + w] - height[i - w];
                max = Math.max(max, (float) Math.sqrt(gx * gx + gy * gy));
            }
        }
        int[] slope = new int[px.length], shadow = new int[px.length];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int i = y * w + x;
                float gx = x > 0 && x < w - 1 ? height[i + 1] - height[i - 1] : 0;
                float gy = y > 0 && y < h - 1 ? height[i + w] - height[i - w] : 0;
                int r = 128 + Math.round(127 * gx / max), g = 128 + Math.round(127 * gy / max);
                int b = Math.min(255, height[i] / 16);
                slope[i] = 0xFF000000 | (r << 16) | (g << 8) | b;
                shadow[i] = Math.min(255, soft[i] / 16) << 24;
            }
        }
        int x = Math.round(alignRight ? anchorX - ink.width() : anchorX) - pad;
        int y = Math.round(top) - pad;
        return new GlassClock(text, Bitmap.createBitmap(slope, w, h, Bitmap.Config.ARGB_8888), cover,
                Bitmap.createBitmap(shadow, w, h, Bitmap.Config.ARGB_8888), x, y, pad, Math.max(1, ink.height()));
    }

    /** Box blur (passes of radius r in both directions); anything outside the image counts as empty. */
    private static int[] blur(int[] src, int w, int h, int r, int passes) {
        int[] a = src.clone(), b = new int[src.length];
        for (int pass = 0; pass < passes; pass++) {
            box(a, b, w, h, r, true);
            box(b, a, w, h, r, false);
        }
        return a;
    }

    private static void box(int[] in, int[] out, int w, int h, int r, boolean horizontal) {
        int n = horizontal ? w : h, lines = horizontal ? h : w, step = horizontal ? 1 : w, lineStep = horizontal ? w : 1;
        int div = 2 * r + 1;
        for (int line = 0; line < lines; line++) {
            int base = line * lineStep, sum = 0;
            for (int i = 0; i <= r && i < n; i++) sum += in[base + i * step];
            for (int i = 0; i < n; i++) {
                out[base + i * step] = (sum + div / 2) / div;
                int add = i + r + 1, sub = i - r;
                if (add < n) sum += in[base + add * step];
                if (sub >= 0) sum -= in[base + sub * step];
            }
        }
    }
}
