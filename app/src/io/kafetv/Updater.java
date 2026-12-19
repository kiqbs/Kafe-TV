package io.kafetv;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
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
            launchInstaller(app);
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
                MAIN.post(() -> launchInstaller(app));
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

    static void launchInstaller(Context c) {
        if (Build.VERSION.SDK_INT >= 26 && !c.getPackageManager().canRequestPackageInstalls()) {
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
