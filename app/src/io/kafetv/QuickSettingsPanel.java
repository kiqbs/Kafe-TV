package io.kafetv;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.media.AudioManager;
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

import java.util.ArrayList;
import java.util.List;

/**
 * Right-docked Apple tvOS Control Center style Quick Settings overlay.
 * Compact 3x3 grid of rounded tiles with high-contrast icons and live states.
 */
final class QuickSettingsPanel {
    private static final float W = 500, MARGIN = 48, PAD = 28, R = 38;
    private static final float HEADER_H = 104, GRID_GAP = 14, TILE_R = 26, FOOTER_H = 34, FOOTER_GAP = 18;
    private static final float TILE_ICON_PT = 34;
    private static final long HOLD_MS = 550;

    static final int T_CLOSE_APPS = 0, T_TV_SETTINGS = 1, T_KAFE_SETTINGS = 2,
            T_AIRPLAY = 3, T_BLUETOOTH = 4, T_NETWORK = 5,
            T_SLEEP = 6, T_THEME = 7, T_ACCESSIBILITY = 8;
    private static final int COLS = 3, ROWS = 3, TOTAL = 9;
    private static final int[] SLEEP_PRESETS = {0, 15, 30, 60, 120};

    private static final int NET_OFFLINE = 0, NET_WIFI = 1, NET_ETHERNET = 2;

    // In-panel drill-down views
    private static final int SUB_NONE = 0, SUB_BLUETOOTH = 1, SUB_ACCESSIBILITY = 2;

    // Bluetooth & Audio drill-down row types
    private static final int BT_VOLUME = 0, BT_TV_OUTPUT = 1, BT_PERMISSION = 2,
            BT_DEVICE = 3, BT_EMPTY = 4, BT_PAIR = 5;
    private static final float BT_VOL_H = 104, BT_ROW_H = 76, BT_ROW_GAP = 10, BT_ROW_R = 20;

    // Accessibility drill-down row types
    private static final int A11Y_LARGE_TEXT = 0, A11Y_REDUCE_TRANSPARENCY = 1,
            A11Y_HIGH_CONTRAST = 2, A11Y_REDUCE_MOTION = 3, A11Y_TV_SETTINGS = 4;

    private static final class A11yRow {
        final int type;
        final String title, sub;
        final boolean active, isToggle;
        float top, height;
        String cachedTitle = "", cachedSub = "";

        A11yRow(int type, String title, String sub, boolean active, boolean isToggle) {
            this.type = type;
            this.title = title;
            this.sub = sub;
            this.active = active;
            this.isToggle = isToggle;
        }
    }

    private static final class BtRow {
        final int type;
        final String title, sub;
        final BluetoothAudioRules.Device device;
        final boolean active;
        float top, height;
        String cachedTitle = "", cachedSub = "";

        BtRow(int type, String title, String sub, BluetoothAudioRules.Device device, boolean active) {
            this.type = type;
            this.title = title;
            this.sub = sub;
            this.device = device;
            this.active = active;
        }
    }

    private final HomeView host;
    private final View layer;
    private final BluetoothAudio btAudio;
    private final Handler handler = new Handler(Looper.getMainLooper());
    final Spring openAnim = new Spring(0.26f, 0.86f, 0);
    private final Spring btScroll = new Spring(0.28f, 0.86f, 0);

    boolean open;
    int index;
    private int subView = SUB_NONE;
    private int btIndex;
    private String btBusyAddress;
    private BluetoothAudio.State btState = new BluetoothAudio.State();
    private final List<BtRow> btRows = new ArrayList<>();
    private final List<A11yRow> a11yRows = new ArrayList<>();
    private int a11yIndex, a11yActiveCount;
    private float btListTop, btListBottom, btContentH;
    private final RectF btClip = new RectF(), btRowRect = new RectF(), btTrackRect = new RectF();
    private String cachedBtTitle = "", cachedBtSub = "";
    private String cachedA11yTitle = "", cachedA11ySub = "";
    private int w, h;
    private float k = 1, m = MARGIN;

    private final RectF panel = new RectF(), tmp = new RectF();
    private final RectF[] rects = new RectF[TOTAL];
    private final Path iconPath = new Path();
    private final Paint iconStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint iconFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint panelLight = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint panelDark = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dividerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint focusBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private TextPaint clockPaint, datePaint, headerTitlePaint, labelPaint, subPaint, hintPaint;
    private TextPaint btTitlePaint, btRowTitlePaint, btRowSubPaint, btVolValuePaint;
    private boolean okDown, okHeld, backDown, menuDown;

    // Cached live state (refreshed on open, on toggle, and on minute change)
    private String themeMode = "auto";
    private int sleepLeft;
    private String sleepMissing;
    private boolean airplayOn;
    private int netState = NET_OFFLINE;
    private String netStatus = "";
    private String cachedClock = "";
    private String cachedDate = "";
    private String cachedHeaderTitle = "";
    private String cachedHint = "";
    private final String[] cachedTitles = new String[TOTAL];
    private final String[] cachedSubs = new String[TOTAL];
    private boolean closingBusy;

    private final Runnable holdStart = () -> {
        if (open && subView == SUB_NONE && okDown && index == T_SLEEP) {
            okHeld = true;
            holdSleep();
        }
    };

    QuickSettingsPanel(HomeView host, View layer) {
        this.host = host;
        this.layer = layer;
        this.btAudio = new BluetoothAudio(host.getContext());
        for (int i = 0; i < TOTAL; i++) rects[i] = new RectF();
        iconStroke.setStyle(Paint.Style.STROKE);
        iconStroke.setStrokeCap(Paint.Cap.ROUND);
        iconStroke.setStrokeJoin(Paint.Join.ROUND);
        iconFill.setStyle(Paint.Style.FILL);
        focusBorderPaint.setStyle(Paint.Style.STROKE);
    }

    boolean inSubView() {
        return subView != SUB_NONE;
    }

    void makePaints(int w, int h, float screenK, float s) {
        this.w = w;
        this.h = h;
        this.k = s;
        this.m = MARGIN * screenK;
        clockPaint = new TextPaint(Ui.text(Ui.displaySemibold, 52 * k, HomeView.WHITE));
        datePaint = new TextPaint(Ui.text(Ui.medium, 21 * k, HomeView.L_DIM));
        headerTitlePaint = new TextPaint(Ui.text(Ui.semibold, 20 * k, HomeView.L_DIM));
        headerTitlePaint.setTextAlign(Paint.Align.RIGHT);
        labelPaint = new TextPaint(Ui.text(Ui.semibold, 18 * k, HomeView.WHITE));
        labelPaint.setTextAlign(Paint.Align.CENTER);
        subPaint = new TextPaint(Ui.text(Ui.medium, 15 * k, HomeView.L_DIM));
        subPaint.setTextAlign(Paint.Align.CENTER);
        hintPaint = new TextPaint(Ui.text(Ui.medium, 17 * k, HomeView.L_DIM));
        hintPaint.setTextAlign(Paint.Align.CENTER);
        btTitlePaint = new TextPaint(Ui.text(Ui.displaySemibold, 30 * k, HomeView.WHITE));
        btRowTitlePaint = new TextPaint(Ui.text(Ui.semibold, 20 * k, HomeView.WHITE));
        btRowSubPaint = new TextPaint(Ui.text(Ui.medium, 16 * k, HomeView.L_DIM));
        btVolValuePaint = new TextPaint(Ui.numbers(Ui.semibold, 20 * k, HomeView.WHITE));
        btVolValuePaint.setTextAlign(Paint.Align.RIGHT);
        glowPaint.setMaskFilter(new BlurMaskFilter(Math.max(1f, 16 * k), BlurMaskFilter.Blur.NORMAL));
        layout();
    }

