package com.zhimei.print;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** 纯 JVM 回归：单页排序单自动两份、配送单固定一份与多页排序单不重复。 */
public final class PrintCopiesTest {
    private static int checks;

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("zhimei-copies-test");
        java.io.File one = dir.resolve("美辰-雾灯-第1序-看板RLN1-出库单PDO1.pdf").toFile();
        java.io.File two = dir.resolve("美辰-雾灯-第2序-看板RLN2-出库单PDO2.pdf").toFile();
        java.io.File delivery = dir.resolve("物产-看板件配送单-左翼子板盖板-看板RLN9.pdf").toFile();
        Files.write(one.toPath(), pdf(1));
        Files.write(two.toPath(), pdf(2));
        Files.write(delivery.toPath(), pdf(1));

        Paper boardOne = Paper.from(one, "2026-12", null);
        Paper boardTwo = Paper.from(two, "2026-12", null);
        Paper tag = Paper.from(delivery, "2026-12", null);
        if (boardOne == null || boardTwo == null || tag == null) {
            throw new AssertionError("paper parse failed");
        }
        eq("one-page board detected", 1, boardOne.pages());
        eq("two-page board detected", 2, boardTwo.pages());
        eq("single-page board auto two", 2, boardOne.copiesFor(1, true));
        eq("single-page board respects switch off", 1, boardOne.copiesFor(1, false));
        eq("single-page board keeps higher requested", 3, boardOne.copiesFor(3, true));
        eq("single-page board caps at max", 5, boardOne.copiesFor(5, true));
        eq("multi-page board stays one", 1, boardTwo.copiesFor(1, true));
        eq("multi-page board respects requested", 2, boardTwo.copiesFor(2, true));
        eq("delivery stays one with switch on", 1, tag.copiesFor(1, true));
        eq("delivery stays one with requested five", 1, tag.copiesFor(5, true));

        // 合并器按每份实际份数排版：单页排序单 2 份，多页 1 份，配送单 1 份。
        java.io.File merged = dir.resolve("merged.pdf").toFile();
        PdfMerger.Result result = PdfMerger.merge(
                java.util.Arrays.asList(one, two, delivery),
                java.util.Arrays.asList(
                        boardOne.copiesFor(1, true),
                        boardTwo.copiesFor(1, true),
                        tag.copiesFor(1, true)),
                merged, null);
        eq("merged pages include auto copy", 2 + 2 + 1, result.pages);
        eq("merged file parses to same pages", 2 + 2 + 1, PdfMerger.pageCount(merged));
        System.out.println("PrintCopiesTest OK " + checks + " checks");
    }

    private static byte[] pdf(int pageCount) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int[] offsets = new int[3 + pageCount * 2];
        StringBuilder body = new StringBuilder("%PDF-1.4\n");
        int id = 1;
        offsets[id] = body.length();
        body.append("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");
        id = 2;
        StringBuilder kids = new StringBuilder();
        for (int i = 0; i < pageCount; i++) {
            if (i > 0) kids.append(' ');
            kids.append(3 + i * 2).append(" 0 R");
        }
        offsets[id] = body.length();
        body.append("2 0 obj\n<< /Type /Pages /Kids [").append(kids)
                .append("] /Count ").append(pageCount).append(" >>\nendobj\n");
        for (int i = 0; i < pageCount; i++) {
            int page = 3 + i * 2;
            int content = page + 1;
            offsets[page] = body.length();
            body.append(page).append(" 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Contents ")
                    .append(content).append(" 0 R >>\nendobj\n");
            String text = "BT /F1 12 Tf 20 100 Td (P" + (i + 1) + ") Tj ET";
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

    private static void eq(String label, int expected, int actual) {
        checks++;
        if (expected != actual) {
            throw new AssertionError(label + ": expected " + expected + " but was " + actual);
        }
    }
}
