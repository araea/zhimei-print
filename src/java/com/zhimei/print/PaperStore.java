package com.zhimei.print;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Environment;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 目录扫描 + 共享打印状态。状态文件是 App 与知微之间唯一的约定：
 * 知微只读它来决定哪些旧纸单可以删；App 负责写，并且只在有变化时写。
 */
final class PaperStore {
    static final String DIR_NAME = "知微纸单";
    static final String STATE_NAME = ".zhimei-print-state.json";
    private static final Object LOCK = new Object();
    private static final Object STATE_CACHE_LOCK = new Object();
    private static final long KEEP_UNKNOWN_MS = 120L * 86400_000L;
    private static final Map<String, CachedPaper> PROTOTYPES = new HashMap<>();
    private static String cachedStatePath;
    private static long cachedStateMtime;
    private static long cachedStateSize;
    private static Object cachedStateKey;
    private static StateView cachedState;
    /** 最近一次完整扫描得到的快照；目录与状态文件签名一致时可直接复用。 */
    private static Snapshot cachedSnapshot;
    /** App 私有目录（由 MainActivity 启动时注入），用来落盘扫描快照与原子替换。 */
    private static File appFilesDir;
    /** 当前磁盘快照对应的签名与内容摘要，签名一致时不重复写盘。 */
    private static String diskWrittenSig;
    private static long diskWrittenKey;
    private static boolean diskProbed;

    /** 共享状态只读视图：未变化时复用解析树，避免每次扫描重新解析上百条 JSON。 */
    private static final class StateView {
        final JSONObject root;
        final JSONObject files;
        final JSONObject packs;
        final Map<String, JSONObject> fileEntries;

        StateView(JSONObject root) {
            this.root = root;
            this.files = root.optJSONObject("files");
            this.packs = root.optJSONObject("packs");
            this.fileEntries = entriesOf(files);
        }
    }

