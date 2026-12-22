package io.kafetv;

import android.content.Context;
import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.icu.text.PluralRules;
import android.os.Build;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Fonts, translations and shared UI/IO helpers for the home screen, the screensaver and the settings. Font: Inter
 * (variable, assets/fonts, SIL OFL), with the "display" optical size for large text and the "text" size for small text;
 * without it, the system font at a similar weight.
 */
final class Ui {
    private Ui() {}

    /** Fixed UI component scale relative to the 1920x1080 virtual canvas. */
    static final float SCALE = 0.84f;

    /** Under 3 GB of RAM, read once from /proc: available before Ui.init runs. */
    static final boolean SMALL_MEMORY = smallMemory();

    /**
     * Android 8 to 11, and Android 12 and 12L short on memory (plus Lite builds): their GPUs need the cheaper drawing
     * paths (Shadows, rounded images) and can't afford the off-screen layers.
     */
    static final boolean LEGACY = Config.LITE || Build.VERSION.SDK_INT < 31 || (Build.VERSION.SDK_INT < 33 && SMALL_MEMORY);

    private static boolean smallMemory() {
        try (BufferedReader r = new BufferedReader(new FileReader("/proc/meminfo"))) {
            String line = r.readLine();
            if (line != null && line.startsWith("MemTotal:")) {
                return Long.parseLong(line.replaceAll("\\D+", "")) < 3L * 1024 * 1024;
            }
        } catch (Exception ignored) {}
        return false;
    }

    /**
     * The language in use: "en" or one with a catalogue in assets/i18n (pt, es, de, fr, zh-CN…), picked in the settings
     * or, with "auto", the TV's own (English when there is no catalogue for it).
     */
    static volatile String language = "en";
    /** Bumped when the language changes: text cached by the screens is made again. */
    static volatile int generation;
    static Typeface light, displayMedium, displaySemibold, regular, medium, semibold;
    private static boolean loaded;
    private static final Rect BOUNDS = new Rect();
    private static final RectF OVAL = new RectF();

    static synchronized void init(Context c) {
        if (loaded) return;
        loaded = true;
        AssetManager a = c.getAssets();
        boolean hasFont = has(a, FONT);
        light = font(a, hasFont, 32, 300);
        displayMedium = font(a, hasFont, 32, 500);
        displaySemibold = font(a, hasFont, 32, 600);
        regular = font(a, hasFont, 14, 400);
        medium = font(a, hasFont, 14, 500);
        semibold = font(a, hasFont, 14, 600);
    }

    /** Inter at an optical size (14 = text, 32 = display) and weight; the system font if the file is missing. */
    private static Typeface font(AssetManager a, boolean hasFont, int opticalSize, int weight) {
        if (hasFont && Build.VERSION.SDK_INT >= 26) {
            try {
                Typeface t = VariableFont.create(a, FONT, opticalSize, weight);
                if (t != null) return t;
            } catch (RuntimeException ignored) {
            }
        }
        if (Build.VERSION.SDK_INT >= 28) return Weighted.create(weight);
        return Typeface.create(Typeface.DEFAULT, weight >= 600 ? Typeface.BOLD : Typeface.NORMAL);
    }

    /** Only this class touches the Android 8 call, so Ui itself still verifies on Android 7.1. */
    private static final class VariableFont {
        static Typeface create(AssetManager a, String path, int opticalSize, int weight) {
            return new Typeface.Builder(a, path)
                    .setFontVariationSettings("'opsz' " + opticalSize + ", 'wght' " + weight).build();
        }
    }

    /** Only this class touches the Android 9 call, so Ui itself still verifies on Android 8 (like Recording.Node). */
    private static final class Weighted {
        static Typeface create(int weight) {
            return Typeface.create(Typeface.DEFAULT, weight, false);
        }
    }

    private static final String FONT = "fonts/InterVariable.ttf";

    // MARK: - Text in the viewer's language

