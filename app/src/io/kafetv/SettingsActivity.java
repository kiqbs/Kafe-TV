package io.kafetv;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.InputType;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.Choreographer;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeProvider;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Kafe TV's settings (the app's icon, "All Apps", or the gear on the home screen), in the style of Apple TV's
 * settings: the big symbol and title on the left, the list on the right with the focused row in white. "Home screen"
 * opens the Kafe TV / Original choice (with a check on the current one); the switch runs in the main process
 * (HomeMode) and this screen only asks for it and follows the state file.
 */
public class SettingsActivity extends Activity {
    static final String EXTRA_MANAGE_CATEGORIES = "manage_categories";

    private SettingsView view;
    private DreamView preview;   // "Screensaver": the screensaver right here, without changing the system setting

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (openFireHome(getIntent())) return;
        Watchdog.install(this);

        Ui.init(this);
        SleepTimer.listen(this);   // :home may start here, from the launcher icon
        SleepTimer.check(this);
        view = new SettingsView(this, getIntent().getBooleanExtra(EXTRA_MANAGE_CATEGORIES, false));
        setContentView(view);
    }

    /**
     * Fire TV: Amazon keeps the Home button, so the app's icon opens the home screen (FireHomeActivity) directly;
     * the gear on the home screen opens these settings (no launcher category).
     */
    private boolean openFireHome(Intent intent) {
        if (!HomeMode.AMAZON || intent == null || !(intent.hasCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
                || intent.hasCategory(Intent.CATEGORY_LAUNCHER)) || intent.getBooleanExtra("screensaver", false)) {
            return false;
        }
        startActivity(new Intent(this, FireHomeActivity.class));
        finish();
        return true;
    }

    @Override protected void onResume() {
        super.onResume();
        if (view == null) return;
        view.resume();
        Updater.resumePendingInstall(this);
        // From ADB: am start -n io.kafetv/.SettingsActivity --ez screensaver true (straight to the preview).
        if (preview == null && getIntent().getBooleanExtra("screensaver", false)) {
            getIntent().removeExtra("screensaver");
            view.pause();
            showPreview();
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (openFireHome(intent)) return;
        setIntent(intent);
        if (view != null) {
            if (intent != null && intent.getBooleanExtra(EXTRA_MANAGE_CATEGORIES, false)) {
                view.openCategoriesRoot();
            } else {
                view.resetFromCategoriesIfNeeded();
            }
        }
    }

    @Override protected void onPause() {
        closePreview();     // before pausing the view: closing the preview resumes it (view.resume)
        if (view != null) view.pause();
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (view != null) {
            view.stopKeyPage();
            view.stopTraktFlow();
            view.stopPhotoPage();
            view.stopRemotePage();
            view.release();
        }
        super.onDestroy();
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (preview != null) {
            switch (event.getKeyCode()) {
                case KeyEvent.KEYCODE_DPAD_UP:
                case KeyEvent.KEYCODE_DPAD_DOWN:
                case KeyEvent.KEYCODE_DPAD_LEFT:
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_BACK:
                    if (event.getAction() == KeyEvent.ACTION_UP) {
                        boolean ok = event.getKeyCode() == KeyEvent.KEYCODE_DPAD_CENTER || event.getKeyCode() == KeyEvent.KEYCODE_ENTER;
                        if (ok && Prefs.saverWatch()) preview.watch();
                        closePreview();
                    }
                    return true;
                default:
                    return super.dispatchKeyEvent(event);
            }
        }
        if (view.onKey(event)) return true;
        return super.dispatchKeyEvent(event);
    }

    void showPreview() {
        preview = new DreamView(this);
        setContentView(preview);
        preview.start();
    }

    private void closePreview() {
        if (preview == null) return;
        preview.stop();
        preview = null;
        setContentView(view);
        view.resume();
    }

    static final class SettingsView extends View implements Choreographer.FrameCallback {
        private static final int MAIN = 0, HOME_CHOICE = 1, HOME_SETTINGS = 2, PICKS = 3, SAVER = 4, WEATHER = 5,
                GENERAL = 6, REMOTE_KEYS = 7, POWER = 8, PICKER = 9, SHELF_EDIT = 10, TMDB_KEY = 11, PICK_FROM = 12,
                WATCH_APPS = 13, MY_PHOTOS = 14, REMOTE_PAGE = 15, ACCESSIBILITY = 16, APPEARANCE = 17, REMOTES_DEVICES = 18,
                UPDATE = 19, CAT_LIST = 20, CAT_APPS = 21, TRAKT = 22;
        private static final int KIND_ACTION = 0, KIND_NAV = 1, KIND_TOGGLE = 2, KIND_CYCLE = 3;
        private static final float LIST_ROW_H = 68, LIST_ROW_GAP = 6;
        private static final int PICK_VISIBLE = 9;
        private static final float LIST_X = 1000, LIST_R = 1824, LIST_TOP = 186, ROW_GAP = 8, CHOICE_H = 104;
        private static final float COL_STRIDE = 904;
        private static final int AMBER_DARK = 0xFFF47D42, AMBER_LIGHT = 0xFFC8551E;
        private static final int LIGHT_BG = 0xFFEBEBF0, DARK_BG = 0xFF141933, DARK_SURFACE = 0xFF23284D;
        private static final int ACCENT_CYAN = 0xFF48BFE3, ACCENT_CYAN_LIGHT = 0xFF0E7FA8, ACCENT_VIOLET = 0xFF6B7BB8;

        private static final class NavPane {
            final int screen;
            int focus, scroll;
            String[] why;
            int whyState = -1, whyScroll = -1;
            StaticLayout hintLayout;
            String hintShown;

            NavPane(int screen, int focus, int scroll) {
                this.screen = screen;
                this.focus = focus;
                this.scroll = scroll;
            }
        }

        private final SettingsActivity activity;
        private final String appVersion;
        private boolean night = true;
        private int a11yMask = -1;
        private Paint bgPaint, focusBorder, focusGlow, parentPillPaint, switchTrackPaint, switchThumbPaint, dimScrimPaint;
        private TextPaint subHintText;
        private final Handler handler = new Handler(Looper.getMainLooper());
        private final Spring[] pop = new Spring[12];
        private final Spring cameraDepth = new Spring(0.32f, 0.92f, 0);
        private final List<NavPane> navStack = new ArrayList<>();
        private NavPane exitingPane;
        private int exitingDepth;
        private boolean drawingActivePane = true;
        private NavPane drawingPane;
        private final List<String> appPkgs = new ArrayList<>(), appLabels = new ArrayList<>();
        private boolean appsLoading;
        private int appsLoadGen;
        private String[] cachedKeyValues;
        private String airplayName = "";
        private int cachedPhotoCount;

        private final List<String> pickLabels = new ArrayList<>();
        private final List<String[]> shelfRows = new ArrayList<>();
        private final List<String[]> shelfFixed = new ArrayList<>();
        private final List<String> shelfOrder = new ArrayList<>();
        private boolean editingTop, shelfLoading;
        private int shelfLoadGen;
        private final List<String[]> catApps = new ArrayList<>();   // [pkg, label, category]
        private String catTarget = HomeAppsRules.CAT_STREAMING;
        private boolean catLoading;
        private int catLoadGen;

        private int servicesOn, servicesTotal;
        private final List<String[]> services = new ArrayList<>();
        private int pickFor, pickCurrent, pickScroll;
        private static final int PICK_CITY = 0, PICK_LANGUAGE = -1, PICK_SLEEP = -2, PICK_PLACE = -3, PICK_OPEN_WITH = -4;
        private final List<String[]> choices = new ArrayList<>();
        private String choiceNow = "";
        private final List<String[]> cities = new ArrayList<>();
        private String cityStatus = "";

        private KeyPage keyPage;
        private boolean keyChecking;
        private boolean keyForTopContent;
        private final QrPairingScreen keyQrScreen = new QrPairingScreen();

        private TraktPage traktPage;
        private boolean traktBusy;
        private boolean traktPolling;
        private int traktFlowGen;
        private final QrPairingScreen traktQrScreen = new QrPairingScreen();

        private PhotoPage photoPage;
        private final QrPairingScreen photoQrScreen = new QrPairingScreen();
        private RemotePage remotePage;
        private boolean remoteForBackup;
        private final QrPairingScreen remoteQrScreen = new QrPairingScreen();

        private Paint keyHeading, keyUrl, qrPaint, qrSlot;

        private List<String[]> watchApps;
        private int watchScan, watchHiddenCount;
        private final RectF tmp = new RectF(), rowRect = new RectF(), focusBox = new RectF();
        private JSONObject state = new JSONObject(), recs = new JSONObject();
        private boolean hasKey;
        private int screen = MAIN, focus;
        private boolean running, animating, okDown, backDown, wasBusy;
        private StaticLayout errorLayout;
        private Toast whyToast;
        private String[] whyRows;
        private int whyScreen = -1, whyScroll = -1;
        private int sleepLeft;
        private int whyState = -1;
        private String errorShown;
        private final Spoken spoken;
        private final Click click;
        private long startedAt, lastNanos, pendingAt;
        private int w, h;
        private float k = 1;
        private Paint title, subtitle, version, rowLabel, rowValue, rowSub, header, cellLabel, cellValue, warn, spinner, white, shadow, subHeading, subHint;
        private TextPaint notice, warnText, rowLabelFit, rowValueFit;

        private final Runnable poll = new Runnable() {
            @Override public void run() {
                if (!running) return;
                boolean nowNight = HomeData.get(getContext()).isNight(System.currentTimeMillis());
                if (nowNight != night) {
                    night = nowNight;
                    applyTheme();
                }
                state = HomeMode.state(getContext());
                sleepLeft = SleepTimer.minutesLeft(getContext());
                hasKey = Recs.hasKey(getContext());
                recs = Recs.status(getContext());
                boolean nowBusy = !busyText().isEmpty();
                if (nowBusy) pendingAt = 0;
                int whyNow = (freeActive() ? 1 : 0) | (Capabilities.refused(getContext(), Capabilities.OVERLAY) ? 2 : 0)
                        | (Capabilities.refused(getContext(), Capabilities.LISTENER) ? 4 : 0);
                if (whyNow != whyState) whyRows = null;
                whyState = whyNow;
                JSONArray notices = state.optJSONArray("notices");
                if (wasBusy && !nowBusy && notices != null && notices.length() > 0) {
                    JSONObject newest = notices.optJSONObject(0);
                    if (newest != null) announceForAccessibility(newest.optString("text"));
                }
                wasBusy = nowBusy;
                wake();
                handler.postDelayed(this, busy() ? 500 : 2000);
            }
        };

        private final Updater.Listener updateListener = () -> {
            if (screen == UPDATE) {
                int count = rowCount();
                if (focus >= count) focus = Math.max(0, count - 1);
                syncTopPane();
            }
            wake();
        };

        private final Bitmap appIcon;
        private final RectF iconRect = new RectF();
        private final Paint iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);

        SettingsView(SettingsActivity a, boolean startCategories) {
            super(a);
            activity = a;
            click = new Click(a);
            appVersion = versionName(a);
            appIcon = BitmapFactory.decodeResource(a.getResources(), R.drawable.icon);
            if (startCategories) {
                screen = CAT_LIST;
                navStack.add(new NavPane(CAT_LIST, 0, 0));
                loadCategoryAppsAsync();
            } else {
                navStack.add(new NavPane(MAIN, 0, 0));
            }
            for (int i = 0; i < pop.length; i++) pop[i] = new Spring(0.28f, 0.85f, 0);
            night = HomeData.get(a).isNight(System.currentTimeMillis());
            setFocusable(true);
            setContentDescription("Kafe TV");

            spoken = new Spoken(this, new Spoken.Source() {
                @Override public void items(List<Integer> out) { for (int i = 1; i <= rowCount(); i++) out.add(i); }
                @Override public String text(int id) { return id >= 1 && id <= rowCount() ? rowText(id - 1) : ""; }
                @Override public boolean bounds(int id, Rect out) {
                    if (id < 1 || id > rowCount()) return false;
                    rowBox(id - 1).round(out);
                    return true;
                }
                @Override public int focused() { return focus + 1; }
                @Override public void focus(int id) {
                    if (screen == HOME_SETTINGS && focus == HS_TOP && id - 1 != focus) commitWatch();
                    if (id - 1 != focus) click.move();
                    focus = id - 1;
                    wake();
                }
                @Override public void click(int id) { activate(); }
            });
        }

        void release() { click.release(); }

        @Override public AccessibilityNodeProvider getAccessibilityNodeProvider() {
            return spoken;
        }

        private String rowText(int row) {
            String why = unavailable(row);
            return why == null ? rowValueText(row) : rowValueText(row) + ", " + Ui.tr("Unavailable") + ". " + why;
        }

        private String rowValueText(int row) {
            switch (screen) {
                case MAIN: {
                    int id = mainRows()[row];
                    if (id == M_GENERAL && busy()) {
                        String busyText = busyText();
                        String value = busyText.isEmpty() ? Ui.tr("Starting…") : busyText;
                        return Ui.tr("General") + ", " + value;
                    }
                    String[] names = {Ui.tr("General"), Ui.tr("Appearance"), Ui.tr("Home Screen"),
                            Ui.tr("Remotes & Devices"), Ui.tr("Accessibility"), Ui.tr("TV Settings")};
                    return id < names.length ? names[id] : "";
                }
                case HOME_CHOICE: {
                    String name = row == 0 ? "Kafe TV, " + Ui.tr("no ads, with the new screensaver")
                            : "Original, " + Ui.tr("the TV's factory home screen");
                    boolean inUse = (row == 0) == freeActive();
                    return name + (inUse ? Ui.tr(". In use") : "") + ", " + Ui.trf("{i} of {n}", "i", row + 1, "n", 2);
                }
                case SAVER:
                    if (row == SV_PREVIEW) return Ui.tr("Screensaver, preview");
                    // fall through
                case GENERAL:
                case APPEARANCE:
                case HOME_SETTINGS:
                case REMOTES_DEVICES:
                case PICKS:
                case WEATHER:
                case ACCESSIBILITY:
                case REMOTE_KEYS:
                case POWER:
                case UPDATE: {
                    boolean keys = screen == REMOTE_KEYS;
                    String[] labels = listLabels(), values = listValues();
                    int at = keys ? row : pickScroll + row;
                    return at >= labels.length ? "" : values[at].isEmpty() || values[at].equals("›") ? labels[at] : labels[at] + ", " + values[at];
                }
                case PICKER: {
                    int at = pickScroll + row;
                    if (at >= pickLabels.size()) return "";
                    return pickLabels.get(at) + (at == pickCurrent ? Ui.tr(", selected") : "")
                            + ", " + Ui.trf("{i} of {n}", "i", at + 1, "n", pickLabels.size());
                }
                case PICK_FROM: {
                    int at = pickScroll + row;
                    if (at >= services.size()) return "";
                    return services.get(at)[1] + ", " + onOff(!Prefs.serviceOff(services.get(at)[0])) + ", " + Ui.trf("{i} of {n}", "i", at + 1, "n", services.size());
                }
                case CAT_LIST: {
                    if (row < 0 || row >= HomeAppsRules.CATEGORIES.length) return "";
                    String cat = HomeAppsRules.CATEGORIES[row];
                    return HomeApps.categoryLabel(cat) + ", " + countAppsInCategory(cat);
                }
                case CAT_APPS: {
                    int at = pickScroll + row;
                    if (at >= catApps.size()) return "";
                    String[] app = catApps.get(at);
                    boolean inCat = catTarget.equals(app[2]);
                    return app[1] + ", " + onOff(inCat) + ", " + Ui.trf("{i} of {n}", "i", at + 1, "n", catApps.size());
                }
                case WATCH_APPS: {
                    int at = pickScroll + row;
                    if (watchApps == null || at >= listSize()) return "";
                    if (at == watchApps.size()) return hiddenLabel();
                    String[] app = watchApps.get(at);
                    return app[1] + ", " + onOff(!Prefs.watchOff().contains(app[0])) + ", "
                            + Ui.trf("{i} of {n}", "i", at + 1, "n", watchApps.size());
                }
                case SHELF_EDIT: {
                    int at = pickScroll + row;
                    if (at >= shelfRows.size()) return "";
                    String[] app = shelfRows.get(at);
                    int place = shelfOrder.indexOf(app[0]);
                    if (editingTop) {
                        return app[1] + ", " + (place >= 0 ? Ui.trf("in the top buttons, place {n}", "n", place + 1)
                                : Ui.tr("not in the top buttons"));
                    }
                    return app[1] + ", " + (place >= 0 ? Ui.trf("on the shelf, place {n}", "n", place + 1)
                            : Ui.tr("not on the shelf"));
                }
                case TMDB_KEY:
                    return keyQrScreen.talkBackText(row, SettingsView::keyLabel);
                case TRAKT:
                    return traktQrScreen.talkBackText(row, SettingsView::traktLabel);
                case MY_PHOTOS:
                    return photoQrScreen.talkBackText(row, SettingsView::photoLabel);
                case REMOTE_PAGE:
                    return remoteQrScreen.talkBackText(row, SettingsView::remoteLabel);
                default:
                    return "";
            }
        }

        private RectF rowBox(int row) {
            float top, height;
            if (screen == HOME_CHOICE) {
                top = LIST_TOP + 20 + row * (CHOICE_H + ROW_GAP);
                height = CHOICE_H;
            } else {
                top = LIST_TOP + 20 + row * (LIST_ROW_H + LIST_ROW_GAP);
                height = LIST_ROW_H;
            }
            focusBox.set(LIST_X * k, top * k, LIST_R * k, (top + height) * k);
            focusBox.offset((w - 1920 * k) / 2f, (h - 1080 * k) / 2f);
            return focusBox;
        }

        private void refreshPhotoCount() {
            cachedPhotoCount = Photos.files(getContext()).size();
        }

        private void refreshAirPlayName() {
            if (!Config.LITE) airplayName = AirPlayServer.deviceName(getContext());
        }

        private void refreshKeyValues() {
            String[] v = new String[Prefs.KEYS.length];
            for (int i = 0; i < v.length; i++) {
                if (appsLoading) {
                    v[i] = "…";
                } else {
                    int at = appPkgs.indexOf(Prefs.keyApp(Prefs.KEYS[i]));
                    v[i] = at >= 0 ? appLabels.get(at) : Ui.tr("Not installed");
                }
            }
            cachedKeyValues = v;
        }

        private void syncPopTargets(boolean snap) {
            int n = rowCount();
            for (int i = 0; i < pop.length; i++) {
                float t = i == focus && i < n ? 1 : 0;
                pop[i].target = t;
                if (snap) pop[i].snap(t);
            }
        }

        private void wake() {
            syncPopTargets(false);
            invalidate();
            if (!running || animating) return;
            boolean need = busy() || !cameraDepth.settled();
            for (Spring s : pop) need |= !s.settled();
            if (need) {
                animating = true;
                lastNanos = 0;
                Choreographer.getInstance().postFrameCallback(this);
            }
        }

        void resume() {
            if (running) return;
            running = true;
            animating = false;
            night = HomeData.get(getContext()).isNight(System.currentTimeMillis());
            if (w > 0 && Prefs.accessibilityMask() != a11yMask) rebuildPaints();
            applyTheme();
            refreshAirPlayName();
            refreshPhotoCount();
            whyRows = null;
            startedAt = SystemClock.uptimeMillis();
            lastNanos = 0;
            handler.post(poll);
            if (watchGrantPending) handler.postDelayed(askWatch, WATCH_GRANT_MS);
            syncPopTargets(true);
            wake();
            Updater.addListener(updateListener);
            Updater.silentCheckIfDue(getContext());
            spoken.readAgain();
            Photos.importInbox(getContext(), () -> {
                refreshPhotoCount();
                wake();
            });
        }

        void pause() {
            commitWatch();
            running = false;
            animating = false;
            handler.removeCallbacks(poll);
            handler.removeCallbacks(askWatch);
            Updater.removeListener(updateListener);
            Choreographer.getInstance().removeFrameCallback(this);
            if (keyPage != null) {
                stopKeyPage();
                setKeyStatus(Ui.tr("This code has expired."), false);
                keyRowsChanged();
            }
            if (traktPage != null || traktPolling) {
                stopTraktFlow();
                if (screen == TRAKT) {
                    setTraktStatus(Ui.tr("This code has expired."), false);
                    traktRowsChanged();
                }
            }
            if (photoPage != null) {
                stopPhotoPage();
                setPhotoStatus(Ui.tr("This code has expired."), false);
                photosRowsChanged();
            }
            if (remotePage != null) {
                stopRemotePage();
                setRemoteStatus(Ui.tr("This code has expired."), false);
                remoteRowsChanged();
            }
        }

        @Override public void doFrame(long frameTimeNanos) {
            animating = false;
            if (!running) return;
            float dt = lastNanos == 0 ? 1 / 60f : Math.min(0.05f, (frameTimeNanos - lastNanos) / 1e9f);
            lastNanos = frameTimeNanos;
            syncPopTargets(false);
            boolean moving = busy();
            moving |= cameraDepth.step(dt);
            if (cameraDepth.settled()) exitingPane = null;
            for (Spring s : pop) moving |= s.step(dt);
            invalidate();
            if (moving) {
                animating = true;
                Choreographer.getInstance().postFrameCallback(this);
            }
        }

        private int tone(int onLight, int onDark) {
            return night ? onDark : onLight;
        }

        private int rowInk(int restAlpha, int focusAlpha, float f) {
            int rgb = night ? 0xFFFFFF : 0x1C1C1E;
            return Ui.blend((restAlpha << 24) | rgb, (focusAlpha << 24) | rgb, f);
        }

        private int activeInk() {
            return tone(ACCENT_CYAN_LIGHT, ACCENT_CYAN);
        }

        private void applyTheme() {
            if (title == null) return;
            boolean hc = Ui.highContrast();
            title.setColor(tone(0xFF1D1D1F, 0xFFFFFFFF));
            subtitle.setColor(tone(hc ? 0xD91D1D1F : 0x991D1D1F, hc ? 0xE6FFFFFF : 0xCCB8C1E0));
            version.setColor(tone(hc ? 0xB31D1D1F : 0x801D1D1F, hc ? 0xCCB8C1E0 : 0x99B8C1E0));
            header.setColor(tone(hc ? 0xCC1D1D1F : 0x801D1D1F, hc ? 0xE6B8C1E0 : 0xA6B8C1E0));
            cellLabel.setColor(tone(hc ? 0xFF1D1D1F : 0xD91D1D1F, hc ? 0xFFFFFFFF : 0xE6FFFFFF));
            cellValue.setColor(tone(hc ? 0xFF1D1D1F : 0xD91D1D1F, hc ? 0xFFFFFFFF : 0xE6FFFFFF));
            warn.setColor(tone(AMBER_LIGHT, AMBER_DARK));
            warnText.setColor(tone(AMBER_LIGHT, AMBER_DARK));
            notice.setColor(tone(hc ? 0xE61D1D1F : 0xB31D1D1F, hc ? 0xE6FFFFFF : 0xCCB8C1E0));
            white.setColor(tone(0xFFFFFFFF, DARK_SURFACE));
            if (focusBorder != null) {
                focusBorder.setColor(tone(hc ? 0xFF141933 : Ui.alpha(ACCENT_VIOLET, 0.45f), ACCENT_CYAN));
                focusBorder.setStrokeWidth((hc ? 4.0f : 2.5f) * k);
            }
            if (parentPillPaint != null) {
                parentPillPaint.setColor(tone(hc ? 0x26141933 : 0x14141933, hc ? 0x38FFFFFF : 0x20FFFFFF));
            }
            keyHeading.setColor(tone(0xFF1D1D1F, 0xFFFFFFFF));
            keyUrl.setColor(tone(0xF21D1D1F, 0xF2FFFFFF));
            qrSlot.setColor(tone(0x14141933, 0xCC23284D));
            subHeading.setColor(tone(0xFF1D1D1F, 0xFFFFFFFF));
            subHint.setColor(tone(hc ? 0xD91D1D1F : 0x991D1D1F, hc ? 0xE6FFFFFF : 0xCCB8C1E0));
            if (subHintText != null) subHintText.setColor(subHint.getColor());
            keyQrScreen.rebuildLayouts(notice, warnText, k);
            traktQrScreen.rebuildLayouts(notice, warnText, k);
            photoQrScreen.rebuildLayouts(notice, warnText, k);
            remoteQrScreen.rebuildLayouts(notice, warnText, k);
            errorShown = null;
            clearPaneHints();
        }

        private void clearPaneHints() {
            for (NavPane p : navStack) {
                p.hintLayout = null;
                p.hintShown = null;
            }
            if (exitingPane != null) {
                exitingPane.hintLayout = null;
                exitingPane.hintShown = null;
            }
        }

        private void rebuildPaints() {
            if (w == 0) return;
            a11yMask = Prefs.accessibilityMask();
            float ts = Ui.textScale();
            float titleScale = Prefs.largeText() ? 1.10f : 1f;
            title = Ui.text(Ui.displaySemibold, 50 * k * titleScale, 0xFFFFFFFF);
            title.setTextAlign(Paint.Align.CENTER);
            subtitle = Ui.text(Ui.regular, 26 * k * ts, 0x99FFFFFF);
            subtitle.setTextAlign(Paint.Align.CENTER);
            version = Ui.text(Ui.regular, 22 * k * ts, 0x66FFFFFF);
            version.setTextAlign(Paint.Align.CENTER);
            rowLabel = Ui.text(Ui.medium, 30 * k * ts, 0xF2FFFFFF);
            rowLabelFit = new TextPaint(rowLabel);
            rowValue = Ui.text(Ui.regular, 28 * k * ts, 0x8CFFFFFF);
            rowValue.setTextAlign(Paint.Align.RIGHT);
            rowValueFit = new TextPaint(rowValue);
            rowSub = Ui.text(Ui.regular, 23 * k * ts, 0x8CFFFFFF);
            header = Ui.text(Ui.semibold, 21 * k * ts, 0x73FFFFFF);
            header.setLetterSpacing(0.06f);
            cellLabel = Ui.text(Ui.regular, 25 * k * ts, 0xD9FFFFFF);
            cellValue = Ui.numbers(Ui.regular, 25 * k * ts, 0xD9FFFFFF);
            cellValue.setTextAlign(Paint.Align.RIGHT);
            warn = Ui.text(Ui.regular, 23 * k * ts, AMBER_DARK);
            warnText = new TextPaint(warn);
            notice = new TextPaint(Ui.text(Ui.regular, 23 * k * ts, 0xB3FFFFFF));
            spinner = new Paint(Paint.ANTI_ALIAS_FLAG);
            spinner.setStyle(Paint.Style.STROKE);
            spinner.setStrokeCap(Paint.Cap.ROUND);
            spinner.setStrokeWidth(3.5f * k);
            bgPaint = new Paint();
            bgPaint.setShader(new LinearGradient(0, 0, w, h, DARK_BG, DARK_SURFACE, Shader.TileMode.CLAMP));
            white = new Paint(Paint.ANTI_ALIAS_FLAG);
            white.setColor(DARK_SURFACE);
            focusBorder = new Paint(Paint.ANTI_ALIAS_FLAG);
            focusBorder.setStyle(Paint.Style.STROKE);
            focusBorder.setStrokeWidth(2.5f * k);
            focusGlow = new Paint(Paint.ANTI_ALIAS_FLAG);
            focusGlow.setMaskFilter(new BlurMaskFilter(20 * k, BlurMaskFilter.Blur.NORMAL));
            parentPillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            switchTrackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            switchThumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            dimScrimPaint = new Paint();
            shadow = new Paint(Paint.ANTI_ALIAS_FLAG);
            shadow.setMaskFilter(new BlurMaskFilter(22 * k, BlurMaskFilter.Blur.NORMAL));
            keyHeading = Ui.text(Ui.displaySemibold, 34 * k * ts, 0xFFFFFFFF);
            keyUrl = Ui.text(Ui.medium, 27 * k * ts, 0xF2FFFFFF);
            qrPaint = new Paint();
            qrPaint.setFilterBitmap(false);
            qrSlot = new Paint(Paint.ANTI_ALIAS_FLAG);
            qrSlot.setColor(0x14FFFFFF);
            subHeading = Ui.text(Ui.displaySemibold, 34 * k * ts, 0xFFFFFFFF);
            subHint = Ui.text(Ui.regular, 23 * k * ts, 0x8CFFFFFF);
            subHintText = new TextPaint(subHint);
            clearPaneHints();
        }

        @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
            w = width;
            h = height;
            k = (w / 1920f) * Ui.SCALE;
            Symbols.warm(getContext(), "sparkles", 150 * k);
            Symbols.warm(getContext(), "chevron_right", 22 * k);
            Symbols.warm(getContext(), "chevron_right", 18 * k);
            Symbols.warm(getContext(), "check", 26 * k);
            rebuildPaints();
            applyTheme();
        }

        private boolean busy() {
            return !busyText().isEmpty() || (pendingAt != 0 && SystemClock.uptimeMillis() - pendingAt < 10_000);
        }

        private String busyText() {
            long at = state.optLong("busyAt"), now = SystemClock.elapsedRealtime();
            boolean stale = now < at || now - at > 10 * 60_000L;
            return stale ? "" : state.optString("busy");
        }

        private boolean freeActive() {
            return HomeMode.FREE.equals(state.optString("mode")) && !state.optBoolean("homeReverted");
        }

        private int rowCount() {
            switch (screen) {
                case MAIN: return mainRows().length;
                case HOME_CHOICE: return 2;
                case GENERAL: return generalRows().length;
                case APPEARANCE: return appearanceRows().length;
                case HOME_SETTINGS: return homeSettingLabels().length;
                case REMOTES_DEVICES: return remotesDevicesRows().length;
                case PICKS: return picksLabels().length;
                case SAVER: return saverLabels().length;
                case WEATHER: return weatherLabels().length;
                case ACCESSIBILITY: return 4;
                case PICKER: return Math.min(PICK_VISIBLE, pickLabels.size());
                case SHELF_EDIT: return Math.min(PICK_VISIBLE, shelfRows.size());
                case POWER: return powerRows().length;
                case UPDATE: return updateRows().length;
                case TMDB_KEY: return keyQrScreen.rowIds.length;
                case TRAKT: return traktQrScreen.rowIds.length;
                case MY_PHOTOS: return photoQrScreen.rowIds.length;
                case REMOTE_PAGE: return remoteQrScreen.rowIds.length;
                case PICK_FROM: return Math.min(PICK_VISIBLE, services.size());
                case WATCH_APPS: return Math.min(PICK_VISIBLE, listSize());
                case CAT_LIST: return HomeAppsRules.CATEGORIES.length;
                case CAT_APPS: return Math.min(PICK_VISIBLE, catApps.size());
                default: return Prefs.KEYS.length;
            }
        }

        private void syncTopPane() {
            if (navStack.isEmpty()) return;
            NavPane top = navStack.get(navStack.size() - 1);
            top.focus = focus;
            top.scroll = pickScroll;
        }

        private void pushScreen(int nextScreen, int nextFocus, int nextScroll) {
            syncTopPane();
            exitingPane = null;
            navStack.add(new NavPane(nextScreen, nextFocus, nextScroll));
            screen = nextScreen;
            focus = nextFocus;
            pickScroll = nextScroll;
            float target = navStack.size() - 1;
            cameraDepth.target = target;
            if (Ui.reduceMotion()) cameraDepth.snap(target);
            syncPopTargets(true);
        }

        private void popScreen() {
            if (navStack.size() <= 1) return;
            syncTopPane();
            int leaving = screen;
            if (leaving == HOME_SETTINGS) commitWatch();
            else if (leaving == SHELF_EDIT) shelfLoading = false;
            else if (leaving == TMDB_KEY) {
                stopKeyPage();
                keyForTopContent = false;
            } else if (leaving == TRAKT) {
                stopTraktFlow();
            } else if (leaving == MY_PHOTOS) {
                stopPhotoPage();
                refreshPhotoCount();
            } else if (leaving == REMOTE_PAGE) {
                stopRemotePage();
                remoteForBackup = false;
            } else if (leaving == PICK_FROM) {
                countServicesOff();
            } else if (leaving == REMOTE_KEYS) {
                appsLoading = false;
            }
            exitingDepth = navStack.size() - 1;
            exitingPane = navStack.remove(exitingDepth);
            NavPane prev = navStack.get(navStack.size() - 1);
            screen = prev.screen;
            focus = prev.focus;
            pickScroll = prev.scroll;
            if (leaving == TMDB_KEY && screen == HOME_SETTINGS && Prefs.topContent().equals(Prefs.TOP_PICKS)) {
                ensureWatchPermission();
            }
            int maxRows = rowCount();
            if (maxRows > 0 && focus >= maxRows) focus = maxRows - 1;
            prev.focus = focus;
            float target = navStack.size() - 1;
            cameraDepth.target = target;
            if (Ui.reduceMotion()) {
                cameraDepth.snap(target);
                exitingPane = null;
            }
            syncPopTargets(true);
            click.move();
        }

        private float paneAlpha(float offsetX) {
            float leftAlpha = Ui.highContrast() ? 0.62f : 0.48f;
            if (offsetX >= 0) return Ui.clamp(1f - offsetX / COL_STRIDE);
            if (offsetX >= -COL_STRIDE) {
                float t = -offsetX / COL_STRIDE;
                return 1f - t * (1f - leftAlpha);
            }
            float t = (-offsetX - COL_STRIDE) / (COL_STRIDE * 0.55f);
            return leftAlpha * Ui.clamp(1f - t);
        }

        private void drawBranding(Canvas c) {
            float cx = 500 * k;
            float iconY = 390 * k, titleY = 660 * k;
            if (appIcon != null) {
                float r = 180 * k;
                iconRect.set(cx - r, iconY - r, cx + r, iconY + r);
                c.drawBitmap(appIcon, null, iconRect, iconPaint);
            } else {
                Symbols.draw(getContext(), c, "sparkles", cx, iconY, 150 * k, tone(0xEB1D1D1F, 0xEBFFFFFF));
            }
            c.drawText("Kafe TV", cx, titleY, title);
            c.drawText(Ui.tr("Your TV's home screen and screensaver"), cx, titleY + 48 * k, subtitle);
            c.drawText(Config.LITE ? appVersion + " · Lite" : appVersion, cx, titleY + 92 * k, version);
        }

        private void drawPaneAt(Canvas c, NavPane pane, float offsetX, boolean active, float alpha, float seconds) {
            int a = Math.round(255 * Ui.clamp(alpha));
            if (a <= 2) return;
            int prevScreen = screen, prevFocus = focus, prevScroll = pickScroll;
            boolean prevActive = drawingActivePane;
            NavPane prevPane = drawingPane;
            screen = pane.screen;
            focus = pane.focus;
            pickScroll = pane.scroll;
            drawingActivePane = active;
            drawingPane = pane;
            c.save();
            c.translate(offsetX * k, 0);
            boolean useLayer = a < 255 && !Ui.LEGACY;
            if (useLayer) {
                tmp.set((LIST_X - 40) * k, (LIST_TOP - 80) * k, (LIST_R + 40) * k, 1020 * k);
                c.saveLayerAlpha(tmp, a);
            }
            try {
                if (screen == MAIN) drawMain(c, seconds);
                else if (screen == HOME_CHOICE) drawChoice(c);
                else if (screen == PICKER) drawPicker(c);
                else if (screen == SHELF_EDIT) drawShelfEditor(c);
                else if (screen == TMDB_KEY) {
                    keyQrScreen.draw(c, k, keyHeading, rowLabel, keyUrl, notice, qrPaint, qrSlot, rowRect, tmp,
                            SettingsView::keyLabel, this::drawRowBackground, this::rowInk);
                } else if (screen == TRAKT) {
                    traktQrScreen.draw(c, k, keyHeading, rowLabel, keyUrl, notice, qrPaint, qrSlot, rowRect, tmp,
                            SettingsView::traktLabel, this::drawRowBackground, this::rowInk);
                } else if (screen == MY_PHOTOS) {
                    photoQrScreen.draw(c, k, keyHeading, rowLabel, keyUrl, notice, qrPaint, qrSlot, rowRect, tmp,
                            SettingsView::photoLabel, this::drawRowBackground, this::rowInk);
                } else if (screen == REMOTE_PAGE) {
                    remoteQrScreen.draw(c, k, keyHeading, rowLabel, keyUrl, notice, qrPaint, qrSlot, rowRect, tmp,
                            SettingsView::remoteLabel, this::drawRowBackground, this::rowInk);
                } else if (screen == PICK_FROM) drawServices(c);
                else if (screen == WATCH_APPS) drawWatchApps(c);
                else if (screen == CAT_APPS) drawCategoryApps(c);
                else drawList(c, seconds);
                if (a < 255 && Ui.LEGACY && dimScrimPaint != null) {
                    dimScrimPaint.setColor(tone(LIGHT_BG, DARK_BG));
                    dimScrimPaint.setAlpha(255 - a);
                    c.drawRect((LIST_X - 40) * k, (LIST_TOP - 80) * k, (LIST_R + 40) * k, 1020 * k, dimScrimPaint);
                }
            } finally {
                if (useLayer) c.restore();
                c.restore();
                screen = prevScreen;
                focus = prevFocus;
                pickScroll = prevScroll;
                drawingActivePane = prevActive;
                drawingPane = prevPane;
            }
        }

        @Override protected void onDraw(Canvas c) {
            if (w == 0) return;
            long up = SystemClock.uptimeMillis();
            float seconds = (up - startedAt) / 1000f;
            if (night && bgPaint != null) c.drawRect(0, 0, w, h, bgPaint);
            else c.drawColor(LIGHT_BG);
            c.save();
            c.translate((w - 1920 * k) / 2f, (h - 1080 * k) / 2f);

            float camDepth = cameraDepth.value;
            float camX = camDepth * COL_STRIDE;

            if (camX < 920f) {
                float brandAlpha = Ui.clamp(1f - camX / 520f);
                int a = Math.round(255 * brandAlpha);
                if (a > 2) {
                    c.save();
                    c.translate(-camX * k, 0);
                    boolean useLayer = a < 255 && !Ui.LEGACY;
                    if (useLayer) {
                        tmp.set(0, 60 * k, 960 * k, 960 * k);
                        c.saveLayerAlpha(tmp, a);
                    }
                    drawBranding(c);
                    if (a < 255 && Ui.LEGACY && dimScrimPaint != null) {
                        dimScrimPaint.setColor(tone(LIGHT_BG, DARK_BG));
                        dimScrimPaint.setAlpha(255 - a);
                        c.drawRect(0, 60 * k, 960 * k, 960 * k, dimScrimPaint);
                    }
                    if (useLayer) c.restore();
                    c.restore();
                }
            }

            syncTopPane();
            int topIdx = navStack.size() - 1;
            for (int i = 0; i <= topIdx; i++) {
                float offsetX = i * COL_STRIDE - camX;
                if (offsetX < -1450f || offsetX > 960f) continue;
                boolean active = (i == topIdx);
                drawPaneAt(c, navStack.get(i), offsetX, active, paneAlpha(offsetX), seconds);
            }
            if (exitingPane != null) {
                float offsetX = exitingDepth * COL_STRIDE - camX;
                if (offsetX > -1450f && offsetX < 960f) {
                    drawPaneAt(c, exitingPane, offsetX, false, paneAlpha(offsetX), seconds);
                }
            }
            c.restore();
        }

        private void drawMain(Canvas c, float seconds) {
            boolean working = busy();
            String busyText = busyText();
            String[] allLabels = {Ui.tr("General"), Ui.tr("Appearance"), Ui.tr("Home Screen"),
                    Ui.tr("Remotes & Devices"), Ui.tr("Accessibility"), Ui.tr("TV Settings")};
            int[] rows = mainRows();
            float pitch = LIST_ROW_H + LIST_ROW_GAP;
            for (int i = 0; i < rows.length; i++) {
                int id = rows[i];
                float y = (LIST_TOP + 20 + i * pitch) * k;
                rowRect.set(LIST_X * k, y, LIST_R * k, y + LIST_ROW_H * k);
                float f = drawRowBackground(c, i);
                boolean off = unavailable(i) != null;
                int ink = off ? rowInk(0x73, 0x73, f) : rowInk(0xF2, 0xFF, f);
                rowLabel.setColor(ink);
                float base = rowRect.centerY() + Ui.halfCap(rowLabel);
                float right = rowRect.right - 30 * k;
                if (off) {
                    c.drawText(allLabels[id], rowRect.left + 30 * k, base, rowLabel);
                    rowValue.setColor(rowInk(0x59, 0x59, f));
                    c.drawText(Ui.tr("Unavailable"), right, base, rowValue);
                } else if (id == M_GENERAL && working) {
                    String text = busyText.isEmpty() ? Ui.tr("Starting…") : busyText;
                    rowValue.setColor(rowInk(0xB3, 0xB3, f));
                    rowValueFit.setColor(rowValue.getColor());
                    String shown = TextUtils.ellipsize(text, rowValueFit, 440 * k, TextUtils.TruncateAt.END).toString();
                    c.drawText(shown, right, base, rowValue);
                    float sx = right - rowValue.measureText(shown) - 26 * k;
                    spinner.setColor(activeInk());
                    Ui.spinner(c, sx, rowRect.centerY(), 12 * k, seconds * 1.3f, spinner);
                    float labelMax = Math.max(0, sx - 28 * k - (rowRect.left + 30 * k));
                    rowLabelFit.setColor(rowLabel.getColor());
                    c.drawText(TextUtils.ellipsize(allLabels[id], rowLabelFit, labelMax, TextUtils.TruncateAt.END).toString(),
                            rowRect.left + 30 * k, base, rowLabel);
                } else {
                    c.drawText(allLabels[id], rowRect.left + 30 * k, base, rowLabel);
                    float cw = Symbols.width(getContext(), "chevron_right", 22 * k);
                    Symbols.draw(getContext(), c, "chevron_right", right - cw / 2, rowRect.centerY(), 22 * k, rowInk(0x66, 0x99, f));
                }
            }

            float y = (LIST_TOP + 20 + rows.length * pitch + 36) * k;
            drawModeFeedback(c, y, working, busyText);
        }

        private void drawModeFeedback(Canvas c, float y, boolean working, String busyText) {
            String error = state.optString("error");
            if (working && busyText.equals(Ui.tr("Accept “Allow USB debugging?” on the TV (tick “Always allow”)."))) {
                c.drawText(Ui.tr("On the TV: tick “Always allow” and press OK."),
                        LIST_X * k + 30 * k, y, warn);
            } else if (!working && !error.isEmpty()) {
                int width = Math.round(760 * k);
                if (errorLayout == null || !error.equals(errorShown) || errorLayout.getWidth() != width) {
                    errorShown = error;
                    errorLayout = StaticLayout.Builder.obtain(error, 0, error.length(), warnText, width)
                            .setMaxLines(5).setEllipsize(TextUtils.TruncateAt.END).build();
                }
                c.save();
                c.translate(LIST_X * k + 30 * k, y - errorLayout.getLineBaseline(0));
                errorLayout.draw(c);
                c.restore();
            }
        }

        private float drawRecs(Canvas c, float y) {
            float x = LIST_X * k + 30 * k;
            c.drawText(Ui.tr("RECOMMENDATIONS"), x, y, header);
            String line;
            String error = recs.optString("error");
            int count = recs.optInt("count");
            if (!hasKey) line = Ui.tr("No TMDB key: add yours in Home Screen > Picks > TMDB key.");
            else if (error.equals(Recs.NO_KNOWN_APPS)) line = Ui.tr("None of the TV's streaming apps can give picks.");
            else if (error.equals(Recs.NO_APPS)) line = Ui.trf("TMDB has none of the TV's apps for tmdb_region={region}.", "region", Recs.REGION);
            else if (!error.isEmpty()) line = Ui.trf("Error: {error}.", "error", error);
            else if (count > 0) line = Ui.trf("On · {n} titles from the TV's apps, new ones every hour.", "n", count);
            else line = Ui.tr("Fetching titles…");
            c.drawText(TextUtils.ellipsize(line, notice, 790 * k, TextUtils.TruncateAt.END).toString(), x, y + 42 * k, notice);
            version.setTextAlign(Paint.Align.LEFT);
            c.drawText(Ui.tr("This product uses the TMDB API but is not endorsed or certified by TMDB."), x, y + 78 * k, version);
            if (!Config.WATCHMODE_KEY.trim().isEmpty()) {
                c.drawText(Ui.tr("Links to the titles by Watchmode."), x, y + 108 * k, version);
            }
            version.setTextAlign(Paint.Align.CENTER);
            return y + (Config.WATCHMODE_KEY.trim().isEmpty() ? 78 : 108) * k;
        }

        private float drawRowBackground(Canvas c, int i) {
            if (!drawingActivePane) {
                if (i == focus && parentPillPaint != null) {
                    float r = 18 * k;
                    c.drawRoundRect(rowRect, r, r, parentPillPaint);
                    return 0.55f;
                }
                return 0f;
            }
            float f = Ui.clamp(pop[i].value);
            if (f > 0.01f) {
                float s = 1 + 0.02f * f;
                float cx = rowRect.centerX(), cy = rowRect.centerY();
                tmp.set(cx - rowRect.width() * s / 2, cy - rowRect.height() * s / 2, cx + rowRect.width() * s / 2, cy + rowRect.height() * s / 2);
                float r = 18 * k * s;
                if (night && focusGlow != null) {
                    focusGlow.setColor(Ui.alpha(ACCENT_CYAN, 0.28f * f));
                    c.drawRoundRect(tmp, r, r, focusGlow);
                }
                tmp.offset(0, 10 * k * f);
                shadow.setColor(Ui.alpha(0xFF000000, (night ? 0.42f : 0.18f) * f));
                c.drawRoundRect(tmp, r, r, shadow);
                tmp.offset(0, -10 * k * f);
                white.setAlpha(Math.round(255 * f));
                c.drawRoundRect(tmp, r, r, white);
                if (focusBorder != null) {
                    focusBorder.setAlpha(Math.round((Ui.highContrast() ? 255 : (night ? 215 : 140)) * f));
                    c.drawRoundRect(tmp, r, r, focusBorder);
                }
                rowRect.set(tmp);
            }
            return f;
        }

        private float drawToggleSwitch(Canvas c, float right, float cy, boolean on, boolean disabled) {
            float trackW = 62 * k, trackH = 34 * k, r = trackH / 2f;
            tmp.set(right - trackW, cy - r, right, cy + r);
            if (disabled) {
                switchTrackPaint.setColor(tone(0x221D1D1F, 0x22FFFFFF));
            } else if (on) {
                switchTrackPaint.setColor(activeInk());
            } else {
                switchTrackPaint.setColor(tone(0x331D1D1F, 0x33FFFFFF));
            }
            c.drawRoundRect(tmp, r, r, switchTrackPaint);
            float thumbR = 12.5f * k;
            float thumbCx = on ? (right - r) : (right - trackW + r);
            switchThumbPaint.setColor(disabled ? tone(0x661D1D1F, 0x66FFFFFF) : 0xFFFFFFFF);
            c.drawCircle(thumbCx, cy, thumbR, switchThumbPaint);
            return right - trackW - 18 * k;
        }

        private void drawCycleValue(Canvas c, float right, float cy, float base, String value, float f, boolean dimmed, float maxW) {
            float cw = Symbols.width(getContext(), "chevron_right", 18 * k);
            float gap = 10 * k;
            int arrowColor = dimmed ? rowInk(0x33, 0x33, f) : rowInk(0x59, 0xCC, f);
            Symbols.draw(getContext(), c, "chevron_right", right - cw / 2, cy, 18 * k, arrowColor);
            float textRight = right - cw - gap;
            float textMax = Math.max(0, maxW - 2 * (cw + gap));
            rowValueFit.setColor(rowValue.getColor());
            String shown = TextUtils.ellipsize(value, rowValueFit, textMax, TextUtils.TruncateAt.END).toString();
            c.drawText(shown, textRight, base, rowValue);
            float leftCx = textRight - rowValue.measureText(shown) - gap - cw / 2;
            c.save();
            c.translate(leftCx, cy);
            c.scale(-1, 1);
            Symbols.draw(getContext(), c, "chevron_right", 0, 0, 18 * k, arrowColor);
            c.restore();
        }

        private float drawComparison(Canvas c, float y) {
            float x = LIST_X * k + 30 * k, colA = LIST_R * k - 220 * k, colB = LIST_R * k - 30 * k;
            c.drawText(Ui.tr("COMPARISON"), x, y, header);
            cellValue.setColor(header.getColor());
            c.drawText(Ui.tr("Original"), colA, y, cellValue);
            c.drawText("Kafe TV", colB, y, cellValue);
            cellValue.setColor(cellLabel.getColor());
            JSONObject metrics = state.optJSONObject("metrics");
            JSONObject a = metrics == null ? null : metrics.optJSONObject(HomeMode.ORIGINAL);
            JSONObject b = metrics == null ? null : metrics.optJSONObject(HomeMode.FREE);
            String[][] rows = {{Ui.tr("Home button"), "homeMs"}, {Ui.tr("Free memory"), "memAvailableMB"},
                    {Ui.tr("Home screen memory"), "homePssMB"}};
            for (int i = 0; i < rows.length; i++) {
                float base = y + (46 + 40 * i) * k;
                c.drawText(rows[i][0], x, base, cellLabel);
                c.drawText(metric(a, rows[i][1]), colA, base, cellValue);
                c.drawText(metric(b, rows[i][1]), colB, base, cellValue);
            }
            return y + (46 + 40 * rows.length) * k;
        }

        private void drawNotices(Canvas c, float y) {
            float x = LIST_X * k + 30 * k;
            c.drawText(Ui.tr("NOTICES"), x, y, header);
            JSONArray notices = state.optJSONArray("notices");
            int shown = 0;
            for (int i = 0; notices != null && i < notices.length() && shown < 2; i++) {
                JSONObject o = notices.optJSONObject(i);
                if (o == null) continue;
                String line = Ui.ago(o.optLong("at")) + " · " + o.optString("text");
                c.drawText(TextUtils.ellipsize(line, notice, 790 * k, TextUtils.TruncateAt.END).toString(), x, y + (42 + 38 * shown) * k, notice);
                shown++;
            }
            if (shown == 0) c.drawText(Ui.tr("None yet."), x, y + 42 * k, notice);
        }

        private void drawChoice(Canvas c) {
            c.drawText(Ui.tr("Launcher Mode"), LIST_X * k + 30 * k, (LIST_TOP - 24) * k, subHeading);
            String[][] options = {{"Kafe TV", Ui.tr("No ads, with the new screensaver")},
                    {Ui.tr("Original"), Ui.tr("The TV's factory home screen")}};
            int current = freeActive() ? 0 : 1;
            for (int i = 0; i < 2; i++) {
                float y = (LIST_TOP + 20 + i * (CHOICE_H + ROW_GAP)) * k;
                rowRect.set(LIST_X * k, y, LIST_R * k, y + CHOICE_H * k);
                float f = drawRowBackground(c, i);
                rowLabel.setColor(rowInk(0xF2, 0xFF, f));
                rowSub.setColor(rowInk(0x8C, 0x99, f));
                c.drawText(options[i][0], rowRect.left + 30 * k, rowRect.top + 44 * k, rowLabel);
                c.drawText(options[i][1], rowRect.left + 30 * k, rowRect.top + 80 * k, rowSub);
                if (i == current) {
                    float cw = Symbols.width(getContext(), "check", 26 * k);
                    Symbols.draw(getContext(), c, "check", rowRect.right - 30 * k - cw / 2, rowRect.centerY(), 26 * k, activeInk());
                }
            }
            float hy = (LIST_TOP + 20 + 2 * (CHOICE_H + ROW_GAP) + 36) * k;
            c.drawText(Ui.tr("Switching takes a few seconds; the screen blinks while it measures."), LIST_X * k + 30 * k, hy, subHint);
            float y = drawComparison(c, hy + 56 * k);
            drawNotices(c, y + 36 * k);
        }

        private static String metric(JSONObject m, String key) {
            if (m == null || !m.has(key)) return "—";
            long v = m.optLong(key);
            if (key.equals("homeMs")) return Ui.trf("{n} ms", "n", v);
            if (key.equals("memAvailableMB") && v >= 1024) return Ui.trf("{n} GB", "n", String.format(Ui.locale(), "%.2f", v / 1024.0));
            return Ui.trf("{n} MB", "n", v);
        }

        private static String versionName(Context c) {
            try {
                return "Kafe TV " + c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
            } catch (PackageManager.NameNotFoundException e) {
                return "Kafe TV";
            }
        }

        boolean onKey(KeyEvent e) {
            boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
            switch (e.getKeyCode()) {
                case KeyEvent.KEYCODE_DPAD_UP:
                    if (down && screen == HOME_SETTINGS && focus == HS_TOP) commitWatch();
                    if (down && focus > 0) {
                        focus--;
                        click.move();
                    } else if (down && scrolling() && pickScroll > 0) {
                        pickScroll--;
                        click.move();
                    }
                    wake();
                    spoken.focusMoved();
                    return true;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    if (down && screen == HOME_SETTINGS && focus == HS_TOP) commitWatch();
                    if (down && focus < rowCount() - 1) {
                        focus++;
                        click.move();
                    } else if (down && scrolling() && pickScroll + rowCount() < listSize()) {
                        pickScroll++;
                        click.move();
                    }
                    wake();
                    spoken.focusMoved();
                    return true;
                case KeyEvent.KEYCODE_DPAD_LEFT:
                case KeyEvent.KEYCODE_DPAD_RIGHT: {
                    boolean right = e.getKeyCode() == KeyEvent.KEYCODE_DPAD_RIGHT;
                    if (down) {
                        int kind = rowKind(pickScroll + focus);
                        if (screen == SHELF_EDIT) {
                            moveShelfApp(right ? 1 : -1);
                        } else if (adjustSetting(right ? 1 : -1)) {
                            click.open();
                        } else if (!right && navStack.size() > 1 && kind != KIND_TOGGLE && kind != KIND_CYCLE) {
                            popScreen();
                            spoken.focusMoved();
                        } else if (right && ((screen == MAIN && mainRows()[focus] != M_TV_SETTINGS)
                                || (screen != MAIN && rowOpensScreen(focus)))) {
                            activate();
                        }
                    }
                    whyRows = null;
                    wake();
                    return true;
                }
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_NUMPAD_ENTER:
                    if (down) {
                        if (e.getRepeatCount() == 0) okDown = true;
                    } else {
                        if (okDown && !e.isCanceled() && spoken.keyClick()) {
                            activate();
                            whyRows = null;
                        }
                        okDown = false;
                    }
                    return true;
                case KeyEvent.KEYCODE_BACK:
                    if (navStack.size() <= 1) return false;
                    if (down) {
                        if (e.getRepeatCount() == 0) backDown = true;
                    } else {
                        if (backDown && !e.isCanceled()) {
                            popScreen();
                        }
                        backDown = false;
                    }
                    wake();
                    spoken.focusMoved();
                    return true;
                default:
                    return false;
            }
        }

        // MARK: - Category screens & Remote Buttons

        private static final String[] UNITS = {"auto", "C", "F"}, THEMES = {"auto", "light", "dark"};
        private static final int M_GENERAL = 0, M_APPEARANCE = 1, M_HOME_SCREEN = 2,
                M_REMOTES_DEVICES = 3, M_ACCESSIBILITY = 4, M_TV_SETTINGS = 5;
        private static final int GEN_LAUNCHER = 0, GEN_LANG = 1, GEN_SOUNDS = 2, GEN_POWER = 3, GEN_PHONE = 4, GEN_BACKUP = 5, GEN_UPDATE = 6;
        private static final int UPD_DOWNLOAD = 0, UPD_NOTES = 1, UPD_CANCEL = 2, UPD_CHECK = 3, UPD_PROGRESS = 4;
        private static final int APP_THEME = 0, APP_SAVER = 1;
        private static final int HS_TOP = 0, HS_PICKS = 1, HS_SHELF = 2, HS_TOP_BTNS = 3, HS_WEATHER = 4, HS_CALENDAR = 5, HS_PLAYING = 6;
        private static final int DEV_REMOTE = 0, DEV_AIRPLAY = 1;
        private static final int PK_FROM = 0, PK_WATCH = 1, PK_KEY = 2, PK_OPEN_WITH = 3, PK_TRAKT = 4;
        private static final int SV_PREVIEW = 0, SV_WATCH = 1, SV_PHOTOS = 2, SV_REMOVE = 3;
        private static final int WX_WIDGET = 0, WX_CITY = 1, WX_TEMP = 2, WX_FORECAST = 3;
        private static final int ACC_LARGE_TEXT = 0, ACC_REDUCE_TRANSPARENCY = 1, ACC_HIGH_CONTRAST = 2, ACC_REDUCE_MOTION = 3;

        private static int indexOf(int[] rows, int id) {
            for (int i = 0; i < rows.length; i++) if (rows[i] == id) return i;
            return 0;
        }

        private static int[] mainRows() {
            return new int[] {M_GENERAL, M_APPEARANCE, M_HOME_SCREEN, M_REMOTES_DEVICES, M_ACCESSIBILITY, M_TV_SETTINGS};
        }

        private static int[] generalRows() {
            return Config.LITE ? new int[] {GEN_LAUNCHER, GEN_LANG, GEN_SOUNDS, GEN_UPDATE}
                    : new int[] {GEN_LAUNCHER, GEN_LANG, GEN_SOUNDS, GEN_POWER, GEN_PHONE, GEN_BACKUP, GEN_UPDATE};
        }

        private static int[] appearanceRows() {
            return Config.LITE ? new int[] {APP_THEME} : new int[] {APP_THEME, APP_SAVER};
        }

        private static int[] remotesDevicesRows() {
            return Config.LITE ? new int[] {DEV_REMOTE} : new int[] {DEV_REMOTE, DEV_AIRPLAY};
        }

        private static String[] accessibilityLabels() {
            return new String[] {Ui.tr("Large text"), Ui.tr("Reduce transparency"),
                    Ui.tr("High-contrast focus"), Ui.tr("Reduce motion")};
        }

        private static String[] accessibilityValues() {
            return new String[] {onOff(Prefs.largeText()), onOff(Prefs.reduceTransparency()),
                    onOff(Prefs.highContrastFocus()), onOff(Prefs.reduceMotion())};
        }

        private static int[] homeSettingRows() {
            return Config.LITE ? new int[] {HS_SHELF, HS_TOP_BTNS}
                    : new int[] {HS_TOP, HS_PICKS, HS_SHELF, HS_TOP_BTNS, HS_WEATHER, HS_CALENDAR, HS_PLAYING};
        }

        private String[] homeSettingLabels() {
            int[] rows = homeSettingRows();
            String[] out = new String[rows.length];
            for (int i = 0; i < rows.length; i++) {
                switch (rows[i]) {
                    case HS_TOP: out[i] = Ui.tr("Top of the screen"); break;
                    case HS_PICKS: out[i] = Ui.tr("Picks"); break;
                    case HS_SHELF: out[i] = Ui.tr("Shelf"); break;
                    case HS_TOP_BTNS: out[i] = Ui.tr("Top Buttons"); break;
                    case HS_WEATHER: out[i] = Ui.tr("Weather"); break;
                    case HS_CALENDAR: out[i] = Ui.tr("Calendar"); break;
                    case HS_PLAYING: out[i] = Ui.tr("Now Playing widget"); break;
                }
            }
            return out;
        }

        private String[] homeSettingValues() {
            String top = Prefs.topContent();
            int[] rows = homeSettingRows();
            String[] out = new String[rows.length];
            for (int i = 0; i < rows.length; i++) {
                switch (rows[i]) {
                    case HS_TOP: out[i] = top.equals(Prefs.TOP_NONE) ? Ui.tr("Clock") : Ui.tr("Content"); break;
                    case HS_PICKS: case HS_SHELF: case HS_TOP_BTNS: case HS_WEATHER: out[i] = "›"; break;
                    case HS_CALENDAR: out[i] = onOff(Prefs.calendar()); break;
                    case HS_PLAYING: out[i] = onOff(Prefs.nowPlaying()); break;
                }
            }
            return out;
        }

        private static String keyValue() {
            String key = Recs.key();
            return key.length() < 4 ? Ui.tr("Not set") : "•••• " + key.substring(key.length() - 4);
        }

        private String traktValue() {
            TraktClient trakt = TraktClient.get(getContext());
            if (!trakt.isConnected()) return Ui.tr("Not connected");
            String user = Prefs.traktUsername();
            return user.isEmpty() ? Ui.tr("Connected") : "@" + user;
        }

        private int[] picksRows() {
            return !Recs.genericPlayers(getContext()).isEmpty()
                    ? new int[] {PK_FROM, PK_OPEN_WITH, PK_WATCH, PK_KEY, PK_TRAKT}
                    : new int[] {PK_FROM, PK_WATCH, PK_KEY, PK_TRAKT};
        }

        private int picksFocus(int id) { return indexOf(picksRows(), id); }

        private int picksRow(int idx) {
            int[] rows = picksRows();
            return idx >= 0 && idx < rows.length ? rows[idx] : -1;
        }

        private String openWithValue() {
            Recs.GenericPlayer gp = Recs.activePlayer(getContext());
            return gp == null ? Ui.tr("Streaming apps") : gp.label;
        }

        private String[] picksLabels() {
            int[] rows = picksRows();
            String[] out = new String[rows.length];
            for (int i = 0; i < rows.length; i++) {
                switch (rows[i]) {
                    case PK_FROM: out[i] = Ui.tr("Picks from"); break;
                    case PK_OPEN_WITH: out[i] = Ui.tr("Open with"); break;
                    case PK_WATCH: out[i] = Ui.tr("Continue Watching from"); break;
                    case PK_KEY: out[i] = Ui.tr("TMDB key"); break;
                    case PK_TRAKT: out[i] = Ui.tr("Trakt.tv"); break;
                }
            }
            return out;
        }

        private static String appsSummary(int on, int total) {
            if (total == 0 || on == 0) return Ui.tr("Off");
            return on < total ? Ui.tr("services|Some") : Ui.tr("services|All");
        }

        private String[] picksValues() {
            int[] rows = picksRows();
            String[] out = new String[rows.length];
            for (int i = 0; i < rows.length; i++) {
                switch (rows[i]) {
                    case PK_FROM: out[i] = appsSummary(servicesOn, servicesTotal); break;
                    case PK_OPEN_WITH: out[i] = openWithValue(); break;
                    case PK_WATCH: out[i] = watchCount(); break;
                    case PK_KEY: out[i] = keyValue(); break;
                    case PK_TRAKT: out[i] = traktValue(); break;
                }
            }
            return out;
        }

        private String[] saverLabels() {
            return cachedPhotoCount > 0
                    ? new String[] {Ui.tr("Screensaver"), Ui.tr("Watch from the screensaver"), Ui.tr("My Photos"), Ui.tr("Remove")}
                    : new String[] {Ui.tr("Screensaver"), Ui.tr("Watch from the screensaver"), Ui.tr("My Photos")};
        }

        private String[] saverValues() {
            int photos = cachedPhotoCount;
            String photoVal = photos == 0 ? Ui.tr("photos|None")
                    : Prefs.photos() ? Ui.plural("plural|one:{n} photo|other:{n} photos", photos) : Ui.tr("Off");
            return photos > 0
                    ? new String[] {Ui.tr("Preview"), onOff(Prefs.saverWatch()), photoVal,
                            Ui.plural("plural|one:{n} photo|other:{n} photos", photos)}
                    : new String[] {Ui.tr("Preview"), onOff(Prefs.saverWatch()), photoVal};
        }

        private String[] weatherLabels() {
            return new String[] {Ui.tr("Weather widget"), Ui.tr("City"), Ui.tr("Temperature"), Ui.tr("Forecast")};
        }

        private String[] weatherValues() {
            String unit = Prefs.temperature();
            return new String[] {
                    onOff(Prefs.weather()),
                    !cityStatus.isEmpty() ? cityStatus : Prefs.city().isEmpty() ? "—" : Prefs.city(),
                    unit.equals("C") ? "°C" : unit.equals("F") ? "°F" : Ui.tr("unit|Automatic"),
                    Prefs.forecast().equals("days") ? Ui.tr("Next days") : Ui.tr("Next hours")
            };
        }

        private String[] generalLabels() {
            int[] rows = generalRows();
            String[] out = new String[rows.length];
            for (int i = 0; i < rows.length; i++) {
                switch (rows[i]) {
                    case GEN_LAUNCHER: out[i] = Ui.tr("Launcher Mode"); break;
                    case GEN_LANG: out[i] = Ui.tr("Language"); break;
                    case GEN_SOUNDS: out[i] = Ui.tr("Navigation sounds"); break;
                    case GEN_POWER: out[i] = Ui.tr("Sleep Timer"); break;
                    case GEN_PHONE: out[i] = Ui.tr("Configure on phone"); break;
                    case GEN_BACKUP: out[i] = Ui.tr("Backup & Restore"); break;
                    case GEN_UPDATE: out[i] = Ui.tr("Updates"); break;
                }
            }
            return out;
        }

        private String[] generalValues() {
            String lang = Prefs.language();
            int[] rows = generalRows();
            String[] out = new String[rows.length];
            for (int i = 0; i < rows.length; i++) {
                switch (rows[i]) {
                    case GEN_LAUNCHER: {
                        if (busy()) {
                            String bt = busyText();
                            out[i] = bt.isEmpty() ? Ui.tr("Starting…") : bt;
                        } else {
                            out[i] = freeActive() ? "Kafe TV" : Ui.tr("Original");
                        }
                        break;
                    }
                    case GEN_LANG: out[i] = lang.equals("auto") ? Ui.tr("Automatic") : Ui.languageName(lang); break;
                    case GEN_SOUNDS: out[i] = onOff(Prefs.sounds()); break;
                    case GEN_POWER: out[i] = sleepLeft == 0 ? Ui.tr("Off") : Ui.trf("{time} left", "time", SleepTimer.duration(sleepLeft)); break;
                    case GEN_PHONE: out[i] = ""; break;
                    case GEN_BACKUP: out[i] = ""; break;
                    case GEN_UPDATE: {
                        Context c = getContext();
                        if (Updater.isDownloading()) {
                            out[i] = Ui.trf("Downloading… {pct}%", "pct", Updater.progress());
                        } else if (Updater.hasUpdate(c)) {
                            out[i] = Ui.trf("{version} available", "version", Updater.displayTag(Prefs.updateLatestTag()));
                        } else {
                            out[i] = "v" + Updater.currentVersion(c);
                        }
                        break;
                    }
                }
            }
            return out;
        }

        private int[] updateRows() {
            Context c = getContext();
            boolean hasNotes = !Prefs.updateNotes().isEmpty();
            if (Updater.isDownloading()) {
                return hasNotes ? new int[] {UPD_PROGRESS, UPD_CANCEL, UPD_NOTES}
                        : new int[] {UPD_PROGRESS, UPD_CANCEL};
            }
            if (Updater.hasUpdate(c)) {
                return hasNotes ? new int[] {UPD_DOWNLOAD, UPD_NOTES, UPD_CHECK}
                        : new int[] {UPD_DOWNLOAD, UPD_CHECK};
            }
            return hasNotes ? new int[] {UPD_CHECK, UPD_NOTES}
                    : new int[] {UPD_CHECK};
        }

        private String[] updateLabels() {
            int[] rows = updateRows();
            String[] out = new String[rows.length];
            for (int i = 0; i < rows.length; i++) {
                switch (rows[i]) {
                    case UPD_DOWNLOAD: out[i] = Ui.tr("Download and install"); break;
                    case UPD_NOTES: out[i] = Ui.tr("Release notes"); break;
                    case UPD_CANCEL: out[i] = Ui.tr("Cancel"); break;
                    case UPD_PROGRESS: out[i] = Ui.tr("Downloading…"); break;
                    case UPD_CHECK: out[i] = Updater.isChecking() ? Ui.tr("Checking…") : Ui.tr("Check for updates"); break;
                }
            }
            return out;
        }

        private String[] updateValues() {
            Context c = getContext();
            int[] rows = updateRows();
            String[] out = new String[rows.length];
            for (int i = 0; i < rows.length; i++) {
                switch (rows[i]) {
                    case UPD_DOWNLOAD: {
                        String tag = Updater.displayTag(Prefs.updateLatestTag());
                        String size = UpdateRules.formatSize(Prefs.updateApkSize());
                        out[i] = size.isEmpty() ? tag : tag + " · " + size;
                        break;
                    }
                    case UPD_PROGRESS:
                        out[i] = Updater.progress() + "%";
                        break;
                    case UPD_CHECK:
                        out[i] = Updater.isChecking() ? ""
                                : Updater.hasUpdate(c) ? ""
                                : !Updater.error().isEmpty() ? ""
                                : Prefs.updateLastCheck() > 0 ? Ui.tr("Up to date") : "";
                        break;
                    default:
                        out[i] = "";
                        break;
                }
            }
            return out;
        }

        private String updateHint() {
            Context c = getContext();
            String err = Updater.error();
            if (!err.isEmpty()) return err;
            String cur = "v" + Updater.currentVersion(c);
            if (Updater.isDownloading()) {
                return Ui.trf("Downloading {version} from GitHub…", "version", Updater.displayTag(Prefs.updateLatestTag()));
            }
            if (Updater.hasUpdate(c)) {
                return Ui.trf("Current: {current} · New: {next}", "current", cur,
                        "next", Updater.displayTag(Prefs.updateLatestTag()));
            }
            return Ui.trf("Current version: {version}", "version", cur);
        }

        private void activateUpdate() {
            Context c = getContext();
            int[] rows = updateRows();
            if (focus < 0 || focus >= rows.length) return;
            switch (rows[focus]) {
                case UPD_DOWNLOAD:
                    click.open();
                    Updater.downloadAndInstall(c);
                    break;
                case UPD_CANCEL:
                    click.open();
                    Updater.cancelDownload();
                    break;
                case UPD_NOTES:
                    click.open();
                    showReleaseNotesDialog();
                    break;
                case UPD_CHECK:
                    if (!Updater.isChecking()) {
                        click.open();
                        Updater.checkAsync(c, false);
                    }
                    break;
            }
        }

        private void showReleaseNotesDialog() {
            String notes = Prefs.updateNotes();
            if (notes.isEmpty()) return;
            String tag = Updater.displayTag(Prefs.updateLatestTag());
            String title = tag.isEmpty() ? Ui.tr("Release notes") : Ui.trf("Release notes · {version}", "version", tag);
            boolean canDownload = Updater.hasUpdate(getContext()) && !Updater.isDownloading();
            AlertDialog.Builder b = new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle(title)
                    .setMessage(notes)
                    .setNegativeButton(Ui.tr("Close"), (d, w) -> d.dismiss());
            if (canDownload) {
                b.setPositiveButton(Ui.tr("Download"), (d, w) -> {
                    d.dismiss();
                    Updater.downloadAndInstall(getContext());
                });
            }
            AlertDialog dialog = b.create();
            dialog.show();
            android.widget.Button btn = dialog.getButton(canDownload ? AlertDialog.BUTTON_POSITIVE : AlertDialog.BUTTON_NEGATIVE);
            if (btn != null) btn.requestFocus();
        }

        private String[] appearanceLabels() {
            int[] rows = appearanceRows();
            String[] out = new String[rows.length];
            for (int i = 0; i < rows.length; i++) {
                out[i] = rows[i] == APP_THEME ? Ui.tr("Theme") : Ui.tr("Screensaver");
            }
            return out;
        }

        private String[] appearanceValues() {
            String theme = Prefs.theme();
            int[] rows = appearanceRows();
            String[] out = new String[rows.length];
            for (int i = 0; i < rows.length; i++) {
                out[i] = rows[i] == APP_THEME
                        ? (theme.equals("light") ? Ui.tr("Light") : theme.equals("dark") ? Ui.tr("Dark") : Ui.tr("Automatic"))
                        : "›";
            }
            return out;
        }

        private String[] remotesDevicesLabels() {
            int[] rows = remotesDevicesRows();
            String[] out = new String[rows.length];
            for (int i = 0; i < rows.length; i++) {
                switch (rows[i]) {
                    case DEV_REMOTE: out[i] = Ui.tr("Remote Buttons"); break;
                    case DEV_AIRPLAY: out[i] = "AirPlay"; break;
                }
            }
            return out;
        }

        private String[] remotesDevicesValues() {
            if (!Config.LITE && airplayName.isEmpty()) refreshAirPlayName();
            int[] rows = remotesDevicesRows();
            String[] out = new String[rows.length];
            for (int i = 0; i < rows.length; i++) {
                switch (rows[i]) {
                    case DEV_REMOTE: out[i] = "›"; break;
                    case DEV_AIRPLAY: out[i] = Prefs.airplayEnabled() ? Ui.tr("On") + " \u00b7 " + airplayName : Ui.tr("Off"); break;
                }
            }
            return out;
        }

        private static String[] languageChoices() {
            String[] all = Ui.languages();
            String[] v = new String[all.length + 1];
            v[0] = "auto";
            System.arraycopy(all, 0, v, 1, all.length);
            return v;
        }

        private String need(int i) {
            switch (screen) {
                case HOME_SETTINGS: {
                    int[] rows = homeSettingRows();
                    return i >= 0 && i < rows.length && rows[i] == HS_PLAYING ? Capabilities.NEED_LISTENER : null;
                }
                case GENERAL: {
                    int[] rows = generalRows();
                    return i >= 0 && i < rows.length && rows[i] == GEN_POWER ? Capabilities.NEED_ADB : null;
                }
                case REMOTES_DEVICES: {
                    int[] rows = remotesDevicesRows();
                    return i >= 0 && i < rows.length && rows[i] == DEV_REMOTE ? Capabilities.NEED_REMOTE_BUTTONS : null;
                }
                case POWER: {
                    int id = powerRows()[i];
                    return id == P_WHERE ? Capabilities.NEED_OVERLAY : null;
                }
                case SHELF_EDIT: {
                    if (pickScroll + i >= shelfRows.size()) return null;
                    String key = shelfRows.get(pickScroll + i)[0];
                    return editingTop && !shelfOrder.contains(key) ? (HomeApps.TOP_LIVE.equals(key) ? Capabilities.NEED_LIVE_TV
                            : HomeApps.TOP_INPUTS.equals(key) ? Capabilities.NEED_INPUTS : null) : null;
                }
                default:
                    return null;
            }
        }

        private String unavailable(int i) {
            int n = rowCount();
            if (i < 0 || i >= n) return null;
            if (!drawingActivePane && drawingPane != null) {
                if (drawingPane.why == null || drawingPane.why.length != n
                        || drawingPane.whyState != whyState || drawingPane.whyScroll != pickScroll) {
                    drawingPane.why = new String[n];
                    drawingPane.whyState = whyState;
                    drawingPane.whyScroll = pickScroll;
                    for (int r = 0; r < n; r++) {
                        String need = need(r);
                        drawingPane.why[r] = need == null ? null : Capabilities.missing(getContext(), need);
                    }
                }
                return drawingPane.why[i];
            }
            if (whyRows == null || whyRows.length != n || whyScreen != screen || whyScroll != pickScroll) {
                whyRows = new String[n];
                whyScreen = screen;
                whyScroll = pickScroll;
                for (int r = 0; r < n; r++) {
                    String need = need(r);
                    whyRows[r] = need == null ? null : Capabilities.missing(getContext(), need);
                }
            }
            return whyRows[i];
        }

        private boolean tellWhy() {
            String why = unavailable(focus);
            if (whyToast != null) whyToast.cancel();
            whyToast = why == null ? null : Toast.makeText(getContext(), why, Toast.LENGTH_LONG);
            if (whyToast != null) whyToast.show();
            return why != null;
        }

        private static final int P_SLEEP = 0, P_SHOW = 1, P_WHERE = 2;

        private int[] powerRows() {
            return Prefs.sleepShown() ? new int[] {P_SLEEP, P_SHOW, P_WHERE} : new int[] {P_SLEEP, P_SHOW};
        }

        private int powerRow() {
            int[] rows = powerRows();
            return rows[Math.min(focus, rows.length - 1)];
        }

        private int powerFocus(int id) {
            int[] rows = powerRows();
            for (int i = 0; i < rows.length; i++) if (rows[i] == id) return i;
            return 0;
        }

        private String[] powerLabels() {
            int[] rows = powerRows();
            String[] out = new String[rows.length];
            for (int i = 0; i < rows.length; i++) {
                switch (rows[i]) {
                    case P_SLEEP: out[i] = Ui.tr("Sleep Timer"); break;
                    case P_SHOW: out[i] = Ui.tr("Show Time Left"); break;
                    default: out[i] = Ui.tr("Position");
                }
            }
            return out;
        }

        private String[] powerValues() {
            int[] rows = powerRows();
            String[] out = new String[rows.length];
            for (int i = 0; i < rows.length; i++) {
                switch (rows[i]) {
                    case P_SLEEP: out[i] = sleepLeft == 0 ? Ui.tr("Off") : Ui.trf("{time} left", "time", SleepTimer.duration(sleepLeft)); break;
                    case P_SHOW: out[i] = onOff(Prefs.sleepShown()); break;
                    default: out[i] = SleepOverlay.placeName(Prefs.sleepPlace());
                }
            }
            return out;
        }

        private void activatePower() {
            Context c = getContext();
            List<String[]> list = new ArrayList<>();
            switch (powerRow()) {
                case P_SLEEP:
                    list.add(new String[] {"0", Ui.tr("Off")});
                    for (int m : new int[] {5, 10, 15, 20, 30, 45, 60, 90, 120, 180, 240}) {
                        list.add(new String[] {String.valueOf(m), SleepTimer.duration(m)});
                    }
                    int left = SleepTimer.minutesLeft(c);
                    openChoices(PICK_SLEEP, list, String.valueOf(left));
                    return;
                case P_WHERE:
                    for (int i = 0; i < SleepOverlay.PLACES; i++) list.add(new String[] {String.valueOf(i), SleepOverlay.placeName(i)});
                    openChoices(PICK_PLACE, list, String.valueOf(Prefs.sleepPlace()));
                    return;
                default:
                    adjustSetting(1);
            }
        }

        private void openChoices(int which, List<String[]> list, String now) {
            choices.clear();
            choices.addAll(list);
            choiceNow = now;
            openPicker(which);
        }

        private void pickPower() {
            Context c = getContext();
            String[] choice = choices.get(pickScroll + focus);
            if (pickFor == PICK_SLEEP) {
                SleepTimer.set(c, Integer.parseInt(choice[0]));
                sleepLeft = SleepTimer.minutesLeft(c);
            } else {
                Prefs.setSleepPlace(Integer.parseInt(choice[0]));
                SleepOverlay.update(c);
            }
            popScreen();
        }

        private String[] listLabels() {
            switch (screen) {
                case REMOTE_KEYS: return keyLabels();
                case POWER: return powerLabels();
                case UPDATE: return updateLabels();
                case PICKS: return picksLabels();
                case SAVER: return saverLabels();
                case WEATHER: return weatherLabels();
                case GENERAL: return generalLabels();
                case APPEARANCE: return appearanceLabels();
                case REMOTES_DEVICES: return remotesDevicesLabels();
                case ACCESSIBILITY: return accessibilityLabels();
                case CAT_LIST: return categoryListLabels();
                default: return homeSettingLabels();
            }
        }

        private String[] listValues() {
            switch (screen) {
                case REMOTE_KEYS:
                    if (cachedKeyValues == null) refreshKeyValues();
                    return cachedKeyValues.clone();
                case POWER: return powerValues();
                case UPDATE: return updateValues();
                case PICKS: return picksValues();
                case SAVER: return saverValues();
                case WEATHER: return weatherValues();
                case GENERAL: return generalValues();
                case APPEARANCE: return appearanceValues();
                case REMOTES_DEVICES: return remotesDevicesValues();
                case ACCESSIBILITY: return accessibilityValues();
                case CAT_LIST: return categoryListValues();
                default: return homeSettingValues();
            }
        }

        private static String onOff(boolean on) {
            return on ? Ui.tr("On") : Ui.tr("Off");
        }

        private String[] keyLabels() {
            if (RemoteKeys.HISENSE) return new String[] {Ui.tr("Prime Video button"), Ui.tr("YouTube button"),
                    Ui.tr("Disney+ button"), Ui.tr("All Apps button"), Ui.tr("Settings button"), Ui.tr("Profile button")};
            if (RemoteKeys.DCOLOR) return new String[] {Ui.tr("Netflix button"), Ui.tr("YouTube button"),
                    Ui.tr("Prime Video button"), Ui.tr("Disney+ button")};
            if (RemoteKeys.STEM_NETFLIX) return new String[] {Ui.tr("Netflix button")};
            if (RemoteKeys.KTC) return new String[] {Ui.tr("Tabii button")};
            if (RemoteKeys.XIAOMI_PATCHWALL_ONLY) return new String[] {Ui.tr("PatchWall button")};
            if (RemoteKeys.XIAOMI) return new String[] {Ui.tr("Mi button"), Ui.tr("YouTube button"), Ui.tr("PatchWall button"),
                    Ui.tr("Okko button"), Ui.tr("VK button"), Ui.tr("Rutube button"), Ui.tr("KION button"),
                    Ui.tr("Wink button"), Ui.tr("IVI button")};
            if (RemoteKeys.SONY) return new String[] {Ui.tr("BRAVIA CORE button"),
                    Ui.tr("Netflix button"), Ui.tr("Disney+ button"),
                    Ui.tr("Prime Video button"), Ui.tr("YouTube button"),
                    Ui.tr("Crunchyroll button"), Ui.tr("Google Play button")};
            return new String[] {Ui.tr("Netflix button"), Ui.tr("YouTube button"),
                    Ui.tr("Prime Video button"), Ui.tr("TCL Channel button")};
        }

        /** Loads installed TV apps off the UI thread so opening Remote Buttons never stalls on PackageManager IPC. */
        private void loadAppsAsync() {
            appsLoading = appPkgs.isEmpty();
            refreshKeyValues();
            final int gen = ++appsLoadGen;
            final Context c = getContext().getApplicationContext();
            new Thread(() -> {
                try {
                    final List<String[]> found = new ArrayList<>();
                    for (String[] app : HomeApps.launchable(c)) {
                        if (!app[0].equals(c.getPackageName())) found.add(app);
                    }
                    Collections.sort(found, (a, b) -> a[1].toLowerCase(Locale.ROOT).compareTo(b[1].toLowerCase(Locale.ROOT)));
                    handler.post(() -> {
                        if (gen != appsLoadGen) return;
                        appPkgs.clear();
                        appLabels.clear();
                        appPkgs.add("");
                        appLabels.add(RemoteKeys.SONY ? Ui.tr("Sony default")
                                : RemoteKeys.XIAOMI ? Ui.tr("Xiaomi default") : Ui.tr("Nothing"));
                        if (RemoteKeys.XIAOMI) {
                            appPkgs.add(HomeMode.PKG);
                            appLabels.add("Kafe TV");
                        }
                        if (RemoteKeys.HISENSE) {
                            appPkgs.add(Prefs.ALL_APPS);
                            appLabels.add(Ui.tr("All Apps"));
                        }
                        for (String[] f : found) {
                            appPkgs.add(f[0]);
                            appLabels.add(f[1]);
                        }
                        appsLoading = false;
                        refreshKeyValues();
                        if (screen == REMOTE_KEYS) {
                            spoken.focusMoved();
                            wake();
                        }
                    });
                } catch (Throwable t) {
                    AppLog.w("load remote apps: " + t.getMessage());
                }
            }, "RemoteApps").start();
        }

        private void adjust(int dir) {
            if (adjustSetting(dir)) click.open();
        }

        private boolean adjustSetting(int dir) {
            boolean turnOff = screen == HOME_SETTINGS && homeSettingRows()[focus] == HS_PLAYING && Prefs.nowPlaying();
            if (unavailable(focus) != null && !turnOff) return false;
            if (screen == HOME_SETTINGS) {
                switch (homeSettingRows()[focus]) {
                    case HS_TOP: {
                        int at = java.util.Arrays.asList(Prefs.TOP_CONTENT).indexOf(Prefs.topContent());
                        String next = Prefs.TOP_CONTENT[(at + dir + Prefs.TOP_CONTENT.length) % Prefs.TOP_CONTENT.length];
                        if (next.equals(Prefs.TOP_PICKS) && Recs.key().isEmpty()) {
                            Toast.makeText(getContext(), Ui.tr("Add your TMDB key to show Content."), Toast.LENGTH_LONG).show();
                            openKeyScreen(true);
                            return true;
                        }
                        Prefs.setTopContent(next);
                        handler.removeCallbacks(askWatch);
                        watchGrantPending = false;
                        watchPickPending = true;
                        break;
                    }
                    case HS_CALENDAR:
                        Prefs.setCalendar(!Prefs.calendar());
                        break;
                    case HS_PLAYING:
                        Prefs.setNowPlaying(!Prefs.nowPlaying());
                        HomeMode.nowPlayingAccess(getContext());
                        break;
                    default:
                        return false;
                }
                HomeData.get(getContext()).settingsChanged();
                return true;
            }
            if (screen == PICKS) {
                return false;
            }
            if (screen == SAVER) {
                if (focus == SV_WATCH) {
                    Prefs.setSaverWatch(!Prefs.saverWatch());
                    HomeData.get(getContext()).settingsChanged();
                    return true;
                }
                if (focus == SV_PHOTOS && cachedPhotoCount > 0) {
                    Prefs.setPhotos(!Prefs.photos());
                    return true;
                }
                return false;
            }
            if (screen == WEATHER) {
                switch (focus) {
                    case WX_WIDGET:
                        Prefs.setWeather(!Prefs.weather());
                        break;
                    case WX_TEMP: {
                        int at = java.util.Arrays.asList(UNITS).indexOf(Prefs.temperature());
                        Prefs.setTemperature(UNITS[(at + dir + UNITS.length) % UNITS.length]);
                        break;
                    }
                    case WX_FORECAST:
                        if (!Prefs.weather()) return false;
                        Prefs.setForecast(Prefs.forecast().equals("days") ? "hours" : "days");
                        return true;
                    default:
                        return false;
                }
                HomeData.get(getContext()).settingsChanged();
                return true;
            }
            if (screen == GENERAL) {
                if (generalRows()[focus] == GEN_SOUNDS) {
                    Prefs.setSounds(!Prefs.sounds());
                    HomeData.get(getContext()).settingsChanged();
                    return true;
                }
                return false;
            }
            if (screen == APPEARANCE) {
                if (appearanceRows()[focus] == APP_THEME) {
                    int at = java.util.Arrays.asList(THEMES).indexOf(Prefs.theme());
                    Prefs.setTheme(THEMES[(at + dir + THEMES.length) % THEMES.length]);
                    night = HomeData.get(getContext()).isNight(System.currentTimeMillis());
                    applyTheme();
                    SleepOverlay.update(getContext());
                    HomeData.get(getContext()).settingsChanged();
                    return true;
                }
                return false;
            }
            if (screen == REMOTES_DEVICES) {
                if (remotesDevicesRows()[focus] == DEV_AIRPLAY) {
                    Prefs.setAirplayEnabled(!Prefs.airplayEnabled());
                    refreshAirPlayName();
                    AirPlayServer.startIfEnabled(getContext());
                    HomeData.get(getContext()).settingsChanged();
                    return true;
                }
                return false;
            }
            if (screen == ACCESSIBILITY) {
                switch (focus) {
                    case ACC_LARGE_TEXT:
                        Prefs.setLargeText(!Prefs.largeText());
                        break;
                    case ACC_REDUCE_TRANSPARENCY:
                        Prefs.setReduceTransparency(!Prefs.reduceTransparency());
                        break;
                    case ACC_HIGH_CONTRAST:
                        Prefs.setHighContrastFocus(!Prefs.highContrastFocus());
                        break;
                    case ACC_REDUCE_MOTION:
                        Prefs.setReduceMotion(!Prefs.reduceMotion());
                        break;
                    default:
                        return false;
                }
                rebuildPaints();
                applyTheme();
                HomeData.get(getContext()).settingsChanged();
                return true;
            }
            if (screen == POWER) {
                int row = powerRow();
                if (row == P_SLEEP) {
                    SleepTimer.step(getContext(), dir);
                    sleepLeft = SleepTimer.minutesLeft(getContext());
                } else if (row == P_SHOW) {
                    Prefs.setSleepShown(!Prefs.sleepShown());
                    SleepOverlay.update(getContext());
                } else if (row == P_WHERE) {
                    Prefs.setSleepPlace((Prefs.sleepPlace() + dir + SleepOverlay.PLACES) % SleepOverlay.PLACES);
                    SleepOverlay.update(getContext());
                } else {
                    return false;
                }
                focus = powerFocus(row);
                return true;
            }
            if (screen == PICK_FROM) {
                return toggleService();
            }
            if (screen == REMOTE_KEYS) {
                if (appsLoading || appPkgs.isEmpty()) return false;
                int n = appPkgs.size();
                int at = appPkgs.indexOf(Prefs.keyApp(Prefs.KEYS[focus]));
                int next = at < 0 ? (dir > 0 ? 0 : n - 1) : (at + dir + n) % n;
                Prefs.setKeyApp(Prefs.KEYS[focus], appPkgs.get(next));
                refreshKeyValues();
                HomeMode.ensureRemoteService(getContext(), 3_000);
                return true;
            }
            return false;
        }

        private void askCity() {
            if (Ui.tr("Searching…").equals(cityStatus)) return;
            click.open();
            EditText field = new EditText(activity);
            field.setSingleLine(true);
            field.setHint(Ui.tr("Type the city's name"));
            field.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
            AlertDialog dialog = new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle(Ui.tr("City"))
                    .setView(field)
                    .setPositiveButton(Ui.tr("Search"), (d, which) -> searchCity(field.getText().toString()))
                    .setNegativeButton(Ui.tr("Cancel"), null)
                    .create();
            field.setOnEditorActionListener((v, action, event) -> {
                dialog.dismiss();
                searchCity(field.getText().toString());
                return true;
            });
            dialog.show();
        }

        // MARK: - QR Pairing screens (TMDB key & My Photos)

        private void updateKeepScreenOn() {
            if (keyPage != null || traktPage != null || traktPolling
                    || photoPage != null || (screen == REMOTE_PAGE && remotePage != null)) {
                activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            } else {
                activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            }
        }

        private static final int K_NEW = 0, K_TYPE = 1, K_REMOVE = 2;

        private static String keyLabel(int id) {
            return id == K_NEW ? Ui.tr("New code") : id == K_TYPE ? Ui.tr("Type it with the remote") : Ui.tr("Remove the key");
        }

        private void openKeyScreen(boolean forTopContent) {
            keyForTopContent = forTopContent;
            pushScreen(TMDB_KEY, 0, 0);
            String steps = Ui.tr("Free, and it takes two minutes:") + "\n1. " + Ui.tr("Create an account at themoviedb.org.")
                    + "\n2. " + Ui.tr("Open Settings → API and request a developer key.")
                    + "\n3. " + Ui.tr("Scan this code with your phone and paste the API Read Access Token (or the API Key) there.");
            String purpose = Ui.tr("The key brings the picks: what's trending on your streaming apps, with their photos on the screensaver.");
            keyQrScreen.configure(Ui.tr("TMDB key"), purpose, steps, notice, k);
            startKeyPage();
        }

        private void startKeyPage() {
            stopKeyPage();
            InetAddress lan = KeyPage.lanAddress(getContext());
            if (lan == null) {
                setKeyStatus(Ui.tr("The TV isn't on a network: connect it, or type the key."), true);
            } else {
                try {
                    keyPage = new KeyPage(lan, keyListener);
                    keyQrScreen.setPage(keyPage.url);
                    updateKeepScreenOn();
                    setKeyStatus(Ui.tr("Waiting for your phone. The code works for 5 minutes."), false);
                } catch (IOException | RuntimeException e) {
                    stopKeyPage();
                    setKeyStatus(Ui.trf("Error: {error}.", "error", e.getMessage()), true);
                }
            }
            keyRowsChanged();
        }

        void stopKeyPage() {
            if (keyPage != null) keyPage.close();
            keyPage = null;
            keyQrScreen.clearPage();
            updateKeepScreenOn();
        }

        private final KeyPage.Listener keyListener = new KeyPage.Listener() {
            @Override public void checking() {
                handler.post(() -> {
                    keyChecking = true;
                    setKeyStatus(Ui.tr("Checking the key with TMDB…"), false);
                    keyRowsChanged();
                });
            }

            @Override public String accept(String key) {
                return saveKey(key);
            }

            @Override public void closed(KeyPage page, boolean expired) {
                handler.post(() -> {
                    if (page != keyPage) return;
                    stopKeyPage();
                    if (expired) setKeyStatus(Ui.tr("This code has expired."), false);
                    keyRowsChanged();
                });
            }
        };

        private String saveKey(String pasted) {
            String key = Recs.cleanKey(pasted);
            String why = key.isEmpty() ? Ui.tr("That doesn't look like a TMDB key.") : Recs.checkKey(key);
            if (why == null) Prefs.setTmdbKey(key);
            handler.post(() -> {
                keyChecking = false;
                if (why == null) {
                    stopKeyPage();
                    if (keyForTopContent) {
                        Prefs.setTopContent(Prefs.TOP_PICKS);
                        keyForTopContent = false;
                        HomeData.get(getContext()).settingsChanged();
                    }
                    setKeyStatus(Ui.tr("Saved. The picks arrive in a moment."), false);
                    Recs.get(getContext()).refreshIfStale();
                } else {
                    setKeyStatus(why, true);
                }
                keyRowsChanged();
            });
            return why;
        }

        private void keyRowsChanged() {
            int[] ids = new int[3];
            int n = 0;
            if (keyPage == null && !keyChecking) ids[n++] = K_NEW;
            ids[n++] = K_TYPE;
            if (!Prefs.tmdbKey().isEmpty()) ids[n++] = K_REMOVE;
            int nextFocus = keyQrScreen.updateRows(ids, n, focus, K_TYPE, K_NEW);
            if (screen != TMDB_KEY) return;
            focus = nextFocus;
            wake();
            spoken.focusMoved();
        }

        private void setKeyStatus(String text, boolean error) {
            keyQrScreen.setStatus(text, error, notice, warnText, k);
            if (screen == TMDB_KEY && running) announceForAccessibility(text);
            wake();
        }

        private void activateKey() {
            if (focus >= keyQrScreen.rowIds.length) return;
            switch (keyQrScreen.rowIds[focus]) {
                case K_NEW: startKeyPage(); click.open(); break;
                case K_TYPE: askKey(); break;
                default: askRemoveKey();
            }
        }

        private void askKey() {
            if (keyChecking) return;
            click.open();
            EditText field = new EditText(activity);
            field.setSingleLine(true);
            field.setHint(Ui.tr("API Read Access Token or API Key"));
            field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                    | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            field.setImeOptions(EditorInfo.IME_ACTION_DONE);
            AlertDialog dialog = new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle(Ui.tr("TMDB key"))
                    .setView(field)
                    .setPositiveButton(Ui.tr("Save"), (d, which) -> typedKey(field.getText().toString()))
                    .setNegativeButton(Ui.tr("Cancel"), null)
                    .create();
            field.setOnEditorActionListener((v, action, event) -> {
                dialog.dismiss();
                typedKey(field.getText().toString());
                return true;
            });
            dialog.show();
        }

        private void typedKey(String text) {
            if (text.trim().isEmpty() || keyChecking) return;
            keyChecking = true;
            setKeyStatus(Ui.tr("Checking the key with TMDB…"), false);
            keyRowsChanged();
            new Thread(() -> {
                try {
                    saveKey(text);
                } catch (Throwable t) {
                    AppLog.w("typed key: " + t.getMessage());
                }
            }, "TmdbKey").start();
        }

        private void askRemoveKey() {
            click.open();
            AlertDialog dialog = new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle(Ui.tr("Remove the TMDB key?"))
                    .setPositiveButton(Ui.tr("Remove"), (d, which) -> {
                        Prefs.setTmdbKey("");
                        keyQrScreen.clearStatus();
                        keyRowsChanged();
                        spoken.focusMoved();
                    })
                    .setNegativeButton(Ui.tr("Cancel"), null)
                    .show();
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus();
        }

        // MARK: - Trakt.tv

        private static final int TR_SYNC = 0, TR_NEW_CODE = 1, TR_DISCONNECT = 2, TR_CLEAR_CREDS = 3;

        private static String traktLabel(int id) {
            switch (id) {
                case TR_SYNC: return Ui.tr("Sync now");
                case TR_NEW_CODE: return Ui.tr("New code");
                case TR_DISCONNECT: return Ui.tr("Disconnect");
                default: return Ui.tr("Remove credentials");
            }
        }

        private void openTraktScreen() {
            pushScreen(TRAKT, 0, 0);
            refreshTraktScreen(true);
        }

        private void refreshTraktScreen(boolean autoStart) {
            TraktClient trakt = TraktClient.get(getContext());
            if (trakt.isConnected()) {
                stopTraktFlow();
                String user = Prefs.traktUsername();
                String purpose = user.isEmpty()
                        ? Ui.tr("Connected to Trakt.tv.")
                        : Ui.trf("Connected as @{user}.", "user", user);
                String steps = Ui.trf("Filtered cache: {movies} movies · {shows} finished series.",
                        "movies", trakt.watchedMovieCount(), "shows", trakt.watchedShowCount());
                traktQrScreen.configure(Ui.tr("Trakt.tv"), purpose, steps, notice, k);
                if (trakt.isSyncing()) {
                    setTraktStatus(Ui.tr("Syncing watched history…"), false);
                } else if (!trakt.lastError().isEmpty()) {
                    setTraktStatus(Ui.trf("Error: {error}.", "error", trakt.lastError()), true);
                } else if (trakt.lastSyncAt() > 0L) {
                    setTraktStatus(Ui.tr("Watched movies and finished series are hidden from home picks."), false);
                } else {
                    traktQrScreen.clearStatus();
                }
                traktRowsChanged();
                return;
            }
            if (trakt.hasCredentials()) {
                String purpose = Ui.tr("Connect Trakt.tv to hide movies and finished series you've already watched from home picks.");
                String steps = Ui.tr("Waiting for an activation code from Trakt.tv…");
                traktQrScreen.configure(Ui.tr("Trakt.tv"), purpose, steps, notice, k);
                if (autoStart) startTraktDeviceAuth();
                else traktRowsChanged();
                return;
            }
            String purpose = Ui.tr("Connect Trakt.tv to hide movies and finished series you've already watched from home picks.");
            String steps = "1. " + Ui.tr("Open trakt.tv/oauth/applications and create an API app (Redirect URI: urn:ietf:wg:oauth:2.0:oob).")
                    + "\n2. " + Ui.tr("Scan this code with your phone and paste the Client ID and Client Secret.");
            traktQrScreen.configure(Ui.tr("Trakt.tv"), purpose, steps, notice, k);
            if (autoStart) startTraktCredPage();
            else traktRowsChanged();
        }

        private void startTraktCredPage() {
            stopTraktFlow();
            InetAddress lan = TraktPage.lanAddress(getContext());
            if (lan == null) {
                setTraktStatus(Ui.tr("The TV isn't on a network: connect it to set up Trakt.tv."), true);
            } else {
                try {
                    traktPage = new TraktPage(lan, traktPageListener);
                    traktQrScreen.setPage(traktPage.url);
                    updateKeepScreenOn();
                    setTraktStatus(Ui.tr("Waiting for your phone. The code works for 5 minutes."), false);
                } catch (IOException | RuntimeException e) {
                    stopTraktFlow();
                    setTraktStatus(Ui.trf("Error: {error}.", "error", e.getMessage()), true);
                }
            }
            traktRowsChanged();
        }

        private void startTraktDeviceAuth() {
            stopTraktFlow();
            final int gen = ++traktFlowGen;
            traktBusy = true;
            setTraktStatus(Ui.tr("Requesting activation code from Trakt.tv…"), false);
            traktRowsChanged();
            new Thread(() -> {
                try {
                    TraktClient.DeviceCode dc = TraktClient.get(getContext()).requestDeviceCode();
                    long expiresAt = System.currentTimeMillis() + dc.expiresIn * 1000L;
                    handler.post(() -> {
                        if (gen != traktFlowGen || screen != TRAKT) return;
                        traktBusy = false;
                        traktPolling = true;
                        String purpose = Ui.tr("Connect Trakt.tv to hide movies and finished series you've already watched from home picks.");
                        String steps = "1. " + Ui.trf("Open {url} or scan this code with your phone.", "url", dc.verificationUrl)
                                + "\n2. " + Ui.trf("Enter activation code: {code}", "code", dc.userCode);
                        traktQrScreen.configure(Ui.tr("Trakt.tv"), purpose, steps, notice, k);
                        traktQrScreen.setPage(dc.verificationUrl);
                        updateKeepScreenOn();
                        setTraktStatus(Ui.tr("Waiting for approval on Trakt.tv…"), false);
                        traktRowsChanged();
                        scheduleTraktPoll(gen, dc.deviceCode, dc.interval, expiresAt);
                    });
                } catch (Throwable t) {
                    String msg = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
                    handler.post(() -> {
                        if (gen != traktFlowGen || screen != TRAKT) return;
                        traktBusy = false;
                        setTraktStatus(Ui.trf("Error: {error}.", "error", msg), true);
                        traktRowsChanged();
                    });
                }
            }, "TraktDeviceCode").start();
        }

        private void scheduleTraktPoll(int gen, String deviceCode, int intervalSec, long expiresAt) {
            handler.postDelayed(() -> {
                if (gen != traktFlowGen || !traktPolling || screen != TRAKT) return;
                if (System.currentTimeMillis() >= expiresAt) {
                    stopTraktFlow();
                    setTraktStatus(Ui.tr("This code has expired."), false);
                    traktRowsChanged();
                    return;
                }
                new Thread(() -> {
                    TraktClient.PollResult res = TraktClient.get(getContext()).pollDeviceToken(deviceCode);
                    handler.post(() -> {
                        if (gen != traktFlowGen || !traktPolling || screen != TRAKT) return;
                        if (res.status == TraktClient.PollResult.OK) {
                            stopTraktFlow();
                            refreshTraktScreen(false);
                            setTraktStatus(Ui.tr("Connected. Syncing watched history…"), false);
                            TraktClient.get(getContext()).syncNow(() -> {
                                if (screen == TRAKT) refreshTraktScreen(false);
                            });
                            return;
                        }
                        if (res.status == TraktClient.PollResult.PENDING) {
                            scheduleTraktPoll(gen, deviceCode, intervalSec, expiresAt);
                            return;
                        }
                        if (res.status == TraktClient.PollResult.SLOW_DOWN) {
                            int nextSec = (int) (TraktRules.nextPollIntervalMs(intervalSec, 429) / 1000L);
                            scheduleTraktPoll(gen, deviceCode, nextSec, expiresAt);
                            return;
                        }
                        stopTraktFlow();
                        setTraktStatus(res.message.isEmpty() ? Ui.tr("This code has expired.") : res.message,
                                res.status != TraktClient.PollResult.EXPIRED);
                        traktRowsChanged();
                    });
                }, "TraktDevicePoll").start();
            }, TraktRules.nextPollIntervalMs(intervalSec, 200));
        }

        void stopTraktFlow() {
            traktFlowGen++;
            traktBusy = false;
            traktPolling = false;
            if (traktPage != null) traktPage.close();
            traktPage = null;
            traktQrScreen.clearPage();
            updateKeepScreenOn();
        }

        private final TraktPage.Listener traktPageListener = new TraktPage.Listener() {
            @Override public void checking() {
                handler.post(() -> {
                    traktBusy = true;
                    setTraktStatus(Ui.tr("Saving Trakt.tv credentials…"), false);
                    traktRowsChanged();
                });
            }

            @Override public String accept(String clientId, String clientSecret) {
                String id = TraktRules.cleanCredential(clientId);
                String secret = TraktRules.cleanCredential(clientSecret);
                if (id.isEmpty() || secret.isEmpty()) {
                    handler.post(() -> {
                        traktBusy = false;
                        setTraktStatus(Ui.tr("Invalid Client ID or Client Secret."), true);
                        traktRowsChanged();
                    });
                    return Ui.tr("Invalid Client ID or Client Secret.");
                }
                Prefs.setTraktCredentials(id, secret);
                handler.post(() -> {
                    traktBusy = false;
                    if (screen == TRAKT) startTraktDeviceAuth();
                });
                return null;
            }

            @Override public void closed(TraktPage page, boolean expired) {
                handler.post(() -> {
                    if (page != traktPage) return;
                    stopTraktFlow();
                    if (expired && screen == TRAKT) setTraktStatus(Ui.tr("This code has expired."), false);
                    traktRowsChanged();
                });
            }
        };

        private void traktRowsChanged() {
            TraktClient trakt = TraktClient.get(getContext());
            int[] ids = new int[4];
            int n = 0;
            if (trakt.isConnected()) {
                if (!trakt.isSyncing()) ids[n++] = TR_SYNC;
                ids[n++] = TR_DISCONNECT;
                ids[n++] = TR_CLEAR_CREDS;
            } else if (trakt.hasCredentials()) {
                if (!traktBusy && !traktPolling) ids[n++] = TR_NEW_CODE;
                ids[n++] = TR_CLEAR_CREDS;
            } else {
                if (traktPage == null && !traktBusy) ids[n++] = TR_NEW_CODE;
            }
            int nextFocus = traktQrScreen.updateRows(ids, n, focus, TR_SYNC, TR_NEW_CODE);
            if (screen != TRAKT) return;
            focus = nextFocus;
            wake();
            spoken.focusMoved();
        }

        private void setTraktStatus(String text, boolean error) {
            traktQrScreen.setStatus(text, error, notice, warnText, k);
            if (screen == TRAKT && running) announceForAccessibility(text);
            wake();
        }

        private void activateTrakt() {
            if (focus >= traktQrScreen.rowIds.length) return;
            TraktClient trakt = TraktClient.get(getContext());
            switch (traktQrScreen.rowIds[focus]) {
                case TR_SYNC:
                    click.open();
                    setTraktStatus(Ui.tr("Syncing watched history…"), false);
                    trakt.syncNow(() -> {
                        if (screen == TRAKT) refreshTraktScreen(false);
                    });
                    traktRowsChanged();
                    break;
                case TR_NEW_CODE:
                    click.open();
                    if (trakt.hasCredentials()) startTraktDeviceAuth();
                    else startTraktCredPage();
                    break;
                case TR_DISCONNECT:
                    askDisconnectTrakt();
                    break;
                case TR_CLEAR_CREDS:
                    askClearTraktCredentials();
                    break;
            }
        }

        private void askDisconnectTrakt() {
            click.open();
            AlertDialog dialog = new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle(Ui.tr("Disconnect Trakt.tv?"))
                    .setPositiveButton(Ui.tr("Disconnect"), (d, which) -> {
                        TraktClient.get(getContext()).disconnect();
                        if (screen == TRAKT) refreshTraktScreen(true);
                    })
                    .setNegativeButton(Ui.tr("Cancel"), null)
                    .show();
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus();
        }

        private void askClearTraktCredentials() {
            click.open();
            AlertDialog dialog = new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle(Ui.tr("Remove Trakt.tv credentials?"))
                    .setPositiveButton(Ui.tr("Remove"), (d, which) -> {
                        TraktClient.get(getContext()).clearAll();
                        if (screen == TRAKT) refreshTraktScreen(true);
                    })
                    .setNegativeButton(Ui.tr("Cancel"), null)
                    .show();
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus();
        }

        // MARK: - My Photos

        private static final int PH_NEW = 0, PH_REMOVE = 1;

        private static String photoLabel(int id) {
            return id == PH_NEW ? Ui.tr("New code") : Ui.tr("Remove all photos");
        }

        private void openPhotosScreen() {
            pushScreen(MY_PHOTOS, 0, 0);
            refreshPhotoCount();
            String steps = "1. " + Ui.tr("Connect your phone to the same Wi-Fi network as the TV.")
                    + "\n2. " + Ui.tr("Scan this code with your phone to add or remove photos.");
            String purpose = Ui.tr("Show your own photos on the screensaver, and as the home screen's background in Clock mode.");
            photoQrScreen.configure(Ui.tr("My Photos"), purpose, steps, notice, k);
            startPhotoPage();
        }

        private void startPhotoPage() {
            stopPhotoPage();
            InetAddress lan = KeyPage.lanAddress(getContext());
            if (lan == null) {
                setPhotoStatus(Ui.tr("The TV isn't on a network: connect it to Wi-Fi or Ethernet."), true);
            } else {
                try {
                    photoPage = new PhotoPage(getContext(), lan, photoListener);
                    photoQrScreen.setPage(photoPage.url);
                    updateKeepScreenOn();
                    updatePhotoStatus(false);
                } catch (IOException | RuntimeException e) {
                    stopPhotoPage();
                    setPhotoStatus(Ui.trf("Error: {error}.", "error", e.getMessage()), true);
                }
            }
            photosRowsChanged();
        }

        void stopPhotoPage() {
            if (photoPage != null) photoPage.close();
            photoPage = null;
            photoQrScreen.clearPage();
            updateKeepScreenOn();
        }

        private final PhotoPage.Listener photoListener = new PhotoPage.Listener() {
            @Override public void receiving() {
                handler.post(() -> {
                    if (photoPage == null) return;
                    updatePhotoStatus(true);
                });
            }

            @Override public void changed() {
                handler.post(() -> {
                    refreshPhotoCount();
                    if (screen == MY_PHOTOS) {
                        updatePhotoStatus(false);
                        photosRowsChanged();
                    } else {
                        wake();
                    }
                });
            }

            @Override public void closed(PhotoPage page, boolean expired) {
                handler.post(() -> {
                    if (page != photoPage) return;
                    stopPhotoPage();
                    if (expired) setPhotoStatus(Ui.tr("This code has expired."), false);
                    photosRowsChanged();
                });
            }
        };

        private void updatePhotoStatus(boolean receiving) {
            int n = cachedPhotoCount;
            String text = receiving
                    ? Ui.trf("Receiving photos… ({a} of {b})", "a", n, "b", Photos.MAX)
                    : Ui.trf("{a} of {b} photos on the TV.", "a", n, "b", Photos.MAX);
            setPhotoStatus(text, false);
        }

        private void photosRowsChanged() {
            int[] ids = new int[2];
            int n = 0;
            if (photoPage == null) ids[n++] = PH_NEW;
            if (cachedPhotoCount > 0) ids[n++] = PH_REMOVE;
            int nextFocus = photoQrScreen.updateRows(ids, n, focus, PH_REMOVE, PH_NEW);
            if (screen != MY_PHOTOS) return;
            focus = nextFocus;
            wake();
            spoken.focusMoved();
        }

        private void setPhotoStatus(String text, boolean error) {
            photoQrScreen.setStatus(text, error, notice, warnText, k);
            if (screen == MY_PHOTOS && running) announceForAccessibility(text);
            wake();
        }

        private void activatePhotos() {
            if (focus >= photoQrScreen.rowIds.length) return;
            if (photoQrScreen.rowIds[focus] == PH_NEW) {
                startPhotoPage();
                click.open();
            } else {
                askRemovePhotos();
            }
        }

        // MARK: - Configure on phone

        private static final int RM_NEW = 0;

        private static String remoteLabel(int id) {
            return Ui.tr("New code");
        }

        private void configureRemoteQrScreen(boolean forBackup) {
            String steps = forBackup
                    ? "1. " + Ui.tr("Connect your phone to the same Wi-Fi network as the TV.")
                        + "\n2. " + Ui.tr("Scan this code to export or restore a backup from your phone.")
                    : "1. " + Ui.tr("Connect your phone to the same Wi-Fi network as the TV.")
                        + "\n2. " + Ui.tr("Scan this code with your phone to configure Kafe TV.");
            String purpose = forBackup
                    ? Ui.tr("Export your settings to a file or restore a backup on this TV.")
                    : Ui.tr("Change the shelf, city, theme and photos from your phone, without the remote.");
            remoteQrScreen.configure(forBackup ? Ui.tr("Backup & Restore") : Ui.tr("Configure on phone"), purpose, steps, notice, k);
        }

        private void openRemoteScreen(boolean forBackup) {
            remoteForBackup = forBackup;
            pushScreen(REMOTE_PAGE, 0, 0);
            configureRemoteQrScreen(forBackup);
            if (remotePage == null) {
                startRemotePage(true);
            } else {
                remoteQrScreen.setPage(forBackup ? remotePage.url + "#backup" : remotePage.url);
                updateKeepScreenOn();
                remoteRowsChanged();
            }
        }

        private void startRemotePage(boolean tellErrors) {
            if (Config.LITE) return;
            stopRemotePage();
            InetAddress lan = KeyPage.lanAddress(getContext());
            if (lan == null) {
                if (tellErrors) setRemoteStatus(Ui.tr("The TV isn't on a network: connect it to Wi-Fi or Ethernet."), true);
            } else {
                try {
                    remotePage = new RemotePage(getContext(), lan, remoteListener);
                    remoteQrScreen.setPage(remoteForBackup ? remotePage.url + "#backup" : remotePage.url);
                    updateKeepScreenOn();
                    remoteQrScreen.clearStatus();
                } catch (IOException | RuntimeException e) {
                    stopRemotePage();
                    if (tellErrors) setRemoteStatus(Ui.trf("Error: {error}.", "error", e.getMessage()), true);
                }
            }
            remoteRowsChanged();
        }

        void stopRemotePage() {
            if (remotePage != null) remotePage.close();
            remotePage = null;
            remoteQrScreen.clearPage();
            updateKeepScreenOn();
        }

        private final RemotePage.Listener remoteListener = new RemotePage.Listener() {
            @Override public void changed() {
                handler.post(() -> {
                    boolean nextNight = HomeData.get(getContext()).isNight(System.currentTimeMillis());
                    boolean a11yChanged = Prefs.accessibilityMask() != a11yMask;
                    if (a11yChanged && w > 0) rebuildPaints();
                    if (nextNight != night || a11yChanged) {
                        night = nextNight;
                        applyTheme();
                    }
                    wake();
                });
            }

            @Override public void photosChanged() {
                handler.post(() -> {
                    refreshPhotoCount();
                    wake();
                });
            }

            @Override public void photosReceiving() { }

            @Override public void backupRestored(String summary) {
                handler.post(() -> {
                    boolean nextNight = HomeData.get(getContext()).isNight(System.currentTimeMillis());
                    boolean a11yChanged = Prefs.accessibilityMask() != a11yMask;
                    if (a11yChanged && w > 0) rebuildPaints();
                    if (nextNight != night || a11yChanged) {
                        night = nextNight;
                        applyTheme();
                    }
                    cachedKeyValues = null;
                    clearPaneHints();
                    refreshPhotoCount();
                    if (screen == REMOTE_PAGE) {
                        configureRemoteQrScreen(remoteForBackup);
                        remoteRowsChanged();
                        setRemoteStatus(summary, false);
                    } else if (running) {
                        Toast.makeText(getContext(), summary, Toast.LENGTH_LONG).show();
                    }
                    wake();
                });
            }

            @Override public void closed(RemotePage page, boolean expired) {
                handler.post(() -> {
                    if (page != remotePage) return;
                    stopRemotePage();
                    if (expired) setRemoteStatus(Ui.tr("This code has expired."), false);
                    remoteRowsChanged();
                });
            }
        };

        private void remoteRowsChanged() {
            int[] ids = remotePage == null ? new int[] {RM_NEW} : new int[0];
            int nextFocus = remoteQrScreen.updateRows(ids, ids.length, focus, RM_NEW, RM_NEW);
            if (screen != REMOTE_PAGE) return;
            focus = nextFocus;
            wake();
            spoken.focusMoved();
        }

        private void setRemoteStatus(String text, boolean error) {
            remoteQrScreen.setStatus(text, error, notice, warnText, k);
            if (screen == REMOTE_PAGE && running) announceForAccessibility(text);
            wake();
        }

        private void activateRemote() {
            if (focus < remoteQrScreen.rowIds.length && remoteQrScreen.rowIds[focus] == RM_NEW) {
                startRemotePage(true);
                click.open();
            }
        }

        private void askRemovePhotos() {
            int n = cachedPhotoCount;
            if (n == 0) return;
            click.open();
            final Context appCtx = getContext().getApplicationContext();
            AlertDialog dialog = new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle(Ui.plural("plural|one:Remove {n} photo?|other:Remove {n} photos?", n))
                    .setPositiveButton(Ui.tr("Remove"), (d, which) -> new Thread(() -> {
                        try {
                            Photos.removeAll(appCtx);
                        } catch (Throwable t) {
                            AppLog.w("remove photos: " + t.getMessage());
                        }
                        handler.post(() -> {
                            cachedPhotoCount = 0;
                            if (screen == SAVER && focus >= rowCount()) focus = Math.max(0, rowCount() - 1);
                            if (screen == MY_PHOTOS) {
                                updatePhotoStatus(false);
                                photosRowsChanged();
                            } else {
                                syncPopTargets(true);
                                wake();
                                spoken.focusMoved();
                            }
                        });
                    }, "RemovePhotos").start())
                    .setNegativeButton(Ui.tr("Cancel"), null)
                    .show();
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus();
        }

        private void searchCity(String name) {
            if (name.trim().isEmpty()) return;
            cityStatus = Ui.tr("Searching…");
            wake();
            new Thread(() -> {
                List<String[]> found;
                String error;
                try {
                    found = HomeData.findCity(name);
                    error = found.isEmpty() ? Ui.tr("No city with that name.") : "";
                } catch (Throwable e) {
                    found = new ArrayList<>();
                    error = Ui.trf("Couldn't search now: {error}", "error", e.getMessage());
                    AppLog.w("city search: " + e.getMessage());
                }
                final List<String[]> result = found;
                final String message = error;
                handler.post(() -> {
                    cityStatus = message;
                    if (!result.isEmpty() && screen == WEATHER) {
                        cities.clear();
                        cities.addAll(result);
                        openPicker(PICK_CITY);
                        syncPopTargets(true);
                        spoken.focusMoved();
                    }
                    wake();
                    if (!message.isEmpty()) handler.postDelayed(() -> { cityStatus = ""; wake(); }, 4000);
                });
            }, "CitySearch").start();
        }

        private boolean scrolling() {
            return screen == PICKER || screen == SHELF_EDIT || screen == PICK_FROM || screen == WATCH_APPS || screen == CAT_APPS;
        }

        private int listSize() {
            if (screen == WATCH_APPS) return watchApps == null ? 0 : watchApps.size() + (watchHiddenCount > 0 ? 1 : 0);
            if (screen == CAT_APPS) return catApps.size();
            return screen == SHELF_EDIT ? shelfRows.size() : screen == PICK_FROM ? services.size() : pickLabels.size();
        }

        void openCategoriesRoot() {
            navStack.clear();
            exitingPane = null;
            screen = CAT_LIST;
            focus = 0;
            pickScroll = 0;
            navStack.add(new NavPane(CAT_LIST, 0, 0));
            cameraDepth.snap(0);
            loadCategoryAppsAsync();
            syncPopTargets(true);
            wake();
        }

        void resetFromCategoriesIfNeeded() {
            if (navStack.isEmpty() || navStack.get(0).screen != CAT_LIST) return;
            navStack.clear();
            exitingPane = null;
            screen = MAIN;
            focus = 0;
            pickScroll = 0;
            navStack.add(new NavPane(MAIN, 0, 0));
            cameraDepth.snap(0);
            syncPopTargets(true);
            wake();
        }

        private void loadCategoryAppsAsync() {
            final int gen = ++catLoadGen;
            catLoading = true;
            final Context c = getContext().getApplicationContext();
            new Thread(() -> {
                List<String[]> found = HomeApps.launchable(c);
                List<String[]> filtered = new ArrayList<>(found.size());
                String own = c.getPackageName();
                for (String[] app : found) {
                    if (!own.equals(app[0]) && !HomeAppsRules.isHidden(app[0])) {
                        filtered.add(new String[] {app[0], app[1], HomeApps.categoryFor(c, app[0])});
                    }
                }
                Collections.sort(filtered, (a, b) -> a[1].toLowerCase(Locale.ROOT).compareTo(b[1].toLowerCase(Locale.ROOT)));
                handler.post(() -> {
                    if (gen != catLoadGen) return;
                    catApps.clear();
                    catApps.addAll(filtered);
                    catLoading = false;
                    if (screen == CAT_APPS && focus >= rowCount()) focus = Math.max(0, rowCount() - 1);
                    wake();
                });
            }, "kafe-cats").start();
        }

        private int countAppsInCategory(String cat) {
            int n = 0;
            for (String[] app : catApps) {
                if (cat.equals(app[2])) n++;
            }
            return n;
        }

        private String[] categoryListLabels() {
            String[] out = new String[HomeAppsRules.CATEGORIES.length];
            for (int i = 0; i < HomeAppsRules.CATEGORIES.length; i++) {
                out[i] = HomeApps.categoryLabel(HomeAppsRules.CATEGORIES[i]);
            }
            return out;
        }

        private String[] categoryListValues() {
            String[] out = new String[HomeAppsRules.CATEGORIES.length];
            for (int i = 0; i < HomeAppsRules.CATEGORIES.length; i++) {
                out[i] = catLoading ? "" : String.valueOf(countAppsInCategory(HomeAppsRules.CATEGORIES[i]));
            }
            return out;
        }

        private boolean toggleCategoryApp() {
            int at = pickScroll + focus;
            if (at < 0 || at >= catApps.size()) return false;
            String[] app = catApps.get(at);
            String next = HomeAppsRules.toggledCategory(app[2], catTarget);
            if (next == null) return false;
            Prefs.setAppCategory(app[0], next);
            app[2] = next;
            return true;
        }

        private void drawCategoryApps(Canvas c) {
            c.drawText(HomeApps.categoryLabel(catTarget), LIST_X * k + 30 * k, (LIST_TOP - 24) * k, subHeading);
            if (catLoading && catApps.isEmpty()) {
                c.drawText(Ui.tr("Loading…"), LIST_X * k + 30 * k, (LIST_TOP + 54) * k, subHint);
                return;
            }
            int rows = Math.min(PICK_VISIBLE, catApps.size());
            Context ctx = getContext();
            float cw = Symbols.width(ctx, "check", 26 * k);
            for (int i = 0; i < rows; i++) {
                float y = (LIST_TOP + 20 + i * (LIST_ROW_H + LIST_ROW_GAP)) * k;
                rowRect.set(LIST_X * k, y, LIST_R * k, y + LIST_ROW_H * k);
                float f = drawRowBackground(c, i);
                rowLabel.setColor(rowInk(0xF2, 0xFF, f));
                float base = rowRect.centerY() + Ui.halfCap(rowLabel);
                String[] app = catApps.get(pickScroll + i);
                boolean inCat = catTarget.equals(app[2]);
                float maxW = rowRect.width() - 120 * k;
                rowLabelFit.setColor(rowLabel.getColor());
                String name = TextUtils.ellipsize(app[1], rowLabelFit, maxW, TextUtils.TruncateAt.END).toString();
                c.drawText(name, rowRect.left + 30 * k, base, rowLabel);
                if (inCat) {
                    Symbols.draw(ctx, c, "check", rowRect.right - 30 * k - cw / 2, rowRect.centerY(), 26 * k, activeInk());
                }
            }
            float hy = (LIST_TOP + 20 + rows * (LIST_ROW_H + LIST_ROW_GAP) + 36) * k;
            String hint = HomeAppsRules.CAT_APPS.equals(catTarget)
                    ? Ui.tr("Select apps to place in Apps.")
                    : Ui.tr("Select apps to include in this category.");
            c.drawText(catApps.isEmpty() ? Ui.tr("No apps found.") : hint, LIST_X * k + 30 * k, hy, subHint);
        }

        // MARK: - Continue Watching apps

        private static final long WATCH_GRANT_MS = 10_000;

        private final Runnable askWatch = this::askWatch;
        private boolean watchPickPending, watchGrantPending;

        private void ensureWatchPermission() {
            if (Prefs.topContent().equals(Prefs.TOP_PICKS) && !WatchNext.allowed(getContext())) {
                HomeMode.requestWatchGrant(getContext());
                watchGrantPending = true;
                handler.removeCallbacks(askWatch);
                handler.postDelayed(askWatch, WATCH_GRANT_MS);
            }
        }

        private void commitWatch() {
            if (!watchPickPending) return;
            watchPickPending = false;
            handler.removeCallbacks(askWatch);
            ensureWatchPermission();
        }

        private void askWatch() {
            if (!running) return;
            watchGrantPending = false;
            if (Prefs.topContent().equals(Prefs.TOP_PICKS) && !WatchNext.allowed(getContext())) {
                activity.requestPermissions(new String[] {WatchNext.PERMISSION}, 1);
            }
        }

        private boolean watchLocked() {
            return !Prefs.topContent().equals(Prefs.TOP_PICKS);
        }

        private void scanWatchApps() {
            final int scan = ++watchScan;
            final Context c = getContext().getApplicationContext();
            new Thread(() -> {
                try {
                    final List<String[]> found = WatchNext.sources(c);
                    handler.post(() -> {
                        if (scan != watchScan) return;
                        watchApps = found;
                        if (screen == WATCH_APPS) {
                            pickScroll = 0;
                            focus = 0;
                            syncPopTargets(true);
                            spoken.focusMoved();
                        }
                        wake();
                    });
                } catch (Throwable t) {
                    AppLog.w("watch-apps scan: " + t.getMessage());
                }
            }, "watch-apps").start();
        }

        private String watchCount() {
            if (watchApps == null) return "…";
            Set<String> off = Prefs.watchOff();
            int on = 0;
            for (String[] app : watchApps) if (!off.contains(app[0])) on++;
            return appsSummary(on, watchApps.size());
        }

        private String hiddenLabel() {
            return Ui.trf("Show hidden items ({n})", "n", watchHiddenCount);
        }

        private void openWatchApps() {
            ensureWatchPermission();
            watchHiddenCount = Prefs.watchHidden().size();
            pushScreen(WATCH_APPS, 0, 0);
        }

        private void toggleWatchApp() {
            int at = pickScroll + focus;
            if (watchApps == null || at >= listSize()) return;
            click.open();
            if (at == watchApps.size()) {
                Prefs.setWatchHidden(new HashSet<>());
                watchHiddenCount = 0;
                int size = listSize();
                if (pickScroll > 0 && pickScroll + PICK_VISIBLE > size) pickScroll = Math.max(0, size - PICK_VISIBLE);
                focus = Math.max(0, Math.min(size - pickScroll, PICK_VISIBLE) - 1);
                announceForAccessibility(Ui.tr("Hidden items are back"));
                spoken.focusMoved();
                return;
            }
            Set<String> off = Prefs.watchOff();
            String pkg = watchApps.get(at)[0];
            if (!off.remove(pkg)) off.add(pkg);
            Prefs.setWatchOff(off);
            spoken.focusMoved();
        }

        private void drawWatchApps(Canvas c) {
            c.drawText(Ui.tr("Continue Watching from"),
                    LIST_X * k + 30 * k, (LIST_TOP - 24) * k, subHeading);
            if (watchApps == null || (watchApps.isEmpty() && watchHiddenCount == 0)) {
                c.drawText(watchApps == null ? Ui.tr("Looking for the apps…")
                        : Ui.tr("No app on this TV shares what you watch."), LIST_X * k + 30 * k, (LIST_TOP + 56) * k, subHint);
                return;
            }
            Set<String> off = Prefs.watchOff();
            int rows = rowCount();
            for (int i = 0; i < rows; i++) {
                int at = pickScroll + i;
                boolean hiddenRow = at == watchApps.size();
                boolean on = hiddenRow || !off.contains(watchApps.get(at)[0]);
                float y = (LIST_TOP + 20 + i * (LIST_ROW_H + LIST_ROW_GAP)) * k;
                rowRect.set(LIST_X * k, y, LIST_R * k, y + LIST_ROW_H * k);
                float f = drawRowBackground(c, i);
                rowLabel.setColor(on ? rowInk(0xF2, 0xFF, f) : rowInk(0x80, 0x80, f));
                rowValue.setColor(rowInk(0xB3, 0xB3, f));
                float base = rowRect.centerY() + Ui.halfCap(rowLabel);
                String label = hiddenRow ? hiddenLabel() : watchApps.get(at)[1];
                rowLabelFit.setColor(rowLabel.getColor());
                c.drawText(TextUtils.ellipsize(label, rowLabelFit, 560 * k, TextUtils.TruncateAt.END).toString(),
                        rowRect.left + 30 * k, base, rowLabel);
                if (!hiddenRow) drawToggleSwitch(c, rowRect.right - 30 * k, rowRect.centerY(), on, false);
            }
            float hy = (LIST_TOP + 20 + rows * (LIST_ROW_H + LIST_ROW_GAP) + 36) * k;
            c.drawText(Ui.tr("OK turns an app on or off in Continue Watching."), LIST_X * k + 30 * k, hy, subHint);
        }

        // MARK: - Shelf editor

        private void openShelfEditor(boolean top) {
            editingTop = top;
            shelfOrder.clear();
            shelfFixed.clear();
            shelfRows.clear();
            pushScreen(SHELF_EDIT, 0, 0);
            if (top) {
                shelfLoading = false;
                shelfOrder.addAll(HomeApps.topEditableKeys(getContext()));
                shelfFixed.addAll(HomeApps.topFixed());
                rebuildShelfRows(HomeApps.topCandidates());
                return;
            }
            shelfLoading = true;
            final int gen = ++shelfLoadGen;
            final Context c = getContext().getApplicationContext();
            new Thread(() -> {
                try {
                    PackageManager pm = c.getPackageManager();
                    final List<String> order = new ArrayList<>();
                    for (String pkg : HomeApps.shelfPackages(c)) {
                        if (HomeApps.launchIntent(pm, pkg) != null) order.add(pkg);
                    }
                    final List<String[]> candidates = HomeApps.shelfCandidates(c);
                    handler.post(() -> {
                        if (gen != shelfLoadGen || screen != SHELF_EDIT || editingTop) return;
                        shelfLoading = false;
                        shelfOrder.clear();
                        shelfOrder.addAll(order);
                        rebuildShelfRows(candidates);
                        whyRows = null;
                        syncPopTargets(true);
                        spoken.focusMoved();
                        wake();
                    });
                } catch (Throwable t) {
                    AppLog.w("shelf candidates: " + t.getMessage());
                }
            }, "ShelfApps").start();
        }

        private void rebuildShelfRows(List<String[]> candidates) {
            shelfRows.clear();
            for (String pkg : shelfOrder) {
                for (String[] cand : candidates) if (cand[0].equals(pkg)) { shelfRows.add(cand); break; }
            }
            for (String[] cand : candidates) if (!shelfOrder.contains(cand[0])) shelfRows.add(cand);
        }

        private void refreshShelfRows(String focusedPkg) {
            List<String[]> all = new ArrayList<>(shelfRows);
            rebuildShelfRows(all);
            for (int i = 0; i < shelfRows.size(); i++) {
                if (!shelfRows.get(i)[0].equals(focusedPkg)) continue;
                int visible = rowCount();
                if (i < pickScroll) pickScroll = i;
                else if (i >= pickScroll + visible) pickScroll = i - visible + 1;
                focus = i - pickScroll;
                break;
            }
            if (editingTop) Prefs.setTopButtons(shelfOrder); else Prefs.setShelf(shelfOrder);
        }

        private void toggleShelfApp() {
            if (shelfLoading || pickScroll + focus >= shelfRows.size()) return;
            String pkg = shelfRows.get(pickScroll + focus)[0];
            if (shelfOrder.contains(pkg)) shelfOrder.remove(pkg);
            else if (editingTop || shelfOrder.size() < HomeApps.maxShelf(getContext())) shelfOrder.add(pkg);
            else return;
            refreshShelfRows(pkg);
            click.open();
        }

        private void moveShelfApp(int dir) {
            if (shelfLoading || pickScroll + focus >= shelfRows.size()) return;
            String pkg = shelfRows.get(pickScroll + focus)[0];
            int at = shelfOrder.indexOf(pkg), to = at + dir;
            if (at < 0 || to < 0 || to >= shelfOrder.size()) return;
            shelfOrder.remove(at);
            shelfOrder.add(to, pkg);
            refreshShelfRows(pkg);
            click.move();
        }

        private void drawShelfEditor(Canvas c) {
            c.drawText(editingTop ? Ui.tr("Top Buttons") : Ui.tr("Shelf"), LIST_X * k + 30 * k, (LIST_TOP - 24) * k, subHeading);
            if (shelfLoading) {
                c.drawText(Ui.tr("Looking for the apps…"), LIST_X * k + 30 * k, (LIST_TOP + 56) * k, subHint);
                return;
            }
            int rows = rowCount();
            for (int i = 0; i < rows; i++) {
                String[] app = shelfRows.get(pickScroll + i);
                int place = shelfOrder.indexOf(app[0]);
                float y = (LIST_TOP + 20 + i * (LIST_ROW_H + LIST_ROW_GAP)) * k;
                rowRect.set(LIST_X * k, y, LIST_R * k, y + LIST_ROW_H * k);
                float f = drawRowBackground(c, i);
                boolean off = unavailable(i) != null;
                rowLabel.setColor(off ? rowInk(0x73, 0x73, f)
                        : place >= 0 ? rowInk(0xF2, 0xFF, f) : rowInk(0x80, 0x80, f));
                rowValue.setColor(off ? rowInk(0x59, 0x59, f) : rowInk(0xB3, 0xB3, f));
                float base = rowRect.centerY() + Ui.halfCap(rowLabel);
                rowLabelFit.setColor(rowLabel.getColor());
                c.drawText(TextUtils.ellipsize(app[1], rowLabelFit, 520 * k, TextUtils.TruncateAt.END).toString(),
                        rowRect.left + 30 * k, base, rowLabel);
                float right = rowRect.right - 30 * k;
                if (place >= 0 && !off) {
                    float cw = Symbols.width(getContext(), "check", 26 * k);
                    Symbols.draw(getContext(), c, "check", right - cw / 2, rowRect.centerY(), 26 * k, activeInk());
                    right -= cw + 16 * k;
                }
                c.drawText(off ? Ui.tr("Unavailable") : place >= 0 ? "#" + (place + 1) : Ui.tr("shelf|Off"), right, base, rowValue);
            }
            float hy = (LIST_TOP + 20 + rows * (LIST_ROW_H + LIST_ROW_GAP) + 36) * k;
            if (!editingTop && HomeApps.lowRam(getContext())) {
                c.drawText(Ui.tr("This TV has little memory, so the shelf holds fewer apps."), LIST_X * k + 30 * k, hy + 38 * k, subHint);
            }
            c.drawText(editingTop ? Ui.tr("OK adds or removes a button. ← → change the order.")
                    : HomeApps.maxShelf(getContext()) == Integer.MAX_VALUE ? Ui.tr("OK adds or removes an app. ← → change the order.")
                    : Ui.trf("OK adds or removes (up to {n}). ← → change the order.", "n", HomeApps.maxShelf(getContext())),
                    LIST_X * k + 30 * k, hy, subHint);
            if (editingTop) {
                float fy = hy + 68 * k;
                c.drawText(Ui.tr("FIXED ON THE RIGHT"), LIST_X * k + 30 * k, fy, header);
                for (int i = 0; i < shelfFixed.size(); i++) {
                    float y = fy + (24 + i * (LIST_ROW_H + LIST_ROW_GAP)) * k;
                    rowRect.set(LIST_X * k, y, LIST_R * k, y + LIST_ROW_H * k);
                    rowLabel.setColor(rowInk(0x80, 0x80, 0));
                    rowValue.setColor(rowInk(0x59, 0x59, 0));
                    float base = rowRect.centerY() + Ui.halfCap(rowLabel);
                    c.drawText(shelfFixed.get(i)[1], rowRect.left + 30 * k, base, rowLabel);
                    float right = rowRect.right - 30 * k;
                    float cw = Symbols.width(getContext(), "check", 26 * k);
                    Symbols.draw(getContext(), c, "check", right - cw / 2, rowRect.centerY(), 26 * k, rowInk(0x59, 0x59, 0));
                    right -= cw + 16 * k;
                    c.drawText("#" + (shelfOrder.size() + i + 1), right, base, rowValue);
                }
            }
        }

        private void openPicker(int which) {
            pickFor = which;
            pickLabels.clear();
            if (which == PICK_CITY) {
                for (String[] city : cities) pickLabels.add(city[0]);
                pickCurrent = -1;
            } else if (which == PICK_LANGUAGE) {
                String[] choices = languageChoices();
                for (String code : choices) {
                    pickLabels.add(code.equals("auto") ? Ui.tr("Automatic") : Ui.languageName(code));
                }
                pickCurrent = java.util.Arrays.asList(choices).indexOf(Prefs.language());
            } else if (which <= PICK_SLEEP) {
                pickCurrent = -1;
                for (int i = 0; i < choices.size(); i++) {
                    pickLabels.add(choices.get(i)[1]);
                    if (choices.get(i)[0].equals(choiceNow)) pickCurrent = i;
                }
            } else {
                pickLabels.addAll(appLabels);
                pickCurrent = appPkgs.indexOf(Prefs.keyApp(Prefs.KEYS[which - 1]));
            }
            int visible = Math.min(PICK_VISIBLE, pickLabels.size());
            int at = Math.max(0, pickCurrent);
            int nextScroll = Math.max(0, Math.min(at - 3, pickLabels.size() - visible));
            pushScreen(PICKER, at - nextScroll, nextScroll);
        }

        private void drawPicker(Canvas c) {
            String title = pickFor == PICK_CITY ? Ui.tr("City")
                    : pickFor == PICK_LANGUAGE ? Ui.tr("Language")
                    : pickFor == PICK_OPEN_WITH ? Ui.tr("Open with")
                    : pickFor == PICK_SLEEP ? Ui.tr("Sleep Timer") : pickFor == PICK_PLACE ? Ui.tr("Position")
                    : keyLabels()[pickFor - 1];
            c.drawText(title, LIST_X * k + 30 * k, (LIST_TOP - 24) * k, subHeading);
            int rows = rowCount();
            for (int i = 0; i < rows; i++) {
                int at = pickScroll + i;
                float y = (LIST_TOP + 20 + i * (LIST_ROW_H + LIST_ROW_GAP)) * k;
                rowRect.set(LIST_X * k, y, LIST_R * k, y + LIST_ROW_H * k);
                float f = drawRowBackground(c, i);
                boolean off = unavailable(i) != null;
                rowLabel.setColor(off ? rowInk(0x73, 0x73, f) : rowInk(0xF2, 0xFF, f));
                c.drawText(pickLabels.get(at), rowRect.left + 30 * k, rowRect.centerY() + Ui.halfCap(rowLabel), rowLabel);
                if (off) {
                    rowValue.setColor(rowInk(0x59, 0x59, f));
                    c.drawText(Ui.tr("Unavailable"), rowRect.right - 30 * k, rowRect.centerY() + Ui.halfCap(rowLabel), rowValue);
                } else if (at == pickCurrent) {
                    float cw = Symbols.width(getContext(), "check", 26 * k);
                    Symbols.draw(getContext(), c, "check", rowRect.right - 30 * k - cw / 2, rowRect.centerY(), 26 * k, activeInk());
                }
            }
            float hy = (LIST_TOP + 20 + rows * (LIST_ROW_H + LIST_ROW_GAP) + 36) * k;
            c.drawText((pickScroll + focus + 1) + " / " + pickLabels.size() + "  ·  " + Ui.tr("OK picks, Back cancels."),
                    LIST_X * k + 30 * k, hy, subHint);
        }

        private void countServicesOff() {
            List<String[]> installed = Recs.installedServices(getContext());
            servicesTotal = installed.size();
            servicesOn = 0;
            for (String[] service : installed) if (!Prefs.serviceOff(service[0])) servicesOn++;
        }

        private boolean toggleService() {
            int at = pickScroll + focus;
            if (at >= services.size()) return false;
            String key = services.get(at)[0];
            Prefs.setServiceOff(key, !Prefs.serviceOff(key));
            return true;
        }

        private void drawServices(Canvas c) {
            c.drawText(Ui.tr("Picks from"), LIST_X * k + 30 * k, (LIST_TOP - 24) * k, subHeading);
            int rows = Math.min(PICK_VISIBLE, services.size());
            for (int i = 0; i < rows; i++) {
                float y = (LIST_TOP + 20 + i * (LIST_ROW_H + LIST_ROW_GAP)) * k;
                rowRect.set(LIST_X * k, y, LIST_R * k, y + LIST_ROW_H * k);
                float f = drawRowBackground(c, i);
                rowLabel.setColor(rowInk(0xF2, 0xFF, f));
                rowValue.setColor(rowInk(0xB3, 0xB3, f));
                float base = rowRect.centerY() + Ui.halfCap(rowLabel);
                String[] service = services.get(pickScroll + i);
                boolean on = !Prefs.serviceOff(service[0]);
                c.drawText(service[1], rowRect.left + 30 * k, base, rowLabel);
                drawToggleSwitch(c, rowRect.right - 30 * k, rowRect.centerY(), on, false);
            }
            float hy = (LIST_TOP + 20 + rows * (LIST_ROW_H + LIST_ROW_GAP) + 36) * k;
            c.drawText(services.isEmpty() ? Ui.tr("No streaming apps on this TV.")
                    : Ui.tr("Titles from a service that is off are left out of the picks."),
                    LIST_X * k + 30 * k, hy, subHint);
        }

        private String screenHeading() {
            switch (screen) {
                case REMOTE_KEYS: return Ui.tr("Remote Buttons");
                case POWER: return Ui.tr("Sleep Timer");
                case UPDATE: return Ui.tr("Updates");
                case PICKS: return Ui.tr("Picks");
                case SAVER: return Ui.tr("Screensaver");
                case WEATHER: return Ui.tr("Weather");
                case GENERAL: return Ui.tr("General");
                case APPEARANCE: return Ui.tr("Appearance");
                case REMOTES_DEVICES: return Ui.tr("Remotes & Devices");
                case ACCESSIBILITY: return Ui.tr("Accessibility");
                case CAT_LIST: return Ui.tr("Manage categories");
                default: return Ui.tr("Home Screen");
            }
        }

        private int rowKind(int idx) {
            switch (screen) {
                case CAT_LIST:
                    return KIND_NAV;
                case GENERAL: {
                    int[] rows = generalRows();
                    if (idx < 0 || idx >= rows.length) return KIND_ACTION;
                    return rows[idx] == GEN_SOUNDS ? KIND_TOGGLE : KIND_NAV;
                }
                case APPEARANCE: {
                    int[] rows = appearanceRows();
                    if (idx < 0 || idx >= rows.length) return KIND_ACTION;
                    return rows[idx] == APP_THEME ? KIND_CYCLE : KIND_NAV;
                }
                case HOME_SETTINGS: {
                    int[] rows = homeSettingRows();
                    if (idx < 0 || idx >= rows.length) return KIND_ACTION;
                    switch (rows[idx]) {
                        case HS_TOP: return KIND_CYCLE;
                        case HS_CALENDAR: case HS_PLAYING: return KIND_TOGGLE;
                        default: return KIND_NAV;
                    }
                }
                case REMOTES_DEVICES: {
                    int[] rows = remotesDevicesRows();
                    if (idx < 0 || idx >= rows.length) return KIND_ACTION;
                    return rows[idx] == DEV_AIRPLAY ? KIND_TOGGLE : KIND_NAV;
                }
                case ACCESSIBILITY:
                    return KIND_TOGGLE;
                case PICKS:
                    return KIND_NAV;
                case SAVER:
                    if (idx == SV_WATCH) return KIND_TOGGLE;
                    if (idx == SV_PHOTOS) return KIND_NAV;
                    return KIND_ACTION;
                case WEATHER:
                    if (idx == WX_WIDGET) return KIND_TOGGLE;
                    if (idx == WX_CITY) return KIND_NAV;
                    return KIND_CYCLE;
                case POWER: {
                    int[] rows = powerRows();
                    if (idx < 0 || idx >= rows.length) return KIND_ACTION;
                    return rows[idx] == P_SHOW ? KIND_TOGGLE : KIND_NAV;
                }
                case REMOTE_KEYS:
                    return KIND_NAV;
                default:
                    return KIND_ACTION;
            }
        }

        private boolean rowToggleOn(int idx) {
            switch (screen) {
                case GENERAL: return Prefs.sounds();
                case HOME_SETTINGS: {
                    int id = homeSettingRows()[idx];
                    return id == HS_CALENDAR ? Prefs.calendar() : Prefs.nowPlaying();
                }
                case REMOTES_DEVICES: return Prefs.airplayEnabled();
                case ACCESSIBILITY:
                    if (idx == ACC_LARGE_TEXT) return Prefs.largeText();
                    if (idx == ACC_REDUCE_TRANSPARENCY) return Prefs.reduceTransparency();
                    if (idx == ACC_HIGH_CONTRAST) return Prefs.highContrastFocus();
                    return Prefs.reduceMotion();
                case SAVER: return Prefs.saverWatch();
                case WEATHER: return Prefs.weather();
                case POWER: return Prefs.sleepShown();
                default: return false;
            }
        }

        private boolean rowOpensScreen(int row) {
            return rowKind(row) == KIND_NAV;
        }

        private boolean rowDimmed(int row) {
            if (screen == UPDATE) {
                int[] rows = updateRows();
                int id = row >= 0 && row < rows.length ? rows[row] : -1;
                return id == UPD_PROGRESS || (id == UPD_CHECK && Updater.isChecking());
            }
            return (screen == PICKS && picksRow(row) == PK_WATCH && watchLocked())
                    || (screen == WEATHER && row == WX_FORECAST && !Prefs.weather());
        }

        private void drawList(Canvas c, float seconds) {
            boolean keys = screen == REMOTE_KEYS;
            String[] labels = listLabels();
            String[] values = listValues();
            c.drawText(screenHeading(), LIST_X * k + 30 * k, (LIST_TOP - 24) * k, subHeading);
            float pitch = LIST_ROW_H + LIST_ROW_GAP;
            int rows = keys ? labels.length : rowCount(), from = keys ? 0 : pickScroll;
            for (int i = 0; i < rows; i++) {
                int idx = from + i;
                float y = (LIST_TOP + 20 + i * pitch) * k;
                rowRect.set(LIST_X * k, y, LIST_R * k, y + LIST_ROW_H * k);
                float f = drawRowBackground(c, i);
                rowLabel.setColor(rowInk(0xF2, 0xFF, f));
                boolean locked = unavailable(i) != null, dimmed = !keys && rowDimmed(idx);
                if (locked) values[idx] = Ui.tr("Unavailable");
                rowValue.setColor(locked || dimmed ? rowInk(0x59, 0x59, f) : rowInk(0xB3, 0xB3, f));
                if (locked || dimmed) rowLabel.setColor(rowInk(0x73, 0x73, f));
                float base = rowRect.centerY() + Ui.halfCap(rowLabel);
                float right = rowRect.right - 30 * k;
                int kind = locked ? KIND_ACTION : rowKind(idx);
                boolean launcherBusy = !locked && screen == GENERAL && generalRows()[idx] == GEN_LAUNCHER && busy();

                if (launcherBusy) {
                    String shown = TextUtils.ellipsize(values[idx], rowValueFit, 420 * k, TextUtils.TruncateAt.END).toString();
                    rowValueFit.setColor(rowValue.getColor());
                    c.drawText(shown, right, base, rowValue);
                    float sx = right - rowValue.measureText(shown) - 26 * k;
                    spinner.setColor(activeInk());
                    Ui.spinner(c, sx, rowRect.centerY(), 12 * k, seconds * 1.3f, spinner);
                    float labelMax = Math.max(0, sx - 28 * k - (rowRect.left + 30 * k));
                    rowLabelFit.setColor(rowLabel.getColor());
                    c.drawText(TextUtils.ellipsize(labels[idx], rowLabelFit, labelMax, TextUtils.TruncateAt.END).toString(),
                            rowRect.left + 30 * k, base, rowLabel);
                    continue;
                }

                if (kind == KIND_NAV) {
                    float cw = Symbols.width(getContext(), "chevron_right", 22 * k);
                    Symbols.draw(getContext(), c, "chevron_right", right - cw / 2, rowRect.centerY(), 22 * k,
                            dimmed ? rowInk(0x33, 0x33, f) : rowInk(0x66, 0x99, f));
                    right -= cw + 16 * k;
                    if (values[idx].equals("›")) values[idx] = "";
                } else if (kind == KIND_TOGGLE) {
                    boolean on = rowToggleOn(idx);
                    right = drawToggleSwitch(c, right, rowRect.centerY(), on, dimmed);
                    // AirPlay shows device name next to the switch when enabled; other toggles need no duplicate On/Off text.
                    if (screen == REMOTES_DEVICES && remotesDevicesRows()[idx] == DEV_AIRPLAY && on && !airplayName.isEmpty()) {
                        values[idx] = airplayName;
                    } else {
                        values[idx] = "";
                    }
                }

                float availW = Math.max(0, right - rowRect.left - 30 * k);
                if (kind == KIND_CYCLE && !values[idx].isEmpty()) {
                    float cw = Symbols.width(getContext(), "chevron_right", 18 * k);
                    float cycleExtra = 2 * (cw + 10 * k);
                    float labelMax = Math.max(availW * 0.54f, availW - Math.min(availW * 0.46f, rowValue.measureText(values[idx]) + cycleExtra + 32 * k));
                    rowLabelFit.setColor(rowLabel.getColor());
                    String shownLabel = TextUtils.ellipsize(labels[idx], rowLabelFit, labelMax, TextUtils.TruncateAt.END).toString();
                    c.drawText(shownLabel, rowRect.left + 30 * k, base, rowLabel);
                    float room = Math.max(0, right - rowRect.left - 62 * k - rowLabel.measureText(shownLabel));
                    drawCycleValue(c, right, rowRect.centerY(), base, values[idx], f, dimmed, room);
                } else {
                    float labelMax = values[idx].isEmpty() ? availW
                            : Math.max(availW * 0.58f, availW - Math.min(availW * 0.42f, rowValue.measureText(values[idx]) + 32 * k));
                    rowLabelFit.setColor(rowLabel.getColor());
                    String shownLabel = TextUtils.ellipsize(labels[idx], rowLabelFit, labelMax, TextUtils.TruncateAt.END).toString();
                    c.drawText(shownLabel, rowRect.left + 30 * k, base, rowLabel);
                    if (!values[idx].isEmpty()) {
                        float room = Math.max(0, right - rowRect.left - 62 * k - rowLabel.measureText(shownLabel));
                        rowValueFit.setColor(rowValue.getColor());
                        c.drawText(TextUtils.ellipsize(values[idx], rowValueFit, room, TextUtils.TruncateAt.END).toString(),
                                right, base, rowValue);
                    }
                }
            }
            float hy = (LIST_TOP + 20 + rows * pitch + 36) * k;
            String hint = screen == SAVER && focus == SV_PHOTOS ? (cachedPhotoCount == 0
                    ? Ui.tr("OK: add photos from your phone.")
                    : Ui.tr("OK: add or remove photos; the arrows turn them on or off."))
                    : screen == POWER && powerRow() != P_SHOW && unavailable(focus) == null ? Ui.tr("OK opens the list. ← → change the value.")
                    : screen == PICKS && picksRow(focus) == PK_KEY ? Ui.tr("OK: send it from your phone, or type it.")
                    : screen == PICKS && picksRow(focus) == PK_TRAKT ? Ui.tr("Hide movies and finished series you've already watched.")
                    : screen == ACCESSIBILITY ? Ui.tr("Adjust text size, contrast, transparency, and animations.")
                    : screen == UPDATE ? updateHint()
                    : Ui.tr("OK or the arrows change the value.");
            int hintW = Math.max(1, Math.round((LIST_R - LIST_X - 60) * k));
            StaticLayout hl = drawingPane != null ? drawingPane.hintLayout : null;
            String hs = drawingPane != null ? drawingPane.hintShown : null;
            if (hl == null || !hint.equals(hs) || hl.getWidth() != hintW) {
                hl = StaticLayout.Builder.obtain(hint, 0, hint.length(), subHintText, hintW)
                        .setMaxLines(2).setEllipsize(TextUtils.TruncateAt.END).build();
                if (drawingPane != null) {
                    drawingPane.hintLayout = hl;
                    drawingPane.hintShown = hint;
                }
            }
            c.save();
            c.translate(LIST_X * k + 30 * k, hy - hl.getLineBaseline(0));
            hl.draw(c);
            c.restore();
            float afterHint = hy + (hl.getLineCount() > 1 ? hl.getHeight() - hl.getLineBaseline(0) : 0);
            if (screen == GENERAL) {
                drawModeFeedback(c, afterHint + 44 * k, busy(), busyText());
            } else if (screen == PICKS) {
                drawRecs(c, afterHint + 56 * k);
            } else if (keys) {
                c.drawText(RemoteKeys.VESTEL ? Ui.tr("YouTube, Prime Video and Google Play: the TV itself controls those buttons.")
                        : RemoteKeys.KTC ? Ui.tr("Netflix, YouTube and Prime Video: the TV itself controls those buttons.")
                        : RemoteKeys.SONY ? Ui.tr("Sony default: the button opens what it always did.")
                        : RemoteKeys.FORMOVIE || RemoteKeys.DCOLOR ? Ui.tr("The other buttons: the TV itself controls them.")
                        : RemoteKeys.XIAOMI ? Ui.tr("Xiaomi default: the button opens what it always did.")
                        : RemoteKeys.HISENSE ? Ui.tr("Netflix: the TV itself controls that button.")
                        : RemoteKeys.supported() ? Ui.tr("Disney and Globoplay: the TV itself controls those buttons.")
                        : Ui.tr("TCL remote buttons: on this TV they work as always."), LIST_X * k + 30 * k, afterHint + 38 * k, subHint);
                if (!RemoteKeys.FILTER_SAFE) c.drawText(Ui.tr("On this TV they work on Kafe TV's home screen only."),
                        LIST_X * k + 30 * k, afterHint + 76 * k, subHint);
            }
        }

        private void activate() {
            Context c = getContext();
            if (tellWhy()) return;
            if (screen == HOME_CHOICE) {
                boolean wantFree = focus == 0;
                boolean already = wantFree ? freeActive() : HomeMode.ORIGINAL.equals(state.optString("mode", HomeMode.ORIGINAL));
                if (!already && !busy()) {
                    HomeMode.request(c, wantFree ? HomeMode.FREE : HomeMode.ORIGINAL);
                    pendingAt = SystemClock.uptimeMillis();
                }
                popScreen();
                wake();
                spoken.focusMoved();
                return;
            } else if (screen == PICKER && pickFor == PICK_CITY) {
                String[] city = cities.get(pickScroll + focus);
                Prefs.setCity(city[1], city[2], city[3], city.length > 4 ? city[4] : "");
                HomeData.get(c).settingsChanged();
                popScreen();
                wake();
                spoken.focusMoved();
                return;
            } else if (screen == PICKER && pickFor == PICK_OPEN_WITH) {
                String[] choice = choices.get(pickScroll + focus);
                Prefs.setOpenWith(choice[0]);
                Recs.get(c).refreshIfStale();
                popScreen();
                wake();
                spoken.focusMoved();
                return;
            } else if (screen == PICKER && pickFor <= PICK_SLEEP) {
                pickPower();
                wake();
                spoken.focusMoved();
                return;
            } else if (screen == PICKER && pickFor == PICK_LANGUAGE) {
                Prefs.setLanguage(languageChoices()[pickScroll + focus]);
                cachedKeyValues = null;
                SleepOverlay.update(c);
                popScreen();
                wake();
                spoken.focusMoved();
                return;
            } else if (screen == PICKER) {
                int at = pickScroll + focus;
                Prefs.setKeyApp(Prefs.KEYS[pickFor - 1], appPkgs.get(at));
                refreshKeyValues();
                HomeMode.ensureRemoteService(c, 3_000);
                popScreen();
                wake();
                spoken.focusMoved();
                return;
            } else if (screen == SHELF_EDIT) {
                toggleShelfApp();
                wake();
                return;
            } else if (screen == WATCH_APPS) {
                toggleWatchApp();
                wake();
                return;
            } else if (screen == REMOTE_KEYS) {
                if (appsLoading || appPkgs.isEmpty()) return;
                openPicker(focus + 1);
            } else if (screen == TMDB_KEY) {
                activateKey();
                wake();
                spoken.focusMoved();
                return;
            } else if (screen == TRAKT) {
                activateTrakt();
                wake();
                spoken.focusMoved();
                return;
            } else if (screen == MY_PHOTOS) {
                activatePhotos();
                wake();
                spoken.focusMoved();
                return;
            } else if (screen == REMOTE_PAGE) {
                activateRemote();
                wake();
                spoken.focusMoved();
                return;
            } else if (screen == PICK_FROM) {
                if (toggleService()) click.open();
                wake();
                return;
            } else if (screen == CAT_LIST) {
                if (focus >= 0 && focus < HomeAppsRules.CATEGORIES.length) {
                    catTarget = HomeAppsRules.CATEGORIES[focus];
                    if (catApps.isEmpty() && !catLoading) loadCategoryAppsAsync();
                    pushScreen(CAT_APPS, 0, 0);
                }
                click.open();
                wake();
                return;
            } else if (screen == CAT_APPS) {
                if (toggleCategoryApp()) click.open();
                else click.move();
                wake();
                spoken.focusMoved();
                return;
            } else if (screen == POWER) {
                activatePower();
            } else if (screen == UPDATE) {
                activateUpdate();
                wake();
                return;
            } else if (screen == GENERAL) {
                int id = generalRows()[focus];
                if (id == GEN_LAUNCHER) {
                    if (busy()) return;
                    pushScreen(HOME_CHOICE, freeActive() ? 0 : 1, 0);
                } else if (id == GEN_LANG) {
                    openPicker(PICK_LANGUAGE);
                } else if (id == GEN_POWER) {
                    pushScreen(POWER, 0, 0);
                } else if (id == GEN_PHONE) {
                    openRemoteScreen(false);
                } else if (id == GEN_BACKUP) {
                    openRemoteScreen(true);
                } else if (id == GEN_UPDATE) {
                    pushScreen(UPDATE, 0, 0);
                    if (!Updater.hasUpdate(c) && !Updater.isChecking() && !Updater.isDownloading()) {
                        Updater.checkAsync(c, false);
                    }
                } else {
                    adjust(1);
                    wake();
                    return;
                }
            } else if (screen == APPEARANCE) {
                int id = appearanceRows()[focus];
                if (id == APP_SAVER) {
                    refreshPhotoCount();
                    pushScreen(SAVER, 0, 0);
                } else {
                    adjust(1);
                    wake();
                    return;
                }
            } else if (screen == HOME_SETTINGS) {
                int id = homeSettingRows()[focus];
                if (id == HS_PICKS) {
                    commitWatch();
                    Recs.invalidateApps();
                    countServicesOff();
                    watchApps = null;
                    scanWatchApps();
                    pushScreen(PICKS, 0, 0);
                } else if (id == HS_SHELF || id == HS_TOP_BTNS) {
                    commitWatch();
                    openShelfEditor(id == HS_TOP_BTNS);
                } else if (id == HS_WEATHER) {
                    commitWatch();
                    pushScreen(WEATHER, 0, 0);
                } else {
                    adjust(1);
                    wake();
                    return;
                }
            } else if (screen == REMOTES_DEVICES) {
                int id = remotesDevicesRows()[focus];
                if (id == DEV_REMOTE) {
                    HomeMode.ensureRemoteService(c, 0);
                    loadAppsAsync();
                    pushScreen(REMOTE_KEYS, 0, 0);
                } else {
                    adjust(1);
                    wake();
                    return;
                }
            } else if (screen == PICKS) {
                int id = picksRow(focus);
                if (id == PK_FROM) {
                    services.clear();
                    services.addAll(Recs.installedServices(c));
                    pushScreen(PICK_FROM, 0, 0);
                } else if (id == PK_OPEN_WITH) {
                    Recs.invalidateApps();
                    List<String[]> list = new ArrayList<>();
                    list.add(new String[] {"", Ui.tr("Streaming apps")});
                    for (Recs.GenericPlayer gp : Recs.genericPlayers(c)) {
                        list.add(new String[] {gp.pkg, gp.label});
                    }
                    Recs.GenericPlayer active = Recs.activePlayer(c);
                    openChoices(PICK_OPEN_WITH, list, active == null ? "" : active.pkg);
                } else if (id == PK_WATCH) {
                    if (watchLocked()) return;
                    openWatchApps();
                } else if (id == PK_KEY) {
                    openKeyScreen(false);
                } else if (id == PK_TRAKT) {
                    openTraktScreen();
                } else {
                    adjust(1);
                    wake();
                    return;
                }
            } else if (screen == SAVER) {
                if (focus == SV_PREVIEW) {
                    pause();
                    activity.showPreview();
                } else if (focus == SV_PHOTOS) {
                    openPhotosScreen();
                } else if (focus == SV_REMOVE) {
                    askRemovePhotos();
                    return;
                } else {
                    adjust(1);
                    wake();
                    return;
                }
            } else if (screen == WEATHER) {
                if (focus == WX_CITY) {
                    askCity();
                    return;
                }
                adjust(1);
                wake();
                return;
            } else if (screen == ACCESSIBILITY) {
                adjust(1);
                wake();
                return;
            } else {
                int id = mainRows()[focus];
                if (id == M_GENERAL) {
                    pushScreen(GENERAL, 0, 0);
                } else if (id == M_APPEARANCE) {
                    pushScreen(APPEARANCE, 0, 0);
                } else if (id == M_HOME_SCREEN) {
                    pushScreen(HOME_SETTINGS, 0, 0);
                } else if (id == M_REMOTES_DEVICES) {
                    refreshAirPlayName();
                    pushScreen(REMOTES_DEVICES, 0, 0);
                } else if (id == M_ACCESSIBILITY) {
                    pushScreen(ACCESSIBILITY, 0, 0);
                } else {
                    activity.startActivity(HomeApps.tvSettingsIntent(c).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                }
            }
            syncPopTargets(true);
            wake();
            click.open();
            spoken.focusMoved();
        }
    }
}
