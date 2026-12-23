package com.zhimei.print;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

/** 只在合并时临时把速查放到包首。速查不参与原单的份数、状态、留档成员或重试。 */
final class SortGuides implements AutoCloseable {
    interface Fetch { byte[] read(String keys) throws IOException; }

    private final List<File> temporary = new ArrayList<>();

    void append(File directory, List<String> keys, Fetch fetch,
                List<File> inputs, List<Integer> copies) throws IOException {
        HashSet<String> seen = new HashSet<>();
        List<File> added = new ArrayList<>();
        for (String key : keys) {
            if (key == null || !key.matches("[A-Za-z0-9]{1,48}|~PDO[A-Za-z0-9]{1,45}") || !seen.add(key))
                throw new IOException("排序单编号缺失或重复，请刷新或关闭速查后打印原单");
        }
        for (int i = 0; i < keys.size(); i += 64) {
            String batch = String.join(",", keys.subList(i, Math.min(i + 64, keys.size())));
            byte[] bytes;
            try {
                bytes = fetch.read(batch);
                if (bytes.length < 128 || bytes[0] != '%' || bytes[1] != 'P' || bytes[2] != 'D'
                        || bytes[3] != 'F' || bytes[4] != '-') throw new IOException("未收到 PDF");
            } catch (IOException e) {
                throw new IOException("排序速查未取齐，可重试或关闭速查后打印原单（" + e.getMessage() + "）", e);
            }
            File guide = File.createTempFile("排序速查-", ".pdf", directory);
            temporary.add(guide);
            Files.write(guide.toPath(), bytes);
            added.add(guide);
        }
        // 速查放在打印包最前面，打印界面可直接按页码范围选择是否印速查。
        for (int i = 0; i < added.size(); i++) {
            inputs.add(i, added.get(i));
            copies.add(i, 1);
        }
    }

    @Override public void close() {
        for (File file : temporary) file.delete();
    }
}
