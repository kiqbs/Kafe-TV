package io.kafetv;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.Choreographer;
import android.view.View;

import java.io.File;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The screensaver:
 *  - recommendations' photos (or your own photos, or the default wallpaper) in full screen, one every 30 s, with a slow
 *    Ken Burns zoom and pan and a crossfade; each photo is loaded 10% larger than the UI resolution so the zoom never
 *    upscales it while avoiding 4K RAM spikes on 720p/1080p low-RAM TVs;
 *  - top right: the date with the weather, the Liquid Glass clock (`Shaders.GLASS_TEXT`), and Now Playing;
 *  - bottom left: the photo's caption.
 */
final class DreamView extends View implements Choreographer.FrameCallback, HomeData.Listener, Recs.Listener {
    private static final long SHOW_MS = 30_000, FADE_MS = 3_000, FIRST_MS = 1_600;
    private static final float ZOOM = 0.1f;
    /** Photos 10% larger than the TV's UI size (1408×792 on 720p low-RAM TVs, 2112×1188 on 1080p+). */
    private static final int PW = Backdrop.ui(2112), PH = Backdrop.ui(1188);
    private static final float MARGIN = 80, RIGHT = 1840, TITLE_W = 900, META_BASE = 1008;
    private static final float DATE_BASE = 92, CLOCK_TOP = 120, CLOCK_SIZE = 200, PLAYING_GAP = 52;
    private static final String KIND_WALLPAPER = "wallpaper";

    private static final class Slide {
        final Recs.Pick pick;
        final Bitmap image, frost;
        final BitmapShader shader;
        final float lightCaption, lightClock;
        final boolean zoomIn;
        final float panX, panY;
        final Recording caption = Recording.create("caption");
        long startedAt;

        Slide(Recs.Pick pick, Bitmap image, Bitmap frost, float lightCaption, float lightClock, int n) {
            this.pick = pick;
            this.image = image;
            this.frost = frost;
            shader = new BitmapShader(frost, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            Frost.filter(shader, BitmapShader.FILTER_MODE_LINEAR);
            this.lightCaption = lightCaption;
            this.lightClock = lightClock;
            zoomIn = n % 2 == 0;
            panX = (n / 2) % 2 == 0 ? 0.8f : -0.8f;
            panY = n % 3 == 0 ? -0.6f : 0.6f;
        }
    }

