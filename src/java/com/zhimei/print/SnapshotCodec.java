package com.zhimei.print;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * 扫描快照的紧凑二进制编解码（纯 Java，可脱离 Android 做回归）。
 *
 * <p>格式：魔数/版本 + 目录签名 + 索引元信息 + 预计算聚合 + 字符串池（去重后一次性 UTF-16 数组）
 * + 定长定步长的纸单 / 打印包成员 / 打印包记录 + CRC32 校验尾。聚合在写盘时算好，冷启动恢复
 * 只需校验头与拷贝字符串数组（不做 JSON、不访问磁盘、不构造 900+ 对象）；列表与字符串都按需
 * 惰性解码——界面首屏只解出可见的几行，其余留给后台完整复核替换。</p>
 */
final class SnapshotCodec {
    private static final int MAGIC = 0x5A4D5353; // "ZMSS"
    private static final int VERSION = 4;
    private static final int MAX_COUNT = 2_000_000;
    private static final int MAX_POOL = 100_000;
    private static final int MAX_CHARS = 32_000_000;

    private static final int PAPER_STRIDE = 100;
    private static final int ITEM_STRIDE = 60;
    private static final int PACK_STRIDE = 52;

    static final class Data {
        String sig;
        String[] subdirs = new String[0];
        String indexError;
        long indexUpdatedAt;
        int indexCount;
        int indexPackCount;
        /** -1 表示索引未提供保留天数。 */
        int keepDays = -1;
        long contentKey;
        int reconciled;
        int unprintedBoards;
        int unprintedDeliveries;
        int unprintedOther;
        /** 最早未打印纸单在「未打印 + 已打印」总表中的下标；-1 表示没有。 */
        int earliestUnprinted = -1;
        int printedShiftCount;
        long printedShiftStart;
        long latestPrintedAt;
        /** 最近 4 份已打印在总表中的下标（按时间从新到旧），空位为 -1。 */
        int[] recentPrinted = {-1, -1, -1, -1};
        int eligiblePrintedCount;
        long eligiblePrintedBytes;
        long printedBytes;
        int pendingPacks;
        int pendingPackItems;
        int remainingPackItems;
        /** 覆盖整批的打印包在 packs 里的下标；-1 表示没有。 */
        int coveringPack = -1;
        final List<Paper> unprinted = new ArrayList<>();
        final List<Paper> printed = new ArrayList<>();
        final List<PrintPack> packs = new ArrayList<>();
    }

    private SnapshotCodec() {}

    // ------------------------------------------------------------------ 编码

