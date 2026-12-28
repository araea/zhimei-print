package com.zhimei.print;

import android.app.Activity;
import android.app.Dialog;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

/**
 * 全屏「看样台」PDF 预览：顶部标题与返回、底部页码 / 缩放与「用文档打开」「打印」。
 *
 * <p>纸页由 {@link PdfDocumentView} 连续排版；文档交给系统「文档」应用时通过
 * {@link PaperProvider} 的内容 URI 临时授权，不暴露文件路径。</p>
 */
final class DocumentViewer {
    private final Activity activity;
    private final Ink ui;
    private final Paper paper;
    private final Dialog dialog;
    private final Runnable onPrint;
    private PdfDocumentView pages;
    private TextView pageChip;
    private TextView zoomChip;
    private TextView subtitle;
    private LinearLayout loading;
    private LinearLayout errorBox;
    private int pageCount;
    private int currentPage;

    private DocumentViewer(Activity activity, Ink ui, Paper paper, Runnable onPrint) {
        this.activity = activity;
        this.ui = ui;
        this.paper = paper;
        this.onPrint = onPrint;
        dialog = new Dialog(activity, R.style.AppTheme);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCanceledOnTouchOutside(false);
    }

    static void show(Activity activity, Ink ui, Paper paper, Runnable onPrint) {
        if (activity == null || paper == null || activity.isFinishing()) return;
        new DocumentViewer(activity, ui, paper, onPrint).open();
    }

