package com.talqaphone.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * 1:1 Android Canvas replica of PC ui.html macOS 3D Golden Folders,
 * Folded-Corner Document Sheets (with colored extension badges), and List Badges.
 */
public class MacFileArtDrawable extends Drawable {
    public static final int KIND_FOLDER_GRID = 0;
    public static final int KIND_FOLDER_LIST = 1;
    public static final int KIND_DOC_GRID = 2;
    public static final int KIND_DOC_LIST = 3;

    private static final Set<String> CODE_EXTS = new HashSet<>(Arrays.asList(
            "XML", "JSON", "HTML", "HTM", "JS", "TS", "CSS", "YAML", "YML", "SH", "PY", "JAVA", "KT", "SQL", "INI", "CFG"
    ));
    private static final Set<String> APK_EXTS = new HashSet<>(Arrays.asList("APK", "XAPK", "APKS"));
    private static final Set<String> ARCHIVE_EXTS = new HashSet<>(Arrays.asList("ZIP", "RAR", "7Z", "TAR", "GZ", "ISO"));
    private static final Set<String> AUDIO_EXTS = new HashSet<>(Arrays.asList("MP3", "M4A", "WAV", "OGG", "FLAC", "AAC", "OPUS"));
    private static final Set<String> EXCEL_EXTS = new HashSet<>(Arrays.asList("XLS", "XLSX", "CSV"));
    private static final Set<String> PPT_EXTS = new HashSet<>(Arrays.asList("PPT", "PPTX"));
    private static final Set<String> DOC_EXTS = new HashSet<>(Arrays.asList("DOC", "DOCX", "TXT", "RTF", "MD", "MHT", "MHTML", "LOG"));

    public static final class DocMeta {
        public final String label;
        public final int color;
        public final String glyph;
        public final boolean isMono;

        public DocMeta(String label, int color, String glyph, boolean isMono) {
            this.label = label;
            this.color = color;
            this.glyph = glyph;
            this.isMono = isMono;
        }
    }

    public static DocMeta getDocMeta(String fileName) {
        String raw = fileName != null ? fileName : "";
        int dot = raw.lastIndexOf('.');
        String ext = (dot > 0 && raw.length() - dot <= 7) ? raw.substring(dot + 1).toUpperCase(Locale.US) : "";
        if ("PDF".equals(ext)) return new DocMeta("PDF", Color.parseColor("#EF4444"), "", false);
        if (CODE_EXTS.contains(ext)) return new DocMeta(ext, Color.parseColor("#3F3F46"), "</>", true);
        if (APK_EXTS.contains(ext)) return new DocMeta(ext.isEmpty() ? "APK" : ext, Color.parseColor("#A1A1AA"), "\u25C8", false);
        if (ARCHIVE_EXTS.contains(ext)) return new DocMeta(ext.isEmpty() ? "ZIP" : ext, Color.parseColor("#F59E0B"), "\u229E", false);
        if (AUDIO_EXTS.contains(ext)) return new DocMeta(ext.isEmpty() ? "AUD" : ext, Color.parseColor("#8B5CF6"), "\u266A", false);
        if (EXCEL_EXTS.contains(ext)) return new DocMeta(ext, Color.parseColor("#A1A1AA"), "\u25A6", false);
        if (PPT_EXTS.contains(ext)) return new DocMeta(ext, Color.parseColor("#F97316"), "\u25A3", false);
        if (DOC_EXTS.contains(ext)) return new DocMeta(ext, Color.parseColor("#52525B"), "", true);
        String lbl = ext.isEmpty() ? "FILE" : (ext.length() > 4 ? ext.substring(0, 4) : ext);
        return new DocMeta(lbl, Color.parseColor("#52525B"), "", true);
    }

    private final int kind;
    private final int widthPx;
    private final int heightPx;
    private final boolean dark;
    private final DocMeta meta;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF rect = new RectF();

    private MacFileArtDrawable(int kind, int wPx, int hPx, boolean dark, DocMeta meta) {
        this.kind = kind;
        this.widthPx = wPx;
        this.heightPx = hPx;
        this.dark = dark;
        this.meta = meta;
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
    }

    public static MacFileArtDrawable folderGrid(Context ctx, int widthDp, boolean dark) {
        int w = TalqaTheme.dp(ctx, widthDp);
        int h = Math.round(w * 0.80f);
        return new MacFileArtDrawable(KIND_FOLDER_GRID, w, h, dark, null);
    }

    public static MacFileArtDrawable folderList(Context ctx, int sizeDp) {
        return folderList(ctx, sizeDp, TalqaTheme.isDark(ctx));
    }

    public static MacFileArtDrawable folderList(Context ctx, int sizeDp, boolean dark) {
        int s = TalqaTheme.dp(ctx, sizeDp);
        return new MacFileArtDrawable(KIND_FOLDER_LIST, s, s, dark, null);
    }

    public static MacFileArtDrawable docGrid(Context ctx, String fileName, int widthDp, boolean dark) {
        int w = TalqaTheme.dp(ctx, widthDp);
        int h = Math.round(w * 1.22f);
        return new MacFileArtDrawable(KIND_DOC_GRID, w, h, dark, getDocMeta(fileName));
    }

