package com.zhimei.print;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;

/**
 * 纸单 PDF 的可读来源：原文件，或对看板件配送单补全编号/条码后的缓存副本。
 *
 * <p>应用内预览、系统「文档」打开都走这里，保证两边看到的是同一版内容；
 * 缓存副本按「文件名 + 修改时间 + 大小」哈希命名，原文件永远不会被改写。</p>
 */
final class PdfSource {
    private PdfSource() {}

    static File original(File root, String month, String name) {
        return "根目录".equals(month) ? new File(root, name)
                : new File(new File(root, month), name);
    }

    /** 返回可交给 PdfRenderer 或系统文档应用读取的文件。 */
    static File readable(Context context, File root, String month, String name) {
        File source = original(root, month, name);
        if (!name.contains("看板件配送单") || context == null) return source;
        long mtime = source.lastModified();
        long size = source.length();
        if (mtime <= 0 || size <= 0) return source;
        File dir = new File(context.getCacheDir(), "repaired");
        String key = Long.toHexString(hash64(name + "|" + mtime + "|" + size));
        File cached = new File(dir, key + ".pdf");
        if (cached.isFile() && cached.length() > 0) return cached;
        try {
            byte[] raw = Files.readAllBytes(source.toPath());
            byte[] fixed = PdfMerger.repairDelivery(raw, name);
            if (fixed == raw || fixed == null || fixed.length == 0) return source;
            if (!dir.isDirectory() && !dir.mkdirs()) return source;
            File tmp = new File(dir, key + "." + android.os.Process.myPid() + "." + System.nanoTime() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(fixed);
            }
            if (!tmp.renameTo(cached)) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
            return cached.isFile() && cached.length() > 0 ? cached : source;
        } catch (Throwable ignored) {
            return source;
        }
    }

    static long hash64(String text) {
        long hash = 0xcbf29ce484222325L;
        for (int i = 0; i < text.length(); i++) {
            hash ^= text.charAt(i);
            hash *= 0x100000001b3L;
        }
        return hash;
    }
}
