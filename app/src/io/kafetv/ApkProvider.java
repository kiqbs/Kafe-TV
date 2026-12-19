package io.kafetv;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * Exposes only the downloaded update APK from cacheDir to Android's package installer via content://.
 */
public class ApkProvider extends ContentProvider {
    static final String AUTHORITY = "io.kafetv.apk";
    static final String FILE_NAME = "kafetv-update.apk";

    static Uri contentUri() {
        return Uri.parse("content://" + AUTHORITY + "/" + FILE_NAME);
    }

    static File apkFile(Context c) {
        return new File(c.getCacheDir(), FILE_NAME);
    }

    @Override public boolean onCreate() {
        return true;
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (mode == null || !mode.equals("r") || !FILE_NAME.equals(uri.getLastPathSegment())) {
            throw new FileNotFoundException("Not found");
        }
        Context c = getContext();
        if (c == null) throw new FileNotFoundException("No context");
        File file = apkFile(c);
        if (!file.isFile()) throw new FileNotFoundException("Update file not found");
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public String getType(Uri uri) {
        return "application/vnd.android.package-archive";
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) {
        if (!FILE_NAME.equals(uri.getLastPathSegment())) return null;
        Context c = getContext();
        if (c == null) return null;
        File file = apkFile(c);
        if (!file.isFile()) return null;

        String[] cols = projection != null ? projection
                : new String[] {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        MatrixCursor cursor = new MatrixCursor(cols, 1);
        Object[] row = new Object[cols.length];
        for (int i = 0; i < cols.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) row[i] = FILE_NAME;
            else if (OpenableColumns.SIZE.equals(cols[i])) row[i] = file.length();
        }
        cursor.addRow(row);
        return cursor;
    }

    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String selection, String[] args) { return 0; }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { return 0; }
}
