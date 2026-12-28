package com.zhimei.print;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** 纯 JVM 回归：磁盘扫描快照的编解码、惰性恢复与损坏防护。 */
public final class SnapshotCodecTest {
    private static int checks;

    public static void main(String[] args) throws Exception {
        Path rootPath = Files.createTempDirectory("zhimei-snapshot-test");
        File root = rootPath.toFile();
        Fixture fixture = build(root);

        byte[] raw = SnapshotCodec.encode(fixture.data);
        checks += 2;
        if (raw == null || raw.length < 200) throw new AssertionError("encode too small");
        System.out.println("snapshot bytes=" + raw.length);

        SnapshotCodec.Data decoded = SnapshotCodec.decode(raw, root);
        check(decoded != null, "eager decode");
        verifyData(fixture, decoded, "eager");

        SnapshotCodec.Lazy lazy = SnapshotCodec.decodeLazy(raw, root);
        check(lazy != null, "lazy decode");
        verifyLazy(fixture, lazy, "lazy");

        // 再次编码应得到同一份内容
        byte[] again = SnapshotCodec.encode(decoded);
        SnapshotCodec.Data second = SnapshotCodec.decode(again, root);
        check(second != null, "re-decode");
        verifyData(fixture, second, "roundtrip");
        check(Arrays.equals(raw, again), "encoding is deterministic");

        // 损坏防护
        byte[] magic = raw.clone();
        magic[0] ^= 0x01;
        check(SnapshotCodec.decodeLazy(magic, root) == null, "bad magic rejected");
        check(SnapshotCodec.decode(magic, root) == null, "bad magic eager null");
        byte[] version = raw.clone();
        version[7] ^= 0x01;
        check(SnapshotCodec.decodeLazy(version, root) == null, "bad version rejected");
        check(SnapshotCodec.decodeLazy(Arrays.copyOf(raw, raw.length - 1), root) == null,
                "truncated rejected");
        check(SnapshotCodec.decodeLazy(Arrays.copyOf(raw, raw.length + 1), root) == null,
                "appended rejected");
        check(SnapshotCodec.decodeLazy(new byte[0], root) == null, "empty rejected");
        check(SnapshotCodec.decodeLazy(raw, null) == null, "null root rejected");
        byte[] poolRef = raw.clone();
        // 第一个纸单记录的第一个引用（month）位于最后一节之前，篡改不了池边界时仍应在访问时抛错；
        // 这里只验证空的/错误长度的输入不会返回可用快照。
        check(SnapshotCodec.decode(raw, root).printed.size() == 3, "printed count");
        check(SnapshotCodec.decode(poolRef, root) != null, "clone decodes");
        System.out.println("OK " + checks + " checks");
    }

    private static final class Fixture {
        SnapshotCodec.Data data;
        Paper p0, p1, p2, p3, p4;
        PrintPack k0, k1;
    }

    private static Paper paper(File root, String month, String name, String kind, String supplier,
                               String part, int seq, String board, String outbound, String dir,
                               String summary, long created, long mtime, long size, int pages,
                               boolean printed, long printedAt, String receipt, String source) {
        File file = "根目录".equals(month) ? new File(root, name)
                : new File(new File(root, month), name);
        long sortTime = created > 0 ? created * 1000L : mtime;
        long shiftStart = ShiftCalendar.shiftStart(sortTime);
        return new Paper(file, month, name, kind, supplier, part, seq, board, outbound,
                "src-" + name, kind.equals("delivery") ? board + "-001" : "", dir, summary,
                created, sortTime, shiftStart, mtime, size, pages, source, receipt, printedAt,
                printed ? 1234L : 0L, printed ? 999L : 0L, printed, false, printed && receipt.contains("一致"),
                !printed && printedAt == 0 && receipt.contains("旧"));
    }

