package com.zhimei.print;

import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * 只读知微写的纸单索引 {@code .zhimei-paper-index.json}。
 *
 * <p>索引不是打印状态：它只补供应商、部位、第几序、出单时间与摘要，让 App 认出
 * 「这张是什么单」。文件缺失、版本不认识或 JSON 损坏时退回文件名解析，不影响打印。</p>
 */
final class PaperIndex {
    static final String FILE_NAME = ".zhimei-paper-index.json";
    private static final long MAX_BYTES = 16L * 1024 * 1024;

    final Map<String, JSONObject> entries;
    final Map<String, JSONObject> packs;
    final long updatedAt;
    final String error;
    /** 知微的自动清理保留天数；索引未带这个字段时 -1。 */
    final int keepDays;
    /** 文件版本指纹，供扫描缓存判断是否可复用上一次解析结果。 */
    final long stamp;

    private PaperIndex(Map<String, JSONObject> entries, Map<String, JSONObject> packs,
                       long updatedAt, String error, int keepDays, long stamp) {
        this.entries = entries;
        this.packs = packs;
        this.updatedAt = updatedAt;
        this.error = error;
        this.keepDays = keepDays;
        this.stamp = stamp;
    }

    static PaperIndex empty(String error) {
        return new PaperIndex(Collections.emptyMap(), Collections.emptyMap(), 0, error, -1, 0);
    }

    private static final Object CACHE_LOCK = new Object();
    private static String cachedPath;
    private static long cachedMtime;
    private static long cachedSize;
    private static Object cachedKey;
    private static PaperIndex cached;

    static PaperIndex read(File root) {
        File file = new File(root, FILE_NAME);
        if (!file.isFile()) {
            synchronized (CACHE_LOCK) {
                cachedPath = null;
                cached = null;
            }
            return empty(null);
        }
        long mtime = file.lastModified();
        long size = file.length();
        Object key = null;
        try {
            BasicFileAttributes attrs = Files.readAttributes(file.toPath(), BasicFileAttributes.class);
            key = attrs.fileKey();
            mtime = attrs.lastModifiedTime().toMillis();
            size = attrs.size();
        } catch (Exception ignored) {
            // 退回 File 属性；索引仍会按内容读取。
        }
        String path = file.getAbsolutePath();
        synchronized (CACHE_LOCK) {
            if (cached != null && path.equals(cachedPath) && mtime == cachedMtime
                    && size == cachedSize && java.util.Objects.equals(key, cachedKey)) {
                return cached;
            }
        }
        long updatedAt = mtime;
        PaperIndex parsed;
        if (size > MAX_BYTES) {
            parsed = new PaperIndex(Collections.emptyMap(), Collections.emptyMap(), updatedAt,
                    "索引文件过大", -1, stamp(mtime, size, key));
        } else {
            try {
                byte[] raw = Files.readAllBytes(file.toPath());
                JSONObject rootJson = new JSONObject(new String(raw, StandardCharsets.UTF_8));
                int version = rootJson.optInt("version", 0);
                if (version != 1 && version != 2) {
                    parsed = new PaperIndex(Collections.emptyMap(), Collections.emptyMap(),
                            updatedAt, "索引版本不认识", -1, stamp(mtime, size, key));
                } else {
                    JSONObject papers = rootJson.optJSONObject("papers");
                    JSONObject packs = rootJson.optJSONObject("packs");
                    if (papers == null) papers = new JSONObject();
                    if (packs == null) packs = new JSONObject();
                    int keepDays = rootJson.optInt("pdf_keep_days",
                            rootJson.optInt("keep_days", -1));
                    if (keepDays < 0 || keepDays > 3650) keepDays = -1;
                    parsed = new PaperIndex(readMap(papers), readMap(packs), updatedAt, null,
                            keepDays, stamp(mtime, size, key));
                }
            } catch (Exception error) {
                parsed = new PaperIndex(Collections.emptyMap(), Collections.emptyMap(), updatedAt,
                        "索引读不出来：" + (error.getMessage() == null
                                ? error.getClass().getSimpleName() : error.getMessage()),
                        -1, stamp(mtime, size, key));
            }
        }
        synchronized (CACHE_LOCK) {
            cachedPath = path;
            cachedMtime = mtime;
            cachedSize = size;
            cachedKey = key;
            cached = parsed;
        }
        return parsed;
    }

    private static long stamp(long mtime, long size, Object key) {
        long h = mtime * 31L + size;
        if (key != null) h = h * 31L + key.hashCode();
        return h;
    }

    private static Map<String, JSONObject> readMap(JSONObject source) {
        Map<String, JSONObject> out = new HashMap<>();
        Iterator<String> keys = source.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            JSONObject entry = source.optJSONObject(key);
            if (entry != null) {
                out.put(key, entry);
            }
        }
        return out;
    }

    JSONObject get(String name) {
        return entries.get(name);
    }

    JSONObject pack(String name) {
        return packs.get(name);
    }

    int size() {
        return entries.size();
    }

    int packCount() {
        return packs.size();
    }
}
