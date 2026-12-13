package com.zhimei.print;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.Process;

import java.io.File;
import java.text.Normalizer;
import java.util.HashMap;
import java.util.Map;
import java.util.Locale;

/**
 * 华为打印服务的出纸账本。只读 cv81.db 的 PRINT_RECORD_FILE_ENTITY(NAME, TIME)；
 * 不写、不猜。root 把数据库连同 journal 复制到 App 缓存后再用系统 SQLite 打开，
 * 避免在 Huawei 正在写的时候直接锁它的库。
 */
final class PrintRecords {
    private static final String DB_PATH =
            "/data/data/com.huawei.smarthome/databases/cv81.db";

    private PrintRecords() {}

    static Index read(Context context, long sinceMillis) throws Exception {
        if (!RootShell.available(context)) {
            throw new IllegalStateException("没有 root 权限，读不到华为打印记录");
        }
        File cache = new File(context.getCacheDir(), "print-records");
        if (!cache.isDirectory() && !cache.mkdirs()) {
            throw new IllegalStateException("无法创建打印记录缓存目录");
        }
        File db = new File(cache, "cv81.db");
        Exception last = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            copyDatabase(context, db);
            try {
                return query(db, sinceMillis);
            } catch (Exception error) {
                last = error;
                // 华为可能刚好在换 journal；等一下再复制一次。
                try {
                    Thread.sleep(180);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        throw last == null ? new IllegalStateException("读取 cv81.db 失败") : last;
    }

    private static void copyDatabase(Context context, File target) throws Exception {
        File cache = target.getParentFile();
        // 上一次的 journal/wal 不能带到这次；删除失败也无妨，复制会覆盖。
        delete(new File(cache, "cv81.db"));
        delete(new File(cache, "cv81.db-journal"));
        delete(new File(cache, "cv81.db-wal"));
        delete(new File(cache, "cv81.db-shm"));
        int uid = Process.myUid();
        String dest = target.getAbsolutePath();
        String command = "PATH=/system/bin:/system/xbin; "
                + "cp -f " + DB_PATH + " " + dest + " 2>/dev/null; "
                + "cp -f " + DB_PATH + "-journal " + dest + "-journal 2>/dev/null; "
                + "cp -f " + DB_PATH + "-wal " + dest + "-wal 2>/dev/null; "
                + "cp -f " + DB_PATH + "-shm " + dest + "-shm 2>/dev/null; "
                + "chown " + uid + ":" + uid + " " + dest + "* 2>/dev/null; "
                + "chmod 600 " + dest + "* 2>/dev/null; true";
        RootShell.run(command, 8, true);
        if (!target.isFile() || target.length() < 1024) {
            throw new IllegalStateException("复制 cv81.db 失败，请确认智慧生活仍安装并授予 root");
        }
    }

    private static void delete(File file) {
        if (file.exists()) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }

    private static Index query(File db, long sinceMillis) {
        SQLiteDatabase database = SQLiteDatabase.openDatabase(
                db.getAbsolutePath(), null, SQLiteDatabase.OPEN_READONLY);
        try {
            String[] args = {String.valueOf(Math.max(0, sinceMillis))};
            try (Cursor cursor = database.rawQuery(
                    "SELECT NAME, TIME FROM PRINT_RECORD_FILE_ENTITY "
                            + "WHERE TIME >= ? ORDER BY TIME DESC LIMIT 2000", args)) {
                Index out = new Index();
                while (cursor.moveToNext()) {
                    String name = cursor.getString(0);
                    long time = cursor.getLong(1);
                    if (time > 0 && time < 100_000_000_000L) {
                        time *= 1000; // 兼容可能按秒落库的旧固件
                    }
                    out.add(name, time);
                }
                return out;
            }
        } catch (Exception error) {
            // 表还没建（从未打印过）不是故障；打开失败才是。
            String message = error.getMessage() == null ? "" : error.getMessage();
            if (message.toLowerCase(Locale.ROOT).contains("no such table")) {
                return new Index();
            }
            throw error;
        } finally {
            database.close();
        }
    }

    /** 同名记录只需要最新一次。它若早于版本时间，旧记录也都不能命中。 */
    static final class Index {
        private final Map<String, Record> latest = new HashMap<>();
        private int rows;

        void add(String name, long time) {
            rows++;
            String key = normalize(name);
            if (key.isEmpty()) {
                return;
            }
            Record previous = latest.get(key);
            if (previous == null || previous.time < time) {
                latest.put(key, new Record(time));
            }
        }

        int size() {
            return rows;
        }

        Record find(String filename, long fileMtime) {
            Record record = latest.get(normalize(filename));
            return record != null && record.time >= fileMtime - 5_000 ? record : null;
        }
    }

    private static String normalize(String value) {
        if (value == null) {
            return "";
        }
        String text = Normalizer.normalize(value, Normalizer.Form.NFC).trim();
        int slash = Math.max(text.lastIndexOf('/'), text.lastIndexOf('\\'));
        return (slash >= 0 ? text.substring(slash + 1) : text).toLowerCase(Locale.ROOT);
    }

    static final class Record {
        final long time;

        Record(long time) {
            this.time = time;
        }
    }
}
