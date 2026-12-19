package io.kafetv;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.View;

import java.util.List;
import java.util.concurrent.ExecutorService;

/**
 * Held-OK context menu for Continue Watching cards, shelf apps, and All Apps items. Drawn on its own layer only while visible.
 */
final class ContextMenuPanel {
    private static final float W = 720, PAD = 44, INSET = 16, ROW = 76, STEP = 80, R = 36;
    static final int ACTION_CANCEL = 0, ACTION_WATCH_HIDE = 1, ACTION_WATCH_OPEN = 2,
            ACTION_APP_OPEN = 3, ACTION_APP_SHELF = 4, ACTION_APP_INFO = 5, ACTION_APP_UNINSTALL = 6,
            ACTION_SHELF_MOVE = 7, ACTION_APP_CATEGORY = 8;
    private static final int MAX_OPTIONS = 6;

    private final HomeView host;
    private final View layer;
    final Spring openAnim = new Spring(0.26f, 0.86f, 0);
    final Spring pickAnim = new Spring(0.22f, 0.9f, 0);

    boolean open;
    int index;
    WatchNext.Item watchItem;
    HomeApps.Item appItem;

    private final String[] options = new String[MAX_OPTIONS];
    private final String[] fittedOptions = new String[MAX_OPTIONS];
    private final int[] actions = new int[MAX_OPTIONS];
    private final boolean[] destructive = new boolean[MAX_OPTIONS];
    private int count;
    private String title = "", sub = "";
    private final RectF panel = new RectF(), tmp = new RectF();
    private float optionsTop;
    private int w, h;
    private float k = 1;

    private TextPaint titlePaint, subPaint, optionFit;
    private Paint optionPaint;
    private boolean okDown, backDown;

    ContextMenuPanel(HomeView host, View layer) {
        this.host = host;
        this.layer = layer;
    }

    void makePaints(int w, int h, float k) {
        this.w = w;
        this.h = h;
        this.k = k;
        float ts = Ui.textScale();
        titlePaint = new TextPaint(Ui.text(Ui.semibold, 34 * k * ts, HomeView.L_INK));
        subPaint = new TextPaint(Ui.text(Ui.medium, 25 * k * ts, HomeView.L_DIM));
        optionPaint = Ui.text(Ui.medium, 30 * k * ts, HomeView.L_INK);
        optionFit = new TextPaint(optionPaint);
        if (open) layout();
    }

    boolean step(float dt, boolean nightMoving) {
        boolean moving = openAnim.step(dt) | pickAnim.step(dt);
        if (moving || (nightMoving && open)) layer.invalidate();
        else if (!open && layer.getVisibility() == View.VISIBLE) layer.setVisibility(View.INVISIBLE);
        return moving;
    }

    private void addOption(String label, int action, boolean isDestructive) {
        if (count >= MAX_OPTIONS) return;
        options[count] = label;
        actions[count] = action;
        destructive[count] = isDestructive;
        count++;
    }

    private void openPanel() {
        layout();
        open = true;
        index = 0;
        okDown = backDown = false;
        pickAnim.snap(0);
        openAnim.target = 1;
        layer.setVisibility(View.VISIBLE);
        layer.invalidate();
        host.wake();
        host.click.open();
        host.spoken.focusMoved();
    }

    void showWatching(Recs.Pick p) {
        if (open || p == null || p.watch == null || titlePaint == null) return;
        watchItem = p.watch;
        appItem = null;
        float width = (W - 2 * PAD) * k;
        String baseTitle = p.title != null && !p.title.isEmpty() ? p.title : watchItem.title;
        String fullTitle = baseTitle + (watchItem.episode != null ? " · " + watchItem.episode : "");
        title = TextUtils.ellipsize(fullTitle, titlePaint, width, TextUtils.TruncateAt.END).toString();
        sub = watchItem.app == null ? "" : TextUtils.ellipsize(watchItem.app, subPaint, width,
                TextUtils.TruncateAt.END).toString();
        count = 0;
        addOption(Ui.tr("Hide from Continue Watching"), ACTION_WATCH_HIDE, true);
        addOption(Ui.tr("Open the app"), ACTION_WATCH_OPEN, false);
        addOption(Ui.tr("Cancel"), ACTION_CANCEL, false);
        openPanel();
    }