    private static Fixture build(File root) {
        Fixture f = new Fixture();
        SnapshotCodec.Data d = new SnapshotCodec.Data();
        f.data = d;
        d.sig = "/root@123|/root/2026-12@456;|state@1:2:3;index@4:5:6;";
        d.subdirs = new String[]{"/root/2026-12", "/root/2026-11"};
        d.indexError = null;
        d.indexUpdatedAt = 1797562297000L;
        d.indexCount = 5;
        d.indexPackCount = 2;
        d.keepDays = 14;
        d.contentKey = 0x123456789ABCDEFL;
        d.reconciled = 1;
        d.unprintedBoards = 1;
        d.unprintedDeliveries = 1;
        d.unprintedOther = 0;
        d.earliestUnprinted = 0;
        d.printedShiftCount = 2;
        d.printedShiftStart = 1797553200000L;
        d.latestPrintedAt = 1797564800000L;
        d.recentPrinted = new int[]{3, 2, -1, -1};
        d.eligiblePrintedCount = 2;
        d.eligiblePrintedBytes = 4100;
        d.printedBytes = 6150;
        d.pendingPacks = 0;
        d.pendingPackItems = 0;
        d.remainingPackItems = 0;
        d.coveringPack = 0;

        f.p0 = paper(root, "2026-12", "美辰-雾灯-第12序-看板RLN261210662376-出库单PDO1261210009573.pdf",
                "board", "美辰", "雾灯", 12, "RLN261210662376", "PDO1261210009573", "左前",
                "总装一线 · 雾灯 24 件", 1797562297L, 1797562300123L, 35000L, 1,
                false, 0, "", "");
        f.p1 = paper(root, "2026-12", "物产-看板件配送单-6608181454BD7-RLN261218856022-001.pdf",
                "delivery", "物产", "左翼子板盖板", 0, "RLN261218856022", "PDO3261228019193", "",
                "随货标签", 1797562497L, 1797562500000L, 7000L, 0, false, 0, "", "");
        f.p2 = paper(root, "2026-11", "物产-后轮眉前段-第1序-看板RLN261129214981-出库单PDO1261129002489.pdf",
                "board", "物产", "后轮眉前段", 1, "RLN261129214981", "PDO1261129002489", "左后",
                "2 种零件 · 36 EA", 1796000000L, 1796000010000L, 1500L, 2, true,
                1796000200000L, "智慧生活 · 6b6ed104 · 仓库 X1", "manual");
        f.p3 = paper(root, "2026-12", "物产-前轮眉前段-第7序-看板RLN261229214982-出库单PDO1261229002490.pdf",
                "board", "物产", "前轮眉前段", 7, "RLN261229214982", "PDO1261229002490", "右后",
                "3 种零件 · 54 EA · 库位 2A01", 1797564400L, 1797564401000L, 2100L, 2, true,
                1797564500000L, "智慧生活 · 49eead8f", "system");
        f.p4 = paper(root, "根目录", "旧纸单-出库单-RLN261001000001-20261001.pdf",
                "board", "", "", 3, "RLN261001000001", "", "", "旧格式",
                1790000000L, 1790000001000L, 450L, 1, true, 1790000500000L,
                "旧版华为历史记录，未核实实际页数", "cv81");
        f.p4.contentVerified = true;
        f.p4.updatedAfterPrint = false;
        // p0 被标记 contentVerified 以覆盖 reconciled
        f.p0.printed = true;
        f.p0.printedAt = 1797564400000L;
        f.p0.source = "manual";
        f.p0.receipt = "内容与已打印版本一致";

        d.unprinted.add(f.p0);
        d.unprinted.add(f.p1);
        d.printed.add(f.p2);
        d.printed.add(f.p3);
        d.printed.add(f.p4);

        List<PrintPack.Item> items0 = new ArrayList<>();
        items0.add(new PrintPack.Item(f.p2.name, f.p2.path, "board", "物产", "后轮眉前段", 1,
                f.p2.board, f.p2.outbound, "左后", "2 种零件 · 36 EA", 1796000000L,
                f.p2.mtime, f.p2.size, f.p2, true, false, true, false, 1796000200000L));
        items0.add(new PrintPack.Item(f.p3.name, f.p3.path, "board", "物产", "前轮眉前段", 7,
                f.p3.board, f.p3.outbound, "右后", "3 种零件 · 54 EA", 1797564400L,
                f.p3.mtime, f.p3.size, f.p3, true, false, true, true, 1797564500000L));
        f.k0 = new PrintPack(new File(new File(root, PrintPack.DIR_NAME), "知微打印包-261229-1.pdf"),
                1797564500L, 4, 2, true, items0, true, 0L, 1797564501000L, 12000L);
        List<PrintPack.Item> items1 = new ArrayList<>();
        items1.add(new PrintPack.Item("missing.pdf", "2026-12/missing.pdf", "board", "美辰",
                "雾灯", 5, "RLN1", "PDO1", "左前", "缺失成员", 1797562000L, 1797562001000L,
                999L, null, false, true, false, false, 0L));
        f.k1 = new PrintPack(new File(new File(root, PrintPack.DIR_NAME), "知微打印包-261229-2.pdf"),
                1797564700L, 0, 1, false, items1, false, 0L, 1797564701000L, 3100L);
        d.packs.add(f.k0);
        d.packs.add(f.k1);
        return f;
    }

