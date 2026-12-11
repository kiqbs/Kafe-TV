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
    private SettingsView view;
    private DreamView preview;   // "Screensaver": the screensaver right here, without changing the system setting

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (openFireHome(getIntent())) return;
        Watchdog.install(this);

        Ui.init(this);
        SleepTimer.listen(this);   // :home may start here, from the launcher icon
        SleepTimer.check(this);
        view = new SettingsView(this);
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
    }

    @Override protected void onPause() {
        closePreview();     // before pausing the view: closing the preview resumes it (view.resume)
        if (view != null) view.pause();
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (view != null) {
            view.stopKeyPage();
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
                SYSTEM = 6, REMOTE_KEYS = 7, POWER = 8, PICKER = 9, SHELF_EDIT = 10, TMDB_KEY = 11, PICK_FROM = 12,
                WATCH_APPS = 13, MY_PHOTOS = 14, REMOTE_PAGE = 15, ACCESSIBILITY = 16;
        private static final float LIST_ROW_H = 68, LIST_ROW_GAP = 6;
        private static final int PICK_VISIBLE = 9;
        private static final float LIST_X = 1000, LIST_R = 1824, LIST_TOP = 186, ROW_GAP = 8, CHOICE_H = 104;
        private static final int AMBER_DARK = 0xFFF47D42, AMBER_LIGHT = 0xFFC8551E;
        private static final int LIGHT_BG = 0xFFEBEBF0, DARK_BG = 0xFF141933, DARK_SURFACE = 0xFF23284D;
        private static final int ACCENT_CYAN = 0xFF48BFE3, ACCENT_CYAN_LIGHT = 0xFF0E7FA8, ACCENT_VIOLET = 0xFF6B7BB8;

        private final SettingsActivity activity;
        private final String appVersion;
        private boolean night = true;
        private int a11yMask = -1;
        private Paint bgPaint, focusBorder, focusGlow;
        private TextPaint subHintText;
        private StaticLayout hintLayout;
        private String hintShown;
        private final Handler handler = new Handler(Looper.getMainLooper());
        private final Spring[] pop = new Spring[12];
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
        private int keyReturnScreen = PICKS, keyReturnFocus = PK_KEY;
        private boolean keyForTopContent;
        private final QrPairingScreen keyQrScreen = new QrPairingScreen();

        private PhotoPage photoPage;
        private final QrPairingScreen photoQrScreen = new QrPairingScreen();
        private RemotePage remotePage;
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

        private final Bitmap appIcon;
        private final RectF iconRect = new RectF();
        private final Paint iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);

        SettingsView(SettingsActivity a) {
            super(a);
            activity = a;
            click = new Click(a);
            appVersion = versionName(a);
            appIcon = BitmapFactory.decodeResource(a.getResources(), R.drawable.icon);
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
                    if (id == M_HOME) {
                        String busyText = busyText();
                        String value = busy() ? (busyText.isEmpty() ? Ui.tr("Starting…") : busyText)
                                : freeActive() ? "Kafe TV" : Ui.tr("Original");
                        return Ui.trf("Home Screen, {mode}", "mode", value);
                    }
                    String[] names = {Ui.tr("Home Settings"), Ui.tr("Picks"), Ui.tr("Screensaver"),
                            Ui.tr("System"), Ui.tr("TV Settings"), Ui.tr("Configure on phone"), Ui.tr("Accessibility")};
                    return id - 1 < names.length ? names[id - 1] : "";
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
                case HOME_SETTINGS:
                case PICKS:
                case WEATHER:
                case SYSTEM:
                case ACCESSIBILITY:
                case REMOTE_KEYS:
                case POWER: {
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
            boolean need = busy();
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
            if (!Config.LITE) startRemotePage(false);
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
            Choreographer.getInstance().removeFrameCallback(this);
            if (keyPage != null) {
                stopKeyPage();
                setKeyStatus(Ui.tr("This code has expired."), false);
                keyRowsChanged();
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
            keyHeading.setColor(tone(0xFF1D1D1F, 0xFFFFFFFF));
            keyUrl.setColor(tone(0xF21D1D1F, 0xF2FFFFFF));
            qrSlot.setColor(tone(0x14141933, 0xCC23284D));
            subHeading.setColor(tone(0xFF1D1D1F, 0xFFFFFFFF));
            subHint.setColor(tone(hc ? 0xD91D1D1F : 0x991D1D1F, hc ? 0xE6FFFFFF : 0xCCB8C1E0));
            if (subHintText != null) subHintText.setColor(subHint.getColor());
            keyQrScreen.rebuildLayouts(notice, warnText, k);
            photoQrScreen.rebuildLayouts(notice, warnText, k);
            remoteQrScreen.rebuildLayouts(notice, warnText, k);
            errorShown = null;
            hintShown = null;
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
            hintShown = null;
        }

        @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
            w = width;
            h = height;
            k = (w / 1920f) * Ui.SCALE;
            Symbols.warm(getContext(), "sparkles", 150 * k);
            Symbols.warm(getContext(), "chevron_right", 22 * k);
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
                case HOME_SETTINGS: return homeSettingLabels().length;
                case PICKS: return picksLabels().length;
                case SAVER: return saverLabels().length;
                case WEATHER: return weatherLabels().length;
                case SYSTEM: return systemLabels().length;
                case ACCESSIBILITY: return 4;
                case PICKER: return Math.min(PICK_VISIBLE, pickLabels.size());
                case SHELF_EDIT: return Math.min(PICK_VISIBLE, shelfRows.size());
                case POWER: return powerRows().length;
                case TMDB_KEY: return keyQrScreen.rowIds.length;
                case MY_PHOTOS: return photoQrScreen.rowIds.length;
                case REMOTE_PAGE: return remoteQrScreen.rowIds.length;
                case PICK_FROM: return Math.min(PICK_VISIBLE, services.size());
                case WATCH_APPS: return Math.min(PICK_VISIBLE, listSize());
                default: return Prefs.KEYS.length;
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

            float cx = 500 * k;
            boolean mainQr = screen == MAIN && remotePage != null && remoteQrScreen.qrBitmap() != null;
            float iconY = (mainQr ? 230 : 390) * k, titleY = (mainQr ? 462 : 660) * k;
            if (appIcon != null) {
                float r = (mainQr ? 160 : 180) * k;
                iconRect.set(cx - r, iconY - r, cx + r, iconY + r);
                c.drawBitmap(appIcon, null, iconRect, iconPaint);
            } else {
                Symbols.draw(getContext(), c, "sparkles", cx, iconY, (mainQr ? 132 : 150) * k, tone(0xEB1D1D1F, 0xEBFFFFFF));
            }
            c.drawText("Kafe TV", cx, titleY, title);
            c.drawText(Ui.tr("Your TV's home screen and screensaver"), cx, titleY + 48 * k, subtitle);
            c.drawText(Config.LITE ? appVersion + " · Lite" : appVersion, cx, titleY + 92 * k, version);
            if (mainQr) {
                remoteQrScreen.drawQrAt(c, cx, 592 * k, 224 * k, qrPaint, tmp);
                float captionY = 856 * k;
                Paint.Align prev = notice.getTextAlign();
                notice.setTextAlign(Paint.Align.CENTER);
                c.drawText(Ui.tr("Configure on phone"), cx, captionY, notice);
                notice.setTextAlign(prev);
                c.drawText(remotePage.url, cx, captionY + 34 * k, version);
            }

            if (screen == MAIN) drawMain(c, seconds);
            else if (screen == HOME_CHOICE) drawChoice(c);
            else if (screen == PICKER) drawPicker(c);
            else if (screen == SHELF_EDIT) drawShelfEditor(c);
            else if (screen == TMDB_KEY) {
                keyQrScreen.draw(c, k, keyHeading, rowLabel, keyUrl, notice, qrPaint, qrSlot, rowRect, tmp,
                        SettingsView::keyLabel, this::drawRowBackground, this::rowInk);
            } else if (screen == MY_PHOTOS) {
                photoQrScreen.draw(c, k, keyHeading, rowLabel, keyUrl, notice, qrPaint, qrSlot, rowRect, tmp,
                        SettingsView::photoLabel, this::drawRowBackground, this::rowInk);
            } else if (screen == REMOTE_PAGE) {
                remoteQrScreen.draw(c, k, keyHeading, rowLabel, keyUrl, notice, qrPaint, qrSlot, rowRect, tmp,
                        SettingsView::remoteLabel, this::drawRowBackground, this::rowInk);
            } else if (screen == PICK_FROM) drawServices(c);
            else if (screen == WATCH_APPS) drawWatchApps(c);
            else drawList(c);
            c.restore();
        }

        private void drawMain(Canvas c, float seconds) {
            boolean working = busy();
            String busyText = busyText();
            String mode = freeActive() ? "Kafe TV" : Ui.tr("Original");
            String[] allLabels = {Ui.tr("Home Screen"), Ui.tr("Home Settings"), Ui.tr("Picks"),
                    Ui.tr("Screensaver"), Ui.tr("System"), Ui.tr("TV Settings"), Ui.tr("Configure on phone"),
                    Ui.tr("Accessibility")};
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
                c.drawText(allLabels[id], rowRect.left + 30 * k, base, rowLabel);
                float right = rowRect.right - 30 * k;
                if (off) {
                    rowValue.setColor(rowInk(0x59, 0x59, f));
                    c.drawText(Ui.tr("Unavailable"), right, base, rowValue);
                } else if (id == M_HOME && working) {
                    String text = busyText.isEmpty() ? Ui.tr("Starting…") : busyText;
                    rowValue.setColor(rowInk(0xB3, 0xB3, f));
                    rowValueFit.setColor(rowValue.getColor());
                    String shown = TextUtils.ellipsize(text, rowValueFit, 470 * k, TextUtils.TruncateAt.END).toString();
                    c.drawText(shown, right, base, rowValue);
                    float sx = right - rowValue.measureText(shown) - 26 * k;
                    spinner.setColor(activeInk());
                    Ui.spinner(c, sx, rowRect.centerY(), 12 * k, seconds * 1.3f, spinner);
                } else {
                    float cw = Symbols.width(getContext(), "chevron_right", 22 * k);
                    Symbols.draw(getContext(), c, "chevron_right", right - cw / 2, rowRect.centerY(), 22 * k, rowInk(0x66, 0x99, f));
                    if (id == M_HOME) {
                        rowValue.setColor(rowInk(0x8C, 0x8C, f));
                        c.drawText(mode, right - cw - 16 * k, base, rowValue);
                    }
                }
            }

            float y = (LIST_TOP + 20 + rows.length * pitch + 36) * k;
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
            if (!hasKey) line = Ui.tr("No TMDB key: add yours in Picks > TMDB key.");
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
            c.drawText(Ui.tr("Home Screen"), LIST_X * k + 30 * k, (LIST_TOP - 24) * k, subHeading);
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
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    if (down && screen == SHELF_EDIT) {
                        moveShelfApp(e.getKeyCode() == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
                    } else if (down && (screen == HOME_SETTINGS || screen == PICKS || screen == SAVER || screen == WEATHER
                            || screen == SYSTEM || screen == ACCESSIBILITY || screen == REMOTE_KEYS || screen == POWER || screen == PICK_FROM)) {
                        adjust(e.getKeyCode() == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
                    }
                    whyRows = null;
                    wake();
                    return true;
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
                    if (screen == MAIN) return false;
                    if (down) {
                        if (e.getRepeatCount() == 0) backDown = true;
                    } else {
                        if (backDown && !e.isCanceled()) {
                            if (screen == HOME_SETTINGS) commitWatch();
                            if (screen == PICKER && pickFor == PICK_OPEN_WITH) {
                                focus = picksFocus(PK_OPEN_WITH);
                                pickScroll = 0;
                                screen = PICKS;
                            } else if (screen == PICKER && pickFor <= PICK_SLEEP) {
                                focus = powerFocus(pickFor == PICK_SLEEP ? P_SLEEP : P_WHERE);
                                pickScroll = 0;
                                screen = POWER;
                            } else if (screen == PICKER && pickFor == PICK_CITY) {
                                focus = WX_CITY;
                                pickScroll = 0;
                                screen = WEATHER;
                            } else if (screen == PICKER && pickFor == PICK_LANGUAGE) {
                                focus = systemFocus(SYS_LANG);
                                pickScroll = 0;
                                screen = SYSTEM;
                            } else if (screen == PICKER) {
                                focus = pickFor - 1;
                                screen = REMOTE_KEYS;
                            } else if (screen == SHELF_EDIT) {
                                shelfLoading = false;
                                focus = homeSettingFocus(editingTop ? HS_TOP_BTNS : HS_SHELF);
                                pickScroll = 0;
                                screen = HOME_SETTINGS;
                            } else if (screen == TMDB_KEY) {
                                closeKeyScreen();
                            } else if (screen == MY_PHOTOS) {
                                closePhotosScreen();
                            } else if (screen == REMOTE_PAGE) {
                                focus = mainFocus(M_PHONE);
                                pickScroll = 0;
                                screen = MAIN;
                            } else if (screen == PICK_FROM) {
                                countServicesOff();
                                pickScroll = 0;
                                focus = picksFocus(PK_FROM);
                                screen = PICKS;
                            } else if (screen == WATCH_APPS) {
                                focus = picksFocus(PK_WATCH);
                                pickScroll = 0;
                                screen = PICKS;
                            } else if (screen == REMOTE_KEYS) {
                                appsLoading = false;
                                focus = systemFocus(SYS_REMOTE);
                                pickScroll = 0;
                                screen = SYSTEM;
                            } else if (screen == POWER) {
                                focus = systemFocus(SYS_POWER);
                                pickScroll = 0;
                                screen = SYSTEM;
                            } else if (screen == WEATHER) {
                                focus = homeSettingFocus(HS_WEATHER);
                                pickScroll = 0;
                                screen = HOME_SETTINGS;
                            } else {
                                focus = mainFocus(screen == HOME_SETTINGS ? M_HOME_SETTINGS
                                        : screen == PICKS ? M_PICKS : screen == SAVER ? M_SAVER
                                        : screen == SYSTEM ? M_SYSTEM
                                        : screen == ACCESSIBILITY ? M_ACCESSIBILITY : M_HOME);
                                pickScroll = 0;
                                screen = MAIN;
                            }
                            syncPopTargets(true);
                            click.move();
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
        private static final int M_HOME = 0, M_HOME_SETTINGS = 1, M_PICKS = 2, M_SAVER = 3, M_SYSTEM = 4, M_TV_SETTINGS = 5, M_PHONE = 6, M_ACCESSIBILITY = 7;
        private static final int HS_TOP = 0, HS_SHELF = 1, HS_TOP_BTNS = 2, HS_WEATHER = 3, HS_CALENDAR = 4, HS_PLAYING = 5;
        private static final int PK_FROM = 0, PK_WATCH = 1, PK_KEY = 2, PK_OPEN_WITH = 3;
        private static final int SV_PREVIEW = 0, SV_WATCH = 1, SV_PHOTOS = 2, SV_REMOVE = 3;
        private static final int WX_WIDGET = 0, WX_CITY = 1, WX_TEMP = 2, WX_FORECAST = 3;
        private static final int SYS_LANG = 0, SYS_THEME = 1, SYS_SOUNDS = 2, SYS_REMOTE = 3, SYS_POWER = 4, SYS_AIRPLAY = 5;
        private static final int ACC_LARGE_TEXT = 0, ACC_REDUCE_TRANSPARENCY = 1, ACC_HIGH_CONTRAST = 2, ACC_REDUCE_MOTION = 3;

        private static int indexOf(int[] rows, int id) {
            for (int i = 0; i < rows.length; i++) if (rows[i] == id) return i;
            return 0;
        }

        private static int[] mainRows() {
            return Config.LITE ? new int[] {M_HOME, M_HOME_SETTINGS, M_SYSTEM, M_ACCESSIBILITY, M_TV_SETTINGS}
                    : new int[] {M_HOME, M_HOME_SETTINGS, M_PICKS, M_SAVER, M_SYSTEM, M_ACCESSIBILITY, M_PHONE, M_TV_SETTINGS};
        }

        private static String[] accessibilityLabels() {
            return new String[] {Ui.tr("Large text"), Ui.tr("Reduce transparency"),
                    Ui.tr("High-contrast focus"), Ui.tr("Reduce motion")};
        }

        private static String[] accessibilityValues() {
            return new String[] {onOff(Prefs.largeText()), onOff(Prefs.reduceTransparency()),
                    onOff(Prefs.highContrastFocus()), onOff(Prefs.reduceMotion())};
        }

        private static int mainFocus(int id) { return indexOf(mainRows(), id); }

        private static int[] homeSettingRows() {
            return Config.LITE ? new int[] {HS_SHELF, HS_TOP_BTNS}
                    : new int[] {HS_TOP, HS_SHELF, HS_TOP_BTNS, HS_WEATHER, HS_CALENDAR, HS_PLAYING};
        }

        private static int homeSettingFocus(int id) { return indexOf(homeSettingRows(), id); }

        private static int[] systemRows() {
            return Config.LITE ? new int[] {SYS_LANG, SYS_THEME, SYS_SOUNDS, SYS_REMOTE}
                    : new int[] {SYS_LANG, SYS_THEME, SYS_SOUNDS, SYS_REMOTE, SYS_POWER, SYS_AIRPLAY};
        }

        private static int systemFocus(int id) { return indexOf(systemRows(), id); }

        private String[] homeSettingLabels() {
            int[] rows = homeSettingRows();
            String[] out = new String[rows.length];
            for (int i = 0; i < rows.length; i++) {
                switch (rows[i]) {
                    case HS_TOP: out[i] = Ui.tr("Top of the screen"); break;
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
                    case HS_SHELF: case HS_TOP_BTNS: case HS_WEATHER: out[i] = "›"; break;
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

        private int[] picksRows() {
            return !Recs.genericPlayers(getContext()).isEmpty()
                    ? new int[] {PK_FROM, PK_OPEN_WITH, PK_WATCH, PK_KEY}
                    : new int[] {PK_FROM, PK_WATCH, PK_KEY};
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

        private String[] systemLabels() {
            int[] rows = systemRows();
            String[] out = new String[rows.length];
            for (int i = 0; i < rows.length; i++) {
                switch (rows[i]) {
                    case SYS_LANG: out[i] = Ui.tr("Language"); break;
                    case SYS_THEME: out[i] = Ui.tr("Theme"); break;
                    case SYS_SOUNDS: out[i] = Ui.tr("Navigation sounds"); break;
                    case SYS_REMOTE: out[i] = Ui.tr("Remote Buttons"); break;
                    case SYS_POWER: out[i] = Ui.tr("Sleep Timer"); break;
                    case SYS_AIRPLAY: out[i] = "AirPlay"; break;
                }
            }
            return out;
        }

        private String[] systemValues() {
            String lang = Prefs.language();
            String theme = Prefs.theme();
            if (!Config.LITE && airplayName.isEmpty()) refreshAirPlayName();
            int[] rows = systemRows();
            String[] out = new String[rows.length];
            for (int i = 0; i < rows.length; i++) {
                switch (rows[i]) {
                    case SYS_LANG: out[i] = lang.equals("auto") ? Ui.tr("Automatic") : Ui.languageName(lang); break;
                    case SYS_THEME: out[i] = theme.equals("light") ? Ui.tr("Light") : theme.equals("dark") ? Ui.tr("Dark") : Ui.tr("Automatic"); break;
                    case SYS_SOUNDS: out[i] = onOff(Prefs.sounds()); break;
                    case SYS_REMOTE: out[i] = "›"; break;
                    case SYS_POWER: out[i] = sleepLeft == 0 ? Ui.tr("Off") : Ui.trf("{time} left", "time", SleepTimer.duration(sleepLeft)); break;
                    case SYS_AIRPLAY: out[i] = Prefs.airplayEnabled() ? Ui.tr("On") + " \u00b7 " + airplayName : Ui.tr("Off"); break;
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
                case SYSTEM: {
                    int[] rows = systemRows();
                    if (i < 0 || i >= rows.length) return null;
                    int id = rows[i];
                    return id == SYS_REMOTE ? Capabilities.NEED_REMOTE_BUTTONS : id == SYS_POWER ? Capabilities.NEED_ADB : null;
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
                    click.open();
                    return;
                case P_WHERE:
                    for (int i = 0; i < SleepOverlay.PLACES; i++) list.add(new String[] {String.valueOf(i), SleepOverlay.placeName(i)});
                    openChoices(PICK_PLACE, list, String.valueOf(Prefs.sleepPlace()));
                    click.open();
                    return;
                default:
                    adjust(1);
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
            int row = pickFor == PICK_SLEEP ? P_SLEEP : P_WHERE;
            if (pickFor == PICK_SLEEP) {
                SleepTimer.set(c, Integer.parseInt(choice[0]));
                sleepLeft = SleepTimer.minutesLeft(c);
            } else {
                Prefs.setSleepPlace(Integer.parseInt(choice[0]));
                SleepOverlay.update(c);
            }
            pickScroll = 0;
            screen = POWER;
            focus = powerFocus(row);
        }

        private String[] listLabels() {
            switch (screen) {
                case REMOTE_KEYS: return keyLabels();
                case POWER: return powerLabels();
                case PICKS: return picksLabels();
                case SAVER: return saverLabels();
                case WEATHER: return weatherLabels();
                case SYSTEM: return systemLabels();
                case ACCESSIBILITY: return accessibilityLabels();
                default: return homeSettingLabels();
            }
        }

        private String[] listValues() {
            switch (screen) {
                case REMOTE_KEYS:
                    if (cachedKeyValues == null) refreshKeyValues();
                    return cachedKeyValues.clone();
                case POWER: return powerValues();
                case PICKS: return picksValues();
                case SAVER: return saverValues();
                case WEATHER: return weatherValues();
                case SYSTEM: return systemValues();
                case ACCESSIBILITY: return accessibilityValues();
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
                            openKeyScreen(HOME_SETTINGS, HS_TOP, true);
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
            if (screen == SYSTEM) {
                switch (systemRows()[focus]) {
                    case SYS_THEME: {
                        int at = java.util.Arrays.asList(THEMES).indexOf(Prefs.theme());
                        Prefs.setTheme(THEMES[(at + dir + THEMES.length) % THEMES.length]);
                        night = HomeData.get(getContext()).isNight(System.currentTimeMillis());
                        applyTheme();
                        SleepOverlay.update(getContext());
                        break;
                    }
                    case SYS_SOUNDS:
                        Prefs.setSounds(!Prefs.sounds());
                        break;
                    case SYS_AIRPLAY:
                        Prefs.setAirplayEnabled(!Prefs.airplayEnabled());
                        refreshAirPlayName();
                        AirPlayServer.startIfEnabled(getContext());
                        break;
                    default:
                        return false;
                }
                HomeData.get(getContext()).settingsChanged();
                return true;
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
            if (keyPage != null || photoPage != null || (screen == REMOTE_PAGE && remotePage != null)) {
                activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            } else {
                activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            }
        }

        private static final int K_NEW = 0, K_TYPE = 1, K_REMOVE = 2;

        private static String keyLabel(int id) {
            return id == K_NEW ? Ui.tr("New code") : id == K_TYPE ? Ui.tr("Type it with the remote") : Ui.tr("Remove the key");
        }

        private void openKeyScreen(int returnScreen, int returnFocus, boolean forTopContent) {
            keyReturnScreen = returnScreen;
            keyReturnFocus = returnFocus;
            keyForTopContent = forTopContent;
            screen = TMDB_KEY;
            pickScroll = 0;
            focus = 0;
            String steps = Ui.tr("Free, and it takes two minutes:") + "\n1. " + Ui.tr("Create an account at themoviedb.org.")
                    + "\n2. " + Ui.tr("Open Settings → API and request a developer key.")
                    + "\n3. " + Ui.tr("Scan this code with your phone and paste the API Read Access Token (or the API Key) there.");
            String purpose = Ui.tr("The key brings the picks: what's trending on your streaming apps, with their photos on the screensaver.");
            keyQrScreen.configure(Ui.tr("TMDB key"), purpose, steps, notice, k);
            startKeyPage();
        }

        private void closeKeyScreen() {
            stopKeyPage();
            screen = keyReturnScreen;
            pickScroll = 0;
            focus = keyReturnFocus;
            keyForTopContent = false;
            if (screen == HOME_SETTINGS && Prefs.topContent().equals(Prefs.TOP_PICKS)) ensureWatchPermission();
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

        // MARK: - My Photos

        private static final int PH_NEW = 0, PH_REMOVE = 1;

        private static String photoLabel(int id) {
            return id == PH_NEW ? Ui.tr("New code") : Ui.tr("Remove all photos");
        }

        private void openPhotosScreen() {
            screen = MY_PHOTOS;
            pickScroll = 0;
            focus = 0;
            refreshPhotoCount();
            String steps = "1. " + Ui.tr("Connect your phone to the same Wi-Fi network as the TV.")
                    + "\n2. " + Ui.tr("Scan this code with your phone to add or remove photos.");
            String purpose = Ui.tr("Show your own photos on the screensaver, and as the home screen's background in Clock mode.");
            photoQrScreen.configure(Ui.tr("My Photos"), purpose, steps, notice, k);
            startPhotoPage();
        }

        private void closePhotosScreen() {
            stopPhotoPage();
            refreshPhotoCount();
            screen = SAVER;
            pickScroll = 0;
            focus = SV_PHOTOS;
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

        private void openRemoteScreen() {
            screen = REMOTE_PAGE;
            pickScroll = 0;
            focus = 0;
            String steps = "1. " + Ui.tr("Connect your phone to the same Wi-Fi network as the TV.")
                    + "\n2. " + Ui.tr("Scan this code with your phone to configure Kafe TV.");
            String purpose = Ui.tr("Change the shelf, city, theme and photos from your phone, without the remote.");
            remoteQrScreen.configure(Ui.tr("Configure on phone"), purpose, steps, notice, k);
            if (remotePage == null) {
                startRemotePage(true);
            } else {
                remoteQrScreen.setPage(remotePage.url);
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
                    remoteQrScreen.setPage(remotePage.url);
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
            return screen == PICKER || screen == SHELF_EDIT || screen == PICK_FROM || screen == WATCH_APPS;
        }

        private int listSize() {
            if (screen == WATCH_APPS) return watchApps == null ? 0 : watchApps.size() + (watchHiddenCount > 0 ? 1 : 0);
            return screen == SHELF_EDIT ? shelfRows.size() : screen == PICK_FROM ? services.size() : pickLabels.size();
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
            pickScroll = 0;
            focus = 0;
            screen = WATCH_APPS;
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
                if (!hiddenRow) c.drawText(onOff(on), rowRect.right - 30 * k, base, rowValue);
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
            pickScroll = 0;
            focus = 0;
            screen = SHELF_EDIT;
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
            pickScroll = Math.max(0, Math.min(at - 3, pickLabels.size() - visible));
            focus = at - pickScroll;
            screen = PICKER;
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
                c.drawText(service[1], rowRect.left + 30 * k, base, rowLabel);
                c.drawText(onOff(!Prefs.serviceOff(service[0])), rowRect.right - 30 * k, base, rowValue);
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
                case PICKS: return Ui.tr("Picks");
                case SAVER: return Ui.tr("Screensaver");
                case WEATHER: return Ui.tr("Weather");
                case SYSTEM: return Ui.tr("System");
                case ACCESSIBILITY: return Ui.tr("Accessibility");
                default: return Ui.tr("Home Settings");
            }
        }

        private boolean rowOpensScreen(int row) {
            switch (screen) {
                case HOME_SETTINGS: return row == HS_SHELF || row == HS_TOP_BTNS || row == HS_WEATHER;
                case PICKS: {
                    int pr = picksRow(row);
                    return pr == PK_FROM || pr == PK_OPEN_WITH || pr == PK_WATCH || pr == PK_KEY;
                }
                case SAVER: return row == SV_PHOTOS;
                case WEATHER: return row == WX_CITY;
                case SYSTEM: return row == SYS_LANG || row == SYS_REMOTE || row == SYS_POWER;
                default: return false;
            }
        }

        private boolean rowDimmed(int row) {
            return (screen == PICKS && picksRow(row) == PK_WATCH && watchLocked())
                    || (screen == WEATHER && row == WX_FORECAST && !Prefs.weather());
        }

        private void drawList(Canvas c) {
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
                if (!keys && !locked && rowOpensScreen(idx)) {
                    float cw = Symbols.width(getContext(), "chevron_right", 22 * k);
                    Symbols.draw(getContext(), c, "chevron_right", right - cw / 2, rowRect.centerY(), 22 * k,
                            dimmed ? rowInk(0x33, 0x33, f) : rowInk(0x66, 0x99, f));
                    right -= cw + 16 * k;
                    if (values[idx].equals("›")) values[idx] = "";
                }
                float availW = Math.max(0, right - rowRect.left - 30 * k);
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
            float hy = (LIST_TOP + 20 + rows * pitch + 36) * k;
            String hint = screen == SAVER && focus == SV_PHOTOS ? (cachedPhotoCount == 0
                    ? Ui.tr("OK: add photos from your phone.")
                    : Ui.tr("OK: add or remove photos; the arrows turn them on or off."))
                    : screen == POWER && powerRow() != P_SHOW && unavailable(focus) == null ? Ui.tr("OK opens the list. ← → change the value.")
                    : screen == PICKS && picksRow(focus) == PK_KEY ? Ui.tr("OK: send it from your phone, or type it.")
                    : screen == ACCESSIBILITY ? Ui.tr("Adjust text size, contrast, transparency, and animations.")
                    : Ui.tr("OK or the arrows change the value.");
            int hintW = Math.max(1, Math.round((LIST_R - LIST_X - 60) * k));
            if (hintLayout == null || !hint.equals(hintShown) || hintLayout.getWidth() != hintW) {
                hintShown = hint;
                hintLayout = StaticLayout.Builder.obtain(hint, 0, hint.length(), subHintText, hintW)
                        .setMaxLines(2).setEllipsize(TextUtils.TruncateAt.END).build();
            }
            c.save();
            c.translate(LIST_X * k + 30 * k, hy - hintLayout.getLineBaseline(0));
            hintLayout.draw(c);
            c.restore();
            float afterHint = hy + (hintLayout.getLineCount() > 1 ? hintLayout.getHeight() - hintLayout.getLineBaseline(0) : 0);
            if (screen == PICKS) {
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
                screen = MAIN;
                focus = 0;
            } else if (screen == PICKER && pickFor == PICK_CITY) {
                String[] city = cities.get(pickScroll + focus);
                Prefs.setCity(city[1], city[2], city[3], city.length > 4 ? city[4] : "");
                HomeData.get(c).settingsChanged();
                focus = WX_CITY;
                pickScroll = 0;
                screen = WEATHER;
            } else if (screen == PICKER && pickFor == PICK_OPEN_WITH) {
                String[] choice = choices.get(pickScroll + focus);
                Prefs.setOpenWith(choice[0]);
                Recs.get(c).refreshIfStale();
                focus = picksFocus(PK_OPEN_WITH);
                pickScroll = 0;
                screen = PICKS;
            } else if (screen == PICKER && pickFor <= PICK_SLEEP) {
                pickPower();
            } else if (screen == PICKER && pickFor == PICK_LANGUAGE) {
                Prefs.setLanguage(languageChoices()[pickScroll + focus]);
                cachedKeyValues = null;
                SleepOverlay.update(c);
                focus = SYS_LANG;
                pickScroll = 0;
                screen = SYSTEM;
            } else if (screen == PICKER) {
                int at = pickScroll + focus;
                Prefs.setKeyApp(Prefs.KEYS[pickFor - 1], appPkgs.get(at));
                refreshKeyValues();
                HomeMode.ensureRemoteService(c, 3_000);
                focus = pickFor - 1;
                screen = REMOTE_KEYS;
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
            } else if (screen == POWER) {
                activatePower();
            } else if (screen == HOME_SETTINGS) {
                int id = homeSettingRows()[focus];
                if (id == HS_SHELF || id == HS_TOP_BTNS) {
                    commitWatch();
                    openShelfEditor(id == HS_TOP_BTNS);
                } else if (id == HS_WEATHER) {
                    commitWatch();
                    screen = WEATHER;
                    focus = 0;
                    pickScroll = 0;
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
                    screen = PICK_FROM;
                    pickScroll = 0;
                    focus = 0;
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
                    openKeyScreen(PICKS, picksFocus(PK_KEY), false);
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
            } else if (screen == SYSTEM) {
                int id = systemRows()[focus];
                if (id == SYS_LANG) {
                    openPicker(PICK_LANGUAGE);
                } else if (id == SYS_REMOTE) {
                    HomeMode.ensureRemoteService(c, 0);
                    loadAppsAsync();
                    screen = REMOTE_KEYS;
                    focus = 0;
                } else if (id == SYS_POWER) {
                    pickScroll = 0;
                    screen = POWER;
                    focus = 0;
                } else {
                    adjust(1);
                    wake();
                    return;
                }
            } else if (screen == ACCESSIBILITY) {
                adjust(1);
                wake();
                return;
            } else {
                int id = mainRows()[focus];
                if (id == M_HOME) {
                    if (busy()) return;
                    screen = HOME_CHOICE;
                    focus = freeActive() ? 0 : 1;
                } else if (id == M_HOME_SETTINGS) {
                    screen = HOME_SETTINGS;
                    focus = 0;
                    pickScroll = 0;
                } else if (id == M_PICKS) {
                    Recs.invalidateApps();
                    countServicesOff();
                    watchApps = null;
                    scanWatchApps();
                    screen = PICKS;
                    focus = 0;
                    pickScroll = 0;
                } else if (id == M_SAVER) {
                    refreshPhotoCount();
                    screen = SAVER;
                    focus = 0;
                    pickScroll = 0;
                } else if (id == M_SYSTEM) {
                    refreshAirPlayName();
                    screen = SYSTEM;
                    focus = 0;
                    pickScroll = 0;
                } else if (id == M_ACCESSIBILITY) {
                    screen = ACCESSIBILITY;
                    focus = 0;
                    pickScroll = 0;
                } else if (id == M_PHONE) {
                    openRemoteScreen();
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
