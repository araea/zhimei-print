package org.json;

import java.util.ArrayList;
import java.util.List;

/** 仅测试用最小 JSONArray：让 PrintPack 等源码能在纯 JVM 下编译。 */
public class JSONArray {
    private final List<Object> values = new ArrayList<>();

    public JSONArray put(Object value) {
        values.add(value);
        return this;
    }

    public int length() {
        return values.size();
    }

    public JSONObject optJSONObject(int index) {
        if (index < 0 || index >= values.size()) return null;
        Object value = values.get(index);
        return value instanceof JSONObject object ? object : null;
    }
}