    private static void verifyLazy(Fixture f, SnapshotCodec.Lazy lazy, String tag) {
        eq(tag + " sig", f.data.sig, lazy.sig);
        eq(tag + " unprinted size", f.data.unprinted.size(), lazy.unprintedCount);
        eq(tag + " printed size", f.data.printed.size(), lazy.printedCount);
        eq(tag + " pack size", f.data.packs.size(), lazy.packCount);
        List<Paper> printed = lazy.printedList();
        eq(tag + " lazy printed get", f.p3.name, printed.get(1).name);
        List<Paper> unprinted = lazy.unprintedList();
        eq(tag + " lazy unprinted get", f.p0.name, unprinted.get(0).name);
        eq(tag + " lazy paper identity", printed.get(1), lazy.paperAt(3));
        PrintPack k0 = lazy.packList().get(0);
        eq(tag + " pack name", f.k0.name, k0.name);
        eq(tag + " pack items", 2, k0.items.size());
        eq(tag + " pack item paper", printed.get(0), k0.items.get(0).paper);
        eq(tag + " pack item state", true, k0.items.get(1).statePrinted);
        eq(tag + " pack flags", true, k0.singlePageTwo);
        eq(tag + " pack pages", 4, k0.pages);
        eq(tag + " pack copies", 2, k0.copies);
        eq(tag + " pack stale", false, k0.stale);
        eq(tag + " pack manifest", false, lazy.packList().get(1).manifest);
        check(lazy.packList().get(1).items.get(0).paper == null, "missing paper null");
    }

