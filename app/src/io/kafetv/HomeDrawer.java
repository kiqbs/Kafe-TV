package io.kafetv;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.TextPaint;
import android.text.TextUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * The bottom drawer on the home screen: centered "All Apps" pill and the "Daily summary" (Weather + Calendar) cards.
 */
final class HomeDrawer {
    private static final float MARGIN = 80, CONTENT_R = 1840;
    private static final float PILL_H = 78, PILL_ICON = 30, PILL_GAP = 16, PILL_PAD_X = 42;
    private static final float CARDS_BOTTOM = 1014, CARDS_H = 300, CARD_GAP = 24;

    private final HomeView host;
    private final HomeData data;
    final Spring drawer = new Spring(0.46f, 0.92f, 0);
    final RectF weatherCard = new RectF();
    final RectF calendarCard = new RectF();
    final MonthCalendar calendar = new MonthCalendar();

    List<HomeApps.Item> items = new ArrayList<>();
    Spring[] focus = new Spring[0];
    RectF[] rects = new RectF[0];
    private String[] fittedLabels = new String[0];
    private float[] fittedBaseSizes = new float[0];
    boolean open, dirty;
    int index;

    private float k = 1, s = 1;
    private Paint rowTitle, drawerLabel, cardTitle, cardText, cardDim, bigTemp, hourPaint, hourTemp, dayLow;
    private final Paint focusRing = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint fitPaint = new TextPaint();
    private final RectF cell = new RectF(), tmp = new RectF();

    private HomeData.Weather textWeather;
    private int textPrefs = -1;
    private String textLanguage;
    private String weatherTitle, nowTemp, conditionText = "", highLow, sunriseText, sunsetText;
    private float conditionSize;
    private final String[] hourText = new String[6], hourTempText = new String[6];
    private final String[] dayText = new String[5], dayMaxText = new String[5], dayMinText = new String[5];
    private boolean textDays;
    private int cardsPrefs = -1;
    private final Snapshot weatherSnapshot = new Snapshot();
    private final Snapshot calendarSnapshot = new Snapshot();

    HomeDrawer(HomeView host, HomeData data) {
        this.host = host;
        this.data = data;
    }

    static List<HomeApps.Item> loadItems(Context c) {
        return HomeApps.drawerShortcuts(c);
    }

    void makePaints(float k, float s) {
        this.k = k;
        this.s = s;
        float ts = Ui.textScale();
        rowTitle = Ui.text(Ui.semibold, 29 * s * ts, 0xB3FFFFFF);
        drawerLabel = Ui.text(Ui.medium, 27 * s * ts, 0xEBFFFFFF);
        drawerLabel.setTextAlign(Paint.Align.LEFT);
        cardTitle = Ui.text(Ui.semibold, 29 * s * ts, 0xB3FFFFFF);
        cardText = Ui.text(Ui.medium, 32 * s * ts, 0xF2FFFFFF);
        cardDim = Ui.numbers(Ui.medium, 26 * s * ts, 0xADFFFFFF);
        bigTemp = Ui.numbers(Ui.displaySemibold, 100 * s, 0xFFFFFFFF);
        hourPaint = Ui.numbers(Ui.medium, 26 * s * ts, 0xADFFFFFF);
        hourPaint.setTextAlign(Paint.Align.CENTER);
        hourTemp = Ui.numbers(Ui.medium, 30 * s * ts, 0xF2FFFFFF);
        hourTemp.setTextAlign(Paint.Align.CENTER);
        dayLow = Ui.numbers(Ui.medium, 26 * s * ts, 0xADFFFFFF);
        dayLow.setTextAlign(Paint.Align.CENTER);
        focusRing.setStyle(Paint.Style.STROKE);
        focusRing.setStrokeWidth(6 * s);
        textPrefs = -1;
        calendar.makePaints(s);
    }

    void invalidateClockFormat() {
        textPrefs = -1;
    }

    void trim() {
        weatherSnapshot.trim();
        calendarSnapshot.trim();
    }

