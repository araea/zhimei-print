package com.zhimei.print;

import android.Manifest;
import android.app.Activity;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Space;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 知微打印：扫描纸单目录、核对华为出纸记录、把一批 PDF 逐个交给打印预览。
 *
 * <p>没有 Service、没有 FileObserver、没有网络权限。App 只做三件事：</p>
 * 1. 打开/回到前台时扫描目录；
 * 2. 用 cv81.db 的 NAME + TIME 判断是否真的出纸，对不上就保持未打印；
 * 3. 用户点打印后，一次只拉起一个 ACTION_VIEW，返回后自动核对并弹下一份。
 */
public final class MainActivity extends Activity {
    static final String HUAWEI_PKG = "com.huawei.smarthome";
    static final String HUAWEI_ACTIVITY =
            "com.huawei.smarthome.activity.PrinterLauncherActivity";
    private static final int REQ_PRINT = 41;
    private static final int REQ_STORAGE = 42;
    private static final int REQ_LEGACY_STORAGE = 43;
    private static final int TAB_UNPRINTED = 0;
    private static final int TAB_PACKS = 1;
    private static final int TAB_PRINTED = 2;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Set<String> selected = new HashSet<>();
    /** 未打印列表里的选择顺序 → 打印序号。 */
    private final Map<String, Integer> selectionOrder = new HashMap<>();
    private final SimpleDateFormat clock =
            new SimpleDateFormat("HH:mm", Locale.CHINA);

    private M3 ui;
    private FrameLayout root;
    private LinearLayout page;
    private TextView title;
    private TextView subtitle;
    private TextView status;
    private ImageView refresh;
    private ImageView settings;
    private LinearLayout notice;
    private ImageView noticeIcon;
    private TextView noticeText;
    private TextView noticeAction;
    private LinearLayout hero;
    private TextView heroLabel;
    private TextView heroCount;
    private TextView heroHint;
    private TextView heroButton;
    private TextView tabUnprinted;
    private TextView tabPacks;
    private TextView tabPrinted;
    private ListView list;
    private LinearLayout empty;
    private ImageView emptyIcon;
    private TextView emptyTitle;
    private TextView emptyBody;
    private TextView emptyAction;
    private TextView selection;
    private TextView selectAll;
    private TextView markSelected;
    private TextView print;
    private ProgressBar progress;

    private PaperAdapter adapter;
    private PackAdapter packAdapter;
    private PaperStore.Snapshot snapshot;
    private List<Paper> visible = new ArrayList<>();
    private List<PrintPack> visiblePacks = new ArrayList<>();
    private List<PrintRecords.Record> records;
    private String recordError;
    private String storageError;
    private boolean localRoot;
    private boolean scanning;
    private int tab = TAB_UNPRINTED;
    private int generation;

    /** 当前打印批次：合并批次只有一份 PDF，逐份批次按 papers 顺序推进。 */
    private Batch batch;
    private boolean waitingForPreview;
    private boolean verifying;
    private boolean launching;
    private int verifyGeneration;
    private boolean merging;
    private int mergeGeneration;
    private Sheet mergeSheet;
    private ProgressBar mergeProgressBar;
    private TextView mergeProgressText;
    private boolean mergePreferred = true;
    private List<MergeJobs.Job> pendingJobs = new ArrayList<>();
    private LinearLayout jobBanner;
    private TextView jobBannerText;
    private LinearLayout packBanner;
    private TextView packBannerText;
    private PrintPack packPreview;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ui = M3.of(this);
        mergePreferred = getPreferences(MODE_PRIVATE).getBoolean("merge", true);
        if (savedInstanceState != null) {
            tab = savedInstanceState.getInt("tab", TAB_UNPRINTED);
            ArrayList<String> saved = savedInstanceState.getStringArrayList("selected");
            if (saved != null) {
                selected.addAll(saved);
            }
        }
        buildUi();
        M3.edgeToEdge(this, root);
        setContentView(root);
        if (!PaperStore.storageAllowed(this)) {
            tryGrantStorage();
        } else {
            scan(true);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (packPreview != null) {
            PrintPack pack = packPreview;
            packPreview = null;
            verifyPack(pack);
            return;
        }
        if (waitingForPreview) {
            // 从华为预览回来：先核对真正出纸，不猜、也不立刻弹下一份。
            waitingForPreview = false;
            verifyBatch();
            return;
        }
        if (!scanning && !verifying && !merging) {
            scan(false);
        }
    }

    @Override
    protected void onDestroy() {
        generation++;
        verifyGeneration++;
        mergeGeneration++;
        packPreview = null;
        if (mergeSheet != null) {
            mergeSheet.dismiss();
            mergeSheet = null;
        }
        io.shutdownNow();
        super.onDestroy();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        outState.putInt("tab", tab);
        outState.putStringArrayList("selected", new ArrayList<>(selected));
        super.onSaveInstanceState(outState);
    }

