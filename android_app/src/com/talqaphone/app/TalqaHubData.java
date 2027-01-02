package com.talqaphone.app;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaScannerConnection;
import android.media.ThumbnailUtils;
import android.net.Uri;
import android.os.Environment;
import android.os.StatFs;
import android.provider.MediaStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Unified local Phone + remote PC data engine for TalqaPhone Mobile Hub.
 * Works 100% offline for local phone sections and seamlessly over LAN or 4G Cloud for PC sections.
 */
public class TalqaHubData {

    public static class FileItem {
        public String name = "";
        public String path = "";
        public boolean isDir = false;
        public long size = 0L;
        public long mtime = 0L;
        public String ext = "";
        public int itemCount = -1;
        public int dirCount = 0;
        public int photoCount = 0;
        public int videoCount = 0;
        public int audioCount = 0;
        public boolean isPc = false;
        public boolean isVideo = false;
        public boolean isImage = false;
        public boolean isAudio = false;
        public String pkgName = "";
        public String appVersion = "";
        public boolean isSystemApp = false;
        public String dupGroupKey = "";
        public String cleanerCat = "misc";
    }

    public static class AlbumItem {
        public String name = "";
        public String path = "";
        public String coverPath = "";
        public boolean coverIsVideo = false;
        public String videoCoverPath = "";
        public long latestTime = 0L;
        public long latestVideoTime = 0L;
        public int count = 0;
        public int videoCount = 0;
    }

    public static class StorageStats {
        public long total, free, used;
        public long photos, videos, audio, docs, other;
        public int photoCount, videoCount, downloadCount, docCount, appCount;
    }

    public static class CleanerResult {
        public final List<FileItem> allFiles = new ArrayList<>();
        public final List<FileItem> duplicateExtras = new ArrayList<>();
        public final List<FileItem> largeFiles = new ArrayList<>();
        public final List<FileItem> apkFiles = new ArrayList<>();
        public long totalBytes = 0L, usedBytes = 0L, freeBytes = 0L, systemBytes = 0L, scannedTotalBytes = 0L;
        public long videoBytes = 0L, imageBytes = 0L, audioBytes = 0L, docBytes = 0L, appBytes = 0L, miscBytes = 0L;
        public int videoCount = 0, imageCount = 0, audioCount = 0, docCount = 0, appCount = 0, miscCount = 0;
        public long duplicateBytes = 0L;
        public long largeBytes = 0L;
        public long apkBytes = 0L;
        public int duplicateGroupCount = 0;
    }

    public static class PcQuickFolder {
        public String id, name, icon, path;
        public int count;
    }

    public static class PcDrive {
        public String letter, name, path;
        public long total, free, used;
    }

    public static class PcRootsResult {
        public boolean ok = false;
        public String pcName = "PC";
        public String baseUrl = "";
        public boolean isCloud = false;
        public final List<PcQuickFolder> quick = new ArrayList<>();
        public final List<PcDrive> drives = new ArrayList<>();
    }

    public static class PcListResult {
        public boolean ok = false;
        public String path = "";
        public String parent = "";
        public String error = "";
        public final List<FileItem> items = new ArrayList<>();
    }

