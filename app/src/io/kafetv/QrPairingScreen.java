package io.kafetv;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;

import java.io.IOException;
import java.net.InetAddress;
import java.util.Arrays;
import java.util.function.IntFunction;

/**
 * Shared layout, QR bitmap rendering, row focus preservation, and TalkBack helper for LAN QR pairing screens in
 * SettingsActivity (TMDB key via KeyPage and My Photos via PhotoPage).
 */
final class QrPairingScreen {
    static final float QR_SIDE = 300;
    private static final float LIST_X = 1000, LIST_R = 1824, LIST_TOP = 186, LIST_ROW_H = 68, LIST_ROW_GAP = 6;

    interface RowBackground {
        float draw(Canvas c, int row);
    }

    interface RowColor {
        int ink(int restAlpha, int focusAlpha, float f);
    }

    interface PageStarter {
        String start(InetAddress lan) throws IOException;
    }

    interface StatusConsumer {
        void accept(String text, boolean error);
    }

    int[] rowIds = new int[0];
    private String heading = "";
    private String purposeSrc = "", stepsSrc = "", statusSrc = "";
    private boolean statusError;
    private Bitmap qr;
    private String url;
    private StaticLayout purpose, steps, status;
    private String help;

    void configure(String heading, String purposeText, String stepsText, TextPaint notice, float k) {
        this.heading = heading;
        this.purposeSrc = purposeText;
        this.stepsSrc = stepsText;
        this.statusSrc = "";
        this.status = null;
        this.rowIds = new int[0];
        this.help = purposeText + " " + stepsText.replace('\n', ' ');
        rebuildLayouts(notice, notice, k);
    }

    void rebuildLayouts(TextPaint notice, TextPaint warn, float k) {
        if (notice == null || k <= 0) return;
        if (!stepsSrc.isEmpty()) {
            int width = Math.max(1, Math.round((LIST_R - LIST_X - 60 - QR_SIDE - 40) * k));
            steps = StaticLayout.Builder.obtain(stepsSrc, 0, stepsSrc.length(), notice, width)
                    .setLineSpacing(6 * k, 1).build();
        }
        if (!purposeSrc.isEmpty()) {
            int width = Math.max(1, Math.round((LIST_R - LIST_X - 60) * k));
            purpose = StaticLayout.Builder.obtain(purposeSrc, 0, purposeSrc.length(), notice, width)
                    .setMaxLines(3).setEllipsize(TextUtils.TruncateAt.END).build();
        }
        if (!statusSrc.isEmpty()) {
            int width = Math.max(1, Math.round((LIST_R - LIST_X - 60) * k));
            TextPaint p = statusError ? warn : notice;
            status = StaticLayout.Builder.obtain(statusSrc, 0, statusSrc.length(), p, width)
                    .setMaxLines(3).setEllipsize(TextUtils.TruncateAt.END).build();
        }
    }

    void setPage(String pageUrl) {
        this.url = pageUrl;
        this.qr = pageUrl == null ? null : qrBitmap(Qr.encode(pageUrl));
    }

    void clearPage() {
        this.url = null;
        this.qr = null;
    }

    /** Shared LAN server start lifecycle for KeyPage, PhotoPage, and RemotePage. */
    void startLanPage(Context c, String noLanMsg, PageStarter starter, Runnable stopFn,
                      StatusConsumer statusFn, Runnable onStarted, Runnable rowsChanged) {
        stopFn.run();
        InetAddress lan = KeyPage.lanAddress(c);
        if (lan == null) {
            if (noLanMsg != null) statusFn.accept(noLanMsg, true);
        } else {
            try {
                setPage(starter.start(lan));
                onStarted.run();
            } catch (IOException | RuntimeException e) {
                stopFn.run();
                statusFn.accept(Ui.trf("Error: {error}.", "error", e.getMessage()), true);
            }
        }
        rowsChanged.run();
    }

    Bitmap qrBitmap() {
        return qr;
    }

    void drawQrAt(Canvas c, float cx, float top, float maxSide, Paint qrPaint, RectF tmp) {
        if (qr == null) return;
        int n = qr.getWidth();
        float side = Math.max(1, (int) (maxSide / n)) * n;
        tmp.set(cx - side / 2, top, cx + side / 2, top + side);
        c.drawBitmap(qr, null, tmp, qrPaint);
    }

