package com.zhimei.print;

import org.json.JSONObject;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 纯 JVM 回归：班次边界、跨零点归属、文件夹折叠/展开与排序。 */
public final class ShiftAndFeedTest {
    private static final ZoneId ZONE = ShiftCalendar.ZONE;
    private static int checks;

    public static void main(String[] args) throws Exception {
        testShiftBoundaries();
        testShiftLabels();
        testFeedGroupingAndExpansion();
        testSearchShapeAndSingleRow();
        testBulkSelectionModel();
        System.out.println("OK " + checks + " checks");
    }

    private static void testShiftBoundaries() {
        long nightStart = millis(2026, 12, 17, 19, 0);
        long dayStart = millis(2026, 12, 18, 7, 0);
        long nextNight = millis(2026, 12, 18, 19, 0);
        eq("06:59 belongs to previous night", nightStart, ShiftCalendar.shiftStart(millis(2026, 12, 18, 6, 59)));
        eq("07:00 starts day shift", dayStart, ShiftCalendar.shiftStart(dayStart));
        eq("18:59 still day shift", dayStart, ShiftCalendar.shiftStart(millis(2026, 12, 18, 18, 59)));
        eq("19:00 starts night shift", nextNight, ShiftCalendar.shiftStart(nextNight));
        eq("00:00 belongs to previous night", nightStart, ShiftCalendar.shiftStart(millis(2026, 12, 18, 0, 0)));
        eq("02:00 belongs to previous night", nightStart, ShiftCalendar.shiftStart(millis(2026, 12, 18, 2, 0)));
        eq("shift end is 12h", nightStart + 12 * 3600_000L, ShiftCalendar.shiftEnd(nightStart));
        eq("night identified", false, ShiftCalendar.isDayShift(nightStart));
        eq("day identified", true, ShiftCalendar.isDayShift(dayStart));
    }

    private static void testShiftLabels() {
        long day = millis(2026, 12, 18, 7, 0);
        long prevNight = millis(2026, 12, 17, 19, 0);
        long older = millis(2026, 12, 16, 7, 0);
        long now = millis(2026, 12, 18, 13, 0);
        ShiftCalendar.Info today = ShiftCalendar.describe(day, now);
        eq("today label", "今天 · 白班", today.label);
        eq("today current", true, today.current);
        eq("today range", "07:00–19:00", today.timeRange);
        assertTrue("current meta", today.meta.contains("当前班次"));

        ShiftCalendar.Info lastNight = ShiftCalendar.describe(prevNight, now);
        eq("yesterday night label", "昨天 · 夜班", lastNight.label);
        eq("yesterday night not current", false, lastNight.current);
        eq("night range", "19:00–次日 07:00", lastNight.timeRange);

        ShiftCalendar.Info old = ShiftCalendar.describe(older, now);
        assertTrue("older date has date", old.label.startsWith("12-16"));
        assertTrue("older is day shift", old.label.endsWith("白班"));
        assertTrue("no current marker for old", !old.meta.contains("当前班次"));

        // 凌晨 03:00 仍处于前一天 19:00 开始的夜班。
        long earlyNow = millis(2026, 12, 18, 3, 0);
        ShiftCalendar.Info activeNight = ShiftCalendar.describe(prevNight, earlyNow);
        eq("early morning current night", true, activeNight.current);
        eq("early morning label uses start date", "昨天 · 夜班", activeNight.label);
    }

