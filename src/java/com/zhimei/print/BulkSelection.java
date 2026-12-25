package com.zhimei.print;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 已打印多选的纯模型：哪些纸单可操作、整文件夹勾选/取消、半选状态与涉及文件夹数。
 *
 * <p>与清理共用同一套占用保护：正在打印或待核对任务占用的纸单不进入批量操作，
 * 避免状态写入和任务确认互相覆盖。</p>
 */
final class BulkSelection {
    private BulkSelection() {}

    static boolean eligible(Paper paper, long now, Set<String> protectedPapers) {
        return paper != null && paper.printed && !paper.manualUnprinted && paper.printedAt > 0
                && paper.pinnedUntil <= now && !protectedPapers.contains(paper.name);
    }

    static List<Paper> eligiblePapers(List<Paper> papers, long now,
                                      Set<String> protectedPapers) {
        List<Paper> out = new ArrayList<>();
        if (papers == null) return out;
        for (Paper paper : papers) {
            if (eligible(paper, now, protectedPapers)) out.add(paper);
        }
        return out;
    }

    /** 0 未选，1 部分选中，2 全部可操作成员都已选，-1 没有可操作成员。 */
    static int folderState(List<Paper> members, Set<String> selected, long now,
                           Set<String> protectedPapers) {
        int eligible = 0;
        int picked = 0;
        for (Paper paper : members) {
            if (!eligible(paper, now, protectedPapers)) continue;
            eligible++;
            if (selected.contains(paper.name)) picked++;
        }
        if (eligible == 0) return -1;
        if (picked == 0) return 0;
        return picked >= eligible ? 2 : 1;
    }

    /** 全选本类或取消本类；不可操作的成员保持原样。 */
    static void toggleFolder(List<Paper> members, Set<String> selected, long now,
                             Set<String> protectedPapers) {
        List<Paper> eligible = eligiblePapers(members, now, protectedPapers);
        if (eligible.isEmpty()) return;
        boolean all = true;
        for (Paper paper : eligible) {
            if (!selected.contains(paper.name)) {
                all = false;
                break;
            }
        }
        for (Paper paper : eligible) {
            if (all) selected.remove(paper.name);
            else selected.add(paper.name);
        }
    }

    /** 已选纸单分布在多少个折叠文件夹里；独立纸单不计。 */
    static int folderCount(Set<String> selected, Map<String, String> folderOfPaper) {
        if (selected.isEmpty() || folderOfPaper == null || folderOfPaper.isEmpty()) return 0;
        Set<String> folders = new java.util.HashSet<>();
        for (String name : selected) {
            String folder = folderOfPaper.get(name);
            if (folder != null) folders.add(folder);
        }
        return folders.size();
    }
}
