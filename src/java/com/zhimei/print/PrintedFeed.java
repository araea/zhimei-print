package com.zhimei.print;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 已打印页的扁平展示模型：班次标题 → 同种类文件夹 → 纸单行。
 *
 * <p>每次扫描、搜索或展开状态变化只构建一次；列表滚动时 getView 只读模型，
 * 不在每一行里重新分组、排序或计算班次。</p>
 */
final class PrintedFeed {
    static final int TYPE_SHIFT = 0;
    static final int TYPE_FOLDER = 1;
    static final int TYPE_PAPER = 2;

    private PrintedFeed() {}

    static final class Entry {
        final int type;
        // 班次标题
        final ShiftCalendar.Info shift;
        final int shiftPapers;
        final int shiftGroups;
        // 文件夹
        final String folderKey;
        final String folderTitle;
        final String folderMeta;
        final String folderSpoken;
        final int folderCount;
        final boolean expanded;
        final List<Paper> papers;
        // 纸单行
        final Paper paper;
        final boolean nested;
        final boolean firstInFolder;
        final boolean lastInFolder;

        private Entry(int type, ShiftCalendar.Info shift, int shiftPapers, int shiftGroups,
                      String folderKey, String folderTitle, String folderMeta,
                      String folderSpoken, int folderCount, boolean expanded,
                      List<Paper> papers, Paper paper, boolean nested,
                      boolean firstInFolder, boolean lastInFolder) {
            this.type = type;
            this.shift = shift;
            this.shiftPapers = shiftPapers;
            this.shiftGroups = shiftGroups;
            this.folderKey = folderKey;
            this.folderTitle = folderTitle;
            this.folderMeta = folderMeta;
            this.folderSpoken = folderSpoken;
            this.folderCount = folderCount;
            this.expanded = expanded;
            this.papers = papers;
            this.paper = paper;
            this.nested = nested;
            this.firstInFolder = firstInFolder;
            this.lastInFolder = lastInFolder;
        }

        static Entry shift(ShiftCalendar.Info info, int papers, int groups) {
            return new Entry(TYPE_SHIFT, info, papers, groups, null, null, null, null,
                    0, false, null, null, false, false, false);
        }

        static Entry folder(String key, String title, String meta, String spoken,
                            int count, boolean expanded, List<Paper> papers) {
            return new Entry(TYPE_FOLDER, null, 0, 0, key, title, meta, spoken, count,
                    expanded, papers, null, false, false, false);
        }

        static Entry paper(Paper paper, boolean nested, boolean first, boolean last) {
            return new Entry(TYPE_PAPER, null, 0, 0, null, null, null, null, 0,
                    false, null, paper, nested, first, last);
        }
    }

    private static final Comparator<Paper> CHILD_ORDER = (left, right) -> {
        int order = Long.compare(right.sortTime(), left.sortTime());
        if (order != 0) return order;
        order = Integer.compare(left.seq, right.seq);
        if (order != 0) return order;
        order = Integer.compare(left.directionRank(), right.directionRank());
        if (order != 0) return order;
        return left.name.compareTo(right.name);
    };

    /** 已打印快照的默认顺序：班次新到旧，班次内新单在前。 */
    static void sortForPrinted(List<Paper> papers) {
        if (papers == null) return;
        papers.sort((left, right) -> {
            int order = Long.compare(right.shiftStart, left.shiftStart);
            if (order != 0) return order;
            order = Long.compare(right.sortTime(), left.sortTime());
            if (order != 0) return order;
            order = Integer.compare(left.seq, right.seq);
            if (order != 0) return order;
            order = Integer.compare(left.directionRank(), right.directionRank());
            if (order != 0) return order;
            return left.name.compareTo(right.name);
        });
    }