    private static void testFeedGroupingAndExpansion() throws Exception {
        Path dir = Files.createTempDirectory("zhimei-feed-test");
        List<Paper> papers = new ArrayList<>();
        // 今天白班 07:00–19:00
        papers.add(paper(dir, "美辰-雾灯-第7序-看板RLN261218851044-出库单PDO1261218005104.pdf",
                2026, 12, 18, 8, 21, "board", "美辰", "雾灯", 7, "", "RLN261218851044", "PDO1261218005104"));
        papers.add(paper(dir, "美辰-雾灯-第8序-看板RLN261218852036-出库单PDO1261218005721.pdf",
                2026, 12, 18, 8, 51, "board", "美辰", "雾灯", 8, "", "RLN261218852036", "PDO1261218005721"));
        papers.add(paper(dir, "美辰-雾灯-第11序-看板RLN261218858124-出库单PDO1261218009384.pdf",
                2026, 12, 18, 12, 59, "board", "美辰", "雾灯", 11, "", "RLN261218858124", "PDO1261218009384"));
        papers.add(paper(dir, "物产-门下装饰板-第4序-看板RLN261218856860-出库单PDO1261218008562.pdf",
                2026, 12, 18, 11, 29, "board", "物产", "门下装饰板", 4, "左前", "RLN261218856860", "PDO1261218008562"));
        papers.add(paper(dir, "物产-门下装饰板-第4序-看板RLN261218856861-出库单PDO1261218008563.pdf",
                2026, 12, 18, 11, 29, "board", "物产", "门下装饰板", 4, "右前", "RLN261218856861", "PDO1261218008563"));
        papers.add(paper(dir, "物产-看板件配送单-左翼子板盖板-RLN261218856022-001.pdf",
                2026, 12, 18, 10, 51, "delivery", "物产", "左翼子板盖板", 0, "", "RLN261218856022", "PDO3261218008967"));
        // 昨天夜班 19:00–次日 07:00：跨零点必须归在同一夜班
        papers.add(paper(dir, "美辰-雾灯-第1序-看板RLN261217850001-出库单PDO1261217000001.pdf",
                2026, 12, 17, 23, 0, "board", "美辰", "雾灯", 1, "", "RLN261217850001", "PDO1261217000001"));
        papers.add(paper(dir, "美辰-雾灯-第2序-看板RLN261218850002-出库单PDO1261218000002.pdf",
                2026, 12, 18, 2, 0, "board", "美辰", "雾灯", 2, "", "RLN261218850002", "PDO1261218000002"));
        papers.add(paper(dir, "美辰-雾灯-第3序-看板RLN261218850003-出库单PDO1261218000003.pdf",
                2026, 12, 18, 6, 59, "board", "美辰", "雾灯", 3, "", "RLN261218850003", "PDO1261218000003"));
        // 今天白班 07:00 起属于新班次
        papers.add(paper(dir, "美辰-雾灯-第4序-看板RLN261218850004-出库单PDO1261218000004.pdf",
                2026, 12, 18, 7, 0, "board", "美辰", "雾灯", 4, "", "RLN261218850004", "PDO1261218000004"));
        // 更早的白班单独成组
        papers.add(paper(dir, "物产-前轮眉前段-第1序-看板RLN261216850001-出库单PDO1261216000001.pdf",
                2026, 12, 16, 10, 0, "board", "物产", "前轮眉前段", 1, "左前", "RLN261216850001", "PDO1261216000001"));
        for (Paper p : papers) {
            p.printed = true;
            p.printedAt = p.sortTime();
        }

        long now = millis(2026, 12, 18, 13, 0);
        List<PrintedFeed.Entry> collapsed = PrintedFeed.build(papers, false,
                Collections.emptySet(), Collections.emptySet(), now);
        List<PrintedFeed.Entry> shifts = new ArrayList<>();
        for (PrintedFeed.Entry e : collapsed) {
            if (e.type == PrintedFeed.TYPE_SHIFT) shifts.add(e);
        }
        eq("three shifts", 3, shifts.size());
        eq("newest shift first", "今天 · 白班", shifts.get(0).shift.label);
        eq("second shift yesterday night", "昨天 · 夜班", shifts.get(1).shift.label);
        eq("today day count", 7, shifts.get(0).shiftPapers);
        eq("yesterday night count includes post-midnight", 3, shifts.get(1).shiftPapers);
        eq("old day shift", true, shifts.get(2).shift.label.endsWith("白班"));
        assertTrue("old day starts 12-16", shifts.get(2).shift.label.startsWith("12-16"));

        PrintedFeed.Entry meichenToday = null;
        PrintedFeed.Entry delivery = null;
        for (PrintedFeed.Entry e : collapsed) {
            if (e.shift == null) {
                if (e.type == PrintedFeed.TYPE_FOLDER && e.folderTitle.equals("美辰 · 雾灯")
                        && e.folderCount == 4) meichenToday = e;
                if (e.type == PrintedFeed.TYPE_PAPER && e.paper.isDelivery()) delivery = e;
            }
        }
        assertTrue("today meichen folder", meichenToday != null);
        assertTrue("delivery standalone", delivery != null);
        eq("today folder count", 4, meichenToday.papers.size());
        assertTrue("folder meta seq", meichenToday.folderMeta.contains("第 4–11 序"));
        assertTrue("folder not expanded by default", !meichenToday.expanded);
        eq("child rows hidden when collapsed", 0, countType(collapsed, PrintedFeed.TYPE_PAPER, true));

        // 展开今天美辰雾灯文件夹
        Set<String> expanded = new HashSet<>();
        expanded.add(meichenToday.folderKey);
        List<PrintedFeed.Entry> open = PrintedFeed.build(papers, false, expanded,
                Collections.emptySet(), now);
        List<Paper> children = new ArrayList<>();
        for (PrintedFeed.Entry e : open) {
            if (e.type == PrintedFeed.TYPE_PAPER && e.nested) children.add(e.paper);
        }
        // 只有美辰今天这 3 份被展开（其他文件夹默认收起）
        eq("four nested children", 4, children.size());
        eq("newest child first", 11, children.get(0).seq);
        eq("oldest child last", 4, children.get(3).seq);
        for (PrintedFeed.Entry e : open) {
            if (e.type == PrintedFeed.TYPE_FOLDER && e.folderKey.equals(meichenToday.folderKey)) {
                eq("expanded flag", true, e.expanded);
            }
        }
        // 同一时间左右件按左前、右前排列
        PrintedFeed.Entry door = null;
        for (PrintedFeed.Entry e : collapsed) {
            if (e.type == PrintedFeed.TYPE_FOLDER && e.folderTitle.equals("物产 · 门下装饰板")) door = e;
        }
        assertTrue("door folder", door != null);
        eq("left front first", "左前", door.papers.get(0).direction);
        eq("right front second", "右前", door.papers.get(1).direction);

        // 排序快照：班次新到旧，夜班跨零点的 02:00 仍排在今天白班之后。
        List<Paper> sorted = new ArrayList<>(papers);
        PrintedFeed.sortForPrinted(sorted);
        eq("snapshot newest shift first", 11, sorted.get(0).seq);
        boolean sawTodayDay = false;
        boolean sawOldNight = false;
        for (Paper p : sorted) {
            if (p.shiftStart == millis(2026, 12, 18, 7, 0)) sawTodayDay = true;
            if (p.shiftStart == millis(2026, 12, 17, 19, 0)) sawOldNight = true;
            assertTrue("day shift before old night", !(sawOldNight && p.shiftStart == millis(2026, 12, 18, 7, 0)));
        }
        assertTrue("both shifts present", sawTodayDay && sawOldNight);

        // 展开后子行标记
        boolean firstNestedSeen = false;
        boolean lastNestedSeen = false;
        for (PrintedFeed.Entry e : open) {
            if (e.type == PrintedFeed.TYPE_PAPER && e.nested && e.paper.seq == 11) {
                firstNestedSeen = e.firstInFolder && !e.lastInFolder;
            }
            if (e.type == PrintedFeed.TYPE_PAPER && e.nested && e.paper.seq == 4) {
                lastNestedSeen = e.lastInFolder && !e.firstInFolder;
            }
        }
        assertTrue("nested first/last flags", firstNestedSeen && lastNestedSeen);
        eq("clock label", "12:59", sorted.get(0).clockLabel());
    }

