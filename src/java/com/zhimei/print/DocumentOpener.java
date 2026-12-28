package com.zhimei.print;

import android.app.Activity;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.net.Uri;

import java.util.List;

/**
 * 用系统「文档」应用打开纸单 PDF。
 *
 * <p>优先命中系统文档阅读器（ColorOS 的 OPPO 文档 / AOSP DocumentsUI），把只读
 * {@code content://} 临时授权交给对方；没有文档阅读器时退回系统选择器。永远不把
 * 共享目录的文件路径直接交给外部应用。</p>
 */
final class DocumentOpener {
    /** 系统「文档」应用的常见包名，按优先级排列。 */
    private static final String[] DOCUMENT_READERS = {
            "andes.oplus.documentsreader",
            "com.oplus.documentsreader",
            "com.coloros.documentsreader",
            "com.google.android.documentsui",
            "com.android.documentsui",
    };

    private DocumentOpener() {}

    static boolean documentsAvailable(Context context) {
        return preferredPackage(context) != null;
    }

    static String label(Context context) {
        return documentsAvailable(context) ? "用「文档」打开" : "用其他应用打开";
    }

    static boolean open(Activity activity, Paper paper) {
        if (activity == null || paper == null) return false;
        Uri uri = PaperProvider.uriForPaper(paper);
        Intent view = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/pdf")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        // ClipData 让临时读授权随 Intent 一起传递（Android 5+ 对 data URI 已默认携带，
        // 这里显式声明，避免部分 ROM 只检查 ClipData）。
        view.setClipData(ClipData.newUri(activity.getContentResolver(), paper.name, uri));
        String preferred = preferredPackage(activity);
        try {
            if (preferred != null) {
                view.setPackage(preferred);
                activity.startActivity(view);
            } else {
                activity.startActivity(Intent.createChooser(view, "用其他应用打开"));
            }
            return true;
        } catch (Exception error) {
            return false;
        }
    }

    private static String preferredPackage(Context context) {
        try {
            Intent probe = new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(Uri.parse("content://" + PaperProvider.AUTHORITY
                            + "/paper/根目录/probe.pdf"), "application/pdf");
            List<ResolveInfo> handlers = context.getPackageManager()
                    .queryIntentActivities(probe, 0);
            for (String pkg : DOCUMENT_READERS) {
                for (ResolveInfo info : handlers) {
                    if (info.activityInfo != null && pkg.equals(info.activityInfo.packageName)
                            && info.activityInfo.enabled && info.activityInfo.exported) {
                        return pkg;
                    }
                }
            }
        } catch (Exception ignored) {
            // 查询失败时退回系统选择器。
        }
        return null;
    }
}
