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
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Set;
import java.util.HashSet;

/**
 * 目录扫描 + 共享打印状态。状态文件是 App 与知微之间唯一的约定：
 * 知微只读它来决定哪些旧纸单可以删；App 负责写，并且只在有变化时写。
 */
final class PaperStore {
    static final String DIR_NAME = "知微纸单";
    static final String STATE_NAME = ".zhimei-print-state.json";
    private static final Object LOCK = new Object();
    private static final long KEEP_UNKNOWN_MS = 120L * 86400_000L;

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

    static Snapshot scan(Context context, PrintRecords.Index records) throws Exception {
        synchronized (LOCK) {
            File root = root();
            if (!root.isDirectory() && !root.mkdirs()) {
                throw new IllegalStateException("无法创建 " + root.getAbsolutePath()
                        + "，请授予「所有文件访问」或在文件管理器里先建好目录");
            }
            JSONObject state = load(root);
            PaperIndex index = PaperIndex.read(root);
            JSONObject files = state.optJSONObject("files");
            if (files == null) {
                files = new JSONObject();
                state.put("files", files);
            }
            long now = System.currentTimeMillis();
            List<Paper> all = new ArrayList<>();
            Map<String, Paper> byName = new HashMap<>();
            boolean dirty = false;
            File[] children = root.listFiles();
            if (children != null) {
                for (File child : children) {
                    if (child.isHidden()) {
                        continue;
                    }
                    if (child.isDirectory() && PrintPack.DIR_NAME.equals(child.getName())) {
                        // 打印包单独扫描，不混进纸单列表。
                        continue;
                    }
                    if (child.isDirectory()) {
                        File[] papers = child.listFiles();
                        if (papers == null) {
                            continue;
                        }
                        for (File file : papers) {
                            if (!isPdf(file) || file.isHidden()) {
                                continue;
                            }
                            Paper paper = Paper.from(file, child.getName(),
                                    index.get(file.getName()));
                            dirty |= applyPaperState(paper, files, records, now);
                            all.add(paper);
                            byName.put(paper.name, paper);
                        }
                    } else if (isPdf(child)) {
                        Paper paper = Paper.from(child, "根目录", index.get(child.getName()));
                        dirty |= applyPaperState(paper, files, records, now);
                        all.add(paper);
                        byName.put(paper.name, paper);
                    }
                }
            }
            // 先处理打印包：包内的 cv81 记录可能一次把整批纸单标为已打印，
            // 之后重算每份纸单的状态，快照生成时就不会先显示未打印再跳一次。
            boolean[] packChanged = new boolean[1];
            List<PrintPack> packs = scanPacks(
                    root, index, files, records, byName, now, packChanged);
            dirty |= packChanged[0];
            List<Paper> unprinted = new ArrayList<>();
            List<Paper> printed = new ArrayList<>();
            for (Paper paper : all) {
                JSONObject entry = files.optJSONObject(paper.name);
                boolean current = current(entry, paper.mtime, paper.size);
                boolean manual = current && entry.optBoolean("manual_unprinted", false);
                paper.printed = current && !manual && entry.optLong("printed_at", 0) > 0;
                if (current) {
                    paper.source = entry.optString("source", "");
                    paper.printedAt = paper.printed ? entry.optLong("printed_at", 0) : 0;
                    paper.manualUnprinted = manual;
                    paper.pinnedUntil = entry.optLong("pinned_until", 0);
                } else {
                    paper.source = "";
                    paper.printedAt = 0;
                    paper.manualUnprinted = false;
                    paper.pinnedUntil = 0;
                }
                if (paper.printed) {
                    printed.add(paper);
                } else {
                    unprinted.add(paper);
                }
            }
            dirty |= prune(files, byName.keySet(), now);
            dirty |= prunePacks(state, packs, now);
            // 按真实出单时间排；旧文件没有索引时才退回 mtime。打印顺序与现场序号一致。
            unprinted.sort(Comparator
                    .comparingLong(Paper::sortTime)
                    .thenComparing(paper -> paper.name));
            printed.sort((left, right) -> Long.compare(
                    right.printedAt > 0 ? right.printedAt : right.mtime,
                    left.printedAt > 0 ? left.printedAt : left.mtime));
            // 待打印的包排前面；同组按出单时间从新到旧，最近一批最先看到。
            packs.sort((left, right) -> {
                if (left.printed != right.printed) {
                    return left.printed ? 1 : -1;
                }
                return Long.compare(right.created, left.created);
            });
            if (dirty) {
                save(root, state);
            }
            return new Snapshot(unprinted, printed, packs, index);
        }
    }

