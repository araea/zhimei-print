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
    private static final long MAX_BYTES = 16L * 1024 * 1024;

    final Map<String, JSONObject> entries;
    final Map<String, JSONObject> packs;
    final long updatedAt;
    final String error;

    private PaperIndex(Map<String, JSONObject> entries, Map<String, JSONObject> packs,
                       long updatedAt, String error) {
        this.entries = entries;
        this.packs = packs;
        this.updatedAt = updatedAt;
        this.error = error;
    }

    static PaperIndex empty(String error) {
        return new PaperIndex(Collections.emptyMap(), Collections.emptyMap(), 0, error);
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
            int version = rootJson.optInt("version", 0);
            if (version != 1 && version != 2) {
                return empty("索引版本不认识");
            }
            JSONObject papers = rootJson.optJSONObject("papers");
            JSONObject packs = rootJson.optJSONObject("packs");
            if (papers == null) {
                papers = new JSONObject();
            }
            if (packs == null) {
                packs = new JSONObject();
            }
            Map<String, JSONObject> entries = readMap(papers);
            Map<String, JSONObject> packEntries = readMap(packs);
            return new PaperIndex(entries, packEntries, updatedAt, null);
        } catch (Exception error) {
            return empty("索引读不出来：" + (error.getMessage() == null
                    ? error.getClass().getSimpleName() : error.getMessage()));
        }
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