    static byte[] encode(Data data) {
        List<Paper> all = new ArrayList<>(data.unprinted.size() + data.printed.size());
        all.addAll(data.unprinted);
        all.addAll(data.printed);
        IdentityHashMap<Paper, Integer> paperIndex = new IdentityHashMap<>();
        for (int i = 0; i < all.size(); i++) paperIndex.put(all.get(i), i);

        HashMap<String, Integer> refs = new HashMap<>(4096);
        ArrayList<String> pool = new ArrayList<>(4096);
        for (Paper p : all) {
            collect(refs, pool, p.month);
            collect(refs, pool, p.name);
            collect(refs, pool, p.kind);
            collect(refs, pool, p.supplier);
            collect(refs, pool, p.part);
            collect(refs, pool, p.board);
            collect(refs, pool, p.outbound);
            collect(refs, pool, p.sourceId);
            collect(refs, pool, p.deliveryNo);
            collect(refs, pool, p.direction);
            collect(refs, pool, p.summary);
            collect(refs, pool, p.source);
            collect(refs, pool, p.receipt);
        }
        int itemTotal = 0;
        for (PrintPack pack : data.packs) {
            collect(refs, pool, pack.name);
            itemTotal += pack.items.size();
            for (PrintPack.Item item : pack.items) {
                collect(refs, pool, item.name);
                collect(refs, pool, item.path);
                collect(refs, pool, item.kind);
                collect(refs, pool, item.supplier);
                collect(refs, pool, item.part);
                collect(refs, pool, item.board);
                collect(refs, pool, item.outbound);
                collect(refs, pool, item.direction);
                collect(refs, pool, item.summary);
            }
        }
        if (pool.size() > 65535) throw new IllegalStateException("字符串池过大");
        int totalChars = 0;
        char[] chars = new char[totalChars = poolChars(pool)];
        int[] offsets = new int[pool.size() + 1];
        int at = 0;
        for (int i = 0; i < pool.size(); i++) {
            String text = pool.get(i);
            offsets[i] = at;
            text.getChars(0, text.length(), chars, at);
            at += text.length();
        }
        offsets[pool.size()] = at;
        Writer w = new Writer(2048 + totalChars * 2 + all.size() * PAPER_STRIDE
                + itemTotal * ITEM_STRIDE + data.packs.size() * PACK_STRIDE);
        w.i32(MAGIC);
        w.i32(VERSION);
        w.str(data.sig);
        w.i32(data.subdirs == null ? 0 : data.subdirs.length);
        if (data.subdirs != null) for (String dir : data.subdirs) w.str(dir);
        w.str(data.indexError);
        w.i64(data.indexUpdatedAt);
        w.i32(data.indexCount);
        w.i32(data.indexPackCount);
        w.i32(data.keepDays);
        w.i64(data.contentKey);
        w.i32(data.reconciled);
        w.i32(data.unprintedBoards);
        w.i32(data.unprintedDeliveries);
        w.i32(data.unprintedOther);
        w.i32(data.earliestUnprinted);
        w.i32(data.printedShiftCount);
        w.i64(data.printedShiftStart);
        w.i64(data.latestPrintedAt);
        int[] recent = data.recentPrinted == null ? new int[4] : data.recentPrinted;
        for (int i = 0; i < 4; i++) w.i32(i < recent.length ? recent[i] : -1);
        w.i32(data.eligiblePrintedCount);
        w.i64(data.eligiblePrintedBytes);
        w.i64(data.printedBytes);
        w.i32(data.pendingPacks);
        w.i32(data.pendingPackItems);
        w.i32(data.remainingPackItems);
        w.i32(data.coveringPack);
        w.i32(data.unprinted.size());
        w.i32(data.printed.size());
        w.i32(itemTotal);
        w.i32(data.packs.size());
        w.i32(pool.size());
        w.i32(totalChars);
        for (int value : offsets) w.i32(value);
        w.chars(chars, totalChars);
        for (Paper p : all) {
            int start = w.pos;
            w.i16(idx(refs, p.month));
            w.i16(idx(refs, p.name));
            w.i16(idx(refs, p.kind));
            w.i16(idx(refs, p.supplier));
            w.i16(idx(refs, p.part));
            w.i32(p.seq);
            w.i16(idx(refs, p.board));
            w.i16(idx(refs, p.outbound));
            w.i16(idx(refs, p.sourceId));
            w.i16(idx(refs, p.deliveryNo));
            w.i16(idx(refs, p.direction));
            w.i16(idx(refs, p.summary));
            w.i64(p.created);
            w.i64(p.sortTime);
            w.i64(p.shiftStart);
            w.i64(p.mtime);
            w.i64(p.size);
            w.i32(p.storedPageCount());
            w.i16(idx(refs, p.source));
            w.i16(idx(refs, p.receipt));
            w.i64(p.printedAt);
            w.i64(p.pinnedUntil);
            w.i64(p.previousPrintedAt);
            w.u8((p.printed ? 1 : 0) | (p.manualUnprinted ? 2 : 0)
                    | (p.contentVerified ? 4 : 0) | (p.updatedAfterPrint ? 8 : 0));
            w.pad(start, PAPER_STRIDE);
        }
        for (PrintPack pack : data.packs) {
            for (PrintPack.Item item : pack.items) {
                int start = w.pos;
                w.i16(idx(refs, item.name));
                w.i16(idx(refs, item.path));
                w.i16(idx(refs, item.kind));
                w.i16(idx(refs, item.supplier));
                w.i16(idx(refs, item.part));
                w.i32(item.seq);
                w.i16(idx(refs, item.board));
                w.i16(idx(refs, item.outbound));
                w.i16(idx(refs, item.direction));
                w.i16(idx(refs, item.summary));
                w.i64(item.created);
                w.i64(item.mtime);
                w.i64(item.size);
                w.i64(item.printedAt);
                w.u8((item.printed ? 1 : 0) | (item.stale ? 2 : 0)
                        | (item.statePrinted ? 4 : 0) | (item.pinned ? 8 : 0));
                Integer ref = item.paper == null ? null : paperIndex.get(item.paper);
                w.i32(ref == null ? -1 : ref);
                w.pad(start, ITEM_STRIDE);
            }
        }
        int itemCursor = 0;
        for (PrintPack pack : data.packs) {
            int start = w.pos;
            w.i16(idx(refs, pack.name));
            w.i64(pack.created);
            w.i64(pack.mtime);
            w.i64(pack.size);
            w.i32(pack.pages);
            w.i32(pack.copies);
            w.u8((pack.singlePageTwo ? 1 : 0) | (pack.manifest ? 2 : 0));
            w.i64(pack.pinnedUntil);
            w.i32(itemCursor);
            w.i32(pack.items.size());
            w.pad(start, PACK_STRIDE);
            itemCursor += pack.items.size();
        }
        return w.finish();
    }