    void showApp(final HomeApps.Item app, ExecutorService loader, final Handler handler) {
        if (open || app == null || titlePaint == null) return;
        final Context c = host.getContext().getApplicationContext();
        loader.execute(() -> {
            try {
                final boolean onShelf = HomeApps.isOnShelf(c, app.pkg);
                final boolean hasInfo = HomeApps.appInfoIntent(app.pkg).resolveActivity(c.getPackageManager()) != null;
                final boolean canUninstall = HomeApps.canUninstall(c, app.pkg);
                handler.post(() -> {
                    if (!host.isSheetOpen() || open || titlePaint == null) return;
                    watchItem = null;
                    appItem = app;
                    float width = (W - 2 * PAD) * k;
                    title = TextUtils.ellipsize(app.label, titlePaint, width, TextUtils.TruncateAt.END).toString();
                    sub = "";
                    count = 0;
                    addOption(Ui.tr("Open the app"), ACTION_APP_OPEN, false);
                    addOption(onShelf ? Ui.tr("Remove from shelf") : Ui.tr("Add to shelf"), ACTION_APP_SHELF, false);
                    if (app.pkg != null) {
                        addOption(Ui.tr("Category") + ": " + HomeApps.categoryLabel(HomeApps.categoryFor(c, app.pkg)),
                                ACTION_APP_CATEGORY, false);
                    }
                    if (hasInfo) addOption(Ui.tr("App info"), ACTION_APP_INFO, false);
                    if (canUninstall) addOption(Ui.tr("Uninstall"), ACTION_APP_UNINSTALL, true);
                    addOption(Ui.tr("Cancel"), ACTION_CANCEL, false);
                    openPanel();
                });
            } catch (Throwable t) {
                AppLog.w("app menu: " + t.getMessage());
            }
        });
    }

    void showShelfApp(final HomeApps.Item app, final boolean canMove, ExecutorService loader, final Handler handler) {
        if (open || app == null || app.pkg == null || titlePaint == null) return;
        final Context c = host.getContext().getApplicationContext();
        loader.execute(() -> {
            try {
                final boolean hasInfo = HomeApps.appInfoIntent(app.pkg).resolveActivity(c.getPackageManager()) != null;
                handler.post(() -> {
                    if (!host.canShowShelfMenu(app) || open || titlePaint == null) return;
                    watchItem = null;
                    appItem = app;
                    float width = (W - 2 * PAD) * k;
                    title = TextUtils.ellipsize(app.label, titlePaint, width, TextUtils.TruncateAt.END).toString();
                    sub = "";
                    count = 0;
                    if (canMove) addOption(Ui.tr("Move"), ACTION_SHELF_MOVE, false);
                    if (hasInfo) addOption(Ui.tr("App info"), ACTION_APP_INFO, false);
                    addOption(Ui.tr("Remove from shelf"), ACTION_APP_SHELF, true);
                    addOption(Ui.tr("Cancel"), ACTION_CANCEL, false);
                    openPanel();
                });
            } catch (Throwable t) {
                AppLog.w("shelf menu: " + t.getMessage());
            }
        });
    }

    private void layout() {
        float subH = sub.isEmpty() ? 0 : 38 * Ui.textScale();
        float rows = (PAD + 34 + subH + 32
                + Math.max(0, count - 1) * STEP + ROW + INSET) * k;
        float left = (w - W * k) / 2, top = (h - rows) / 2;
        panel.set(left, top, left + W * k, top + rows);
        optionsTop = top + (PAD + 34 + subH + 32) * k;
        float optW = Math.max(1, (W - 2 * INSET - 56) * k);
        for (int i = 0; i < count; i++) {
            fittedOptions[i] = optionFit != null && options[i] != null
                    ? TextUtils.ellipsize(options[i], optionFit, optW, TextUtils.TruncateAt.END).toString()
                    : options[i];
        }
    }

    private void rowRect(int i, RectF out) {
        float y = optionsTop + i * STEP * k;
        out.set(panel.left + INSET * k, y, panel.right - INSET * k, y + ROW * k);
    }

    void close(boolean snap) {
        if (!open && !snap) return;
        boolean was = open;
        open = false;
        okDown = backDown = false;
        watchItem = null;
        appItem = null;
        openAnim.target = 0;
        if (snap) {
            openAnim.snap(0);
            layer.setVisibility(View.INVISIBLE);
        }
        layer.invalidate();
        host.wake();
        if (was) host.spoken.focusMoved();
    }

    private void move(int d) {
        int next = Math.max(0, Math.min(count - 1, index + d));
        if (next == index) return;
        index = next;
        pickAnim.target = next;
        layer.invalidate();
        host.wake();
        host.click.move();
        host.spoken.focusMoved();
    }

    void pick() {
        WatchNext.Item watch = watchItem;
        HomeApps.Item app = appItem;
        int action = index >= 0 && index < count ? actions[index] : ACTION_CANCEL;
        close(false);
        host.onMenuAction(action, watch, app);
    }

