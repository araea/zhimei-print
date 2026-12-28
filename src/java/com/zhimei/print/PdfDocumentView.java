package com.zhimei.print;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.graphics.pdf.PdfRenderer;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.animation.DecelerateInterpolator;
import android.widget.OverScroller;

import java.io.File;
import java.io.FileOutputStream;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 看样台 PDF 阅读器：竖向连续滚动、懒渲染、双指缩放（1×–3×）、双击放大与惯性滑动。
 *
 * <p>所有 PDF 解码与栅格化都在单线程执行器上完成（{@link PdfRenderer} 不是线程安全的），
 * 页面位图按字节预算做内存 LRU，并把 1× 页面同步缓存在应用缓存目录的 JPEG 里：
 * 同一份文档第二次打开，页面从磁盘缓存秒开。放大到 1.55× 以上时，当前页会另渲染一张
 * 高分辨率位图替换上采样，文字依然锐利。</p>
 */
final class PdfDocumentView extends View {
    interface Listener {
        void onReady(int pages);

        void onPageChanged(int index);

        void onZoomChanged(float zoom);

        void onError(String message);
    }

    private static final float MAX_ZOOM = 3.0f;
    private static final float HI_ZOOM = 1.55f;
    private static final float DOUBLE_TAP_ZOOM = 2.2f;
    private final File file;
    private final File cacheDir;
    private final Listener listener;
    private final float density;
    private final int gutter;
    private final float gap;
    private float topPad;
    private float bottomPad;
    private final float baseTopPad;
    private final float baseBottomPad;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService rendererThread;
    private final Object renderLock = new Object();
    private volatile boolean released;
    private PdfRenderer renderer;
    private ParcelFileDescriptor descriptor;

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Rect srcRect = new Rect();
    private final RectF dstRect = new RectF();
    private final int pageColor;
    private final int placeholderInk;
    private final int shadowColor;

    private int pageCount;
    private float[] ratios = new float[0];
    private boolean[] ratioKnown = new boolean[0];
    private float[] tops = new float[0];
    private float pageW;
    private float totalHeight;
    private boolean opened;

    private float zoom = 1f;
    private float scrollX;
    private float scrollY;
    private int shownPage = -1;
    private float lastNotifiedZoom = 1f;

    private final Set<Integer> loPending = new HashSet<>();
    private final String fileKey;
    private final Set<Integer> failed = new HashSet<>();
    private Bitmap hiBitmap;
    private int hiPage = -1;
    private int hiWidth;
    private final Set<Integer> hiPending = new HashSet<>();

    private final OverScroller scroller;
    private final GestureDetector gestures;
    private final ScaleGestureDetector scaleDetector;
    private ValueAnimator zoomAnim;

