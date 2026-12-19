package io.kafetv;

import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.View;

import java.util.List;

/**
 * Right-docked Quick Settings (Control Center) overlay on the home screen.
 * 2x4 tile grid plus a wide footer button to open full Kafe TV Settings.
 */
final class QuickSettingsPanel {
    private static final float W = 680, MARGIN = 48, PAD = 36, R = 36;
    private static final float HEADER_H = 88, FOOTER_H = 44;
    private static final float TILE_GAP = 16, TILE_R = 24, BTN_H = 82, BTN_GAP = 22;
    private static final long HOLD_MS = 550;

    static final int T_THEME = 0, T_SLEEP = 1, T_AIRPLAY = 2, T_SCREENSAVER = 3,
            T_NETWORK = 4, T_BLUETOOTH = 5, T_CLOSE_APPS = 6, T_TV_SETTINGS = 7,
            T_KAFE_SETTINGS = 8;
    private static final int TILE_COUNT = 8, TOTAL = 9;
    private static final float TILE_ICON_PT = 25;
    private static final int[] SLEEP_PRESETS = {0, 15, 30, 60, 120};

    private static final int NET_OFFLINE = 0, NET_WIFI = 1, NET_ETHERNET = 2;

    private final HomeView host;
    private final View layer;
    private final Handler handler = new Handler(Looper.getMainLooper());
    final Spring openAnim = new Spring(0.26f, 0.86f, 0);

    boolean open;
    int index;
    private int lastCol;
    private int w, h;
    private float k = 1, m = MARGIN;

    private final RectF panel = new RectF(), tmp = new RectF();
    private final RectF[] rects = new RectF[TOTAL];
    private final Path iconPath = new Path();
    private final Paint iconStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint iconFill = new Paint(Paint.ANTI_ALIAS_FLAG);

    private TextPaint titlePaint, clockPaint, labelPaint, subPaint, btnPaint, hintPaint;
    private boolean okDown, okHeld, backDown, menuDown;

    // Cached live state (refreshed on open, on toggle, and on minute change)
    private String themeMode = "auto";
    private int sleepLeft;
    private String sleepMissing;
    private boolean airplayOn;
    private int netState = NET_OFFLINE;
    private String netStatus = "";
    private String cachedClock = "";
    private String cachedHint = "";
    private final String[] cachedTitles = new String[TILE_COUNT];
    private final String[] cachedSubs = new String[TILE_COUNT];
    private boolean closingBusy;

    private final Runnable holdStart = () -> {
        if (open && okDown && index == T_SLEEP) {
            okHeld = true;
            holdSleep();
        }
    };

    QuickSettingsPanel(HomeView host, View layer) {
        this.host = host;
        this.layer = layer;
        for (int i = 0; i < TOTAL; i++) rects[i] = new RectF();
        iconStroke.setStyle(Paint.Style.STROKE);
        iconStroke.setStrokeCap(Paint.Cap.ROUND);
        iconStroke.setStrokeJoin(Paint.Join.ROUND);
        iconFill.setStyle(Paint.Style.FILL);
    }

    void makePaints(int w, int h, float screenK, float s) {
        this.w = w;
        this.h = h;
        this.k = s;
        this.m = MARGIN * screenK;
        titlePaint = new TextPaint(Ui.text(Ui.displaySemibold, 34 * k, HomeView.L_INK));
        clockPaint = new TextPaint(Ui.text(Ui.medium, 26 * k, HomeView.L_DIM));
        clockPaint.setTextAlign(Paint.Align.RIGHT);
        labelPaint = new TextPaint(Ui.text(Ui.semibold, 24 * k, HomeView.L_INK));
        subPaint = new TextPaint(Ui.text(Ui.regular, 20 * k, HomeView.L_DIM));
        btnPaint = new TextPaint(Ui.text(Ui.semibold, 25 * k, HomeView.L_INK));
        hintPaint = new TextPaint(Ui.text(Ui.medium, 20 * k, HomeView.L_DIM));
        layout();
    }

