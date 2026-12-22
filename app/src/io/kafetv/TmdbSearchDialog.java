package io.kafetv;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Outline;
import android.graphics.PorterDuff;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognizerIntent;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Modal TMDB search window opened from the home screen's search icon. Uses its own AlertDialog window so the TV's
 * standard keyboard and IME_ACTION_SEARCH work without colliding with HomeActivity.dispatchKeyEvent, adapts to the
 * home screen's light/dark look, and discards all in-memory posters and results on dismiss.
 */
final class TmdbSearchDialog {
    static final int REQ_VOICE_SEARCH = 4312;
    private static TmdbSearchDialog active;

    private final Activity activity;
    private final Recs recs;
    private final boolean isDark;
    private final Runnable onDismiss;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService searchIo = Executors.newSingleThreadExecutor();
    private final ExecutorService resolveIo = Executors.newFixedThreadPool(4);
    private final ExecutorService thumbIo = Executors.newFixedThreadPool(2);
    private final AtomicInteger searchGen = new AtomicInteger();
    private final Map<String, Bitmap> thumbs = new HashMap<>();
    private final float scale;
    private final String thumbBaseUrl;
    private final int dialogW, dialogH;

    // Apple TV-inspired light/dark palette
    private final int bgColor, bgStroke, surfaceColor, focusSurfaceColor, focusStrokeColor;
    private final int inputBgColor, inputFocusBgColor, inputFocusStroke;
    private final int inkColor, dimColor, focusInkColor, focusDimColor;
    private final int posterBgColor, ratingColor;
    private final int readyBgColor, readyTextColor, mutedBgColor;

    private AlertDialog dialog;
    private EditText input;
    private LinearLayout body;
    private ScrollView scroller;
    private volatile boolean dismissed;
    private boolean suppressDismissCallback;

