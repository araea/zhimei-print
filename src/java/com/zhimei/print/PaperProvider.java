package com.zhimei.print;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;
import java.util.List;

/**
 * 只读 ContentProvider：把 知微纸单 下的一份 PDF 以 content:// 交给华为打印预览。
 * 路径只允许 `<月目录>/<文件名>` 两层，规范化后必须仍在纸单根目录内。
 */
public final class PaperProvider extends ContentProvider {
    static final String AUTHORITY = "com.zhimei.print.paper";
    private static final String[] COLUMNS = {
            OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE
    };

    static Uri uriFor(Paper paper) {
        Uri.Builder builder = new Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .appendPath("paper");
        // 根目录下手工放的 PDF 没有月份目录；provider 也接受 paper/<名字>。
        if (!"根目录".equals(paper.month)) {
            builder.appendPath(paper.month);
        }
        return builder.appendPath(paper.name).build();
    }

    /** 合并任务只暴露 App 私有缓存里的那一份 PDF，路径里带任务名。 */
    static Uri uriFor(MergeJobs.Job job) {
        return new Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .appendPath("merged")
                .appendPath(job.name)
                .build();
    }

    /** 知微生成的打印包在共享目录的 `打印包/` 下，只读暴露给华为预览。 */
    static Uri uriFor(PrintPack pack) {
        return new Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .appendPath("pack")
                .appendPath(pack.name)
                .build();
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public String getType(Uri uri) {
        return "application/pdf";
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        File file = resolve(uri);
        String[] columns = projection == null ? COLUMNS : projection;
        MatrixCursor cursor = new MatrixCursor(columns, 1);
        Object[] row = new Object[columns.length];
        for (int index = 0; index < columns.length; index++) {
            if (OpenableColumns.DISPLAY_NAME.equals(columns[index])) {
                row[index] = file.getName();
            } else if (OpenableColumns.SIZE.equals(columns[index])) {
                row[index] = file.length();
            } else {
                row[index] = null;
            }
        }
        cursor.addRow(row);
        return cursor;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) {
            throw new FileNotFoundException("纸单是只读的");
        }
        File file = resolve(uri);
        if (!file.isFile()) {
            throw new FileNotFoundException(file.getAbsolutePath());
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    private File resolve(Uri uri) {
        List<String> segments = uri.getPathSegments();
        if (segments.isEmpty()) {
            throw new IllegalArgumentException("纸单路径无效");
        }
        if ("merged".equals(segments.get(0))) {
            return resolveMerged(uri, segments);
        }
        if ("pack".equals(segments.get(0))) {
            return resolvePack(uri, segments);
        }
        if (!"paper".equals(segments.get(0))
                || (segments.size() != 2 && segments.size() != 3)) {
            throw new IllegalArgumentException("纸单路径无效");
        }
        String month = segments.size() == 3 ? segments.get(1) : null;
        String name = segments.get(segments.size() - 1);
        if ((month != null && !month.matches("\\d{4}-\\d{2}"))
                || name.contains("/") || name.contains("\\")
                || name.startsWith(".")
                || !name.toLowerCase(java.util.Locale.ROOT).endsWith(".pdf")) {
            throw new IllegalArgumentException("纸单路径无效");
        }
        try {
            File root = PaperStore.root().getCanonicalFile();
            File file = (month == null ? new File(root, name)
                    : new File(new File(root, month), name)).getCanonicalFile();
            if (!file.toPath().startsWith(root.toPath()) || !file.isFile()) {
                throw new IllegalArgumentException("纸单不在目录内");
            }
            return file;
        } catch (IllegalArgumentException error) {
            throw error;
        } catch (Exception error) {
            throw new IllegalArgumentException("纸单路径读不到", error);
        }
    }

    private File resolvePack(Uri uri, List<String> segments) {
        if (segments.size() != 2) {
            throw new IllegalArgumentException("打印包路径无效");
        }
        String name = segments.get(1);
        if (!PrintPack.validName(name)) {
            throw new IllegalArgumentException("打印包路径无效");
        }
        try {
            File root = PaperStore.root().getCanonicalFile();
            File dir = new File(root, PrintPack.DIR_NAME).getCanonicalFile();
            File file = new File(dir, name).getCanonicalFile();
            if (!file.toPath().startsWith(dir.toPath()) || !file.isFile()) {
                throw new IllegalArgumentException("打印包不在目录内");
            }
            return file;
        } catch (IllegalArgumentException error) {
            throw error;
        } catch (Exception error) {
            throw new IllegalArgumentException("打印包读不到", error);
        }
    }

    private File resolveMerged(Uri uri, List<String> segments) {
        if (segments.size() != 2) {
            throw new IllegalArgumentException("合并路径无效");
        }
        String name = segments.get(1);
        if (!MergeJobs.validName(name)) {
            throw new IllegalArgumentException("合并路径无效");
        }
        android.content.Context context = getContext();
        if (context == null) {
            throw new IllegalArgumentException("合并纸单上下文不可用");
        }
        try {
            File dir = MergeJobs.dir(context).getCanonicalFile();
            File file = new File(dir, name).getCanonicalFile();
            if (!file.toPath().startsWith(dir.toPath()) || !file.isFile()) {
                throw new IllegalArgumentException("合并纸单不在缓存内");
            }
            return file;
        } catch (IllegalArgumentException error) {
            throw error;
        } catch (Exception error) {
            throw new IllegalArgumentException("合并纸单读不到", error);
        }
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("纸单只读");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("纸单只读");
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("纸单只读");
    }
}
