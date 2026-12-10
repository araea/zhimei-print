package com.zhimei.print;

import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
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
    private static final long MAX_BYTES = 4L * 1024 * 1024;

    final Map<String, JSONObject> entries;
    final long updatedAt;
    final String error;

    private PaperIndex(Map<String, JSONObject> entries, long updatedAt, String error) {
        this.entries = entries;
        this.updatedAt = updatedAt;
        this.error = error;
    }

    static PaperIndex empty(String error) {
        return new PaperIndex(Collections.emptyMap(), 0, error);
    }

    static PaperIndex read(File root) {
        File file = new File(root, FILE_NAME);
        if (!file.isFile()) {
            return empty(null);
        }
        long updatedAt = file.lastModified();
        if (file.length() > MAX_BYTES) {
            return empty("索引文件过大");
        }
        try {
            byte[] raw = Files.readAllBytes(file.toPath());
            JSONObject rootJson = new JSONObject(new String(raw, StandardCharsets.UTF_8));
            if (rootJson.optInt("version", 0) != 1) {
                return empty("索引版本不认识");
            }
            JSONObject papers = rootJson.optJSONObject("papers");
            if (papers == null) {
                return new PaperIndex(Collections.emptyMap(), updatedAt, null);
            }
            Map<String, JSONObject> entries = new HashMap<>();
            Iterator<String> keys = papers.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                JSONObject entry = papers.optJSONObject(key);
                if (entry != null) {
                    entries.put(key, entry);
                }
            }
            return new PaperIndex(entries, updatedAt, null);
        } catch (Exception error) {
            return empty("索引读不出来：" + (error.getMessage() == null
                    ? error.getClass().getSimpleName() : error.getMessage()));
        }
    }

    JSONObject get(String name) {
        return entries.get(name);
    }

    int size() {
        return entries.size();
    }
}
