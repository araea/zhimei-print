package com.zhimei.print;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 合并打印任务的持久账本。
 *
 * <p>任务只在 App 私有目录里存一份合并后的 PDF；华为打印记录仍然用文件名
 * 认单。App 被杀掉、重启或隔一段时间再回来时，只要 {@code cv81.db} 里出现这个
 * 文件名，就能把任务里的每一份原始纸单一起记为已打印，不会只记一份或漏记。</p>
 *
 * <p>任务最多保留 48 小时；合并缓存目录里的孤儿文件会被清掉，不会无限增长。</p>
 */
final class MergeJobs {
    static final String DIR_NAME = "merged";
    private static final String MANIFEST = "merge-jobs.json";
    private static final int VERSION = 1;
    private static final long KEEP_MS = 48L * 3600_000L;
    private static final int MAX_JOBS = 20;
    private static final Object LOCK = new Object();

    private MergeJobs() {}

    static final class Item {
        final String name;
        final String month;
        final String order;
        final String kind;
        final long mtime;
        final long size;

        Item(Paper paper) {
            this.name = paper.name;
            this.month = paper.month;
            this.order = paper.order();
            this.kind = paper.label;
            this.mtime = paper.mtime;
            this.size = paper.size;
        }

        Item(String name, String month, String order, String kind, long mtime, long size) {
            this.name = name;
            this.month = month;
            this.order = order;
            this.kind = kind;
            this.mtime = mtime;
            this.size = size;
        }

        JSONObject json() {
            JSONObject out = new JSONObject();
            try {
                out.put("name", name);
                out.put("month", month);
                out.put("order", order);
                out.put("kind", kind);
                out.put("mtime", mtime);
                out.put("size", size);
            } catch (Exception ignored) {
                // 固定键，不会失败。
            }
            return out;
        }

        static Item from(JSONObject json) {
            if (json == null) {
                return null;
            }
            String name = json.optString("name", "");
            if (name.isEmpty() || name.contains("/") || name.contains("\\")) {
                return null;
            }
            return new Item(name, json.optString("month", ""),
                    json.optString("order", ""), json.optString("kind", ""),
                    json.optLong("mtime", 0), json.optLong("size", 0));
        }
    }

    static final class Job {
        final String name;
        final long createdAt;
        int pages;
        final List<Item> items;

        Job(String name, long createdAt, int pages, List<Item> items) {
            this.name = name;
            this.createdAt = createdAt;
            this.pages = pages;
            this.items = items;
        }

        File file(Context context) {
            return new File(dir(context), name);
        }

        int count() {
            return items.size();
        }

        JSONObject json() {
            JSONObject out = new JSONObject();
            JSONArray array = new JSONArray();
            for (Item item : items) {
                array.put(item.json());
            }
            try {
                out.put("name", name);
                out.put("created", createdAt);
                out.put("pages", pages);
                out.put("items", array);
            } catch (Exception ignored) {
                // 固定键，不会失败。
            }
            return out;
        }

        static Job from(JSONObject json) {
            if (json == null) {
                return null;
            }
            String name = json.optString("name", "");
            if (!validName(name)) {
                return null;
            }
            JSONArray array = json.optJSONArray("items");
            if (array == null || array.length() < 2) {
                return null;
            }
            List<Item> items = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            for (int i = 0; i < array.length(); i++) {
                Item item = Item.from(array.optJSONObject(i));
                if (item != null && seen.add(item.name)) {
                    items.add(item);
                }
            }
            if (items.size() < 2) {
                return null;
            }
            return new Job(name, json.optLong("created", 0),
                    json.optInt("pages", 0), items);
        }
    }

    static File dir(Context context) {
        File dir = new File(context.getFilesDir(), DIR_NAME);
        if (!dir.isDirectory() && !dir.mkdirs()) {
            // 调用方会在写文件时拿到明确错误；这里仍返回路径。
            return dir;
        }
        return dir;
    }

    private static File manifest(Context context) {
        return new File(context.getFilesDir(), MANIFEST);
    }

    static boolean validName(String name) {
        return name != null && name.startsWith("知微合并-") && name.endsWith(".pdf")
                && name.length() <= 120 && !name.contains("/") && !name.contains("\\")
                && !name.contains("..") && !name.startsWith(".");
    }

    /** 从磁盘读任务；损坏时返回空表，不影响纸单扫描与打印。 */
    static List<Job> load(Context context) {
        synchronized (LOCK) {
            File file = manifest(context);
            if (!file.isFile()) {
                return new ArrayList<>();
            }
            try (FileInputStream in = new FileInputStream(file)) {
                byte[] raw = new byte[(int) Math.min(file.length(), 4L * 1024 * 1024)];
                int offset = 0;
                while (offset < raw.length) {
                    int count = in.read(raw, offset, raw.length - offset);
                    if (count < 0) {
                        break;
                    }
                    offset += count;
                }
                JSONObject root = new JSONObject(new String(raw, 0, offset,
                        StandardCharsets.UTF_8));
                if (root.optInt("version", 0) != VERSION) {
                    return new ArrayList<>();
                }
                JSONArray array = root.optJSONArray("jobs");
                if (array == null) {
                    return new ArrayList<>();
                }
                List<Job> jobs = new ArrayList<>();
                Set<String> names = new HashSet<>();
                for (int i = 0; i < array.length(); i++) {
                    Job job = Job.from(array.optJSONObject(i));
                    if (job != null && names.add(job.name)) {
                        jobs.add(job);
                    }
                }
                jobs.sort((left, right) -> Long.compare(right.createdAt, left.createdAt));
                return jobs;
            } catch (Exception error) {
                return new ArrayList<>();
            }
        }
    }

