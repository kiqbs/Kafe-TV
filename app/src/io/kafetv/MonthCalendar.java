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

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final TextPaint fitPaint = new TextPaint();
    private final Map<String, JSONArray> memCache = new HashMap<>();

    private Paint dayPaint, weekPaint, holidayDayPaint, holidayNamePaint, todayTextPaint, dotPaint;
    private float k = 1;

    private volatile boolean fetching;
    private volatile long failedAt;
    private String loadedKey = "";
    private int cachedYear = -1, cachedMonth = -1;
    private final List<Holiday> monthHolidays = new ArrayList<>();
    private final Map<Integer, String> holidayByDay = new HashMap<>();

    void makePaints(float k) {
        this.k = k;
        dayPaint = Ui.numbers(Ui.medium, 21 * k, 0xEBFFFFFF);
        dayPaint.setTextAlign(Paint.Align.CENTER);
        weekPaint = Ui.text(Ui.semibold, 17 * k, 0xADFFFFFF);
        weekPaint.setTextAlign(Paint.Align.CENTER);
        holidayDayPaint = Ui.numbers(Ui.semibold, 20 * k, 0xF2FFFFFF);
        holidayNamePaint = Ui.text(Ui.medium, 20 * k, 0xCCFFFFFF);
        todayTextPaint = Ui.numbers(Ui.semibold, 21 * k, HomeView.INK);
        todayTextPaint.setTextAlign(Paint.Align.CENTER);
        dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    }

    void refreshHolidays(Context c, Runnable onUpdated) {
        Calendar cal = Calendar.getInstance(Ui.locale());
        int year = cal.get(Calendar.YEAR);
        int month = cal.get(Calendar.MONTH) + 1;
        String country = Place.region();
        String key = year + "_" + country;

        if (!key.equals(loadedKey) || month != cachedMonth || year != cachedYear) {
            JSONArray cached = loadCached(c, key);
            if (cached != null) {
                applyHolidays(cached, year, month);
                loadedKey = key;
                return;
            }
        }

        long now = System.currentTimeMillis();
        if (key.equals(loadedKey) || fetching || (failedAt != 0 && now - failedAt < 5 * 60_000L)) return;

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
                main.post(() -> {
                    Calendar cur = Calendar.getInstance(Ui.locale());
                    applyHolidays(arr, cur.get(Calendar.YEAR), cur.get(Calendar.MONTH) + 1);
                    loadedKey = key;
                    if (onUpdated != null) onUpdated.run();
                });
            } catch (Exception e) {
                failedAt = System.currentTimeMillis();
                AppLog.w("calendar holidays (" + key + "): " + e.getMessage());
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

    private void applyHolidays(JSONArray arr, int year, int month) {
        cachedYear = year;
        cachedMonth = month;
        monthHolidays.clear();
        holidayByDay.clear();
        String prefix = String.format(Locale.US, "%04d-%02d-", year, month);
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String date = o.optString("date", "");
            if (!date.startsWith(prefix) || date.length() < 10) continue;
            int day;
            try {
                day = Integer.parseInt(date.substring(8, 10));
            } catch (NumberFormatException e) {
                continue;
            }
            String name = o.optString("localName", "");
            if (name.isEmpty()) name = o.optString("name", "");
            if (name.isEmpty() || holidayByDay.containsKey(day)) continue;
            holidayByDay.put(day, name);
            monthHolidays.add(new Holiday(day, name));
        }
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

    void draw(Canvas c, RectF r, Paint cardTitle, Paint cardDim, Paint fill, HomeView host) {
        if (dayPaint == null) return;
        Locale loc = Ui.locale();
        Calendar cal = Calendar.getInstance(loc);
        int year = cal.get(Calendar.YEAR);
        int month = cal.get(Calendar.MONTH) + 1;
        int today = cal.get(Calendar.DAY_OF_MONTH);
        if (year != cachedYear || month != cachedMonth) {
            refreshHolidays(host.getContext(), host::invalidate);
        }

        int ink = host.tone(HomeView.L_INK, 0xFFFFFFFF);
        int dim = host.tone(HomeView.L_DIM, 0xADFFFFFF);
        int todayBg = Ui.alpha(ink, 0.95f);
        int todayFg = host.tone(HomeView.WHITE, HomeView.INK);
        int accent = host.tone(0xFFD94A38, 0xFFFF826E);

        dayPaint.setColor(Ui.alpha(ink, 0.92f));
        weekPaint.setColor(dim);
        holidayDayPaint.setColor(accent);
        holidayNamePaint.setColor(Ui.alpha(ink, 0.88f));
        todayTextPaint.setColor(todayFg);
        dotPaint.setColor(accent);

        float left = r.left + 28 * k;
        float split = r.left + 404 * k;

        // Month + Year title
        String monthTitle = new SimpleDateFormat("LLLL yyyy", loc).format(cal.getTime());
        if (!monthTitle.isEmpty()) {
            monthTitle = monthTitle.substring(0, 1).toUpperCase(loc) + monthTitle.substring(1);
        }
        c.drawText(monthTitle, left, r.top + 48 * k, cardTitle);

        // Weekday headers
        float gridW = split - 20 * k - left;
        float colW = gridW / 7f;
        int firstDow = cal.getFirstDayOfWeek();
        String[] shortDays = DateFormatSymbols.getInstance(loc).getShortWeekdays();
        float weekY = r.top + 84 * k;
        for (int col = 0; col < 7; col++) {
            int dow = ((firstDow - 1 + col) % 7) + 1;
            String label = shortDays[dow];
            if (label.endsWith(".")) label = label.substring(0, label.length() - 1);
            if (label.length() > 3) label = label.substring(0, 3);
            label = label.toUpperCase(loc);
            c.drawText(label, left + colW * (col + 0.5f), weekY, weekPaint);
        }

        // Day grid (6 rows)
        Calendar first = (Calendar) cal.clone();
        first.set(Calendar.DAY_OF_MONTH, 1);
        int offset = (first.get(Calendar.DAY_OF_WEEK) - firstDow + 7) % 7;
        int maxDay = cal.getActualMaximum(Calendar.DAY_OF_MONTH);
        float gridTop = r.top + 114 * k;
        float rowH = 30 * k;
        float pillR = 13 * k;

        for (int day = 1; day <= maxDay; day++) {
            int idx = offset + day - 1;
            int col = idx % 7;
            int row = idx / 7;
            float cx = left + colW * (col + 0.5f);
            float cy = gridTop + row * rowH;
            float textY = cy - (dayPaint.ascent() + dayPaint.descent()) / 2f;

            boolean isToday = day == today;
            boolean isHoliday = holidayByDay.containsKey(day);
            int dow = ((firstDow - 1 + col) % 7) + 1;
            boolean isWeekend = dow == Calendar.SATURDAY || dow == Calendar.SUNDAY;

            if (isToday) {
                fill.setShader(null);
                fill.setColor(todayBg);
                c.drawCircle(cx, cy, pillR, fill);
                c.drawText(String.valueOf(day), cx, textY, todayTextPaint);
            } else {
                dayPaint.setColor(isWeekend ? dim : Ui.alpha(ink, 0.92f));
                c.drawText(String.valueOf(day), cx, textY, dayPaint);
                if (isHoliday) {
                    c.drawCircle(cx, cy + pillR - 1 * k, 2.5f * k, dotPaint);
                }
            }
        }

        // Vertical divider
        fill.setShader(null);
        fill.setColor(host.tone(0x1A000000, 0x24FFFFFF));
        c.drawRoundRect(split - k, r.top + 34 * k, split + k, r.bottom - 34 * k, k, k, fill);

        // Holidays list on the right
        float hx = split + 22 * k;
        float maxW = r.right - 24 * k - hx;
        c.drawText(Ui.tr("Holidays"), hx, r.top + 48 * k, cardTitle);

        if (monthHolidays.isEmpty()) {
            fitPaint.set(cardDim);
            String empty = TextUtils.ellipsize(Ui.tr("No holidays this month."), fitPaint, maxW, TextUtils.TruncateAt.END).toString();
            c.drawText(empty, hx, r.top + 96 * k, cardDim);
            return;
        }

        float hy = r.top + 92 * k;
        float lineH = 38 * k;
        int maxItems = Math.min(monthHolidays.size(), 5);
        for (int i = 0; i < maxItems; i++) {
            Holiday h = monthHolidays.get(i);
            String dayStr = String.format(Locale.US, "%02d", h.day);
            float dayW = holidayDayPaint.measureText(dayStr) + 10 * k;
            c.drawText(dayStr, hx, hy, holidayDayPaint);
            fitPaint.set(holidayNamePaint);
            String name = TextUtils.ellipsize(h.name, fitPaint, Math.max(1, maxW - dayW), TextUtils.TruncateAt.END).toString();
            c.drawText(name, hx + dayW, hy, holidayNamePaint);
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