    private static int poolChars(List<String> pool) {
        int total = 0;
        for (String text : pool) total += text.length();
        return total;
    }

    private static void collect(Map<String, Integer> refs, List<String> pool, String value) {
        String text = value == null ? "" : value;
        if (!refs.containsKey(text)) {
            refs.put(text, pool.size());
            pool.add(text);
        }
    }

    private static int idx(Map<String, Integer> refs, String value) {
        Integer index = refs.get(value == null ? "" : value);
        return index == null ? 0 : index;
    }

    // ------------------------------------------------------------------ 解码（惰性）

    /** 惰性快照视图：头部与字符串池立刻就绪，纸单 / 打印包记录按需解码。 */
    static final class Lazy {
        final String sig;
        final String[] subdirs;
        final String indexError;
        final long indexUpdatedAt;
        final int indexCount;
        final int indexPackCount;
        final int keepDays;
        final long contentKey;
        final int reconciled;
        final int unprintedBoards;
        final int unprintedDeliveries;
        final int unprintedOther;
        final int earliestUnprinted;
        final int printedShiftCount;
        final long printedShiftStart;
        final long latestPrintedAt;
        final int[] recentPrinted;
        final int eligiblePrintedCount;
        final long eligiblePrintedBytes;
        final long printedBytes;
        final int pendingPacks;
        final int pendingPackItems;
        final int remainingPackItems;
        final int coveringPack;
        final int unprintedCount;
        final int printedCount;
        final int packCount;

        private final ByteBuffer bb;
        private final File rootDir;
        private final byte[] raw;
        private final int charsOffset;
        private final int totalChars;
        private final int[] offsets;
        private final String[] poolCache;
        private final int papersOffset;
        private final int itemsOffset;
        private final int packsOffset;
        private final Paper[] paperCache;
        private final PrintPack[] packCache;

        private Lazy(ByteBuffer bb, File rootDir, String sig, String[] subdirs, String indexError,
                     long indexUpdatedAt, int indexCount, int indexPackCount, int keepDays,
                     long contentKey, int reconciled, int unprintedBoards, int unprintedDeliveries,
                     int unprintedOther, int earliestUnprinted, int printedShiftCount,
                     long printedShiftStart, long latestPrintedAt, int[] recentPrinted,
                     int eligiblePrintedCount, long eligiblePrintedBytes, long printedBytes,
                     int pendingPacks, int pendingPackItems, int remainingPackItems,
                     int coveringPack, int unprintedCount, int printedCount, int packCount,
                     int itemTotal, byte[] raw, int charsOffset, int totalChars, int[] offsets,
                     int papersOffset, int itemsOffset, int packsOffset) {
            this.bb = bb;
            this.rootDir = rootDir;
            this.raw = raw;
            this.charsOffset = charsOffset;
            this.totalChars = totalChars;
            this.sig = sig;
            this.subdirs = subdirs;
            this.indexError = indexError;
            this.indexUpdatedAt = indexUpdatedAt;
            this.indexCount = indexCount;
            this.indexPackCount = indexPackCount;
            this.keepDays = keepDays;
            this.contentKey = contentKey;
            this.reconciled = reconciled;
            this.unprintedBoards = unprintedBoards;
            this.unprintedDeliveries = unprintedDeliveries;
            this.unprintedOther = unprintedOther;
            this.earliestUnprinted = earliestUnprinted;
            this.printedShiftCount = printedShiftCount;
            this.printedShiftStart = printedShiftStart;
            this.latestPrintedAt = latestPrintedAt;
            this.recentPrinted = recentPrinted;
            this.eligiblePrintedCount = eligiblePrintedCount;
            this.eligiblePrintedBytes = eligiblePrintedBytes;
            this.printedBytes = printedBytes;
            this.pendingPacks = pendingPacks;
            this.pendingPackItems = pendingPackItems;
            this.remainingPackItems = remainingPackItems;
            this.coveringPack = coveringPack;
            this.unprintedCount = unprintedCount;
            this.printedCount = printedCount;
            this.packCount = packCount;
            this.offsets = offsets;
            this.poolCache = new String[offsets.length - 1];
            this.papersOffset = papersOffset;
            this.itemsOffset = itemsOffset;
            this.packsOffset = packsOffset;
            this.paperCache = new Paper[unprintedCount + printedCount];
            this.packCache = new PrintPack[packCount];
        }

