package io.kafetv;

import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.text.TextPaint;
import android.text.TextUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * Manages and renders the Shelf and Top Buttons reorder/toggle editor in {@link SettingsActivity}.
 */
final class ShelfEditorScreen {
    private static final float LIST_X = 1000, LIST_R = 1824, LIST_TOP = 186, LIST_ROW_H = 68, LIST_ROW_GAP = 6;
    private static final int PICK_VISIBLE = 9;

    interface RowBackground {
        float draw(Canvas c, int row);
    }

    interface RowColor {
        int ink(int restAlpha, int focusAlpha, float f);
    }

    interface Unavailable {
        String reason(int row);
    }

    final List<String[]> rows = new ArrayList<>();
    final List<String[]> fixed = new ArrayList<>();
    final List<String> order = new ArrayList<>();
    boolean editingTop;
    boolean loading;
    private int loadGen;

    void open(Context c, boolean top, Handler handler, Runnable onLoaded) {
        editingTop = top;
        order.clear();
        fixed.clear();
        rows.clear();
        if (top) {
            loading = false;
            order.addAll(HomeApps.topEditableKeys(c));
            fixed.addAll(HomeApps.topFixed());
            rebuildRows(HomeApps.topCandidates());
            return;
        }
        loading = true;
        final int gen = ++loadGen;
        final Context app = c.getApplicationContext();
        new Thread(() -> {
            try {
                PackageManager pm = app.getPackageManager();
                final List<String> foundOrder = new ArrayList<>();
                for (String pkg : HomeApps.shelfPackages(app)) {
                    if (HomeApps.launchIntent(pm, pkg) != null) foundOrder.add(pkg);
                }
                final List<String[]> candidates = HomeApps.shelfCandidates(app);
                handler.post(() -> {
                    if (gen != loadGen || editingTop) return;
                    loading = false;
                    order.clear();
                    order.addAll(foundOrder);
                    rebuildRows(candidates);
                    onLoaded.run();
                });
            } catch (Throwable t) {
                AppLog.w("shelf candidates: " + t.getMessage());
            }
        }, "ShelfApps").start();
    }

    void cancelLoad() {
        loading = false;
        loadGen++;
    }

    int rowCount() {
        return Math.min(PICK_VISIBLE, rows.size());
    }

    String unavailable(int at) {
        if (at < 0 || at >= rows.size()) return null;
        String key = rows.get(at)[0];
        return editingTop && !order.contains(key)
                ? (HomeApps.TOP_LIVE.equals(key) ? Capabilities.NEED_LIVE_TV
                : HomeApps.TOP_INPUTS.equals(key) ? Capabilities.NEED_INPUTS : null)
                : null;
    }

    String talkBackText(int at) {
        if (at < 0 || at >= rows.size()) return "";
        String[] app = rows.get(at);
        int place = order.indexOf(app[0]);
        if (editingTop) {
            return app[1] + ", " + (place >= 0 ? Ui.trf("in the top buttons, place {n}", "n", place + 1)
                    : Ui.tr("not in the top buttons"));
        }
        return app[1] + ", " + (place >= 0 ? Ui.trf("on the shelf, place {n}", "n", place + 1)
                : Ui.tr("not on the shelf"));
    }

    /** Toggles the focused row; returns `{nextScroll, nextFocus}` or null if unchanged. */
    int[] toggle(Context c, int scroll, int focus) {
        int at = scroll + focus;
        if (loading || at >= rows.size()) return null;
        String pkg = rows.get(at)[0];
        if (order.contains(pkg)) order.remove(pkg);
        else if (editingTop || order.size() < HomeApps.maxShelf(c)) order.add(pkg);
        else return null;
        return refreshRows(pkg, scroll, focus);
    }

    /** Moves the focused row by `dir` (-1 or +1); returns `{nextScroll, nextFocus}` or null if unchanged. */
    int[] move(int dir, int scroll, int focus) {
        int atIdx = scroll + focus;
        if (loading || atIdx >= rows.size()) return null;
        String pkg = rows.get(atIdx)[0];
        int at = order.indexOf(pkg), to = at + dir;
        if (at < 0 || to < 0 || to >= order.size()) return null;
        order.remove(at);
        order.add(to, pkg);
        return refreshRows(pkg, scroll, focus);
    }

    private void rebuildRows(List<String[]> candidates) {
        rows.clear();
        for (String pkg : order) {
            for (String[] cand : candidates) if (cand[0].equals(pkg)) { rows.add(cand); break; }
        }
        for (String[] cand : candidates) if (!order.contains(cand[0])) rows.add(cand);
    }