    private void layout() {
        if (titlePaint == null || w == 0 || h == 0) return;
        float pw = W * k;
        panel.set(w - pw - m, m, w - m, h - m);
        float innerLeft = panel.left + PAD * k;
        float innerRight = panel.right - PAD * k;
        float innerW = innerRight - innerLeft;
        float gridTop = panel.top + (PAD + HEADER_H) * k;
        float footerTop = panel.bottom - (PAD + FOOTER_H) * k;
        float btnTop = footerTop - BTN_H * k;
        float gridBottom = btnTop - BTN_GAP * k;
        float gap = TILE_GAP * k;
        float tileW = (innerW - gap) / 2f;
        float tileH = Math.max(0, (gridBottom - gridTop - gap * 3f) / 4f);
        for (int i = 0; i < TILE_COUNT; i++) {
            int row = i / 2, col = i % 2;
            float left = innerLeft + col * (tileW + gap);
            float top = gridTop + row * (tileH + gap);
            rects[i].set(left, top, left + tileW, top + tileH);
        }
        rects[T_KAFE_SETTINGS].set(innerLeft, btnTop, innerRight, btnTop + BTN_H * k);
        rebuildText();
    }

    boolean step(float dt, boolean nightMoving) {
        boolean moving = openAnim.step(dt);
        if (moving || (nightMoving && open)) layer.invalidate();
        else if (!open && layer.getVisibility() == View.VISIBLE) layer.setVisibility(View.INVISIBLE);
        return moving;
    }

    void open() {
        if (open || titlePaint == null) return;
        Context c = host.getContext();
        float iconPt = TILE_ICON_PT * k;
        Symbols.warm(c, "sunny", iconPt);
        Symbols.warm(c, "clear_night", iconPt);
        Symbols.warm(c, "partly_cloudy_day", iconPt);
        Symbols.warm(c, "bedtime", iconPt);
        Symbols.warm(c, "cast", iconPt);
        Symbols.warm(c, "play", iconPt);
        Symbols.warm(c, "sparkles", iconPt);
        Symbols.warm(c, "tv_settings", iconPt);
        Symbols.warm(c, "settings", 26 * k);
        Symbols.warm(c, "chevron_right", 22 * k);
        open = true;
        index = 0;
        lastCol = 0;
        refreshState();
        okDown = okHeld = backDown = menuDown = false;
        openAnim.target = 1;
        layer.setVisibility(View.VISIBLE);
        layer.invalidate();
        host.wake();
        host.click.open();
        host.spoken.focusMoved();
    }

    void close(boolean snap) {
        handler.removeCallbacks(holdStart);
        if (!open && !snap) return;
        boolean was = open;
        open = false;
        okDown = okHeld = backDown = menuDown = false;
        openAnim.target = 0;
        if (snap) {
            openAnim.snap(0);
            layer.setVisibility(View.INVISIBLE);
        }
        layer.invalidate();
        host.wake();
        if (was) host.spoken.focusMoved();
    }

    void setClosingApps(boolean busy) {
        if (closingBusy == busy) return;
        closingBusy = busy;
        rebuildText();
        if (open) layer.invalidate();
    }

    void onMinuteTick() {
        if (!open) return;
        refreshState();
        layer.invalidate();
    }

    private void refreshState() {
        Context c = host.getContext();
        themeMode = Prefs.theme();
        sleepMissing = Capabilities.missing(c, Capabilities.NEED_ADB);
        sleepLeft = sleepMissing == null ? SleepTimer.minutesLeft(c) : 0;
        airplayOn = !Config.LITE && Prefs.airplayEnabled();
        cachedClock = Ui.clock(System.currentTimeMillis());
        readNetwork(c);
        rebuildText();
    }

