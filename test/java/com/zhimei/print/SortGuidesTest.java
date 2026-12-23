package com.zhimei.print;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** 纯 JVM，合并器可选读取本地 PDF 做跨端回归。 */
public final class SortGuidesTest {
    public static void main(String[] args) throws Exception {
        File dir = Files.createTempDirectory("sort-guides").toFile();
        List<File> inputs = new ArrayList<>(Arrays.asList(new File("A"), new File("B")));
        List<Integer> copies = new ArrayList<>(Arrays.asList(3, 1));
        List<String> keys = new ArrayList<>(), calls = new ArrayList<>();
        for (int i = 0; i < 65; i++) keys.add(String.valueOf(65 - i));
        byte[] pdf = Arrays.copyOf("%PDF-1.7".getBytes(), 128);
        try (SortGuides tail = new SortGuides()) {
            tail.append(dir, Collections.emptyList(), k -> { throw new AssertionError(); }, inputs, copies);
            tail.append(dir, keys, k -> { calls.add(k); return pdf; }, inputs, copies);
            if (!calls.equals(Arrays.asList(String.join(",", keys.subList(0, 64)), "1"))
                    || !copies.equals(Arrays.asList(1, 1, 3, 1))
                    || inputs.size() != 4 || !inputs.get(0).isFile()
                    || !inputs.get(1).isFile()) throw new AssertionError();
        }
        if (inputs.get(0).exists() || inputs.get(1).exists()) throw new AssertionError("未清理");
        for (List<String> bad : Arrays.asList(Arrays.asList("a", "a"), Arrays.asList("a/b"),
                Arrays.asList(""), Arrays.asList("1,2"))) {
            try (SortGuides tail = new SortGuides()) {
                tail.append(dir, bad, k -> { throw new AssertionError(); }, inputs, copies);
                throw new AssertionError("未拒绝无效参数");
            } catch (IOException expected) {}
        }
        try (SortGuides tail = new SortGuides()) {
            tail.append(dir, keys, k -> k.equals("1") ? new byte[0] : pdf, inputs, copies);
            throw new AssertionError("未拒绝不完整返回");
        } catch (IOException expected) {}
        if (dir.list().length != 0) throw new AssertionError("失败后未清理临时页");
        File paper = new File(dir, "美辰-雾灯-第1序-看板RLN123-出库单PDO123.pdf");
        Files.write(paper.toPath(), pdf);
        if (!"~PDO123".equals(Paper.from(paper, "2026-12", null).guideKey())) throw new AssertionError();
        org.json.JSONObject entry = new org.json.JSONObject().put("id", "123").put("outbound", "PDO123");
        if (!"123".equals(Paper.from(paper, "2026-12", entry).copyForScan().guideKey())) throw new AssertionError();
        if (Paper.from(paper, "2026-12", entry.put("kind", "delivery")).guideKey() != null)
            throw new AssertionError("配送单不附速查");
        paper.delete();
        if (args.length == 3) {
            inputs = new ArrayList<>(Collections.singletonList(new File(args[0])));
            copies = new ArrayList<>(Collections.singletonList(2));
            try (SortGuides tail = new SortGuides()) {
                tail.append(dir, Collections.singletonList("123"), k -> Files.readAllBytes(new File(args[1]).toPath()),
                        inputs, copies);
                System.out.println("合并后页数 " + PdfMerger.merge(inputs, copies, new File(args[2]), null).pages);
            }
        }
        dir.delete();
        System.out.println("SortGuidesTest OK");
    }
}
