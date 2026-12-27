package com.zhimei.print;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.Inflater;

/**
 * 把多份 PDF 合成一份，保留原始页面的矢量文字与图片，不栅格化。
 *
 * <p>只做「页面搬运」：解析每份 PDF 的对象、沿页面树取出每一页，把页面的
 * Resources / Contents / Group 以及它们引用到的对象复制到新文档，最后重写
 * 交叉引用表。源文档里的表单、书签、注释与结构树不参与打印，也不复制；
 * 页面尺寸、旋转、透明组与字体保持原样。</p>
 *
 * <p>支持 PDF 1.0–1.7 的经典 xref 表、xref 流、对象流与增量更新；遇到加密、
 * 未知过滤器或损坏的对象时直接失败，由调用方退回逐份打印，绝不静默丢页。</p>
 *
 * <p>可以按「打印份数」重复：每份排序单选出的页连续搬 `copies` 遍，输出就是
 * 左后、左后、右后、右后；看板件配送单是随货标签，永远只搬 1 遍。重复的页共用
 * 同一份字体与图片对象，文件不会成倍变大。</p>
 */
final class PdfMerger {
    /** 合并上限：纸单场景远小于这个数，封顶只防坏文件把内存吃光。 */
    private static final int MAX_PAGES = 800;
    /** 打印份数上限。再多就不是「人手一份」，而是批量印刷了。 */
    static final int MAX_COPIES = 5;
    private static final long MAX_INPUT_BYTES = 64L * 1024 * 1024;
    private static final long MAX_OUTPUT_BYTES = 192L * 1024 * 1024;
    private static final int MAX_OBJECTS_PER_DOC = 200_000;
    private static final byte[] SUMMARY_TEXT = "零件汇总".getBytes(StandardCharsets.UTF_16BE);

    private PdfMerger() {}

    interface Progress {
        /** 在 IO 线程调用；done 从 1 开始，total 是文件数。 */
        void onFile(int done, int total, String name);
    }

    static final class Result {
        final int pages;
        final int files;
        final long bytes;

        Result(int pages, int files, long bytes) {
            this.pages = pages;
            this.files = files;
            this.bytes = bytes;
        }
    }

    static final class MergeException extends Exception {
        private static final long serialVersionUID = 1L;

        MergeException(String message) {
            super(message);
        }

        MergeException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** 只读取页数，用于单页排序单自动两份；不重排、不改原文件。 */
    static int pageCount(File input) throws MergeException {
        if (input == null || !input.isFile()) {
            throw new MergeException("纸单不存在：" + (input == null ? "" : input.getName()));
        }
        if (input.length() > MAX_INPUT_BYTES) {
            throw new MergeException("单份 PDF 太大：" + input.getName());
        }
        Doc doc = Doc.parse(read(input));
        if (doc.encrypted) throw new MergeException("PDF 已加密，无法读取页数：" + input.getName());
        return doc.pages().size();
    }

    static Result merge(List<File> inputs, File output, int copies, Progress progress)
            throws MergeException {
        if (copies < 1 || copies > MAX_COPIES) {
            throw new MergeException("打印份数须在 1 到 " + MAX_COPIES + " 之间");
        }
        List<Integer> perInput = new ArrayList<>();
        if (inputs != null) {
            for (int i = 0; i < inputs.size(); i++) perInput.add(copies);
        }
        return merge(inputs, perInput, output, progress);
    }

    /**
     * 每份输入各自带打印份数：看板件配送单固定 1 份，排序单跟随用户选的份数。
     * 份数为 1 的纸单照原页搬运，不会被重复。
     */
    static Result merge(List<File> inputs, List<Integer> copiesPerInput, File output,
                        Progress progress) throws MergeException {
        return merge(inputs, copiesPerInput, null, output, progress);
    }

    /**
     * 每份输入可带自己的门号水印：只叠加在含「零件汇总」的页，原页矢量内容不变。
     * 雾灯与看板件配送单传 null，其余按 4 / 11 / 21 号门。
     */
    static Result merge(List<File> inputs, List<Integer> copiesPerInput, List<String> doors,
                        File output, Progress progress) throws MergeException {
        if (inputs == null || inputs.isEmpty()) {
            throw new MergeException("没有要合并的纸单");
        }
        if (copiesPerInput == null || copiesPerInput.size() != inputs.size()) {
            throw new MergeException("合并份数与纸单数量不一致");
        }
        Target target = new Target();
        int totalPages = 0;
        long totalBytes = 0;
        boolean repeated = false;
        int inputCount = inputs.size();
        // 输入超过 6 份时把「读取 + 解析 + 水印识别」分给 4 个后台线程并行做，
        // 页面复制与页数校验仍按原顺序在主线程完成，输出与单线程完全一致。
        java.util.concurrent.ExecutorService pool = inputCount > 6
                ? java.util.concurrent.Executors.newFixedThreadPool(
                Math.min(4, Math.max(2, Runtime.getRuntime().availableProcessors() >> 1)), r -> {
                    Thread t = new Thread(r, "pdf-merge");
                    t.setDaemon(true);
                    return t;
                })
                : null;
        final int window = 8;
        java.util.ArrayDeque<java.util.concurrent.Future<Prepared>> inflight =
                new java.util.ArrayDeque<>();
        try {
            int submitted = 0;
            for (int index = 0; index < inputCount; index++) {
                if (pool != null) {
                    final int at = index;
                    while (submitted < inputCount && submitted < index + window) {
                        final int slot = submitted++;
                        inflight.add(pool.submit(() -> prepareInput(inputs.get(slot),
                                doors != null && slot < doors.size() ? doors.get(slot) : null)));
                    }
                    Prepared prepared;
                    try {
                        prepared = inflight.poll().get();
                    } catch (java.util.concurrent.ExecutionException wrapped) {
                        Throwable cause = wrapped.getCause();
                        if (cause instanceof MergeException) throw (MergeException) cause;
                        throw new MergeException(cause.getMessage() == null
                                ? String.valueOf(cause) : cause.getMessage(), cause);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new MergeException("合并被中断");
                    }
                    File input = inputs.get(index);
                    Integer rawCopies = copiesPerInput.get(index);
                    int copies = rawCopies == null ? 1 : rawCopies;
                    validateCopies(copies);
                    totalBytes += input.length();
                    if (totalBytes > MAX_INPUT_BYTES) {
                        throw new MergeException("所选纸单总量太大，请分批打印");
                    }
                    totalPages = accountPages(prepared.pages.size() * copies, totalPages, copies, repeated);
                    repeated |= copies > 1;
                    try {
                        target.add(prepared.doc, prepared.pages, copies, null, prepared.overlays);
                    } catch (MergeException error) {
                        throw new MergeException("复制页面失败 · " + input.getName() + "：" + error.getMessage(), error);
                    }
                    if (progress != null) progress.onFile(index + 1, inputCount, input.getName());
                    continue;
                }
                File input = inputs.get(index);
                Integer rawCopies = copiesPerInput.get(index);
                int copies = rawCopies == null ? 1 : rawCopies;
                validateCopies(copies);
                if (input == null || !input.isFile()) {
                    throw new MergeException("纸单不存在：" + (input == null ? "" : input.getName()));
                }
                if (input.length() > MAX_INPUT_BYTES) {
                    throw new MergeException("单份 PDF 太大，无法合并：" + input.getName());
                }
                totalBytes += input.length();
                if (totalBytes > MAX_INPUT_BYTES) {
                    throw new MergeException("所选纸单总量太大，请分批打印");
                }
                Prepared prepared = prepareInput(input,
                        doors != null && index < doors.size() ? doors.get(index) : null);
                totalPages = accountPages(prepared.pages.size() * copies, totalPages, copies, repeated);
                repeated |= copies > 1;
                try {
                    target.add(prepared.doc, prepared.pages, copies, null, prepared.overlays);
                } catch (MergeException error) {
                    throw new MergeException("复制页面失败 · " + input.getName() + "：" + error.getMessage(), error);
                }
                if (progress != null) {
                    progress.onFile(index + 1, inputCount, input.getName());
                }
            }
        } finally {
            if (pool != null) pool.shutdownNow();
        }
        if (totalPages == 0) {
            throw new MergeException("没有可打印的页面");
        }
        byte[] bytes = target.write();
        if (bytes.length > MAX_OUTPUT_BYTES) {
            throw new MergeException("合并后的 PDF 太大，请分批打印");
        }
        // 自己再读一遍：确认交叉引用、页面树与页数都能被独立解析。
        try {
            Doc check = Doc.parse(bytes);
            int count = check.pages().size();
            if (count != totalPages) {
                throw new MergeException("合并结果页数不一致：应为 " + totalPages + "，实际 " + count);
            }
        } catch (MergeException error) {
            throw new MergeException("合并结果校验失败：" + error.getMessage(), error);
        }
        writeAtomically(output, bytes);
        return new Result(totalPages, inputs.size(), bytes.length);
    }

    private static final class Prepared {
        final Doc doc;
        final List<Page> pages;
        final Map<Integer, byte[]> overlays;

        Prepared(Doc doc, List<Page> pages, Map<Integer, byte[]> overlays) {
            this.doc = doc;
            this.pages = pages;
            this.overlays = overlays;
        }
    }

    private static void validateCopies(int copies) throws MergeException {
        if (copies < 1 || copies > MAX_COPIES) {
            throw new MergeException("打印份数须在 1 到 " + MAX_COPIES + " 之间");
        }
    }

    private static int accountPages(int added, int totalPages, int copies, boolean repeated)
            throws MergeException {
        int next = totalPages + added;
        if (next > MAX_PAGES) {
            throw new MergeException(repeated || copies > 1
                    ? "合并后超过 " + MAX_PAGES + " 页（含打印份数），请减少份数或分批打印"
                    : "合并后超过 " + MAX_PAGES + " 页，请分批打印");
        }
        return next;
    }