    public static MacFileArtDrawable docList(Context ctx, String fileName, int sizeDp, boolean dark) {
        int s = TalqaTheme.dp(ctx, sizeDp);
        return new MacFileArtDrawable(KIND_DOC_LIST, s, s, dark, getDocMeta(fileName));
    }

    @Override public int getIntrinsicWidth() { return widthPx; }
    @Override public int getIntrinsicHeight() { return heightPx; }

    @Override
    public void draw(Canvas c) {
        Rect b = getBounds();
        float bw = b.width() > 0 ? b.width() : widthPx;
        float bh = b.height() > 0 ? b.height() : heightPx;

        if (kind == KIND_FOLDER_GRID) {
            drawFolderGrid(c, b.left, b.top, bw, bh);
        } else if (kind == KIND_FOLDER_LIST) {
            drawFolderList(c, b.left, b.top, bw, bh);
        } else if (kind == KIND_DOC_GRID) {
            drawDocGrid(c, b.left, b.top, bw, bh);
        } else {
            drawDocList(c, b.left, b.top, bw, bh);
        }
    }

    private void drawFolderGrid(Canvas c, float l, float t, float bw, float bh) {
        drawUnifiedRedFolder(c, l, t, bw, bh, true);
    }

    private void drawFolderList(Canvas c, float l, float t, float bw, float bh) {
        drawUnifiedRedFolder(c, l, t, bw, bh, false);
    }

    private void drawUnifiedRedFolder(Canvas c, float l, float t, float bw, float bh, boolean isGrid) {
        float s = Math.min(bw, bh) / 28f;
        float ox = l + (bw - 28f * s) * 0.5f;
        float oy = t + (bh - 28f * s) * 0.5f;

        c.save();
        c.translate(ox, oy);
        c.scale(s, s);

        if (isGrid) {
            paint.setShader(null);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(dark ? Color.argb(46, 185, 28, 28) : Color.argb(33, 185, 28, 28));
            rect.set(4.5f, 22.8f, 23.5f, 25.6f);
            c.drawOval(rect, paint);
        }

        path.reset();
        path.moveTo(3.5f, 7.5f);
        path.quadTo(3.5f, 5f, 6f, 5f);
        path.lineTo(10.7f, 5f);
        path.quadTo(11.7f, 5f, 12.5f, 5.86f);
        path.lineTo(13.7f, 7.36f);
        path.quadTo(14.15f, 7.93f, 14.88f, 7.93f);
        path.lineTo(22f, 7.93f);
        path.quadTo(24.5f, 7.93f, 24.5f, 10.43f);
        path.lineTo(24.5f, 20.5f);
        path.quadTo(24.5f, 23f, 22f, 23f);
        path.lineTo(6f, 23f);
        path.quadTo(3.5f, 23f, 3.5f, 20.5f);
        path.close();

        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(dark ? Color.argb(51, 185, 28, 28) : Color.argb(36, 200, 30, 43));
        c.drawPath(path, paint);

        strokePaint.setColor(Color.parseColor(dark ? "#DC2626" : "#B91C1C"));
        strokePaint.setStrokeWidth(isGrid ? 1.25f : 1.5f);
        c.drawPath(path, strokePaint);

        strokePaint.setColor(dark ? Color.argb(102, 220, 38, 38) : Color.argb(92, 185, 28, 28));
        strokePaint.setStrokeWidth(isGrid ? 1.0f : 1.15f);
        c.drawLine(3.5f, 11.2f, 24.5f, 11.2f, strokePaint);

        c.restore();
    }

