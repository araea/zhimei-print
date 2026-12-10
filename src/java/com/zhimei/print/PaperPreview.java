package com.zhimei.print;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.os.ParcelFileDescriptor;

import java.io.File;

/**
 * 用系统 PdfRenderer 把纸单第一页画成一张预览图。
 *
 * <p>只读本地文件，不联网、不落盘；渲染失败时调用方直接隐藏预览，不影响打印。
 * 预览是「所见即所印」的最后一道确认：华为预览打开之前，用户已经看见这张纸。</p>
 */
final class PaperPreview {
    private PaperPreview() {}

    static final class Result {
        final Bitmap bitmap;
        final int pages;

        Result(Bitmap bitmap, int pages) {
            this.bitmap = bitmap;
            this.pages = pages;
        }
    }

    static Result render(File file, int maxWidth) throws Exception {
        try (ParcelFileDescriptor descriptor =
                     ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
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
    }
}
