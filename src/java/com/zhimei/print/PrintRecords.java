package com.zhimei.print;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.Process;

import java.io.File;

/** 只取当前 UUID 的历史线索。没有设备、页范围或完成状态，不能作为出纸凭证。 */
final class PrintRecords {
    private static final String DB_PATH =
            "/data/data/com.huawei.smarthome/databases/cv81.db";

    private PrintRecords() {}

    static synchronized long hint(Context context, PrintJobs.Job job) throws Exception {
        if (!RootShell.available(context)) {
            throw new IllegalStateException("没有 root 权限，读不到华为打印记录");
        }
        File cache = new File(context.getCacheDir(), "print-records");
        if (!cache.isDirectory() && !cache.mkdirs()) {
            throw new IllegalStateException("无法创建打印记录缓存目录");
        }
        File db = new File(cache, "cv81.db");
        try {
            copyDatabase(db);
            try (SQLiteDatabase database = SQLiteDatabase.openDatabase(
                    db.getAbsolutePath(), null, SQLiteDatabase.OPEN_READONLY);
                 Cursor rows = database.rawQuery("SELECT TIME FROM PRINT_RECORD_FILE_ENTITY "
                         + "WHERE NAME = ? AND TIME >= ? AND TIME <= ? LIMIT 2",
                         new String[]{job.name, String.valueOf(job.createdAt),
                                 String.valueOf(System.currentTimeMillis())})) {
                return rows.getCount() == 1 && rows.moveToFirst() ? rows.getLong(0) : 0;
            }
        } finally {
            SQLiteDatabase.deleteDatabase(db);
        }
    }

    private static void copyDatabase(File target) throws Exception {
        File cache = target.getParentFile();
        // 不混用前一次查询的 journal/wal。
        delete(new File(cache, "cv81.db"));
        delete(new File(cache, "cv81.db-journal"));
        delete(new File(cache, "cv81.db-wal"));
        delete(new File(cache, "cv81.db-shm"));
        int uid = Process.myUid();
        String dest = target.getAbsolutePath();
        String command = "PATH=/system/bin:/system/xbin; "
                + "cp -f " + DB_PATH + " " + dest + " 2>/dev/null || exit 1; "
                + "cp -f " + DB_PATH + "-journal " + dest + "-journal 2>/dev/null; "
                + "cp -f " + DB_PATH + "-wal " + dest + "-wal 2>/dev/null; "
                + "cp -f " + DB_PATH + "-shm " + dest + "-shm 2>/dev/null; "
                + "chown " + uid + ":" + uid + " " + dest + "* 2>/dev/null; "
                + "chmod 600 " + dest + "* 2>/dev/null; true";
        if (RootShell.run(command, 8, true).code != 0 || !target.isFile() || target.length() < 1024) {
            throw new IllegalStateException("复制 cv81.db 失败，请确认智慧生活仍安装并授予 root");
        }
    }

    private static void delete(File file) {
        if (file.exists() && !file.delete()) {
            throw new IllegalStateException("无法清理历史缓存");
        }
    }

}
