package com.zhimei.print;

import android.app.Activity;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.print.PageRange;
import android.print.PrintAttributes;
import android.print.PrintDocumentAdapter;
import android.print.PrintDocumentInfo;
import android.print.PrintJob;
import android.print.PrintManager;

import java.io.File;
import java.io.FileInputStream;
import java.io.OutputStream;

/** 将原始 PDF 交给系统打印服务，用户在系统界面选设备。 */
final class SystemPrint extends PrintDocumentAdapter {
    private final File pdf;
    private final PrintDocumentInfo info;
    private final Runnable finished;

    static void launch(Activity activity, PrintJobs.Job job, Runnable finished) {
        PrintManager manager = activity.getSystemService(PrintManager.class);
        if (manager == null || manager.print(job.name,
                new SystemPrint(job.file(activity), job.pages, finished),
                new PrintAttributes.Builder().setMediaSize(PrintAttributes.MediaSize.ISO_A4)
                        .setColorMode(PrintAttributes.COLOR_MODE_MONOCHROME)
                        .build()) == null) {
            throw new IllegalStateException("无法打开系统打印，请检查默认打印服务");
        }
    }

    enum Status {
        FAILED("系统报告失败", false),
        CANCELLED("系统报告已取消", false),
        BLOCKED("任务受阻，请查看系统打印通知", false),
        COMPLETE("系统已完成处理，请核实实际出纸页数", true),
        ACTIVE("系统任务尚未结束，请勿重复提交", false),
        UNKNOWN("系统没有可查的任务结果", true);

        final String message;
        final boolean allowConfirmation;

        Status(String message, boolean allowConfirmation) {
            this.message = message;
            this.allowConfirmation = allowConfirmation;
        }
    }

    static Status status(Activity activity, PrintJobs.Job job) {
        PrintManager manager = activity.getSystemService(PrintManager.class);
        if (manager != null) {
            for (PrintJob print : manager.getPrintJobs()) {
                if (!job.name.equals(print.getInfo().getLabel())) continue;
                if (print.isFailed()) return Status.FAILED;
                if (print.isCancelled()) return Status.CANCELLED;
                if (print.isBlocked()) return Status.BLOCKED;
                if (print.isCompleted()) return Status.COMPLETE;
                return Status.ACTIVE;
            }
        }
        return Status.UNKNOWN;
    }

    private SystemPrint(File file, int pages, Runnable finished) {
        pdf = file;
        this.finished = finished;
        info = new PrintDocumentInfo.Builder(file.getName()).setPageCount(pages)
                .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).build();
    }

    @Override public void onLayout(PrintAttributes old, PrintAttributes next,
            CancellationSignal signal, LayoutResultCallback callback, Bundle extras) {
        if (signal.isCanceled()) callback.onLayoutCancelled();
        else callback.onLayoutFinished(info, old == null);
    }

    @Override public void onWrite(PageRange[] ranges, ParcelFileDescriptor destination,
            CancellationSignal signal, WriteResultCallback callback) {
        new Thread(() -> {
            try (OutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(destination);
                 FileInputStream in = new FileInputStream(pdf)) {
                byte[] bytes = new byte[32768];
                int n;
                while (!signal.isCanceled() && (n = in.read(bytes)) != -1) out.write(bytes, 0, n);
            } catch (Exception e) {
                if (signal.isCanceled()) callback.onWriteCancelled();
                else callback.onWriteFailed("PDF 交付失败，请重新选择纸单");
                return;
            }
            if (signal.isCanceled()) callback.onWriteCancelled();
            // 如实声明输出了完整文档，由系统从完整 PDF 中选页。
            else callback.onWriteFinished(new PageRange[]{PageRange.ALL_PAGES});
        }, "print-pdf").start();
    }

    @Override public void onFinish() {
        finished.run();
    }
}
