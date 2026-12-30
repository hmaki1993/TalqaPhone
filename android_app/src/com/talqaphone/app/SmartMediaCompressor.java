package com.talqaphone.app;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.database.ContentObserver;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.media.ExifInterface;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.media.MediaMuxer;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLExt;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.Log;
import android.view.Surface;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 100% On-Device Smart Media Auto-Compressor (Zero PC required).
 * - Visually lossless Balanced mode (2560px JPEG 84% photos, 1080p HW H.264 videos, audio passthrough)
 * - Max Save mode (1920px JPEG 76% photos, 720p HW H.264 videos)
 * - Smart anti-recompression guard (EXIF software tag + persistent processed registry + bitrate check)
 * - Safe atomic file replacement preserving gallery timestamps & orientation
 */
public class SmartMediaCompressor {
    private static final String TAG = "TalqaCompress";
    private static final String PREFS = "talqa_compress";
    public static final int MODE_BALANCED = 0;
    public static final int MODE_MAX_SAVE = 1;

    private static final ExecutorService compressExec = Executors.newSingleThreadExecutor();
    private static final Handler mainHandler = new Handler(Looper.getMainLooper());
    private static final Set<String> inFlightPaths = Collections.synchronizedSet(new HashSet<String>());

    private static volatile boolean watcherRegistered = false;
    private static ContentObserver imgObserver = null;
    private static ContentObserver vidObserver = null;
    private static volatile boolean batchRunning = false;
    private static volatile boolean batchCancelRequested = false;

    private static Runnable pendingImgScan = null;
    private static Runnable pendingVidScan = null;

    public static class CompressStats {
        public long totalSavedBytes;
        public int photosCompressed;
        public int videosCompressed;
        public boolean autoPhotos;
        public boolean autoVideos;
        public int qualityMode;
    }

    public static class ScanSummary {
        public int photoCount;
        public int videoCount;
        public long totalPhotoBytes;
        public long totalVideoBytes;
        public final List<File> photos = new ArrayList<>();
        public final List<File> videos = new ArrayList<>();
    }

    public interface BatchListener {
        void onProgress(int done, int total, String currentName, long sessionSavedBytes);
        void onFinished(int compressedCount, long sessionSavedBytes, boolean cancelled);
    }

    public static CompressStats getStats(Context ctx) {
        SharedPreferences p = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        CompressStats s = new CompressStats();
        s.totalSavedBytes = p.getLong("total_saved", 0L);
        s.photosCompressed = p.getInt("photos_done", 0);
        s.videosCompressed = p.getInt("videos_done", 0);
        s.autoPhotos = p.getBoolean("auto_photos", true);
        s.autoVideos = p.getBoolean("auto_videos", true);
        s.qualityMode = p.getInt("quality_mode", MODE_BALANCED);
        return s;
    }

    public static void setAutoPhotos(Context ctx, boolean on) {
        ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean("auto_photos", on).apply();
        if (on) ensureAutoWatcher(ctx);
    }

    public static void setAutoVideos(Context ctx, boolean on) {
        ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean("auto_videos", on).apply();
        if (on) ensureAutoWatcher(ctx);
    }

    public static void setQualityMode(Context ctx, int mode) {
        ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putInt("quality_mode", mode == MODE_MAX_SAVE ? MODE_MAX_SAVE : MODE_BALANCED).apply();
    }

    public static boolean isBatchRunning() {
        return batchRunning;
    }

    public static void cancelBatch() {
        batchCancelRequested = true;
    }

    // ==================== AUTO MEDIASTORE WATCHER ====================

