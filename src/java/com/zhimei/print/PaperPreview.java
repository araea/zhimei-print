package com.zhimei.print;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.os.ParcelFileDescriptor;
import android.util.LruCache;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * 用系统 PdfRenderer 把纸单第一页画成一张预览图。
 *
 * <p>只读本地文件，不联网；结果按「路径 + 修改时间 + 大小 + 宽度」缓存在内存 LRU 与
 * 应用缓存目录的 JPEG 里：同一份纸单再次打开直接命中，不再整份读入与重新渲染。
 * 配送单需要补全编号与条码时才在缓存目录写临时副本，渲染完立即删除。</p>
 */
final class PaperPreview {
    private static final int MEMORY_BUDGET = 8 * 1024 * 1024;
    private static final int JPEG_QUALITY = 90;
    private static final LruCache<String, Result> MEMORY =
            new LruCache<String, Result>(MEMORY_BUDGET) {
                @Override
                protected int sizeOf(String key, Result value) {
                    return Math.max(1, value.bitmap.getByteCount());
                }
            };

    private PaperPreview() {}

    static final class Result {
        final Bitmap bitmap;
        final int pages;

        Result(Bitmap bitmap, int pages) {
            this.bitmap = bitmap;
            this.pages = pages;
        }
    }

    private static String key(File file, int maxWidth) {
        return file.getAbsolutePath() + "|" + file.lastModified() + "|" + file.length()
                + "|" + maxWidth;
    }

    private static long hash64(String text) {
        long hash = 0xcbf29ce484222325L;
        for (int i = 0; i < text.length(); i++) {
            hash ^= text.charAt(i);
            hash *= 0x100000001b3L;
        }
        return hash;
    }

    static Result render(File file, int maxWidth) throws Exception {
        return render(file, null, maxWidth);
    }

    /** 只查内存缓存（主线程可以安全调用）。 */
    static Result cached(File file, int maxWidth) {
        return MEMORY.get(key(file, maxWidth));
    }

    static Result render(File file, File cacheDir, int maxWidth) throws Exception {
        String cacheKey = key(file, maxWidth);
        Result hit = MEMORY.get(cacheKey);
        if (hit != null) return hit;
        if (cacheDir != null) {
            Result disk = readDisk(cacheDir, cacheKey);
            if (disk != null) {
                MEMORY.put(cacheKey, disk);
                return disk;
            }
        }
        Result result = renderRaw(file, cacheDir, maxWidth);
        MEMORY.put(cacheKey, result);
        if (cacheDir != null) writeDisk(cacheDir, cacheKey, result);
        return result;
    }

    private static Result readDisk(File cacheDir, String cacheKey) {
        try {
            File dir = new File(cacheDir, "previews");
            if (!dir.isDirectory()) return null;
            String name = Long.toHexString(hash64(cacheKey));
            File image = new File(dir, name + ".jpg");
            File meta = new File(dir, name + ".pages");
            if (!image.isFile() || !meta.isFile()) return null;
            int pages = Integer.parseInt(new String(Files.readAllBytes(meta.toPath()),
                    StandardCharsets.US_ASCII).trim());
            if (pages <= 0 || image.length() <= 0) return null;
            Bitmap bitmap = BitmapFactory.decodeFile(image.getAbsolutePath());
            if (bitmap == null) return null;
            return new Result(bitmap, pages);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static void writeDisk(File cacheDir, String cacheKey, Result result) {
        try {
            File dir = new File(cacheDir, "previews");
            if (!dir.isDirectory() && !dir.mkdirs()) return;
            String name = Long.toHexString(hash64(cacheKey));
            File imageTmp = new File(dir, name + ".jpg.tmp");
            try (FileOutputStream out = new FileOutputStream(imageTmp)) {
                if (!result.bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) {
                    return;
                }
            }
            File image = new File(dir, name + ".jpg");
            if (!imageTmp.renameTo(image)) {
                //noinspection ResultOfMethodCallIgnored
                imageTmp.delete();
            }
            File meta = new File(dir, name + ".pages");
            Files.write(meta.toPath(), String.valueOf(result.pages).getBytes(StandardCharsets.US_ASCII));
        } catch (Exception ignored) {
            // 磁盘缓存失败不影响预览显示。
        }
    }

    private static Result renderRaw(File file, File cacheDir, int maxWidth) throws Exception {
        File renderFile = file;
        File temporary = null;
        try {
            if (file.getName().contains("看板件配送单")) {
                byte[] raw = Files.readAllBytes(file.toPath());
                byte[] fixed = PdfMerger.repairDelivery(raw, file.getName());
                if (fixed != raw) {
                    temporary = File.createTempFile("preview-", ".pdf", cacheDir);
                    try (FileOutputStream out = new FileOutputStream(temporary)) {
                        out.write(fixed);
                    }
                    renderFile = temporary;
                }
            }
            try (ParcelFileDescriptor descriptor =
                         ParcelFileDescriptor.open(renderFile, ParcelFileDescriptor.MODE_READ_ONLY);
                 PdfRenderer renderer = new PdfRenderer(descriptor)) {
                int pages = renderer.getPageCount();
                if (pages <= 0) {
                    throw new IllegalStateException("PDF 没有页面");
                }
                try (PdfRenderer.Page page = renderer.openPage(0)) {
                    int sourceWidth = Math.max(1, page.getWidth());
                    int sourceHeight = Math.max(1, page.getHeight());
                    int width = Math.min(Math.max(1, maxWidth), sourceWidth * 2);
                    int height = Math.max(1, Math.round(width * (sourceHeight / (float) sourceWidth)));
                    // 手机上再高也看不清，封顶既省内存也让长单不撑破弹层。
                    int maxHeight = Math.max(1, maxWidth * 2);
                    if (height > maxHeight) {
                        width = Math.max(1, Math.round(width * (maxHeight / (float) height)));
                        height = maxHeight;
                    }
                    Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                    bitmap.eraseColor(Color.WHITE);
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                    return new Result(bitmap, pages);
                }
            }
        } finally {
            if (temporary != null) {
                //noinspection ResultOfMethodCallIgnored
                temporary.delete();
            }
        }
    }
}