    public static String fmtBytes(long b) {
        if (b < 0) b = 0;
        if (b < 1024L) return b + " B";
        double kb = b / 1024.0;
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb);
        return String.format(Locale.US, "%.2f GB", mb / 1024.0);
    }

    public static long roundAndroidStorageTotal(long rawBytes) {
        if (rawBytes <= 0L) return 0L;
        long[] tiersGb = { 8L, 16L, 32L, 64L, 128L, 256L, 512L, 1024L, 2048L };
        double gb = rawBytes / 1_000_000_000.0;
        for (long t : tiersGb) {
            if (gb <= t * 1.02 && gb >= t * 0.55) {
                return t * 1_000_000_000L;
            }
        }
        return rawBytes;
    }

    public static String fmtAndroidStorage(long b, boolean isTotal) {
        if (b <= 0L) return "0 MB";
        if (b >= 1_000_000_000_000L) {
            double tb = b / 1_000_000_000_000.0;
            if (isTotal && Math.abs(tb - Math.round(tb)) < 0.03) return Math.round(tb) + " TB";
            return String.format(Locale.US, "%.1f TB", tb);
        }
        if (b >= 1_000_000_000L) {
            double gb = b / 1_000_000_000.0;
            if (isTotal && Math.abs(gb - Math.round(gb)) < 0.05) return Math.round(gb) + " GB";
            return String.format(Locale.US, "%.1f GB", gb);
        }
        long mb = Math.max(1L, Math.round(b / 1_000_000.0));
        return mb + " MB";
    }

    public static String getCleanerCat(String name, boolean isImg, boolean isVid) {
        String e = extOf(name);
        if (isVid || ".mp4".equals(e) || ".mov".equals(e) || ".mkv".equals(e) || ".webm".equals(e)
                || ".avi".equals(e) || ".3gp".equals(e) || ".m4v".equals(e) || ".flv".equals(e)
                || ".wmv".equals(e) || ".ts".equals(e)) return "video";
        if (isImg || ".jpg".equals(e) || ".jpeg".equals(e) || ".png".equals(e) || ".webp".equals(e)
                || ".heic".equals(e) || ".heif".equals(e) || ".gif".equals(e) || ".bmp".equals(e)
                || ".dng".equals(e) || ".raw".equals(e) || ".svg".equals(e)) return "image";
        if (".mp3".equals(e) || ".m4a".equals(e) || ".wav".equals(e) || ".ogg".equals(e)
                || ".flac".equals(e) || ".aac".equals(e) || ".opus".equals(e) || ".amr".equals(e)
                || ".wma".equals(e) || ".aiff".equals(e) || ".mid".equals(e) || ".midi".equals(e)) return "audio";
        if (".pdf".equals(e) || ".doc".equals(e) || ".docx".equals(e) || ".xls".equals(e) || ".xlsx".equals(e)
                || ".ppt".equals(e) || ".pptx".equals(e) || ".txt".equals(e) || ".csv".equals(e)
                || ".rtf".equals(e) || ".odt".equals(e) || ".ods".equals(e) || ".odp".equals(e)
                || ".epub".equals(e) || ".md".equals(e) || ".xml".equals(e) || ".json".equals(e)
                || ".html".equals(e) || ".htm".equals(e) || ".log".equals(e)) return "doc";
        if (".apk".equals(e) || ".apks".equals(e) || ".xapk".equals(e) || ".zip".equals(e)
                || ".rar".equals(e) || ".7z".equals(e) || ".tar".equals(e) || ".gz".equals(e)
                || ".obb".equals(e) || ".iso".equals(e)) return "app";
        return "misc";
    }

    public static String fmtDate(long ms) {
        if (ms <= 0) return "";
        try {
            return new SimpleDateFormat("dd MMM yyyy", Locale.US).format(new Date(ms));
        } catch (Exception e) {
            return "";
        }
    }

    public static String fmtDateTime(long ms, boolean isAr, boolean compact) {
        if (ms <= 0) return "";
        try {
            java.util.Calendar now = java.util.Calendar.getInstance();
            java.util.Calendar d = java.util.Calendar.getInstance();
            d.setTimeInMillis(ms);

            java.util.Calendar today0 = (java.util.Calendar) now.clone();
            today0.set(java.util.Calendar.HOUR_OF_DAY, 0);
            today0.set(java.util.Calendar.MINUTE, 0);
            today0.set(java.util.Calendar.SECOND, 0);
            today0.set(java.util.Calendar.MILLISECOND, 0);

            java.util.Calendar d0 = (java.util.Calendar) d.clone();
            d0.set(java.util.Calendar.HOUR_OF_DAY, 0);
            d0.set(java.util.Calendar.MINUTE, 0);
            d0.set(java.util.Calendar.SECOND, 0);
            d0.set(java.util.Calendar.MILLISECOND, 0);

            long diffDays = Math.round((today0.getTimeInMillis() - d0.getTimeInMillis()) / 86400000.0);

            int h = d.get(java.util.Calendar.HOUR_OF_DAY);
            boolean pm = h >= 12;
            int h12 = h % 12;
            if (h12 == 0) h12 = 12;
            int m = d.get(java.util.Calendar.MINUTE);
            String timePart = h12 + ":" + (m < 10 ? "0" : "") + m + (isAr ? (pm ? " \u0645" : " \u0635") : (pm ? " PM" : " AM"));

            if (compact && diffDays == 0) return timePart;

            String datePart;
            if (diffDays == 0) {
                datePart = isAr ? "\u0627\u0644\u064a\u0648\u0645" : "Today";
            } else if (diffDays == 1) {
                datePart = isAr ? "\u0623\u0645\u0633" : "Yesterday";
            } else if (d.get(java.util.Calendar.YEAR) == now.get(java.util.Calendar.YEAR)) {
                datePart = new SimpleDateFormat("dd MMM", Locale.US).format(new Date(ms));
            } else {
                datePart = new SimpleDateFormat(compact ? "dd MMM yy" : "dd MMM yyyy", Locale.US).format(new Date(ms));
            }
            return datePart + " \u00b7 " + timePart;
        } catch (Exception e) {
            return "";
        }
    }

    public static String extOf(String name) {
        if (name == null) return "";
        int d = name.lastIndexOf('.');
        if (d < 0 || d >= name.length() - 1) return "";
        return name.substring(d).toLowerCase(Locale.US);
    }

    public static boolean isImgExt(String e) {
        return ".jpg".equals(e) || ".jpeg".equals(e) || ".png".equals(e) || ".webp".equals(e) || ".gif".equals(e) || ".heic".equals(e) || ".bmp".equals(e);
    }

    public static boolean isVidExt(String e) {
        return ".mp4".equals(e) || ".mkv".equals(e) || ".mov".equals(e) || ".webm".equals(e) || ".avi".equals(e) || ".3gp".equals(e);
    }

    public static boolean isAudExt(String e) {
        return ".mp3".equals(e) || ".m4a".equals(e) || ".wav".equals(e) || ".ogg".equals(e) || ".flac".equals(e) || ".aac".equals(e) || ".opus".equals(e);
    }

    public static String iconForItem(FileItem it) {
        if (it.isDir) return "folder";
        if (it.pkgName != null && !it.pkgName.isEmpty()) return "apps";
        if (it.isImage || isImgExt(it.ext)) return "image";
        if (it.isVideo || isVidExt(it.ext)) return "video";
        if (it.isAudio || isAudExt(it.ext)) return "music";
        if (".pdf".equals(it.ext) || ".doc".equals(it.ext) || ".docx".equals(it.ext)
                || ".xls".equals(it.ext) || ".xlsx".equals(it.ext) || ".xml".equals(it.ext)
                || ".txt".equals(it.ext) || ".ppt".equals(it.ext) || ".pptx".equals(it.ext)
                || ".csv".equals(it.ext)) return "doc";
        if (".apk".equals(it.ext)) return "apps";
        return "file";
    }

    // ==================== LOCAL PHONE STORAGE & SECTIONS ====================

    public static StorageStats loadStorageStats(Context ctx) {
        StorageStats s = new StorageStats();
        try {
            StatFs sf = new StatFs(Environment.getExternalStorageDirectory().getPath());
            long rawTotal = sf.getTotalBytes();
            s.total = roundAndroidStorageTotal(rawTotal);
            s.free = sf.getAvailableBytes();
            s.used = Math.max(0L, s.total - s.free);
        } catch (Exception ignored) {}

        ContentResolver cr = ctx.getContentResolver();
        long[] img = queryMediaSum(cr, MediaStore.Images.Media.EXTERNAL_CONTENT_URI);
        s.photoCount = (int) img[0];
        s.photos = img[1];

        long[] vid = queryMediaSum(cr, MediaStore.Video.Media.EXTERNAL_CONTENT_URI);
        s.videoCount = (int) vid[0];
        s.videos = vid[1];

        long[] aud = queryMediaSum(cr, MediaStore.Audio.Media.EXTERNAL_CONTENT_URI);
        s.audio = aud[1];

        try {
            File dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
            File[] dlFiles = dl.listFiles();
            int dlCnt = 0;
            if (dlFiles != null) {
                for (File f : dlFiles) {
                    if (f != null && f.getName() != null && !f.getName().startsWith(".")) dlCnt++;
                }
            }
            s.downloadCount = dlCnt;
        } catch (Exception ignored) {}

        try {
            Cursor c = cr.query(MediaStore.Files.getContentUri("external"),
                    new String[]{ MediaStore.Files.FileColumns.DATA, MediaStore.Files.FileColumns.SIZE },
                    MediaStore.Files.FileColumns.SIZE + " > 0", null, null);
            if (c != null) {
                try {
                    while (c.moveToNext()) {
                        String p = c.getString(0);
                        long sz = c.getLong(1);
                        if (p == null) continue;
                        String e = extOf(p);
                        if (isDocCategoryExt(e) || isAudExt(e)) {
                            s.docCount++;
                            if (isDocCategoryExt(e)) s.docs += sz;
                        }
                    }
                } finally {
                    c.close();
                }
            }
        } catch (Exception ignored) {}

        try {
            PackageManager pm = ctx.getPackageManager();
            Intent launchIntent = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> resolved = pm.queryIntentActivities(launchIntent, 0);
            HashSet<String> seen = new HashSet<>();
            int u = 0;
            if (resolved != null) {
                for (ResolveInfo ri : resolved) {
                    if (ri == null || ri.activityInfo == null || ri.activityInfo.packageName == null) continue;
                    if (!seen.add(ri.activityInfo.packageName)) continue;
                    ApplicationInfo ai = ri.activityInfo.applicationInfo;
                    if (ai != null && (ai.flags & ApplicationInfo.FLAG_SYSTEM) == 0) u++;
                }
            }
            s.appCount = u;
        } catch (Exception ignored) {}

        s.other = Math.max(0L, s.used - s.photos - s.videos - s.audio - s.docs);
        return s;
    }

    private static long[] queryMediaSum(ContentResolver cr, Uri uri) {
        long cnt = 0L, sum = 0L;
        Cursor c = null;
        try {
            c = cr.query(uri, new String[]{ MediaStore.MediaColumns.SIZE }, null, null, null);
            if (c != null) {
                while (c.moveToNext()) {
                    cnt++;
                    sum += Math.max(0L, c.getLong(0));
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) try { c.close(); } catch (Exception ignored) {}
        }
        return new long[]{ cnt, sum };
    }

    public static List<FileItem> loadGallery(Context ctx, String filter, int limit) {
        List<FileItem> out = new ArrayList<>();
        ContentResolver cr = ctx.getContentResolver();
        boolean wantImg = !"videos".equals(filter);
        boolean wantVid = !"photos".equals(filter);
        if (wantImg) {
            queryMediaList(cr, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, false, limit, out);
        }
        if (wantVid) {
            queryMediaList(cr, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, limit, out);
        }
        Collections.sort(out, new Comparator<FileItem>() {
            @Override public int compare(FileItem a, FileItem b) {
                return Long.compare(b.mtime, a.mtime);
            }
        });
        if (limit > 0 && out.size() > limit) {
            return new ArrayList<>(out.subList(0, limit));
        }
        return out;
    }

    private static String resolveRealCaseDir(String dirAbs, String sdRoot, Map<String, String[]> dirListingCache) {
        if (dirAbs == null || dirAbs.isEmpty()) return dirAbs;
        if (dirAbs.equalsIgnoreCase(sdRoot)) return sdRoot;
        String sdPrefix = sdRoot + "/";
        if (!dirAbs.toLowerCase(Locale.US).startsWith(sdPrefix.toLowerCase(Locale.US))) {
            return dirAbs;
        }
        String rel = dirAbs.substring(sdRoot.length());
        while (rel.startsWith("/")) rel = rel.substring(1);
        if (rel.isEmpty()) return sdRoot;
        String[] parts = rel.split("/");
        File cur = new File(sdRoot);
        for (String seg : parts) {
            if (seg == null || seg.isEmpty()) continue;
            String parentPath = cur.getAbsolutePath();
            String[] names = dirListingCache.get(parentPath);
            if (names == null) {
                names = cur.list();
                if (names == null) names = new String[0];
                dirListingCache.put(parentPath, names);
            }
            String matched = seg;
            for (String n : names) {
                if (n != null && n.equalsIgnoreCase(seg)) {
                    matched = n;
                    break;
                }
            }
            cur = new File(cur, matched);
        }
        return cur.getAbsolutePath();
    }

    private static class AlbumAccumLocal {
        String name;
        String path;
        File realDir;
        int count = 0;
        int videoCount = 0;
        long latestTime = 0L;
        String coverPath = "";
        boolean coverIsVideo = false;
        String videoCoverPath = "";
        long latestVideoTime = 0L;
    }

    public static List<AlbumItem> loadGalleryAlbums(Context ctx) {
        String sdRoot = Environment.getExternalStorageDirectory().getAbsolutePath();
        Map<String, AlbumAccumLocal> map = new LinkedHashMap<>();
        HashSet<String> seenFiles = new HashSet<>();
        Map<String, String[]> dirListingCache = new HashMap<>();
        ContentResolver cr = ctx.getContentResolver();
        Cursor c = null;
        try {
            String[] proj = {
                    MediaStore.Files.FileColumns.DATA,
                    MediaStore.Files.FileColumns.DATE_MODIFIED,
                    MediaStore.Files.FileColumns.MEDIA_TYPE
            };
            String sel = "(" + MediaStore.Files.FileColumns.MEDIA_TYPE + "=" + MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE
                    + " OR " + MediaStore.Files.FileColumns.MEDIA_TYPE + "=" + MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO + ")"
                    + " AND " + MediaStore.Files.FileColumns.SIZE + ">0";
            c = cr.query(MediaStore.Files.getContentUri("external"), proj, sel, null,
                    MediaStore.Files.FileColumns.DATE_MODIFIED + " DESC");
            if (c != null) {
                while (c.moveToNext()) {
                    String fp = c.getString(0);
                    if (fp == null || fp.isEmpty()) continue;
                    if (!seenFiles.add(fp.toLowerCase(Locale.US))) continue;
                    if (fp.contains("/.")) continue;
                    int slash = fp.lastIndexOf('/');
                    if (slash <= 0) continue;
                    String fn = fp.substring(slash + 1);
                    String fnLow = fn.toLowerCase(Locale.US);
                    if ("thumb.jpg".equals(fnLow) || fnLow.startsWith("albumart")) continue;

                    String dirAbs = fp.substring(0, slash);
                    String dirLow = dirAbs.toLowerCase(Locale.US);
                    if (dirLow.contains("/thumbnails") || dirLow.contains("/cache") || dirLow.contains("/stickers") || dirLow.contains("/.trash")) continue;
                    String dirName = dirAbs.substring(dirAbs.lastIndexOf('/') + 1);
                    String dnLow = dirName.toLowerCase(Locale.US);
                    if ("android".equals(dnLow) || "media".equals(dnLow)) continue;
                    if ("dcim".equals(dnLow)) continue;

                    int mt = c.getInt(2);
                    boolean isVid = (mt == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO);
                    long mtimeMs = c.getLong(1) * 1000L;

                    String dirKey = dirLow;
                    AlbumAccumLocal acc = map.get(dirKey);
                    if (acc == null) {
                        acc = new AlbumAccumLocal();
                        String realAbs = resolveRealCaseDir(dirAbs, sdRoot, dirListingCache);
                        acc.realDir = new File(realAbs);
                        acc.path = realAbs;
                        acc.name = realAbs.equalsIgnoreCase(sdRoot) ? "Internal Storage" : acc.realDir.getName();
                        map.put(dirKey, acc);
                    }
                    acc.count++;
                    String coverCandidate = acc.path + "/" + fn;
                    if (mtimeMs > acc.latestTime || acc.coverPath.isEmpty()) {
                        if (new File(acc.realDir, fn).exists() || new File(fp).exists()) {
                            acc.latestTime = mtimeMs;
                            acc.coverPath = coverCandidate;
                            acc.coverIsVideo = isVid;
                        }
                    }
                    if (isVid) {
                        acc.videoCount++;
                        if (mtimeMs > acc.latestVideoTime || acc.videoCoverPath.isEmpty()) {
                            if (new File(acc.realDir, fn).exists() || new File(fp).exists()) {
                                acc.latestVideoTime = mtimeMs;
                                acc.videoCoverPath = coverCandidate;
                            }
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) try { c.close(); } catch (Exception ignored) {}
        }

        List<AlbumItem> out = new ArrayList<>();
        for (AlbumAccumLocal acc : map.values()) {
            if (acc.realDir == null || !acc.realDir.exists() || !acc.realDir.isDirectory()) continue;
            File[] diskFiles = acc.realDir.listFiles();
            if (diskFiles != null) {
                int diskMediaCount = 0;
                int diskVideoCount = 0;
                for (File cf : diskFiles) {
                    if (cf == null || cf.isDirectory()) continue;
                    String fn = cf.getName();
                    if (fn == null || fn.startsWith(".")) continue;
                    String fnLow = fn.toLowerCase(Locale.US);
                    if ("thumb.jpg".equals(fnLow) || fnLow.startsWith("albumart")) continue;
                    String ext = extOf(fn);
                    boolean img = isImgExt(ext);
                    boolean vid = !img && isVidExt(ext);
                    if (img || vid) {
                        diskMediaCount++;
                        if (vid) diskVideoCount++;
                    }
                }
                acc.count = diskMediaCount;
                acc.videoCount = diskVideoCount;
            }
            if (acc.count <= 0) continue;
            if (acc.coverPath.isEmpty()) {
                File[] children = acc.realDir.listFiles();
                if (children != null) {
                    long bestTime = -1L;
                    for (File cf : children) {
                        if (!cf.isFile()) continue;
                        String fn = cf.getName();
                        if (fn.startsWith(".")) continue;
                        String fnLow = fn.toLowerCase(Locale.US);
                        if ("thumb.jpg".equals(fnLow) || fnLow.startsWith("albumart")) continue;
                        String ext = extOf(fn);
                        boolean img = isImgExt(ext);
                        boolean vid = !img && isVidExt(ext);
                        if ((img || vid) && cf.lastModified() > bestTime) {
                            bestTime = cf.lastModified();
                            acc.coverPath = acc.path + "/" + fn;
                            acc.latestTime = bestTime;
                            acc.coverIsVideo = vid;
                        }
                    }
                }
            }
            if (acc.coverPath.isEmpty()) continue;
            AlbumItem item = new AlbumItem();
            item.name = acc.name;
            item.path = acc.path;
            item.coverPath = acc.coverPath;
            item.coverIsVideo = acc.coverIsVideo;
            item.videoCoverPath = acc.videoCoverPath;
            item.latestTime = acc.latestTime;
            item.latestVideoTime = acc.latestVideoTime;
            item.count = acc.count;
            item.videoCount = acc.videoCount;
            out.add(item);
        }

        Collections.sort(out, new Comparator<AlbumItem>() {
            @Override public int compare(AlbumItem a, AlbumItem b) {
                return Long.compare(b.latestTime, a.latestTime);
            }
        });
        return out;
    }

    private static void queryMediaList(ContentResolver cr, Uri uri, boolean isVid, int limit, List<FileItem> out) {
        Cursor c = null;
        try {
            c = cr.query(uri,
                    new String[]{
                            MediaStore.MediaColumns.DISPLAY_NAME,
                            MediaStore.MediaColumns.DATA,
                            MediaStore.MediaColumns.SIZE,
                            MediaStore.MediaColumns.DATE_MODIFIED
                    },
                    null, null, MediaStore.MediaColumns.DATE_MODIFIED + " DESC");
            if (c != null) {
                int n = 0;
                while (c.moveToNext() && (limit <= 0 || n < limit)) {
                    String path = c.getString(1);
                    if (path == null || path.isEmpty()) continue;
                    String name = c.getString(0);
                    if (name == null || name.isEmpty()) name = new File(path).getName();
                    FileItem it = new FileItem();
                    it.name = name;
                    it.path = path;
                    it.size = Math.max(0L, c.getLong(2));
                    it.mtime = c.getLong(3) * 1000L;
                    it.ext = extOf(name);
                    it.isVideo = isVid;
                    it.isImage = !isVid;
                    out.add(it);
                    n++;
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) try { c.close(); } catch (Exception ignored) {}
        }
    }

    private static boolean isDocCategoryExt(String e) {
        return ".pdf".equals(e) || ".doc".equals(e) || ".docx".equals(e)
                || ".xls".equals(e) || ".xlsx".equals(e) || ".csv".equals(e)
                || ".ppt".equals(e) || ".pptx".equals(e)
                || ".xml".equals(e) || ".json".equals(e) || ".txt".equals(e)
                || ".zip".equals(e) || ".rar".equals(e) || ".7z".equals(e);
    }

    public static List<FileItem> loadDocuments(Context ctx, String subFilter) {
        List<FileItem> out = new ArrayList<>();
        ContentResolver cr = ctx.getContentResolver();
        Cursor c = null;
        try {
            c = cr.query(MediaStore.Files.getContentUri("external"),
                    new String[]{
                            MediaStore.Files.FileColumns.DATA,
                            MediaStore.Files.FileColumns.SIZE,
                            MediaStore.Files.FileColumns.DATE_MODIFIED
                    },
                    MediaStore.Files.FileColumns.SIZE + " > 0",
                    null,
                    MediaStore.Files.FileColumns.DATE_MODIFIED + " DESC");
            if (c != null) {
                while (c.moveToNext() && out.size() < 500) {
                    String path = c.getString(0);
                    if (path == null || path.isEmpty()) continue;
                    if (path.contains("/Android/data/") || path.contains("/Android/obb/")) continue;
                    String name = new File(path).getName();
                    String e = extOf(name);
                    boolean match = false;
                    if ("all".equals(subFilter)) {
                        match = isDocCategoryExt(e) || isAudExt(e);
                    } else if ("pdf".equals(subFilter)) {
                        match = ".pdf".equals(e);
                    } else if ("word".equals(subFilter)) {
                        match = ".doc".equals(e) || ".docx".equals(e) || ".txt".equals(e);
                    } else if ("excel".equals(subFilter)) {
                        match = ".xls".equals(e) || ".xlsx".equals(e) || ".csv".equals(e);
                    } else if ("xml".equals(subFilter)) {
                        match = ".xml".equals(e) || ".json".equals(e);
                    } else if ("audio".equals(subFilter)) {
                        match = isAudExt(e);
                    } else if ("zip".equals(subFilter)) {
                        match = ".zip".equals(e) || ".rar".equals(e) || ".7z".equals(e);
                    }
                    if (!match) continue;
                    FileItem it = new FileItem();
                    it.name = name;
                    it.path = path;
                    it.size = Math.max(0L, c.getLong(1));
                    it.mtime = c.getLong(2) * 1000L;
                    it.ext = e;
                    it.isAudio = isAudExt(e);
                    out.add(it);
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) try { c.close(); } catch (Exception ignored) {}
        }
        return out;
    }

    public static List<FileItem> loadDirectory(File dir) {
        List<FileItem> out = new ArrayList<>();
        if (dir == null || !dir.exists() || !dir.isDirectory()) return out;
        File[] files = dir.listFiles();
        if (files == null) return out;
        for (File f : files) {
            if (f.getName().startsWith(".")) continue;
            FileItem it = new FileItem();
            it.name = f.getName();
            it.path = f.getAbsolutePath();
            it.isDir = f.isDirectory();
            it.mtime = f.lastModified();
            if (it.isDir) {
                try {
                    File[] kids = f.listFiles();
                    int cTotal = 0, cDirs = 0, cPhotos = 0, cVideos = 0, cAudio = 0;
                    if (kids != null) {
                        for (File ch : kids) {
                            if (ch == null) continue;
                            String cn = ch.getName();
                            if (cn == null || cn.startsWith(".")) continue;
                            cTotal++;
                            if (ch.isDirectory()) {
                                cDirs++;
                            } else {
                                String ce = extOf(cn);
                                if (isImgExt(ce)) cPhotos++;
                                else if (isVidExt(ce)) cVideos++;
                                else if (isAudExt(ce)) cAudio++;
                            }
                        }
                    }
                    it.itemCount = cTotal;
                    it.dirCount = cDirs;
                    it.photoCount = cPhotos;
                    it.videoCount = cVideos;
                    it.audioCount = cAudio;
                } catch (Exception e) {
                    it.itemCount = 0;
                }
            } else {
                it.size = f.length();
                it.ext = extOf(it.name);
                it.isImage = isImgExt(it.ext);
                it.isVideo = isVidExt(it.ext);
                it.isAudio = isAudExt(it.ext);
            }
            out.add(it);
        }
        return out;
    }

    public static List<FileItem> loadAlbumDirectoryMedia(File dir) {
        List<FileItem> out = new ArrayList<>();
        if (dir == null || !dir.exists() || !dir.isDirectory()) return out;
        File[] files = dir.listFiles();
        if (files == null) return out;
        for (File f : files) {
            if (f == null || f.isDirectory()) continue;
            String name = f.getName();
            if (name == null || name.startsWith(".")) continue;
            String low = name.toLowerCase(Locale.US);
            if ("thumb.jpg".equals(low) || low.startsWith("albumart")) continue;
            String ext = extOf(name);
            boolean img = isImgExt(ext);
            boolean vid = !img && isVidExt(ext);
            if (!img && !vid) continue;
            FileItem it = new FileItem();
            it.name = name;
            it.path = f.getAbsolutePath();
            it.isDir = false;
            it.mtime = f.lastModified();
            it.size = f.length();
            it.ext = ext;
            it.isImage = img;
            it.isVideo = vid;
            out.add(it);
        }
        Collections.sort(out, new Comparator<FileItem>() {
            @Override public int compare(FileItem a, FileItem b) {
                return Long.compare(b.mtime, a.mtime);
            }
        });
        return out;
    }

    public static List<FileItem> loadApps(Context ctx, boolean userOnly) {
        List<FileItem> out = new ArrayList<>();
        try {
            PackageManager pm = ctx.getPackageManager();
            Intent launchIntent = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> resolved = pm.queryIntentActivities(launchIntent, 0);
            HashSet<String> seen = new HashSet<>();
            if (resolved != null) {
                for (ResolveInfo ri : resolved) {
                    if (ri == null || ri.activityInfo == null || ri.activityInfo.packageName == null) continue;
                    String pkg = ri.activityInfo.packageName;
                    if (!seen.add(pkg)) continue;
                    PackageInfo pi;
                    try {
                        pi = pm.getPackageInfo(pkg, 0);
                    } catch (Exception ignored) {
                        continue;
                    }
                    ApplicationInfo ai = pi.applicationInfo;
                    if (ai == null) continue;
                    boolean isSys = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                    if (userOnly && isSys) continue;
                    FileItem it = new FileItem();
                    CharSequence lbl = pm.getApplicationLabel(ai);
                    it.name = lbl != null ? lbl.toString() : pi.packageName;
                    it.pkgName = pi.packageName;
                    it.appVersion = pi.versionName != null ? ("v" + pi.versionName) : "";
                    it.path = ai.sourceDir != null ? ai.sourceDir : "";
                    it.size = (!it.path.isEmpty()) ? new File(it.path).length() : 0L;
                    it.mtime = pi.lastUpdateTime > 0 ? pi.lastUpdateTime : pi.firstInstallTime;
                    it.isSystemApp = isSys;
                    it.ext = ".apk";
                    out.add(it);
                }
            }
        } catch (Exception ignored) {}
        return out;
    }

    public static CleanerResult scanCleaner() {
        CleanerResult res = new CleanerResult();
        File root = Environment.getExternalStorageDirectory();
        try {
            StatFs sf = new StatFs(root.getPath());
            res.totalBytes = roundAndroidStorageTotal(sf.getTotalBytes());
            res.freeBytes = sf.getAvailableBytes();
            res.usedBytes = Math.max(0L, res.totalBytes - res.freeBytes);
        } catch (Exception ignored) {}

        Map<Long, List<File>> bySize = new HashMap<>();
        List<FileItem> allCollected = new ArrayList<>();
        ArrayDeque<File> q = new ArrayDeque<>();
        q.add(root);
        int dirsVisited = 0;
        int filesSeen = 0;

        while (!q.isEmpty() && dirsVisited < 3500 && filesSeen < 35000) {
            File dir = q.poll();
            dirsVisited++;
            File[] list = dir.listFiles();
            if (list == null) continue;
            for (File f : list) {
                String fn = f.getName();
                if (fn == null || fn.startsWith(".")) continue;
                String low = fn.toLowerCase(Locale.US);
                if (f.isDirectory()) {
                    if ("android".equals(low)) {
                        File mediaDir = new File(f, "media");
                        if (mediaDir.exists() && mediaDir.isDirectory()) q.add(mediaDir);
                    } else if (!"cache".equals(low) && !"thumbnails".equals(low) && !"lost.dir".equals(low) && !".trash".equals(low)) {
                        q.add(f);
                    }
                } else if (f.isFile()) {
                    long sz = f.length();
                    if (sz <= 0L) continue;
                    filesSeen++;
                    String e = extOf(fn);
                    boolean isImg = isImgExt(e);
                    boolean isVid = !isImg && isVidExt(e);
                    String cat = getCleanerCat(fn, isImg, isVid);
                    res.scannedTotalBytes += sz;
                    if ("video".equals(cat)) { res.videoBytes += sz; res.videoCount++; }
                    else if ("image".equals(cat)) { res.imageBytes += sz; res.imageCount++; }
                    else if ("audio".equals(cat)) { res.audioBytes += sz; res.audioCount++; }
                    else if ("doc".equals(cat)) { res.docBytes += sz; res.docCount++; }
                    else if ("app".equals(cat)) { res.appBytes += sz; res.appCount++; }
                    else { res.miscBytes += sz; res.miscCount++; }

                    if (sz >= 10240L) {
                        FileItem it = toFileItem(f);
                        it.cleanerCat = cat;
                        allCollected.add(it);
                        if (".apk".equals(e)) {
                            res.apkFiles.add(it);
                            res.apkBytes += sz;
                        }
                        if (sz >= 25L * 1024L * 1024L) {
                            res.largeFiles.add(it);
                            res.largeBytes += sz;
                        }
                        List<File> bucket = bySize.get(sz);
                        if (bucket == null) {
                            bucket = new ArrayList<>(2);
                            bySize.put(sz, bucket);
                        }
                        bucket.add(f);
                    }
                }
            }
        }

        res.systemBytes = Math.max(0L, res.usedBytes - res.scannedTotalBytes);

        for (Map.Entry<Long, List<File>> ent : bySize.entrySet()) {
            if (res.duplicateGroupCount >= 600) break;
            List<File> grp = ent.getValue();
            if (grp.size() < 2) continue;
            Map<String, List<File>> byHash = new HashMap<>();
            for (File f : grp) {
                String h = fastPartialHash(f);
                if (h == null) continue;
                List<File> bucket = byHash.get(h);
                if (bucket == null) {
                    bucket = new ArrayList<>();
                    byHash.put(h, bucket);
                }
                bucket.add(f);
            }
            for (Map.Entry<String, List<File>> he : byHash.entrySet()) {
                List<File> partialDups = he.getValue();
                if (partialDups.size() < 2) continue;
                Map<String, List<File>> byFull = new HashMap<>();
                for (File f : partialDups) {
                    String fh = fullSha256(f);
                    if (fh == null) continue;
                    List<File> fb = byFull.get(fh);
                    if (fb == null) { fb = new ArrayList<>(); byFull.put(fh, fb); }
                    fb.add(f);
                }
                for (Map.Entry<String, List<File>> fe : byFull.entrySet()) {
                    List<File> dups = fe.getValue();
                    if (dups.size() < 2) continue;
                    res.duplicateGroupCount++;
                    Collections.sort(dups, new Comparator<File>() {
                        @Override public int compare(File a, File b) {
                            return Long.compare(a.lastModified(), b.lastModified());
                        }
                    });
                    for (int i = 1; i < dups.size(); i++) {
                        File f = dups.get(i);
                        FileItem it = toFileItem(f);
                        it.dupGroupKey = fe.getKey();
                        it.cleanerCat = getCleanerCat(it.name, it.isImage, it.isVideo);
                        res.duplicateExtras.add(it);
                        res.duplicateBytes += it.size;
                    }
                }
            }
        }

        Comparator<FileItem> bySizeDesc = new Comparator<FileItem>() {
            @Override public int compare(FileItem a, FileItem b) {
                return Long.compare(b.size, a.size);
            }
        };
        Collections.sort(allCollected, bySizeDesc);
        if (allCollected.size() > 3000) {
            res.allFiles.addAll(allCollected.subList(0, 3000));
        } else {
            res.allFiles.addAll(allCollected);
        }
        Collections.sort(res.duplicateExtras, bySizeDesc);
        Collections.sort(res.largeFiles, bySizeDesc);
        Collections.sort(res.apkFiles, bySizeDesc);
        return res;
    }

    private static FileItem toFileItem(File f) {
        FileItem it = new FileItem();
        it.name = f.getName();
        it.path = f.getAbsolutePath();
        it.size = f.length();
        it.mtime = f.lastModified();
        it.ext = extOf(it.name);
        it.isImage = isImgExt(it.ext);
        it.isVideo = isVidExt(it.ext);
        it.isAudio = isAudExt(it.ext);
        return it;
    }

    private static String fullSha256(File f) {
        java.io.FileInputStream fis = null;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            fis = new java.io.FileInputStream(f);
            byte[] buf = new byte[65536];
            int n;
            while ((n = fis.read(buf)) > 0) md.update(buf, 0, n);
            byte[] dig = md.digest();
            StringBuilder sb = new StringBuilder(64);
            for (byte b : dig) sb.append(String.format(Locale.US, "%02x", b & 0xff));
            return sb.toString();
        } catch (Exception e) {
            return null;
        } finally {
            if (fis != null) try { fis.close(); } catch (Exception ignored) {}
        }
    }

    private static String fastPartialHash(File f) {
        RandomAccessFile raf = null;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            long len = f.length();
            raf = new RandomAccessFile(f, "r");
            byte[] buf = new byte[32768];
            int r1 = raf.read(buf);
            if (r1 > 0) md.update(buf, 0, r1);
            if (len > 65536L) {
                raf.seek(len - 32768L);
                int r2 = raf.read(buf);
                if (r2 > 0) md.update(buf, 0, r2);
            }
            byte[] dig = md.digest();
            StringBuilder sb = new StringBuilder(16);
            for (int i = 0; i < 8; i++) sb.append(String.format(Locale.US, "%02x", dig[i] & 0xff));
            return sb.toString();
        } catch (Exception e) {
            return null;
        } finally {
            if (raf != null) try { raf.close(); } catch (Exception ignored) {}
        }
    }

    public static Bitmap decodeThumb(String path, boolean isVideo, int reqSizePx) {
        if (path == null || path.isEmpty()) return null;
        try {
            if (isVideo) {
                return ThumbnailUtils.createVideoThumbnail(path, MediaStore.Images.Thumbnails.MINI_KIND);
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path, opts);
            int w = opts.outWidth, h = opts.outHeight;
            if (w <= 0 || h <= 0) return null;
            int sample = 1;
            while ((w / sample) > reqSizePx * 2 && (h / sample) > reqSizePx * 2) sample *= 2;
            BitmapFactory.Options dec = new BitmapFactory.Options();
            dec.inSampleSize = sample;
            dec.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeFile(path, dec);
        } catch (Exception e) {
            return null;
        }
    }

    // ==================== REMOTE PC FILE BROWSER ENGINE (LAN + 4G CLOUD) ====================

    private static String[] getPcCandidates(Context ctx) {
        SharedPreferences prefs = ctx.getSharedPreferences("talqa_phone", Context.MODE_PRIVATE);
        String active = TalqaLinkManager.getActivePcBaseUrl(ctx);
        String host = prefs.getString("pc_host", "").trim();
        int port = prefs.getInt("pc_port", 8780);
        String lan = host.isEmpty() ? "" : ("http://" + host + ":" + port);
        String rem = prefs.getString("remote_url", "").trim();
        if (rem.endsWith("/")) rem = rem.substring(0, rem.length() - 1);
        java.util.LinkedHashSet<String> set = new java.util.LinkedHashSet<>();
        if (active != null && !active.isEmpty()) set.add(active);
        if (!lan.isEmpty()) set.add(lan);
        if (!rem.isEmpty()) set.add(rem);
        return set.toArray(new String[0]);
    }

    private static RemoteRendezvous.HttpResp pcRequest(Context ctx, String method, String pathAndQuery, String contentType, byte[] body, int readTimeoutMs) {
        SharedPreferences prefs = ctx.getSharedPreferences("talqa_phone", Context.MODE_PRIVATE);
        String token = prefs.getString("token", "");
        String edgeIp = prefs.getString("remote_edge_ip", "");
        String[] cands = getPcCandidates(ctx);
        for (String base : cands) {
            if (base == null || base.isEmpty()) continue;
            try {
                boolean isRem = base.startsWith("https://");
                RemoteRendezvous.HttpResp r = RemoteRendezvous.httpRequestWithDnsFallback(
                        method, base + pathAndQuery, isRem ? edgeIp : "", token,
                        contentType, body, isRem ? 4500 : 1400, readTimeoutMs);
                if (r.code >= 200 && r.code < 400) {
                    return r;
                }
            } catch (Exception ignored) {}
        }
        // Fallback: discover fresh Cloud tunnel via textdb.dev / HiveMQ!
        if (token != null && !token.isEmpty()) {
            RemoteRendezvous.Endpoint ep = RemoteRendezvous.discoverLatestEndpoint(token, false);
            if (ep != null && ep.url != null && ep.url.startsWith("https://")) {
                String fresh = ep.url.endsWith("/") ? ep.url.substring(0, ep.url.length() - 1) : ep.url;
                String fip = ep.edgeIp != null ? ep.edgeIp : "";
                prefs.edit().putString("remote_url", fresh).putString("remote_edge_ip", fip).apply();
                try {
                    return RemoteRendezvous.httpRequestWithDnsFallback(
                            method, fresh + pathAndQuery, fip, token,
                            contentType, body, 5000, readTimeoutMs);
                } catch (Exception ignored) {}
            }
        }
        return null;
    }

    public static PcRootsResult fetchPcRoots(Context ctx) {
        PcRootsResult out = new PcRootsResult();
        SharedPreferences prefs = ctx.getSharedPreferences("talqa_phone", Context.MODE_PRIVATE);
        out.pcName = prefs.getString("pc_name", "PC");
        String active = TalqaLinkManager.getActivePcBaseUrl(ctx);
        out.baseUrl = active != null ? active : "";
        out.isCloud = out.baseUrl.startsWith("https://");

        RemoteRendezvous.HttpResp r = pcRequest(ctx, "GET", "/api/pc-files/roots", null, null, 6000);
        if (r == null || r.code != 200 || r.body == null) return out;
        try {
            JSONObject j = new JSONObject(new String(r.body, StandardCharsets.UTF_8));
            if (!j.optBoolean("ok", false)) return out;
            out.ok = true;
            String nm = j.optString("pcName", "");
            if (!nm.isEmpty()) out.pcName = nm;
            JSONArray qa = j.optJSONArray("quick");
            if (qa != null) {
                for (int i = 0; i < qa.length(); i++) {
                    JSONObject o = qa.getJSONObject(i);
                    PcQuickFolder qf = new PcQuickFolder();
                    qf.id = o.optString("id", "");
                    qf.name = o.optString("name", "");
                    qf.icon = o.optString("icon", "folder");
                    qf.path = o.optString("path", "");
                    qf.count = o.optInt("count", -1);
                    out.quick.add(qf);
                }
            }
            JSONArray da = j.optJSONArray("drives");
            if (da != null) {
                for (int i = 0; i < da.length(); i++) {
                    JSONObject o = da.getJSONObject(i);
                    PcDrive d = new PcDrive();
                    d.letter = o.optString("letter", "C");
                    d.name = o.optString("name", d.letter + ":");
                    d.path = o.optString("path", d.letter + ":\\");
                    d.total = o.optLong("total", 0L);
                    d.free = o.optLong("free", 0L);
                    d.used = o.optLong("used", 0L);
                    out.drives.add(d);
                }
            }
        } catch (Exception ignored) {}
        return out;
    }

    public static PcListResult fetchPcList(Context ctx, String pcPath) {
        PcListResult out = new PcListResult();
        try {
            String q = "/api/pc-files/list?path=" + URLEncoder.encode(pcPath != null ? pcPath : "", "UTF-8");
            RemoteRendezvous.HttpResp r = pcRequest(ctx, "GET", q, null, null, 8000);
            if (r == null || r.body == null) {
                out.error = "PC unreachable";
                return out;
            }
            JSONObject j = new JSONObject(new String(r.body, StandardCharsets.UTF_8));
            out.ok = j.optBoolean("ok", false);
            out.path = j.optString("path", pcPath);
            out.parent = j.optString("parent", "");
            out.error = j.optString("error", "");
            JSONArray arr = j.optJSONArray("items");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.getJSONObject(i);
                    FileItem it = new FileItem();
                    it.name = o.optString("name", "");
                    it.path = o.optString("path", "");
                    it.isDir = o.optBoolean("isDir", false);
                    it.size = o.optLong("size", 0L);
                    it.mtime = o.optLong("mtime", 0L);
                    it.ext = o.optString("ext", "");
                    it.itemCount = o.optInt("itemCount", -1);
                    it.isPc = true;
                    it.isImage = isImgExt(it.ext);
                    it.isVideo = isVidExt(it.ext);
                    it.isAudio = isAudExt(it.ext);
                    out.items.add(it);
                }
            }
        } catch (Exception e) {
            out.error = e.getMessage();
        }
        return out;
    }

    public static File downloadPcFile(Context ctx, String pcPath, String fileName) {
        try {
            String q = "/api/pc-files/download?path=" + URLEncoder.encode(pcPath, "UTF-8");
            File dlDir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "TalqaPhone");
            if (!dlDir.exists()) dlDir.mkdirs();
            String safeName = (fileName != null && !fileName.isEmpty()) ? fileName.replaceAll("[/\\\\:*?\"<>|]", "_") : ("pc_file_" + System.currentTimeMillis());
            File dest = new File(dlDir, safeName);
            SharedPreferences prefs = ctx.getSharedPreferences("talqa_phone", Context.MODE_PRIVATE);
            String token = prefs.getString("token", "");
            for (String base : getPcCandidates(ctx)) {
                if (base == null || base.isEmpty()) continue;
                boolean isRem = base.startsWith("https://");
                long total = -1;
                boolean supportsRange = false;
                java.net.HttpURLConnection hConn = null;
                try {
                    hConn = (java.net.HttpURLConnection) new java.net.URL(base + q).openConnection();
                    hConn.setRequestMethod("HEAD");
                    hConn.setConnectTimeout(isRem ? 6000 : 1500);
                    hConn.setReadTimeout(8000);
                    if (!token.isEmpty()) hConn.setRequestProperty("X-Talqa-Token", token);
                    if (hConn.getResponseCode() == 200) {
                        String cl = hConn.getHeaderField("Content-Length");
                        if (cl != null) total = Long.parseLong(cl.trim());
                        String ar = hConn.getHeaderField("Accept-Ranges");
                        supportsRange = (ar != null && ar.toLowerCase(Locale.US).contains("bytes"));
                    }
                } catch (Exception ignored) {
                } finally {
                    if (hConn != null) try { hConn.disconnect(); } catch (Exception ignored) {}
                }

                if (total >= 1024L * 1024L && supportsRange) {
                    if (downloadPcFileParallel(ctx, base + q, token, isRem, total, dest)) {
                        MediaScannerConnection.scanFile(ctx, new String[]{dest.getAbsolutePath()}, null, null);
                        return dest;
                    }
                }

                java.net.HttpURLConnection conn = null;
                try {
                    conn = (java.net.HttpURLConnection) new java.net.URL(base + q).openConnection();
                    conn.setRequestMethod("GET");
                    conn.setConnectTimeout(isRem ? 5000 : 1500);
                    conn.setReadTimeout(60000);
                    if (!token.isEmpty()) conn.setRequestProperty("X-Talqa-Token", token);
                    int code = conn.getResponseCode();
                    if (code == 200) {
                        java.io.InputStream in = conn.getInputStream();
                        FileOutputStream fos = new FileOutputStream(dest);
                        try {
                            byte[] buf = new byte[65536];
                            int n;
                            while ((n = in.read(buf)) != -1) fos.write(buf, 0, n);
                            fos.flush();
                        } finally {
                            try { fos.close(); } catch (Exception ignored) {}
                            try { in.close(); } catch (Exception ignored) {}
                        }
                        MediaScannerConnection.scanFile(ctx, new String[]{dest.getAbsolutePath()}, null, null);
                        return dest;
                    }
                } catch (Exception ignored) {
                } finally {
                    if (conn != null) try { conn.disconnect(); } catch (Exception ignored) {}
                }
            }
            RemoteRendezvous.HttpResp r = pcRequest(ctx, "GET", q, null, null, 60000);
            if (r == null || r.code != 200 || r.body == null) return null;
            FileOutputStream fos = new FileOutputStream(dest);
            try {
                fos.write(r.body);
                fos.flush();
            } finally {
                fos.close();
            }
            MediaScannerConnection.scanFile(ctx, new String[]{dest.getAbsolutePath()}, null, null);
            return dest;
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean downloadPcFileParallel(Context ctx, final String fullUrl, final String token, final boolean isRem, final long total, File dest) {
        final int blockSize = 1024 * 1024;
        final int numBlocks = (int) ((total + blockSize - 1) / blockSize);
        File part = new File(dest.getParentFile(), "." + dest.getName() + ".part");
        if (part.exists()) part.delete();
        RandomAccessFile raf = null;
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(4, numBlocks));
        try {
            raf = new RandomAccessFile(part, "rw");
            final FileChannel ch = raf.getChannel();
            final AtomicInteger nextBlock = new AtomicInteger(0);
            final AtomicBoolean aborted = new AtomicBoolean(false);
            List<Future<Boolean>> futures = new ArrayList<>();
            int workers = Math.min(4, numBlocks);
            for (int w = 0; w < workers; w++) {
                futures.add(pool.submit(new java.util.concurrent.Callable<Boolean>() {
                    @Override
                    public Boolean call() {
                        byte[] buf = new byte[65536];
                        while (!aborted.get()) {
                            int idx = nextBlock.getAndIncrement();
                            if (idx >= numBlocks) return true;
                            long start = (long) idx * blockSize;
                            long end = Math.min(total - 1, start + blockSize - 1);
                            long expected = (end - start) + 1;
                            boolean ok = false;
                            for (int attempt = 0; attempt < 5 && !aborted.get(); attempt++) {
                                java.net.HttpURLConnection conn = null;
                                try {
                                    conn = (java.net.HttpURLConnection) new java.net.URL(fullUrl).openConnection();
                                    conn.setRequestMethod("GET");
                                    conn.setConnectTimeout(isRem ? 6000 : 2000);
                                    conn.setReadTimeout(isRem ? 35000 : 30000);
                                    conn.setRequestProperty("Range", "bytes=" + start + "-" + end);
                                    if (!token.isEmpty()) conn.setRequestProperty("X-Talqa-Token", token);
                                    if (conn.getResponseCode() == 206) {
                                        InputStream in = conn.getInputStream();
                                        long pos = start;
                                        long got = 0;
                                        int n;
                                        while ((n = in.read(buf)) != -1) {
                                            ByteBuffer bb = ByteBuffer.wrap(buf, 0, n);
                                            synchronized (ch) {
                                                while (bb.hasRemaining()) pos += ch.write(bb, pos);
                                            }
                                            got += n;
                                        }
                                        try { in.close(); } catch (Exception ignored) {}
                                        if (got == expected) {
                                            ok = true;
                                            break;
                                        }
                                    }
                                } catch (Exception ignored) {
                                } finally {
                                    if (conn != null) try { conn.disconnect(); } catch (Exception ignored) {}
                                }
                                try { Thread.sleep(300L * (attempt + 1)); } catch (InterruptedException ignored) { break; }
                            }
                            if (!ok) {
                                aborted.set(true);
                                return false;
                            }
                        }
                        return true;
                    }
                }));
            }
            boolean allOk = true;
            for (Future<Boolean> f : futures) {
                if (!Boolean.TRUE.equals(f.get())) allOk = false;
            }
            try { raf.close(); } catch (Exception ignored) {}
            raf = null;
            if (allOk && part.exists() && part.length() == total) {
                if (dest.exists()) dest.delete();
                return part.renameTo(dest);
            }
        } catch (Exception ignored) {
        } finally {
            pool.shutdownNow();
            if (raf != null) try { raf.close(); } catch (Exception ignored) {}
            if (part.exists()) try { part.delete(); } catch (Exception ignored) {}
        }
        return false;
    }

    public static boolean uploadFileToPc(Context ctx, File localFile, String targetPcDir) {
        if (localFile == null || !localFile.exists() || !localFile.isFile()) return false;
        return uploadFileToPc(ctx, localFile, localFile.getName(), targetPcDir);
    }

    public static boolean uploadFileToPc(Context ctx, File localFile, String uploadName, String targetPcDir) {
        if (localFile == null || !localFile.exists() || !localFile.isFile()) return false;
        String finalName = (uploadName != null && !uploadName.isEmpty()) ? uploadName : localFile.getName();
        try {
            String encName = URLEncoder.encode(finalName, "UTF-8");
            String dirQ = (targetPcDir != null && !targetPcDir.isEmpty()) ? ("&dir=" + URLEncoder.encode(targetPcDir, "UTF-8")) : "";
            String q = "/api/pc-files/upload?name=" + encName + dirQ;
            SharedPreferences prefs = ctx.getSharedPreferences("talqa_phone", Context.MODE_PRIVATE);
            String token = prefs.getString("token", "");
            String[] cands = getPcCandidates(ctx);
            File cloudCopy = null;
            try {
                for (String base : cands) {
                    if (base == null || base.isEmpty()) continue;
                    boolean isRem = base.startsWith("https://");
                    File sendFile = localFile;
                    if (isRem) {
                        if (cloudCopy == null) cloudCopy = SmartMediaCompressor.prepareFastCloudCopy(ctx, localFile);
                        sendFile = (cloudCopy != null && cloudCopy.exists()) ? cloudCopy : localFile;
                    }
                    long len = sendFile.length();
                    if (len >= 1024L * 1024L) {
                        int chunkRes = uploadFileToPcChunked(base, token, isRem, sendFile, encName, dirQ, len);
                        if (chunkRes == 1) return true;
                        if (chunkRes == 0) continue; // Failed hard on this candidate, try next
                        // chunkRes == -1 -> 404 unsupported on older PC server, fall through to legacy
                    }
                    java.net.HttpURLConnection conn = null;
                    try {
                        conn = (java.net.HttpURLConnection) new java.net.URL(base + q).openConnection();
                        conn.setRequestMethod("POST");
                        conn.setDoOutput(true);
                        conn.setConnectTimeout(isRem ? 7000 : 1500);
                        conn.setReadTimeout(isRem ? 300000 : 120000);
                        if (!token.isEmpty()) conn.setRequestProperty("X-Talqa-Token", token);
                        conn.setRequestProperty("Content-Type", "application/octet-stream");
                        if (len >= 0 && len <= Integer.MAX_VALUE) conn.setFixedLengthStreamingMode((int) len);
                        else conn.setChunkedStreamingMode(262144);
                        java.io.OutputStream os = conn.getOutputStream();
                        java.io.FileInputStream fis = new java.io.FileInputStream(sendFile);
                        try {
                            byte[] buf = new byte[262144];
                            int n;
                            while ((n = fis.read(buf)) != -1) os.write(buf, 0, n);
                            os.flush();
                        } finally {
                            try { fis.close(); } catch (Exception ignored) {}
                            try { os.close(); } catch (Exception ignored) {}
                        }
                        int code = conn.getResponseCode();
                        if (code == 200) return true;
                    } catch (Exception ignored) {
                    } finally {
                        if (conn != null) try { conn.disconnect(); } catch (Exception ignored) {}
                    }
                }
                File fallbackFile = (cloudCopy != null && cloudCopy.exists()) ? cloudCopy : localFile;
                if (fallbackFile.length() <= 16L * 1024L * 1024L) {
                    byte[] data = readFileBytes(fallbackFile);
                    return uploadBytesToPc(ctx, data, finalName, targetPcDir);
                }
                return false;
            } finally {
                if (cloudCopy != null && cloudCopy != localFile) {
                    try { cloudCopy.delete(); } catch (Exception ignored) {}
                }
            }
        } catch (Exception e) {
            return false;
        }
    }

    // Returns 1 = ok, 0 = failed, -1 = 404 unsupported (fallback to legacy)
    private static int uploadFileToPcChunked(final String base, final String token, final boolean isRem, File sendFile, String encName, final String dirQ, final long total) {
        final String uploadId = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        final int blockSize = 1024 * 1024;
        final int numBlocks = (int) ((total + blockSize - 1) / blockSize);
        RandomAccessFile raf = null;
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(4, numBlocks));
        final AtomicBoolean unsupported = new AtomicBoolean(false);
        try {
            raf = new RandomAccessFile(sendFile, "r");
            final FileChannel ch = raf.getChannel();
            final AtomicInteger nextBlock = new AtomicInteger(0);
            final AtomicBoolean aborted = new AtomicBoolean(false);
            List<Future<Boolean>> futures = new ArrayList<>();
            int workers = Math.min(4, numBlocks);
            for (int w = 0; w < workers; w++) {
                futures.add(pool.submit(new java.util.concurrent.Callable<Boolean>() {
                    @Override
                    public Boolean call() {
                        while (!aborted.get()) {
                            int idx = nextBlock.getAndIncrement();
                            if (idx >= numBlocks) return true;
                            long start = (long) idx * blockSize;
                            int len = (int) Math.min(blockSize, total - start);
                            byte[] slice = new byte[len];
                            try {
                                ByteBuffer bb = ByteBuffer.wrap(slice);
                                long pos = start;
                                synchronized (ch) {
                                    while (bb.hasRemaining()) {
                                        int rd = ch.read(bb, pos);
                                        if (rd < 0) break;
                                        pos += rd;
                                    }
                                }
                            } catch (Exception e) {
                                aborted.set(true);
                                return false;
                            }
                            boolean ok = false;
                            String chunkUrl = base + "/api/pc-files/upload-chunk?id=" + uploadId + "&offset=" + start + "&total=" + total + dirQ;
                            for (int attempt = 0; attempt < 5 && !aborted.get(); attempt++) {
                                java.net.HttpURLConnection conn = null;
                                try {
                                    conn = (java.net.HttpURLConnection) new java.net.URL(chunkUrl).openConnection();
                                    conn.setRequestMethod("POST");
                                    conn.setDoOutput(true);
                                    conn.setConnectTimeout(isRem ? 6000 : 2000);
                                    conn.setReadTimeout(isRem ? 35000 : 30000);
                                    if (!token.isEmpty()) conn.setRequestProperty("X-Talqa-Token", token);
                                    conn.setRequestProperty("Content-Type", "application/octet-stream");
                                    conn.setFixedLengthStreamingMode(len);
                                    java.io.OutputStream os = conn.getOutputStream();
                                    os.write(slice);
                                    os.flush();
                                    os.close();
                                    int code = conn.getResponseCode();
                                    if (code == 404) {
                                        unsupported.set(true);
                                        aborted.set(true);
                                        return false;
                                    }
                                    if (code >= 200 && code < 300) {
                                        ok = true;
                                        break;
                                    }
                                } catch (Exception ignored) {
                                } finally {
                                    if (conn != null) try { conn.disconnect(); } catch (Exception ignored) {}
                                }
                                try { Thread.sleep(300L * (attempt + 1)); } catch (InterruptedException ignored) { break; }
                            }
                            if (!ok) {
                                aborted.set(true);
                                return false;
                            }
                        }
                        return true;
                    }
                }));
            }
            boolean allOk = true;
            for (Future<Boolean> f : futures) {
                if (!Boolean.TRUE.equals(f.get())) allOk = false;
            }
            try { raf.close(); } catch (Exception ignored) {}
            raf = null;
            if (unsupported.get()) return -1;
            if (allOk) {
                String commitUrl = base + "/api/pc-files/upload-commit?id=" + uploadId + "&name=" + encName + "&total=" + total + dirQ;
                for (int a = 0; a < 3; a++) {
                    java.net.HttpURLConnection cConn = null;
                    try {
                        cConn = (java.net.HttpURLConnection) new java.net.URL(commitUrl).openConnection();
                        cConn.setRequestMethod("POST");
                        cConn.setDoOutput(true);
                        cConn.setConnectTimeout(isRem ? 6000 : 2000);
                        cConn.setReadTimeout(30000);
                        if (!token.isEmpty()) cConn.setRequestProperty("X-Talqa-Token", token);
                        cConn.setFixedLengthStreamingMode(0);
                        cConn.getOutputStream().close();
                        if (cConn.getResponseCode() == 200) return 1;
                    } catch (Exception ignored) {
                    } finally {
                        if (cConn != null) try { cConn.disconnect(); } catch (Exception ignored) {}
                    }
                    try { Thread.sleep(350); } catch (InterruptedException ignored) { break; }
                }
            }
        } catch (Exception ignored) {
        } finally {
            pool.shutdownNow();
            if (raf != null) try { raf.close(); } catch (Exception ignored) {}
        }
        try {
            java.net.HttpURLConnection aConn = (java.net.HttpURLConnection) new java.net.URL(base + "/api/pc-files/upload-abort?id=" + uploadId + dirQ).openConnection();
            aConn.setRequestMethod("POST");
            aConn.setConnectTimeout(3000);
            aConn.setReadTimeout(5000);
            if (!token.isEmpty()) aConn.setRequestProperty("X-Talqa-Token", token);
            aConn.getResponseCode();
            aConn.disconnect();
        } catch (Exception ignored) {}
        return 0;
    }

    public static boolean uploadBytesToPc(Context ctx, byte[] data, String fileName, String targetPcDir) {
        if (data == null) return false;
        try {
            String q = "/api/pc-files/upload?name=" + URLEncoder.encode(fileName, "UTF-8");
            if (targetPcDir != null && !targetPcDir.isEmpty()) {
                q += "&dir=" + URLEncoder.encode(targetPcDir, "UTF-8");
            }
            RemoteRendezvous.HttpResp r = pcRequest(ctx, "POST", q, "application/octet-stream", data, 60000);
            return r != null && r.code == 200;
        } catch (Exception e) {
            return false;
        }
    }

    public static JSONObject pcPostJsonObj(Context ctx, String path, String jsonBody) {
        try {
            byte[] body = jsonBody.getBytes(StandardCharsets.UTF_8);
            RemoteRendezvous.HttpResp r = pcRequest(ctx, "POST", path, "application/json; charset=utf-8", body, 10000);
            if (r != null && r.code == 200 && r.body != null && r.body.length > 0) {
                return new JSONObject(new String(r.body, StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {}
        return null;
    }

    public static boolean pcPostJson(Context ctx, String path, String jsonBody) {
        try {
            byte[] body = jsonBody.getBytes(StandardCharsets.UTF_8);
            RemoteRendezvous.HttpResp r = pcRequest(ctx, "POST", path, "application/json; charset=utf-8", body, 10000);
            return r != null && r.code == 200;
        } catch (Exception e) {
            return false;
        }
    }

    public static class PcWindow {
        public String hwnd = "";
        public int pid = 0;
        public String proc = "";
        public String title = "";
        public boolean active = false;
        public boolean minimized = false;
        public int tabIdx = -1;
        public boolean isTab() { return tabIdx >= 0; }
    }

    public static class PcAppShortcut {
        public String name = "";
        public String target = "";
        public String icon = "apps";
        public boolean isShortcut = false;
    }

    public static List<PcWindow> fetchPcWindows(Context ctx) {
        List<PcWindow> out = new ArrayList<>();
        RemoteRendezvous.HttpResp r = pcRequest(ctx, "GET", "/api/pc-files/windows", null, null, 6000);
        if (r == null || r.code != 200 || r.body == null) return out;
        try {
            JSONObject j = new JSONObject(new String(r.body, StandardCharsets.UTF_8));
            JSONArray arr = j.optJSONArray("windows");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.getJSONObject(i);
                    PcWindow w = new PcWindow();
                    w.hwnd = o.optString("hwnd", "");
                    w.pid = o.optInt("pid", 0);
                    w.proc = o.optString("proc", "");
                    w.title = o.optString("title", "");
                    w.active = o.optBoolean("active", false);
                    w.minimized = o.optBoolean("minimized", false);
                    w.tabIdx = o.optInt("tabIdx", -1);
                    if (!w.hwnd.isEmpty() && !w.title.isEmpty()) out.add(w);
                }
            }
        } catch (Exception ignored) {}
        return out;
    }

    public static Bitmap fetchPcWindowIcon(Context ctx, int pid, String proc) {
        String q = "/api/pc-files/win-icon?pid=" + pid + "&proc=" + Uri.encode(proc == null ? "" : proc);
        RemoteRendezvous.HttpResp r = pcRequest(ctx, "GET", q, null, null, 5000);
        if (r != null && r.code == 200 && r.body != null && r.body.length > 0) {
            try {
                return BitmapFactory.decodeByteArray(r.body, 0, r.body.length);
            } catch (Exception ignored) {}
        }
        return null;
    }

    public static boolean pcWindowAction(Context ctx, String hwnd, String action) {
        return pcWindowAction(ctx, hwnd, action, -1);
    }

    public static boolean pcWindowAction(Context ctx, String hwnd, String action, int tabIdx) {
        try {
            JSONObject j = new JSONObject();
            j.put("hwnd", hwnd);
            j.put("action", action);
            if (tabIdx >= 0) j.put("tabIdx", tabIdx);
            return pcPostJson(ctx, "/api/pc-files/window-action", j.toString());
        } catch (Exception e) {
            return false;
        }
    }

    public static List<PcAppShortcut> fetchPcApps(Context ctx) {
        List<PcAppShortcut> out = new ArrayList<>();
        RemoteRendezvous.HttpResp r = pcRequest(ctx, "GET", "/api/pc-files/apps", null, null, 6000);
        if (r == null || r.code != 200 || r.body == null) return out;
        try {
            JSONObject j = new JSONObject(new String(r.body, StandardCharsets.UTF_8));
            JSONArray arr = j.optJSONArray("apps");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.getJSONObject(i);
                    PcAppShortcut a = new PcAppShortcut();
                    a.name = o.optString("name", "");
                    a.target = o.optString("target", "");
                    a.icon = o.optString("icon", "apps");
                    a.isShortcut = o.optBoolean("isShortcut", false);
                    if (!a.name.isEmpty() && !a.target.isEmpty()) out.add(a);
                }
            }
        } catch (Exception ignored) {}
        return out;
    }

    public static boolean launchPcApp(Context ctx, String target) {
        if (target == null || target.isEmpty()) return false;
        try {
            JSONObject j = new JSONObject();
            if (target.contains(":\\") || target.startsWith("\\\\")) {
                j.put("path", target);
                return pcPostJson(ctx, "/api/pc-files/open", j.toString());
            } else {
                j.put("target", target);
                return pcPostJson(ctx, "/api/pc-remote/open", j.toString());
            }
        } catch (Exception e) {
            return false;
        }
    }

    public static Bitmap fetchPcThumb(Context ctx, String pcPath, int maxPx) {
        if (pcPath == null || pcPath.isEmpty()) return null;
        try {
            String q = "/api/pc-files/thumb?path=" + URLEncoder.encode(pcPath, "UTF-8") + "&w=" + maxPx;
            RemoteRendezvous.HttpResp r = pcRequest(ctx, "GET", q, null, null, 12000);
            if (r == null || r.code != 200 || r.body == null || r.body.length == 0) return null;
            return BitmapFactory.decodeByteArray(r.body, 0, r.body.length);
        } catch (Exception e) {
            return null;
        }
    }

    public static class AgyConversation {
        public String id = "";
        public String title = "";
        public String appTag = "";
        public String preview = "";
        public long updatedAt = 0L;
        public boolean active = false;
    }

    public static class AgyMessage {
        public int stepId = 0;
        public String role = "assistant";
        public String text = "";
        public String ts = "";
    }

    public static class AgyMessagesResult {
        public boolean ok = false;
        public boolean isThinking = false;
        public String liveStatus = "";
        public String activeModelLabel = "";
        public long contextUsed = 0L;
        public long contextMax = 1000000L;
        public int contextPct = 0;
        public String conversationId = "";
        public final List<AgyMessage> messages = new ArrayList<>();
    }

    public static class AgyModelPopupResult {
        public boolean ok = false;
        public int x = 0, y = 0, w = 460, h = 540;
        public Bitmap image = null;
    }

    public static List<AgyConversation> fetchAgyConversations(Context ctx) {
        List<AgyConversation> out = new ArrayList<>();
        RemoteRendezvous.HttpResp r = pcRequest(ctx, "GET", "/api/pc-agy/conversations", null, null, 6000);
        if (r == null || r.code != 200 || r.body == null) return out;
        try {
            JSONObject j = new JSONObject(new String(r.body, StandardCharsets.UTF_8));
            JSONArray arr = j.optJSONArray("conversations");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.getJSONObject(i);
                    AgyConversation c = new AgyConversation();
                    c.id = o.optString("id", "");
                    c.title = o.optString("title", "");
                    c.appTag = o.optString("appTag", "");
                    c.preview = o.optString("preview", "");
                    c.updatedAt = o.optLong("updatedAt", 0L);
                    c.active = o.optBoolean("active", false);
                    if (!c.id.isEmpty()) out.add(c);
                }
            }
        } catch (Exception ignored) {}
        return out;
    }

    public static AgyMessagesResult fetchAgyMessages(Context ctx, String convId, int limit) {
        AgyMessagesResult out = new AgyMessagesResult();
        try {
            String q = "/api/pc-agy/messages?limit=" + limit;
            if (convId != null && !convId.isEmpty()) {
                q += "&id=" + URLEncoder.encode(convId, "UTF-8");
            }
            RemoteRendezvous.HttpResp r = pcRequest(ctx, "GET", q, null, null, 8000);
            if (r == null || r.code != 200 || r.body == null) return out;
            JSONObject j = new JSONObject(new String(r.body, StandardCharsets.UTF_8));
            out.ok = j.optBoolean("ok", false);
            out.isThinking = j.optBoolean("isThinking", false);
            out.liveStatus = j.optString("liveStatus", "");
            out.activeModelLabel = j.optString("activeModelLabel", "");
            out.contextUsed = j.optLong("contextUsed", 0L);
            out.contextMax = j.optLong("contextMax", 1000000L);
            out.contextPct = j.optInt("contextPct", 0);
            out.conversationId = j.optString("conversationId", "");
            JSONArray arr = j.optJSONArray("messages");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.getJSONObject(i);
                    AgyMessage m = new AgyMessage();
                    m.stepId = o.optInt("id", i);
                    m.role = o.optString("role", "assistant");
                    m.text = o.optString("text", "");
                    m.ts = o.optString("ts", "");
                    if (!m.text.isEmpty()) out.messages.add(m);
                }
            }
        } catch (Exception ignored) {}
        return out;
    }

    public static boolean sendAgyMessage(Context ctx, String text) {
        if (text == null || text.trim().isEmpty()) return false;
        try {
            JSONObject j = new JSONObject();
            j.put("text", text.trim());
            return pcPostJson(ctx, "/api/pc-agy/send", j.toString());
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean sendAgyImage(Context ctx, byte[] imgBytes, String fileName, String caption) {
        if (imgBytes == null || imgBytes.length < 100) return false;
        try {
            String nm = fileName != null && !fileName.isEmpty() ? fileName : "photo.jpg";
            String cap = caption != null ? caption.trim() : "";
            String q = "/api/pc-agy/send-image?name=" + URLEncoder.encode(nm, "UTF-8")
                    + "&caption=" + URLEncoder.encode(cap, "UTF-8");
            RemoteRendezvous.HttpResp r = pcRequest(ctx, "POST", q, "image/jpeg", imgBytes, 20000);
            if (r == null || r.code != 200 || r.body == null) return false;
            JSONObject j = new JSONObject(new String(r.body, StandardCharsets.UTF_8));
            return j.optBoolean("ok", false);
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean sendAgyAction(Context ctx, String action) {
        if (action == null || action.trim().isEmpty()) return false;
        try {
            JSONObject j = new JSONObject();
            j.put("action", action.trim());
            return pcPostJson(ctx, "/api/pc-agy/action", j.toString());
        } catch (Exception e) {
            return false;
        }
    }

    private static AgyModelPopupResult parseModelPopupResp(RemoteRendezvous.HttpResp r) {
        AgyModelPopupResult out = new AgyModelPopupResult();
        if (r == null || r.code != 200 || r.body == null) return out;
        try {
            JSONObject j = new JSONObject(new String(r.body, StandardCharsets.UTF_8));
            if (!j.optBoolean("ok", false)) return out;
            String b64 = j.optString("image", "");
            if (b64.isEmpty()) return out;
            byte[] raw = android.util.Base64.decode(b64, android.util.Base64.DEFAULT);
            Bitmap bmp = BitmapFactory.decodeByteArray(raw, 0, raw.length);
            if (bmp == null) return out;
            out.ok = true;
            out.x = j.optInt("x", 0);
            out.y = j.optInt("y", 0);
            out.w = j.optInt("w", 460);
            out.h = j.optInt("h", 540);
            out.image = bmp;
        } catch (Exception ignored) {}
        return out;
    }

    public static AgyModelPopupResult fetchAgyModelPopup(Context ctx) {
        RemoteRendezvous.HttpResp r = pcRequest(ctx, "POST", "/api/pc-agy/model-popup", "application/json", "{}".getBytes(StandardCharsets.UTF_8), 8000);
        return parseModelPopupResp(r);
    }

    public static AgyModelPopupResult tapAgyModelPopup(Context ctx, int screenX, int screenY) {
        try {
            JSONObject j = new JSONObject();
            j.put("x", screenX);
            j.put("y", screenY);
            RemoteRendezvous.HttpResp r = pcRequest(ctx, "POST", "/api/pc-agy/model-tap", "application/json", j.toString().getBytes(StandardCharsets.UTF_8), 8000);
            return parseModelPopupResp(r);
        } catch (Exception e) {
            return new AgyModelPopupResult();
        }
    }

    public static AgyModelPopupResult scrollAgyModelPopup(Context ctx, int screenX, int screenY, int delta) {
        try {
            JSONObject j = new JSONObject();
            j.put("x", screenX);
            j.put("y", screenY);
            j.put("delta", delta);
            RemoteRendezvous.HttpResp r = pcRequest(ctx, "POST", "/api/pc-agy/model-scroll", "application/json", j.toString().getBytes(StandardCharsets.UTF_8), 6000);
            return parseModelPopupResp(r);
        } catch (Exception e) {
            return new AgyModelPopupResult();
        }
    }

    public static boolean closeAgyModelPopup(Context ctx) {
        return pcPostJson(ctx, "/api/pc-agy/model-close", "{}");
    }

    public static byte[] readStreamBytes(InputStream is) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(32768);
        byte[] buf = new byte[16384];
        int rd;
        while ((rd = is.read(buf)) > 0) baos.write(buf, 0, rd);
        return baos.toByteArray();
    }

    public static byte[] readFileBytes(File f) throws Exception {
        FileInputStream fis = new FileInputStream(f);
        try {
            return readStreamBytes(fis);
        } finally {
            fis.close();
        }
    }
}
