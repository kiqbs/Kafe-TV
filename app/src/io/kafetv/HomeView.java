package io.kafetv;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ComponentCallbacks2;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.LauncherApps;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.media.tv.TvInputManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.UserHandle;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.Choreographer;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityManager;
import android.view.accessibility.AccessibilityNodeProvider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The home screen, styled after the Apple TV app with the macOS 27 glass:
 *  - at the top left, the "For You" title and the tabs (Continue/Explore, Movies, Shows); at the top right, icon-only
 *    glass buttons (Live TV, HDMI Inputs, Settings), with the focused one's name below it;
 *  - recommendation cards for right now in the selected tab (Recs, from TMDB); the background is the first card's
 *    photo, heavily blurred and almost white (Backdrop); without picks, one of your own photos (Photos) or a gradient;
 *  - at the bottom, the glass shelf with the apps (icons in each brand's color, like the tvOS Dock);
 *  - ↓ on the shelf: everything moves up and the bottom drawer appears (HomeDrawer); ↑ or Back closes it;
 *  - from sunset to sunrise, a night look: dark background, smoked glass and white text.
 * Measurements are in a 1920×1080 space (k = width / 1920). The screen is split into layers so the TV's GPU only
 * redraws what changed.
 */
final class HomeView extends ViewGroup implements Choreographer.FrameCallback, HomeData.Listener, Recs.Listener {
    private static final float MARGIN = 80, CONTENT_R = 1840;
    private static final float SHELF_PAD = 40, TILE_GAP = 48, TILE_RADIUS = 22, PLATTER_RADIUS = 36, FOCUS_GROW = 0.14f;
    private static final float SHIFT = 400;
    static final int SMOKE = 0xFF111113, INK = 0xFF1C1C1E, WHITE = 0xFFF5F5F7;
    static final int L_INK = 0xFF1D1D1F, L_DIM = 0xFF6E6E73, L_FAINT = 0xFF8E8E93;
    private static final long TOAST_MS = 6000, FADE_MS = 800;
    private static final float SHADOW_BLUR = 26, DEEP_BLUR = 30;
    private static final int SKY = 0, HERO = 1, STATUS = 2, PLATTER = 3, TILES = 4, DRAWER = 5, SHEET = 6, TOAST = 7, MENU = 8, QUICK = 9;
    private static final int Z_SHELF = HomeFocusRules.Z_SHELF, Z_DRAWER = HomeFocusRules.Z_DRAWER,
            Z_TOP = HomeFocusRules.Z_TOP, Z_CARDS = HomeFocusRules.Z_CARDS;
    private static final ExecutorService LOADER = Executors.newSingleThreadExecutor();
    /** Dedicated thread for Continue Watching queries so they never wait behind HomeApps / PackageManager scans. */
    private static final ExecutorService WATCH_LOADER = Executors.newSingleThreadExecutor();

    private static final float L_TITLE_BASE = 114, L_TABBAR_TOP = 142, L_TABBAR_H = 68, L_CARDS_TOP = 228, L_CARD_H = 460;
    private static final float L_CARD_GAP = 40, L_BUTTON = 68, L_BUTTON_GAP = 20, L_BUTTON_CY = 90;
    private static final float L_PLATTER_BOTTOM = 1020, L_TILE_H = 126;
    private static final float L_DATE_BASE = 90, L_CLOCK_TOP = 122;
    private static final int MAX_TABS = 4, TOP_SEARCH = MAX_TABS + HomeApps.MAX_TOP;
    private static String[] tabs;
    private static int tabsGeneration = -1;
    private static final String[] TAB_KIND = {null, "movie", "tv"};

    private final Activity activity;

    Activity activity() {
        return activity;
    }

    void onBluetoothPermissionResult() {
        quickPanel.onBluetoothPermissionResult();
    }
    final Scene scene = new Scene();
    private final HomeData data;
    private final Recs recs;
    private final NowPlaying.Watch playing;
    final Click click;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final TvInputManager tvInputs;
    final Spoken spoken = new Spoken(this, new Spoken.Source() {
        @Override public void items(List<Integer> out) { a11yItems(out); }
        @Override public String text(int id) { return a11yText(id); }
        @Override public boolean bounds(int id, Rect out) { return a11yBounds(id, out); }
        @Override public int focused() { return a11yFocused(); }
        @Override public void focus(int id) { a11yFocus(id); }
        @Override public void click(int id) { activate(); }
        @Override public boolean clickable(int id) { return (id - 1) / 1000 != WIDGETS; }
        @Override public boolean holdable(int id) { return a11yHolds(id); }
        @Override public void hold(int id) {
            if (sheet.open) a11yHold();
            else if (canHoldShelf()) a11yHoldShelf();
            else showMenu();
        }
    });
    private final RectF a11yRect = new RectF();
    private final Layer sky, heroLayer, status, platter, tiles, drawerLayer, sheetLayer, toastLayer, menuLayer, quickLayer;
    private final HomeDrawer drawer;
    private final AllAppsSheet sheet;
    private final ContextMenuPanel menuPanel;
    private final QuickSettingsPanel quickPanel;
    private int zone = Z_SHELF;

    // Night look: darker from sunset to sunrise, with a 2 s transition.
    private static final long NIGHT_MS = 2000;
    private boolean nightTarget;
    private float night, nightFrom;     // 0 = day, 1 = night
    private long nightAt;
    private final int[] glassNight = new int[Backdrop.GW * Backdrop.GH], frostNight = new int[Backdrop.FW * Backdrop.FH];
    private final int[] neutralGlassPx = new int[Backdrop.GW * Backdrop.GH], neutralFrostPx = new int[Backdrop.FW * Backdrop.FH];
    private boolean nightPair;
    private Shader nightGradient;

    // Top tabs, corner buttons, and recommendation cards
    private int tab, topIndex, cardIndex;
    private int searchReturnZone = -1, searchReturnIndex = -1;
    private int widgetIndex;
    private List<Recs.Pick> cards = new ArrayList<>();
    private final Spring[] topFocus = new Spring[TOP_SEARCH + 1];
    private final RectF[] topRects = new RectF[TOP_SEARCH + 1];
    private final Spring[] cardFocus = new Spring[Recs.MAX_CARDS];
    private final Spring[] cardOpen = new Spring[Recs.MAX_CARDS];
    private int cardSlots = Recs.MAX_CARDS;
    private final Spring cardScroll = new Spring(0.32f, 0.78f, 0);
    private String topMode = Prefs.TOP_PICKS;
    private List<WatchNext.Item> watching = new ArrayList<>();
    private final WatchArt watchArt;
    private final Set<String> hiddenNow = new HashSet<>();
    private final RectF[] cardRects = new RectF[Recs.MAX_CARDS];
    private final List<HomeApps.Item> lightButtons = new ArrayList<>();

    // Cached card text & shader matrices so settled cards never allocate or recompute in onDraw
    private final Recs.Pick[] fittedCardPick = new Recs.Pick[Recs.MAX_CARDS];
    private final String[] fittedCardMetaSrc = new String[Recs.MAX_CARDS];
    private final String[] fittedCardOverviewSrc = new String[Recs.MAX_CARDS];
    private final int[] fittedCardW = new int[Recs.MAX_CARDS];
    private final String[] fittedCardTitle = new String[Recs.MAX_CARDS];
    private final String[] fittedCardMeta = new String[Recs.MAX_CARDS];
    private final StaticLayout[] fittedCardOverview = new StaticLayout[Recs.MAX_CARDS];
    private static final long CARD_FADE_MS = 220;
    private final long[] cardImgFadeAt = new long[Recs.MAX_CARDS];
    private final String[] cardImgKey = new String[Recs.MAX_CARDS];
    private final boolean[] cardImgWasBlank = new boolean[Recs.MAX_CARDS];
    private float[] sheenW = new float[Recs.MAX_CARDS], sheenH = new float[Recs.MAX_CARDS];

    private Paint lTitle, lHeaderClock, lTab, lTabOn, lCardTitle, lCardMeta, lQuote, lTip, lDate, lClock, lWeather, lWeatherTemp, lClockQuote;
    private TextPaint lCardOverview;
    private Shader lightGradient;
    private final Rect clockInk = new Rect();
    private String weatherTempText = "";

    // Shelf
    private List<HomeApps.Item> shelf = new ArrayList<>();
    private Spring[] tileFocus = new Spring[0];
    private RectF[] tileRects = new RectF[0];
    private final Map<String, Bitmap> crispRest = new HashMap<>(), crispFocused = new HashMap<>();
    private int crispTileW;
    private final RectF platterRect = new RectF();
    private int shelfIndex;
    private int shelfFirst;
    private final int shelfVisible;

    // Moving apps on the shelf
    private static final long HOLD_MS = 500, WIGGLE_MS = 300;
    private static final float LIFT_GROW = 0.08f, WIGGLE_DEG = 1.5f;
    private boolean reordering, reorderAnim, okHeld, holdArmed;
    private int liftIndex = -1;
    private long reorderAt;
    private float wiggle;
    private Spring[] tileSlide = new Spring[0];
    private final Spring moveLift = new Spring(0.3f, 0.72f, 0);
    private final Spring drawerCue = new Spring(0.28f, 0.85f, 1);
    private List<HomeApps.Item> reorderOrigin;
    private final Runnable holdStart = () -> { if (this.okDown && this.holdArmed) hold(); };

    // Background cross-fade
    private static final long CARD_BG_DEBOUNCE_MS = 180;
    private long bgFadeAt;
    private Backdrop bgFrom, bgTo;
    private final int[] frostMix = new int[Backdrop.FW * Backdrop.FH];
    private Recs.Pick lastBackdropPick;
    private boolean cardBgPending;
    private final Runnable cardBackdropSoon = this::applyCardBackdrop;

    // Toasts
    private final ArrayDeque<String> toasts = new ArrayDeque<>();
    private StaticLayout toast;
    private long toastAt;
    private boolean toastOpaqueDrawn;

    // Frames
    private boolean running, tilesDirty, statusDirty, heroDirty, motionDirty = true;
    private boolean drawerWasMoving, idle, drawnOnce, closingApps;
    private volatile boolean watchNeedsRetry;
    private long lastNanos, resumedAt;
    private static final long BURST_MS = 1500;
    private int w, h;
    private float k = 1, s = 1;
    private String clockText = "", dateText = "", shortDateText = "", weatherLine = "";
    private String sleepText = "";
    private long weatherLineAt = -1;
    private int weatherLinePrefs = -1;
    private String weatherLineLanguage = "";
    private long clockMinute = -1;
    private String clockLanguage = "";
    private boolean clock24;
    private boolean okDown, backDown;

    private TextPaint toastPaint;
    private final Paint bitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint imagePaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final Paint shadow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadowDeep = new Paint(Paint.ANTI_ALIAS_FLAG);
    final Shadows shadows = new Shadows();
    private final Matrix imageMatrix = new Matrix();
    private final Paint imageFill = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint focusRing = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sheen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint veil = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tileFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF tmp = new RectF(), cell = new RectF(), screen = new RectF();
    private final TextPaint fitPaint = new TextPaint();
    private static final int DARK_TILE_TOP = 0xFF1C1C1E, DARK_TILE_BOTTOM = 0xFF09090A;
    private LinearGradient tileGlow, darkTileShader;
    private float tileShaderH;
    private LinearGradient[] lightSheens = new LinearGradient[0], lightRims = new LinearGradient[0];
    private android.graphics.ColorFilter veilFilter;
    private float veilAmount = -1;
    private int veilColor;

    /** One layer of the screen. Draws in full-screen coordinates so the glass reads each pixel's real position. */
    private final class Layer extends View {
        private final int kind;

        Layer(Context c, int kind) {
            super(c);
            this.kind = kind;
        }

        @Override protected void onDraw(Canvas c) {
            if (lTitle == null) return;
            c.translate(-getLeft(), -getTop());
            scene.setOffset(0, kind == DRAWER || kind == STATUS ? 0 : getTranslationY());
            shadows.dither = dark() > 0.5f;
            switch (kind) {
                case SKY: drawLightSky(c); break;
                case HERO: drawLightTop(c); break;
                case STATUS: drawLightButtons(c); break;
                case PLATTER: drawPlatter(c); break;
                case TILES: drawTiles(c); break;
                case DRAWER: drawer.draw(c, scene, shadows, shadow, fill, SHADOW_BLUR * s); break;
                case SHEET: sheet.draw(c, shadows, shadow, sheen, veil, border, rim, SHADOW_BLUR * s); break;
                case MENU: menuPanel.draw(c, screen, fill, border, shadowDeep, shadows, DEEP_BLUR * s); break;
                case QUICK: quickPanel.draw(c, screen, fill, border, shadowDeep, shadows, DEEP_BLUR * s); break;
                default: drawToast(c); break;
            }
            scene.setOffset(0, 0);
        }
    }

    private final Runnable reloadSoon = this::reload;
    private static final long APPS_MAX_AGE_MS = 15 * 60_000;
    private final LauncherApps launcherApps;
    private boolean appsStale = true;
    private int appsVersion, appsGeneration;
    private int a11yMask = -1;
    private long appsAt;

    private final TvInputManager.TvInputCallback inputCallback = new TvInputManager.TvInputCallback() {
        @Override public void onInputStateChanged(String inputId, int state) { reloadSoon(); }
        @Override public void onInputAdded(String inputId) { reloadSoon(); }
        @Override public void onInputRemoved(String inputId) { reloadSoon(); }
    };

    private void reloadSoon() {
        handler.removeCallbacks(reloadSoon);
        handler.postDelayed(reloadSoon, 500);
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!running) return;
            wake();
            playing.start();
            data.refreshIfStale();
            recs.refreshIfStale();
            if (watchNeedsRetry) reloadWatching();
            checkNotices();
            checkNight(true);
            updatePicks();
            updateSleep();
            handler.postDelayed(this, 15_000);
        }
    };

    HomeView(Activity a) {
        super(a);
        activity = a;
        data = HomeData.get(a);
        recs = Recs.get(a);
        playing = new NowPlaying.Watch(a, this::onPlaying);
        click = new Click(a);
        shelfVisible = HomeApps.shelfVisible(a);
        tvInputs = (TvInputManager) a.getSystemService(Context.TV_INPUT_SERVICE);
        launcherApps = (LauncherApps) a.getSystemService(Context.LAUNCHER_APPS_SERVICE);
        try {
            if (launcherApps != null) launcherApps.registerCallback(packages, handler);
        } catch (RuntimeException e) {
            AppLog.w("no app-change callback: " + e.getMessage());
        }
        setFocusable(true);
        sky = new Layer(a, SKY);
        heroLayer = new Layer(a, HERO);
        status = new Layer(a, STATUS);
        platter = new Layer(a, PLATTER);
        tiles = new Layer(a, TILES);
        drawerLayer = new Layer(a, DRAWER);
        sheetLayer = new Layer(a, SHEET);
        toastLayer = new Layer(a, TOAST);
        menuLayer = new Layer(a, MENU);
        quickLayer = new Layer(a, QUICK);
        drawer = new HomeDrawer(this, data);
        sheet = new AllAppsSheet(this);
        menuPanel = new ContextMenuPanel(this, menuLayer);
        quickPanel = new QuickSettingsPanel(this, quickLayer);

        for (View v : new View[] {heroLayer, status, platter, tiles, drawerLayer, sheetLayer}) {
            v.setLayerType(Ui.LEGACY ? LAYER_TYPE_NONE : LAYER_TYPE_HARDWARE, null);
        }
        for (View v : new View[] {sky, heroLayer, status, platter, tiles, drawerLayer, sheetLayer, menuLayer, quickLayer, toastLayer}) {
            v.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(v);
        }
        setContentDescription("Kafe TV");
        drawerLayer.setVisibility(INVISIBLE);
        menuLayer.setVisibility(INVISIBLE);
        quickLayer.setVisibility(INVISIBLE);
        sheetLayer.setVisibility(INVISIBLE);
        for (int i = 0; i < topFocus.length; i++) {
            topFocus[i] = new Spring(0.26f, 0.85f, 0);
            topRects[i] = new RectF();
        }
        for (int i = 0; i < Recs.MAX_CARDS; i++) {
            cardFocus[i] = new Spring(0.32f, 0.78f, 0);
            cardOpen[i] = new Spring(0.32f, 0.78f, i == 0 ? 1 : 0);
            cardRects[i] = new RectF();
        }
        topMode = Prefs.topContent();
        if (picksMode()) {
            watching = WatchNext.cached(a);
            if (!watching.isEmpty()) recs.setWatching(watching);
        } else {
            Photos.warmClock(a, data.isNight(System.currentTimeMillis()));
        }
        watchArt = new WatchArt(a, () -> {
            heroDirty = true;
            heroLayer.invalidate();
            wake();
        });
        setLightButtons(HomeApps.topButtons(a));
        checkNight(false);
        setShelf(HomeApps.shelf(a, false));
        setDrawerItems(HomeDrawer.loadItems(a));
    }

    // MARK: - Lifecycle (called by HomeActivity)

    void resume() {
        if (running) return;
        running = true;
        checkNight(false);
        boolean h24 = Prefs.clock24();
        if (h24 != clock24) {
            clock24 = h24;
            clockMinute = -1;
            drawer.invalidateClockFormat();
        }
        int mask = Prefs.accessibilityMask();
        if (mask != a11yMask && w > 0 && h > 0) {
            a11yMask = mask;
            makePaints();
            layoutShelf();
            drawer.layout();
            layoutLight();
            drawer.dirty = sheet.dirty = true;
        }
        long now = SystemClock.uptimeMillis();
        boolean again = resumedAt != 0 && now - resumedAt < BURST_MS;
        resumedAt = now;
        lastNanos = 0;
        if (!Config.LITE) {
            data.addListener(this);
            recs.addListener(this);
            data.refreshIfStale();
            recs.refreshIfStale();
            if (Prefs.calendar()) drawer.calendar.refreshHolidays(getContext(), this::invalidateDrawer);
            AirPlayServer.startIfEnabled(getContext());
            Photos.importInbox(getContext(), ownReady);
        }
        if (tvInputs != null) tvInputs.registerCallback(inputCallback, handler);
        handler.postDelayed(tick, 15_000);
        if (!Config.LITE) playing.start();
        checkNotices();
        hiddenNow.retainAll(Prefs.watchHidden());
        if (!again) reload();
        updatePicks();
        updateSleep();
        if (sheet.openOnResume) {
            sheet.openOnResume = false;
            reset(false);
            openSheet();
        } else if (sheet.open) {
            closeSheet();
        }
        sheet.sheet.snap(sheet.sheet.target);
        motionDirty = true;
        invalidateAll();
        idle = false;
        Choreographer.getInstance().postFrameCallback(this);
        spoken.readAgain();
    }

    void pause() {
        if (!running) return;
        running = false;
        cancelReorder(true);
        handler.removeCallbacks(holdStart);
        okHeld = holdArmed = false;
        menuPanel.close(true);
        quickPanel.close(true);
        Choreographer.getInstance().removeFrameCallback(this);
        handler.removeCallbacks(tick);
        handler.removeCallbacks(reloadSoon);
        handler.removeCallbacks(bars);
        handler.removeCallbacks(cardBackdropSoon);
        cardBgPending = false;
        if (!Config.LITE) {
            playing.stop();
            data.removeListener(this);
            recs.removeListener(this);
        }
        if (tvInputs != null) tvInputs.unregisterCallback(inputCallback);
    }

    void destroy() {
        searchReturnZone = -1;
        searchReturnIndex = -1;
        TmdbSearchDialog.dismissOpen();
        pause();
        try {
            if (launcherApps != null) launcherApps.unregisterCallback(packages);
        } catch (RuntimeException ignored) {
        }
        click.release();
        watchArt.close();
    }

    void trimMemory(int level) {
        shadows.trim();
        watchArt.trim();
        drawer.trim();
        Set<String> keep = new HashSet<>();
        for (HomeApps.Item it : shelf) {
            if (it.key != null) keep.add(it.key);
            if (it.pkg != null) keep.add(it.pkg);
        }
        if (!running && level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            if (!sheet.open) {
                sheet.clearForTrim();
                appsStale = true;
            }
            HomeApps.trim(keep);
        }
    }

    void reset(boolean animated) {
        searchReturnZone = -1;
        searchReturnIndex = -1;
        TmdbSearchDialog.dismissOpen();
        wake();
        cancelReorder(!animated);
        menuPanel.close(!animated);
        quickPanel.close(!animated);
        zone = Z_SHELF;
        shelfIndex = 0;
        cardIndex = 0;
        sheet.open = false;
        drawer.open = false;
        if (animated) {
            sheet.sheet.target = 0;
            drawer.drawer.target = 0;
        } else {
            sheet.sheet.snap(0);
            drawer.drawer.snap(0);
        }
        if (tab != 0) selectTab(0);
        retarget(!animated);
        motionDirty = true;
    }

    boolean isSheetOpen() {
        return sheet.open;
    }

    void onThemeChanged() {
        checkNight(true);
        wake();
    }

    void onSleepChanged() {
        updateSleep();
        status.invalidate();
        wake();
    }

    void onAccessibilityChanged() {
        a11yMask = Prefs.accessibilityMask();
        if (w > 0 && h > 0) {
            makePaints();
            layoutShelf();
            drawer.layout();
            layoutLight();
            heroDirty = statusDirty = tilesDirty = drawer.dirty = sheet.dirty = true;
            sky.invalidate();
            heroLayer.invalidate();
            status.invalidate();
            platter.invalidate();
            tiles.invalidate();
            drawerLayer.invalidate();
            quickLayer.invalidate();
        }
        wake();
    }

    void openItemFromPanel(HomeApps.Item it, RectF r) {
        boolean opened = HomeApps.open(activity, it, this, Math.round(r.left), Math.round(r.top),
                Math.round(r.width()), Math.round(r.height()));
        if (!opened) showToast(Ui.trf("Couldn't open {app}.", "app", it.label));
    }

    private void setLightButtons(List<HomeApps.Item> list) {
        lightButtons.clear();
        lightButtons.addAll(list);
        if (zone == Z_TOP && topIndex != TOP_SEARCH && topIndex >= MAX_TABS + lightButtons.size()) {
            if (!lightButtons.isEmpty()) {
                topIndex = MAX_TABS + lightButtons.size() - 1;
            } else if (picksMode()) {
                topIndex = tabCount() - 1;
                selectTab(topIndex);
            } else {
                zone = Z_SHELF;
            }
            retarget(true);
        }
        layoutLight();
        statusDirty = true;
    }

    private static String[] tabs() {
        if (tabsGeneration != Ui.generation) {
            tabs = new String[] {Ui.tr("Continue"), Ui.tr("Explore"), Ui.tr("Movies"), Ui.tr("Shows")};
            tabsGeneration = Ui.generation;
        }
        return tabs;
    }

    private boolean hasContinueTab() {
        return !watching.isEmpty();
    }

    private int tabCount() {
        return 3;
    }

    private boolean isContinueTab() {
        return hasContinueTab() && tab == 0;
    }

    private String tabLabel(int i) {
        String[] all = tabs();
        return i == 0 ? (hasContinueTab() ? all[0] : all[1]) : all[i + 1];
    }

    private String tabKind(int i) {
        return i >= 0 && i < TAB_KIND.length ? TAB_KIND[i] : null;
    }

    @Override public void onData() {
        wake();
        checkNight(true);
        heroDirty = statusDirty = drawer.dirty = true;
        platter.invalidate();
    }

    @Override public void onRecs() {
        wake();
        updatePicks();
    }

    private void invalidateAll() {
        for (View v : new View[] {sky, heroLayer, status, platter, tiles, drawerLayer}) v.invalidate();
    }

    void invalidateDrawer() {
        drawer.dirty = true;
        drawerLayer.invalidate();
        wake();
    }

    // MARK: - Size and layers

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec), height = MeasureSpec.getSize(heightSpec);
        float kk = width / 1920f;
        measure(sky, width, height);
        measure(heroLayer, width, Math.round(850 * kk));
        measure(status, Math.round(1160 * kk), Math.round(240 * kk));
        measure(platter, width, height - Math.round(750 * kk));
        measure(tiles, width, Math.round(270 * kk));
        measure(drawerLayer, width, Math.round(600 * kk));
        measure(sheetLayer, width, height);
        measure(menuLayer, width, height);
        measure(quickLayer, width, height);
        measure(toastLayer, width, Math.round(220 * kk));
        setMeasuredDimension(width, height);
    }

    private static void measure(View v, int width, int height) {
        v.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int width = r - l, height = b - t;
        float kk = width / 1920f;
        sky.layout(0, 0, width, height);
        place(heroLayer, 0, 0);
        place(status, width - status.getMeasuredWidth(), 0);
        place(platter, 0, Math.round(750 * kk));
        place(tiles, 0, Math.round(790 * kk));
        place(drawerLayer, 0, Math.round(470 * kk));
        sheetLayer.layout(0, 0, width, height);
        menuLayer.layout(0, 0, width, height);
        quickLayer.layout(0, 0, width, height);
        for (View v : new View[] {heroLayer, status, platter, tiles, drawerLayer}) {
            v.setPivotX(width / 2f - v.getLeft());
            v.setPivotY(height / 2f - v.getTop());
        }
        sheetLayer.setPivotX(width / 2f);
        sheetLayer.setPivotY(height / 2f);
        place(toastLayer, 0, 0);
    }

    private static void place(View v, int x, int y) {
        v.layout(x, y, x + v.getMeasuredWidth(), y + v.getMeasuredHeight());
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        w = width;
        h = height;
        k = w / 1920f;
        s = k * Ui.SCALE;
        screen.set(0, 0, w, h);
        scene.setSize(w, h);
        watchArt.setScale(k);
        a11yMask = Prefs.accessibilityMask();
        makePaints();
        clockMinute = -1;
        updateClock();
        Symbols.warm(getContext(), "bell", 26 * s);
        Symbols.warm(getContext(), "bedtime", 21 * s);
        Symbols.warm(getContext(), "chevron_right", 20 * s);
        layoutShelf();
        drawer.layout();
        layoutLight();
        updatePicks();
        if (bgTo == null && bgFadeAt == 0) neutralGlass();
        motionDirty = true;
        wake();
    }

    private void makePaints() {
        float ts = Ui.textScale();
        float titleScale = Prefs.largeText() ? 1.10f : 1f;
        lTitle = Ui.numbers(Ui.displaySemibold, 76 * s * titleScale, L_INK);
        lTitle.setLetterSpacing(0.004f);
        lHeaderClock = Ui.numbers(Ui.medium, 38 * s * ts, L_DIM);
        lTab = Ui.text(Ui.medium, 30 * s * ts, L_DIM);
        lTabOn = Ui.text(Ui.semibold, 30 * s * ts, L_INK);
        lCardTitle = Ui.text(Ui.semibold, 31 * s * ts, L_INK);
        lCardTitle.setLetterSpacing(0.012f);
        lCardMeta = Ui.text(Ui.medium, 24 * s * ts, L_DIM);
        lCardOverview = new TextPaint(Ui.text(Ui.regular, 20 * s * ts, L_DIM));
        lQuote = Ui.numbers(Ui.regular, 21 * s * ts, L_FAINT);
        lTip = Ui.text(Ui.semibold, 25 * s * ts, L_INK);
        lTip.setTextAlign(Paint.Align.CENTER);
        focusRing.setStyle(Paint.Style.STROKE);
        focusRing.setStrokeWidth((Ui.highContrast() ? 6.0f : 3.5f) * s);
        lDate = Ui.numbers(Ui.displaySemibold, 34 * s * ts, 0xEBFFFFFF);
        lClock = Ui.numbers(Ui.displaySemibold, 200 * s, 0xFFFFFFFF);
        lWeatherTemp = Ui.numbers(Ui.displaySemibold, 34 * s * ts, 0xFFFFFFFF);
        lWeather = Ui.numbers(Ui.displayMedium, 32 * s * ts, 0xD9FFFFFF);
        lClockQuote = Ui.numbers(Ui.displayMedium, 28 * s * ts, 0xC7FFFFFF);
        for (Paint p : new Paint[] {lDate, lClock, lWeatherTemp, lWeather, lClockQuote}) {
            p.setShadowLayer(18 * s, 0, 2 * s, 0x66000000);
        }
        lightGradient = null;
        nightGradient = null;
        java.util.Arrays.fill(fittedCardPick, null);
        java.util.Arrays.fill(sheenW, 0);
        toastPaint = new TextPaint(Ui.text(Ui.medium, 26 * s * ts, 0xF2FFFFFF));
        drawer.makePaints(k, s);
        sheet.makePaints(w, h, s);
        menuPanel.makePaints(w, h, s);
        quickPanel.makePaints(w, h, k, s);
        shadow.setMaskFilter(new BlurMaskFilter(SHADOW_BLUR * s, BlurMaskFilter.Blur.NORMAL));
        shadowDeep.setMaskFilter(new BlurMaskFilter(DEEP_BLUR * s, BlurMaskFilter.Blur.NORMAL));
        border.setStyle(Paint.Style.STROKE);
        border.setStrokeWidth(2 * s);
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(2.5f * s);
        onPlaying();
    }

    // MARK: - Frames: 60 per second only while springs or fades move; sleeps until next event when still

    @Override public void doFrame(long frameTimeNanos) {
        if (!running) return;
        float dt = lastNanos == 0 ? 1 / 60f : Math.min(0.05f, (frameTimeNanos - lastNanos) / 1e9f);
        lastNanos = frameTimeNanos;
        long up = SystemClock.uptimeMillis();

        settleWhileSliding();
        boolean tilesMoving = step(tileFocus, dt);
        if (reorderAnim) tilesMoving |= stepReorder(dt, up);
        boolean topMoving = step(topFocus, dt), cardsMoving = step(cardFocus, dt) | step(cardOpen, dt) | cardScroll.step(dt);
        boolean cardFading = tickCardFades(up);
        if (topMoving) status.invalidate();
        boolean heroMoving = topMoving | cardsMoving | cardFading;
        boolean drawerItemsMoving = step(drawer.focus, dt);
        boolean gridMoving = sheet.step(dt);
        boolean drawerMoving = drawer.drawer.step(dt);
        boolean sheetMoving = sheet.sheet.step(dt);
        boolean cueMoving = drawerCue.step(dt);
        boolean toastFading = tickToast(up);
        boolean bgFading = tickBackgroundFade(up);
        boolean nightMoving = tickNight(up);
        boolean menuMoving = menuPanel.step(dt, nightMoving);
        boolean quickMoving = quickPanel.step(dt, nightMoving);

        boolean drawerStep = drawerMoving || drawerWasMoving;
        if (drawerStep || sheetMoving || motionDirty) updateMotion();
        if (tilesMoving || tilesDirty) tiles.invalidate();
        if (statusDirty || bgFading) status.invalidate();
        if (heroMoving || heroDirty) heroLayer.invalidate();
        if (drawerItemsMoving || drawer.dirty || bgFading) drawerLayer.invalidate();
        if (gridMoving || sheetMoving || sheet.dirty || ((bgFading || nightMoving) && (sheet.open || sheet.sheet.value > 0.001f))) {
            sheetLayer.invalidate();
        }
        if (drawerStep || bgFading) sky.invalidate();
        if (bgFading || drawerStep || cueMoving || reorderAnim) platter.invalidate();
        drawerWasMoving = drawerMoving;
        tilesDirty = statusDirty = heroDirty = drawer.dirty = sheet.dirty = motionDirty = false;
        if (updateClock()) {
            status.invalidate();
            heroLayer.invalidate();
            quickPanel.onMinuteTick();
        }

        boolean busy = tilesMoving || heroMoving || drawerItemsMoving || gridMoving || drawerMoving || cueMoving
                || menuMoving || quickMoving || sheetMoving || toastFading || bgFading || nightMoving || !toasts.isEmpty();
        idle = !busy;
        if (busy) {
            Choreographer.getInstance().postFrameCallback(this);
        } else {
            long nextMinute = 60_000L - (System.currentTimeMillis() % 60_000L) + 50L;
            long delay = toast != null
                    ? Math.max(16L, Math.min(nextMinute, (TOAST_MS - 450L) - (up - toastAt)))
                    : nextMinute;
            Choreographer.getInstance().postFrameCallbackDelayed(this, delay);
        }
    }

    void wake() {
        if (!running || !idle) return;
        idle = false;
        lastNanos = 0;
        Choreographer.getInstance().removeFrameCallback(this);
        Choreographer.getInstance().postFrameCallback(this);
    }

    private static boolean step(Spring[] springs, float dt) {
        boolean moving = false;
        for (Spring s : springs) moving |= s.step(dt);
        return moving;
    }

    /** Drawer and sheet: the layers' positions and opacity (without redrawing their content). */
    private void updateMotion() {
        float d = drawer.drawer.value, dc = Ui.clamp(d), s = Ui.clamp(sheet.sheet.value);
        float home = 1 - s, top = home * (1 - Ui.smoothstep(0, 0.32f, dc));
        float shift = SHIFT * k;
        float lift = -d * shift;
        float homeScale = 1f - 0.04f * s;
        scaleView(heroLayer, homeScale);
        scaleView(status, homeScale);
        scaleView(platter, homeScale);
        scaleView(tiles, homeScale);
        scaleView(drawerLayer, homeScale);
        show(heroLayer, top, lift);
        show(status, top, lift);
        show(platter, home, lift);
        show(tiles, home, lift);
        float da = home * Ui.smoothstep(0.1f, 0.6f, dc);
        drawerLayer.setTranslationY((1 - d) * shift);
        drawerLayer.setAlpha(da);
        drawerLayer.setVisibility(da > 0.002f ? VISIBLE : INVISIBLE);
        sheetLayer.setVisibility(s > 0.001f || sheet.open ? VISIBLE : INVISIBLE);
        sheetLayer.setAlpha(Ui.smoothstep(0f, 0.85f, s));
    }

    private static void scaleView(View v, float scale) {
        v.setScaleX(scale);
        v.setScaleY(scale);
    }

    private void settleWhileSliding() {
        if (drawer.drawer.settled()) return;
        if (settle(drawer.focus)) drawer.dirty = true;
        if (settle(cardFocus) | settle(topFocus)) heroDirty = statusDirty = true;
    }

    private static boolean settle(Spring[] springs) {
        boolean moved = false;
        for (Spring s : springs) {
            if (s.settled()) continue;
            s.snap(s.target);
            moved = true;
        }
        return moved;
    }

    private static void show(View v, float alpha, float translationY) {
        v.setAlpha(alpha);
        v.setTranslationY(translationY);
        v.setVisibility(alpha > 0.002f ? VISIBLE : INVISIBLE);
    }

    private void updateSleep() {
        boolean here = Prefs.sleepShown() && !android.provider.Settings.canDrawOverlays(getContext());
        int left = here ? SleepTimer.minutesLeft(getContext()) : 0;
        String text = left == 0 ? "" : Ui.trf("Off in {time}", "time", SleepTimer.duration(left));
        if (text.equals(sleepText)) return;
        sleepText = text;
        statusDirty = true;
    }

    private boolean updateClock() {
        long now = System.currentTimeMillis();
        long minute = now / 60_000;
        if ((minute == clockMinute && Ui.language.equals(clockLanguage)) || lHeaderClock == null) return false;
        clockMinute = minute;
        clockLanguage = Ui.language;
        clockText = Ui.clock(now);
        dateText = Ui.date(now);
        shortDateText = Ui.shortDate(now);
        return true;
    }

    // MARK: - Recommendations & background

    private void updatePicks() {
        if (lTitle == null) return;
        updateCards();
    }

    private static boolean samePicks(List<Recs.Pick> a, List<Recs.Pick> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            Recs.Pick x = a.get(i), y = b.get(i);
            if (!Recs.key(x).equals(Recs.key(y))
                    || !Objects.equals(x.title, y.title)
                    || !Objects.equals(x.backdrop, y.backdrop)
                    || !Objects.equals(x.meta, y.meta)
                    || !Objects.equals(x.overview, y.overview)
                    || (x.watch == null) != (y.watch == null)) return false;
            if (x.watch != null && (!x.watch.pkg.equals(y.watch.pkg)
                    || !Objects.equals(x.watch.intent, y.watch.intent))) return false;
        }
        return true;
    }

    private void showBackdrop(Backdrop b) {
        if (b == bgTo) return;
        long up = SystemClock.uptimeMillis();
        if (bgFadeAt == 0 || fadeEase(bgFadeAt, up) >= 0.5f) bgFrom = bgTo;
        bgTo = b;
        bgFadeAt = (bgFrom == null && b != null && (b.photo || !drawnOnce)) ? 0 : up;
        nightPair = false;
        if (sheet.open || sheet.sheet.value > 0.001f) sheet.dirty = true;
        if (b == null || glassOf(b) == null) return;
        if (bgFrom == null || glassOf(bgFrom) == null) {
            scene.setFrost(frostOf(b));
            scene.setGlassImage(glassOf(b));
        } else {
            scene.setGlassImages(glassOf(bgFrom), glassOf(b));
        }
    }

    private int[] glassOf(Backdrop b) {
        if (b.nightGlass == null || night <= 0.001f) return b.lightGlass;
        if (night >= 0.999f) return b.nightGlass;
        if (b != bgTo) return night < 0.5f ? b.lightGlass : b.nightGlass;
        for (int i = 0; i < glassNight.length; i++) glassNight[i] = mix(b.lightGlass[i], b.nightGlass[i], night);
        return glassNight;
    }

    private void neutralGlass() {
        if (!scene.shaded()) {
            scene.clearFrost();
            scene.clearGlass();
            nightPair = false;
            return;
        }
        int plain = Ui.blend(0xFFEBEBF0, 0xFF141416, dark());
        java.util.Arrays.fill(neutralFrostPx, plain);
        java.util.Arrays.fill(neutralGlassPx, plain);
        scene.setFrost(neutralFrostPx);
        scene.setGlassImage(neutralGlassPx);
        nightPair = false;
    }

    private int[] frostOf(Backdrop b) {
        if (b.nightFrost == null || night <= 0.001f) return b.frost;
        if (night >= 0.999f) return b.nightFrost;
        if (b != bgTo) return night < 0.5f ? b.frost : b.nightFrost;
        for (int i = 0; i < frostNight.length; i++) frostNight[i] = mix(b.frost[i], b.nightFrost[i], night);
        return frostNight;
    }

    // MARK: - Night look

    private void checkNight(boolean animate) {
        boolean want = data.isNight(System.currentTimeMillis());
        if (want == nightTarget) return;
        nightTarget = want;
        if (animate && running) {
            nightFrom = night;
            nightAt = SystemClock.uptimeMillis();
        } else {
            night = want ? 1 : 0;
            nightAt = 0;
            nightChanged();
        }
        if (clockMode() && !Photos.on(getContext())) {
            Backdrop b = Photos.clockBackdrop(getContext(), nightTarget, ownReady);
            if (b != null && b != bgTo) {
                showBackdrop(b);
                wake();
                sky.invalidate();
                platter.invalidate();
            }
        }
    }

    private boolean tickNight(long up) {
        if (nightAt == 0) return false;
        float to = nightTarget ? 1 : 0;
        float t = Ui.reduceMotion() ? 1f : Ui.clamp((up - nightAt) / (float) NIGHT_MS);
        night = nightFrom + (to - nightFrom) * t * t * (3 - 2 * t);
        if (t >= 1) {
            night = to;
            nightAt = 0;
        }
        nightChanged();
        return true;
    }

    private void nightChanged() {
        if (bgFadeAt == 0 && bgTo != null && bgTo.lightGlass != null) {
            scene.setFrost(frostOf(bgTo));
            if (nightAt != 0 && bgTo.nightGlass != null) {
                if (!nightPair) {
                    scene.setGlassImages(bgTo.lightGlass, bgTo.nightGlass);
                    nightPair = true;
                }
                scene.setGlassMix(night);
            } else {
                scene.setGlassImage(glassOf(bgTo));
                nightPair = false;
            }
        } else if (bgFadeAt == 0 && bgTo == null) {
            neutralGlass();
        }
        heroDirty = statusDirty = tilesDirty = drawer.dirty = true;
        sky.invalidate();
        platter.invalidate();
    }

    float dark() {
        return clockMode() ? 1f : night;
    }

    int tone(int onLight, int onDark) {
        return Ui.blend(onLight, onDark, dark());
    }

    float tone(float onLight, float onDark) {
        return onLight + (onDark - onLight) * dark();
    }

    private void applyTone() {
        boolean hc = Ui.highContrast();
        lTitle.setColor(tone(L_INK, WHITE));
        lHeaderClock.setColor(tone(hc ? L_INK : L_DIM, hc ? 0xE6FFFFFF : 0xFF98989D));
        lTab.setColor(tone(hc ? L_INK : L_DIM, hc ? 0xD9FFFFFF : 0xFF8E8E93));
        lTabOn.setColor(tone(L_INK, WHITE));
        lCardTitle.setColor(tone(L_INK, WHITE));
        lCardMeta.setColor(tone(hc ? L_INK : L_DIM, hc ? 0xE6FFFFFF : 0xFF98989D));
        lCardOverview.setColor(tone(hc ? L_INK : L_DIM, hc ? 0xF0FFFFFF : 0xFFB0B0B6));
        lQuote.setColor(tone(hc ? L_INK : L_FAINT, hc ? 0xE6FFFFFF : 0xB8FFFFFF));
        lTip.setColor(tone(L_INK, WHITE));
        lDate.setColor(Ui.boostAlpha(0xEBFFFFFF, 0xFF));
        lClock.setColor(0xFFFFFFFF);
        lWeatherTemp.setColor(0xFFFFFFFF);
        lWeather.setColor(Ui.boostAlpha(0xD9FFFFFF, 0xF5));
        lClockQuote.setColor(Ui.boostAlpha(0xC7FFFFFF, 0xF0));
    }

    private boolean tickBackgroundFade(long up) {
        if (bgFadeAt == 0) return false;
        float e = Ui.reduceMotion() ? 1f : fadeEase(bgFadeAt, up);
        if (bgTo != null && bgFrom != null && glassOf(bgFrom) != null && glassOf(bgTo) != null) {
            if (drawerLayer.getVisibility() == VISIBLE || toast != null) {
                int[] from = frostOf(bgFrom), to = frostOf(bgTo);
                for (int i = 0; i < frostMix.length; i++) frostMix[i] = mix(from[i], to[i], e);
                scene.setFrost(frostMix);
            }
            scene.setGlassMix(e);
        }
        if (e >= 1) {
            bgFadeAt = 0;
            bgFrom = null;
            if (bgTo == null) {
                neutralGlass();
            } else {
                scene.setFrost(frostOf(bgTo));
                if (glassOf(bgTo) != null) scene.setGlassImage(glassOf(bgTo));
            }
        }
        return true;
    }

    private boolean tickCardFades(long up) {
        boolean active = false;
        for (int i = 0; i < cardImgFadeAt.length; i++) {
            long start = cardImgFadeAt[i];
            if (start == 0) continue;
            if (Ui.reduceMotion() || up - start >= CARD_FADE_MS) {
                cardImgFadeAt[i] = 0;
            }
            active = true;
        }
        return active;
    }

    private static float fadeEase(long start, long up) {
        return Ui.smoothstep(0, FADE_MS, up - start);
    }

    private static int mix(int a, int b, float f) {
        int r = Math.round(((a >> 16) & 255) * (1 - f) + ((b >> 16) & 255) * f);
        int g = Math.round(((a >> 8) & 255) * (1 - f) + ((b >> 8) & 255) * f);
        int bl = Math.round((a & 255) * (1 - f) + (b & 255) * f);
        return 0xFF000000 | (r << 16) | (g << 8) | bl;
    }

    private android.graphics.ColorFilter veil(float amount, int color) {
        if (amount <= 0.002f) return null;
        amount = Math.round(amount * 255) / 255f;
        if (amount == veilAmount && color == veilColor) return veilFilter;
        veilAmount = amount;
        veilColor = color;
        float keep = 1 - amount;
        return veilFilter = new android.graphics.ColorMatrixColorFilter(new float[] {
            keep, 0, 0, 0, ((color >> 16) & 255) * amount,
            0, keep, 0, 0, ((color >> 8) & 255) * amount,
            0, 0, keep, 0, (color & 255) * amount,
            0, 0, 0, 1, 0});
    }

    private void drawImage(Canvas c, Bitmap image, float alpha) {
        if (image == null || alpha <= 0.004f) return;
        imagePaint.setAlpha(Math.round(255 * Math.min(1, alpha)));
        c.drawBitmap(image, null, screen, imagePaint);
    }

    // MARK: - Shelf & Now Playing

    private void setShelf(List<HomeApps.Item> list) {
        wake();
        cancelReorder(true);
        boolean same = list.size() == shelf.size();
        for (int i = 0; same && i < list.size(); i++) same = list.get(i).key.equals(shelf.get(i).key);
        shelf = list;
        if (!same || tileFocus.length != list.size()) {
            tileFocus = new Spring[list.size()];
            tileSlide = new Spring[list.size()];
            tileRects = new RectF[list.size()];
            for (int i = 0; i < tileFocus.length; i++) {
                tileFocus[i] = new Spring(0.34f, 0.74f, 0);
                tileSlide[i] = new Spring(0.32f, 0.86f, 0);
                tileRects[i] = new RectF();
            }
            shelfIndex = Math.min(shelfIndex, Math.max(0, list.size() - 1));
            retarget(true);
            layoutShelf();
        }
        tilesDirty = true;
        platter.invalidate();
    }

    private void layoutShelf() {
        int n = Math.min(shelf.size(), shelfVisible);
        float pad = SHELF_PAD * s, gap = TILE_GAP * s;
        float full = (CONTENT_R - MARGIN) * k;
        float tw = Math.min(L_TILE_H * 16f / 9 * s, (full - Math.max(0, n - 1) * gap) / Math.max(1, n));
        float th = tw * 9f / 16;
        float width = n * tw + Math.max(0, n - 1) * gap, left = (w - width) / 2f;
        float top = L_PLATTER_BOTTOM * k - th - 2 * pad;
        platterRect.set(left - pad, top, left + width + pad, top + th + 2 * pad);
        snap(platterRect);
        shelfFirst = Math.max(0, Math.min(shelfFirst, shelf.size() - n));
        float x = left - shelfFirst * (tw + gap), y = top + pad;
        for (int i = 0; i < shelf.size(); i++) {
            tileRects[i].set(x, y, x + tw, y + th);
            snap(tileRects[i]);
            x += tw + gap;
        }
        int roundedW = tileRects.length == 0 ? 0 : Math.round(tileRects[0].width());
        if (roundedW != crispTileW) {
            crispTileW = roundedW;
            crispRest.clear();
            crispFocused.clear();
        }
    }

    private void revealShelf(boolean snap) {
        int n = Math.min(shelf.size(), shelfVisible);
        int first = Math.max(0, Math.min(Math.max(shelfFirst, shelfIndex - n + 1), Math.min(shelfIndex, shelf.size() - n)));
        if (first == shelfFirst || tileRects.length == 0) return;
        float dx = (shelfFirst - first) * (tileRects[0].width() + TILE_GAP * s);
        for (int i = 0; i < tileRects.length; i++) {
            tileRects[i].offset(dx, 0);
            if (!snap && i < tileSlide.length) tileSlide[i].value -= dx;
        }
        shelfFirst = first;
        tilesDirty = true;
        if (snap) return;
        reorderAnim = true;
        wake();
    }

    private void drawPlatter(Canvas c) {
        if (shelf.isEmpty()) return;
        float radius = PLATTER_RADIUS * s;
        tmp.set(platterRect);
        tmp.offset(0, tone(12, 16) * s);
        shadow.setColor(tone(0x0F000000, 0x47000000));
        shadows.draw(c, tmp, radius, SHADOW_BLUR * s, shadow);
        scene.liquid(c, platterRect, radius, tone(0xFFFFFFFF, SMOKE), tone(0.42f, 0.12f), tone(0.03f, 0.08f),
                tone(30, 34) * s, tone(22, 28) * s, tone(0.65f, 0.95f), 1);
        drawDrawerCue(c);
    }

    private void drawDrawerCue(Canvas c) {
        if (drawer.items.isEmpty()) return;
        float cueFocus = 0.40f + 0.60f * Ui.clamp(drawerCue.value);
        float drawerFade = 1 - Ui.smoothstep(0f, 0.25f, Ui.clamp(drawer.drawer.value));
        float liftFade = 1 - Ui.clamp(moveLift.value);
        float alpha = cueFocus * drawerFade * liftFade;
        if (alpha <= 0.004f) return;
        float pw = 68 * s, ph = 28 * s, r = ph * 0.42f;
        float cy = (platterRect.bottom + h) / 2f;
        cell.set(w / 2f - pw / 2f, cy - ph / 2f, w / 2f + pw / 2f, cy + ph / 2f);
        snap(cell);
        tmp.set(cell);
        tmp.offset(0, 4 * s);
        shadow.setColor(Ui.alpha(0xFF000000, tone(0.10f, 0.28f) * alpha));
        shadows.draw(c, tmp, r, SHADOW_BLUR * s, shadow);
        scene.liquid(c, cell, r, tone(0xFFFFFFFF, SMOKE), tone(0.48f, 0.36f), tone(0.02f, 0.03f),
                10 * s, 6 * s, tone(0.6f, 0.5f), alpha);
        int ink = Ui.alpha(tone(L_INK, WHITE), 0.85f * alpha);
        c.save();
        c.rotate(90, cell.centerX(), cell.centerY());
        Symbols.draw(getContext(), c, "chevron_right", cell.centerX(), cell.centerY(), 20 * s, ink);
        c.restore();
    }

    private String playingTab, playingClock;
    private float playingTabWidth, playingTabCap, playingClockCap;
    private final RectF barRect = new RectF();
    private static final long BAR_FRAME_MS = 100, BARS_BOUNCE_MS = 3000;
    private long barsUntil;
    private String shownTitle;
    private final Runnable bars = new Runnable() {
        @Override public void run() {
            if (!running || playingTab == null) return;
            heroDirty = true;
            wake();
            if (SystemClock.uptimeMillis() < barsUntil) handler.postDelayed(this, BAR_FRAME_MS);
        }
    };

    private void bounceBars() {
        handler.removeCallbacks(bars);
        if (playingTab == null) return;
        barsUntil = SystemClock.uptimeMillis() + BARS_BOUNCE_MS;
        handler.post(bars);
    }

    private void onPlaying() {
        fitPlaying();
        heroDirty = true;
        wake();
        String title = playing.title, now = playing.text;
        if (title != null && now != null && running && playingTab != null && !title.equals(shownTitle)) {
            shownTitle = title;
            bounceBars();
            if (readerOn()) announceForAccessibility(Ui.trf("Now playing: {what}", "what", now.replace(" · ", ", ")));
        }
    }

    private boolean readerOn() {
        AccessibilityManager am = getContext().getSystemService(AccessibilityManager.class);
        return am != null && am.isEnabled()
                && !am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_SPOKEN).isEmpty();
    }

    private void fitPlaying() {
        String now = playing.text;
        if (now == null || lQuote == null) {
            playingTab = playingClock = null;
            return;
        }
        fitPaint.set(lQuote);
        playingTab = TextUtils.ellipsize(now, fitPaint, 640 * k, TextUtils.TruncateAt.END).toString();
        playingTabWidth = lQuote.measureText(playingTab);
        playingTabCap = Ui.cap(lQuote);
        playingClockCap = Ui.cap(lClockQuote);
        fitPaint.set(lClockQuote);
        playingClock = TextUtils.ellipsize(now, fitPaint, (CONTENT_R - MARGIN - 60) * k, TextUtils.TruncateAt.END).toString();
    }

    private void drawNowPlaying(Canvas c) {
        boolean clock = clockMode();
        float right = CONTENT_R * k;
        applyTone();
        Paint text = clock ? lClockQuote : lQuote;
        float fade = 1;
        for (int i = MAX_TABS; i < MAX_TABS + lightButtons.size() && !clock; i++) fade = Math.min(fade, 1 - Ui.clamp(topFocus[i].value));
        if (fade <= 0.01f) return;
        int textColor = text.getColor();
        text.setColor(Ui.alpha(textColor, fade));
        String line = clock ? playingClock : playingTab;
        if (line != null) {
            float cap = clock ? playingClockCap : playingTabCap, gap = cap * 0.6f;
            float base = clock ? (L_CLOCK_TOP * k + 265 * s) : L_TABBAR_TOP * k + (L_TABBAR_H * s) / 2 + cap / 2;
            float x = clock ? MARGIN * k : right - playingTabWidth - gap - NowPlaying.barsWidth(cap);
            NowPlaying.drawBars(c, x, base, cap, text, SystemClock.uptimeMillis() < barsUntil, barRect);
            c.drawText(line, x + NowPlaying.barsWidth(cap) + gap, base, text);
        }
        text.setColor(textColor);
    }

    private void drawTiles(Canvas c) {
        int top = -1;
        float most = 0.02f;
        for (int i = 0; i < shelf.size(); i++) {
            if (tileFocus[i].value > most) {
                most = tileFocus[i].value;
                top = i;
            }
        }
        if (liftIndex >= 0 && liftIndex < shelf.size() && moveLift.value > 0.02f) top = liftIndex;
        int last = Math.min(shelf.size(), shelfFirst + shelfVisible);
        boolean scrolls = shelf.size() > shelfVisible;
        if (scrolls) {
            c.save();
            c.clipRect(platterRect.left, 0, platterRect.right, h);
        }
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < shelf.size(); i++) {
                if ((pass == 0) == (i == top)) continue;
                float dx = i < tileSlide.length ? tileSlide[i].value : 0;
                if (tileRects[i].right + dx <= platterRect.left || tileRects[i].left + dx >= platterRect.right) continue;
                float angle = i == liftIndex ? wiggle * moveLift.value : 0;
                if (dx == 0 && angle == 0) {
                    drawShelfTile(c, i);
                    continue;
                }
                c.save();
                c.translate(dx, 0);
                c.rotate(angle, tileRects[i].centerX(), tileRects[i].centerY());
                drawShelfTile(c, i);
                c.restore();
            }
        }
        if (scrolls) c.restore();
        float cy = platterRect.centerY(), size = 28 * s, inset = 14 * s;
        int ink = tone(0x99000000, 0xCCFFFFFF);
        if (last < shelf.size()) Symbols.draw(getContext(), c, "chevron_right", platterRect.right - inset, cy, size, ink);
        if (shelfFirst > 0) {
            c.save();
            c.scale(-1, 1, platterRect.left + inset, cy);
            Symbols.draw(getContext(), c, "chevron_right", platterRect.left + inset, cy, size, ink);
            c.restore();
        }
    }

    private void drawShelfTile(Canvas c, int i) {
        HomeApps.Item it = shelf.get(i);
        float l = i == liftIndex ? Math.max(0, moveLift.value) : 0;
        float f = tileFocus[i].value, fc = Ui.clamp(f), sc = 1 + FOCUS_GROW * f + LIFT_GROW * l;
        RectF base = tileRects[i];
        float bw = base.width(), bh = base.height(), r0 = TILE_RADIUS * s;
        float cx = base.centerX(), cy = base.centerY();
        cell.set(cx - bw * sc / 2, cy - bh * sc / 2, cx + bw * sc / 2, cy + bh * sc / 2);
        float r = r0 * sc;
        c.save();
        c.translate(cx, cy);
        c.scale(sc, sc);
        tmp.set(-bw / 2, -bh / 2, bw / 2, bh / 2);
        tmp.offset(0, (4 + 14 * f + 6 * l) * s);
        shadowDeep.setColor(Ui.alpha(0xFF000000, tone(0.14f, 0.3f) + tone(0.18f, 0.3f) * fc + 0.14f * Ui.clamp(l)));
        shadows.draw(c, tmp, r0, DEEP_BLUR * s, shadowDeep);
        c.restore();
        float darkTile = night;
        if (it.logo != null && (darkTileShader == null || tileShaderH != bh)) {
            tileShaderH = bh;
            tileGlow = new LinearGradient(0, -bh / 2, 0, 0, 0x14FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP);
            darkTileShader = new LinearGradient(0, -bh / 2, 0, bh / 2, DARK_TILE_TOP, DARK_TILE_BOTTOM, Shader.TileMode.CLAMP);
        }
        if (it.tile != null && (it.logo == null || darkTile < 0.999f)) {
            roundImage(c, it.tile, it.tileShader, cell, r);
        }
        if (it.logo != null && (it.tile == null || darkTile > 0.001f)) {
            float alpha = it.tile == null ? 1f : darkTile;
            c.save();
            c.translate(cx, cy);
            c.scale(sc, sc);
            tmp.set(-bw / 2, -bh / 2, bw / 2, bh / 2);
            tileFill.setShader(darkTileShader);
            tileFill.setAlpha(alpha >= 0.999f ? 255 : Math.round(255 * alpha));
            c.drawRoundRect(tmp, r0, r0, tileFill);
            if (fc > 0.01f) {
                tileFill.setShader(tileGlow);
                tileFill.setAlpha(Math.round(255 * fc * alpha));
                c.drawRoundRect(tmp, r0, r0, tileFill);
            }
            tileFill.setAlpha(255);
            tileFill.setShader(null);
            c.restore();
            drawLogo(c, it, cell, sc, alpha);
        }
        if (fc > 0.01f) {
            boolean hc = Ui.highContrast();
            focusRing.setColor(Ui.alpha(hc ? tone(L_INK, 0xFFFFFFFF) : 0xFFFFFFFF, (hc ? 1f : 0.95f) * fc));
            float g = (hc ? 3f : 2f) * s;
            tmp.set(cell.left - g, cell.top - g, cell.right + g, cell.bottom + g);
            c.drawRoundRect(tmp, r + g, r + g, focusRing);
        }
    }

    void roundImage(Canvas c, Bitmap image, BitmapShader shader, RectF cell, float r) {
        float sx = cell.width() / image.getWidth(), sy = cell.height() / image.getHeight();
        c.save();
        c.translate(cell.left, cell.top);
        c.scale(sx, sy);
        imageFill.setShader(shader);
        c.drawRoundRect(0, 0, image.getWidth(), image.getHeight(), r / sx, r / sy, imageFill);
        imageFill.setShader(null);
        c.restore();
    }

    private void coverImage(Canvas c, Bitmap image, BitmapShader shader, RectF cell, float r, float alpha) {
        float iw = image.getWidth(), ih = image.getHeight();
        float cw = cell.width(), ch = cell.height();
        float scale = Math.max(cw / iw, ch / ih);
        float sw = cw / scale, sh = ch / scale;
        float sl = (iw - sw) / 2, st = (ih - sh) / 2;
        c.save();
        c.translate(cell.left, cell.top);
        c.scale(scale, scale);
        c.translate(-sl, -st);
        imageFill.setShader(shader);
        imageFill.setAlpha(Math.round(255 * alpha));
        float rr = r / scale;
        c.drawRoundRect(sl, st, sl + sw, st + sh, rr, rr, imageFill);
        imageFill.setAlpha(255);
        imageFill.setShader(null);
        c.restore();
    }

    private void drawLogo(Canvas c, HomeApps.Item it, RectF box, float s, float alpha) {
        boolean rest = s < 1 + FOCUS_GROW / 2;
        Bitmap logo = crispLogo(it, rest);
        if (logo == null) return;
        float scale = rest ? s : s / (1 + FOCUS_GROW);
        float dw = logo.getWidth() * scale, dh = logo.getHeight() * scale;
        float left = box.centerX() - dw / 2, top = box.centerY() - dh / 2;
        if (rest ? Math.abs(scale - 1) < 0.002f : scale > 0.998f) {
            left = Math.round(left);
            top = Math.round(top);
        }
        tmp.set(left, top, left + dw, top + dh);
        bitmapPaint.setAlpha(alpha >= 0.999f ? 255 : Math.round(255 * alpha));
        c.drawBitmap(logo, null, tmp, bitmapPaint);
        bitmapPaint.setAlpha(255);
    }

    private Bitmap crispLogo(HomeApps.Item it, boolean rest) {
        Bitmap src = it.logo;
        if (src == null || tileRects.length == 0 || crispTileW <= 0) return src;
        if (it.logoTileW == crispTileW) {
            Bitmap direct = rest ? it.logoRest : it.logoFocused;
            if (direct != null) return direct;
        } else {
            it.logoTileW = crispTileW;
            it.logoRest = null;
            it.logoFocused = null;
        }
        Map<String, Bitmap> map = rest ? crispRest : crispFocused;
        Bitmap cached = map.get(it.key);
        if (cached != null) {
            if (rest) it.logoRest = cached;
            else it.logoFocused = cached;
            return cached;
        }
        float mult = rest ? 1f : 1 + FOCUS_GROW;
        Bitmap out = Ui.downscale(src, Math.round(tileRects[0].width() * mult), Math.round(tileRects[0].height() * mult));
        map.put(it.key, out);
        if (rest) it.logoRest = out;
        else it.logoFocused = out;
        return out;
    }

    // MARK: - Drawer & Sheet helpers

    private void setDrawerItems(List<HomeApps.Item> list) {
        boolean wasEmpty = drawer.items.isEmpty();
        if (drawer.setItems(list)) retarget(true);
        if (wasEmpty != drawer.items.isEmpty()) platter.invalidate();
    }

    private void openDrawer() {
        if (drawer.items.isEmpty()) return;
        drawer.open();
        zone = Z_DRAWER;
    }

    private void closeDrawer() {
        drawer.close();
        zone = Z_SHELF;
        if (!shelf.isEmpty()) shelfIndex = 0;
    }

    void showAllApps() {
        if (!running) {
            sheet.openOnResume = true;
            return;
        }
        reset(false);
        openSheet();
    }

    private void openSheet() {
        sheet.open();
        retarget(false);
    }

    private void closeSheet() {
        sheet.close();
        retarget(false);
    }

    // MARK: - Focus

    private void retarget(boolean snap) {
        revealShelf(snap);
        boolean openSheet = sheet.open;
        boolean tilesChanged = aim(tileFocus, !openSheet && zone == Z_SHELF ? shelfIndex : -1, snap);
        boolean drawerChanged = aim(drawer.focus, !openSheet && zone == Z_DRAWER ? drawer.index : -1, snap);
        boolean topChanged = aim(topFocus, !openSheet && zone == Z_TOP ? topIndex : -1, snap);
        boolean heroChanged = aim(cardFocus, !openSheet && zone == Z_CARDS ? cardIndex : -1, snap) | topChanged;
        heroChanged |= aim(cardOpen, cardIndex, snap);
        float scrollTo = Math.max(0, cardIndex - 2);
        heroChanged |= cardScroll.target != scrollTo;
        cardScroll.target = scrollTo;
        if (snap) cardScroll.snap(scrollTo);
        float cueTarget = !openSheet && !drawer.open && zone == Z_SHELF ? 1 : 0;
        boolean cueChanged = drawerCue.target != cueTarget;
        drawerCue.target = cueTarget;
        if (snap) drawerCue.snap(cueTarget);
        tilesDirty |= snap || tilesChanged;
        statusDirty |= snap || topChanged;
        heroDirty |= snap || heroChanged;
        drawer.dirty |= snap || drawerChanged;
        if (picksMode() && !cards.isEmpty()) {
            Recs.Pick active = cards.get(activeCardIndex());
            if (active != lastBackdropPick) {
                if (snap) applyCardBackdrop();
                else scheduleCardBackdrop();
            }
        }
        if (snap || cueChanged) platter.invalidate();
        spoken.focusMoved();
    }

    private static boolean aim(Spring[] springs, int focused, boolean snap) {
        boolean changed = false;
        for (int i = 0; i < springs.length; i++) {
            float target = i == focused ? 1 : 0;
            changed |= springs[i].target != target;
            springs[i].target = target;
            if (snap) springs[i].snap(target);
        }
        return changed;
    }

    // MARK: - Toasts & Notices

    void showToast(String text) {
        toasts.add(text);
        announceForAccessibility(text);
        wake();
    }

    private boolean tickToast(long up) {
        if (toast != null && up - toastAt > TOAST_MS) {
            toast = null;
            toastOpaqueDrawn = false;
            toastLayer.invalidate();
        }
        if (toast == null && toastPaint != null) {
            String next = toasts.poll();
            if (next != null) {
                toast = layoutToast(next);
                toastAt = up;
                toastOpaqueDrawn = false;
            }
        }
        if (toast == null) return false;
        long age = up - toastAt;
        boolean fading = age < 350 || age > TOAST_MS - 450;
        if (fading) {
            toastLayer.invalidate();
        } else if (!toastOpaqueDrawn) {
            toastOpaqueDrawn = true;
            toastLayer.invalidate();
        }
        return fading;
    }

    private float titleRight;

    private void drawToast(Canvas c) {
        if (toast == null) return;
        float age = (SystemClock.uptimeMillis() - toastAt) / 1000f;
        float a = Math.min(Ui.clamp(age / 0.3f), Ui.clamp((TOAST_MS / 1000f - age) / 0.4f));
        if (a <= 0) return;
        float padX = 28 * s, padY = 18 * s, icon = 26 * s, iconW = Symbols.width(getContext(), "bell", icon);
        float tw = toast.getWidth() + iconW + 16 * s, th = toast.getHeight();
        float toastTop = 64 * k - (1 - a) * 16 * s;
        float left = Math.max((w - tw) / 2f - padX, Math.min(titleRight + 40 * s, w - tw - 2 * padX - MARGIN * k));
        tmp.set(left, toastTop, left + tw + 2 * padX, toastTop + th + 2 * padY);
        int save = a < 0.995f
                ? c.saveLayerAlpha(tmp.left - 4, tmp.top - 4, tmp.right + 4, tmp.bottom + 4, Math.round(255 * a))
                : c.save();
        scene.glass(c, tmp, Math.min(tmp.height() / 2, 32 * s), SMOKE, 0.55f, 0, 0, 0.02f, 1);
        Symbols.draw(getContext(), c, "bell", tmp.left + padX + iconW / 2, tmp.centerY(), icon, 0xEBFFFFFF);
        c.translate(tmp.left + padX + iconW + 16 * s, tmp.top + padY);
        toast.draw(c);
        c.restoreToCount(save);
    }

    private StaticLayout layoutToast(String text) {
        int max = Math.round(720 * s);
        int width = (int) Math.min(max, Math.ceil(Layout.getDesiredWidth(text, toastPaint)));
        return StaticLayout.Builder.obtain(text, 0, text.length(), toastPaint, Math.max(1, width))
                .setMaxLines(2)
                .setEllipsize(TextUtils.TruncateAt.END)
                .build();
    }

    private void checkNotices() {
        final Context c = getContext().getApplicationContext();
        final SharedPreferences ui = getContext().getSharedPreferences("home-ui", Context.MODE_PRIVATE);
        LOADER.execute(() -> {
            try {
                JSONArray notices = HomeMode.state(c).optJSONArray("notices");
                if (notices == null || notices.length() == 0) return;
                long seen = ui.getLong("seenNotice", 0), newestSeen = seen;
                long cutoff = System.currentTimeMillis() - 24 * 3600_000L;
                final List<String> fresh = new ArrayList<>();
                for (int i = notices.length() - 1; i >= 0; i--) {   // notices come newest first
                    JSONObject o = notices.optJSONObject(i);
                    if (o == null) continue;
                    long at = o.optLong("at");
                    String text = o.optString("text").trim();
                    if (!text.isEmpty() && at > seen && at >= cutoff) {
                        fresh.add(text);
                        newestSeen = Math.max(newestSeen, at);
                    }
                }
                if (newestSeen > seen) ui.edit().putLong("seenNotice", newestSeen).apply();
                if (!fresh.isEmpty()) {
                    handler.post(() -> {
                        for (String t : fresh) showToast(t);
                    });
                }
            } catch (Throwable t) {
                AppLog.w("notices sync: " + t.getMessage());
            }
        });
    }

    // MARK: - Background list loading

    private void reload() {
        final Context c = getContext().getApplicationContext();
        long up = SystemClock.uptimeMillis();
        final boolean apps = appsStale || Prefs.version != appsVersion || Ui.generation != appsGeneration
                || up - appsAt > APPS_MAX_AGE_MS;
        if (apps) {
            appsStale = false;
            appsVersion = Prefs.version;
            appsGeneration = Ui.generation;
            appsAt = up;
        }
        reloadWatching();
        LOADER.execute(() -> {
            try {
                final List<HomeApps.Item> s = apps ? HomeApps.shelf(c, true) : null;
                final List<HomeApps.Item> d = HomeDrawer.loadItems(c);
                final List<HomeApps.Item> o = apps ? HomeApps.others(c) : null;
                final List<HomeApps.Item> top = apps ? HomeApps.topButtons(c) : null;
                handler.post(() -> {
                    if (top != null) setLightButtons(top);
                    if (s != null) setShelf(s);
                    setDrawerItems(d);
                    if (o != null && (!sheet.open || !sheet.sameKeys(o))) sheet.setItems(o);
                });
            } catch (Throwable t) {
                AppLog.w("home reload: " + t.getMessage());
            }
        });
    }

    private void reloadWatching() {
        final Context c = getContext().getApplicationContext();
        final String mode = Prefs.topContent();
        WATCH_LOADER.execute(() -> {
            try {
                final List<WatchNext.Item> wList = mode.equals(Prefs.TOP_PICKS) ? WatchNext.loadFresh(c) : new ArrayList<>();
                if (wList == null) {
                    watchNeedsRetry = true;
                    return;
                }
                watchNeedsRetry = false;
                handler.post(() -> setTopContent(mode, wList));
            } catch (Throwable t) {
                AppLog.w("watch reload: " + t.getMessage());
            }
        });
    }

    private final LauncherApps.Callback packages = new LauncherApps.Callback() {
        @Override public void onPackageAdded(String pkg, UserHandle user) { appsChanged(); }
        @Override public void onPackageRemoved(String pkg, UserHandle user) { appsChanged(); }
        @Override public void onPackageChanged(String pkg, UserHandle user) { appsChanged(); }
        @Override public void onPackagesAvailable(String[] pkgs, UserHandle user, boolean replacing) { appsChanged(); }
        @Override public void onPackagesUnavailable(String[] pkgs, UserHandle user, boolean replacing) { appsChanged(); }
    };

    private void appsChanged() {
        appsStale = true;
        Recs.invalidateApps();
        if (running) reloadSoon();
    }

    // MARK: - Keys

    boolean onKey(KeyEvent e) {
        wake();
        if (menuPanel.open) return menuPanel.onKey(e);
        if (quickPanel.open) return quickPanel.onKey(e);
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        if (reordering) return reorderKey(e, down);
        int code = e.getKeyCode();
        if (down && code != KeyEvent.KEYCODE_DPAD_CENTER && code != KeyEvent.KEYCODE_ENTER
                && code != KeyEvent.KEYCODE_NUMPAD_ENTER) {
            holdArmed = false;
            handler.removeCallbacks(holdStart);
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
                        holdArmed = sheet.open ? sheet.canToggleShelf(sheet.index) : canHoldShelf() || canHold();
                        if (holdArmed) handler.postDelayed(holdStart, HOLD_MS);
                    } else if (okDown && holdArmed && e.isLongPress()) {
                        hold();
                    }
                } else {
                    holdArmed = false;
                    handler.removeCallbacks(holdStart);
                    if (okDown && !okHeld && !e.isCanceled() && spoken.keyClick()) activate();
                    okDown = okHeld = false;
                }
                return true;
            case KeyEvent.KEYCODE_MENU:
                if (down && e.getRepeatCount() == 0 && !sheet.open) quickPanel.open();
                return true;
            case KeyEvent.KEYCODE_SETTINGS:
            case KeyEvent.KEYCODE_NOTIFICATION:
                if (RemoteKeys.HISENSE) return false;
                if (down && e.getRepeatCount() == 0) HomeApps.open(activity, HomeApps.tvSettings(), this, w / 2, h / 2, 1, 1);
                return true;
            case KeyEvent.KEYCODE_BACK:
                if (down) {
                    if (e.getRepeatCount() == 0) backDown = true;
                } else {
                    if (backDown && !e.isCanceled()) back();
                    backDown = false;
                }
                return true;
            default:
                return false;
        }
    }

    private void back() {
        if (sheet.open) {
            closeSheet();
        } else if (zone == Z_DRAWER || zone == WIDGETS) {
            closeDrawer();
            retarget(false);
        } else if (zone != Z_SHELF) {
            zone = Z_SHELF;
            if (!shelf.isEmpty()) shelfIndex = 0;
            retarget(false);
        } else {
            return;
        }
        click.move();
    }

    private void move(int dx, int dy) {
        if (sheet.open) {
            sheet.move(dx, dy);
            return;
        }
        if (moveLight(dx, dy)) return;
        switch (zone) {
            case Z_SHELF:
                if (dx != 0) {
                    int next = Math.max(0, Math.min(shelf.size() - 1, shelfIndex + dx));
                    if (next == shelfIndex) return;
                    shelfIndex = next;
                } else if (dy > 0) {
                    if (drawer.items.isEmpty()) return;
                    openDrawer();
                } else {
                    return;
                }
                break;
            case WIDGETS: {
                List<Integer> on = widgets();
                int at = on.indexOf(widgetIndex);
                if (dy < 0 || at < 0) {
                    zone = Z_DRAWER;
                    if (!drawer.items.isEmpty()) drawer.index = 0;
                } else if (dx != 0 && at + dx >= 0 && at + dx < on.size()) {
                    widgetIndex = on.get(at + dx);
                } else {
                    return;
                }
                break;
            }
            default:
                if (dx != 0) {
                    int next = Math.max(0, Math.min(drawer.items.size() - 1, drawer.index + dx));
                    if (next == drawer.index) return;
                    drawer.index = next;
                } else if (dy < 0) {
                    closeDrawer();
                } else if (readerOn() && !widgets().isEmpty()) {
                    zone = WIDGETS;
                    widgetIndex = widgets().get(0);
                } else {
                    return;
                }
                break;
        }
        retarget(false);
        click.move();
    }

    private void activate() {
        wake();
        if (reordering) {
            dropReorder();
            return;
        }
        if (menuPanel.open) {
            menuPanel.pick();
            return;
        }
        if (quickPanel.open) {
            quickPanel.pick();
            return;
        }
        HomeApps.Item it;
        RectF r;
        if (!sheet.open && zone == WIDGETS) return;
        if (sheet.open) {
            if (sheet.manageFocused) {
                click.open();
                sheet.openOnResume = true;
                try {
                    activity.startActivity(new Intent(activity, SettingsActivity.class)
                            .putExtra(SettingsActivity.EXTRA_MANAGE_CATEGORIES, true));
                } catch (ActivityNotFoundException | SecurityException e) {
                    sheet.openOnResume = false;
                    AppLog.w("couldn't open manage categories: " + e.getMessage());
                }
                return;
            }
            it = sheet.currentItem();
            if (it == null) return;
            r = sheet.focusedCell;
        } else if (zone == Z_DRAWER) {
            if (drawer.items.isEmpty()) return;
            it = drawer.items.get(drawer.index);
            r = drawer.rects[drawer.index];
        } else if (zone == Z_TOP) {
            if (topIndex == TOP_SEARCH) {
                openSearch(Z_TOP, TOP_SEARCH);
                return;
            }
            if (topIndex < tabCount()) {
                selectTab(topIndex);
                return;
            }
            int bi = topIndex - MAX_TABS;
            if (bi < 0 || bi >= lightButtons.size()) return;
            it = lightButtons.get(bi);
            r = topRects[topIndex];
        } else if (zone == Z_CARDS) {
            Recs.Pick p = cardIndex < cards.size() ? cards.get(cardIndex) : null;
            if (p != null && p.watch != null) {
                click.open();
                openWatching(p.watch);
                return;
            }
            it = Recs.openItem(activity, p);
            if (it == null) return;
            r = cardRects[cardIndex];
        } else {
            if (shelf.isEmpty()) return;
            it = shelf.get(shelfIndex);
            r = tileRects[shelfIndex];
        }
        if (it.kind == HomeApps.SETTINGS && zone == Z_TOP) {
            quickPanel.open();
            return;
        }
        click.open();
        if (it.kind == HomeApps.ALL_APPS) {
            openSheet();
            return;
        }
        if (it.kind == HomeApps.CLOSE_APPS) {
            closeOpenApps(true);
            return;
        }
        if (it.kind == HomeApps.INPUTS) {
            boolean hasInput = false;
            for (HomeApps.Item d : drawer.items) if (d.kind == HomeApps.INPUT) { hasInput = true; break; }
            if (!hasInput) {
                showToast(Ui.trf("Couldn't open {app}.", "app", it.label));
                return;
            }
            openDrawer();
            for (int i = 0; i < drawer.items.size(); i++) {
                if (drawer.items.get(i).kind == HomeApps.INPUT) {
                    drawer.index = i;
                    break;
                }
            }
            retarget(false);
            return;
        }
        boolean opened = HomeApps.open(activity, it, this, Math.round(r.left), Math.round(r.top),
                Math.round(r.width()), Math.round(r.height()));
        if (!opened) showToast(Ui.trf("Couldn't open {app}.", "app", it.label));
    }

    void closeOpenApps(boolean closeDrawerFirst) {
        if (closingApps) return;
        closingApps = true;
        quickPanel.setClosingApps(true);
        if (closeDrawerFirst) closeDrawer();
        final Context app = getContext().getApplicationContext();
        LOADER.execute(() -> {
            final int count = HomeApps.closeOpenApps(app);
            handler.post(() -> {
                closingApps = false;
                quickPanel.setClosingApps(false);
                showToast(count > 0 ? Ui.trf("Closed {n} app(s).", "n", String.valueOf(count))
                        : Ui.tr("Background apps closed."));
            });
        });
    }

    // MARK: - Holding OK & Context menu callbacks

    private void hold() {
        if (quickPanel.open) {
            if (!quickPanel.inSubView() && quickPanel.index == QuickSettingsPanel.T_SLEEP) quickPanel.holdSleep();
            return;
        }
        if (sheet.open) {
            if (!sheet.canToggleShelf(sheet.index)) return;
            handler.removeCallbacks(holdStart);
            holdArmed = false;
            okDown = false;
            okHeld = true;
            menuPanel.showApp(sheet.currentItem(), LOADER, handler);
        } else if (canHoldShelf()) {
            handler.removeCallbacks(holdStart);
            holdArmed = false;
            okDown = false;
            okHeld = true;
            menuPanel.showShelfApp(shelf.get(shelfIndex), canReorder(), LOADER, handler);
        } else if (canHold()) {
            handler.removeCallbacks(holdStart);
            holdArmed = false;
            okDown = false;
            showMenu();
        }
    }

    private void a11yHold() {
        if (menuPanel.open || !sheet.canToggleShelf(sheet.index)) return;
        if (okDown) okHeld = true;
        okDown = false;
        menuPanel.showApp(sheet.currentItem(), LOADER, handler);
    }

    private void a11yHoldShelf() {
        if (menuPanel.open || !canHoldShelf()) return;
        if (okDown) okHeld = true;
        okDown = false;
        menuPanel.showShelfApp(shelf.get(shelfIndex), canReorder(), LOADER, handler);
    }

    private boolean canHoldShelf() {
        if (sheet.open || drawer.open || reordering || zone != Z_SHELF || shelfIndex >= shelf.size()) return false;
        HomeApps.Item it = shelf.get(shelfIndex);
        return it.kind == HomeApps.APP && it.pkg != null;
    }

    boolean canShowShelfMenu(HomeApps.Item app) {
        return canHoldShelf() && shelf.get(shelfIndex) == app;
    }

    private boolean canHold() {
        return zone == Z_CARDS && !sheet.open && !drawer.open && isContinueTab()
                && cardIndex < cards.size() && cards.get(cardIndex).watch != null;
    }

    private void showMenu() {
        if (!canHold()) return;
        menuPanel.showWatching(cards.get(cardIndex));
    }

    void onMenuAction(int action, WatchNext.Item watch, HomeApps.Item app) {
        switch (action) {
            case ContextMenuPanel.ACTION_WATCH_HIDE:
                if (watch != null) {
                    click.open();
                    hideWatching(watch);
                }
                break;
            case ContextMenuPanel.ACTION_WATCH_OPEN:
                if (watch != null) {
                    click.open();
                    if (!openApp(watch)) showToast(Ui.trf("Couldn't open {app}.", "app", appName(watch)));
                }
                break;
            case ContextMenuPanel.ACTION_APP_OPEN:
                if (app != null) {
                    click.open();
                    RectF fc = sheet.focusedCell;
                    if (!HomeApps.open(activity, app, this, Math.round(fc.left), Math.round(fc.top),
                            Math.round(fc.width()), Math.round(fc.height()))) {
                        showToast(Ui.trf("Couldn't open {app}.", "app", app.label));
                    }
                }
                break;
            case ContextMenuPanel.ACTION_SHELF_MOVE:
                startReorder();
                break;
            case ContextMenuPanel.ACTION_APP_SHELF:
                if (app != null) toggleShelf(app);
                break;
            case ContextMenuPanel.ACTION_SET_CATEGORY_STREAMING:
                if (app != null && app.pkg != null) setAppCategory(app, HomeApps.CAT_STREAMING);
                break;
            case ContextMenuPanel.ACTION_SET_CATEGORY_GAMES:
                if (app != null && app.pkg != null) setAppCategory(app, HomeApps.CAT_GAMES);
                break;
            case ContextMenuPanel.ACTION_SET_CATEGORY_APPS:
                if (app != null && app.pkg != null) setAppCategory(app, HomeApps.CAT_APPS);
                break;
            case ContextMenuPanel.ACTION_APP_INFO:
                if (app != null && app.pkg != null) {
                    click.open();
                    try {
                        activity.startActivity(HomeApps.appInfoIntent(app.pkg));
                    } catch (ActivityNotFoundException | SecurityException e) {
                        AppLog.w("couldn't open app info for " + app.pkg + ": " + e.getMessage());
                    }
                }
                break;
            case ContextMenuPanel.ACTION_APP_UNINSTALL:
                if (app != null && app.pkg != null) {
                    click.open();
                    try {
                        activity.startActivity(HomeApps.uninstallIntent(app.pkg));
                    } catch (ActivityNotFoundException | SecurityException e) {
                        AppLog.w("couldn't uninstall " + app.pkg + ": " + e.getMessage());
                    }
                }
                break;
            default:
                click.move();
                break;
        }
    }

    private void setAppCategory(final HomeApps.Item it, final String next) {
        if (it == null || it.pkg == null || next == null) return;
        final Context c = getContext().getApplicationContext();
        Prefs.setAppCategory(it.pkg, next);
        click.open();
        showToast(HomeApps.categoryLabel(next));
        LOADER.execute(() -> {
            try {
                final List<HomeApps.Item> o = HomeApps.others(c);
                handler.post(() -> {
                    int keep = 0;
                    for (int i = 0; i < o.size(); i++) {
                        if (it.pkg.equals(o.get(i).pkg)) { keep = i; break; }
                    }
                    sheet.setItems(o);
                    if (sheet.open) {
                        sheet.index = keep;
                        sheet.retarget(false);
                    }
                    wake();
                });
            } catch (Throwable t) {
                AppLog.w("category reload: " + t.getMessage());
            }
        });
    }

    private void toggleShelf(final HomeApps.Item it) {
        if (it == null || it.kind != HomeApps.APP || it.pkg == null) return;
        final Context c = getContext().getApplicationContext();
        click.open();
        LOADER.execute(() -> {
            try {
                List<String> list = new ArrayList<>(HomeApps.shelfPackages(c));
                PackageManager pm = c.getPackageManager();
                int max = HomeApps.maxShelf(c), shown = 0;
                boolean on = false;
                for (String p : list) {
                    if (shown >= max) break;
                    if (HomeApps.launchIntent(pm, p) == null) continue;
                    shown++;
                    on |= p.equals(it.pkg);
                }
                final String text;
                list.remove(it.pkg);
                if (on) {
                    text = Ui.trf("Removed from the shelf: {app}", "app", it.label);
                } else {
                    if (shown >= max) {
                        handler.post(() -> showToast(Ui.tr("The shelf is full. Make room in Home Settings › Shelf.")));
                        return;
                    }
                    list.add(it.pkg);
                    text = Ui.trf("Added to the shelf: {app}", "app", it.label);
                }
                Prefs.setShelf(list);
                handler.post(() -> {
                    showToast(text);
                    reload();
                });
            } catch (Throwable t) {
                AppLog.w("toggle shelf: " + t.getMessage());
            }
        });
    }

    // MARK: - Moving apps on the shelf

    private boolean canReorder() {
        if (sheet.open || zone != Z_SHELF || shelfIndex >= shelf.size() || shelf.size() < 2) return false;
        HomeApps.Item it = shelf.get(shelfIndex);
        return it.kind == HomeApps.APP && it.pkg != null;
    }

    private void startReorder() {
        handler.removeCallbacks(holdStart);
        holdArmed = false;
        if (reordering || !canReorder()) return;
        wake();
        reordering = reorderAnim = true;
        okDown = okHeld = false;
        reorderOrigin = new ArrayList<>(shelf);
        liftIndex = shelfIndex;
        reorderAt = SystemClock.uptimeMillis();
        moveLift.target = 1;
        click.open();
        showToast(Ui.tr("← → to move · OK to drop · Back to cancel"));
        retarget(false);
    }

    private boolean reorderKey(KeyEvent e, boolean down) {
        switch (e.getKeyCode()) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (down) shiftReorder(e.getKeyCode() == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1);
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (down && e.getRepeatCount() == 0) {
                    okDown = okHeld = false;
                    dropReorder();
                } else if (!down) {
                    okDown = okHeld = false;
                }
                return true;
            case KeyEvent.KEYCODE_BACK:
                if (down) {
                    if (e.getRepeatCount() == 0) backDown = true;
                } else {
                    if (backDown && !e.isCanceled()) {
                        cancelReorder(false);
                        click.move();
                    }
                    backDown = false;
                }
                return true;
            default:
                return false;
        }
    }

    private void shiftReorder(int dx) {
        int i = shelfIndex, j = i + dx;
        if (j < 0 || j >= shelf.size()) return;
        HomeApps.Item it = shelf.get(i);
        shelf.set(i, shelf.get(j));
        shelf.set(j, it);
        Spring f = tileFocus[i];
        tileFocus[i] = tileFocus[j];
        tileFocus[j] = f;
        Spring s = tileSlide[i];
        tileSlide[i] = tileSlide[j];
        tileSlide[j] = s;
        float d = tileRects[i].left - tileRects[j].left;
        tileSlide[j].value += d;
        tileSlide[i].value -= d;
        shelfIndex = liftIndex = j;
        reorderAnim = true;
        wake();
        retarget(false);
        click.move();
    }

    private void dropReorder() {
        if (!reordering) return;
        reordering = false;
        moveLift.target = 0;
        boolean changed = false;
        for (int i = 0; i < shelf.size() && !changed; i++) changed = shelf.get(i) != reorderOrigin.get(i);
        reorderOrigin = null;
        click.open();
        retarget(false);
        if (!changed) return;
        final List<String> order = new ArrayList<>();
        for (HomeApps.Item it : shelf) order.add(it.pkg);
        final Context c = getContext().getApplicationContext();
        LOADER.execute(() -> {
            try {
                List<String> all = HomeApps.shelfPackages(c), out = new ArrayList<>(all);
                int next = 0;
                for (int s = 0; s < out.size() && next < order.size(); s++) {
                    if (order.contains(out.get(s))) out.set(s, order.get(next++));
                }
                if (next < order.size()) {
                    out = new ArrayList<>(order);
                    for (String p : all) if (!order.contains(p)) out.add(p);
                }
                final List<String> save = out;
                handler.post(() -> Prefs.setShelf(save));
            } catch (Throwable t) {
                AppLog.w("drop reorder: " + t.getMessage());
            }
        });
    }

    private void cancelReorder(boolean snap) {
        if (!reordering && !reorderAnim) return;
        if (reordering) {
            reordering = false;
            moveLift.target = 0;
            int n = shelf.size();
            if (reorderOrigin != null && reorderOrigin.size() == n) {
                HomeApps.Item lifted = shelf.get(shelfIndex);
                Spring[] focus = new Spring[n], slide = new Spring[n];
                for (int a = 0; a < n; a++) {
                    int b = shelf.indexOf(reorderOrigin.get(a));
                    focus[a] = tileFocus[b];
                    slide[a] = tileSlide[b];
                    slide[a].value += tileRects[b].left - tileRects[a].left;
                }
                shelf = reorderOrigin;
                tileFocus = focus;
                tileSlide = slide;
                shelfIndex = liftIndex = shelf.indexOf(lifted);
            }
            reorderOrigin = null;
            retarget(snap);
        }
        if (snap) {
            moveLift.snap(0);
            for (Spring s : tileSlide) s.snap(0);
            wiggle = 0;
            liftIndex = -1;
            reorderAnim = false;
            tilesDirty = true;
        } else {
            wake();
        }
    }

    private boolean stepReorder(float dt, long up) {
        boolean moving = step(tileSlide, dt) | moveLift.step(dt);
        if (!Ui.reduceMotion() && (reordering || moveLift.value > 0.001f)) {
            wiggle = WIGGLE_DEG * (float) Math.sin((up - reorderAt) * (2 * Math.PI / WIGGLE_MS));
            moving = true;
        } else {
            wiggle = 0;
        }
        reorderAnim = moving;
        return moving;
    }

    // MARK: - TalkBack (Spoken)

    private static final int WIDGETS = 8, GRID = 9, MENU_ITEMS = 10, QUICK_ITEMS = 12;

    static int a11yId(int group, int index) {
        return group * 1000 + index + 1;
    }

    @Override public AccessibilityNodeProvider getAccessibilityNodeProvider() {
        return spoken;
    }

    private void a11yItems(List<Integer> out) {
        if (quickPanel.open) {
            quickPanel.a11yItems(QUICK_ITEMS, out);
            return;
        }
        if (menuPanel.open) {
            menuPanel.a11yItems(MENU_ITEMS, out);
            return;
        }
        if (sheet.open) {
            sheet.a11yItems(GRID, out);
            return;
        }
        if (picksMode()) {
            out.add(a11yId(Z_TOP, TOP_SEARCH));
            for (int i = 0; i < tabCount(); i++) out.add(a11yId(Z_TOP, i));
        }
        for (int i = MAX_TABS; i < MAX_TABS + lightButtons.size(); i++) out.add(a11yId(Z_TOP, i));
        for (int i = 0; i < Math.min(Recs.MAX_CARDS, cards.size()); i++) out.add(a11yId(Z_CARDS, i));
        for (int i = shelfFirst; i < Math.min(shelf.size(), shelfFirst + shelfVisible); i++) out.add(a11yId(Z_SHELF, i));
        for (int i = 0; i < drawer.items.size(); i++) out.add(a11yId(Z_DRAWER, i));
        if (drawer.open && Prefs.weather()) out.add(a11yId(WIDGETS, 0));
        if (drawer.open && Prefs.calendar()) out.add(a11yId(WIDGETS, 1));
    }

    private String a11yText(int id) {
        int group = (id - 1) / 1000, i = (id - 1) % 1000;
        switch (group) {
            case QUICK_ITEMS: return quickPanel.a11yText(i);
            case MENU_ITEMS: return menuPanel.a11yText(i);
            case GRID: return sheet.a11yText(i);
            case Z_TOP:
                if (i == TOP_SEARCH) return Ui.tr("Search");
                if (i >= MAX_TABS) return label(lightButtons, i - MAX_TABS);
                return i < tabCount() ? Ui.trf("{name}, tab {i} of {n}", "name", tabLabel(i), "i", i + 1, "n", tabCount()) : "";
            case Z_CARDS: return i < cards.size() ? pickText(cards.get(i)) : "";
            case Z_SHELF:
                if (reordering && i == shelfIndex) {
                    return Ui.trf("Moving {app}, position {n} of {total}",
                            "app", label(shelf, i), "n", i + 1, "total", shelf.size());
                }
                return label(shelf, i);
            case Z_DRAWER: return label(drawer.items, i);
            case WIDGETS: return i == 1 ? drawer.calendar.summaryText() : drawer.weatherText();
            default: return "";
        }
    }

    private boolean a11yBounds(int id, Rect out) {
        int group = (id - 1) / 1000, i = (id - 1) % 1000;
        float dy;
        switch (group) {
            case QUICK_ITEMS:
                if (!quickPanel.a11yBounds(i, a11yRect)) return false;
                dy = 0;
                break;
            case MENU_ITEMS:
                if (!menuPanel.a11yBounds(i, a11yRect)) return false;
                dy = 0;
                break;
            case GRID:
                if (!sheet.a11yBounds(i, a11yRect)) return false;
                dy = 0;
                break;
            case Z_TOP:
                if (i == TOP_SEARCH) {
                    if (!picksMode()) return false;
                    a11yRect.set(topRects[i]);
                    dy = heroLayer.getTranslationY();
                    break;
                }
                if (i >= MAX_TABS + lightButtons.size() || (i < MAX_TABS && (!picksMode() || i >= tabCount()))) return false;
                a11yRect.set(topRects[i]);
                dy = (i < MAX_TABS ? heroLayer : status).getTranslationY();
                break;
            case Z_CARDS:
                if (i >= Math.min(Recs.MAX_CARDS, cards.size())) return false;
                a11yRect.set(cardRects[i]);
                dy = heroLayer.getTranslationY();
                break;
            case Z_SHELF:
                if (i >= tileRects.length) return false;
                a11yRect.set(tileRects[i]);
                dy = tiles.getTranslationY();
                break;
            case Z_DRAWER:
                if (i >= drawer.rects.length) return false;
                a11yRect.set(drawer.rects[i]);
                dy = drawer.open ? 0 : h;
                break;
            case WIDGETS:
                if (!drawer.open || (i != 0 && i != 1)) return false;
                a11yRect.set(i == 1 ? drawer.calendarCard : drawer.weatherCard);
                dy = 0;
                break;
            default:
                return false;
        }
        a11yRect.offset(0, dy);
        float edge = 24 * k;
        if (a11yRect.top >= h - edge) a11yRect.set(a11yRect.left, h - edge, a11yRect.right, h);
        else if (a11yRect.bottom <= edge) a11yRect.set(a11yRect.left, 0, a11yRect.right, edge);
        a11yRect.round(out);
        return out.width() > 0 && out.height() > 0;
    }

    private boolean a11yHolds(int id) {
        int group = (id - 1) / 1000, i = (id - 1) % 1000;
        if (group == QUICK_ITEMS) return !quickPanel.inSubView() && i == QuickSettingsPanel.T_SLEEP;
        if (group == GRID) return sheet.canToggleShelf(i);
        if (group == Z_SHELF) {
            return !reordering && !menuPanel.open && !sheet.open && !drawer.open && i < shelf.size()
                    && shelf.get(i).kind == HomeApps.APP && shelf.get(i).pkg != null;
        }
        return group == Z_CARDS && !menuPanel.open && isContinueTab() && i < cards.size() && cards.get(i).watch != null;
    }

    private int a11yFocused() {
        if (quickPanel.open) return quickPanel.a11yFocused(QUICK_ITEMS);
        if (menuPanel.open) return menuPanel.a11yFocused(MENU_ITEMS);
        if (sheet.open) return sheet.a11yFocused(GRID);
        switch (zone) {
            case Z_TOP: return a11yId(Z_TOP, topIndex);
            case Z_CARDS: return cardIndex < cards.size() ? a11yId(Z_CARDS, cardIndex) : -1;
            case Z_SHELF: return shelf.isEmpty() ? -1 : a11yId(Z_SHELF, shelfIndex);
            case Z_DRAWER: return drawer.items.isEmpty() ? -1 : a11yId(Z_DRAWER, drawer.index);
            case WIDGETS: return a11yId(WIDGETS, widgetIndex);
            default: return -1;
        }
    }

    private List<Integer> widgets() {
        List<Integer> out = new ArrayList<>();
        if (drawer.open && Prefs.weather()) out.add(0);
        if (drawer.open && Prefs.calendar()) out.add(1);
        return out;
    }

    private void a11yFocus(int id) {
        wake();
        int group = (id - 1) / 1000, i = (id - 1) % 1000;
        if (quickPanel.open) {
            if (group == QUICK_ITEMS) quickPanel.a11yFocus(i);
            return;
        }
        if (menuPanel.open) {
            if (group == MENU_ITEMS) menuPanel.a11yFocus(i);
            return;
        }
        if (group == GRID) {
            sheet.a11yFocus(i);
            return;
        }
        if (sheet.open || reordering) return;
        switch (group) {
            case Z_DRAWER:
                if (i >= drawer.items.size()) return;
                if (!drawer.open) openDrawer();
                drawer.index = i;
                break;
            case WIDGETS:
                if (!widgets().contains(i)) return;
                widgetIndex = i;
                break;
            case Z_TOP:
                if (i == TOP_SEARCH) {
                    if (!picksMode()) return;
                    if (drawer.open) closeDrawer();
                    topIndex = i;
                    break;
                }
                if (i >= MAX_TABS + lightButtons.size() || (i < MAX_TABS && (!picksMode() || i >= tabCount()))) return;
                if (drawer.open) closeDrawer();
                topIndex = i;
                if (i < tabCount()) selectTab(i);
                break;
            case Z_CARDS:
                if (i >= cards.size()) return;
                if (drawer.open) closeDrawer();
                cardIndex = i;
                break;
            case Z_SHELF:
                if (i >= shelf.size()) return;
                if (drawer.open) closeDrawer();
                shelfIndex = i;
                break;
            default:
                return;
        }
        zone = group;
        retarget(false);
        click.move();
    }

    private static String label(List<HomeApps.Item> list, int i) {
        return i >= 0 && i < list.size() && list.get(i).label != null ? list.get(i).label : "";
    }

    private String pickText(Recs.Pick p) {
        if (p == null) return "";
        StringBuilder s = new StringBuilder(p.title == null ? "" : p.title);
        if (p.meta != null && !p.meta.isEmpty()) s.append(", ").append(p.meta);
        String app = Recs.targetName(getContext(), p);
        if (app != null && !app.isEmpty()) s.append(". App: ").append(app);
        return s.toString();
    }

    // MARK: - Light design: title, tabs, cards and icon-only buttons

    private void layoutLight() {
        if (lTab == null) return;
        float pad = 26 * s, tabTop = L_TABBAR_TOP * k, tabBottom = tabTop + L_TABBAR_H * s;
        float x = MARGIN * k - pad;
        if (picksMode()) {
            float sb = tabBottom - tabTop;
            topRects[TOP_SEARCH].set(MARGIN * k, tabTop, MARGIN * k + sb, tabBottom);
            snap(topRects[TOP_SEARCH]);
            x = topRects[TOP_SEARCH].right + 4 * s;
            Symbols.warm(getContext(), "search", 28 * s);
        } else {
            topRects[TOP_SEARCH].setEmpty();
        }
        int n = tabCount();
        for (int i = 0; i < n; i++) {
            String label = tabLabel(i);
            float tw = Math.max(lTabOn.measureText(label), lTab.measureText(label));
            topRects[i].set(x, tabTop, x + tw + 2 * pad, tabBottom);
            snap(topRects[i]);
            x = topRects[i].right + 4 * s;
        }
        float b = L_BUTTON * s, right = CONTENT_R * k, cy = L_BUTTON_CY * k;
        for (int i = lightButtons.size() - 1; i >= 0; i--) {
            topRects[MAX_TABS + i].set(right - b, cy - b / 2, right, cy + b / 2);
            right -= b + L_BUTTON_GAP * s;
        }
        for (HomeApps.Item it : lightButtons) {
            Symbols.warm(getContext(), it.symbol, 27 * s);
            Symbols.warm(getContext(), it.symbol, 27 * s * 1.1f);
        }
        Symbols.warmWeather(getContext(), 56 * s);
        Symbols.warmWeather(getContext(), 40 * s);
        Symbols.warmWeather(getContext(), 34 * s);
        heroDirty = statusDirty = true;
        layoutCards();
    }

    private void layoutCards() {
        float top = L_CARDS_TOP * k, ch = L_CARD_H * k, g = L_CARD_GAP * s;
        float tall = ch * 2f / 3f, wide = ch * 16f / 9f;
        float x = MARGIN * k - cardScroll.value * (tall + g);
        for (int i = 0; i < Recs.MAX_CARDS; i++) {
            float cw = Math.max(tall * 0.5f, tall + (wide - tall) * cardOpen[i].value);
            cardRects[i].set(x, top, x + cw, top + ch);
            snap(cardRects[i]);
            x += cw + g;
        }
    }

    private void updateCards() {
        cardSlots = Prefs.cards();
        if (!picksMode()) {
            handler.removeCallbacks(cardBackdropSoon);
            cardBgPending = false;
            lastBackdropPick = null;
            if (!cards.isEmpty()) cards = new ArrayList<>();
            Backdrop b = bgTo == null ? Photos.clockBackdropNow(getContext(), nightTarget, ownReady)
                    : Photos.clockBackdrop(getContext(), nightTarget, ownReady);
            if (b != null && b != bgTo) {
                showBackdrop(b);
                wake();
                sky.invalidate();
                platter.invalidate();
            }
            heroDirty = true;
            return;
        }
        List<Recs.Pick> list = isContinueTab() ? recs.watching() : recs.now(tabKind(tab));
        if (!samePicks(list, cards)) {
            cards = list;
            java.util.Arrays.fill(fittedCardPick, null);
            cardIndex = Math.min(cardIndex, Math.max(0, list.size() - 1));
            if (zone == Z_CARDS && list.isEmpty()) zone = Z_SHELF;
            retarget(false);
            handler.removeCallbacks(cardBackdropSoon);
            cardBgPending = false;
        }
        int active = activeCardIndex();
        for (int i = 0; i < list.size(); i++) {
            Recs.Pick p = list.get(i);
            if (p.backdrop != null) {
                if (i == active && !cardBgPending) recs.backdrop(p, true);
                else recs.cardBackdrop(p, true);
            } else if (p.watch != null) {
                watchArt.get(p.watch.pictureUri, p.watch.pictureKey, p.watch.bannerKey, p.watch.pkg);
            }
        }
        int n = tabCount();
        for (int t = 0; t < n; t++) {
            if (t == tab) continue;
            List<Recs.Pick> other = (hasContinueTab() && t == 0) ? recs.watching() : recs.now(tabKind(t));
            for (int i = 0; i < Math.min(3, other.size()); i++) {
                Recs.Pick op = other.get(i);
                if (op.backdrop != null) {
                    if (i == 0) recs.backdrop(op, false);
                    else recs.cardBackdrop(op, false);
                }
            }
        }
        if (!cardBgPending) applyCardBackdrop();
        heroDirty = true;
        spoken.focusMoved();
    }

    private int activeCardIndex() {
        return cards.isEmpty() ? -1 : Math.max(0, Math.min(cardIndex, cards.size() - 1));
    }

    private void scheduleCardBackdrop() {
        handler.removeCallbacks(cardBackdropSoon);
        if (!picksMode() || cards.isEmpty()) {
            cardBgPending = false;
            return;
        }
        cardBgPending = true;
        handler.postDelayed(cardBackdropSoon, CARD_BG_DEBOUNCE_MS);
    }

    private void applyCardBackdrop() {
        handler.removeCallbacks(cardBackdropSoon);
        cardBgPending = false;
        if (!picksMode()) return;
        boolean own = !picksOn() && Photos.on(getContext());
        int idx = activeCardIndex();
        Recs.Pick active = idx >= 0 ? cards.get(idx) : null;
        lastBackdropPick = active;
        Backdrop b = own ? Photos.backdrop(getContext(), ownReady)
                : (active == null || active.backdrop == null) ? null : recs.backdrop(active, true);
        if (b != null || (cards.isEmpty() && !own)) {
            Backdrop prev = bgTo;
            showBackdrop(b);
            if (bgTo != prev) {
                wake();
                sky.invalidate();
                platter.invalidate();
            }
        }
    }

    private final Runnable ownReady = () -> {
        if (running) updatePicks();
    };

    // MARK: - Top of the screen & Continue Watching

    private boolean picksMode() {
        return topMode.equals(Prefs.TOP_PICKS) && picksOn();
    }

    private boolean clockMode() {
        return !picksMode();
    }

    private void setTopContent(String mode, List<WatchNext.Item> list) {
        if (!hiddenNow.isEmpty()) {
            List<WatchNext.Item> shown = new ArrayList<>(list.size());
            for (WatchNext.Item it : list) if (!hiddenNow.contains(WatchNext.hideKey(it))) shown.add(it);
            list = shown;
        }
        boolean hadContinue = hasContinueTab();
        boolean modeChanged = !mode.equals(topMode);
        boolean listChanged = !sameWatching(list, watching);
        if (!modeChanged && !listChanged) return;
        topMode = mode;
        watching = list;
        if (menuPanel.watchItem != null && (modeChanged || !hasContinueTab())) menuPanel.close(false);
        recs.setWatching(mode.equals(Prefs.TOP_PICKS) ? list : new ArrayList<>());
        boolean nowContinue = hasContinueTab();
        if (hadContinue != nowContinue) {
            if (tab == 0) {
                cardIndex = 0;
                aim(cardOpen, 0, true);
                cardScroll.snap(0);
            }
            layoutLight();
        }
        boolean lost = !picksMode() && (zone == Z_CARDS || (zone == Z_TOP && (topIndex < MAX_TABS || topIndex == TOP_SEARCH)));
        if (modeChanged || lost) zone = Z_SHELF;
        updateCards();
        if (modeChanged) {
            if (bgTo == null && bgFadeAt == 0) neutralGlass();
            sky.invalidate();
        }
        retarget(modeChanged);
        heroDirty = true;
    }

    private static boolean sameWatching(List<WatchNext.Item> a, List<WatchNext.Item> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            WatchNext.Item x = a.get(i), y = b.get(i);
            if (!x.pkg.equals(y.pkg) || !x.title.equals(y.title) || x.position != y.position || x.duration != y.duration
                    || !Objects.equals(x.episode, y.episode) || !Objects.equals(x.intent, y.intent)
                    || !Objects.equals(x.picture(), y.picture())) return false;
        }
        return true;
    }

    private void openWatching(WatchNext.Item it) {
        Intent link = it.intent == null ? null : linkIntent(it.intent, it.pkg);
        if (link != null && link.resolveActivity(activity.getPackageManager()) != null) {
            try {
                activity.startActivity(link.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return;
            } catch (ActivityNotFoundException | SecurityException e) {
                AppLog.w("continue watching link: " + e.getMessage());
            }
        }
        if (!openApp(it)) showToast(Ui.trf("Couldn't open {app}.", "app", appName(it)));
    }

    private static Intent linkIntent(String uri, String pkg) {
        if (HomeMode.PKG.equals(pkg)) return null;
        Intent intent;
        try {
            intent = uri.startsWith("intent:") ? Intent.parseUri(uri, Intent.URI_INTENT_SCHEME)
                    : new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(uri));
        } catch (java.net.URISyntaxException | RuntimeException e) {
            AppLog.w("continue watching link: " + e.getMessage());
            return null;
        }
        if (intent.getComponent() != null && !intent.getComponent().getPackageName().equals(pkg)) return null;
        intent.setSelector(null);
        intent.setPackage(pkg);
        intent.setFlags(intent.getFlags() & ~(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION));
        return intent;
    }

    private static String appName(WatchNext.Item it) {
        return it.app != null && !it.app.isEmpty() ? it.app : it.pkg;
    }

    private boolean openApp(WatchNext.Item it) {
        Intent launch = HomeApps.launchIntent(activity.getPackageManager(), it.pkg);
        if (launch == null) return false;
        try {
            activity.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return true;
        } catch (ActivityNotFoundException | SecurityException e) {
            AppLog.w("couldn't open " + it.pkg + ": " + e.getMessage());
            return false;
        }
    }

    private void hideWatching(WatchNext.Item it) {
        String key = WatchNext.hideKey(it);
        Set<String> hidden = Prefs.watchHidden();
        hidden.add(key);
        Prefs.setWatchHidden(hidden);
        hiddenNow.add(key);
        List<WatchNext.Item> list = new ArrayList<>(watching.size());
        for (WatchNext.Item x : watching) if (!key.equals(WatchNext.hideKey(x))) list.add(x);
        watching = list;
        WatchNext.saveCache(getContext(), list);
        recs.setWatching(list);
        if (list.isEmpty()) {
            tab = 0;
            cardIndex = 0;
            aim(cardOpen, 0, true);
            cardScroll.snap(0);
            if (zone == Z_TOP && (topIndex < MAX_TABS || topIndex == TOP_SEARCH)) topIndex = 0;
            layoutLight();
        }
        updateCards();
        retarget(false);
        heroDirty = true;
        showToast(Ui.tr("Hidden. Settings > Home Screen > Picks > Continue Watching from shows them again."));
    }

    private void selectTab(int index) {
        if (index == tab) return;
        tab = index;
        cardIndex = 0;
        aim(cardOpen, 0, true);
        cardScroll.snap(0);
        updateCards();
        heroDirty = true;
    }

    private void drawLightSky(Canvas c) {
        drawnOnce = true;
        android.graphics.ColorFilter v = veil(tone(0.32f, 0.42f) * Ui.clamp(drawer.drawer.value),
                Ui.blend(0xFFFFFFFF, 0xFF000000, night));
        drawSkyLayers(c, v, false);
    }

    /** Draws the All Apps backdrop: solid black with Reduce Transparency, else blurred home backdrop + dark veil. */
    void drawSheetBackdrop(Canvas c) {
        if (Ui.reduceTransparency()) {
            c.drawColor(0xFF000000);
            return;
        }
        drawSkyLayers(c, null, true);
        c.drawColor(0x80000000);
    }

    private void drawSkyLayers(Canvas c, android.graphics.ColorFilter v, boolean blurred) {
        long up = SystemClock.uptimeMillis();
        float e = bgFadeAt == 0 ? 1 : fadeEase(bgFadeAt, up);
        boolean fading = bgFadeAt != 0;
        if (bgTo == null || (fading && bgFrom == null)) {
            if (lightGradient == null) lightGradient = Ui.gradient(h, 0xFFF5F5F7, 0xFFE2E2E7);
            if (nightGradient == null) nightGradient = Ui.gradient(h, 0xFF1C1C1E, 0xFF0B0B0D);
            fill.setColorFilter(v);
            fill.setColor(0xFF000000);
            float gradDark = clockMode() ? 1f : night;
            if (gradDark < 0.999f) {
                fill.setShader(lightGradient);
                c.drawRect(screen, fill);
            }
            if (gradDark > 0.001f) {
                fill.setShader(nightGradient);
                fill.setAlpha(Math.round(255 * gradDark));
                c.drawRect(screen, fill);
                fill.setAlpha(255);
            }
            fill.setShader(null);
            fill.setColorFilter(null);
        }
        imagePaint.setColorFilter(v);
        if (fading && bgFrom != null) drawLightImage(c, bgFrom, bgTo == null ? 1 - e : 1, blurred);
        if (bgTo != null) drawLightImage(c, bgTo, fading ? e : 1, blurred);
        imagePaint.setColorFilter(null);
    }

    private void drawLightImage(Canvas c, Backdrop b, float alpha, boolean blurred) {
        if (b.photo) {
            Bitmap img = blurred && b.clockFrost != null ? b.clockFrost : b.lightImage;
            drawImage(c, img, alpha);
            if (!b.themed && night > 0.001f) {
                fill.setShader(null);
                fill.setColorFilter(null);
                fill.setColor(Ui.alpha(0xFF0A0A12, 0.36f * night * alpha));
                c.drawRect(screen, fill);
            }
            return;
        }
        if (night < 0.999f || b.nightImage == null) drawImage(c, b.lightImage, alpha);
        if (night > 0.001f) drawImage(c, b.nightImage, alpha * night);
    }

    private void drawLightTop(Canvas c) {
        applyTone();
        if (clockMode()) {
            titleRight = 0;
            drawClock(c);
            if (playingTab != null) drawNowPlaying(c);
            return;
        }
        float x = MARGIN * k;
        float base = L_TITLE_BASE * k;
        if (!clockText.isEmpty()) {
            c.drawText(clockText, x - Ui.leftBearing(lTitle, clockText), base, lTitle);
            x += lTitle.measureText(clockText);
        }
        HomeData.Weather wx = data.weather;
        if (Prefs.weather() && !Double.isNaN(wx.temp)) {
            if (x > MARGIN * k) x += 28 * s;
            float size = 56 * s;
            String symbol = Symbols.weather(wx.code, wx.isDay);
            float sw = Symbols.width(getContext(), symbol, size);
            Symbols.draw(getContext(), c, symbol, x + sw / 2, base - Ui.halfCap(lTitle), size, lTitle.getColor());
            String deg = HomeData.degrees(wx.temp);
            x += sw + 12 * s;
            c.drawText(deg, x, base, lTitle);
            x += lTitle.measureText(deg);
        }
        if (!shortDateText.isEmpty()) {
            if (x > MARGIN * k) x += 28 * s;
            c.drawText(shortDateText, x, base, lHeaderClock);
            x += lHeaderClock.measureText(shortDateText);
        }
        titleRight = x;
        RectF sr = topRects[TOP_SEARCH];
        float sf = Ui.clamp(topFocus[TOP_SEARCH].value);
        if (sf > 0.01f) {
            float sc = 1 + 0.08f * sf, rad = sr.width() / 2 * sc;
            cell.set(sr.centerX() - rad, sr.centerY() - rad, sr.centerX() + rad, sr.centerY() + rad);
            tmp.set(cell);
            tmp.offset(0, 8 * s * sf);
            shadow.setColor(Ui.alpha(0xFF000000, tone(0.22f, 0.4f) * sf));
            shadows.draw(c, tmp, rad, SHADOW_BLUR * s, shadow);
            fill.setShader(null);
            fill.setColor(Ui.alpha(0xFFFFFFFF, sf));
            c.drawCircle(cell.centerX(), cell.centerY(), rad, fill);
            if (Ui.highContrast()) {
                focusRing.setColor(Ui.alpha(tone(L_INK, 0xFFFFFFFF), sf));
                c.drawCircle(cell.centerX(), cell.centerY(), rad + 3 * s, focusRing);
            }
        }
        Symbols.draw(getContext(), c, "search", sr.centerX(), sr.centerY(), 28 * s * (1 + 0.08f * sf),
                Ui.blend(tone(L_DIM, 0xCCFFFFFF), L_INK, sf));
        float focus = Ui.clamp(topFocus[tab].value);
        int nTabs = tabCount();
        for (int i = 0; i < nTabs; i++) {
            RectF r = topRects[i];
            if (i == tab && focus > 0.01f) {
                float sc = 1 + 0.05f * focus;
                cell.set(r.centerX() - r.width() * sc / 2, r.centerY() - r.height() * sc / 2,
                        r.centerX() + r.width() * sc / 2, r.centerY() + r.height() * sc / 2);
                float rr = cell.height() / 2;
                tmp.set(cell);
                tmp.offset(0, 8 * s * focus);
                shadow.setColor(Ui.alpha(0xFF000000, tone(0.22f, 0.4f) * focus));
                shadows.draw(c, tmp, rr, SHADOW_BLUR * s, shadow);
                fill.setShader(null);
                fill.setColor(Ui.alpha(0xFFFFFFFF, focus));
                c.drawRoundRect(cell, rr, rr, fill);
                if (Ui.highContrast()) {
                    focusRing.setColor(Ui.alpha(tone(L_INK, 0xFFFFFFFF), focus));
                    float g = 3 * s;
                    tmp.set(cell.left - g, cell.top - g, cell.right + g, cell.bottom + g);
                    c.drawRoundRect(tmp, rr + g, rr + g, focusRing);
                }
            }
            Paint p = i == tab ? lTabOn : lTab;
            if (i == tab) lTabOn.setColor(Ui.blend(tone(L_INK, WHITE), L_INK, focus));
            String label = tabLabel(i);
            c.drawText(label, r.centerX() - p.measureText(label) / 2, r.centerY() + Ui.halfCap(p), p);
        }
        layoutCards();
        int top = -1;
        int slots = isContinueTab() ? cards.size() : cardSlots;
        for (int i = 0; i < slots; i++) {
            if (cardFocus[i].value > 0.02f && (top < 0 || cardFocus[i].value > cardFocus[top].value)) top = i;
        }
        for (int i = 0; i < slots; i++) if (i != top) drawLightCard(c, i);
        if (top >= 0) drawLightCard(c, top);
        if (playingTab != null) drawNowPlaying(c);
    }

    private boolean picksOn() {
        return Recs.hasKey(getContext());
    }

    private void drawClock(Canvas c) {
        float x = MARGIN * k;
        c.drawText(dateText, x - Ui.leftBearing(lDate, dateText), L_DATE_BASE * k, lDate);
        float clockBottom = L_CLOCK_TOP * k;
        if (!clockText.isEmpty()) {
            lClock.getTextBounds(clockText, 0, clockText.length(), clockInk);
            c.drawText(clockText, x - clockInk.left, L_CLOCK_TOP * k - clockInk.top, lClock);
            clockBottom += clockInk.height();
        }
        HomeData.Weather wx = data.weather;
        if (!Prefs.weather() || Double.isNaN(wx.temp)) return;
        if (data.weatherAt != weatherLineAt || Prefs.version != weatherLinePrefs || !Ui.language.equals(weatherLineLanguage)) {
            weatherLineAt = data.weatherAt;
            weatherLinePrefs = Prefs.version;
            weatherLineLanguage = Ui.language;
            weatherTempText = HomeData.degrees(wx.temp);
            weatherLine = HomeData.condition(wx.code, wx.isDay) + "   " + HomeData.highLow(wx, "  ");
        }
        float gap = (L_CLOCK_TOP - L_DATE_BASE) * k;
        float size = 40 * s, base = clockBottom + gap + Ui.cap(lWeatherTemp);
        String symbol = Symbols.weather(wx.code, wx.isDay);
        float sw = Symbols.width(getContext(), symbol, size);
        Symbols.draw(getContext(), c, symbol, x + sw / 2, base - Ui.halfCap(lWeatherTemp), size, 0xEBFFFFFF);
        float tx = x + sw + 16 * s;
        c.drawText(weatherTempText, tx, base, lWeatherTemp);
        c.drawText(weatherLine, tx + lWeatherTemp.measureText(weatherTempText) + 18 * s, base, lWeather);
    }

    private void drawLightCard(Canvas c, int i) {
        RectF base = cardRects[i];
        if (base.right < 0 || base.left > getWidth()) return;
        Recs.Pick p = i < cards.size() ? cards.get(i) : null;
        float v = cardFocus[i].value, f = Ui.clamp(v), sc = 1 + 0.05f * v;
        float bw = base.width(), bh = base.height(), r0 = 18 * s;
        float cx = base.centerX(), cy = base.centerY() - 6 * s * v;
        cell.set(cx - bw * sc / 2, cy - bh * sc / 2, cx + bw * sc / 2, cy + bh * sc / 2);
        float r = r0 * sc;
        c.save();
        c.translate(cx, cy);
        c.scale(sc, sc);
        tmp.set(-bw / 2, -bh / 2, bw / 2, bh / 2);
        tmp.offset(0, (10 + 14 * f) * s);
        shadowDeep.setColor(Ui.alpha(0xFF000000, tone(0.14f, 0.32f) + tone(0.2f, 0.28f) * f));
        shadows.draw(c, tmp, r0, DEEP_BLUR * s, shadowDeep);
        c.restore();
        Backdrop b = p == null || p.backdrop == null ? null : recs.cardBackdrop(p, true);
        Bitmap img = b == null ? null : b.wide;
        Recs.Poster poster = recs.poster(p);
        Bitmap wImg = (img == null && poster == null && p != null && p.watch != null)
                ? watchArt.get(p.watch.pictureUri, p.watch.pictureKey, p.watch.bannerKey, p.watch.pkg)
                : null;
        boolean hasArt = poster != null || img != null || wImg != null;
        String artKey = p == null ? null : p.backdrop != null ? p.backdrop : p.watch != null ? p.watch.pictureKey : null;
        if (!Objects.equals(artKey, cardImgKey[i])) {
            cardImgKey[i] = artKey;
            cardImgWasBlank[i] = p != null && !hasArt;
            cardImgFadeAt[i] = 0;
        } else if (hasArt && cardImgWasBlank[i]) {
            cardImgWasBlank[i] = false;
            if (!Ui.reduceMotion()) {
                cardImgFadeAt[i] = SystemClock.uptimeMillis();
                wake();
            }
        }
        float imgAlpha = cardImgFadeAt[i] == 0 ? 1f
                : Ui.smoothstep(0, CARD_FADE_MS, SystemClock.uptimeMillis() - cardImgFadeAt[i]);
        if (!hasArt || imgAlpha < 0.999f) {
            fill.setShader(null);
            fill.setColor(tone(0xFFDADADF, 0xFF2C2C2E));
            c.drawRoundRect(cell, r, r, fill);
        }
        float open = Ui.clamp(cardOpen[i].value);
        if (poster != null) {
            float back = img == null ? 0 : Ui.clamp((open - 0.1f) / 0.6f);
            if (back < 0.999f) coverImage(c, poster.bitmap, poster.shader, cell, r, imgAlpha);
            if (back > 0.001f) coverImage(c, img, b.wideShader, cell, r, back * imgAlpha);
        } else if (img != null) {
            coverImage(c, img, b.wideShader, cell, r, imgAlpha);
        } else if (wImg != null) {
            coverImage(c, wImg, watchArt.shader(wImg), cell, r, imgAlpha);
        }
        if (f > 0.01f) {
            if (lightSheens.length != cardRects.length) {
                lightSheens = new LinearGradient[cardRects.length];
                lightRims = new LinearGradient[cardRects.length];
                sheenW = new float[cardRects.length];
                sheenH = new float[cardRects.length];
            }
            if (lightSheens[i] == null) {
                lightSheens[i] = new LinearGradient(-0.5f, -0.5f, 0, 0.5f, 0x38FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP);
                lightRims[i] = new LinearGradient(0, -0.5f, 0, 0.5f, 0xE6FFFFFF, 0x59FFFFFF, Shader.TileMode.CLAMP);
                sheenW[i] = 0;
            }
            if (sheenW[i] != bw || sheenH[i] != bh) {
                sheenW[i] = bw;
                sheenH[i] = bh;
                imageMatrix.setScale(bw, bh);
                lightSheens[i].setLocalMatrix(imageMatrix);
                lightRims[i].setLocalMatrix(imageMatrix);
            }
            int alpha = Math.round(255 * f);
            c.save();
            c.translate(cx, cy);
            c.scale(sc, sc);
            tmp.set(-bw / 2, -bh / 2, bw / 2, bh / 2);
            sheen.setShader(lightSheens[i]);
            sheen.setAlpha(alpha);
            c.drawRoundRect(tmp, r0, r0, sheen);
            sheen.setAlpha(255);
            rim.setShader(lightRims[i]);
            rim.setAlpha(alpha);
            rim.setStrokeWidth(2.5f * s / sc);
            c.drawRoundRect(tmp, r0, r0, rim);
            rim.setStrokeWidth(2.5f * s);
            rim.setAlpha(255);
            c.restore();
            if (Ui.highContrast()) {
                focusRing.setColor(Ui.alpha(tone(L_INK, 0xFFFFFFFF), f));
                float g = 3 * s;
                tmp.set(cell.left - g, cell.top - g, cell.right + g, cell.bottom + g);
                c.drawRoundRect(tmp, r + g, r + g, focusRing);
            }
        }
        float maxTextW = Math.min(bw, CONTENT_R * k - base.left);
        if (p == null || base.left < 0 || maxTextW < 40 * s) return;
        int intW = Math.round(maxTextW);
        if (fittedCardPick[i] != p || fittedCardW[i] != intW
                || !Objects.equals(fittedCardMetaSrc[i], p.meta)
                || !Objects.equals(fittedCardOverviewSrc[i], p.overview)) {
            fittedCardPick[i] = p;
            fittedCardMetaSrc[i] = p.meta;
            fittedCardOverviewSrc[i] = p.overview;
            fittedCardW[i] = intW;
            fitPaint.set(lCardTitle);
            String rawTitle = p.title == null ? "" : p.title;
            fittedCardTitle[i] = TextUtils.ellipsize(rawTitle, fitPaint, maxTextW, TextUtils.TruncateAt.END).toString();
            if (p.meta != null && !p.meta.isEmpty()) {
                fitPaint.set(lCardMeta);
                fittedCardMeta[i] = TextUtils.ellipsize(p.meta, fitPaint, maxTextW, TextUtils.TruncateAt.END).toString();
            } else {
                fittedCardMeta[i] = "";
            }
            if (p.overview != null && !p.overview.isEmpty() && intW > 0) {
                fittedCardOverview[i] = StaticLayout.Builder.obtain(p.overview, 0, p.overview.length(), lCardOverview, intW)
                        .setMaxLines(3)
                        .setEllipsize(TextUtils.TruncateAt.END)
                        .setLineSpacing(0, 1.12f)
                        .setIncludePad(false)
                        .build();
            } else {
                fittedCardOverview[i] = null;
            }
        }
        Paint titleP = f > 0.5f ? lCardTitle : lTab;
        int origTitleColor = titleP.getColor();
        if (f > 0.01f && f < 0.99f) titleP.setColor(Ui.blend(lTab.getColor(), lCardTitle.getColor(), f));
        else if (f <= 0.01f) titleP.setColor(Ui.blend(lTab.getColor(), lCardTitle.getColor(), 0.55f));
        boolean large = Prefs.largeText();
        c.drawText(fittedCardTitle[i], base.left, base.bottom + (large ? 44 : 40) * s, titleP);
        titleP.setColor(origTitleColor);
        float detailsAlpha = Ui.clamp((open - 0.35f) / 0.65f);
        if (detailsAlpha > 0.01f) {
            if (!fittedCardMeta[i].isEmpty()) {
                int a = lCardMeta.getAlpha();
                lCardMeta.setAlpha(Math.round(a * detailsAlpha));
                c.drawText(fittedCardMeta[i], base.left, base.bottom + (large ? 78 : 70) * s, lCardMeta);
                lCardMeta.setAlpha(a);
            }
            if (fittedCardOverview[i] != null) {
                int a = lCardOverview.getAlpha();
                lCardOverview.setAlpha(Math.round(a * detailsAlpha * 0.88f));
                c.save();
                c.translate(base.left, base.bottom + (large ? 92 : 82) * s);
                fittedCardOverview[i].draw(c);
                c.restore();
                lCardOverview.setAlpha(a);
            }
        }
    }

    private void drawLightButtons(Canvas c) {
        applyTone();
        for (int i = 0; i < lightButtons.size(); i++) {
            HomeApps.Item it = lightButtons.get(i);
            RectF r = topRects[MAX_TABS + i];
            float f = Ui.clamp(topFocus[MAX_TABS + i].value), sc = 1 + 0.1f * f, rad = r.width() / 2 * sc;
            cell.set(r.centerX() - rad, r.centerY() - rad, r.centerX() + rad, r.centerY() + rad);
            tmp.set(cell);
            tmp.offset(0, (6 + 8 * f) * s);
            shadow.setColor(Ui.alpha(0xFF000000, tone(0.1f, 0.3f) + tone(0.14f, 0.2f) * f));
            shadows.draw(c, tmp, rad, SHADOW_BLUR * s, shadow);
            scene.liquid(c, cell, rad, tone(0xFFFFFFFF, SMOKE), tone(0.55f, 0.5f), tone(0.02f, 0.01f), 12 * s, 8 * s,
                    tone(0.6f, 0.45f), 1 - f);
            if (f > 0.01f) {
                fill.setShader(null);
                fill.setColor(Ui.alpha(0xFFFFFFFF, f));
                c.drawCircle(cell.centerX(), cell.centerY(), rad, fill);
                if (Ui.highContrast()) {
                    focusRing.setColor(Ui.alpha(tone(L_INK, 0xFFFFFFFF), f));
                    c.drawCircle(cell.centerX(), cell.centerY(), rad + 3 * s, focusRing);
                }
            }
            Symbols.draw(getContext(), c, it.symbol, cell.centerX(), cell.centerY(), 27 * s * sc,
                    Ui.blend(tone(L_INK, 0xEBFFFFFF), L_INK, f));
            if (f > 0.01f) {
                String label = it.label;
                float half = lTip.measureText(label) / 2;
                float x = Math.min(r.centerX(), CONTENT_R * k - half);
                lTip.setAlpha(Math.round(255 * f));
                c.drawText(label, x, r.bottom + (36 + 4 * f) * s, lTip);
            }
        }
        if (sleepText.isEmpty()) return;
        float right = (lightButtons.isEmpty() ? CONTENT_R * k : topRects[MAX_TABS].left) - 24 * s, cy = L_BUTTON_CY * k;
        float tw = lQuote.measureText(sleepText), size = lQuote.getTextSize();
        c.drawText(sleepText, right - tw, cy + Ui.halfCap(lQuote), lQuote);
        Symbols.draw(getContext(), c, "bedtime", right - tw - size * 0.9f, cy, size, lQuote.getColor());
    }

    private int settingsTopIndex() {
        List<String> keys = new ArrayList<>(lightButtons.size());
        for (HomeApps.Item it : lightButtons) keys.add(it.key);
        int idx = HomeAppsRules.topSettingsIndex(keys);
        return MAX_TABS + Math.max(0, idx);
    }

    private boolean moveLight(int dx, int dy) {
        if (dx == 0 && dy != 0 && (zone == Z_SHELF || zone == Z_CARDS || zone == Z_TOP)) {
            if (zone == Z_SHELF && dy > 0) return false;
            boolean topIsTabOrSearch = topIndex < MAX_TABS || topIndex == TOP_SEARCH;
            HomeFocusRules.Move m = HomeFocusRules.verticalMove(
                    zone, dy, picksMode(), !cards.isEmpty(), !lightButtons.isEmpty(),
                    topIsTabOrSearch, tab, settingsTopIndex());
            if (m == null) return true;
            zone = m.zone;
            if (zone == Z_TOP) topIndex = m.index;
            else if (zone == Z_CARDS) cardIndex = m.index;
            else if (zone == Z_SHELF) shelfIndex = m.index;
            retarget(false);
            click.move();
            return true;
        }
        switch (zone) {
            case Z_SHELF:
                return false;
            case Z_CARDS:
                if (dx != 0) {
                    int next = Math.max(0, Math.min(cards.size() - 1, cardIndex + dx));
                    if (next == cardIndex) return true;
                    cardIndex = next;
                } else {
                    return true;
                }
                break;
            case Z_TOP:
                if (dx != 0) {
                    int next = topIndex;
                    int nTabs = tabCount();
                    if (dx > 0) {
                        if (picksMode() && topIndex == TOP_SEARCH) next = 0;
                        else if (picksMode() && topIndex < nTabs - 1) next = topIndex + 1;
                        else if (topIndex < MAX_TABS && !lightButtons.isEmpty()) next = MAX_TABS;
                        else if (topIndex >= MAX_TABS && topIndex < MAX_TABS + lightButtons.size() - 1) next = topIndex + 1;
                    } else {
                        if (topIndex > MAX_TABS && topIndex < TOP_SEARCH) next = topIndex - 1;
                        else if (topIndex == MAX_TABS && picksMode()) next = nTabs - 1;
                        else if (picksMode() && topIndex > 0 && topIndex < nTabs) next = topIndex - 1;
                        else if (picksMode() && topIndex == 0) next = TOP_SEARCH;
                    }
                    if (next == topIndex) return true;
                    int prevZone = zone, prevIndex = topIndex;
                    topIndex = next;
                    if (topIndex < nTabs) selectTab(topIndex);
                    if (topIndex == TOP_SEARCH) {
                        retarget(false);
                        openSearch(prevZone, prevIndex);
                        return true;
                    }
                } else {
                    return true;
                }
                break;
            default:
                return false;
        }
        retarget(false);
        click.move();
        return true;
    }

    private void openSearch(int returnZone, int returnIndex) {
        searchReturnZone = returnZone;
        searchReturnIndex = returnIndex;
        click.open();
        TmdbSearchDialog.show(activity, recs, dark() >= 0.5f, this::restoreFocusAfterSearch);
    }

    private void restoreFocusAfterSearch() {
        int savedZone = searchReturnZone;
        int savedIndex = searchReturnIndex;
        searchReturnZone = -1;
        searchReturnIndex = -1;
        if (sheet.open || drawer.open || menuPanel.open || quickPanel.open) return;
        HomeFocusRules.Move target = HomeFocusRules.restoreAfterSearch(
                savedZone, savedIndex, picksMode(), tabCount(), tab,
                lightButtons.size(), cards.size(), shelf.size(), MAX_TABS, TOP_SEARCH);
        zone = target.zone;
        if (zone == Z_TOP) {
            topIndex = target.index;
            if (picksMode() && topIndex < tabCount()) selectTab(topIndex);
        } else if (zone == Z_CARDS) {
            cardIndex = target.index;
        } else if (zone == Z_SHELF) {
            shelfIndex = target.index;
        }
        retarget(false);
        wake();
    }

    static void snap(RectF r) {
        r.set(Math.round(r.left), Math.round(r.top), Math.round(r.right), Math.round(r.bottom));
    }
}