    private static Map<String, JSONObject> entriesOf(JSONObject object) {
        Map<String, JSONObject> out = new HashMap<>();
        if (object == null) return out;
        Iterator<String> keys = object.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            JSONObject entry = object.optJSONObject(key);
            if (entry != null) out.put(key, entry);
        }
        return out;
    }

    /** 扫描期间只记录差异，扫描结束若有变化再载入可写状态一次落盘。 */
    private static final class ScanChanges {
        final Map<String, EntryPatch> patches = new HashMap<>();
        final Set<String> removeFiles = new HashSet<>();
        final Set<String> removePacks = new HashSet<>();

        EntryPatch patch(String name) {
            EntryPatch patch = patches.get(name);
            if (patch == null) {
                patch = new EntryPatch();
                patches.put(name, patch);
            }
            return patch;
        }

        boolean dirty() {
            return !patches.isEmpty() || !removeFiles.isEmpty() || !removePacks.isEmpty();
        }
    }

    private static final class EntryPatch {
        Long mtime;
        Long size;
        String sha256;

        void apply(JSONObject entry, long now) {
            try {
                if (mtime != null) entry.put("mtime", mtime);
                if (size != null) entry.put("size", size);
                if (sha256 != null) entry.put(PrintVersion.SHA256, sha256);
                entry.put("last_seen", now);
            } catch (Exception ignored) {
                // 固定字段，不会失败。
            }
        }
    }

    private static final class CachedPaper {
        final long mtime;
        final long size;
        final long indexStamp;
        final String month;
        final Paper prototype;

        CachedPaper(long mtime, long size, long indexStamp, String month, Paper prototype) {
            this.mtime = mtime;
            this.size = size;
            this.indexStamp = indexStamp;
            this.month = month;
            this.prototype = prototype;
        }
    }

    private PaperStore() {}

    static File root() {
        return new File(Environment.getExternalStorageDirectory(), "Download/" + DIR_NAME);
    }

    static boolean storageAllowed(Context context) {
        if (Build.VERSION.SDK_INT >= 30) {
            return Environment.isExternalStorageManager();
        }
        return context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    static boolean ensureDirectory() {
        File root = root();
        return root.isDirectory() || root.mkdirs();
    }

    /** 注入 App 私有目录；重启进程后 peek() 可先从磁盘快照恢复再后台复核。 */
    static void attach(Context context) {
        if (context != null && context.getApplicationContext() != null) {
            appFilesDir = context.getApplicationContext().getFilesDir();
        }
    }

    static File diskSnapshotFile() {
        return appFilesDir == null ? null : new File(appFilesDir, "scan-snapshot.bin");
    }

    /**
     * 快速通道：目录、月份子目录、打印包目录与状态/索引文件的元数据都没变时，
     * 直接返回上一次完整扫描的快照（不做 900+ 次文件 stat）。
     *
     * <p>6.0：进程刚启动、内存快照为空时，先读取私有目录里的二进制快照并用同一份
     * 轻量签名校验；命中即返回（亚毫秒级），随后后台完整复核仍照常进行。</p>
     *
     * @return 可复用的缓存快照；签名不一致或尚无缓存时返回 null
     */
    static Snapshot peek() {
        synchronized (LOCK) {
            Snapshot cached = cachedSnapshot;
            if (cached == null && appFilesDir != null && !diskProbed) {
                diskProbed = true;
                cached = restoreFromDisk();
                if (cached != null) {
                    cachedSnapshot = cached;
                    diskWrittenSig = cached.sig;
                    diskWrittenKey = cached.contentKey;
                    return cached;
                }
            }
            if (cached == null || cached.sig == null) return null;
            try {
                return cached.sig.equals(quickSig(root(), cached.subdirs)) ? cached : null;
            } catch (Exception ignored) {
                return null;
            }
        }
    }

    /** 从私有目录的二进制快照恢复；签名不符、文件损坏或版本不认识时返回 null 并清理。 */
    private static Snapshot restoreFromDisk() {
        File file = diskSnapshotFile();
        if (file == null || !file.isFile()) return null;
        try {
            long length = file.length();
            if (length <= 24 || length > 64L * 1024 * 1024) return null;
            byte[] raw = new byte[(int) length];
            try (java.io.FileInputStream in = new java.io.FileInputStream(file)) {
                int offset = 0;
                while (offset < raw.length) {
                    int read = in.read(raw, offset, raw.length - offset);
                    if (read < 0) break;
                    offset += read;
                }
                if (offset != raw.length) {
                    //noinspection ResultOfMethodCallIgnored
                    file.delete();
                    return null;
                }
            }
            File root = root();
            SnapshotCodec.Lazy lazy = SnapshotCodec.decodeLazy(raw, root);
            if (lazy == null || lazy.sig == null) {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
                return null;
            }
            String sig = quickSig(root, lazy.subdirs);
            if (!sig.equals(lazy.sig)) {
                // 目录或状态文件已变化：磁盘快照过期，删除并走完整扫描。
                //noinspection ResultOfMethodCallIgnored
                file.delete();
                return null;
            }
            List<Paper> unprinted = lazy.unprintedList();
            List<Paper> printed = lazy.printedList();
            List<PrintPack> packs = lazy.packList();
            Paper earliest = lazy.earliestUnprinted >= 0
                    ? lazy.paperAt(lazy.earliestUnprinted) : null;
            List<Paper> recent = new ArrayList<>(4);
            for (int ref : lazy.recentPrinted) {
                if (ref >= 0) recent.add(lazy.paperAt(ref));
            }
            PrintPack covering = lazy.coveringPack >= 0 ? lazy.packAt(lazy.coveringPack) : null;
            long now = System.currentTimeMillis();
            long currentShift = ShiftCalendar.currentShiftStart(now);
            int shiftCount = lazy.printedShiftCount;
            if (currentShift != lazy.printedShiftStart) {
                // 跨过了 07:00 / 19:00 班次线：按当前班次重算本班已打印数。
                shiftCount = 0;
                long shiftEnd = ShiftCalendar.shiftEnd(currentShift);
                for (Paper paper : printed) {
                    long when = paper.printedAt > 0 ? paper.printedAt : paper.mtime;
                    if (when >= currentShift && when < shiftEnd) shiftCount++;
                }
            }
            return new Snapshot(unprinted, printed, packs, lazy.sig, lazy.subdirs,
                    lazy.reconciled, lazy.indexError, lazy.indexUpdatedAt, lazy.indexCount,
                    lazy.indexPackCount, lazy.keepDays, lazy.unprintedBoards,
                    lazy.unprintedDeliveries, lazy.unprintedOther, earliest, shiftCount,
                    currentShift, lazy.latestPrintedAt, recent, lazy.eligiblePrintedCount,
                    lazy.eligiblePrintedBytes, lazy.printedBytes, lazy.packCount,
                    lazy.pendingPacks, lazy.pendingPackItems, lazy.remainingPackItems,
                    covering, lazy.contentKey);
        } catch (Throwable ignored) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
            return null;
        }
    }

    /** 本次扫描结果落盘，供下次进程冷启动秒开；签名与内容未变时不重复写。 */
    private static void writeDiskSnapshot(Snapshot snapshot) {
        if (appFilesDir == null || snapshot == null || snapshot.sig == null) return;
        if (snapshot.sig.equals(diskWrittenSig) && snapshot.contentKey == diskWrittenKey) return;
        File target = diskSnapshotFile();
        if (target == null) return;
        try {
            SnapshotCodec.Data data = new SnapshotCodec.Data();
            data.sig = snapshot.sig;
            data.subdirs = snapshot.subdirs;
            data.indexError = snapshot.indexError;
            data.indexUpdatedAt = snapshot.indexUpdatedAt;
            data.indexCount = snapshot.indexCount;
            data.indexPackCount = snapshot.indexPackCount;
            data.keepDays = snapshot.keepDaysKnown ? snapshot.keepDays : -1;
            data.contentKey = snapshot.contentKey;
            data.reconciled = snapshot.reconciled;
            data.unprintedBoards = snapshot.unprintedBoards;
            data.unprintedDeliveries = snapshot.unprintedDeliveries;
            data.unprintedOther = snapshot.unprintedOther;
            data.printedShiftCount = snapshot.printedShiftCount;
            data.printedShiftStart = snapshot.shiftStartUsed;
            data.latestPrintedAt = snapshot.latestPrintedAt;
            data.eligiblePrintedCount = snapshot.eligiblePrintedCount;
            data.eligiblePrintedBytes = snapshot.eligiblePrintedBytes;
            data.printedBytes = snapshot.printedBytes;
            data.pendingPacks = snapshot.pendingPacks;
            data.pendingPackItems = snapshot.pendingPackItems;
            data.remainingPackItems = snapshot.remainingPackItems;
            data.unprinted.addAll(snapshot.unprinted);
            data.printed.addAll(snapshot.printed);
            data.packs.addAll(snapshot.packs);
            HashMap<Paper, Integer> paperIndex = new HashMap<>();
            int allIndex = 0;
            for (Paper paper : snapshot.unprinted) paperIndex.put(paper, allIndex++);
            for (Paper paper : snapshot.printed) paperIndex.put(paper, allIndex++);
            Integer earliest = snapshot.earliestUnprinted == null ? null
                    : paperIndex.get(snapshot.earliestUnprinted);
            data.earliestUnprinted = earliest == null ? -1 : earliest;
            int[] recent = {-1, -1, -1, -1};
            for (int i = 0; i < 4 && i < snapshot.recentPrinted.size(); i++) {
                Integer ref = paperIndex.get(snapshot.recentPrinted.get(i));
                if (ref != null) recent[i] = ref;
            }
            data.recentPrinted = recent;
            data.coveringPack = -1;
            if (snapshot.coveringPack != null) {
                for (int i = 0; i < snapshot.packs.size(); i++) {
                    if (snapshot.packs.get(i) == snapshot.coveringPack) {
                        data.coveringPack = i;
                        break;
                    }
                }
            }
            byte[] raw = SnapshotCodec.encode(data);
            File dir = target.getParentFile();
            if (dir != null && !dir.isDirectory() && !dir.mkdirs()) return;
            File tmp = new File(dir, target.getName() + "." + android.os.Process.myPid()
                    + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(raw);
            }
            if (!tmp.renameTo(target)) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                return;
            }
            diskWrittenSig = snapshot.sig;
            diskWrittenKey = snapshot.contentKey;
        } catch (Throwable ignored) {
            // 快照只是加速缓存：写失败时下次照常完整扫描。
        }
    }

    private static String[] subdirsOf(File[] children) {
        if (children == null) return new String[0];
        List<String> dirs = new ArrayList<>();
        for (File child : children) {
            if (child.isHidden()) continue;
            if (child.isDirectory()) dirs.add(child.getAbsolutePath());
        }
        String[] out = dirs.toArray(new String[0]);
        java.util.Arrays.sort(out);
        return out;
    }

    /**
     * 目录与状态文件的轻量签名：只做 1 次根目录 stat、每个子目录 1 次 stat 与状态/索引文件 2 次 stat，
     * 不再 readdir 整个月份目录（900+ 项的 FUSE 列目录比这慢两个数量级）。
     */
    private static String quickSig(File root, String[] subdirs) {
        StringBuilder sb = new StringBuilder(160);
        sb.append(root.getAbsolutePath()).append('|').append(root.lastModified()).append('|');
        for (String dir : subdirs) {
            sb.append(dir).append('@');
            try {
                sb.append(statTimeMs(android.system.Os.stat(dir)));
            } catch (Exception missing) {
                sb.append('-');
            }
            sb.append(';');
        }
        sb.append('|');
        appendStamp(sb, new File(root, STATE_NAME));
        appendStamp(sb, new File(root, PaperIndex.FILE_NAME));
        return sb.toString();
    }

    private static long statTimeMs(android.system.StructStat st) {
        if (android.os.Build.VERSION.SDK_INT >= 27) {
            return st.st_mtim.tv_sec * 1000L + st.st_mtim.tv_nsec / 1_000_000L;
        }
        return st.st_mtime * 1000L;
    }

    private static void appendStamp(StringBuilder sb, File file) {
        String path = file.getAbsolutePath();
        sb.append(path).append('@');
        if (android.os.Build.VERSION.SDK_INT >= 27) {
            try {
                android.system.StructStat st = android.system.Os.stat(path);
                sb.append(statTimeMs(st)).append(':').append(st.st_size).append(':')
                        .append(st.st_ino);
            } catch (Exception missing) {
                sb.append("-");
            }
        } else {
            long modified = file.lastModified();
            sb.append(modified <= 0 ? "-" : modified + ":" + file.length());
        }
        sb.append(';');
    }

    static Snapshot scan() throws Exception {
        synchronized (LOCK) {
            File root = root();
            if (!root.isDirectory() && !root.mkdirs()) {
                throw new IllegalStateException("无法创建 " + root.getAbsolutePath()
                        + "，请授予「所有文件访问」或在文件管理器里先建好目录");
            }
            StateView view = stateForScan(root);
            PaperIndex index = PaperIndex.read(root);
            JSONObject files = view.files;
            long now = System.currentTimeMillis();
            List<Paper> all = new ArrayList<>();
            Map<String, Paper> byName = new HashMap<>();
            Map<String, CachedPaper> nextCache = new HashMap<>();
            ScanChanges changes = new ScanChanges();
            File[] children = root.listFiles();
            if (children == null) throw new IllegalStateException("无法列出纸单目录");
            String[] subdirs = subdirsOf(children);
            String sig = quickSig(root, subdirs);
            for (File child : children) {
                if (child.isHidden()) {
                    continue;
                }
                if (PrintPack.DIR_NAME.equals(child.getName())) {
                    // 打印包单独扫描，不混进纸单列表。
                    continue;
                }
                if (child.isDirectory()) {
                    File[] papers = child.listFiles();
                    if (papers == null) {
                        throw new IllegalStateException("无法列出纸单目录：" + child.getName());
                    }
                    for (File file : papers) {
                        if (!pdfName(file)) {
                            continue;
                        }
                        Paper paper = paperFor(file, child.getName(), index, nextCache);
                        if (paper == null) continue;
                        JSONObject entry = view.fileEntries.get(paper.name);
                        readState(paper, entry, changes);
                        paper.warmSearch();
                        all.add(paper);
                        if (byName.put(paper.name, paper) != null) {
                            throw new IllegalStateException("存在同名纸单，无法区分：" + paper.name);
                        }
                    }
                } else if (pdfName(child)) {
                    Paper paper = paperFor(child, "根目录", index, nextCache);
                    if (paper == null) continue;
                    JSONObject entry = view.fileEntries.get(paper.name);
                    readState(paper, entry, changes);
                    paper.warmSearch();
                    all.add(paper);
                    if (byName.put(paper.name, paper) != null) {
                        throw new IllegalStateException("存在同名纸单，无法区分：" + paper.name);
                    }
                }
            }
            List<PrintPack> packs = scanPacks(root, index, files, byName, view.root);
            List<Paper> unprinted = new ArrayList<>();
            List<Paper> printed = new ArrayList<>();
            for (Paper paper : all) {
                if (paper.printed) {
                    printed.add(paper);
                } else {
                    unprinted.add(paper);
                }
            }
            // 「单页排序单自动两份」在界面线程反复查询份数；页数在这里一次读好并
            // 随原型缓存，既避免选择/核对时卡主线程，也让后续扫描直接命中缓存。
            warmPageCounts(unprinted, nextCache);
            PROTOTYPES.clear();
            if (nextCache.size() <= 4096) PROTOTYPES.putAll(nextCache);
            collectPrune(files, byName.keySet(), now, changes.removeFiles);
            collectPackPrune(view.packs, packs, now, changes.removePacks);
            // 按真实出单时间排；旧文件没有索引时才退回 mtime。打印顺序与现场序号一致。
            // 同一条出单时间里的左右件按品种归拢并固定左前/右前等观察顺序。
            unprinted.sort(Comparator
                    .comparingLong(Paper::sortTime)
                    .thenComparing(paper -> paper.sortGroup)
                    .thenComparingInt(Paper::directionRank)
                    .thenComparing(paper -> paper.name));
            sortPrinted(printed);
            // 待打印的包排前面；同组按出单时间从新到旧，最近一批最先看到。
            packs.sort((left, right) -> {
                if (left.printed != right.printed) {
                    return left.printed ? 1 : -1;
                }
                return Long.compare(right.created, left.created);
            });
            if (changes.dirty()) {
                flushScanChanges(root, view, changes, byName.keySet(), packs, now);
            }
            Snapshot snapshot = new Snapshot(unprinted, printed, packs, index, sig, subdirs, now);
            cachedSnapshot = snapshot;
            writeDiskSnapshot(snapshot);
            return snapshot;
        }
    }


    /**
     * 未打印排序单在扫描线程预读页数，结果写回原型缓存避免重复解析。
     * 新到一大批（例如 900+ 份）时用 4 个线程并行读页数，冷扫描不再被单线程循环拖慢。
     */
    private static void warmPageCounts(List<Paper> unprinted, Map<String, CachedPaper> cache) {
        List<Paper> need = new ArrayList<>();
        for (Paper paper : unprinted) {
            if (paper.isDelivery() || !paper.needsPageCount()) continue;
            need.add(paper);
        }
        if (need.size() > 6) {
            java.util.concurrent.ExecutorService pool =
                    java.util.concurrent.Executors.newFixedThreadPool(
                            Math.min(4, Math.max(2,
                                    Runtime.getRuntime().availableProcessors() >> 1)), r -> {
                                Thread t = new Thread(r, "pdf-pages");
                                t.setDaemon(true);
                                return t;
                            });
            List<java.util.concurrent.Future<?>> futures = new ArrayList<>();
            try {
                for (Paper paper : need) futures.add(pool.submit(paper::pages));
                for (java.util.concurrent.Future<?> future : futures) future.get();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (Exception ignored) {
                // pages() 自带失败兜底；个别任务异常不影响其余页数。
            } finally {
                pool.shutdownNow();
            }
        } else {
            for (Paper paper : need) paper.pages();
        }
        for (Paper paper : unprinted) {
            CachedPaper cached = cache.get(paper.file.getAbsolutePath());
            if (cached != null) cached.prototype.adoptPageCount(paper);
        }
    }

    /** 已打印列表按现场班次归属，班次内新单在前；文件夹分组由 PrintedFeed 一次构建。 */
    private static void sortPrinted(List<Paper> printed) {
        PrintedFeed.sortForPrinted(printed);
    }

    /** 同一文件版本与索引版本下复用上次解析好的身份字段，只重新套用打印状态。 */
    private static Paper paperFor(File file, String month, PaperIndex index,
                                  Map<String, CachedPaper> nextCache) {
        // 直接走一次 stat 系统调用（比 Files.readAttributes 少一层对象与 Path 分配），
        // 修改时间保留毫秒精度，与共享状态文件里的 mtime 精确对应。
        long mtime;
        long size;
        String path = file.getAbsolutePath();
        if (android.os.Build.VERSION.SDK_INT >= 27) {
            try {
                android.system.StructStat st = android.system.Os.stat(path);
                if ((st.st_mode & android.system.OsConstants.S_IFMT)
                        != android.system.OsConstants.S_IFREG) {
                    return null;
                }
                mtime = statTimeMs(st);
                size = st.st_size;
            } catch (Exception ignored) {
                return null;
            }
        } else {
            // Android 8.0 的 StructStat 没有纳秒字段：退回带毫秒精度的 File 属性。
            mtime = file.lastModified();
            size = file.length();
            if (mtime <= 0 || !file.isFile()) return null;
        }
        CachedPaper cached = PROTOTYPES.get(path);
        if (cached != null && cached.mtime == mtime && cached.size == size
                && cached.indexStamp == index.stamp && cached.month.equals(month)) {
            Paper copy = cached.prototype.copyForScan();
            nextCache.put(path, cached);
            return copy;
        }
        Paper prototype = Paper.from(file, month, index.get(file.getName()), mtime, size);
        if (prototype == null) return null;
        prototype.warmSearch();
        nextCache.put(path, new CachedPaper(mtime, size, index.stamp, month, prototype));
        return prototype.copyForScan();
    }

    private static void readState(Paper paper, JSONObject entry, ScanChanges changes) {
        if (entry == null) return;
        boolean sameMetadata = PrintVersion.sameMetadata(
                entry.optLong("mtime", -1), entry.optLong("size", -1),
                paper.mtime, paper.size);
        if (sameMetadata) {
            applyPrintedState(paper, entry);
            // 旧状态没有内容指纹：首次扫描补录一次，以后再遇到时间被重写也能认回。
            if (paper.printed && PrintVersion.savedHash(entry).isEmpty()) {
                String hash = digestIfUnchanged(paper);
                if (hash != null) changes.patch(paper.name).sha256 = hash;
            }
            return;
        }
        if (!PrintVersion.wasPrinted(entry)) return;
        paper.previousPrintedAt = entry.optLong("printed_at", 0);
        paper.updatedAfterPrint = true;
        String saved = PrintVersion.savedHash(entry);
        if (!saved.isEmpty()) {
            String actual = digestIfUnchanged(paper);
            if (PrintVersion.sameContent(saved, actual)) {
                // 文件内容没变，只是时间/大小元数据变了：认回已打印状态并同步状态版本。
                applyPrintedState(paper, entry);
                paper.contentVerified = true;
                paper.updatedAfterPrint = false;
                paper.previousPrintedAt = 0;
                EntryPatch patch = changes.patch(paper.name);
                patch.mtime = paper.mtime;
                patch.size = paper.size;
            }
        }
    }

    private static void applyPrintedState(Paper paper, JSONObject entry) {
        paper.manualUnprinted = entry.optBoolean("manual_unprinted", false);
        paper.printedAt = paper.manualUnprinted ? 0 : entry.optLong("printed_at", 0);
        paper.printed = paper.printedAt > 0;
        paper.source = entry.optString("source", "");
        String attempt = entry.optString("confirmed_attempt");
        if (PrintJobs.validName(attempt)) {
            String device = entry.optString("printer", "");
            paper.receipt = ("system".equals(entry.optString("route")) ? "系统打印" : "智慧生活")
                    + " · " + PrintJobs.code(attempt) + (device.isEmpty() ? "" : " · " + device);
        } else if ("cv81".equals(paper.source)) {
            paper.receipt = "旧版华为历史记录，未核实实际页数";
        }
        paper.pinnedUntil = entry.optLong("pinned_until", 0);
    }

    /** 读取期间文件若被原子替换（时间或大小变化），这次摘要不用于写回。 */
    private static String digestIfUnchanged(Paper paper) {
        String hash = digestQuietly(paper.file);
        if (hash == null) return null;
        try {
            BasicFileAttributes attributes = Files.readAttributes(
                    paper.file.toPath(), BasicFileAttributes.class);
            if (attributes.lastModifiedTime().toMillis() != paper.mtime
                    || attributes.size() != paper.size) return null;
        } catch (Exception ignored) {
            return null;
        }
        return hash;
    }

    private static String digestQuietly(File file) {
        try {
            return PrintDigest.sha256(file);
        } catch (Exception ignored) {
            return null;
        }
    }

    /** 扫描打印包目录。包文件本身与索引清单缺失时仍展示，只是不能自动回写成员。 */
    private static List<PrintPack> scanPacks(File root, PaperIndex index, JSONObject files,
                                             Map<String, Paper> byName, JSONObject state) {
        List<PrintPack> packs = new ArrayList<>();
        File dir = new File(root, PrintPack.DIR_NAME);
        File[] entries = dir.listFiles();
        if (entries == null) {
            return packs;
        }
        for (File file : entries) {
            if (!PrintPack.validName(file.getName()) || !file.isFile()) {
                continue;
            }
            PrintPack pack = PrintPack.from(file, index.pack(file.getName()), files, byName,
                    state);
            packs.add(pack);
        }
        return packs;
    }

    static final class MarkResult {
        int marked;
        int skipped;
        final List<String> skippedNames = new ArrayList<>();
        /** 撤销所需：每个已写入条目的旧值（null 表示原先不存在）与写入后的状态。 */
        final Map<String, JSONObject> previous = new HashMap<>();
        final Map<String, Long> afterPrintedAt = new HashMap<>();
        final Map<String, Boolean> afterManual = new HashMap<>();
    }

    /**
     * 撤销一次人工标记：仅恢复自那次写入后没有被别的操作改过的条目，
     * 原先不存在的条目直接移除，原先存在的恢复为写入前的完整内容。
     */
    static int undoMark(MarkResult result) throws Exception {
        if (result == null || result.previous.isEmpty()) return 0;
        synchronized (LOCK) {
            File root = root();
            JSONObject state = load(root);
            JSONObject files = ensureFiles(state);
            int restored = 0;
            boolean dirty = false;
            for (Map.Entry<String, JSONObject> item : result.previous.entrySet()) {
                String name = item.getKey();
                JSONObject current = files.optJSONObject(name);
                if (current == null) continue;
                Long afterAt = result.afterPrintedAt.get(name);
                Boolean afterManual = result.afterManual.get(name);
                if (afterAt == null || current.optLong("printed_at", 0) != afterAt
                        || current.optBoolean("manual_unprinted", false)
                        != (afterManual != null && afterManual)) {
                    continue;
                }
                JSONObject before = item.getValue();
                if (before == null) files.remove(name);
                else files.put(name, new JSONObject(before.toString()));
                restored++;
                dirty = true;
            }
            if (dirty) save(root, state);
            return restored;
        }
    }

    /**
     * 一次原子写入一批人工状态。逐份核对扫描版本，已变化的跳过而不是拖累整批。
     *
     * <p>改回未打印时优先复用状态里同一版本的 SHA-256：扫描已经保证已打印记录
     * 带指纹，批量撤销无需重新读完所有 PDF，上百份纸单也能瞬时完成。只有缺指纹
     * 或状态版本对不上时才补算一次；改为已打印仍会按当前文件计算指纹。</p>
     */
    static MarkResult setPrinted(List<Paper> papers, boolean printed, String source)
            throws Exception {
        MarkResult result = new MarkResult();
        if (papers == null || papers.isEmpty()) return result;
        synchronized (LOCK) {
            JSONObject state = load(root());
            JSONObject files = ensureFiles(state);
            long now = System.currentTimeMillis();
            boolean dirty = false;
            for (Paper paper : papers) {
                if (paper == null || !PrintJobs.matches(paper.file, paper.mtime, paper.size)) {
                    result.skipped++;
                    if (paper != null) result.skippedNames.add(paper.name);
                    continue;
                }
                String hash = "";
                if (!printed) {
                    JSONObject existing = files.optJSONObject(paper.name);
                    if (current(existing, paper.mtime, paper.size)) {
                        hash = PrintVersion.savedHash(existing);
                    }
                }
                if (hash.isEmpty()) {
                    hash = digestQuietly(paper.file);
                    if (hash == null || !PrintJobs.matches(paper.file, paper.mtime, paper.size)) {
                        result.skipped++;
                        result.skippedNames.add(paper.name);
                        continue;
                    }
                }
                // 记录写入前的旧条目，供「撤销」精确还原。
                JSONObject before = files.optJSONObject(paper.name);
                result.previous.put(paper.name,
                        before == null ? null : new JSONObject(before.toString()));
                // 人工改动清除旧任务所有权，晚到的旧任务不得撤销这次选择。
                JSONObject entry = entryFor(paper, now);
                entry.put(PrintVersion.SHA256, hash);
                entry.put("printed_at", printed ? now : 0);
                entry.put("manual_unprinted", !printed);
                entry.put("source", source);
                files.put(paper.name, entry);
                result.afterPrintedAt.put(paper.name, entry.optLong("printed_at", 0));
                result.afterManual.put(paper.name, entry.optBoolean("manual_unprinted", false));
                result.marked++;
                dirty = true;
            }
            if (dirty) save(root(), state);
        }
        return result;
    }

    /** 先保存本次任务的所有权。重打保留前一次确定的结果。 */
    static void reserve(PrintJobs.Job job, PrintJobs.Job previous) throws Exception {
        synchronized (LOCK) {
            JSONObject state = load(root());
            JSONObject files = ensureFiles(state);
            long now = System.currentTimeMillis();
            for (PrintJobs.Item item : job.items) {
                item.check();
                JSONObject entry = files.optJSONObject(item.name);
                if (!current(entry, item.mtime, item.size)) entry = entryFor(item, now);
                if (!item.hash.isEmpty()) entry.put(PrintVersion.SHA256, item.hash);
                pin(entry, job, previous, now);
                files.put(item.name, entry);
            }
            if (!job.pack.isEmpty()) {
                JSONObject packs = ensurePacks(state);
                JSONObject entry = packs.optJSONObject(job.pack);
                if (!current(entry, job.packTime, job.packSize)) {
                    entry = entryFor(job.pack, "", "pack", job.packTime, job.packSize, now);
                }
                pin(entry, job, previous, now);
                packs.put(job.pack, entry);
            }
            save(root(), state);
        }
    }

    private static void pin(JSONObject entry, PrintJobs.Job job, PrintJobs.Job previous, long now)
            throws Exception {
        String owner = entry.optString("attempt", "");
        if (previous != null && !previous.name.equals(owner)) {
            throw new IllegalStateException("任务已被替换或手动处理，请重新选择纸单");
        }
        if (previous == null && !owner.isEmpty() && entry.optLong("pinned_until") > now) {
            throw new IllegalStateException("有重叠的待核对任务，请先核对或放弃");
        }
        entry.put("attempt", job.name);
        entry.put("pinned_until", now + 30L * 60_000L);
        entry.put("last_seen", now);
    }

    /** 一次原子替换。只有用户明确确认所有页出纸时才传 confirmed=true。 */
    static int finish(PrintJobs.Job job, boolean confirmed, String printer) throws Exception {
        synchronized (LOCK) {
            JSONObject state = load(root());
            JSONObject files = ensureFiles(state);
            long now = System.currentTimeMillis();
            int marked = 0;
            boolean dirty = false;
            for (PrintJobs.Item item : job.items) {
                JSONObject entry = files.optJSONObject(item.name);
                if (entry == null || !job.name.equals(entry.optString("attempt"))) continue;
                long[] current = confirmed ? item.currentContent() : null;
                boolean valid = current != null;
                if (valid) {
                    // 确认时按内容认版本：扫描后即使文件时间又被重写，内容一致仍算这一版。
                    entry.put("mtime", current[0]);
                    entry.put("size", current[1]);
                    entry.put(PrintVersion.SHA256, item.hash);
                }
                release(entry, job, valid, now, printer);
                dirty = true;
                if (valid) marked++;
            }
            if (!job.pack.isEmpty()) {
                JSONObject entry = ensurePacks(state).optJSONObject(job.pack);
                if (current(entry, job.packTime, job.packSize)
                        && job.name.equals(entry.optString("attempt"))) {
                    boolean valid = confirmed && PrintJobs.matches(job.packFile(), job.packTime,
                            job.packSize) && job.hash.equals(PrintJobs.digest(job.packFile()));
                    release(entry, job, valid, now, printer);
                    dirty = true;
                }
            }
            if (dirty) save(root(), state);
            return marked;
        }
    }

    private static void release(JSONObject entry, PrintJobs.Job job, boolean valid, long now, String printer)
            throws Exception {
        entry.remove("attempt");
        entry.put("pinned_until", 0);
        if (valid) {
            entry.put("printed_at", now);
            entry.put("manual_unprinted", false);
            entry.put("source", "manual");
            entry.put("confirmed_attempt", job.name);
            entry.put("printer", printer);
            entry.put("route", job.system ? "system" : "huawei");
            entry.put("last_seen", now);
            entry.remove("deleted_at");
        }
    }

    static final class CleanupResult {
        int papers;
        int packs;
        int skipped;
        long bytes;
        final List<String> warnings = new ArrayList<>();

        int total() {
            return papers + packs;
        }
    }

    /**
     * 删除用户明确选中的已打印纸单与打印包，并同步清掉共享状态里的对应条目。
     *
     * <p>只处理：版本与扫描时一致、共享状态里仍是已打印、没有被任务占用、也不在
     * 待核对任务保护名单里的文件。任何一项条件不满足就跳过并计数，绝不删未打印
     * 或正在使用的文件。纸单的状态条目保留为带 {@code deleted_at} 的墓碑，供知微
     * 判断这份已打印并别再拉回；索引由知微维护，下一次知微 prune 会清掉不存在
     * 文件的条目。</p>
     */
    static CleanupResult deletePrinted(List<Paper> papers, List<PrintPack> packs,
                                       Set<String> protectedPapers, Set<String> protectedPacks)
            throws Exception {
        CleanupResult result = new CleanupResult();
        synchronized (LOCK) {
            File root = root();
            JSONObject state = load(root);
            JSONObject files = ensureFiles(state);
            JSONObject storedPacks = ensurePacks(state);
            long now = System.currentTimeMillis();
            boolean dirty = false;
            // 先核对并删除打印包：它要读成员在状态文件里的 printed_at；
            // 如果先删纸单条目，同一次“全部清理”里的包会被误判为成员未打印。
            if (packs != null) {
                for (PrintPack pack : packs) {
                    if (protectedPacks.contains(pack.name)) {
                        result.skipped++;
                        continue;
                    }
                    JSONObject mark = storedPacks.optJSONObject(pack.name);
                    if (mark != null && mark.optLong("pinned_until", 0) > now) {
                        result.skipped++;
                        continue;
                    }
                    if (!pack.manifest || pack.items.isEmpty()
                            || !PrintJobs.matches(pack.file, pack.mtime, pack.size)) {
                        result.skipped++;
                        continue;
                    }
                    boolean safe = true;
                    for (PrintPack.Item item : pack.items) {
                        JSONObject entry = files.optJSONObject(item.name);
                        if (protectedPapers.contains(item.name)
                                || !current(entry, item.mtime, item.size)
                                || entry.optBoolean("manual_unprinted", false)
                                || entry.optLong("printed_at", 0) <= 0
                                || entry.optLong("pinned_until", 0) > now) {
                            safe = false;
                            break;
                        }
                    }
                    if (!safe) {
                        result.skipped++;
                        continue;
                    }
                    if (!deleteQuietly(pack.file)) {
                        result.warnings.add("删不掉：" + pack.name);
                        result.skipped++;
                        continue;
                    }
                    result.packs++;
                    result.bytes += pack.size;
                    storedPacks.remove(pack.name);
                    dirty = true;
                }
            }
            if (papers != null) {
                for (Paper paper : papers) {
                    JSONObject entry = files.optJSONObject(paper.name);
                    if (protectedPapers.contains(paper.name)
                            || !current(entry, paper.mtime, paper.size)
                            || entry.optBoolean("manual_unprinted", false)
                            || entry.optLong("printed_at", 0) <= 0
                            || entry.optLong("pinned_until", 0) > now
                            || !PrintJobs.matches(paper.file, paper.mtime, paper.size)) {
                        result.skipped++;
                        continue;
                    }
                    if (!deleteQuietly(paper.file)) {
                        result.warnings.add("删不掉：" + paper.name);
                        result.skipped++;
                        continue;
                    }
                    result.papers++;
                    result.bytes += paper.size;
                    // 保留已清理墓碑：知微按共享状态判断「这份已打印过」，
                    // 删掉条目会让它在下次合并待出库单时把同一份 PDF 重新拉回来。
                    entry.remove("attempt");
                    entry.put("pinned_until", 0);
                    entry.put("last_seen", now);
                    entry.put("deleted_at", now);
                    dirty = true;
                    removeEmptyMonth(root, paper.file.getParentFile());
                }
            }
            if (dirty) save(root, state);
        }
        return result;
    }

    private static boolean deleteQuietly(File file) {
        try {
            return !file.exists() || java.nio.file.Files.deleteIfExists(file.toPath())
                    || !file.exists();
        } catch (Exception ignored) {
            return false;
        }
    }

    private static void removeEmptyMonth(File root, File parent) {
        if (parent == null || parent.equals(root) || !parent.isDirectory()) return;
        if (PrintPack.DIR_NAME.equals(parent.getName())) return;
        String[] children = parent.list();
        if (children != null && children.length == 0) {
            //noinspection ResultOfMethodCallIgnored
            parent.delete();
        }
    }

    private static JSONObject ensureFiles(JSONObject state) throws Exception {
        JSONObject files = state.optJSONObject("files");
        if (files == null) {
            files = new JSONObject();
            state.put("files", files);
        }
        return files;
    }

    private static JSONObject ensurePacks(JSONObject state) throws Exception {
        JSONObject packs = state.optJSONObject("packs");
        if (packs == null) {
            packs = new JSONObject();
            state.put("packs", packs);
        }
        return packs;
    }

    private static boolean current(JSONObject entry, long mtime, long size) {
        return entry != null && PrintVersion.sameMetadata(
                entry.optLong("mtime", -1), entry.optLong("size", -1), mtime, size);
    }

    private static JSONObject entryFor(Paper paper, long now) {
        return entryFor(paper.name, paper.order(), paper.label, paper.mtime, paper.size, now);
    }

    private static JSONObject entryFor(PrintJobs.Item item, long now) {
        return entryFor(item.name, item.order, item.kind, item.mtime, item.size, now);
    }

    private static JSONObject entryFor(String name, String order, String kind,
                                       long mtime, long size, long now) {
        JSONObject entry = new JSONObject();
        try {
            entry.put("order", order == null ? "" : order);
            entry.put("kind", kind == null ? "" : kind);
            entry.put("mtime", mtime);
            entry.put("size", size);
            entry.put("printed_at", 0);
            entry.put("source", "");
            entry.put("manual_unprinted", false);
            entry.put("pinned_until", 0);
            entry.put("last_seen", now);
        } catch (Exception ignored) {
            // 固定键，不会失败。
        }
        return entry;
    }

    /** 扫描只收集缺失且超过保留期的条目，不直接改动缓存里的只读解析树。 */
    private static void collectPrune(JSONObject files, Set<String> seen, long now,
                                     Set<String> remove) {
        Iterator<String> keys = files.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            if (seen.contains(key)) continue;
            JSONObject entry = files.optJSONObject(key);
            long lastSeen = entry == null ? 0 : entry.optLong("last_seen", 0);
            if (lastSeen > 0 && now - lastSeen > KEEP_UNKNOWN_MS) {
                remove.add(key);
            }
        }
    }

    /** 包状态只服务于 pin 与清理核对；包文件不在目录里且很久没见时收回。 */
    private static void collectPackPrune(JSONObject stored, List<PrintPack> packs, long now,
                                         Set<String> remove) {
        if (stored == null) return;
        Set<String> alive = new HashSet<>();
        for (PrintPack pack : packs) alive.add(pack.name);
        Iterator<String> keys = stored.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            if (alive.contains(key)) continue;
            JSONObject entry = stored.optJSONObject(key);
            long lastSeen = entry == null ? 0 : entry.optLong("last_seen", 0);
            if (lastSeen > 0 && now - lastSeen > KEEP_UNKNOWN_MS) {
                remove.add(key);
            }
        }
    }

    /**
     * 只有扫描发现状态需要更新（补录内容指纹、认回同内容版本或回收过期条目）时
     * 才重新载入可写状态并落盘；平时扫描只读缓存，不重写状态文件。
     */
    private static void flushScanChanges(File root, StateView view, ScanChanges changes,
                                         Set<String> seenFiles, List<PrintPack> packs, long now)
            throws Exception {
        // 通常状态文件自读取以来未变，直接改刚解析好的树并落盘，省去第二次整份解析。
        JSONObject state = view != null && view.root != null ? view.root : load(root);
        JSONObject files = ensureFiles(state);
        JSONObject storedPacks = ensurePacks(state);
        for (Map.Entry<String, EntryPatch> item : changes.patches.entrySet()) {
            JSONObject entry = files.optJSONObject(item.getKey());
            if (entry != null) item.getValue().apply(entry, now);
        }
        for (String name : changes.removeFiles) files.remove(name);
        for (String name : changes.removePacks) storedPacks.remove(name);
        touchSeen(files, seenFiles, now);
        Set<String> seenPacks = new HashSet<>();
        for (PrintPack pack : packs) seenPacks.add(pack.name);
        touchSeen(storedPacks, seenPacks, now);
        save(root, state);
    }

    private static void touchSeen(JSONObject entries, Set<String> seen, long now) {
        for (String name : seen) {
            JSONObject entry = entries.optJSONObject(name);
            if (entry == null) continue;
            try {
                entry.put("last_seen", now);
            } catch (Exception ignored) {
                // 固定键，不会失败。
            }
        }
    }

    /** 读取状态只读视图：文件未变化时命中缓存，省去每次扫描重新解析整份 JSON。 */
    private static StateView stateForScan(File root) throws Exception {
        File file = new File(root, STATE_NAME);
        if (!file.isFile()) return new StateView(empty());
        long mtime = file.lastModified();
        long size = file.length();
        Object key = null;
        try {
            BasicFileAttributes attributes = Files.readAttributes(file.toPath(),
                    BasicFileAttributes.class);
            mtime = attributes.lastModifiedTime().toMillis();
            size = attributes.size();
            key = attributes.fileKey();
        } catch (Exception ignored) {
            // 退回 File 属性；仍按文件内容读取。
        }
        String path = file.getAbsolutePath();
        synchronized (STATE_CACHE_LOCK) {
            if (cachedState != null && path.equals(cachedStatePath)
                    && mtime == cachedStateMtime && size == cachedStateSize
                    && java.util.Objects.equals(key, cachedStateKey)) {
                return cachedState;
            }
        }
        JSONObject parsed = parseState(file);
        StateView view = new StateView(parsed);
        synchronized (STATE_CACHE_LOCK) {
            cachedStatePath = path;
            cachedStateMtime = mtime;
            cachedStateSize = size;
            cachedStateKey = key;
            cachedState = view;
        }
        return view;
    }

    private static JSONObject load(File root) throws Exception {
        File file = new File(root, STATE_NAME);
        if (!file.exists()) return empty();
        return parseState(file);
    }

    private static JSONObject parseState(File file) throws Exception {
        JSONObject state = new JSONObject(new String(java.nio.file.Files.readAllBytes(file.toPath()),
                StandardCharsets.UTF_8));
        if (state.optInt("version") != 1 || state.optJSONObject("files") == null
                || state.has("packs") && state.optJSONObject("packs") == null) {
            throw new IllegalStateException("打印状态损坏或版本未知，已停止写入");
        }
        return state;
    }

    private static JSONObject empty() {
        JSONObject state = new JSONObject();
        try {
            state.put("version", 1);
            state.put("files", new JSONObject());
        } catch (Exception ignored) {
            // 固定键，不会失败。
        }
        return state;
    }

    private static void save(File root, JSONObject state) throws Exception {
        state.put("version", 1);
        state.put("updated_at", System.currentTimeMillis());
        File target = new File(root, STATE_NAME);
        File temporary = new File(root, STATE_NAME + ".tmp-" + android.os.Process.myPid()
                + "-" + System.nanoTime());
        byte[] raw = state.toString().getBytes(StandardCharsets.UTF_8);
        try (FileOutputStream out = new FileOutputStream(temporary)) {
            out.write(raw);
            out.getFD().sync();
        }
        if (!temporary.renameTo(target)) {
            temporary.delete();
            throw new IllegalStateException("无法替换状态文件，已保留原文件");
        }
        // Termux 是另一个 UID；状态文件必须让同一存储组里的知微也能读。
        // FUSE 会按挂载策略映射，失败也不影响 App 自己继续用。
        //noinspection ResultOfMethodCallIgnored
        target.setReadable(true, false);
        synchronized (STATE_CACHE_LOCK) {
            cachedState = null;
            cachedStatePath = null;
        }
        cachedSnapshot = null;
    }

    private static boolean pdfName(File file) {
        String name = file.getName();
        return !name.startsWith(".") && name.regionMatches(true, name.length() - 4, ".pdf", 0, 4);
    }

    static final class Snapshot {
        final List<Paper> unprinted;
        final List<Paper> printed;
        final List<PrintPack> packs;
        // 扫描返回后只留诊断数字，释放索引和共享状态的 JSON 对象树。
        final String indexError;
        final long indexUpdatedAt;
        final int indexCount;
        final int indexPackCount;
        final int keepDays;
        final boolean keepDaysKnown;
        /** 本轮扫描凭内容指纹认回的已打印记录数（文件时间被重写但内容一致）。 */
        final int reconciled;
        /** 扫描开始时的目录/状态签名，供 peek() 判断能否直接复用。 */
        final String sig;
        /** 扫描时根目录下的子目录（绝对路径，已排序），peek() 据此只做少量 stat。 */
        final String[] subdirs;
        /** 预计算聚合：主线程刷新不再遍历 900+ 纸单与 70+ 打印包。 */
        final int unprintedBoards;
        final int unprintedDeliveries;
        final int unprintedOther;
        final Paper earliestUnprinted;
        final int printedShiftCount;
        final long latestPrintedAt;
        final List<Paper> recentPrinted;
        final int eligiblePrintedCount;
        final long eligiblePrintedBytes;
        final long printedBytes;
        final int totalPacks;
        final int pendingPacks;
        final int pendingPackItems;
        final int remainingPackItems;
        /** 覆盖当前全部未打印排序单且无旧版的唯一打印包。 */
        final PrintPack coveringPack;
        /** 界面相关内容摘要：两次扫描内容相同则无需刷新列表。 */
        final long contentKey;
        /** 计算本班已打印数时使用的班次开始时间，供磁盘快照判断是否可沿用。 */
        final long shiftStartUsed;

        Snapshot(List<Paper> unprinted, List<Paper> printed, List<PrintPack> packs,
                 PaperIndex index, String sig, String[] subdirs, long now) {
            this(unprinted, printed, packs, index.error, index.updatedAt, index.size(),
                    index.packCount(), index.keepDays, sig, subdirs, now);
        }

        Snapshot(List<Paper> unprinted, List<Paper> printed, List<PrintPack> packs,
                 String indexError, long indexUpdatedAt, int indexCount, int indexPackCount,
                 int keepDaysRaw, String sig, String[] subdirs, long now) {
            this.unprinted = unprinted;
            this.printed = printed;
            this.packs = packs;
            this.sig = sig;
            this.subdirs = subdirs;
            int reconciledCount = 0;
            for (Paper paper : printed) {
                if (paper.contentVerified) reconciledCount++;
            }
            this.reconciled = reconciledCount;
            this.indexError = indexError;
            this.indexUpdatedAt = indexUpdatedAt;
            this.indexCount = indexCount;
            this.indexPackCount = indexPackCount;
            this.keepDays = keepDaysRaw >= 0 ? keepDaysRaw : 0;
            this.keepDaysKnown = keepDaysRaw >= 0;

            long key = 0xcbf29ce484222325L;
            int boards = 0;
            int deliveries = 0;
            int other = 0;
            Paper earliest = null;
            for (Paper p : unprinted) {
                if (p.isDelivery()) deliveries++;
                else if ("board".equals(p.kind)) boards++;
                else other++;
                if (earliest == null || p.sortTime < earliest.sortTime) earliest = p;
                key = mixPaper(key, p);
            }
            this.unprintedBoards = boards;
            this.unprintedDeliveries = deliveries;
            this.unprintedOther = other;
            this.earliestUnprinted = earliest;

            long shiftStart = ShiftCalendar.currentShiftStart(now);
            this.shiftStartUsed = shiftStart;
            long shiftEnd = ShiftCalendar.shiftEnd(shiftStart);
            int shiftCount = 0;
            long latest = 0;
            int eligibleCount = 0;
            long eligibleBytes = 0;
            long printedTotalBytes = 0;
            Paper[] top = new Paper[4];
            int topCount = 0;
            for (Paper p : printed) {
                long when = p.printedAt > 0 ? p.printedAt : p.mtime;
                if (when >= shiftStart && when < shiftEnd) shiftCount++;
                if (when > latest) latest = when;
                printedTotalBytes += p.size;
                if (p.printed && !p.manualUnprinted && p.printedAt > 0) {
                    eligibleCount++;
                    eligibleBytes += p.size;
                }
                int at = topCount;
                while (at > 0) {
                    Paper prev = top[at - 1];
                    long prevWhen = prev.printedAt > 0 ? prev.printedAt : prev.mtime;
                    if (prevWhen >= when) break;
                    if (at < 4) top[at] = prev;
                    at--;
                }
                if (at < 4) {
                    top[at] = p;
                    if (topCount < 4) topCount++;
                }
                key = mixPaper(key, p);
            }
            this.printedShiftCount = shiftCount;
            this.latestPrintedAt = latest;
            this.eligiblePrintedCount = eligibleCount;
            this.eligiblePrintedBytes = eligibleBytes;
            this.printedBytes = printedTotalBytes;
            List<Paper> recent = new ArrayList<>(topCount);
            for (int i = 0; i < topCount; i++) recent.add(top[i]);
            this.recentPrinted = recent;

            int pending = 0;
            int pendingItems = 0;
            int remaining = 0;
            for (PrintPack pack : packs) {
                if (!pack.printed && pack.manifest) {
                    pending++;
                    pendingItems += pack.count();
                    remaining += pack.currentUnprintedCount;
                }
                key = mix(key, pack.name.hashCode());
                key = mix(key, pack.mtime);
                key = mix(key, pack.size);
                key = mix(key, pack.created);
                key = mix(key, pack.pages);
                key = mix(key, (pack.printed ? 1 : 0) | (pack.stale ? 2 : 0)
                        | (pack.manifest ? 4 : 0) | (pack.allMembersPrinted ? 8 : 0));
                key = mix(key, pack.staleCount);
                key = mix(key, pack.printedCount);
                key = mix(key, pack.currentUnprintedCount);
                for (PrintPack.Item item : pack.items) {
                    key = mix(key, item.name.hashCode());
                    key = mix(key, (item.printed ? 1 : 0) | (item.stale ? 2 : 0)
                            | (item.pinned ? 4 : 0) | (item.statePrinted ? 8 : 0));
                    key = mix(key, item.mtime);
                    key = mix(key, item.size);
                }
            }
            this.totalPacks = packs.size();
            this.pendingPacks = pending;
            this.pendingPackItems = pendingItems;
            this.remainingPackItems = remaining;
            this.coveringPack = findCovering(unprinted, packs);
            key = mix(key, (long) (indexError == null ? 0 : indexError.hashCode()));
            key = mix(key, indexUpdatedAt);
            key = mix(key, keepDaysRaw);
            key = mix(key, indexCount);
            key = mix(key, indexPackCount);
            this.contentKey = key;
        }

        /** 从磁盘快照恢复：所有聚合都随快照保存，不再遍历 900+ 记录。 */
        Snapshot(List<Paper> unprinted, List<Paper> printed, List<PrintPack> packs,
                 String sig, String[] subdirs, int reconciled, String indexError,
                 long indexUpdatedAt, int indexCount, int indexPackCount, int keepDaysRaw,
                 int unprintedBoards, int unprintedDeliveries, int unprintedOther,
                 Paper earliestUnprinted, int printedShiftCount, long shiftStartUsed,
                 long latestPrintedAt, List<Paper> recentPrinted, int eligiblePrintedCount,
                 long eligiblePrintedBytes, long printedBytes, int totalPacks, int pendingPacks,
                 int pendingPackItems, int remainingPackItems, PrintPack coveringPack,
                 long contentKey) {
            this.unprinted = unprinted;
            this.printed = printed;
            this.packs = packs;
            this.sig = sig;
            this.subdirs = subdirs;
            this.reconciled = reconciled;
            this.indexError = indexError;
            this.indexUpdatedAt = indexUpdatedAt;
            this.indexCount = indexCount;
            this.indexPackCount = indexPackCount;
            this.keepDays = keepDaysRaw >= 0 ? keepDaysRaw : 0;
            this.keepDaysKnown = keepDaysRaw >= 0;
            this.unprintedBoards = unprintedBoards;
            this.unprintedDeliveries = unprintedDeliveries;
            this.unprintedOther = unprintedOther;
            this.earliestUnprinted = earliestUnprinted;
            this.printedShiftCount = printedShiftCount;
            this.shiftStartUsed = shiftStartUsed;
            this.latestPrintedAt = latestPrintedAt;
            this.recentPrinted = recentPrinted;
            this.eligiblePrintedCount = eligiblePrintedCount;
            this.eligiblePrintedBytes = eligiblePrintedBytes;
            this.printedBytes = printedBytes;
            this.totalPacks = totalPacks;
            this.pendingPacks = pendingPacks;
            this.pendingPackItems = pendingPackItems;
            this.remainingPackItems = remainingPackItems;
            this.coveringPack = coveringPack;
            this.contentKey = contentKey;
        }

        private static long mix(long hash, long value) {
            hash ^= value;
            return hash * 0x100000001b3L;
        }

        private static long mixPaper(long key, Paper p) {
            key = mix(key, p.name.hashCode());
            key = mix(key, p.mtime);
            key = mix(key, p.size);
            key = mix(key, p.sortTime);
            key = mix(key, p.seq);
            key = mix(key, (p.printed ? 1 : 0) | (p.manualUnprinted ? 2 : 0)
                    | (p.updatedAfterPrint ? 4 : 0) | (p.contentVerified ? 8 : 0));
            key = mix(key, p.printedAt);
            key = mix(key, p.pinnedUntil);
            key = mix(key, p.receipt.hashCode());
            key = mix(key, p.summary.hashCode());
            return key;
        }

        boolean sameContent(Snapshot other) {
            return other != null && contentKey == other.contentKey;
        }

        private static PrintPack findCovering(List<Paper> unprinted, List<PrintPack> packs) {
            if (unprinted.isEmpty() || packs.isEmpty()) return null;
            for (PrintPack pack : packs) {
                if (!pack.manifest || pack.printed || pack.stale || pack.printedCount > 0) continue;
                Set<String> names = new HashSet<>();
                for (PrintPack.Item item : pack.items) names.add(item.name);
                if (names.size() != pack.count()) continue;
                boolean covers = true;
                for (Paper paper : unprinted) {
                    if (paper.isDelivery()) continue;
                    if (!names.remove(paper.name)) {
                        covers = false;
                        break;
                    }
                }
                if (covers) return pack;
            }
            return null;
        }
    }
}