    /** 单份输入的读取、配送单补全、解析、页面树读取与水印识别（可在后台线程执行）。 */
    private static Prepared prepareInput(File input, String door) throws MergeException {
        if (input == null || !input.isFile()) {
            throw new MergeException("纸单不存在：" + (input == null ? "" : input.getName()));
        }
        if (input.length() > MAX_INPUT_BYTES) {
            throw new MergeException("单份 PDF 太大，无法合并：" + input.getName());
        }
        String inputName = input.getName();
        byte[] raw = read(input);
        Doc doc = null;
        if (inputName.contains("看板件配送单")) {
            // 配送单可能缺编号/条码：同一份解析结果直接用于补全，补全改写了再重新解析。
            String deliveryNo = deliveryNumber(inputName);
            if (deliveryNo != null) {
                try {
                    Doc parsed = Doc.parse(raw);
                    if (!parsed.encrypted) {
                        byte[] fixed = repairDelivery(parsed, raw, inputName, deliveryNo);
                        if (fixed != raw) {
                            raw = fixed;
                        } else {
                            doc = parsed;
                        }
                    }
                } catch (Exception ignored) {
                    doc = null;
                }
            }
        }
        if (doc == null) {
            try {
                doc = Doc.parse(raw);
            } catch (MergeException error) {
                throw new MergeException("解析失败 · " + inputName + "：" + error.getMessage(), error);
            }
        }
        if (doc.encrypted) {
            throw new MergeException("PDF 已加密，无法合并：" + inputName);
        }
        List<Page> pages;
        try {
            pages = doc.pages();
        } catch (MergeException error) {
            throw new MergeException("页面树读不出来 · " + inputName + "：" + error.getMessage(), error);
        }
        if (pages.isEmpty()) {
            throw new MergeException("PDF 没有页面：" + inputName);
        }
        Map<Integer, byte[]> overlays = null;
        if (door != null && !door.isEmpty()) {
            overlays = watermarkOverlays(doc, pages, door);
        }
        return new Prepared(doc, pages, overlays);
    }