    boolean setItems(List<HomeApps.Item> list) {
        boolean same = list.size() == items.size();
        for (int i = 0; same && i < list.size(); i++) {
            same = list.get(i).key.equals(items.get(i).key) && list.get(i).connected == items.get(i).connected
                    && java.util.Objects.equals(list.get(i).label, items.get(i).label);
        }
        items = list;
        boolean resized = focus.length != list.size();
        if (resized) {
            focus = new Spring[list.size()];
            rects = new RectF[list.size()];
            for (int i = 0; i < focus.length; i++) {
                focus[i] = new Spring(0.28f, 0.85f, 0);
                rects[i] = new RectF();
            }
            index = Math.min(index, Math.max(0, list.size() - 1));
        }
        layout();
        if (!same) dirty = true;
        return resized;
    }

    void layout() {
        int n = items.size();
        float left = MARGIN * k, right = CONTENT_R * k;
        float cardsTop = CARDS_BOTTOM * k - CARDS_H * s;
        float top = cardsTop - 62 * s - PILL_H * s;
        float maxW = (right - left) * 0.65f;
        float minW = 280 * s;
        Context c = host.getContext();
        fittedLabels = new String[n];
        fittedBaseSizes = new float[n];
        for (int i = 0; i < n; i++) {
            HomeApps.Item it = items.get(i);
            float baseLabel = 27 * s * Ui.textScale();
            float iconW = Symbols.width(c, it.symbol, PILL_ICON * s);
            float contentW = iconW + PILL_GAP * s;
            float pillW = minW;
            if (drawerLabel != null) {
                drawerLabel.setTextSize(baseLabel);
                float maxText = Math.max(1, maxW - 2 * PILL_PAD_X * s - contentW);
                float wide = drawerLabel.measureText(it.label);
                float sz = wide > maxText ? Math.max(22 * s, baseLabel * maxText / wide) : baseLabel;
                fittedBaseSizes[i] = sz;
                drawerLabel.setTextSize(sz);
                fitPaint.set(drawerLabel);
                fittedLabels[i] = TextUtils.ellipsize(it.label, fitPaint, maxText, TextUtils.TruncateAt.END).toString();
                float measured = drawerLabel.measureText(fittedLabels[i]);
                pillW = Math.max(minW, Math.min(maxW, 2 * PILL_PAD_X * s + contentW + measured));
            }
            float cx = (left + right) / 2f;
            rects[i].set(cx - pillW / 2f, top, cx + pillW / 2f, top + PILL_H * s);
            HomeView.snap(rects[i]);
        }
        if (drawerLabel != null) drawerLabel.setTextSize(27 * s * Ui.textScale());
        layoutCards();
        for (HomeApps.Item it : items) {
            Symbols.warm(c, it.symbol, PILL_ICON * s);
            Symbols.warm(c, it.symbol, PILL_ICON * s * 1.07f);
        }
        Symbols.warmWeather(c, 52 * s);
        Symbols.warmWeather(c, 30 * s);
        Symbols.warm(c, "sunrise", 22 * s);
        Symbols.warm(c, "sunset", 22 * s);
        dirty = true;
    }

    private void layoutCards() {
        cardsPrefs = Prefs.version;
        float left = MARGIN * k, right = CONTENT_R * k, bottom = CARDS_BOTTOM * k, cardsTop = bottom - CARDS_H * s;
        float calW = MonthCalendar.CARD_W * s, gap = CARD_GAP * s;
        if (Prefs.weather() && Prefs.calendar()) {
            weatherCard.set(left, cardsTop, right - calW - gap, bottom);
            calendarCard.set(right - calW, cardsTop, right, bottom);
        } else if (Prefs.weather()) {
            weatherCard.set(left, cardsTop, right, bottom);
            calendarCard.setEmpty();
        } else if (Prefs.calendar()) {
            weatherCard.setEmpty();
            calendarCard.set(left, cardsTop, left + calW, bottom);
        } else {
            weatherCard.setEmpty();
            calendarCard.setEmpty();
        }
        HomeView.snap(weatherCard);
        HomeView.snap(calendarCard);
    }