    private static void testSearchShapeAndSingleRow() throws Exception {
        Path dir = Files.createTempDirectory("zhimei-search-test");
        List<Paper> papers = new ArrayList<>();
        papers.add(paper(dir, "美辰-雾灯-第7序-看板RLN261218851044-出库单PDO1261218005104.pdf",
                2026, 12, 18, 8, 21, "board", "美辰", "雾灯", 7, "", "RLN261218851044", "PDO1261218005104"));
        papers.add(paper(dir, "美辰-雾灯-第8序-看板RLN261218852036-出库单PDO1261218005721.pdf",
                2026, 12, 18, 8, 51, "board", "美辰", "雾灯", 8, "", "RLN261218852036", "PDO1261218005721"));
        List<Paper> filtered = new ArrayList<>();
        filtered.add(papers.get(1));
        long now = millis(2026, 12, 18, 13, 0);
        List<PrintedFeed.Entry> feed = PrintedFeed.build(filtered, true,
                Collections.emptySet(), Collections.emptySet(), now);
        // 单个匹配结果直接显示为纸单行，不制造只有一个成员的文件夹。
        eq("single search result direct row", PrintedFeed.TYPE_PAPER, feed.get(1).type);
        eq("matched count in shift header", 1, feed.get(0).shiftPapers);
        // 查找结果里的文件夹默认展开，除非显式收起。
        List<PrintedFeed.Entry> both = PrintedFeed.build(papers, true,
                Collections.emptySet(), Collections.emptySet(), now);
        eq("filtered folder auto expanded", PrintedFeed.TYPE_FOLDER, both.get(1).type);
        eq("filtered folder expanded flag", true, both.get(1).expanded);
        eq("filtered nested rows visible", 2, countType(both, PrintedFeed.TYPE_PAPER, true));
        Set<String> collapsed = new HashSet<>();
        collapsed.add(both.get(1).folderKey);
        List<PrintedFeed.Entry> closed = PrintedFeed.build(papers, true,
                Collections.emptySet(), collapsed, now);
        eq("search can collapse folder", false, closed.get(1).expanded);
    }