    void setStatus(String text, boolean error, TextPaint notice, TextPaint warn, float k) {
        this.statusSrc = text == null ? "" : text;
        this.statusError = error;
        if (this.statusSrc.isEmpty()) {
            this.status = null;
            return;
        }
        if (notice == null || k <= 0) return;
        int width = Math.max(1, Math.round((LIST_R - LIST_X - 60) * k));
        TextPaint paint = error ? warn : notice;
        this.status = StaticLayout.Builder.obtain(statusSrc, 0, statusSrc.length(), paint, width)
                .setMaxLines(3).setEllipsize(TextUtils.TruncateAt.END).build();
    }

    void clearStatus() {
        this.statusSrc = "";
        this.status = null;
    }

    /** Updates `rowIds` and returns the new focus index, focusing `newCodeId` when it freshly appears. */
    int updateRows(int[] ids, int n, int currentFocus, int fallbackId, int newCodeId) {
        int was = currentFocus < rowIds.length ? rowIds[currentFocus] : fallbackId;
        boolean added = n > 0 && ids[0] == newCodeId && (rowIds.length == 0 || rowIds[0] != newCodeId);
        rowIds = Arrays.copyOf(ids, n);
        int nextFocus = 0;
        if (!added) {
            for (int i = 0; i < n; i++) if (ids[i] == was) nextFocus = i;
        }
        return nextFocus;
    }

    String talkBackText(int row, IntFunction<String> labelOf) {
        if (row >= rowIds.length) return help != null ? help : "";
        String lbl = labelOf.apply(rowIds[row]);
        return row == 0 && help != null ? lbl + ". " + help : lbl;
    }

    void draw(Canvas c, float k, Paint headingPaint, Paint rowLabel, Paint urlPaint, TextPaint notice,
              Paint qrPaint, Paint qrSlot, RectF rowRect, RectF tmp,
              IntFunction<String> labelOf, RowBackground rowBg, RowColor rowColor) {
        float x = LIST_X * k + 30 * k, pitch = LIST_ROW_H + LIST_ROW_GAP;
        c.drawText(heading, x, (LIST_TOP - 24) * k, headingPaint);
        int rows = rowIds.length;
        for (int i = 0; i < rows; i++) {
            float y = (LIST_TOP + 20 + i * pitch) * k;
            rowRect.set(LIST_X * k, y, LIST_R * k, y + LIST_ROW_H * k);
            float f = rowBg.draw(c, i);
            rowLabel.setColor(rowColor.ink(0xF2, 0xFF, f));
            c.drawText(labelOf.apply(rowIds[i]), rowRect.left + 30 * k, rowRect.centerY() + Ui.halfCap(rowLabel), rowLabel);
        }
        float top = (LIST_TOP + 20 + rows * pitch + 16) * k;
        if (purpose != null) {
            c.save();
            c.translate(x, top);
            purpose.draw(c);
            c.restore();
            top += purpose.getHeight() + 26 * k;
        }
        if (qr != null) {
            int n = qr.getWidth();
            float side = Math.max(1, (int) (QR_SIDE * k / n)) * n;
            tmp.set(x, top, x + side, top + side);
            c.drawBitmap(qr, null, tmp, qrPaint);
        } else {
            tmp.set(x, top, x + QR_SIDE * k, top + QR_SIDE * k);
            c.drawRoundRect(tmp, 12 * k, 12 * k, qrSlot);
        }
        float below = top + QR_SIDE * k;
        if (steps != null) {
            c.save();
            c.translate(x + (QR_SIDE + 40) * k, top);
            steps.draw(c);
            c.restore();
            below = Math.max(below, top + steps.getHeight());
        }
        below += 44 * k;
        if (url != null) {
            c.drawText(Ui.tr("No camera? On a phone on the same network, open:"), x, below, notice);
            c.drawText(url, x, below + 38 * k, urlPaint);
            below += 90 * k;
        }
        if (status != null) {
            c.save();
            c.translate(x, below - status.getLineBaseline(0));
            status.draw(c);
            c.restore();
        }
    }

    private static Bitmap qrBitmap(boolean[][] modules) {
        int quiet = 4, n = modules.length + 2 * quiet;
        int[] pixels = new int[n * n];
        Arrays.fill(pixels, 0xFFFFFFFF);
        for (int y = 0; y < modules.length; y++) {
            for (int x = 0; x < modules.length; x++) {
                if (modules[y][x]) pixels[(y + quiet) * n + x + quiet] = 0xFF000000;
            }
        }
        return Bitmap.createBitmap(pixels, n, n, Bitmap.Config.ARGB_8888);
    }
}
