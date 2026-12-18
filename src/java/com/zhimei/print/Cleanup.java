package com.zhimei.print;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** 手动清理与推荐清理的共用判定：只选已打印、版本一致、未被任务占用的文件。 */
final class Cleanup {
    static final int DEFAULT_KEEP_DAYS = 14;
    /** 推荐清理的常用天数；自动清理配置的天数不在这里时仍会单独显示。 */
    static final int[] DAY_OPTIONS = {1, 3, 7, 14, 30};

    private Cleanup() {}

    static int defaultDays(PaperStore.Snapshot snapshot) {
        return snapshot != null && snapshot.keepDaysKnown && snapshot.keepDays > 0
                ? snapshot.keepDays : DEFAULT_KEEP_DAYS;
    }

    static long dayMillis(int days) {
        return days * 86400_000L;
    }

    static boolean olderThan(long time, int days, long now) {
        return time > 0 && days > 0 && time <= now - dayMillis(days);
    }

    static boolean cleanablePaper(Paper paper, long now, Set<String> protectedPapers) {
        return paper != null && paper.printed && !paper.manualUnprinted && paper.printedAt > 0
                && paper.pinnedUntil <= now && !protectedPapers.contains(paper.name);
    }

    static boolean cleanablePack(PrintPack pack, long now, Set<String> protectedPapers,
                                 Set<String> protectedPacks) {
        if (pack == null || !pack.manifest || pack.items.isEmpty() || !pack.allMembersPrinted
                || pack.pinnedUntil > now || protectedPacks.contains(pack.name)) {
            return false;
        }
        for (PrintPack.Item item : pack.items) {
            if (protectedPapers.contains(item.name) || item.pinned) return false;
        }
        return true;
    }

    static List<Paper> papers(PaperStore.Snapshot snapshot, int days, long now,
                              Set<String> protectedPapers) {
        List<Paper> out = new ArrayList<>();
        if (snapshot == null) return out;
        for (Paper paper : snapshot.printed) {
            if (!cleanablePaper(paper, now, protectedPapers)) continue;
            if (days > 0 && !olderThan(paper.cleanupTime(), days, now)) continue;
            out.add(paper);
        }
        return out;
    }

    static List<PrintPack> packs(PaperStore.Snapshot snapshot, int days, long now,
                                 Set<String> protectedPapers, Set<String> protectedPacks) {
        List<PrintPack> out = new ArrayList<>();
        if (snapshot == null) return out;
        for (PrintPack pack : snapshot.packs) {
            if (!cleanablePack(pack, now, protectedPapers, protectedPacks)) continue;
            if (days > 0 && !olderThan(pack.cleanupTime(), days, now)) continue;
            out.add(pack);
        }
        return out;
    }

    static long bytes(List<Paper> papers, List<PrintPack> packs) {
        long total = 0;
        if (papers != null) for (Paper paper : papers) total += paper.size;
        if (packs != null) for (PrintPack pack : packs) total += pack.size;
        return total;
    }

    static long printedBytes(PaperStore.Snapshot snapshot) {
        if (snapshot == null) return 0;
        long total = 0;
        for (Paper paper : snapshot.printed) total += paper.size;
        for (PrintPack pack : snapshot.packs) {
            if (pack.manifest && pack.allMembersPrinted) total += pack.size;
        }
        return total;
    }

    static String bytesLabel(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.CHINA, "%.1f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024) {
            return String.format(Locale.CHINA, "%.1f MB", bytes / (1024.0 * 1024.0));
        }
        return String.format(Locale.CHINA, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0));
    }

    static String countLabel(int papers, int packs) {
        StringBuilder text = new StringBuilder();
        if (papers > 0) text.append(papers).append(" 份纸单");
        if (packs > 0) {
            if (text.length() > 0) text.append("、");
            text.append(packs).append(" 个打印包");
        }
        return text.length() == 0 ? "0 项" : text.toString();
    }

    static int[] dayOptionsFor(int preferred) {
        for (int option : DAY_OPTIONS) {
            if (option == preferred) return DAY_OPTIONS;
        }
        int[] extended = new int[DAY_OPTIONS.length + 1];
        extended[0] = Math.max(1, preferred);
        System.arraycopy(DAY_OPTIONS, 0, extended, 1, DAY_OPTIONS.length);
        java.util.Arrays.sort(extended);
        return distinct(extended);
    }

    private static int[] distinct(int[] sorted) {
        int count = 0;
        int[] temp = new int[sorted.length];
        for (int value : sorted) {
            if (value <= 0) continue;
            if (count == 0 || temp[count - 1] != value) temp[count++] = value;
        }
        int[] out = new int[count];
        System.arraycopy(temp, 0, out, 0, count);
        return out;
    }
}
