package com.zhimei.print;

import android.graphics.Bitmap;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 看样台页面位图的进程级 LRU：同一份 PDF 再次打开、或者离开再进入时，
 * 已渲染过的页面直接从内存命中，不再重新解码 JPEG 或栅格化。
 * 按字节预算淘汰最久未用的页面并回收位图，预算随进程堆上限伸缩。
 */
final class PdfPageCache {
    private static final long BUDGET = Math.max(24L * 1024 * 1024,
            Math.min(48L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 8));
    private static final LinkedHashMap<String, Bitmap> CACHE =
            new LinkedHashMap<>(8, 0.75f, true);
    private static long bytes;

    private PdfPageCache() {}

    static synchronized Bitmap get(String key) {
        return CACHE.get(key);
    }

    static synchronized boolean contains(String key) {
        return CACHE.containsKey(key);
    }

    static synchronized void put(String key, Bitmap bitmap) {
        if (bitmap == null) return;
        Bitmap previous = CACHE.put(key, bitmap);
        if (previous != null) {
            bytes -= previous.getByteCount();
            if (previous != bitmap) recycle(previous);
        }
        bytes += bitmap.getByteCount();
        Iterator<Map.Entry<String, Bitmap>> iterator = CACHE.entrySet().iterator();
        while (bytes > BUDGET && CACHE.size() > 1 && iterator.hasNext()) {
            Map.Entry<String, Bitmap> eldest = iterator.next();
            if (eldest.getKey().equals(key)) continue;
            iterator.remove();
            bytes -= eldest.getValue().getByteCount();
            recycle(eldest.getValue());
        }
    }

    private static void recycle(Bitmap bitmap) {
        if (bitmap != null && !bitmap.isRecycled()) bitmap.recycle();
    }
}