    private void rebuildText() {
        if (labelPaint == null || subPaint == null || hintPaint == null || panel.isEmpty()) return;
        float padX = 22 * k, badgeR = 23 * k;
        for (int i = 0; i < TILE_COUNT; i++) {
            float tx = rects[i].left + padX + badgeR * 2 + 16 * k;
            float maxTextW = Math.max(10 * k, rects[i].right - padX - tx);
            cachedTitles[i] = TextUtils.ellipsize(tileTitle(i), labelPaint, maxTextW, TextUtils.TruncateAt.END).toString();
            cachedSubs[i] = TextUtils.ellipsize(tileSub(i), subPaint, maxTextW, TextUtils.TruncateAt.END).toString();
        }
        String hint = (index == T_SLEEP && sleepMissing == null)
                ? (sleepLeft > 0 ? Ui.tr("OK to cycle · Hold OK to turn off · Back to close")
                        : Ui.tr("OK to cycle · Hold OK for more · Back to close"))
                : Ui.tr("← or Back to close");
        float maxHintW = Math.max(10 * k, panel.width() - 2 * PAD * k);
        cachedHint = TextUtils.ellipsize(hint, hintPaint, maxHintW, TextUtils.TruncateAt.END).toString();
    }

    private void readNetwork(Context c) {
        int state = NET_OFFLINE;
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null) {
                Network net = cm.getActiveNetwork();
                NetworkCapabilities caps = net == null ? null : cm.getNetworkCapabilities(net);
                state = transportOf(caps);
                if (state == NET_OFFLINE && caps != null
                        && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                    for (Network n : cm.getAllNetworks()) {
                        int t = transportOf(cm.getNetworkCapabilities(n));
                        if (t == NET_ETHERNET) {
                            state = NET_ETHERNET;
                            break;
                        }
                        if (t == NET_WIFI) state = NET_WIFI;
                    }
                }
            }
        } catch (RuntimeException ignored) {
        }
        netState = state;
        netStatus = state == NET_ETHERNET ? Ui.tr("Ethernet")
                : state == NET_WIFI ? Ui.tr("Wi-Fi")
                : Ui.tr("Offline");
    }

    private static int transportOf(NetworkCapabilities caps) {
        if (caps == null) return NET_OFFLINE;
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return NET_ETHERNET;
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return NET_WIFI;
        return NET_OFFLINE;
    }

    private void move(int dx, int dy) {
        int next = index;
        if (dx < 0) {
            if (index == T_KAFE_SETTINGS || index % 2 == 0) {
                close(false);
                host.click.move();
                return;
            }
            next = index - 1;
            lastCol = 0;
        } else if (dx > 0) {
            if (index < TILE_COUNT && index % 2 == 0) {
                next = index + 1;
                lastCol = 1;
            }
        } else if (dy < 0) {
            if (index == T_KAFE_SETTINGS) {
                next = 6 + lastCol;
            } else if (index >= 2) {
                next = index - 2;
            }
        } else if (dy > 0) {
            if (index >= 6 && index < TILE_COUNT) {
                lastCol = index % 2;
                next = T_KAFE_SETTINGS;
            } else if (index < 6) {
                next = index + 2;
            }
        }
        if (next == index) return;
        index = next;
        rebuildText();
        layer.invalidate();
        host.wake();
        host.click.move();
        host.spoken.focusMoved();
    }

    void holdSleep() {
        Context c = host.getContext();
        if (sleepMissing != null) {
            host.showToast(sleepMissing);
            return;
        }
        if (sleepLeft > 0) {
            SleepTimer.set(c, 0);
            refreshState();
            host.onSleepChanged();
            layer.invalidate();
            host.click.move();
            host.showToast(Ui.tr("Sleep timer turned off."));
            host.spoken.focusMoved();
        } else {
            openKafeSettings();
        }
    }

    void pick() {
        Context c = host.getContext();
        switch (index) {
            case T_THEME: {
                String next = "auto".equals(themeMode) ? "light"
                        : "light".equals(themeMode) ? "dark" : "auto";
                Prefs.setTheme(next);
                themeMode = next;
                rebuildText();
                host.onThemeChanged();
                layer.invalidate();
                host.click.move();
                host.spoken.focusMoved();
                break;
            }
            case T_SLEEP: {
                if (sleepMissing != null) {
                    host.showToast(sleepMissing);
                    return;
                }
                int next = 0;
                for (int i = 0; i < SLEEP_PRESETS.length; i++) {
                    if (sleepLeft == 0 && SLEEP_PRESETS[i] > 0) {
                        next = SLEEP_PRESETS[i];
                        break;
                    }
                    if (sleepLeft > 0 && SLEEP_PRESETS[i] > sleepLeft) {
                        next = SLEEP_PRESETS[i];
                        break;
                    }
                }
                SleepTimer.set(c, next);
                refreshState();
                host.onSleepChanged();
                layer.invalidate();
                host.click.move();
                host.showToast(next == 0 ? Ui.tr("Sleep timer turned off.")
                        : Ui.trf("Off in {time}", "time", SleepTimer.duration(next)));
                host.spoken.focusMoved();
                break;
            }
            case T_AIRPLAY: {
                if (Config.LITE) {
                    host.showToast(Ui.tr("Unavailable"));
                    return;
                }
                boolean next = !airplayOn;
                Prefs.setAirplayEnabled(next);
                airplayOn = next;
                rebuildText();
                if (next) AirPlayServer.startIfEnabled(c);
                else AirPlayServer.stopServer();
                layer.invalidate();
                host.click.move();
                host.spoken.focusMoved();
                break;
            }
            case T_SCREENSAVER: {
                close(true);
                host.click.open();
                try {
                    c.startActivity(new Intent(c, SettingsActivity.class)
                            .putExtra("screensaver", true));
                } catch (RuntimeException e) {
                    host.showToast(Ui.trf("Couldn't open {app}.", "app", Ui.tr("Screensaver")));
                }
                break;
            }
            case T_NETWORK: {
                close(true);
                host.click.open();
                openSystemSettings(Settings.ACTION_WIFI_SETTINGS, Ui.tr("Network"));
                break;
            }
            case T_BLUETOOTH: {
                close(true);
                host.click.open();
                openSystemSettings(Settings.ACTION_BLUETOOTH_SETTINGS, Ui.tr("Bluetooth"));
                break;
            }
            case T_CLOSE_APPS: {
                if (closingBusy) return;
                host.click.open();
                host.closeOpenApps(false);
                break;
            }
            case T_TV_SETTINGS: {
                close(true);
                host.click.open();
                host.openItemFromPanel(HomeApps.tvSettings(), rects[T_TV_SETTINGS]);
                break;
            }
            case T_KAFE_SETTINGS: {
                openKafeSettings();
                break;
            }
        }
    }

    private void openKafeSettings() {
        close(true);
        host.click.open();
        try {
            host.getContext().startActivity(new Intent(host.getContext(), SettingsActivity.class));
        } catch (RuntimeException e) {
            host.showToast(Ui.trf("Couldn't open {app}.", "app", Ui.tr("Kafe TV Settings")));
        }
    }

    private void openSystemSettings(String action, String label) {
        Context c = host.getContext();
        Intent primary = new Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            if (primary.resolveActivity(c.getPackageManager()) != null) {
                c.startActivity(primary);
                return;
            }
        } catch (RuntimeException ignored) {
        }
        try {
            c.startActivity(new Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (RuntimeException e) {
            host.showToast(Ui.trf("Couldn't open {app}.", "app", label));
        }
    }

    boolean onKey(KeyEvent e) {
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        int code = e.getKeyCode();
        if (down && code != KeyEvent.KEYCODE_DPAD_CENTER && code != KeyEvent.KEYCODE_ENTER
                && code != KeyEvent.KEYCODE_NUMPAD_ENTER) {
            handler.removeCallbacks(holdStart);
            okDown = okHeld = false;
        }
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (down) move(-1, 0);
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (down) move(1, 0);
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (down) move(0, -1);
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (down) move(0, 1);
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (down) {
                    if (e.getRepeatCount() == 0) {
                        okDown = true;
                        okHeld = false;
                        handler.removeCallbacks(holdStart);
                        if (index == T_SLEEP) handler.postDelayed(holdStart, HOLD_MS);
                    }
                } else {
                    handler.removeCallbacks(holdStart);
                    if (okDown && !okHeld && !e.isCanceled() && host.spoken.keyClick()) pick();
                    okDown = okHeld = false;
                }
                return true;
            case KeyEvent.KEYCODE_BACK:
                if (down) {
                    if (e.getRepeatCount() == 0) backDown = true;
                } else {
                    if (backDown && !e.isCanceled()) {
                        close(false);
                        host.click.move();
                    }
                    backDown = false;
                }
                return true;
            case KeyEvent.KEYCODE_MENU:
                if (down) {
                    if (e.getRepeatCount() == 0) menuDown = true;
                } else {
                    if (menuDown && !e.isCanceled()) {
                        close(false);
                        host.click.move();
                    }
                    menuDown = false;
                }
                return true;
            default:
                return false;
        }
    }

    private String themeLabel() {
        return "light".equals(themeMode) ? Ui.tr("Light")
                : "dark".equals(themeMode) ? Ui.tr("Dark")
                : Ui.tr("theme|Automatic");
    }

    private String tileTitle(int i) {
        switch (i) {
            case T_THEME: return Ui.tr("Theme");
            case T_SLEEP: return Ui.tr("Sleep Timer");
            case T_AIRPLAY: return "AirPlay";
            case T_SCREENSAVER: return Ui.tr("Screensaver");
            case T_NETWORK: return Ui.tr("Network");
            case T_BLUETOOTH: return "Bluetooth";
            case T_CLOSE_APPS: return Ui.tr("Close Apps");
            case T_TV_SETTINGS: return Ui.tr("TV Settings");
            default: return Ui.tr("Kafe TV Settings");
        }
    }

    private String tileSub(int i) {
        switch (i) {
            case T_THEME: return themeLabel();
            case T_SLEEP:
                return sleepMissing != null ? Ui.tr("Unavailable")
                        : sleepLeft == 0 ? Ui.tr("Off")
                        : Ui.trf("{time} left", "time", SleepTimer.duration(sleepLeft));
            case T_AIRPLAY:
                return Config.LITE ? Ui.tr("Unavailable")
                        : airplayOn ? Ui.tr("On") : Ui.tr("Off");
            case T_SCREENSAVER: return Ui.tr("Start now");
            case T_NETWORK: return netStatus;
            case T_BLUETOOTH: return Ui.tr("Accessories");
            case T_CLOSE_APPS: return closingBusy ? Ui.tr("Closing…") : Ui.tr("Free memory");
            case T_TV_SETTINGS: return Ui.tr("System");
            default: return "";
        }
    }

    private boolean tileActive(int i) {
        switch (i) {
            case T_SLEEP: return sleepMissing == null && sleepLeft > 0;
            case T_AIRPLAY: return !Config.LITE && airplayOn;
            case T_NETWORK: return netState != NET_OFFLINE;
            default: return false;
        }
    }

    private boolean tileDimmed(int i) {
        return (i == T_SLEEP && sleepMissing != null) || (i == T_AIRPLAY && Config.LITE);
    }

    void a11yItems(int group, List<Integer> out) {
        for (int i = 0; i < TOTAL; i++) out.add(HomeView.a11yId(group, i));
    }

    String a11yText(int i) {
        if (!open || i < 0 || i >= TOTAL) return "";
        if (i == T_KAFE_SETTINGS) return Ui.tr("Kafe TV Settings");
        return tileTitle(i) + ", " + tileSub(i);
    }

    boolean a11yBounds(int i, RectF out) {
        if (!open || i < 0 || i >= TOTAL) return false;
        out.set(rects[i]);
        return true;
    }

    int a11yFocused(int group) {
        return HomeView.a11yId(group, index);
    }

    void a11yFocus(int i) {
        if (i >= 0 && i < TOTAL && i != index) {
            index = i;
            if (i < TILE_COUNT) lastCol = i % 2;
            rebuildText();
            layer.invalidate();
            host.click.move();
        }
    }

    void draw(Canvas c, RectF screen, Paint fill, Paint border, Paint shadowDeep, Shadows shadows, float deepBlur) {
        float v = openAnim.value, a = Ui.clamp(v);
        if (a <= 0.004f || titlePaint == null) return;
        fill.setShader(null);
        fill.setColor(Ui.alpha(host.tone(0x38000000, 0x80000000), a));
        c.drawRect(screen, fill);

        float r = R * k, slide = (1 - v) * 64 * k;
        c.save();
        c.translate(slide, 0);

        tmp.set(panel);
        tmp.offset(0, 18 * k);
        shadowDeep.setColor(Ui.alpha(0xFF000000, host.tone(0.22f, 0.5f) * a));
        shadows.draw(c, tmp, r, deepBlur, shadowDeep);

        int bgColor = host.tone(0xF5F5F5F7, 0xF51C1C1E);
        int bgStroke = host.tone(0x22000000, 0x26FFFFFF);
        int surface = host.tone(0xFFE5E5EA, 0xFF2C2C2E);
        int activeSurface = host.tone(0xFF007AFF, 0xFF0A84FF);
        int focusSurface = host.tone(0xFFFFFFFF, 0xFFF5F5F7);
        int focusStroke = host.tone(0x29000000, 0x00000000);
        int ink = host.tone(0xFF1D1D1F, 0xFFF5F5F7);
        int dim = host.tone(0xFF6E6E73, 0xFF98989D);
        int focusInk = 0xFF1D1D1F;
        int focusDim = host.tone(0xFF6E6E73, 0xFF55555C);

        fill.setColor(Ui.alpha(bgColor, a));
        c.drawRoundRect(panel, r, r, fill);
        border.setColor(Ui.alpha(bgStroke, a));
        c.drawRoundRect(panel, r, r, border);

        // Header: sliders icon + title left, clock right
        float hx = panel.left + PAD * k, hcy = panel.top + (PAD + 22) * k;
        drawTuneIcon(c, hx + 14 * k, hcy, 13 * k, Ui.alpha(ink, a));
        titlePaint.setColor(Ui.alpha(ink, a));
        c.drawText(Ui.tr("Quick Settings"), hx + 42 * k, hcy + Ui.halfCap(titlePaint), titlePaint);
        if (!cachedClock.isEmpty()) {
            clockPaint.setColor(Ui.alpha(dim, a));
            c.drawText(cachedClock, panel.right - PAD * k, hcy + Ui.halfCap(clockPaint), clockPaint);
        }

        // Divider
        float divY = panel.top + (PAD + HEADER_H - 18) * k;
        fill.setColor(Ui.alpha(bgStroke, a));
        c.drawRect(hx, divY, panel.right - PAD * k, divY + Math.max(1, k), fill);

        Context ctx = host.getContext();
        float tr = TILE_R * k;
        for (int i = 0; i < TILE_COUNT; i++) {
            RectF tile = rects[i];
            boolean focused = index == i;
            boolean active = tileActive(i);
            boolean dimmed = tileDimmed(i);
            float tileAlpha = dimmed && !focused ? a * 0.55f : a;

            c.save();
            if (focused) c.scale(1.028f, 1.028f, tile.centerX(), tile.centerY());
            int cardBg = focused ? focusSurface : active ? activeSurface : surface;
            fill.setColor(Ui.alpha(cardBg, tileAlpha));
            c.drawRoundRect(tile, tr, tr, fill);
            if (focused && (focusStroke >>> 24) != 0) {
                border.setColor(Ui.alpha(focusStroke, a));
                c.drawRoundRect(tile, tr, tr, border);
            }

            int fg = focused ? focusInk : active ? 0xFFFFFFFF : ink;
            int sg = focused ? focusDim : active ? 0xD9FFFFFF : dim;
            int iconColor = focused && active ? activeSurface : fg;

            float padX = 22 * k;
            float badgeR = 23 * k;
            float icx = tile.left + padX + badgeR;
            float icy = tile.centerY();

            // Subtle circular badge behind icon
            int badgeColor = focused
                    ? (active ? Ui.alpha(activeSurface, 0.14f * tileAlpha) : Ui.alpha(0xFF000000, 0.06f * tileAlpha))
                    : active ? Ui.alpha(0xFFFFFFFF, 0.22f * tileAlpha)
                    : host.tone(Ui.alpha(0xFF000000, 0.06f * tileAlpha), Ui.alpha(0xFFFFFFFF, 0.09f * tileAlpha));
            fill.setColor(badgeColor);
            c.drawCircle(icx, icy, badgeR, fill);

            drawTileIcon(ctx, c, i, icx, icy, Ui.alpha(iconColor, tileAlpha));

            float tx = icx + badgeR + 16 * k;
            labelPaint.setColor(Ui.alpha(fg, tileAlpha));
            subPaint.setColor(Ui.alpha(sg, tileAlpha));
            String title = cachedTitles[i];
            String sub = cachedSubs[i];
            if (title != null) c.drawText(title, tx, icy - 4 * k, labelPaint);
            if (sub != null) c.drawText(sub, tx, icy + 23 * k, subPaint);
            c.restore();
        }

        // Footer wide button: Kafe TV Settings
        RectF btn = rects[T_KAFE_SETTINGS];
        boolean btnFocused = index == T_KAFE_SETTINGS;
        c.save();
        if (btnFocused) c.scale(1.018f, 1.018f, btn.centerX(), btn.centerY());
        fill.setColor(Ui.alpha(btnFocused ? focusSurface : surface, a));
        c.drawRoundRect(btn, tr, tr, fill);
        if (btnFocused && (focusStroke >>> 24) != 0) {
            border.setColor(Ui.alpha(focusStroke, a));
            c.drawRoundRect(btn, tr, tr, border);
        }
        int btnInk = btnFocused ? focusInk : ink;
        int btnDim = btnFocused ? focusDim : dim;
        Symbols.draw(ctx, c, "settings", btn.left + 38 * k, btn.centerY(), 26 * k, Ui.alpha(btnInk, a));
        btnPaint.setColor(Ui.alpha(btnInk, a));
        c.drawText(Ui.tr("Kafe TV Settings"), btn.left + 68 * k, btn.centerY() + Ui.halfCap(btnPaint), btnPaint);
        Symbols.draw(ctx, c, "chevron_right", btn.right - 34 * k, btn.centerY(), 22 * k, Ui.alpha(btnDim, a));
        c.restore();

        // Hint line
        hintPaint.setColor(Ui.alpha(dim, a));
        c.drawText(cachedHint, hx, panel.bottom - PAD * k + 6 * k, hintPaint);

        c.restore();
    }

    private void drawTileIcon(Context ctx, Canvas c, int i, float cx, float cy, int color) {
        float iconPt = TILE_ICON_PT * k;
        switch (i) {
            case T_THEME:
                Symbols.draw(ctx, c, "light".equals(themeMode) ? "sunny"
                        : "dark".equals(themeMode) ? "clear_night" : "partly_cloudy_day",
                        cx, cy, iconPt, color);
                break;
            case T_SLEEP:
                Symbols.draw(ctx, c, "bedtime", cx, cy, iconPt, color);
                break;
            case T_AIRPLAY:
                Symbols.draw(ctx, c, "cast", cx, cy, iconPt, color);
                break;
            case T_SCREENSAVER:
                Symbols.draw(ctx, c, "play", cx, cy, iconPt, color);
                break;
            case T_NETWORK:
                if (netState == NET_ETHERNET) drawEthernetIcon(c, cx, cy, 11 * k, color);
                else drawWifiIcon(c, cx, cy, 12 * k, color, netState == NET_OFFLINE);
                break;
            case T_BLUETOOTH:
                drawBluetoothIcon(c, cx, cy, 11 * k, color);
                break;
            case T_CLOSE_APPS:
                Symbols.draw(ctx, c, "sparkles", cx, cy, iconPt, color);
                break;
            case T_TV_SETTINGS:
                Symbols.draw(ctx, c, "tv_settings", cx, cy, iconPt, color);
                break;
        }
    }

    private void drawTuneIcon(Canvas c, float cx, float cy, float r, int color) {
        iconStroke.setColor(color);
        iconStroke.setStrokeWidth(Math.max(1.8f, 2.5f * k));
        iconFill.setColor(color);
        float y1 = cy - r * 0.55f, y2 = cy, y3 = cy + r * 0.55f;
        float lx = cx - r, rx = cx + r;
        c.drawLine(lx, y1, rx, y1, iconStroke);
        c.drawLine(lx, y2, rx, y2, iconStroke);
        c.drawLine(lx, y3, rx, y3, iconStroke);
        c.drawCircle(cx - r * 0.35f, y1, r * 0.22f, iconFill);
        c.drawCircle(cx + r * 0.38f, y2, r * 0.22f, iconFill);
        c.drawCircle(cx - r * 0.15f, y3, r * 0.22f, iconFill);
    }

    private void drawWifiIcon(Canvas c, float cx, float cy, float r, int color, boolean offline) {
        iconStroke.setColor(color);
        iconStroke.setStrokeWidth(Math.max(1.8f, 2.3f * k));
        iconFill.setColor(color);
        float by = cy + r * 0.58f;
        c.drawCircle(cx, by, r * 0.15f, iconFill);
        for (int i = 1; i <= 3; i++) {
            float rad = r * (0.38f * i + 0.06f);
            tmp.set(cx - rad, by - rad, cx + rad, by + rad);
            c.drawArc(tmp, -135, 90, false, iconStroke);
        }
        if (offline) {
            c.drawLine(cx - r * 0.8f, cy - r * 0.7f, cx + r * 0.8f, cy + r * 0.7f, iconStroke);
        }
    }

    private void drawEthernetIcon(Canvas c, float cx, float cy, float r, int color) {
        iconStroke.setColor(color);
        iconStroke.setStrokeWidth(Math.max(1.6f, 2.2f * k));
        tmp.set(cx - r * 0.85f, cy - r * 0.7f, cx + r * 0.85f, cy + r * 0.7f);
        c.drawRoundRect(tmp, r * 0.22f, r * 0.22f, iconStroke);
        iconFill.setColor(color);
        float py = cy + r * 0.25f;
        for (int i = -1; i <= 1; i++) {
            c.drawCircle(cx + i * r * 0.36f, py, r * 0.11f, iconFill);
        }
        c.drawLine(cx, cy - r * 0.35f, cx, cy - r * 0.05f, iconStroke);
    }

    private void drawBluetoothIcon(Canvas c, float cx, float cy, float r, int color) {
        iconStroke.setColor(color);
        iconStroke.setStrokeWidth(Math.max(1.8f, 2.2f * k));
        iconPath.reset();
        iconPath.moveTo(cx - r * 0.45f, cy - r * 0.42f);
        iconPath.lineTo(cx + r * 0.48f, cy + r * 0.42f);
        iconPath.lineTo(cx, cy + r * 0.88f);
        iconPath.lineTo(cx, cy - r * 0.88f);
        iconPath.lineTo(cx + r * 0.48f, cy - r * 0.42f);
        iconPath.lineTo(cx - r * 0.45f, cy + r * 0.42f);
        c.drawPath(iconPath, iconStroke);
    }
}
