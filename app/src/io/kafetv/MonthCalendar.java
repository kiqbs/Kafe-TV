package io.kafetv;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.text.TextPaint;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.DateFormatSymbols;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Read-only monthly calendar card for the home drawer, showing the current day and public holidays.
 */
final class MonthCalendar {
    static final float CARD_W = 656;

    static final class Holiday {
        final int day;
        final String name;

        Holiday(int day, String name) {
            this.day = day;
            this.name = name;
        }
    }

    private static final String[] DAY_LABELS = new String[32];
    private static final String[] HOLIDAY_DAY_LABELS = new String[32];
    static {
        for (int i = 1; i <= 31; i++) {
            DAY_LABELS[i] = String.valueOf(i);
            HOLIDAY_DAY_LABELS[i] = i < 10 ? "0" + i : DAY_LABELS[i];
        }
    }

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final TextPaint fitPaint = new TextPaint();
    private final Map<String, JSONArray> memCache = new HashMap<>();

    private Paint dayPaint, weekPaint, holidayDayPaint, holidayNamePaint, todayTextPaint, dotPaint;
    private float k = 1;

    private volatile boolean fetching;
    private volatile long failedAt;
    private volatile String failedKey = "";
    private String loadedKey = "";
    private String loadedCountry = "";
    private String cachedLang = "";
    private int cachedYear = -1, cachedMonth = -1;
    private volatile int holidaysVersion;
    private final List<Holiday> monthHolidays = new ArrayList<>();
    private final Map<Integer, String> holidayByDay = new HashMap<>();

    private Calendar drawCal;
    private int drawCalGen = -1;
    private int layoutYear = -1, layoutMonth = -1, layoutGen = -1, layoutHolVer = -1;
    private float layoutMaxW = -1;
    private String cachedTitle = "";
    private final String[] cachedWeekdays = new String[7];
    private int cachedFirstDow = Calendar.SUNDAY, cachedOffset, cachedMaxDay;
    private String cachedEmpty = "";
    private int cachedHolidayCount;
    private final String[] cachedHolidayDays = new String[5];
    private final String[] cachedHolidayNames = new String[5];

    int holidaysVersion() {
        return holidaysVersion;
    }

    void makePaints(float k) {
        this.k = k;
        boolean large = Prefs.largeText();
        float dayTs = large ? 1.08f : 1f;
        float weekTs = large ? 1.04f : 1f;
        float holTs = large ? 1.14f : 1f;
        dayPaint = Ui.numbers(Ui.medium, 23 * k * dayTs, 0xEBFFFFFF);
        dayPaint.setTextAlign(Paint.Align.CENTER);
        weekPaint = Ui.text(Ui.semibold, 20 * k * weekTs, 0xADFFFFFF);
        weekPaint.setTextAlign(Paint.Align.CENTER);
        holidayDayPaint = Ui.numbers(Ui.semibold, 23 * k * holTs, 0xF2FFFFFF);
        holidayNamePaint = Ui.text(Ui.medium, 23 * k * holTs, 0xCCFFFFFF);
        todayTextPaint = Ui.numbers(Ui.semibold, 23 * k * dayTs, HomeView.INK);
        todayTextPaint.setTextAlign(Paint.Align.CENTER);
        dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        layoutMaxW = -1;
    }