    private final HomeData data;
    private final Recs recs;
    private final NowPlaying.Watch playing;
    private final TextPaint fit = new TextPaint();
    private String playingCorner;
    private float playingCornerWidth, cornerCap, cornerBase;
    private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF barRect = new RectF();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Recording chrome = Recording.create("corner");
    private final Matrix matrix = new Matrix();
    private final float[] placeA = new float[3], placeB = new float[3];
    private final Paint photoPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final Paint black = new Paint();
    private final Paint shadowPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint glassPaint = new Paint();
    private final Set<String> failed = new HashSet<>();
    private final Rect clockBounds = new Rect();
    private RuntimeShader glassShader;
    private boolean running, chromeDirty = true;
    private boolean decoding;
    private int generation, slides;
    private Slide current, incoming, prepared;
    private GlassClock glass;
    private String glassFor = "";
    private long firstAt, lastFrame;
    private int w, h;
    private float k = 1, s = 1;
    private long minute = -1;
    private String clock = "", date = "";
    private Paint cornerDate, cornerQuote, cornerClock, labelPaint, metaPaint, hintPaint;
    private TextPaint titlePaint;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!running) return;
            playing.start();
            data.refreshIfStale();
            recs.refreshIfStale();
            recs.prefetchAll();
            chromeDirty = true;
            prepareNext();
            handler.postDelayed(this, 60_000);
        }
    };

    DreamView(Context c) {
        super(c);
        data = HomeData.get(c);
        recs = Recs.get(c);
        playing = new NowPlaying.Watch(c, () -> {
            fitPlaying();
            onData();
        });
        glassShader = GlassClock.shader();
        if (glassShader != null) glassPaint.setShader(glassShader);
        black.setColor(0xFF000000);
        shadowPaint.setColor(0xFF000000);
    }

    void start() {
        if (running) return;
        running = true;
        if (worker.isShutdown()) worker = Executors.newSingleThreadExecutor();
        lastFrame = 0;
        failed.clear();
        data.addListener(this);
        recs.addListener(this);
        data.refreshIfStale();
        recs.refreshIfStale();
        recs.prefetchAll();
        Photos.importInbox(getContext(), () -> { if (running) prepareNext(); });
        prepareNext();
        handler.postDelayed(tick, 60_000);
        playing.start();
        Choreographer.getInstance().postFrameCallback(this);
        invalidate();
    }

    void stop() {
        if (!running) return;
        running = false;
        generation++;
        decoding = false;
        Choreographer.getInstance().removeFrameCallback(this);
        handler.removeCallbacks(tick);
        playing.stop();
        data.removeListener(this);
        recs.removeListener(this);
        final Set<Bitmap> gone = new HashSet<>();
        for (Slide s : new Slide[] {current, incoming, prepared}) {
            if (s == null) continue;
            gone.add(s.image);
            gone.add(s.frost);
        }
        final GlassClock oldGlass = glass;
        if (!gone.isEmpty() || oldGlass != null) {
            handler.postDelayed(() -> {
                for (Bitmap b : gone) b.recycle();
                if (oldGlass != null) oldGlass.recycle();
            }, 1000);
        }
        current = incoming = prepared = null;
        glass = null;
        slides = 0;
        glassFor = "";
    }

    @Override protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        worker.shutdownNow();
    }

    @Override public void onData() {
        chromeDirty = true;
        invalidate();
    }

    @Override public void onRecs() {
        if (running) prepareNext();
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        w = width;
        h = height;
        k = w / 1920f;
        s = k * Ui.SCALE;
        chrome.setPosition(0, 0, w, h);
        float ts = Ui.textScale();
        float titleScale = Prefs.largeText() ? 1.12f : 1f;
        cornerDate = Ui.numbers(Ui.semibold, 30 * s * ts, Ui.boostAlpha(0xEBFFFFFF, 0xFF));
        cornerQuote = Ui.numbers(Ui.regular, 23 * s * ts, Ui.boostAlpha(0xC7FFFFFF, 0xF0));
        cornerClock = Ui.numbers(Ui.displaySemibold, CLOCK_SIZE * s, Ui.boostAlpha(0xF2FFFFFF, 0xFF));
        labelPaint = Ui.text(Ui.medium, 25 * s * ts, Ui.boostAlpha(0xB8FFFFFF, 0xF0));
        labelPaint.setLetterSpacing(0.1f);
        titlePaint = new TextPaint(Ui.text(Ui.displayMedium, 76 * s * titleScale, 0xFFFFFFFF));
        titlePaint.setLetterSpacing(0.005f);
        metaPaint = Ui.text(Ui.medium, 29 * s * ts, Ui.boostAlpha(0xC7FFFFFF, 0xF2));
        hintPaint = Ui.text(Ui.regular, 24 * s * ts, Ui.boostAlpha(0x99FFFFFF, 0xE6));
        metaPaint.setLetterSpacing(0.014f);
        Symbols.warmWeather(getContext(), 30 * s);
        int shadowCol = Ui.reduceTransparency() || Ui.highContrast() ? 0xA6000000 : 0x66000000;
        for (Paint p : new Paint[] {cornerDate, cornerQuote, cornerClock, labelPaint, titlePaint, metaPaint, barPaint}) {
            p.setShadowLayer(18 * s, 0, 2 * s, shadowCol);
        }
        fitPlaying();
        glassFor = "";
        chromeDirty = true;
        for (Slide sl : new Slide[] {current, incoming, prepared}) if (sl != null) recordCaption(sl);
    }

    // MARK: - Photos

    private List<Recs.Pick> photos() {
        List<Recs.Pick> list = Photos.on(getContext()) ? Photos.picks(getContext()) : recs.showcase();
        if (!list.isEmpty()) return list;
        Recs.Pick wp = new Recs.Pick();
        wp.kind = KIND_WALLPAPER;
        wp.id = HomeData.get(getContext()).isNight(System.currentTimeMillis()) ? 1 : 0;
        return Collections.singletonList(wp);
    }

    private static boolean isWallpaper(Recs.Pick p) {
        return p != null && KIND_WALLPAPER.equals(p.kind);
    }

    private void prepareNext() {
        if (!running || decoding || prepared != null) return;
        List<Recs.Pick> list = photos();
        if (list.isEmpty()) return;
        Slide last = incoming != null ? incoming : current;
        int start = 0;
        if (last != null) {
            for (int i = 0; i < list.size(); i++) {
                if (Recs.key(list.get(i)).equals(Recs.key(last.pick))) {
                    start = i + 1;
                    break;
                }
            }
        }
        Recs.Pick pick = null;
        for (int i = 0; i < list.size() && pick == null; i++) {
            Recs.Pick p = list.get((start + i) % list.size());
            if (!failed.contains(Recs.key(p))) pick = p;
        }
        if (pick == null) return;
        if (last != null && Recs.key(pick).equals(Recs.key(last.pick))) {
            prepared = newSlide(pick, last.image, last.frost, last.lightCaption, last.lightClock);
            return;
        }
        final boolean wp = isWallpaper(pick);
        final String wpAsset = wp ? Photos.defaultWallpaper(pick.id == 1) : null;
        final File file = wp ? null : (pick.photo != null ? (pick.photo.exists() ? pick.photo : null) : recs.readyImage(pick));
        if (!wp && file == null) {
            failed.add(Recs.key(pick));
            prepareNext();
            return;
        }
        decoding = true;
        final int gen = generation;
        final Recs.Pick chosen = pick;
        final Context app = getContext().getApplicationContext();
        worker.execute(() -> {
            Bitmap[] images = null;
            float[] light = new float[2];
            try {
                images = wp ? Backdrop.photoAsset(app, wpAsset, PW, PH, light)
                        : Backdrop.photo(file, PW, PH, light);
                images[0] = Backdrop.gpu(withScrims(images[0], !wp && chosen.photo == null, light[0], light[1]));
            } catch (Throwable e) {
                AppLog.w("screensaver: photo for “" + (wp ? wpAsset : chosen.photo != null ? chosen.photo.getName() : chosen.title) + "”: " + e.getMessage());
            }
            final Bitmap[] ready = images;
            handler.post(() -> {
                if (gen != generation) {
                    if (ready != null) for (Bitmap b : ready) b.recycle();
                    return;
                }
                decoding = false;
                if (ready == null) {
                    failed.add(Recs.key(chosen));
                    prepareNext();
                    return;
                }
                prepared = newSlide(chosen, ready[0], ready[1], light[0], light[1]);
                invalidate();
            });
        });
    }

    private Slide newSlide(Recs.Pick pick, Bitmap image, Bitmap frost, float lightCaption, float lightClock) {
        Slide s = new Slide(pick, image, frost, lightCaption, lightClock, slides++);
        if (w > 0) recordCaption(s);
        return s;
    }

    private void advance(long up) {
        if (current == null) {
            if (prepared == null) return;
            current = prepared;
            prepared = null;
            current.startedAt = up;
            firstAt = up;
            bindPhotos();
            prepareNext();
            return;
        }
        if (incoming == null && prepared != null && up >= current.startedAt + SHOW_MS) {
            incoming = prepared;
            prepared = null;
            incoming.startedAt = up;
            bindPhotos();
            return;
        }
        if (incoming != null && up >= incoming.startedAt + FADE_MS) {
            Slide old = current;
            current = incoming;
            incoming = null;
            bindPhotos();
            if (old.image != current.image) {
                Bitmap gone = old.image, goneFrost = old.frost;
                handler.postDelayed(() -> {
                    gone.recycle();
                    goneFrost.recycle();
                }, 1000);
            }
            prepareNext();
        }
    }

    private void bindPhotos() {
        if (glassShader == null || current == null) return;
        glassShader.setInputShader("imageA", current.shader);
        glassShader.setInputShader("imageB", incoming != null ? incoming.shader : current.shader);
    }

    private void place(Slide s, long up, float[] out) {
        if (Ui.reduceMotion()) {
            out[0] = 0;
            out[1] = 0;
            out[2] = (float) w / s.image.getWidth();
            return;
        }
        float u = Ui.clamp((up - s.startedAt) / (float) (SHOW_MS + FADE_MS));
        float f = s.zoomIn ? u : 1 - u;
        float z = 1 + ZOOM * f;
        float rx = w * (z - 1) / 2, ry = h * (z - 1) / 2;
        out[0] = rx * (s.panX * f - 1);
        out[1] = ry * (s.panY * f - 1);
        out[2] = (float) w / s.image.getWidth() * z;
    }

    private void drawPhoto(Canvas c, Slide s, float[] place, float alpha) {
        if (alpha <= 0.004f) return;
        matrix.setScale(place[2], place[2]);
        matrix.postTranslate(place[0], place[1]);
        photoPaint.setAlpha(Math.round(255 * Math.min(1, alpha)));
        c.drawBitmap(s.image, matrix, photoPaint);
    }

    // MARK: - Frames: 20 per second, locked to every 3rd display frame (60 Hz)

    @Override public void doFrame(long frameTimeNanos) {
        if (!running) return;
        boolean quiet = Ui.reduceMotion() && current != null && incoming == null && playingCorner == null
                && (SystemClock.uptimeMillis() - firstAt) >= FIRST_MS;
        long interval = quiet ? 500_000_000L : 45_000_000L;
        if (frameTimeNanos - lastFrame >= interval) {
            lastFrame = frameTimeNanos;
            invalidate();
        }
        Choreographer.getInstance().postFrameCallback(this);
    }

    @Override protected void onDraw(Canvas canvas) {
        if (w == 0) return;
        long up = SystemClock.uptimeMillis();
        long now = System.currentTimeMillis();
        if (now / 60_000 != minute) {
            minute = now / 60_000;
            clock = Ui.clock(now);
            date = Ui.date(now);
            chromeDirty = true;
        }
        if (running) advance(up);
        if (!glassFor.equals(clock)) buildGlass(clock);

        float first = current == null ? 0 : fadeIn(up - firstAt, FIRST_MS);
        if (current == null || first < 1) canvas.drawRect(0, 0, w, h, black);
        if (current == null) return;

        place(current, up, placeA);
        float e = incoming == null ? 0 : fadeIn(up - incoming.startedAt, FADE_MS);
        drawPhoto(canvas, current, placeA, first);
        if (incoming != null) {
            place(incoming, up, placeB);
            drawPhoto(canvas, incoming, placeB, e);
        }

        if (chromeDirty) recordChrome();
        chrome.setAlpha(first);
        chrome.draw(canvas);
        if (playingCorner != null) {
            float x = RIGHT * k - playingCornerWidth - cornerCap * 0.6f - NowPlaying.barsWidth(cornerCap);
            drawBars(canvas, x, cornerBase, cornerCap, cornerQuote.getColor(), first);
        }
        drawGlass(canvas, first, e);
        drawCaptions(canvas, up);
    }

    private void fitPlaying() {
        String now = playing.text;
        if (now == null || cornerQuote == null) {
            playingCorner = null;
            return;
        }
        fit.set(cornerQuote);
        playingCorner = TextUtils.ellipsize(now, fit, 860 * s, TextUtils.TruncateAt.END).toString();
        playingCornerWidth = cornerQuote.measureText(playingCorner);
        cornerCap = Ui.cap(cornerQuote);
        cornerBase = CLOCK_TOP * k + Ui.cap(cornerClock) + PLAYING_GAP * s;
    }

    private void drawBars(Canvas c, float x, float base, float cap, int color, float alpha) {
        barPaint.setColor(Ui.alpha(color, alpha));
        NowPlaying.drawBars(c, x, base, cap, barPaint, true, barRect);
    }

    private static float fadeIn(long elapsed, long duration) {
        return Ui.smoothstep(0, duration, elapsed);
    }

    private static Bitmap withScrims(Bitmap photo, boolean withCaption, float lightCaption, float lightClock) {
        int w = photo.getWidth(), h = photo.getHeight();
        Canvas c = new Canvas(photo);
        Paint p = new Paint(Paint.DITHER_FLAG);
        float caption = withCaption ? scrimStrength(lightCaption, 0.5f) : 0, corner = scrimStrength(lightClock, 0.42f);
        p.setShader(new LinearGradient(0, h, 0, h * 0.42f,
                new int[] {Backdrop.black(0.55f * caption), Backdrop.black(0.33f * caption), Backdrop.black(0.11f * caption), 0},
                new float[] {0, 0.35f, 0.7f, 1}, Shader.TileMode.CLAMP));
        c.drawRect(0, h * 0.42f, w, h, p);
        RadialGradient around = new RadialGradient(0, h, w * 0.7f,
                new int[] {Backdrop.black(caption), Backdrop.black(0.55f * caption), Backdrop.black(0.15f * caption), 0},
                new float[] {0, 0.4f, 0.72f, 1}, Shader.TileMode.CLAMP);
        Matrix m = new Matrix();
        m.setScale(1, 0.62f, 0, h);
        around.setLocalMatrix(m);
        p.setShader(around);
        c.drawRect(0, h - w * 0.7f * 0.62f, w * 0.7f, h, p);
        p.setShader(new LinearGradient(0, 0, 0, h * 0.3f, new int[] {Backdrop.black(0.3f), Backdrop.black(0.075f), 0},
                new float[] {0, 0.45f, 1}, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h * 0.3f, p);
        float cx = w * 0.86f, cy = h * 0.15f;
        RadialGradient clockSide = new RadialGradient(cx, cy, w * 0.36f,
                new int[] {Backdrop.black(corner), Backdrop.black(0.6f * corner), Backdrop.black(0.15f * corner), 0},
                new float[] {0, 0.42f, 0.75f, 1}, Shader.TileMode.CLAMP);
        Matrix mc = new Matrix();
        mc.setScale(1, 0.72f, cx, cy);
        clockSide.setLocalMatrix(mc);
        p.setShader(clockSide);
        c.drawRect(w * 0.5f, 0, w, cy + w * 0.36f * 0.72f, p);
        return photo;
    }

    private static float scrimStrength(float light, float base) {
        float extra = Ui.reduceTransparency() || Ui.highContrast() ? 0.14f : 0f;
        return Math.max(base - 0.1f, Math.min(0.88f, base + extra + (light - 0.3f) * 0.9f));
    }

    // MARK: - Corner: date and weather, glass clock, now playing

    private void recordChrome() {
        Canvas c = chrome.beginRecording(w, h);
        try {
            float right = RIGHT * k;
            float x = right;
            HomeData.Weather wx = data.weather;
            if (!Double.isNaN(wx.temp) && Prefs.weather()) {
                String temp = HomeData.degrees(wx.temp);
                float tw = cornerDate.measureText(temp);
                c.drawText(temp, x - tw, DATE_BASE * k, cornerDate);
                x -= tw + 10 * s;
                String symbol = Symbols.weather(wx.code, wx.isDay);
                float size = 30 * s, sw = Symbols.width(getContext(), symbol, size);
                Symbols.draw(getContext(), c, symbol, x - sw / 2, DATE_BASE * k - Ui.halfCap(cornerDate), size, 0xEBFFFFFF);
                x -= sw + 26 * s;
            }
            c.drawText(date, x - cornerDate.measureText(date), DATE_BASE * k, cornerDate);

            GlassClock g = glass;
            if (g != null && glassShader != null && !Ui.reduceTransparency()) {
                shadowPaint.setAlpha(140);
                c.drawBitmap(g.shadow, g.x, g.y + 6 * s, shadowPaint);
            } else {
                cornerClock.getTextBounds(clock, 0, clock.length(), clockBounds);
                c.drawText(clock, right - clockBounds.right, CLOCK_TOP * k - clockBounds.top, cornerClock);
            }

            float base = CLOCK_TOP * k + Ui.cap(cornerClock) + PLAYING_GAP * s;
            if (playingCorner != null) c.drawText(playingCorner, right - playingCornerWidth, base, cornerQuote);
        } finally {
            chrome.endRecording();
        }
        chromeDirty = false;
    }

    private void drawGlass(Canvas c, float alpha, float e) {
        GlassClock g = glass;
        if (g == null || glassShader == null || Ui.reduceTransparency() || alpha <= 0.004f) return;
        float f = (float) current.image.getWidth() / current.frost.getWidth();
        glassShader.setFloatUniform("placeA", placeA[0], placeA[1], placeA[2] * f);
        if (incoming != null) {
            float fb = (float) incoming.image.getWidth() / incoming.frost.getWidth();
            glassShader.setFloatUniform("placeB", placeB[0], placeB[1], placeB[2] * fb);
        } else {
            glassShader.setFloatUniform("placeB", placeA[0], placeA[1], placeA[2] * f);
        }
        glassShader.setFloatUniform("mixB", incoming == null ? 0 : e);
        glassShader.setFloatUniform("origin", g.x, g.y);
        glassShader.setFloatUniform("ink", g.inkTop, g.inkHeight);
        glassShader.setFloatUniform("refraction", 14 * s);
        glassShader.setFloatUniform("specular", 1);
        glassShader.setFloatUniform("alpha", alpha);
        c.drawRect(g.x, g.y, g.x + g.cover.getWidth(), g.y + g.cover.getHeight(), glassPaint);
    }

    private void buildGlass(String text) {
        glassFor = text;
        if (glassShader == null || text.isEmpty()) {
            chromeDirty = true;
            return;
        }
        final Paint paint = new Paint(cornerClock);
        paint.clearShadowLayer();
        paint.setColor(0xFFFFFFFF);
        final float right = RIGHT * k, top = CLOCK_TOP * k, scale = s;
        final int gen = generation;
        worker.execute(() -> {
            GlassClock built = null;
            try {
                built = GlassClock.make(text, paint, right, top, scale, true);
            } catch (Throwable e) {
                AppLog.w("screensaver glass clock: " + e.getMessage());
            }
            final GlassClock g = built;
            if (g == null) return;
            handler.post(() -> {
                if (gen != generation || !text.equals(glassFor)) {
                    g.recycle();
                    return;
                }
                GlassClock old = glass;
                glass = g;
                glassShader.setInputShader("slope", GlassClock.nearest(g.slope));
                glassShader.setInputShader("cover", GlassClock.nearest(g.cover));
                chromeDirty = true;
                invalidate();
                if (old != null) handler.postDelayed(old::recycle, 1000);
            });
        });
    }

    // MARK: - Photo caption (bottom left)

    private void recordCaption(Slide sl) {
        Canvas c = sl.caption.beginRecording(w, h);
        try {
            if (sl.pick.photo != null || isWallpaper(sl.pick)) return;
            boolean hint = Prefs.saverWatch() && Recs.canOpen(getContext(), sl.pick);
            float x = MARGIN * k, metaBase = META_BASE * k - (hint ? 44 * s : 0), titleBase = metaBase - 58 * s;
            String title = sl.pick.title == null ? "" : sl.pick.title;
            StaticLayout t = StaticLayout.Builder.obtain(title, 0, title.length(), titlePaint, Math.round(TITLE_W * s))
                    .setMaxLines(2).setEllipsize(TextUtils.TruncateAt.END).setAlignment(Layout.Alignment.ALIGN_NORMAL)
                    .setIncludePad(false).build();
            float originY = titleBase - t.getLineBaseline(t.getLineCount() - 1);
            float capTop = originY + t.getLineBaseline(0) - Ui.cap(titlePaint);
            c.drawText(Recs.periodLabel(), x, capTop - 30 * s, labelPaint);
            c.save();
            c.translate(x - Ui.leftBearing(titlePaint, title), originY);
            t.draw(c);
            c.restore();
            if (sl.pick.meta != null && !sl.pick.meta.isEmpty()) c.drawText(sl.pick.meta, x, metaBase, metaPaint);
            if (hint) {
                c.drawText(Ui.trf("Press OK to watch on {app} · any other button to close", "app", Recs.targetName(getContext(), sl.pick)),
                        x, META_BASE * k, hintPaint);
            }
        } finally {
            sl.caption.endRecording();
        }
        sl.caption.setPosition(0, 0, w, h);
    }

    private Recs.Pick watchable() {
        Slide s = incoming != null && SystemClock.uptimeMillis() - incoming.startedAt > 1300 ? incoming : current;
        return s == null || s.pick.photo != null || isWallpaper(s.pick) || !Recs.canOpen(getContext(), s.pick) ? null : s.pick;
    }

    boolean watch() {
        Recs.Pick p = watchable();
        HomeApps.Item it = Recs.openItem(getContext(), p);
        if (it == null) return false;
        boolean opened = HomeApps.open(getContext(), it, null);
        if (!opened) AppLog.w("screensaver: couldn't open “" + p.title + "” in " + it.pkg);
        return opened;
    }

    private void drawCaptions(Canvas c, long up) {
        if (incoming == null) {
            float a = current.startedAt == firstAt ? fadeIn(up - firstAt - 700, 900) : 1;
            current.caption.setAlpha(a);
            current.caption.setTranslationY(14 * s * (1 - a));
            current.caption.draw(c);
            return;
        }
        long t = up - incoming.startedAt;
        float out = 1 - Ui.clamp(t / 500f);
        if (out > 0.004f) {
            current.caption.setAlpha(out);
            current.caption.setTranslationY(0);
            current.caption.draw(c);
        }
        float in = fadeIn(t - 1300, 900);
        if (in > 0.004f) {
            incoming.caption.setAlpha(in);
            incoming.caption.setTranslationY(14 * s * (1 - in));
            incoming.caption.draw(c);
        }
    }
}
