package com.zhimei.print;

import android.content.Context;
import android.graphics.pdf.PdfRenderer;
import android.os.ParcelFileDescriptor;
import android.util.AtomicFile;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

/** 每次交给打印界面的 PDF 都有独立的名字、不可变的内容和一份私有清单。 */
final class PrintJobs {
    private static final long KEEP = 48L * 3600_000;
    private static final String PREFIX = "知微-";
    private PrintJobs() {}

    static final class Item {
        final String name, month, order, kind, hash;
        final long mtime, size;

        Item(Paper p) throws Exception {
            this(p, digest(p.file));
        }

        Item(Paper p, String precomputedHash) throws Exception {
            name = p.name;
            month = p.month;
            order = p.order();
            kind = p.label;
            mtime = p.mtime;
            size = p.size;
            hash = precomputedHash;
            check();
        }

        Item(JSONObject o) throws Exception {
            name = o.getString("name");
            month = o.getString("month");
            order = o.getString("order");
            kind = o.getString("kind");
            mtime = o.getLong("mtime");
            size = o.getLong("size");
            hash = o.getString("sha256");
            if (!segment(name) || !segment(month) || mtime <= 0 || size <= 0 || hash.isEmpty()) {
                throw new IOException("任务成员无效");
            }
        }

        private static boolean segment(String s) {
            return !s.isEmpty() && !s.startsWith(".") && !s.contains("/") && !s.contains("\\");
        }

        JSONObject json() throws Exception {
            return new JSONObject().put("name", name).put("month", month)
                    .put("order", order).put("kind", kind).put("mtime", mtime)
                    .put("size", size).put("sha256", hash);
        }

        File file() {
            File root = PaperStore.root();
            return new File("根目录".equals(month) ? root : new File(root, month), name);
        }

        void check() throws Exception {
            if (!matches(file(), mtime, size)) throw new IOException("纸单已变化，请重新扫描");
        }

        boolean current() throws Exception {
            File f = file();
            return matches(f, mtime, size) && hash.equals(digest(f)) && matches(f, mtime, size);
        }

        /**
         * 确认出纸时按内容核对：文件只要内容摘要与任务快照一致就算同一版，
         * 即使扫描后又发生时间戳重写。返回当前文件的时间与大小供状态同步。
         * 文件消失、内容变化或读取期间又在变化时返回 null。
         */
        long[] currentContent() {
            File f = file();
            if (!f.isFile()) return null;
            long beforeTime = f.lastModified();
            long beforeSize = f.length();
            if (beforeTime <= 0 || beforeSize <= 0) return null;
            try {
                if (!hash.equals(PrintDigest.sha256(f))) return null;
            } catch (IOException ignored) {
                return null;
            }
            return matches(f, beforeTime, beforeSize)
                    ? new long[]{beforeTime, beforeSize} : null;
        }
    }

    static final class Job {
        final String name;
        final long createdAt;
        final boolean system;
        /** 每份纸单连续排几份；打印包由知微排好，固定为 1。 */
        final int copies;
        final List<Item> items = new ArrayList<>();
        String pack = "";
        long packTime, packSize;
        String hash;
        int pages;

        Job(boolean system, int copies) {
            this.system = system;
            this.copies = copies < 1 ? 1 : Math.min(copies, PdfMerger.MAX_COPIES);
            name = PREFIX + UUID.randomUUID() + ".pdf";
            createdAt = System.currentTimeMillis();
        }

        Job(JSONObject o) throws Exception {
            name = o.getString("name");
            createdAt = o.getLong("created");
            system = o.getBoolean("system");
            copies = o.optInt("copies", 1);
            pack = o.getString("pack");
            packTime = o.getLong("packTime");
            packSize = o.getLong("packSize");
            hash = o.getString("sha256");
            pages = o.getInt("pages");
            JSONArray a = o.getJSONArray("items");
            HashSet<String> seen = new HashSet<>();
            for (int i = 0; i < a.length(); i++) {
                Item item = new Item(a.getJSONObject(i));
                if (!seen.add(item.name)) throw new IOException("任务清单重复");
                items.add(item);
            }
            if (!validName(name) || hash.isEmpty() || pages <= 0 || createdAt <= 0
                    || copies < 1 || copies > PdfMerger.MAX_COPIES
                    || (pack.isEmpty() ? items.isEmpty() : !PrintPack.validName(pack))) {
                throw new IOException("任务清单不完整");
            }
        }

        String code() { return PrintJobs.code(name); }

        /** 打印份数的短标记：1 份时什么都不加。 */
        String copiesLabel() { return copies > 1 ? " ×" + copies : ""; }

