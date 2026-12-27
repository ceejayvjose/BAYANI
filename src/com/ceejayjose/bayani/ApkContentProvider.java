package com.ceejayjose.bayani;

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
import java.util.List;

/**
 * A minimal, read-only ContentProvider used to hand the downloaded update APK
 * to Android's package installer. This replaces the need for FileProvider /
 * AndroidX while keeping the update file inside the app's private storage.
 */
public final class ApkContentProvider extends ContentProvider {
    static final String UPDATE_FILE_NAME = "BAYANI-update.apk";
    static final String APK_MIME_TYPE = "application/vnd.android.package-archive";
    private static final String PATH = "apk";

    static File getUpdateFile(Context context) {
        return new File(new File(context.getFilesDir(), "updates"), UPDATE_FILE_NAME);
    }

    static Uri getUpdateUri(Context context) {
        return new Uri.Builder()
                .scheme("content")
                .authority(context.getPackageName() + ".updates")
                .appendPath(PATH)
                .appendPath(UPDATE_FILE_NAME)
                .build();
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public String getType(Uri uri) {
        resolve(uri);
        return APK_MIME_TYPE;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        File apk = resolve(uri);
        if (!"r".equals(mode)) {
            throw new SecurityException("The BAYANI update provider is read-only");
        }
        if (!apk.isFile()) {
            throw new FileNotFoundException("The BAYANI update has not been downloaded");
        }
        return ParcelFileDescriptor.open(apk, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        File apk = resolve(uri);
        String[] columns = projection != null
                ? projection
                : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        MatrixCursor cursor = new MatrixCursor(columns, 1);
        Object[] row = new Object[columns.length];
        for (int i = 0; i < columns.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(columns[i])) {
                row[i] = UPDATE_FILE_NAME;
            } else if (OpenableColumns.SIZE.equals(columns[i])) {
                row[i] = apk.length();
            }
        }
        cursor.addRow(row);
        return cursor;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("Read-only provider");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Read-only provider");
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Read-only provider");
    }

    private File resolve(Uri uri) {
        Context context = getContext();
        if (context == null) {
            throw new IllegalStateException("No context");
        }
        String authority = context.getPackageName() + ".updates";
        if (uri == null
                || !"content".equals(uri.getScheme())
                || !authority.equals(uri.getAuthority())) {
            throw new IllegalArgumentException("Unknown BAYANI update URI");
        }
        List<String> segments = uri.getPathSegments();
        if (segments == null
                || segments.size() != 2
                || !PATH.equals(segments.get(0))
                || !UPDATE_FILE_NAME.equals(segments.get(1))) {
            throw new IllegalArgumentException("Unknown BAYANI update URI");
        }
        return getUpdateFile(context);
    }
}