    /** 生成任务名并返回尚未落盘的任务；合并成功后再 {@link #add}。 */
    static Job newJob(Context context, List<Paper> papers) {
        synchronized (LOCK) {
            SimpleDateFormat clock = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.CHINA);
            clock.setTimeZone(java.util.TimeZone.getTimeZone("Asia/Shanghai"));
            String stamp = clock.format(new Date());
            String base = "知微合并-" + papers.size() + "份-" + stamp;
            File dir = dir(context);
            Set<String> used = new HashSet<>();
            for (Job job : load(context)) {
                used.add(job.name);
            }
            String name = base + ".pdf";
            int suffix = 2;
            while (used.contains(name) || new File(dir, name).exists()) {
                name = base + "-" + suffix + ".pdf";
                suffix++;
            }
            List<Item> items = new ArrayList<>();
            for (Paper paper : papers) {
                items.add(new Item(paper));
            }
            return new Job(name, System.currentTimeMillis(), 0, items);
        }
    }

    static void add(Context context, Job job) throws Exception {
        synchronized (LOCK) {
            List<Job> jobs = load(context);
            jobs.removeIf(existing -> existing.name.equals(job.name));
            jobs.add(0, job);
            jobs.sort((left, right) -> Long.compare(right.createdAt, left.createdAt));
            while (jobs.size() > MAX_JOBS) {
                Job removed = jobs.remove(jobs.size() - 1);
                PaperStore.unpinItems(context, removed.items);
                delete(removed.file(context));
            }
            if (!save(context, jobs)) {
                throw new IllegalStateException("合并任务写不进去");
            }
        }
    }

    static void remove(Context context, Job job) {
        synchronized (LOCK) {
            List<Job> jobs = load(context);
            jobs.removeIf(existing -> existing.name.equals(job.name));
            // 账本没写成功时保留文件：下次还能凭账本补核对，不能先删证据。
            if (save(context, jobs)) {
                delete(job.file(context));
            }
        }
    }

    static void removeByName(Context context, String name) {
        synchronized (LOCK) {
            List<Job> jobs = load(context);
            jobs.removeIf(existing -> existing.name.equals(name));
            if (save(context, jobs) && validName(name)) {
                delete(new File(dir(context), name));
            }
        }
    }

    /** 清理过期任务与没人引用的合并文件；返回清理后的任务表。 */
    static List<Job> cleanup(Context context) {
        synchronized (LOCK) {
            List<Job> jobs = load(context);
            long now = System.currentTimeMillis();
            List<Job> keep = new ArrayList<>();
            boolean changed = false;
            for (Job job : jobs) {
                if (job.createdAt <= 0 || now - job.createdAt > KEEP_MS) {
                    PaperStore.unpinItems(context, job.items);
                    delete(job.file(context));
                    changed = true;
                } else {
                    keep.add(job);
                }
            }
            while (keep.size() > MAX_JOBS) {
                Job removed = keep.remove(keep.size() - 1);
                PaperStore.unpinItems(context, removed.items);
                delete(removed.file(context));
                changed = true;
            }
            Set<String> names = new HashSet<>();
            for (Job job : keep) {
                names.add(job.name);
            }
            File[] files = dir(context).listFiles();
            if (files != null) {
                for (File file : files) {
                    if (!file.isFile() || names.contains(file.getName())) {
                        continue;
                    }
                    // 没有账本引用的文件只可能是上次进程被杀、合并失败或写盘
                    // 中途留下的 .tmp；一小时后再清，避免和正在进行的合并抢。
                    if (file.getName().startsWith("知微合并-")
                            && now - file.lastModified() > 3600_000L) {
                        delete(file);
                        changed = true;
                    }
                }
            }
            if (changed) {
                save(context, keep);
            }
            return keep;
        }
    }

    static long cacheBytes(Context context) {
        File[] files = dir(context).listFiles();
        long total = 0;
        if (files != null) {
            for (File file : files) {
                if (file.isFile()) {
                    total += file.length();
                }
            }
        }
        return total;
    }

    static void clearAll(Context context) {
        synchronized (LOCK) {
            for (Job job : load(context)) {
                PaperStore.unpinItems(context, job.items);
            }
            File[] files = dir(context).listFiles();
            if (files != null) {
                for (File file : files) {
                    if (file.isFile()) {
                        delete(file);
                    }
                }
            }
            save(context, Collections.emptyList());
        }
    }

    private static boolean save(Context context, List<Job> jobs) {
        JSONObject root = new JSONObject();
        JSONArray array = new JSONArray();
        for (Job job : jobs) {
            array.put(job.json());
        }
        try {
            root.put("version", VERSION);
            root.put("jobs", array);
            root.put("updated_at", System.currentTimeMillis());
        } catch (Exception ignored) {
            // 固定键，不会失败。
        }
        File target = manifest(context);
        File temporary = new File(target.getParentFile(), MANIFEST + ".tmp-"
                + Long.toHexString(System.nanoTime()));
        try {
            byte[] raw = root.toString(2).getBytes(StandardCharsets.UTF_8);
            try (FileOutputStream out = new FileOutputStream(temporary)) {
                out.write(raw);
                out.getFD().sync();
            }
            if (!temporary.renameTo(target)) {
                if (!target.delete() || !temporary.renameTo(target)) {
                    //noinspection ResultOfMethodCallIgnored
                    temporary.delete();
                    return false;
                }
            }
            return true;
        } catch (Exception error) {
            //noinspection ResultOfMethodCallIgnored
            temporary.delete();
            return false;
        }
    }

    private static void delete(File file) {
        if (file != null && file.exists()) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }
}
