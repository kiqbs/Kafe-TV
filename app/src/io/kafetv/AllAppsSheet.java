package io.kafetv;

import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.text.TextPaint;
import android.text.TextUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * The 5-column "All Apps" grid sheet overlay on the home screen.
 */
final class AllAppsSheet {
    private static final int COLUMNS = 5, VISIBLE_ROWS = 3;
    private static final float GRID_W = 300, GRID_H = 169, GRID_GAP = 40, GRID_ROW = 239, GRID_TOP = 196, GRID_RADIUS = 22;

    private final HomeView host;
    final Spring sheet = new Spring(0.38f, 0.9f, 0);
    final Spring scroll = new Spring(0.34f, 1f, 0);
    final RectF focusedCell = new RectF();

    List<HomeApps.Item> others = new ArrayList<>();
    private Spring[] gridFocus = new Spring[0];
    private String[] gridLabels;
    boolean open, dirty, openOnResume;
    int index;

    private int w, h;
    private float k = 1;
    private Paint sheetTitle;
    private TextPaint gridLabel;
    private final RectF gridCell = new RectF(), cell = new RectF(), tmp = new RectF();
    private LinearGradient cardSheen;
    private float cardSheenH;

    AllAppsSheet(HomeView host) {
        this.host = host;
    }

    void makePaints(int w, int h, float k) {
        this.w = w;
        this.h = h;
        this.k = k;
        sheetTitle = Ui.text(Ui.displaySemibold, 40 * k, 0xFFFFFFFF);
        sheetTitle.setTextAlign(Paint.Align.CENTER);
        gridLabel = new TextPaint(Ui.text(Ui.medium, 24 * k, 0x99FFFFFF));
        gridLabel.setTextAlign(Paint.Align.CENTER);
        gridLabels = null;
    }

    boolean step(float dt) {
        boolean moving = scroll.step(dt);
        for (Spring s : gridFocus) moving |= s.step(dt);
        return moving;
    }

    void setItems(List<HomeApps.Item> list) {
        others = list;
        gridFocus = new Spring[list.size()];
        for (int i = 0; i < gridFocus.length; i++) gridFocus[i] = new Spring(0.3f, 0.82f, 0);
        gridLabels = null;
        index = Math.min(index, Math.max(0, list.size() - 1));
        retarget(true);
        dirty = true;
    }

    boolean sameKeys(List<HomeApps.Item> b) {
        if (others.size() != b.size()) return false;
        for (int i = 0; i < others.size(); i++) if (!others.get(i).key.equals(b.get(i).key)) return false;
        return true;
    }

    void clearForTrim() {
        if (open) return;
        others = new ArrayList<>();
        gridFocus = new Spring[0];
        gridLabels = null;
    }

    void open() {
        open = true;
        index = 0;
        scroll.snap(0);
        retarget(true);
        sheet.target = 1;
        dirty = true;
    }

    void close() {
        open = false;
        sheet.target = 0;
    }

    void move(int dx, int dy) {
        int n = others.size();
        if (n == 0) return;
        int r = index / COLUMNS, col = index % COLUMNS;
        int rows = (n + COLUMNS - 1) / COLUMNS;
        int next = index;
        if (dx != 0) {
            int candidate = index + dx;
            if (candidate >= 0 && candidate < n && candidate / COLUMNS == r) next = candidate;
        } else {
            int targetRow = r + dy;
            if (targetRow >= 0 && targetRow < rows) next = Math.min(n - 1, targetRow * COLUMNS + col);
        }
        if (next == index) return;
        index = next;
        retarget(false);
        host.click.move();
        dirty = true;
    }

    void retarget(boolean snap) {
        for (int i = 0; i < gridFocus.length; i++) {
            gridFocus[i].target = open && i == index ? 1 : 0;
            if (snap) gridFocus[i].snap(gridFocus[i].target);
        }
        int rows = Math.max(1, (others.size() + COLUMNS - 1) / COLUMNS);
        int visible = Math.min(rows, VISIBLE_ROWS);
        int r = index / COLUMNS;
        float target = scroll.target;
        if (r < target) target = r;
        else if (r > target + visible - 1) target = r - visible + 1;
        scroll.target = Math.max(0, Math.min(rows - visible, target));
        if (snap) scroll.snap(scroll.target);
        host.spoken.focusMoved();
    }

    boolean canToggleShelf(int i) {
        if (!open || i < 0 || i >= others.size()) return false;
        HomeApps.Item it = others.get(i);
        return it.kind == HomeApps.APP && it.pkg != null;
    }

    HomeApps.Item currentItem() {
        return index >= 0 && index < others.size() ? others.get(index) : null;
    }

    void a11yItems(int group, List<Integer> out) {
        for (int i = 0; i < others.size(); i++) out.add(HomeView.a11yId(group, i));
    }

    String a11yText(int i) {
        if (i < 0 || i >= others.size()) return "";
        String lbl = others.get(i).label != null ? others.get(i).label : "";
        return lbl + ", " + Ui.trf("{i} of {n}", "i", i + 1, "n", others.size());
    }