    boolean onKey(KeyEvent e) {
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        switch (e.getKeyCode()) {
            case KeyEvent.KEYCODE_DPAD_UP:
                if (down) move(-1);
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (down) move(1);
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (down) {
                    if (e.getRepeatCount() == 0) okDown = true;
                } else {
                    if (okDown && !e.isCanceled() && host.spoken.keyClick()) pick();
                    okDown = false;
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
            default:
                return false;
        }
    }

    void a11yItems(int group, List<Integer> out) {
        for (int i = 0; i < count; i++) out.add(HomeView.a11yId(group, i));
    }

    String a11yText(int i) {
        if (!open || i >= count) return "";
        String heading = watchItem != null ? watchItem.title : appItem != null ? appItem.label : null;
        return (i == 0 && heading != null ? heading + ". " : "") + options[i] + ", "
                + Ui.trf("{i} of {n}", "i", i + 1, "n", count);
    }

    boolean a11yBounds(int i, RectF out) {
        if (!open || i >= count) return false;
        rowRect(i, out);
        return true;
    }

    int a11yFocused(int group) {
        return HomeView.a11yId(group, index);
    }

    void a11yFocus(int i) {
        if (i < count && i != index) move(i - index);
    }

    void draw(Canvas c, RectF screen, Paint fill, Paint border, Paint shadowDeep, Shadows shadows, float deepBlur) {
        float v = openAnim.value, a = Ui.clamp(v);
        if (a <= 0.004f || titlePaint == null) return;
        fill.setShader(null);
        fill.setColor(Ui.alpha(Ui.reduceTransparency() ? host.tone(0x80000000, 0xCC000000) : host.tone(0x38000000, 0x80000000), a));
        c.drawRect(screen, fill);
        float s = 0.92f + 0.08f * v, r = R * k;
        c.save();
        c.scale(s, s, panel.centerX(), panel.centerY());
        tmp.set(panel);
        tmp.offset(0, 18 * k);
        shadowDeep.setColor(Ui.alpha(0xFF000000, host.tone(0.22f, 0.5f) * a));
        shadows.draw(c, tmp, r, deepBlur, shadowDeep);
        fill.setColor(Ui.alpha(host.tone(0xFFFFFFFF, 0xFF2C2C2E), a));
        c.drawRoundRect(panel, r, r, fill);
        border.setColor(Ui.alpha(host.tone(0x14000000, 0x1FFFFFFF), a));
        c.drawRoundRect(panel, r, r, border);
        float x = panel.left + PAD * k, y = panel.top + (PAD + 34) * k;
        titlePaint.setColor(Ui.alpha(host.tone(HomeView.L_INK, HomeView.WHITE), a));
        c.drawText(title, x, y, titlePaint);
        if (!sub.isEmpty()) {
            subPaint.setColor(Ui.alpha(Ui.highContrast() ? host.tone(HomeView.L_INK, 0xE6FFFFFF) : host.tone(HomeView.L_DIM, 0xFF98989D), a));
            c.drawText(sub, x, y + 38 * k * Ui.textScale(), subPaint);
        }
        float rowR = (R - INSET) * k, pick = pickAnim.value;
        rowRect(0, tmp);
        tmp.offset(0, pick * STEP * k);
        fill.setColor(Ui.alpha(host.tone(HomeView.L_INK, HomeView.WHITE), a));
        c.drawRoundRect(tmp, rowR, rowR, fill);
        if (Ui.highContrast()) {
            float prev = border.getStrokeWidth();
            border.setStrokeWidth(4 * k);
            border.setColor(Ui.alpha(host.tone(HomeView.L_INK, 0xFFFFFFFF), a));
            tmp.inset(-3 * k, -3 * k);
            c.drawRoundRect(tmp, rowR + 3 * k, rowR + 3 * k, border);
            border.setStrokeWidth(prev);
        }
        int ink = host.tone(HomeView.L_INK, HomeView.WHITE), onPill = host.tone(HomeView.WHITE, HomeView.L_INK);
        for (int i = 0; i < count; i++) {
            rowRect(i, tmp);
            float f = Ui.clamp(1 - Math.abs(pick - i));
            int base = destructive[i] ? host.tone(0xFFD70015, 0xFFFF6961) : ink;
            optionPaint.setColor(Ui.alpha(Ui.blend(base, onPill, f), a));
            String opt = fittedOptions[i] != null ? fittedOptions[i] : options[i];
            c.drawText(opt, tmp.left + 28 * k, tmp.centerY() + Ui.halfCap(optionPaint), optionPaint);
        }
        c.restore();
    }
}