    void open() {
        if (items.isEmpty()) return;
        open = true;
        drawer.target = 1;
        index = 0;
        for (int i = 0; i < focus.length; i++) focus[i].snap(i == index ? 1 : 0);
        if (Prefs.calendar()) calendar.refreshHolidays(host.getContext(), host::invalidateDrawer);
        dirty = true;
    }

    void close() {
        open = false;
        drawer.target = 0;
        for (Spring f : focus) f.snap(0);
    }

    private int drawerInk(float alpha) {
        return Ui.alpha(host.tone(HomeView.L_INK, 0xFFFFFFFF), alpha);
    }

    private void drawerGlass(Canvas c, RectF r, float radius, float lightTint, int shadowColor, float drop,
                             Scene scene, Shadows shadows, Paint shadow, float shadowBlur) {
        float dk = host.dark();
        if (dk < 0.999f) {
            tmp.set(r);
            tmp.offset(0, drop);
            shadow.setColor(Ui.alpha(shadowColor, 1 - dk));
            shadows.draw(c, tmp, radius, shadowBlur, shadow);
            scene.glass(c, r, radius, 0xFFFFFFFF, lightTint, 0, 0, 0.02f, 1, 1 - dk);
        }
        if (dk > 0.001f) scene.glass(c, r, radius, HomeView.SMOKE, 0.4f, 0, 0, 0.02f, 1, dk);
    }

    void draw(Canvas c, Scene scene, Shadows shadows, Paint shadow, Paint fill, float shadowBlur) {
        if (items.isEmpty() || rowTitle == null) return;
        boolean hc = Ui.highContrast();
        rowTitle.setColor(host.tone(hc ? HomeView.L_INK : HomeView.L_DIM, hc ? 0xE6FFFFFF : 0xB3FFFFFF));
        cardTitle.setColor(host.tone(hc ? HomeView.L_INK : HomeView.L_DIM, hc ? 0xE6FFFFFF : 0xB3FFFFFF));
        cardText.setColor(drawerInk(hc ? 1f : 0.95f));
        cardDim.setColor(host.tone(hc ? HomeView.L_INK : HomeView.L_DIM, hc ? 0xE6FFFFFF : 0xADFFFFFF));
        bigTemp.setColor(drawerInk(1));
        hourPaint.setColor(host.tone(hc ? HomeView.L_INK : HomeView.L_DIM, hc ? 0xE6FFFFFF : 0xADFFFFFF));
        hourTemp.setColor(drawerInk(hc ? 1f : 0.95f));
        dayLow.setColor(host.tone(hc ? HomeView.L_INK : HomeView.L_DIM, hc ? 0xE6FFFFFF : 0xADFFFFFF));
        int top = -1;
        for (int i = 0; i < items.size(); i++) {
            if (focus[i].value > 0.02f && (top < 0 || focus[i].value > focus[top].value)) top = i;
        }
        for (int i = 0; i < items.size(); i++) if (i != top) drawTile(c, i, scene, shadows, shadow, fill, shadowBlur);
        if (top >= 0) drawTile(c, top, scene, shadows, shadow, fill, shadowBlur);
        if (cardsPrefs != Prefs.version) layoutCards();
        if (Prefs.weather() || Prefs.calendar()) {
            float summaryBase = (CARDS_BOTTOM * k - CARDS_H * s) - 22 * s;
            c.drawText(Ui.tr("Daily summary"), MARGIN * k + 4 * s, summaryBase, rowTitle);
        }
        if (Prefs.weather()) {
            drawerGlass(c, weatherCard, 30 * s, 0.72f, 0x1A000000, 10 * s, scene, shadows, shadow, shadowBlur);
            if (Ui.LEGACY) weatherSnapshot.draw(c, weatherCard, drawerCardsKey(), cc -> drawWeather(cc, weatherCard, fill));
            else drawWeather(c, weatherCard, fill);
        }
        if (Prefs.calendar()) {
            drawerGlass(c, calendarCard, 30 * s, 0.72f, 0x1A000000, 10 * s, scene, shadows, shadow, shadowBlur);
            if (Ui.LEGACY) calendarSnapshot.draw(c, calendarCard, drawerCardsKey() + "|" + Place.region() + "|" + calendar.holidaysVersion(), cc -> calendar.draw(cc, calendarCard, cardTitle, cardDim, fill, host));
            else calendar.draw(c, calendarCard, cardTitle, cardDim, fill, host);
        }
    }