    static List<Entry> build(List<Paper> source, boolean filtered,
                             Set<String> expandedNormal, Set<String> collapsedInSearch,
                             long now) {
        if (source == null || source.isEmpty()) return Collections.emptyList();
        Map<Long, List<Paper>> byShift = new HashMap<>();
        for (Paper paper : source) {
            long start = paper.shiftStart;
            List<Paper> papers = byShift.get(start);
            if (papers == null) {
                papers = new ArrayList<>();
                byShift.put(start, papers);
            }
            papers.add(paper);
        }
        List<Long> shifts = new ArrayList<>(byShift.keySet());
        shifts.sort(Collections.reverseOrder());
        List<Entry> feed = new ArrayList<>();
        for (long shiftStart : shifts) {
            List<Paper> papers = byShift.get(shiftStart);
            ShiftCalendar.Info info = ShiftCalendar.describe(shiftStart, now);
            List<Unit> units = unitsFor(papers);
            units.sort((left, right) -> {
                int order = Long.compare(right.latest, left.latest);
                if (order != 0) return order;
                order = left.key.compareTo(right.key);
                if (order != 0) return order;
                return left.papers.get(0).name.compareTo(right.papers.get(0).name);
            });
            feed.add(Entry.shift(info, papers.size(), units.size()));
            for (Unit unit : units) {
                if (unit.folder) {
                    List<Paper> members = unit.papers;
                    String key = shiftStart + "|" + unit.key;
                    boolean expanded = filtered
                            ? !collapsedInSearch.contains(key)
                            : expandedNormal.contains(key);
                    String title = folderTitle(members.get(0));
                    String seq = seqSummary(members);
                    String range = rangeLabel(members);
                    String kind = members.get(0).label;
                    StringBuilder meta = new StringBuilder(kind);
                    if (!seq.isEmpty()) meta.append(" · ").append(seq);
                    if (!range.isEmpty()) meta.append(" · ").append(range);
                    String spoken = title + "，" + kind
                            + (seq.isEmpty() ? "" : "，" + seq)
                            + "，共 " + members.size() + " 份"
                            + (range.isEmpty() ? "" : "，" + range);
                    feed.add(Entry.folder(key, title, meta.toString(), spoken,
                            members.size(), expanded, members));
                    if (expanded) {
                        for (int i = 0; i < members.size(); i++) {
                            feed.add(Entry.paper(members.get(i), true,
                                    i == 0, i == members.size() - 1));
                        }
                    }
                } else {
                    feed.add(Entry.paper(unit.papers.get(0), false, true, true));
                }
            }
        }
        return feed;
    }

    private static List<Unit> unitsFor(List<Paper> papers) {
        Map<String, List<Paper>> folders = new LinkedHashMap<>();
        List<Unit> units = new ArrayList<>();
        for (Paper paper : papers) {
            if (folderable(paper)) {
                List<Paper> members = folders.get(paper.sortGroup);
                if (members == null) {
                    members = new ArrayList<>();
                    folders.put(paper.sortGroup, members);
                }
                members.add(paper);
            } else {
                List<Paper> single = new ArrayList<>(1);
                single.add(paper);
                units.add(new Unit("single\n" + paper.name, single, false, paper.sortTime()));
            }
        }
        for (Map.Entry<String, List<Paper>> entry : folders.entrySet()) {
            List<Paper> members = entry.getValue();
            members.sort(CHILD_ORDER);
            long latest = members.get(0).sortTime();
            boolean folder = members.size() >= 2;
            units.add(new Unit(entry.getKey(), members, folder, latest));
        }
        return units;
    }

    private static boolean folderable(Paper paper) {
        return !paper.isDelivery()
                && (!paper.supplier.isEmpty() || !paper.part.isEmpty());
    }

    private static String folderTitle(Paper first) {
        if (!first.supplier.isEmpty() && !first.part.isEmpty()) {
            return first.supplier + " · " + first.part;
        }
        if (!first.supplier.isEmpty()) return first.supplier;
        if (!first.part.isEmpty()) return first.part;
        return first.label;
    }

    private static String seqSummary(List<Paper> papers) {
        java.util.TreeSet<Integer> values = new java.util.TreeSet<>();
        for (Paper paper : papers) {
            if (paper.seq > 0) values.add(paper.seq);
        }
        if (values.isEmpty()) return "";
        if (values.size() == 1) return "第 " + values.first() + " 序";
        if (values.size() <= 3) {
            StringBuilder text = new StringBuilder("第 ");
            boolean first = true;
            for (int value : values) {
                if (!first) text.append("、");
                text.append(value);
                first = false;
            }
            return text.append(" 序").toString();
        }
        return "第 " + values.first() + "–" + values.last() + " 序";
    }

    private static String rangeLabel(List<Paper> papers) {
        long min = Long.MAX_VALUE;
        long max = Long.MIN_VALUE;
        for (Paper paper : papers) {
            long time = paper.sortTime();
            if (time < min) min = time;
            if (time > max) max = time;
        }
        if (min == Long.MAX_VALUE) return "";
        String first = ShiftCalendar.hourMinute(min);
        String last = ShiftCalendar.hourMinute(max);
        return first.equals(last) ? first : first + "–" + last;
    }

    private static final class Unit {
        final String key;
        final List<Paper> papers;
        final boolean folder;
        final long latest;

        Unit(String key, List<Paper> papers, boolean folder, long latest) {
            this.key = key;
            this.papers = papers;
            this.folder = folder;
            this.latest = latest;
        }
    }
}
