package org.json;

import java.util.HashMap;
import java.util.Map;

/** 仅测试用最小 JSONObject：给纯 JVM 分组/班次测试提供索引字段。 */
public class JSONObject {
    private final Map<String, Object> values = new HashMap<>();

    public JSONObject put(String key, Object value) {
        values.put(key, value);
        return this;
    }

    public String optString(String key) {
        return optString(key, "");
    }

    public String optString(String key, String fallback) {
        Object value = values.get(key);
        return value == null ? fallback : String.valueOf(value);
    }

    public int optInt(String key, int fallback) {
        Object value = values.get(key);
        return value instanceof Number number ? number.intValue() : fallback;
    }

    public long optLong(String key, long fallback) {
        Object value = values.get(key);
        return value instanceof Number number ? number.longValue() : fallback;
    }

    public boolean optBoolean(String key, boolean fallback) {
        Object value = values.get(key);
        return value instanceof Boolean flag ? flag : fallback;
    }

    public JSONObject optJSONObject(String key) {
        Object value = values.get(key);
        return value instanceof JSONObject object ? object : null;
    }

    public JSONArray optJSONArray(String key) {
        Object value = values.get(key);
        return value instanceof JSONArray array ? array : null;
    }
}
