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
import java.util.Locale;

/**
 * 只读 PDF 出口：
 * <ul>
 *   <li>{@code attempt/<任务名>}：私有打印快照，临时授权给华为打印预览；</li>
 *   <li>{@code paper/<月份>/<文件名>}：共享目录里的原纸单，授权给系统「文档」应用打开。</li>
 * </ul>
 * 两条路径都只允许读取已知目录里的 PDF，调用方不能借此读取其它文件。
 */
public final class PaperProvider extends ContentProvider {
    static final String AUTHORITY = "com.zhimei.print.paper";
    private static final String[] COLUMNS = {
            OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE
    };

    static Uri uriFor(PrintJobs.Job job) {
        return new Uri.Builder().scheme("content").authority(AUTHORITY)
                .appendPath("attempt").appendPath(job.name).build();
    }

    static Uri uriForPaper(Paper paper) {
        return new Uri.Builder().scheme("content").authority(AUTHORITY)
                .appendPath("paper").appendPath(paper.month).appendPath(paper.name).build();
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
        Resolved resolved = resolve(uri);
        String[] columns = projection == null ? COLUMNS : projection;
        MatrixCursor cursor = new MatrixCursor(columns, 1);
        Object[] row = new Object[columns.length];
        for (int index = 0; index < columns.length; index++) {
            if (OpenableColumns.DISPLAY_NAME.equals(columns[index])) {
                row[index] = resolved.displayName;
            } else if (OpenableColumns.SIZE.equals(columns[index])) {
                row[index] = resolved.file.length();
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
        Resolved resolved = resolve(uri);
        if (!resolved.file.isFile()) {
            throw new FileNotFoundException(resolved.file.getAbsolutePath());
        }
        return ParcelFileDescriptor.open(resolved.file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    private static final class Resolved {
        final File file;
        final String displayName;

        Resolved(File file, String displayName) {
            this.file = file;
            this.displayName = displayName;
        }
    }

    private Resolved resolve(Uri uri) {
        if (getContext() == null) throw new IllegalArgumentException("没有上下文");
        List<String> segments = uri.getPathSegments();
        if (segments.size() == 2 && "attempt".equals(segments.get(0))) {
            String name = segments.get(1);
            if (!PrintJobs.validName(name)) throw new IllegalArgumentException("任务路径无效");
            File file = new File(PrintJobs.dir(getContext()), name);
            if (!file.isFile()) throw new IllegalArgumentException("快照不存在");
            return new Resolved(file, name);
        }
        if (segments.size() == 3 && "paper".equals(segments.get(0))) {
            String month = segments.get(1);
            String name = segments.get(2);
            if (!validMonth(month) || !validPaperName(name)) {
                throw new IllegalArgumentException("纸单路径无效");
            }
            File root = PaperStore.root();
            File original = PdfSource.original(root, month, name);
            try {
                String rootPath = root.getCanonicalPath();
                String path = original.getCanonicalPath();
                if (!path.startsWith(rootPath + File.separator)) {
                    throw new IllegalArgumentException("纸单不在纸单目录内");
                }
            } catch (java.io.IOException error) {
                throw new IllegalArgumentException("纸单路径无效");
            }
            if (!original.isFile()) throw new IllegalArgumentException("纸单不存在");
            return new Resolved(PdfSource.readable(getContext(), root, month, name), name);
        }
        throw new IllegalArgumentException("未知路径");
    }

    private static boolean validMonth(String month) {
        if ("根目录".equals(month)) return true;
        if (month == null || month.isEmpty() || month.length() > 64
                || month.startsWith(".") || month.equals(PrintPack.DIR_NAME)) return false;
        return month.indexOf('/') < 0 && month.indexOf('\\') < 0 && !month.contains("..")
                && month.indexOf('\0') < 0;
    }

    private static boolean validPaperName(String name) {
        if (name == null || name.isEmpty() || name.length() > 255
                || name.startsWith(".") || name.contains("/") || name.contains("\\")
                || name.contains("..") || name.indexOf('\0') >= 0) return false;
        return name.toLowerCase(Locale.ROOT).endsWith(".pdf");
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
