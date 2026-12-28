package com.zhimei.print;

import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 一份纸单的身份：文件事实 + 从文件名/知微索引还原出来的业务事实。
 *
 * <p>文件名优先用站点规范名（供应商-部位-第N序-看板-出库单），索引
 * {@code .zhimei-paper-index.json} 再补上出单时间与一句话摘要。索引缺失或损坏时
 * 只从文件名回退：宁可少一行说明，也不能把纸单认错。</p>
 */
final class Paper {
    /** 站点 3.7 起的排序单文件名。 */
    private static final Pattern SITE_BOARD = Pattern.compile(
            "^(.+)-第(\\d+)序-看板([A-Za-z0-9]+)-出库单([A-Za-z0-9]+)(?:-\\d+)?\\.pdf$",
            Pattern.CASE_INSENSITIVE);
    /** 看板件配送单：物产-看板件配送单-物料-看板[-行号].pdf。 */
    private static final Pattern SITE_DELIVERY = Pattern.compile(
            "^(.+?)-看板件配送单-(.*?)-(RLN[A-Za-z0-9]+)(?:-(\\d+))?\\.pdf$",
            Pattern.CASE_INSENSITIVE);
    /** 1.1.0 的旧名字：出库单-<看板>-YYYYMMDD.pdf。 */
    private static final Pattern LEGACY = Pattern.compile(
            "^(出库单|配送单|纸单)-(.+?)-(\\d{8})\\.pdf$", Pattern.CASE_INSENSITIVE);
    private static final Pattern SEQ = Pattern.compile("第\\s*(\\d+)\\s*序");
    private static final Pattern BOARD = Pattern.compile("RLN[A-Za-z0-9]+", Pattern.CASE_INSENSITIVE);
    private static final Pattern OUTBOUND = Pattern.compile("PDO[A-Za-z0-9]+", Pattern.CASE_INSENSITIVE);
    private static final ZoneId BEIJING = ShiftCalendar.ZONE;
    private static final DateTimeFormatter CLOCK =
            DateTimeFormatter.ofPattern("HH:mm", Locale.CHINA);
    private static final DateTimeFormatter MONTH_DAY =
            DateTimeFormatter.ofPattern("MM-dd", Locale.CHINA);
    private static final DateTimeFormatter FULL =
            DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.CHINA);


    final File file;
    final String name;
    final String month;
    final String path;
    /** `board` / `delivery` / `""`（认不出时按普通纸单显示）。 */
    final String kind;
    final String label;
    final String supplier;
    final String part;
    /** 第几序；0 表示不认识（配送单或旧名字）。 */
    final int seq;
    final String board;
    final String outbound;
    final String sourceId;
    /** 配送编号（看板号-行号）；排序单为空。 */
    final String deliveryNo;
    final String direction;
    final String summary;
    /** 出单时间（Unix 秒）；0 表示只有文件时间。 */
    final long created;
    final long mtime;
    final long size;
    /** 排序缓存：出单时间、所属班次开始时间与合并分组键，扫描排序时不重复计算。 */
    final long sortTime;
    final long shiftStart;
    final String sortGroup;

    boolean printed;
    String source = "";
    String receipt = "";
    long printedAt;
    boolean manualUnprinted;
    long pinnedUntil;
    /** 文件时间与已打印版本不同，但 SHA-256 内容一致，已保留打印状态。 */
    boolean contentVerified;
    /** 这是同一个文件名的新内容版本，旧版本此前已经打印过。 */
    boolean updatedAfterPrint;
    /** 上一次已打印版本的核实时间；没有旧打印记录时为 0。 */
    long previousPrintedAt;
    /** 首次需要时读取的 PDF 页数；-1 未读，0 读取失败。 */
    private int pageCount = -1;

    // 缓存跟随一次扫描产生的对象释放，避免跨版本或跨任务复用。
    private String searchText;
    private String title;
    private String spoken;
    private long spokenAt;
    private boolean spokenPrinted;
    private String shortTime;
    private long labelDay;
    private String clockTime;
    private String printTime;
    private long labelPrintedAt;

    private Paper(File file, String month, String kind, String supplier, String part, int seq,
                  String board, String outbound, String deliveryNo, String direction,
                  String summary, long created, String sourceId, long mtime, long size) {
        this.file = file;
        this.name = file.getName();
        this.month = month;
        this.path = month + "/" + this.name;
        this.kind = kind;
        this.label = "delivery".equals(kind) ? "配送单"
                : "board".equals(kind) ? "排序单" : "纸单";
        this.supplier = clean(supplier);
        this.part = clean(part);
        this.seq = seq;
        this.board = clean(board);
        this.outbound = clean(outbound);
        this.sourceId = clean(sourceId);
        this.deliveryNo = clean(deliveryNo);
        this.direction = clean(direction);
        this.summary = clean(summary);
        this.created = created;
        this.mtime = mtime;
        this.size = size;
        this.sortTime = created > 0 ? created * 1000L : this.mtime;
        this.shiftStart = ShiftCalendar.shiftStart(this.sortTime);
        this.sortGroup = kind + '\n' + supplier + '\n' + part;
    }

    private Paper(Paper source) {
        this.file = source.file;
        this.name = source.name;
        this.month = source.month;
        this.path = source.path;
        this.kind = source.kind;
        this.label = source.label;
        this.supplier = source.supplier;
        this.part = source.part;
        this.seq = source.seq;
        this.board = source.board;
        this.outbound = source.outbound;
        this.sourceId = source.sourceId;
        this.deliveryNo = source.deliveryNo;
        this.direction = source.direction;
        this.summary = source.summary;
        this.created = source.created;
        this.mtime = source.mtime;
        this.size = source.size;
        this.sortTime = source.sortTime;
        this.shiftStart = source.shiftStart;
        this.sortGroup = source.sortGroup;
        this.pageCount = source.pageCount;
        this.searchText = source.searchText;
    }

    /** 复用扫描时已解析的文件名与索引字段，打印状态等可变字段保持全新。 */
    Paper copyForScan() {
        return new Paper(this);
    }

    /** 从磁盘扫描快照恢复（{@link SnapshotCodec}）：所有事实字段已知，跳过解析与时间换算。 */
    Paper(File file, String month, String name, String kind, String supplier, String part, int seq,
          String board, String outbound, String sourceId, String deliveryNo, String direction,
          String summary, long created, long sortTime, long shiftStart, long mtime, long size,
          int pageCount, String source, String receipt, long printedAt, long pinnedUntil,
          long previousPrintedAt, boolean printed, boolean manualUnprinted,
          boolean contentVerified, boolean updatedAfterPrint) {
        this.file = file;
        this.name = name;
        this.month = month;
        this.path = month + "/" + name;
        this.kind = kind;
        this.label = "delivery".equals(kind) ? "配送单"
                : "board".equals(kind) ? "排序单" : "纸单";
        this.supplier = supplier;
        this.part = part;
        this.seq = seq;
        this.board = board;
        this.outbound = outbound;
        this.sourceId = sourceId;
        this.deliveryNo = deliveryNo;
        this.direction = direction;
        this.summary = summary;
        this.created = created;
        this.sortTime = sortTime;
        this.shiftStart = shiftStart;
        this.mtime = mtime;
        this.size = size;
        this.sortGroup = kind + '\n' + supplier + '\n' + part;
        this.pageCount = pageCount;
        this.source = source;
        this.receipt = receipt;
        this.printedAt = printedAt;
        this.pinnedUntil = pinnedUntil;
        this.previousPrintedAt = previousPrintedAt;
        this.printed = printed;
        this.manualUnprinted = manualUnprinted;
        this.contentVerified = contentVerified;
        this.updatedAfterPrint = updatedAfterPrint;
    }

    /** 供快照编码读取已缓存的页数（-1 未读）。 */
    int storedPageCount() {
        return pageCount;
    }

    /**
     * 扫描时构造。`meta` 是知微写的索引条目，可能为 null。
     * 索引只覆盖纸单事实，打印状态仍只来自共享状态文件。
     */
    static Paper from(File file, String month, JSONObject meta) {
        // 一次 stat 同时取得类型、修改时间和大小，文件在枚举期间消失时忽略。
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(file.toPath(), BasicFileAttributes.class);
            if (!attributes.isRegularFile()) return null;
        } catch (IOException ignored) {
            return null;
        }
        return from(file, month, meta, attributes.lastModifiedTime().toMillis(), attributes.size());
    }

    static Paper from(File file, String month, JSONObject meta, long mtime, long size) {
        String name = file.getName();
        String stem = name.toLowerCase(Locale.ROOT).endsWith(".pdf")
                ? name.substring(0, name.length() - 4) : name;
        String kind = "";
        String supplier = "";
        String part = "";
        int seq = 0;
        String board = "";
        String outbound = "";
        String deliveryNo = "";
        String direction = "";
        String summary = "";
        long created = 0;

        Matcher boardMatcher = SITE_BOARD.matcher(name);
        Matcher deliveryMatcher = SITE_DELIVERY.matcher(name);
        if (boardMatcher.matches()) {
            kind = "board";
            String[] head = splitSupplier(boardMatcher.group(1));
            supplier = head[0];
            part = head[1];
            seq = parseInt(boardMatcher.group(2));
            board = boardMatcher.group(3);
            outbound = boardMatcher.group(4);
        } else if (deliveryMatcher.matches()) {
            kind = "delivery";
            String[] head = splitSupplier(deliveryMatcher.group(1));
            supplier = head[0];
            part = deliveryMatcher.group(2).trim();
            board = deliveryMatcher.group(3);
            String suffix = deliveryMatcher.group(4);
            deliveryNo = suffix == null || suffix.isEmpty() ? board : board + "-" + suffix;
        } else {
            Matcher legacy = LEGACY.matcher(name);
            if (legacy.matches()) {
                kind = "配送单".equals(legacy.group(1)) ? "delivery" : "board";
                String order = legacy.group(2);
                Matcher boardHit = BOARD.matcher(order);
                if (boardHit.find()) {
                    board = boardHit.group();
                }
                Matcher outboundHit = OUTBOUND.matcher(order);
                if (outboundHit.find()) {
                    outbound = outboundHit.group();
                }
            } else if (stem.contains("配送单")) {
                kind = "delivery";
            } else if (stem.startsWith("出库单") || stem.startsWith("纸单")) {
                kind = "board";
            }
            if (board.isEmpty()) {
                Matcher hit = BOARD.matcher(stem);
                if (hit.find()) {
                    board = hit.group();
                }
            }
            if (outbound.isEmpty()) {
                Matcher hit = OUTBOUND.matcher(stem);
                if (hit.find()) {
                    outbound = hit.group();
                }
            }
            Matcher seqHit = SEQ.matcher(stem);
            if (seqHit.find()) {
                seq = parseInt(seqHit.group(1));
            }
        }

        String sourceId = "";
        if (meta != null) {
            // 索引是站点结构化字段的投影，优先于文件名猜测；空值不覆盖已有结果。
            kind = first(meta.optString("kind", ""), kind);
            supplier = first(meta.optString("supplier", ""), supplier);
            part = first(meta.optString("part", ""), part);
            int indexedSeq = meta.optInt("seq", 0);
            if (indexedSeq > 0) {
                seq = indexedSeq;
            }
            board = first(meta.optString("board", ""), board);
            String indexedOutbound = meta.optString("outbound", "");
            if (outbound.isEmpty() || outbound.equals(indexedOutbound)) {
                outbound = first(indexedOutbound, outbound);
                sourceId = meta.optString("id", "");
            }
            deliveryNo = first(meta.optString("delivery_no", ""), deliveryNo);
            direction = meta.optString("direction", "");
            summary = meta.optString("summary", "");
            created = meta.optLong("created", 0);
        }
        if ("delivery".equals(kind)) {
            seq = 0;
        }
        return new Paper(file, month, kind, supplier, part, seq, board, outbound,
                deliveryNo, direction, summary, created, sourceId, mtime, size);
    }

    /** `美辰-雾灯` → 供应商 `美辰`、部位 `雾灯`；供应商名里不带 `-`。 */
    private static String[] splitSupplier(String prefix) {
        String text = prefix == null ? "" : prefix.trim();
        int dash = text.indexOf('-');
        if (dash <= 0) {
            return new String[]{text, ""};
        }
        return new String[]{text.substring(0, dash), text.substring(dash + 1)};
    }

    private static String first(String value, String fallback) {
        String text = clean(value);
        return text.isEmpty() ? fallback : text;
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }

    private static int parseInt(String value) {
        try {
            return Integer.parseInt(value);
        } catch (Exception ignored) {
            return 0;
        }
    }

    boolean isDelivery() {
        return "delivery".equals(kind);
    }

    boolean needsPageCount() {
        return pageCount < 0;
    }

    /** 读取并缓存 PDF 页数；读取失败返回 0（不触发任何额外份数）。 */
    int pages() {
        if (pageCount < 0) {
            try {
                pageCount = PdfMerger.pageCount(file);
            } catch (Exception ignored) {
                pageCount = 0;
            }
        }
        return pageCount;
    }

    /** 扫描线程预读后同步给原型缓存，后续扫描与界面判断不再重新解析 PDF。 */
    void adoptPageCount(Paper source) {
        if (pageCount < 0 && source.pageCount >= 0) pageCount = source.pageCount;
    }

    /**
     * 这份纸单在打印/合并里的实际份数：看板件配送单是随货标签，无论用户选几份
     * 都只出 1 份；排序单按用户选的份数重复。开启「单页排序单两份」时，只有
     * 1 页的排序单自动补到至少 2 份，多页排序单与已选 2 份以上不受影响。
     */
    int copiesFor(int requested, boolean singlePageTwo) {
        if (isDelivery()) return 1;
        int base = Math.max(1, Math.min(PdfMerger.MAX_COPIES, requested));
        if (singlePageTwo && base < 2 && pages() == 1) return 2;
        return base;
    }

    /** 打印状态、队列提示里用的短标题。 */
    String title() {
        if (title == null) title = buildTitle();
        return title;
    }

    private String buildTitle() {
        if (isDelivery()) {
            return supplier.isEmpty() ? "看板件配送单" : supplier + " · 看板件配送单";
        }
        if (seq > 0 && !supplier.isEmpty() && !part.isEmpty()) {
            return "第 " + seq + " 序 · " + supplier + " · " + part;
        }
        if (seq > 0 && !part.isEmpty()) {
            return "第 " + seq + " 序 · " + part;
        }
        if (!board.isEmpty()) {
            return label + " · " + board;
        }
        return label + " · " + order();
    }

    /** 底栏一行放得下的短称呼：第 12 序 美辰雾灯 / 物产 配送单。 */
    String queueLabel() {
        if (isDelivery()) {
            return (supplier.isEmpty() ? "物产" : supplier) + " " + label;
        }
        if (seq > 0) {
            StringBuilder text = new StringBuilder("第").append(seq).append("序");
            if (!supplier.isEmpty()) {
                text.append(" ").append(supplier);
            }
            if (!part.isEmpty()) {
                text.append(part);
            }
            return text.toString();
        }
        return shortTitle();
    }

    /** 一句话里带上最关键的两项，用于进度与 toast。 */
    String shortTitle() {
        String title = title();
        if (!board.isEmpty() && !title.contains(board)) {
            return title + " · " + board;
        }
        return title;
    }

    String order() {
        if (!board.isEmpty()) {
            return board;
        }
        if (!outbound.isEmpty()) {
            return outbound;
        }
        String stem = name.toLowerCase(Locale.ROOT).endsWith(".pdf")
                ? name.substring(0, name.length() - 4) : name;
        return stem;
    }

    String outboundLine() {
        if (outbound.isEmpty()) {
            return "";
        }
        return isDelivery() ? "关联出库单 " + outbound : "出库单 " + outbound;
    }

    /** 列表第二行：看板 + 部位方向（如果有）。 */
    String identityLine() {
        StringBuilder text = new StringBuilder();
        if (isDelivery() && !deliveryNo.isEmpty()) {
            text.append("配送编号 ").append(deliveryNo);
            if (!direction.isEmpty()) {
                text.append(" · 方向 ").append(direction);
            }
            return text.toString();
        }
        if (!board.isEmpty()) {
            text.append("看板 ").append(board);
        }
        if (!direction.isEmpty()) {
            if (text.length() > 0) {
                text.append(" · ");
            }
            text.append("方向 ").append(direction);
        }
        if (text.length() == 0 && !outbound.isEmpty()) {
            text.append("出库单 ").append(outbound);
        }
        return text.toString();
    }

    String codes() {
        String identity = identityLine();
        if (outbound.isEmpty() || (board.isEmpty() && direction.isEmpty())) return identity;
        return identity + "\n" + outboundLine();
    }

    /** 仅在首次查找时建立。字段用换行分隔，单行查询不会跨越两个编号误命中。 */
    boolean matches(String lowerQuery) {
        if (searchText == null) buildSearchText();
        return searchText.contains(lowerQuery);
    }

    private String buildSearchText() {
        searchText = (name + "\n" + board + "\n" + outbound + "\n" + deliveryNo + "\n"
                + supplier + "\n" + part + "\n" + summary + "\n" + direction + "\n" + label
                + (seq > 0 ? "\n第" + seq + "序" : "")).toLowerCase(Locale.ROOT);
        return searchText;
    }

    /** 扫描线程预建查找文本，原型缓存与本次扫描共用同一字符串，首次查找不再卡主线程。 */
    void warmSearch() {
        if (searchText == null) buildSearchText();
    }

    String summaryLine() {
        return summary;
    }

    long sortTime() {
        return sortTime;
    }

    /** 同方向内的固定观察顺序：左前、右前、左后、右后，其余按原文。 */
    int directionRank() {
        switch (direction) {
            case "左前": return 0;
            case "右前": return 1;
            case "左后": return 2;
            case "右后": return 3;
            default: return 4;
        }
    }

    String fullTimeLabel() {
        long when = created > 0 ? created * 1000L : mtime;
        return FULL.format(Instant.ofEpochMilli(when).atZone(BEIJING));
    }

    private static volatile long todayCachedAt;
    private static volatile long todayCachedEpochDay;

    /** 当天日期（北京时区 epochDay）按分钟缓存，避免每次绑定都分配 ZonedDateTime。 */
    private static long todayEpochDay(long now) {
        long at = todayCachedAt;
        if (at != 0 && now >= at && now - at < 60_000L) return todayCachedEpochDay;
        long day = Instant.ofEpochMilli(now).atZone(BEIJING).toLocalDate().toEpochDay();
        todayCachedEpochDay = day;
        todayCachedAt = now;
        return day;
    }

    /** 列表右侧：今天只给时分，旧单给月日。 */
    String timeLabel() {
        long now = System.currentTimeMillis();
        long today = todayEpochDay(now);
        if (shortTime == null || today != labelDay) {
            long when = sortTime();
            long day = Instant.ofEpochMilli(when).atZone(BEIJING).toLocalDate().toEpochDay();
            shortTime = (day == today ? CLOCK : MONTH_DAY)
                    .format(Instant.ofEpochMilli(when).atZone(BEIJING));
            labelDay = today;
        }
        return shortTime;
    }

    /** 已打印列表在班次标题下只需要时分；日期由班次标题负责。 */
    String clockLabel() {
        if (clockTime == null) {
            clockTime = CLOCK.format(Instant.ofEpochMilli(sortTime()).atZone(BEIJING));
        }
        return clockTime;
    }

    String createdLabel() {
        return (created > 0 ? "出单 " : "落盘 ") + fullTimeLabel();
    }

    String printedLabel() {
        if (printedAt <= 0) return "";
        if (printTime == null || labelPrintedAt != printedAt) {
            labelPrintedAt = printedAt;
            printTime = FULL.format(Instant.ofEpochMilli(printedAt).atZone(BEIJING));
        }
        return printTime;
    }

    /** 手动清理按打印时间判断新旧；未打印时才退回文件时间。 */
    long cleanupTime() {
        return printedAt > 0 ? printedAt : mtime;
    }

    String sizeLabel() {
        if (size < 1024) {
            return size + " B";
        }
        if (size < 1024 * 1024) {
            return String.format(Locale.CHINA, "%.0f KB", size / 1024.0);
        }
        return String.format(Locale.CHINA, "%.1f MB", size / (1024.0 * 1024.0));
    }

    String statusLabel() {
        return printed ? "已打印" : "未打印";
    }

    String spoken() {
        if (spoken != null && spokenAt == printedAt && spokenPrinted == printed) return spoken;
        spokenAt = printedAt;
        spokenPrinted = printed;
        StringBuilder text = new StringBuilder(title());
        if (isDelivery() && !deliveryNo.isEmpty()) {
            if (!text.toString().contains(deliveryNo)) {
                text.append("，配送编号 ").append(deliveryNo);
            }
        } else if (!board.isEmpty() && !text.toString().contains(board)) {
            text.append("，看板 ").append(board);
        }
        if (!outbound.isEmpty()) {
            text.append("，").append(isDelivery() ? "关联出库单 " : "出库单 ").append(outbound);
        }
        if (!direction.isEmpty()) {
            text.append("，方向 ").append(direction);
        }
        if (!summary.isEmpty()) {
            text.append("，").append(summary);
        }
        text.append("，").append(createdLabel());
        text.append("，").append(printed ? "已打印" : "未打印");
        if (printedAt > 0) {
            text.append("于 ").append(printedLabel());
        }
        if (contentVerified) {
            text.append("，文件时间已更新，内容与已打印版本一致，已保留打印记录");
        } else if (updatedAfterPrint) {
            text.append("，文件已重新生成，之前版本");
            if (previousPrintedAt > 0) {
                text.append("于 ").append(previousPrintedLabel());
            }
            text.append("已打印");
        }
        spoken = text.toString();
        return spoken;
    }

    /** 同一文件名的新版本出现时，说明旧版本何时打印过。 */
    String previousPrintedLabel() {
        if (previousPrintedAt <= 0) return "";
        return FULL.format(Instant.ofEpochMilli(previousPrintedAt).atZone(BEIJING));
    }

    boolean sameVersion(long mtime, long size) {
        return this.mtime == mtime && this.size == size;
    }
}
