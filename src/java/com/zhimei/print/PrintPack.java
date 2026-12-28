package com.zhimei.print;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/**
 * 知微生成的「打印包」：同一批纸单按出单顺序合成的一份 PDF。
 *
 * <p>包是快照：成员文件重新渲染后，包里仍是旧内容。App 会标出「含旧版」，
 * 打印后只记仍与包内版本一致的成员，新版本保持未打印，不会被误标。</p>
 */
final class PrintPack {
    static final String DIR_NAME = "打印包";
    static final String PREFIX = "知微打印包-";

    final File file;
    final String name;
    final String path;
    final long created;
    final long mtime;
    final long size;
    final int pages;
    /** 知微合并时每份纸单排了几份。旧索引没有这项时按 1 算。 */
    final int copies;
    /** 知微合并时是否开启「单页排序单两份」。 */
    final boolean singlePageTwo;
    final List<Item> items;
    /** 索引里有清单；没有清单时只能打开打印，不能自动回写成员状态。 */
    final boolean manifest;
    /** 任一成员当前文件与包内版本不一致或已缺失。 */
    final boolean stale;
    final int staleCount;
    final int printedCount;
    final boolean printed;
    /** 包内每份成员的状态文件都仍是这个版本且已打印（含源文件后来更新的旧版快照）。 */
    final boolean allMembersPrinted;
    final long lastPrintedAt;
    final long pinnedUntil;
    /** 还没打印、且当前文件仍与包内版本一致的成员数；列表与提示条直接读，不再每次分配列表。 */
    final int currentUnprintedCount;
    /** 包内是否有看板件配送单 / 排序单。 */
    final boolean containsDelivery;
    final boolean containsBoard;
    private String displayTime;
    private String sizeText;
    private String spokenText;

    private PrintPack(File file, long created, int pages, int copies, boolean singlePageTwo,
                      List<Item> items, boolean manifest, long pinnedUntil) {
        this(file, created, pages, copies, singlePageTwo, items, manifest, pinnedUntil,
                file.lastModified(), file.length());
    }

    /** 从磁盘扫描快照恢复：文件时间与大小随快照保存，不再访问磁盘。 */
    PrintPack(File file, long created, int pages, int copies, boolean singlePageTwo,
              List<Item> items, boolean manifest, long pinnedUntil, long mtime, long size) {
        this.file = file;
        this.name = file.getName();
        this.path = DIR_NAME + "/" + name;
        this.created = created > 0 ? created : mtime / 1000L;
        this.mtime = mtime;
        this.size = size;
        this.pages = pages;
        this.copies = copies < 1 || copies > PdfMerger.MAX_COPIES ? 1 : copies;
        this.singlePageTwo = singlePageTwo;
        this.items = Collections.unmodifiableList(items);
        this.manifest = manifest;
        this.pinnedUntil = pinnedUntil;
        boolean dirty = false;
        int done = 0;
        int outdated = 0;
        int unprintedNow = 0;
        boolean delivery = false;
        boolean board = false;
        boolean allStatePrinted = true;
        long latestPrinted = 0;
        for (Item item : items) {
            if (item.printed) {
                done++;
            } else if (!item.stale && item.paper != null) {
                unprintedNow++;
            }
            if (item.stale) {
                outdated++;
                dirty = true;
            }
            if (item.isDelivery()) delivery = true;
            else board = true;
            if (!item.statePrinted) allStatePrinted = false;
            if (item.printedAt > latestPrinted) latestPrinted = item.printedAt;
        }
        this.printedCount = done;
        this.staleCount = outdated;
        this.stale = dirty;
        this.printed = manifest && !items.isEmpty() && done == items.size();
        this.allMembersPrinted = manifest && !items.isEmpty() && allStatePrinted;
        this.lastPrintedAt = latestPrinted;
        this.currentUnprintedCount = unprintedNow;
        this.containsDelivery = delivery;
        this.containsBoard = board;
    }