    private int[] refreshRows(String focusedPkg, int scroll, int focus) {
        List<String[]> all = new ArrayList<>(rows);
        rebuildRows(all);
        for (int i = 0; i < rows.size(); i++) {
            if (!rows.get(i)[0].equals(focusedPkg)) continue;
            int visible = rowCount();
            if (i < scroll) scroll = i;
            else if (i >= scroll + visible) scroll = i - visible + 1;
            focus = i - scroll;
            break;
        }
        if (editingTop) Prefs.setTopButtons(order); else Prefs.setShelf(order);
        return new int[] {scroll, focus};
    }

    void draw(Canvas c, Context ctx, float k, int pickScroll, Paint subHeading, Paint subHint, Paint header,
              Paint rowLabel, TextPaint rowLabelFit, Paint rowValue, RectF rowRect,
              RowBackground rowBg, RowColor rowInk, int checkColor, Unavailable unavail) {
        c.drawText(editingTop ? Ui.tr("Top Buttons") : Ui.tr("Shelf"), LIST_X * k + 30 * k, (LIST_TOP - 24) * k, subHeading);
        if (loading) {
            c.drawText(Ui.tr("Looking for the apps…"), LIST_X * k + 30 * k, (LIST_TOP + 56) * k, subHint);
            return;
        }
        int visible = rowCount();
        for (int i = 0; i < visible; i++) {
            String[] app = rows.get(pickScroll + i);
            int place = order.indexOf(app[0]);
            float y = (LIST_TOP + 20 + i * (LIST_ROW_H + LIST_ROW_GAP)) * k;
            rowRect.set(LIST_X * k, y, LIST_R * k, y + LIST_ROW_H * k);
            float f = rowBg.draw(c, i);
            boolean off = unavail.reason(i) != null;
            rowLabel.setColor(off ? rowInk.ink(0x73, 0x73, f)
                    : place >= 0 ? rowInk.ink(0xF2, 0xFF, f) : rowInk.ink(0x80, 0x80, f));
            rowValue.setColor(off ? rowInk.ink(0x59, 0x59, f) : rowInk.ink(0xB3, 0xB3, f));
            float base = rowRect.centerY() + Ui.halfCap(rowLabel);
            rowLabelFit.setColor(rowLabel.getColor());
            c.drawText(TextUtils.ellipsize(app[1], rowLabelFit, 520 * k, TextUtils.TruncateAt.END).toString(),
                    rowRect.left + 30 * k, base, rowLabel);
            float right = rowRect.right - 30 * k;
            if (place >= 0 && !off) {
                float cw = Symbols.width(ctx, "check", 26 * k);
                Symbols.draw(ctx, c, "check", right - cw / 2, rowRect.centerY(), 26 * k, checkColor);
                right -= cw + 16 * k;
            }
            c.drawText(off ? Ui.tr("Unavailable") : place >= 0 ? "#" + (place + 1) : Ui.tr("shelf|Off"), right, base, rowValue);
        }
        float hy = (LIST_TOP + 20 + visible * (LIST_ROW_H + LIST_ROW_GAP) + 36) * k;
        if (!editingTop && HomeApps.lowRam(ctx)) {
            c.drawText(Ui.tr("This TV has little memory, so the shelf holds fewer apps."), LIST_X * k + 30 * k, hy + 38 * k, subHint);
        }
        c.drawText(editingTop ? Ui.tr("OK adds or removes a button. ← → change the order.")
                : HomeApps.maxShelf(ctx) == Integer.MAX_VALUE ? Ui.tr("OK adds or removes an app. ← → change the order.")
                : Ui.trf("OK adds or removes (up to {n}). ← → change the order.", "n", HomeApps.maxShelf(ctx)),
                LIST_X * k + 30 * k, hy, subHint);
        if (editingTop) {
            float fy = hy + 68 * k;
            c.drawText(Ui.tr("FIXED ON THE RIGHT"), LIST_X * k + 30 * k, fy, header);
            for (int i = 0; i < fixed.size(); i++) {
                float y = fy + (24 + i * (LIST_ROW_H + LIST_ROW_GAP)) * k;
                rowRect.set(LIST_X * k, y, LIST_R * k, y + LIST_ROW_H * k);
                rowLabel.setColor(rowInk.ink(0x80, 0x80, 0));
                rowValue.setColor(rowInk.ink(0x59, 0x59, 0));
                float base = rowRect.centerY() + Ui.halfCap(rowLabel);
                c.drawText(fixed.get(i)[1], rowRect.left + 30 * k, base, rowLabel);
                float right = rowRect.right - 30 * k;
                float cw = Symbols.width(ctx, "check", 26 * k);
                Symbols.draw(ctx, c, "check", right - cw / 2, rowRect.centerY(), 26 * k, rowInk.ink(0x59, 0x59, 0));
                right -= cw + 16 * k;
                c.drawText("#" + (order.size() + i + 1), right, base, rowValue);
            }
        }
    }
}