    private static byte[] read(File file) throws MergeException {
        if (file.length() > MAX_INPUT_BYTES) {
            throw new MergeException("文件太大");
        }
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] data = new byte[(int) file.length()];
            int offset = 0;
            while (offset < data.length) {
                int count = in.read(data, offset, data.length - offset);
                if (count < 0) {
                    break;
                }
                offset += count;
            }
            if (offset != data.length) {
                throw new MergeException("文件读取不完整");
            }
            return data;
        } catch (MergeException error) {
            throw error;
        } catch (Exception error) {
            throw new MergeException("读取失败：" + error.getMessage(), error);
        }
    }

    private static void writeAtomically(File output, byte[] bytes) throws MergeException {
        File parent = output.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new MergeException("无法创建合并缓存目录");
        }
        File temporary = new File(parent, output.getName() + ".tmp-"
                + Long.toHexString(System.nanoTime()));
        try {
            try (FileOutputStream out = new FileOutputStream(temporary)) {
                out.write(bytes);
                out.getFD().sync();
            }
            if (!temporary.renameTo(output)) {
                if (!output.delete() || !temporary.renameTo(output)) {
                    throw new MergeException("合并结果写不进去");
                }
            }
        } catch (MergeException error) {
            //noinspection ResultOfMethodCallIgnored
            temporary.delete();
            throw error;
        } catch (Exception error) {
            //noinspection ResultOfMethodCallIgnored
            temporary.delete();
            throw new MergeException("合并结果写不进去：" + error.getMessage(), error);
        }
    }


    // ------------------------------------------------------------------ 门号水印

    /** 单份 PDF 输出水印副本；原始文件与缓存保持不变。份数、页数不变。 */
    static byte[] applyWatermark(byte[] raw, String door) throws MergeException {
        if (raw == null || door == null || door.isEmpty()) return raw;
        Doc doc = Doc.parse(raw);
        if (doc.encrypted) throw new MergeException("PDF 已加密，无法加水印");
        List<Page> pages = doc.pages();
        Map<Integer, byte[]> overlays = watermarkOverlays(doc, pages, door);
        if (overlays == null || overlays.isEmpty()) return raw;
        Target target = new Target();
        target.add(doc, pages, 1, null, overlays);
        return target.write();
    }

    private static Map<Integer, byte[]> watermarkOverlays(Doc doc, List<Page> pages, String door)
            throws MergeException {
        List<Page> hits = new ArrayList<>();
        for (Page page : pages) {
            try {
                if (pageHasSummary(doc, page.contents, 0)) hits.add(page);
            } catch (MergeException ignored) {
                // 不支持的过滤器只影响识别，最后仍有末页兜底。
            }
        }
        if (hits.isEmpty() && !pages.isEmpty()) hits.add(pages.get(pages.size() - 1));
        Map<Integer, byte[]> overlays = new HashMap<>();
        for (Page page : hits) {
            double[] box = pageBox(doc, page);
            byte[] content = DoorWatermark.content(door, box[0], box[1], box[2], box[3]);
            if (content != null) overlays.put(page.objNum, content);
        }
        return overlays.isEmpty() ? null : overlays;
    }

    private static final byte[] SUMMARY_HEX =
            "96f64ef66c47603b".getBytes(StandardCharsets.US_ASCII);

    /** 逐流识别「零件汇总」页：不解码后再拼接整页字节，省掉每页一次 ByteArrayOutputStream 拷贝。 */
    private static boolean pageHasSummary(Doc doc, Obj object, int depth) throws MergeException {
        if (object == null) return false;
        if (depth > 16) throw new MergeException("页面内容层级过深");
        Obj value = doc.resolve(object);
        if (value instanceof PStream) {
            return containsSummary(doc.decode((PStream) value));
        }
        if (value instanceof PArray) {
            for (Obj item : ((PArray) value).items) {
                if (pageHasSummary(doc, item, depth + 1)) return true;
            }
        }
        return false;
    }

    private static boolean containsSummary(byte[] content) {
        if (contains(content, SUMMARY_TEXT)) return true;
        // 兼容用十六进制字符串写 Unicode 的生成器：直接在字节上做大小写无关匹配，
        // 不再把整页内容复制成 String 再 toLowerCase（合并 200 份时这里占一半以上耗时）。
        return containsAsciiIgnoreCase(content, SUMMARY_HEX);
    }

    private static boolean containsAsciiIgnoreCase(byte[] haystack, byte[] lowerNeedle) {
        int n = haystack.length;
        int m = lowerNeedle.length;
        if (m == 0 || n < m) return false;
        byte first = lowerNeedle[0];
        byte firstUpper = (byte) (first >= 'a' && first <= 'z' ? first - 32 : first);
        outer:
        for (int i = 0; i <= n - m; i++) {
            byte b = haystack[i];
            if (b != first && b != firstUpper) continue;
            for (int j = 1; j < m; j++) {
                byte h = haystack[i + j];
                if (h >= 'A' && h <= 'Z') h = (byte) (h + 32);
                if (h != lowerNeedle[j]) continue outer;
            }
            return true;
        }
        return false;
    }

    private static double[] pageBox(Doc doc, Page page) {
        try {
            Obj resolved = doc.resolve(page.mediaBox);
            if (resolved instanceof PArray && ((PArray) resolved).items.size() == 4) {
                List<Obj> items = ((PArray) resolved).items;
                double[] values = new double[4];
                boolean valid = true;
                for (int i = 0; i < 4; i++) {
                    Obj item = doc.resolve(items.get(i));
                    if (!(item instanceof PNumber)) { valid = false; break; }
                    values[i] = ((PNumber) item).asDouble();
                }
                if (valid && values[2] > values[0] && values[3] > values[1]) {
                    return new double[]{values[0], values[1],
                            values[2] - values[0], values[3] - values[1]};
                }
            }
        } catch (MergeException ignored) {
            // 非法 MediaBox 退回 A4。
        }
        return new double[]{0, 0, 595.276, 841.89};
    }

    // ------------------------------------------------------------------ 配送单补全

    /**
     * WMS 刚出单时，报表偶尔还没带上「配送编号」文本和由它生成的 Code128 条码。
     * 这里不改页面尺寸与已有内容，只在原来空着的编号格位和条码格位补上编号与矢量条码。
     * 已经带编号的 PDF、非配送单或无法识别的 PDF 原样返回。
     */
    static byte[] repairDelivery(byte[] raw, String fileName) {
        String deliveryNo = deliveryNumber(fileName);
        if (deliveryNo == null || raw == null || raw.length < 16) {
            return raw;
        }
        try {
            Doc doc = Doc.parse(raw);
            if (doc.encrypted) {
                return raw;
            }
            return repairDelivery(doc, raw, fileName, deliveryNo);
        } catch (Exception error) {
            // 补全是兜底增强：解析不了时保留原文件，让后续打印流程照旧处理。
            return raw;
        }
    }

    /** 已解析好的文档直接补全，避免合并路径把同一份配送单解析两次。 */
    private static byte[] repairDelivery(Doc doc, byte[] raw, String fileName, String deliveryNo) {
        try {
            List<Page> pages = doc.pages();
            Map<Integer, byte[]> overrides = new HashMap<>();
            byte[] title = "看板件配送单".getBytes(StandardCharsets.UTF_16BE);
            byte[] number = deliveryNo.getBytes(StandardCharsets.US_ASCII);
            for (Page page : pages) {
                byte[] content = pageContent(doc, page);
                if (content == null || !contains(content, title) || contains(content, number)) {
                    continue;
                }
                overrides.put(page.objNum, patchDeliveryContent(content, deliveryNo));
            }
            if (overrides.isEmpty()) {
                return raw;
            }
            Target target = new Target();
            target.add(doc, pages, 1, overrides);
            return target.write();
        } catch (Exception error) {
            return raw;
        }
    }

    private static String deliveryNumber(String fileName) {
        if (fileName == null || !fileName.contains("看板件配送单")) {
            return null;
        }
        int end = fileName.length();
        if (fileName.regionMatches(true, end - 4, ".pdf", 0, 4)) {
            end -= 4;
        }
        int at = fileName.indexOf("RLN", 0);
        if (at < 0 || at >= end) {
            return null;
        }
        String candidate = fileName.substring(at, end);
        if (candidate.length() <= 4 || !candidate.contains("-")) {
            return null;
        }
        for (int i = 0; i < candidate.length(); i++) {
            char c = candidate.charAt(i);
            if (!((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9') || c == '-')) {
                return null;
            }
        }
        return candidate;
    }

    private static byte[] pageContent(Doc doc, Page page) throws MergeException {
        if (page.contents == null) {
            return null;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        collectContent(doc, page.contents, out, 0);
        return out.toByteArray();
    }

    private static void collectContent(Doc doc, Obj object, ByteArrayOutputStream out, int depth)
            throws MergeException {
        if (depth > 16) {
            throw new MergeException("页面内容层级过深");
        }
        Obj value = doc.resolve(object);
        if (value instanceof PStream) {
            byte[] data = doc.decode((PStream) value);
            out.write(data, 0, data.length);
            out.write('\n');
        } else if (value instanceof PArray) {
            for (Obj item : ((PArray) value).items) {
                collectContent(doc, item, out, depth + 1);
            }
        }
    }

    private static byte[] patchDeliveryContent(byte[] content, String deliveryNo)
            throws MergeException {
        byte[] overlay = deliveryOverlay(deliveryNo);
        int end = content.length;
        while (end > 0 && isPdfSpace(content[end - 1])) {
            end--;
        }
        boolean wrapped = content.length >= 2 && content[0] == 'q'
                && (content[1] == '\n' || content[1] == '\r') && end > 0
                && content[end - 1] == 'Q';
        ByteArrayOutputStream out = new ByteArrayOutputStream(content.length + overlay.length + 8);
        if (wrapped) {
            out.write(content, 0, end - 1);
            out.write('\n');
            out.write(overlay, 0, overlay.length);
            out.write(content, end - 1, content.length - (end - 1));
        } else {
            out.write(content, 0, content.length);
            if (content.length == 0 || content[content.length - 1] != '\n') {
                out.write('\n');
            }
            out.write(overlay, 0, overlay.length);
        }
        return out.toByteArray();
    }

    private static boolean isPdfSpace(byte value) {
        return value == 0 || value == 9 || value == 10 || value == 12 || value == 13 || value == 32;
    }

    private static boolean contains(byte[] haystack, byte[] needle) {
        if (needle.length == 0 || haystack.length < needle.length) {
            return false;
        }
        outer:
        for (int i = 0; i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

    private static byte[] deliveryOverlay(String deliveryNo) throws MergeException {
        StringBuilder ops = new StringBuilder(2048);
        ops.append("q\n");
        // 白色底只盖条码格位，数字和条码保持黑色矢量。
        ops.append("1 g\n9 12.43 213 40.57 re f\n");
        ops.append("0 g\nBT\n/F1 7 Tf\n1 0 0 1 56.14 148.26 Tm\n(");
        ops.append(deliveryNo);
        ops.append(")Tj\nET\n");
        appendCode128(ops, deliveryNo);
        ops.append("Q\n");
        return ops.toString().getBytes(StandardCharsets.US_ASCII);
    }

    private static final String[] CODE128 = {
            "212222", "222122", "222221", "121223", "121322", "131222", "122213", "122312",
            "132212", "221213", "221312", "231212", "112232", "122132", "122231", "113222",
            "123122", "123221", "223211", "221132", "221231", "213212", "223112", "312131",
            "311222", "321122", "321221", "312212", "322112", "322211", "212123", "212321",
            "232121", "111323", "131123", "131321", "112313", "132113", "132311", "211313",
            "231113", "231311", "112133", "112331", "132131", "113123", "113321", "133121",
            "313121", "211331", "231131", "213113", "213311", "213131", "311123", "311321",
            "331121", "312113", "312311", "332111", "314111", "221411", "431111", "111224",
            "111422", "121124", "121421", "141122", "141221", "112214", "112412", "122114",
            "122411", "142112", "142211", "241211", "221114", "413111", "241112", "134111",
            "111242", "121142", "121241", "114212", "124112", "124211", "411212", "421112",
            "421211", "212141", "214121", "412121", "111143", "111341", "131141", "114113",
            "114311", "411113", "411311", "113141", "114131", "311141", "411131", "211412",
            "211214", "211232", "2331112"
    };

    private static void appendCode128(StringBuilder ops, String text) throws MergeException {
        int[] values = code128Symbols(text);
        int modules = 0;
        for (int value : values) {
            modules += value == 106 ? 13 : 11;
        }
        // 与 WMS 原版条码一致：213×40.57 的图片里，左右各留 5/210 白边，条码本体 200/210 宽。
        double left = 9.0 + 5.0 / 210.0 * 213.0;
        double width = 200.0 / 210.0 * 213.0;
        double y = 12.43;
        double height = 40.57;
        double module = width / modules;
        double x = left;
        ops.append("0 g\n");
        for (int value : values) {
            String pattern = CODE128[value];
            for (int i = 0; i < pattern.length(); i++) {
                double w = (pattern.charAt(i) - '0') * module;
                if ((i & 1) == 0) {
                    ops.append(format3(x)).append(' ').append(format3(y)).append(' ')
                            .append(format3(w)).append(' ').append(format3(height)).append(" re f\n");
                }
                x += w;
            }
        }
    }

    private static String format3(double value) {
        return String.format(Locale.ROOT, "%.3f", value);
    }

    private static int[] code128Symbols(String text) throws MergeException {
        List<Integer> values = new ArrayList<>();
        values.add(104); // START B
        boolean c = false;
        int i = 0;
        while (i < text.length()) {
            if (!c) {
                int run = 0;
                while (i + run < text.length() && digit(text.charAt(i + run))) {
                    run++;
                }
                if (run >= 6) {
                    values.add(99); // CODE C
                    c = true;
                    continue;
                }
                char ch = text.charAt(i);
                if (ch < 32 || ch > 126) {
                    throw new MergeException("配送编号含无法编码的字符");
                }
                values.add(ch - 32);
                i++;
            } else if (i + 1 < text.length() && digit(text.charAt(i))
                    && digit(text.charAt(i + 1))) {
                values.add((text.charAt(i) - '0') * 10 + (text.charAt(i + 1) - '0'));
                i += 2;
            } else {
                values.add(100); // CODE B
                c = false;
            }
        }
        int sum = values.get(0);
        for (int k = 1; k < values.size(); k++) {
            sum += k * values.get(k);
        }
        values.add(sum % 103);
        values.add(106); // STOP
        int[] out = new int[values.size()];
        for (int k = 0; k < out.length; k++) {
            out[k] = values.get(k);
        }
        return out;
    }

    private static boolean digit(char c) {
        return c >= '0' && c <= '9';
    }

    // ------------------------------------------------------------------ 写出

    private static final class Target {
        private final Map<Integer, Obj> objects = new TreeMap<>();
        private final int pagesId;
        private final int catalogId;
        private final List<Integer> pageIds = new ArrayList<>();
        private int nextId = 1;

        Target() {
            pagesId = alloc();
            catalogId = alloc();
            objects.put(pagesId, PNull.I);
            objects.put(catalogId, PNull.I);
        }

        int alloc() {
            return nextId++;
        }

        void put(int id, Obj object) {
            objects.put(id, object == null ? PNull.I : object);
        }

        void add(Doc doc, List<Page> pages, int copies) throws MergeException {
            add(doc, pages, copies, null, null);
        }

        void add(Doc doc, List<Page> pages, int copies,
                 Map<Integer, byte[]> contentOverrides) throws MergeException {
            add(doc, pages, copies, contentOverrides, null);
        }

        void add(Doc doc, List<Page> pages, int copies,
                 Map<Integer, byte[]> contentOverrides,
                 Map<Integer, byte[]> overlays) throws MergeException {
            doc.memo.clear();
            Map<Integer, Integer> overlayIds = new HashMap<>();
            if (overlays != null) {
                for (Map.Entry<Integer, byte[]> entry : overlays.entrySet()) {
                    int streamId = alloc();
                    objects.put(streamId, new PStream(new PDict(), entry.getValue()));
                    overlayIds.put(entry.getKey(), streamId);
                }
            }
            // 每份纸单连续重复 copies 次：左后、左后、右后、右后。
            // memo 不按份清空，重复的那几份共用字体与图片，文件不会成倍变大。
            for (Page page : repeated(pages, copies)) {
                int pageId = alloc();
                doc.memo.put(page.objNum, pageId);
                objects.put(pageId, PNull.I);
                PDict out = new PDict();
                out.put("Type", new PName("Page"));
                out.put("Parent", new PRef(pagesId));
                out.put("MediaBox", copyOr(doc, page.mediaBox, defaultBox()));
                Obj crop = page.cropBox;
                if (crop != null) {
                    out.put("CropBox", copyOr(doc, crop, null));
                }
                if (page.rotate != null) {
                    out.put("Rotate", copyOr(doc, page.rotate, null));
                }
                out.put("Resources", copyOr(doc, page.resources, new PDict()));
                byte[] override = contentOverrides == null ? null
                        : contentOverrides.get(page.objNum);
                Obj contents;
                if (override != null) {
                    int streamId = alloc();
                    objects.put(streamId, new PStream(new PDict(), override));
                    contents = new PRef(streamId);
                } else if (page.contents != null) {
                    contents = copyOr(doc, page.contents, null);
                } else {
                    int streamId = alloc();
                    objects.put(streamId, new PStream(new PDict(), new byte[0]));
                    contents = new PRef(streamId);
                }
                Integer overlayId = overlayIds.get(page.objNum);
                if (overlayId != null) {
                    // 水印先画（页面底层），原页文字、表格与条码后画在最上层，不被遮挡。
                    PArray combined = new PArray();
                    combined.items.add(new PRef(overlayId));
                    if (contents instanceof PArray) {
                        combined.items.addAll(((PArray) contents).items);
                    } else {
                        combined.items.add(contents);
                    }
                    contents = combined;
                }
                out.put("Contents", contents);
                if (page.group != null) {
                    out.put("Group", copyOr(doc, page.group, null));
                }
                if (page.userUnit != null) {
                    out.put("UserUnit", copyOr(doc, page.userUnit, null));
                }
                objects.put(pageId, out);
                pageIds.add(pageId);
            }
        }

        private Obj copyOr(Doc doc, Obj source, Obj fallback) throws MergeException {
            return source == null ? fallback : doc.copy(source, this);
        }

        /** 同一份纸单的页连续排 copies 遍；份数为 1 时原样返回，不多分配。 */
        private static List<Page> repeated(List<Page> pages, int copies) {
            if (copies <= 1) {
                return pages;
            }
            List<Page> out = new ArrayList<>(pages.size() * copies);
            for (int copy = 0; copy < copies; copy++) {
                out.addAll(pages);
            }
            return out;
        }

        private static Obj defaultBox() {
            PArray box = new PArray();
            box.items.add(new PNumber("0"));
            box.items.add(new PNumber("0"));
            box.items.add(new PNumber("612"));
            box.items.add(new PNumber("792"));
            return box;
        }

        private static Obj emptyStream() {
            return new PStream(new PDict(), new byte[0]);
        }

        byte[] write() throws MergeException {
            if (pageIds.isEmpty()) {
                throw new MergeException("没有页面");
            }
            PArray kids = new PArray();
            for (int id : pageIds) {
                kids.items.add(new PRef(id));
            }
            PDict pages = new PDict();
            pages.put("Type", new PName("Pages"));
            pages.put("Kids", kids);
            pages.put("Count", new PNumber(String.valueOf(pageIds.size())));
            objects.put(pagesId, pages);

            PDict catalog = new PDict();
            catalog.put("Type", new PName("Catalog"));
            catalog.put("Pages", new PRef(pagesId));
            PDict viewer = new PDict();
            viewer.put("PrintScaling", new PName("AppDefault"));
            catalog.put("ViewerPreferences", viewer);
            objects.put(catalogId, catalog);

            int infoId = alloc();
            PDict info = new PDict();
            info.put("Producer", new PString("Zhimei Print".getBytes(StandardCharsets.US_ASCII)));
            info.put("Creator", new PString("Zhimei Print".getBytes(StandardCharsets.US_ASCII)));
            info.put("CreationDate", new PString(pdfDate(System.currentTimeMillis())
                    .getBytes(StandardCharsets.US_ASCII)));
            objects.put(infoId, info);

            Out out = new Out(256 * 1024);
            out.ascii("%PDF-1.7\n");
            out.write('%');
            out.write(0xE2);
            out.write(0xE3);
            out.write(0xCF);
            out.write(0xD3);
            out.write('\n');

            // 对象号从 1 连续分配；offsets[0] 留给 free 项。
            int maxId = nextId - 1;
            long[] offsets = new long[maxId + 1];
            for (int id = 1; id <= maxId; id++) {
                Obj object = objects.get(id);
                if (object == null) {
                    object = PNull.I;
                }
                offsets[id] = out.size();
                out.number(id);
                out.ascii(" 0 obj\n");
                writeObject(out, object);
                out.ascii("\nendobj\n");
            }
            long xref = out.size();
            out.ascii("xref\n0 ");
            out.number(maxId + 1);
            out.ascii("\n0000000000 65535 f \n");
            for (int id = 1; id <= maxId; id++) {
                out.offsetLine(offsets[id]);
            }
            out.ascii("trailer\n<< /Size ");
            out.number(maxId + 1);
            out.ascii(" /Root ");
            out.number(catalogId);
            out.ascii(" 0 R /Info ");
            out.number(infoId);
            out.ascii(" 0 R /ID [<");
            byte[] id = randomId();
            out.hex(id);
            out.ascii("><");
            out.hex(id);
            out.ascii(">] >>\nstartxref\n");
            out.number(xref);
            out.ascii("\n%%EOF\n");
            return out.toByteArray();
        }

        private static byte[] randomId() {
            byte[] id = new byte[16];
            RANDOM.nextBytes(id);
            return id;
        }
    }

    private static final java.security.SecureRandom RANDOM = new java.security.SecureRandom();

    /** 无同步、免临时数组的 PDF 字节缓冲；写出阶段不再为每个记号分配小对象。 */
    private static final class Out extends ByteArrayOutputStream {
        Out(int size) {
            super(size);
        }

        @Override
        public void write(int b) {
            int c = count;
            if (c == buf.length) grow(1);
            buf[c] = (byte) b;
            count = c + 1;
        }

        @Override
        public void write(byte[] b, int off, int len) {
            if ((off | len | (b.length - (len + off)) | (off + len)) < 0) {
                throw new IndexOutOfBoundsException();
            }
            int need = count + len;
            if (need > buf.length) grow(len);
            System.arraycopy(b, off, buf, count, len);
            count = need;
        }

        private void grow(int extra) {
            int old = buf.length;
            int want = count + extra;
            int next = old + (old >> 1) + 16;
            if (next < want) next = want;
            if (next < 0) next = Integer.MAX_VALUE;
            buf = java.util.Arrays.copyOf(buf, next);
        }

        /** 直接按 ASCII 写字符串（调用方只传 ASCII 字面量或数字文本）。 */
        void ascii(String text) {
            int len = text.length();
            int need = count + len;
            if (need > buf.length) grow(len);
            byte[] b = buf;
            int c = count;
            for (int i = 0; i < len; i++) b[c + i] = (byte) text.charAt(i);
            count = c + len;
        }

        /** 十进制整数逐位写入，替代 Integer.toString 与 getBytes。 */
        void number(long value) {
            if (value == 0) {
                write('0');
                return;
            }
            if (value < 0) {
                write('-');
                value = -value;
            }
            int digits = 0;
            for (long probe = value; probe > 0; probe /= 10) digits++;
            if (count + digits > buf.length) grow(digits);
            int c = count + digits;
            while (value > 0) {
                buf[--c] = (byte) ('0' + value % 10);
                value /= 10;
            }
            count += digits;
        }

        /** xref 行：10 位偏移 + " 00000 n \n"（共 20 字节）。 */
        void offsetLine(long offset) {
            int c = count;
            if (c + 20 > buf.length) grow(20);
            byte[] b = buf;
            for (int i = 9; i >= 0; i--) {
                b[c + i] = (byte) ('0' + offset % 10);
                offset /= 10;
            }
            b[c + 10] = ' ';
            b[c + 11] = '0';
            b[c + 12] = '0';
            b[c + 13] = '0';
            b[c + 14] = '0';
            b[c + 15] = '0';
            b[c + 16] = ' ';
            b[c + 17] = 'n';
            b[c + 18] = ' ';
            b[c + 19] = '\n';
            count = c + 20;
        }

        void hex(byte[] bytes) {
            int need = count + bytes.length * 2;
            if (need > buf.length) grow(bytes.length * 2);
            byte[] b = buf;
            int c = count;
            for (byte value : bytes) {
                int v = value & 0xFF;
                b[c++] = (byte) HEX[v >>> 4];
                b[c++] = (byte) HEX[v & 15];
            }
            count = c;
        }
    }

    private static void writeObject(Out out, Obj object) throws MergeException {
        if (object instanceof PStream) {
            PStream stream = (PStream) object;
            PDict dict = new PDict();
            for (Map.Entry<String, Obj> entry : stream.dict.map.entrySet()) {
                if (!"Length".equals(entry.getKey())) {
                    dict.map.put(entry.getKey(), entry.getValue());
                }
            }
            dict.put("Length", new PNumber(String.valueOf(stream.data.length)));
            writeDict(out, dict);
            out.ascii("\nstream\n");
            out.write(stream.data, 0, stream.data.length);
            out.ascii("\nendstream");
            return;
        }
        if (object instanceof PDict) {
            writeDict(out, (PDict) object);
        } else if (object instanceof PArray) {
            writeArray(out, (PArray) object);
        } else if (object instanceof PName) {
            writeName(out, ((PName) object).name);
        } else if (object instanceof PString) {
            out.write('<');
            out.hex(((PString) object).bytes);
            out.write('>');
        } else if (object instanceof PRef) {
            out.number(((PRef) object).num);
            out.ascii(" 0 R");
        } else if (object instanceof PNumber) {
            out.ascii(((PNumber) object).raw);
        } else if (object instanceof PBool) {
            out.ascii(((PBool) object).value ? "true" : "false");
        } else {
            out.ascii("null");
        }
    }

    private static void writeDict(Out out, PDict dict) throws MergeException {
        out.ascii("<<");
        for (Map.Entry<String, Obj> entry : dict.map.entrySet()) {
            writeName(out, entry.getKey());
            out.write(' ');
            writeObject(out, entry.getValue() == null ? PNull.I : entry.getValue());
            out.write(' ');
        }
        out.ascii(">>");
    }

    private static void writeArray(Out out, PArray array) throws MergeException {
        out.write('[');
        for (int i = 0; i < array.items.size(); i++) {
            if (i > 0) out.write(' ');
            writeObject(out, array.items.get(i));
        }
        out.write(']');
    }

    private static void writeName(Out out, String name) {
        out.write('/');
        for (int i = 0; i < name.length(); i++) {
            int c = name.charAt(i) & 0xFF;
            if (c < 33 || c > 126 || c == '#' || c == '(' || c == ')' || c == '<'
                    || c == '>' || c == '[' || c == ']' || c == '{' || c == '}'
                    || c == '/' || c == '%') {
                out.write('#');
                out.write(HEX[c >>> 4]);
                out.write(HEX[c & 15]);
            } else {
                out.write(c);
            }
        }
    }

    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private static final java.time.format.DateTimeFormatter PDF_DATE =
            java.time.format.DateTimeFormatter.ofPattern("'D:'yyyyMMddHHmmss", Locale.CHINA)
                    .withZone(java.time.ZoneId.of("Asia/Shanghai"));

    private static String pdfDate(long millis) {
        return PDF_DATE.format(java.time.Instant.ofEpochMilli(millis)) + "+08'00'";
    }

    // ------------------------------------------------------------------ 对象模型

    private interface Obj {
    }

    private static final class PNull implements Obj {
        static final PNull I = new PNull();
    }

    private static final class PBool implements Obj {
        final boolean value;

        PBool(boolean value) {
            this.value = value;
        }
    }

    private static final class PNumber implements Obj {
        final String raw;

        PNumber(String raw) {
            this.raw = raw;
        }

        long asLong() throws MergeException {
            try {
                return Long.parseLong(raw);
            } catch (Exception error) {
                try {
                    double value = Double.parseDouble(raw);
                    if (!Double.isFinite(value)) {
                        throw new NumberFormatException();
                    }
                    return (long) value;
                } catch (Exception ignored) {
                    throw new MergeException("数字格式无效：" + raw);
                }
            }
        }

        double asDouble() throws MergeException {
            try {
                double value = Double.parseDouble(raw);
                if (!Double.isFinite(value)) {
                    throw new NumberFormatException();
                }
                return value;
            } catch (Exception ignored) {
                throw new MergeException("数字格式无效：" + raw);
            }
        }
    }

    private static final class PString implements Obj {
        final byte[] bytes;

        PString(byte[] bytes) {
            this.bytes = bytes;
        }
    }

    private static final class PName implements Obj {
        final String name;

        PName(String name) {
            this.name = name;
        }
    }

    private static final class PArray implements Obj {
        final List<Obj> items = new ArrayList<>();
    }

    private static final class PDict implements Obj {
        final LinkedHashMap<String, Obj> map = new LinkedHashMap<>();

        Obj get(String key) {
            return map.get(key);
        }

        void put(String key, Obj value) {
            map.put(key, value);
        }
    }

    private static final class PRef implements Obj {
        final int num;

        PRef(int num) {
            this.num = num;
        }
    }

    private static final class PStream implements Obj {
        final PDict dict;
        final byte[] data;

        PStream(PDict dict, byte[] data) {
            this.dict = dict;
            this.data = data;
        }
    }

    // ------------------------------------------------------------------ 解析

    private static final class Doc {
        final byte[] bytes;
        final Map<Integer, Obj> objects = new HashMap<>();
        final Map<Integer, KRef> compressed = new HashMap<>();
        final Map<Integer, Integer> memo = new HashMap<>();
        PDict trailer = new PDict();
        int rootNum;
        boolean encrypted;
        private List<Page> pages;

        Doc(byte[] bytes) {
            this.bytes = bytes;
        }

        static Doc parse(byte[] bytes) throws MergeException {
            if (bytes.length < 16 || !startsWith(bytes, "%PDF-")) {
                throw new MergeException("不是 PDF 文件");
            }
            Doc doc = new Doc(bytes);
            boolean xrefOk = false;
            try {
                doc.readXref();
                xrefOk = doc.rootNum > 0 ? doc.objects.containsKey(doc.rootNum)
                        : !doc.objects.isEmpty();
            } catch (Exception ignored) {
                xrefOk = false;
            }
            if (!xrefOk) {
                doc.scanObjects();
            }
            if (doc.rootNum <= 0) {
                doc.rootNum = doc.findCatalog();
            }
            if (doc.rootNum <= 0) {
                throw new MergeException("找不到 PDF 目录");
            }
            if (doc.trailer.get("Encrypt") != null) {
                doc.encrypted = true;
            }
            return doc;
        }

        List<Page> pages() throws MergeException {
            if (pages != null) {
                return pages;
            }
            Obj root = resolve(new PRef(rootNum));
            if (!(root instanceof PDict)) {
                throw new MergeException("目录对象损坏");
            }
            Obj pagesRef = ((PDict) root).get("Pages");
            if (pagesRef == null) {
                throw new MergeException("目录里没有页面树");
            }
            List<Page> out = new ArrayList<>();
            Inherit inherit = new Inherit();
            Set<Integer> seen = new HashSet<>();
            walk(pagesRef, inherit, seen, out, 0);
            if (out.size() > MAX_PAGES) {
                throw new MergeException("PDF 页数过多");
            }
            pages = out;
            return out;
        }

        private void walk(Obj nodeRef, Inherit inherited, Set<Integer> seen,
                          List<Page> out, int depth) throws MergeException {
            if (depth > 64) {
                throw new MergeException("页面树太深");
            }
            int objNum = nodeRef instanceof PRef ? ((PRef) nodeRef).num : 0;
            if (objNum > 0 && !seen.add(objNum)) {
                throw new MergeException("页面树有环");
            }
            Obj nodeObj = resolve(nodeRef);
            if (!(nodeObj instanceof PDict)) {
                return;
            }
            PDict node = (PDict) nodeObj;
            Inherit current = inherited.copy();
            current.take(this, node);

            Obj kidsObj = node.get("Kids");
            if (kidsObj != null) {
                Obj kids = resolve(kidsObj);
                if (!(kids instanceof PArray)) {
                    throw new MergeException("Pages 的 Kids 不是数组");
                }
                for (Obj kid : ((PArray) kids).items) {
                    walk(kid, current, seen, out, depth + 1);
                }
                return;
            }
            if (!isPage(node)) {
                return;
            }
            Page page = new Page(objNum, node, current);
            out.add(page);
        }

        private static boolean isPage(PDict node) throws MergeException {
            Obj type = node.get("Type");
            if (type instanceof PName) {
                return "Page".equals(((PName) type).name);
            }
            return node.get("Contents") != null || node.get("MediaBox") != null;
        }

        Obj resolve(Obj object) throws MergeException {
            Obj current = object;
            for (int i = 0; i < 64 && current instanceof PRef; i++) {
                int num = ((PRef) current).num;
                current = objects.get(num);
                if (current == null) {
                    throw new MergeException("缺少对象 " + num);
                }
            }
            if (current instanceof PRef) {
                throw new MergeException("对象引用层级过深");
            }
            return current;
        }

        PDict resolveDict(Obj object) throws MergeException {
            Obj value = resolve(object);
            if (!(value instanceof PDict)) {
                throw new MergeException("需要字典");
            }
            return (PDict) value;
        }

        Obj copy(Obj source, Target target) throws MergeException {
            if (source == null) {
                return PNull.I;
            }
            if (source instanceof PRef) {
                int old = ((PRef) source).num;
                Integer mapped = memo.get(old);
                if (mapped != null) {
                    return new PRef(mapped);
                }
                Obj original = objects.get(old);
                if (original == null) {
                    throw new MergeException("缺少对象 " + old);
                }
                int id = target.alloc();
                memo.put(old, id);
                target.put(id, PNull.I);
                target.put(id, copy(original, target));
                return new PRef(id);
            }
            if (source instanceof PArray) {
                PArray out = new PArray();
                for (Obj item : ((PArray) source).items) {
                    out.items.add(copy(item, target));
                }
                return out;
            }
            if (source instanceof PDict) {
                PDict out = new PDict();
                for (Map.Entry<String, Obj> entry : ((PDict) source).map.entrySet()) {
                    String key = entry.getKey();
                    if ("Parent".equals(key)) {
                        continue;
                    }
                    out.map.put(key, copy(entry.getValue(), target));
                }
                return out;
            }
            if (source instanceof PStream) {
                PStream stream = (PStream) source;
                if (stream.dict.get("F") != null) {
                    throw new MergeException("PDF 引用了外部文件，无法合并");
                }
                PDict dict = new PDict();
                for (Map.Entry<String, Obj> entry : stream.dict.map.entrySet()) {
                    String key = entry.getKey();
                    if ("Parent".equals(key) || "Length".equals(key)
                            || "F".equals(key) || "FFilter".equals(key)
                            || "FDecodeParms".equals(key)) {
                        continue;
                    }
                    dict.map.put(key, copy(entry.getValue(), target));
                }
                return new PStream(dict, stream.data);
            }
            return source;
        }

        private void readXref() throws MergeException {
            int start = findStartXref();
            if (start < 0) {
                throw new MergeException("没有 startxref");
            }
            Set<Long> visited = new HashSet<>();
            readXrefAt(start, visited, 0);
            if (trailer.get("Root") == null) {
                return;
            }
            Obj root = trailer.get("Root");
            if (root instanceof PRef) {
                rootNum = ((PRef) root).num;
            }
            loadObjects();
        }

        private int findStartXref() {
            // 增量更新会在文件末尾继续追加 xref 与新的 startxref；必须从最后往前找，
            // 否则会停在旧版本，把同一对象号被覆盖前的页内容（例如上一版的方向）搬进合并结果。
            int before = bytes.length;
            while (before > 0) {
                int index = lastIndexOf(bytes, "startxref", before);
                if (index < 0) {
                    return -1;
                }
                Cursor cursor = new Cursor(bytes, index + 9);
                try {
                    cursor.skip();
                    long offset = cursor.readLong();
                    if (offset > 0 && offset < bytes.length) {
                        return (int) offset;
                    }
                } catch (Exception ignored) {
                    // 跳过损坏的尾部段落，继续找上一个 startxref。
                }
                before = index;
            }
            return -1;
        }

        private void readXrefAt(long offset, Set<Long> visited, int depth) throws MergeException {
            if (offset <= 0 || offset >= bytes.length || depth > 16 || !visited.add(offset)) {
                return;
            }
            Cursor cursor = new Cursor(bytes, (int) offset);
            cursor.skip();
            if (cursor.startsWith("xref")) {
                cursor.pos += 4;
                cursor.skip();
                List<Integer> freeCandidates = new ArrayList<>();
                while (!cursor.startsWith("trailer")) {
                    long start = cursor.readLong();
                    long count = cursor.readLong();
                    if (start < 0 || count < 0 || count > 1_000_000) {
                        throw new MergeException("xref 子段无效");
                    }
                    for (long i = 0; i < count; i++) {
                        cursor.skip();
                        long entryOffset = cursor.readLong();
                        cursor.skip();
                        int gen = (int) cursor.readLong();
                        cursor.skip();
                        char type = (char) cursor.readByte();
                        int num = (int) (start + i);
                        if (type == 'n' && entryOffset > 0) {
                            if (!xrefEntries.containsKey(num)) {
                                xrefEntries.put(num, new XrefEntry(1,
                                        entryOffset, gen, 0, 0));
                            }
                        } else if (type == 'f') {
                            // 混合 xref 表可能把压缩对象留成 free 占位；先记下，
                            // 等同段的 XRefStm 补齐后再决定是否真的删除。
                            freeCandidates.add(num);
                        }
                    }
                    cursor.skip();
                }
                cursor.pos += "trailer".length();
                cursor.skip();
                PDict tableTrailer = cursor.readDict();
                mergeTrailer(tableTrailer);
                if (tableTrailer.get("Encrypt") != null) {
                    encrypted = true;
                }
                Obj xrefStm = tableTrailer.get("XRefStm");
                if (xrefStm instanceof PNumber) {
                    readXrefAt(((PNumber) xrefStm).asLong(), visited, depth + 1);
                }
                // free 条目只压住更早版本的对象；新版本里被删掉的对象不能被 Prev 复活。
                for (int num : freeCandidates) {
                    if (!xrefEntries.containsKey(num)) {
                        xrefEntries.put(num, new XrefEntry(0, 0, 0, 0, 0));
                    }
                }
                Obj prev = tableTrailer.get("Prev");
                if (prev instanceof PNumber) {
                    readXrefAt(((PNumber) prev).asLong(), visited, depth + 1);
                }
                return;
            }

            // xref 流：对象头 + 流字典里的 /W /Index。
            Indirect indirect = parseIndirectAt((int) offset);
            if (!(indirect.object instanceof PStream)) {
                throw new MergeException("xref 不是流");
            }
            PStream stream = (PStream) indirect.object;
            PDict dict = stream.dict;
            Obj type = dict.get("Type");
            if (!(type instanceof PName) || !"XRef".equals(((PName) type).name)) {
                throw new MergeException("xref 流类型不对");
            }
            mergeTrailer(dict);
            if (dict.get("Encrypt") != null) {
                encrypted = true;
            }
            readXrefStream(stream);
            Obj prev = dict.get("Prev");
            if (prev instanceof PNumber) {
                readXrefAt(((PNumber) prev).asLong(), visited, depth + 1);
            }
        }

        private final Map<Integer, XrefEntry> xrefEntries = new HashMap<>();

        private void readXrefStream(PStream stream) throws MergeException {
            PDict dict = stream.dict;
            Obj sizeObj = dict.get("Size");
            if (!(sizeObj instanceof PNumber)) {
                throw new MergeException("xref 流缺少 Size");
            }
            int size = (int) ((PNumber) sizeObj).asLong();
            if (size < 0 || size > MAX_OBJECTS_PER_DOC) {
                throw new MergeException("xref 流 Size 太大");
            }
            Obj widthsObj = dict.get("W");
            if (!(widthsObj instanceof PArray) || ((PArray) widthsObj).items.size() < 3) {
                throw new MergeException("xref 流缺少 W");
            }
            int[] widths = new int[3];
            for (int i = 0; i < 3; i++) {
                Obj item = ((PArray) widthsObj).items.get(i);
                if (!(item instanceof PNumber)) {
                    throw new MergeException("xref 流 W 无效");
                }
                widths[i] = (int) ((PNumber) item).asLong();
                if (widths[i] < 0 || widths[i] > 8) {
                    throw new MergeException("xref 流 W 太大");
                }
            }
            List<int[]> ranges = new ArrayList<>();
            Obj indexObj = dict.get("Index");
            if (indexObj instanceof PArray) {
                PArray index = (PArray) indexObj;
                for (int i = 0; i + 1 < index.items.size(); i += 2) {
                    Obj start = index.items.get(i);
                    Obj count = index.items.get(i + 1);
                    if (!(start instanceof PNumber) || !(count instanceof PNumber)) {
                        throw new MergeException("xref 流 Index 无效");
                    }
                    long rangeStart = ((PNumber) start).asLong();
                    long rangeCount = ((PNumber) count).asLong();
                    if (rangeStart < 0 || rangeCount < 0
                            || rangeStart + rangeCount > MAX_OBJECTS_PER_DOC) {
                        throw new MergeException("xref 流 Index 无效");
                    }
                    ranges.add(new int[]{(int) rangeStart, (int) rangeCount});
                }
            } else {
                ranges.add(new int[]{0, size});
            }
            byte[] data = decode(stream);
            int rowBytes = widths[0] + widths[1] + widths[2];
            if (rowBytes <= 0) {
                throw new MergeException("xref 流行宽无效");
            }
            int pos = 0;
            for (int[] range : ranges) {
                for (int i = 0; i < range[1]; i++) {
                    if (pos + rowBytes > data.length) {
                        throw new MergeException("xref 流数据不完整");
                    }
                    long field0 = readField(data, pos, widths[0]);
                    pos += widths[0];
                    long field1 = readField(data, pos, widths[1]);
                    pos += widths[1];
                    long field2 = readField(data, pos, widths[2]);
                    pos += widths[2];
                    int type = widths[0] == 0 ? 1 : (int) field0;
                    int num = range[0] + i;
                    if (xrefEntries.containsKey(num)) {
                        continue;
                    }
                    if (type == 1 && field1 > 0) {
                        xrefEntries.put(num, new XrefEntry(1, field1, 0, 0, 0));
                    } else if (type == 2) {
                        xrefEntries.put(num, new XrefEntry(2, 0, 0,
                                (int) field1, (int) field2));
                    } else if (type == 0) {
                        xrefEntries.put(num, new XrefEntry(0, 0, 0, 0, 0));
                    }
                }
            }
        }

        private static long readField(byte[] data, int offset, int width) {
            long value = 0;
            for (int i = 0; i < width; i++) {
                value = (value << 8) | (data[offset + i] & 0xFF);
            }
            return value;
        }

        private void mergeTrailer(PDict source) {
            for (Map.Entry<String, Obj> entry : source.map.entrySet()) {
                if (!trailer.map.containsKey(entry.getKey())) {
                    trailer.map.put(entry.getKey(), entry.getValue());
                }
            }
        }

        private void loadObjects() throws MergeException {
            // 先读未压缩对象，再解对象流；对象流本身一定是未压缩条目。
            for (Map.Entry<Integer, XrefEntry> entry : xrefEntries.entrySet()) {
                XrefEntry xref = entry.getValue();
                if (xref.type != 1) {
                    continue;
                }
                if (xref.offset <= 0 || xref.offset >= bytes.length) {
                    throw new MergeException("xref 偏移无效");
                }
                Indirect indirect = parseIndirectAt((int) xref.offset);
                if (indirect.num != entry.getKey()) {
                    throw new MergeException("xref 对象号不一致");
                }
                objects.put(indirect.num, indirect.object);
                if (objects.size() > MAX_OBJECTS_PER_DOC) {
                    throw new MergeException("对象太多");
                }
            }
            for (Map.Entry<Integer, XrefEntry> entry : xrefEntries.entrySet()) {
                if (entry.getValue().type == 2) {
                    compressed.put(entry.getKey(), new KRef(entry.getValue().stream,
                            entry.getValue().index));
                }
            }
            Set<Integer> loadedStreams = new HashSet<>();
            for (KRef ref : compressed.values()) {
                loadObjectStream(ref.stream, loadedStreams, 0);
            }
            for (Map.Entry<Integer, KRef> entry : compressed.entrySet()) {
                if (!objects.containsKey(entry.getKey())) {
                    throw new MergeException("对象流里缺少对象 " + entry.getKey());
                }
            }
        }

        private void loadObjectStream(int streamNum, Set<Integer> loaded, int depth)
                throws MergeException {
            if (depth > 8 || !loaded.add(streamNum)) {
                return;
            }
            Obj object = objects.get(streamNum);
            if (object == null) {
                throw new MergeException("缺少对象流 " + streamNum);
            }
            if (!(object instanceof PStream)) {
                throw new MergeException("对象流不是流");
            }
            PStream stream = (PStream) object;
            Obj nObj = stream.dict.get("N");
            Obj firstObj = stream.dict.get("First");
            if (!(nObj instanceof PNumber) || !(firstObj instanceof PNumber)) {
                throw new MergeException("对象流缺少 N/First");
            }
            int count = (int) ((PNumber) nObj).asLong();
            int first = (int) ((PNumber) firstObj).asLong();
            if (count < 0 || count > MAX_OBJECTS_PER_DOC || first <= 0) {
                throw new MergeException("对象流参数无效");
            }
            byte[] data = decode(stream);
            Cursor header = new Cursor(data);
            int[] nums = new int[count];
            int[] offsets = new int[count];
            for (int i = 0; i < count; i++) {
                header.skip();
                nums[i] = (int) header.readLong();
                header.skip();
                offsets[i] = (int) header.readLong();
            }
            for (int i = 0; i < count; i++) {
                int pos = first + offsets[i];
                if (pos < 0 || pos >= data.length) {
                    throw new MergeException("对象流偏移无效");
                }
                Cursor cursor = new Cursor(data, pos);
                Obj value = cursor.readObject();
                if (!objects.containsKey(nums[i])) {
                    objects.put(nums[i], value);
                }
            }
        }

        private int findCatalog() {
            int found = 0;
            for (Map.Entry<Integer, Obj> entry : objects.entrySet()) {
                if (entry.getValue() instanceof PDict) {
                    Obj type = ((PDict) entry.getValue()).get("Type");
                    if (type instanceof PName && "Catalog".equals(((PName) type).name)) {
                        found = entry.getKey();
                    }
                }
            }
            return found;
        }

        private void scanObjects() throws MergeException {
            objects.clear();
            compressed.clear();
            encrypted = false;
            rootNum = 0;
            int pos = 0;
            int guard = 0;
            while (pos < bytes.length) {
                int hit = indexOf(bytes, "obj", pos, bytes.length);
                if (hit < 0) {
                    break;
                }
                if (++guard > MAX_OBJECTS_PER_DOC * 8) {
                    throw new MergeException("对象扫描次数过多");
                }
                int start = backtrackObjectHeader(hit);
                if (start >= 0) {
                    try {
                        Indirect indirect = parseIndirectAt(start);
                        objects.put(indirect.num, indirect.object);
                        pos = Math.max(hit + 3, indirect.end);
                        continue;
                    } catch (Exception ignored) {
                        // 流里可能正好出现 "obj"；继续往后找。
                    }
                }
                pos = hit + 3;
            }
            trailer = new PDict();
            int lastTrailer = lastIndexOf(bytes, "trailer");
            if (lastTrailer >= 0) {
                try {
                    Cursor cursor = new Cursor(bytes, lastTrailer + 7);
                    cursor.skip();
                    mergeTrailer(cursor.readDict());
                    Obj root = trailer.get("Root");
                    if (root instanceof PRef) {
                        rootNum = ((PRef) root).num;
                    }
                    if (trailer.get("Encrypt") != null) {
                        encrypted = true;
                    }
                } catch (Exception ignored) {
                    // 扫描到的对象里还能找 Catalog。
                }
            }
            if (rootNum <= 0) {
                rootNum = findCatalog();
            }
            if (objects.isEmpty()) {
                throw new MergeException("PDF 对象读不出来");
            }
        }

        private int backtrackObjectHeader(int objPos) {
            int p = objPos - 1;
            while (p >= 0 && isSpace(bytes[p])) {
                p--;
            }
            int genEnd = p + 1;
            while (p >= 0 && isDigit(bytes[p])) {
                p--;
            }
            if (p == genEnd - 1) {
                return -1;
            }
            while (p >= 0 && isSpace(bytes[p])) {
                p--;
            }
            int numEnd = p + 1;
            while (p >= 0 && isDigit(bytes[p])) {
                p--;
            }
            if (p == numEnd - 1 || (p >= 0 && !isDelimiter(bytes[p]) && !isSpace(bytes[p]))) {
                return -1;
            }
            return p + 1;
        }

        private Indirect parseIndirectAt(int offset) throws MergeException {
            Cursor cursor = new Cursor(bytes, offset);
            cursor.skip();
            int num = (int) cursor.readLong();
            cursor.skip();
            cursor.readLong(); // generation
            cursor.skip();
            if (!cursor.startsWith("obj")) {
                throw new MergeException("不是对象头");
            }
            cursor.pos += 3;
            cursor.skip();
            Obj object = cursor.readObject();
            cursor.skip();
            if (object instanceof PDict && cursor.startsWith("stream")) {
                object = cursor.readStream((PDict) object);
            }
            cursor.skip();
            if (cursor.startsWith("endobj")) {
                cursor.pos += 6;
            }
            return new Indirect(num, object, cursor.pos);
        }

        private byte[] decode(PStream stream) throws MergeException {
            Obj filterObj = stream.dict.get("Filter");
            Obj parmsObj = stream.dict.get("DecodeParms");
            List<String> filters = new ArrayList<>();
            if (filterObj != null) {
                Obj resolved = resolve(filterObj);
                if (resolved instanceof PName) {
                    filters.add(((PName) resolved).name);
                } else if (resolved instanceof PArray) {
                    for (Obj item : ((PArray) resolved).items) {
                        Obj value = resolve(item);
                        if (!(value instanceof PName)) {
                            throw new MergeException("过滤器数组无效");
                        }
                        filters.add(((PName) value).name);
                    }
                } else {
                    throw new MergeException("过滤器无效");
                }
            }
            List<Obj> parms = new ArrayList<>();
            if (parmsObj != null) {
                Obj resolved = resolve(parmsObj);
                if (resolved instanceof PArray) {
                    for (Obj item : ((PArray) resolved).items) {
                        parms.add(resolve(item));
                    }
                } else if (resolved instanceof PDict) {
                    parms.add(resolved);
                }
            }
            if (filters.isEmpty()) {
                return stream.data;
            }
            byte[] data = stream.data;
            for (int i = 0; i < filters.size(); i++) {
                String filter = filters.get(i);
                PDict parm = i < parms.size() && parms.get(i) instanceof PDict
                        ? (PDict) parms.get(i) : null;
                if ("FlateDecode".equals(filter) || "Fl".equals(filter)) {
                    data = inflate(data);
                    data = unpredict(data, parm);
                } else if ("ASCIIHexDecode".equals(filter) || "AHx".equals(filter)) {
                    data = asciiHex(data);
                } else if ("ASCII85Decode".equals(filter) || "A85".equals(filter)) {
                    data = ascii85(data);
                } else if ("RunLengthDecode".equals(filter) || "RL".equals(filter)) {
                    data = runLength(data);
                } else {
                    throw new MergeException("不支持的 PDF 过滤器：" + filter);
                }
            }
            return data;
        }

        private static byte[] inflate(byte[] data) throws MergeException {
            Inflater inflater = new Inflater();
            inflater.setInput(data);
            ByteArrayOutputStream out = new ByteArrayOutputStream(
                    Math.max(64, data.length * 3));
            byte[] buffer = new byte[16 * 1024];
            try {
                while (!inflater.finished()) {
                    int count = inflater.inflate(buffer);
                    if (count == 0) {
                        if (inflater.needsInput() || inflater.needsDictionary()) {
                            break;
                        }
                    } else {
                        out.write(buffer, 0, count);
                    }
                }
            } catch (Exception error) {
                throw new MergeException("Flate 解压失败：" + error.getMessage(), error);
            } finally {
                inflater.end();
            }
            return out.toByteArray();
        }

        private static byte[] unpredict(byte[] data, PDict parms) throws MergeException {
            if (parms == null) {
                return data;
            }
            long predictor = number(parms.get("Predictor"), 1);
            if (predictor <= 1) {
                return data;
            }
            int colors = (int) number(parms.get("Colors"), 1);
            int bits = (int) number(parms.get("BitsPerComponent"), 8);
            int columns = (int) number(parms.get("Columns"), 1);
            if (colors <= 0 || colors > 32 || columns <= 0 || columns > 1_000_000
                    || (bits != 1 && bits != 2 && bits != 4 && bits != 8 && bits != 16)
                    || predictor > 15) {
                throw new MergeException("预测器参数无效");
            }
            int rowBytes = (colors * columns * bits + 7) / 8;
            int bytesPerPixel = Math.max(1, (colors * bits + 7) / 8);
            if (predictor == 2) {
                if (bits != 8) {
                    throw new MergeException("不支持该 TIFF 预测器位深");
                }
                byte[] out = data.clone();
                for (int row = 0; row + rowBytes <= out.length; row += rowBytes) {
                    for (int i = bytesPerPixel; i < rowBytes; i++) {
                        out[row + i] = (byte) (out[row + i] + out[row + i - bytesPerPixel]);
                    }
                }
                return out;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream(data.length);
            byte[] previous = new byte[rowBytes];
            int pos = 0;
            while (pos < data.length) {
                int filter = data[pos++] & 0xFF;
                if (pos + rowBytes > data.length) {
                    throw new MergeException("预测器数据不完整");
                }
                byte[] row = new byte[rowBytes];
                System.arraycopy(data, pos, row, 0, rowBytes);
                pos += rowBytes;
                for (int i = 0; i < rowBytes; i++) {
                    int left = i >= bytesPerPixel ? row[i - bytesPerPixel] & 0xFF : 0;
                    int up = previous[i] & 0xFF;
                    int upLeft = i >= bytesPerPixel ? previous[i - bytesPerPixel] & 0xFF : 0;
                    int raw = row[i] & 0xFF;
                    switch (filter) {
                        case 0:
                            break;
                        case 1:
                            raw = (raw + left) & 0xFF;
                            break;
                        case 2:
                            raw = (raw + up) & 0xFF;
                            break;
                        case 3:
                            raw = (raw + ((left + up) >>> 1)) & 0xFF;
                            break;
                        case 4:
                            raw = (raw + paeth(left, up, upLeft)) & 0xFF;
                            break;
                        default:
                            throw new MergeException("未知 PNG 预测器");
                    }
                    row[i] = (byte) raw;
                }
                out.write(row, 0, rowBytes);
                previous = row;
            }
            return out.toByteArray();
        }

        private static int paeth(int a, int b, int c) {
            int p = a + b - c;
            int pa = Math.abs(p - a);
            int pb = Math.abs(p - b);
            int pc = Math.abs(p - c);
            if (pa <= pb && pa <= pc) {
                return a;
            }
            return pb <= pc ? b : c;
        }

        private static long number(Obj value, long fallback) throws MergeException {
            if (value instanceof PNumber) {
                return ((PNumber) value).asLong();
            }
            return fallback;
        }
    }

    private static final class Page {
        final int objNum;
        final Obj mediaBox;
        final Obj cropBox;
        final Obj rotate;
        final Obj resources;
        final Obj contents;
        final Obj group;
        final Obj userUnit;

        Page(int objNum, PDict dict, Inherit inherit) throws MergeException {
            this.objNum = objNum;
            this.mediaBox = inherit.mediaBox;
            this.cropBox = inherit.cropBox;
            this.rotate = inherit.rotate;
            this.resources = inherit.resources;
            this.contents = dict.get("Contents");
            this.group = dict.get("Group");
            this.userUnit = dict.get("UserUnit");
            if (mediaBox == null) {
                throw new MergeException("页面缺少 MediaBox");
            }
        }
    }

    private static final class Inherit {
        Obj mediaBox;
        Obj cropBox;
        Obj rotate;
        Obj resources;

        Inherit copy() {
            Inherit out = new Inherit();
            out.mediaBox = mediaBox;
            out.cropBox = cropBox;
            out.rotate = rotate;
            out.resources = resources;
            return out;
        }

        void take(Doc doc, PDict node) throws MergeException {
            Obj value = node.get("MediaBox");
            if (value != null) {
                mediaBox = doc.resolve(value);
            }
            value = node.get("CropBox");
            if (value != null) {
                cropBox = doc.resolve(value);
            }
            value = node.get("Rotate");
            if (value != null) {
                rotate = doc.resolve(value);
            }
            value = node.get("Resources");
            if (value != null) {
                resources = doc.resolve(value);
            }
        }
    }

    private static final class XrefEntry {
        final int type;
        final long offset;
        final int gen;
        final int stream;
        final int index;

        XrefEntry(int type, long offset, int gen, int stream, int index) {
            this.type = type;
            this.offset = offset;
            this.gen = gen;
            this.stream = stream;
            this.index = index;
        }
    }

    private static final class KRef {
        final int stream;
        final int index;

        KRef(int stream, int index) {
            this.stream = stream;
            this.index = index;
        }
    }

    private static final class Indirect {
        final int num;
        final Obj object;
        final int end;

        Indirect(int num, Obj object, int end) {
            this.num = num;
            this.object = object;
            this.end = end;
        }
    }

    // ------------------------------------------------------------------ 词法

    private static final class Cursor {
        final byte[] bytes;
        int pos;

        Cursor(byte[] bytes) {
            this(bytes, 0);
        }

        Cursor(byte[] bytes, int pos) {
            this.bytes = bytes;
            this.pos = pos;
        }

        void skip() {
            while (pos < bytes.length) {
                int c = bytes[pos] & 0xFF;
                if (c == 0 || c == 9 || c == 10 || c == 12 || c == 13 || c == 32) {
                    pos++;
                } else if (c == '%') {
                    pos++;
                    while (pos < bytes.length && bytes[pos] != 10 && bytes[pos] != 13) {
                        pos++;
                    }
                } else {
                    break;
                }
            }
        }

        boolean startsWith(String text) {
            if (pos < 0 || pos + text.length() > bytes.length) {
                return false;
            }
            for (int i = 0; i < text.length(); i++) {
                if ((bytes[pos + i] & 0xFF) != text.charAt(i)) {
                    return false;
                }
            }
            return true;
        }

        int peek() {
            return pos < bytes.length ? bytes[pos] & 0xFF : -1;
        }

        int readByte() throws MergeException {
            if (pos >= bytes.length) {
                throw new MergeException("PDF 意外结束");
            }
            return bytes[pos++] & 0xFF;
        }

        long readLong() throws MergeException {
            skip();
            int start = pos;
            while (pos < bytes.length) {
                int c = bytes[pos] & 0xFF;
                if ((c >= '0' && c <= '9') || c == '+' || c == '-') {
                    pos++;
                } else {
                    break;
                }
            }
            if (pos == start) {
                throw new MergeException("需要整数");
            }
            try {
                return Long.parseLong(new String(bytes, start, pos - start,
                        StandardCharsets.US_ASCII));
            } catch (Exception error) {
                throw new MergeException("整数格式无效");
            }
        }

        Obj readObject() throws MergeException {
            skip();
            int c = peek();
            if (c < 0) {
                throw new MergeException("PDF 意外结束");
            }
            if (c == '/') {
                return readName();
            }
            if (c == '(') {
                return readLiteralString();
            }
            if (c == '<') {
                if (pos + 1 < bytes.length && bytes[pos + 1] == '<') {
                    return readDict();
                }
                return readHexString();
            }
            if (c == '[') {
                return readArray();
            }
            if (c == ']' || c == '>' || c == ')' || c == '{' || c == '}') {
                throw new MergeException("意外的分隔符");
            }
            String word = readWord();
            if (word.isEmpty()) {
                throw new MergeException("空对象");
            }
            if ("true".equals(word)) {
                return new PBool(true);
            }
            if ("false".equals(word)) {
                return new PBool(false);
            }
            if ("null".equals(word)) {
                return PNull.I;
            }
            if (looksNumber(word)) {
                int save = pos;
                skip();
                String second = readWord();
                if (isInteger(word) && isInteger(second)) {
                    skip();
                    String third = readWord();
                    if ("R".equals(third)) {
                        return new PRef(parseInt(word));
                    }
                }
                pos = save;
                return new PNumber(word);
            }
            throw new MergeException("不认识的对象：" + word);
        }

        PDict readDict() throws MergeException {
            skip();
            if (!startsWith("<<")) {
                throw new MergeException("需要 <<");
            }
            pos += 2;
            PDict dict = new PDict();
            while (true) {
                skip();
                if (startsWith(">>")) {
                    pos += 2;
                    return dict;
                }
                Obj key = readObject();
                if (!(key instanceof PName)) {
                    throw new MergeException("字典键不是名字");
                }
                Obj value = readObject();
                dict.map.put(((PName) key).name, value);
            }
        }

        PArray readArray() throws MergeException {
            skip();
            if (readByte() != '[') {
                throw new MergeException("需要 [");
            }
            PArray array = new PArray();
            while (true) {
                skip();
                if (peek() == ']') {
                    pos++;
                    return array;
                }
                array.items.add(readObject());
            }
        }

        PName readName() throws MergeException {
            if (readByte() != '/') {
                throw new MergeException("需要 /");
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            while (pos < bytes.length) {
                int c = bytes[pos] & 0xFF;
                if (isSpace((byte) c) || isDelimiter((byte) c)) {
                    break;
                }
                pos++;
                if (c == '#') {
                    if (pos + 1 < bytes.length
                            && isHex(bytes[pos]) && isHex(bytes[pos + 1])) {
                        int hi = hexValue(bytes[pos]);
                        int lo = hexValue(bytes[pos + 1]);
                        out.write((hi << 4) | lo);
                        pos += 2;
                    } else {
                        out.write('#');
                    }
                } else {
                    out.write(c);
                }
            }
            return new PName(new String(out.toByteArray(), StandardCharsets.ISO_8859_1));
        }

        PString readLiteralString() throws MergeException {
            if (readByte() != '(') {
                throw new MergeException("需要 (");
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            int depth = 1;
            while (depth > 0) {
                int c = readByte();
                if (c == '\\') {
                    int next = readByte();
                    switch (next) {
                        case 'n':
                            out.write('\n');
                            break;
                        case 'r':
                            out.write('\r');
                            break;
                        case 't':
                            out.write('\t');
                            break;
                        case 'b':
                            out.write('\b');
                            break;
                        case 'f':
                            out.write('\f');
                            break;
                        case '(':
                        case ')':
                        case '\\':
                            out.write(next);
                            break;
                        case '\r':
                            if (peek() == '\n') {
                                pos++;
                            }
                            break;
                        case '\n':
                            break;
                        default:
                            if (next >= '0' && next <= '7') {
                                int value = next - '0';
                                for (int i = 0; i < 2; i++) {
                                    int digit = peek();
                                    if (digit >= '0' && digit <= '7') {
                                        value = value * 8 + (digit - '0');
                                        pos++;
                                    } else {
                                        break;
                                    }
                                }
                                out.write(value & 0xFF);
                            } else {
                                out.write(next);
                            }
                    }
                } else if (c == '(') {
                    depth++;
                    out.write(c);
                } else if (c == ')') {
                    depth--;
                    if (depth > 0) {
                        out.write(c);
                    }
                } else {
                    out.write(c);
                }
            }
            return new PString(out.toByteArray());
        }

        PString readHexString() throws MergeException {
            if (readByte() != '<') {
                throw new MergeException("需要 <");
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            int high = -1;
            while (true) {
                int c = readByte();
                if (c == '>') {
                    break;
                }
                if (isSpace((byte) c)) {
                    continue;
                }
                int value = hexValue((byte) c);
                if (value < 0) {
                    throw new MergeException("十六进制字符串无效");
                }
                if (high < 0) {
                    high = value;
                } else {
                    out.write((high << 4) | value);
                    high = -1;
                }
            }
            if (high >= 0) {
                out.write(high << 4);
            }
            return new PString(out.toByteArray());
        }

        PStream readStream(PDict dict) throws MergeException {
            if (!startsWith("stream")) {
                throw new MergeException("需要 stream");
            }
            pos += "stream".length();
            if (pos < bytes.length && bytes[pos] == '\r') {
                pos++;
                if (pos < bytes.length && bytes[pos] == '\n') {
                    pos++;
                }
            } else if (pos < bytes.length && bytes[pos] == '\n') {
                pos++;
            } else {
                // 少数 PDF 在 stream 后直接跟数据；只容忍一个空格。
                if (pos < bytes.length && bytes[pos] == ' ') {
                    pos++;
                }
            }
            int start = pos;
            int length = -1;
            Obj lengthObj = dict.get("Length");
            if (lengthObj instanceof PNumber) {
                length = (int) ((PNumber) lengthObj).asLong();
            }
            if (length >= 0 && start + length <= bytes.length) {
                int after = start + length;
                int probe = after;
                while (probe < bytes.length && isSpace(bytes[probe])) {
                    probe++;
                }
                if (probe + 9 <= bytes.length && regionEquals(probe, "endstream")) {
                    pos = probe + 9;
                    byte[] data = new byte[length];
                    System.arraycopy(bytes, start, data, 0, length);
                    return new PStream(dict, data);
                }
            }
            int end = indexOf(bytes, "endstream", start, bytes.length);
            if (end < 0) {
                throw new MergeException("stream 没有 endstream");
            }
            int dataEnd = end;
            if (dataEnd > start && bytes[dataEnd - 1] == '\n') {
                dataEnd--;
                if (dataEnd > start && bytes[dataEnd - 1] == '\r') {
                    dataEnd--;
                }
            } else if (dataEnd > start && bytes[dataEnd - 1] == '\r') {
                dataEnd--;
            }
            byte[] data = new byte[Math.max(0, dataEnd - start)];
            System.arraycopy(bytes, start, data, 0, data.length);
            pos = end + 9;
            return new PStream(dict, data);
        }

        String readWord() {
            int start = pos;
            while (pos < bytes.length) {
                int c = bytes[pos] & 0xFF;
                if (isSpace((byte) c) || isDelimiter((byte) c)) {
                    break;
                }
                pos++;
            }
            return new String(bytes, start, pos - start, StandardCharsets.ISO_8859_1);
        }

        private boolean regionEquals(int offset, String text) {
            if (offset + text.length() > bytes.length) {
                return false;
            }
            for (int i = 0; i < text.length(); i++) {
                if ((bytes[offset + i] & 0xFF) != text.charAt(i)) {
                    return false;
                }
            }
            return true;
        }
    }

    // ------------------------------------------------------------------ 字节工具

    private static boolean startsWith(byte[] data, String text) {
        if (data.length < text.length()) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            if ((data[i] & 0xFF) != text.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    private static int indexOf(byte[] data, String text, int from, int to) {
        int limit = Math.min(to, data.length) - text.length();
        outer:
        for (int i = Math.max(0, from); i <= limit; i++) {
            for (int j = 0; j < text.length(); j++) {
                if ((data[i + j] & 0xFF) != text.charAt(j)) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    private static int lastIndexOf(byte[] data, String text) {
        return lastIndexOf(data, text, data.length);
    }

    /** 在 [0, before) 范围内从后往前找，用于跳过损坏的尾部段落继续找上一个标记。 */
    private static int lastIndexOf(byte[] data, String text, int before) {
        int limit = Math.min(data.length, Math.max(0, before)) - text.length();
        outer:
        for (int i = limit; i >= 0; i--) {
            for (int j = 0; j < text.length(); j++) {
                if ((data[i + j] & 0xFF) != text.charAt(j)) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    private static boolean isSpace(byte value) {
        int c = value & 0xFF;
        return c == 0 || c == 9 || c == 10 || c == 12 || c == 13 || c == 32;
    }

    private static boolean isDelimiter(byte value) {
        int c = value & 0xFF;
        return c == '(' || c == ')' || c == '<' || c == '>' || c == '['
                || c == ']' || c == '{' || c == '}' || c == '/' || c == '%';
    }

    private static boolean isDigit(byte value) {
        return value >= '0' && value <= '9';
    }

    private static boolean isHex(byte value) {
        int c = value & 0xFF;
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    private static int hexValue(byte value) {
        int c = value & 0xFF;
        if (c >= '0' && c <= '9') {
            return c - '0';
        }
        if (c >= 'a' && c <= 'f') {
            return c - 'a' + 10;
        }
        if (c >= 'A' && c <= 'F') {
            return c - 'A' + 10;
        }
        return -1;
    }

    private static boolean looksNumber(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        int start = 0;
        if (text.charAt(0) == '+' || text.charAt(0) == '-') {
            start = 1;
        }
        if (start >= text.length()) {
            return false;
        }
        boolean dot = false;
        boolean digit = false;
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '.') {
                if (dot) {
                    return false;
                }
                dot = true;
            } else if (c >= '0' && c <= '9') {
                digit = true;
            } else {
                return false;
            }
        }
        return digit;
    }

    private static boolean isInteger(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        int start = 0;
        if (text.charAt(0) == '+' || text.charAt(0) == '-') {
            start = 1;
        }
        if (start >= text.length()) {
            return false;
        }
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    private static int parseInt(String text) {
        try {
            return Integer.parseInt(text);
        } catch (Exception error) {
            return 0;
        }
    }

    private static byte[] asciiHex(byte[] data) throws MergeException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(data.length / 2);
        int high = -1;
        for (byte value : data) {
            int c = value & 0xFF;
            if (c == '>') {
                break;
            }
            if (isSpace(value)) {
                continue;
            }
            int digit = hexValue(value);
            if (digit < 0) {
                throw new MergeException("ASCIIHex 数据无效");
            }
            if (high < 0) {
                high = digit;
            } else {
                out.write((high << 4) | digit);
                high = -1;
            }
        }
        if (high >= 0) {
            out.write(high << 4);
        }
        return out.toByteArray();
    }

    private static byte[] ascii85(byte[] data) throws MergeException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(data.length);
        int[] tuple = new int[5];
        int count = 0;
        boolean start = false;
        for (byte b : data) {
            int c = b & 0xFF;
            if (isSpace(b)) {
                continue;
            }
            if (c == '~') {
                break;
            }
            if (c == '<') {
                start = true;
                continue;
            }
            if (!start && c == 'z' && count == 0) {
                out.write(0);
                out.write(0);
                out.write(0);
                out.write(0);
                continue;
            }
            if (c < '!' || c > 'u') {
                throw new MergeException("ASCII85 数据无效");
            }
            tuple[count++] = c - '!';
            if (count == 5) {
                long value = 0;
                for (int digit : tuple) {
                    value = value * 85 + digit;
                }
                for (int i = 3; i >= 0; i--) {
                    out.write((int) ((value >>> (i * 8)) & 0xFF));
                }
                count = 0;
            }
        }
        if (count == 1) {
            throw new MergeException("ASCII85 数据不完整");
        }
        if (count > 1) {
            int missing = 5 - count;
            long value = 0;
            for (int i = 0; i < count; i++) {
                value = value * 85 + tuple[i];
            }
            for (int i = 0; i < missing; i++) {
                value = value * 85 + 84;
            }
            byte[] bytes = new byte[4];
            for (int i = 3; i >= 0; i--) {
                bytes[i] = (byte) (value >>> ((3 - i) * 8));
            }
            for (int i = 0; i < count - 1; i++) {
                out.write(bytes[i]);
            }
        }
        return out.toByteArray();
    }

    private static byte[] runLength(byte[] data) throws MergeException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(data.length * 2);
        int pos = 0;
        while (pos < data.length) {
            int length = data[pos++] & 0xFF;
            if (length == 128) {
                break;
            }
            if (length < 128) {
                int count = length + 1;
                if (pos + count > data.length) {
                    throw new MergeException("RunLength 数据不完整");
                }
                out.write(data, pos, count);
                pos += count;
            } else {
                if (pos >= data.length) {
                    throw new MergeException("RunLength 数据不完整");
                }
                int value = data[pos++] & 0xFF;
                int count = 257 - length;
                for (int i = 0; i < count; i++) {
                    out.write(value);
                }
            }
        }
        return out.toByteArray();
    }
}