        List<Paper> unprintedList() {
            return new AbstractList<>() {
                @Override public Paper get(int index) {
                    if (index < 0 || index >= unprintedCount) throw new IndexOutOfBoundsException();
                    return paperAt(index);
                }

                @Override public int size() {
                    return unprintedCount;
                }
            };
        }

        List<Paper> printedList() {
            return new AbstractList<>() {
                @Override public Paper get(int index) {
                    if (index < 0 || index >= printedCount) throw new IndexOutOfBoundsException();
                    return paperAt(unprintedCount + index);
                }

                @Override public int size() {
                    return printedCount;
                }
            };
        }

        List<PrintPack> packList() {
            return new AbstractList<>() {
                @Override public PrintPack get(int index) {
                    return packAt(index);
                }

                @Override public int size() {
                    return packCount;
                }
            };
        }

        synchronized Paper paperAt(int index) {
            Paper cached = paperCache[index];
            if (cached != null) return cached;
            Paper paper = decodePaper(index);
            paperCache[index] = paper;
            return paper;
        }

        synchronized PrintPack packAt(int index) {
            PrintPack cached = packCache[index];
            if (cached != null) return cached;
            PrintPack pack = decodePack(index);
            packCache[index] = pack;
            return pack;
        }

        private String pool(int ref) {
            String text = poolCache[ref];
            if (text != null) return text;
            int start = offsets[ref];
            int end = offsets[ref + 1];
            int len = end - start;
            if (start < 0 || len < 0 || end > totalChars) {
                throw new IllegalStateException("bad pool span");
            }
            if (len == 0) {
                text = "";
            } else {
                char[] buf = new char[len];
                int p = charsOffset + start * 2;
                for (int i = 0; i < len; i++) {
                    buf[i] = (char) (((raw[p] & 0xFF) << 8) | (raw[p + 1] & 0xFF));
                    p += 2;
                }
                text = new String(buf);
            }
            poolCache[ref] = text;
            return text;
        }

        private Paper decodePaper(int index) {
            int base = papersOffset + index * PAPER_STRIDE;
            int at = base;
            String month = pool(ref(at)); at += 2;
            String name = pool(ref(at)); at += 2;
            String kind = pool(ref(at)); at += 2;
            String supplier = pool(ref(at)); at += 2;
            String part = pool(ref(at)); at += 2;
            int seq = bb.getInt(at); at += 4;
            String board = pool(ref(at)); at += 2;
            String outbound = pool(ref(at)); at += 2;
            String sourceId = pool(ref(at)); at += 2;
            String deliveryNo = pool(ref(at)); at += 2;
            String direction = pool(ref(at)); at += 2;
            String summary = pool(ref(at)); at += 2;
            long created = bb.getLong(at); at += 8;
            long sortTime = bb.getLong(at); at += 8;
            long shiftStart = bb.getLong(at); at += 8;
            long mtime = bb.getLong(at); at += 8;
            long size = bb.getLong(at); at += 8;
            int pageCount = bb.getInt(at); at += 4;
            String source = pool(ref(at)); at += 2;
            String receipt = pool(ref(at)); at += 2;
            long printedAt = bb.getLong(at); at += 8;
            long pinnedUntil = bb.getLong(at); at += 8;
            long previousPrintedAt = bb.getLong(at); at += 8;
            int flags = bb.get(at) & 0xFF;
            File file = "根目录".equals(month) ? new File(rootDir, name)
                    : new File(new File(rootDir, month), name);
            return new Paper(file, month, name, kind, supplier, part, seq, board, outbound,
                    sourceId, deliveryNo, direction, summary, created, sortTime, shiftStart,
                    mtime, size, pageCount, source, receipt, printedAt, pinnedUntil,
                    previousPrintedAt, (flags & 1) != 0, (flags & 2) != 0, (flags & 4) != 0,
                    (flags & 8) != 0);
        }