    public static synchronized void ensureAutoWatcher(Context ctx) {
        if (watcherRegistered) return;
        final Context appCtx = ctx.getApplicationContext();
        try {
            ContentResolver cr = appCtx.getContentResolver();
            imgObserver = new ContentObserver(mainHandler) {
                @Override public void onChange(boolean selfChange, Uri uri) {
                    scheduleAutoCheck(appCtx, false);
                }
            };
            vidObserver = new ContentObserver(mainHandler) {
                @Override public void onChange(boolean selfChange, Uri uri) {
                    scheduleAutoCheck(appCtx, true);
                }
            };
            cr.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, imgObserver);
            cr.registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, vidObserver);
            watcherRegistered = true;
            Log.i(TAG, "Auto-compress MediaStore watchers active");
        } catch (Exception e) {
            Log.w(TAG, "Watcher register failed: " + e.getMessage());
        }
    }

    public static synchronized void stopAutoWatcher(Context ctx) {
        if (!watcherRegistered) return;
        try {
            ContentResolver cr = ctx.getApplicationContext().getContentResolver();
            if (imgObserver != null) cr.unregisterContentObserver(imgObserver);
            if (vidObserver != null) cr.unregisterContentObserver(vidObserver);
        } catch (Exception ignored) {}
        imgObserver = null;
        vidObserver = null;
        watcherRegistered = false;
    }

    private static void scheduleAutoCheck(final Context appCtx, final boolean isVideo) {
        CompressStats st = getStats(appCtx);
        if (isVideo && !st.autoVideos) return;
        if (!isVideo && !st.autoPhotos) return;

        if (isVideo) {
            if (pendingVidScan != null) mainHandler.removeCallbacks(pendingVidScan);
            pendingVidScan = new Runnable() {
                @Override public void run() {
                    compressExec.execute(new Runnable() {
                        @Override public void run() { checkRecentNewMedia(appCtx, true); }
                    });
                }
            };
            mainHandler.postDelayed(pendingVidScan, 6500L);
        } else {
            if (pendingImgScan != null) mainHandler.removeCallbacks(pendingImgScan);
            pendingImgScan = new Runnable() {
                @Override public void run() {
                    compressExec.execute(new Runnable() {
                        @Override public void run() { checkRecentNewMedia(appCtx, false); }
                    });
                }
            };
            mainHandler.postDelayed(pendingImgScan, 2800L);
        }
    }

    private static boolean isBatterySafeForAutoVideo(Context ctx) {
        try {
            Intent bi = ctx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (bi == null) return true;
            int status = bi.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
            boolean charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL;
            if (charging) return true;
            int level = bi.getIntExtra(BatteryManager.EXTRA_LEVEL, 100);
            int scale = bi.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            int pct = scale > 0 ? (level * 100) / scale : 100;
            return pct >= 15;
        } catch (Exception e) {
            return true;
        }
    }

    private static void checkRecentNewMedia(Context ctx, boolean isVideo) {
        CompressStats st = getStats(ctx);
        if (isVideo && (!st.autoVideos || !isBatterySafeForAutoVideo(ctx))) return;
        if (!isVideo && !st.autoPhotos) return;
        if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) return;

        Uri uri = isVideo ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI : MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        long cutoffSec = (System.currentTimeMillis() / 1000L) - 180L;
        String[] proj = new String[]{ MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_ADDED };
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(uri, proj,
                    MediaStore.MediaColumns.DATE_ADDED + " >= ?",
                    new String[]{ String.valueOf(cutoffSec) },
                    MediaStore.MediaColumns.DATE_ADDED + " DESC");
            if (c == null) return;
            int count = 0;
            while (c.moveToNext() && count < 6) {
                String path = c.getString(0);
                if (path == null || path.isEmpty()) continue;
                File f = new File(path);
                if (!f.exists() || !f.isFile() || !f.canWrite()) continue;
                if (isPathExcluded(path)) continue;
                if (isAlreadyProcessed(ctx, f)) continue;
                // Wait until file is no longer being written
                if (System.currentTimeMillis() - f.lastModified() < (isVideo ? 3500L : 1500L)) continue;
                count++;
                if (isVideo) {
                    compressVideoFile(ctx, f, st.qualityMode);
                } else {
                    compressImageFile(ctx, f, st.qualityMode);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "checkRecentNewMedia err: " + e.getMessage());
        } finally {
            if (c != null) try { c.close(); } catch (Exception ignored) {}
        }
    }

    private static boolean isPathExcluded(String path) {
        String low = path.toLowerCase(Locale.US);
        if (low.contains("/.talqa_tmp_") || low.contains("/android/data/") || low.contains("/.thumbnails/")) return true;
        String name = new File(path).getName().toLowerCase(Locale.US);
        return name.startsWith(".") || name.contains(".trashed");
    }

    // ==================== PROCESSED REGISTRY (NEVER DOUBLE-COMPRESS) ====================

    private static String fileSignature(File f) {
        return f.getAbsolutePath() + "|" + f.length();
    }

    private static boolean isAlreadyProcessed(Context ctx, File f) {
        SharedPreferences p = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        Set<String> set = p.getStringSet("done_sigs", null);
        return set != null && set.contains(fileSignature(f));
    }

    private static void markProcessed(Context ctx, File f) {
        SharedPreferences p = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        Set<String> old = p.getStringSet("done_sigs", null);
        Set<String> next = old != null ? new HashSet<>(old) : new HashSet<String>();
        if (next.size() > 4000) {
            java.util.Iterator<String> it = next.iterator();
            int drop = next.size() - 3000;
            while (it.hasNext() && drop-- > 0) {
                it.next();
                it.remove();
            }
        }
        next.add(fileSignature(f));
        p.edit().putStringSet("done_sigs", next).apply();
    }

    private static void recordSavings(Context ctx, boolean isVideo, long savedBytes) {
        if (savedBytes <= 0) return;
        SharedPreferences p = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long tot = p.getLong("total_saved", 0L) + savedBytes;
        int ph = p.getInt("photos_done", 0) + (isVideo ? 0 : 1);
        int vd = p.getInt("videos_done", 0) + (isVideo ? 1 : 0);
        p.edit().putLong("total_saved", tot).putInt("photos_done", ph).putInt("videos_done", vd).apply();
    }

    // ==================== BATCH SCAN & COMPRESS ====================

    public static ScanSummary scanCompressibleMedia(Context ctx) {
        ScanSummary out = new ScanSummary();
        CompressStats st = getStats(ctx);
        long minPhoto = st.qualityMode == MODE_MAX_SAVE ? (140L * 1024L) : (220L * 1024L);
        long minVideo = st.qualityMode == MODE_MAX_SAVE ? (2500L * 1024L) : (4000L * 1024L);

        // Scan Photos
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    new String[]{ MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.SIZE },
                    MediaStore.MediaColumns.SIZE + " >= ?",
                    new String[]{ String.valueOf(minPhoto) },
                    MediaStore.MediaColumns.SIZE + " DESC");
            if (c != null) {
                while (c.moveToNext() && out.photos.size() < 400) {
                    String path = c.getString(0);
                    if (path == null || isPathExcluded(path)) continue;
                    String low = path.toLowerCase(Locale.US);
                    if (!(low.endsWith(".jpg") || low.endsWith(".jpeg") || low.endsWith(".png") || low.endsWith(".webp"))) continue;
                    File f = new File(path);
                    if (!f.exists() || !f.canWrite() || isAlreadyProcessed(ctx, f)) continue;
                    out.photos.add(f);
                    out.totalPhotoBytes += f.length();
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) try { c.close(); } catch (Exception ignored) {}
        }
        out.photoCount = out.photos.size();

        // Scan Videos
        c = null;
        try {
            c = ctx.getContentResolver().query(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    new String[]{ MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.SIZE },
                    MediaStore.MediaColumns.SIZE + " >= ?",
                    new String[]{ String.valueOf(minVideo) },
                    MediaStore.MediaColumns.SIZE + " DESC");
            if (c != null) {
                while (c.moveToNext() && out.videos.size() < 120) {
                    String path = c.getString(0);
                    if (path == null || isPathExcluded(path)) continue;
                    String low = path.toLowerCase(Locale.US);
                    if (!low.endsWith(".mp4")) continue;
                    File f = new File(path);
                    if (!f.exists() || !f.canWrite() || isAlreadyProcessed(ctx, f)) continue;
                    out.videos.add(f);
                    out.totalVideoBytes += f.length();
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) try { c.close(); } catch (Exception ignored) {}
        }
        out.videoCount = out.videos.size();
        return out;
    }

    public static void runBatchCompressAsync(final Context ctx, final boolean doPhotos, final boolean doVideos, final BatchListener listener) {
        if (batchRunning) return;
        batchRunning = true;
        batchCancelRequested = false;
        final Context appCtx = ctx.getApplicationContext();

        compressExec.execute(new Runnable() {
            @Override public void run() {
                int compressedCount = 0;
                long sessionSaved = 0L;
                try {
                    CompressStats st = getStats(appCtx);
                    ScanSummary scan = scanCompressibleMedia(appCtx);
                    final List<File> tasks = new ArrayList<>();
                    final List<Boolean> isVidList = new ArrayList<>();
                    if (doPhotos) {
                        for (File f : scan.photos) { tasks.add(f); isVidList.add(false); }
                    }
                    if (doVideos) {
                        for (File f : scan.videos) { tasks.add(f); isVidList.add(true); }
                    }
                    final int total = tasks.size();
                    for (int i = 0; i < total; i++) {
                        if (batchCancelRequested) break;
                        final File f = tasks.get(i);
                        final boolean isVid = isVidList.get(i);
                        final int curIdx = i;
                        final long curSaved = sessionSaved;
                        if (listener != null) {
                            mainHandler.post(new Runnable() {
                                @Override public void run() {
                                    listener.onProgress(curIdx, total, f.getName(), curSaved);
                                }
                            });
                        }
                        long saved = isVid ? compressVideoFile(appCtx, f, st.qualityMode) : compressImageFile(appCtx, f, st.qualityMode);
                        if (saved > 0) {
                            compressedCount++;
                            sessionSaved += saved;
                        }
                    }
                } finally {
                    final int finalCnt = compressedCount;
                    final long finalSaved = sessionSaved;
                    final boolean cancelled = batchCancelRequested;
                    batchRunning = false;
                    batchCancelRequested = false;
                    if (listener != null) {
                        mainHandler.post(new Runnable() {
                            @Override public void run() {
                                listener.onFinished(finalCnt, finalSaved, cancelled);
                            }
                        });
                    }
                }
            }
        });
    }

    // ==================== SMART PHOTO COMPRESSOR ====================

    public static long compressImageFile(Context ctx, File file, int mode) {
        if (file == null || !file.exists() || !file.isFile() || !file.canWrite()) return 0L;
        String path = file.getAbsolutePath();
        if (!inFlightPaths.add(path)) return 0L;
        File tmpFile = null;
        try {
            long origSize = file.length();
            long minSize = mode == MODE_MAX_SAVE ? (140L * 1024L) : (220L * 1024L);
            if (origSize < minSize) {
                markProcessed(ctx, file);
                return 0L;
            }
            String low = path.toLowerCase(Locale.US);
            boolean isJpeg = low.endsWith(".jpg") || low.endsWith(".jpeg");
            boolean isWebp = low.endsWith(".webp");
            if (!isJpeg && !isWebp) return 0L;

            int exifOrientation = ExifInterface.ORIENTATION_NORMAL;
            String dt = null, dtOrig = null, dtDig = null;
            if (isJpeg) {
                try {
                    ExifInterface ex = new ExifInterface(path);
                    String sw = ex.getAttribute(ExifInterface.TAG_SOFTWARE);
                    if (sw != null && sw.contains("TalqaSmart")) {
                        markProcessed(ctx, file);
                        return 0L;
                    }
                    exifOrientation = ex.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
                    dt = ex.getAttribute(ExifInterface.TAG_DATETIME);
                    dtOrig = ex.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL);
                    dtDig = ex.getAttribute(ExifInterface.TAG_DATETIME_DIGITIZED);
                } catch (Exception ignored) {}
            }

            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path, bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return 0L;

            int maxEdge = mode == MODE_MAX_SAVE ? 1920 : 2560;
            int quality = mode == MODE_MAX_SAVE ? 76 : 84;
            int longest = Math.max(bounds.outWidth, bounds.outHeight);
            int sample = 1;
            while (longest / (sample * 2) >= maxEdge) sample *= 2;

            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            Bitmap bmp = BitmapFactory.decodeFile(path, opts);
            if (bmp == null) return 0L;

            // Apply EXIF rotation cleanly
            bmp = applyExifRotation(bmp, exifOrientation);

            // Smooth resize if still larger than maxEdge
            int curW = bmp.getWidth(), curH = bmp.getHeight();
            int curMax = Math.max(curW, curH);
            if (curMax > maxEdge) {
                float sc = (float) maxEdge / (float) curMax;
                Bitmap scaled = Bitmap.createScaledBitmap(bmp, Math.max(2, Math.round(curW * sc)), Math.max(2, Math.round(curH * sc)), true);
                if (scaled != bmp) {
                    bmp.recycle();
                    bmp = scaled;
                }
            }

            File parent = file.getParentFile();
            if (parent == null) { bmp.recycle(); return 0L; }
            String ext = isWebp ? ".webp" : ".jpg";
            tmpFile = new File(parent, ".talqa_tmp_" + System.currentTimeMillis() + ext);
            FileOutputStream fos = new FileOutputStream(tmpFile);
            Bitmap.CompressFormat fmt = isWebp ? Bitmap.CompressFormat.WEBP : Bitmap.CompressFormat.JPEG;
            boolean ok = bmp.compress(fmt, quality, fos);
            fos.flush();
            fos.close();
            bmp.recycle();

            if (!ok || !tmpFile.exists() || tmpFile.length() < 8192L) {
                safeDelete(tmpFile);
                return 0L;
            }

            long newSize = tmpFile.length();
            if (newSize >= (long) (origSize * 0.85)) {
                // Not worth replacing (<15% savings) — keep original untouched
                safeDelete(tmpFile);
                markProcessed(ctx, file);
                return 0L;
            }

            if (isJpeg) {
                try {
                    ExifInterface exOut = new ExifInterface(tmpFile.getAbsolutePath());
                    exOut.setAttribute(ExifInterface.TAG_SOFTWARE, "TalqaSmart");
                    exOut.setAttribute(ExifInterface.TAG_ORIENTATION, String.valueOf(ExifInterface.ORIENTATION_NORMAL));
                    if (dt != null) exOut.setAttribute(ExifInterface.TAG_DATETIME, dt);
                    if (dtOrig != null) exOut.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, dtOrig);
                    if (dtDig != null) exOut.setAttribute(ExifInterface.TAG_DATETIME_DIGITIZED, dtDig);
                    exOut.saveAttributes();
                } catch (Exception ignored) {}
            }

            long origMtime = file.lastModified();
            if (atomicReplace(file, tmpFile, origMtime)) {
                tmpFile = null;
                long saved = Math.max(0L, origSize - file.length());
                markProcessed(ctx, file);
                recordSavings(ctx, false, saved);
                MediaScannerConnection.scanFile(ctx, new String[]{ file.getAbsolutePath() }, null, null);
                Log.i(TAG, "Photo compressed: " + file.getName() + " saved " + (saved / 1024) + " KB");
                return saved;
            }
            return 0L;
        } catch (Throwable t) {
            Log.w(TAG, "Photo compress err: " + t.getMessage());
            return 0L;
        } finally {
            safeDelete(tmpFile);
            inFlightPaths.remove(path);
        }
    }

    private static Bitmap applyExifRotation(Bitmap src, int orientation) {
        int deg = 0;
        if (orientation == ExifInterface.ORIENTATION_ROTATE_90) deg = 90;
        else if (orientation == ExifInterface.ORIENTATION_ROTATE_180) deg = 180;
        else if (orientation == ExifInterface.ORIENTATION_ROTATE_270) deg = 270;
        if (deg == 0) return src;
        try {
            Matrix m = new Matrix();
            m.postRotate(deg);
            Bitmap rot = Bitmap.createBitmap(src, 0, 0, src.getWidth(), src.getHeight(), m, true);
            if (rot != src) src.recycle();
            return rot;
        } catch (Throwable t) {
            return src;
        }
    }

    // ==================== SMART HARDWARE H.264 VIDEO COMPRESSOR ====================

    public static long compressVideoFile(Context ctx, File file, int mode) {
        if (file == null || !file.exists() || !file.isFile() || !file.canWrite()) return 0L;
        String path = file.getAbsolutePath();
        if (!path.toLowerCase(Locale.US).endsWith(".mp4")) return 0L;
        if (!inFlightPaths.add(path)) return 0L;
        File tmpFile = null;
        try {
            long origSize = file.length();
            long minSize = mode == MODE_MAX_SAVE ? (2500L * 1024L) : (4000L * 1024L);
            if (origSize < minSize) {
                markProcessed(ctx, file);
                return 0L;
            }

            MediaMetadataRetriever mmr = new MediaMetadataRetriever();
            int srcW = 0, srcH = 0, rotation = 0;
            long durationMs = 0L;
            try {
                mmr.setDataSource(path);
                srcW = parseIntSafe(mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
                srcH = parseIntSafe(mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
                rotation = parseIntSafe(mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION));
                durationMs = parseLongSafe(mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
            } finally {
                try { mmr.release(); } catch (Exception ignored) {}
            }

            if (srcW <= 0 || srcH <= 0 || durationMs < 1500L) {
                markProcessed(ctx, file);
                return 0L;
            }

            int maxDim = mode == MODE_MAX_SAVE ? 1280 : 1920;
            int outW = srcW, outH = srcH;
            int longest = Math.max(srcW, srcH);
            if (longest > maxDim) {
                float sc = (float) maxDim / (float) longest;
                outW = Math.round(srcW * sc);
                outH = Math.round(srcH * sc);
            }
            // Align to multiples of 16 for universal MediaTek/Qualcomm hardware encoder stability
            outW = Math.max(160, (outW / 16) * 16);
            outH = Math.max(160, (outH / 16) * 16);

            int targetBitrate;
            int outMax = Math.max(outW, outH);
            if (mode == MODE_MAX_SAVE) {
                targetBitrate = outMax >= 1200 ? 1_650_000 : (outMax >= 800 ? 1_150_000 : 850_000);
            } else {
                targetBitrate = outMax >= 1800 ? 3_800_000 : (outMax >= 1200 ? 2_200_000 : 1_250_000);
            }

            // Smart Bitrate Skip: if video is ALREADY tightly compressed, do NOT touch it!
            long currentTotalBps = (origSize * 8L * 1000L) / Math.max(1000L, durationMs);
            if (currentTotalBps <= (long) (targetBitrate * 1.28) && longest <= maxDim) {
                markProcessed(ctx, file);
                return 0L;
            }

            File parent = file.getParentFile();
            if (parent == null) return 0L;
            tmpFile = new File(parent, ".talqa_tmp_" + System.currentTimeMillis() + ".mp4");

            boolean transcoded = transcodeVideoHardware(path, tmpFile.getAbsolutePath(), outW, outH, targetBitrate, rotation);
            if (!transcoded || !tmpFile.exists() || tmpFile.length() < 32768L) {
                safeDelete(tmpFile);
                return 0L;
            }

            long newSize = tmpFile.length();
            if (newSize >= (long) (origSize * 0.82)) {
                // Saved < 18% — keep original
                safeDelete(tmpFile);
                markProcessed(ctx, file);
                return 0L;
            }

            long origMtime = file.lastModified();
            if (atomicReplace(file, tmpFile, origMtime)) {
                tmpFile = null;
                long saved = Math.max(0L, origSize - file.length());
                markProcessed(ctx, file);
                recordSavings(ctx, true, saved);
                MediaScannerConnection.scanFile(ctx, new String[]{ file.getAbsolutePath() }, null, null);
                Log.i(TAG, "Video compressed: " + file.getName() + " saved " + (saved / (1024 * 1024)) + " MB");
                return saved;
            }
            return 0L;
        } catch (Throwable t) {
            Log.w(TAG, "Video compress err: " + t.getMessage());
            return 0L;
        } finally {
            safeDelete(tmpFile);
            inFlightPaths.remove(path);
        }
    }

    private static boolean transcodeVideoHardware(String srcPath, String dstPath, int outW, int outH, int bitrate, int rotation) {
        MediaExtractor vExtractor = null;
        MediaExtractor aExtractor = null;
        MediaCodec decoder = null;
        MediaCodec encoder = null;
        MediaMuxer muxer = null;
        EglTranscodeSurface eglSurface = null;
        boolean muxerStarted = false;
        try {
            vExtractor = new MediaExtractor();
            vExtractor.setDataSource(srcPath);
            int videoTrack = -1;
            int audioTrack = -1;
            MediaFormat srcVideoFmt = null;
            MediaFormat srcAudioFmt = null;
            for (int i = 0; i < vExtractor.getTrackCount(); i++) {
                MediaFormat f = vExtractor.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("video/") && videoTrack < 0) {
                    videoTrack = i;
                    srcVideoFmt = f;
                } else if (mime != null && mime.startsWith("audio/") && audioTrack < 0) {
                    audioTrack = i;
                    srcAudioFmt = f;
                }
            }
            if (videoTrack < 0 || srcVideoFmt == null) return false;
            vExtractor.selectTrack(videoTrack);

            int fps = 30;
            if (srcVideoFmt.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                try { fps = Math.max(15, Math.min(60, srcVideoFmt.getInteger(MediaFormat.KEY_FRAME_RATE))); } catch (Exception ignored) {}
            }

            MediaFormat encFmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, outW, outH);
            encFmt.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            encFmt.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
            encFmt.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
            encFmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2);

            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            encoder.configure(encFmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            Surface encInputSurface = encoder.createInputSurface();
            encoder.start();

            eglSurface = new EglTranscodeSurface(encInputSurface, outW, outH);
            Surface decOutputSurface = eglSurface.getDecoderSurface();

            String decMime = srcVideoFmt.getString(MediaFormat.KEY_MIME);
            decoder = MediaCodec.createDecoderByType(decMime);
            decoder.configure(srcVideoFmt, decOutputSurface, null, 0);
            decoder.start();

            muxer = new MediaMuxer(dstPath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            if (rotation == 90 || rotation == 180 || rotation == 270) {
                muxer.setOrientationHint(rotation);
            }

            int muxVideoTrack = -1;
            int muxAudioTrack = -1;

            boolean inputDone = false;
            boolean decoderDone = false;
            boolean encoderDone = false;
            MediaCodec.BufferInfo decInfo = new MediaCodec.BufferInfo();
            MediaCodec.BufferInfo encInfo = new MediaCodec.BufferInfo();

            long lastProgressMs = System.currentTimeMillis();
            while (!encoderDone) {
                if (batchCancelRequested) return false;
                if (System.currentTimeMillis() - lastProgressMs > 15000L) {
                    throw new IOException("Video encoder stalled");
                }

                // 1) Feed decoder input
                if (!inputDone) {
                    int inIdx = decoder.dequeueInputBuffer(5000);
                    if (inIdx >= 0) {
                        ByteBuffer inBuf = decoder.getInputBuffer(inIdx);
                        int sampleSize = vExtractor.readSampleData(inBuf, 0);
                        if (sampleSize < 0) {
                            decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            long pts = vExtractor.getSampleTime();
                            decoder.queueInputBuffer(inIdx, 0, sampleSize, pts, 0);
                            vExtractor.advance();
                        }
                    }
                }

                // 2) Drain decoder -> render via OpenGL -> encoder input surface
                if (!decoderDone) {
                    int outIdx = decoder.dequeueOutputBuffer(decInfo, 5000);
                    if (outIdx >= 0) {
                        boolean doRender = decInfo.size > 0;
                        decoder.releaseOutputBuffer(outIdx, doRender);
                        if (doRender) {
                            if (eglSurface.awaitNewImage()) {
                                eglSurface.drawImage();
                                eglSurface.setPresentationTime(decInfo.presentationTimeUs * 1000L);
                                eglSurface.swapBuffers();
                            }
                        }
                        if ((decInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            decoderDone = true;
                            encoder.signalEndOfInputStream();
                        }
                    }
                }

                // 3) Drain encoder -> MediaMuxer
                while (true) {
                    int encIdx = encoder.dequeueOutputBuffer(encInfo, 2000);
                    if (encIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                        break;
                    } else if (encIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        if (!muxerStarted) {
                            muxVideoTrack = muxer.addTrack(encoder.getOutputFormat());
                            if (audioTrack >= 0 && srcAudioFmt != null) {
                                try {
                                    muxAudioTrack = muxer.addTrack(srcAudioFmt);
                                } catch (Exception e) {
                                    throw new IOException("Incompatible audio track", e);
                                }
                                if (muxAudioTrack < 0) {
                                    throw new IOException("Failed to add audio track");
                                }
                            }
                            muxer.start();
                            muxerStarted = true;
                            lastProgressMs = System.currentTimeMillis();
                        }
                    } else if (encIdx >= 0) {
                        ByteBuffer encoded = encoder.getOutputBuffer(encIdx);
                        if ((encInfo.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                            encInfo.size = 0;
                        }
                        if (encInfo.size > 0 && muxerStarted && encoded != null) {
                            encoded.position(encInfo.offset);
                            encoded.limit(encInfo.offset + encInfo.size);
                            muxer.writeSampleData(muxVideoTrack, encoded, encInfo);
                        }
                        encoder.releaseOutputBuffer(encIdx, false);
                        if ((encInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            encoderDone = true;
                            break;
                        }
                        lastProgressMs = System.currentTimeMillis();
                    }
                }
            }

            // 4) Direct Audio Passthrough (100% original audio quality, zero re-encoding!)
            if (muxerStarted && muxAudioTrack >= 0 && audioTrack >= 0) {
                aExtractor = new MediaExtractor();
                aExtractor.setDataSource(srcPath);
                aExtractor.selectTrack(audioTrack);
                ByteBuffer aBuf = ByteBuffer.allocate(256 * 1024);
                MediaCodec.BufferInfo aInfo = new MediaCodec.BufferInfo();
                while (!batchCancelRequested) {
                    int sz = aExtractor.readSampleData(aBuf, 0);
                    if (sz < 0) break;
                    aInfo.offset = 0;
                    aInfo.size = sz;
                    aInfo.presentationTimeUs = aExtractor.getSampleTime();
                    aInfo.flags = (aExtractor.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0 ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                    muxer.writeSampleData(muxAudioTrack, aBuf, aInfo);
                    aExtractor.advance();
                }
            }

            return muxerStarted && !batchCancelRequested;
        } catch (Throwable t) {
            Log.w(TAG, "transcodeVideoHardware failed: " + t.getMessage());
            return false;
        } finally {
            if (decoder != null) {
                try { decoder.stop(); } catch (Exception ignored) {}
                try { decoder.release(); } catch (Exception ignored) {}
            }
            if (encoder != null) {
                try { encoder.stop(); } catch (Exception ignored) {}
                try { encoder.release(); } catch (Exception ignored) {}
            }
            if (eglSurface != null) {
                try { eglSurface.release(); } catch (Exception ignored) {}
            }
            if (vExtractor != null) {
                try { vExtractor.release(); } catch (Exception ignored) {}
            }
            if (aExtractor != null) {
                try { aExtractor.release(); } catch (Exception ignored) {}
            }
            if (muxer != null) {
                try { if (muxerStarted) muxer.stop(); } catch (Exception ignored) {}
                try { muxer.release(); } catch (Exception ignored) {}
            }
        }
    }

    // Minimal EGL/GLES2 surface bridge for HW decoder -> HW encoder zero-copy frames
    private static class EglTranscodeSurface implements SurfaceTexture.OnFrameAvailableListener {
        private EGLDisplay eglDisplay = EGL14.EGL_NO_DISPLAY;
        private EGLContext eglContext = EGL14.EGL_NO_CONTEXT;
        private EGLSurface eglSurface = EGL14.EGL_NO_SURFACE;
        private SurfaceTexture surfaceTexture;
        private Surface decoderSurface;
        private final Object frameSync = new Object();
        private boolean frameAvailable = false;
        private int program = 0;
        private int textureId = 0;
        private int maPos, maTex, muMvp, muSt;
        private final float[] stMatrix = new float[16];
        private final float[] mvpMatrix = new float[16];
        private final FloatBuffer verts;
        private final int width, height;

        private static final float[] QUAD = {
                -1f, -1f, 0f, 0f, 0f,
                 1f, -1f, 0f, 1f, 0f,
                -1f,  1f, 0f, 0f, 1f,
                 1f,  1f, 0f, 1f, 1f
        };

        private static final String VS =
                "uniform mat4 uMVPMatrix;\n" +
                "uniform mat4 uSTMatrix;\n" +
                "attribute vec4 aPosition;\n" +
                "attribute vec4 aTextureCoord;\n" +
                "varying vec2 vTextureCoord;\n" +
                "void main() {\n" +
                "  gl_Position = uMVPMatrix * aPosition;\n" +
                "  vTextureCoord = (uSTMatrix * aTextureCoord).xy;\n" +
                "}\n";

        private static final String FS =
                "#extension GL_OES_EGL_image_external : require\n" +
                "precision mediump float;\n" +
                "varying vec2 vTextureCoord;\n" +
                "uniform samplerExternalOES sTexture;\n" +
                "void main() {\n" +
                "  gl_FragColor = texture2D(sTexture, vTextureCoord);\n" +
                "}\n";

        EglTranscodeSurface(Surface encSurface, int w, int h) {
            this.width = w;
            this.height = h;
            verts = ByteBuffer.allocateDirect(QUAD.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
            verts.put(QUAD).position(0);
            android.opengl.Matrix.setIdentityM(mvpMatrix, 0);

            eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
            int[] ver = new int[2];
            EGL14.eglInitialize(eglDisplay, ver, 0, ver, 1);
            int[] attribs = {
                    EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                    EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                    0x3142, 1, // EGL_RECORDABLE_ANDROID
                    EGL14.EGL_NONE
            };
            EGLConfig[] cfgs = new EGLConfig[1];
            int[] num = new int[1];
            EGL14.eglChooseConfig(eglDisplay, attribs, 0, cfgs, 0, 1, num, 0);
            int[] ctxAttribs = { EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE };
            eglContext = EGL14.eglCreateContext(eglDisplay, cfgs[0], EGL14.EGL_NO_CONTEXT, ctxAttribs, 0);
            int[] surfAttribs = { EGL14.EGL_NONE };
            eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, cfgs[0], encSurface, surfAttribs, 0);
            EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext);

            int vs = compileShader(GLES20.GL_VERTEX_SHADER, VS);
            int fs = compileShader(GLES20.GL_FRAGMENT_SHADER, FS);
            program = GLES20.glCreateProgram();
            GLES20.glAttachShader(program, vs);
            GLES20.glAttachShader(program, fs);
            GLES20.glLinkProgram(program);
            maPos = GLES20.glGetAttribLocation(program, "aPosition");
            maTex = GLES20.glGetAttribLocation(program, "aTextureCoord");
            muMvp = GLES20.glGetUniformLocation(program, "uMVPMatrix");
            muSt = GLES20.glGetUniformLocation(program, "uSTMatrix");

            int[] tex = new int[1];
            GLES20.glGenTextures(1, tex, 0);
            textureId = tex[0];
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId);
            GLES20.glTexParameterf(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameterf(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);

            surfaceTexture = new SurfaceTexture(textureId);
            surfaceTexture.setOnFrameAvailableListener(this);
            decoderSurface = new Surface(surfaceTexture);
        }

        private int compileShader(int type, String src) {
            int s = GLES20.glCreateShader(type);
            GLES20.glShaderSource(s, src);
            GLES20.glCompileShader(s);
            return s;
        }

        Surface getDecoderSurface() { return decoderSurface; }

        @Override public void onFrameAvailable(SurfaceTexture st) {
            synchronized (frameSync) {
                frameAvailable = true;
                frameSync.notifyAll();
            }
        }

        boolean awaitNewImage() {
            synchronized (frameSync) {
                long deadline = System.currentTimeMillis() + 2500L;
                while (!frameAvailable) {
                    long rem = deadline - System.currentTimeMillis();
                    if (rem <= 0) return false;
                    try { frameSync.wait(rem); } catch (InterruptedException e) { return false; }
                }
                frameAvailable = false;
            }
            surfaceTexture.updateTexImage();
            return true;
        }

        void drawImage() {
            surfaceTexture.getTransformMatrix(stMatrix);
            GLES20.glViewport(0, 0, width, height);
            GLES20.glClearColor(0f, 0f, 0f, 1f);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            GLES20.glUseProgram(program);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId);

            verts.position(0);
            GLES20.glVertexAttribPointer(maPos, 3, GLES20.GL_FLOAT, false, 20, verts);
            GLES20.glEnableVertexAttribArray(maPos);
            verts.position(3);
            GLES20.glVertexAttribPointer(maTex, 2, GLES20.GL_FLOAT, false, 20, verts);
            GLES20.glEnableVertexAttribArray(maTex);

            GLES20.glUniformMatrix4fv(muMvp, 1, false, mvpMatrix, 0);
            GLES20.glUniformMatrix4fv(muSt, 1, false, stMatrix, 0);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        }

        void setPresentationTime(long nsecs) {
            EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, nsecs);
        }

        void swapBuffers() {
            EGL14.eglSwapBuffers(eglDisplay, eglSurface);
        }

        void release() {
            try { if (decoderSurface != null) decoderSurface.release(); } catch (Exception ignored) {}
            try { if (surfaceTexture != null) surfaceTexture.release(); } catch (Exception ignored) {}
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                EGL14.eglDestroySurface(eglDisplay, eglSurface);
                EGL14.eglDestroyContext(eglDisplay, eglContext);
                EGL14.eglTerminate(eglDisplay);
            }
            eglDisplay = EGL14.EGL_NO_DISPLAY;
            eglContext = EGL14.EGL_NO_CONTEXT;
            eglSurface = EGL14.EGL_NO_SURFACE;
        }
    }

    // ==================== HELPERS ====================

    private static boolean atomicReplace(File target, File replacement, long preserveMtime) {
        File backup = new File(target.getParentFile(), ".talqa_bak_" + System.currentTimeMillis());
        try {
            if (!target.renameTo(backup)) return false;
            if (!replacement.renameTo(target)) {
                backup.renameTo(target);
                return false;
            }
            if (preserveMtime > 0) target.setLastModified(preserveMtime);
            safeDelete(backup);
            return true;
        } catch (Exception e) {
            try { if (backup.exists() && !target.exists()) backup.renameTo(target); } catch (Exception ignored) {}
            return false;
        }
    }

    private static void safeDelete(File f) {
        if (f != null && f.exists()) {
            try { f.delete(); } catch (Exception ignored) {}
        }
    }

    private static int parseIntSafe(String s) {
        try { return s != null ? Integer.parseInt(s.trim()) : 0; } catch (Exception e) { return 0; }
    }

    /**
     * Creates a temporary fast-compressed copy in cache for instant 4G/Cloud transfer
     * without touching the original file. Returns `src` if already small/optimized.
     */
    public static File prepareFastCloudCopy(Context ctx, File src) {
        if (ctx == null || src == null || !src.exists() || !src.isFile()) return src;
        String low = src.getName().toLowerCase(Locale.US);
        long origSize = src.length();
        boolean isPhoto = low.endsWith(".jpg") || low.endsWith(".jpeg") || low.endsWith(".png") || low.endsWith(".webp");
        boolean isMp4 = low.endsWith(".mp4");

        if (isPhoto && origSize > 450L * 1024L) {
            File tmp = null;
            try {
                int exifOrient = ExifInterface.ORIENTATION_NORMAL;
                if (low.endsWith(".jpg") || low.endsWith(".jpeg")) {
                    try {
                        ExifInterface ex = new ExifInterface(src.getAbsolutePath());
                        String sw = ex.getAttribute(ExifInterface.TAG_SOFTWARE);
                        if (sw != null && sw.contains("TalqaSmart") && origSize < 900L * 1024L) return src;
                        exifOrient = ex.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
                    } catch (Exception ignored) {}
                }
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(src.getAbsolutePath(), bounds);
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return src;
                int maxEdge = 2048;
                int longest = Math.max(bounds.outWidth, bounds.outHeight);
                int sample = 1;
                while (longest / (sample * 2) >= maxEdge) sample *= 2;
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inSampleSize = sample;
                Bitmap bmp = BitmapFactory.decodeFile(src.getAbsolutePath(), opts);
                if (bmp == null) return src;
                bmp = applyExifRotation(bmp, exifOrient);
                int curW = bmp.getWidth(), curH = bmp.getHeight();
                int curMax = Math.max(curW, curH);
                if (curMax > maxEdge) {
                    float sc = (float) maxEdge / (float) curMax;
                    Bitmap scaled = Bitmap.createScaledBitmap(bmp, Math.max(2, Math.round(curW * sc)), Math.max(2, Math.round(curH * sc)), true);
                    if (scaled != bmp) { bmp.recycle(); bmp = scaled; }
                }
                tmp = new File(ctx.getCacheDir(), "cloud_opt_" + System.currentTimeMillis() + ".jpg");
                FileOutputStream fos = new FileOutputStream(tmp);
                boolean ok = bmp.compress(Bitmap.CompressFormat.JPEG, 82, fos);
                fos.flush();
                fos.close();
                bmp.recycle();
                if (ok && tmp.exists() && tmp.length() > 8192L && tmp.length() < (long) (origSize * 0.85)) {
                    return tmp;
                }
                safeDelete(tmp);
            } catch (Throwable t) {
                safeDelete(tmp);
            }
            return src;
        }

        if (isMp4 && origSize > 3L * 1024L * 1024L) {
            File tmp = null;
            try {
                MediaMetadataRetriever mmr = new MediaMetadataRetriever();
                int srcW = 0, srcH = 0, rotation = 0;
                long durationMs = 0L;
                try {
                    mmr.setDataSource(src.getAbsolutePath());
                    srcW = parseIntSafe(mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
                    srcH = parseIntSafe(mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
                    rotation = parseIntSafe(mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION));
                    durationMs = parseLongSafe(mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
                } finally {
                    try { mmr.release(); } catch (Exception ignored) {}
                }
                if (srcW <= 0 || srcH <= 0 || durationMs < 1500L) return src;
                int maxDim = 1280;
                int longest = Math.max(srcW, srcH);
                int outW = srcW, outH = srcH;
                if (longest > maxDim) {
                    float sc = (float) maxDim / (float) longest;
                    outW = Math.round(srcW * sc);
                    outH = Math.round(srcH * sc);
                }
                outW = Math.max(160, (outW / 16) * 16);
                outH = Math.max(160, (outH / 16) * 16);
                int outMax = Math.max(outW, outH);
                int targetBitrate = outMax >= 1200 ? 1_650_000 : (outMax >= 800 ? 1_150_000 : 850_000);
                long currentBps = (origSize * 8L * 1000L) / Math.max(1000L, durationMs);
                if (currentBps <= (long) (targetBitrate * 1.25) && longest <= maxDim) return src;

                tmp = new File(ctx.getCacheDir(), "cloud_opt_" + System.currentTimeMillis() + ".mp4");
                boolean transcoded = transcodeVideoHardware(src.getAbsolutePath(), tmp.getAbsolutePath(), outW, outH, targetBitrate, rotation);
                if (transcoded && tmp.exists() && tmp.length() > 32768L && tmp.length() < (long) (origSize * 0.82)) {
                    return tmp;
                }
                safeDelete(tmp);
            } catch (Throwable t) {
                safeDelete(tmp);
            }
            return src;
        }
        return src;
    }

    private static long parseLongSafe(String s) {
        try { return s != null ? Long.parseLong(s.trim()) : 0L; } catch (Exception e) { return 0L; }
    }
}
