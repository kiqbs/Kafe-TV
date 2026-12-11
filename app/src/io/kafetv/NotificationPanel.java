package io.kafetv;

import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/**
 * Right-docked Notification Center overlay on the home screen. Pre-wraps notification entries on open/resize and
 * draws only while visible.
 */
final class NotificationPanel {
    private static final float W = 680, MARGIN = 48, PAD = 36, R = 36;
    private static final float HEADER_H = 88, FOOTER_H = 48, ITEM_PAD = 22, ITEM_GAP = 14, ITEM_R = 24;

    private final HomeView host;
    private final SharedPreferences ui;
    private final View layer;
    final Spring openAnim = new Spring(0.26f, 0.86f, 0);
    final Spring scroll = new Spring(0.28f, 0.86f, 0);

    boolean open;
    int index;          // -1 = Clear all button, 0..entries.size()-1 = notification cards
    int unread;
    private long openedReadAt;
    private int w, h;
    private float k = 1, m = MARGIN;

    private final RectF panel = new RectF(), clearRect = new RectF(), clip = new RectF(), tmp = new RectF();
    private final List<Notifications.Entry> entries = new ArrayList<>();
    private StaticLayout[] layouts = new StaticLayout[0];
    private String[] times = new String[0];
    private float[] tops = new float[0], heights = new float[0];
    private float contentH;

    private TextPaint textPaint;
    private Paint titlePaint, subPaint, timePaint, btnPaint, hintPaint;
    private boolean okDown, backDown;

    NotificationPanel(HomeView host, SharedPreferences ui, View layer) {
        this.host = host;
        this.ui = ui;
        this.layer = layer;
        this.unread = Notifications.unreadCount(ui);
    }

    void makePaints(int w, int h, float screenK, float s) {
        this.w = w;
        this.h = h;
        this.k = s;
        this.m = MARGIN * screenK;
        float ts = Ui.textScale();
        titlePaint = Ui.text(Ui.displaySemibold, 36 * k * ts, HomeView.L_INK);
        subPaint = Ui.text(Ui.regular, 24 * k * ts, HomeView.L_DIM);
        textPaint = new TextPaint(Ui.text(Ui.semibold, 25 * k * ts, HomeView.L_INK));
        timePaint = Ui.text(Ui.regular, 21 * k * ts, HomeView.L_DIM);
        btnPaint = Ui.text(Ui.medium, 22 * k * ts, HomeView.L_INK);
        btnPaint.setTextAlign(Paint.Align.CENTER);
        hintPaint = Ui.text(Ui.medium, 21 * k * ts, HomeView.L_DIM);
        if (open) layout();
    }

    boolean step(float dt, boolean nightMoving) {
        boolean moving = openAnim.step(dt) | scroll.step(dt);
        if (moving || (nightMoving && open)) layer.invalidate();
        else if (!open && layer.getVisibility() == View.VISIBLE) layer.setVisibility(View.INVISIBLE);
        return moving;
    }

    void open() {
        if (open || textPaint == null) return;
        openedReadAt = Notifications.readAt(ui);
        Notifications.markAllRead(ui);
        if (unread != 0) {
            unread = 0;
            host.onUnreadChanged();
        }
        Symbols.warm(host.getContext(), "bell", 28 * k);
        Symbols.warm(host.getContext(), "bell", 48 * k);
        rebuild();
        open = true;
        index = 0;
        scroll.snap(0);
        openAnim.target = 1;
        layer.setVisibility(View.VISIBLE);
        layer.invalidate();
        host.wake();
        host.click.open();
        host.spoken.focusMoved();
    }

    void close(boolean snap) {
        if (!open && !snap) return;
        boolean was = open;
        open = false;
        okDown = backDown = false;
        openAnim.target = 0;
        if (snap) {
            openAnim.snap(0);
            layer.setVisibility(View.INVISIBLE);
        }
        layer.invalidate();
        host.wake();
        if (was) host.spoken.focusMoved();
    }

    void onToastRecorded() {
        if (open) {
            Notifications.markAllRead(ui);
            rebuild();
        } else {
            refreshUnread();
        }
    }

    void onSyncedNotices(boolean hasFresh, int nowUnread) {
        if (open) {
            if (nowUnread > 0) Notifications.markAllRead(ui);
            if (hasFresh || nowUnread > 0) rebuild();
        } else if (nowUnread != unread) {
            unread = nowUnread;
            host.onUnreadChanged();
        }
    }