    static void show(Activity activity, Recs recs, boolean isDark, Runnable onDismiss) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        dismissOpen();
        active = new TmdbSearchDialog(activity, recs, isDark, onDismiss);
        active.open();
    }

    static void dismissOpen() {
        TmdbSearchDialog cur = active;
        if (cur != null) {
            cur.suppressDismissCallback = true;
            if (cur.dialog != null && cur.dialog.isShowing()) {
                cur.dialog.dismiss();
            }
        }
    }

    static boolean isVoiceSearchAvailable(Context c) {
        if (c == null) return false;
        try {
            Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            return c.getPackageManager().resolveActivity(intent, 0) != null;
        } catch (Exception ignored) {
            return false;
        }
    }

    static void onVoiceResult(int resultCode, Intent data) {
        TmdbSearchDialog cur = active;
        if (cur == null || cur.dismissed) return;
        if (resultCode != Activity.RESULT_OK || data == null) return;
        ArrayList<String> matches = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
        if (matches == null || matches.isEmpty()) return;
        String spoken = matches.get(0);
        if (spoken == null) return;
        String query = spoken.trim();
        if (query.isEmpty()) return;
        cur.main.post(() -> {
            if (cur.dismissed || cur.input == null) return;
            cur.input.setText(query);
            cur.input.setSelection(query.length());
            cur.runSearch(query, true);
        });
    }

    private TmdbSearchDialog(Activity activity, Recs recs, boolean isDark, Runnable onDismiss) {
        this.activity = activity;
        this.recs = recs;
        this.isDark = isDark;
        this.onDismiss = onDismiss;
        DisplayMetrics dm = activity.getResources().getDisplayMetrics();
        this.scale = Math.min(dm.widthPixels / 1280f, dm.heightPixels / 720f) * Ui.SCALE;
        this.thumbBaseUrl = scale <= 1.05f
                ? "https://image.tmdb.org/t/p/w185"
                : "https://image.tmdb.org/t/p/w342";
        this.dialogW = Math.min(Math.round(dm.widthPixels * 0.80f), px(840));
        this.dialogH = Math.min(Math.round(dm.heightPixels * 0.86f), px(640));

        if (isDark) {
            bgColor = 0xF51C1C1E;
            bgStroke = 0x26FFFFFF;
            surfaceColor = 0xFF2C2C2E;
            focusSurfaceColor = 0xFFF5F5F7;
            focusStrokeColor = 0x00000000;
            inputBgColor = 0xFF2C2C2E;
            inputFocusBgColor = 0xFF3A3A3C;
            inputFocusStroke = 0xFFF5F5F7;
            inkColor = 0xFFF5F5F7;
            dimColor = 0xFF98989D;
            focusInkColor = 0xFF1D1D1F;
            focusDimColor = 0xFF55555C;
            posterBgColor = 0xFF3A3A3C;
            ratingColor = 0xFFFFD60A;
            readyBgColor = 0x2E30D158;
            readyTextColor = 0xFF32D74B;
            mutedBgColor = 0x228E8E93;
        } else {
            bgColor = 0xF5F5F5F7;
            bgStroke = 0x22000000;
            surfaceColor = 0xFFE5E5EA;
            focusSurfaceColor = 0xFFFFFFFF;
            focusStrokeColor = 0x29000000;
            inputBgColor = 0xFFFFFFFF;
            inputFocusBgColor = 0xFFFFFFFF;
            inputFocusStroke = 0xFF1D1D1F;
            inkColor = 0xFF1D1D1F;
            dimColor = 0xFF6E6E73;
            focusInkColor = 0xFF1D1D1F;
            focusDimColor = 0xFF6E6E73;
            posterBgColor = 0xFFD1D1D6;
            ratingColor = 0xFFC97A00;
            readyBgColor = 0x24248A3D;
            readyTextColor = 0xFF1B7A34;
            mutedBgColor = 0x1A6E6E73;
        }
    }

    private int px(float base720) {
        return Math.max(1, Math.round(base720 * scale));
    }

    private float sp(float base720) {
        return Math.max(11f, base720 * scale);
    }

    private void open() {
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(px(28), px(24), px(28), px(22));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(px(24));
        bg.setStroke(px(1), bgStroke);
        root.setBackground(bg);

        TextView heading = new TextView(activity);
        heading.setText(Ui.tr("Search"));
        heading.setTextColor(inkColor);
        heading.setTextSize(TypedValue.COMPLEX_UNIT_PX, sp(24));
        heading.setTypeface(Ui.displaySemibold);
        heading.setSingleLine(true);
        heading.setEllipsize(TextUtils.TruncateAt.END);
        root.addView(heading, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout bar = new LinearLayout(activity);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setClipChildren(false);
        bar.setClipToPadding(false);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        barLp.topMargin = px(14);
        barLp.bottomMargin = px(14);

        if (isVoiceSearchAvailable(activity)) {
            ImageButton micBtn = makeMicButton();
            micBtn.setOnClickListener(v -> startVoiceSearch());
            int micSize = px(44);
            LinearLayout.LayoutParams micLp = new LinearLayout.LayoutParams(micSize, micSize);
            micLp.rightMargin = px(8);
            bar.addView(micBtn, micLp);
        }

        input = new EditText(activity);
        input.setSingleLine(true);
        input.setHint(Ui.tr("Search movies and series"));
        input.setTextColor(inkColor);
        input.setHintTextColor(dimColor);
        input.setTextSize(TypedValue.COMPLEX_UNIT_PX, sp(17));
        input.setTypeface(Ui.regular);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        input.setPadding(px(16), px(11), px(16), px(11));
        input.setBackground(inputDrawable());
        input.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    && event.getAction() == KeyEvent.ACTION_DOWN)) {
                runSearch(input.getText().toString(), true);
                return true;
            }
            return false;
        });
        LinearLayout.LayoutParams inputLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        bar.addView(input, inputLp);

        Button searchBtn = makeButton(Ui.tr("Search"));
        searchBtn.setOnClickListener(v -> runSearch(input.getText().toString(), true));
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        btnLp.leftMargin = px(8);
        bar.addView(searchBtn, btnLp);

        Button clearBtn = makeButton("✕");
        clearBtn.setPadding(px(11), px(10), px(11), px(10));
        clearBtn.setMinWidth(0);
        clearBtn.setMinimumWidth(0);
        clearBtn.setOnClickListener(v -> {
            searchGen.incrementAndGet();
            input.setText("");
            showHistory();
            input.requestFocus();
        });
        LinearLayout.LayoutParams clearLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clearLp.leftMargin = px(6);
        bar.addView(clearBtn, clearLp);
        root.addView(bar, barLp);

        scroller = new ScrollView(activity);
        scroller.setVerticalScrollBarEnabled(true);
        scroller.setClipChildren(false);
        scroller.setClipToPadding(false);
        body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setClipChildren(false);
        body.setClipToPadding(false);
        body.setPadding(px(8), px(4), px(8), px(8));
        scroller.addView(body, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        root.addView(scroller, scrollLp);

        dialog = new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar)
                .setView(root)
                .create();
        dialog.setOnKeyListener((d, keyCode, event) -> {
            if (keyCode == KeyEvent.KEYCODE_HOME) d.dismiss();
            return false;
        });
        dialog.setOnDismissListener(d -> cleanup());
        dialog.show();

        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawableResource(android.R.color.transparent);
            w.setLayout(dialogW, dialogH);
            w.clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);
        }
        showHistory();
        if (input != null) input.requestFocus();
    }

    private void startVoiceSearch() {
        hideKeyboard();
        try {
            Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, Ui.locale().toLanguageTag());
            intent.putExtra(RecognizerIntent.EXTRA_PROMPT, Ui.tr("Search movies and series"));
            intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
            activity.startActivityForResult(intent, REQ_VOICE_SEARCH);
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(activity, Ui.tr("Voice search is not available on this device."), Toast.LENGTH_SHORT).show();
        }
    }

    private ImageButton makeMicButton() {
        ImageButton b = new ImageButton(activity);
        Bitmap mic = Symbols.get(activity, "mic");
        if (mic != null) b.setImageBitmap(mic);
        b.setScaleType(ImageView.ScaleType.FIT_CENTER);
        b.setImageTintList(rowTextColors());
        b.setContentDescription(Ui.tr("Voice search"));
        int pad = px(10);
        b.setPadding(pad, pad, pad, pad);
        b.setStateListAnimator(null);
        b.setElevation(0f);
        b.setBackground(pillDrawable(surfaceColor, focusSurfaceColor, px(12)));
        attachFocusScale(b, 1f);
        return b;
    }

    private void showHistory() {
        if (dismissed) return;
        body.removeAllViews();
        clearThumbs();
        List<String> history = Prefs.searchHistory();
        if (history.isEmpty()) {
            TextView empty = new TextView(activity);
            empty.setText(Ui.tr("Type a movie or series title to search."));
            empty.setTextColor(dimColor);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_PX, sp(15));
            empty.setTypeface(Ui.regular);
            empty.setPadding(px(4), px(12), px(4), px(12));
            body.addView(empty);
            return;
        }
        TextView label = new TextView(activity);
        label.setText(Ui.tr("Recent searches"));
        label.setTextColor(dimColor);
        label.setTextSize(TypedValue.COMPLEX_UNIT_PX, sp(14));
        label.setTypeface(Ui.medium);
        label.setPadding(px(4), px(2), px(4), px(8));
        body.addView(label);

        for (String term : history) {
            TextView row = new TextView(activity);
            row.setText(term);
            row.setTextColor(rowTextColors());
            row.setTextSize(TypedValue.COMPLEX_UNIT_PX, sp(16));
            row.setTypeface(Ui.medium);
            row.setSingleLine(true);
            row.setEllipsize(TextUtils.TruncateAt.END);
            row.setPadding(px(16), px(12), px(16), px(12));
            row.setFocusable(true);
            row.setClickable(true);
            row.setBackground(pillDrawable(surfaceColor, focusSurfaceColor, px(14)));
            attachFocusScale(row, 1f);
            row.setOnClickListener(v -> {
                input.setText(term);
                input.setSelection(term.length());
                runSearch(term, true);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = px(8);
            body.addView(row, lp);
        }

        Button clearBtn = makeButton(Ui.tr("Clear history"));
        clearBtn.setOnClickListener(v -> {
            Prefs.clearSearchHistory();
            showHistory();
            input.requestFocus();
        });
        LinearLayout.LayoutParams clearLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clearLp.topMargin = px(6);
        body.addView(clearBtn, clearLp);
    }

    private void runSearch(String rawQuery, boolean saveHistory) {
        String query = rawQuery == null ? "" : rawQuery.trim();
        if (query.isEmpty()) {
            showHistory();
            return;
        }
        hideKeyboard();
        if (saveHistory) Prefs.addSearchHistory(query);
        final int gen = searchGen.incrementAndGet();

        body.removeAllViews();
        clearThumbs();

        LinearLayout loading = new LinearLayout(activity);
        loading.setOrientation(LinearLayout.HORIZONTAL);
        loading.setGravity(Gravity.CENTER_VERTICAL);
        loading.setPadding(px(4), px(16), px(4), px(16));
        ProgressBar pb = new ProgressBar(activity);
        int pbSize = px(24);
        loading.addView(pb, new LinearLayout.LayoutParams(pbSize, pbSize));
        TextView txt = new TextView(activity);
        txt.setText(Ui.tr("Searching…"));
        txt.setTextColor(inkColor);
        txt.setTextSize(TypedValue.COMPLEX_UNIT_PX, sp(16));
        txt.setTypeface(Ui.regular);
        txt.setPadding(px(12), 0, 0, 0);
        loading.addView(txt);
        body.addView(loading);

        if (dismissed) return;
        try {
            searchIo.execute(() -> {
                try {
                    List<Recs.SearchResult> found = recs.search(query);
                    main.post(() -> {
                        if (dismissed || gen != searchGen.get()) return;
                        showResults(found);
                    });
                } catch (Exception e) {
                    main.post(() -> {
                        if (dismissed || gen != searchGen.get()) return;
                        showMessage(Ui.trf("Couldn't reach TMDB: {error}", "error",
                                e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
                    });
                }
            });
        } catch (RejectedExecutionException ignored) {
        }
    }

    private void showMessage(String msg) {
        body.removeAllViews();
        TextView tv = new TextView(activity);
        tv.setText(msg);
        tv.setTextColor(dimColor);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_PX, sp(16));
        tv.setTypeface(Ui.regular);
        tv.setPadding(px(6), px(16), px(6), px(16));
        body.addView(tv);
    }

    private void showResults(List<Recs.SearchResult> found) {
        body.removeAllViews();
        scroller.scrollTo(0, 0);
        if (found.isEmpty()) {
            showMessage(Ui.tr("No results found."));
            return;
        }
        final int gen = searchGen.get();
        View firstRow = null;
        for (Recs.SearchResult r : found) {
            View row = buildResultRow(r, gen);
            if (firstRow == null) firstRow = row;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = px(10);
            body.addView(row, lp);
        }
        if (firstRow != null) firstRow.requestFocus();
    }

    private View buildResultRow(Recs.SearchResult r, int gen) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(px(14), px(12), px(16), px(12));
        row.setFocusable(true);
        row.setClickable(true);
        row.setBackground(pillDrawable(surfaceColor, focusSurfaceColor, px(16)));

        int thumbW = px(84), thumbH = px(126);
        FrameLayout posterFrame = new FrameLayout(activity);
        GradientDrawable placeholder = new GradientDrawable();
        placeholder.setColor(posterBgColor);
        placeholder.setCornerRadius(px(10));
        posterFrame.setBackground(placeholder);
        posterFrame.setClipToOutline(true);
        posterFrame.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), px(10));
            }
        });

        Bitmap tvIcon = Symbols.get(activity, "tv");
        if (tvIcon != null) {
            ImageView phIcon = new ImageView(activity);
            phIcon.setImageBitmap(tvIcon);
            phIcon.setColorFilter(dimColor, PorterDuff.Mode.SRC_IN);
            phIcon.setAlpha(0.45f);
            int iconSize = px(28);
            FrameLayout.LayoutParams iconLp = new FrameLayout.LayoutParams(iconSize, iconSize, Gravity.CENTER);
            posterFrame.addView(phIcon, iconLp);
        }

        ImageView poster = new ImageView(activity);
        poster.setScaleType(ImageView.ScaleType.CENTER_CROP);
        posterFrame.addView(poster, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout.LayoutParams imgLp = new LinearLayout.LayoutParams(thumbW, thumbH);
        imgLp.rightMargin = px(16);
        row.addView(posterFrame, imgLp);
        loadThumb(r.pick.poster, poster, gen);

        LinearLayout textCol = new LinearLayout(activity);
        textCol.setOrientation(LinearLayout.VERTICAL);
        textCol.setDuplicateParentStateEnabled(true);

        // Row 1: Title (flex) + Rating (fixed)
        LinearLayout titleRow = new LinearLayout(activity);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.setDuplicateParentStateEnabled(true);

        TextView title = new TextView(activity);
        title.setText(r.pick.title);
        title.setTextColor(rowTextColors());
        title.setTextSize(TypedValue.COMPLEX_UNIT_PX, sp(17));
        title.setTypeface(Ui.semibold);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setDuplicateParentStateEnabled(true);
        titleRow.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (r.voteAverage >= 0.5) {
            TextView rating = new TextView(activity);
            rating.setText(String.format(Locale.US, "★ %.1f", r.voteAverage));
            rating.setTextColor(ratingTextColors());
            rating.setTextSize(TypedValue.COMPLEX_UNIT_PX, sp(13));
            rating.setTypeface(Ui.semibold);
            rating.setSingleLine(true);
            rating.setDuplicateParentStateEnabled(true);
            LinearLayout.LayoutParams rateLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rateLp.leftMargin = px(10);
            titleRow.addView(rating, rateLp);
        }
        textCol.addView(titleRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Row 2: Year · Kind + Status badge
        LinearLayout metaRow = new LinearLayout(activity);
        metaRow.setOrientation(LinearLayout.HORIZONTAL);
        metaRow.setGravity(Gravity.CENTER_VERTICAL);
        metaRow.setDuplicateParentStateEnabled(true);
        LinearLayout.LayoutParams metaRowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        metaRowLp.topMargin = px(4);

        String kindLabel = "tv".equals(r.pick.kind) ? Ui.tr("Series") : Ui.tr("Movie");
        String meta = r.year.isEmpty() ? kindLabel : r.year + " · " + kindLabel;

        TextView metaTv = new TextView(activity);
        metaTv.setText(meta);
        metaTv.setTextColor(subTextColors());
        metaTv.setTextSize(TypedValue.COMPLEX_UNIT_PX, sp(13));
        metaTv.setTypeface(Ui.medium);
        metaTv.setSingleLine(true);
        metaTv.setDuplicateParentStateEnabled(true);
        metaRow.addView(metaTv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView badge = new TextView(activity);
        badge.setText("…");
        badge.setTextColor(subTextColors());
        badge.setTextSize(TypedValue.COMPLEX_UNIT_PX, sp(12));
        badge.setTypeface(Ui.medium);
        badge.setSingleLine(true);
        badge.setEllipsize(TextUtils.TruncateAt.END);
        badge.setPadding(px(8), px(2), px(8), px(2));
        badge.setBackground(badgeDrawable(mutedBgColor));
        badge.setDuplicateParentStateEnabled(true);
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        badgeLp.leftMargin = px(8);
        metaRow.addView(badge, badgeLp);

        if (TraktClient.get(activity).isWatched(r.pick.kind, r.pick.id)) {
            TextView watched = new TextView(activity);
            watched.setText("✓ " + Ui.tr("Watched"));
            watched.setTextColor(subTextColors());
            watched.setTextSize(TypedValue.COMPLEX_UNIT_PX, sp(12));
            watched.setTypeface(Ui.medium);
            watched.setSingleLine(true);
            watched.setPadding(px(8), px(2), px(8), px(2));
            watched.setBackground(badgeDrawable(mutedBgColor));
            watched.setDuplicateParentStateEnabled(true);
            LinearLayout.LayoutParams watchedLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            watchedLp.leftMargin = px(6);
            metaRow.addView(watched, watchedLp);
        }
        textCol.addView(metaRow, metaRowLp);

        // Row 3: Synopsis (max 2 lines so card height never breaks)
        if (!r.overview.isEmpty()) {
            TextView synopsis = new TextView(activity);
            synopsis.setText(r.overview);
            synopsis.setTextColor(subTextColors());
            synopsis.setTextSize(TypedValue.COMPLEX_UNIT_PX, sp(13));
            synopsis.setTypeface(Ui.regular);
            synopsis.setMaxLines(2);
            synopsis.setEllipsize(TextUtils.TruncateAt.END);
            synopsis.setLineSpacing(0f, 1.15f);
            synopsis.setDuplicateParentStateEnabled(true);
            LinearLayout.LayoutParams synLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            synLp.topMargin = px(5);
            textCol.addView(synopsis, synLp);
        }

        row.addView(textCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        attachFocusScale(row, 1f);
        row.setOnClickListener(v -> onResultClick(r));

        resolveAsync(r, gen, row, title, badge);
        return row;
    }

    private void resolveAsync(Recs.SearchResult r, int gen, View row, TextView title, TextView badge) {
        if (dismissed || gen != searchGen.get()) return;
        try {
            resolveIo.execute(() -> {
                if (dismissed || gen != searchGen.get()) return;
                recs.resolveSearch(r);
                main.post(() -> {
                    if (dismissed || gen != searchGen.get()) return;
                    title.setText(r.pick.title);
                    boolean playable = r.pick.pkg != null;
                    badge.setText(Recs.searchStatus(activity, r));
                    badge.setBackground(badgeDrawable(playable ? readyBgColor : mutedBgColor));
                    badge.setTextColor(playable ? readyTextColors() : subTextColors());
                    float restAlpha = playable ? 1f : 0.78f;
                    row.setAlpha(row.hasFocus() ? 1f : restAlpha);
                    attachFocusScale(row, restAlpha);
                });
            });
        } catch (RejectedExecutionException ignored) {
        }
    }

    private void onResultClick(Recs.SearchResult r) {
        HomeApps.Item item = Recs.openItem(activity, r.pick);
        if (item == null) {
            Toast.makeText(activity, Recs.searchStatus(activity, r), Toast.LENGTH_LONG).show();
            return;
        }
        boolean opened = HomeApps.open(activity, item, (android.os.Bundle) null);
        if (opened) {
            if (dialog != null) dialog.dismiss();
        } else {
            Toast.makeText(activity, Ui.trf("Couldn't open {app}.", "app", item.label), Toast.LENGTH_SHORT).show();
        }
    }

    private void loadThumb(String path, ImageView target, int gen) {
        if (path == null || path.isEmpty()) return;
        synchronized (thumbs) {
            Bitmap cached = thumbs.get(path);
            if (cached != null && !cached.isRecycled()) {
                target.setAlpha(1f);
                target.setImageBitmap(cached);
                return;
            }
        }
        if (dismissed) return;
        target.setAlpha(0f);
        try {
            thumbIo.execute(() -> {
                if (dismissed || gen != searchGen.get()) return;
                Bitmap bmp = downloadThumb(thumbBaseUrl + path);
                if (bmp == null) return;
                synchronized (thumbs) {
                    if (dismissed || gen != searchGen.get()) {
                        bmp.recycle();
                        return;
                    }
                    Bitmap prev = thumbs.put(path, bmp);
                    if (prev != null && prev != bmp && !prev.isRecycled()) prev.recycle();
                }
                main.post(() -> {
                    if (!dismissed && gen == searchGen.get() && !bmp.isRecycled()) {
                        target.setImageBitmap(bmp);
                        target.animate().alpha(1f).setDuration(180).start();
                    }
                });
            });
        } catch (RejectedExecutionException ignored) {
        }
    }

    private static Bitmap downloadThumb(String fullUrl) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(fullUrl).openConnection();
            c.setConnectTimeout(5000);
            c.setReadTimeout(5000);
            if (c.getResponseCode() != 200) return null;
            try (InputStream in = c.getInputStream()) {
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inPreferredConfig = Bitmap.Config.RGB_565;
                return BitmapFactory.decodeStream(in, null, opts);
            }
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private void attachFocusScale(View v, float restAlpha) {
        v.setOnFocusChangeListener((view, hasFocus) -> {
            float s = hasFocus ? 1.015f : 1f;
            view.animate().scaleX(s).scaleY(s).alpha(hasFocus ? 1f : restAlpha).setDuration(120).start();
        });
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null && input != null) imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
    }

    private void clearThumbs() {
        synchronized (thumbs) {
            for (Bitmap b : thumbs.values()) {
                if (b != null && !b.isRecycled()) b.recycle();
            }
            thumbs.clear();
        }
    }

    private void cleanup() {
        if (active == this) active = null;
        dismissed = true;
        searchGen.incrementAndGet();
        clearThumbs();
        searchIo.shutdownNow();
        resolveIo.shutdownNow();
        thumbIo.shutdownNow();
        if (!suppressDismissCallback && onDismiss != null) {
            onDismiss.run();
        }
    }

    private Button makeButton(String text) {
        Button b = new Button(activity);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_PX, sp(15));
        b.setTypeface(Ui.medium);
        b.setTextColor(rowTextColors());
        b.setPadding(px(18), px(10), px(18), px(10));
        b.setMinimumHeight(0);
        b.setMinHeight(0);
        b.setStateListAnimator(null);
        b.setElevation(0f);
        b.setBackground(pillDrawable(surfaceColor, focusSurfaceColor, px(12)));
        attachFocusScale(b, 1f);
        return b;
    }

    private GradientDrawable badgeDrawable(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(px(8));
        return d;
    }

    private StateListDrawable inputDrawable() {
        GradientDrawable normal = new GradientDrawable();
        normal.setColor(inputBgColor);
        normal.setCornerRadius(px(12));
        normal.setStroke(px(1), bgStroke);

        GradientDrawable focused = new GradientDrawable();
        focused.setColor(inputFocusBgColor);
        focused.setCornerRadius(px(12));
        focused.setStroke(px(2), inputFocusStroke);

        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[] {android.R.attr.state_focused}, focused);
        sld.addState(new int[] {}, normal);
        return sld;
    }

    private StateListDrawable pillDrawable(int normalColor, int focusedColor, int radius) {
        GradientDrawable normal = new GradientDrawable();
        normal.setColor(normalColor);
        normal.setCornerRadius(radius);

        GradientDrawable focused = new GradientDrawable();
        focused.setColor(focusedColor);
        focused.setCornerRadius(radius);
        if (focusStrokeColor != 0) focused.setStroke(px(2), focusStrokeColor);

        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[] {android.R.attr.state_focused}, focused);
        sld.addState(new int[] {android.R.attr.state_pressed}, focused);
        sld.addState(new int[] {}, normal);
        return sld;
    }

    private ColorStateList rowTextColors() {
        return new ColorStateList(
                new int[][] {{android.R.attr.state_focused}, {android.R.attr.state_pressed}, {}},
                new int[] {focusInkColor, focusInkColor, inkColor});
    }

    private ColorStateList subTextColors() {
        return new ColorStateList(
                new int[][] {{android.R.attr.state_focused}, {android.R.attr.state_pressed}, {}},
                new int[] {focusDimColor, focusDimColor, dimColor});
    }

    private ColorStateList ratingTextColors() {
        return new ColorStateList(
                new int[][] {{android.R.attr.state_focused}, {android.R.attr.state_pressed}, {}},
                new int[] {isDark ? focusInkColor : ratingColor, isDark ? focusInkColor : ratingColor, ratingColor});
    }

    private ColorStateList readyTextColors() {
        return new ColorStateList(
                new int[][] {{android.R.attr.state_focused}, {android.R.attr.state_pressed}, {}},
                new int[] {focusInkColor, focusInkColor, readyTextColor});
    }
}
