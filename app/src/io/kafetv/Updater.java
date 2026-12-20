package io.kafetv;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Checks GitHub Releases for newer Kafe TV versions, downloads the matching APK
 * (full or Lite) with progress/cancellation, and hands it to Android's package installer.
 */
final class Updater {
    private Updater() {}

    interface Listener {
        void onUpdateStateChanged();
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final CopyOnWriteArraySet<Listener> LISTENERS = new CopyOnWriteArraySet<>();

    private static final String PREF_PENDING_INSTALL_AT = "updaterPendingInstallAt";
    private static final long PENDING_INSTALL_WINDOW_MS = 5 * 60_000L;
    private static final AtomicBoolean ALLOWING_INSTALL = new AtomicBoolean();
    private static final Object LOCK = new Object();
    private static volatile boolean checking;
    private static volatile boolean downloading;
    private static volatile boolean cancelRequested;
    private static volatile int progressPct;
    private static volatile String errorMessage = "";
    private static volatile String downloadedForTag = "";
    private static volatile HttpURLConnection activeDownload;

    static void addListener(Listener l) {
        if (l != null) LISTENERS.add(l);
    }

    static void removeListener(Listener l) {
        if (l != null) LISTENERS.remove(l);
    }

    private static void notifyListeners() {
        MAIN.post(() -> {
            for (Listener l : LISTENERS) l.onUpdateStateChanged();
        });
    }

    static boolean isChecking() {
        return checking;
    }

    static boolean isDownloading() {
        return downloading;
    }

    static int progress() {
        return progressPct;
    }

    static String error() {
        return errorMessage;
    }

    static String currentVersion(Context c) {
        try {
            String v = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
            return v != null ? v : "0.0.0";
        } catch (PackageManager.NameNotFoundException e) {
            return "0.0.0";
        }
    }

    static String displayTag(String versionOrTag) {
        String norm = UpdateRules.normalizeVersion(versionOrTag);
        return norm.isEmpty() ? "" : "v" + norm;
    }

    static boolean hasUpdate(Context c) {
        return UpdateRules.isNewer(currentVersion(c), Prefs.updateLatestTag())
                && UpdateRules.isSafeHttpsUrl(Prefs.updateApkUrl());
    }

    static void silentCheckIfDue(Context c) {
        if (!UpdateRules.shouldAutoCheck(Prefs.updateLastCheck(), System.currentTimeMillis())) return;
        checkAsync(c, true);
    }

    static void checkAsync(Context c, boolean silent) {
        synchronized (LOCK) {
            if (checking || downloading) return;
            checking = true;
            if (!silent) errorMessage = "";
        }
        final Context app = c.getApplicationContext();
        notifyListeners();

        new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                String ver = currentVersion(app);
                conn = (HttpURLConnection) new URL(UpdateRules.REPO_LATEST_URL).openConnection();
                conn.setConnectTimeout(10_000);
                conn.setReadTimeout(15_000);
                conn.setRequestProperty("User-Agent", "KafeTV/" + ver);
                conn.setRequestProperty("Accept", "application/vnd.github+json");

                int code = conn.getResponseCode();
                if (code < 200 || code >= 300) {
                    throw new IOException("HTTP " + code);
                }
                String bodyText = readUtf8(conn.getInputStream());
                JSONObject json = new JSONObject(bodyText);
                String tag = json.optString("tag_name", "").trim();
                String notes = json.optString("body", "").trim();
                JSONArray arr = json.optJSONArray("assets");
                List<UpdateRules.Asset> assets = new ArrayList<>();
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject item = arr.optJSONObject(i);
                        if (item == null) continue;
                        assets.add(new UpdateRules.Asset(
                                item.optString("name", ""),
                                item.optString("browser_download_url", ""),
                                item.optLong("size", 0L)));
                    }
                }
                UpdateRules.Asset picked = UpdateRules.selectAsset(assets, Config.LITE);
                String url = picked != null ? picked.url : "";
                long size = picked != null ? picked.size : 0L;