    private static volatile Map<String, String> catalogue = Collections.emptyMap();
    private static volatile Locale locale = Locale.US;
    private static volatile PluralRules plurals = PluralRules.forLocale(Locale.US);
    private static volatile String[] languages;
    private static final Map<String, String> CONTEXT_FREE = new ConcurrentHashMap<>();
    private static final String[][] REGIONS = {
        {"pt", "BR"}, {"es", "ES"}, {"de", "DE"}, {"fr", "FR"}, {"it", "IT"}, {"nl", "NL"}, {"pl", "PL"}, {"sv", "SE"},
        {"da", "DK"}, {"nb", "NO"}, {"fi", "FI"}, {"cs", "CZ"}, {"ro", "RO"}, {"tr", "TR"}, {"ru", "RU"}, {"uk", "UA"},
        {"el", "GR"}, {"ja", "JP"}, {"ko", "KR"}, {"hi", "IN"}, {"id", "ID"}, {"vi", "VN"}, {"th", "TH"},
    };

    /** The text for this English key in the current language (the English itself when there is none). */
    static String tr(String english) {
        String s = catalogue.get(english);
        if (s != null) return s;
        if (english.indexOf('|') < 0) return english;
        String plain = CONTEXT_FREE.get(english);
        if (plain == null) {
            plain = english.substring(english.indexOf('|') + 1);
            CONTEXT_FREE.put(english, plain);
        }
        s = catalogue.get(plain);
        return s != null ? s : plain;
    }

    /** A pattern with named placeholders, filled from name/value pairs: trf("{n} min ago", "n", 12). */
    static String trf(String english, Object... nameValue) {
        String t = tr(english);
        int open = t.indexOf('{');
        if (open < 0) return t;
        StringBuilder b = new StringBuilder(t.length() + 24);
        int from = 0;
        while (open >= 0) {
            int close = t.indexOf('}', open);
            if (close < 0) break;
            b.append(t, from, open);
            boolean found = false;
            for (int i = 0; i + 1 < nameValue.length; i += 2) {
                String name = (String) nameValue[i];
                if (name.length() == close - open - 1 && t.regionMatches(open + 1, name, 0, name.length())) {
                    b.append(nameValue[i + 1]);
                    found = true;
                    break;
                }
            }
            if (!found) b.append(t, open, close + 1);
            from = close + 1;
            open = t.indexOf('{', from);
        }
        return b.append(t, from, t.length()).toString();
    }

    /**
     * A count with its word in the right plural form: plural("plural|one:{n} season|other:{n} seasons", 3).
     */
    static String plural(String key, long n) {
        String forms = tr(key), category = plurals.select(n), chosen = null, other = null, last = forms;
        int from = 0;
        while (from <= forms.length()) {
            int bar = forms.indexOf('|', from);
            if (bar < 0) bar = forms.length();
            String form = forms.substring(from, bar);
            int colon = form.indexOf(':');
            String name = colon < 0 ? "" : form.substring(0, colon).trim();
            last = colon < 0 ? form : form.substring(colon + 1);
            if (name.equals(category)) chosen = last;
            if (name.equals("other")) other = last;
            from = bar + 1;
        }
        String text = chosen != null ? chosen : other != null ? other : last;
        return text.replace("{n}", String.valueOf(n));
    }

    /** Dates and numbers in the current language (the TV's own country when it is in that language). */
    static Locale locale() {
        return locale;
    }

    /** "en" and every language with a catalogue, sorted by code. */
    static String[] languages() {
        String[] l = languages;
        if (l != null) return l;
        List<String> found = new ArrayList<>();
        found.add("en");
        Context c = Prefs.context();
        try {
            String[] files = c == null ? null : c.getAssets().list("i18n");
            for (String f : files == null ? new String[0] : files) {
                if (f.endsWith(".json") && !f.equals("en.json")) found.add(f.substring(0, f.length() - 5));
            }
        } catch (IOException e) {
            AppLog.w("i18n: " + e.getMessage());
        }
        Collections.sort(found);
        l = found.toArray(new String[0]);
        if (c != null) languages = l;
        return l;
    }

    /** The language's own name, capitalized: "Português", "Deutsch", "Français", "日本語". */
    static String languageName(String code) {
        if (code.equalsIgnoreCase("zh-CN")) return "简体中文";
        if (code.equalsIgnoreCase("zh-TW")) return "繁體中文";
        Locale l = Locale.forLanguageTag(code);
        String name = l.getDisplayLanguage(l);
        if (name.isEmpty()) return code;
        return name.substring(0, 1).toUpperCase(l) + name.substring(1);
    }