    void refreshHolidays(Context c, Runnable onUpdated) {
        Calendar cal = Calendar.getInstance(Ui.locale());
        int year = cal.get(Calendar.YEAR);
        int month = cal.get(Calendar.MONTH) + 1;
        String country = Place.region();
        String lang = Ui.language;
        String key = year + "_" + country;

        if (!key.equals(loadedKey) || month != cachedMonth || year != cachedYear || !lang.equals(cachedLang)) {
            JSONArray cached = loadCached(c, key);
            if (cached != null) {
                applyHolidays(cached, year, month, lang);
                loadedKey = key;
                loadedCountry = country;
                return;
            }
        }

        long now = System.currentTimeMillis();
        if (key.equals(loadedKey) || fetching || (key.equals(failedKey) && failedAt != 0 && now - failedAt < 5 * 60_000L)) return;

        if (!country.equals(loadedCountry) && !monthHolidays.isEmpty()) {
            monthHolidays.clear();
            holidayByDay.clear();
            holidaysVersion++;
        }
        fetching = true;
        io.execute(() -> {
            try {
                String body = httpGet("https://date.nager.at/api/v3/PublicHolidays/" + year + "/" + country);
                JSONArray arr = new JSONArray(body);
                synchronized (memCache) {
                    memCache.put(key, arr);
                }
                c.getSharedPreferences("calendar_holidays", Context.MODE_PRIVATE)
                        .edit().putString("h_" + key, body).apply();
                fetching = false;
                main.post(() -> {
                    Calendar cur = Calendar.getInstance(Ui.locale());
                    applyHolidays(arr, cur.get(Calendar.YEAR), cur.get(Calendar.MONTH) + 1, Ui.language);
                    loadedKey = key;
                    loadedCountry = country;
                    if (onUpdated != null) onUpdated.run();
                });
            } catch (Exception e) {
                failedKey = key;
                failedAt = System.currentTimeMillis();
                fetching = false;
                AppLog.w("calendar holidays (" + key + "): " + e.getMessage());
                main.post(() -> {
                    holidaysVersion++;
                    if (onUpdated != null) onUpdated.run();
                });
            } finally {
                fetching = false;
            }
        });
    }

    private JSONArray loadCached(Context c, String key) {
        synchronized (memCache) {
            JSONArray m = memCache.get(key);
            if (m != null) return m;
        }
        SharedPreferences sp = c.getSharedPreferences("calendar_holidays", Context.MODE_PRIVATE);
        String raw = sp.getString("h_" + key, null);
        if (raw == null) return null;
        try {
            JSONArray arr = new JSONArray(raw);
            synchronized (memCache) {
                memCache.put(key, arr);
            }
            return arr;
        } catch (Exception e) {
            return null;
        }
    }