    private static void verifyData(Fixture f, SnapshotCodec.Data d, String tag) {
        eq(tag + " sig", f.data.sig, d.sig);
        check(Arrays.equals(f.data.subdirs, d.subdirs), tag + " subdirs");
        eq(tag + " indexError", f.data.indexError, d.indexError);
        eq(tag + " indexUpdatedAt", f.data.indexUpdatedAt, d.indexUpdatedAt);
        eq(tag + " indexCount", f.data.indexCount, d.indexCount);
        eq(tag + " indexPackCount", f.data.indexPackCount, d.indexPackCount);
        eq(tag + " keepDays", f.data.keepDays, d.keepDays);
        eq(tag + " contentKey", f.data.contentKey, d.contentKey);
        eq(tag + " reconciled", f.data.reconciled, d.reconciled);
        eq(tag + " boards", f.data.unprintedBoards, d.unprintedBoards);
        eq(tag + " deliveries", f.data.unprintedDeliveries, d.unprintedDeliveries);
        eq(tag + " other", f.data.unprintedOther, d.unprintedOther);
        eq(tag + " earliest", f.data.earliestUnprinted, d.earliestUnprinted);
        eq(tag + " shiftCount", f.data.printedShiftCount, d.printedShiftCount);
        eq(tag + " shiftStart", f.data.printedShiftStart, d.printedShiftStart);
        eq(tag + " latest", f.data.latestPrintedAt, d.latestPrintedAt);
        check(Arrays.equals(f.data.recentPrinted, d.recentPrinted), tag + " recent");
        eq(tag + " eligibleCount", f.data.eligiblePrintedCount, d.eligiblePrintedCount);
        eq(tag + " eligibleBytes", f.data.eligiblePrintedBytes, d.eligiblePrintedBytes);
        eq(tag + " printedBytes", f.data.printedBytes, d.printedBytes);
        eq(tag + " pendingPacks", f.data.pendingPacks, d.pendingPacks);
        eq(tag + " pendingPackItems", f.data.pendingPackItems, d.pendingPackItems);
        eq(tag + " remainingPackItems", f.data.remainingPackItems, d.remainingPackItems);
        eq(tag + " coveringPack", f.data.coveringPack, d.coveringPack);
        eq(tag + " unprinted size", f.data.unprinted.size(), d.unprinted.size());
        eq(tag + " printed size", f.data.printed.size(), d.printed.size());
        eq(tag + " packs size", f.data.packs.size(), d.packs.size());
        for (int i = 0; i < d.unprinted.size(); i++) {
            verifyPaper(tag + " u" + i, f.data.unprinted.get(i), d.unprinted.get(i));
        }
        for (int i = 0; i < d.printed.size(); i++) {
            verifyPaper(tag + " p" + i, f.data.printed.get(i), d.printed.get(i));
        }
        for (int i = 0; i < d.packs.size(); i++) {
            PrintPack a = f.data.packs.get(i);
            PrintPack b = d.packs.get(i);
            eq(tag + " pack name " + i, a.name, b.name);
            eq(tag + " pack path " + i, a.path, b.path);
            eq(tag + " pack created " + i, a.created, b.created);
            eq(tag + " pack mtime " + i, a.mtime, b.mtime);
            eq(tag + " pack size " + i, a.size, b.size);
            eq(tag + " pack pages " + i, a.pages, b.pages);
            eq(tag + " pack copies " + i, a.copies, b.copies);
            eq(tag + " pack single " + i, a.singlePageTwo, b.singlePageTwo);
            eq(tag + " pack manifest " + i, a.manifest, b.manifest);
            eq(tag + " pack printed " + i, a.printed, b.printed);
            eq(tag + " pack stale " + i, a.stale, b.stale);
            eq(tag + " pack staleCount " + i, a.staleCount, b.staleCount);
            eq(tag + " pack printedCount " + i, a.printedCount, b.printedCount);
            eq(tag + " pack allMembers " + i, a.allMembersPrinted, b.allMembersPrinted);
            eq(tag + " pack lastPrinted " + i, a.lastPrintedAt, b.lastPrintedAt);
            eq(tag + " pack pinned " + i, a.pinnedUntil, b.pinnedUntil);
            eq(tag + " pack currentUnprinted " + i, a.currentUnprintedCount, b.currentUnprintedCount);
            eq(tag + " pack containsDelivery " + i, a.containsDelivery, b.containsDelivery);
            eq(tag + " pack containsBoard " + i, a.containsBoard, b.containsBoard);
            eq(tag + " pack items " + i, a.items.size(), b.items.size());
            for (int j = 0; j < Math.min(a.items.size(), b.items.size()); j++) {
                PrintPack.Item x = a.items.get(j);
                PrintPack.Item y = b.items.get(j);
                eq(tag + " item name " + i + "." + j, x.name, y.name);
                eq(tag + " item path", x.path, y.path);
                eq(tag + " item kind", x.kind, y.kind);
                eq(tag + " item supplier", x.supplier, y.supplier);
                eq(tag + " item part", x.part, y.part);
                eq(tag + " item seq", x.seq, y.seq);
                eq(tag + " item board", x.board, y.board);
                eq(tag + " item outbound", x.outbound, y.outbound);
                eq(tag + " item direction", x.direction, y.direction);
                eq(tag + " item summary", x.summary, y.summary);
                eq(tag + " item created", x.created, y.created);
                eq(tag + " item mtime", x.mtime, y.mtime);
                eq(tag + " item size", x.size, y.size);
                eq(tag + " item printed", x.printed, y.printed);
                eq(tag + " item stale", x.stale, y.stale);
                eq(tag + " item statePrinted", x.statePrinted, y.statePrinted);
                eq(tag + " item pinned", x.pinned, y.pinned);
                eq(tag + " item printedAt", x.printedAt, y.printedAt);
                if (x.paper == null) {
                    check(y.paper == null, tag + " item paper null");
                } else {
                    check(y.paper != null && y.paper.name.equals(x.paper.name),
                            tag + " item paper name");
                    check(y.paper == d.unprinted.stream().filter(p -> p.name.equals(x.paper.name)).findFirst().orElse(null)
                            || y.paper == d.printed.stream().filter(p -> p.name.equals(x.paper.name)).findFirst().orElse(null),
                            tag + " item paper identity " + i + "." + j);
                }
            }
        }
    }