    /** After the language changes in the settings (and once Prefs can read them). */
    static synchronized void applyLanguage() {
        applyLanguage(Prefs.language());
    }

    /** The same for a setting ("auto", "fr"…) given by the caller (SleepOverlay gets it in its Intent). */
    static synchronized void applyLanguage(String setting) {
        String lang = resolve(setting);
        Map<String, String> cat = Collections.emptyMap();
        if (!lang.equals("en")) {
            cat = load(lang);
            if (cat == null) {
                lang = "en";
                cat = Collections.emptyMap();
            }
        }
        catalogue = cat;
        locale = localeOf(lang);
        plurals = PluralRules.forLocale(locale);
        language = lang;
        DATE_PATTERNS.clear();
        DATE_PATTERNS_24.clear();
        generation++;
    }

    private static String resolve(String setting) {
        if (!setting.equals("auto")) {
            String code = match(setting.replace('_', '-'));
            if (code != null) return code;
        }
        Locale tv = Locale.getDefault();
        String lang = base(tv.getLanguage());
        if (lang.equals("zh") && !"Hans".equals(tv.getScript()) && ("Hant".equals(tv.getScript()) || "TW".equals(tv.getCountry())
                || "HK".equals(tv.getCountry()) || "MO".equals(tv.getCountry()))) {
            for (String code : languages()) if (code.equalsIgnoreCase("zh-TW")) return code;
            return "en";
        }
        String code = match(lang);
        return code != null ? code : "en";
    }

    private static String match(String tag) {
        String[] all = languages();
        for (String code : all) if (code.equalsIgnoreCase(tag)) return code;
        int dash = tag.indexOf('-');
        String lang = base(dash < 0 ? tag : tag.substring(0, dash));
        for (String code : all) {
            int d = code.indexOf('-');
            if ((d < 0 ? code : code.substring(0, d)).equalsIgnoreCase(lang)) return code;
        }
        return null;
    }

    private static String base(String lang) {
        lang = lang.toLowerCase(Locale.ROOT);
        return lang.equals("in") ? "id" : lang.equals("iw") ? "he" : lang.equals("no") || lang.equals("nn") ? "nb" : lang;
    }

    private static Locale localeOf(String lang) {
        if (lang.equals("en")) return Locale.US;
        if (lang.equals("pt")) return new Locale("pt", "BR");
        if (lang.indexOf('-') > 0) return Locale.forLanguageTag(lang);
        Locale tv = Locale.getDefault();
        if (lang.equals(base(tv.getLanguage()))) return tv;
        for (String[] r : REGIONS) if (r[0].equals(lang)) return new Locale(lang, r[1]);
        return new Locale(lang);
    }

    private static Map<String, String> load(String lang) {
        Context c = Prefs.context();
        if (c == null) return null;
        try (InputStream in = c.getAssets().open("i18n/" + lang + ".json")) {
            JSONObject o = new JSONObject(readUtf8(in));
            HashMap<String, String> map = new HashMap<>(o.length() * 2);
            for (java.util.Iterator<String> keys = o.keys(); keys.hasNext(); ) {
                String key = keys.next();
                map.put(key, o.getString(key));
            }
            return map;
        } catch (Exception e) {
            AppLog.w("i18n " + lang + ": " + e.getMessage());
            return null;
        }
    }

    private static boolean has(AssetManager a, String path) {
        try (InputStream in = a.open(path)) {
            return in != null;
        } catch (IOException e) {
            return false;
        }
    }

