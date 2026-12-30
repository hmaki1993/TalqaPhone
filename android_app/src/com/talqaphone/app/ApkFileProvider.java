package com.talqaphone.app;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.FileNotFoundException;
import java.util.Locale;

public class ApkFileProvider extends ContentProvider {
    public static final String AUTHORITY = "com.talqaphone.app.apkprovider";

    public static Uri getUriForFile(File file) {
        if (file == null) return null;
        try {
            String abs = file.getCanonicalPath();
            String extRoot = Environment.getExternalStorageDirectory().getCanonicalPath();
            if (abs.startsWith(extRoot)) {
                String rel = abs.substring(extRoot.length());
                while (rel.startsWith("/")) rel = rel.substring(1);
                return new Uri.Builder()
                        .scheme("content")
                        .authority(AUTHORITY)
                        .appendPath("ext")
                        .appendEncodedPath(Uri.encode(rel, "/"))
                        .build();
            }
            return Uri.fromFile(file);
        } catch (Exception e) {
            return Uri.fromFile(file);
        }
    }

    public static Uri getUpdateUriForFile(Context ctx, File file) {
        if (ctx == null || file == null) return null;
        try {
            File updDir = new File(ctx.getCacheDir(), "updates");
            String dirCanon = updDir.getCanonicalPath();
            String fileCanon = file.getCanonicalPath();
            if (fileCanon.startsWith(dirCanon + File.separator)) {
                String rel = fileCanon.substring(dirCanon.length() + 1);
                return new Uri.Builder()
                        .scheme("content")
                        .authority(AUTHORITY)
                        .appendPath("upd")
                        .appendEncodedPath(Uri.encode(rel, "/"))
                        .build();
            }
        } catch (Exception ignored) {}
        return null;
    }

    public static String guessMimeType(String name) {
        if (name == null) return "*/*";
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot >= name.length() - 1) return "*/*";
        String ext = name.substring(dot + 1).toLowerCase(Locale.US);
        if ("apk".equals(ext)) return "application/octet-stream";
        if ("pdf".equals(ext)) return "application/pdf";
        if ("mp4".equals(ext) || "mkv".equals(ext) || "mov".equals(ext)) return "video/*";
        if ("mp3".equals(ext) || "m4a".equals(ext) || "wav".equals(ext) || "ogg".equals(ext)) return "audio/*";
        if ("jpg".equals(ext) || "jpeg".equals(ext) || "png".equals(ext) || "webp".equals(ext) || "gif".equals(ext)) return "image/*";
        String m = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        return m != null ? m : "*/*";
    }

    private File resolveFile(Uri uri) {
        if (uri == null) return null;
        String path = uri.getPath();
        if (path != null && path.startsWith("/upd/")) {
            try {
                Context ctx = getContext();
                if (ctx == null) return null;
                String rel = path.substring(5);
                File updDir = new File(ctx.getCacheDir(), "updates");
                String dirCanon = updDir.getCanonicalPath();
                File target = new File(updDir, rel);
                String canon = target.getCanonicalPath();
                if (canon.startsWith(dirCanon + File.separator)) {
                    return target;
                }
            } catch (Exception ignored) {}
            return null;
        }
        if (path != null && path.startsWith("/ext/")) {
            try {
                String rel = path.substring(5);
                File root = Environment.getExternalStorageDirectory();
                String rootCanon = root.getCanonicalPath();
                File target = new File(root, rel);
                String canon = target.getCanonicalPath();
                if (canon.equals(rootCanon) || canon.startsWith(rootCanon + File.separator)) {
                    return target;
                }
            } catch (Exception ignored) {}
        }
        return null;
    }

    @Override
    public boolean onCreate() { return true; }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        File f = resolveFile(uri);
        if (f == null || !f.exists()) throw new FileNotFoundException("File not found");
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public String getType(Uri uri) {
        if (uri != null && uri.getPath() != null && uri.getPath().startsWith("/upd/")) {
            return "application/vnd.android.package-archive";
        }
        File f = resolveFile(uri);
        return f != null ? guessMimeType(f.getName()) : "*/*";
    }

    @Override
    public Cursor query(Uri u, String[] p, String s, String[] a, String o) {
        File f = resolveFile(u);
        String[] cols = (p != null && p.length > 0) ? p : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        MatrixCursor mc = new MatrixCursor(cols, 1);
        Object[] row = new Object[cols.length];
        for (int i = 0; i < cols.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) row[i] = f != null ? f.getName() : "";
            else if (OpenableColumns.SIZE.equals(cols[i])) row[i] = (f != null && f.exists()) ? f.length() : 0L;
        }
        mc.addRow(row);
        return mc;
    }

    @Override
    public Uri insert(Uri u, ContentValues v) { return null; }

    @Override
    public int delete(Uri u, String s, String[] a) { return 0; }

    @Override
    public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
}