    private void applyHolidays(JSONArray arr, int year, int month, String lang) {
        cachedYear = year;
        cachedMonth = month;
        cachedLang = lang;
        monthHolidays.clear();
        holidayByDay.clear();
        boolean en = "en".equals(lang);
        String prefix = String.format(Locale.US, "%04d-%02d-", year, month);
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null || !o.optBoolean("global", true)) continue;
            String date = o.optString("date", "");
            if (!date.startsWith(prefix) || date.length() < 10) continue;
            int day;
            try {
                day = Integer.parseInt(date.substring(8, 10));
            } catch (NumberFormatException e) {
                continue;
            }
            String name = en ? o.optString("name", "") : o.optString("localName", "");
            if (name.isEmpty()) name = en ? o.optString("localName", "") : o.optString("name", "");
            if (name.isEmpty() || holidayByDay.containsKey(day)) continue;
            holidayByDay.put(day, name);
            monthHolidays.add(new Holiday(day, name));
        }
        holidaysVersion++;
    }

    private static String httpGet(String urlStr) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(8000);
        conn.setRequestProperty("User-Agent", "KafeTV");
        try (InputStream in = conn.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            return out.toString("UTF-8");
        } finally {
            conn.disconnect();
        }
    }

    private void ensureDrawCache(int year, int month, float maxW, Paint cardDim) {
        if (year == layoutYear && month == layoutMonth && Ui.generation == layoutGen
                && holidaysVersion == layoutHolVer && Math.abs(maxW - layoutMaxW) < 0.5f) {
            return;
        }
        layoutYear = year;
        layoutMonth = month;
        layoutGen = Ui.generation;
        layoutHolVer = holidaysVersion;
        layoutMaxW = maxW;

        Locale loc = Ui.locale();
        String monthTitle = new SimpleDateFormat("LLLL yyyy", loc).format(drawCal.getTime());
        if (!monthTitle.isEmpty()) {
            monthTitle = monthTitle.substring(0, 1).toUpperCase(loc) + monthTitle.substring(1);
        }
        cachedTitle = monthTitle;

        cachedFirstDow = drawCal.getFirstDayOfWeek();
        String[] shortDays = DateFormatSymbols.getInstance(loc).getShortWeekdays();
        for (int col = 0; col < 7; col++) {
            int dow = ((cachedFirstDow - 1 + col) % 7) + 1;
            String label = shortDays[dow];
            if (label.endsWith(".")) label = label.substring(0, label.length() - 1);
            if (label.length() > 3) label = label.substring(0, 3);
            cachedWeekdays[col] = label.toUpperCase(loc);
        }

        Calendar first = (Calendar) drawCal.clone();
        first.set(Calendar.DAY_OF_MONTH, 1);
        cachedOffset = (first.get(Calendar.DAY_OF_WEEK) - cachedFirstDow + 7) % 7;
        cachedMaxDay = Math.min(drawCal.getActualMaximum(Calendar.DAY_OF_MONTH), 31);

        fitPaint.set(cardDim);
        cachedEmpty = TextUtils.ellipsize(Ui.tr("No holidays this month."), fitPaint, maxW, TextUtils.TruncateAt.END).toString();

        cachedHolidayCount = Math.min(monthHolidays.size(), 5);
        fitPaint.set(holidayNamePaint);
        for (int i = 0; i < cachedHolidayCount; i++) {
            Holiday h = monthHolidays.get(i);
            String dayStr = h.day >= 1 && h.day <= 31 ? HOLIDAY_DAY_LABELS[h.day] : "";
            cachedHolidayDays[i] = dayStr;
            float dayW = holidayDayPaint.measureText(dayStr) + 10 * k;
            cachedHolidayNames[i] = TextUtils.ellipsize(h.name, fitPaint, Math.max(1, maxW - dayW), TextUtils.TruncateAt.END).toString();
        }
    }

    void draw(Canvas c, RectF r, Paint cardTitle, Paint cardDim, Paint fill, HomeView host) {
        if (dayPaint == null) return;
        if (drawCal == null || drawCalGen != Ui.generation) {
            drawCal = Calendar.getInstance(Ui.locale());
            drawCalGen = Ui.generation;
        }
        drawCal.setTimeInMillis(System.currentTimeMillis());
        int year = drawCal.get(Calendar.YEAR);
        int month = drawCal.get(Calendar.MONTH) + 1;
        int today = drawCal.get(Calendar.DAY_OF_MONTH);
        if (year != cachedYear || month != cachedMonth || !Ui.language.equals(cachedLang) || !Place.region().equals(loadedCountry)) {
            refreshHolidays(host.getContext(), host::invalidateDrawer);
        }

        float left = r.left + 28 * k;
        float split = r.left + 404 * k;
        float hx = split + 22 * k;
        float maxW = r.right - 24 * k - hx;
        ensureDrawCache(year, month, maxW, cardDim);

        boolean hc = Ui.highContrast();
        int ink = host.tone(HomeView.L_INK, 0xFFFFFFFF);
        int dim = hc ? host.tone(HomeView.L_INK, 0xE6FFFFFF) : host.tone(HomeView.L_DIM, 0xADFFFFFF);
        int todayBg = Ui.alpha(ink, 0.95f);
        int todayFg = host.tone(HomeView.WHITE, HomeView.INK);
        int accent = host.tone(0xFFD94A38, 0xFFFF826E);

        dayPaint.setColor(Ui.alpha(ink, hc ? 1f : 0.92f));
        weekPaint.setColor(dim);
        holidayDayPaint.setColor(accent);
        holidayNamePaint.setColor(Ui.alpha(ink, hc ? 1f : 0.88f));
        todayTextPaint.setColor(todayFg);
        dotPaint.setColor(accent);

        // Month + Year title
        c.drawText(cachedTitle, left, r.top + 48 * k, cardTitle);

        // Weekday headers
        float gridW = split - 20 * k - left;
        float colW = gridW / 7f;
        float weekY = r.top + 84 * k;
        for (int col = 0; col < 7; col++) {
            c.drawText(cachedWeekdays[col], left + colW * (col + 0.5f), weekY, weekPaint);
        }

        // Day grid (6 rows)
        float gridTop = r.top + 114 * k;
        float rowH = 30 * k;
        float pillR = (Prefs.largeText() ? 17.5f : 16f) * k;
        float dotY = (Prefs.largeText() ? 13.5f : 12f) * k;

        for (int day = 1; day <= cachedMaxDay; day++) {
            int idx = cachedOffset + day - 1;
            int col = idx % 7;
            int row = idx / 7;
            float cx = left + colW * (col + 0.5f);
            float cy = gridTop + row * rowH;
            float textY = cy - (dayPaint.ascent() + dayPaint.descent()) / 2f;

            boolean isToday = day == today;
            boolean isHoliday = holidayByDay.containsKey(day);
            int dow = ((cachedFirstDow - 1 + col) % 7) + 1;
            boolean isWeekend = dow == Calendar.SATURDAY || dow == Calendar.SUNDAY;

            if (isToday) {
                fill.setShader(null);
                fill.setColor(todayBg);
                c.drawCircle(cx, cy, pillR, fill);
                c.drawText(DAY_LABELS[day], cx, textY, todayTextPaint);
            } else {
                dayPaint.setColor(isWeekend ? dim : Ui.alpha(ink, 0.92f));
                c.drawText(DAY_LABELS[day], cx, textY, dayPaint);
                if (isHoliday) {
                    c.drawCircle(cx, cy + dotY, 2.5f * k, dotPaint);
                }
            }
        }

        // Vertical divider
        fill.setShader(null);
        fill.setColor(host.tone(0x1A000000, 0x24FFFFFF));
        c.drawRoundRect(split - k, r.top + 34 * k, split + k, r.bottom - 34 * k, k, k, fill);

        // Holidays list on the right
        c.drawText(Ui.tr("Holidays"), hx, r.top + 48 * k, cardTitle);

        if (cachedHolidayCount == 0) {
            c.drawText(fetching ? "…" : cachedEmpty, hx, r.top + 96 * k, cardDim);
            return;
        }

        float hy = r.top + 92 * k;
        float lineH = 38 * k;
        for (int i = 0; i < cachedHolidayCount; i++) {
            String dayStr = cachedHolidayDays[i];
            float dayW = holidayDayPaint.measureText(dayStr) + 10 * k;
            c.drawText(dayStr, hx, hy, holidayDayPaint);
            c.drawText(cachedHolidayNames[i], hx + dayW, hy, holidayNamePaint);
            hy += lineH;
        }
    }

    String summaryText() {
        Locale loc = Ui.locale();
        Calendar cal = Calendar.getInstance(loc);
        String monthTitle = new SimpleDateFormat("LLLL yyyy", loc).format(cal.getTime());
        StringBuilder sb = new StringBuilder(monthTitle)
                .append(". ").append(Ui.trf("Day {n}", "n", cal.get(Calendar.DAY_OF_MONTH))).append(". ");
        if (monthHolidays.isEmpty()) {
            sb.append(Ui.tr("No holidays this month."));
        } else {
            sb.append(Ui.tr("Holidays")).append(": ");
            for (int i = 0; i < monthHolidays.size(); i++) {
                if (i > 0) sb.append(", ");
                Holiday h = monthHolidays.get(i);
                sb.append(h.day).append(' ').append(h.name);
            }
            sb.append('.');
        }
        return sb.toString();
    }
}
