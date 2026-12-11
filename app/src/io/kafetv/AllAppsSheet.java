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
import java.util.Objects;

/**
 * The 5-column "All Apps" grid sheet overlay on the home screen, grouped into named category rows.
 */
final class AllAppsSheet {
    private static final int COLUMNS = 5, VISIBLE_ROWS = 3;
    private static final float GRID_W = 300, GRID_H = 169, GRID_GAP = 40, GRID_ROW = 239, GRID_RADIUS = 22, HEADER_H = 44;

    private final HomeView host;
    final Spring sheet = new Spring(0.48f, 0.92f, 0);
    final Spring scroll = new Spring(0.34f, 1f, 0);
    final RectF focusedCell = new RectF();

    List<HomeApps.Item> others = new ArrayList<>();
    private Spring[] gridFocus = new Spring[0];
    private String[] gridLabels;
    private int[] itemRow = new int[0], itemCol = new int[0];
    private float[] itemX = new float[0], itemY = new float[0];
    private int rowCount;
    private float[] rowTop = new float[0];
    private final List<String> secTitles = new ArrayList<>();
    private final List<Float> secY = new ArrayList<>();
    private float contentHeight;

    boolean open, dirty, openOnResume;
    int index;

    private int w, h;
    private float k = 1;
    private Paint sheetTitle, sectionTitle;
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
        float ts = Ui.textScale();
        sheetTitle = Ui.text(Ui.displaySemibold, 40 * k * ts, 0xFFFFFFFF);
        sheetTitle.setTextAlign(Paint.Align.CENTER);
        sectionTitle = Ui.text(Ui.semibold, 25 * k * ts, Ui.boostAlpha(0xCCFFFFFF, 0xF0));
        gridLabel = new TextPaint(Ui.text(Ui.medium, 24 * k * ts, 0x99FFFFFF));
        gridLabel.setTextAlign(Paint.Align.CENTER);
        gridLabels = null;
        rebuildLayout();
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
        rebuildLayout();
        retarget(true);
        dirty = true;
    }

    private void rebuildLayout() {
        int n = others.size();
        itemRow = new int[n];
        itemCol = new int[n];
        itemX = new float[n];
        itemY = new float[n];
        secTitles.clear();
        secY.clear();
        rowCount = 0;
        contentHeight = 0;
        if (n == 0) {
            rowTop = new float[0];
            return;
        }
        int distinct = 0;
        String prevCat = null;
        for (int i = 0; i < n; i++) {
            String cat = others.get(i).category != null ? others.get(i).category : HomeApps.CAT_APPS;
            if (!cat.equals(prevCat)) {
                distinct++;
                prevCat = cat;
            }
        }
        boolean showHeaders = distinct >= 2;
        float gridWidth = (COLUMNS * GRID_W + (COLUMNS - 1) * GRID_GAP) * k;
        float left = (w - gridWidth) / 2f;
        List<Float> rTops = new ArrayList<>();
        float y = 0;
        prevCat = null;
        int col = 0;
        for (int i = 0; i < n; i++) {
            String cat = others.get(i).category != null ? others.get(i).category : HomeApps.CAT_APPS;
            if (!cat.equals(prevCat)) {
                if (i > 0 && col > 0) {
                    y += GRID_ROW * k;
                    col = 0;
                }
                if (showHeaders) {
                    if (i > 0) y += 14 * k;
                    secTitles.add(HomeApps.categoryLabel(cat));
                    secY.add(y + 24 * k);
                    y += HEADER_H * k;
                }
                prevCat = cat;
            }
            if (col == 0) rTops.add(y);
            itemRow[i] = rTops.size() - 1;
            itemCol[i] = col;
            itemX[i] = left + col * (GRID_W + GRID_GAP) * k;
            itemY[i] = y;
            col++;
            if (col == COLUMNS) {
                y += GRID_ROW * k;
                col = 0;
            }
        }
        if (col > 0) y += GRID_ROW * k;
        rowCount = rTops.size();
        rowTop = new float[rowCount];
        for (int r = 0; r < rowCount; r++) rowTop[r] = rTops.get(r);
        contentHeight = y;
    }

    boolean sameKeys(List<HomeApps.Item> b) {
        if (others.size() != b.size()) return false;
        for (int i = 0; i < others.size(); i++) {
            HomeApps.Item x = others.get(i), y = b.get(i);
            if (!x.key.equals(y.key) || !Objects.equals(x.category, y.category)) return false;
        }
        return true;
    }

    void clearForTrim() {
        if (open) return;
        others = new ArrayList<>();
        gridFocus = new Spring[0];
        gridLabels = null;
        rowCount = 0;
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
        if (n == 0 || itemRow.length != n) return;
        int r = itemRow[index], col = itemCol[index];
        int next = index;
        if (dx != 0) {
            int candidate = index + dx;
            if (candidate >= 0 && candidate < n && itemRow[candidate] == r) next = candidate;
        } else {
            int targetRow = r + dy;
            if (targetRow >= 0 && targetRow < rowCount) {
                int best = -1;
                for (int i = 0; i < n; i++) {
                    if (itemRow[i] != targetRow) continue;
                    best = i;
                    if (itemCol[i] == col) break;
                }
                if (best >= 0) next = best;
            }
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
        if (rowCount > 0 && index < itemRow.length) {
            int r = itemRow[index];
            float viewH = VISIBLE_ROWS * GRID_ROW * k;
            float top = rowTop[r];
            float bottom = top + GRID_ROW * k;
            float target = scroll.target;
            if (r == 0) target = 0;
            else if (top < target) target = top;
            else if (bottom > target + viewH) target = bottom - viewH;
            float maxScroll = Math.max(0, contentHeight - viewH);
            scroll.target = Math.max(0, Math.min(maxScroll, target));
            if (snap) scroll.snap(scroll.target);
        }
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
        if (!open || i < 0 || i >= others.size() || i >= itemX.length) return false;
        float gridTop = (h - VISIBLE_ROWS * GRID_ROW * k) / 2f + 36 * k;
        float x = itemX[i];
        float y = gridTop + itemY[i] - scroll.target;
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
        host.drawSheetBackdrop(c);
        float openProgress = Ui.clamp(sheet.value);
        boolean animating = openProgress < 0.999f;
        if (animating) {
            float contentScale = 0.92f + 0.08f * openProgress;
            c.save();
            c.translate(w / 2f, h / 2f + (1f - openProgress) * 48f * k);
            c.scale(contentScale, contentScale);
            c.translate(-w / 2f, -h / 2f);
        }
        float shift = scroll.value;
        float gridTop = (h - VISIBLE_ROWS * GRID_ROW * k) / 2f + 36 * k;
        c.drawText(Ui.tr("sheet|All Apps"), w / 2f, gridTop - 68 * k - shift, sheetTitle);
        int n = others.size();
        if (gridLabels == null || gridLabels.length != n) {
            gridLabels = new String[n];
            for (int i = 0; i < n; i++) {
                gridLabels[i] = TextUtils.ellipsize(others.get(i).label, gridLabel, (GRID_W - 10) * k, TextUtils.TruncateAt.END).toString();
            }
        }
        float gridWidth = (COLUMNS * GRID_W + (COLUMNS - 1) * GRID_GAP) * k;
        float left = (w - gridWidth) / 2f;
        for (int s = 0; s < secTitles.size(); s++) {
            float sy = gridTop + secY.get(s) - shift;
            if (sy < -40 * k || sy > h + 40 * k) continue;
            c.drawText(secTitles.get(s), left, sy, sectionTitle);
        }
        for (int i = 0; i < n; i++) {
            float y = gridTop + itemY[i] - shift;
            if (y > h || y + GRID_ROW * k < 0) continue;
            gridCell.set(itemX[i], y, itemX[i] + GRID_W * k, y + GRID_H * k);
            float f = gridFocus[i].value;
            drawCard(c, others.get(i), gridCell, GRID_RADIUS * k, f, 0.08f, shadows, shadow, sheen, veil, border, rim, shadowBlur);
            if (open && i == index) focusedCell.set(cell);
            gridLabel.setColor(Ui.blend(Ui.highContrast() ? 0xD9FFFFFF : 0x99FFFFFF, 0xFFFFFFFF, Ui.clamp(f)));
            c.drawText(gridLabels[i], gridCell.centerX(), gridCell.bottom + (40 + 6 * f) * k, gridLabel);
        }
        if (animating) c.restore();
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
            boolean hc = Ui.highContrast();
            rim.setShader(null);
            // Same white ring as the shelf tiles (HomeView.drawShelfTile): one focus look everywhere.
            rim.setColor(Ui.alpha(0xFFFFFFFF, (hc ? 1f : 0.95f) * fc));
            rim.setStrokeWidth((hc ? 6.0f : 3.5f) * k);
            float g = (hc ? 3f : 2f) * k;
            tmp.set(cell.left - g, cell.top - g, cell.right + g, cell.bottom + g);
            c.drawRoundRect(tmp, r + g, r + g, rim);
            rim.setStrokeWidth(2.5f * k);
        }
    }
}