        String title() {
            if (!pack.isEmpty()) return pack;
            if (items.size() == 1) return items.get(0).name;
            return "合并 " + items.size() + " 份"
                    + (copies > 1 ? " · 打印份数 " + copies : "");
        }
        File file(Context c) { return new File(dir(c), name); }
        File manifest(Context c) { return new File(dir(c), name + ".json"); }
        File packFile() { return new File(new File(PaperStore.root(), PrintPack.DIR_NAME), pack); }

        JSONObject json() throws Exception {
            JSONArray a = new JSONArray();
            for (Item item : items) a.put(item.json());
            return new JSONObject().put("name", name).put("created", createdAt)
                    .put("system", system).put("pages", pages).put("items", a)
                    .put("copies", copies)
                    .put("pack", pack).put("packTime", packTime).put("packSize", packSize)
                    .put("sha256", hash);
        }
    }

    static boolean matches(File f, long time, long size) {
        return time > 0 && size > 0 && f.isFile() && f.lastModified() == time && f.length() == size;
    }

    static File dir(Context c) { return new File(c.getFilesDir(), "attempts"); }
    static String code(String name) { return name.substring(PREFIX.length(), PREFIX.length() + 8); }

    /** 预编译：扫描时每份已打印纸单都会校验一次任务号，不能每次重新编译正则。 */
    private static final java.util.regex.Pattern NAME_PATTERN = java.util.regex.Pattern.compile(
            "知微-[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}\\.pdf");

    static boolean validName(String name) {
        return name != null && NAME_PATTERN.matcher(name).matches();
    }

    static String digest(File f) throws Exception {
        return PrintDigest.sha256(f);
    }