    private void drawTile(Canvas c, int i, Scene scene, Shadows shadows, Paint shadow, Paint fill, float shadowBlur) {
        HomeApps.Item it = items.get(i);
        float f = Ui.clamp(focus[i].value), sc = 1 + 0.07f * f;
        RectF base = rects[i];
        float cx = base.centerX(), cy = base.centerY();
        cell.set(cx - base.width() * sc / 2, cy - base.height() * sc / 2, cx + base.width() * sc / 2, cy + base.height() * sc / 2);
        float r = cell.height() / 2f;
        if (f > 0.01f) {
            tmp.set(cell);
            tmp.offset(0, 12 * s * f);
            shadow.setColor(Ui.alpha(0xFF000000, 0.45f * f));
            shadows.draw(c, tmp, r, shadowBlur, shadow);
        }
        if (f < 0.99f) drawerGlass(c, cell, r, 0.7f, 0x14000000, 6 * s, scene, shadows, shadow, shadowBlur);
        if (f > 0.01f) {
            fill.setShader(null);
            fill.setColor(Ui.alpha(HomeView.WHITE, f));
            c.drawRoundRect(cell, r, r, fill);
            if (Ui.highContrast()) {
                focusRing.setColor(Ui.alpha(host.tone(HomeView.L_INK, 0xFFFFFFFF), f));
                float g = 3 * s;
                tmp.set(cell.left - g, cell.top - g, cell.right + g, cell.bottom + g);
                c.drawRoundRect(tmp, r + g, r + g, focusRing);
            }
        }
        int ink = Ui.blend(host.tone(HomeView.L_INK, 0xF2FFFFFF), HomeView.INK, f);
        drawerLabel.setColor(ink);
        float baseSz = i < fittedBaseSizes.length && fittedBaseSizes[i] > 0 ? fittedBaseSizes[i] : 27 * s * Ui.textScale();
        drawerLabel.setTextSize(baseSz * sc);
        String label = i < fittedLabels.length && fittedLabels[i] != null ? fittedLabels[i] : it.label;
        float iconSz = PILL_ICON * s * sc;
        float iconW = Symbols.width(host.getContext(), it.symbol, iconSz);
        float gap = PILL_GAP * s * sc;
        float textW = drawerLabel.measureText(label);
        float startX = cx - (iconW + gap + textW) / 2f;
        Symbols.draw(host.getContext(), c, it.symbol, startX + iconW / 2f, cy, iconSz, ink);
        c.drawText(label, startX + iconW + gap, cy + Ui.halfCap(drawerLabel), drawerLabel);
        drawerLabel.setTextSize(27 * s * Ui.textScale());
    }

