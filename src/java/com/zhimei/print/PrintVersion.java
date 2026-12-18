package com.zhimei.print;

import org.json.JSONObject;

/**
 * 打印版本判定规则：文件名是纸单的身份，内容指纹是版本的首要依据。
 *
 * <p>修改时间与大小继续保留在共享状态里，供知微清理与旧版 App 使用；它们也是
 * 扫描的快速路径。快速路径对不上时，只要状态里保存了内容指纹且当前文件指纹
 * 一致，就认回已打印状态并把时间、大小同步到当前文件，避免同一份纸单因为
 * 被重写了一遍而重新弹回未打印列表。内容指纹不同才是真正的新版本。</p>
 */
final class PrintVersion {
    static final String SHA256 = "sha256";

    private PrintVersion() {}

    static boolean sameMetadata(long entryMtime, long entrySize, long mtime, long size) {
        return entryMtime > 0 && entrySize > 0 && entryMtime == mtime && entrySize == size;
    }

    static boolean sameContent(String saved, String actual) {
        return saved != null && !saved.isEmpty() && saved.equals(actual);
    }

    static String savedHash(JSONObject entry) {
        return entry == null ? "" : entry.optString(SHA256, "");
    }

    /** 状态里是一份已确认出纸、且没有被人工撤销的版本。 */
    static boolean wasPrinted(JSONObject entry) {
        return entry != null
                && !entry.optBoolean("manual_unprinted", false)
                && entry.optLong("printed_at", 0) > 0;
    }
}