    // 准备阶段失败只留下可清理的临时文件，禁止发送残缺文档。
    static Job prepare(Context c, List<Paper> papers, PrintPack pack, boolean system, int copies,
                       boolean singlePageTwo, PdfMerger.Progress progress) throws Exception {
        // 打印包已经是知微按份数排好的成品，原样出纸，不再重复放大。
        int requested = pack != null ? 1 : Math.max(1, Math.min(copies, PdfMerger.MAX_COPIES));
        // 看板件配送单固定 1 份；排序单按设置重复，单页排序单开启时至少 2 份。
        int effective = 1;
        for (Paper p : papers) {
            effective = Math.max(effective, pack != null ? 1 : p.copiesFor(requested, singlePageTwo));
        }
        Job job = new Job(system, effective);
        if (!dir(c).isDirectory() && !dir(c).mkdirs()) throw new IOException("无法建立任务目录");
        File out = job.file(c);
        try {
            List<File> inputs = new ArrayList<>();
            List<Integer> perInput = new ArrayList<>();
            List<String> doors = new ArrayList<>();
            HashSet<String> seen = new HashSet<>();
            for (Paper p : papers) {
                if (!seen.add(p.name)) throw new IOException("存在同名纸单，请先核对目录");
            }
            // 源文件指纹按份并行计算：多份合并时 4 个线程同时读盘做 SHA-256，结果顺序不变。
            String[] hashes = new String[papers.size()];
            if (papers.size() > 6) {
                final java.util.concurrent.ExecutorService hashPool =
                        java.util.concurrent.Executors.newFixedThreadPool(
                                Math.min(4, Math.max(2,
                                        Runtime.getRuntime().availableProcessors() >> 1)), r -> {
                                    Thread t = new Thread(r, "pdf-hash");
                                    t.setDaemon(true);
                                    return t;
                                });
                List<java.util.concurrent.Future<String>> futures = new ArrayList<>();
                try {
                    for (Paper p : papers) futures.add(hashPool.submit(() -> digest(p.file)));
                    for (int i = 0; i < papers.size(); i++) {
                        try {
                            hashes[i] = futures.get(i).get();
                        } catch (java.util.concurrent.ExecutionException wrapped) {
                            Throwable cause = wrapped.getCause();
                            if (cause instanceof Exception) throw (Exception) cause;
                            throw new IOException(String.valueOf(cause));
                        }
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException("准备打印被中断");
                } finally {
                    hashPool.shutdownNow();
                }
            } else {
                for (int i = 0; i < papers.size(); i++) hashes[i] = digest(papers.get(i).file);
            }
            for (int i = 0; i < papers.size(); i++) {
                Paper p = papers.get(i);
                job.items.add(new Item(p, hashes[i]));
                inputs.add(p.file);
                perInput.add(pack != null ? 1 : p.copiesFor(requested, singlePageTwo));
                doors.add(pack != null ? null
                        : DoorWatermark.doorLabel(p.part, p.isDelivery()));
            }
            int expected;
            boolean repaired = false;
            if (pack != null) {
                job.pack = pack.name;
                job.packTime = pack.mtime;
                job.packSize = pack.size;
                if (!matches(pack.file, pack.mtime, pack.size)) throw new IOException("打印包已变化");
                java.nio.file.Files.copy(pack.file.toPath(), out.toPath());
                expected = pack.pages;
            } else if (inputs.size() == 1 && perInput.get(0) == 1) {
                byte[] raw = java.nio.file.Files.readAllBytes(inputs.get(0).toPath());
                byte[] fixed = PdfMerger.repairDelivery(raw, papers.get(0).name);
                String door = doors.get(0);
                if (door != null) fixed = PdfMerger.applyWatermark(fixed, door);
                if (fixed != raw) {
                    java.nio.file.Files.write(out.toPath(), fixed);
                    repaired = true;
                } else {
                    java.nio.file.Files.copy(inputs.get(0).toPath(), out.toPath());
                }
                expected = 0;
            } else {
                expected = PdfMerger.merge(inputs, perInput, doors, out, progress).pages;
            }
            if (expected > 0) {
                // 合并与打印包在生成/解析时已核对页数，不再为了数页重新打开一次 PdfRenderer。
                job.pages = expected;
            } else {
                try (ParcelFileDescriptor fd = ParcelFileDescriptor.open(out,
                        ParcelFileDescriptor.MODE_READ_ONLY);
                     PdfRenderer pdf = new PdfRenderer(fd)) {
                    job.pages = pdf.getPageCount();
                }
                if (job.pages <= 0) {
                    throw new IOException("PDF 与清单页数不符");
                }
            }
            job.hash = digest(out);
            if (pack == null && inputs.size() == 1 && perInput.get(0) == 1 && !repaired
                    && !job.hash.equals(job.items.get(0).hash)) {
                throw new IOException("纸单在复制时变化");
            }
            checkSources(job);
            return job;
        } catch (Exception error) {
            out.delete();
            throw error;
        }
    }

    static void checkSources(Job job) throws Exception {
        // 源文件的内容指纹在任务开始时已整份读算；这里只核对元数据，避免把全部输入再哈希一遍。
        for (Item item : job.items) {
            if (!matches(item.file(), item.mtime, item.size)) {
                throw new IOException("纸单在准备时变化，请重新扫描");
            }
        }
        if (!job.pack.isEmpty() && !matches(job.packFile(), job.packTime, job.packSize)) {
            throw new IOException("打印包已变化");
        }
    }

    static Job retry(Context c, Job old, boolean system) throws Exception {
        checkSources(old);
        if (!old.hash.equals(digest(old.file(c)))) throw new IOException("快照已变化");
        Job job = new Job(system, old.copies);
        job.items.addAll(old.items);
        job.pack = old.pack;
        job.packTime = old.packTime;
        job.packSize = old.packSize;
        job.pages = old.pages;
        job.hash = old.hash;
        try {
            byte[] raw = java.nio.file.Files.readAllBytes(old.file(c).toPath());
            String hint = old.items.size() == 1 ? old.items.get(0).name : "";
            byte[] fixed = PdfMerger.repairDelivery(raw, hint);
            java.nio.file.Files.write(job.file(c).toPath(), fixed);
            job.hash = digest(job.file(c));
            return job;
        } catch (Exception error) {
            job.file(c).delete();
            throw error;
        }
    }

    static synchronized void save(Context c, Job job) throws Exception {
        AtomicFile f = new AtomicFile(job.manifest(c));
        byte[] bytes = job.json().toString().getBytes(StandardCharsets.UTF_8);
        FileOutputStream out = f.startWrite();
        try {
            out.write(bytes);
            f.finishWrite(out);
        } catch (Exception e) {
            f.failWrite(out);
            throw e;
        }
        if (!java.util.Arrays.equals(bytes, f.readFully())) throw new IOException("任务写入失败");
    }

    static synchronized void remove(Context c, Job job) {
        new AtomicFile(job.manifest(c)).delete();
        job.file(c).delete();
    }

    static synchronized List<Job> pending(Context c) {
        List<Job> result = new ArrayList<>();
        File[] files = dir(c).listFiles();
        if (files == null) return result;
        long now = System.currentTimeMillis();
        for (File f : files) {
            String name = f.getName();
            if (validName(name) && !new File(dir(c), name + ".json").exists()
                    && now - f.lastModified() > 3600_000L) f.delete();
            if (!name.endsWith(".pdf.json")) continue;
            try {
                Job j = new Job(new JSONObject(new String(new AtomicFile(f).readFully(),
                        StandardCharsets.UTF_8)));
                if (!f.equals(j.manifest(c))) continue;
                if (now - j.createdAt > KEEP) remove(c, j);
                else result.add(j);
            } catch (Exception error) {
                android.util.Log.w("ZhimeiPrint", "无法恢复任务清单");
                if (now - f.lastModified() > KEEP) f.delete();
            }
        }
        result.sort((a, b) -> Long.compare(b.createdAt, a.createdAt));
        return result;
    }
}