    private void drawWeather(Canvas c, RectF r, Paint fill) {
        refreshDrawerText();
        float x = r.left + 34 * s;
        c.drawText(weatherTitle, x, r.top + 54 * s, cardTitle);
        HomeData.Weather wx = textWeather;
        if (Double.isNaN(wx.temp)) {
            c.drawText(Ui.tr("No weather data right now."), x, r.top + 120 * s, cardDim);
            return;
        }
        Context ctx = host.getContext();
        String symbol = Symbols.weather(wx.code, wx.isDay);
        float sw = Symbols.width(ctx, symbol, 52 * s);
        Symbols.draw(ctx, c, symbol, x + sw / 2, r.top + 132 * s, 52 * s, drawerInk(0.95f));
        c.drawText(nowTemp, x + sw + 18 * s - Ui.leftBearing(bigTemp, nowTemp), r.top + 170 * s, bigTemp);
        float prevCardSize = cardText.getTextSize();
        if (conditionSize > 0) cardText.setTextSize(conditionSize);
        c.drawText(conditionText, x, r.top + 220 * s, cardText);
        cardText.setTextSize(prevCardSize);
        c.drawText(highLow, x, r.top + 258 * s, cardDim);
        float split = r.left + 392 * s;
        fill.setShader(null);
        fill.setColor(host.tone(0x1A000000, 0x24FFFFFF));
        c.drawRoundRect(split - s, r.top + 34 * s, split + s, r.bottom - 34 * s, s, s, fill);
        float hx = split + 30 * s;
        if (textDays) {
            float hw = (r.right - 30 * s - hx) / 5;
            for (int i = 0; i < wx.days.size() && i < 5; i++) {
                float hc = hx + hw * (i + 0.5f);
                c.drawText(dayText[i], hc, r.top + 96 * s, hourPaint);
                Symbols.draw(ctx, c, Symbols.weather(wx.dayCode.get(i), true), hc, r.top + 142 * s, 30 * s, drawerInk(0.9f));
                float maxW = hourTemp.measureText(dayMaxText[i]), minW = dayLow.measureText(dayMinText[i]), gap = 6 * s;
                float left = hc - (maxW + gap + minW) / 2;
                c.drawText(dayMaxText[i], left + maxW / 2, r.top + 196 * s, hourTemp);
                c.drawText(dayMinText[i], left + maxW + gap + minW / 2, r.top + 196 * s, dayLow);
            }
        } else {
            float hw = (r.right - 30 * s - hx) / 6;
            for (int i = 0; i < wx.hours.size() && i < 6; i++) {
                float hc = hx + hw * (i + 0.5f);
                c.drawText(hourText[i], hc, r.top + 96 * s, hourPaint);
                Symbols.draw(ctx, c, Symbols.weather(wx.hourCode.get(i), wx.hourDay.get(i)), hc, r.top + 142 * s, 30 * s, drawerInk(0.9f));
                c.drawText(hourTempText[i], hc, r.top + 196 * s, hourTemp);
            }
        }
        float sx = hx, base = r.top + 258 * s;
        if (wx.sunrise != 0) sx = sunItem(c, "sunrise", sunriseText, sx, base) + 36 * s;
        if (wx.sunset != 0) sunItem(c, "sunset", sunsetText, sx, base);
    }

    private void refreshDrawerText() {
        HomeData.Weather wx = data.weather;
        boolean settings = Prefs.version != textPrefs || !Ui.language.equals(textLanguage);
        textPrefs = Prefs.version;
        textLanguage = Ui.language;
        if (wx != textWeather || settings) {
            textWeather = wx;
            weatherTitle = Prefs.city().isEmpty() ? Ui.tr("Weather") : Prefs.city();
            nowTemp = HomeData.degrees(wx.temp);
            float maxLeftW = (392 - 34 - 18) * s;
            String rawCond = HomeData.condition(wx.code, wx.isDay);
            float baseCond = 32 * s * Ui.textScale();
            cardText.setTextSize(baseCond);
            float condW = cardText.measureText(rawCond);
            conditionSize = condW > maxLeftW ? Math.max(26 * s, baseCond * maxLeftW / condW) : baseCond;
            cardText.setTextSize(conditionSize);
            fitPaint.set(cardText);
            conditionText = TextUtils.ellipsize(rawCond, fitPaint, maxLeftW, TextUtils.TruncateAt.END).toString();
            cardText.setTextSize(baseCond);
            fitPaint.set(cardDim);
            highLow = TextUtils.ellipsize(HomeData.highLow(wx, "   "), fitPaint, maxLeftW, TextUtils.TruncateAt.END).toString();
            textDays = Prefs.forecast().equals("days") && !wx.days.isEmpty();
            for (int i = 0; textDays && i < wx.days.size() && i < 5; i++) {
                dayText[i] = HomeData.weekday(wx.days.get(i));
                dayMaxText[i] = HomeData.degrees(wx.dayMax.get(i));
                dayMinText[i] = HomeData.degrees(wx.dayMin.get(i));
            }
            for (int i = 0; !textDays && i < wx.hours.size() && i < 6; i++) {
                hourText[i] = HomeData.hour(wx.hours.get(i));
                hourTempText[i] = HomeData.degrees(wx.hourTemp.get(i));
            }
            sunriseText = Ui.trf("Sunrise {time}", "time", Ui.time(wx.sunrise));
            sunsetText = Ui.trf("Sunset {time}", "time", Ui.time(wx.sunset));
        }
    }

