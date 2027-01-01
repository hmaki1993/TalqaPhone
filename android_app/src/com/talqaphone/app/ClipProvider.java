package com.talqaphone.app;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

public class ClipProvider extends ContentProvider {
    @Override
    public boolean onCreate() {
        return true;
    }

    private static String safeFileName(Uri uri) {
        String seg = uri != null ? uri.getLastPathSegment() : null;
        if (seg == null || seg.isEmpty()) return null;
        String base = new File(seg).getName();
        if (!base.matches("[A-Za-z0-9._-]+") || base.contains("..")) {
            return null;
        }
        return base;
    }

    @Override
    public String[] getStreamTypes(Uri uri, String mimeTypeFilter) {
        String mime = getType(uri);
        if (mime == null) return new String[0];
        if (mimeTypeFilter == null || "*/*".equals(mimeTypeFilter) || mime.equalsIgnoreCase(mimeTypeFilter)) {
            return new String[]{ mime };
        }
        if (mimeTypeFilter.endsWith("/*")) {
            String prefix = mimeTypeFilter.substring(0, mimeTypeFilter.length() - 1).toLowerCase(java.util.Locale.US);
            if (mime.toLowerCase(java.util.Locale.US).startsWith(prefix)) {
                return new String[]{ mime };
            }
        }
        return new String[0];
    }

    @Override
    public String getType(Uri uri) {
        String name = safeFileName(uri).toLowerCase();
        if (name.endsWith(".jpg") || name.endsWith(".jpeg")) return "image/jpeg";
        if (name.endsWith(".webp")) return "image/webp";
        if (name.endsWith(".gif")) return "image/gif";
        if (name.endsWith(".png")) return "image/png";
        if (name.endsWith(".mp4")) return "video/mp4";
        if (name.endsWith(".mov")) return "video/quicktime";
        if (name.endsWith(".mkv")) return "video/x-matroska";
        if (name.endsWith(".webm")) return "video/webm";
        if (name.endsWith(".pdf")) return "application/pdf";
        return "application/octet-stream";
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (getContext() == null) throw new FileNotFoundException("No context");
        String name = safeFileName(uri);
        if (name == null) throw new FileNotFoundException("Invalid filename");
        File f = new File(getContext().getCacheDir(), name);
        if (!f.exists() || !f.isFile()) throw new FileNotFoundException("Not found");
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        String name = safeFileName(uri);
        File f = (name != null && getContext() != null) ? new File(getContext().getCacheDir(), name) : null;
        String[] cols = (projection != null && projection.length > 0)
                ? projection
                : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        MatrixCursor mc = new MatrixCursor(cols);
        if (f == null || !f.exists() || !f.isFile()) return mc;
        long size = f.length();
        Object[] row = new Object[cols.length];
        for (int i = 0; i < cols.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) row[i] = name;
            else if (OpenableColumns.SIZE.equals(cols[i])) row[i] = size;
            else row[i] = null;
        }
        mc.addRow(row);
        return mc;
    }

    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String selection, String[] selectionArgs) { return 0; }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) { return 0; }
}