    void refreshUnread() {
        int n = Notifications.unreadCount(ui);
        if (n != unread) {
            unread = n;
            host.onUnreadChanged();
        }
    }

    private void rebuild() {
        entries.clear();
        entries.addAll(Notifications.list(ui));
        if (entries.isEmpty()) index = 0;
        else index = Math.max(-1, Math.min(entries.size() - 1, index));
        layout();
        if (open) {
            scrollTo(index, true);
            layer.invalidate();
        }
    }

    private void layout() {
        if (textPaint == null || w == 0 || h == 0) return;
        panel.set(w - W * k - m, m, w - m, h - m);
        String clearLabel = Ui.tr("Clear all");
        float bw = btnPaint.measureText(clearLabel) + 36 * k, bh = 46 * k;
        float cy = panel.top + (PAD + 22) * k;
        clearRect.set(panel.right - PAD * k - bw, cy - bh / 2, panel.right - PAD * k, cy + bh / 2);
        clip.set(panel.left + PAD * k - 10 * k, panel.top + (PAD + HEADER_H) * k,
                panel.right - PAD * k + 10 * k, panel.bottom - (PAD + FOOTER_H) * k);
        int n = entries.size();
        layouts = new StaticLayout[n];
        times = new String[n];
        tops = new float[n];
        heights = new float[n];
        int textW = Math.max(1, Math.round((W - 2 * PAD - 2 * ITEM_PAD) * k));
        float y = 0;
        for (int i = 0; i < n; i++) {
            Notifications.Entry e = entries.get(i);
            StaticLayout sl = StaticLayout.Builder.obtain(e.text, 0, e.text.length(), textPaint, textW)
                    .setMaxLines(3)
                    .setEllipsize(TextUtils.TruncateAt.END)
                    .build();
            layouts[i] = sl;
            times[i] = Ui.ago(e.at);
            float ih = ITEM_PAD * k + sl.getHeight() + 12 * k + 22 * k * Ui.textScale() + ITEM_PAD * k;
            tops[i] = y;
            heights[i] = ih;
            y += ih + ITEM_GAP * k;
        }
        contentH = n == 0 ? 0 : y - ITEM_GAP * k;
    }

    private void scrollTo(int idx, boolean snap) {
        float maxScroll = Math.max(0, contentH - clip.height());
        float target = scroll.target;
        if (idx < 0 || tops.length == 0) {
            target = 0;
        } else {
            int i = Math.min(idx, tops.length - 1);
            float top = tops[i], bottom = top + heights[i];
            float pad = 12 * k;
            if (top - pad < target) target = top - pad;
            else if (bottom + pad > target + clip.height()) target = bottom + pad - clip.height();
        }
        target = Math.max(0, Math.min(maxScroll, target));
        scroll.target = target;
        if (snap) scroll.snap(target);
    }

    private void clear() {
        Notifications.clear(ui);
        unread = 0;
        host.onUnreadChanged();
        rebuild();
        host.click.move();
        host.announceForAccessibility(Ui.tr("Notifications cleared"));
        host.spoken.focusMoved();
    }

    void pick() {
        if (entries.isEmpty()) {
            close(false);
            host.click.move();
        } else if (index == -1) {
            clear();
        }
    }