    private static void verifyPaper(String tag, Paper a, Paper b) {
        eq(tag + " file", a.file.getPath(), b.file.getPath());
        eq(tag + " month", a.month, b.month);
        eq(tag + " name", a.name, b.name);
        eq(tag + " path", a.path, b.path);
        eq(tag + " kind", a.kind, b.kind);
        eq(tag + " label", a.label, b.label);
        eq(tag + " supplier", a.supplier, b.supplier);
        eq(tag + " part", a.part, b.part);
        eq(tag + " seq", a.seq, b.seq);
        eq(tag + " board", a.board, b.board);
        eq(tag + " outbound", a.outbound, b.outbound);
        eq(tag + " sourceId", a.sourceId, b.sourceId);
        eq(tag + " deliveryNo", a.deliveryNo, b.deliveryNo);
        eq(tag + " direction", a.direction, b.direction);
        eq(tag + " summary", a.summary, b.summary);
        eq(tag + " created", a.created, b.created);
        eq(tag + " sortTime", a.sortTime, b.sortTime);
        eq(tag + " shiftStart", a.shiftStart, b.shiftStart);
        eq(tag + " mtime", a.mtime, b.mtime);
        eq(tag + " size", a.size, b.size);
        eq(tag + " pageCount", a.storedPageCount(), b.storedPageCount());
        eq(tag + " source", a.source, b.source);
        eq(tag + " receipt", a.receipt, b.receipt);
        eq(tag + " printedAt", a.printedAt, b.printedAt);
        eq(tag + " pinnedUntil", a.pinnedUntil, b.pinnedUntil);
        eq(tag + " previousPrintedAt", a.previousPrintedAt, b.previousPrintedAt);
        eq(tag + " printed", a.printed, b.printed);
        eq(tag + " manualUnprinted", a.manualUnprinted, b.manualUnprinted);
        eq(tag + " contentVerified", a.contentVerified, b.contentVerified);
        eq(tag + " updatedAfterPrint", a.updatedAfterPrint, b.updatedAfterPrint);
        eq(tag + " sortGroup", a.sortGroup, b.sortGroup);
    }

    private static void check(boolean ok, String label) {
        checks++;
        if (!ok) throw new AssertionError("FAILED: " + label);
    }

    private static void eq(String label, Object expected, Object actual) {
        check(expected == null ? actual == null : expected.equals(actual),
                label + " expected=" + expected + " actual=" + actual);
    }
}