    boolean a11yBounds(int i, RectF out) {
        if (!open || i < 0 || i >= others.size()) return false;
        float gridWidth = (COLUMNS * GRID_W + (COLUMNS - 1) * GRID_GAP) * k;
        float gridTop = (h - VISIBLE_ROWS * GRID_ROW * k) / 2f + 36 * k;
        float x = (w - gridWidth) / 2f + (i % COLUMNS) * (GRID_W + GRID_GAP) * k;
        float y = gridTop + (i / COLUMNS - scroll.target) * GRID_ROW * k;
        out.set(x, y, x + GRID_W * k, y + GRID_H * k);
        return true;
    }

    int a11yFocused(int group) {
        return others.isEmpty() ? -1 : HomeView.a11yId(group, index);
    }

    void a11yFocus(int i) {
        if (!open || i < 0 || i >= others.size()) return;
        index = i;
        retarget(false);
        dirty = true;
        host.click.move();
    }

    void draw(Canvas c, Shadows shadows, Paint shadow, Paint sheen, Paint veil, Paint border, Paint rim, float shadowBlur) {
        if (sheetTitle == null) return;
        c.drawColor(0xA8000000);
        float shift = scroll.value * GRID_ROW * k;
        float gridTop = (h - VISIBLE_ROWS * GRID_ROW * k) / 2f + 36 * k;
        c.drawText(Ui.tr("All Apps"), w / 2f, gridTop - 68 * k - shift, sheetTitle);
        int n = others.size();
        if (gridLabels == null || gridLabels.length != n) {
            gridLabels = new String[n];
            for (int i = 0; i < n; i++) {
                gridLabels[i] = TextUtils.ellipsize(others.get(i).label, gridLabel, (GRID_W - 10) * k, TextUtils.TruncateAt.END).toString();
            }
        }
        float gridWidth = (COLUMNS * GRID_W + (COLUMNS - 1) * GRID_GAP) * k;
        float left = (w - gridWidth) / 2f;
        for (int i = 0; i < n; i++) {
            int r = i / COLUMNS, col = i % COLUMNS;
            float y = gridTop + r * GRID_ROW * k - shift;
            if (y > h || y + GRID_ROW * k < 0) continue;
            float x = left + col * (GRID_W + GRID_GAP) * k;
            gridCell.set(x, y, x + GRID_W * k, y + GRID_H * k);
            float f = gridFocus[i].value;
            drawCard(c, others.get(i), gridCell, GRID_RADIUS * k, f, 0.08f, shadows, shadow, sheen, veil, border, rim, shadowBlur);
            if (open && i == index) focusedCell.set(cell);
            gridLabel.setColor(Ui.blend(0x99FFFFFF, 0xFFFFFFFF, Ui.clamp(f)));
            c.drawText(gridLabels[i], gridCell.centerX(), gridCell.bottom + (40 + 6 * f) * k, gridLabel);
        }
    }

    private void drawCard(Canvas c, HomeApps.Item it, RectF base, float radius, float f, float grow,
                          Shadows shadows, Paint shadow, Paint sheen, Paint veil, Paint border, Paint rim, float shadowBlur) {
        float s = 1 + grow * f;
        float cx = base.centerX(), cy = base.centerY();
        cell.set(cx - base.width() * s / 2, cy - base.height() * s / 2, cx + base.width() * s / 2, cy + base.height() * s / 2);
        float r = radius * s;
        float fc = Ui.clamp(f);
        if (f > 0.01f) {
            tmp.set(cell);
            tmp.offset(0, 16 * k * f);
            shadow.setColor(Ui.alpha(0xFF000000, 0.55f * fc));
            shadows.draw(c, tmp, r, shadowBlur, shadow);
        }
        if (it.tile != null) host.roundImage(c, it.tile, it.tileShader, cell, r);
        if (f > 0.01f) {
            float bh = base.height();
            if (cardSheen == null || cardSheenH != bh) {
                cardSheen = new LinearGradient(0, -bh / 2, 0, 0, 0x1AFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP);
                cardSheenH = bh;
            }
            c.save();
            c.translate(cx, cy);
            c.scale(s, s);
            tmp.set(-base.width() / 2, -bh / 2, base.width() / 2, bh / 2);
            sheen.setShader(cardSheen);
            sheen.setAlpha(Math.round(255 * fc));
            c.drawRoundRect(tmp, radius, radius, sheen);
            sheen.setAlpha(255);
            c.restore();
        }
        if (fc < 0.99f) {
            veil.setColor(Ui.alpha(0xFF000000, 0.08f * (1 - fc)));
            c.drawRoundRect(cell, r, r, veil);
        }
        border.setColor(0x14FFFFFF);
        c.drawRoundRect(cell, r, r, border);
        if (f > 0.01f) {
            rim.setShader(null);
            rim.setColor(Ui.alpha(0xFFFFFFFF, 0.4f * fc));
            rim.setStrokeWidth(1.5f * k);
            c.drawRoundRect(cell, r, r, rim);
            rim.setStrokeWidth(2.5f * k);
        }
    }
}