    /**
     * 从磁盘文件与索引清单还原。清单缺失、损坏或版本对不上时仍返回一个可打印的包，
     * 只是无法把成员自动标为已打印。
     */
    static PrintPack from(File file, JSONObject meta, JSONObject files,
                          Map<String, Paper> papers, JSONObject state) {
        long pinned = 0;
        if (state != null) {
            JSONObject packs = state.optJSONObject("packs");
            JSONObject mark = packs == null ? null : packs.optJSONObject(file.getName());
            if (mark != null) pinned = mark.optLong("pinned_until", 0);
        }
        if (meta == null) {
            return new PrintPack(file, 0, 0, 1, false, new ArrayList<>(), false, pinned);
        }
        long created = meta.optLong("created", 0);
        int pages = meta.optInt("pages", 0);
        int copies = meta.optInt("copies", 1);
        boolean singlePageTwo = meta.optBoolean("single_page_two", false);
        List<Item> items = new ArrayList<>();
        JSONArray array = meta.optJSONArray("items");
        java.util.Set<String> seen = new java.util.HashSet<>();
        if (array != null) {
            for (int i = 0; i < array.length(); i++) {
                JSONObject entry = array.optJSONObject(i);
                if (entry == null) {
                    continue;
                }
                String member = entry.optString("name", "");
                if (member.isEmpty() || member.contains("/") || member.contains("\\")) {
                    continue;
                }
                Item item = new Item(entry, member);
                if (!seen.add(member) || item.mtime <= 0 || item.size <= 0) continue;
                item.resolve(files, papers);
                items.add(item);
            }
        }
        if (array == null || items.size() != array.length() || pages <= 0
                || !meta.optString("path").equals(DIR_NAME + "/" + file.getName())) {
            return new PrintPack(file, created, 0, 1, false, new ArrayList<>(), false, pinned);
        }
        return new PrintPack(file, created, pages, copies, singlePageTwo,
                items, !items.isEmpty(), pinned);
    }

    boolean validName() {
        return validName(name);
    }

    static boolean validName(String name) {
        return name != null && name.startsWith(PREFIX) && name.endsWith(".pdf")
                && name.length() <= 160 && !name.contains("/") && !name.contains("\\")
                && !name.contains("..") && !name.startsWith(".");
    }

    int count() {
        return items.size();
    }

    /** 包里是否有看板件配送单：它们永远只排 1 份，不参与 App 的份数差异提示。 */
    boolean hasDelivery() {
        return containsDelivery;
    }

    /** 包里是否有排序单：只有排序单会按配置的份数重复排版。 */
    boolean hasBoard() {
        return containsBoard;
    }

    /** 还没打印、且当前文件仍与包内版本一致的成员；可以安全地用来「只打剩余」。 */
    List<Item> currentUnprinted() {
        List<Item> out = new ArrayList<>();
        for (Item item : items) {
            if (!item.printed && !item.stale && item.paper != null) {
                out.add(item);
            }
        }
        return out;
    }

    int staleCount() {
        return staleCount;
    }

    /** 手动清理按打印完成时间判断新旧；没有打印时间时退回包文件时间。 */
    long cleanupTime() {
        return lastPrintedAt > 0 ? lastPrintedAt : mtime;
    }

    List<Item> staleUnprinted() {
        List<Item> out = new ArrayList<>();
        for (Item item : items) {
            if (!item.printed && item.stale) {
                out.add(item);
            }
        }
        return out;
    }

    String title() {
        if (!manifest) {
            return "打印包 · 缺少清单";
        }
        return "打印包 · " + items.size() + " 份";
    }

    String statusLabel() {
        if (!manifest) {
            return "缺少清单";
        }
        if (printed) {
            return "已打印";
        }
        if (stale) {
            return "含旧版";
        }
        if (printedCount > 0) {
            return "已打印 " + printedCount + "/" + items.size();
        }
        return "待打印";
    }

    String describe() {
        StringBuilder text = new StringBuilder(title());
        if (copies > 1) {
            text.append(" · 打印份数 ").append(copies);
        } else if (singlePageTwo && hasBoard()) {
            text.append(" · 单页排序单 2 份");
        }
        if (pages > 0) {
            text.append(" · ").append(pages).append(" 页");
        }
        text.append(" · ").append(sizeLabel());
        if (stale) {
            text.append(" · 含旧版");
        }
        return text.toString();
    }

    String spoken() {
        if (spokenText != null) return spokenText;
        StringBuilder text = new StringBuilder(title());
        if (copies > 1) {
            text.append("，打印份数 ").append(copies);
        } else if (singlePageTwo && hasBoard()) {
            text.append("，单页排序单自动两份");
        }
        if (pages > 0) {
            text.append("，共 ").append(pages).append(" 页");
        }
        text.append("，").append(printed ? "已打印" : "未打印");
        if (printedCount > 0 && !printed) {
            text.append("，其中 ").append(printedCount).append(" 份已打印");
        }
        if (stale) {
            text.append("，有成员已更新，包里是旧版本");
        }
        if (!manifest) {
            text.append("，缺少成员清单");
        }
        text.append("，").append(timeLabel());
        spokenText = text.toString();
        return spokenText;
    }