        private PrintPack decodePack(int index) {
            int base = packsOffset + index * PACK_STRIDE;
            String name = pool(ref(base));
            long created = bb.getLong(base + 2);
            long mtime = bb.getLong(base + 10);
            long size = bb.getLong(base + 18);
            int pages = bb.getInt(base + 26);
            int copies = bb.getInt(base + 30);
            int flags = bb.get(base + 34) & 0xFF;
            long pinnedUntil = bb.getLong(base + 35);
            int itemStart = bb.getInt(base + 43);
            int itemCount = bb.getInt(base + 47);
            List<PrintPack.Item> items = new ArrayList<>(itemCount);
            for (int i = 0; i < itemCount; i++) {
                int at = itemsOffset + (itemStart + i) * ITEM_STRIDE;
                int p = at;
                String itemName = pool(ref(p)); p += 2;
                String path = pool(ref(p)); p += 2;
                String kind = pool(ref(p)); p += 2;
                String supplier = pool(ref(p)); p += 2;
                String part = pool(ref(p)); p += 2;
                int seq = bb.getInt(p); p += 4;
                String board = pool(ref(p)); p += 2;
                String outbound = pool(ref(p)); p += 2;
                String direction = pool(ref(p)); p += 2;
                String summary = pool(ref(p)); p += 2;
                long itemCreated = bb.getLong(p); p += 8;
                long itemMtime = bb.getLong(p); p += 8;
                long itemSize = bb.getLong(p); p += 8;
                long printedAt = bb.getLong(p); p += 8;
                int itemFlags = bb.get(p) & 0xFF; p += 1;
                int paperRef = bb.getInt(p);
                Paper paper = paperRef >= 0 && paperRef < paperCache.length
                        ? paperAt(paperRef) : null;
                items.add(new PrintPack.Item(itemName, path, kind, supplier, part, seq, board,
                        outbound, direction, summary, itemCreated, itemMtime, itemSize, paper,
                        (itemFlags & 1) != 0, (itemFlags & 2) != 0, (itemFlags & 4) != 0,
                        (itemFlags & 8) != 0, printedAt));
            }
            File file = new File(new File(rootDir, PrintPack.DIR_NAME), name);
            return new PrintPack(file, created, pages, copies, (flags & 1) != 0, items,
                    (flags & 2) != 0, pinnedUntil, mtime, size);
        }

        private int ref(int at) {
            int value = bb.getShort(at) & 0xFFFF;
            if (value >= poolCache.length) throw new IllegalStateException("bad pool ref");
            return value;
        }
    }