    @Override
    public void onBackPressed() {
        if (merging) {
            cancelMerge();
            return;
        }
        if (batch != null) {
            confirmStopBatch();
            return;
        }
        if (tab != TAB_UNPRINTED) {
            setTab(TAB_UNPRINTED);
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_STORAGE && Build.VERSION.SDK_INT >= 30) {
            if (PaperStore.storageAllowed(this)) {
                scan(true);
            }
        }
        // 打印结果不从 resultCode 推断：Huawei 不保证返回值，onResume 统一查 cv81.db。
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_LEGACY_STORAGE && PaperStore.storageAllowed(this)) {
            scan(true);
        }
    }

    // ------------------------------------------------------------------ 页面

    private void buildUi() {
        root = new FrameLayout(this);
        root.setBackgroundColor(ui.surface);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        root.addView(page, match());

        page.addView(buildHeader(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        notice = buildNotice();
        page.addView(notice);

        jobBanner = buildJobBanner();
        page.addView(jobBanner);

        packBanner = buildPackBanner();
        page.addView(packBanner);

        page.addView(buildTabs(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout listHost = new FrameLayout(this);
        LinearLayout.LayoutParams listParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        page.addView(listHost, listParams);

        list = new ListView(this);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setSelector(android.R.color.transparent);
        list.setVerticalScrollBarEnabled(false);
        list.setClipToPadding(false);
        list.setPadding(ui.dp(12), ui.dp(4), ui.dp(12), ui.dp(28));
        list.setCacheColorHint(Color.TRANSPARENT);
        list.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        list.setLayoutParams(match());
        listHost.addView(list);

        empty = buildEmpty();
        listHost.addView(empty, match());
        list.setEmptyView(empty);

        adapter = new PaperAdapter();
        packAdapter = new PackAdapter();
        list.setAdapter(adapter);

        page.addView(buildBottom(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleSmall);
        progress.getIndeterminateDrawable().setTint(ui.primary);
        progress.setVisibility(View.GONE);
        FrameLayout.LayoutParams progressParams = new FrameLayout.LayoutParams(
                ui.dp(22), ui.dp(22));
        progressParams.gravity = Gravity.TOP | Gravity.END;
        progressParams.setMargins(0, ui.dp(12), ui.dp(16), 0);
        root.addView(progress, progressParams);

        setTab(tab);
        updateHeader();
    }

    private View buildHeader() {
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(ui.dp(20), ui.dp(10), ui.dp(16), ui.dp(0));

        LinearLayout top = ui.row();
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        title = ui.title("知微纸单");
        subtitle = ui.text("A4 纸单 · 华为云打印", 12, ui.onSurfaceVariant, false);
        subtitle.setPadding(0, ui.dp(3), 0, 0);
        titles.addView(title);
        titles.addView(subtitle);
        top.addView(titles, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        refresh = ui.icon(R.drawable.ic_refresh, "重新扫描纸单目录");
        settings = ui.icon(R.drawable.ic_settings, "设置与诊断");
        refresh.setOnClickListener(view -> {
            if (!scanning) {
                scan(true);
            }
        });
        settings.setOnClickListener(view -> showSettings());
        top.addView(refresh);
        top.addView(settings);
        header.addView(top);

        status = ui.text("正在扫描…", 12, ui.onSurfaceVariant, false);
        status.setPadding(ui.dp(2), ui.dp(4), 0, ui.dp(14));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        header.addView(status);

        header.addView(buildHero());
        return header;
    }

    private View buildHero() {
        hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setPadding(ui.dp(18), ui.dp(15), ui.dp(16), ui.dp(15));
        hero.setBackground(ui.rounded(ui.primaryContainer, M3.RADIUS_L));

        LinearLayout line = ui.row();
        heroLabel = ui.text("待打印", 12, ui.onPrimaryContainer, true);
        heroCount = ui.text("0", 38, ui.onPrimaryContainer, true);
        heroCount.setPadding(ui.dp(10), 0, 0, 0);
        heroCount.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        line.addView(heroLabel);
        line.addView(heroCount);
        line.addView(new Space(this), new LinearLayout.LayoutParams(0, 1, 1f));

        heroButton = ui.textButton("全部打印");
        heroButton.setTextColor(ui.onPrimary);
        heroButton.setBackground(ui.ripple(ui.primary, 26, ui.onPrimary));
        heroButton.setOnClickListener(view -> printAllUnprinted());
        line.addView(heroButton);
        hero.addView(line);

        heroHint = ui.text("按出单顺序 · 多选自动合并为一份 PDF", 12,
                ui.onPrimaryContainer, false);
        heroHint.setPadding(0, ui.dp(3), 0, 0);
        hero.addView(heroHint);

        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.setMargins(0, 0, 0, ui.dp(14));
        hero.setLayoutParams(params);
        return hero;
    }

    private LinearLayout buildNotice() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(ui.dp(14), ui.dp(10), ui.dp(10), ui.dp(10));
        bar.setBackground(ui.rounded(ui.warningContainer, M3.RADIUS_M));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.setMargins(ui.dp(20), 0, ui.dp(20), ui.dp(12));
        bar.setLayoutParams(params);
        noticeIcon = ui.icon(R.drawable.ic_warning, "");
        noticeIcon.setImageTintList(android.content.res.ColorStateList.valueOf(
                ui.onWarningContainer));
        noticeIcon.setBackground(null);
        noticeIcon.setClickable(false);
        noticeIcon.setFocusable(false);
        noticeIcon.setPadding(0, 0, ui.dp(10), 0);
        bar.addView(noticeIcon);
        noticeText = ui.text("", 12, ui.onWarningContainer, false);
        noticeText.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        bar.addView(noticeText, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        noticeAction = ui.textButton("处理");
        noticeAction.setTextColor(ui.onWarningContainer);
        noticeAction.setOnClickListener(view -> {
            if (storageError != null) {
                openStorageSettings();
            } else if (!localRoot) {
                checkRootNow();
            } else if (recordError != null) {
                scan(true);
            }
        });
        bar.addView(noticeAction);
        bar.setVisibility(View.GONE);
        return bar;
    }

    /** 上次合并打印可能在华为预览里被切走；回来时用这张卡片补核对。 */
    private LinearLayout buildJobBanner() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(ui.dp(14), ui.dp(8), ui.dp(6), ui.dp(8));
        bar.setBackground(ui.rounded(ui.primaryContainer, M3.RADIUS_M));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.setMargins(ui.dp(20), 0, ui.dp(20), ui.dp(12));
        bar.setLayoutParams(params);
        ImageView icon = ui.icon(R.drawable.ic_print, "");
        icon.setImageTintList(android.content.res.ColorStateList.valueOf(
                ui.onPrimaryContainer));
        icon.setBackground(null);
        icon.setClickable(false);
        icon.setFocusable(false);
        icon.setPadding(0, 0, ui.dp(10), 0);
        bar.addView(icon);
        jobBannerText = ui.text("", 12, ui.onPrimaryContainer, false);
        jobBannerText.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        bar.addView(jobBannerText, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView check = ui.textButton("核对");
        check.setTextColor(ui.onPrimaryContainer);
        check.setOnClickListener(view -> {
            if (!pendingJobs.isEmpty()) {
                verifyPendingJob(pendingJobs.get(0));
            }
        });
        bar.addView(check);
        TextView discard = ui.textButton("放弃");
        discard.setTextColor(ui.onPrimaryContainer);
        discard.setOnClickListener(view -> {
            if (!pendingJobs.isEmpty()) {
                abandonPendingJob(pendingJobs.get(0));
            }
        });
        bar.addView(discard);
        bar.setVisibility(View.GONE);
        return bar;
    }

    /** 知微已经把一批纸单合成打印包时，在未打印页顶部给一个一键入口。 */
    private LinearLayout buildPackBanner() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(ui.dp(14), ui.dp(8), ui.dp(8), ui.dp(8));
        bar.setBackground(ui.rounded(ui.successContainer, M3.RADIUS_M));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.setMargins(ui.dp(20), 0, ui.dp(20), ui.dp(12));
        bar.setLayoutParams(params);
        ImageView icon = ui.icon(R.drawable.ic_print, "");
        icon.setImageTintList(android.content.res.ColorStateList.valueOf(
                ui.onSuccessContainer));
        icon.setBackground(null);
        icon.setClickable(false);
        icon.setFocusable(false);
        icon.setPadding(0, 0, ui.dp(10), 0);
        bar.addView(icon);
        packBannerText = ui.text("", 12, ui.onSuccessContainer, false);
        packBannerText.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        bar.addView(packBannerText, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView open = ui.textButton("打开");
        open.setTextColor(ui.onSuccessContainer);
        open.setOnClickListener(view -> setTab(TAB_PACKS));
        bar.addView(open);
        bar.setVisibility(View.GONE);
        return bar;
    }

    private View buildTabs() {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setPadding(ui.dp(20), 0, ui.dp(20), ui.dp(10));
        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        tabs.setPadding(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4));
        tabs.setBackground(ui.rounded(ui.surfaceContainer, M3.RADIUS_M));
        tabUnprinted = tabView("未打印");
        tabPacks = tabView("打印包");
        tabPrinted = tabView("已打印");
        tabUnprinted.setOnClickListener(view -> setTab(TAB_UNPRINTED));
        tabPacks.setOnClickListener(view -> setTab(TAB_PACKS));
        tabPrinted.setOnClickListener(view -> setTab(TAB_PRINTED));
        tabs.addView(tabUnprinted, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tabs.addView(tabPacks, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tabs.addView(tabPrinted, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        wrap.addView(tabs, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return wrap;
    }

    private TextView tabView(String text) {
        TextView view = ui.text(text, 14, ui.onSurfaceVariant, true);
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(ui.dp(48));
        view.setMinimumHeight(ui.dp(48));
        view.setClickable(true);
        view.setFocusable(true);
        view.setDefaultFocusHighlightEnabled(true);
        return view;
    }

    private LinearLayout buildEmpty() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setPadding(ui.dp(32), ui.dp(36), ui.dp(32), ui.dp(36));
        emptyIcon = new ImageView(this);
        emptyIcon.setImageResource(R.drawable.ic_document);
        emptyIcon.setImageTintList(android.content.res.ColorStateList.valueOf(ui.outline));
        emptyIcon.setScaleType(ImageView.ScaleType.CENTER);
        emptyIcon.setAlpha(0.75f);
        box.addView(emptyIcon, new LinearLayout.LayoutParams(ui.dp(56), ui.dp(56)));
        emptyTitle = ui.text("还没有纸单", 20, ui.onSurface, true);
        emptyTitle.setGravity(Gravity.CENTER);
        emptyTitle.setPadding(0, ui.dp(14), 0, 0);
        box.addView(emptyTitle);
        emptyBody = ui.text("知微推送后，PDF 会出现在 Download/知微纸单。", 13,
                ui.onSurfaceVariant, false);
        emptyBody.setGravity(Gravity.CENTER);
        emptyBody.setPadding(ui.dp(8), ui.dp(8), ui.dp(8), 0);
        box.addView(emptyBody);
        emptyAction = ui.button("重新扫描", false);
        LinearLayout.LayoutParams actionParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actionParams.setMargins(0, ui.dp(18), 0, 0);
        emptyAction.setOnClickListener(view -> scan(true));
        box.addView(emptyAction, actionParams);
        return box;
    }

    private LinearLayout buildBottom() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(ui.dp(16), ui.dp(10), ui.dp(16), ui.dp(12));
        bar.setBackgroundColor(ui.surface);

        View hairline = new View(this);
        hairline.setBackgroundColor(ui.outlineVariant);
        // 用外层包一条发丝线，保持底部操作区与列表的分层。
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.addView(hairline, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(1)));
        outer.addView(bar);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        selection = ui.text("未选择", 12, ui.onSurfaceVariant, false);
        selection.setMaxLines(1);
        selection.setEllipsize(TextUtils.TruncateAt.END);
        selection.setOnClickListener(view -> showQueueSheet());
        selectAll = ui.textButton("全选未打印");
        selectAll.setPadding(0, 0, 0, 0);
        selectAll.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        selectAll.setOnClickListener(view -> toggleSelectAll());
        left.addView(selection);
        left.addView(selectAll);
        bar.addView(left, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        markSelected = ui.textButton("标记已打印");
        markSelected.setContentDescription("把所选纸单标记为已打印，不会出纸");
        markSelected.setOnClickListener(view -> confirmMarkSelected());
        bar.addView(markSelected);

        print = ui.button("打印", true);
        print.setMinWidth(ui.dp(118));
        print.setOnClickListener(view -> {
            if (batch != null) {
                confirmStopBatch();
            } else {
                printSelected();
            }
        });
        bar.addView(print);

        // 外层需要作为 bottom 字段；这里返回 outer 的引用通过包装类型解决。
        // 简化：让 bottom 指向 bar，外层仅用于视觉，不影响布局逻辑。
        bottomOuter = outer;
        return outer;
    }

    private LinearLayout bottomOuter;

    // ------------------------------------------------------------------ 扫描

    private void scan(boolean loud) {
        if (verifying || merging) {
            return;
        }
        if (!PaperStore.storageAllowed(this)) {
            storageError = "需要「所有文件访问」才能读取 Download/知微纸单";
            updateHeader();
            if (loud) {
                openStorageSettings();
            }
            return;
        }
        storageError = null;
        final int ticket = ++generation;
        final MergeJobs.Job activeJob = batch != null && batch.merged ? batch.job : null;
        scanning = true;
        progress.setVisibility(View.VISIBLE);
        if (snapshot == null) {
            emptyTitle.setText("正在扫描…");
            emptyBody.setText("读取纸单目录与华为打印记录。");
        }
        io.execute(() -> {
            String error = null;
            List<PrintRecords.Record> loaded = null;
            boolean rootOk = RootShell.available(this);
            if (rootOk) {
                try {
                    loaded = PrintRecords.read(this,
                            System.currentTimeMillis() - 180L * 86400_000L);
                } catch (Exception e) {
                    error = e.getMessage() == null ? e.toString() : e.getMessage();
                }
            }
            // 先把上次合并任务在 cv81.db 里的出纸记录补记到共享状态，再扫描，
            // 这样快照一生成就是正确的，不会先显示未打印再跳一次。
            List<MergeJobs.Job> pending;
            try {
                pending = MergeJobs.cleanup(this);
            } catch (Exception ignored) {
                pending = MergeJobs.load(this);
            }
            int recovered = 0;
            if (loaded != null) {
                for (MergeJobs.Job job : new ArrayList<>(pending)) {
                    if (activeJob != null && activeJob.name.equals(job.name)) {
                        continue;
                    }
                    try {
                        PrintRecords.Record match = PrintRecords.find(
                                loaded, job.name, job.createdAt);
                        if (match != null) {
                            PaperStore.markItems(this, job.items, match.time, "cv81");
                            PaperStore.unpinItems(this, job.items);
                            MergeJobs.remove(this, job);
                            pending.remove(job);
                            recovered++;
                        }
                    } catch (Exception ignored) {
                        // 单个任务写不进去不影响其它任务与纸单扫描。
                    }
                }
            }
            PaperStore.Snapshot next = null;
            try {
                next = PaperStore.scan(this, loaded);
            } catch (Exception e) {
                error = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            final String finalError = error;
            final List<PrintRecords.Record> finalRecords = loaded;
            final boolean finalRoot = rootOk;
            final PaperStore.Snapshot finalNext = next;
            final List<MergeJobs.Job> finalPending = pending;
            final int finalRecovered = recovered;
            main.post(() -> {
                if (ticket != generation || isFinishing()) {
                    return;
                }
                scanning = false;
                progress.setVisibility(View.GONE);
                localRoot = finalRoot;
                records = finalRecords;
                recordError = finalError;
                pendingJobs = finalPending;
                if (finalNext != null) {
                    snapshot = finalNext;
                    pruneSelection();
                }
                if (finalRecovered > 0) {
                    toast("已补记上次合并打印的 " + finalRecovered + " 个任务");
                }
                if (loud && finalError != null) {
                    toast(finalError);
                }
                updateHeader();
                refreshList();
            });
        });
    }

    private void tryGrantStorage() {
        storageError = "正在请求「所有文件访问」…";
        updateHeader();
        io.execute(() -> {
            boolean granted = false;
            try {
                if (RootShell.available(this)) {
                    String pkg = getPackageName();
                    RootShell.run("appops set " + pkg + " MANAGE_EXTERNAL_STORAGE allow; "
                            + "appops set " + pkg + " READ_EXTERNAL_STORAGE allow; "
                            + "appops set " + pkg + " WRITE_EXTERNAL_STORAGE allow; true", 6);
                    Thread.sleep(250);
                    granted = PaperStore.storageAllowed(this);
                }
            } catch (Exception ignored) {
                granted = false;
            }
            final boolean ok = granted;
            main.post(() -> {
                if (ok) {
                    storageError = null;
                    scan(true);
                } else {
                    storageError = "需要「所有文件访问」才能读取 Download/知微纸单";
                    updateHeader();
                }
            });
        });
    }

    private void checkRootNow() {
        toast("正在检查 root…");
        io.execute(() -> {
            boolean ok = RootShell.available(this, true);
            main.post(() -> {
                localRoot = ok;
                if (ok) {
                    toast("root 已就绪，重新核对打印记录");
                    scan(true);
                } else {
                    toast("没有拿到 root；仍可打印，但出纸状态只能手动标记");
                    updateHeader();
                }
            });
        });
    }

    private void pruneSelection() {
        Set<String> names = new HashSet<>();
        if (snapshot != null) {
            for (Paper paper : snapshot.unprinted) {
                names.add(paper.name);
            }
        }
        selected.retainAll(names);
    }

    private void updateHeader() {
        if (snapshot == null) {
            status.setText(storageError != null ? storageError : "正在扫描…");
        } else {
            String root = localRoot ? "root 已就绪" : "无 root";
            status.setText(String.format(Locale.CHINA, "Download/%s · %s · %s",
                    PaperStore.DIR_NAME, root,
                    "扫描于 " + clock.format(new Date())));
            status.setTextColor(ui.onSurfaceVariant);
        }

        int unprintedCount = snapshot == null ? 0 : snapshot.unprinted.size();
        int printedCount = snapshot == null ? 0 : snapshot.printed.size();
        int packCount = snapshot == null ? 0 : snapshot.packs.size();
        int packPending = 0;
        int packItems = 0;
        if (snapshot != null) {
            for (PrintPack pack : snapshot.packs) {
                if (!pack.printed) {
                    packPending++;
                    packItems += pack.count();
                }
            }
        }
        tabUnprinted.setText("未打印 · " + unprintedCount);
        tabPacks.setText("打印包 · " + packCount);
        tabPrinted.setText("已打印 · " + printedCount);
        tabUnprinted.setContentDescription("未打印，共 " + unprintedCount + " 份");
        tabPacks.setContentDescription("打印包，共 " + packCount + " 个，"
                + packPending + " 个待打印");
        tabPrinted.setContentDescription("已打印，共 " + printedCount + " 份");

        heroCount.setText(String.valueOf(unprintedCount));
        if (unprintedCount > 0) {
            int boards = 0;
            int deliveries = 0;
            for (Paper paper : snapshot.unprinted) {
                if (paper.isDelivery()) {
                    deliveries++;
                } else {
                    boards++;
                }
            }
            StringBuilder hint = new StringBuilder("最早 ")
                    .append(snapshot.unprinted.get(0).timeLabel())
                    .append(" · 排序单 ").append(boards);
            if (deliveries > 0) {
                hint.append(" · 配送单 ").append(deliveries);
            }
            if (packPending > 0) {
                hint.append(" · 有 ").append(packPending).append(" 个打印包");
            }
            hint.append(" · 按出单顺序 · 多选合并");
            heroLabel.setText("待打印");
            heroHint.setText(hint.toString());
            heroButton.setEnabled(true);
            heroButton.setAlpha(1f);
            heroButton.setText("全部打印");
            hero.setBackground(ui.rounded(ui.primaryContainer, M3.RADIUS_L));
            heroLabel.setTextColor(ui.onPrimaryContainer);
            heroCount.setTextColor(ui.onPrimaryContainer);
            heroHint.setTextColor(ui.onPrimaryContainer);
            heroButton.setTextColor(ui.onPrimary);
            heroButton.setBackground(ui.ripple(ui.primary, 26, ui.onPrimary));
            PrintPack cover = coveringPack();
            if (cover != null) {
                heroButton.setText("打印包 " + cover.count() + " 份");
                heroButton.setOnClickListener(view -> startPackPrint(cover));
            } else {
                heroButton.setText("全部打印");
                heroButton.setOnClickListener(view -> printAllUnprinted());
            }
        } else if (snapshot != null && packPending > 0) {
            heroLabel.setText("打印包");
            heroCount.setText(String.valueOf(packPending));
            heroButton.setEnabled(true);
            heroButton.setAlpha(1f);
            heroHint.setText("共 " + packItems + " 份纸单已合成打印包，点一次「开始打印」整批出纸。");
            heroButton.setText("看打印包");
            hero.setBackground(ui.rounded(ui.secondaryContainer, M3.RADIUS_L));
            heroLabel.setTextColor(ui.onSecondaryContainer);
            heroCount.setTextColor(ui.onSecondaryContainer);
            heroHint.setTextColor(ui.onSecondaryContainer);
            heroButton.setTextColor(ui.onSecondaryContainer);
            heroButton.setBackground(ui.ripple(ui.secondaryContainer, 26, ui.onSecondaryContainer));
            heroButton.setOnClickListener(view -> setTab(TAB_PACKS));
        } else if (snapshot != null) {
            heroLabel.setText("状态");
            heroHint.setText("目录里的纸单都已打印。重新渲染的单会自动回到未打印。");
            heroButton.setEnabled(true);
            heroButton.setAlpha(1f);
            heroButton.setText("扫描");
            hero.setBackground(ui.rounded(ui.successContainer, M3.RADIUS_L));
            heroLabel.setTextColor(ui.onSuccessContainer);
            heroCount.setTextColor(ui.onSuccessContainer);
            heroHint.setTextColor(ui.onSuccessContainer);
            heroButton.setTextColor(ui.onSuccessContainer);
            heroButton.setBackground(ui.ripple(ui.success, 26, ui.onSuccessContainer));
            heroButton.setOnClickListener(view -> scan(true));
        }

        boolean showNotice = storageError != null || !localRoot || recordError != null
                || !huaweiInstalled();
        if (!showNotice) {
            notice.setVisibility(View.GONE);
        } else {
            notice.setVisibility(View.VISIBLE);
            if (storageError != null) {
                notice.setBackground(ui.rounded(ui.warningContainer, M3.RADIUS_M));
                noticeText.setTextColor(ui.onWarningContainer);
                noticeIcon.setImageTintList(android.content.res.ColorStateList.valueOf(
                        ui.onWarningContainer));
                noticeText.setText(storageError);
                noticeAction.setText("授予");
                noticeAction.setTextColor(ui.onWarningContainer);
                noticeAction.setVisibility(View.VISIBLE);
            } else if (!huaweiInstalled()) {
                notice.setBackground(ui.rounded(ui.errorContainer, M3.RADIUS_M));
                noticeText.setTextColor(ui.onErrorContainer);
                noticeIcon.setImageTintList(android.content.res.ColorStateList.valueOf(
                        ui.onErrorContainer));
                noticeText.setText("没有找到华为智慧生活 17+，无法打开打印预览");
                noticeAction.setVisibility(View.GONE);
            } else if (!localRoot) {
                notice.setBackground(ui.rounded(ui.warningContainer, M3.RADIUS_M));
                noticeText.setTextColor(ui.onWarningContainer);
                noticeIcon.setImageTintList(android.content.res.ColorStateList.valueOf(
                        ui.onWarningContainer));
                noticeText.setText("没有 root：请在 root 管理器里允许「知微打印」，"
                        + "否则出纸记录只能手动核对；打印仍可用");
                noticeAction.setText("检查");
                noticeAction.setTextColor(ui.onWarningContainer);
                noticeAction.setVisibility(View.VISIBLE);
            } else if (recordError != null) {
                notice.setBackground(ui.rounded(ui.warningContainer, M3.RADIUS_M));
                noticeText.setTextColor(ui.onWarningContainer);
                noticeIcon.setImageTintList(android.content.res.ColorStateList.valueOf(
                        ui.onWarningContainer));
                noticeText.setText("打印记录读取失败：" + recordError);
                noticeAction.setText("重试");
                noticeAction.setTextColor(ui.onWarningContainer);
                noticeAction.setVisibility(View.VISIBLE);
            }
        }

        if (packBanner != null) {
            boolean showPack = packPending > 0 && batch == null && !verifying
                    && !merging && tab == TAB_UNPRINTED;
            if (showPack) {
                StringBuilder text = new StringBuilder("打印包 · ")
                        .append(packPending).append(" 个待打印");
                if (packItems > 0) {
                    text.append(" · 共 ").append(packItems).append(" 份");
                }
                text.append(" · 点一次开始打印");
                packBannerText.setText(text.toString());
                packBannerText.setContentDescription(text + "，点打开查看");
                packBanner.setVisibility(View.VISIBLE);
            } else {
                packBanner.setVisibility(View.GONE);
            }
        }

        if (jobBanner != null) {
            boolean showJob = !pendingJobs.isEmpty() && batch == null && !verifying
                    && !merging && tab == TAB_UNPRINTED;
            if (showJob) {
                MergeJobs.Job job = pendingJobs.get(0);
                StringBuilder text = new StringBuilder("上次合并打印 · ")
                        .append(job.count()).append(" 份");
                if (job.pages > 0) {
                    text.append(" · ").append(job.pages).append(" 页");
                }
                text.append(" · 等待核对");
                jobBannerText.setText(text.toString());
                jobBannerText.setContentDescription(text + "，可核对或放弃");
                jobBanner.setVisibility(View.VISIBLE);
            } else {
                jobBanner.setVisibility(View.GONE);
            }
        }

        if (bottomOuter != null) {
            bottomOuter.setVisibility(tab == TAB_UNPRINTED ? View.VISIBLE : View.GONE);
        }
        updateSelection();
    }

    private void setTab(int next) {
        tab = next;
        for (TextView view : new TextView[]{tabUnprinted, tabPacks, tabPrinted}) {
            boolean active = (view == tabUnprinted && tab == TAB_UNPRINTED)
                    || (view == tabPacks && tab == TAB_PACKS)
                    || (view == tabPrinted && tab == TAB_PRINTED);
            view.setSelected(active);
            view.setBackground(active ? ui.rounded(ui.surface, M3.RADIUS_S) : null);
            view.setTextColor(active ? ui.onSurface : ui.onSurfaceVariant);
            view.setElevation(active ? ui.dp(1) : 0);
        }
        updateHeader();
        refreshList();
    }

    private void refreshList() {
        if (tab == TAB_PACKS) {
            visiblePacks = snapshot == null
                    ? new ArrayList<>() : new ArrayList<>(snapshot.packs);
            list.setAdapter(packAdapter);
            packAdapter.notifyDataSetChanged();
            if (visiblePacks.isEmpty()) {
                emptyTitle.setText("还没有打印包");
                emptyBody.setText("知微推送一批纸单后会自动合成一份打印包，"
                        + "在「打印包」里点一次「开始打印」就能整批出纸。");
                emptyAction.setVisibility(View.VISIBLE);
            }
            updateSelection();
            return;
        }
        list.setAdapter(adapter);
        if (snapshot == null) {
            visible = new ArrayList<>();
        } else {
            visible = new ArrayList<>(tab == TAB_PRINTED
                    ? snapshot.printed : snapshot.unprinted);
        }
        adapter.notifyDataSetChanged();
        if (visible.isEmpty()) {
            if (tab == TAB_PRINTED) {
                emptyTitle.setText("还没有已打印的纸单");
                emptyBody.setText("在华为预览里点「开始打印」后，这里才会出现已打印记录。");
                emptyAction.setVisibility(View.GONE);
            } else if (snapshot == null) {
                emptyTitle.setText("正在扫描…");
                emptyBody.setText("读取纸单目录与华为打印记录。");
                emptyAction.setVisibility(View.GONE);
            } else {
                emptyTitle.setText("没有待打印的纸单");
                emptyBody.setText("重新渲染同一单会自动回到这里；多选可合并为一份 PDF 打印。");
                emptyAction.setVisibility(View.VISIBLE);
            }
        }
        updateSelection();
    }

    private void updateSelection() {
        int count = selected.size();
        selectionOrder.clear();
        if (snapshot != null) {
            int order = 1;
            for (Paper paper : snapshot.unprinted) {
                if (selected.contains(paper.name)) {
                    selectionOrder.put(paper.name, order++);
                }
            }
        }
        boolean printing = batch != null;
        boolean busy = printing || merging;
        boolean enabled = count > 0 && !busy;
        if (merging) {
            selection.setText("正在合并为一份 PDF…");
            selection.setClickable(false);
            selection.setFocusable(false);
            selection.setContentDescription("正在合并纸单");
            print.setEnabled(false);
            print.setAlpha(0.38f);
            print.setText("正在合并");
        } else if (printing) {
            if (batch.merged) {
                selection.setText("正在打印 · " + batch.papers.size() + " 份合并"
                        + (batch.pages > 0 ? " · " + batch.pages + " 页" : ""));
                selection.setContentDescription("正在打印，共 " + batch.papers.size()
                        + " 份纸单，已合并为一份 PDF");
            } else {
                Paper currentPaper = batch.current();
                selection.setText(currentPaper == null ? "正在打印…"
                        : "正在打印 " + (batch.index + 1) + "/" + batch.papers.size()
                        + " · " + currentPaper.title());
                selection.setContentDescription("正在打印，第 "
                        + (batch.index + 1) + " 份，共 " + batch.papers.size() + " 份");
            }
            selection.setClickable(false);
            selection.setFocusable(false);
            print.setEnabled(true);
            print.setAlpha(1f);
            print.setText("结束打印");
        } else {
            if (count == 0) {
                selection.setText("未选择");
                selection.setClickable(false);
                selection.setFocusable(false);
                selection.setContentDescription("未选择纸单");
            } else {
                Paper first = null;
                if (snapshot != null) {
                    for (Paper paper : snapshot.unprinted) {
                        if (selected.contains(paper.name)) {
                            first = paper;
                            break;
                        }
                    }
                }
                String action = count > 1 && mergePreferred ? "合并为 1 份" : "";
                selection.setText("已选 " + count + " 份"
                        + (action.isEmpty() ? "" : " · " + action)
                        + (first == null ? "" : " · " + first.queueLabel()) + " ›");
                selection.setClickable(true);
                selection.setFocusable(true);
                selection.setContentDescription("查看打印顺序，已选 " + count + " 份"
                        + (mergePreferred && count > 1 ? "，将合并为一份 PDF" : ""));
            }
            print.setEnabled(enabled);
            print.setAlpha(enabled ? 1f : 0.38f);
            if (count > 1) {
                print.setText(mergePreferred ? "合并打印 " + count + " 份" : "逐份打印 " + count + " 份");
            } else {
                print.setText("打印");
            }
        }
        if (markSelected != null) {
            markSelected.setEnabled(enabled);
            markSelected.setAlpha(enabled ? 1f : 0.38f);
            markSelected.setVisibility(tab == TAB_UNPRINTED && !busy
                    ? View.VISIBLE : View.GONE);
        }
        selectAll.setVisibility(tab == TAB_UNPRINTED && snapshot != null
                && !snapshot.unprinted.isEmpty() && !busy ? View.VISIBLE : View.GONE);
        selectAll.setText(allSelected() ? "取消全选" : "全选未打印");
    }

    /** 打印顺序：把「已选第 1 份是谁」摊开，选定之前就能一眼核对。 */
    private void showQueueSheet() {
        if (batch != null || merging || snapshot == null) {
            return;
        }
        List<Paper> chosen = new ArrayList<>();
        for (Paper paper : snapshot.unprinted) {
            if (selected.contains(paper.name)) {
                chosen.add(paper);
            }
        }
        if (chosen.isEmpty()) {
            toast("先选要打印的纸单");
            return;
        }
        ScrollView scroll = new MaxScrollView(this,
                Math.min(ui.dp(500), getResources().getDisplayMetrics().heightPixels / 2));
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(ui.dp(22), ui.dp(4), ui.dp(22), ui.dp(10));
        body.setLayoutParams(new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        scroll.addView(body);

        CheckBox merge = new CheckBox(this);
        merge.setText("合并为一份 PDF");
        merge.setTextSize(15);
        merge.setTextColor(ui.onSurface);
        merge.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        merge.setChecked(mergePreferred);
        merge.setButtonTintList(android.content.res.ColorStateList.valueOf(ui.primary));
        merge.setPadding(0, ui.dp(4), 0, 0);
        merge.setEnabled(chosen.size() > 1);
        merge.setVisibility(chosen.size() > 1 ? View.VISIBLE : View.GONE);
        body.addView(merge);

        TextView mergeHint = ui.text("", 12, ui.onSurfaceVariant, false);
        mergeHint.setPadding(0, 0, 0, ui.dp(6));
        body.addView(mergeHint);

        TextView hint = ui.text("", 13, ui.onSurfaceVariant, false);
        hint.setPadding(0, 0, 0, ui.dp(8));
        body.addView(hint);

        for (int index = 0; index < chosen.size(); index++) {
            body.addView(queueRow(index + 1, chosen.get(index)));
        }
        Sheet sheet = sheet("打印顺序 · " + chosen.size() + " 份", scroll);
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        TextView start = ui.button("", true);
        Runnable refresh = () -> {
            boolean merged = mergePreferred && chosen.size() > 1;
            mergeHint.setText(merged
                    ? "按顺序拼成一份 PDF，华为预览里只需点一次「开始打印」。"
                    : "一次只打开一份，返回后核对并自动弹下一份。");
            hint.setText(merged
                    ? "合并后页序不变，中途核对不上会停住，不会悄悄跳过。"
                    : "按出单时间从早到晚，一份一份进入华为预览。");
            start.setText(chosen.size() > 1
                    ? (merged ? "合并打印 " + chosen.size() + " 份"
                    : "逐份打印 " + chosen.size() + " 份")
                    : "开始打印");
        };
        refresh.run();
        merge.setOnCheckedChangeListener((button, checked) -> {
            mergePreferred = checked;
            getPreferences(MODE_PRIVATE).edit().putBoolean("merge", checked).apply();
            refresh.run();
            updateSelection();
        });
        start.setOnClickListener(view -> {
            sheet.dismiss();
            printSelected();
        });
        TextView close = ui.textButton("关闭");
        close.setOnClickListener(view -> sheet.dismiss());
        actions.addView(start);
        actions.addView(close);
        sheet.actions.addView(actions);
        sheet.show();
    }

    private View queueRow(int order, Paper paper) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.TOP);
        row.setPadding(0, ui.dp(9), 0, ui.dp(9));
        TextView number = ui.text(String.valueOf(order), 13, ui.onPrimary, true);
        number.setGravity(Gravity.CENTER);
        number.setBackground(ui.rounded(ui.primary, 14));
        row.addView(number, new LinearLayout.LayoutParams(ui.dp(28), ui.dp(28)));
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(ui.dp(12), 0, 0, 0);
        TextView title = ui.text(paper.title(), 15, ui.onSurface, true);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        column.addView(title);
        String identity = paper.identityLine();
        if (!identity.isEmpty()) {
            TextView meta = ui.text(identity, 12, ui.onSurfaceVariant, false);
            meta.setPadding(0, ui.dp(2), 0, 0);
            column.addView(meta);
        }
        if (!paper.outboundLine().isEmpty()) {
            TextView linked = ui.text(paper.outboundLine(), 11, ui.onSurfaceVariant, false);
            linked.setPadding(0, ui.dp(2), 0, 0);
            linked.setTypeface(Typeface.create("monospace", Typeface.NORMAL));
            column.addView(linked);
        }
        if (!paper.summaryLine().isEmpty()) {
            TextView summary = ui.text(paper.summaryLine(), 11, ui.onSurfaceVariant, false);
            summary.setPadding(0, ui.dp(2), 0, 0);
            summary.setMaxLines(2);
            summary.setEllipsize(TextUtils.TruncateAt.END);
            column.addView(summary);
        }
        row.addView(column, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.setContentDescription("第 " + order + " 份，" + paper.spoken());
        return row;
    }

    private boolean allSelected() {
        return snapshot != null && !snapshot.unprinted.isEmpty()
                && selected.size() == snapshot.unprinted.size();
    }

    private void toggleSelectAll() {
        if (snapshot == null) {
            return;
        }
        if (allSelected()) {
            selected.clear();
        } else {
            selected.clear();
            for (Paper paper : snapshot.unprinted) {
                selected.add(paper.name);
            }
        }
        adapter.notifyDataSetChanged();
        updateSelection();
    }

    // ------------------------------------------------------------------ 打印

    /** 一次打印会话。合并批次只有一份 PDF；逐份批次按 papers 顺序推进。 */
    private static final class Batch {
        final List<Paper> papers;
        final boolean merged;
        final MergeJobs.Job job;
        final int pages;
        int index;

        private Batch(List<Paper> papers, boolean merged, MergeJobs.Job job, int pages) {
            this.papers = papers;
            this.merged = merged;
            this.job = job;
            this.pages = pages;
        }

        static Batch merged(MergeJobs.Job job, List<Paper> papers) {
            return new Batch(papers, true, job, job.pages);
        }

        static Batch sequential(List<Paper> papers) {
            return new Batch(papers, false, null, 0);
        }

        Paper current() {
            if (merged || index < 0 || index >= papers.size()) {
                return null;
            }
            return papers.get(index);
        }
    }

    private void confirmMarkSelected() {
        if (snapshot == null || selected.isEmpty() || batch != null || merging) {
            return;
        }
        List<Paper> chosen = new ArrayList<>();
        for (Paper paper : snapshot.unprinted) {
            if (selected.contains(paper.name)) {
                chosen.add(paper);
            }
        }
        if (chosen.isEmpty()) {
            toast("所选纸单已不在未打印列表里");
            scan(true);
            return;
        }
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(ui.dp(22), ui.dp(4), ui.dp(22), ui.dp(8));
        body.addView(ui.text("标记所选为已打印？", 20, ui.onSurface, true));
        TextView detail = ui.text("共 " + chosen.size() + " 份。只改状态，不会出纸；"
                + "知微之后才会按保留天数清理这些文件。", 14, ui.onSurfaceVariant, false);
        detail.setPadding(0, ui.dp(10), 0, 0);
        body.addView(detail);
        Sheet sheet = sheet("手动标记", body);
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        TextView confirm = ui.button("标记 " + chosen.size() + " 份为已打印", true);
        confirm.setOnClickListener(view -> {
            sheet.dismiss();
            io.execute(() -> {
                try {
                    PaperStore.markAll(this, chosen, true, "manual");
                    main.post(() -> {
                        toast("已标记 " + chosen.size() + " 份为已打印");
                        selected.clear();
                        scan(true);
                    });
                } catch (Exception error) {
                    main.post(() -> toast("状态写不进去：" + error.getMessage()));
                }
            });
        });
        TextView cancel = ui.textButton("取消");
        cancel.setOnClickListener(view -> sheet.dismiss());
        actions.addView(confirm);
        actions.addView(cancel);
        sheet.actions.addView(actions);
        sheet.show();
    }

    /** 打印批次进行中时，列表里的选择与详情动作先让位，避免悄悄重排下一批。 */
    private boolean blockedByBatch() {
        if (batch == null && !merging) {
            return false;
        }
        toast(merging ? "正在合并纸单，请稍等" : "正在打印，请先结束本次打印");
        return true;
    }

    /** 找一个正好覆盖当前全部未打印纸单、且没有旧版的打印包。 */
    private PrintPack coveringPack() {
        if (snapshot == null || snapshot.unprinted.isEmpty()) {
            return null;
        }
        Set<String> unprinted = new HashSet<>();
        for (Paper paper : snapshot.unprinted) {
            unprinted.add(paper.name);
        }
        for (PrintPack pack : snapshot.packs) {
            if (!pack.manifest || pack.printed || pack.stale
                    || pack.printedCount > 0 || pack.count() != unprinted.size()) {
                continue;
            }
            boolean covers = true;
            for (PrintPack.Item item : pack.items) {
                if (!unprinted.contains(item.name)) {
                    covers = false;
                    break;
                }
            }
            if (covers) {
                return pack;
            }
        }
        return null;
    }

    private void printAllUnprinted() {
        if (blockedByBatch()) {
            return;
        }
        if (snapshot == null || snapshot.unprinted.isEmpty()) {
            scan(true);
            return;
        }
        // 知微已经把这一整批合成打印包时，直接用包：华为预览只开一次。
        PrintPack cover = coveringPack();
        if (cover != null) {
            startPackPrint(cover);
            return;
        }
        selected.clear();
        for (Paper paper : snapshot.unprinted) {
            selected.add(paper.name);
        }
        adapter.notifyDataSetChanged();
        updateSelection();
        // 全部打印是一次出很多张纸的动作：先把顺序摊开核对，再开始。
        showQueueSheet();
    }

    private void printSelected() {
        if (scanning) {
            toast("正在扫描纸单，请稍候");
            return;
        }
        if (snapshot == null || selected.isEmpty() || batch != null || merging) {
            return;
        }
        List<Paper> chosen = new ArrayList<>();
        for (Paper paper : snapshot.unprinted) {
            if (selected.contains(paper.name)) {
                chosen.add(paper);
            }
        }
        if (chosen.isEmpty()) {
            toast("所选纸单已不在未打印列表里");
            scan(true);
            return;
        }
        if (!huaweiInstalled()) {
            toast("没有找到华为智慧生活，无法打开打印机");
            return;
        }
        selected.clear();
        adapter.notifyDataSetChanged();
        if (chosen.size() > 1 && mergePreferred) {
            startMerged(chosen);
        } else {
            startSequential(chosen);
        }
    }

    private void startSequential(List<Paper> papers) {
        if (scanning) {
            toast("正在扫描纸单，请稍候");
            return;
        }
        if (batch != null || merging || papers.isEmpty()) {
            return;
        }
        batch = Batch.sequential(papers);
        selected.clear();
        adapter.notifyDataSetChanged();
        updateSelection();
        launching = false;
        verifying = false;
        launchNext();
    }

    // ------------------------------------------------------------------ 合并

    private void startMerged(List<Paper> papers) {
        if (scanning) {
            toast("正在扫描纸单，请稍候");
            return;
        }
        if (batch != null || merging || papers.isEmpty()) {
            return;
        }
        merging = true;
        final int ticket = ++mergeGeneration;
        final List<String> names = new ArrayList<>();
        for (Paper paper : papers) {
            names.add(paper.name);
        }
        updateHeader();
        status.setText("正在准备合并 " + papers.size() + " 份纸单…");
        final int total = papers.size();
        main.postDelayed(() -> {
            if (ticket == mergeGeneration && merging) {
                showMergeProgress(total);
            }
        }, 180);
        io.execute(() -> {
            MergeJobs.Job job = null;
            File output = null;
            try {
                // 先把整批源文件 pin 住，知微清理不会在合并途中把它们删掉。
                PaperStore.pinAll(this, papers);
                for (Paper paper : papers) {
                    if (!paper.file.isFile()
                            || paper.file.lastModified() != paper.mtime
                            || paper.file.length() != paper.size) {
                        throw new IllegalStateException("文件在合并前变了：" + paper.name);
                    }
                }
                job = MergeJobs.newJob(this, papers);
                output = job.file(this);
                List<File> files = new ArrayList<>();
                for (Paper paper : papers) {
                    files.add(paper.file);
                }
                final MergeJobs.Job pending = job;
                PdfMerger.Result result = PdfMerger.merge(files, output,
                        (done, count, name) -> {
                            if (ticket == mergeGeneration) {
                                main.post(() -> updateMergeProgress(ticket, done, count, name));
                            }
                        });
                for (Paper paper : papers) {
                    if (!paper.file.isFile()
                            || paper.file.lastModified() != paper.mtime
                            || paper.file.length() != paper.size) {
                        throw new IllegalStateException("文件在合并途中变了：" + paper.name);
                    }
                }
                pending.pages = result.pages;
                MergeJobs.add(this, pending);
                final MergeJobs.Job ready = pending;
                final int pages = result.pages;
                final long bytes = result.bytes;
                main.post(() -> {
                    if (isFinishing()) {
                        MergeJobs.remove(this, ready);
                        PaperStore.unpinAll(this, papers);
                        merging = false;
                        return;
                    }
                    if (ticket != mergeGeneration) {
                        // 用户在合并完成前取消：把刚生成的缓存清掉，源纸单保持未打印。
                        MergeJobs.remove(this, ready);
                        PaperStore.unpinAll(this, papers);
                        merging = false;
                        restoreSelection(names);
                        return;
                    }
                    merging = false;
                    dismissMergeSheet();
                    batch = Batch.merged(ready, papers);
                    selected.clear();
                    adapter.notifyDataSetChanged();
                    updateSelection();
                    toast("已合并 " + pages + " 页 · " + bytesLabel(bytes));
                    launchNext();
                });
            } catch (Exception error) {
                final MergeJobs.Job failed = job;
                final String message = error.getMessage() == null
                        ? error.toString() : error.getMessage();
                try {
                    if (failed != null) {
                        MergeJobs.remove(this, failed);
                    } else if (output != null) {
                        //noinspection ResultOfMethodCallIgnored
                        output.delete();
                    }
                    PaperStore.unpinAll(this, papers);
                } catch (Exception ignored) {
                    // 清理失败最多留下一个一小时后的孤儿缓存。
                }
                main.post(() -> {
                    if (isFinishing()) {
                        merging = false;
                        return;
                    }
                    if (ticket != mergeGeneration) {
                        merging = false;
                        restoreSelection(names);
                        return;
                    }
                    merging = false;
                    dismissMergeSheet();
                    restoreSelection(names);
                    showMergeFailed(message, papers);
                });
            }
        });
    }

    private void restoreSelection(List<String> names) {
        selected.clear();
        if (snapshot != null) {
            Set<String> available = new HashSet<>();
            for (Paper paper : snapshot.unprinted) {
                available.add(paper.name);
            }
            for (String name : names) {
                if (available.contains(name)) {
                    selected.add(name);
                }
            }
        }
        adapter.notifyDataSetChanged();
        updateHeader();
    }

    private void showMergeProgress(int total) {
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(ui.dp(22), ui.dp(4), ui.dp(22), ui.dp(4));
        mergeProgressText = ui.text("正在合并 0/" + total + " 份…", 14, ui.onSurface, false);
        mergeProgressText.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        body.addView(mergeProgressText);
        mergeProgressBar = new ProgressBar(this, null,
                android.R.attr.progressBarStyleHorizontal);
        mergeProgressBar.setMax(total);
        mergeProgressBar.setProgress(0);
        mergeProgressBar.setContentDescription("合并进度");
        mergeProgressBar.getProgressDrawable().setTint(ui.primary);
        LinearLayout.LayoutParams barParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(8));
        barParams.setMargins(0, ui.dp(14), 0, ui.dp(4));
        body.addView(mergeProgressBar, barParams);
        TextView note = ui.text("保留原 PDF 的矢量文字与条码，不栅格化；"
                + "合并完成后只打开一次华为预览。", 12, ui.onSurfaceVariant, false);
        note.setPadding(0, ui.dp(8), 0, 0);
        body.addView(note);
        mergeSheet = sheet("合并纸单", body);
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        TextView cancel = ui.textButton("取消合并");
        cancel.setOnClickListener(view -> cancelMerge());
        actions.addView(cancel);
        mergeSheet.actions.addView(actions);
        mergeSheet.show();
    }

    private void updateMergeProgress(int ticket, int done, int total, String name) {
        if (ticket != mergeGeneration || mergeSheet == null) {
            return;
        }
        if (mergeProgressBar != null) {
            mergeProgressBar.setMax(total);
            mergeProgressBar.setProgress(done);
        }
        if (mergeProgressText != null) {
            mergeProgressText.setText("正在合并 " + done + "/" + total + " 份 · " + name);
        }
    }

    private void dismissMergeSheet() {
        if (mergeSheet != null) {
            mergeSheet.dismiss();
            mergeSheet = null;
        }
        mergeProgressBar = null;
        mergeProgressText = null;
    }

    private void cancelMerge() {
        // 合并本身在 IO 线程上不能硬中断；把代次推进，完成时统一清缓存并恢复选择。
        mergeGeneration++;
        dismissMergeSheet();
        selection.setText("正在取消合并…");
        selection.setClickable(false);
        selection.setFocusable(false);
        toast("取消合并，源纸单保持未打印");
        // merging 仍为 true，直到 IO 线程收尾；避免同时开第二个打印任务。
    }

    private void showMergeFailed(String message, List<Paper> papers) {
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(ui.dp(22), ui.dp(4), ui.dp(22), ui.dp(8));
        body.addView(ui.text("这份合并没做成", 20, ui.onSurface, true));
        TextView detail = ui.text(message + "\n\n原始纸单都还在、状态仍是未打印。"
                + "可以逐份打印，或在华为预览里一份一份点开始打印。",
                14, ui.onSurfaceVariant, false);
        detail.setPadding(0, ui.dp(10), 0, 0);
        body.addView(detail);
        Sheet sheet = sheet("合并失败", body);
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        TextView sequential = ui.button("逐份打印 " + papers.size() + " 份", true);
        sequential.setOnClickListener(view -> {
            sheet.dismiss();
            startSequential(papers);
        });
        TextView close = ui.textButton("关闭");
        close.setOnClickListener(view -> sheet.dismiss());
        actions.addView(sequential);
        actions.addView(close);
        sheet.actions.addView(actions);
        sheet.show();
    }

    private void launchNext() {
        if (batch == null || launching) {
            return;
        }
        if (batch.merged) {
            launchMerged();
            return;
        }
        if (batch.index >= batch.papers.size()) {
            finishBatch("全部处理完了");
            return;
        }
        final Paper paper = batch.current();
        if (paper == null) {
            finishBatch("全部处理完了");
            return;
        }
        launching = true;
        verifying = false;
        updateBatchStatus();
        io.execute(() -> {
            Exception error = null;
            try {
                if (!paper.file.isFile()
                        || paper.file.lastModified() != paper.mtime
                        || paper.file.length() != paper.size) {
                    throw new IllegalStateException("文件在打开前变了，已重新扫描");
                }
                PaperStore.pin(this, paper);
            } catch (Exception e) {
                error = e;
            }
            final Exception finalError = error;
            main.post(() -> {
                launching = false;
                if (finalError != null) {
                    stopBatch("无法准备打印", finalError.getMessage());
                    return;
                }
                openPreview(paper);
            });
        });
    }

    private void launchMerged() {
        if (batch == null || !batch.merged || batch.job == null) {
            finishBatch(null);
            return;
        }
        final MergeJobs.Job job = batch.job;
        final File file = job.file(this);
        if (!file.isFile() || file.length() < 1024) {
            lostMergedFile("合并文件已不在缓存里，请重新选择纸单打印");
            return;
        }
        launching = true;
        verifying = false;
        status.setText("正在打开华为预览 · " + batch.papers.size() + " 份合并"
                + (batch.pages > 0 ? " · " + batch.pages + " 页" : ""));
        updateSelection();
        Uri uri = PaperProvider.uriFor(job);
        try {
            try (java.io.InputStream ignored = getContentResolver().openInputStream(uri)) {
                if (ignored == null) {
                    throw new IllegalStateException("合并纸单内容打不开");
                }
            }
            grantUriPermission(HUAWEI_PKG, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setClassName(HUAWEI_PKG, HUAWEI_ACTIVITY);
            intent.setDataAndType(uri, "application/pdf");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            intent.setClipData(ClipData.newRawUri(job.name, uri));
            intent.putExtra(Intent.EXTRA_TITLE, job.name);
            waitingForPreview = true;
            launching = false;
            startActivityForResult(intent, REQ_PRINT);
        } catch (ActivityNotFoundException error) {
            waitingForPreview = false;
            launching = false;
            stopBatch("打不开华为打印预览",
                    "请确认智慧生活 17+ 已安装，且 PrinterLauncherActivity 可用");
        } catch (Exception error) {
            waitingForPreview = false;
            launching = false;
            stopBatch("合并纸单打不开", error.getMessage());
        }
    }

    private void lostMergedFile(String message) {
        Batch current = batch;
        if (current != null && current.job != null) {
            PaperStore.unpinItems(this, current.job.items);
            MergeJobs.remove(this, current.job);
            pendingJobs.removeIf(job -> job.name.equals(current.job.name));
        }
        batch = null;
        verifying = false;
        waitingForPreview = false;
        launching = false;
        verifyGeneration++;
        toast(message);
        updateSelection();
        updateHeader();
        scan(true);
    }

    private void openPreview(Paper paper) {
        Uri uri = PaperProvider.uriFor(paper);
        try {
            // 先自己读一次，确认 provider + 文件都在；再去拉起华为。
            try (java.io.InputStream ignored = getContentResolver().openInputStream(uri)) {
                if (ignored == null) {
                    throw new IllegalStateException("纸单内容打不开");
                }
            }
            grantUriPermission(HUAWEI_PKG, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setClassName(HUAWEI_PKG, HUAWEI_ACTIVITY);
            intent.setDataAndType(uri, "application/pdf");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            intent.setClipData(ClipData.newRawUri(paper.name, uri));
            intent.putExtra(Intent.EXTRA_TITLE, paper.name);
            waitingForPreview = true;
            startActivityForResult(intent, REQ_PRINT);
        } catch (ActivityNotFoundException error) {
            waitingForPreview = false;
            stopBatch("打不开华为打印预览",
                    "请确认智慧生活 17+ 已安装，且 PrinterLauncherActivity 可用");
        } catch (Exception error) {
            waitingForPreview = false;
            stopBatch("纸单打不开", error.getMessage());
        }
    }

    private interface RecordWatcher {
        void onFound(PrintRecords.Record record);

        void onMissing(String reason);
    }

    /** 在 IO 线程上轮询 cv81.db；找到就走 found，超时走 missing。 */
    private void watchRecord(String name, long since, int attempts, int ticket,
                             RecordWatcher watcher) {
        String lastError = null;
        int failures = 0;
        for (int attempt = 0; attempt < attempts; attempt++) {
            if (ticket != verifyGeneration || isFinishing()) {
                return;
            }
            try {
                List<PrintRecords.Record> latest = PrintRecords.read(this,
                        Math.max(0, since - 10L * 60_000L));
                PrintRecords.Record match = PrintRecords.find(latest, name, since);
                if (match != null) {
                    watcher.onFound(match);
                    return;
                }
                lastError = null;
                failures = 0;
            } catch (Exception error) {
                failures++;
                lastError = error.getMessage() == null
                        ? error.toString() : error.getMessage();
                if (failures >= 2) {
                    break;
                }
            }
            if (attempt + 1 >= attempts) {
                break;
            }
            try {
                Thread.sleep(750);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        if (ticket == verifyGeneration && !isFinishing()) {
            watcher.onMissing(lastError == null
                    ? "cv81.db 里还没有这份文件的出纸记录" : lastError);
        }
    }

    private void verifyBatch() {
        if (batch == null) {
            return;
        }
        if (verifying) {
            return;
        }
        verifying = true;
        final int ticket = ++verifyGeneration;
        final Batch current = batch;
        if (current.merged) {
            status.setText("正在核对 cv81 出纸记录 · " + current.papers.size()
                    + " 份合并" + (current.pages > 0 ? " · " + current.pages + " 页" : ""));
            updateSelection();
            io.execute(() -> watchRecord(current.job.name, current.job.createdAt,
                    30, ticket, new RecordWatcher() {
                        @Override
                        public void onFound(PrintRecords.Record record) {
                            completeMerged(current, record.time);
                        }

                        @Override
                        public void onMissing(String reason) {
                            main.post(() -> {
                                if (ticket != verifyGeneration || isFinishing()) {
                                    return;
                                }
                                verifying = false;
                                showMergedUnconfirmed(reason);
                            });
                        }
                    }));
            return;
        }
        final Paper paper = current.current();
        if (paper == null) {
            verifying = false;
            finishBatch(null);
            return;
        }
        status.setText("正在核对 cv81 出纸记录 · 第 " + (current.index + 1)
                + "/" + current.papers.size() + " 份");
        updateBatchStatus();
        io.execute(() -> watchRecord(paper.name, paper.mtime, 20, ticket,
                new RecordWatcher() {
                    @Override
                    public void onFound(PrintRecords.Record record) {
                        markOneAndAdvance(paper, record.time);
                    }

                    @Override
                    public void onMissing(String reason) {
                        main.post(() -> {
                            if (ticket != verifyGeneration || isFinishing()) {
                                return;
                            }
                            verifying = false;
                            showSingleUnconfirmed(reason);
                        });
                    }
                }));
    }

    private void completeMerged(Batch current, long printedAt) {
        try {
            PaperStore.markItems(this, current.job.items, printedAt, "cv81");
            PaperStore.unpinItems(this, current.job.items);
        } catch (Exception error) {
            main.post(() -> {
                verifying = false;
                toast("已出纸，但打印状态写不进去：" + error.getMessage());
                showMergedUnconfirmed("出纸记录已找到，但状态文件写不进去");
            });
            return;
        }
        MergeJobs.remove(this, current.job);
        main.post(() -> {
            verifying = false;
            toast("已核对出纸 · " + current.papers.size() + " 份"
                    + (current.pages > 0 ? " · " + current.pages + " 页" : ""));
            applyPrintedBatch(current.papers, printedAt, "cv81");
            pendingJobs.removeIf(job -> job.name.equals(current.job.name));
            finishBatch(null);
        });
    }

    private void markOneAndAdvance(Paper paper, long printedAt) {
        try {
            PaperStore.mark(this, paper, true, "cv81");
            PaperStore.unpin(this, paper);
        } catch (Exception error) {
            main.post(() -> {
                verifying = false;
                toast("已出纸，但打印状态写不进去：" + error.getMessage());
                showSingleUnconfirmed("出纸记录已找到，但状态文件写不进去");
            });
            return;
        }
        paper.printed = true;
        paper.printedAt = printedAt;
        paper.source = "cv81";
        main.post(() -> {
            verifying = false;
            toast("已核对出纸 · " + paper.title());
            applyPrintedToSnapshot(paper);
            if (batch == null) {
                return;
            }
            batch.index++;
            if (batch.index < batch.papers.size()) {
                main.postDelayed(this::launchNext, 380);
            } else {
                finishBatch("全部处理完了");
            }
        });
    }

    private void showMergedUnconfirmed(String reason) {
        final Batch current = batch;
        if (current == null || !current.merged) {
            return;
        }
        status.setText("未确认 · " + current.papers.size() + " 份合并"
                + (current.pages > 0 ? " · " + current.pages + " 页" : ""));
        refreshList();
        ScrollView scroll = new MaxScrollView(this,
                Math.min(ui.dp(520), getResources().getDisplayMetrics().heightPixels / 2));
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(ui.dp(22), ui.dp(4), ui.dp(22), ui.dp(8));
        body.setLayoutParams(new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        scroll.addView(body);
        body.addView(ui.text("没有核对到合并打印记录", 20, ui.onSurface, true));
        TextView who = ui.text(current.papers.size() + " 份纸单 · 合并为一份 PDF",
                15, ui.onSurface, true);
        who.setPadding(0, ui.dp(8), 0, 0);
        body.addView(who);
        TextView name = ui.text(current.job.name, 11, ui.onSurfaceVariant, false);
        name.setPadding(0, ui.dp(3), 0, 0);
        name.setTextIsSelectable(true);
        body.addView(name);
        TextView detail = ui.text(reason + "\n\n这 " + current.papers.size()
                + " 份仍保持未打印。合并文件还在 App 私有缓存里，可以稍后重新核对；"
                + "如果华为确实已经出纸，也可以一次把整批标为已打印。",
                14, ui.onSurfaceVariant, false);
        detail.setPadding(0, ui.dp(10), 0, 0);
        body.addView(detail);

        Sheet sheet = sheet("出纸未确认", scroll);
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        TextView retry = ui.button("重新核对", false);
        retry.setOnClickListener(view -> {
            sheet.dismiss();
            verifyBatch();
        });
        TextView manual = ui.button("标记 " + current.papers.size() + " 份已打印并结束", true);
        manual.setOnClickListener(view -> {
            sheet.dismiss();
            io.execute(() -> {
                try {
                    long now = System.currentTimeMillis();
                    PaperStore.markAllAt(this, current.papers, now, "manual");
                    PaperStore.unpinItems(this, current.job.items);
                    MergeJobs.remove(this, current.job);
                    main.post(() -> {
                        verifying = false;
                        toast("已手动标记 " + current.papers.size() + " 份为已打印");
                        applyPrintedBatch(current.papers, now, "manual");
                        pendingJobs.removeIf(job -> job.name.equals(current.job.name));
                        finishBatch(null);
                    });
                } catch (Exception error) {
                    main.post(() -> toast("状态写不进去：" + error.getMessage()));
                }
            });
        });
        TextView stop = ui.textButton("结束（保持未打印）");
        stop.setOnClickListener(view -> {
            sheet.dismiss();
            stopBatch(null, null);
        });
        actions.addView(retry);
        actions.addView(manual);
        actions.addView(stop);
        sheet.actions.addView(actions);
        sheet.show();
    }

    private void showSingleUnconfirmed(String reason) {
        final Batch current = batch;
        if (current == null || current.merged) {
            return;
        }
        final Paper pending = current.current();
        if (pending == null) {
            finishBatch(null);
            return;
        }
        status.setText(String.format(Locale.CHINA, "未确认 · 第 %d/%d 份 · %s",
                current.index + 1, current.papers.size(), pending.shortTitle()));
        refreshList();
        ScrollView scroll = new MaxScrollView(this,
                Math.min(ui.dp(500), getResources().getDisplayMetrics().heightPixels / 2));
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(ui.dp(22), ui.dp(4), ui.dp(22), ui.dp(8));
        body.setLayoutParams(new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        scroll.addView(body);

        body.addView(ui.text("没有核对到出纸记录", 20, ui.onSurface, true));
        TextView who = ui.text(pending.shortTitle(), 15, ui.onSurface, true);
        who.setPadding(0, ui.dp(8), 0, 0);
        body.addView(who);
        TextView detail = ui.text(reason + "\n\n这份仍保持未打印。可以再等一会儿重新核对，"
                + "或手动标记；继续下一份不会改变它的状态。", 14, ui.onSurfaceVariant, false);
        detail.setPadding(0, ui.dp(10), 0, 0);
        body.addView(detail);

        Sheet sheet = sheet("出纸未确认", scroll);
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        TextView retry = ui.button("重新核对", false);
        retry.setOnClickListener(view -> {
            sheet.dismiss();
            verifyBatch();
        });
        TextView manual = ui.button("标记已打印并继续", true);
        manual.setOnClickListener(view -> {
            sheet.dismiss();
            io.execute(() -> {
                try {
                    PaperStore.mark(this, pending, true, "manual");
                    PaperStore.unpin(this, pending);
                    pending.printed = true;
                    pending.printedAt = System.currentTimeMillis();
                    pending.source = "manual";
                    main.post(() -> {
                        verifying = false;
                        toast("已手动标记已打印");
                        applyPrintedToSnapshot(pending);
                        if (batch == null) {
                            return;
                        }
                        batch.index++;
                        if (batch.index < batch.papers.size()) {
                            launchNext();
                        } else {
                            finishBatch("全部处理完了");
                        }
                    });
                } catch (Exception error) {
                    main.post(() -> toast("状态写不进去：" + error.getMessage()));
                }
            });
        });
        TextView skip = ui.textButton("继续下一份（保持未打印）");
        skip.setVisibility(current.index + 1 < current.papers.size()
                ? View.VISIBLE : View.GONE);
        skip.setOnClickListener(view -> {
            sheet.dismiss();
            PaperStore.unpin(this, pending);
            verifying = false;
            if (batch == null) {
                return;
            }
            batch.index++;
            if (batch.index < batch.papers.size()) {
                launchNext();
            } else {
                finishBatch("队列结束，未确认的仍为未打印");
            }
        });
        TextView stop = ui.textButton("结束本次打印");
        stop.setOnClickListener(view -> {
            sheet.dismiss();
            stopBatch(null, null);
        });
        actions.addView(retry);
        actions.addView(manual);
        actions.addView(skip);
        actions.addView(stop);
        sheet.actions.addView(actions);
        sheet.show();
    }

    private void confirmStopBatch() {
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(ui.dp(22), ui.dp(4), ui.dp(22), ui.dp(8));
        body.addView(ui.text("结束本次打印？", 20, ui.onSurface, true));
        String text = batch != null && batch.merged
                ? "已经核对出纸的会保留已打印；合并任务如果还没核对，"
                + "这一批原始纸单仍为未打印。"
                : "已经核对出纸的会保留已打印；当前这份如果没确认，仍为未打印。";
        TextView detail = ui.text(text, 14, ui.onSurfaceVariant, false);
        detail.setPadding(0, ui.dp(10), 0, 0);
        body.addView(detail);
        Sheet sheet = sheet("打印", body);
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        TextView stop = ui.button("结束打印", true);
        stop.setOnClickListener(view -> {
            sheet.dismiss();
            stopBatch(null, null);
        });
        TextView cancel = ui.textButton("继续打印");
        cancel.setOnClickListener(view -> sheet.dismiss());
        actions.addView(stop);
        actions.addView(cancel);
        sheet.actions.addView(actions);
        sheet.show();
    }

    private void stopBatch(String title, String detail) {
        Batch current = batch;
        boolean previewOpen = waitingForPreview;
        batch = null;
        if (current != null) {
            if (current.merged) {
                if (!previewOpen) {
                    // 合并文件还没交给华为，或已经返回但没确认；结束就清掉任务。
                    PaperStore.unpinItems(this, current.job.items);
                    MergeJobs.remove(this, current.job);
                    pendingJobs.removeIf(job -> job.name.equals(current.job.name));
                }
                // previewOpen 时保留任务与 pin：用户可能已经在华为里点了打印，
                // 回到 App 后还能用横幅补核对，不会漏记整批。
            } else {
                Paper paper = current.current();
                if (paper != null) {
                    PaperStore.unpin(this, paper);
                }
            }
        }
        verifying = false;
        waitingForPreview = false;
        launching = false;
        verifyGeneration++;
        if (title != null) {
            toast(detail == null ? title : title + "：" + detail);
        }
        updateSelection();
        updateHeader();
        scan(true);
    }

    private void finishBatch(String message) {
        batch = null;
        verifying = false;
        waitingForPreview = false;
        launching = false;
        verifyGeneration++;
        if (message != null) {
            toast(message);
        }
        updateSelection();
        updateHeader();
        scan(true);
    }

    private void applyPrintedToSnapshot(Paper paper) {
        if (snapshot == null) {
            return;
        }
        snapshot.unprinted.removeIf(item -> item.name.equals(paper.name));
        boolean exists = false;
        for (Paper item : snapshot.printed) {
            if (item.name.equals(paper.name)) {
                exists = true;
                break;
            }
        }
        if (!exists) {
            snapshot.printed.add(paper);
        }
        snapshot.printed.sort((left, right) -> Long.compare(
                right.printedAt > 0 ? right.printedAt : right.mtime,
                left.printedAt > 0 ? left.printedAt : left.mtime));
        updateHeader();
        refreshList();
    }

    private void applyPrintedBatch(List<Paper> papers, long printedAt, String source) {
        for (Paper paper : papers) {
            paper.printed = true;
            paper.printedAt = printedAt;
            paper.source = source;
        }
        if (snapshot != null) {
            Set<String> names = new HashSet<>();
            for (Paper paper : papers) {
                names.add(paper.name);
            }
            snapshot.unprinted.removeIf(item -> names.contains(item.name));
            Set<String> existing = new HashSet<>();
            for (Paper item : snapshot.printed) {
                existing.add(item.name);
            }
            for (Paper paper : papers) {
                if (!existing.contains(paper.name)) {
                    snapshot.printed.add(paper);
                    existing.add(paper.name);
                }
            }
            snapshot.printed.sort((left, right) -> Long.compare(
                    right.printedAt > 0 ? right.printedAt : right.mtime,
                    left.printedAt > 0 ? left.printedAt : left.mtime));
        }
        updateHeader();
        refreshList();
    }

    private void updateBatchStatus() {
        if (batch == null) {
            return;
        }
        if (batch.merged) {
            status.setText("正在等待华为预览 · " + batch.papers.size() + " 份合并"
                    + (batch.pages > 0 ? " · " + batch.pages + " 页" : ""));
        } else {
            Paper paper = batch.current();
            if (paper == null) {
                return;
            }
            status.setText(String.format(Locale.CHINA,
                    "第 %d/%d 份 · %s · 等待华为预览返回",
                    batch.index + 1, batch.papers.size(), paper.shortTitle()));
        }
        updateSelection();
    }

    // ------------------------------------------------------------------ 打印包

    /** 打开知微生成的打印包：只拉起一次华为预览，返回后按包名核对整批。 */
    private void startPackPrint(PrintPack pack) {
        if (pack == null || batch != null || merging || verifying) {
            return;
        }
        if (packPreview != null) {
            toast("打印包正在华为预览里，请先返回核对");
            return;
        }
        if (!huaweiInstalled()) {
            toast("没有找到华为智慧生活，无法打开打印机");
            return;
        }
        if (!pack.file.isFile() || pack.file.length() < 1024) {
            toast("打印包文件已不在目录里，重新扫描");
            scan(true);
            return;
        }
        selected.clear();
        adapter.notifyDataSetChanged();
        status.setText("正在打开打印包 · " + pack.count() + " 份"
                + (pack.pages > 0 ? " · " + pack.pages + " 页" : ""));
        updateSelection();
        io.execute(() -> {
            Exception error = null;
            try {
                PaperStore.pinPack(this, pack);
            } catch (Exception e) {
                error = e;
            }
            final Exception finalError = error;
            main.post(() -> {
                if (finalError != null) {
                    toast("无法准备打印包：" + finalError.getMessage());
                    return;
                }
                Uri uri = PaperProvider.uriFor(pack);
                try {
                    try (java.io.InputStream ignored = getContentResolver()
                            .openInputStream(uri)) {
                        if (ignored == null) {
                            throw new IllegalStateException("打印包内容打不开");
                        }
                    }
                    grantUriPermission(HUAWEI_PKG, uri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    Intent intent = new Intent(Intent.ACTION_VIEW);
                    intent.setClassName(HUAWEI_PKG, HUAWEI_ACTIVITY);
                    intent.setDataAndType(uri, "application/pdf");
                    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    intent.setClipData(ClipData.newRawUri(pack.name, uri));
                    intent.putExtra(Intent.EXTRA_TITLE, pack.name);
                    packPreview = pack;
                    startActivityForResult(intent, REQ_PRINT);
                } catch (ActivityNotFoundException e) {
                    packPreview = null;
                    PaperStore.unpinPack(this, pack);
                    toast("打不开华为打印预览，请确认智慧生活 17+ 已安装");
                } catch (Exception e) {
                    packPreview = null;
                    PaperStore.unpinPack(this, pack);
                    toast("打印包打不开：" + e.getMessage());
                }
            });
        });
    }

    private void verifyPack(PrintPack pack) {
        if (pack == null || verifying) {
            return;
        }
        verifying = true;
        final int ticket = ++verifyGeneration;
        long since = pack.created > 0 ? pack.created * 1000L
                : Math.max(0, pack.mtime - 5_000L);
        status.setText("正在核对打印包出纸记录 · " + pack.count() + " 份"
                + (pack.pages > 0 ? " · " + pack.pages + " 页" : ""));
        io.execute(() -> watchRecord(pack.name, since, 30, ticket,
                new RecordWatcher() {
                    @Override
                    public void onFound(PrintRecords.Record record) {
                        if (!pack.manifest) {
                            PaperStore.unpinPack(MainActivity.this, pack);
                            main.post(() -> {
                                verifying = false;
                                toast("已返回 · 这个包缺少成员清单，请在纸单列表手动标记");
                                scan(true);
                            });
                            return;
                        }
                        int marked;
                        try {
                            marked = PaperStore.markPackItems(MainActivity.this, pack,
                                    record.time, "cv81");
                            PaperStore.unpinPack(MainActivity.this, pack);
                        } catch (Exception error) {
                            main.post(() -> {
                                verifying = false;
                                toast("已出纸，但打印状态写不进去："
                                        + error.getMessage());
                                showPackUnconfirmed(pack,
                                        "出纸记录已找到，但状态文件写不进去");
                            });
                            return;
                        }
                        final int done = marked;
                        main.post(() -> {
                            verifying = false;
                            String text = "已核对打印包 · 记下 " + done + " 份"
                                    + (pack.pages > 0 ? " · " + pack.pages + " 页" : "");
                            if (done < pack.count() && !pack.staleUnprinted().isEmpty()) {
                                text += "；其余源文件已更新，保持未打印";
                            }
                            toast(text);
                            scan(true);
                        });
                    }

                    @Override
                    public void onMissing(String reason) {
                        main.post(() -> {
                            if (ticket != verifyGeneration || isFinishing()) {
                                return;
                            }
                            verifying = false;
                            showPackUnconfirmed(pack, reason);
                        });
                    }
                }));
    }

    private void showPackUnconfirmed(PrintPack pack, String reason) {
        status.setText("未确认 · 打印包 " + pack.count() + " 份");
        refreshList();
        ScrollView scroll = new MaxScrollView(this,
                Math.min(ui.dp(520), getResources().getDisplayMetrics().heightPixels / 2));
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(ui.dp(22), ui.dp(4), ui.dp(22), ui.dp(8));
        body.setLayoutParams(new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        scroll.addView(body);
        body.addView(ui.text("没有核对到打印包记录", 20, ui.onSurface, true));
        TextView who = ui.text(pack.count() + " 份纸单"
                + (pack.pages > 0 ? " · " + pack.pages + " 页" : ""),
                15, ui.onSurface, true);
        who.setPadding(0, ui.dp(8), 0, 0);
        body.addView(who);
        TextView name = ui.text(pack.name, 11, ui.onSurfaceVariant, false);
        name.setPadding(0, ui.dp(3), 0, 0);
        name.setTextIsSelectable(true);
        body.addView(name);
        TextView detail = ui.text(reason + "\n\n成员纸单仍保持未打印。打印包还在目录里，"
                + "可以稍后重新核对；如果华为确实已经出纸，也可以一次把整包标为已打印。",
                14, ui.onSurfaceVariant, false);
        detail.setPadding(0, ui.dp(10), 0, 0);
        body.addView(detail);
        Sheet sheet = sheet("打印包未确认", scroll);
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        TextView retry = ui.button("重新核对", false);
        retry.setOnClickListener(view -> {
            sheet.dismiss();
            verifyPack(pack);
        });
        TextView manual = ui.button("标记整包已打印", true);
        manual.setOnClickListener(view -> {
            sheet.dismiss();
            manualMarkPack(pack);
        });
        TextView close = ui.textButton("关闭（保持未打印）");
        close.setOnClickListener(view -> {
            sheet.dismiss();
            PaperStore.unpinPack(this, pack);
            scan(true);
        });
        actions.addView(retry);
        actions.addView(manual);
        actions.addView(close);
        sheet.actions.addView(actions);
        sheet.show();
    }

    private void manualMarkPack(PrintPack pack) {
        io.execute(() -> {
            try {
                long now = System.currentTimeMillis();
                int marked = PaperStore.markPackItems(this, pack, now, "manual");
                PaperStore.unpinPack(this, pack);
                main.post(() -> {
                    String text = "已手动标记 " + marked + " 份为已打印";
                    if (marked < pack.count() && !pack.staleUnprinted().isEmpty()) {
                        text += "；其余源文件已更新，保持未打印";
                    }
                    toast(text);
                    scan(true);
                });
            } catch (Exception error) {
                main.post(() -> toast("状态写不进去：" + error.getMessage()));
            }
        });
    }

    /** 打印包详情：成员、版本状态与「整包 / 只打剩余」两个入口。 */
    private void showPackSheet(PrintPack pack) {
        ScrollView scroll = new MaxScrollView(this,
                Math.min(ui.dp(560), (int) (getResources().getDisplayMetrics()
                        .heightPixels * 0.68f)));
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(ui.dp(22), ui.dp(4), ui.dp(22), ui.dp(8));
        body.setLayoutParams(new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        scroll.addView(body);

        LinearLayout badges = new LinearLayout(this);
        badges.setOrientation(LinearLayout.HORIZONTAL);
        badges.addView(ui.badge(pack.printed ? "已打印" : pack.stale ? "含旧版" : "待打印",
                pack.printed ? ui.successContainer
                        : pack.stale ? ui.warningContainer : ui.secondaryContainer,
                pack.printed ? ui.onSuccessContainer
                        : pack.stale ? ui.onWarningContainer : ui.onSecondaryContainer));
        if (pack.pages > 0) {
            TextView pages = ui.badge(pack.pages + " 页",
                    ui.surfaceContainer, ui.onSurfaceVariant);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            params.setMargins(ui.dp(6), 0, 0, 0);
            badges.addView(pages, params);
        }
        body.addView(badges);

        TextView title = ui.text(pack.manifest
                        ? pack.count() + " 份纸单合成一份" : "知微打印包",
                24, ui.onSurface, true);
        title.setPadding(0, ui.dp(10), 0, 0);
        body.addView(title);
        TextView desc = ui.text(pack.describe() + " · " + pack.timeLabel(),
                13, ui.onSurfaceVariant, false);
        desc.setPadding(0, ui.dp(4), 0, 0);
        body.addView(desc);

        if (!pack.manifest) {
            TextView warn = ui.text("索引里缺少这个包的成员清单。仍然可以在华为预览里打印，"
                    + "但打印后无法自动把成员标为已打印。", 13,
                    ui.onWarningContainer, false);
            warn.setPadding(ui.dp(12), ui.dp(9), ui.dp(12), ui.dp(9));
            warn.setBackground(ui.rounded(ui.warningContainer, M3.RADIUS_M));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            params.setMargins(0, ui.dp(12), 0, 0);
            body.addView(warn, params);
        } else if (pack.stale) {
            TextView warn = ui.text("有 " + pack.staleCount() + " 份源文件的目录版本与包内不一致，"
                    + "包里仍是当时那一版。"
                    + "打印后只记仍与包内一致的成员，新版本会留在未打印列表里。",
                    13, ui.onWarningContainer, false);
            warn.setPadding(ui.dp(12), ui.dp(9), ui.dp(12), ui.dp(9));
            warn.setBackground(ui.rounded(ui.warningContainer, M3.RADIUS_M));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            params.setMargins(0, ui.dp(12), 0, 0);
            body.addView(warn, params);
        }

        if (pack.manifest) {
            TextView listLabel = ui.label("包内顺序");
            listLabel.setPadding(0, ui.dp(14), 0, ui.dp(2));
            body.addView(listLabel);
            for (int index = 0; index < pack.items.size(); index++) {
                body.addView(packItemRow(index + 1, pack.items.get(index)));
            }
        }

        TextView pathLabel = ui.label("位置");
        pathLabel.setPadding(0, ui.dp(12), 0, 0);
        body.addView(pathLabel);
        TextView path = ui.text(PaperStore.DIR_NAME + "/" + pack.path, 11,
                ui.onSurfaceVariant, false);
        path.setPadding(0, ui.dp(2), 0, 0);
        path.setTextIsSelectable(true);
        body.addView(path);

        Sheet sheet = sheet("打印包", scroll);
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        TextView print = ui.button(pack.printed ? "重新打印这个包" : "打印这个包", true);
        print.setOnClickListener(view -> {
            sheet.dismiss();
            startPackPrint(pack);
        });
        actions.addView(print);
        List<PrintPack.Item> remaining = pack.currentUnprinted();
        if (!pack.stale && remaining.size() > 0 && !pack.printed
                && remaining.size() < pack.count()) {
            TextView rest = ui.button("只打剩余 " + remaining.size() + " 份", false);
            rest.setOnClickListener(view -> {
                sheet.dismiss();
                List<Paper> papers = new ArrayList<>();
                for (PrintPack.Item item : remaining) {
                    if (item.paper != null) {
                        papers.add(item.paper);
                    }
                }
                if (papers.isEmpty()) {
                    toast("剩余纸单已不在目录里");
                    scan(true);
                } else if (papers.size() == 1) {
                    setTab(TAB_UNPRINTED);
                    startSequential(papers);
                } else {
                    setTab(TAB_UNPRINTED);
                    startMerged(papers);
                }
            });
            actions.addView(rest);
        }
        if (pack.manifest && !pack.printed) {
            TextView mark = ui.textButton("标记整包已打印");
            mark.setOnClickListener(view -> {
                sheet.dismiss();
                manualMarkPack(pack);
            });
            actions.addView(mark);
        }
        TextView close = ui.textButton("关闭");
        close.setOnClickListener(view -> sheet.dismiss());
        actions.addView(close);
        sheet.actions.addView(actions);
        sheet.show();
    }

    private View packItemRow(int order, PrintPack.Item item) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.TOP);
        row.setPadding(0, ui.dp(8), 0, ui.dp(8));
        TextView number = ui.text(String.valueOf(order), 13, ui.onPrimary, true);
        number.setGravity(Gravity.CENTER);
        number.setBackground(ui.rounded(ui.primary, 14));
        row.addView(number, new LinearLayout.LayoutParams(ui.dp(28), ui.dp(28)));
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(ui.dp(12), 0, 0, 0);
        TextView title = ui.text(item.title(), 15, ui.onSurface, true);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        column.addView(title);
        String identity = item.identityLine();
        if (!identity.isEmpty()) {
            TextView meta = ui.text(identity, 12, ui.onSurfaceVariant, false);
            meta.setPadding(0, ui.dp(2), 0, 0);
            column.addView(meta);
        }
        String state = item.printed ? "已打印"
                : item.stale ? "源文件已更新" : "未打印";
        TextView status = ui.text(state, 11,
                item.printed ? ui.success : item.stale ? ui.onWarningContainer
                        : ui.onSurfaceVariant, false);
        status.setPadding(0, ui.dp(3), 0, 0);
        column.addView(status);
        row.addView(column, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.setContentDescription("第 " + order + " 份，" + item.spoken());
        return row;
    }

    // ------------------------------------------------------------------ 合并任务恢复

    private void verifyPendingJob(MergeJobs.Job job) {
        if (job == null || batch != null || merging || verifying) {
            return;
        }
        verifying = true;
        final int ticket = ++verifyGeneration;
        status.setText("正在核对合并任务 · " + job.count() + " 份");
        io.execute(() -> watchRecord(job.name, job.createdAt, 20, ticket,
                new RecordWatcher() {
                    @Override
                    public void onFound(PrintRecords.Record record) {
                        try {
                            PaperStore.markItems(MainActivity.this, job.items, record.time, "cv81");
                            PaperStore.unpinItems(MainActivity.this, job.items);
                            MergeJobs.remove(MainActivity.this, job);
                        } catch (Exception error) {
                            main.post(() -> {
                                verifying = false;
                                toast("状态写不进去：" + error.getMessage());
                                showJobUnconfirmed(job, "出纸记录已找到，但状态文件写不进去");
                            });
                            return;
                        }
                        main.post(() -> {
                            verifying = false;
                            pendingJobs.removeIf(item -> item.name.equals(job.name));
                            toast("已补记 " + job.count() + " 份纸单");
                            scan(true);
                        });
                    }

                    @Override
                    public void onMissing(String reason) {
                        main.post(() -> {
                            if (ticket != verifyGeneration || isFinishing()) {
                                return;
                            }
                            verifying = false;
                            showJobUnconfirmed(job, reason);
                        });
                    }
                }));
    }

    private void showJobUnconfirmed(MergeJobs.Job job, String reason) {
        ScrollView scroll = new MaxScrollView(this,
                Math.min(ui.dp(520), getResources().getDisplayMetrics().heightPixels / 2));
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(ui.dp(22), ui.dp(4), ui.dp(22), ui.dp(8));
        body.setLayoutParams(new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        scroll.addView(body);
        body.addView(ui.text("还没有核对到这次合并打印", 20, ui.onSurface, true));
        TextView who = ui.text(job.count() + " 份纸单"
                + (job.pages > 0 ? " · " + job.pages + " 页" : ""), 15, ui.onSurface, true);
        who.setPadding(0, ui.dp(8), 0, 0);
        body.addView(who);
        TextView detail = ui.text(reason + "\n\n原始纸单仍保持未打印。可以稍后重新核对；"
                + "如果确认已经出纸，也可以一次把整批标为已打印。",
                14, ui.onSurfaceVariant, false);
        detail.setPadding(0, ui.dp(10), 0, 0);
        body.addView(detail);
        Sheet sheet = sheet("出纸未确认", scroll);
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        TextView retry = ui.button("重新核对", false);
        retry.setOnClickListener(view -> {
            sheet.dismiss();
            verifyPendingJob(job);
        });
        TextView manual = ui.button("标记 " + job.count() + " 份已打印", true);
        manual.setOnClickListener(view -> {
            sheet.dismiss();
            io.execute(() -> {
                try {
                    long now = System.currentTimeMillis();
                    PaperStore.markItems(this, job.items, now, "manual");
                    PaperStore.unpinItems(this, job.items);
                    MergeJobs.remove(this, job);
                    main.post(() -> {
                        pendingJobs.removeIf(item -> item.name.equals(job.name));
                        toast("已标记 " + job.count() + " 份为已打印");
                        scan(true);
                    });
                } catch (Exception error) {
                    main.post(() -> toast("状态写不进去：" + error.getMessage()));
                }
            });
        });
        TextView discard = ui.textButton("放弃核对（保持未打印）");
        discard.setOnClickListener(view -> {
            sheet.dismiss();
            abandonPendingJob(job);
        });
        actions.addView(retry);
        actions.addView(manual);
        actions.addView(discard);
        sheet.actions.addView(actions);
        sheet.show();
    }

    private void abandonPendingJob(MergeJobs.Job job) {
        if (job == null || batch != null || merging) {
            return;
        }
        if (verifying) {
            toast("正在核对，请稍等");
            return;
        }
        io.execute(() -> {
            PaperStore.unpinItems(this, job.items);
            MergeJobs.remove(this, job);
            main.post(() -> {
                pendingJobs.removeIf(item -> item.name.equals(job.name));
                toast("已放弃这次合并任务的核对，原始纸单仍为未打印");
                updateHeader();
                scan(true);
            });
        });
    }

    // ------------------------------------------------------------------ 设置与纸单动作

    private void showSettings() {
        ScrollView scroll = new MaxScrollView(this,
                Math.min(ui.dp(430), getResources().getDisplayMetrics().heightPixels / 2));
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(ui.dp(22), ui.dp(4), ui.dp(22), ui.dp(10));
        body.setLayoutParams(new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        scroll.addView(body);

        addSetting(body, "纸单目录", PaperStore.root().getAbsolutePath(),
                "文件访问", PaperStore.storageAllowed(this) ? "已授予" : "未授予",
                PaperStore.storageAllowed(this) ? null : "授予", () -> openStorageSettings());
        addSetting(body, "Root", RootShell.available(this) ? "已就绪" : "未就绪",
                "华为智慧生活", huaweiInstalled() ? "已安装" : "未找到",
                localRoot ? "重新检查" : "检查 root", this::checkRootNow);
        addSetting(body, "打印记录", recordError == null
                        ? (records == null ? "尚未读取" : "最近读取 " + records.size() + " 条")
                        : recordError,
                "版本", versionName(), null, null);
        boolean canClearMerge = pendingJobs.isEmpty() && batch == null && !merging;
        addSetting(body, "合并打印", "多选时自动拼成一份 PDF；华为预览里只点一次「开始打印」",
                "合并缓存", pendingJobs.size() + " 个待核对任务 · "
                        + bytesLabel(MergeJobs.cacheBytes(this)),
                canClearMerge ? "清理缓存" : null,
                canClearMerge ? this::confirmClearMergeCache : null);
        if (snapshot != null) {
            int pendingPacks = 0;
            for (PrintPack pack : snapshot.packs) {
                if (!pack.printed) {
                    pendingPacks++;
                }
            }
            addSetting(body, "打印包", "知微把同一批纸单合成一份 PDF，放到 打印包/；"
                            + "这里点一次就能整批出纸，核对后自动回写成员状态。",
                    "当前", snapshot.packs.size() + " 个 · " + pendingPacks + " 个待打印",
                    null, null);
        }
        if (snapshot != null) {
            String indexValue;
            if (snapshot.index.error != null) {
                indexValue = snapshot.index.error;
            } else if (snapshot.index.updatedAt <= 0) {
                indexValue = "还没有索引；只按文件名认单";
            } else {
                indexValue = "已收录 " + snapshot.index.size() + " 份纸单 · "
                        + snapshot.index.packCount() + " 个打印包 · 更新于 "
                        + new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)
                        .format(new Date(snapshot.index.updatedAt));
            }
            addSetting(body, "纸单索引", indexValue,
                    "索引内容", "供应商 · 部位 · 第几序 · 看板 · 出库单 · 出单时间", null, null);
        }
        TextView policy = ui.text("清理策略", 12, ui.onSurfaceVariant, true);
        policy.setPadding(0, ui.dp(18), 0, ui.dp(6));
        body.addView(policy);
        body.addView(ui.text("知微只删除 App 已核对出纸、且文件时间超过保留天数的纸单。"
                + "未打印或状态对不上的会一直保留。", 14, ui.onSurfaceVariant, false));

        TextView close = ui.button("完成", true);
        Sheet sheet = sheet("设置与诊断", scroll);
        close.setOnClickListener(view -> sheet.dismiss());
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        actions.addView(close);
        sheet.actions.addView(actions);
        sheet.show();
    }

    private void confirmClearMergeCache() {
        if (batch != null || merging || verifying || !pendingJobs.isEmpty()) {
            toast("还有正在使用的合并任务，暂时不能清缓存");
            return;
        }
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(ui.dp(22), ui.dp(4), ui.dp(22), ui.dp(8));
        body.addView(ui.text("清理合并缓存？", 20, ui.onSurface, true));
        TextView detail = ui.text("只删除 App 私有目录里的合并 PDF，原始纸单和打印状态都不受影响。"
                + "当前没有待核对任务。", 14, ui.onSurfaceVariant, false);
        detail.setPadding(0, ui.dp(10), 0, 0);
        body.addView(detail);
        Sheet sheet = sheet("合并缓存", body);
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        TextView clear = ui.button("清理 " + bytesLabel(MergeJobs.cacheBytes(this)), true);
        clear.setOnClickListener(view -> {
            sheet.dismiss();
            io.execute(() -> {
                MergeJobs.clearAll(this);
                main.post(() -> {
                    toast("已清理合并缓存");
                    updateHeader();
                });
            });
        });
        TextView cancel = ui.textButton("取消");
        cancel.setOnClickListener(view -> sheet.dismiss());
        actions.addView(clear);
        actions.addView(cancel);
        sheet.actions.addView(actions);
        sheet.show();
    }

    private void addSetting(LinearLayout body, String title, String value,
                            String title2, String value2, String action, Runnable run) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(0, ui.dp(14), 0, ui.dp(10));
        body.addView(row);
        row.addView(ui.label(title));
        TextView text = ui.text(value, 14, ui.onSurface, false);
        text.setPadding(0, ui.dp(3), 0, 0);
        text.setTextIsSelectable(true);
        row.addView(text);
        if (title2 != null) {
            TextView second = ui.label(title2);
            second.setPadding(0, ui.dp(12), 0, 0);
            row.addView(second);
            TextView valueText = ui.text(value2, 14, ui.onSurface, false);
            valueText.setPadding(0, ui.dp(3), 0, 0);
            row.addView(valueText);
        }
        if (action != null && run != null) {
            TextView button = ui.textButton(action);
            button.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            button.setPadding(0, ui.dp(8), 0, 0);
            button.setOnClickListener(view -> run.run());
            row.addView(button);
        }
        View line = new View(this);
        line.setBackgroundColor(ui.outlineVariant);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(1));
        params.setMargins(0, ui.dp(8), 0, 0);
        body.addView(line, params);
    }

    private void showPaperSheet(Paper paper) {
        ScrollView scroll = new MaxScrollView(this,
                Math.min(ui.dp(560), (int) (getResources().getDisplayMetrics().heightPixels * 0.68f)));
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(ui.dp(22), ui.dp(4), ui.dp(22), ui.dp(8));
        body.setLayoutParams(new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        scroll.addView(body);

        LinearLayout badges = new LinearLayout(this);
        badges.setOrientation(LinearLayout.HORIZONTAL);
        badges.addView(ui.badge(paper.label,
                paper.isDelivery() ? ui.tertiaryContainer : ui.secondaryContainer,
                paper.isDelivery() ? ui.onTertiaryContainer : ui.onSecondaryContainer));
        if (!paper.direction.isEmpty()) {
            TextView direction = ui.badge("方向 " + paper.direction,
                    ui.surfaceContainer, ui.onSurfaceVariant);
            direction.setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            params.setMargins(ui.dp(6), 0, 0, 0);
            badges.addView(direction, params);
        }
        if (paper.printed) {
            TextView status = ui.badge(paper.printedAt > 0
                            ? "已打印 " + paper.printedLabel() : "已打印",
                    ui.successContainer, ui.onSuccessContainer);
            status.setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            params.setMargins(ui.dp(6), 0, 0, 0);
            badges.addView(status, params);
        }
        body.addView(badges);

        TextView title = ui.text(paper.title(), 24, ui.onSurface, true);
        title.setPadding(0, ui.dp(10), 0, 0);
        if (Build.VERSION.SDK_INT >= 28) {
            title.setAccessibilityHeading(true);
        }
        body.addView(title);

        if (!paper.board.isEmpty()) {
            addIdentity(body, "看板 · 点按复制", paper.board, 22);
        }
        if (!paper.outbound.isEmpty()) {
            addIdentity(body, paper.isDelivery() ? "关联出库单" : "出库单 · 点按复制",
                    paper.outbound, 15);
        }

        if (!paper.summary.isEmpty()) {
            TextView summary = ui.text(paper.summary, 13, ui.onSecondaryContainer, false);
            summary.setPadding(ui.dp(12), ui.dp(9), ui.dp(12), ui.dp(9));
            summary.setBackground(ui.rounded(ui.secondaryContainer, M3.RADIUS_M));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            params.setMargins(0, ui.dp(12), 0, 0);
            body.addView(summary, params);
        }

        LinearLayout firstRow = ui.row();
        firstRow.setPadding(0, ui.dp(12), 0, 0);
        firstRow.addView(factCell(paper.created > 0 ? "出单" : "落盘", paper.fullTimeLabel()),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        firstRow.addView(factCell("文件", paper.sizeLabel()),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        body.addView(firstRow);
        LinearLayout secondRow = ui.row();
        secondRow.setPadding(0, ui.dp(10), 0, 0);
        secondRow.addView(factCell("状态", paper.printed
                        ? (paper.printedAt > 0 ? "已打印 " + paper.printedLabel() : "已打印")
                        : "未打印"),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        secondRow.addView(factCell("方向", paper.direction.isEmpty() ? "—" : paper.direction),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        body.addView(secondRow);
        TextView pathLabel = ui.label("位置");
        pathLabel.setPadding(0, ui.dp(10), 0, 0);
        body.addView(pathLabel);
        TextView path = ui.text(paper.path, 11, ui.onSurfaceVariant, false);
        path.setPadding(0, ui.dp(2), 0, 0);
        path.setTextIsSelectable(true);
        path.setMaxLines(2);
        path.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        body.addView(path);

        ImageView preview = new ImageView(this);
        preview.setAdjustViewBounds(true);
        preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        preview.setBackground(ui.rounded(ui.surfaceContainer, M3.RADIUS_M));
        preview.setContentDescription("纸单第一页预览");
        preview.setVisibility(View.GONE);
        LinearLayout.LayoutParams previewParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        previewParams.setMargins(0, ui.dp(14), 0, 0);
        body.addView(preview, previewParams);
        TextView caption = ui.text("", 11, ui.onSurfaceVariant, false);
        caption.setPadding(0, ui.dp(5), 0, 0);
        caption.setVisibility(View.GONE);
        body.addView(caption);

        Sheet sheet = sheet("纸单详情", scroll);
        final Bitmap[] rendered = new Bitmap[1];
        sheet.dialog.setOnDismissListener(dialog -> {
            if (rendered[0] != null) {
                rendered[0].recycle();
                rendered[0] = null;
            }
        });
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        if (paper.printed) {
            TextView reprint = ui.button("重新打印", true);
            reprint.setOnClickListener(view -> {
                if (blockedByBatch()) {
                    return;
                }
                sheet.dismiss();
                startSequential(java.util.Collections.singletonList(paper));
            });
            TextView mark = ui.textButton("标记未打印");
            mark.setOnClickListener(view -> {
                if (blockedByBatch()) {
                    return;
                }
                sheet.dismiss();
                io.execute(() -> {
                    try {
                        PaperStore.mark(this, paper, false, "manual");
                        main.post(() -> {
                            toast("已标记未打印");
                            scan(true);
                        });
                    } catch (Exception error) {
                        main.post(() -> toast("状态写不进去：" + error.getMessage()));
                    }
                });
            });
            actions.addView(reprint);
            actions.addView(mark);
        } else {
            TextView printOne = ui.button("打印这一份", true);
            printOne.setOnClickListener(view -> {
                if (blockedByBatch()) {
                    return;
                }
                sheet.dismiss();
                startSequential(java.util.Collections.singletonList(paper));
            });
            TextView mark = ui.textButton("标记已打印");
            mark.setOnClickListener(view -> {
                if (blockedByBatch()) {
                    return;
                }
                sheet.dismiss();
                io.execute(() -> {
                    try {
                        PaperStore.mark(this, paper, true, "manual");
                        main.post(() -> {
                            toast("已标记已打印");
                            scan(true);
                        });
                    } catch (Exception error) {
                        main.post(() -> toast("状态写不进去：" + error.getMessage()));
                    }
                });
            });
            actions.addView(printOne);
            actions.addView(mark);
        }
        TextView close = ui.textButton("关闭");
        close.setOnClickListener(view -> sheet.dismiss());
        actions.addView(close);
        sheet.actions.addView(actions);
        sheet.show();

        // 预览只读本地文件；失败就安静地不显示，不挡打印。
        final int width = Math.min(ui.dp(300) * 3,
                getResources().getDisplayMetrics().widthPixels - ui.dp(88));
        io.execute(() -> {
            final PaperPreview.Result result;
            try {
                result = PaperPreview.render(paper.file, width);
            } catch (Exception ignored) {
                return;
            }
            main.post(() -> {
                if (!sheet.dialog.isShowing()) {
                    result.bitmap.recycle();
                    return;
                }
                rendered[0] = result.bitmap;
                preview.setImageBitmap(result.bitmap);
                preview.setVisibility(View.VISIBLE);
                caption.setText("第 1 页 · 共 " + result.pages + " 页");
                caption.setVisibility(View.VISIBLE);
            });
        });
    }

    /** 点按可复制的单号：看板与出库单是现场最常报给别人的两项。 */
    private void addIdentity(LinearLayout body, String label, String value, float sizeSp) {
        TextView caption = ui.label(label);
        caption.setPadding(0, ui.dp(12), 0, 0);
        body.addView(caption);
        TextView text = ui.text(value, sizeSp, ui.onSurface, true);
        text.setTypeface(Typeface.create("monospace", Typeface.BOLD));
        text.setPadding(0, ui.dp(2), 0, 0);
        text.setTextIsSelectable(true);
        text.setContentDescription(label.replace(" · 点按复制", "") + " " + value + "，点按复制");
        text.setOnClickListener(view -> {
            ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (clipboard != null) {
                clipboard.setPrimaryClip(ClipData.newPlainText(label, value));
                toast("已复制 " + value);
            }
        });
        body.addView(text);
    }

    private LinearLayout factCell(String label, String value) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.addView(ui.label(label));
        TextView text = ui.text(value, 14, ui.onSurface, false);
        text.setPadding(0, ui.dp(2), 0, 0);
        text.setTextIsSelectable(true);
        cell.addView(text);
        return cell;
    }

    private Sheet sheet(String title, View content) {
        Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout surface = new LinearLayout(this);
        surface.setOrientation(LinearLayout.VERTICAL);
        surface.setPadding(0, ui.dp(10), 0, 0);
        surface.setBackground(roundTop(ui.surfaceLow));
        View handle = new View(this);
        handle.setBackground(ui.rounded(ui.outlineVariant, 2));
        LinearLayout.LayoutParams handleParams = new LinearLayout.LayoutParams(ui.dp(36), ui.dp(4));
        handleParams.gravity = Gravity.CENTER_HORIZONTAL;
        handleParams.setMargins(0, 0, 0, ui.dp(12));
        surface.addView(handle, handleParams);
        TextView heading = ui.text(title, 13, ui.onSurfaceVariant, true);
        heading.setPadding(ui.dp(22), 0, ui.dp(22), ui.dp(4));
        surface.addView(heading);
        surface.addView(content);
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        actions.setPadding(ui.dp(22), ui.dp(6), ui.dp(22), ui.dp(14));
        surface.addView(actions);
        dialog.setContentView(surface);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawableResource(android.R.color.transparent);
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            window.setGravity(Gravity.BOTTOM);
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setDimAmount(0.48f);
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        return new Sheet(dialog, actions);
    }

    private static final class Sheet {
        final Dialog dialog;
        final LinearLayout actions;

        Sheet(Dialog dialog, LinearLayout actions) {
            this.dialog = dialog;
            this.actions = actions;
        }

        void show() {
            dialog.show();
        }

        void dismiss() {
            dialog.dismiss();
        }
    }

    private GradientDrawable roundTop(int color) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        float radius = ui.dp(28);
        shape.setCornerRadii(new float[]{radius, radius, radius, radius, 0, 0, 0, 0});
        return shape;
    }

    private void openStorageSettings() {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                Intent intent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + getPackageName()));
                startActivityForResult(intent, REQ_STORAGE);
                return;
            } catch (Exception ignored) {
                // 有些 ROM 只认总列表。
            }
            try {
                startActivityForResult(new Intent(
                        Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION), REQ_STORAGE);
                return;
            } catch (Exception ignored) {
                // 落到应用详情。
            }
        } else {
            requestPermissions(new String[]{
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
            }, REQ_LEGACY_STORAGE);
            return;
        }
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName())));
        } catch (Exception error) {
            toast("打不开系统设置，请手动授予文件访问");
        }
    }

    private boolean huaweiInstalled() {
        try {
            getPackageManager().getActivityInfo(
                    new ComponentName(HUAWEI_PKG, HUAWEI_ACTIVITY), 0);
            return true;
        } catch (Exception ignored) {
            try {
                getPackageManager().getPackageInfo(HUAWEI_PKG, 0);
                return true;
            } catch (Exception error) {
                return false;
            }
        }
    }

    private String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception ignored) {
            return "1.4.0";
        }
    }

    private void toast(String message) {
        if (message == null || message.isEmpty()) {
            return;
        }
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private String bytesLabel(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024 * 1024) {
            return String.format(Locale.CHINA, "%.0f KB", bytes / 1024.0);
        }
        return String.format(Locale.CHINA, "%.1f MB", bytes / (1024.0 * 1024.0));
    }

    private static FrameLayout.LayoutParams match() {
        return new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
    }

    /** 高度封顶、内容少时自动收起的弹层滚动区。 */
    private static final class MaxScrollView extends ScrollView {
        private final int maxHeight;

        MaxScrollView(Context context, int maxHeight) {
            super(context);
            this.maxHeight = Math.max(1, maxHeight);
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            super.onMeasure(widthMeasureSpec,
                    MeasureSpec.makeMeasureSpec(maxHeight, MeasureSpec.AT_MOST));
        }
    }

    // ------------------------------------------------------------------ 列表

    private final class PackAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return visiblePacks.size();
        }

        @Override
        public PrintPack getItem(int position) {
            return visiblePacks.get(position);
        }

        @Override
        public long getItemId(int position) {
            return visiblePacks.get(position).name.hashCode();
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            Holder holder;
            if (convertView == null) {
                LinearLayout wrap = new LinearLayout(MainActivity.this);
                wrap.setPadding(ui.dp(2), ui.dp(3), ui.dp(2), ui.dp(3));
                LinearLayout row = new LinearLayout(MainActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(ui.dp(12), ui.dp(11), ui.dp(10), ui.dp(11));
                row.setMinimumHeight(ui.dp(92));
                row.setFocusable(true);
                row.setClickable(true);
                wrap.addView(row, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));

                FrameLayout lead = new FrameLayout(MainActivity.this);
                TextView mark = ui.text("", 13, ui.onPrimary, true);
                mark.setGravity(Gravity.CENTER);
                mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                FrameLayout.LayoutParams markParams = new FrameLayout.LayoutParams(
                        ui.dp(32), ui.dp(32));
                markParams.gravity = Gravity.CENTER;
                lead.addView(mark, markParams);
                row.addView(lead, new LinearLayout.LayoutParams(ui.dp(44), ui.dp(48)));

                LinearLayout column = new LinearLayout(MainActivity.this);
                column.setOrientation(LinearLayout.VERTICAL);
                column.setPadding(ui.dp(4), 0, ui.dp(6), 0);
                TextView name = ui.text("", 16, ui.onSurface, true);
                name.setMaxLines(2);
                name.setEllipsize(TextUtils.TruncateAt.END);
                TextView meta = ui.text("", 12, ui.onSurfaceVariant, false);
                meta.setPadding(0, ui.dp(3), 0, 0);
                meta.setMaxLines(1);
                meta.setEllipsize(TextUtils.TruncateAt.END);
                meta.setTypeface(Typeface.create("monospace", Typeface.NORMAL));
                TextView summary = ui.text("", 11, ui.onSurfaceVariant, false);
                summary.setPadding(0, ui.dp(3), 0, 0);
                summary.setMaxLines(2);
                summary.setEllipsize(TextUtils.TruncateAt.END);
                LinearLayout badges = new LinearLayout(MainActivity.this);
                badges.setOrientation(LinearLayout.HORIZONTAL);
                badges.setGravity(Gravity.CENTER_VERTICAL);
                badges.setPadding(0, ui.dp(7), 0, 0);
                TextView status = ui.badge("", ui.secondaryContainer,
                        ui.onSecondaryContainer);
                badges.addView(status);
                TextView pages = ui.text("", 11, ui.onSurfaceVariant, false);
                pages.setPadding(ui.dp(7), 0, 0, 0);
                badges.addView(pages);
                column.addView(name);
                column.addView(meta);
                column.addView(summary);
                column.addView(badges);
                row.addView(column, new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                TextView right = ui.text("", 11, ui.onSurfaceVariant, true);
                right.setGravity(Gravity.END);
                right.setMinWidth(ui.dp(42));
                row.addView(right);

                ImageView more = new ImageView(MainActivity.this);
                more.setImageResource(R.drawable.ic_more);
                more.setImageTintList(android.content.res.ColorStateList.valueOf(
                        ui.onSurfaceVariant));
                more.setScaleType(ImageView.ScaleType.CENTER);
                more.setContentDescription("打印包详情");
                more.setClickable(true);
                more.setFocusable(true);
                more.setMinimumWidth(ui.dp(40));
                more.setMinimumHeight(ui.dp(48));
                more.setPadding(ui.dp(8), ui.dp(12), 0, ui.dp(12));
                more.setBackground(ui.ripple(Color.TRANSPARENT, 20, ui.onSurface));
                row.addView(more, new LinearLayout.LayoutParams(ui.dp(40), ui.dp(48)));

                holder = new Holder(row, lead, mark, name, meta, summary, status,
                        pages, right, more);
                wrap.setTag(holder);
                convertView = wrap;
            } else {
                holder = (Holder) convertView.getTag();
            }

            PrintPack pack = visiblePacks.get(position);
            holder.mark.setText(pack.count() > 0 ? String.valueOf(pack.count()) : "!");
            holder.mark.setTextColor(pack.printed ? ui.onSuccessContainer
                    : pack.stale ? ui.onWarningContainer : ui.onPrimary);
            holder.mark.setBackground(ui.rounded(pack.printed ? ui.successContainer
                    : pack.stale ? ui.warningContainer : ui.primary, 16));
            holder.name.setText(pack.title());
            holder.meta.setText(pack.timeLabel() + " · " + pack.sizeLabel());
            String summary;
            if (!pack.manifest) {
                summary = "索引缺少成员清单，打印后需手动标记";
            } else if (pack.stale) {
                summary = "有 " + pack.staleCount() + " 份源文件已更新，包里是旧版";
            } else if (pack.printedCount > 0 && !pack.printed) {
                summary = "已打印 " + pack.printedCount + "/" + pack.count()
                        + " 份，可只打剩余";
            } else {
                summary = "按出单顺序合成一份 PDF，华为预览点一次即可整批出纸";
            }
            holder.summary.setText(summary);
            holder.status.setText(pack.statusLabel());
            holder.status.setBackground(ui.rounded(pack.printed ? ui.successContainer
                    : pack.stale ? ui.warningContainer : ui.secondaryContainer,
                    M3.RADIUS_S));
            holder.status.setTextColor(pack.printed ? ui.onSuccessContainer
                    : pack.stale ? ui.onWarningContainer : ui.onSecondaryContainer);
            holder.pages.setText(pack.pages > 0 ? pack.pages + " 页" : "");
            holder.right.setText(pack.printed ? "已打印" : "待打印");
            holder.right.setTextColor(pack.printed ? ui.success : ui.onSurfaceVariant);
            holder.row.setBackground(ui.rounded(ui.surfaceLow, M3.RADIUS_L));
            holder.row.setContentDescription(pack.spoken());
            holder.row.setOnClickListener(view -> showPackSheet(pack));
            holder.row.setOnLongClickListener(view -> {
                showPackSheet(pack);
                return true;
            });
            holder.more.setOnClickListener(view -> showPackSheet(pack));
            return convertView;
        }

        private final class Holder {
            final LinearLayout row;
            final FrameLayout lead;
            final TextView mark;
            final TextView name;
            final TextView meta;
            final TextView summary;
            final TextView status;
            final TextView pages;
            final TextView right;
            final ImageView more;

            Holder(LinearLayout row, FrameLayout lead, TextView mark, TextView name,
                   TextView meta, TextView summary, TextView status, TextView pages,
                   TextView right, ImageView more) {
                this.row = row;
                this.lead = lead;
                this.mark = mark;
                this.name = name;
                this.meta = meta;
                this.summary = summary;
                this.status = status;
                this.pages = pages;
                this.right = right;
                this.more = more;
            }
        }
    }

    private final class PaperAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return visible.size();
        }

        @Override
        public Paper getItem(int position) {
            return visible.get(position);
        }

        @Override
        public long getItemId(int position) {
            return visible.get(position).name.hashCode();
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            Holder holder;
            if (convertView == null) {
                LinearLayout wrap = new LinearLayout(MainActivity.this);
                wrap.setPadding(ui.dp(2), ui.dp(3), ui.dp(2), ui.dp(3));
                LinearLayout row = new LinearLayout(MainActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(ui.dp(12), ui.dp(11), ui.dp(10), ui.dp(11));
                row.setMinimumHeight(ui.dp(92));
                row.setFocusable(true);
                row.setClickable(true);
                wrap.addView(row, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

                FrameLayout lead = new FrameLayout(MainActivity.this);
                TextView mark = ui.text("", 12, ui.onPrimary, true);
                mark.setGravity(Gravity.CENTER);
                mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                FrameLayout.LayoutParams markParams = new FrameLayout.LayoutParams(
                        ui.dp(27), ui.dp(27));
                markParams.gravity = Gravity.CENTER;
                lead.addView(mark, markParams);
                row.addView(lead, new LinearLayout.LayoutParams(ui.dp(40), ui.dp(48)));

                LinearLayout column = new LinearLayout(MainActivity.this);
                column.setOrientation(LinearLayout.VERTICAL);
                column.setPadding(ui.dp(4), 0, ui.dp(6), 0);
                TextView name = ui.text("", 16, ui.onSurface, true);
                name.setMaxLines(2);
                name.setEllipsize(TextUtils.TruncateAt.END);
                TextView meta = ui.text("", 12, ui.onSurfaceVariant, false);
                meta.setPadding(0, ui.dp(3), 0, 0);
                meta.setMaxLines(1);
                meta.setEllipsize(TextUtils.TruncateAt.END);
                meta.setTypeface(Typeface.create("monospace", Typeface.NORMAL));
                TextView summary = ui.text("", 11, ui.onSurfaceVariant, false);
                summary.setPadding(0, ui.dp(3), 0, 0);
                summary.setMaxLines(2);
                summary.setEllipsize(TextUtils.TruncateAt.END);
                LinearLayout badges = new LinearLayout(MainActivity.this);
                badges.setOrientation(LinearLayout.HORIZONTAL);
                badges.setGravity(Gravity.CENTER_VERTICAL);
                badges.setPadding(0, ui.dp(7), 0, 0);
                TextView kind = ui.badge("", ui.secondaryContainer, ui.onSecondaryContainer);
                badges.addView(kind);
                TextView linked = ui.text("", 11, ui.onSurfaceVariant, false);
                linked.setTypeface(Typeface.create("monospace", Typeface.NORMAL));
                linked.setPadding(ui.dp(7), 0, ui.dp(6), 0);
                linked.setMaxLines(1);
                linked.setEllipsize(TextUtils.TruncateAt.END);
                badges.addView(linked, new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                TextView status = ui.badge("", ui.secondaryContainer, ui.onSecondaryContainer);
                badges.addView(status);
                column.addView(name);
                column.addView(meta);
                column.addView(summary);
                column.addView(badges);
                row.addView(column, new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                TextView right = ui.text("", 11, ui.onSurfaceVariant, true);
                right.setGravity(Gravity.END);
                right.setMinWidth(ui.dp(42));
                row.addView(right);

                ImageView more = new ImageView(MainActivity.this);
                more.setImageResource(R.drawable.ic_more);
                more.setImageTintList(android.content.res.ColorStateList.valueOf(
                        ui.onSurfaceVariant));
                more.setScaleType(ImageView.ScaleType.CENTER);
                more.setContentDescription("纸单详情与操作");
                more.setClickable(true);
                more.setFocusable(true);
                more.setMinimumWidth(ui.dp(40));
                more.setMinimumHeight(ui.dp(48));
                more.setPadding(ui.dp(8), ui.dp(12), 0, ui.dp(12));
                more.setBackground(ui.ripple(Color.TRANSPARENT, 20, ui.onSurface));
                row.addView(more, new LinearLayout.LayoutParams(ui.dp(40), ui.dp(48)));

                holder = new Holder(row, lead, mark, name, meta, summary, kind, linked, status,
                        right, more);
                wrap.setTag(holder);
                convertView = wrap;
            } else {
                holder = (Holder) convertView.getTag();
            }

            Paper paper = visible.get(position);
            Integer order = selectionOrder.get(paper.name);
            boolean isSelected = order != null;
            holder.name.setText(paper.title());
            String identity = paper.identityLine();
            holder.meta.setText(identity);
            holder.meta.setVisibility(identity.isEmpty() ? View.GONE : View.VISIBLE);
            String summary = paper.summaryLine();
            holder.summary.setText(summary);
            holder.summary.setVisibility(summary.isEmpty() ? View.GONE : View.VISIBLE);
            holder.lead.setVisibility(tab == TAB_UNPRINTED ? View.VISIBLE : View.GONE);
            if (isSelected) {
                holder.mark.setText(String.valueOf(order));
                holder.mark.setTextColor(ui.onPrimary);
                holder.mark.setBackground(ui.rounded(ui.primary, 14));
            } else {
                holder.mark.setText("");
                holder.mark.setBackground(ui.stroked(ui.surfaceLow, 14, ui.outline, 1.5f));
            }
            holder.kind.setText(paper.label);
            holder.kind.setBackground(ui.rounded(
                    paper.isDelivery() ? ui.tertiaryContainer : ui.secondaryContainer, 9));
            holder.kind.setTextColor(paper.isDelivery()
                    ? ui.onTertiaryContainer : ui.onSecondaryContainer);
            String linked = paper.outbound;
            holder.linked.setText(linked);
            holder.linked.setVisibility(linked.isEmpty() ? View.GONE : View.VISIBLE);
            holder.status.setText(paper.printed ? "已打印" : "未打印");
            holder.status.setBackground(ui.rounded(
                    paper.printed ? ui.successContainer : ui.secondaryContainer,
                    M3.RADIUS_S));
            holder.status.setTextColor(paper.printed ? ui.onSuccessContainer
                    : ui.onSecondaryContainer);
            if (paper.printed) {
                holder.right.setText(paper.printedLabel().isEmpty()
                        ? paper.timeLabel() : paper.printedLabel());
                holder.right.setTextColor(ui.success);
            } else {
                holder.right.setText(paper.timeLabel());
                holder.right.setTextColor(isSelected ? ui.primary : ui.onSurfaceVariant);
            }
            holder.row.setBackground(isSelected && tab == TAB_UNPRINTED
                    ? ui.stroked(ui.primaryContainer, M3.RADIUS_L, ui.primary, 1.5f)
                    : ui.rounded(ui.surfaceLow, M3.RADIUS_L));
            holder.row.setContentDescription(paper.spoken()
                    + (tab == TAB_UNPRINTED
                    ? (isSelected ? "，已选择，第 " + order + " 份" : "，未选择") : ""));
            holder.row.setOnClickListener(view -> {
                if (tab == TAB_PRINTED) {
                    showPaperSheet(paper);
                } else {
                    if (blockedByBatch()) {
                        return;
                    }
                    if (selected.contains(paper.name)) {
                        selected.remove(paper.name);
                    } else {
                        selected.add(paper.name);
                    }
                    notifyDataSetChanged();
                    updateSelection();
                }
            });
            holder.row.setOnLongClickListener(view -> {
                showPaperSheet(paper);
                return true;
            });
            holder.more.setOnClickListener(view -> showPaperSheet(paper));
            holder.row.setAccessibilityDelegate(new View.AccessibilityDelegate() {
                @Override
                public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(host, info);
                    if (tab == TAB_UNPRINTED) {
                        info.setCheckable(true);
                        info.setChecked(selected.contains(paper.name));
                        info.setClassName("android.widget.CheckBox");
                    }
                }
            });
            return convertView;
        }

        private final class Holder {
            final LinearLayout row;
            final FrameLayout lead;
            final TextView mark;
            final TextView name;
            final TextView meta;
            final TextView summary;
            final TextView kind;
            final TextView linked;
            final TextView status;
            final TextView right;
            final ImageView more;

            Holder(LinearLayout row, FrameLayout lead, TextView mark, TextView name,
                   TextView meta, TextView summary, TextView kind, TextView linked,
                   TextView status, TextView right, ImageView more) {
                this.row = row;
                this.lead = lead;
                this.mark = mark;
                this.name = name;
                this.meta = meta;
                this.summary = summary;
                this.kind = kind;
                this.linked = linked;
                this.status = status;
                this.right = right;
                this.more = more;
            }
        }
    }
}