                if (!tag.isEmpty()) {
                    if (!tag.equals(downloadedForTag)) {
                        File cached = ApkProvider.apkFile(app);
                        if (cached.exists()) cached.delete();
                        downloadedForTag = "";
                    }
                    Prefs.setUpdateInfo(System.currentTimeMillis(), tag, notes, url, size);
                }
                errorMessage = "";
            } catch (Throwable t) {
                AppLog.w("update check failed: " + t.getMessage());
                if (!silent) {
                    errorMessage = Ui.tr("Couldn't check for updates.");
                }
            } finally {
                if (conn != null) conn.disconnect();
                synchronized (LOCK) {
                    checking = false;
                }
                notifyListeners();
            }
        }, "KafeUpdateCheck").start();
    }

    static void downloadAndInstall(Context c) {
        final Context app = c.getApplicationContext();
        final String url = Prefs.updateApkUrl();
        final String tag = Prefs.updateLatestTag();
        final long expectedSize = Prefs.updateApkSize();
        if (!UpdateRules.isSafeHttpsUrl(url)) {
            errorMessage = Ui.tr("Update package not found.");
            notifyListeners();
            return;
        }

        File ready = ApkProvider.apkFile(app);
        if (tag.equals(downloadedForTag) && ready.isFile() && ready.length() > 0
                && (expectedSize <= 0L || ready.length() == expectedSize)) {
            prepareAndLaunchInstaller(app);
            return;
        }

        synchronized (LOCK) {
            if (downloading || checking) return;
            downloading = true;
            cancelRequested = false;
            progressPct = 0;
            errorMessage = "";
        }
        notifyListeners();

        new Thread(() -> {
            HttpURLConnection conn = null;
            File part = new File(app.getCacheDir(), "." + ApkProvider.FILE_NAME + ".part");
            File dest = ApkProvider.apkFile(app);
            boolean success = false;
            try {
                conn = (HttpURLConnection) new URL(url).openConnection();
                activeDownload = conn;
                conn.setConnectTimeout(15_000);
                conn.setReadTimeout(30_000);
                conn.setInstanceFollowRedirects(true);
                conn.setRequestProperty("User-Agent", "KafeTV/" + currentVersion(app));

                int code = conn.getResponseCode();
                if (code < 200 || code >= 300) {
                    throw new IOException("HTTP " + code);
                }
                long total = conn.getContentLengthLong();
                if (total <= 0L) total = expectedSize;

                long readTotal = 0L;
                try (InputStream in = new BufferedInputStream(conn.getInputStream());
                     FileOutputStream out = new FileOutputStream(part)) {
                    byte[] buf = new byte[16 * 1024];
                    int lastPct = -1;
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        if (cancelRequested) {
                            throw new IOException("cancelled");
                        }
                        out.write(buf, 0, n);
                        readTotal += n;
                        if (total > 0L) {
                            int pct = (int) Math.min(100L, (readTotal * 100L) / total);
                            if (pct != lastPct) {
                                lastPct = pct;
                                progressPct = pct;
                                notifyListeners();
                            }
                        }
                    }
                    out.flush();
                }

                if (cancelRequested) {
                    part.delete();
                } else if (readTotal <= 0L || (total > 0L && readTotal != total)) {
                    throw new IOException("incomplete download: " + readTotal + " / " + total);
                } else {
                    if (dest.exists()) dest.delete();
                    if (!part.renameTo(dest)) {
                        throw new IOException("rename failed");
                    }
                    downloadedForTag = tag;
                    progressPct = 100;
                    success = true;
                }
            } catch (Throwable t) {
                part.delete();
                if (!cancelRequested) {
                    AppLog.w("update download failed: " + t.getMessage());
                    errorMessage = Ui.tr("Couldn't download update.");
                }
            } finally {
                activeDownload = null;
                if (conn != null) conn.disconnect();
                synchronized (LOCK) {
                    downloading = false;
                }
                notifyListeners();
            }

            if (success) {
                prepareAndLaunchInstaller(app);
            }
        }, "KafeUpdateDownload").start();
    }

    static void cancelDownload() {
        final HttpURLConnection conn;
        synchronized (LOCK) {
            if (!downloading) return;
            cancelRequested = true;
            conn = activeDownload;
        }
        if (conn != null) {
            new Thread(conn::disconnect, "KafeUpdateCancel").start();
        }
    }

    private static SharedPreferences uiPrefs(Context c) {
        return c.getSharedPreferences("home-ui", Context.MODE_PRIVATE);
    }

    private static void markPendingInstall(Context c, boolean pending, boolean sync) {
        SharedPreferences.Editor ed = uiPrefs(c).edit()
                .putLong(PREF_PENDING_INSTALL_AT, pending ? System.currentTimeMillis() : 0L);
        if (sync) ed.commit();
        else ed.apply();
    }

    private static boolean canInstall(Context c) {
        return Build.VERSION.SDK_INT < 26 || c.getPackageManager().canRequestPackageInstalls();
    }

    private static boolean hasReadyApk(Context c) {
        File ready = ApkProvider.apkFile(c);
        long expectedSize = Prefs.updateApkSize();
        return ready.isFile() && ready.length() > 0
                && (expectedSize <= 0L || ready.length() == expectedSize);
    }

    /**
     * Grants REQUEST_INSTALL_PACKAGES via local ADB when in Kafe TV mode (some Google TV / Android TV firmwares reset
     * it between updates), then launches the package installer on the main thread.
     */
    private static void prepareAndLaunchInstaller(Context c) {
        final Context app = c.getApplicationContext();
        if (canInstall(app) || !Capabilities.adb(app)) {
            MAIN.post(() -> launchInstaller(app));
            return;
        }
        if (!ALLOWING_INSTALL.compareAndSet(false, true)) return;
        new Thread(() -> {
            try {
                // Persisted synchronously first: Android 11+ can restart the app process when REQUEST_INSTALL_PACKAGES flips to allow.
                markPendingInstall(app, true, true);
                try (Adb adb = Adb.connect(app, 1_500, null)) {
                    adb.shell("appops set " + HomeMode.PKG + " REQUEST_INSTALL_PACKAGES allow");
                } catch (IOException e) {
                    AppLog.w("allow install packages via adb: " + e.getMessage());
                }
                boolean allowed = canInstall(app);
                for (int i = 0; i < 5 && !allowed; i++) {
                    SystemClock.sleep(200);
                    allowed = canInstall(app);
                }
                if (allowed) markPendingInstall(app, false, false);
            } catch (Throwable t) {
                AppLog.w("allow install packages failed: " + t.getMessage());
            } finally {
                ALLOWING_INSTALL.set(false);
                MAIN.post(() -> launchInstaller(app));
            }
        }, "KafeUpdateAllow").start();
    }

    /**
     * Called when SettingsActivity resumes: if the user just returned from TV Settings after enabling unknown-app
     * installs (or the process restarted right after granting it), automatically opens the installer.
     */
    static void resumePendingInstall(Context c) {
        if (ALLOWING_INSTALL.get()) return;
        final Context app = c.getApplicationContext();
        long at = uiPrefs(app).getLong(PREF_PENDING_INSTALL_AT, 0L);
        if (at <= 0L) return;
        markPendingInstall(app, false, false);
        if (System.currentTimeMillis() - at > PENDING_INSTALL_WINDOW_MS) return;
        if (hasUpdate(app) && canInstall(app) && hasReadyApk(app)) {
            launchInstaller(app);
        }
    }

    static void launchInstaller(Context c) {
        if (!canInstall(c)) {
            markPendingInstall(c, true, false);
            Toast.makeText(c, Ui.tr("Allow Kafe TV to install updates, then try again."), Toast.LENGTH_LONG).show();
            try {
                Intent perm = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + c.getPackageName()));
                perm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                c.startActivity(perm);
            } catch (Throwable t) {
                AppLog.w("manage unknown app sources failed: " + t.getMessage());
            }
            return;
        }
        markPendingInstall(c, false, false);
        try {
            Intent install = new Intent(Intent.ACTION_VIEW);
            install.setDataAndType(ApkProvider.contentUri(), "application/vnd.android.package-archive");
            install.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(install);
        } catch (Throwable t) {
            AppLog.w("launch installer failed: " + t.getMessage());
            errorMessage = Ui.tr("Couldn't open installer.");
            notifyListeners();
        }
    }

    private static String readUtf8(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) != -1) {
            out.write(buf, 0, n);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }
}