    private void open() {
        FrameLayout root = new FrameLayout(activity);
        GradientDrawable bench = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Ink.mix(ui.bench, ui.benchInk, 0.07f), ui.bench});
        root.setBackground(bench);

        File source = PdfSource.readable(ui.context, PaperStore.root(), paper.month, paper.name);
        pages = new PdfDocumentView(ui.context, source, activity.getCacheDir(),
                new PdfDocumentView.Listener() {
                    @Override
                    public void onReady(int count) {
                        pageCount = count;
                        if (loading != null) loading.setVisibility(View.GONE);
                        pages.setVisibility(View.VISIBLE);
                        updatePageChip();
                        updateMeta();
                    }

                    @Override
                    public void onPageChanged(int index) {
                        currentPage = index;
                        updatePageChip();
                    }

                    @Override
                    public void onZoomChanged(float zoom) {
                        if (zoomChip != null) {
                            zoomChip.setText(Math.round(zoom * 100) + "%");
                            zoomChip.setContentDescription(
                                    "当前缩放 " + Math.round(zoom * 100) + "%，点按切换适应宽度或放大");
                        }
                    }

                    @Override
                    public void onError(String message) {
                        if (loading != null) loading.setVisibility(View.GONE);
                        pages.setVisibility(View.GONE);
                        if (errorBox != null) {
                            errorBox.setVisibility(View.VISIBLE);
                            TextView body = (TextView) errorBox.getChildAt(1);
                            body.setText(message + "。可改用系统「文档」应用打开，或返回稍后再试。");
                        }
                    }
                });
        root.addView(pages, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));

        // ---- 顶部栏
        LinearLayout top = ui.row();
        top.setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(12));
        // 看样台顶栏用实色墨底：纸页从下方滚过时标题与按钮始终清晰可读。
        top.setBackgroundColor(ui.bench);
        ImageView back = benchIcon(R.drawable.ic_back, "返回");
        back.setOnClickListener(v -> dialog.dismiss());
        top.addView(back);
        LinearLayout titles = ui.column();
        titles.setPadding(ui.dp(10), 0, ui.dp(6), 0);
        TextView title = ui.text(paper.title(), 16.5f, ui.benchInk, true);
        title.setMaxLines(1);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titles.addView(title);
        subtitle = ui.mono(paper.sizeLabel() + " · 正在打开…", 11.5f,
                Ink.withAlpha(ui.benchInk, 0.72f), false);
        subtitle.setPadding(0, ui.dp(2), 0, 0);
        subtitle.setMaxLines(1);
        subtitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titles.addView(subtitle);
        top.addView(titles, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f));
        ImageView open = benchIcon(R.drawable.ic_open_doc, DocumentOpener.label(activity));
        open.setOnClickListener(v -> openWithDocuments());
        top.addView(open);
        ImageView print = benchIcon(R.drawable.ic_print, "打印这一份");
        print.setOnClickListener(v -> {
            dialog.dismiss();
            if (onPrint != null) onPrint.run();
        });
        top.addView(print);
        FrameLayout.LayoutParams topLp = new FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT,
                Gravity.TOP);
        root.addView(top, topLp);

        // ---- 底部栏
        LinearLayout bottom = ui.row();
        bottom.setPadding(ui.dp(14), ui.dp(22), ui.dp(14), ui.dp(12));
        bottom.setBackgroundColor(ui.bench);
        pageChip = chip("1 / —", "正在载入页码");
        pageChip.setGravity(Gravity.CENTER);
        pageChip.setMinWidth(ui.dp(68));
        bottom.addView(pageChip);
        zoomChip = chip("100%", "当前缩放 100%，点按切换适应宽度或放大");
        zoomChip.setGravity(Gravity.CENTER);
        zoomChip.setMinWidth(ui.dp(68));
        zoomChip.setOnClickListener(v -> {
            pages.toggleZoom();
            v.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
        });
        LinearLayout.LayoutParams zoomLp = new LinearLayout.LayoutParams(
                WRAP_CONTENT, WRAP_CONTENT);
        zoomLp.setMarginStart(ui.dp(8));
        bottom.addView(zoomChip, zoomLp);
        bottom.addView(new View(activity), new LinearLayout.LayoutParams(0, 1, 1f));
        TextView openButton = ui.text(DocumentOpener.label(activity), 13.5f, ui.bench, true);
        openButton.setGravity(Gravity.CENTER);
        openButton.setMinHeight(ui.dp(46));
        openButton.setMinimumHeight(ui.dp(46));
        openButton.setPadding(ui.dp(14), 0, ui.dp(16), 0);
        openButton.setClickable(true);
        openButton.setFocusable(true);
        openButton.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(View host,
                    android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName("android.widget.Button");
            }
        });
        ui.focus(openButton, ui.benchInk, 23);
        ui.pressScale(openButton, 0.97f);
        openButton.setBackground(new android.graphics.drawable.RippleDrawable(
                ColorStateList.valueOf(Ink.withAlpha(ui.bench, 0.16f)),
                ui.rounded(ui.benchInk, 23), ui.rounded(ui.benchInk, 23)));
        ui.startIcon(openButton, R.drawable.ic_document, ui.bench);
        openButton.setOnClickListener(v -> openWithDocuments());
        bottom.addView(openButton);
        FrameLayout.LayoutParams bottomLp = new FrameLayout.LayoutParams(MATCH_PARENT,
                WRAP_CONTENT, Gravity.BOTTOM);
        root.addView(bottom, bottomLp);

        // ---- 加载占位
        loading = ui.column();
        loading.setGravity(Gravity.CENTER_HORIZONTAL);
        InkLoader loader = new InkLoader(ui.context, ui.benchInk);
        loading.addView(loader, new LinearLayout.LayoutParams(ui.dp(38), ui.dp(38)));
        TextView loadingText = ui.text("正在打开文档…", 13.5f,
                Ink.withAlpha(ui.benchInk, 0.76f), false);
        loadingText.setPadding(0, ui.dp(12), 0, 0);
        loading.addView(loadingText);
        root.addView(loading, new FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT,
                Gravity.CENTER));

        // ---- 错误占位
        errorBox = ui.column();
        errorBox.setGravity(Gravity.CENTER_HORIZONTAL);
        errorBox.setPadding(ui.dp(28), ui.dp(22), ui.dp(28), ui.dp(22));
        errorBox.setBackground(ui.rounded(Ink.withAlpha(ui.benchInk, 0.08f), 22));
        errorBox.setVisibility(View.GONE);
        errorBox.addView(ui.text("未能预览这份文档", 18, ui.benchInk, true));
        TextView errorBody = ui.text("可改用系统「文档」应用打开，或返回稍后再试。", 13.5f,
                Ink.withAlpha(ui.benchInk, 0.74f), false);
        errorBody.setGravity(Gravity.CENTER);
        errorBody.setPadding(0, ui.dp(8), 0, ui.dp(14));
        errorBox.addView(errorBody);
        TextView fallback = ui.text(DocumentOpener.label(activity), 14, ui.bench, true);
        fallback.setGravity(Gravity.CENTER);
        fallback.setMinHeight(ui.dp(46));
        fallback.setPadding(ui.dp(18), 0, ui.dp(18), 0);
        fallback.setBackground(ui.ripple(ui.benchInk, 23, ui.bench));
        fallback.setClickable(true);
        fallback.setOnClickListener(v -> openWithDocuments());
        errorBox.addView(fallback);
        root.addView(errorBox, new FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT,
                Gravity.CENTER));

        pages.setVisibility(View.INVISIBLE);

        // ---- 系统栏与 insets
        dialog.setContentView(root);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawableResource(android.R.color.transparent);
            window.setLayout(MATCH_PARENT, MATCH_PARENT);
            window.setWindowAnimations(R.style.PanelAnimation);
            window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            window.setStatusBarColor(Color.TRANSPARENT);
            window.setNavigationBarColor(Color.TRANSPARENT);
            if (Build.VERSION.SDK_INT >= 30) {
                window.setDecorFitsSystemWindows(false);
                android.view.WindowInsetsController controller = window.getInsetsController();
                if (controller != null) {
                    int light = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                            | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                    controller.setSystemBarsAppearance(0, light);
                }
            } else {
                window.getDecorView().setSystemUiVisibility(
                        View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
            }
        }
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        root.requestApplyInsets();
        dialog.setOnDismissListener(d -> {
            if (pages != null) pages.release();
        });
        dialog.show();
        root.post(() -> pages.setChromeInsets(top.getHeight(), bottom.getHeight()));
        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) ->
                pages.setChromeInsets(top.getHeight(), bottom.getHeight()));
        pages.open();
    }

    private ImageView benchIcon(int drawable, String description) {
        ImageView view = ui.tonalIcon(drawable, description, ui.benchInk,
                Ink.withAlpha(ui.benchInk, 0.14f));
        view.setMinimumWidth(ui.dp(44));
        view.setMinimumHeight(ui.dp(44));
        view.setPadding(ui.dp(11), ui.dp(11), ui.dp(11), ui.dp(11));
        ui.focus(view, ui.benchInk, 22);
        return view;
    }

    private TextView chip(String text, String description) {
        TextView view = ui.mono(text, 13, ui.benchInk, true);
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(ui.dp(38));
        view.setMinimumHeight(ui.dp(38));
        view.setPadding(ui.dp(12), 0, ui.dp(12), 0);
        view.setBackground(new android.graphics.drawable.RippleDrawable(
                ColorStateList.valueOf(Ink.withAlpha(ui.bench, 0.16f)),
                ui.rounded(Ink.withAlpha(ui.benchInk, 0.14f), 19),
                ui.rounded(Ink.withAlpha(ui.benchInk, 0.14f), 19)));
        view.setContentDescription(description);
        return view;
    }

    private void updatePageChip() {
        if (pageChip == null) return;
        int total = Math.max(pageCount, 1);
        int current = Math.max(0, Math.min(total - 1, currentPage)) + 1;
        pageChip.setText(current + " / " + total);
        pageChip.setContentDescription("第 " + current + " 页，共 " + total + " 页");
    }

    private void updateMeta() {
        if (subtitle == null) return;
        String codes = !paper.board.isEmpty() ? "看板 " + paper.board
                : paper.label;
        subtitle.setText(paper.sizeLabel() + " · 共 " + pageCount + " 页 · " + codes);
        subtitle.setContentDescription("文件 " + paper.sizeLabel() + "，共 " + pageCount + " 页");
    }

    private void openWithDocuments() {
        if (!DocumentOpener.open(activity, paper)) {
            Toast.makeText(activity, "没有可打开 PDF 的应用", Toast.LENGTH_SHORT).show();
        }
    }
}