    static Paint text(Typeface face, float size, int color) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        p.setTypeface(face);
        p.setTextSize(size);
        p.setColor(color);
        return p;
    }

    /** Fixed-width digits so clocks and numbers don't jitter when a digit changes. */
    static Paint numbers(Typeface face, float size, int color) {
        Paint p = text(face, size, color);
        p.setFontFeatureSettings("'tnum'");
        return p;
    }

    /** Height of capital letters (and digits) above the baseline. */
    static float cap(Paint p) {
        synchronized (BOUNDS) {
            p.getTextBounds("H8", 0, 2, BOUNDS);
            return -BOUNDS.top;
        }
    }

    /** Half the cap height: added to the center line, it gives the baseline that centers the text. */
    static float halfCap(Paint p) {
        return cap(p) / 2f;
    }

    /** Left bearing of the first character (large, thin fonts start a little inward). */
    static float leftBearing(Paint p, String s) {
        if (s.isEmpty()) return 0;
        synchronized (BOUNDS) {
            p.getTextBounds(s, 0, 1, BOUNDS);
            return BOUNDS.left;
        }
    }

    static int alpha(int color, float a) {
        int base = (color >>> 24) & 255;
        return (Math.round(base * Math.max(0, Math.min(1, a))) << 24) | (color & 0xFFFFFF);
    }

    // MARK: - Accessibility

    static float textScale() {
        return Prefs.largeText() ? 1.18f : 1f;
    }

    static boolean highContrast() {
        return Prefs.highContrastFocus();
    }

    static boolean reduceTransparency() {
        return Prefs.reduceTransparency();
    }

    static boolean reduceMotion() {
        return Prefs.reduceMotion();
    }

    static int boostAlpha(int color, int minAlpha) {
        if (!highContrast()) return color;
        int a = Math.max((color >>> 24) & 0xFF, Math.max(0, Math.min(255, minAlpha)));
        return (a << 24) | (color & 0xFFFFFF);
    }

    static float clamp(float v) {
        return Math.max(0, Math.min(1, v));
    }

    static float smoothstep(float e0, float e1, float x) {
        float t = clamp((x - e0) / (e1 - e0));
        return t * t * (3 - 2 * t);
    }

    static int blend(int a, int b, float t) {
        int r = Math.round(Color.red(a) + (Color.red(b) - Color.red(a)) * t);
        int g = Math.round(Color.green(a) + (Color.green(b) - Color.green(a)) * t);
        int bl = Math.round(Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t);
        return 0xFF000000 | (r << 16) | (g << 8) | bl;
    }

    static int blendArgb(int a, int b, float t) {
        t = clamp(t);
        int al = Math.round(Color.alpha(a) + (Color.alpha(b) - Color.alpha(a)) * t);
        int r = Math.round(Color.red(a) + (Color.red(b) - Color.red(a)) * t);
        int g = Math.round(Color.green(a) + (Color.green(b) - Color.green(a)) * t);
        int bl = Math.round(Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t);
        return Color.argb(al, r, g, bl);
    }

    /** Relative time label ("now", "12 min ago", "3 h ago", "2 days ago"). */
    static String ago(long at) {
        long minutes = Math.max(0, (System.currentTimeMillis() - at) / 60_000);
        if (minutes < 1) return tr("now");
        if (minutes < 60) return trf("{n} min ago", "n", minutes);
        if (minutes < 48 * 60) return trf("{n} h ago", "n", minutes / 60);
        return plural("plural|one:{n} day ago|other:{n} days ago", minutes / 1440);
    }

    /** Reads an InputStream up to `maxBytes` (<= 0 for unlimited) into a byte[]. */
    static byte[] readBytes(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int n;
        while ((n = in.read(buffer)) > 0) {
            out.write(buffer, 0, n);
            if (maxBytes > 0 && out.size() > maxBytes) throw new IOException("stream too large");
        }
        return out.toByteArray();
    }

    static String readUtf8(InputStream in) throws IOException {
        return new String(readBytes(in, 0), StandardCharsets.UTF_8);
    }

    /** Writes `target` atomically via a per-process `.tmp` sibling so readers never see a truncated file. */
    static boolean writeAtomic(File target, byte[] data, boolean sync) {
        File tmp = new File(target.getParentFile(), target.getName() + "." + android.os.Process.myPid() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(data);
            if (sync) out.getFD().sync();
        } catch (IOException e) {
            tmp.delete();
            return false;
        }
        if (tmp.renameTo(target)) return true;
        tmp.delete();
        return false;
    }

    /** Largest 2w×2h step `downscale` takes (about 10 MB). */
    private static final long SMOOTH_STEP_PIXELS = 2_600_000;

    static Bitmap downscale(Bitmap src, int w, int h) {
        w = Math.max(1, w);
        h = Math.max(1, h);
        Bitmap b = src;
        while (b.getWidth() / 2 >= w && b.getHeight() / 2 >= h) {
            Bitmap half = Bitmap.createScaledBitmap(b, b.getWidth() / 2, b.getHeight() / 2, true);
            if (b != src) b.recycle();
            b = half;
        }
        if ((2 * b.getWidth() > 3 * w || 2 * b.getHeight() > 3 * h) && 4L * w * h <= SMOOTH_STEP_PIXELS) {
            Bitmap twice = Bitmap.createScaledBitmap(b, 2 * w, 2 * h, true);
            if (b != src) b.recycle();
            b = twice;
        }
        if (b.getWidth() == w && b.getHeight() == h) return b;
        Bitmap out = Bitmap.createScaledBitmap(b, w, h, true);
        if (b != src && b != out) b.recycle();
        return out;
    }

    static final int[] BAYER = {0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5};

    static Shader gradient(int height, int top, int bottom) {
        int n = Math.max(2, height);
        int[] px = new int[4 * n];
        for (int y = 0; y < n; y++) {
            float t = y / (float) (n - 1);
            for (int x = 0; x < 4; x++) {
                float d = (BAYER[(y & 3) * 4 + x] + 0.5f) / 16f;
                int c = 0;
                for (int s = 0; s < 32; s += 8) {
                    float a = (top >>> s) & 255, b = (bottom >>> s) & 255;
                    c |= Math.min(255, (int) (a + (b - a) * t + d)) << s;
                }
                px[y * 4 + x] = c;
            }
        }
        Bitmap b = Bitmap.createBitmap(px, 4, n, Bitmap.Config.ARGB_8888);
        return new BitmapShader(b, Shader.TileMode.REPEAT, Shader.TileMode.CLAMP);
    }

    private static final Map<String, DatePattern> DATE_PATTERNS = new HashMap<>(), DATE_PATTERNS_24 = new HashMap<>();
    private static final String[][] TWENTY_FOUR = {{"format|h:mm", "HH:mm"}, {"format|h:mm a", "HH:mm"}, {"format|h a", "HH:mm"}};

    static synchronized DatePattern datePattern(String key) {
        boolean h24 = language.equals("en") && Prefs.clock24();
        Map<String, DatePattern> patterns = h24 ? DATE_PATTERNS_24 : DATE_PATTERNS;
        DatePattern pattern = patterns.get(key);
        if (pattern == null) {
            String text = tr(key);
            if (h24) for (String[] f : TWENTY_FOUR) if (f[0].equals(key)) text = f[1];
            Locale loc = locale();
            try {
                new SimpleDateFormat(text, loc);
            } catch (IllegalArgumentException e) {
                AppLog.w("i18n " + language + ": invalid date pattern for " + key);
                text = key.substring("format|".length());
                loc = Locale.US;
            }
            pattern = new DatePattern(text, loc);
            patterns.put(key, pattern);
        }
        return pattern;
    }

    static final class DatePattern {
        final String text;
        final Locale locale;

        DatePattern(String text, Locale locale) {
            this.text = text;
            this.locale = locale;
        }

        String format(long at) {
            return new SimpleDateFormat(text, locale).format(new Date(at));
        }
    }

    static String clock(long now) {
        return Ui.datePattern("format|h:mm").format(now);
    }

    static String time(long at) {
        return once(Prefs.clock24() ? "time24" : "time", at, () -> Ui.datePattern("format|h:mm a").format(at));
    }

    private static final HashMap<String, String> FORMATTED = new HashMap<>();

    static String once(String kind, double value, Supplier<String> format) {
        String key = kind + '|' + language + '|' + value;
        synchronized (FORMATTED) {
            String s = FORMATTED.get(key);
            if (s == null) {
                if (FORMATTED.size() > 200) FORMATTED.clear();
                s = format.get();
                FORMATTED.put(key, s);
            }
            return s;
        }
    }

    static String date(long now) {
        return Ui.datePattern("format|EEEE, MMMM d").format(now);
    }

    static String shortDate(long now) {
        String s = Ui.datePattern("format|EEE, d").format(now).replace(".,", ",");
        if (s.isEmpty()) return s;
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    static void spinner(Canvas c, float cx, float cy, float r, float seconds, Paint stroke) {
        OVAL.set(cx - r, cy - r, cx + r, cy + r);
        c.drawArc(OVAL, (seconds * 360f) % 360f, 270f, false, stroke);
    }
}