    private static void testBulkSelectionModel() throws Exception {
        Path dir = Files.createTempDirectory("zhimei-bulk-test");
        List<Paper> folder = new ArrayList<>();
        folder.add(paper(dir, "美辰-雾灯-第7序-看板RLN261218851044-出库单PDO1261218005104.pdf",
                2026, 12, 18, 8, 21, "board", "美辰", "雾灯", 7, "左前",
                "RLN261218851044", "PDO1261218005104"));
        folder.add(paper(dir, "美辰-雾灯-第8序-看板RLN261218852036-出库单PDO1261218005721.pdf",
                2026, 12, 18, 8, 51, "board", "美辰", "雾灯", 8, "右前",
                "RLN261218852036", "PDO1261218005721"));
        folder.add(paper(dir, "美辰-雾灯-第11序-看板RLN261218858124-出库单PDO1261218009384.pdf",
                2026, 12, 18, 12, 59, "board", "美辰", "雾灯", 11, "",
                "RLN261218858124", "PDO1261218009384"));
        for (Paper p : folder) {
            p.printed = true;
            p.printedAt = p.sortTime();
        }
        long now = millis(2026, 12, 18, 13, 0);
        Set<String> selected = new HashSet<>();
        Set<String> none = Collections.emptySet();
        eq("empty folder state", 0, BulkSelection.folderState(folder, selected, now, none));
        eq("no folders selected", 0, BulkSelection.folderCount(selected,
                java.util.Map.of(folder.get(0).name, "k", folder.get(1).name, "k")));

        BulkSelection.toggleFolder(folder, selected, now, none);
        eq("toggle folder selects all eligible", 3, selected.size());
        eq("full folder state", 2, BulkSelection.folderState(folder, selected, now, none));

        folder.get(2).pinnedUntil = now + 60_000L;
        eq("pinned member excluded", 2, BulkSelection.eligiblePapers(folder, now,
                Collections.emptySet()).size());
        folder.get(2).pinnedUntil = 0;
        Set<String> protectedPapers = new HashSet<>();
        protectedPapers.add(folder.get(2).name);
        eq("protected member excluded", 2, BulkSelection.eligiblePapers(folder, now,
                protectedPapers).size());
        selected.clear();
        selected.add(folder.get(0).name);
        eq("partial state with protected member", 1,
                BulkSelection.folderState(folder, selected, now, protectedPapers));
        BulkSelection.toggleFolder(folder, selected, now, protectedPapers);
        eq("toggle partial selects all eligible", 2, selected.size());
        assertTrue("protected member not selected", !selected.contains(folder.get(2).name));
        BulkSelection.toggleFolder(folder, selected, now, protectedPapers);
        eq("toggle full clears eligible", 0, selected.size());
        assertTrue("protected member remains untouched", !selected.contains(folder.get(2).name));
        selected.add(folder.get(0).name);
        selected.add(folder.get(2).name);
        java.util.Map<String, String> folderOfPaper = new java.util.HashMap<>();
        folderOfPaper.put(folder.get(0).name, "a");
        folderOfPaper.put(folder.get(2).name, "a");
        folderOfPaper.put(folder.get(1).name, "b");
        eq("distinct selected folders", 1, BulkSelection.folderCount(selected, folderOfPaper));
        selected.add(folder.get(1).name);
        eq("two distinct selected folders", 2,
                BulkSelection.folderCount(selected, folderOfPaper));
    }

    private static Paper paper(Path dir, String name, int y, int m, int d, int hh, int mm,
                               String kind, String supplier, String part, int seq,
                               String direction, String board, String outbound) throws Exception {
        File file = dir.resolve(name).toFile();
        Files.writeString(file.toPath(), "pdf");
        JSONObject meta = new JSONObject()
                .put("kind", kind).put("supplier", supplier).put("part", part)
                .put("seq", seq).put("direction", direction)
                .put("board", board).put("outbound", outbound)
                .put("created", millis(y, m, d, hh, mm) / 1000L);
        if ("delivery".equals(kind)) {
            meta.put("delivery_no", "RLN261218856022-001");
        }
        Paper paper = Paper.from(file, "2026-12", meta);
        if (paper == null) throw new AssertionError("paper parse failed " + name);
        return paper;
    }

    private static int countType(List<PrintedFeed.Entry> feed, int type, boolean nested) {
        int count = 0;
        for (PrintedFeed.Entry entry : feed) {
            if (entry.type == type && entry.nested == nested) count++;
        }
        return count;
    }

    private static long millis(int y, int m, int d, int hh, int mm) {
        return LocalDateTime.of(y, m, d, hh, mm).atZone(ZONE).toInstant().toEpochMilli();
    }

    private static void eq(String label, Object expected, Object actual) {
        checks++;
        if (!java.util.Objects.equals(expected, actual)) {
            throw new AssertionError(label + ": expected " + expected + " but was " + actual);
        }
    }

    private static void assertTrue(String label, boolean value) {
        checks++;
        if (!value) throw new AssertionError(label);
    }
}