    private float sunItem(Canvas c, String symbol, String label, float x, float base) {
        float size = 22 * s, sw = Symbols.width(host.getContext(), symbol, size);
        Symbols.draw(host.getContext(), c, symbol, x + sw / 2, base - Ui.halfCap(cardDim), size, host.tone(HomeView.L_DIM, 0xB3FFFFFF));
        c.drawText(label, x + sw + 10 * s, base, cardDim);
        return x + sw + 10 * s + cardDim.measureText(label);
    }

    String weatherText() {
        StringBuilder s = new StringBuilder(Prefs.city().isEmpty() ? Ui.tr("Weather") : Prefs.city());
        HomeData.Weather wx = data.weather;
        if (Double.isNaN(wx.temp)) return s.append(". ").append(Ui.tr("No weather data right now.")).toString();
        s.append(". ").append(HomeData.degrees(wx.temp)).append(", ").append(HomeData.condition(wx.code, wx.isDay)).append(". ")
                .append(Ui.trf("High {max}, low {min}.", "max", HomeData.degrees(wx.max), "min", HomeData.degrees(wx.min)));
        if (Prefs.forecast().equals("days") && !wx.days.isEmpty()) {
            StringBuilder list = new StringBuilder();
            for (int i = 0; i < wx.days.size() && i < 5; i++) {
                String range = Ui.trf("High {max}, low {min}.", "max", HomeData.degrees(wx.dayMax.get(i)),
                        "min", HomeData.degrees(wx.dayMin.get(i))).replaceAll("[.。।]$", "");
                if (i > 0) list.append("; ");
                list.append(HomeData.weekdayName(wx.days.get(i))).append(": ").append(range);
            }
            s.append(' ').append(Ui.trf("Next days: {list}.", "list", list));
        } else if (!wx.hours.isEmpty()) {
            StringBuilder list = new StringBuilder();
            for (int i = 0; i < wx.hours.size() && i < 6; i++) {
                if (i > 0) list.append(", ");
                list.append(HomeData.hour(wx.hours.get(i))).append(' ').append(HomeData.degrees(wx.hourTemp.get(i)));
            }
            s.append(' ').append(Ui.trf("Next hours: {list}.", "list", list));
        }
        if (wx.sunrise != 0) s.append(' ').append(Ui.trf("talkback|Sunrise {time}", "time", Ui.time(wx.sunrise))).append('.');
        if (wx.sunset != 0) s.append(' ').append(Ui.trf("Sunset {time}", "time", Ui.time(wx.sunset))).append('.');
        return s.toString();
    }

    /** Quantizes `dark()` to 20 steps so `Snapshot` doesn't thrash on every frame of a 2s day/night transition. */
    private String drawerCardsKey() {
        return data.weatherAt + "|" + Prefs.version + "|" + Ui.language + "|"
                + Math.round(host.dark() * 20) + "|" + System.currentTimeMillis() / 60_000;
    }

    private static final class Snapshot {
        private Bitmap bitmap;
        private String key = "";

        void trim() {
            bitmap = null;
            key = "";
        }

        void draw(Canvas c, RectF r, String key, Consumer<Canvas> content) {
            int left = Math.round(r.left), top = Math.round(r.top);
            int w = Math.max(1, Math.round(r.right) - left), h = Math.max(1, Math.round(r.bottom) - top);
            if (bitmap == null || bitmap.getWidth() != w || bitmap.getHeight() != h) {
                bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                this.key = "";
            }
            if (!key.equals(this.key)) {
                bitmap.eraseColor(0);
                Canvas cc = new Canvas(bitmap);
                cc.translate(-left, -top);
                content.accept(cc);
                this.key = key;
            }
            c.drawBitmap(bitmap, left, top, null);
        }
    }
}
