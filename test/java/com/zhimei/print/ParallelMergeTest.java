package com.zhimei.print;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** 纯 JVM 回归：超过 6 份输入走并行预处理路径时，页数、顺序、份数与水印仍与单线程语义一致。 */
public final class ParallelMergeTest {
    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("zhimei-parallel-merge");
        final int count = 9;
        List<java.io.File> inputs = new ArrayList<>();
        List<Integer> copies = new ArrayList<>();
        List<String> doors = new ArrayList<>();
        int expected = 0;
        int watermarked = 0;
        for (int i = 0; i < count; i++) {
            java.io.File f = dir.resolve("doc-" + i + ".pdf").toFile();
            int pages = (i % 2 == 0) ? 1 : 2;
            Files.write(f.toPath(), pdf(i, pages));
            inputs.add(f);
            int c = (i % 3 == 1) ? 2 : 1;
            copies.add(c);
            expected += pages * c;
            String door = (i % 2 == 0) ? "4号门" : null;
            doors.add(door);
            if (door != null) watermarked++;
        }
        java.io.File out = dir.resolve("merged.pdf").toFile();
        PdfMerger.Result result = PdfMerger.merge(inputs, copies, doors, out, null);
        if (result.pages != expected) throw new AssertionError("pages=" + result.pages + " expected=" + expected);
        if (PdfMerger.pageCount(out) != expected) throw new AssertionError("merged parse mismatch");
        byte[] bytes = Files.readAllBytes(out.toPath());
        // 页面顺序：每份纸单的标记按输入顺序依次出现在输出里。
        int cursor = -1;
        for (int i = 0; i < count; i++) {
            int at = indexOf(bytes, ("DOC" + i + " ").getBytes(StandardCharsets.US_ASCII), cursor + 1);
            if (at < 0) throw new AssertionError("missing marker " + i);
            cursor = at;
        }
        int marks = countBytes(bytes, "0.55 g");
        if (marks != watermarked) throw new AssertionError("watermarks=" + marks + " expected=" + watermarked);
        System.out.println("ParallelMergeTest OK " + count + " files, " + expected + " pages");
    }

    private static byte[] pdf(int docId, int pageCount) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int[] offsets = new int[3 + pageCount * 2];
        StringBuilder body = new StringBuilder("%PDF-1.4\n");
        offsets[1] = body.length();
        body.append("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");
        StringBuilder kids = new StringBuilder();
        for (int i = 0; i < pageCount; i++) {
            if (i > 0) kids.append(' ');
            kids.append(3 + i * 2).append(" 0 R");
        }
        offsets[2] = body.length();
        body.append("2 0 obj\n<< /Type /Pages /Kids [").append(kids)
                .append("] /Count ").append(pageCount).append(" >>\nendobj\n");
        for (int i = 0; i < pageCount; i++) {
            int page = 3 + i * 2;
            int content = page + 1;
            offsets[page] = body.length();
            body.append(page).append(" 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Contents ")
                    .append(content).append(" 0 R >>\nendobj\n");
            String text = "BT /F1 12 Tf 20 100 Td (DOC" + docId + " P" + (i + 1) + ") Tj ET";
            offsets[content] = body.length();
            body.append(content).append(" 0 obj\n<< /Length ").append(text.length())
                    .append(" >>\nstream\n").append(text).append("\nendstream\nendobj\n");
        }
        out.write(body.toString().getBytes(StandardCharsets.US_ASCII));
        int xref = out.size();
        body = new StringBuilder();
        body.append("xref\n0 ").append(3 + pageCount * 2).append("\n0000000000 65535 f \n");
        for (int i = 1; i < 3 + pageCount * 2; i++) {
            body.append(String.format("%010d 00000 n \n", offsets[i]));
        }
        body.append("trailer\n<< /Size ").append(3 + pageCount * 2)
                .append(" /Root 1 0 R >>\nstartxref\n").append(xref).append("\n%%EOF\n");
        out.write(body.toString().getBytes(StandardCharsets.US_ASCII));
        return out.toByteArray();
    }

    private static int indexOf(byte[] haystack, byte[] needle, int from) {
        outer:
        for (int i = Math.max(0, from); i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) continue outer;
            }
            return i;
        }
        return -1;
    }

    private static int countBytes(byte[] haystack, String needle) {
        byte[] n = needle.getBytes(StandardCharsets.US_ASCII);
        int count = 0;
        int cursor = 0;
        while (true) {
            int at = indexOf(haystack, n, cursor);
            if (at < 0) return count;
            count++;
            cursor = at + n.length;
        }
    }
}