    private void drawDocGrid(Canvas c, float l, float t, float bw, float bh) {
        float s = Math.min(bw / 64f, bh / 78f);
        float ox = l + (bw - 64f * s) * 0.5f;
        float oy = t + (bh - 78f * s) * 0.5f;

        c.save();
        c.translate(ox, oy);
        c.scale(s, s);

        int acc = meta != null ? meta.color : Color.parseColor("#52525B");

        // Ambient colored glow behind sheet
        int glowCenter = Color.argb(46, Color.red(acc), Color.green(acc), Color.blue(acc));
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(new RadialGradient(32f, 39f, 36f,
                glowCenter, Color.TRANSPARENT, Shader.TileMode.CLAMP));
        c.drawCircle(32f, 39f, 36f, paint);
        paint.setShader(null);

        // Soft shadow under sheet
        paint.setColor(dark ? Color.parseColor("#4D000000") : Color.parseColor("#1A0F172A"));
        rect.set(5f, 6f, 59f, 75f);
        c.drawRoundRect(rect, 9f, 9f, paint);

        // Folded-corner sheet body (60x74 centered at x=2..62, y=2..76)
        float sl = 2f, st = 2f, sr = 62f, sb = 76f, fold = 15f, r = 9f;
        path.reset();
        path.moveTo(sl + r, st);
        path.lineTo(sr - fold, st);
        path.lineTo(sr, st + fold);
        path.lineTo(sr, sb - r);
        path.quadTo(sr, sb, sr - r, sb);
        path.lineTo(sl + r, sb);
        path.quadTo(sl, sb, sl, sb - r);
        path.lineTo(sl, st + r);
        path.quadTo(sl, st, sl + r, st);
        path.close();

        paint.setShader(new LinearGradient(sl, st, sr, sb,
                Color.parseColor(dark ? "#272C3A" : "#FFFFFF"),
                Color.parseColor(dark ? "#1A1E28" : "#F1F5F9"),
                Shader.TileMode.CLAMP));
        c.drawPath(path, paint);
        paint.setShader(null);

        strokePaint.setColor(Color.parseColor(dark ? "#24FFFFFF" : "#1A0F172A"));
        strokePaint.setStrokeWidth(1f);
        c.drawPath(path, strokePaint);

        // Folded corner flap
        path.reset();
        path.moveTo(sr - fold, st);
        path.lineTo(sr - fold, st + fold - 3f);
        path.quadTo(sr - fold, st + fold, sr - fold + 3f, st + fold);
        path.lineTo(sr, st + fold);
        path.close();
        paint.setColor(Color.parseColor(dark ? "#29FFFFFF" : "#140F172A"));
        c.drawPath(path, paint);

        // Middle lines or glyph
        String glyph = meta != null ? meta.glyph : "";
        if (glyph != null && !glyph.isEmpty()) {
            textPaint.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setTextSize(14f);
            textPaint.setColor(acc);
            c.drawText(glyph, 32f, 38f, textPaint);
        } else {
            paint.setColor(Color.parseColor(dark ? "#29FFFFFF" : "#240F172A"));
            rect.set(10f, 16f, 41f, 18.6f); c.drawRoundRect(rect, 1.3f, 1.3f, paint);
            rect.set(10f, 23f, 35f, 25.6f); c.drawRoundRect(rect, 1.3f, 1.3f, paint);
            rect.set(10f, 30f, 28f, 32.6f); c.drawRoundRect(rect, 1.3f, 1.3f, paint);
        }

        // Bottom colored extension pill badge
        rect.set(9.5f, 51f, 54.5f, 67.5f);
        paint.setColor(acc);
        c.drawRoundRect(rect, 5f, 5f, paint);

        String lbl = meta != null ? meta.label : "FILE";
        textPaint.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTextSize(lbl.length() >= 4 ? 8.8f : 9.6f);
        textPaint.setColor(Color.WHITE);
        Paint.FontMetrics fm = textPaint.getFontMetrics();
        float textY = rect.centerY() - (fm.ascent + fm.descent) * 0.5f;
        c.drawText(lbl, rect.centerX(), textY, textPaint);

        c.restore();
    }

    private void drawDocList(Canvas c, float l, float t, float bw, float bh) {
        float s = Math.min(bw, bh) / 32f;
        float ox = l + (bw - 32f * s) * 0.5f;
        float oy = t + (bh - 32f * s) * 0.5f;

        c.save();
        c.translate(ox, oy);
        c.scale(s, s);

        int acc = meta != null ? meta.color : Color.parseColor("#52525B");
        int strokeCol = (meta != null && meta.isMono)
                ? Color.parseColor(dark ? "#C2C2CE" : "#3F3F46")
                : acc;

        path.reset();
        path.moveTo(7.5f, 4.5f);
        path.lineTo(19f, 4.5f);
        path.lineTo(25.5f, 11f);
        path.lineTo(25.5f, 26.5f);
        path.quadTo(25.5f, 28.5f, 23.5f, 28.5f);
        path.lineTo(8.5f, 28.5f);
        path.quadTo(6.5f, 28.5f, 6.5f, 26.5f);
        path.lineTo(6.5f, 5.5f);
        path.quadTo(6.5f, 4.5f, 7.5f, 4.5f);
        path.close();

        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.argb(28, Color.red(strokeCol), Color.green(strokeCol), Color.blue(strokeCol)));
        c.drawPath(path, paint);

        strokePaint.setColor(strokeCol);
        strokePaint.setStrokeWidth(1.45f);
        c.drawPath(path, strokePaint);

        // Dog-ear crease
        path.reset();
        path.moveTo(19f, 4.5f);
        path.lineTo(19f, 10f);
        path.quadTo(19f, 11f, 20f, 11f);
        path.lineTo(25.5f, 11f);
        c.drawPath(path, strokePaint);

        // Centered extension label
        String lbl = meta != null ? meta.label : "FILE";
        textPaint.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTextSize(lbl.length() >= 4 ? 5.6f : 6.4f);
        textPaint.setColor(strokeCol);
        c.drawText(lbl, 16f, 22.8f, textPaint);

        c.restore();
    }

    @Override public void setAlpha(int alpha) {
        paint.setAlpha(alpha);
        strokePaint.setAlpha(alpha);
        textPaint.setAlpha(alpha);
    }

    @Override public void setColorFilter(ColorFilter cf) {
        paint.setColorFilter(cf);
        strokePaint.setColorFilter(cf);
        textPaint.setColorFilter(cf);
    }

    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