    PdfDocumentView(Context context, File file, File cacheDir, Listener listener) {
        super(context);
        this.file = file;
        this.cacheDir = cacheDir;
        this.listener = listener;
        density = context.getResources().getDisplayMetrics().density;
        gutter = Math.round(8 * density);
        gap = 11 * density;
        baseTopPad = 12 * density;
        baseBottomPad = 32 * density;
        topPad = baseTopPad;
        bottomPad = baseBottomPad;
        pageColor = 0xFFFFFDF8;
        placeholderInk = 0xFF8A8171;
        shadowColor = 0x40000000;
        fileKey = Long.toHexString(PdfSource.hash64(file.getName() + "|"
                + file.lastModified() + "|" + file.length()));
        scroller = new OverScroller(context);
        rendererThread = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "pdf-viewer");
            t.setDaemon(true);
            return t;
        });
        scaleDetector = new ScaleGestureDetector(context,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override
                    public boolean onScaleBegin(ScaleGestureDetector detector) {
                        abortMotion();
                        return true;
                    }

                    @Override
                    public boolean onScale(ScaleGestureDetector detector) {
                        applyScale(detector.getScaleFactor(), detector.getFocusX(),
                                detector.getFocusY());
                        return true;
                    }

                    @Override
                    public void onScaleEnd(ScaleGestureDetector detector) {
                        requestVisible();
                    }
                });
        gestures = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent event) {
                abortMotion();
                return true;
            }

            @Override
            public boolean onScroll(MotionEvent first, MotionEvent current,
                                    float distanceX, float distanceY) {
                if (scaleDetector.isInProgress()) return false;
                scrollByDoc(distanceX / zoom, distanceY / zoom);
                return true;
            }

            @Override
            public boolean onFling(MotionEvent first, MotionEvent current,
                                   float velocityX, float velocityY) {
                if (scaleDetector.isInProgress() || zoomAnim != null) return false;
                fling(velocityX, velocityY);
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent event) {
                float target = zoom < 1.6f ? DOUBLE_TAP_ZOOM : 1f;
                animateZoomTo(target, event.getX(), event.getY());
                return true;
            }
        });
        setClickable(true);
        setFocusable(true);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        setBackgroundColor(Color.TRANSPARENT);
        setLayerType(LAYER_TYPE_HARDWARE, null);
    }

    void open() {
        if (opened) return;
        opened = true;
        rendererThread.execute(() -> {
            if (released) return;
            ParcelFileDescriptor fd = null;
            PdfRenderer r = null;
            try {
                fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
                r = new PdfRenderer(fd);
                int count = r.getPageCount();
                if (count <= 0) throw new IllegalStateException("empty");
                float ratio = 1.4142f;
                try (PdfRenderer.Page page = r.openPage(0)) {
                    int pw = Math.max(1, page.getWidth());
                    int ph = Math.max(1, page.getHeight());
                    ratio = ph / (float) pw;
                }
                synchronized (renderLock) {
                    if (released) {
                        r.close();
                        fd.close();
                        return;
                    }
                    renderer = r;
                    descriptor = fd;
                }
                final int pages = count;
                final float firstRatio = ratio;
                main.post(() -> onOpened(pages, firstRatio));
            } catch (Throwable error) {
                try {
                    if (r != null) r.close();
                    if (fd != null) fd.close();
                } catch (Throwable ignored) {
                    // 已经失败，不再处理。
                }
                main.post(() -> {
                    if (!released) listener.onError("无法打开这份文档");
                });
            }
        });
    }

    void release() {
        if (released) return;
        released = true;
        if (zoomAnim != null) {
            zoomAnim.cancel();
            zoomAnim = null;
        }
        scroller.abortAnimation();
        rendererThread.execute(() -> {
            synchronized (renderLock) {
                try {
                    if (renderer != null) renderer.close();
                } catch (Throwable ignored) {
                    // 释放失败不影响退出。
                }
                try {
                    if (descriptor != null) descriptor.close();
                } catch (Throwable ignored) {
                    // 同上。
                }
                renderer = null;
                descriptor = null;
            }
        });
        rendererThread.shutdown();
        loPending.clear();
        hiPending.clear();
        recycle(hiBitmap);
        hiBitmap = null;
        hiPage = -1;
    }

    private static void recycle(Bitmap bitmap) {
        if (bitmap != null && !bitmap.isRecycled()) bitmap.recycle();
    }

    // ------------------------------------------------------------------ 页面几何

    private void onOpened(int count, float firstRatio) {
        if (released) return;
        pageCount = count;
        ratios = new float[count];
        ratioKnown = new boolean[count];
        for (int i = 0; i < count; i++) ratios[i] = firstRatio;
        ratioKnown[0] = true;
        recomputeLayout();
        listener.onReady(count);
        requestVisible();
        invalidate();
    }

    /** 让第一页从顶栏下方开始、最后一页停在底栏上方；滚动时页面仍从半透明栏下穿过。 */
    void setChromeInsets(int top, int bottom) {
        float nextTop = baseTopPad + Math.max(0, top);
        float nextBottom = baseBottomPad + Math.max(0, bottom);
        if (Math.abs(nextTop - topPad) < 0.5f && Math.abs(nextBottom - bottomPad) < 0.5f) return;
        topPad = nextTop;
        bottomPad = nextBottom;
        recomputeLayout();
        requestVisible();
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        recomputeLayout();
        requestVisible();
    }

    private void recomputeLayout() {
        int width = getWidth();
        if (width <= 0 || pageCount <= 0) return;
        float nextPageW = Math.max(1f, width - gutter * 2f);
        if (Math.abs(nextPageW - pageW) > 0.5f) {
            pageW = nextPageW;
            if (hiPage >= 0) {
                recycle(hiBitmap);
                hiBitmap = null;
                hiPage = -1;
                hiPending.clear();
            }
        }
        tops = new float[pageCount];
        float y = topPad;
        for (int i = 0; i < pageCount; i++) {
            tops[i] = y;
            y += pageW * ratios[i] + gap;
        }
        totalHeight = y - gap + bottomPad;
        clampScroll();
        notifyPage();
    }

    private float maxScrollX() {
        int width = getWidth();
        if (width <= 0) return 0f;
        return Math.max(0f, pageW - width / zoom);
    }

    private float maxScrollY() {
        int height = getHeight();
        if (height <= 0) return 0f;
        return Math.max(0f, totalHeight - height / zoom);
    }

    private void clampScroll() {
        scrollX = Math.max(0f, Math.min(maxScrollX(), scrollX));
        scrollY = Math.max(0f, Math.min(maxScrollY(), scrollY));
    }

    private void scrollByDoc(float dx, float dy) {
        scrollX += dx;
        scrollY += dy;
        clampScroll();
        notifyPage();
        requestVisible();
        invalidate();
    }

    private void applyScale(float factor, float focusX, float focusY) {
        if (pageCount <= 0 || pageW <= 0) return;
        int width = getWidth();
        float oldZoom = zoom;
        float next = Math.max(1f, Math.min(MAX_ZOOM, oldZoom * factor));
        if (Math.abs(next - oldZoom) < 0.0005f) return;
        float padOld = Math.max(0f, (width - pageW * oldZoom) / 2f);
        float docX = (focusX - padOld + scrollX * oldZoom) / oldZoom;
        float docY = (focusY + scrollY * oldZoom) / oldZoom;
        zoom = next;
        float padNew = Math.max(0f, (width - pageW * next) / 2f);
        scrollX = docX - (focusX - padNew) / next;
        scrollY = docY - focusY / next;
        clampScroll();
        notifyZoom();
        notifyPage();
        requestVisible();
        invalidate();
    }

    private void animateZoomTo(float target, float focusX, float focusY) {
        if (pageCount <= 0 || pageW <= 0) return;
        abortMotion();
        final int width = getWidth();
        final float startZoom = zoom;
        final float padOld = Math.max(0f, (width - pageW * startZoom) / 2f);
        final float docX = (focusX - padOld + scrollX * startZoom) / startZoom;
        final float docY = (focusY + scrollY * startZoom) / startZoom;
        zoomAnim = ValueAnimator.ofFloat(startZoom, target);
        zoomAnim.setDuration(240);
        zoomAnim.setInterpolator(new DecelerateInterpolator(1.4f));
        zoomAnim.addUpdateListener(animation -> {
            zoom = (float) animation.getAnimatedValue();
            float padNew = Math.max(0f, (width - pageW * zoom) / 2f);
            scrollX = docX - (focusX - padNew) / zoom;
            scrollY = docY - focusY / zoom;
            clampScroll();
            notifyZoom();
            notifyPage();
            invalidate();
        });
        zoomAnim.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(android.animation.Animator animation) {
                zoomAnim = null;
                requestVisible();
            }
        });
        zoomAnim.start();
    }

    /** 外部切换缩放（看台底栏的百分比按钮）：1× 与 2.2× 间居中切换。 */
    void toggleZoom() {
        if (pageCount <= 0) return;
        float target = zoom < 1.6f ? DOUBLE_TAP_ZOOM : 1f;
        animateZoomTo(target, getWidth() / 2f, getHeight() / 2f);
    }

    float getZoom() {
        return zoom;
    }

    private void abortMotion() {
        scroller.abortAnimation();
        if (zoomAnim != null) {
            zoomAnim.cancel();
            zoomAnim = null;
        }
    }

    private void fling(float velocityX, float velocityY) {
        if (pageCount <= 0 || pageW <= 0) return;
        scroller.fling(Math.round(scrollX * zoom), Math.round(scrollY * zoom),
                Math.round(-velocityX), Math.round(-velocityY),
                0, Math.round(maxScrollX() * zoom), 0, Math.round(maxScrollY() * zoom));
        postInvalidateOnAnimation();
    }

    @Override
    public void computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollX = scroller.getCurrX() / zoom;
            scrollY = scroller.getCurrY() / zoom;
            clampScroll();
            notifyPage();
            requestVisible();
            postInvalidateOnAnimation();
            if (scroller.isFinished()) postInvalidateOnAnimation();
        }
    }

    private void notifyZoom() {
        if (Math.abs(zoom - lastNotifiedZoom) >= 0.005f) {
            lastNotifiedZoom = zoom;
            listener.onZoomChanged(zoom);
        }
    }

    private void notifyPage() {
        if (pageCount <= 0 || tops.length < pageCount) return;
        float center = scrollY + (getHeight() > 0 ? getHeight() / (2f * zoom) : 0f);
        int best = 0;
        float bestDistance = Float.MAX_VALUE;
        for (int i = 0; i < pageCount; i++) {
            float top = tops[i];
            float bottom = top + pageW * ratios[i];
            float distance;
            if (center < top) distance = top - center;
            else if (center > bottom) distance = center - bottom;
            else distance = 0f;
            if (distance < bestDistance) {
                bestDistance = distance;
                best = i;
            }
            if (distance == 0f && center >= top) break;
        }
        if (best != shownPage) {
            shownPage = best;
            listener.onPageChanged(best);
        }
    }

    // ------------------------------------------------------------------ 渲染调度

    private int loWidth() {
        return Math.max(1, Math.round(pageW));
    }

    private String pageKey(int page, int width) {
        return fileKey + "|" + width + "|" + page;
    }

    private File cacheFile(int page, int width) {
        if (cacheDir == null) return null;
        return new File(new File(cacheDir, "pdfpages"),
                fileKey + "-" + page + "-" + width + ".jpg");
    }

    private int hiWidth() {
        return Math.min(2400, Math.max(1500, Math.round(pageW * 1.9f)));
    }

    private void requestVisible() {
        if (pageCount <= 0 || pageW <= 0 || released) return;
        int height = getHeight();
        if (height <= 0) return;
        float top = scrollY - 1f;
        float bottom = scrollY + height / zoom + 1f;
        int center = shownPage;
        // 预取当前页之后的一页，滚动衔接更自然。
        for (int i = 0; i < pageCount; i++) {
            float pageTop = tops[i];
            float pageBottom = pageTop + pageW * ratios[i];
            if (pageBottom < top || pageTop > bottom) continue;
            requestLo(i);
        }
        if (center >= 0 && center + 1 < pageCount) requestLo(center + 1);
        if (zoom >= HI_ZOOM && center >= 0 && hiPending.isEmpty()) {
            int targetWidth = hiWidth();
            if (hiPage != center || hiWidth != targetWidth || hiBitmap == null) {
                requestHi(center, targetWidth);
            }
        }
    }

    private void requestLo(int page) {
        int width = loWidth();
        if (page < 0 || page >= pageCount || PdfPageCache.contains(pageKey(page, width))
                || loPending.contains(page) || failed.contains(page)) return;
        loPending.add(page);
        final float ratio = ratios[page];
        rendererThread.execute(() -> renderPage(page, false, width, ratio));
    }

    private void requestHi(int page, int width) {
        hiPending.add(page);
        rendererThread.execute(() -> renderPage(page, true, width, ratios[page]));
    }

    private void renderPage(int page, boolean hi, int width, float knownRatio) {
        if (released) return;
        Bitmap bitmap = null;
        float measuredRatio = knownRatio;
        File disk = hi ? null : cacheFile(page, width);
        if (disk != null) {
            File existing = disk.isFile() ? disk : null;
            if (existing != null) {
                try {
                    Bitmap cached = BitmapFactory.decodeFile(existing.getAbsolutePath());
                    if (cached != null) {
                        bitmap = cached;
                        measuredRatio = cached.getHeight() / (float) cached.getWidth();
                    }
                } catch (Throwable ignored) {
                    bitmap = null;
                }
            }
        }
        if (bitmap == null) {
            try {
                synchronized (renderLock) {
                    if (released || renderer == null) return;
                    if (page < 0 || page >= pageCount) return;
                    try (PdfRenderer.Page handle = renderer.openPage(page)) {
                        int pw = Math.max(1, handle.getWidth());
                        int ph = Math.max(1, handle.getHeight());
                        measuredRatio = ph / (float) pw;
                        int w = Math.max(1, width);
                        int h = Math.max(1, Math.round(w * measuredRatio));
                        if (h > 2800) {
                            w = Math.max(1, Math.round(w * 2800f / h));
                            h = 2800;
                        }
                        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                        bmp.eraseColor(Color.WHITE);
                        handle.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                        bitmap = bmp;
                    }
                }
            } catch (Throwable error) {
                bitmap = null;
            }
            if (bitmap != null && disk != null) writeDiskCache(disk, bitmap);
        }
        final Bitmap result = bitmap;
        final float ratio = measuredRatio;
        main.post(() -> onRendered(page, hi, result, ratio, width));
    }

    private static void writeDiskCache(File target, Bitmap bitmap) {
        try {
            File dir = target.getParentFile();
            if (dir == null) return;
            if (!dir.isDirectory() && !dir.mkdirs()) return;
            File tmp = new File(dir, target.getName() + "." + System.nanoTime() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 86, out)) {
                    //noinspection ResultOfMethodCallIgnored
                    tmp.delete();
                    return;
                }
            }
            if (!tmp.renameTo(target)) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        } catch (Throwable ignored) {
            // 磁盘缓存失败不影响渲染结果。
        }
    }

    private void onRendered(int page, boolean hi, Bitmap bitmap, float ratio, int width) {
        if (released) {
            recycle(bitmap);
            return;
        }
        if (bitmap == null) {
            if (hi) hiPending.remove(page);
            else {
                loPending.remove(page);
                failed.add(page);
            }
            invalidate();
            return;
        }
        if (page < ratios.length && !ratioKnown[page]
                && Math.abs(ratio - ratios[page]) > 0.0005f) {
            ratios[page] = ratio;
            ratioKnown[page] = true;
            recomputeLayout();
        }
        if (hi) {
            hiPending.remove(page);
            if (zoom >= HI_ZOOM && page == shownPage) {
                recycle(hiBitmap);
                hiBitmap = bitmap;
                hiPage = page;
                hiWidth = width;
            } else {
                recycle(bitmap);
            }
        } else {
            loPending.remove(page);
            PdfPageCache.put(pageKey(page, width), bitmap);
        }
        invalidate();
    }

    // ------------------------------------------------------------------ 绘制

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (pageCount <= 0 || pageW <= 0 || tops.length < pageCount) return;
        int width = getWidth();
        int height = getHeight();
        float z = zoom;
        float padX = Math.max(0f, (width - pageW * z) / 2f);
        float topDoc = scrollY - 1f;
        float bottomDoc = scrollY + height / z + 1f;
        textPaint.setTextSize(13f * density);
        textPaint.setTextAlign(Paint.Align.CENTER);
        canvas.save();
        canvas.translate(padX - scrollX * z, -scrollY * z);
        canvas.scale(z, z);
        for (int i = 0; i < pageCount; i++) {
            float top = tops[i];
            float pageHeight = pageW * ratios[i];
            if (top + pageHeight < topDoc) continue;
            if (top > bottomDoc) break;
            // 纸张投影
            fillPaint.setColor(shadowColor);
            canvas.drawRoundRect(1.5f * density, top + 3f * density,
                    pageW + 1.5f * density, top + pageHeight + 3f * density,
                    4f * density, 4f * density, fillPaint);
            Bitmap full = (z >= HI_ZOOM && hiPage == i && hiBitmap != null) ? hiBitmap : null;
            Bitmap bitmap = full != null ? full : PdfPageCache.get(pageKey(i, loWidth()));
            if (bitmap != null) {
                if (full != null) {
                    srcRect.set(0, 0, bitmap.getWidth(), bitmap.getHeight());
                    dstRect.set(0, top, pageW, top + pageHeight);
                    bitmapPaint.setFilterBitmap(false);
                    canvas.drawBitmap(bitmap, srcRect, dstRect, bitmapPaint);
                } else {
                    dstRect.set(0, top, pageW, top + pageHeight);
                    bitmapPaint.setFilterBitmap(z > 1.001f);
                    canvas.drawBitmap(bitmap, null, dstRect, bitmapPaint);
                }
            } else {
                fillPaint.setColor(pageColor);
                canvas.drawRoundRect(0, top, pageW, top + pageHeight,
                        3f * density, 3f * density, fillPaint);
                textPaint.setColor(placeholderInk);
                String label = failed.contains(i) ? "第 " + (i + 1) + " 页无法预览"
                        : "第 " + (i + 1) + " 页 · 载入中";
                canvas.drawText(label, pageW / 2f, top + pageHeight / 2f, textPaint);
            }
        }
        canvas.restore();
        requestVisible();
    }

    // ------------------------------------------------------------------ 触摸与无障碍

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (pageCount <= 0) return true;
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN && getParent() != null) {
            getParent().requestDisallowInterceptTouchEvent(true);
        }
        if (action == MotionEvent.ACTION_POINTER_DOWN) {
            // 第二根手指落下后交给缩放手势，避免同时被当成拖动。
            abortMotion();
        }
        boolean wasScaling = scaleDetector.isInProgress();
        scaleDetector.onTouchEvent(event);
        boolean scaling = wasScaling || scaleDetector.isInProgress();
        if (!scaling) {
            gestures.onTouchEvent(event);
        } else if (action == MotionEvent.ACTION_POINTER_UP && !scaleDetector.isInProgress()) {
            // 缩放结束：把剩余手指的手势重新同步给拖动识别器。
            MotionEvent cancel = MotionEvent.obtain(event);
            cancel.setAction(MotionEvent.ACTION_CANCEL);
            gestures.onTouchEvent(cancel);
            cancel.recycle();
        }
        return true;
    }

    @Override
    public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setClassName("android.widget.ScrollView");
        int pages = Math.max(pageCount, 1);
        info.setContentDescription("文档预览，共 " + pages + " 页，当前第 "
                + (shownPage + 1) + " 页" + (Math.abs(zoom - 1f) > 0.01f
                ? "，已放大到 " + Math.round(zoom * 100) + "%" : ""));
    }

    @Override
    protected void onDetachedFromWindow() {
        release();
        super.onDetachedFromWindow();
    }
}
