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
 * The bottom drawer on the home screen: Shortcuts, HDMI Inputs, and the Weather forecast card.
 */
final class HomeDrawer {
    private static final float MARGIN = 80, CONTENT_R = 1840;
    private static final float ROW_TITLE = 518, ROW_TOP = 540, ROW_H = 126, CARDS_TOP = 708, CARDS_H = 300, CARD_GAP = 24;

    private final HomeView host;
    private final HomeData data;
    final Spring drawer = new Spring(0.46f, 0.92f, 0);
    final RectF weatherCard = new RectF();
    final RectF calendarCard = new RectF();
    final MonthCalendar calendar = new MonthCalendar();

    List<HomeApps.Item> items = new ArrayList<>();
    private int shortcuts;
    Spring[] focus = new Spring[0];
    RectF[] rects = new RectF[0];
    private String[] fittedLabels = new String[0];
    private float[] fittedBaseSizes = new float[0];
    boolean open, dirty;
    int index;

    private float k = 1;
    private Paint rowTitle, drawerLabel, cardTitle, cardText, cardDim, bigTemp, hourPaint, hourTemp, dayLow;
    private final TextPaint fitPaint = new TextPaint();
    private final RectF cell = new RectF(), tmp = new RectF();

    private HomeData.Weather textWeather;
    private int textPrefs = -1;
    private String textLanguage;
    private String weatherTitle, nowTemp, highLow, sunriseText, sunsetText;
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
        List<HomeApps.Item> list = HomeApps.drawerShortcuts(c);
        list.addAll(HomeApps.allInputs(c));
        return list;
    }

    void makePaints(float k) {
        this.k = k;
        rowTitle = Ui.text(Ui.semibold, 25 * k, 0xB3FFFFFF);
        drawerLabel = Ui.text(Ui.medium, 23 * k, 0xEBFFFFFF);
        drawerLabel.setTextAlign(Paint.Align.CENTER);
        cardTitle = Ui.text(Ui.semibold, 25 * k, 0xB3FFFFFF);
        cardText = Ui.text(Ui.medium, 29 * k, 0xF2FFFFFF);
        cardDim = Ui.numbers(Ui.medium, 23 * k, 0xADFFFFFF);
        bigTemp = Ui.numbers(Ui.light, 100 * k, 0xFFFFFFFF);
        hourPaint = Ui.numbers(Ui.medium, 22 * k, 0xADFFFFFF);
        hourPaint.setTextAlign(Paint.Align.CENTER);
        hourTemp = Ui.numbers(Ui.medium, 26 * k, 0xF2FFFFFF);
        hourTemp.setTextAlign(Paint.Align.CENTER);
        dayLow = Ui.numbers(Ui.medium, 22 * k, 0xADFFFFFF);
        dayLow.setTextAlign(Paint.Align.CENTER);
        calendar.makePaints(k);
    }

    void invalidateClockFormat() {
        textPrefs = -1;
    }

    void trim() {
        weatherSnapshot.trim();
        calendarSnapshot.trim();
    }

    boolean setItems(List<HomeApps.Item> list) {
        int sc = 0;
        while (sc < list.size() && list.get(sc).kind != HomeApps.INPUT && list.get(sc).kind != HomeApps.LIVE_TV) sc++;
        boolean same = list.size() == items.size();
        for (int i = 0; same && i < list.size(); i++) {
            same = list.get(i).key.equals(items.get(i).key) && list.get(i).connected == items.get(i).connected
                    && java.util.Objects.equals(list.get(i).label, items.get(i).label);
        }
        items = list;
        shortcuts = sc;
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
        float gap = 18 * k, groupGap = 56 * k;
        int groups = shortcuts > 0 && shortcuts < n ? 2 : 1;
        float tw = Math.min(230 * k, (right - left - Math.max(0, n - groups) * gap - (groups - 1) * groupGap) / Math.max(1, n));
        float x = left, top = ROW_TOP * k;
        fittedLabels = new String[n];
        fittedBaseSizes = new float[n];
        for (int i = 0; i < n; i++) {
            if (i == shortcuts && i > 0) x += groupGap - gap;
            rects[i].set(x, top, x + tw, top + ROW_H * k);
            HomeView.snap(rects[i]);
            x += tw + gap;
            if (drawerLabel != null) {
                HomeApps.Item it = items.get(i);
                drawerLabel.setTextSize(23 * k);
                float room = Math.max(1, rects[i].width() - 16 * k);
                float wide = drawerLabel.measureText(it.label);
                float sz = wide > room ? Math.max(18 * k, 23 * k * room / wide) : 23 * k;
                fittedBaseSizes[i] = sz;
                drawerLabel.setTextSize(sz);
                fitPaint.set(drawerLabel);
                fittedLabels[i] = TextUtils.ellipsize(it.label, fitPaint, room, TextUtils.TruncateAt.END).toString();
            }
        }
        if (drawerLabel != null) drawerLabel.setTextSize(23 * k);
        layoutCards();
        Context c = host.getContext();
        for (HomeApps.Item it : items) {
            Symbols.warm(c, it.symbol, 34 * k);
            Symbols.warm(c, it.symbol, 34 * k * 1.07f);
        }
        Symbols.warmWeather(c, 52 * k);
        Symbols.warmWeather(c, 30 * k);
        Symbols.warm(c, "sunrise", 22 * k);
        Symbols.warm(c, "sunset", 22 * k);
        dirty = true;
    }

    private void layoutCards() {
        cardsPrefs = Prefs.version;
        float left = MARGIN * k, right = CONTENT_R * k, cardsTop = CARDS_TOP * k, bottom = cardsTop + CARDS_H * k;
        float calW = MonthCalendar.CARD_W * k, gap = CARD_GAP * k;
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
        if (Prefs.calendar()) calendar.refreshHolidays(host.getContext(), host::invalidate);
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
        rowTitle.setColor(host.tone(HomeView.L_DIM, 0xB3FFFFFF));
        cardTitle.setColor(host.tone(HomeView.L_DIM, 0xB3FFFFFF));
        cardText.setColor(drawerInk(0.95f));
        cardDim.setColor(host.tone(HomeView.L_DIM, 0xADFFFFFF));
        bigTemp.setColor(drawerInk(1));
        hourPaint.setColor(host.tone(HomeView.L_DIM, 0xADFFFFFF));
        hourTemp.setColor(drawerInk(0.95f));
        dayLow.setColor(host.tone(HomeView.L_DIM, 0xADFFFFFF));
        float titleBase = ROW_TITLE * k;
        if (shortcuts > 0) c.drawText(Ui.tr("Shortcuts"), rects[0].left + 4 * k, titleBase, rowTitle);
        if (shortcuts < items.size()) c.drawText(Ui.tr("Inputs"), rects[shortcuts].left + 4 * k, titleBase, rowTitle);
        int top = -1;
        for (int i = 0; i < items.size(); i++) {
            if (focus[i].value > 0.02f && (top < 0 || focus[i].value > focus[top].value)) top = i;
        }
        for (int i = 0; i < items.size(); i++) if (i != top) drawTile(c, i, scene, shadows, shadow, fill, shadowBlur);
        if (top >= 0) drawTile(c, top, scene, shadows, shadow, fill, shadowBlur);
        if (cardsPrefs != Prefs.version) layoutCards();
        if (Prefs.weather()) {
            drawerGlass(c, weatherCard, 30 * k, 0.72f, 0x1A000000, 10 * k, scene, shadows, shadow, shadowBlur);
            if (Ui.LEGACY) weatherSnapshot.draw(c, weatherCard, drawerCardsKey(), cc -> drawWeather(cc, weatherCard, fill));
            else drawWeather(c, weatherCard, fill);
        }
        if (Prefs.calendar()) {
            drawerGlass(c, calendarCard, 30 * k, 0.72f, 0x1A000000, 10 * k, scene, shadows, shadow, shadowBlur);
            if (Ui.LEGACY) calendarSnapshot.draw(c, calendarCard, drawerCardsKey() + "|" + Place.region(), cc -> calendar.draw(cc, calendarCard, cardTitle, cardDim, fill, host));
            else calendar.draw(c, calendarCard, cardTitle, cardDim, fill, host);
        }
    }

    private void drawTile(Canvas c, int i, Scene scene, Shadows shadows, Paint shadow, Paint fill, float shadowBlur) {
        HomeApps.Item it = items.get(i);
        float f = Ui.clamp(focus[i].value), s = 1 + 0.07f * f;
        RectF base = rects[i];
        float cx = base.centerX(), cy = base.centerY();
        cell.set(cx - base.width() * s / 2, cy - base.height() * s / 2, cx + base.width() * s / 2, cy + base.height() * s / 2);
        float r = 22 * k * s;
        if (f > 0.01f) {
            tmp.set(cell);
            tmp.offset(0, 12 * k * f);
            shadow.setColor(Ui.alpha(0xFF000000, 0.45f * f));
            shadows.draw(c, tmp, r, shadowBlur, shadow);
        }
        if (f < 0.99f) drawerGlass(c, cell, r, 0.7f, 0x14000000, 6 * k, scene, shadows, shadow, shadowBlur);
        if (f > 0.01f) {
            fill.setShader(null);
            fill.setColor(Ui.alpha(HomeView.WHITE, f));
            c.drawRoundRect(cell, r, r, fill);
        }
        boolean off = it.kind == HomeApps.INPUT && !it.connected;
        int ink = Ui.blend(host.tone(off ? 0xFF8E8E93 : HomeView.L_INK, off ? 0x6BFFFFFF : 0xF2FFFFFF), HomeView.INK, f);
        Symbols.draw(host.getContext(), c, it.symbol, cx, cell.top + cell.height() * 0.4f, 34 * k * s, ink);
        drawerLabel.setColor(ink);
        float baseSz = i < fittedBaseSizes.length && fittedBaseSizes[i] > 0 ? fittedBaseSizes[i] : 23 * k;
        drawerLabel.setTextSize(baseSz * s);
        String label = i < fittedLabels.length && fittedLabels[i] != null ? fittedLabels[i] : it.label;
        c.drawText(label, cx, cell.top + cell.height() * 0.8f, drawerLabel);
        drawerLabel.setTextSize(23 * k);
    }

    private void drawWeather(Canvas c, RectF r, Paint fill) {
        refreshDrawerText();
        float x = r.left + 34 * k;
        c.drawText(weatherTitle, x, r.top + 54 * k, cardTitle);
        HomeData.Weather wx = textWeather;
        if (Double.isNaN(wx.temp)) {
            c.drawText(Ui.tr("No weather data right now."), x, r.top + 120 * k, cardDim);
            return;
        }
        Context ctx = host.getContext();
        String symbol = Symbols.weather(wx.code, wx.isDay);
        float sw = Symbols.width(ctx, symbol, 52 * k);
        Symbols.draw(ctx, c, symbol, x + sw / 2, r.top + 132 * k, 52 * k, drawerInk(0.95f));
        c.drawText(nowTemp, x + sw + 18 * k - Ui.leftBearing(bigTemp, nowTemp), r.top + 170 * k, bigTemp);
        c.drawText(HomeData.condition(wx.code, wx.isDay), x, r.top + 220 * k, cardText);
        c.drawText(highLow, x, r.top + 258 * k, cardDim);
        float split = r.left + 392 * k;
        fill.setShader(null);
        fill.setColor(host.tone(0x1A000000, 0x24FFFFFF));
        c.drawRoundRect(split - k, r.top + 34 * k, split + k, r.bottom - 34 * k, k, k, fill);
        float hx = split + 30 * k;
        if (textDays) {
            float hw = (r.right - 30 * k - hx) / 5;
            for (int i = 0; i < wx.days.size() && i < 5; i++) {
                float hc = hx + hw * (i + 0.5f);
                c.drawText(dayText[i], hc, r.top + 96 * k, hourPaint);
                Symbols.draw(ctx, c, Symbols.weather(wx.dayCode.get(i), true), hc, r.top + 142 * k, 30 * k, drawerInk(0.9f));
                float maxW = hourTemp.measureText(dayMaxText[i]), minW = dayLow.measureText(dayMinText[i]), gap = 6 * k;
                float left = hc - (maxW + gap + minW) / 2;
                c.drawText(dayMaxText[i], left + maxW / 2, r.top + 196 * k, hourTemp);
                c.drawText(dayMinText[i], left + maxW + gap + minW / 2, r.top + 196 * k, dayLow);
            }
        } else {
            float hw = (r.right - 30 * k - hx) / 6;
            for (int i = 0; i < wx.hours.size() && i < 6; i++) {
                float hc = hx + hw * (i + 0.5f);
                c.drawText(hourText[i], hc, r.top + 96 * k, hourPaint);
                Symbols.draw(ctx, c, Symbols.weather(wx.hourCode.get(i), wx.hourDay.get(i)), hc, r.top + 142 * k, 30 * k, drawerInk(0.9f));
                c.drawText(hourTempText[i], hc, r.top + 196 * k, hourTemp);
            }
        }
        float sx = hx, base = r.top + 258 * k;
        if (wx.sunrise != 0) sx = sunItem(c, "sunrise", sunriseText, sx, base) + 36 * k;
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
            highLow = HomeData.highLow(wx, "   ");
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
        float size = 22 * k, sw = Symbols.width(host.getContext(), symbol, size);
        Symbols.draw(host.getContext(), c, symbol, x + sw / 2, base - Ui.halfCap(cardDim), size, host.tone(HomeView.L_DIM, 0xB3FFFFFF));
        c.drawText(label, x + sw + 10 * k, base, cardDim);
        return x + sw + 10 * k + cardDim.measureText(label);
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