    boolean onKey(KeyEvent e) {
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        switch (e.getKeyCode()) {
            case KeyEvent.KEYCODE_DPAD_UP:
                if (down && !entries.isEmpty() && index >= 0) {
                    index--;
                    scrollTo(index, false);
                    layer.invalidate();
                    host.wake();
                    host.click.move();
                    host.spoken.focusMoved();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (down && !entries.isEmpty() && index < entries.size() - 1) {
                    index++;
                    scrollTo(index, false);
                    layer.invalidate();
                    host.wake();
                    host.click.move();
                    host.spoken.focusMoved();
                }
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
        if (entries.isEmpty()) out.add(HomeView.a11yId(group, 0));
        else for (int i = 0; i <= entries.size(); i++) out.add(HomeView.a11yId(group, i));
    }

    String a11yText(int i) {
        if (!open) return "";
        if (entries.isEmpty()) return i == 0 ? Ui.tr("No notifications") : "";
        if (i == 0) return Ui.tr("Clear all");
        return i - 1 < entries.size() ? entries.get(i - 1).text + ", " + times[i - 1] : "";
    }

    boolean a11yBounds(int i, RectF out) {
        if (!open) return false;
        if (entries.isEmpty()) {
            if (i != 0) return false;
            out.set(panel);
            return true;
        }
        if (i == 0) {
            out.set(clearRect);
            return true;
        }
        if (i - 1 < tops.length) {
            float top = clip.top + tops[i - 1] - scroll.target;
            out.set(panel.left + PAD * k, top, panel.right - PAD * k, top + heights[i - 1]);
            return true;
        }
        return false;
    }

    int a11yFocused(int group) {
        return HomeView.a11yId(group, entries.isEmpty() ? 0 : index + 1);
    }

    void a11yFocus(int i) {
        if (!entries.isEmpty() && i <= entries.size()) {
            int target = i - 1;
            if (target != index) {
                index = target;
                scrollTo(index, false);
                layer.invalidate();
                host.click.move();
            }
        }
    }

    void draw(Canvas c, RectF screen, Paint fill, Paint border, Paint shadowDeep, Shadows shadows, float deepBlur) {
        float v = openAnim.value, a = Ui.clamp(v);
        if (a <= 0.004f || textPaint == null) return;
        fill.setShader(null);
        fill.setColor(Ui.alpha(Ui.reduceTransparency() ? host.tone(0x80000000, 0xCC000000) : host.tone(0x38000000, 0x80000000), a));
        c.drawRect(screen, fill);
        float r = R * k, slide = (1 - v) * 64 * k;
        c.save();
        c.translate(slide, 0);
        tmp.set(panel);
        tmp.offset(0, 18 * k);
        shadowDeep.setColor(Ui.alpha(0xFF000000, host.tone(0.22f, 0.5f) * a));
        shadows.draw(c, tmp, r, deepBlur, shadowDeep);
        // Apple TV-inspired light/dark palette matching TmdbSearchDialog
        boolean hc = Ui.highContrast();
        int bgColor = Ui.reduceTransparency() ? host.tone(0xFFF5F5F7, 0xFF1C1C1E) : host.tone(0xF5F5F5F7, 0xF51C1C1E);
        int bgStroke = hc ? host.tone(0x55000000, 0x66FFFFFF) : host.tone(0x22000000, 0x26FFFFFF);
        int surface = host.tone(0xFFE5E5EA, 0xFF2C2C2E);
        int focusSurface = host.tone(0xFFFFFFFF, 0xFFF5F5F7);
        int focusStroke = hc ? host.tone(0xFF1D1D1F, 0xFFFFFFFF) : host.tone(0x29000000, 0x00000000);
        int ink = host.tone(0xFF1D1D1F, 0xFFF5F5F7);
        int dim = hc ? host.tone(0xFF3A3A3C, 0xFFE5E5EA) : host.tone(0xFF6E6E73, 0xFF98989D);
        int focusInk = 0xFF1D1D1F;
        int focusDim = hc ? host.tone(0xFF3A3A3C, 0xFF2C2C2E) : host.tone(0xFF6E6E73, 0xFF55555C);

        fill.setColor(Ui.alpha(bgColor, a));
        c.drawRoundRect(panel, r, r, fill);
        border.setColor(Ui.alpha(bgStroke, a));
        c.drawRoundRect(panel, r, r, border);

        float hx = panel.left + PAD * k, hcy = panel.top + (PAD + 22) * k;
        float bw = Symbols.width(host.getContext(), "bell", 28 * k);
        Symbols.draw(host.getContext(), c, "bell", hx + bw / 2, hcy, 28 * k, Ui.alpha(ink, a));
        titlePaint.setColor(Ui.alpha(ink, a));
        c.drawText(Ui.tr("Notifications"), hx + bw + 14 * k, hcy + Ui.halfCap(titlePaint), titlePaint);
        if (!entries.isEmpty()) {
            boolean clearFocused = index == -1;
            float br = 18 * k;
            c.save();
            if (clearFocused) c.scale(1.03f, 1.03f, clearRect.centerX(), clearRect.centerY());
            fill.setColor(Ui.alpha(clearFocused ? focusSurface : surface, a));
            c.drawRoundRect(clearRect, br, br, fill);
            if (clearFocused && (focusStroke >>> 24) != 0) {
                float prev = border.getStrokeWidth();
                if (hc) border.setStrokeWidth(4 * k);
                border.setColor(Ui.alpha(focusStroke, a));
                c.drawRoundRect(clearRect, br, br, border);
                if (hc) border.setStrokeWidth(prev);
            }
            btnPaint.setColor(Ui.alpha(clearFocused ? focusInk : ink, a));
            c.drawText(Ui.tr("Clear all"), clearRect.centerX(), clearRect.centerY() + Ui.halfCap(btnPaint), btnPaint);
            c.restore();
        }

        float divY = clip.top - 16 * k;
        fill.setColor(Ui.alpha(bgStroke, a));
        c.drawRect(panel.left + PAD * k, divY, panel.right - PAD * k, divY + Math.max(1, k), fill);

        if (entries.isEmpty()) {
            float cy = clip.centerY();
            Symbols.draw(host.getContext(), c, "bell", panel.centerX(), cy - 28 * k, 48 * k,
                    Ui.alpha(dim, 0.45f * a));
            subPaint.setColor(Ui.alpha(dim, a));
            String empty = Ui.tr("No notifications");
            c.drawText(empty, panel.centerX() - subPaint.measureText(empty) / 2, cy + 36 * k, subPaint);
        } else {
            c.save();
            c.clipRect(clip);
            float scrollY = scroll.value;
            for (int i = 0; i < entries.size(); i++) {
                float top = clip.top + tops[i] - scrollY;
                float bottom = top + heights[i];
                if (bottom < clip.top || top > clip.bottom) continue;
                tmp.set(panel.left + PAD * k, top, panel.right - PAD * k, bottom);
                boolean focused = index == i;
                c.save();
                if (focused) c.scale(1.015f, 1.015f, tmp.centerX(), tmp.centerY());
                fill.setColor(Ui.alpha(focused ? focusSurface : surface, a));
                c.drawRoundRect(tmp, ITEM_R * k, ITEM_R * k, fill);
                if (focused && (focusStroke >>> 24) != 0) {
                    float prev = border.getStrokeWidth();
                    if (hc) border.setStrokeWidth(4 * k);
                    border.setColor(Ui.alpha(focusStroke, a));
                    c.drawRoundRect(tmp, ITEM_R * k, ITEM_R * k, border);
                    if (hc) border.setStrokeWidth(prev);
                }
                textPaint.setColor(Ui.alpha(focused ? focusInk : ink, a));
                c.save();
                c.translate(tmp.left + ITEM_PAD * k, tmp.top + ITEM_PAD * k);
                layouts[i].draw(c);
                c.restore();
                float tx = tmp.left + ITEM_PAD * k, ty = tmp.bottom - ITEM_PAD * k;
                if (entries.get(i).at > openedReadAt) {
                    fill.setColor(Ui.alpha(0xFFFF3B30, a));
                    c.drawCircle(tx + 4.5f * k, ty - 7 * k, 4.5f * k, fill);
                    tx += 18 * k;
                }
                timePaint.setColor(Ui.alpha(focused ? focusDim : dim, a));
                c.drawText(times[i], tx, ty, timePaint);
                c.restore();
            }
            c.restore();

            if (contentH > clip.height()) {
                float viewH = clip.height();
                float barH = Math.max(40 * k, viewH * (viewH / contentH));
                float frac = scrollY / Math.max(1, contentH - viewH);
                float barY = clip.top + frac * (viewH - barH);
                float barX = panel.right - 14 * k;
                tmp.set(barX, barY, barX + 4 * k, barY + barH);
                fill.setColor(Ui.alpha(host.tone(0x33000000, 0x40FFFFFF), a));
                c.drawRoundRect(tmp, 2 * k, 2 * k, fill);
            }
        }

        hintPaint.setColor(Ui.alpha(dim, a));
        String hint = entries.isEmpty() ? Ui.tr("Press Back to close")
                : index == -1 ? Ui.tr("OK to clear all · Back to close")
                : Ui.tr("↑ Clear all · Back to close");
        c.drawText(hint, hx, panel.bottom - PAD * k, hintPaint);
        c.restore();
    }
}
