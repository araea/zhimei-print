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
                flushScanChanges(root, changes, byName.keySet(), packs, now);
            }
            return new Snapshot(unprinted, printed, packs, index);
        }
    }


    /** 未打印排序单在扫描线程预读页数，结果写回原型缓存避免重复解析。 */
    private static void warmPageCounts(List<Paper> unprinted, Map<String, CachedPaper> cache) {
        for (Paper paper : unprinted) {
            if (paper.isDelivery()) continue;
            paper.pages();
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
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(file.toPath(), BasicFileAttributes.class);
            if (!attributes.isRegularFile()) return null;
        } catch (Exception ignored) {
            return null;
        }
        long mtime = attributes.lastModifiedTime().toMillis();
        long size = attributes.size();
        String path = file.getAbsolutePath();
        CachedPaper cached = PROTOTYPES.get(path);
        if (cached != null && cached.mtime == mtime && cached.size == size
                && cached.indexStamp == index.stamp && cached.month.equals(month)) {
            Paper copy = cached.prototype.copyForScan();
            nextCache.put(path, cached);
            return copy;
        }
        Paper prototype = Paper.from(file, month, index.get(file.getName()), attributes);
        if (prototype == null) return null;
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
                // 人工改动清除旧任务所有权，晚到的旧任务不得撤销这次选择。
                JSONObject entry = entryFor(paper, now);
                entry.put(PrintVersion.SHA256, hash);
                entry.put("printed_at", printed ? now : 0);
                entry.put("manual_unprinted", !printed);
                entry.put("source", source);
                files.put(paper.name, entry);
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
    private static void flushScanChanges(File root, ScanChanges changes, Set<String> seenFiles,
                                         List<PrintPack> packs, long now) throws Exception {
        JSONObject state = load(root);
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
        byte[] raw = state.toString(2).getBytes(StandardCharsets.UTF_8);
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

        Snapshot(List<Paper> unprinted, List<Paper> printed, List<PrintPack> packs, PaperIndex index) {
            this.unprinted = unprinted;
            this.printed = printed;
            this.packs = packs;
            int reconciledCount = 0;
            for (Paper paper : printed) {
                if (paper.contentVerified) reconciledCount++;
            }
            this.reconciled = reconciledCount;
            this.indexError = index.error;
            this.indexUpdatedAt = index.updatedAt;
            this.indexCount = index.size();
            this.indexPackCount = index.packCount();
            this.keepDays = index.keepDays >= 0 ? index.keepDays : 0;
            this.keepDaysKnown = index.keepDays >= 0;
        }
    }
}
