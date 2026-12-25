package com.zhimei.print;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

/** 纯 JVM 回归：门号映射与 PDF 矢量水印叠加，不依赖 Android SDK。 */
public final class DoorWatermarkTest {
    public static void main(String[] args) throws Exception {
        eq(null, DoorWatermark.doorLabel("雾灯", false), "雾灯不加水印");
        eq("11号门", DoorWatermark.doorLabel("后轮眉后段", false), "轮眉后段 11 号门");
        eq("11号门", DoorWatermark.doorLabel("左后轮眉后段", false), "轮眉后段前缀");
        eq("21号门", DoorWatermark.doorLabel("前轮眉前段", false), "前轮眉前段 21 号门");
        eq("4号门", DoorWatermark.doorLabel("门下装饰板", false), "其他部位 4 号门");
        eq("4号门", DoorWatermark.doorLabel("后轮眉前段", false), "后轮眉前段 4 号门");
        eq(null, DoorWatermark.doorLabel("门下装饰板", true), "配送单不加水印");

        byte[] blank = minimalPdf("plain");
        eq(null, DoorWatermark.content(null, 0, 0, 595, 842), "空门号不生成水印");
        if (DoorWatermark.content("4号门", 0, 0, 595, 842) == null) throw new AssertionError("水印内容为空");
        byte[] marked = PdfMerger.applyWatermark(blank, "21号门");
        if (marked == blank) throw new AssertionError("未叠加门号水印");
        if (count(marked, "0.55 g") != 1) throw new AssertionError("水印页数不对");
        if (!contains(marked, "/Contents [")) throw new AssertionError("水印应置于原内容之下");
        Ps ps = parseContents(marked);
        if (!ps.firstContents.contains("0.55 g")) throw new AssertionError("水印必须先画在原内容之前");
        if (!ps.secondContents.contains("plain")) throw new AssertionError("原内容应画在水印之后");
        byte[] summary = summaryPdf();
        byte[] door = PdfMerger.applyWatermark(summary, "11号门");
        if (count(door, "0.55 g") != 1) throw new AssertionError("汇总页未加水印");
        byte[] fog = PdfMerger.applyWatermark(summary, null);
        if (fog != summary) throw new AssertionError("空门号应保持原文件");

        java.io.File dir = Files.createTempDirectory("door-watermark-test").toFile();
        java.io.File a = new java.io.File(dir, "a.pdf");
        Files.write(a.toPath(), summaryPdf());
        java.io.File out = new java.io.File(dir, "out.pdf");
        PdfMerger.Result result = PdfMerger.merge(
                Arrays.asList(a), Arrays.asList(2), Arrays.asList("4号门"), out, null);
        if (result.pages != 2) throw new AssertionError("pages=" + result.pages);
        byte[] merged = Files.readAllBytes(out.toPath());
        if (count(merged, "0.55 g") != 1) throw new AssertionError("重复份应共用同一个水印流");
        if (!contains(merged, "/MediaBox [0 0 595 842]")) throw new AssertionError("页面尺寸丢失");
        System.out.println("DoorWatermarkTest OK");
    }

    private static final class Ps {
        String firstContents = "", secondContents = "";
    }

    private static Ps parseContents(byte[] pdf) {
        String text = new String(pdf, StandardCharsets.ISO_8859_1);
        java.util.regex.Matcher match = java.util.regex.Pattern
                .compile("/Contents \\[(\\d+) 0 R (\\d+) 0 R\\]").matcher(text);
        if (!match.find()) throw new AssertionError("缺少水印内容流数组");
        Ps out = new Ps();
        out.firstContents = streamText(text, match.group(1));
        out.secondContents = streamText(text, match.group(2));
        return out;
    }

    private static String streamText(String pdf, String id) {
        java.util.regex.Matcher match = java.util.regex.Pattern
                .compile("(?:^|\\n)" + id + " 0 obj\\n[\\s\\S]*?stream\\n([\\s\\S]*?)\\nendstream")
                .matcher(pdf);
        if (!match.find()) throw new AssertionError("缺少内容流 " + id);
        return match.group(1);
    }

    private static byte[] summaryPdf() throws Exception {
        byte[] summary = "零件汇总".getBytes(StandardCharsets.UTF_16BE);
        ByteArrayOutputStream content = new ByteArrayOutputStream();
        content.write("BT /F1 12 Tf 20 100 Td (".getBytes(StandardCharsets.US_ASCII));
        content.write(summary);
        content.write(") Tj ET".getBytes(StandardCharsets.US_ASCII));
        return minimalPdf(content.toByteArray());
    }

    private static byte[] minimalPdf(String text) throws Exception {
        return minimalPdf(("BT /F1 12 Tf 20 100 Td (" + text + ") Tj ET").getBytes(StandardCharsets.US_ASCII));
    }

    private static byte[] minimalPdf(byte[] content) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        StringBuilder s = new StringBuilder();
        s.append("%PDF-1.4\n");
        int[] offsets = new int[6];
        offsets[1] = s.length();
        s.append("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");
        offsets[2] = s.length();
        s.append("2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n");
        offsets[3] = s.length();
        s.append("3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>\nendobj\n");
        offsets[4] = s.length();
        out.write(s.toString().getBytes(StandardCharsets.US_ASCII));
        out.write(("4 0 obj\n<< /Length " + content.length + " >>\nstream\n").getBytes(StandardCharsets.US_ASCII));
        out.write(content);
        out.write("\nendstream\nendobj\n".getBytes(StandardCharsets.US_ASCII));
        offsets[5] = out.size();
        out.write("5 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>\nendobj\n".getBytes(StandardCharsets.US_ASCII));
        int xref = out.size();
        StringBuilder x = new StringBuilder();
        x.append("xref\n0 6\n0000000000 65535 f \n");
        for (int i = 1; i <= 5; i++) x.append(String.format("%010d 00000 n \n", offsets[i]));
        x.append("trailer\n<< /Size 6 /Root 1 0 R >>\nstartxref\n").append(xref).append("\n%%EOF\n");
        out.write(x.toString().getBytes(StandardCharsets.US_ASCII));
        return out.toByteArray();
    }

    private static int count(byte[] haystack, String needle) {
        byte[] n = needle.getBytes(StandardCharsets.US_ASCII);
        int count = 0;
        outer:
        for (int i = 0; i <= haystack.length - n.length; i++) {
            for (int j = 0; j < n.length; j++) {
                if (haystack[i + j] != n[j]) continue outer;
            }
            count++;
        }
        return count;
    }

    private static boolean contains(byte[] haystack, String needle) {
        return count(haystack, needle) > 0;
    }

    private static void eq(Object expected, Object actual, String label) {
        if (!java.util.Objects.equals(expected, actual)) {
            throw new AssertionError(label + ": expected " + expected + " but was " + actual);
        }
    }
}