    /** 解析并校验快照头与字符串池，不构造任何纸单或打印包对象。 */
    static Lazy decodeLazy(byte[] raw, File rootDir) {
        if (raw == null || raw.length < 96 || rootDir == null) return null;
        try {
            ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.BIG_ENDIAN);
            if (bb.getInt(0) != MAGIC || bb.getInt(4) != VERSION) return null;
            Cursor cursor = new Cursor(bb, raw.length, 8);
            String sig = cursor.str();
            int subCount = cursor.count(4096);
            String[] subdirs = new String[subCount];
            for (int i = 0; i < subCount; i++) subdirs[i] = cursor.str();
            String indexError = cursor.str();
            long indexUpdatedAt = cursor.i64();
            int indexCount = cursor.i32();
            int indexPackCount = cursor.i32();
            int keepDays = cursor.i32();
            long contentKey = cursor.i64();
            int reconciled = cursor.i32();
            int unprintedBoards = cursor.i32();
            int unprintedDeliveries = cursor.i32();
            int unprintedOther = cursor.i32();
            int earliestUnprinted = cursor.i32();
            int printedShiftCount = cursor.i32();
            long printedShiftStart = cursor.i64();
            long latestPrintedAt = cursor.i64();
            int[] recentPrinted = new int[4];
            for (int i = 0; i < 4; i++) recentPrinted[i] = cursor.i32();
            int eligiblePrintedCount = cursor.i32();
            long eligiblePrintedBytes = cursor.i64();
            long printedBytes = cursor.i64();
            int pendingPacks = cursor.i32();
            int pendingPackItems = cursor.i32();
            int remainingPackItems = cursor.i32();
            int coveringPack = cursor.i32();
            int unprintedCount = cursor.count(MAX_COUNT);
            int printedCount = cursor.count(MAX_COUNT);
            int itemTotal = cursor.count(MAX_COUNT);
            int packCount = cursor.count(MAX_COUNT);
            int poolCount = cursor.count(MAX_POOL);
            int totalChars = cursor.i32();
            if (totalChars < 0 || totalChars > MAX_CHARS) return null;
            int paperCount = unprintedCount + printedCount;
            if (paperCount < 0 || paperCount > MAX_COUNT) return null;
            if (earliestUnprinted < -1 || earliestUnprinted >= paperCount) return null;
            if (coveringPack < -1 || coveringPack >= packCount) return null;
            for (int ref : recentPrinted) {
                if (ref < -1 || ref >= paperCount) return null;
            }
            int offsetsByte = cursor.pos;
            long offsetsEnd = (long) offsetsByte + (long) (poolCount + 1) * 4L;
            if (offsetsEnd > raw.length) return null;
            int[] offsets = new int[poolCount + 1];
            bb.position(offsetsByte);
            IntBuffer ints = bb.slice().order(ByteOrder.BIG_ENDIAN).asIntBuffer();
            ints.get(offsets);
            cursor.pos = (int) offsetsEnd;
            if (offsets[0] != 0 || offsets[poolCount] != totalChars) return null;
            int charsOffset = cursor.pos;
            long charsBytes = (long) totalChars * 2L;
            long papersOffsetLong = (long) charsOffset + charsBytes;
            long itemsOffsetLong = papersOffsetLong + (long) paperCount * PAPER_STRIDE;
            long packsOffsetLong = itemsOffsetLong + (long) itemTotal * ITEM_STRIDE;
            long endLong = packsOffsetLong + (long) packCount * PACK_STRIDE;
            if (papersOffsetLong > Integer.MAX_VALUE || endLong != raw.length) return null;
            return new Lazy(bb, rootDir, sig, subdirs, indexError, indexUpdatedAt, indexCount,
                    indexPackCount, keepDays, contentKey, reconciled, unprintedBoards,
                    unprintedDeliveries, unprintedOther, earliestUnprinted, printedShiftCount,
                    printedShiftStart, latestPrintedAt, recentPrinted, eligiblePrintedCount,
                    eligiblePrintedBytes, printedBytes, pendingPacks, pendingPackItems,
                    remainingPackItems, coveringPack, unprintedCount, printedCount, packCount,
                    itemTotal, raw, charsOffset, totalChars, offsets, (int) papersOffsetLong,
                    (int) itemsOffsetLong, (int) packsOffsetLong);
        } catch (Throwable error) {
            return null;
        }
    }

    /** 一次性完整解码（回归测试与诊断用）：所有记录立即解码，便于逐项比对。 */
    static Data decode(byte[] raw, File rootDir) {
        Lazy lazy = decodeLazy(raw, rootDir);
        if (lazy == null) return null;
        try {
            Data data = new Data();
            data.sig = lazy.sig;
            data.subdirs = lazy.subdirs;
            data.indexError = lazy.indexError;
            data.indexUpdatedAt = lazy.indexUpdatedAt;
            data.indexCount = lazy.indexCount;
            data.indexPackCount = lazy.indexPackCount;
            data.keepDays = lazy.keepDays;
            data.contentKey = lazy.contentKey;
            data.reconciled = lazy.reconciled;
            data.unprintedBoards = lazy.unprintedBoards;
            data.unprintedDeliveries = lazy.unprintedDeliveries;
            data.unprintedOther = lazy.unprintedOther;
            data.earliestUnprinted = lazy.earliestUnprinted;
            data.printedShiftCount = lazy.printedShiftCount;
            data.printedShiftStart = lazy.printedShiftStart;
            data.latestPrintedAt = lazy.latestPrintedAt;
            data.recentPrinted = lazy.recentPrinted;
            data.eligiblePrintedCount = lazy.eligiblePrintedCount;
            data.eligiblePrintedBytes = lazy.eligiblePrintedBytes;
            data.printedBytes = lazy.printedBytes;
            data.pendingPacks = lazy.pendingPacks;
            data.pendingPackItems = lazy.pendingPackItems;
            data.remainingPackItems = lazy.remainingPackItems;
            data.coveringPack = lazy.coveringPack;
            for (int i = 0; i < lazy.unprintedCount; i++) data.unprinted.add(lazy.paperAt(i));
            for (int i = 0; i < lazy.printedCount; i++) {
                data.printed.add(lazy.paperAt(lazy.unprintedCount + i));
            }
            for (int i = 0; i < lazy.packCount; i++) data.packs.add(lazy.packAt(i));
            return data;
        } catch (Throwable error) {
            return null;
        }
    }

    // ------------------------------------------------------------------ 辅助

    private static final class Cursor {
        final ByteBuffer bb;
        final int limit;
        int pos;

        Cursor(ByteBuffer bb, int limit, int pos) {
            this.bb = bb;
            this.limit = limit;
            this.pos = pos;
        }

        private void need(int count) {
            if (count < 0 || (long) pos + count > limit) {
                throw new IllegalStateException("truncated");
            }
        }

        int i32() {
            need(4);
            int value = bb.getInt(pos);
            pos += 4;
            return value;
        }

        long i64() {
            need(8);
            long value = bb.getLong(pos);
            pos += 8;
            return value;
        }

        int count(int max) {
            int value = i32();
            if (value < 0 || value > max) throw new IllegalStateException("bad count");
            return value;
        }

        String str() {
            int len = i32();
            if (len == -1) return null;
            if (len < 0 || len > MAX_CHARS) throw new IllegalStateException("bad string");
            need(len * 2);
            char[] out = new char[len];
            for (int i = 0; i < len; i++) {
                out[i] = bb.getChar(pos + i * 2);
            }
            pos += len * 2;
            return new String(out);
        }
    }

    private static final class Writer {
        byte[] buf;
        int pos;

        Writer(int capacity) {
            buf = new byte[Math.max(64, capacity)];
        }

        private void ensure(int more) {
            if (pos + more <= buf.length) return;
            int next = buf.length;
            while (next < pos + more) next <<= 1;
            buf = Arrays.copyOf(buf, next);
        }

        void u8(int value) {
            ensure(1);
            buf[pos++] = (byte) value;
        }

        void i16(int value) {
            ensure(2);
            buf[pos++] = (byte) (value >>> 8);
            buf[pos++] = (byte) value;
        }

        void i32(int value) {
            ensure(4);
            buf[pos++] = (byte) (value >>> 24);
            buf[pos++] = (byte) (value >>> 16);
            buf[pos++] = (byte) (value >>> 8);
            buf[pos++] = (byte) value;
        }

        void i64(long value) {
            i32((int) (value >>> 32));
            i32((int) value);
        }

        void chars(char[] chars, int length) {
            ensure(length * 2);
            for (int i = 0; i < length; i++) {
                char ch = chars[i];
                buf[pos++] = (byte) (ch >>> 8);
                buf[pos++] = (byte) ch;
            }
        }

        void str(String value) {
            if (value == null) {
                i32(-1);
                return;
            }
            int length = value.length();
            i32(length);
            ensure(length * 2);
            for (int i = 0; i < length; i++) {
                char ch = value.charAt(i);
                buf[pos++] = (byte) (ch >>> 8);
                buf[pos++] = (byte) ch;
            }
        }

        /** 把记录补齐到固定步长。 */
        void pad(int start, int stride) {
            int written = pos - start;
            if (written > stride) throw new IllegalStateException("record too large");
            while (pos - start < stride) u8(0);
        }

        byte[] finish() {
            return Arrays.copyOf(buf, pos);
        }
    }
}