    private void layout() {
        if (clockPaint == null || w == 0 || h == 0) return;
        float pw = W * k;
        float gap = GRID_GAP * k;
        float innerW = pw - 2 * PAD * k;
        float tileSize = (innerW - gap * (COLS - 1)) / COLS;
        float gridH = tileSize * ROWS + gap * (ROWS - 1);
        float ph = (PAD + HEADER_H) * k + gridH + (FOOTER_GAP + FOOTER_H + PAD) * k;
        float maxH = h - 2 * m;
        if (ph > maxH) {
            float availGrid = Math.max(0, maxH - (PAD + HEADER_H + FOOTER_GAP + FOOTER_H + PAD) * k);
            tileSize = Math.max(0, (availGrid - gap * (ROWS - 1)) / ROWS);
            gridH = tileSize * ROWS + gap * (ROWS - 1);
            ph = maxH;
        }
        float left = w - pw - m;
        float top = m;
        panel.set(left, top, left + pw, top + ph);

        float gridLeft = panel.left + PAD * k;
        float gridTop = panel.top + (PAD + HEADER_H) * k;
        for (int i = 0; i < TOTAL; i++) {
            int row = i / COLS, col = i % COLS;
            float tx = gridLeft + col * (tileSize + gap);
            float ty = gridTop + row * (tileSize + gap);
            rects[i].set(tx, ty, tx + tileSize, ty + tileSize);
        }
        panelLight.setShader(new LinearGradient(0, panel.top, 0, panel.bottom,
                QuickSettingsPalette.LAV_TOP, QuickSettingsPalette.LAV_BOTTOM, Shader.TileMode.CLAMP));
        panelDark.setShader(new LinearGradient(0, panel.top, 0, panel.bottom,
                QuickSettingsPalette.INDIGO_TOP, QuickSettingsPalette.INDIGO_BOTTOM, Shader.TileMode.CLAMP));
        dividerPaint.setShader(new LinearGradient(panel.left + PAD * k, 0, panel.right - PAD * k, 0,
                Ui.alpha(QuickSettingsPalette.VIOLET, 0.35f), Ui.alpha(QuickSettingsPalette.CYAN, 0.35f),
                Shader.TileMode.CLAMP));
        sheenPaint.setShader(new LinearGradient(0, 0, 0, Math.max(1, tileSize),
                0x26FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
        btListTop = panel.top + (PAD + HEADER_H) * k;
        btListBottom = panel.bottom - (PAD + FOOTER_H + FOOTER_GAP) * k;
        btClip.set(panel.left, btListTop - 6 * k, panel.right, btListBottom + 6 * k);
        rebuildText();
        if (subView == SUB_BLUETOOTH) rebuildBluetoothRows();
        else if (subView == SUB_ACCESSIBILITY) rebuildAccessibilityRows();
    }

    boolean step(float dt, boolean nightMoving) {
        boolean moving = openAnim.step(dt) | btScroll.step(dt);
        if (moving || (nightMoving && open)) layer.invalidate();
        else if (!open && layer.getVisibility() == View.VISIBLE) layer.setVisibility(View.INVISIBLE);
        return moving;
    }

    void open() {
        if (open || clockPaint == null) return;
        Context c = host.getContext();
        float iconPt = TILE_ICON_PT * k;
        Symbols.warm(c, "sunny", iconPt);
        Symbols.warm(c, "clear_night", iconPt);
        Symbols.warm(c, "partly_cloudy_day", iconPt);
        Symbols.warm(c, "bedtime", iconPt);
        Symbols.warm(c, "cast", iconPt);
        Symbols.warm(c, "sparkles", iconPt);
        Symbols.warm(c, "tv_settings", iconPt);
        Symbols.warm(c, "settings", iconPt);
        Symbols.warm(c, "speaker", 24 * k);
        Symbols.warm(c, "tv", 24 * k);
        Symbols.warm(c, "gamepad", 24 * k);
        Symbols.warm(c, "check", 22 * k);
        Symbols.warm(c, "chevron_right", 22 * k);
        open = true;
        index = 0;
        subView = SUB_NONE;
        btIndex = 0;
        a11yIndex = 0;
        btBusyAddress = null;
        btScroll.snap(0);
        btAudio.start(this::onBluetoothChanged);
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
        btAudio.stop();
        if (!open && !snap) return;
        boolean was = open;
        open = false;
        subView = SUB_NONE;
        btBusyAddress = null;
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

    void onBluetoothPermissionResult() {
        btAudio.bindProfiles();
        onBluetoothChanged();
    }

    private void onBluetoothChanged() {
        if (!open) return;
        btState = btAudio.readState();
        rebuildText();
        if (subView == SUB_BLUETOOTH) rebuildBluetoothRows();
        layer.invalidate();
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
        long now = System.currentTimeMillis();
        themeMode = Prefs.theme();
        sleepMissing = Capabilities.missing(c, Capabilities.NEED_ADB);
        sleepLeft = sleepMissing == null ? SleepTimer.minutesLeft(c) : 0;
        airplayOn = !Config.LITE && Prefs.airplayEnabled();
        a11yActiveCount = countActiveAccessibility();
        cachedClock = Ui.clock(now);
        cachedDate = Ui.date(now);
        readNetwork(c);
        btState = btAudio.readState();
        rebuildText();
        if (subView == SUB_BLUETOOTH) rebuildBluetoothRows();
        else if (subView == SUB_ACCESSIBILITY) rebuildAccessibilityRows();
    }

    private static int countActiveAccessibility() {
        int n = 0;
        if (Prefs.largeText()) n++;
        if (Prefs.reduceTransparency()) n++;
        if (Prefs.highContrastFocus()) n++;
        if (Prefs.reduceMotion()) n++;
        return n;
    }

    private void rebuildText() {
        if (labelPaint == null || subPaint == null || hintPaint == null || panel.isEmpty()) return;
        for (int i = 0; i < TOTAL; i++) {
            float maxW = Math.max(10 * k, rects[i].width() - 16 * k);
            cachedTitles[i] = TextUtils.ellipsize(tileTitle(i), labelPaint, maxW, TextUtils.TruncateAt.END).toString();
            String sub = tileSub(i);
            cachedSubs[i] = sub.isEmpty() ? ""
                    : TextUtils.ellipsize(sub, subPaint, maxW, TextUtils.TruncateAt.END).toString();
        }
        String hint;
        if (subView == SUB_BLUETOOTH) {
            hint = btHint();
        } else if (subView == SUB_ACCESSIBILITY) {
            hint = a11yHint();
        } else {
            hint = (index == T_SLEEP && sleepMissing == null)
                    ? (sleepLeft > 0 ? Ui.tr("OK to cycle · Hold OK to turn off · Back to close")
                            : Ui.tr("OK to cycle · Hold OK for more · Back to close"))
                    : Ui.tr("← or Back to close");
        }
        float maxHintW = Math.max(10 * k, panel.width() - 2 * PAD * k);
        cachedHint = TextUtils.ellipsize(hint, hintPaint, maxHintW, TextUtils.TruncateAt.END).toString();
        float clockW = cachedClock.isEmpty() ? 0 : clockPaint.measureText(cachedClock);
        float maxHeaderW = Math.max(10 * k, panel.width() - 2 * PAD * k - clockW - 16 * k);
        cachedHeaderTitle = TextUtils.ellipsize(Ui.tr("Quick Settings"), headerTitlePaint, maxHeaderW,
                TextUtils.TruncateAt.END).toString();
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
        int row = index / COLS, col = index % COLS;
        if (dx < 0 && col == 0) {
            close(false);
            host.click.move();
            return;
        }
        int nc = Math.max(0, Math.min(COLS - 1, col + dx));
        int nr = Math.max(0, Math.min(ROWS - 1, row + dy));
        int next = nr * COLS + nc;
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
        if (subView == SUB_BLUETOOTH) {
            pickBluetoothRow();
            return;
        }
        if (subView == SUB_ACCESSIBILITY) {
            pickAccessibilityRow();
            return;
        }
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
            case T_ACCESSIBILITY: {
                openAccessibilityView();
                break;
            }
            case T_NETWORK: {
                close(true);
                host.click.open();
                openNetworkSettings();
                break;
            }
            case T_BLUETOOTH: {
                openBluetoothView();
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

    private void openBluetoothView() {
        subView = SUB_BLUETOOTH;
        btIndex = 0;
        btBusyAddress = null;
        btScroll.snap(0);
        btAudio.ensurePermission(host.activity(), this::onBluetoothChanged);
        btState = btAudio.readState();
        rebuildBluetoothRows();
        rebuildText();
        layer.invalidate();
        host.wake();
        host.click.open();
        host.spoken.focusMoved();
    }

    private void openAccessibilityView() {
        subView = SUB_ACCESSIBILITY;
        a11yIndex = 0;
        btScroll.snap(0);
        a11yActiveCount = countActiveAccessibility();
        rebuildAccessibilityRows();
        rebuildText();
        layer.invalidate();
        host.wake();
        host.click.open();
        host.spoken.focusMoved();
    }

    private void exitSubView() {
        if (subView == SUB_NONE) return;
        subView = SUB_NONE;
        btBusyAddress = null;
        rebuildText();
        layer.invalidate();
        host.wake();
        host.click.move();
        host.spoken.focusMoved();
    }

    private void rebuildAccessibilityRows() {
        a11yRows.clear();
        a11yActiveCount = countActiveAccessibility();
        a11yRows.add(new A11yRow(A11Y_LARGE_TEXT, Ui.tr("Large text"),
                Prefs.largeText() ? Ui.tr("On") : Ui.tr("Off"), Prefs.largeText(), true));
        a11yRows.add(new A11yRow(A11Y_REDUCE_TRANSPARENCY, Ui.tr("Reduce transparency"),
                Prefs.reduceTransparency() ? Ui.tr("On") : Ui.tr("Off"), Prefs.reduceTransparency(), true));
        a11yRows.add(new A11yRow(A11Y_HIGH_CONTRAST, Ui.tr("High-contrast focus"),
                Prefs.highContrastFocus() ? Ui.tr("On") : Ui.tr("Off"), Prefs.highContrastFocus(), true));
        a11yRows.add(new A11yRow(A11Y_REDUCE_MOTION, Ui.tr("Reduce motion"),
                Prefs.reduceMotion() ? Ui.tr("On") : Ui.tr("Off"), Prefs.reduceMotion(), true));
        a11yRows.add(new A11yRow(A11Y_TV_SETTINGS, Ui.tr("TV Accessibility"),
                Ui.tr("System"), false, false));

        if (a11yIndex >= a11yRows.size()) a11yIndex = Math.max(0, a11yRows.size() - 1);

        float y = btListTop;
        float textRoom = Math.max(10 * k, panel.width() - 2 * PAD * k - 124 * k);
        for (int i = 0; i < a11yRows.size(); i++) {
            A11yRow r = a11yRows.get(i);
            r.top = y;
            r.height = BT_ROW_H * k;
            y += r.height + BT_ROW_GAP * k;
            if (btRowTitlePaint != null && btRowSubPaint != null) {
                r.cachedTitle = TextUtils.ellipsize(r.title, btRowTitlePaint, textRoom,
                        TextUtils.TruncateAt.END).toString();
                r.cachedSub = r.sub.isEmpty() ? ""
                        : TextUtils.ellipsize(r.sub, btRowSubPaint, textRoom, TextUtils.TruncateAt.END).toString();
            }
        }
        btContentH = Math.max(0, y - btListTop - BT_ROW_GAP * k);
        if (btTitlePaint != null && datePaint != null && !panel.isEmpty()) {
            float titleRoom = Math.max(10 * k, panel.width() - 2 * PAD * k - 140 * k);
            cachedA11yTitle = TextUtils.ellipsize("‹ " + Ui.tr("Accessibility"), btTitlePaint, titleRoom,
                    TextUtils.TruncateAt.END).toString();
            String sub = a11yActiveCount > 0 ? Ui.trf("{n} active", "n", a11yActiveCount) : Ui.tr("Off");
            cachedA11ySub = TextUtils.ellipsize(sub, datePaint, panel.width() - 2 * PAD * k,
                    TextUtils.TruncateAt.END).toString();
        }
        ensureA11yVisible();
    }

    private String a11yHint() {
        if (a11yIndex < 0 || a11yIndex >= a11yRows.size()) return Ui.tr("← or Back to return");
        return a11yRows.get(a11yIndex).isToggle
                ? Ui.tr("OK to toggle · Back to return")
                : Ui.tr("OK to open · Back to return");
    }

    private void ensureA11yVisible() {
        if (a11yRows.isEmpty() || a11yIndex < 0 || a11yIndex >= a11yRows.size()) return;
        float viewH = Math.max(1, btListBottom - btListTop);
        float maxScroll = Math.max(0, btContentH - viewH);
        if (maxScroll <= 0) {
            btScroll.target = 0;
            return;
        }
        A11yRow r = a11yRows.get(a11yIndex);
        float relTop = r.top - btListTop;
        float relBot = relTop + r.height;
        float cur = btScroll.target;
        if (relTop < cur + 12 * k) cur = relTop - 12 * k;
        else if (relBot > cur + viewH - 12 * k) cur = relBot - viewH + 12 * k;
        btScroll.target = Math.max(0, Math.min(maxScroll, cur));
    }

    private void moveAccessibility(int dy) {
        if (a11yRows.isEmpty()) return;
        int next = Math.max(0, Math.min(a11yRows.size() - 1, a11yIndex + dy));
        if (next == a11yIndex) return;
        a11yIndex = next;
        ensureA11yVisible();
        rebuildText();
        layer.invalidate();
        host.wake();
        host.click.move();
        host.spoken.focusMoved();
    }

    private void pickAccessibilityRow() {
        if (a11yIndex < 0 || a11yIndex >= a11yRows.size()) return;
        A11yRow r = a11yRows.get(a11yIndex);
        switch (r.type) {
            case A11Y_LARGE_TEXT:
                Prefs.setLargeText(!Prefs.largeText());
                break;
            case A11Y_REDUCE_TRANSPARENCY:
                Prefs.setReduceTransparency(!Prefs.reduceTransparency());
                break;
            case A11Y_HIGH_CONTRAST:
                Prefs.setHighContrastFocus(!Prefs.highContrastFocus());
                break;
            case A11Y_REDUCE_MOTION:
                Prefs.setReduceMotion(!Prefs.reduceMotion());
                break;
            case A11Y_TV_SETTINGS:
                close(true);
                host.click.open();
                openAccessibilitySettings();
                return;
        }
        a11yActiveCount = countActiveAccessibility();
        host.onAccessibilityChanged();
        rebuildAccessibilityRows();
        rebuildText();
        layer.invalidate();
        host.click.move();
        host.spoken.focusMoved();
    }

    private void openAccessibilitySettings() {
        if (tryStart(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).setPackage("com.android.tv.settings"))) return;
        if (tryStart(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))) return;
        if (tryStart(new Intent(Settings.ACTION_SETTINGS).setPackage("com.android.tv.settings"))) return;
        if (!tryStart(new Intent(Settings.ACTION_SETTINGS))) {
            host.showToast(Ui.trf("Couldn't open {app}.", "app", Ui.tr("TV Accessibility")));
        }
    }

    private void rebuildBluetoothRows() {
        btRows.clear();
        // 1. Media Volume row
        String volLabel = btState.muted ? Ui.tr("Muted")
                : BluetoothAudioRules.volumePercent(btState.volume, btState.maxVolume) + "%";
        btRows.add(new BtRow(BT_VOLUME, Ui.tr("Media Volume"), volLabel, null, false));

        // 2. TV Speakers / HDMI output row
        String tvSub = btState.tvOutputActive ? Ui.tr("Active output") : Ui.tr("Switch to TV audio");
        btRows.add(new BtRow(BT_TV_OUTPUT, btState.tvOutputLabel, tvSub, null, btState.tvOutputActive));

        // 3. Permission prompt or paired Bluetooth devices
        if (btState.permissionMissing) {
            btRows.add(new BtRow(BT_PERMISSION, Ui.tr("Allow Bluetooth access"),
                    Ui.tr("Needed to list paired devices"), null, false));
        }
        if (!btState.supported) {
            btRows.add(new BtRow(BT_EMPTY, Ui.tr("Bluetooth unavailable"),
                    Ui.tr("This TV has no Bluetooth adapter"), null, false));
        } else if (!btState.enabled) {
            btRows.add(new BtRow(BT_EMPTY, Ui.tr("Bluetooth is off"),
                    Ui.tr("Turn it on in TV Bluetooth settings"), null, false));
        } else if (btState.devices.isEmpty() && !btState.permissionMissing) {
            btRows.add(new BtRow(BT_EMPTY, Ui.tr("No paired devices"),
                    Ui.tr("Pair headphones, speakers or remotes"), null, false));
        } else {
            for (BluetoothAudioRules.Device d : btState.devices) {
                btRows.add(new BtRow(BT_DEVICE, d.name, deviceSub(d), d, d.activeAudio));
            }
        }

        // 4. Pair new device / native TV Bluetooth settings
        btRows.add(new BtRow(BT_PAIR, Ui.tr("Pair new device"), Ui.tr("TV Bluetooth settings"), null, false));

        if (btIndex >= btRows.size()) btIndex = Math.max(0, btRows.size() - 1);

        // Layout rows vertically and pre-ellipsize strings so onDraw never allocates
        float y = btListTop;
        float textRoom = Math.max(10 * k, panel.width() - 2 * PAD * k - 108 * k);
        for (int i = 0; i < btRows.size(); i++) {
            BtRow r = btRows.get(i);
            r.top = y;
            r.height = (r.type == BT_VOLUME ? BT_VOL_H : BT_ROW_H) * k;
            y += r.height + BT_ROW_GAP * k;
            if (btRowTitlePaint != null && btRowSubPaint != null) {
                r.cachedTitle = TextUtils.ellipsize(r.title, btRowTitlePaint, textRoom,
                        TextUtils.TruncateAt.END).toString();
                r.cachedSub = r.sub.isEmpty() ? ""
                        : TextUtils.ellipsize(r.sub, btRowSubPaint, textRoom, TextUtils.TruncateAt.END).toString();
            }
        }
        btContentH = Math.max(0, y - btListTop - BT_ROW_GAP * k);
        if (btTitlePaint != null && datePaint != null && !panel.isEmpty()) {
            float titleRoom = Math.max(10 * k, panel.width() - 2 * PAD * k - 140 * k);
            cachedBtTitle = TextUtils.ellipsize("‹ " + Ui.tr("Audio & Bluetooth"), btTitlePaint, titleRoom,
                    TextUtils.TruncateAt.END).toString();
            String sub = btState.tvOutputActive ? btState.tvOutputLabel : btState.activeAudioName;
            cachedBtSub = TextUtils.ellipsize(sub, datePaint, panel.width() - 2 * PAD * k,
                    TextUtils.TruncateAt.END).toString();
        }
        ensureBtVisible();
    }

    private String deviceSub(BluetoothAudioRules.Device d) {
        if (btBusyAddress != null && btBusyAddress.equalsIgnoreCase(d.address)) {
            return d.connected ? Ui.tr("Disconnecting…") : Ui.tr("Connecting…");
        }
        String status = d.activeAudio ? Ui.tr("Active output")
                : d.connected ? Ui.tr("Connected")
                : Ui.tr("Disconnected");
        StringBuilder sb = new StringBuilder(status);
        if (d.leAudio) sb.append(" · LE Audio");
        if (d.battery >= 0) sb.append(" · ").append(d.battery).append('%');
        return sb.toString();
    }

    private String btHint() {
        if (btIndex < 0 || btIndex >= btRows.size()) return Ui.tr("← or Back to return");
        BtRow r = btRows.get(btIndex);
        switch (r.type) {
            case BT_VOLUME:
                return Ui.tr("←/→ Volume · OK Mute · Back");
            case BT_TV_OUTPUT:
                return r.active ? Ui.tr("← or Back to return") : Ui.tr("OK to switch · Back to return");
            case BT_DEVICE:
                if (r.device != null && r.device.isAudio()) {
                    return r.device.connected ? Ui.tr("OK to disconnect · Back to return")
                            : Ui.tr("OK to connect · Back to return");
                }
                return Ui.tr("OK to manage · Back to return");
            case BT_PERMISSION:
            case BT_PAIR:
                return Ui.tr("OK to open · Back to return");
            default:
                return Ui.tr("← or Back to return");
        }
    }

    private void ensureBtVisible() {
        if (btRows.isEmpty() || btIndex < 0 || btIndex >= btRows.size()) return;
        float viewH = Math.max(1, btListBottom - btListTop);
        float maxScroll = Math.max(0, btContentH - viewH);
        if (maxScroll <= 0) {
            btScroll.target = 0;
            return;
        }
        BtRow r = btRows.get(btIndex);
        float relTop = r.top - btListTop;
        float relBot = relTop + r.height;
        float cur = btScroll.target;
        if (relTop < cur + 12 * k) cur = relTop - 12 * k;
        else if (relBot > cur + viewH - 12 * k) cur = relBot - viewH + 12 * k;
        btScroll.target = Math.max(0, Math.min(maxScroll, cur));
    }

    private void moveBluetooth(int dy) {
        if (btRows.isEmpty()) return;
        int next = Math.max(0, Math.min(btRows.size() - 1, btIndex + dy));
        if (next == btIndex) return;
        btIndex = next;
        ensureBtVisible();
        rebuildText();
        layer.invalidate();
        host.wake();
        host.click.move();
        host.spoken.focusMoved();
    }

    private void pickBluetoothRow() {
        if (btIndex < 0 || btIndex >= btRows.size()) return;
        BtRow r = btRows.get(btIndex);
        switch (r.type) {
            case BT_VOLUME:
                btAudio.toggleMute();
                btState = btAudio.readState();
                rebuildBluetoothRows();
                rebuildText();
                layer.invalidate();
                host.click.move();
                host.spoken.focusMoved();
                break;
            case BT_TV_OUTPUT:
                if (btState.tvOutputActive) return;
                host.click.open();
                btAudio.switchToTvSpeakers(btState.devices, ok -> {
                    if (!open || subView != SUB_BLUETOOTH) return;
                    if (!ok) {
                        host.showToast(Ui.tr("Opening TV Bluetooth settings…"));
                        close(true);
                        openBluetoothSettings();
                    } else {
                        onBluetoothChanged();
                    }
                });
                break;
            case BT_PERMISSION:
                host.click.open();
                btAudio.ensurePermission(host.activity(), this::onBluetoothChanged);
                break;
            case BT_DEVICE:
                if (r.device == null) return;
                if (!r.device.isAudio()) {
                    close(true);
                    host.click.open();
                    openBluetoothSettings();
                    return;
                }
                if (btBusyAddress != null) return;
                boolean wantConnect = !r.device.connected;
                btBusyAddress = r.device.address;
                rebuildBluetoothRows();
                layer.invalidate();
                host.click.open();
                btAudio.setAudioDeviceConnected(r.device, wantConnect, ok -> {
                    btBusyAddress = null;
                    if (!open || subView != SUB_BLUETOOTH) return;
                    if (!ok) {
                        host.showToast(Ui.tr("Opening TV Bluetooth settings…"));
                        close(true);
                        openBluetoothSettings();
                    } else {
                        onBluetoothChanged();
                    }
                });
                break;
            case BT_PAIR:
            case BT_EMPTY:
                close(true);
                host.click.open();
                openBluetoothSettings();
                break;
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

    private boolean tryStart(Intent intent) {
        try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            host.getContext().startActivity(intent);
            return true;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private void openBluetoothSettings() {
        if (tryStart(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS).setPackage("com.android.tv.settings"))) return;
        if (tryStart(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS))) return;
        if (tryStart(new Intent("com.android.tv.settings.ACCESSORIES"))) return;
        if (tryStart(new Intent().setComponent(new ComponentName("com.android.tv.settings",
                "com.android.tv.settings.accessories.AddAccessoryActivity")))) return;
        if (tryStart(new Intent(Settings.ACTION_SETTINGS).setPackage("com.android.tv.settings"))) return;
        if (!tryStart(new Intent(Settings.ACTION_SETTINGS))) {
            host.showToast(Ui.trf("Couldn't open {app}.", "app", Ui.tr("Bluetooth")));
        }
    }

    private void openNetworkSettings() {
        if (tryStart(new Intent(Settings.ACTION_WIFI_SETTINGS).setPackage("com.android.tv.settings"))) return;
        if (tryStart(new Intent(Settings.ACTION_WIFI_SETTINGS))) return;
        if (tryStart(new Intent(Settings.ACTION_WIRELESS_SETTINGS))) return;
        if (tryStart(new Intent(Settings.ACTION_SETTINGS).setPackage("com.android.tv.settings"))) return;
        if (!tryStart(new Intent(Settings.ACTION_SETTINGS))) {
            host.showToast(Ui.trf("Couldn't open {app}.", "app", Ui.tr("Network")));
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
                if (down) {
                    if (subView == SUB_BLUETOOTH) {
                        if (btIndex >= 0 && btIndex < btRows.size() && btRows.get(btIndex).type == BT_VOLUME) {
                            btAudio.adjustVolume(AudioManager.ADJUST_LOWER);
                            btState = btAudio.readState();
                            rebuildBluetoothRows();
                            layer.invalidate();
                            host.click.move();
                            host.spoken.focusMoved();
                        } else {
                            exitSubView();
                        }
                    } else if (subView == SUB_ACCESSIBILITY) {
                        exitSubView();
                    } else {
                        move(-1, 0);
                    }
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (down) {
                    if (subView == SUB_BLUETOOTH) {
                        if (btIndex >= 0 && btIndex < btRows.size() && btRows.get(btIndex).type == BT_VOLUME) {
                            btAudio.adjustVolume(AudioManager.ADJUST_RAISE);
                            btState = btAudio.readState();
                            rebuildBluetoothRows();
                            layer.invalidate();
                            host.click.move();
                            host.spoken.focusMoved();
                        }
                    } else if (subView == SUB_NONE) {
                        move(1, 0);
                    }
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (down) {
                    if (subView == SUB_BLUETOOTH) moveBluetooth(-1);
                    else if (subView == SUB_ACCESSIBILITY) moveAccessibility(-1);
                    else move(0, -1);
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (down) {
                    if (subView == SUB_BLUETOOTH) moveBluetooth(1);
                    else if (subView == SUB_ACCESSIBILITY) moveAccessibility(1);
                    else move(0, 1);
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (down) {
                    if (e.getRepeatCount() == 0) {
                        okDown = true;
                        okHeld = false;
                        handler.removeCallbacks(holdStart);
                        if (subView == SUB_NONE && index == T_SLEEP) handler.postDelayed(holdStart, HOLD_MS);
                    }
                } else {
                    handler.removeCallbacks(holdStart);
                    if (okDown && !okHeld && !e.isCanceled() && host.spoken.keyClick()) {
                        pick();
                    }
                    okDown = okHeld = false;
                }
                return true;
            case KeyEvent.KEYCODE_BACK:
                if (down) {
                    if (e.getRepeatCount() == 0) backDown = true;
                } else {
                    if (backDown && !e.isCanceled()) {
                        if (subView != SUB_NONE) exitSubView();
                        else {
                            close(false);
                            host.click.move();
                        }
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
            case T_CLOSE_APPS: return Ui.tr("Close Apps");
            case T_TV_SETTINGS: return Ui.tr("TV Settings");
            case T_KAFE_SETTINGS: return Ui.tr("Kafe TV Settings");
            case T_AIRPLAY: return "AirPlay";
            case T_BLUETOOTH: return "Bluetooth";
            case T_NETWORK: return Ui.tr("Network");
            case T_SLEEP: return Ui.tr("Sleep Timer");
            case T_THEME: return Ui.tr("Theme");
            default: return Ui.tr("Accessibility");
        }
    }

    private String tileSub(int i) {
        switch (i) {
            case T_CLOSE_APPS: return closingBusy ? Ui.tr("Closing…") : Ui.tr("Free memory");
            case T_TV_SETTINGS: return Ui.tr("System");
            case T_KAFE_SETTINGS: return "Kafe TV";
            case T_AIRPLAY:
                return Config.LITE ? Ui.tr("Unavailable")
                        : airplayOn ? Ui.tr("On") : Ui.tr("Off");
            case T_BLUETOOTH:
                if (!btState.activeAudioName.isEmpty()) return btState.activeAudioName;
                if (btState.supported && !btState.enabled) return Ui.tr("Off");
                return Ui.tr("Accessories");
            case T_NETWORK: return netStatus;
            case T_SLEEP:
                return sleepMissing != null ? Ui.tr("Unavailable")
                        : sleepLeft == 0 ? Ui.tr("Off")
                        : SleepTimer.duration(sleepLeft);
            case T_THEME: return themeLabel();
            default:
                return a11yActiveCount > 0 ? Ui.trf("{n} active", "n", a11yActiveCount) : Ui.tr("Off");
        }
    }

    private boolean tileActive(int i) {
        switch (i) {
            case T_SLEEP: return sleepMissing == null && sleepLeft > 0;
            case T_AIRPLAY: return !Config.LITE && airplayOn;
            case T_NETWORK: return netState != NET_OFFLINE;
            case T_BLUETOOTH: return !btState.activeAudioName.isEmpty();
            case T_ACCESSIBILITY: return a11yActiveCount > 0;
            default: return false;
        }
    }

    private boolean tileDimmed(int i) {
        return (i == T_SLEEP && sleepMissing != null) || (i == T_AIRPLAY && Config.LITE);
    }

    void a11yItems(int group, List<Integer> out) {
        int count = subView == SUB_BLUETOOTH ? btRows.size()
                : subView == SUB_ACCESSIBILITY ? a11yRows.size()
                : TOTAL;
        for (int i = 0; i < count; i++) out.add(HomeView.a11yId(group, i));
    }

    String a11yText(int i) {
        if (!open || i < 0) return "";
        if (subView == SUB_BLUETOOTH) {
            if (i >= btRows.size()) return "";
            BtRow r = btRows.get(i);
            return r.sub.isEmpty() ? r.title : r.title + ", " + r.sub;
        }
        if (subView == SUB_ACCESSIBILITY) {
            if (i >= a11yRows.size()) return "";
            A11yRow r = a11yRows.get(i);
            return r.sub.isEmpty() ? r.title : r.title + ", " + r.sub;
        }
        if (i >= TOTAL) return "";
        if (i == T_KAFE_SETTINGS) return Ui.tr("Kafe TV Settings");
        return tileTitle(i) + ", " + tileSub(i);
    }

    boolean a11yBounds(int i, RectF out) {
        if (!open || i < 0) return false;
        if (subView == SUB_BLUETOOTH) {
            if (i >= btRows.size()) return false;
            BtRow r = btRows.get(i);
            out.set(panel.left + PAD * k, r.top - btScroll.value, panel.right - PAD * k, r.top + r.height - btScroll.value);
            return true;
        }
        if (subView == SUB_ACCESSIBILITY) {
            if (i >= a11yRows.size()) return false;
            A11yRow r = a11yRows.get(i);
            out.set(panel.left + PAD * k, r.top - btScroll.value, panel.right - PAD * k, r.top + r.height - btScroll.value);
            return true;
        }
        if (i >= TOTAL) return false;
        out.set(rects[i]);
        return true;
    }

    int a11yFocused(int group) {
        int cur = subView == SUB_BLUETOOTH ? btIndex
                : subView == SUB_ACCESSIBILITY ? a11yIndex
                : index;
        return HomeView.a11yId(group, cur);
    }

    void a11yFocus(int i) {
        if (subView == SUB_BLUETOOTH) {
            if (i >= 0 && i < btRows.size() && i != btIndex) {
                btIndex = i;
                ensureBtVisible();
                rebuildText();
                layer.invalidate();
                host.click.move();
            }
            return;
        }
        if (subView == SUB_ACCESSIBILITY) {
            if (i >= 0 && i < a11yRows.size() && i != a11yIndex) {
                a11yIndex = i;
                ensureA11yVisible();
                rebuildText();
                layer.invalidate();
                host.click.move();
            }
            return;
        }
        if (i >= 0 && i < TOTAL && i != index) {
            index = i;
            rebuildText();
            layer.invalidate();
            host.click.move();
        }
    }

    void draw(Canvas c, RectF screen, Paint fill, Paint border, Paint shadowDeep, Shadows shadows, float deepBlur) {
        float v = openAnim.value, a = Ui.clamp(v);
        if (a <= 0.004f || clockPaint == null) return;

        float night = host.dark();
        boolean hc = Ui.highContrast();
        boolean opaque = Ui.reduceTransparency();

        // Indigo scrim behind the floating panel (tone(float, float) preserves alpha)
        fill.setShader(null);
        fill.setColor(Ui.alpha(QuickSettingsPalette.INDIGO_TOP, host.tone(0.20f, 0.60f) * a));
        c.drawRect(screen, fill);

        float r = R * k, slide = (1 - v) * 56 * k;
        c.save();
        c.translate(slide, 0);

        // Panel shadow
        tmp.set(panel);
        tmp.offset(0, 18 * k);
        shadowDeep.setColor(Ui.alpha(0xFF000000, host.tone(0.24f, 0.56f) * a));
        shadows.draw(c, tmp, r, deepBlur, shadowDeep);

        // Vertical gradient surface cross-faded between light lavender and dark Kafe indigo
        float panelA = (opaque ? 1f : 0.96f) * a;
        if (night < 0.999f) {
            panelLight.setAlpha(Math.round(255 * panelA * (1 - night)));
            c.drawRoundRect(panel, r, r, panelLight);
        }
        if (night > 0.001f) {
            panelDark.setAlpha(Math.round(255 * panelA * night));
            c.drawRoundRect(panel, r, r, panelDark);
        }

        int panelStrokeRgb = host.tone(QuickSettingsPalette.VIOLET, QuickSettingsPalette.LAVENDER_INK);
        border.setColor(Ui.alpha(panelStrokeRgb, (hc ? 0.45f : 0.20f) * a));
        c.drawRoundRect(panel, r, r, border);

        // Typography & accent colors (apply alpha after host.tone so Ui.blend doesn't strip it)
        int ink = host.tone(QuickSettingsPalette.INK_LIGHT, QuickSettingsPalette.INK_DARK);
        int dimRgb = host.tone(QuickSettingsPalette.INK_LIGHT,
                hc ? QuickSettingsPalette.INK_DARK : QuickSettingsPalette.LAVENDER_INK);
        int dim = Ui.alpha(dimRgb, host.tone(hc ? 1f : 0.70f, hc ? 0.90f : 1f));
        int headerAccent = host.tone(QuickSettingsPalette.CYAN_LIGHT, QuickSettingsPalette.CYAN);

        // Header
        float hx = panel.left + PAD * k;
        float hy = panel.top + PAD * k;
        if (subView == SUB_BLUETOOTH) {
            btTitlePaint.setColor(Ui.alpha(ink, a));
            c.drawText(cachedBtTitle, hx, hy + 40 * k, btTitlePaint);
            datePaint.setColor(Ui.alpha(btState.tvOutputActive ? dim : headerAccent, a));
            c.drawText(cachedBtSub, hx, hy + 74 * k, datePaint);
        } else if (subView == SUB_ACCESSIBILITY) {
            btTitlePaint.setColor(Ui.alpha(ink, a));
            c.drawText(cachedA11yTitle, hx, hy + 40 * k, btTitlePaint);
            datePaint.setColor(Ui.alpha(a11yActiveCount > 0 ? headerAccent : dim, a));
            c.drawText(cachedA11ySub, hx, hy + 74 * k, datePaint);
        } else {
            if (!cachedClock.isEmpty()) {
                clockPaint.setColor(Ui.alpha(ink, a));
                c.drawText(cachedClock, hx, hy + 46 * k, clockPaint);
            }
            if (!cachedDate.isEmpty()) {
                datePaint.setColor(Ui.alpha(dim, a));
                c.drawText(cachedDate, hx, hy + 78 * k, datePaint);
            }
        }
        headerTitlePaint.setColor(Ui.alpha(headerAccent, a));
        c.drawText(cachedHeaderTitle, panel.right - PAD * k, hy + 26 * k, headerTitlePaint);

        // Subtle violet -> cyan gradient divider
        float divY = panel.top + (PAD + HEADER_H - 14) * k;
        dividerPaint.setAlpha(Math.round(255 * a));
        c.drawRect(hx, divY, panel.right - PAD * k, divY + Math.max(1.5f, 1.5f * k), dividerPaint);

        Context ctx = host.getContext();
        if (subView == SUB_BLUETOOTH) {
            drawBluetoothView(ctx, c, a, hc, opaque, fill, border, shadowDeep, shadows, ink, dim);
        } else if (subView == SUB_ACCESSIBILITY) {
            drawAccessibilityView(ctx, c, a, hc, opaque, fill, border, shadowDeep, shadows, ink, dim);
        } else {
            // 3x3 compact control grid: draw unfocused tiles first so focused tile renders on top
            float tr = TILE_R * k;
            for (int i = 0; i < TOTAL; i++) {
                if (i != index) {
                    drawTile(ctx, c, i, false, a, tr, hc, opaque, fill, border, shadowDeep, shadows, ink, dim);
                }
            }
            if (index >= 0 && index < TOTAL) {
                drawTile(ctx, c, index, true, a, tr, hc, opaque, fill, border, shadowDeep, shadows, ink, dim);
            }
        }

        // Bottom hint
        hintPaint.setColor(Ui.alpha(dim, a));
        c.drawText(cachedHint, panel.centerX(), panel.bottom - PAD * k + 2 * k, hintPaint);

        c.restore();
    }

    private void drawBluetoothView(Context ctx, Canvas c, float a, boolean hc, boolean opaque,
            Paint fill, Paint border, Paint shadowDeep, Shadows shadows, int ink, int dim) {
        c.save();
        c.clipRect(btClip);
        float scrollY = btScroll.value;
        float rowLeft = panel.left + PAD * k;
        float rowRight = panel.right - PAD * k;
        float rr = BT_ROW_R * k;
        int cyan = host.tone(QuickSettingsPalette.CYAN_LIGHT, QuickSettingsPalette.CYAN);
        int restBg = host.tone(QuickSettingsPalette.TILE_LIGHT, QuickSettingsPalette.TILE_DARK);
        int onActive = host.tone(QuickSettingsPalette.INK_DARK, QuickSettingsPalette.INDIGO_TOP);

        for (int i = 0; i < btRows.size(); i++) {
            BtRow row = btRows.get(i);
            float top = row.top - scrollY;
            float bot = top + row.height;
            if (bot < btListTop - 20 * k || top > btListBottom + 20 * k) continue;

            boolean focused = i == btIndex;
            boolean active = row.active;
            btRowRect.set(rowLeft, top, rowRight, bot);

            int bg = active ? cyan : restBg;
            if (focused) {
                bg = active
                        ? Ui.blend(cyan, host.tone(QuickSettingsPalette.INDIGO_TOP, 0xFFFFFFFF), host.tone(0.10f, 0.18f))
                        : host.tone(0xFFFFFFFF, Ui.blend(QuickSettingsPalette.TILE_DARK, 0xFFFFFFFF, 0.14f));
            }

            drawSubRowBackground(c, a, hc, opaque, fill, border, shadowDeep, shadows, rr, bg, cyan, focused, active);

            int titleCol = active ? onActive : ink;
            int subCol = active ? Ui.alpha(onActive, hc ? 1f : 0.85f) : dim;
            int iconCol = active ? onActive : ink;

            if (row.type == BT_VOLUME) {
                drawVolumeRow(ctx, c, row, a, titleCol, subCol, iconCol, cyan, fill);
            } else {
                drawDeviceRow(ctx, c, row, a, titleCol, subCol, iconCol, cyan);
            }
        }
        c.restore();
    }

    private void drawAccessibilityView(Context ctx, Canvas c, float a, boolean hc, boolean opaque,
            Paint fill, Paint border, Paint shadowDeep, Shadows shadows, int ink, int dim) {
        c.save();
        c.clipRect(btClip);
        float scrollY = btScroll.value;
        float rowLeft = panel.left + PAD * k;
        float rowRight = panel.right - PAD * k;
        float rr = BT_ROW_R * k;
        int cyan = host.tone(QuickSettingsPalette.CYAN_LIGHT, QuickSettingsPalette.CYAN);
        int restBg = host.tone(QuickSettingsPalette.TILE_LIGHT, QuickSettingsPalette.TILE_DARK);
        int onActive = host.tone(QuickSettingsPalette.INK_DARK, QuickSettingsPalette.INDIGO_TOP);

        for (int i = 0; i < a11yRows.size(); i++) {
            A11yRow row = a11yRows.get(i);
            float top = row.top - scrollY;
            float bot = top + row.height;
            if (bot < btListTop - 20 * k || top > btListBottom + 20 * k) continue;

            boolean focused = i == a11yIndex;
            boolean active = row.active;
            btRowRect.set(rowLeft, top, rowRight, bot);

            int bg = active ? cyan : restBg;
            if (focused) {
                bg = active
                        ? Ui.blend(cyan, host.tone(QuickSettingsPalette.INDIGO_TOP, 0xFFFFFFFF), host.tone(0.10f, 0.18f))
                        : host.tone(0xFFFFFFFF, Ui.blend(QuickSettingsPalette.TILE_DARK, 0xFFFFFFFF, 0.14f));
            }

            drawSubRowBackground(c, a, hc, opaque, fill, border, shadowDeep, shadows, rr, bg, cyan, focused, active);

            int titleCol = active ? onActive : ink;
            int subCol = active ? Ui.alpha(onActive, hc ? 1f : 0.85f) : dim;
            int iconCol = active ? onActive : ink;
            drawAccessibilityRow(ctx, c, row, a, titleCol, subCol, iconCol, fill);
        }
        c.restore();
    }

    private void drawSubRowBackground(Canvas c, float a, boolean hc, boolean opaque, Paint fill,
            Paint border, Paint shadowDeep, Shadows shadows, float rr, int bg, int cyan,
            boolean focused, boolean active) {
        if (focused) {
            if (!opaque) {
                glowPaint.setColor(Ui.alpha(cyan, 0.24f * a));
                shadows.draw(c, btRowRect, rr, 14 * k, glowPaint);
            }
            tmp.set(btRowRect);
            tmp.offset(0, 6 * k);
            shadowDeep.setColor(Ui.alpha(0xFF000000, host.tone(0.14f, 0.34f) * a));
            shadows.draw(c, tmp, rr, 12 * k, shadowDeep);
        }

        fill.setColor(Ui.alpha(bg, a));
        c.drawRoundRect(btRowRect, rr, rr, fill);

        if ((active || focused) && !hc) {
            c.save();
            c.translate(btRowRect.left, btRowRect.top);
            sheenPaint.setAlpha(Math.round(255 * a));
            tmp.set(0, 0, btRowRect.width(), btRowRect.height());
            c.drawRoundRect(tmp, rr, rr, sheenPaint);
            c.restore();
        }

        if (focused) {
            focusBorderPaint.setStrokeWidth((hc ? 4.0f : 2.5f) * k);
            int focusStroke = host.tone(hc ? QuickSettingsPalette.INDIGO_TOP : QuickSettingsPalette.CYAN_LIGHT,
                    QuickSettingsPalette.CYAN);
            focusBorderPaint.setColor(Ui.alpha(focusStroke, (hc ? 1f : 0.85f) * a));
            c.drawRoundRect(btRowRect, rr, rr, focusBorderPaint);
        } else if (!active) {
            int tileStrokeRgb = host.tone(QuickSettingsPalette.VIOLET, QuickSettingsPalette.LAVENDER_INK);
            float tileStrokeAlpha = host.tone(hc ? 0.35f : 0.20f, hc ? 0.30f : 0.14f);
            border.setColor(Ui.alpha(tileStrokeRgb, tileStrokeAlpha * a));
            c.drawRoundRect(btRowRect, rr, rr, border);
        }
    }

    private void drawAccessibilityRow(Context ctx, Canvas c, A11yRow row, float a,
            int titleCol, int subCol, int iconCol, Paint fill) {
        float padX = 20 * k;
        float cy = btRowRect.centerY();
        float iconCx = btRowRect.left + padX + 16 * k;
        int ic = Ui.alpha(iconCol, a);

        switch (row.type) {
            case A11Y_LARGE_TEXT:
                drawLargeTextIcon(c, iconCx, cy, 12 * k, ic);
                break;
            case A11Y_REDUCE_TRANSPARENCY:
                drawOpacityIcon(c, iconCx, cy, 11 * k, ic);
                break;
            case A11Y_HIGH_CONTRAST:
                drawContrastIcon(c, iconCx, cy, 11 * k, ic);
                break;
            case A11Y_REDUCE_MOTION:
                drawMotionIcon(c, iconCx, cy, 11 * k, ic);
                break;
            default:
                drawAccessibilityIcon(c, iconCx, cy, 12 * k, ic);
                break;
        }

        float textX = btRowRect.left + padX + 46 * k;
        btRowTitlePaint.setColor(Ui.alpha(titleCol, a));
        c.drawText(row.cachedTitle, textX, cy - 4 * k, btRowTitlePaint);
        btRowSubPaint.setColor(Ui.alpha(subCol, a));
        c.drawText(row.cachedSub, textX, cy + 20 * k, btRowSubPaint);

        if (row.isToggle) {
            float tw = 46 * k, th = 26 * k;
            float tr = btRowRect.right - padX;
            float tl = tr - tw;
            btTrackRect.set(tl, cy - th / 2, tr, cy + th / 2);
            fill.setColor(Ui.alpha(titleCol, (row.active ? 0.28f : 0.18f) * a));
            c.drawRoundRect(btTrackRect, th / 2, th / 2, fill);
            float knobR = th * 0.36f;
            float knobX = row.active ? tr - th / 2 : tl + th / 2;
            iconFill.setColor(Ui.alpha(titleCol, a));
            c.drawCircle(knobX, cy, knobR, iconFill);
        } else {
            float rightCx = btRowRect.right - padX - 10 * k;
            Symbols.draw(ctx, c, "chevron_right", rightCx, cy, 20 * k, Ui.alpha(subCol, a));
        }
    }

    private void drawVolumeRow(Context ctx, Canvas c, BtRow row, float a, int titleCol,
            int subCol, int iconCol, int barColor, Paint fill) {
        float padX = 20 * k;
        float iconCx = btRowRect.left + padX + 14 * k;
        float topCy = btRowRect.top + 32 * k;
        Symbols.draw(ctx, c, "speaker", iconCx, topCy, 24 * k, Ui.alpha(iconCol, a));

        btRowTitlePaint.setColor(Ui.alpha(titleCol, a));
        c.drawText(row.cachedTitle, btRowRect.left + padX + 40 * k, topCy + 7 * k, btRowTitlePaint);

        btVolValuePaint.setColor(Ui.alpha(btState.muted ? subCol : titleCol, a));
        c.drawText(row.cachedSub, btRowRect.right - padX, topCy + 7 * k, btVolValuePaint);

        float trackTop = btRowRect.bottom - 30 * k;
        float trackH = 10 * k;
        float trackLeft = btRowRect.left + padX;
        float trackRight = btRowRect.right - padX;
        btTrackRect.set(trackLeft, trackTop, trackRight, trackTop + trackH);
        fill.setColor(Ui.alpha(titleCol, 0.18f * a));
        c.drawRoundRect(btTrackRect, trackH / 2, trackH / 2, fill);

        float frac = btState.muted ? 0f : Ui.clamp(btState.volume / (float) Math.max(1, btState.maxVolume));
        if (frac > 0.005f) {
            float fillR = trackLeft + Math.max(trackH, (trackRight - trackLeft) * frac);
            btTrackRect.set(trackLeft, trackTop, fillR, trackTop + trackH);
            fill.setColor(Ui.alpha(barColor, a));
            c.drawRoundRect(btTrackRect, trackH / 2, trackH / 2, fill);
        }
    }

    private void drawDeviceRow(Context ctx, Canvas c, BtRow row, float a,
            int titleCol, int subCol, int iconCol, int btAccent) {
        float padX = 20 * k;
        float cy = btRowRect.centerY();
        float iconCx = btRowRect.left + padX + 16 * k;
        int ic = Ui.alpha(iconCol, a);

        switch (row.type) {
            case BT_TV_OUTPUT:
                Symbols.draw(ctx, c, "tv", iconCx, cy, 24 * k, ic);
                break;
            case BT_DEVICE:
                if (row.device != null && row.device.kind == BluetoothAudioRules.KIND_AUDIO) {
                    Symbols.draw(ctx, c, "speaker", iconCx, cy, 24 * k, ic);
                } else if (row.device != null && row.device.kind == BluetoothAudioRules.KIND_GAMEPAD) {
                    Symbols.draw(ctx, c, "gamepad", iconCx, cy, 24 * k, ic);
                } else {
                    drawBluetoothIcon(c, iconCx, cy, 12 * k, ic);
                }
                break;
            default:
                drawBluetoothIcon(c, iconCx, cy, 12 * k, ic);
                break;
        }

        float textX = btRowRect.left + padX + 46 * k;
        btRowTitlePaint.setColor(Ui.alpha(titleCol, a));
        if (row.cachedSub.isEmpty()) {
            c.drawText(row.cachedTitle, textX, cy + 7 * k, btRowTitlePaint);
        } else {
            c.drawText(row.cachedTitle, textX, cy - 4 * k, btRowTitlePaint);
            btRowSubPaint.setColor(Ui.alpha(subCol, a));
            c.drawText(row.cachedSub, textX, cy + 20 * k, btRowSubPaint);
        }

        float rightCx = btRowRect.right - padX - 10 * k;
        if (row.active) {
            Symbols.draw(ctx, c, "check", rightCx, cy, 22 * k, Ui.alpha(titleCol, a));
        } else if (row.type == BT_DEVICE && row.device != null && row.device.connected) {
            iconFill.setColor(Ui.alpha(btAccent, a));
            c.drawCircle(rightCx, cy, 5 * k, iconFill);
        } else if (row.type == BT_PAIR || row.type == BT_PERMISSION) {
            Symbols.draw(ctx, c, "chevron_right", rightCx, cy, 20 * k, Ui.alpha(subCol, a));
        }
    }

    private void drawTile(Context ctx, Canvas c, int i, boolean focused, float a, float tr,
            boolean hc, boolean opaque, Paint fill, Paint border, Paint shadowDeep, Shadows shadows,
            int ink, int dim) {
        RectF tile = rects[i];
        boolean active = tileActive(i);
        boolean dimmed = tileDimmed(i);
        float ta = dimmed && !focused ? a * 0.50f : a;

        int activeBg = host.tone(QuickSettingsPalette.CYAN_LIGHT, QuickSettingsPalette.CYAN);
        int restBg = host.tone(QuickSettingsPalette.TILE_LIGHT, QuickSettingsPalette.TILE_DARK);
        int fillColor = active ? activeBg : restBg;
        if (focused) {
            fillColor = active
                    ? Ui.blend(activeBg, host.tone(QuickSettingsPalette.INDIGO_TOP, 0xFFFFFFFF), host.tone(0.10f, 0.18f))
                    : host.tone(0xFFFFFFFF, Ui.blend(QuickSettingsPalette.TILE_DARK, 0xFFFFFFFF, 0.14f));
        }

        c.save();
        if (focused) c.scale(1.06f, 1.06f, tile.centerX(), tile.centerY());

        // Cyan glow + drop shadow on focused tile (matching SettingsActivity)
        if (focused) {
            if (!opaque) {
                glowPaint.setColor(Ui.alpha(host.tone(QuickSettingsPalette.CYAN_LIGHT, QuickSettingsPalette.CYAN), 0.28f * a));
                shadows.draw(c, tile, tr, 16 * k, glowPaint);
            }
            tmp.set(tile);
            tmp.offset(0, 8 * k);
            shadowDeep.setColor(Ui.alpha(0xFF000000, host.tone(0.18f, 0.42f) * a));
            shadows.draw(c, tmp, tr, 14 * k, shadowDeep);
        }

        fill.setColor(Ui.alpha(fillColor, ta));
        c.drawRoundRect(tile, tr, tr, fill);

        // Subtle top sheen on active or focused tiles (skipped in high contrast)
        if ((active || focused) && !hc) {
            c.save();
            c.translate(tile.left, tile.top);
            sheenPaint.setAlpha(Math.round(255 * ta));
            tmp.set(0, 0, tile.width(), tile.height());
            c.drawRoundRect(tmp, tr, tr, sheenPaint);
            c.restore();
        }

        if (focused) {
            focusBorderPaint.setStrokeWidth((hc ? 4.0f : 2.5f) * k);
            int focusStroke = host.tone(hc ? QuickSettingsPalette.INDIGO_TOP : QuickSettingsPalette.CYAN_LIGHT,
                    QuickSettingsPalette.CYAN);
            focusBorderPaint.setColor(Ui.alpha(focusStroke, (hc ? 1f : 0.85f) * a));
            c.drawRoundRect(tile, tr, tr, focusBorderPaint);
        } else if (!active) {
            int tileStrokeRgb = host.tone(QuickSettingsPalette.VIOLET, QuickSettingsPalette.LAVENDER_INK);
            float tileStrokeAlpha = host.tone(hc ? 0.35f : 0.20f, hc ? 0.30f : 0.14f);
            border.setColor(Ui.alpha(tileStrokeRgb, tileStrokeAlpha * ta));
            c.drawRoundRect(tile, tr, tr, border);
        }

        // High-contrast monochrome icons: black in light theme, white in dark theme; inverted on active cyan tiles
        int onActive = host.tone(QuickSettingsPalette.INK_DARK, QuickSettingsPalette.INDIGO_TOP);
        int iconColor = active ? onActive : ink;
        int titleColor = active ? onActive : ink;
        int subColor = active ? Ui.alpha(onActive, hc ? 1f : 0.85f) : dim;

        float cx = tile.centerX();
        float icy = tile.top + tile.height() * 0.37f;
        drawTileIcon(ctx, c, i, cx, icy, Ui.alpha(iconColor, ta));

        labelPaint.setColor(Ui.alpha(titleColor, ta));
        String title = cachedTitles[i];
        String sub = cachedSubs[i];
        if (title != null) c.drawText(title, cx, tile.bottom - 34 * k, labelPaint);
        if (sub != null && !sub.isEmpty()) {
            subPaint.setColor(Ui.alpha(subColor, ta));
            c.drawText(sub, cx, tile.bottom - 14 * k, subPaint);
        }
        c.restore();
    }

    private void drawTileIcon(Context ctx, Canvas c, int i, float cx, float cy, int color) {
        float iconPt = TILE_ICON_PT * k;
        switch (i) {
            case T_CLOSE_APPS:
                Symbols.draw(ctx, c, "sparkles", cx, cy, iconPt, color);
                break;
            case T_TV_SETTINGS:
                Symbols.draw(ctx, c, "tv_settings", cx, cy, iconPt, color);
                break;
            case T_KAFE_SETTINGS:
                Symbols.draw(ctx, c, "settings", cx, cy, iconPt, color);
                break;
            case T_AIRPLAY:
                Symbols.draw(ctx, c, "cast", cx, cy, iconPt, color);
                break;
            case T_BLUETOOTH:
                drawBluetoothIcon(c, cx, cy, 15 * k, color);
                break;
            case T_NETWORK:
                if (netState == NET_ETHERNET) drawEthernetIcon(c, cx, cy, 16 * k, color);
                else drawWifiIcon(c, cx, cy, 17 * k, color, netState == NET_OFFLINE);
                break;
            case T_SLEEP:
                Symbols.draw(ctx, c, "bedtime", cx, cy, iconPt, color);
                break;
            case T_THEME:
                Symbols.draw(ctx, c, "light".equals(themeMode) ? "sunny"
                        : "dark".equals(themeMode) ? "clear_night" : "partly_cloudy_day",
                        cx, cy, iconPt, color);
                break;
            case T_ACCESSIBILITY:
                drawAccessibilityIcon(c, cx, cy, 16 * k, color);
                break;
        }
    }

    private void drawAccessibilityIcon(Canvas c, float cx, float cy, float r, int color) {
        iconStroke.setColor(color);
        iconStroke.setStrokeWidth(Math.max(2.2f, 2.6f * k));
        iconFill.setColor(color);
        c.drawCircle(cx, cy, r, iconStroke);
        c.drawCircle(cx, cy - r * 0.44f, r * 0.16f, iconFill);
        c.drawLine(cx - r * 0.52f, cy - r * 0.12f, cx + r * 0.52f, cy - r * 0.12f, iconStroke);
        c.drawLine(cx, cy - r * 0.12f, cx, cy + r * 0.24f, iconStroke);
        c.drawLine(cx, cy + r * 0.24f, cx - r * 0.34f, cy + r * 0.66f, iconStroke);
        c.drawLine(cx, cy + r * 0.24f, cx + r * 0.34f, cy + r * 0.66f, iconStroke);
    }

    private void drawLargeTextIcon(Canvas c, float cx, float cy, float r, int color) {
        iconStroke.setColor(color);
        iconStroke.setStrokeWidth(Math.max(2.2f, 2.6f * k));
        // Large 'A'
        c.drawLine(cx - r * 0.85f, cy + r * 0.65f, cx - r * 0.35f, cy - r * 0.65f, iconStroke);
        c.drawLine(cx - r * 0.35f, cy - r * 0.65f, cx + r * 0.15f, cy + r * 0.65f, iconStroke);
        c.drawLine(cx - r * 0.68f, cy + r * 0.22f, cx - r * 0.02f, cy + r * 0.22f, iconStroke);
        // Smaller 'A'
        c.drawLine(cx + r * 0.28f, cy + r * 0.65f, cx + r * 0.58f, cy - r * 0.12f, iconStroke);
        c.drawLine(cx + r * 0.58f, cy - r * 0.12f, cx + r * 0.88f, cy + r * 0.65f, iconStroke);
        c.drawLine(cx + r * 0.39f, cy + r * 0.36f, cx + r * 0.77f, cy + r * 0.36f, iconStroke);
    }

    private void drawOpacityIcon(Canvas c, float cx, float cy, float r, int color) {
        iconStroke.setColor(color);
        iconStroke.setStrokeWidth(Math.max(2.2f, 2.5f * k));
        iconFill.setColor(color);
        tmp.set(cx - r * 0.85f, cy - r * 0.85f, cx + r * 0.25f, cy + r * 0.25f);
        c.drawRoundRect(tmp, r * 0.22f, r * 0.22f, iconStroke);
        tmp.set(cx - r * 0.25f, cy - r * 0.25f, cx + r * 0.85f, cy + r * 0.85f);
        c.drawRoundRect(tmp, r * 0.22f, r * 0.22f, iconFill);
    }

    private void drawContrastIcon(Canvas c, float cx, float cy, float r, int color) {
        iconStroke.setColor(color);
        iconStroke.setStrokeWidth(Math.max(2.2f, 2.5f * k));
        iconFill.setColor(color);
        c.drawCircle(cx, cy, r * 0.88f, iconStroke);
        tmp.set(cx - r * 0.88f, cy - r * 0.88f, cx + r * 0.88f, cy + r * 0.88f);
        c.drawArc(tmp, -90, 180, true, iconFill);
    }

    private void drawMotionIcon(Canvas c, float cx, float cy, float r, int color) {
        iconStroke.setColor(color);
        iconStroke.setStrokeWidth(Math.max(2.2f, 2.5f * k));
        iconFill.setColor(color);
        c.drawCircle(cx + r * 0.25f, cy, r * 0.56f, iconFill);
        tmp.set(cx - r * 0.82f, cy - r * 0.72f, cx + r * 0.42f, cy + r * 0.72f);
        c.drawArc(tmp, 125, 110, false, iconStroke);
    }

    private void drawWifiIcon(Canvas c, float cx, float cy, float r, int color, boolean offline) {
        iconStroke.setColor(color);
        iconStroke.setStrokeWidth(Math.max(2.6f, 3.2f * k));
        iconFill.setColor(color);
        float by = cy + r * 0.56f;
        c.drawCircle(cx, by, r * 0.16f, iconFill);
        for (int i = 1; i <= 3; i++) {
            float rad = r * (0.39f * i + 0.06f);
            tmp.set(cx - rad, by - rad, cx + rad, by + rad);
            c.drawArc(tmp, -135, 90, false, iconStroke);
        }
        if (offline) {
            c.drawLine(cx - r * 0.78f, cy - r * 0.68f, cx + r * 0.78f, cy + r * 0.68f, iconStroke);
        }
    }

    private void drawEthernetIcon(Canvas c, float cx, float cy, float r, int color) {
        iconStroke.setColor(color);
        iconStroke.setStrokeWidth(Math.max(2.4f, 3.0f * k));
        tmp.set(cx - r * 0.85f, cy - r * 0.7f, cx + r * 0.85f, cy + r * 0.7f);
        c.drawRoundRect(tmp, r * 0.22f, r * 0.22f, iconStroke);
        iconFill.setColor(color);
        float py = cy + r * 0.26f;
        for (int i = -1; i <= 1; i++) {
            c.drawCircle(cx + i * r * 0.36f, py, r * 0.12f, iconFill);
        }
        c.drawLine(cx, cy - r * 0.36f, cx, cy - r * 0.04f, iconStroke);
    }

    private void drawBluetoothIcon(Canvas c, float cx, float cy, float r, int color) {
        iconStroke.setColor(color);
        iconStroke.setStrokeWidth(Math.max(2.6f, 3.2f * k));
        iconPath.reset();
        iconPath.moveTo(cx - r * 0.46f, cy - r * 0.42f);
        iconPath.lineTo(cx + r * 0.48f, cy + r * 0.42f);
        iconPath.lineTo(cx, cy + r * 0.88f);
        iconPath.lineTo(cx, cy - r * 0.88f);
        iconPath.lineTo(cx + r * 0.48f, cy - r * 0.42f);
        iconPath.lineTo(cx - r * 0.46f, cy + r * 0.42f);
        c.drawPath(iconPath, iconStroke);
    }
}