    /** 单份纸单的状态：共享状态 + cv81 记录。返回是否改了状态文件。 */
    private static boolean applyPaperState(Paper paper, JSONObject files,
                                           PrintRecords.Index records, long now)
            throws Exception {
        JSONObject entry = files.optJSONObject(paper.name);
        boolean current = current(entry, paper.mtime, paper.size);
        boolean manual = current && entry.optBoolean("manual_unprinted", false);
        boolean isPrinted = current && !manual && entry.optLong("printed_at", 0) > 0;
        if (current) {
            paper.printed = isPrinted;
            paper.source = entry.optString("source", "");
            paper.printedAt = entry.optLong("printed_at", 0);
            paper.manualUnprinted = manual;
            paper.pinnedUntil = entry.optLong("pinned_until", 0);
        }
        if (paper.printed || manual || records == null) {
            return false;
        }
        PrintRecords.Record match = records.find(paper.name, paper.mtime);
        if (match == null) {
            return false;
        }
        paper.printed = true;
        paper.printedAt = match.time;
        paper.source = "cv81";
        paper.manualUnprinted = false;
        entry = entryFor(paper, now);
        entry.put("printed_at", match.time);
        entry.put("source", "cv81");
        files.put(paper.name, entry);
        return true;
    }

    /** 扫描打印包目录。包文件本身与索引清单缺失时仍展示，只是不能自动回写成员。 */
    private static List<PrintPack> scanPacks(File root, PaperIndex index, JSONObject files,
                                             PrintRecords.Index records,
                                             Map<String, Paper> byName, long now,
                                             boolean[] changed) throws Exception {
        List<PrintPack> packs = new ArrayList<>();
        File dir = new File(root, PrintPack.DIR_NAME);
        File[] entries = dir.listFiles();
        if (entries == null) {
            return packs;
        }
        for (File file : entries) {
            if (!isPdf(file) || file.isHidden() || !PrintPack.validName(file.getName())) {
                continue;
            }
            PrintPack pack = PrintPack.from(file, index.pack(file.getName()), files, byName);
            if (pack.manifest && records != null && !pack.printed) {
                // 包文件名是唯一的；cv81 记录时间不早于这一批的出单时间即可。
                PrintRecords.Record match = records.find(pack.name, pack.created * 1000L);
                if (match != null && markItemsIn(files, pack, match.time, "cv81", now, true) > 0) {
                    changed[0] = true;
                    pack = PrintPack.from(file, index.pack(file.getName()), files, byName);
                }
            }
            packs.add(pack);
        }
        return packs;
    }

    /** 包内成员的批量状态写入；只碰与包内版本一致的条目，绝不覆盖更新后的版本。 */
    private static int markItemsIn(JSONObject files, PrintPack pack, long printedAt,
                                   String source, long now, boolean recovering) throws Exception {
        int changed = 0;
        for (PrintPack.Item item : pack.items) {
            if (item.stale || item.mtime <= 0 || item.size <= 0) {
                continue;
            }
            JSONObject entry = files.optJSONObject(item.name);
            // 目录重扫不能用旧的整包记录撤销用户的手动标记，或回退更新的出纸时间。
            if (recovering && entry != null && (entry.optBoolean("manual_unprinted", false)
                    || entry.optLong("printed_at", 0) >= printedAt)) {
                continue;
            }
            if (entry != null) {
                if (entry.optLong("mtime", -1) != item.mtime
                        || entry.optLong("size", -1) != item.size) {
                    continue;
                }
            } else {
                entry = entryFor(item, now);
            }
            long at = Math.max(1, printedAt);
            if (entry.optLong("printed_at", 0) == at
                    && entry.optString("source", "").equals(source == null ? "" : source)
                    && !entry.optBoolean("manual_unprinted", false)
                    && entry.optLong("pinned_until", 0) == 0) {
                continue;
            }
            try {
                entry.put("printed_at", at);
                entry.put("source", source == null ? "" : source);
                entry.put("manual_unprinted", false);
                entry.put("pinned_until", 0);
                entry.put("last_seen", now);
            } catch (Exception ignored) {
                // 固定键，不会失败。
            }
            files.put(item.name, entry);
            changed++;
        }
        return changed;
    }