    String sizeLabel() {
        if (sizeText != null) return sizeText;
        if (size < 1024) {
            sizeText = size + " B";
        } else if (size < 1024 * 1024) {
            sizeText = String.format(Locale.CHINA, "%.0f KB", size / 1024.0);
        } else {
            sizeText = String.format(Locale.CHINA, "%.1f MB", size / (1024.0 * 1024.0));
        }
        return sizeText;
    }

    String timeLabel() {
        if (displayTime == null) displayTime = format("MM-dd HH:mm").format(new Date(created * 1000L));
        return displayTime;
    }

    private static SimpleDateFormat format(String pattern) {
        SimpleDateFormat format = new SimpleDateFormat(pattern, Locale.CHINA);
        format.setTimeZone(TimeZone.getTimeZone("Asia/Shanghai"));
        return format;
    }

    static final class Item {
        final String name;
        final String path;
        final String kind;
        final String supplier;
        final String part;
        final int seq;
        final String board;
        final String outbound;
        final String direction;
        final String summary;
        final long created;
        final long mtime;
        final long size;

        Paper paper;
        boolean printed;
        boolean stale;
        /** 共享状态里这一版已被核对出纸；旧版快照成员也用这个判断能否清理。 */
        boolean statePrinted;
        /** 共享状态正被待核对任务占用，清理与重打保护用，不影响已打印事实。 */
        boolean pinned;
        long printedAt;

        /** 从磁盘扫描快照恢复（{@link SnapshotCodec}）。 */
        Item(String name, String path, String kind, String supplier, String part, int seq,
             String board, String outbound, String direction, String summary, long created,
             long mtime, long size, Paper paper, boolean printed, boolean stale,
             boolean statePrinted, boolean pinned, long printedAt) {
            this.name = name;
            this.path = path;
            this.kind = kind;
            this.supplier = supplier;
            this.part = part;
            this.seq = seq;
            this.board = board;
            this.outbound = outbound;
            this.direction = direction;
            this.summary = summary;
            this.created = created;
            this.mtime = mtime;
            this.size = size;
            this.paper = paper;
            this.printed = printed;
            this.stale = stale;
            this.statePrinted = statePrinted;
            this.pinned = pinned;
            this.printedAt = printedAt;
        }

        Item(JSONObject entry, String name) {
            this.name = name;
            this.path = entry.optString("path", "");
            this.kind = entry.optString("kind", "");
            this.supplier = entry.optString("supplier", "");
            this.part = entry.optString("part", "");
            this.seq = entry.optInt("seq", 0);
            this.board = entry.optString("board", "");
            this.outbound = entry.optString("outbound", "");
            this.direction = entry.optString("direction", "");
            this.summary = entry.optString("summary", "");
            this.created = entry.optLong("created", 0);
            this.mtime = entry.optLong("mtime", 0);
            this.size = entry.optLong("size", 0);
        }

        void resolve(JSONObject files, Map<String, Paper> papers) {
            paper = papers.get(name);
            JSONObject mark = files == null ? null : files.optJSONObject(name);
            boolean sameState = mark != null
                    && mark.optLong("mtime", -1) == mtime
                    && mark.optLong("size", -1) == size;
            pinned = mark != null && mark.optLong("pinned_until", 0) > System.currentTimeMillis();
            statePrinted = sameState
                    && !mark.optBoolean("manual_unprinted", false)
                    && mark.optLong("printed_at", 0) > 0;
            printedAt = statePrinted ? mark.optLong("printed_at", 0) : 0;
            if (paper != null) {
                boolean same = paper.sameVersion(mtime, size) && paper.path.equals(path);
                stale = !same;
                printed = same && statePrinted;
                return;
            }
            // 源文件已经不在了：只要状态文件里仍是包内这一版且已打印，就算已打印；
            // 否则包内这一版无法再从源文件复现，标为旧版/缺失。
            printed = statePrinted;
            stale = !printed;
        }

        boolean isDelivery() {
            return "delivery".equals(kind);
        }

        String label() {
            return isDelivery() ? "配送单" : "board".equals(kind) ? "排序单" : "纸单";
        }

        String title() {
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
                return label() + " · " + board;
            }
            return label();
        }

        String identityLine() {
            StringBuilder text = new StringBuilder();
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

        String spoken() {
            StringBuilder text = new StringBuilder(title());
            if (!board.isEmpty() && !text.toString().contains(board)) {
                text.append("，看板 ").append(board);
            }
            if (!outbound.isEmpty()) {
                text.append("，").append(isDelivery() ? "关联出库单 " : "出库单 ").append(outbound);
            }
            if (!summary.isEmpty()) {
                text.append("，").append(summary);
            }
            text.append("，").append(printed ? "已打印" : stale ? "已更新，包里是旧版" : "未打印");
            return text.toString();
        }
    }
}