    private static JSONObject entryFor(PrintPack.Item item, long now) {
        JSONObject entry = new JSONObject();
        try {
            entry.put("order", item.board == null ? "" : item.board);
            entry.put("kind", item.kind == null ? "" : item.kind);
            entry.put("mtime", item.mtime);
            entry.put("size", item.size);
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

    static void mark(Context context, Paper paper, boolean printed, String source) throws Exception {
        synchronized (LOCK) {
            File root = root();
            JSONObject state = load(root);
            JSONObject files = state.optJSONObject("files");
            if (files == null) {
                files = new JSONObject();
                state.put("files", files);
            }
            JSONObject entry = entryFor(paper, System.currentTimeMillis());
            entry.put("printed_at", printed ? System.currentTimeMillis() : 0);
            entry.put("source", source == null ? "" : source);
            entry.put("manual_unprinted", !printed);
            entry.put("pinned_until", 0);
            files.put(paper.name, entry);
            save(root, state);
            paper.printed = printed;
            paper.printedAt = entry.optLong("printed_at", 0);
            paper.source = entry.optString("source", "");
            paper.manualUnprinted = !printed;
            paper.pinnedUntil = 0;
        }
    }

    static void markAll(Context context, List<Paper> papers, boolean printed, String source)
            throws Exception {
        if (!printed) {
            synchronized (LOCK) {
                File root = root();
                JSONObject state = load(root);
                JSONObject files = ensureFiles(state);
                long now = System.currentTimeMillis();
                for (Paper paper : papers) {
                    JSONObject entry = entryFor(paper, now);
                    entry.put("printed_at", 0);
                    entry.put("source", source == null ? "" : source);
                    entry.put("manual_unprinted", true);
                    entry.put("pinned_until", 0);
                    files.put(paper.name, entry);
                    paper.printed = false;
                    paper.printedAt = 0;
                    paper.source = source == null ? "" : source;
                    paper.manualUnprinted = true;
                    paper.pinnedUntil = 0;
                }
                save(root, state);
            }
            return;
        }
        markAllAt(context, papers, System.currentTimeMillis(), source);
    }

    /** 批量写已打印状态；同一个任务里的纸单共享同一条 cv81 出纸时间。 */
    static void markAllAt(Context context, List<Paper> papers, long printedAt, String source)
            throws Exception {
        synchronized (LOCK) {
            File root = root();
            JSONObject state = load(root);
            JSONObject files = ensureFiles(state);
            long now = System.currentTimeMillis();
            for (Paper paper : papers) {
                JSONObject entry = entryFor(paper, now);
                entry.put("printed_at", Math.max(1, printedAt));
                entry.put("source", source == null ? "" : source);
                entry.put("manual_unprinted", false);
                entry.put("pinned_until", 0);
                files.put(paper.name, entry);
                paper.printed = true;
                paper.printedAt = Math.max(1, printedAt);
                paper.source = source == null ? "" : source;
                paper.manualUnprinted = false;
                paper.pinnedUntil = 0;
            }
            save(root, state);
        }
    }

    /** 把合并任务里的所有纸单一起记为已打印；不依赖源文件仍然存在。 */
    static void markItems(Context context, List<MergeJobs.Item> items, long printedAt,
                          String source) throws Exception {
        synchronized (LOCK) {
            File root = root();
            JSONObject state = load(root);
            JSONObject files = ensureFiles(state);
            long now = System.currentTimeMillis();
            for (MergeJobs.Item item : items) {
                JSONObject entry = entryFor(item, now);
                entry.put("printed_at", Math.max(1, printedAt));
                entry.put("source", source == null ? "" : source);
                entry.put("manual_unprinted", false);
                entry.put("pinned_until", 0);
                files.put(item.name, entry);
            }
            save(root, state);
        }
    }

    /** 打开打印包前 pin 住包文件，知微清理不会在预览途中把它删掉。 */
    static void pinPack(Context context, PrintPack pack) throws Exception {
        synchronized (LOCK) {
            File root = root();
            JSONObject state = load(root);
            JSONObject packs = ensurePacks(state);
            JSONObject entry = packs.optJSONObject(pack.name);
            if (entry == null) {
                entry = packEntry(pack);
            } else {
                entry.put("mtime", pack.mtime);
                entry.put("size", pack.size);
            }
            entry.put("pinned_until", System.currentTimeMillis() + 15L * 60_000L);
            entry.put("last_seen", System.currentTimeMillis());
            if (!entry.has("printed_at")) {
                entry.put("printed_at", 0);
            }
            packs.put(pack.name, entry);
            save(root, state);
        }
    }

    static void unpinPack(Context context, PrintPack pack) {
        try {
            synchronized (LOCK) {
                File root = root();
                JSONObject state = load(root);
                JSONObject packs = state.optJSONObject("packs");
                if (packs == null) {
                    return;
                }
                JSONObject entry = packs.optJSONObject(pack.name);
                if (entry == null || entry.optLong("pinned_until", 0) == 0) {
                    return;
                }
                entry.put("pinned_until", 0);
                save(root, state);
            }
        } catch (Exception ignored) {
            // 取消 pin 失败只会让知微晚一点清理，不影响打印。
        }
    }

    /**
     * 打印包核对出纸后，只把仍与包内版本一致的成员记为已打印。
     * 返回真正写进去的份数；源文件已更新成新版本的成员不会被误标。
     */
    static int markPackItems(Context context, PrintPack pack, long printedAt, String source)
            throws Exception {
        if (pack == null || !pack.manifest) {
            return 0;
        }
        synchronized (LOCK) {
            File root = root();
            JSONObject state = load(root);
            JSONObject files = ensureFiles(state);
            long now = System.currentTimeMillis();
            int marked = markItemsIn(files, pack, printedAt, source, now, false);
            if (marked == 0) {
                return 0;
            }
            JSONObject packs = ensurePacks(state);
            JSONObject entry = packs.optJSONObject(pack.name);
            if (entry == null) {
                entry = packEntry(pack);
            }
            entry.put("printed_at", Math.max(1, printedAt));
            entry.put("source", source == null ? "" : source);
            entry.put("pinned_until", 0);
            entry.put("last_seen", now);
            packs.put(pack.name, entry);
            save(root, state);
            return marked;
        }
    }

    private static JSONObject packEntry(PrintPack pack) {
        JSONObject entry = new JSONObject();
        try {
            entry.put("mtime", pack.mtime);
            entry.put("size", pack.size);
            entry.put("printed_at", 0);
            entry.put("source", "");
            entry.put("pinned_until", 0);
            entry.put("last_seen", System.currentTimeMillis());
        } catch (Exception ignored) {
            // 固定键，不会失败。
        }
        return entry;
    }

    /** 合并前把整批源文件一起 pin 住，只写一次状态文件。 */
    static void pinAll(Context context, List<Paper> papers) throws Exception {
        if (papers == null || papers.isEmpty()) {
            return;
        }
        synchronized (LOCK) {
            File root = root();
            JSONObject state = load(root);
            JSONObject files = ensureFiles(state);
            long now = System.currentTimeMillis();
            long until = now + 30L * 60_000L;
            for (Paper paper : papers) {
                JSONObject entry = files.optJSONObject(paper.name);
                if (!current(entry, paper.mtime, paper.size)) {
                    entry = entryFor(paper, now);
                }
                entry.put("pinned_until", until);
                if (!entry.has("printed_at")) {
                    entry.put("printed_at", 0);
                }
                files.put(paper.name, entry);
                paper.pinnedUntil = until;
            }
            save(root, state);
        }
    }

    static void unpinAll(Context context, List<Paper> papers) {
        if (papers == null || papers.isEmpty()) {
            return;
        }
        try {
            synchronized (LOCK) {
                File root = root();
                JSONObject state = load(root);
                JSONObject files = state.optJSONObject("files");
                if (files == null) {
                    return;
                }
                boolean changed = false;
                for (Paper paper : papers) {
                    JSONObject entry = files.optJSONObject(paper.name);
                    if (entry != null && entry.optLong("pinned_until", 0) != 0) {
                        entry.put("pinned_until", 0);
                        changed = true;
                    }
                    paper.pinnedUntil = 0;
                }
                if (changed) {
                    save(root, state);
                }
            }
        } catch (Exception ignored) {
            // 取消 pin 失败只会让知微晚一点清理，不影响打印。
        }
    }

    static void unpinItems(Context context, List<MergeJobs.Item> items) {
        if (items == null || items.isEmpty()) {
            return;
        }
        try {
            synchronized (LOCK) {
                File root = root();
                JSONObject state = load(root);
                JSONObject files = state.optJSONObject("files");
                if (files == null) {
                    return;
                }
                boolean changed = false;
                for (MergeJobs.Item item : items) {
                    JSONObject entry = files.optJSONObject(item.name);
                    if (entry != null && entry.optLong("pinned_until", 0) != 0) {
                        entry.put("pinned_until", 0);
                        changed = true;
                    }
                }
                if (changed) {
                    save(root, state);
                }
            }
        } catch (Exception ignored) {
            // 忽略：只影响知微清理时机。
        }
    }

    static void pin(Context context, Paper paper) throws Exception {
        synchronized (LOCK) {
            File root = root();
            JSONObject state = load(root);
            JSONObject files = state.optJSONObject("files");
            if (files == null) {
                files = new JSONObject();
                state.put("files", files);
            }
            JSONObject entry = files.optJSONObject(paper.name);
            if (entry == null
                    || entry.optLong("mtime", -1) != paper.mtime
                    || entry.optLong("size", -1) != paper.size) {
                entry = entryFor(paper, System.currentTimeMillis());
            }
            entry.put("pinned_until", System.currentTimeMillis() + 15L * 60_000L);
            // 未打印的也留一条记录，知微就知道这一份正在被预览使用。
            if (!entry.has("printed_at")) {
                entry.put("printed_at", 0);
            }
            files.put(paper.name, entry);
            save(root, state);
            paper.pinnedUntil = entry.optLong("pinned_until", 0);
        }
    }

    static void unpin(Context context, Paper paper) {
        try {
            synchronized (LOCK) {
                File root = root();
                JSONObject state = load(root);
                JSONObject files = state.optJSONObject("files");
                if (files == null) {
                    return;
                }
                JSONObject entry = files.optJSONObject(paper.name);
                if (entry == null) {
                    return;
                }
                entry.put("pinned_until", 0);
                save(root, state);
                paper.pinnedUntil = 0;
            }
        } catch (Exception ignored) {
            // 取消 pin 失败只会让知微晚一点清理，不影响打印。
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
        return entry != null
                && entry.optLong("mtime", -1) == mtime
                && entry.optLong("size", -1) == size;
    }

    private static JSONObject entryFor(Paper paper, long now) {
        return entryFor(paper.name, paper.order(), paper.label, paper.mtime, paper.size, now);
    }

    private static JSONObject entryFor(MergeJobs.Item item, long now) {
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

    private static boolean prune(JSONObject files, Set<String> seen, long now) {
        Iterator<String> keys = files.keys();
        List<String> remove = new ArrayList<>();
        while (keys.hasNext()) {
            String key = keys.next();
            if (seen.contains(key)) {
                JSONObject entry = files.optJSONObject(key);
                if (entry != null) {
                    try {
                        entry.put("last_seen", now);
                    } catch (Exception ignored) {
                        // 固定键，不会失败。
                    }
                }
                continue;
            }
            JSONObject entry = files.optJSONObject(key);
            long lastSeen = entry == null ? 0 : entry.optLong("last_seen", 0);
            if (lastSeen > 0 && now - lastSeen > KEEP_UNKNOWN_MS) {
                remove.add(key);
            }
        }
        for (String key : remove) {
            files.remove(key);
        }
        return !remove.isEmpty();
    }

    /** 包状态只服务于 pin 与清理核对；包文件不在目录里且很久没见时收回。 */
    private static boolean prunePacks(JSONObject state, List<PrintPack> packs, long now) {
        JSONObject stored = state.optJSONObject("packs");
        if (stored == null) {
            return false;
        }
        Set<String> alive = new HashSet<>();
        for (PrintPack pack : packs) {
            alive.add(pack.name);
            JSONObject entry = stored.optJSONObject(pack.name);
            if (entry != null) {
                try {
                    entry.put("last_seen", now);
                } catch (Exception ignored) {
                    // 固定键，不会失败。
                }
            }
        }
        Iterator<String> keys = stored.keys();
        List<String> remove = new ArrayList<>();
        while (keys.hasNext()) {
            String key = keys.next();
            if (alive.contains(key)) {
                continue;
            }
            JSONObject entry = stored.optJSONObject(key);
            long lastSeen = entry == null ? 0 : entry.optLong("last_seen", 0);
            if (lastSeen > 0 && now - lastSeen > KEEP_UNKNOWN_MS) {
                remove.add(key);
            }
        }
        for (String key : remove) {
            stored.remove(key);
        }
        return !remove.isEmpty();
    }

    private static JSONObject load(File root) {
        File file = new File(root, STATE_NAME);
        if (!file.isFile()) {
            JSONObject empty = new JSONObject();
            try {
                empty.put("version", 1);
                empty.put("files", new JSONObject());
            } catch (Exception ignored) {
                // 固定键，不会失败。
            }
            return empty;
        }
        try {
            byte[] raw = java.nio.file.Files.readAllBytes(file.toPath());
            JSONObject state = new JSONObject(new String(raw, StandardCharsets.UTF_8));
            if (state.optInt("version", 0) != 1) {
                return empty();
            }
            if (state.optJSONObject("files") == null) {
                state.put("files", new JSONObject());
            }
            return state;
        } catch (Exception error) {
            // 状态文件坏了不能把纸单当成未打印后误删；保留旧文件，返回空状态只影响本次显示。
            return empty();
        }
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
            // 极少数 FUSE 实现不让 rename 覆盖；先删再改名，失败时保留临时文件。
            if (!target.delete() || !temporary.renameTo(target)) {
                //noinspection ResultOfMethodCallIgnored
                temporary.delete();
                throw new IllegalStateException("打印状态写不进去：" + target.getAbsolutePath());
            }
        }
        // Termux 是另一个 UID；状态文件必须让同一存储组里的知微也能读。
        // FUSE 会按挂载策略映射，失败也不影响 App 自己继续用。
        //noinspection ResultOfMethodCallIgnored
        target.setReadable(true, false);
    }

    private static boolean isPdf(File file) {
        return file.isFile() && file.getName().toLowerCase(Locale.ROOT).endsWith(".pdf")
                && !file.getName().startsWith(".");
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

        Snapshot(List<Paper> unprinted, List<Paper> printed, List<PrintPack> packs, PaperIndex index) {
            this.unprinted = unprinted;
            this.printed = printed;
            this.packs = packs;
            this.indexError = index.error;
            this.indexUpdatedAt = index.updatedAt;
            this.indexCount = index.size();
            this.indexPackCount = index.packCount();
        }
    }
}
