package com.zhimei.print;

import android.Manifest;
import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

/** 扫描纸单，准备独立打印任务，核实出纸后更新共享状态。 */
public final class MainActivity extends Activity {
    static final String HUAWEI_PKG = "com.huawei.smarthome";
    static final String HUAWEI_ACTIVITY =
            "com.huawei.smarthome.activity.PrinterLauncherActivity";
    private static final int REQ_PRINT = 41;
    private static final int REQ_STORAGE = 42;
    private static final int REQ_LEGACY_STORAGE = 43;
    private static final int TAB_UNPRINTED = 0;
    private static final int TAB_PRINTED = 1;
    private static final int PAGE_COUNT = 2;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Set<String> selected = new HashSet<>();
    /** 未打印列表里的选择顺序 → 打印序号。 */
    private final Map<String, Integer> selectionOrder = new HashMap<>();
    private final SimpleDateFormat clock =
            new SimpleDateFormat("HH:mm", Locale.CHINA);

    private Ink ui;
    private FrameLayout root;
    private TextView overview;
    private long scannedAt;
    private PrintPack fullPack;
    private TextView status;
    private ImageView refresh;
    private InkLoader progress;
    private Notice snack;
    private Banner notice;
    private Banner jobBanner;
    private LinearLayout banners;
    private LinearLayout bannerHost;
    private PagerTabs pagerTabs;
    private SwipePager pager;
    private final PageUi[] pages = new PageUi[PAGE_COUNT];
    private PageUi activePage;
    private int selectedPage = TAB_UNPRINTED;
    private boolean pageLayoutPosted;
    private LinearLayout listSection;
    private LinearLayout stateHost;
    private CompleteHome completeHome;
    private boolean completeShown;
    private ListView list;
    private ThemePanel themePanel;
    private LinearLayout searchBar;
    private LinearLayout searchField;
    private TextView findPending;
    private boolean findingPending;
    private TextView bulkAction;
    private boolean bulkSelecting;
    private final Set<String> bulkPapers = new HashSet<>();
    /** 已打印纸单 → 所属折叠文件夹键；随快照缓存，用于多选摘要显示涉及文件夹数。 */
    private final Map<String, String> printedFolderOfPaper = new HashMap<>();
    private PaperStore.Snapshot folderIndexSnapshot;
    private boolean marking;
    private final Set<String> protectedPaperNames = new HashSet<>();
    private final Set<String> protectedPackNames = new HashSet<>();
    private int protectedVersion;
    /** 已打印页文件夹展开状态；按「班次开始时间|类型键」记忆，重扫与换页不丢。 */
    private final Set<String> expandedPrintedFolders = new LinkedHashSet<>();
    /** 查找结果里临时收起的文件夹；查询词变化时清空，让匹配结果默认展开。 */
    private final Set<String> collapsedSearchFolders = new HashSet<>();
    private List<PrintedFeed.Entry> printedFeed = Collections.emptyList();
    private String printedOverview = "";
    private boolean cleaning;
    private boolean printDanger;
    private boolean limitedHeight;
    private final String[] queries = {"", ""};
    private final int[] positions = new int[PAGE_COUNT];
    private final int[] offsets = new int[PAGE_COUNT];
    private boolean switchingTab;
    private int hiddenCount;
    private EditText search;
    private ImageView clearSearch;
    private List<Paper> matches;
    private ScrollView emptyScroll;
    private LinearLayout empty;
    private ImageView emptyIcon;
    private InkLoader emptyLoader;
    private FestivalArt festivalArt;
    private TextView emptyTitle;
    private TextView emptyBody;
    private TextView emptyAction;
    private TextView selection;
    private TextView selectAll;
    private TextView markSelected;
    private TextView print;
    private LinearLayout packStrip;
    private ImageView packStripIcon;
    private ImageView packStripChevron;
    private TextView packStripTitle;
    private TextView packStripBody;

    private DocumentAdapter adapter;
    private PaperStore.Snapshot snapshot;
    private String recordError;
    private String storageError;
    private boolean scanning;
    private boolean scanProgressVisible;
    private final Runnable showScanProgress = () -> {
        scanProgressVisible = true;
        bindScanControls();
    };
    private int tab = TAB_UNPRINTED;
    private int generation;

    /** 逐份打印队列。 */
    private Batch batch;
    private PrintJobs.Job previewJob;
    private boolean resumed;
    private boolean verifying;
    private boolean launching;
    private boolean merging;
    private volatile int preparationGeneration;
    private Sheet mergeSheet;
    private ProgressBar mergeProgressBar;
    private TextView mergeProgressText;
    private boolean mergePreferred = true;
    private boolean checkingUpdate;
    /** 打印份数：合并时每份纸单连续排几遍，1 表示只排一遍。 */
    private int printCopies = 1;
    /** 单页排序单自动两份：排序单 PDF 只有一页时至少排 2 份。 */
    private boolean singlePageTwo = true;
    private List<PrintJobs.Job> pendingJobs = new ArrayList<>();

    private final boolean[] restoreSearching = new boolean[PAGE_COUNT];
    private TextView festivalTag;
    private Festival.Info festivalInfo = Festival.OFF;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        PaperStore.attach(this);
        ui = Ink.of(this);
        mergePreferred = getPreferences(MODE_PRIVATE).getBoolean("merge", true);
        printCopies = Math.max(1, Math.min(
                getPreferences(MODE_PRIVATE).getInt("copies", 1), PdfMerger.MAX_COPIES));
        singlePageTwo = getPreferences(MODE_PRIVATE).getBoolean("singlePageTwo", true);
        if (savedInstanceState != null) {
            tab = Math.max(TAB_UNPRINTED, Math.min(PAGE_COUNT - 1,
                    savedInstanceState.getInt("tab", TAB_UNPRINTED)));
            queries[TAB_UNPRINTED] = savedInstanceState.getString("pendingQuery", "");
            queries[TAB_PRINTED] = savedInstanceState.getString("historyQuery", "");
            restoreSearching[TAB_UNPRINTED] = savedInstanceState.getBoolean("findingPending", false);
            restoreSearching[TAB_PRINTED] = savedInstanceState.getBoolean("findingPrinted", false);
            ArrayList<String> saved = savedInstanceState.getStringArrayList("selected");
            if (saved != null) {
                selected.addAll(saved);
            }
            ArrayList<String> expanded = savedInstanceState.getStringArrayList(
                    "expandedPrintedFolders");
            if (expanded != null) {
                expandedPrintedFolders.addAll(expanded);
            }
        }
        buildUi();
        setContentView(root);
        ui.edgeToEdge(this, root);
        if (!PaperStore.storageAllowed(this)) {
            tryGrantStorage();
        } else {
            scan(true);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        checkUpdate(false);
        if (previewJob != null) {
            review(previewJob);
        } else if (batch == null && !scanning && !verifying && !merging && !launching) {
            scan(false);
        }
    }

    @Override
    protected void onPause() {
        resumed = false;
        super.onPause();
    }

    @Override
    public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        rebuildUi();
        if (themePanel != null) themePanel.configurationChanged();
    }

    private void showAppearance() {
        hideSearchKeyboard();
        themePanel = new ThemePanel(this, this::rebuildUi, () -> themePanel = null);
        themePanel.show();
    }

    // 不重启 Activity，也不重新扫描磁盘。预览回调、已选项、各页查询和位置继续有效。
    private void rebuildUi() {
        saveBoundPageState();
        rememberAllPositions();
        CharSequence message = status.getText();
        for (PageUi page : pages) {
            if (page != null && page.list != null) page.list.setAdapter(null);
        }
        search = null;
        clearSearch = null;
        activePage = null;
        ui = Ink.of(this);
        buildUi();
        setContentView(root);
        ui.edgeToEdge(this, root);
        restorePositions();
        if (batch != null || merging || verifying || launching) status.setText(message);
    }

    @Override
    protected void onDestroy() {
        generation++;
        main.removeCallbacks(showScanProgress);
        preparationGeneration++;
        if (mergeSheet != null) {
            mergeSheet.dismiss();
            mergeSheet = null;
        }
        if (themePanel != null) themePanel.dismiss();
        io.shutdownNow();
        super.onDestroy();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        saveBoundPageState();
        outState.putInt("tab", tab);
        outState.putString("pendingQuery", queries[TAB_UNPRINTED]);
        outState.putString("historyQuery", queries[TAB_PRINTED]);
        outState.putBoolean("findingPending", pages[TAB_UNPRINTED] != null
                && pages[TAB_UNPRINTED].searching);
        outState.putBoolean("findingPrinted", pages[TAB_PRINTED] != null
                && pages[TAB_PRINTED].searching);
        outState.putStringArrayList("selected", new ArrayList<>(selected));
        outState.putStringArrayList("expandedPrintedFolders",
                new ArrayList<>(expandedPrintedFolders));
        super.onSaveInstanceState(outState);
    }

    @Override
    public void onBackPressed() {
        if (merging) {
            cancelMerge();
            return;
        }
        if (batch != null) {
            stopQueue();
            return;
        }
        if (findingPending) {
            closeSearch();
            return;
        }
        if (bulkSelecting) {
            exitBulkSelection();
            return;
        }
        if (tab == TAB_UNPRINTED && !selected.isEmpty()) {
            selected.clear();
            updateSelection();
            adapter.notifyDataSetChanged();
            return;
        }
        if (tab != TAB_UNPRINTED) {
            setTab(TAB_UNPRINTED, true);
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_STORAGE && Build.VERSION.SDK_INT >= 30) {
            if (!scanning && PaperStore.storageAllowed(this)) {
                scan(true);
            }
        }
        // 返回码不能证明所有页都已出纸。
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

    private static LinearLayout.LayoutParams flex() {
        return new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f);
    }

    /** 每一页拥有独立的列表、查找框、空态与底栏，滑动时两页都能实时跟随手指。 */
    private final class PageUi {
        final int tab;
        LinearLayout root;
        LinearLayout searchBar;
        LinearLayout searchField;
        EditText search;
        ImageView clearSearch;
        LinearLayout listSection;
        TextView overview;
        TextView findPending;
        TextView bulkAction;
        LinearLayout packStrip;
        ImageView packStripIcon;
        ImageView packStripChevron;
        TextView packStripTitle;
        TextView packStripBody;
        int packStripKey = Integer.MIN_VALUE;
        ListView list;
        LinearLayout stateHost;
        ScrollView emptyScroll;
        LinearLayout empty;
        ImageView emptyIcon;
        InkLoader emptyLoader;
        FestivalArt festivalArt;
        TextView emptyTitle;
        TextView emptyBody;
        TextView emptyAction;
        CompleteHome completeHome;
        FrameLayout bottomOuter;
        TextView selection;
        TextView selectAll;
        TextView markSelected;
        TextView print;
        DocumentAdapter adapter;
        List<Paper> matches;
        boolean searching;
        boolean completeShown;
        boolean dirty = true;

        PageUi(int tab) {
            this.tab = tab;
        }
    }

    private final android.graphics.Rect swipeBounds = new android.graphics.Rect();

    /** 把旧的单数 UI 字段绑定到指定页；业务方法无需知道当前是哪一页。 */
    private void bindPage(int index) {
        if (index < 0 || index >= PAGE_COUNT || pages[index] == null) return;
        PageUi next = pages[index];
        if (activePage != null && activePage != next) saveBoundPageState();
        activePage = next;
        searchBar = next.searchBar;
        searchField = next.searchField;
        search = next.search;
        clearSearch = next.clearSearch;
        listSection = next.listSection;
        overview = next.overview;
        findPending = next.findPending;
        bulkAction = next.bulkAction;
        packStrip = next.packStrip;
        packStripIcon = next.packStripIcon;
        packStripChevron = next.packStripChevron;
        packStripTitle = next.packStripTitle;
        packStripBody = next.packStripBody;
        list = next.list;
        stateHost = next.stateHost;
        emptyScroll = next.emptyScroll;
        empty = next.empty;
        emptyIcon = next.emptyIcon;
        emptyLoader = next.emptyLoader;
        festivalArt = next.festivalArt;
        emptyTitle = next.emptyTitle;
        emptyBody = next.emptyBody;
        emptyAction = next.emptyAction;
        completeHome = next.completeHome;
        bottomOuter = next.bottomOuter;
        selection = next.selection;
        selectAll = next.selectAll;
        markSelected = next.markSelected;
        print = next.print;
        adapter = next.adapter;
        matches = next.matches;
        findingPending = next.searching;
        completeShown = next.completeShown;
    }

    private void saveBoundPageState() {
        if (activePage == null) return;
        activePage.matches = matches;
        activePage.searching = findingPending;
        activePage.completeShown = completeShown;
    }

    private void rememberAllPositions() {
        for (int i = 0; i < PAGE_COUNT; i++) {
            PageUi page = pages[i];
            if (page == null || page.list == null) continue;
            positions[i] = page.list.getFirstVisiblePosition();
            offsets[i] = page.list.getChildCount() == 0 ? 0 : page.list.getChildAt(0).getTop();
        }
    }

    private void restorePositions() {
        for (int i = 0; i < PAGE_COUNT; i++) {
            PageUi page = pages[i];
            if (page == null || page.list == null || page.adapter == null) continue;
            int count = page.adapter.getCount();
            int position = Math.min(Math.max(0, positions[i]), Math.max(0, count));
            page.list.setSelectionFromTop(position, offsets[i]);
        }
    }

    private void buildUi() {
        boolean s0 = pages[TAB_UNPRINTED] != null
                ? pages[TAB_UNPRINTED].searching : restoreSearching[TAB_UNPRINTED];
        boolean s1 = pages[TAB_PRINTED] != null
                ? pages[TAB_PRINTED].searching : restoreSearching[TAB_PRINTED];
        restoreSearching[TAB_UNPRINTED] = restoreSearching[TAB_PRINTED] = false;
        root = new FrameLayout(this);
        festivalInfo = Festival.at(System.currentTimeMillis(), ui.style.festival);
        root.setBackground(ui.backdrop(festivalInfo));
        LinearLayout page = ui.column();
        FrameLayout.LayoutParams pageParams = match();
        pageParams.gravity = Gravity.CENTER_HORIZONTAL;
        if (getResources().getConfiguration().screenWidthDp > 760) {
            pageParams.width = ui.dp(760);
        }
        root.addView(page, pageParams);

        Configuration config = getResources().getConfiguration();
        boolean compact = config.screenHeightDp < 540
                || config.fontScale >= 1.35f && config.screenHeightDp < 780;
        View header = buildHeader();
        pagerTabs = buildTabs();
        if (compact) {
            header.setPadding(ui.dp(14), ui.dp(6), ui.dp(8), ui.dp(6));
            LinearLayout.LayoutParams tabParams = (LinearLayout.LayoutParams) pagerTabs.getLayoutParams();
            tabParams.setMargins(ui.dp(14), 0, ui.dp(14), ui.dp(6));
        }
        page.addView(header);
        page.addView(buildMastheadRule());
        page.addView(pagerTabs);

        bannerHost = ui.column();
        bannerHost.setPadding(ui.dp(14), 0, ui.dp(14), ui.dp(8));
        banners = ui.column();
        notice = buildNotice();
        jobBanner = buildJobBanner();
        LinearLayout.LayoutParams bannerParams = new LinearLayout.LayoutParams(
                MATCH_PARENT, WRAP_CONTENT);
        bannerParams.bottomMargin = ui.dp(8);
        banners.addView(notice, bannerParams);
        LinearLayout.LayoutParams jobParams = new LinearLayout.LayoutParams(
                MATCH_PARENT, WRAP_CONTENT);
        banners.addView(jobBanner, jobParams);
        bannerHost.addView(banners, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        bannerHost.setVisibility(View.GONE);
        page.addView(bannerHost, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        pager = new SwipePager(this);
        pager.setBackgroundColor(Color.TRANSPARENT);
        pager.setListener(new SwipePager.Listener() {
            @Override
            public void onPageScrolled(float progress) {
                if (pagerTabs != null) pagerTabs.setProgress(progress);
            }

            @Override
            public void onPageSelected(int index) {
                if (tab == index) return;
                hideSearchKeyboard();
                if (bulkSelecting) exitBulkSelection();
                tab = index;
                bindPage(tab);
                updateHeader();
                if (pagerTabs != null) pagerTabs.setProgress(index);
            }

            @Override
            public boolean canStartSwipe(float rawX, float rawY) {
                return canStartPageSwipe(rawX, rawY);
            }
        });

        int savedTab = tab;
        activePage = null;
        for (int i = 0; i < PAGE_COUNT; i++) {
            PageUi pageUi = new PageUi(i);
            pageUi.searching = i == TAB_UNPRINTED ? s0 : s1;
            pages[i] = pageUi;
            tab = i;
            bindPage(i);
            buildPage(pageUi);
        }
        tab = savedTab;
        bindPage(tab);
        pager.addView(pages[TAB_UNPRINTED].root);
        pager.addView(pages[TAB_PRINTED].root);
        page.addView(pager, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f));

        page.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            boolean limited = b - t < ui.dp(300);
            if (limited != limitedHeight) {
                limitedHeight = limited;
                updateSelection();
            }
        });
        snack = new Notice(this, ui, root);
        snack.setLiftSource(this::noticeLift);
        displayTab();
        root.post(() -> {
            if (root != null) restorePositions();
        });
    }

    /** 提示条浮在底栏上方；没有底栏时贴近底部。 */
    private int noticeLift() {
        if (activePage != null && activePage.bottomOuter != null
                && activePage.bottomOuter.getVisibility() == View.VISIBLE
                && activePage.bottomOuter.getHeight() > 0) {
            return activePage.bottomOuter.getHeight();
        }
        return 0;
    }

    private void notifyAction(String message, String actionLabel, Runnable action) {
        if (snack != null) snack.show(message, actionLabel, action);
        else toast(message);
    }

    private boolean canStartPageSwipe(float rawX, float rawY) {
        if (themePanel != null) return false;
        for (PageUi page : pages) {
            if (page == null || page.searchBar == null
                    || page.searchBar.getVisibility() != View.VISIBLE) continue;
            if (page.searchBar.getGlobalVisibleRect(swipeBounds)
                    && swipeBounds.contains((int) rawX, (int) rawY)) return false;
        }
        return true;
    }

    private void buildPage(PageUi p) {
        p.root = ui.column();

        p.searchBar = ui.row();
        p.searchBar.setPadding(ui.dp(14), 0, ui.dp(14), ui.dp(8));
        p.searchBar.setVisibility(View.GONE);
        p.root.addView(p.searchBar, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        p.packStrip = buildPackStrip(p);
        LinearLayout.LayoutParams stripParams = new LinearLayout.LayoutParams(
                MATCH_PARENT, WRAP_CONTENT);
        stripParams.setMargins(ui.dp(14), 0, ui.dp(14), ui.dp(8));
        stripParams.topMargin = ui.dp(2);
        p.root.addView(p.packStrip, stripParams);

        p.listSection = ui.row();
        p.listSection.setPadding(ui.dp(14), 0, ui.dp(14), ui.dp(2));
        p.overview = ui.text("", 12.5f, ui.onSurfaceVariant, false);
        p.overview.setPadding(ui.dp(5), ui.dp(2), 0, ui.dp(4));
        if (Build.VERSION.SDK_INT >= 28) p.overview.setAccessibilityHeading(true);
        p.listSection.addView(p.overview, flex());
        p.findPending = ui.textButton("查找");
        p.findPending.setTextSize(13);
        p.findPending.setMinHeight(ui.dp(42));
        p.findPending.setMinimumHeight(ui.dp(42));
        p.findPending.setPadding(ui.dp(10), 0, ui.dp(12), 0);
        p.findPending.setBackground(ui.ripple(ui.surfaceContainer, 20, ui.primary));
        ui.startIcon(p.findPending, R.drawable.ic_search, ui.primary);
        p.findPending.setContentDescription("查找纸单");
        p.findPending.setOnClickListener(v -> openSearch(p));
        p.listSection.addView(p.findPending);
        p.bulkAction = ui.textButton("多选");
        p.bulkAction.setTextSize(13);
        p.bulkAction.setMinHeight(ui.dp(42));
        p.bulkAction.setMinimumHeight(ui.dp(42));
        p.bulkAction.setPadding(ui.dp(10), 0, ui.dp(12), 0);
        p.bulkAction.setBackground(ui.ripple(ui.surfaceContainer, 20, ui.primary));
        ui.startIcon(p.bulkAction, R.drawable.ic_select_all, ui.primary);
        p.bulkAction.setContentDescription("多选已打印纸单");
        p.bulkAction.setOnClickListener(v -> {
            if (tab != p.tab) return;
            toggleBulkSelection();
        });
        p.bulkAction.setVisibility(View.GONE);
        p.listSection.addView(p.bulkAction);
        p.root.addView(p.listSection, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        FrameLayout contentHost = new FrameLayout(this);
        p.root.addView(contentHost, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f));

        p.list = new ListView(this);
        p.list.setDivider(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        p.list.setDividerHeight(ui.dp(2));
        p.list.setSelector(android.R.color.transparent);
        p.list.setItemsCanFocus(true);
        p.list.setClipToPadding(false);
        int side = ui.dp(14);
        // 列表顶部留 10dp：概览行的「查找 / 多选」胶囊不贴着第一张纸单。
        p.list.setPadding(side, ui.dp(10), side, ui.dp(18));
        p.list.setCacheColorHint(Color.TRANSPARENT);
        p.list.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        p.list.setScrollingCacheEnabled(false);
        p.adapter = new DocumentAdapter(p);
        p.list.setAdapter(p.adapter);
        contentHost.addView(p.list, match());

        p.stateHost = ui.column();
        p.stateHost.setVisibility(View.GONE);
        p.emptyScroll = new ScrollView(this);
        p.emptyScroll.setFillViewport(true);
        p.emptyScroll.setVerticalScrollBarEnabled(false);
        p.emptyScroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        p.empty = buildEmpty(p);
        p.emptyScroll.addView(p.empty, new ScrollView.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        p.stateHost.addView(p.emptyScroll, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f));

        p.completeHome = new CompleteHome(ui, () -> {
            if (!scanning) scan(true);
        }, () -> setTab(TAB_PRINTED, true), this::showPaperSheet, this::showCleanupSheet);
        p.completeHome.setVisibility(View.GONE);
        p.stateHost.addView(p.completeHome, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f));
        contentHost.addView(p.stateHost, match());

        p.bottomOuter = buildBottom(p);
        p.root.addView(p.bottomOuter, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
    }

    private ImageView headerButton(int resource, String description) {
        ImageView view = ui.tonalIcon(resource, description, ui.onSurface, ui.surfaceContainer);
        view.setMinimumWidth(ui.dp(42));
        view.setMinimumHeight(ui.dp(42));
        view.setPadding(ui.dp(9), ui.dp(9), ui.dp(9), ui.dp(9));
        return view;
    }

    /** 报头：朱印标 + 宋体报头 + 岁末吉签 + 日期/班次/扫描状态 + 三枚工具圆钮。 */
    private View buildHeader() {
        LinearLayout top = ui.row();
        top.setPadding(ui.dp(16), ui.dp(10), ui.dp(10), ui.dp(6));
        ImageView mark = new ImageView(this);
        mark.setImageResource(R.drawable.ic_seal_mark);
        mark.setScaleType(ImageView.ScaleType.CENTER);
        mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        if (!ui.largeType()) {
            top.addView(mark, new LinearLayout.LayoutParams(ui.dp(42), ui.dp(42)));
        }
        LinearLayout titles = ui.column();
        titles.setPadding(ui.largeType() ? 0 : ui.dp(12), 0, 0, 0);
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.addView(ui.title("知微打印"),
                new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT));
        festivalTag = ui.chip("", ui.goldContainer, ui.onGoldContainer);
        festivalTag.setVisibility(View.GONE);
        LinearLayout.LayoutParams tagLp = new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT);
        tagLp.setMarginStart(ui.dp(8));
        titleRow.addView(festivalTag, tagLp);
        titles.addView(titleRow);
        status = ui.text("正在扫描…", 11.5f, ui.onSurfaceVariant, false);
        status.setMaxLines(1);
        status.setEllipsize(TextUtils.TruncateAt.END);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setPadding(0, ui.dp(4), 0, 0);
        titles.addView(status);
        top.addView(titles, flex());

        FrameLayout slot = new FrameLayout(this);
        refresh = headerButton(R.drawable.ic_refresh, "重新扫描纸单目录");
        slot.addView(refresh, match());
        progress = new InkLoader(ui.context, ui.primary);
        progress.setVisibility(View.GONE);
        slot.addView(progress, new FrameLayout.LayoutParams(ui.dp(22), ui.dp(22), Gravity.CENTER));
        top.addView(slot, new LinearLayout.LayoutParams(ui.dp(46), ui.dp(46)));
        if (!ui.largeType()) {
            ImageView appearance = headerButton(R.drawable.ic_appearance, "主题与阅读");
            appearance.setOnClickListener(v -> showAppearance());
            top.addView(appearance, new LinearLayout.LayoutParams(ui.dp(46), ui.dp(46)));
        }
        ImageView settings = headerButton(R.drawable.ic_settings, "设置与诊断");
        settings.setOnClickListener(view -> showSettings());
        top.addView(settings, new LinearLayout.LayoutParams(ui.dp(46), ui.dp(46)));
        return top;
    }

    /** 报眉双线：一粗一细两道墨线，像报纸与工单的页眉，给报头一点印刷秩序。 */
    private View buildMastheadRule() {
        LinearLayout rule = ui.column();
        rule.setPadding(ui.dp(16), 0, ui.dp(16), 0);
        View inkLine = new View(this);
        inkLine.setBackgroundColor(Ink.withAlpha(ui.primary, 0.88f));
        rule.addView(inkLine, new LinearLayout.LayoutParams(MATCH_PARENT, Math.max(2, ui.dp(1.1f))));
        rule.addView(new View(this), new LinearLayout.LayoutParams(MATCH_PARENT, ui.dp(2.5f)));
        View hair = new View(this);
        hair.setBackgroundColor(ui.outlineVariant);
        rule.addView(hair, new LinearLayout.LayoutParams(MATCH_PARENT, Math.max(1, ui.dp(0.6f))));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        lp.bottomMargin = ui.dp(10);
        rule.setLayoutParams(lp);
        return rule;
    }

    private Banner buildNotice() {
        notice = new Banner(ui, R.drawable.ic_warning, ui.warningContainer, ui.onWarningContainer);
        notice.action("处理", v -> {
            if (scanning) return;
            if (storageError != null) {
                openStorageSettings();
            } else if (recordError != null) {
                scan(true);
            }
        });
        notice.setVisibility(View.GONE);
        return notice;
    }

    private Banner buildJobBanner() {
        jobBanner = new Banner(ui, R.drawable.ic_print,
                ui.secondaryContainer, ui.onSecondaryContainer);
        jobBanner.action("核对", v -> showPending());
        jobBanner.clickable(v -> showPending(), 0.985f);
        jobBanner.setVisibility(View.GONE);
        return jobBanner;
    }

    private PagerTabs buildTabs() {
        PagerTabs tabs = new PagerTabs(ui, index -> setTab(index, true));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                MATCH_PARENT, WRAP_CONTENT);
        params.setMargins(ui.dp(14), 0, ui.dp(14), ui.dp(9));
        tabs.setLayoutParams(params);
        return tabs;
    }

    /** 打印包入口收紧为页内一条上下文提示，不再占用独立页签。 */
    private LinearLayout buildPackStrip(PageUi p) {
        LinearLayout strip = ui.row();
        strip.setMinimumHeight(ui.dp(52));
        strip.setPadding(ui.dp(10), ui.dp(8), ui.dp(6), ui.dp(8));
        strip.setFocusable(true);
        strip.setClickable(true);
        strip.setBackground(ui.ripple(ui.surfaceContainer, 18, ui.onSurface));
        ui.focus(strip, ui.primary, 18);
        ui.pressScale(strip, 0.985f);
        ImageView icon = new ImageView(this);
        icon.setScaleType(ImageView.ScaleType.CENTER);
        icon.setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8));
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        strip.addView(icon, new LinearLayout.LayoutParams(ui.dp(34), ui.dp(34)));
        LinearLayout text = ui.column();
        text.setPadding(ui.dp(10), 0, ui.dp(4), 0);
        text.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        TextView title = ui.text("", 13.5f, ui.onSurface, true);
        title.setMaxLines(1);
        title.setEllipsize(TextUtils.TruncateAt.END);
        text.addView(title);
        TextView body = ui.text("", 12, ui.onSurfaceVariant, false);
        body.setPadding(0, ui.dp(1), 0, 0);
        body.setMaxLines(1);
        body.setEllipsize(TextUtils.TruncateAt.END);
        text.addView(body);
        strip.addView(text, flex());
        ImageView chevron = new ImageView(this);
        chevron.setImageDrawable(ui.iconDrawable(R.drawable.ic_next, ui.onSurfaceVariant));
        chevron.setScaleType(ImageView.ScaleType.CENTER);
        chevron.setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8));
        chevron.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        strip.addView(chevron, new LinearLayout.LayoutParams(ui.dp(34), ui.dp(34)));
        strip.setVisibility(View.GONE);
        strip.setOnClickListener(v -> {
            if (tab == p.tab) openPackContext(p.tab);
        });
        p.packStripIcon = icon;
        p.packStripTitle = title;
        p.packStripBody = body;
        p.packStripChevron = chevron;
        return strip;
    }

    private void buildSearch(PageUi p) {
        p.searchField = ui.row();
        p.searchField.setBackground(ui.stroked(ui.surfaceLow, 24, ui.outlineVariant, 1f));
        p.searchBar.addView(p.searchField, flex());
        EditText input = new EditText(ui.context);
        input.setSingleLine();
        input.setOnFocusChangeListener((v, focused) -> {
            if (p.searchField != null) {
                p.searchField.setBackground(focused
                        ? ui.stroked(ui.surfaceLow, 24, ui.primary, 1.6f)
                        : ui.stroked(ui.surfaceLow, 24, ui.outlineVariant, 1f));
            }
            if (limitedHeight && activePage == p) updateSelection();
        });
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        input.setHint(p.tab == TAB_PRINTED
                ? "搜索已打印单号、供应商、部位或序号"
                : "搜索单号、供应商、部位或序号");
        input.setHintTextColor(ui.onSurfaceVariant);
        input.setTextColor(ui.onSurface);
        input.setTextSize(15);
        input.setMinHeight(ui.dp(48));
        input.setBackground(null);
        input.setPadding(ui.dp(16), ui.dp(6), 0, ui.dp(6));
        ui.startIcon(input, R.drawable.ic_search, ui.onSurfaceVariant);
        input.setDefaultFocusHighlightEnabled(false);
        p.searchField.addView(input, flex());
        ImageView clear = ui.icon(R.drawable.ic_close, "清空查找内容");
        clear.setVisibility(View.GONE);
        clear.setOnClickListener(v -> {
            if (p.search.length() == 0) closeSearchFor(p);
            else p.search.setText("");
        });
        p.searchField.addView(clear);
        input.setOnEditorActionListener((v, action, event) -> {
            hideSearchKeyboard();
            return true;
        });
        input.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void afterTextChanged(android.text.Editable s) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (switchingTab) return;
                queries[p.tab] = s.toString();
                if (p.tab == TAB_PRINTED) collapsedSearchFolders.clear();
                p.dirty = true;
                if (tab == p.tab && activePage == p) {
                    refreshList();
                    p.dirty = false;
                    p.list.setSelectionFromTop(0, 0);
                } else {
                    refreshPage(p);
                }
            }
        });
        p.search = input;
        p.clearSearch = clear;
        if (activePage == p) {
            searchBar = p.searchBar;
            searchField = p.searchField;
            search = input;
            clearSearch = clear;
        }
    }

    private void openSearch(PageUi p) {
        if (tab != p.tab) setTab(p.tab, false);
        if (p.search == null) buildSearch(p);
        findingPending = true;
        p.searching = true;
        p.dirty = true;
        displayTab();
        p.search.requestFocus();
        p.search.post(() -> {
            if (p.search != null && p.search.hasFocus()) {
                getSystemService(InputMethodManager.class)
                        .showSoftInput(p.search, InputMethodManager.SHOW_IMPLICIT);
            }
        });
    }

    private void closeSearchFor(PageUi p) {
        hideSearchKeyboard();
        if (activePage != p) {
            saveBoundPageState();
            tab = p.tab;
            bindPage(p.tab);
        }
        findingPending = false;
        p.searching = false;
        if (activePage == p) activePage.searching = false;
        queries[p.tab] = "";
        p.dirty = true;
        displayTab();
    }

    private void hideSearchKeyboard() {
        if (search != null && search.hasFocus()) {
            getSystemService(InputMethodManager.class).hideSoftInputFromWindow(search.getWindowToken(), 0);
            search.clearFocus();
        }
    }

    private void closeSearch() {
        closeSearchFor(pages[tab]);
    }

    private void filterPapers() {
        matches = null;
        if (!findingPending) return;
        boolean pending = tab == TAB_UNPRINTED;
        String query = queries[tab].trim().toLowerCase(Locale.ROOT);
        if (clearSearch != null) {
            boolean hasText = search != null && search.length() > 0;
            clearSearch.setVisibility(hasText || findingPending ? View.VISIBLE : View.GONE);
            clearSearch.setContentDescription(!hasText ? "退出查找" : "清空查找内容");
        }
        if (!query.isEmpty() && snapshot != null && !recent()) {
            matches = new ArrayList<>();
            for (Paper paper : pending ? snapshot.unprinted : snapshot.printed) {
                if (paper.matches(query)) matches.add(paper);
            }
        }
        if (matches != null) {
            overview.setText(foundOverview(matches.size(), pending));
        } else if (pending) {
            if (snapshot != null && !snapshot.unprinted.isEmpty()) {
                overview.setText("按出单时间从早到晚");
            }
        }
    }

    private LinearLayout buildEmpty(PageUi p) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setPadding(ui.dp(30), ui.dp(24), ui.dp(30), ui.dp(24));
        FestivalArt art = new FestivalArt(ui);
        art.setVisibility(View.GONE);
        LinearLayout.LayoutParams artLp = new LinearLayout.LayoutParams(
                ui.dp(220), WRAP_CONTENT);
        artLp.bottomMargin = ui.dp(2);
        box.addView(art, artLp);
        FrameLayout slot = new FrameLayout(this);
        ImageView icon = new ImageView(this);
        int inset = ui.dp(22);
        icon.setPadding(inset, inset, inset, inset);
        slot.addView(icon, new FrameLayout.LayoutParams(ui.dp(92), ui.dp(92), Gravity.CENTER));
        InkLoader loader = new InkLoader(ui.context, ui.primary);
        loader.setVisibility(View.GONE);
        slot.addView(loader, new FrameLayout.LayoutParams(ui.dp(44), ui.dp(44), Gravity.CENTER));
        box.addView(slot, new LinearLayout.LayoutParams(ui.dp(92), ui.dp(92)));
        TextView title = ui.serif("还没有纸单", 22, ui.onSurface);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, ui.dp(18), 0, 0);
        if (Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        box.addView(title);
        TextView body = ui.text("知微推送后，PDF 会出现在 Download/知微纸单。", 13.5f,
                ui.onSurfaceVariant, false);
        body.setGravity(Gravity.CENTER);
        body.setLineSpacing(ui.dp(3), 1f);
        body.setPadding(0, ui.dp(7), 0, 0);
        box.addView(body);
        TextView action = ui.button("重新扫描", false);
        ui.startIcon(action, R.drawable.ic_refresh, ui.onPrimaryContainer);
        LinearLayout.LayoutParams actionParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actionParams.setMargins(0, ui.dp(18), 0, 0);
        action.setOnClickListener(view -> { if (!scanning) scan(true); });
        box.addView(action, actionParams);
        p.empty = box;
        p.emptyIcon = icon;
        p.emptyLoader = loader;
        p.festivalArt = art;
        p.emptyTitle = title;
        p.emptyBody = body;
        p.emptyAction = action;
        return box;
    }

    /** 浮动底栏：圆角纸面墨台浮在列表下方，主操作始终在拇指最舒服的位置。 */
    private FrameLayout buildBottom(PageUi p) {
        FrameLayout wrap = new FrameLayout(this);
        wrap.setPadding(ui.dp(12), ui.dp(4), ui.dp(12), ui.dp(10));
        wrap.setClipToPadding(false);
        wrap.setVisibility(View.GONE);
        LinearLayout dock = ui.column();
        dock.setBackground(ui.strokeCorners(ui.surfaceLow, 26, 26, 26, 26,
                ui.outlineVariant, 1f));
        dock.setElevation(ui.dp(6));
        dock.setClipToOutline(true);
        dock.setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(8));

        TextView selectHint = ui.textButton("");
        selectHint.setTextSize(13.5f);
        selectHint.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        selectHint.setGravity(Gravity.CENTER_VERTICAL);
        selectHint.setPadding(ui.dp(10), ui.dp(6), ui.dp(10), ui.dp(6));
        ui.endIcon(selectHint, R.drawable.ic_next, ui.primary);
        selectHint.setMaxLines(ui.largeType() ? 3 : 2);
        selectHint.setEllipsize(TextUtils.TruncateAt.END);
        selectHint.setOnClickListener(view -> {
            if (tab != p.tab) return;
            if (!bulkSelecting) showQueueSheet();
        });
        dock.addView(selectHint);
        LinearLayout bar = ui.row();
        TextView all = ui.textButton("全选");
        all.setMinWidth(ui.dp(ui.largeType() ? 60 : 72));
        all.setBackground(ui.ripple(ui.surfaceContainer, 24, ui.primary));
        all.setPadding(ui.dp(8), 0, ui.dp(8), 0);
        all.setOnClickListener(view -> {
            if (tab != p.tab) return;
            if (bulkSelecting) toggleBulkSelectAll();
            else toggleSelectAll();
        });
        bar.addView(all);
        TextView mark = ui.textButton(ui.largeType() ? "标记" : "标记已打印");
        mark.setTextColor(ui.onSurfaceVariant);
        mark.setPadding(ui.dp(4), 0, ui.dp(4), 0);
        mark.setContentDescription("标记所选纸单为已打印，不会出纸");
        mark.setOnClickListener(view -> {
            if (tab != p.tab) return;
            if (bulkSelecting) {
                if (tab == TAB_PRINTED) confirmBulkCleanup();
            } else {
                confirmMarkSelected();
            }
        });
        bar.addView(mark, flex());
        TextView primary = ui.button("全部打印", true);
        primary.setPadding(ui.dp(10), ui.dp(9), ui.dp(10), ui.dp(9));
        primary.setOnClickListener(view -> {
            if (tab != p.tab) return;
            if (bulkSelecting) {
                if (tab == TAB_PRINTED) confirmBulkUnprint();
                else confirmBulkCleanup();
            } else if (batch != null) {
                stopQueue();
            } else if (selected.isEmpty()) {
                printAllUnprinted();
            } else if (hiddenCount > 0) {
                showQueueSheet();
            } else {
                printSelected();
            }
        });
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, WRAP_CONTENT,
                ui.largeType() ? 1.55f : 1.4f);
        params.setMarginStart(ui.dp(8));
        bar.addView(primary, params);
        dock.addView(bar);
        wrap.addView(dock, new FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT,
                Gravity.BOTTOM));
        p.bottomOuter = wrap;
        p.selection = selectHint;
        p.selectAll = all;
        p.markSelected = mark;
        p.print = primary;
        return wrap;
    }

    private FrameLayout bottomOuter;

    // ------------------------------------------------------------------ 扫描

    // 按钮始终占用原位。保留上次扫描时间，避免窄屏的两行状态在刷新时缩成一行。
    private void bindScanControls() {
        refresh.setEnabled(!scanning);
        if (notice != null) notice.setEnabled(!scanning);
        refresh.setImageAlpha(scanProgressVisible ? 0 : 255);
        progress.setVisibility(scanProgressVisible ? View.VISIBLE : View.GONE);
        String label = scanProgressVisible ? "正在扫描" : "重新扫描";
        boolean loading = snapshot == null && scanning && storageError == null;
        for (PageUi page : pages) {
            if (page == null) continue;
            if (page.emptyAction != null) {
                page.emptyAction.setEnabled(!scanning);
                if (!label.contentEquals(page.emptyAction.getText())) {
                    page.emptyAction.setText(label);
                }
            }
            if (page.emptyLoader != null) {
                page.emptyLoader.setVisibility(loading ? View.VISIBLE : View.GONE);
                page.emptyIcon.setVisibility(loading ? View.GONE : View.VISIBLE);
            }
            if (page.completeHome != null) {
                page.completeHome.setScanning(scanning, scanProgressVisible);
            }
        }
        status.setContentDescription(scanProgressVisible && snapshot != null ? "正在扫描纸单" : null);
    }

    private void scan(boolean loud) {
        if (verifying || merging || launching || previewJob != null || cleaning || marking) {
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
        scanning = true;
        // 冷启动立即说明进度。已有内容时只延后显示提示，扫描与结果提交都不等待。
        if (snapshot == null) {
            scanProgressVisible = true;
            updateHeader();
        } else {
            bindScanControls();
            if (!scanProgressVisible) {
                main.removeCallbacks(showScanProgress);
                main.postDelayed(showScanProgress, 180);
            }
        }
        io.execute(() -> {
            // 快速通道（stale-while-revalidate）：目录与状态文件签名未变时直接复用内存快照，
            // 界面先拿到数据；后台照常完整复核一遍，内容相同就不触发任何列表刷新。
            PaperStore.Snapshot quick = PaperStore.peek();
            if (quick != null) {
                final List<PrintJobs.Job> pendingQuick = PrintJobs.pending(this);
                main.post(() -> {
                    if (ticket != generation || isFinishing()) return;
                    if (snapshot == null || !snapshot.sameContent(quick)) {
                        pendingJobs = pendingQuick;
                        refreshProtected();
                        for (PageUi page : pages) if (page != null) page.dirty = true;
                        snapshot = quick;
                        scannedAt = System.currentTimeMillis();
                        pruneSelection();
                        updateHeader();
                    }
                    // 快速命中即代表扫描完成；完整复核留在 IO 线程安静进行。
                    main.removeCallbacks(showScanProgress);
                    scanProgressVisible = false;
                    bindScanControls();
                });
            }
            String error = null;
            List<PrintJobs.Job> pending = PrintJobs.pending(this);
            PaperStore.Snapshot next = null;
            try {
                next = PaperStore.scan();
            } catch (Exception e) {
                error = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            final String finalError = error;
            final PaperStore.Snapshot finalNext = next;
            final List<PrintJobs.Job> finalPending = pending;
            main.post(() -> {
                if (ticket != generation || isFinishing()) {
                    return;
                }
                scanning = false;
                main.removeCallbacks(showScanProgress);
                scanProgressVisible = false;
                recordError = finalError;
                pendingJobs = finalPending;
                refreshProtected();
                boolean unchanged = finalNext != null && snapshot != null
                        && snapshot.sameContent(finalNext);
                if (finalNext != null) {
                    if (!unchanged) {
                        for (PageUi page : pages) if (page != null) page.dirty = true;
                        snapshot = finalNext;
                        scannedAt = System.currentTimeMillis();
                        pruneSelection();
                        if (finalNext.reconciled > 0) {
                            toast("已按内容保留 " + finalNext.reconciled + " 份已打印记录");
                        }
                    } else {
                        // 内容未变：只更新快照引用（新签名、本班统计）与扫描时间，不重建列表。
                        snapshot = finalNext;
                        scannedAt = System.currentTimeMillis();
                    }
                } else {
                    snapshot = null;
                    selected.clear();
                    bulkPapers.clear();
                }
                if (loud && finalError != null) {
                    toast(finalError);
                }
                updateHeader();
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

    private void pruneSelection() {
        if (!selected.isEmpty()) {
            Set<String> names = new HashSet<>();
            if (snapshot != null) {
                for (Paper paper : snapshot.unprinted) {
                    names.add(paper.name);
                }
            }
            selected.retainAll(names);
        }
        if (!bulkPapers.isEmpty()) {
            Set<String> papers = new HashSet<>();
            if (snapshot != null) {
                long now = System.currentTimeMillis();
                for (Paper paper : snapshot.printed) {
                    if (Cleanup.cleanablePaper(paper, now, protectedPaperNames)) {
                        papers.add(paper.name);
                    }
                }
            }
            bulkPapers.retainAll(papers);
        }
    }

    private PaperStore.Snapshot packStatsSnapshot;
    private int packStatsVersion = -1;
    private int packCleanableCount;
    private PaperStore.Snapshot cleanSummarySnapshot;
    private int cleanSummaryVersion = -1;
    private int cleanSummaryTotal;
    private long cleanSummaryBytes;
    private long cleanSummaryPrintedBytes;

    /** 完成页的清理汇总按快照与保护名单版本缓存，查找输入等刷新不再反复遍历已打印列表。 */
    private void ensureCleanSummary() {
        if (snapshot == null) {
            cleanSummaryTotal = 0;
            cleanSummaryBytes = 0;
            cleanSummaryPrintedBytes = 0;
            return;
        }
        if (cleanSummarySnapshot == snapshot && cleanSummaryVersion == protectedVersion) return;
        long now = System.currentTimeMillis();
        List<Paper> papers = Cleanup.papers(snapshot, 0, now, protectedPaperNames);
        List<PrintPack> packs = Cleanup.packs(snapshot, 0, now, protectedPaperNames,
                protectedPackNames);
        cleanSummaryTotal = papers.size() + packs.size();
        cleanSummaryBytes = Cleanup.bytes(papers, packs);
        cleanSummaryPrintedBytes = Cleanup.printedBytes(snapshot);
        cleanSummarySnapshot = snapshot;
        cleanSummaryVersion = protectedVersion;
    }

    /** 可清理打印包数按快照与保护名单版本缓存，切页与普通刷新不再遍历包内成员。 */
    private int cleanablePackCount() {
        if (snapshot == null) return 0;
        if (packStatsSnapshot == snapshot && packStatsVersion == protectedVersion) {
            return packCleanableCount;
        }
        long now = System.currentTimeMillis();
        int count = 0;
        for (PrintPack pack : snapshot.packs) {
            if (Cleanup.cleanablePack(pack, now, protectedPaperNames, protectedPackNames)) count++;
        }
        packStatsSnapshot = snapshot;
        packStatsVersion = protectedVersion;
        packCleanableCount = count;
        return count;
    }

    private void refreshProtected() {
        protectedVersion++;
        protectedPaperNames.clear();
        protectedPackNames.clear();
        for (PrintJobs.Job job : pendingJobs) {
            for (PrintJobs.Item item : job.items) {
                protectedPaperNames.add(item.name);
            }
            if (!job.pack.isEmpty()) protectedPackNames.add(job.pack);
        }
    }

    private void updateHeader() {
        long now = System.currentTimeMillis();
        festivalInfo = Festival.at(now, ui.style.festival);
        if (storageError != null) {
            status.setText("文件访问未就绪");
        } else if (snapshot == null && (scanning || recordError == null)) {
            status.setText("正在扫描…");
        } else if (snapshot == null) {
            status.setText("扫描失败");
        } else {
            String mode = systemPreferred() ? "系统打印" : "智慧生活";
            if (getResources().getConfiguration().fontScale >= 1.6f) {
                status.setText(mode);
            } else {
                status.setText(ShiftCalendar.currentDayLine(now) + " · "
                        + clock.format(new Date(scannedAt)) + " · " + mode);
            }
        }
        if (festivalTag != null) {
            boolean show = festivalInfo.active() && !ui.largeType();
            festivalTag.setVisibility(show ? View.VISIBLE : View.GONE);
            if (show) {
                festivalTag.setText(festivalInfo.shortTag);
                festivalTag.setContentDescription(festivalInfo.tag);
            }
        }
        status.setContentDescription(festivalInfo.active()
                ? festivalInfo.tag + "。" + status.getText() : null);

        bindScanControls();
        int unprintedCount = snapshot == null ? 0 : snapshot.unprinted.size();
        int printedCount = snapshot == null ? 0 : snapshot.printed.size();
        pagerTabs.setTab(TAB_UNPRINTED, unprintedCount, "未打印，共 " + unprintedCount + " 份");
        pagerTabs.setTab(TAB_PRINTED, printedCount, "已打印，共 " + printedCount + " 份");
        fullPack = coveringPack();
        if (tab == TAB_UNPRINTED && snapshot != null && unprintedCount > 0
                && snapshot.earliestUnprinted != null) {
            overview.setText(statsOverview(snapshot.earliestUnprinted.timeLabel(),
                    snapshot.unprintedBoards, snapshot.unprintedDeliveries,
                    snapshot.unprintedOther));
        }

        notice.setVisibility(storageError != null || recordError != null ? View.VISIBLE : View.GONE);
        if (storageError != null || recordError != null) {
            notice.bind(storageError != null ? storageError : recordError, null)
                    .actionLabel(storageError != null ? "授予" : "重试");
        }

        if (tab == TAB_UNPRINTED && findingPending && snapshot != null && unprintedCount == 0) {
            findingPending = false;
            activePage.searching = false;
            activePage.dirty = true;
            queries[TAB_UNPRINTED] = "";
            hideSearchKeyboard();
            if (searchBar != null) searchBar.setVisibility(View.GONE);
        }
        boolean showJob = !pendingJobs.isEmpty() && batch == null && !verifying
                && !merging && tab == TAB_UNPRINTED;
        if (showJob) {
            PrintJobs.Job latest = pendingJobs.get(0);
            jobBanner.bind(pendingJobs.size() + " 个任务待核对",
                    "最近 " + latest.pages + " 页"
                            + (latest.copies > 1 ? " · 打印份数 " + latest.copies : "")
                            + " · 核实实物后再确认");
            jobBanner.setVisibility(View.VISIBLE);
        } else {
            jobBanner.setVisibility(View.GONE);
        }
        bannerHost.setVisibility(notice.getVisibility() == View.VISIBLE
                || jobBanner.getVisibility() == View.VISIBLE ? View.VISIBLE : View.GONE);

        boolean bulkTab = tab == TAB_PRINTED && printedCount > 0;
        if (bulkSelecting && !bulkTab) bulkSelecting = false;
        bulkAction.setVisibility(bulkTab ? View.VISIBLE : View.GONE);
        bulkAction.setText(bulkSelecting ? "完成" : "多选");
        ui.startIcon(bulkAction, bulkSelecting ? R.drawable.ic_check : R.drawable.ic_select_all,
                ui.primary);
        bulkAction.setContentDescription(bulkSelecting ? "退出多选" : "多选已打印纸单");
        syncSearch();
        updatePackStrips();
        refreshDirtyPages();
    }

    private CharSequence statsOverview(String earliest, int boards, int deliveries, int other) {
        android.text.SpannableStringBuilder text = new android.text.SpannableStringBuilder();
        text.append("最早 ").append(earliest);
        if (boards > 0) appendStat(text, ui.primary, "排序", boards);
        if (deliveries > 0) appendStat(text, ui.tertiary, "配送", deliveries);
        if (other > 0) appendStat(text, ui.onSurfaceVariant, "其他", other);
        return text;
    }

    private void appendStat(android.text.SpannableStringBuilder text, int dotColor,
                            String label, int count) {
        text.append("   ·   ");
        int dotStart = text.length();
        text.append("●");
        text.setSpan(new android.text.style.ForegroundColorSpan(dotColor), dotStart,
                text.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        text.append(" ").append(label).append(" ");
        int numberStart = text.length();
        text.append(String.valueOf(count));
        text.setSpan(new android.text.style.StyleSpan(Typeface.BOLD), numberStart,
                text.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    private CharSequence foundOverview(int count, boolean pending) {
        android.text.SpannableStringBuilder text = new android.text.SpannableStringBuilder("找到 ");
        int start = text.length();
        text.append(String.valueOf(count));
        text.setSpan(new android.text.style.StyleSpan(Typeface.BOLD), start, text.length(),
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        text.append(pending ? " 份未打印纸单" : " 份已打印纸单");
        return text;
    }

    private void rememberPosition() {
        if (adapter == null || list == null || list.getVisibility() != View.VISIBLE) return;
        positions[tab] = list.getFirstVisiblePosition();
        offsets[tab] = list.getChildCount() == 0 ? 0 : list.getChildAt(0).getTop();
    }

    private void setTab(int next) {
        setTab(next, true);
    }

    private void setTab(int next, boolean animate) {
        if (next < 0 || next >= PAGE_COUNT) return;
        if (next == tab) {
            rememberPosition();
            positions[next] = offsets[next] = 0;
            if (pages[tab] != null && pages[tab].list != null
                    && pages[tab].list.getVisibility() == View.VISIBLE) {
                pages[tab].list.smoothScrollToPosition(0);
            }
            if (pager != null && !pager.isDragging() && pager.getCurrentPage() != tab) {
                pager.setCurrentItem(tab, true, 220);
            }
            return;
        }
        hideSearchKeyboard();
        rememberPosition();
        if (bulkSelecting) exitBulkSelection();
        tab = next;
        bindPage(tab);
        updateHeader();
        if (pager != null) {
            if (animate) {
                pager.setCurrentItem(tab, true, 280);
            } else {
                pager.setCurrentItem(tab, false, 0);
                if (pagerTabs != null) pagerTabs.setProgress(tab);
            }
        } else if (pagerTabs != null) {
            pagerTabs.setProgress(tab);
        }
    }

    private void displayTab() {
        updateHeader();
        if (pager != null) {
            if (pagerTabs != null) pagerTabs.setProgress(pager.getProgress());
            if (!pager.isDragging() && !pager.isScrolling() && pager.getCurrentPage() != tab) {
                pager.setCurrentItem(tab, false, 0);
                if (pagerTabs != null) pagerTabs.setProgress(tab);
            }
        }
    }

    /** 两个页签都按各自查找状态显示输入框，页面切换不再重建查找控件。 */
    private void syncSearch() {
        boolean show = findingPending;
        if (!show && search == null && !queries[tab].isEmpty()) {
            findingPending = true;
            if (activePage != null) activePage.searching = true;
            show = true;
        }
        if (searchBar == null) return;
        boolean wasHidden = searchBar.getVisibility() != View.VISIBLE;
        searchBar.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) {
            if (search == null) buildSearch(activePage);
            if (wasHidden) ui.reveal(searchBar);
            switchingTab = true;
            search.setHint(ui.largeType()
                    ? "搜索单号、供应商或部位"
                    : tab == TAB_PRINTED
                    ? "搜索已打印单号、供应商、部位或序号"
                    : "搜索单号、供应商、部位或序号");
            if (!queries[tab].contentEquals(search.getText())) {
                search.setText(queries[tab]);
            }
            search.setSelection(search.length());
            switchingTab = false;
        }
    }

    private void refreshList() {
        filterPapers();
        if (tab == TAB_PRINTED) rebuildPrintedFeed();
        updateSelection();
        adapter.notifyDataSetChanged();
        updateEmpty();
    }

    private void refreshPage(PageUi page) {
        if (page == null || page.list == null) return;
        if (activePage == page) {
            refreshList();
            page.dirty = false;
            return;
        }
        saveBoundPageState();
        int savedTab = tab;
        tab = page.tab;
        bindPage(page.tab);
        refreshList();
        page.dirty = false;
        saveBoundPageState();
        tab = savedTab;
        bindPage(savedTab);
    }

    /**
     * 只重算内容已变化的页；单纯切页不会重新分组、检索或重建列表。
     *
     * <p>6.0：扫描尚在进行时（例如刚用磁盘快照恢复、后台还在完整复核），只先建当前可见页，
     * 另一页保持脏标记；等后台复核结束（scanning=false）再补齐，首帧与冷启动因此更快。
     * 若用户在复核完成前就滑到另一页，页签切换的 updateHeader 会立即刷新它。</p>
     */
    private void refreshDirtyPages() {
        if (activePage == null || activePage.list == null || activePage.adapter == null) return;
        int savedTab = tab;
        if (activePage.dirty && tab == activePage.tab) {
            refreshList();
            activePage.dirty = false;
            saveBoundPageState();
        }
        if (scanning) return;
        PageUi first = activePage;
        for (PageUi page : pages) {
            if (page == null || page == first || page.list == null || page.adapter == null
                    || !page.dirty) continue;
            tab = page.tab;
            bindPage(page.tab);
            refreshList();
            page.dirty = false;
            saveBoundPageState();
        }
        tab = savedTab;
        bindPage(savedTab);
    }

    /** 一次构建班次 → 文件夹 → 行的扁平模型，滚动时不再重复分组。 */
    private void ensurePrintedFolderIndex() {
        if (folderIndexSnapshot == snapshot) return;
        folderIndexSnapshot = snapshot;
        printedFolderOfPaper.clear();
        if (snapshot == null) return;
        Map<String, Integer> counts = new HashMap<>();
        for (Paper paper : snapshot.printed) {
            if (!PrintedFeed.folderable(paper)) continue;
            String key = paper.shiftStart + "|" + paper.sortGroup;
            Integer count = counts.get(key);
            counts.put(key, count == null ? 1 : count + 1);
        }
        for (Paper paper : snapshot.printed) {
            if (!PrintedFeed.folderable(paper)) continue;
            String key = paper.shiftStart + "|" + paper.sortGroup;
            Integer count = counts.get(key);
            if (count != null && count >= 2) printedFolderOfPaper.put(paper.name, key);
        }
    }

    private void rebuildPrintedFeed() {
        ensurePrintedFolderIndex();
        if (tab != TAB_PRINTED || snapshot == null) {
            if (snapshot == null) {
                printedFeed = Collections.emptyList();
                printedOverview = "";
            }
            return;
        }
        boolean filtered = matches != null;
        List<Paper> source = filtered ? matches : snapshot.printed;
        printedFeed = PrintedFeed.build(source, filtered, expandedPrintedFolders,
                collapsedSearchFolders, System.currentTimeMillis());
        if (filtered) return;
        int shifts = 0;
        int groups = 0;
        for (PrintedFeed.Entry entry : printedFeed) {
            if (entry.type == PrintedFeed.TYPE_SHIFT) {
                shifts++;
                groups += entry.shiftGroups;
            }
        }
        printedOverview = shifts + " 个班次 · " + groups + " 类 · " + source.size() + " 份";
        if (ui.largeType()) {
            printedOverview = shifts + " 班次 · " + source.size() + " 份";
        }
        if (!bulkSelecting) overview.setText(printedOverview);
    }

    private void togglePrintedFolder(PrintedFeed.Entry entry) {
        if (entry == null || entry.folderKey == null) return;
        boolean filtering = matches != null;
        if (entry.expanded) {
            if (filtering) collapsedSearchFolders.add(entry.folderKey);
            else expandedPrintedFolders.remove(entry.folderKey);
        } else {
            if (filtering) collapsedSearchFolders.remove(entry.folderKey);
            else expandedPrintedFolders.add(entry.folderKey);
        }
        rebuildPrintedFeed();
        adapter.notifyDataSetChanged();
    }

    private void togglePrintedFolderSelection(PrintedFeed.Entry entry) {
        if (entry == null || !bulkSelecting || blockedByBatch()) return;
        long now = System.currentTimeMillis();
        if (BulkSelection.folderState(entry.papers, bulkPapers, now,
                protectedPaperNames) < 0) {
            toast("这项正在打印或已变化，暂不可选择");
            return;
        }
        BulkSelection.toggleFolder(entry.papers, bulkPapers, now, protectedPaperNames);
        adapter.notifyDataSetChanged();
        updateSelection();
    }

    private boolean recent() {
        return tab == TAB_UNPRINTED && snapshot != null && snapshot.unprinted.isEmpty()
                && !snapshot.printed.isEmpty() && recordError == null && storageError == null;
    }

    private void updateEmpty() {
        boolean complete = recent();
        boolean blank = complete || adapter.getCount() == 0;
        list.setVisibility(blank ? View.GONE : View.VISIBLE);
        if (listSection != null) {
            listSection.setVisibility(blank ? View.GONE : View.VISIBLE);
        }
        stateHost.setVisibility(blank ? View.VISIBLE : View.GONE);
        findPending.setVisibility(!blank && !findingPending
                ? View.VISIBLE : View.GONE);
        if (blank || tab == TAB_UNPRINTED) {
            bulkAction.setVisibility(View.GONE);
        }
        completeHome.setVisibility(complete ? View.VISIBLE : View.GONE);
        emptyScroll.setVisibility(complete ? View.GONE : View.VISIBLE);

        if (complete) {
            ensureCleanSummary();
            int cleanTotal = cleanSummaryTotal;
            long cleanBytes = cleanSummaryBytes;
            long printedBytes = cleanSummaryPrintedBytes;
            int days = Cleanup.defaultDays(snapshot);
            boolean autoOff = snapshot.keepDaysKnown && snapshot.keepDays == 0;
            String daysLabel = autoOff ? "自动清理已关闭"
                    : snapshot.keepDaysKnown ? "自动保留 " + days + " 天"
                    : "默认保留 " + days + " 天";
            String cleanTitle = cleanTotal > 0
                    ? "可清理 " + cleanTotal + " 项 · 释放约 " + Cleanup.bytesLabel(cleanBytes)
                    : "已打印文件约 " + Cleanup.bytesLabel(printedBytes);
            String cleanBody = cleanTotal > 0
                    ? "共占用 " + Cleanup.bytesLabel(printedBytes) + " · 知微" + daysLabel
                    : "暂无可清理项 · 知微" + daysLabel;
            completeHome.bind(snapshot, cleanTitle, cleanBody);
            completeHome.setScanning(scanning, scanProgressVisible);
            if (!completeShown) {
                completeShown = true;
                activePage.completeShown = true;
                completeHome.enter();
            }
        } else {
            completeShown = false;
            if (activePage != null) activePage.completeShown = false;
        }
        if (!blank || complete) return;

        boolean canRescan = storageError == null && matches == null
                && (snapshot != null || recordError != null);
        emptyAction.setVisibility(canRescan ? View.VISIBLE : View.GONE);
        int icon = R.drawable.ic_document;
        int iconContainer = ui.primaryContainer;
        int iconTint = ui.onPrimaryContainer;
        Festival.Info season = Festival.at(System.currentTimeMillis(), ui.style.festival);
        boolean seasonal = false;
        if (festivalArt != null) festivalArt.setVisibility(View.GONE);
        if (storageError != null) {
            emptyTitle.setText("等待文件访问权限");
            emptyBody.setText("授权后即可读取 Download/知微纸单 目录。");
            icon = R.drawable.ic_warning;
            iconContainer = ui.warningContainer;
            iconTint = ui.onWarningContainer;
        } else if (snapshot == null) {
            boolean failed = !scanning && recordError != null;
            emptyTitle.setText(failed ? "未能读取纸单" : "正在扫描纸单");
            emptyBody.setText(failed ? "请检查目录与文件访问权限。" : "正在读取目录和待核对任务。");
            icon = failed ? R.drawable.ic_warning : R.drawable.ic_document;
            if (failed) {
                iconContainer = ui.warningContainer;
                iconTint = ui.onWarningContainer;
            }
        } else if (matches != null) {
            emptyTitle.setText("没有匹配的纸单");
            emptyBody.setText("试试单号末几位、供应商，或清空查找内容。");
            icon = R.drawable.ic_search;
        } else if (tab == TAB_PRINTED) {
            emptyTitle.setText("还没有打印记录");
            emptyBody.setText("核对出纸或手动标记后，可在这里查找和补打。");
            icon = R.drawable.ic_document;
        } else if (season.active()) {
            seasonal = true;
            emptyTitle.setText(season.emptyTitle);
            emptyBody.setText("知微推送新纸单后，重新扫描即可看到。");
            icon = R.drawable.ic_document;
        } else {
            emptyTitle.setText("暂无待打印纸单");
            emptyBody.setText("知微推送新纸单后，重新扫描即可看到。");
            icon = R.drawable.ic_document;
        }
        if (festivalArt != null && seasonal) {
            festivalArt.setVisibility(View.VISIBLE);
            festivalArt.setContentDescription(null);
        }
        emptyIcon.setImageResource(icon);
        emptyIcon.setImageTintList(ColorStateList.valueOf(iconTint));
        emptyIcon.setBackground(ui.corners(iconContainer, 30, 30, 10, 30));
    }

    /** 打印包上下文条：未打印页只提示待打印/可补打，已打印页作为历史包与清理入口。 */
    private void updatePackStrips() {
        if (snapshot == null) {
            for (PageUi page : pages) if (page != null && page.packStrip != null) {
                page.packStrip.setVisibility(View.GONE);
            }
            return;
        }
        int totalPacks = snapshot.totalPacks;
        int pendingPacks = snapshot.pendingPacks;
        int pendingItems = snapshot.pendingPackItems;
        int remainingItems = snapshot.remainingPackItems;
        int cleanablePacks = cleanablePackCount();
        PageUi up = pages[TAB_UNPRINTED];
        if (up != null && up.packStrip != null) {
            if (pendingPacks > 0 && !snapshot.unprinted.isEmpty()
                    && !findingPendingFor(up)) {
                boolean coversAll = fullPack != null;
                String title = coversAll ? "本批已合为打印包"
                        : pendingPacks + " 个打印包待打印";
                String body = coversAll
                        ? fullPack.count() + " 份 · " + fullPack.pages + " 页 · 可直接整包出纸"
                        : (remainingItems > 0
                        ? "可补打剩余 " + remainingItems + " 份 · 共 " + pendingItems + " 份"
                        : "共 " + pendingItems + " 份 · 点按查看包内顺序");
                bindPackStrip(up, title, body, coversAll);
            } else {
                up.packStrip.setVisibility(View.GONE);
            }
        }
        PageUi pr = pages[TAB_PRINTED];
        if (pr != null && pr.packStrip != null) {
            if (totalPacks > 0 && !findingPendingFor(pr)) {
                int printedPacks = totalPacks - pendingPacks;
                String body = printedPacks + " 个已打印"
                        + (pendingPacks > 0 ? " · " + pendingPacks + " 个待打印" : "")
                        + (cleanablePacks > 0 ? " · " + cleanablePacks + " 个可清理" : "");
                bindPackStrip(pr, "打印包  " + totalPacks, body, false);
            } else {
                pr.packStrip.setVisibility(View.GONE);
            }
        }
    }

    private boolean findingPendingFor(PageUi page) {
        return page.searching || page == activePage && findingPending;
    }

    private void bindPackStrip(PageUi page, String title, String body, boolean prominent) {
        LinearLayout strip = page.packStrip;
        boolean wasHidden = strip.getVisibility() != View.VISIBLE;
        int stripKey = (title + '\u0001' + body + (prominent ? "\u0002" : "\u0003")).hashCode();
        if (!wasHidden && page.packStripKey == stripKey) return;
        page.packStripKey = stripKey;
        strip.setVisibility(View.VISIBLE);
        page.packStripTitle.setText(title);
        page.packStripBody.setText(body);
        int fill = prominent ? ui.primaryContainer : ui.surfaceContainer;
        int fgTitle = prominent ? ui.onPrimaryContainer : ui.onSurface;
        int fgBody = prominent ? Ink.withAlpha(ui.onPrimaryContainer, 0.80f) : ui.onSurfaceVariant;
        int iconBg = prominent ? ui.surfaceLow : ui.primaryContainer;
        int iconFg = prominent ? ui.onPrimaryContainer : ui.onPrimaryContainer;
        strip.setBackground(ui.ripple(fill, 18, prominent ? ui.onPrimaryContainer : ui.onSurface));
        page.packStripTitle.setTextColor(fgTitle);
        page.packStripBody.setTextColor(fgBody);
        page.packStripIcon.setImageResource(R.drawable.ic_pack);
        page.packStripIcon.setImageTintList(ColorStateList.valueOf(iconFg));
        page.packStripIcon.setBackground(ui.rounded(iconBg, 11));
        page.packStripChevron.setImageDrawable(ui.iconDrawable(R.drawable.ic_next,
                prominent ? ui.onPrimaryContainer : ui.onSurfaceVariant));
        strip.setContentDescription(title + "，" + body + "，点按查看打印包");
        if (wasHidden) ui.reveal(strip);
    }

    /** 未打印页优先直达当前整包；多个包时进入包列表，已打印页汇总全部包。 */
    private void openPackContext(int fromTab) {
        if (snapshot == null || snapshot.packs.isEmpty() || blockedByBatch()) return;
        if (fromTab == TAB_UNPRINTED) {
            if (fullPack != null) {
                showPackSheet(fullPack);
                return;
            }
            List<PrintPack> pending = new ArrayList<>();
            for (PrintPack pack : snapshot.packs) {
                if (!pack.printed && pack.manifest) pending.add(pack);
            }
            if (pending.size() == 1) {
                showPackSheet(pending.get(0));
                return;
            }
        } else if (snapshot.packs.size() == 1) {
            showPackSheet(snapshot.packs.get(0));
            return;
        }
        showPackHub(fromTab);
    }

    private void updateSelection() {
        if (tab == TAB_PRINTED) {
            if (bulkSelecting) updateBulkSelection();
            else bottomOuter.setVisibility(View.GONE);
            return;
        }
        setPrintDanger(false);
        print.setContentDescription(null);
        markSelected.setText(ui.largeType() ? "标记" : "标记已打印");
        markSelected.setContentDescription("标记所选纸单为已打印，不会出纸");
        styleMarkSelected(false);
        markSelected.setEnabled(true);
        markSelected.setAlpha(1f);
        int count = selected.size();
        selectionOrder.clear();
        Paper first = null;
        int effectiveCopies = 1;
        if (snapshot != null && count > 0) {
            int order = 1;
            for (Paper paper : snapshot.unprinted) {
                if (selected.contains(paper.name)) {
                    if (first == null) first = paper;
                    effectiveCopies = Math.max(effectiveCopies, paper.copiesFor(printCopies, singlePageTwo));
                    selectionOrder.put(paper.name, order++);
                    if (order > count) break;
                }
            }
        }
        boolean busy = batch != null || merging;
        boolean filtered = tab == TAB_UNPRINTED && matches != null;
        int visibleSelected = filtered ? 0 : count;
        if (filtered && count > 0) {
            for (Paper p : matches) if (selected.contains(p.name)) visibleSelected++;
        }
        hiddenCount = count - visibleSelected;
        boolean hasWork = tab == TAB_UNPRINTED && snapshot != null && !snapshot.unprinted.isEmpty()
                && (count > 0 || !filtered || !matches.isEmpty());
        boolean typing = limitedHeight && search != null && search.hasFocus()
                && searchBar.getVisibility() == View.VISIBLE;
        boolean showBottom = busy || hasWork && !typing;
        if (showBottom && bottomOuter.getVisibility() != View.VISIBLE) {
            bottomOuter.setVisibility(View.VISIBLE);
            ui.reveal(bottomOuter);
        } else if (!showBottom) {
            bottomOuter.setVisibility(View.GONE);
        }
        selectAll.setVisibility(busy || filtered && matches.isEmpty() ? View.GONE : View.VISIBLE);
        boolean all = filtered ? matches.size() == visibleSelected : allSelected();
        selectAll.setText(all ? (ui.largeType() ? "取消" : "取消全选") : "全选");
        selectAll.setContentDescription((all ? "取消全选" : "全选")
                + (filtered ? "当前查找结果" : "未打印纸单"));
        markSelected.setVisibility(!busy && count > 0 ? View.VISIBLE : View.GONE);
        selection.setVisibility(busy || count > 0 ? View.VISIBLE : View.GONE);
        selection.setClickable(!busy && count > 0);
        if (busy) {
            selection.setCompoundDrawables(null, null, null, null);
        } else if (selection.getCompoundDrawablesRelative()[2] == null) {
            ui.endIcon(selection, R.drawable.ic_next, ui.primary);
        }
        selection.setFocusable(!busy && count > 0);
        selection.setContentDescription(!busy && count > 0
                ? "已选 " + count + " 份，" + (hiddenCount > 0 ? "含结果外 " + hiddenCount + " 份，" : "")
                        + (first == null ? "" : "首份 " + first.queueLabel() + "，") + "查看打印顺序" : null);
        print.setEnabled(!merging && !marking);
        print.setAlpha(merging || marking ? 0.5f : 1f);
        if (merging) {
            selection.setText("正在合并为一份 PDF…");
            print.setText("正在合并");
        } else if (batch != null) {
            Paper current = batch.current();
            selection.setText("正在打印 " + (batch.index + 1) + "/" + batch.papers.size()
                    + (current == null ? "" : "  ·  " + current.title()));
            print.setText("结束打印");
        } else if (count > 0) {
            String hint = first == null || ui.largeType() ? "打印顺序" : "首份 " + first.queueLabel();
            if (hiddenCount > 0) hint = "含结果外 " + hiddenCount + " 份";
            selection.setText("已选 " + count + " 份  ·  " + hint);
            print.setText(hiddenCount > 0 ? "核对所选" : printLabel(count, effectiveCopies));
        } else if (filtered) {
            print.setText("打印结果" + (ui.largeType() ? "" : " " + matches.size() + " 份"));
        } else {
            int total = snapshot == null ? 0 : snapshot.unprinted.size();
            print.setText((fullPack == null ? "全部打印" : "打印整包") + (ui.largeType() ? "" : "  " + total + " 份"));
        }
    }

    private List<Paper> selectedPapers() {
        List<Paper> chosen = new ArrayList<>();
        for (Paper paper : snapshot.unprinted) {
            if (selected.contains(paper.name)) {
                chosen.add(paper);
            }
        }
        return chosen;
    }

    /** 打印份数的短标记：1 份时什么都不加。 */
    private static String copiesLabel(int copies) {
        return copies > 1 ? " × " + copies : "";
    }

    /** 底栏按钮文字：份数大于 1 时直接写出，免得点进去才知道会多出几份。 */
    private String printLabel(int count, int effectiveCopies) {
        if (count <= 1) {
            return effectiveCopies > 1 ? "打印 1 份" + copiesLabel(effectiveCopies) : "打印 1 份";
        }
        String base = (mergePreferred ? "合并打印" : "逐份打印")
                + (ui.largeType() ? "" : " " + count + " 份");
        return mergePreferred ? base + copiesLabel(effectiveCopies) : base;
    }

    /** 份数改变时的一句说明：写清实际会怎么排，不让人对着数字猜。 */
    private static String copiesHint(int copies) {
        return copies > 1
                ? "合并时每份排序单连续出 " + copies + " 份：左后、左后、右后、右后。"
                + "看板件配送单是随货标签，始终只出 1 份。"
                : "每份纸单按设定份数出纸，合并后仍按出单顺序排列。";
    }

    private static String singlePageTwoSupport(boolean enabled) {
        return enabled
                ? "只有 1 页的排序单补到 2 份；多页与看板件配送单不变。"
                : "已关闭：单页排序单也按所选份数出纸，不会自动补份。";
    }

    private static String copiesOptionDescription(int copies, boolean singlePageTwo) {
        if (copies == 1) {
            return "打印份数 1 份" + (singlePageTwo
                    ? "，单页排序单自动 2 份" : "，每份纸单只出一次");
        }
        return "打印份数 " + copies + " 份，排序单连续出 " + copies
                + " 份，看板件配送单固定 1 份";
    }

    /**
     * 打印份数选择器：分段单选，点一下立刻保存。设置页和打印顺序共用，
     * 两边显示同一个值；改完只刷新注释与底栏，不重扫、不关弹层。
     */
    private LinearLayout copiesRow(Runnable changed) {
        return copiesRow(changed, ui.surfaceContainer);
    }

    private LinearLayout copiesRow(Runnable changed, int idleBackground) {
        LinearLayout column = ui.column();
        TextView label = ui.label("打印份数");
        label.setPadding(ui.dp(2), 0, 0, ui.dp(8));
        column.addView(label);
        LinearLayout row = ui.row();
        TextView[] options = new TextView[PdfMerger.MAX_COPIES];
        for (int index = 0; index < PdfMerger.MAX_COPIES; index++) {
            final int value = index + 1;
            TextView option = ui.textButton(value + " 份");
            option.setTextSize(14);
            option.setPadding(ui.dp(2), ui.dp(6), ui.dp(2), ui.dp(6));
            ui.radio(option);
            ui.segment(option, index, PdfMerger.MAX_COPIES, value == printCopies, idleBackground);
            option.setContentDescription(copiesOptionDescription(value, singlePageTwo));
            option.setOnClickListener(view -> {
                if (value == printCopies) return;
                printCopies = value;
                getPreferences(MODE_PRIVATE).edit().putInt("copies", value).apply();
                for (int i = 0; i < options.length; i++) {
                    ui.segment(options[i], i, PdfMerger.MAX_COPIES, i + 1 == value,
                            idleBackground);
                }
                view.announceForAccessibility("打印份数 " + value + " 份");
                changed.run();
            });
            options[index] = option;
            LinearLayout.LayoutParams cell = new LinearLayout.LayoutParams(0, MATCH_PARENT, 1f);
            if (index > 0) cell.setMarginStart(ui.dp(3));
            row.addView(option, cell);
        }
        column.addView(row);

        // 单页规则是一张整行可点的卡片：勾选标记与标题对齐，说明另起一行完整换行，
        // 不再用负 padding 把文字顶进上方控件。
        LinearLayout toggle = ui.row();
        toggle.setGravity(Gravity.TOP);
        toggle.setMinimumHeight(ui.dp(56));
        toggle.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
        toggle.setBackground(ui.ripple(idleBackground, 16, ui.primary));
        toggle.setFocusable(true);
        toggle.setClickable(true);
        ui.focus(toggle, ui.primary, 16);

        TextView marker = ui.text("", 13, ui.onPrimary, true);
        marker.setGravity(Gravity.CENTER);
        marker.setMinWidth(ui.dp(24));
        marker.setMinHeight(ui.dp(24));
        marker.setPadding(ui.dp(3), ui.dp(1), ui.dp(3), ui.dp(1));
        marker.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams markerLp = new LinearLayout.LayoutParams(
                WRAP_CONTENT, WRAP_CONTENT);
        markerLp.setMarginEnd(ui.dp(10));
        toggle.addView(marker, markerLp);

        LinearLayout textColumn = ui.column();
        textColumn.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        toggle.addView(textColumn, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f));
        TextView title = ui.text("单页排序单自动两份", 14.5f, ui.onSurface, false);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        textColumn.addView(title);
        TextView support = ui.text(singlePageTwoSupport(singlePageTwo), 12,
                ui.onSurfaceVariant, false);
        support.setPadding(0, ui.dp(3), 0, 0);
        support.setLineSpacing(ui.dp(2), 1f);
        textColumn.addView(support);

        Runnable[] render = new Runnable[1];
        render[0] = () -> {
            boolean checked = singlePageTwo;
            marker.setText(checked ? "✓" : "");
            marker.setSelected(checked);
            marker.setBackground(checked
                    ? ui.rounded(ui.primary, 8)
                    : ui.stroked(idleBackground, 8, ui.outline, 1.5f));
            String detail = singlePageTwoSupport(checked);
            support.setText(detail);
            toggle.setSelected(checked);
            toggle.setContentDescription("单页排序单自动两份，" + detail);
            for (int i = 0; i < options.length; i++) {
                options[i].setContentDescription(copiesOptionDescription(i + 1, checked));
            }
        };
        toggle.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName("android.widget.CheckBox");
                info.setCheckable(true);
                info.setChecked(host.isSelected());
            }
        });
        toggle.setOnClickListener(view -> {
            singlePageTwo = !singlePageTwo;
            getPreferences(MODE_PRIVATE).edit().putBoolean("singlePageTwo", singlePageTwo).apply();
            render[0].run();
            if (singlePageTwo) ui.pop(marker);
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            view.announceForAccessibility(singlePageTwo
                    ? "已开启单页排序单自动两份" : "已关闭单页排序单自动两份");
            changed.run();
        });
        render[0].run();
        LinearLayout.LayoutParams toggleLp = new LinearLayout.LayoutParams(
                MATCH_PARENT, WRAP_CONTENT);
        toggleLp.topMargin = ui.dp(8);
        column.addView(toggle, toggleLp);
        return column;
    }

    /** 打印顺序：把「已选第 1 份是谁」摊开，选定之前就能一眼核对。 */
    private void showQueueSheet() {
        if (snapshot == null || blockedByBatch()) {
            return;
        }
        List<Paper> chosen = selectedPapers();
        if (chosen.isEmpty()) {
            toast("先选要打印的纸单");
            return;
        }
        LinearLayout body = ui.column();
        CheckBox merge = new CheckBox(ui.context);
        ui.focus(merge, ui.primary, 12);
        merge.setText("合并为一份 PDF");
        merge.setTextSize(16);
        merge.setMinHeight(ui.dp(48));
        merge.setTextColor(ui.onSurface);
        merge.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        merge.setChecked(mergePreferred);
        merge.setButtonTintList(ColorStateList.valueOf(ui.primary));
        merge.setPadding(0, ui.dp(4), 0, 0);
        merge.setEnabled(chosen.size() > 1);
        merge.setVisibility(chosen.size() > 1 ? View.VISIBLE : View.GONE);
        body.addView(merge);

        TextView hint = ui.text("", 14, ui.onSurfaceVariant, false);
        hint.setPadding(0, ui.dp(6), 0, ui.dp(12));
        TextView start = ui.button("", true);
        // refresh 与份数行互相引用：先各自建好，再通过这一格互相拿到对方。
        final Runnable[] refreshRef = new Runnable[1];
        LinearLayout copies = copiesRow(() -> {
            if (refreshRef[0] != null) refreshRef[0].run();
            updateSelection();
        });
        Runnable refresh = () -> {
            boolean merged = mergeSelection(chosen);
            int effectiveCopies = 1;
            for (Paper paper : chosen) {
                effectiveCopies = Math.max(effectiveCopies, paper.copiesFor(printCopies, singlePageTwo));
            }
            // 多选逐份时改份数不生效，索性不摆出来，免得误以为会多打几份；
            // 只选一份排序单时仍摆着：调到 2 份会改走合并；单份配送单固定 1 份，不摆。
            boolean singleBoard = chosen.size() == 1 && !chosen.get(0).isDelivery();
            copies.setVisibility(merged || singleBoard ? View.VISIBLE : View.GONE);
            String copyPlan = printCopies > 1
                    ? "排序单每份连续出 " + printCopies + " 份"
                    : effectiveCopies > 1 ? "单页排序单自动补到 2 份" : "每份纸单只出 1 份";
            hint.setText(effectiveCopies > 1 && merged
                    ? "按出单顺序合并，" + copyPlan
                    + "，看板件配送单固定 1 份，只打开一次打印预览。"
                    : merged ? "按出单顺序合并，只打开一次打印预览。"
                    : chosen.size() > 1 ? "按出单顺序逐份预览，每份的份数在预览里选。"
                    : "请在打印预览中点「开始打印」。");
            start.setText(chosen.size() > 1
                    ? (merged ? "合并打印 " + chosen.size() + " 份" + copiesLabel(effectiveCopies)
                    : "逐份打印 " + chosen.size() + " 份")
                    : merged ? "开始打印" + copiesLabel(effectiveCopies) : "开始打印");
        };
        refreshRef[0] = refresh;
        body.addView(copies);
        refresh.run();
        body.addView(hint);

        Sheet sheet = sheet("打印顺序  ·  " + chosen.size() + " 份",
                orderList(body, chosen, null));
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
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

    /** 顺序核对和打印包共用回收池机制，长清单只创建窗口内的行。 */
    private ListView orderList(View header, List<?> items, View footer) {
        ListView rows = new ListView(this);
        rows.setItemsCanFocus(true);
        rows.setPadding(ui.dp(22), 0, ui.dp(22), 0);
        rows.setDivider(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        rows.setDividerHeight(ui.dp(3));
        rows.setSelector(android.R.color.transparent);
        rows.addHeaderView(header, null, false);
        if (footer != null) rows.addFooterView(footer, null, false);
        rows.setAdapter(new BaseAdapter() {
            @Override public int getCount() { return items.size(); }
            @Override public Object getItem(int position) { return items.get(position); }
            @Override public long getItemId(int position) { return position; }
            @Override public boolean areAllItemsEnabled() { return false; }
            @Override public boolean isEnabled(int position) { return false; }

            @Override
            public View getView(int position, View recycled, ViewGroup parent) {
                OrderRow row = recycled == null ? new OrderRow() : (OrderRow) recycled;
                row.bind(position + 1, getItem(position));
                return row;
            }
        });
        return rows;
    }

    private final class OrderRow extends LinearLayout {
        private final TextView number = ui.text("", 14, ui.onPrimary, true);
        private final TextView title = ui.text("", 16, ui.onSurface, true);
        private final TextView info = ui.text("", 13, ui.onSurfaceVariant, false);
        private final TextView note = ui.text("", 13, ui.onSurfaceVariant, false);

        OrderRow() {
            super(MainActivity.this);
            setPadding(ui.dp(10), ui.dp(11), ui.dp(10), ui.dp(11));
            setBackground(ui.rounded(ui.surfaceContainer, 16));
            number.setMinWidth(ui.dp(32));
            number.setMinHeight(ui.dp(32));
            number.setGravity(Gravity.CENTER);
            number.setPadding(ui.dp(5), ui.dp(3), ui.dp(5), ui.dp(3));
            number.setBackground(ui.rounded(ui.primary, 12));
            addView(number, new LayoutParams(WRAP_CONTENT, WRAP_CONTENT));
            LinearLayout column = ui.column();
            column.setPadding(ui.dp(12), 0, 0, 0);
            column.addView(title);
            info.setPadding(0, ui.dp(3), 0, 0);
            column.addView(info);
            note.setPadding(0, ui.dp(3), 0, 0);
            column.addView(note);
            addView(column, flex());
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
            column.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            number.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        void bind(int position, Object item) {
            number.setText(String.valueOf(position));
            String prefix = "第 " + position + " 份，";
            if (item instanceof Paper paper) {
                title.setText(paper.title());
                info.setText(paper.codes());
                note.setText(paper.summaryLine());
                setContentDescription(prefix + paper.spoken());
            } else {
                PrintPack.Item member = (PrintPack.Item) item;
                title.setText(member.title());
                info.setText(member.identityLine());
                note.setText(member.printed ? "已打印" : member.stale ? "源文件已更新" : "未打印");
                note.setTextColor(member.printed ? ui.success
                        : member.stale ? ui.warning : ui.onSurfaceVariant);
                setContentDescription(prefix + member.spoken());
            }
            info.setVisibility(info.length() == 0 ? GONE : VISIBLE);
            note.setVisibility(note.length() == 0 ? GONE : VISIBLE);
        }
    }

    private boolean allSelected() {
        return snapshot != null && !snapshot.unprinted.isEmpty()
                && selected.size() == snapshot.unprinted.size();
    }

    private void toggleSelectAll() {
        if (snapshot == null || blockedByBatch()) {
            return;
        }
        List<Paper> scope = matches == null ? snapshot.unprinted : matches;
        boolean clear = true;
        for (Paper paper : scope) {
            if (!selected.contains(paper.name)) {
                clear = false;
                break;
            }
        }
        for (Paper paper : scope) {
            if (clear) selected.remove(paper.name);
            else selected.add(paper.name);
        }
        adapter.notifyDataSetChanged();
        updateSelection();
    }

    // ------------------------------------------------------------------ 多选与清理

    private void toggleBulkSelection() {
        if (bulkSelecting) {
            exitBulkSelection();
            return;
        }
        if (bulkBlocked()) return;
        if (snapshot == null || tab != TAB_PRINTED) return;
        bulkPapers.clear();
        bulkSelecting = true;
        if (pages[TAB_PRINTED] != null) pages[TAB_PRINTED].dirty = true;
        updateHeader();
    }

    private void enterBulkSelection() {
        if (snapshot == null || tab != TAB_PRINTED) return;
        if (bulkBlocked()) return;
        bulkPapers.clear();
        bulkSelecting = true;
        if (pages[TAB_PRINTED] != null) pages[TAB_PRINTED].dirty = true;
        updateHeader();
    }

    /** 已打印页长按纸单：直接进入多选并勾选这一份。 */
    private void enterBulkSelectionWithPaper(Paper paper) {
        if (bulkSelecting || tab != TAB_PRINTED || snapshot == null || paper == null) return;
        long now = System.currentTimeMillis();
        if (!BulkSelection.eligible(paper, now, protectedPaperNames)) {
            toast("这项正在打印或已变化，暂不可选择");
            return;
        }
        if (bulkBlocked()) return;
        bulkPapers.clear();
        bulkPapers.add(paper.name);
        bulkSelecting = true;
        if (pages[TAB_PRINTED] != null) pages[TAB_PRINTED].dirty = true;
        updateHeader();
    }

    /** 已打印页长按文件夹：进入多选并一次勾选整类可操作纸单。 */
    private void enterBulkSelectionWithFolder(PrintedFeed.Entry entry) {
        if (bulkSelecting || tab != TAB_PRINTED || snapshot == null || entry == null) return;
        long now = System.currentTimeMillis();
        if (BulkSelection.folderState(entry.papers, bulkPapers, now,
                protectedPaperNames) < 0) {
            toast("这项正在打印或已变化，暂不可选择");
            return;
        }
        if (bulkBlocked()) return;
        bulkPapers.clear();
        BulkSelection.toggleFolder(entry.papers, bulkPapers, now, protectedPaperNames);
        bulkSelecting = true;
        if (pages[TAB_PRINTED] != null) pages[TAB_PRINTED].dirty = true;
        updateHeader();
    }

    private boolean bulkBlocked() {
        if (cleaning) {
            toast("正在清理文件，请稍等");
            return true;
        }
        if (blockedByBatch()) return true;
        if (snapshot == null) {
            toast("正在扫描纸单，请稍候");
            return true;
        }
        return false;
    }

    private void exitBulkSelection() {
        if (!bulkSelecting && bulkPapers.isEmpty()) return;
        bulkSelecting = false;
        bulkPapers.clear();
        if (pages[TAB_PRINTED] != null) pages[TAB_PRINTED].dirty = true;
        updateHeader();
    }

    private int markSelectedStyle = -1;

    /** 「标记已打印 / 清理」按钮的两套配色只在切换时重建 Drawable。 */
    private void styleMarkSelected(boolean bulkError) {
        int next = bulkError ? 1 : 0;
        if (markSelectedStyle == next) return;
        markSelectedStyle = next;
        if (bulkError) {
            markSelected.setTextColor(ui.error);
            markSelected.setBackground(ui.ripple(ui.surfaceContainer, 24, ui.error));
            ui.focus(markSelected, ui.error, 24);
        } else {
            markSelected.setTextColor(ui.onSurfaceVariant);
            markSelected.setBackground(ui.ripple(Color.TRANSPARENT, 24, ui.primary));
            ui.focus(markSelected, ui.primary, 24);
        }
    }

    private void setPrintDanger(boolean danger) {
        if (printDanger == danger || print == null) return;
        printDanger = danger;
        if (danger) {
            print.setTextColor(ui.onError);
            print.setBackground(ui.ripple(ui.error, 26, ui.onError));
            ui.focus(print, ui.onError, 26);
        } else {
            print.setTextColor(ui.onPrimary);
            print.setBackground(ui.ripple(ui.primary, 26, ui.onPrimary));
            ui.focus(print, ui.primary, 26);
        }
    }

    private void updateBulkSelection() {
        long now = System.currentTimeMillis();
        int count = 0;
        int eligible = 0;
        int folders = 0;
        int outside = 0;
        long bytes = 0;
        boolean all = true;
        if (snapshot != null) {
            if (tab == TAB_PRINTED) {
                List<Paper> scope = matches != null ? matches : snapshot.printed;
                for (Paper paper : scope) {
                    if (!BulkSelection.eligible(paper, now, protectedPaperNames)) continue;
                    eligible++;
                    if (!bulkPapers.contains(paper.name)) all = false;
                }
                Set<String> selectedFolders = new HashSet<>();
                for (Paper paper : snapshot.printed) {
                    if (!bulkPapers.contains(paper.name)
                            || !BulkSelection.eligible(paper, now, protectedPaperNames)) continue;
                    count++;
                    bytes += paper.size;
                    String folder = printedFolderOfPaper.get(paper.name);
                    if (folder != null) selectedFolders.add(folder);
                }
                folders = selectedFolders.size();
                if (matches != null) {
                    int visible = 0;
                    for (Paper paper : matches) {
                        if (bulkPapers.contains(paper.name)) visible++;
                    }
                    outside = Math.max(0, count - visible);
                }
            }
        }
        if (eligible == 0) all = false;
        String size = Cleanup.bytesLabel(bytes);
        if (tab == TAB_PRINTED) {
            overview.setText(count > 0
                    ? "已选 " + count + " 份 · 预计释放 " + size
                    + (eligible > count ? " · 共 " + eligible + " 份可选" : "")
                    : "点按纸单或文件夹多选 · 共 " + eligible + " 份可选");
            boolean enabled = count > 0 && !marking;
            setPrintDanger(false);
            if (bottomOuter.getVisibility() != View.VISIBLE) {
                bottomOuter.setVisibility(View.VISIBLE);
                ui.reveal(bottomOuter);
            }
            selection.setVisibility(View.VISIBLE);
            selection.setClickable(false);
            selection.setFocusable(false);
            selection.setCompoundDrawablesRelative(null, null, null, null);
            StringBuilder summary = new StringBuilder();
            if (count > 0) {
                summary.append("已选 ").append(count).append(" 份");
                if (folders > 0) summary.append(" · ").append(folders).append(" 个文件夹");
                if (outside > 0) summary.append(" · 含结果外 ").append(outside);
            } else {
                summary.append("点按纸单或文件夹选择");
            }
            selection.setText(summary);
            selection.setContentDescription(count > 0
                    ? "已选 " + count + " 份"
                    + (folders > 0 ? "，涉及 " + folders + " 个文件夹" : "")
                    + (outside > 0 ? "，含查找结果外 " + outside + " 份" : "")
                    + "，下方可标记未打印或清理"
                    : "点按纸单或文件夹多选");
            selectAll.setVisibility(eligible > 0 && !marking ? View.VISIBLE : View.GONE);
            selectAll.setText(all ? (ui.largeType() ? "取消" : "取消全选") : "全选");
            selectAll.setContentDescription(all ? "取消全选当前列表" : "全选当前列表可选纸单");
            markSelected.setVisibility(View.VISIBLE);
            markSelected.setText("清理");
            markSelected.setContentDescription(count > 0
                    ? "清理所选的 " + count + " 份纸单，需再次确认"
                    : "先选择要清理的纸单");
            styleMarkSelected(true);
            markSelected.setEnabled(enabled);
            markSelected.setAlpha(enabled ? 1f : 0.45f);
            print.setEnabled(enabled);
            print.setAlpha(enabled ? 1f : 0.45f);
            print.setText(marking ? "更新中…" : "标记未打印");
            print.setContentDescription(enabled
                    ? "将所选的 " + count + " 份改回未打印，不删除文件"
                    : "先选择要改回未打印的纸单");
        }
    }

    private void confirmBulkUnprint() {
        if (bulkBlocked()) return;
        if (snapshot == null) return;
        long now = System.currentTimeMillis();
        List<Paper> chosen = new ArrayList<>();
        for (Paper paper : snapshot.printed) {
            if (bulkPapers.contains(paper.name)
                    && BulkSelection.eligible(paper, now, protectedPaperNames)) {
                chosen.add(paper);
            }
        }
        if (chosen.isEmpty()) {
            toast("所选纸单已不可更改，已重新核对");
            exitBulkSelection();
            return;
        }
        Set<String> chosenNames = new HashSet<>();
        for (Paper paper : chosen) chosenNames.add(paper.name);
        int folders = BulkSelection.folderCount(chosenNames, printedFolderOfPaper);
        showUnprintConfirm(chosen, folders);
    }

    private void showUnprintConfirm(List<Paper> chosen, int folders) {
        LinearLayout body = ui.column();
        body.setPadding(ui.dp(22), ui.dp(2), ui.dp(22), ui.dp(8));
        TextView title = ui.text("将 " + chosen.size() + " 份改回未打印？", 20,
                ui.onSurface, true);
        body.addView(title);
        TextView detail = ui.text("只改状态，不删除文件，也不会出纸。"
                + (folders > 0 ? "涉及 " + folders + " 个文件夹，" : "")
                + "这些纸单会回到「未打印」列表，所属打印包同步按未打印进度显示。",
                14, ui.onSurfaceVariant, false);
        detail.setLineSpacing(ui.dp(2), 1f);
        detail.setPadding(0, ui.dp(9), 0, 0);
        body.addView(detail);
        appendUnprintPreview(body, chosen, 6);
        Sheet sheet = sheet("标记未打印", body);
        TextView confirm = ui.button("标记 " + chosen.size() + " 份为未打印", true);
        confirm.setOnClickListener(v -> {
            sheet.dismiss();
            runMark(chosen, false, true);
        });
        TextView cancel = ui.textButton("取消");
        cancel.setOnClickListener(v -> sheet.dismiss());
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        actions.addView(confirm);
        actions.addView(cancel);
        sheet.actions.addView(actions);
        sheet.show();
    }

    private void appendUnprintPreview(LinearLayout parent, List<Paper> papers, int limit) {
        if (papers.isEmpty()) return;
        LinearLayout box = ui.column();
        box.setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(8));
        box.setBackground(ui.rounded(ui.surfaceContainer, 15));
        int shown = 0;
        for (Paper paper : papers) {
            if (shown >= limit) break;
            shown++;
            String title = paper.title()
                    + (paper.direction.isEmpty() ? "" : " · " + paper.direction);
            box.addView(cleanupPreviewRow(paper.label, title, paper.sizeLabel()));
        }
        if (papers.size() > shown) {
            TextView more = ui.text("另有 " + (papers.size() - shown) + " 份", 12,
                    ui.onSurfaceVariant, true);
            more.setPadding(ui.dp(2), ui.dp(6), 0, 0);
            box.addView(more);
        }
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                MATCH_PARENT, WRAP_CONTENT);
        params.topMargin = ui.dp(9);
        parent.addView(box, params);
    }

    /**
     * 单份与批量共用的状态写入：改回未打印复用已有内容指纹，大批量也无需重读 PDF；
     * 写入期间锁定交互，完成后重新扫描并退出多选。
     */
    private void runMark(List<Paper> papers, boolean printed, boolean clearBulk) {
        if (marking || papers == null || papers.isEmpty()) return;
        marking = true;
        status.setText("正在更新打印状态…");
        if (bulkSelecting) updateBulkSelection();
        else updateSelection();
        io.execute(() -> {
            PaperStore.MarkResult result = null;
            String error = null;
            try {
                result = PaperStore.setPrinted(papers, printed, "manual");
            } catch (Exception e) {
                error = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            final PaperStore.MarkResult finalResult = result;
            final String finalError = error;
            main.post(() -> {
                marking = false;
                if (isFinishing() || isDestroyed()) return;
                if (finalError != null) {
                    toast("状态写不进去：" + finalError);
                    updateHeader();
                    scan(true);
                    return;
                }
                int marked = finalResult == null ? 0 : finalResult.marked;
                int skipped = finalResult == null ? 0 : finalResult.skipped;
                if (marked == 0) {
                    toast(skipped > 0 ? "没有更改：纸单已变化，请重新扫描" : "没有更改");
                } else {
                    String message = printed
                            ? "已标记 " + marked + " 份为已打印"
                            : "已将 " + marked + " 份改回未打印";
                    if (skipped > 0) message += "，跳过 " + skipped + " 份（已变化或不可读）";
                    final PaperStore.MarkResult undoResult = finalResult;
                    notifyAction(message, "撤销", () -> runUndo(undoResult));
                }
                if (clearBulk) {
                    bulkSelecting = false;
                    bulkPapers.clear();
                }
                for (PageUi page : pages) if (page != null) page.dirty = true;
                updateHeader();
                scan(true);
            });
        });
    }

    /** 撤销最近一次人工标记：恢复写入前的共享状态并重扫。 */
    private void runUndo(PaperStore.MarkResult result) {
        if (result == null || marking) return;
        marking = true;
        io.execute(() -> {
            int restored = 0;
            String error = null;
            try {
                restored = PaperStore.undoMark(result);
            } catch (Exception e) {
                error = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            final int count = restored;
            final String failure = error;
            main.post(() -> {
                marking = false;
                if (isFinishing() || isDestroyed()) return;
                if (failure != null) toast("撤销失败：" + failure);
                else if (count == 0) toast("没有撤销：状态已变化");
                else toast("已撤销 " + count + " 份的标记");
                for (PageUi page : pages) if (page != null) page.dirty = true;
                updateHeader();
                scan(true);
            });
        });
    }

    private void toggleBulkSelectAll() {
        if (snapshot == null || blockedByBatch()) return;
        long now = System.currentTimeMillis();
        boolean all = true;
        int eligible = 0;
        if (tab == TAB_PRINTED) {
            List<Paper> scope = matches != null ? matches : snapshot.printed;
            for (Paper paper : scope) {
                if (!Cleanup.cleanablePaper(paper, now, protectedPaperNames)) continue;
                eligible++;
                if (!bulkPapers.contains(paper.name)) all = false;
            }
            if (eligible == 0) return;
            for (Paper paper : scope) {
                if (!Cleanup.cleanablePaper(paper, now, protectedPaperNames)) continue;
                if (all) bulkPapers.remove(paper.name);
                else bulkPapers.add(paper.name);
            }
        }
        adapter.notifyDataSetChanged();
        updateSelection();
    }

    private void confirmBulkCleanup() {
        if (bulkBlocked()) return;
        long now = System.currentTimeMillis();
        List<Paper> papers = new ArrayList<>();
        if (tab == TAB_PRINTED && snapshot != null) {
            for (Paper paper : snapshot.printed) {
                if (bulkPapers.contains(paper.name)
                        && Cleanup.cleanablePaper(paper, now, protectedPaperNames)) {
                    papers.add(paper);
                }
            }
        }
        if (papers.isEmpty()) {
            toast("所选纸单已不可清理，已重新核对");
            exitBulkSelection();
            return;
        }
        showCleanupConfirm(papers, Collections.emptyList());
    }

    private void confirmAllCleanup() {
        if (bulkBlocked()) return;
        long now = System.currentTimeMillis();
        List<Paper> papers = Cleanup.papers(snapshot, 0, now, protectedPaperNames);
        List<PrintPack> packs = Cleanup.packs(snapshot, 0, now, protectedPaperNames,
                protectedPackNames);
        if (papers.isEmpty() && packs.isEmpty()) {
            toast("没有可清理的已打印文件");
            return;
        }
        showCleanupConfirm(papers, packs);
    }

    private void appendCleanupPreview(LinearLayout parent, List<Paper> papers,
                                      List<PrintPack> packs, int limit) {
        int total = papers.size() + packs.size();
        if (total == 0) return;
        LinearLayout box = ui.column();
        box.setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(8));
        box.setBackground(ui.rounded(ui.surfaceContainer, 15));
        int shown = 0;
        for (Paper paper : papers) {
            if (shown >= limit) break;
            shown++;
            box.addView(cleanupPreviewRow("纸单", paper.shortTitle(), paper.sizeLabel()));
        }
        if (shown < limit) {
            for (PrintPack pack : packs) {
                if (shown >= limit) break;
                shown++;
                box.addView(cleanupPreviewRow("打印包", pack.timeLabel() + " · " + pack.title(),
                        pack.sizeLabel()));
            }
        }
        if (total > shown) {
            TextView more = ui.text("另有 " + (total - shown) + " 项", 12,
                    ui.onSurfaceVariant, true);
            more.setPadding(ui.dp(2), ui.dp(6), 0, 0);
            box.addView(more);
        }
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                MATCH_PARENT, WRAP_CONTENT);
        params.topMargin = ui.dp(9);
        parent.addView(box, params);
    }

    private LinearLayout cleanupPreviewRow(String label, String title, String size) {
        LinearLayout row = ui.row();
        row.setPadding(0, ui.dp(4), 0, ui.dp(4));
        TextView tag = ui.badge(label, ui.surfaceLow, ui.onSurfaceVariant);
        tag.setTextSize(11);
        tag.setPadding(ui.dp(6), ui.dp(2), ui.dp(6), ui.dp(2));
        row.addView(tag, new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT));
        TextView name = ui.text(title, 12.5f, ui.onSurface, false);
        name.setPadding(ui.dp(8), 0, ui.dp(6), 0);
        name.setMaxLines(1);
        name.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(name, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f));
        TextView bytes = ui.text(size, 12, ui.onSurfaceVariant, false);
        bytes.setFontFeatureSettings("tnum");
        row.addView(bytes);
        return row;
    }

    private void showCleanupConfirm(List<Paper> papers, List<PrintPack> packs) {
        if (cleaning) {
            toast("正在清理文件，请稍等");
            return;
        }
        long bytes = Cleanup.bytes(papers, packs);
        int total = papers.size() + packs.size();
        LinearLayout body = ui.column();
        body.setPadding(ui.dp(22), ui.dp(2), ui.dp(22), ui.dp(8));
        TextView title = ui.text("永久删除 " + Cleanup.countLabel(papers.size(), packs.size())
                + "？", 20, ui.onSurface, true);
        body.addView(title);
        TextView detail = ui.text("预计释放 " + Cleanup.bytesLabel(bytes)
                + "。只删除这些已打印的本地文件，未打印纸单和正在打印、待核对的任务不受影响。"
                + "删除后无法恢复。", 14, ui.onSurfaceVariant, false);
        detail.setLineSpacing(ui.dp(2), 1f);
        detail.setPadding(0, ui.dp(9), 0, 0);
        body.addView(detail);
        appendCleanupPreview(body, papers, packs, 5);
        Sheet sheet = sheet("清理已打印文件", body);
        TextView confirm = ui.dangerButton("永久清理 " + total + " 项");
        confirm.setOnClickListener(v -> {
            sheet.dismiss();
            runCleanup(papers, packs);
        });
        TextView cancel = ui.textButton("取消");
        cancel.setOnClickListener(v -> sheet.dismiss());
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        actions.addView(confirm);
        actions.addView(cancel);
        sheet.actions.addView(actions);
        sheet.show();
    }

    private void runCleanup(List<Paper> papers, List<PrintPack> packs) {
        if (cleaning || blockedByBatch()) return;
        final List<Paper> targetPapers = new ArrayList<>(papers);
        final List<PrintPack> targetPacks = new ArrayList<>(packs);
        final Set<String> guardPapers = new HashSet<>(protectedPaperNames);
        final Set<String> guardPacks = new HashSet<>(protectedPackNames);
        cleaning = true;
        io.execute(() -> {
            PaperStore.CleanupResult result = null;
            String error = null;
            try {
                result = PaperStore.deletePrinted(targetPapers, targetPacks, guardPapers,
                        guardPacks);
            } catch (Exception e) {
                error = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            final PaperStore.CleanupResult finalResult = result;
            final String finalError = error;
            main.post(() -> {
                cleaning = false;
                if (isFinishing() || isDestroyed()) return;
                bulkSelecting = false;
                bulkPapers.clear();
                if (pages[TAB_PRINTED] != null) pages[TAB_PRINTED].dirty = true;
                if (finalError != null) {
                    toast("清理失败：" + finalError);
                    updateHeader();
                    scan(true);
                    return;
                }
                int count = finalResult == null ? 0 : finalResult.total();
                if (count == 0) {
                    toast("没有删除：项目正在使用或已经变化");
                } else {
                    String message = "已清理 " + count + " 项"
                            + (finalResult.bytes > 0
                            ? " · 释放 " + Cleanup.bytesLabel(finalResult.bytes) : "");
                    if (finalResult.skipped > 0) message += "，跳过 " + finalResult.skipped + " 项";
                    if (!finalResult.warnings.isEmpty()) {
                        message += "，" + finalResult.warnings.size() + " 项删不掉";
                    }
                    toast(message);
                }
                updateHeader();
                scan(true);
            });
        });
    }

    private void showCleanupSheet() {
        if (cleaning) {
            toast("正在清理文件，请稍等");
            return;
        }
        if (blockedByBatch()) return;
        if (snapshot == null) {
            toast("正在扫描纸单，请稍候");
            return;
        }
        long now = System.currentTimeMillis();
        int keepDays = Cleanup.defaultDays(snapshot);
        boolean autoOff = snapshot.keepDaysKnown && snapshot.keepDays == 0;
        String keepNote = autoOff ? "知微自动清理已关闭"
                : snapshot.keepDaysKnown ? "知微自动清理保留 " + keepDays + " 天"
                : "知微自动清理默认保留 " + keepDays + " 天（以知微面板设置为准）";
        List<Paper> allPapers = Cleanup.papers(snapshot, 0, now, protectedPaperNames);
        List<PrintPack> allPacks = Cleanup.packs(snapshot, 0, now, protectedPaperNames,
                protectedPackNames);
        long totalBytes = Cleanup.bytes(allPapers, allPacks);
        int printedPackCount = 0;
        for (PrintPack pack : snapshot.packs) {
            if (pack.manifest && pack.allMembersPrinted) printedPackCount++;
        }

        LinearLayout body = ui.column();
        body.setPadding(ui.dp(22), ui.dp(2), ui.dp(22), ui.dp(8));
        LinearLayout summary = ui.column();
        summary.setPadding(ui.dp(13), ui.dp(11), ui.dp(13), ui.dp(11));
        summary.setBackground(ui.rounded(ui.surfaceContainer, 18));
        TextView sumTitle = ui.text(Cleanup.countLabel(snapshot.printed.size(),
                printedPackCount) + " · " + Cleanup.bytesLabel(Cleanup.printedBytes(snapshot)),
                15, ui.onSurface, true);
        summary.addView(sumTitle);
        TextView sumBody = ui.text(keepNote + "；手动清理只选已核实出纸且未被任务占用的文件，"
                + "当前可清理 " + Cleanup.countLabel(allPapers.size(), allPacks.size())
                + " · " + Cleanup.bytesLabel(totalBytes) + "。",
                12.5f, ui.onSurfaceVariant, false);
        sumBody.setLineSpacing(ui.dp(2), 1f);
        sumBody.setPadding(0, ui.dp(4), 0, 0);
        summary.addView(sumBody);
        body.addView(summary, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        TextView recLabel = ui.label("推荐清理 · 按打印时间");
        recLabel.setPadding(ui.dp(2), ui.dp(14), 0, ui.dp(6));
        body.addView(recLabel);
        final int[] days = {keepDays};
        final int[] options = Cleanup.dayOptionsFor(keepDays);
        LinearLayout optionHost = ui.column();
        final TextView[] optionViews = new TextView[options.length];
        final int[] localIndex = new int[options.length];
        final int[] localCount = new int[options.length];
        int perRow = ui.largeType() ? 3 : options.length;
        LinearLayout optionRow = null;
        int column = 0;
        for (int i = 0; i < options.length; i++) {
            if (column == 0) {
                optionRow = ui.row();
                LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                        MATCH_PARENT, WRAP_CONTENT);
                if (i > 0) rowParams.topMargin = ui.dp(4);
                optionHost.addView(optionRow, rowParams);
            }
            final int value = options[i];
            int rowStart = (i / perRow) * perRow;
            int rowEnd = Math.min(rowStart + perRow, options.length);
            localIndex[i] = i - rowStart;
            localCount[i] = rowEnd - rowStart;
            TextView option = ui.textButton(value + " 天");
            option.setTextSize(13.5f);
            option.setPadding(ui.dp(2), ui.dp(5), ui.dp(2), ui.dp(5));
            option.setMinHeight(ui.dp(42));
            option.setMinimumHeight(ui.dp(42));
            ui.radio(option);
            optionViews[i] = option;
            LinearLayout.LayoutParams cell = new LinearLayout.LayoutParams(0, MATCH_PARENT, 1f);
            if (column > 0) cell.setMarginStart(ui.dp(3));
            optionRow.addView(option, cell);
            column++;
            if (column >= perRow) column = 0;
        }
        body.addView(optionHost, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        TextView recInfo = ui.text("", 13.5f, ui.onSurface, true);
        recInfo.setPadding(ui.dp(2), ui.dp(10), 0, 0);
        body.addView(recInfo);
        LinearLayout recPreview = ui.column();
        body.addView(recPreview, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        Sheet[] sheetRef = new Sheet[1];
        final Runnable[] refreshRec = new Runnable[1];
        refreshRec[0] = () -> {
            long current = System.currentTimeMillis();
            List<Paper> rp = Cleanup.papers(snapshot, days[0], current, protectedPaperNames);
            List<PrintPack> rk = Cleanup.packs(snapshot, days[0], current, protectedPaperNames,
                    protectedPackNames);
            int total = rp.size() + rk.size();
            long bytes = Cleanup.bytes(rp, rk);
            recInfo.setText(total == 0
                    ? "没有超过 " + days[0] + " 天的已打印项目。"
                    : "将清理 " + Cleanup.countLabel(rp.size(), rk.size())
                    + " · 释放约 " + Cleanup.bytesLabel(bytes));
            recPreview.removeAllViews();
            appendCleanupPreview(recPreview, rp, rk, 4);
            TextView button = null;
            if (sheetRef[0] != null && sheetRef[0].actions.getChildCount() > 0
                    && sheetRef[0].actions.getChildAt(0) instanceof LinearLayout
                    && ((LinearLayout) sheetRef[0].actions.getChildAt(0))
                    .getChildCount() > 0
                    && ((LinearLayout) sheetRef[0].actions.getChildAt(0))
                    .getChildAt(0) instanceof TextView) {
                button = (TextView) ((LinearLayout) sheetRef[0].actions.getChildAt(0))
                        .getChildAt(0);
            }
            if (button != null) {
                button.setEnabled(total > 0);
                button.setAlpha(total > 0 ? 1f : 0.45f);
                button.setText(total > 0
                        ? "清理 " + days[0] + " 天前的 " + total + " 项"
                        : "没有可清理项目");
                final List<Paper> targetPapers = rp;
                final List<PrintPack> targetPacks = rk;
                button.setOnClickListener(v -> {
                    if (targetPapers.isEmpty() && targetPacks.isEmpty()) return;
                    if (sheetRef[0] != null) sheetRef[0].dismiss();
                    runCleanup(targetPapers, targetPacks);
                });
            }
        };
        for (int i = 0; i < options.length; i++) {
            final int index = i;
            optionViews[i].setOnClickListener(v -> {
                days[0] = options[index];
                for (int j = 0; j < options.length; j++) {
                    ui.segment(optionViews[j], localIndex[j], localCount[j],
                            options[j] == days[0]);
                }
                v.announceForAccessibility("清理 " + days[0] + " 天前的项目");
                refreshRec[0].run();
            });
            ui.segment(optionViews[i], localIndex[i], localCount[i], options[i] == days[0]);
        }

        TextView selectLabel = ui.label("逐项多选");
        selectLabel.setPadding(ui.dp(2), ui.dp(14), 0, ui.dp(6));
        body.addView(selectLabel);
        LinearLayout pickRow = ui.row();
        TextView pickPapers = ui.button("多选已打印纸单", false);
        pickPapers.setTextSize(14);
        pickPapers.setMinHeight(ui.dp(46));
        pickPapers.setOnClickListener(v -> {
            if (sheetRef[0] != null) sheetRef[0].dismiss();
            setTab(TAB_PRINTED, false);
            enterBulkSelection();
        });
        pickRow.addView(pickPapers, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f));
        if (snapshot != null && !snapshot.packs.isEmpty()) {
            TextView pickPacks = ui.button("管理打印包", false);
            pickPacks.setTextSize(14);
            pickPacks.setMinHeight(ui.dp(46));
            pickPacks.setOnClickListener(v -> {
                if (sheetRef[0] != null) sheetRef[0].dismiss();
                setTab(TAB_PRINTED, false);
                openPackContext(TAB_PRINTED);
            });
            LinearLayout.LayoutParams pickParams = new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f);
            pickParams.setMarginStart(ui.dp(6));
            pickRow.addView(pickPacks, pickParams);
        }
        body.addView(pickRow, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        Sheet sheet = sheet("清理已打印文件", body);
        sheetRef[0] = sheet;
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        TextView recommended = ui.dangerButton("清理");
        actions.addView(recommended);
        TextView all = ui.textButton("全部清理…");
        all.setTextColor(ui.error);
        all.setBackground(ui.ripple(Color.TRANSPARENT, 24, ui.error));
        ui.focus(all, ui.error, 22);
        all.setOnClickListener(v -> {
            sheet.dismiss();
            confirmAllCleanup();
        });
        actions.addView(all);
        TextView close = ui.textButton("关闭");
        close.setOnClickListener(v -> sheet.dismiss());
        actions.addView(close);
        sheet.actions.addView(actions);
        refreshRec[0].run();
        sheet.show();
    }

    // ------------------------------------------------------------------ 打印

    /** 逐份模式仅在明确处理当前项后推进。 */
    private static final class Batch {
        final List<Paper> papers;
        int index;

        Batch(List<Paper> papers) { this.papers = papers; }
        Paper current() { return papers.get(index); }
    }

    private void confirmMarkSelected() {
        if (snapshot == null || selected.isEmpty() || blockedByBatch()) {
            return;
        }
        List<Paper> chosen = selectedPapers();
        if (chosen.isEmpty()) {
            toast("所选纸单已不在未打印列表里");
            scan(true);
            return;
        }
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(ui.dp(22), ui.dp(4), ui.dp(22), ui.dp(8));
        body.addView(ui.text("标记所选为已打印？", 20, ui.onSurface, true));
        TextView detail = ui.text("共 " + chosen.size() + " 份"
                + (hiddenCount > 0 ? "，含查找结果外的 " + hiddenCount + " 份" : "")
                + "。只改状态，不会出纸。"
                + "知微之后才会按保留天数清理这些文件。", 14, ui.onSurfaceVariant, false);
        detail.setPadding(0, ui.dp(10), 0, 0);
        body.addView(detail);
        Sheet sheet = sheet("手动标记", body);
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        TextView confirm = ui.button("标记 " + chosen.size() + " 份为已打印", true);
        confirm.setOnClickListener(view -> {
            sheet.dismiss();
            runMark(chosen, true, false);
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
        if (marking) {
            toast("正在更新打印状态，请稍等");
            return true;
        }
        if (cleaning) {
            toast("正在清理文件，请稍等");
            return true;
        }
        if (batch == null && !merging && !launching && !verifying && previewJob == null) {
            return false;
        }
        toast(verifying ? "正在核对出纸，请稍等"
                : merging ? "正在合并纸单，请稍等" : "正在打印，请先结束本次打印");
        return true;
    }

    /**
     * 找一个覆盖当前全部未打印排序单、且没有旧版的打印包。
     *
     * <p>看板件配送单合进过一次包后，知微不会让它再跟着新包反复出现；滞留未打印的
     * 配送单仍留在列表里单独处理，不该阻止「全部打印」直接使用最新打印包。</p>
     */
    private PrintPack coveringPack() {
        return snapshot == null ? null : snapshot.coveringPack;
    }

    private void printAllUnprinted() {
        if (blockedByBatch()) {
            return;
        }
        if (scanning) {
            toast("正在扫描纸单，请稍候");
            return;
        }
        if (snapshot == null || snapshot.unprinted.isEmpty()) {
            scan(true);
            return;
        }
        // 知微已经把这一整批合成打印包时，直接用包：打印预览只开一次。
        PrintPack cover = matches == null ? fullPack : null;
        if (cover != null) {
            startPackPrint(cover);
            return;
        }
        selected.clear();
        for (Paper paper : matches == null ? snapshot.unprinted : matches) {
            selected.add(paper.name);
        }
        adapter.notifyDataSetChanged();
        updateSelection();
        // 全部打印是一次出很多张纸的动作：先把顺序摊开核对，再开始。
        showQueueSheet();
    }

    private void printSelected() {
        if (blockedByBatch()) return;
        if (scanning) {
            toast("正在扫描纸单，请稍候");
            return;
        }
        if (snapshot == null || selected.isEmpty()) {
            return;
        }
        List<Paper> chosen = selectedPapers();
        if (chosen.isEmpty()) {
            toast("所选纸单已不在未打印列表里");
            scan(true);
            return;
        }
        if (mergeSelection(chosen)) {
            startMerged(chosen);
        } else {
            startSequential(chosen);
        }
    }

    /**
     * 多选按用户的合并设置。单张排序单需要连续多份时也合包。
     *
     * <p>份数大于 1 时单份排序单也要合并：预览里的份数保持 1，出纸就是知微
     * 排好的那一份；看板件配送单固定 1 份，单份时不需要合并；逐份模式下份数
     * 由打印预览自己的「份数」决定。</p>
     */
    private boolean mergeSelection(List<Paper> papers) {
        if (papers.size() > 1) return mergePreferred;
        if (papers.isEmpty()) return false;
        return papers.get(0).copiesFor(printCopies, singlePageTwo) > 1;
    }

    private void startSequential(List<Paper> papers) {
        if (!ready() || papers.isEmpty()) return;
        batch = new Batch(papers);
        launchNext();
    }

    private boolean ready() {
        if (scanning || recordError != null) {
            toast(scanning ? "正在扫描纸单，请稍候" : "请先解决扫描错误");
            return false;
        }
        return !blockedByBatch();
    }

    private void launchNext() {
        // 逐份模式：普通份数交给打印预览自己的「份数」；单页排序单仍按开关
        // 自动排成 2 页，避免预览只出一张。
        Paper current = batch.current();
        int autoCopies = current == null ? 1 : current.copiesFor(1, singlePageTwo);
        prepare(Collections.singletonList(current), null, null, systemPreferred(), autoCopies);
    }

    private void startMerged(List<Paper> papers) {
        if (ready()) prepare(papers, null, null, systemPreferred(), printCopies);
    }

    private static List<Paper> members(PrintPack pack) {
        List<Paper> papers = new ArrayList<>();
        for (PrintPack.Item item : pack.items) {
            if (item.paper != null && !item.stale) papers.add(item.paper);
        }
        return papers;
    }

    private void startPackPrint(PrintPack pack) {
        // 打印包是知微按份数排好的成品，原样出纸，不再放大。
        if (ready()) prepare(members(pack), pack, null, systemPreferred(), 1);
    }

    private boolean systemPreferred() {
        return !huaweiInstalled() || getPreferences(MODE_PRIVATE).getBoolean("systemPrint", false);
    }

    private void prepare(List<Paper> papers, PrintPack pack, PrintJobs.Job retry, boolean system,
                         int copies) {
        boolean multiCopied = false;
        for (Paper paper : papers) {
            if (pack == null && paper.copiesFor(copies, singlePageTwo) > 1) {
                multiCopied = true;
                break;
            }
        }
        final boolean merge = retry == null && pack == null
                && (papers.size() > 1 || multiCopied);
        final int ticket = ++preparationGeneration;
        final List<String> names = new ArrayList<>(selected);
        selected.clear();
        launching = true;
        merging = merge;
        if (pages[TAB_UNPRINTED] != null) pages[TAB_UNPRINTED].dirty = true;
        updateHeader();
        status.setText(merge ? "正在合并纸单…" : "正在准备打印…");
        if (merge) main.postDelayed(() -> {
            if (ticket == preparationGeneration && merging) showMergeProgress(papers.size());
        }, 180);
        io.execute(() -> {
            PrintJobs.Job job = null;
            try {
                job = retry != null ? PrintJobs.retry(this, retry, system)
                        : PrintJobs.prepare(this, papers, pack, system, copies, singlePageTwo,
                        (done, count, name) -> main.post(() ->
                                updateMergeProgress(ticket, done, count, name)));
                if (ticket != preparationGeneration) throw new IllegalStateException("已取消");
                PrintJobs.save(this, job);
                PaperStore.reserve(job, retry);
                if (retry != null) PrintJobs.remove(this, retry);
                PrintJobs.Job ready = job;
                main.post(() -> {
                    launching = merging = false;
                    dismissMergeSheet();
                    if (isDestroyed() || isFinishing()) return;
                    if (ticket != preparationGeneration) {
                        restoreSelection(names);
                        finishJob(ready, false, false, "");
                        return;
                    }
                    if (!resumed) {
                        leavePending();
                        return;
                    }
                    preview(ready);
                });
            } catch (Exception error) {
                if (job != null) PrintJobs.remove(this, job);
                main.post(() -> {
                    launching = merging = false;
                    batch = null;
                    dismissMergeSheet();
                    if (isDestroyed() || isFinishing()) return;
                    restoreSelection(names);
                    if (ticket != preparationGeneration) return;
                    if (error instanceof PdfMerger.MergeException) {
                        showMergeFailed(error.getMessage(), papers, copies);
                    } else {
                        toast("未提交：" + error.getMessage());
                        scan(true);
                    }
                });
            }
        });
    }

    private void preview(PrintJobs.Job job) {
        previewJob = job;
        status.setText("等待预览返回 · " + job.pages + " 页 · " + job.code());
        try {
            if (job.system) {
                SystemPrint.launch(this, job, () -> main.post(() -> {
                    if (previewJob == job && resumed && !isDestroyed()) review(job);
                }));
            } else {
                Uri uri = PaperProvider.uriFor(job);
                Intent intent = new Intent(Intent.ACTION_VIEW)
                        .setClassName(HUAWEI_PKG, HUAWEI_ACTIVITY)
                        .setDataAndType(uri, "application/pdf")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        .putExtra(Intent.EXTRA_TITLE, job.name);
                intent.setClipData(ClipData.newRawUri(job.name, uri));
                startActivityForResult(intent, REQ_PRINT);
            }
        } catch (Exception e) {
            previewJob = null;
            showReview(job, "未能打开预览，可切换打印方式或放弃", false);
        }
    }

    private void showPending() {
        if (scanning || blockedByBatch() || pendingJobs.isEmpty()) return;
        if (pendingJobs.size() == 1) {
            review(pendingJobs.get(0));
            return;
        }
        LinearLayout body = ui.column();
        Sheet sheet = sheet("选择待核对任务", body);
        for (PrintJobs.Job job : pendingJobs) {
            TextView row = ui.textButton(summary(job) + "\n" + job.title());
            row.setOnClickListener(v -> {
                sheet.dismiss();
                review(job);
            });
            body.addView(row);
        }
        sheet.show();
    }

    private String summary(PrintJobs.Job job) {
        return (job.system ? "系统" : "华为") + " · "
                + new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(new Date(job.createdAt))
                + " · " + job.pages + " 页"
                + (job.copies > 1 ? " · 打印份数 " + job.copies : "")
                + " · " + job.code();
    }

    private void review(PrintJobs.Job job) {
        previewJob = null;
        boolean allowConfirmation = true;
        String hint = "华为预览不会返回出纸回执，请对照实物核对页数后手动确认。";
        if (job.system) {
            try {
                SystemPrint.Status state = SystemPrint.status(this, job);
                hint = state.message;
                allowConfirmation = state.allowConfirmation;
            } catch (Exception unavailable) {
                hint = "系统状态不可用，请对照实物核对页数";
            }
        }
        showReview(job, hint, allowConfirmation);
    }

    private void showReview(PrintJobs.Job job, String hint, boolean allowConfirmation) {
        if (isFinishing() || isDestroyed()) return;
        LinearLayout body = ui.column();
        body.setPadding(ui.dp(22), 0, ui.dp(22), ui.dp(4));
        body.addView(ui.text(summary(job), 13, ui.primary, true));
        TextView jobTitle = ui.text(job.title(), 19, ui.onSurface, true);
        jobTitle.setPadding(0, ui.dp(4), 0, 0);
        if (Build.VERSION.SDK_INT >= 28) jobTitle.setAccessibilityHeading(true);
        body.addView(jobTitle);
        TextView message = ui.text(hint, 13.5f, ui.onSurfaceVariant, false);
        message.setLineSpacing(ui.dp(2), 1f);
        message.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
        message.setBackground(ui.rounded(ui.surfaceContainer, 16));
        LinearLayout.LayoutParams messageParams = new LinearLayout.LayoutParams(
                MATCH_PARENT, WRAP_CONTENT);
        messageParams.topMargin = ui.dp(10);
        body.addView(message, messageParams);
        TextView instruction = ui.text(job.items.isEmpty()
                ? "没有可核对的当前成员，请在列表逐单核实。"
                : "请核对目标打印机已实际输出全部 " + job.pages + " 页"
                + (job.copies > 1 ? "（" + job.items.size() + " 份纸单 · 打印份数 "
                + job.copies + "）" : "")
                + "，确认后才会把这些纸单记为已打印。部分出纸时先选「稍后核对」，"
                + "再到未打印列表逐单标记。",
                14, ui.onSurface, false);
        instruction.setLineSpacing(ui.dp(2), 1f);
        LinearLayout.LayoutParams instructionParams = new LinearLayout.LayoutParams(
                MATCH_PARENT, WRAP_CONTENT);
        instructionParams.topMargin = ui.dp(11);
        body.addView(instruction, instructionParams);
        if (!job.items.isEmpty()) {
            LinearLayout members = ui.column();
            members.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
            members.setBackground(ui.rounded(ui.surfaceContainer, 16));
            int shown = Math.min(6, job.items.size());
            for (int i = 0; i < shown; i++) {
                TextView row = ui.text(job.items.get(i).name, 12, ui.onSurfaceVariant, false);
                if (i > 0) row.setPadding(0, ui.dp(4), 0, 0);
                members.addView(row);
            }
            if (job.items.size() > shown) {
                TextView more = ui.text("另有 " + (job.items.size() - shown) + " 份，确认时仍逐一核对版本",
                        12, ui.onSurfaceVariant, true);
                more.setPadding(0, ui.dp(6), 0, 0);
                members.addView(more);
            }
            LinearLayout.LayoutParams memberParams = new LinearLayout.LayoutParams(
                    MATCH_PARENT, WRAP_CONTENT);
            memberParams.topMargin = ui.dp(10);
            body.addView(members, memberParams);
        }
        final boolean canConfirm = allowConfirmation && !job.items.isEmpty();
        final EditText printer;
        if (canConfirm) {
            printer = new EditText(ui.context);
            printer.setTextColor(ui.onSurface);
            printer.setHintTextColor(ui.onSurfaceVariant);
            printer.setHint("实际出纸设备（可选，例如仓库 X1）");
            printer.setSingleLine();
            printer.setTextSize(15);
            printer.setFilters(new android.text.InputFilter[]{
                    new android.text.InputFilter.LengthFilter(60)});
            printer.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
            printer.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
            printer.setBackground(ui.stroked(ui.surfaceLow, 16, ui.outlineVariant, 1f));
            ui.focus(printer, ui.primary, 16);
            String lastPrinter = getPreferences(MODE_PRIVATE).getString("lastPrinter", "");
            if (!lastPrinter.isEmpty()) printer.setText(lastPrinter);
            LinearLayout.LayoutParams printerParams = new LinearLayout.LayoutParams(
                    MATCH_PARENT, WRAP_CONTENT);
            printerParams.topMargin = ui.dp(12);
            body.addView(printer, printerParams);
        } else {
            printer = null;
        }

        Sheet sheet = sheet("出纸核对", body);
        sheet.dialog.setOnCancelListener(d -> leavePending());
        if (canConfirm) {
            TextView mark = ui.button("确认全部 " + job.pages + " 页已出纸", true);
            mark.setOnClickListener(v -> {
                String device = printer.getText().toString().trim();
                getPreferences(MODE_PRIVATE).edit().putString("lastPrinter", device).apply();
                sheet.dismiss();
                finishJob(job, true, true, device);
            });
            sheet.actions.addView(mark);
        }
        TextView later = ui.textButton("稍后核对 · 保留任务");
        later.setOnClickListener(v -> {
            sheet.dismiss();
            leavePending();
        });
        sheet.actions.addView(later);
        if (job.system) {
            TextView check = ui.textButton("刷新系统任务");
            check.setOnClickListener(v -> {
                sheet.dismiss();
                review(job);
            });
            sheet.actions.addView(check);
        }
        TextView retry = ui.textButton("重试或换打印机");
        retry.setOnClickListener(v -> {
            sheet.dismiss();
            chooseRetry(job);
        });
        sheet.actions.addView(retry);
        boolean next = batch != null && batch.index + 1 < batch.papers.size();
        TextView discard = ui.textButton(next ? "跳过这份，继续下一份" : "放弃任务 · 保留原状态");
        discard.setOnClickListener(v -> {
            sheet.dismiss();
            finishJob(job, false, next, "");
        });
        sheet.actions.addView(discard);
        Window window = sheet.dialog.getWindow();
        if (window != null) window.setSoftInputMode(
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                        | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        sheet.show();
    }

    private void chooseRetry(PrintJobs.Job job) {
        TextView warning = ui.text("请先确认原任务已停止。重试将用新编号再次发送同一份 PDF，"
                + "不会取消其他设备上的任务，可能重复出纸。", 15, ui.onSurface, false);
        warning.setPadding(ui.dp(22), 0, ui.dp(22), 0);
        Sheet sheet = sheet("重新提交 " + job.pages + " 页？", warning);
        sheet.dialog.setOnCancelListener(d -> review(job));
        for (boolean system : new boolean[]{false, true}) {
            if (!system && !huaweiInstalled()) continue;
            TextView action = ui.textButton(system ? "系统打印 · 选择设备" : "智慧生活 · 本地或远程");
            action.setOnClickListener(v -> {
                sheet.dismiss();
                prepare(Collections.emptyList(), null, job, system, job.copies);
            });
            sheet.actions.addView(action);
        }
        TextView back = ui.textButton("返回核对");
        back.setOnClickListener(v -> {
            sheet.dismiss();
            review(job);
        });
        sheet.actions.addView(back);
        sheet.show();
    }

    private void leavePending() {
        batch = null;
        updateSelection();
        scan(true);
    }

    private void finishJob(PrintJobs.Job job, boolean confirmed, boolean advance, String printer) {
        verifying = true;
        io.execute(() -> {
            try {
                int count = PaperStore.finish(job, confirmed, printer);
                PrintJobs.remove(this, job);
                main.post(() -> {
                    verifying = false;
                    if (isFinishing() || isDestroyed()) return;
                    if (confirmed) {
                        toast(count == 0 ? "未写入：纸单版本或状态已变化"
                                : "已确认 " + count + " 份出纸"
                                + (count < job.items.size()
                                ? "，其余 " + (job.items.size() - count) + " 份已变化未写入" : ""));
                    }
                    if (advance && resumed && batch != null && batch.index + 1 < batch.papers.size()) {
                        batch.index++;
                        launchNext();
                    } else {
                        leavePending();
                    }
                });
            } catch (Exception e) {
                main.post(() -> {
                    verifying = false;
                    showReview(job, "状态写入失败，任务已保留：" + e.getMessage(), true);
                });
            }
        });
    }

    private void stopQueue() {
        if (launching) {
            preparationGeneration++;
            status.setText("正在取消本次准备…");
        } else if (verifying) {
            // 已提交的状态写入必须完成，只停止队列继续发送。
            batch = null;
        } else if (previewJob == null) {
            leavePending();
        }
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
        if (pages[TAB_UNPRINTED] != null) pages[TAB_UNPRINTED].dirty = true;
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
                + (printCopies > 1
                ? "每份排序单连续出 " + printCopies + " 份，配送单固定 1 份；" : "")
                + (singlePageTwo ? "单页排序单自动补到 2 份；" : "")
                + "合并完成后只打开一次打印预览。", 12, ui.onSurfaceVariant, false);
        note.setPadding(0, ui.dp(8), 0, 0);
        body.addView(note);
        mergeSheet = sheet("合并纸单", body);
        mergeSheet.dialog.setCanceledOnTouchOutside(false);
        mergeSheet.dialog.setOnCancelListener(dialog -> cancelMerge());
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        TextView cancel = ui.textButton("取消合并");
        cancel.setOnClickListener(view -> cancelMerge());
        actions.addView(cancel);
        mergeSheet.actions.addView(actions);
        mergeSheet.show();
    }

    private void updateMergeProgress(int ticket, int done, int total, String name) {
        if (ticket != preparationGeneration || mergeSheet == null) {
            return;
        }
        if (mergeProgressBar != null) {
            mergeProgressBar.setMax(total);
            mergeProgressBar.setProgress(done);
        }
        if (mergeProgressText != null) {
            mergeProgressText.setText("正在合并 · " + name);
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
        preparationGeneration++;
        dismissMergeSheet();
        selection.setText("正在取消合并…");
        selection.setClickable(false);
        selection.setFocusable(false);
        toast("取消合并，源纸单保持未打印");
        // merging 仍为 true，直到 IO 线程收尾；避免同时开第二个打印任务。
    }

    private void showMergeFailed(String message, List<Paper> papers, int copies) {
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(ui.dp(22), ui.dp(4), ui.dp(22), ui.dp(8));
        body.addView(ui.text("这份合并没做成", 20, ui.onSurface, true));
        TextView detail = ui.text(message + "\n\n原始纸单和打印记录均已保留。"
                + "可以逐份打印。",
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

    private void manualMarkPack(PrintPack pack) {
        if (!ready() || marking) return;
        List<Paper> current = members(pack);
        marking = true;
        status.setText("正在更新打印状态…");
        io.execute(() -> {
            String error = null;
            PaperStore.MarkResult result = null;
            try {
                if (!PrintJobs.matches(pack.file, pack.mtime, pack.size)) {
                    throw new IllegalStateException("打印包已变化，请重新扫描");
                }
                result = PaperStore.setPrinted(current, true, "manual");
            } catch (Exception e) {
                error = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            final String finalError = error;
            final PaperStore.MarkResult finalResult = result;
            main.post(() -> {
                marking = false;
                if (isFinishing() || isDestroyed()) return;
                if (finalError != null) {
                    toast(finalError);
                } else {
                    int marked = finalResult == null ? 0 : finalResult.marked;
                    int skipped = finalResult == null ? 0 : finalResult.skipped;
                    if (marked == 0) {
                        toast(skipped > 0 ? "没有更改：纸单已变化，请重新扫描" : "没有更改");
                    } else {
                        String message = "已手动标记 " + marked + " 份"
                                + (skipped > 0 ? "，跳过 " + skipped + " 份（已变化或不可读）" : "");
                        final PaperStore.MarkResult undoResult = finalResult;
                        notifyAction(message, "撤销", () -> runUndo(undoResult));
                    }
                }
                for (PageUi page : pages) if (page != null) page.dirty = true;
                updateHeader();
                scan(true);
            });
        });
    }

    /** 页内打印包列表：用可回收行承载几十个历史包，打开瞬间完成，滚动不卡顿。 */
    private void showPackHub(int fromTab) {
        if (snapshot == null || snapshot.packs.isEmpty()) return;
        long now = System.currentTimeMillis();
        int pending = 0;
        List<PrintPack> cleanPacks = new ArrayList<>();
        for (PrintPack pack : snapshot.packs) {
            if (!pack.printed && pack.manifest) pending++;
            if (Cleanup.cleanablePack(pack, now, protectedPaperNames, protectedPackNames)) {
                cleanPacks.add(pack);
            }
        }
        final List<PrintPack> packs = snapshot.packs;
        final Sheet[] hubSheet = new Sheet[1];
        ListView rows = new ListView(this);
        rows.setItemsCanFocus(true);
        rows.setClipToPadding(false);
        rows.setPadding(ui.dp(22), 0, ui.dp(22), ui.dp(8));
        rows.setDivider(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        rows.setDividerHeight(ui.dp(6));
        rows.setSelector(android.R.color.transparent);
        rows.setCacheColorHint(Color.TRANSPARENT);
        rows.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);

        TextView summary = ui.text(packs.size() + " 个打印包  ·  "
                + pending + " 个待打印  ·  " + (packs.size() - pending) + " 个已打印",
                13.5f, ui.onSurfaceVariant, false);
        summary.setPadding(0, 0, 0, ui.dp(6));
        rows.addHeaderView(summary, null, false);

        rows.setAdapter(new BaseAdapter() {
            @Override public int getCount() { return packs.size(); }
            @Override public Object getItem(int position) { return packs.get(position); }
            @Override public long getItemId(int position) { return position; }
            @Override public boolean areAllItemsEnabled() { return true; }
            @Override public boolean isEnabled(int position) { return true; }

            @Override
            public View getView(int position, View recycled, ViewGroup parent) {
                PackSlipView row = recycled instanceof PackSlipView ? (PackSlipView) recycled
                        : new PackSlipView(ui);
                PrintPack pack = packs.get(position);
                row.bind(pack, cleanPacks.contains(pack));
                row.setOnClickListener(v -> {
                    if (hubSheet[0] != null) hubSheet[0].dismiss();
                    showPackSheet(pack);
                });
                return row;
            }
        });

        Sheet sheet = sheet("打印包", rows);
        hubSheet[0] = sheet;
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        if (!cleanPacks.isEmpty()) {
            TextView clean = ui.textButton("清理已打印打印包 " + cleanPacks.size() + " 个");
            clean.setTextColor(ui.error);
            clean.setBackground(ui.ripple(Color.TRANSPARENT, 24, ui.error));
            ui.focus(clean, ui.error, 22);
            clean.setOnClickListener(v -> {
                sheet.dismiss();
                showCleanupConfirm(Collections.emptyList(), cleanPacks);
            });
            actions.addView(clean);
        }
        TextView close = ui.textButton("关闭");
        close.setOnClickListener(v -> sheet.dismiss());
        actions.addView(close);
        sheet.actions.addView(actions);
        sheet.show();
    }

    /** 打印包详情：成员、版本状态与「整包 / 只打剩余」两个入口。 */
    private void showPackSheet(PrintPack pack) {
        LinearLayout body = ui.column();
        TextView title = ui.text(pack.manifest ? pack.count() + " 份纸单"
                + (pack.pages > 0 ? "  ·  " + pack.pages + " 页" : "") : "缺少清单",
                22, ui.onSurface, true);
        body.addView(title);
        TextView desc = ui.text(pack.statusLabel() + "  ·  " + pack.timeLabel()
                + "  ·  " + pack.sizeLabel()
                + (pack.copies > 1 ? "  ·  排序单每份 " + pack.copies + " 份"
                + (pack.hasDelivery() ? "（配送单 1 份）" : "")
                : pack.singlePageTwo && pack.hasBoard() ? "  ·  单页排序单 2 份" : ""), 14,
                ui.onSurfaceVariant, false);
        desc.setPadding(0, ui.dp(4), 0, 0);
        body.addView(desc);
        if (!pack.manifest) {
            TextView warn = ui.text("索引里缺少这个包的成员清单。仍然可以在打印预览里打印，"
                    + "请在列表逐单核对，无法整包标记。", 13,
                    ui.onWarningContainer, false);
            warn.setPadding(ui.dp(12), ui.dp(9), ui.dp(12), ui.dp(9));
            warn.setBackground(ui.rounded(ui.warningContainer, Ink.RADIUS_M));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            params.setMargins(0, ui.dp(12), 0, 0);
            body.addView(warn, params);
        } else if (pack.stale) {
            TextView warn = ui.text("有 " + pack.staleCount() + " 份源文件的目录版本与包内不一致，"
                    + "包里仍是当时那一版。"
                    + "核实出纸后只记仍与包内一致的成员，新版本会留在未打印列表里。",
                    13, ui.onWarningContainer, false);
            warn.setPadding(ui.dp(12), ui.dp(9), ui.dp(12), ui.dp(9));
            warn.setBackground(ui.rounded(ui.warningContainer, Ink.RADIUS_M));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            params.setMargins(0, ui.dp(12), 0, 0);
            body.addView(warn, params);
        }
        boolean packSettingDiff = pack.manifest && pack.hasBoard()
                && (pack.copies != printCopies || pack.singlePageTwo != singlePageTwo);
        if (packSettingDiff) {
            TextView note = ui.text("原包每张排序单 " + pack.copies + " 份"
                    + (pack.singlePageTwo ? "（单页自动 2 份）" : "")
                    + "，本机设置为 " + printCopies + " 份"
                    + (singlePageTwo ? "（单页自动 2 份）" : "")
                    + "。" + (pack.stale ? "含旧版时仅可按原包打印或单独补打。"
                    : "选择按本机设置重排，配送标签仍只出一份。"),
                    13, ui.onSurfaceVariant, false);
            note.setPadding(ui.dp(12), ui.dp(9), ui.dp(12), ui.dp(9));
            note.setBackground(ui.rounded(ui.surfaceContainer, Ink.RADIUS_M));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            params.setMargins(0, ui.dp(12), 0, 0);
            body.addView(note, params);
        }

        if (pack.manifest) {
            TextView listLabel = ui.label("包内顺序");
            listLabel.setPadding(0, ui.dp(14), 0, ui.dp(2));
            body.addView(listLabel);
        }

        LinearLayout footer = ui.column();
        TextView pathLabel = ui.label("位置");
        pathLabel.setPadding(0, ui.dp(12), 0, 0);
        footer.addView(pathLabel);
        TextView path = ui.text(PaperStore.DIR_NAME + "/" + pack.path, 13,
                ui.onSurfaceVariant, false);
        path.setPadding(0, ui.dp(2), 0, 0);
        path.setTextIsSelectable(true);
        footer.addView(path);

        Sheet sheet = sheet("打印包", orderList(body, pack.items, footer));
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        TextView print = ui.button(pack.printed ? "重新打印这个包" : "打印这个包", true);
        print.setOnClickListener(view -> {
            sheet.dismiss();
            startPackPrint(pack);
        });
        actions.addView(print);
        if (pack.manifest && !pack.stale && pack.hasBoard()
                && (pack.copies != printCopies || pack.singlePageTwo != singlePageTwo)) {
            TextView rebuild = ui.button("按本机设置重排 · " + printCopies + " 份"
                    + (singlePageTwo ? " · 单页两份" : ""), false);
            rebuild.setOnClickListener(view -> {
                sheet.dismiss();
                startMerged(members(pack));
            });
            actions.addView(rebuild);
        }
        List<PrintPack.Item> remaining = pack.currentUnprinted();
        if (remaining.size() > 0 && !pack.printed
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
                } else {
                    setTab(TAB_UNPRINTED, false);
                    if (mergeSelection(papers)) startMerged(papers);
                    else startSequential(papers);
                }
            });
            actions.addView(rest);
        }
        int currentCount = members(pack).size();
        if (!pack.printed && currentCount > 0) {
            TextView mark = ui.textButton("手动标记当前版本 " + currentCount + " 份已打印");
            mark.setOnClickListener(view -> {
                sheet.dismiss();
                manualMarkPack(pack);
            });
            actions.addView(mark);
        }
        if (Cleanup.cleanablePack(pack, System.currentTimeMillis(), protectedPaperNames,
                protectedPackNames)) {
            TextView clean = ui.textButton("清理这个打印包");
            clean.setTextColor(ui.error);
            clean.setBackground(ui.ripple(Color.TRANSPARENT, 24, ui.error));
            ui.focus(clean, ui.error, 22);
            clean.setOnClickListener(view -> {
                sheet.dismiss();
                showCleanupConfirm(Collections.emptyList(),
                        Collections.singletonList(pack));
            });
            actions.addView(clean);
        }
        TextView close = ui.textButton("关闭");
        close.setOnClickListener(view -> sheet.dismiss());
        actions.addView(close);
        sheet.actions.addView(actions);
        sheet.show();
    }

    // ------------------------------------------------------------------ 设置与纸单动作

    private void showSettings() {
        int screen = getResources().getDisplayMetrics().heightPixels;
        ScrollView scroll = new MaxScrollView(this,
                Math.min(ui.dp(600), Math.max(ui.dp(280), (int) (screen * 0.70f))));
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(ui.dp(20), ui.dp(2), ui.dp(20), ui.dp(14));
        body.setLayoutParams(new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        scroll.addView(body);

        Sheet sheet = sheet("设置与诊断", scroll);

        LinearLayout themeCard = ui.row();
        themeCard.setPadding(ui.dp(15), ui.dp(13), ui.dp(10), ui.dp(13));
        themeCard.setBackground(ui.ripple(ui.primaryContainer, 22, ui.onPrimaryContainer));
        themeCard.setFocusable(true);
        ui.focus(themeCard, ui.primary, 18);
        ui.pressScale(themeCard, 0.985f);
        ImageView themeIcon = new ImageView(this);
        themeIcon.setImageResource(R.drawable.ic_appearance);
        themeIcon.setImageTintList(ColorStateList.valueOf(ui.onPrimaryContainer));
        themeIcon.setScaleType(ImageView.ScaleType.CENTER);
        themeIcon.setBackground(ui.rounded(Ink.withAlpha(ui.onPrimaryContainer, 0.12f), 14));
        themeIcon.setPadding(ui.dp(9), ui.dp(9), ui.dp(9), ui.dp(9));
        themeIcon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        themeCard.addView(themeIcon, new LinearLayout.LayoutParams(ui.dp(42), ui.dp(42)));
        LinearLayout themeText = ui.column();
        themeText.setPadding(ui.dp(12), 0, 0, 0);
        themeText.addView(ui.text("主题与阅读", 16, ui.onPrimaryContainer, true));
        TextView themeSummary = ui.text(ui.style.summary(), 13, ui.onPrimaryContainer, false);
        themeSummary.setPadding(0, ui.dp(3), 0, 0);
        themeText.addView(themeSummary);
        themeCard.addView(themeText, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f));
        ImageView themeNext = new ImageView(this);
        themeNext.setImageDrawable(ui.iconDrawable(R.drawable.ic_next, ui.onPrimaryContainer));
        themeNext.setScaleType(ImageView.ScaleType.CENTER);
        themeNext.setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8));
        themeNext.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        themeCard.addView(themeNext, new LinearLayout.LayoutParams(ui.dp(36), ui.dp(36)));
        themeCard.setContentDescription("主题与阅读，" + ui.style.summary());
        themeCard.setOnClickListener(v -> {
            sheet.dismiss();
            showAppearance();
        });
        body.addView(themeCard, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        String latest = getPreferences(MODE_PRIVATE).getString("available", "");
        String available = latest.equals(versionName()) ? "" : latest;
        addSettingCard(body, R.drawable.ic_refresh, "应用更新", available.isEmpty()
                        ? "当前版本 " + versionName() : "发现新版本 " + available,
                "每天自动检查 · 由浏览器下载，手动确认安装",
                available.isEmpty() ? "检查更新" : "下载更新",
                () -> { if (available.isEmpty()) checkUpdate(true); else downloadUpdate(available); });
        body.addView(ui.sectionLabel("打印"));
        boolean system = systemPreferred();
        addSettingCard(body, R.drawable.ic_print, "默认打印方式",
                system ? "系统打印 · 选择局域网打印机" : "智慧生活 · 本地或远程",
                huaweiInstalled() ? "智慧生活预览可用，可随时切换"
                        : "智慧生活不可用，请使用系统打印",
                huaweiInstalled() ? (system ? "切换到智慧生活" : "切换到系统打印") : null, () -> {
                    if (blockedByBatch()) return;
                    getPreferences(MODE_PRIVATE).edit().putBoolean("systemPrint", !system).apply();
                    sheet.dismiss();
                    updateHeader();
                });
        addCopiesSetting(body);
        addSettingCard(body, R.drawable.ic_check, "出纸核对", "亲自核实全部页数后再确认",
                "不自动识别出纸；确认后写入已打印 · 版本 " + versionName(), null, null);
        addSettingCard(body, R.drawable.ic_refresh, "待核对任务",
                pendingJobs.size() + " 个 · 私有快照保留 48 小时",
                pendingJobs.isEmpty() ? "当前没有等待核对的任务"
                        : "最近 " + pendingJobs.get(0).pages + " 页 · " + pendingJobs.get(0).code(),
                pendingJobs.isEmpty() ? null : "核对", () -> {
                    sheet.dismiss();
                    showPending();
                });

        body.addView(ui.sectionLabel("纸单与索引"));
        boolean storage = PaperStore.storageAllowed(this);
        addSettingCard(body, R.drawable.ic_folder, "纸单目录",
                PaperStore.root().getAbsolutePath(),
                storage ? "文件访问已授予" : "文件访问未授予，无法读取目录",
                storage ? null : "授予", () -> openStorageSettings());
        if (snapshot != null) {
            int pendingPacks = 0;
            for (PrintPack pack : snapshot.packs) {
                if (!pack.printed) pendingPacks++;
            }
            boolean hasPacks = !snapshot.packs.isEmpty();
            addSettingCard(body, R.drawable.ic_pack, "打印包",
                    snapshot.packs.size() + " 个 · " + pendingPacks + " 个待打印",
                    "已融入未打印与已打印页；知微合并的 PDF 可整包出纸或只补剩余",
                    hasPacks ? "查看" : null, hasPacks ? () -> {
                        sheet.dismiss();
                        setTab(TAB_PRINTED, false);
                        openPackContext(TAB_PRINTED);
                    } : null);
            String indexValue;
            if (snapshot.indexError != null) {
                indexValue = snapshot.indexError;
            } else if (snapshot.indexUpdatedAt <= 0) {
                indexValue = "还没有索引；只按文件名认单";
            } else {
                indexValue = "已收录 " + snapshot.indexCount + " 份纸单 · "
                        + snapshot.indexPackCount + " 个打印包 · 更新于 "
                        + new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)
                        .format(new Date(snapshot.indexUpdatedAt));
            }
            addSettingCard(body, R.drawable.ic_index, "纸单索引", indexValue,
                    "供应商 · 部位 · 第几序 · 看板 · 出库单 · 出单时间", null, null);
            addSettingCard(body, R.drawable.ic_check, "版本校验", "内容指纹 + 修改时间与大小",
                    "内容一致但时间被重写时自动保持已打印；内容变化才回到未打印并标出“已更新”。",
                    null, null);
        } else {
            addSettingCard(body, R.drawable.ic_index, "纸单索引", "等待扫描完成", null, null, null);
            addSettingCard(body, R.drawable.ic_check, "版本校验", "内容指纹 + 修改时间与大小",
                    "内容一致但时间被重写时自动保持已打印。", null, null);
        }

        body.addView(ui.sectionLabel("清理与存储"));
        int keepDays = Cleanup.defaultDays(snapshot);
        boolean autoOff = snapshot != null && snapshot.keepDaysKnown && snapshot.keepDays == 0;
        String autoValue = autoOff ? "已关闭自动清理"
                : snapshot != null && snapshot.keepDaysKnown
                ? "保留 " + keepDays + " 天" : "默认保留 " + keepDays + " 天";
        String autoSupport = autoOff
                ? "知微面板的纸单保留天数设为 0，不会自动删除文件；仍可在这里手动清理。"
                : "知微只删除已核实出纸且文件时间超过 " + keepDays
                + " 天的纸单与打印包；未打印、状态不一致或正在打印的会保留。"
                + (snapshot != null && snapshot.keepDaysKnown ? ""
                : "索引未带天数时按默认值显示，以知微面板设置为准。");
        addSettingCard(body, R.drawable.ic_clean, "知微自动清理", autoValue,
                autoSupport, null, null);
        addManualCleanupCard(body, sheet);

        TextView close = ui.button("完成", true);
        close.setOnClickListener(view -> sheet.dismiss());
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        actions.addView(close);
        sheet.actions.addView(actions);
        sheet.show();
    }

    /** 手动清理卡：直接给出推荐清理、全部清理和多选入口。 */
    private void addManualCleanupCard(LinearLayout body, Sheet settingsSheet) {
        LinearLayout card = ui.column();
        card.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(10));
        card.setBackground(ui.ripple(ui.surfaceContainer, 20, ui.onSurface));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        params.topMargin = ui.dp(6);
        body.addView(card, params);
        card.setFocusable(true);
        ui.focus(card, ui.primary, 16);
        ui.pressScale(card, 0.99f);

        LinearLayout top = ui.row();
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.ic_clean);
        icon.setImageTintList(ColorStateList.valueOf(ui.onSurfaceVariant));
        icon.setScaleType(ImageView.ScaleType.CENTER);
        icon.setBackground(ui.rounded(ui.surfaceLow, 14));
        icon.setPadding(ui.dp(9), ui.dp(9), ui.dp(9), ui.dp(9));
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        top.addView(icon, new LinearLayout.LayoutParams(ui.dp(40), ui.dp(40)));
        LinearLayout column = ui.column();
        column.setPadding(ui.dp(12), 0, 0, 0);
        column.addView(ui.label("手动清理"));
        if (snapshot == null) {
            TextView value = ui.text("等待扫描完成", 15, ui.onSurface, false);
            value.setPadding(0, ui.dp(3), 0, 0);
            column.addView(value);
        } else {
            long now = System.currentTimeMillis();
            List<Paper> allPapers = Cleanup.papers(snapshot, 0, now, protectedPaperNames);
            List<PrintPack> allPacks = Cleanup.packs(snapshot, 0, now, protectedPaperNames,
                    protectedPackNames);
            int printedPacks = 0;
            for (PrintPack pack : snapshot.packs) {
                if (pack.manifest && pack.allMembersPrinted) printedPacks++;
            }
            TextView value = ui.text(snapshot.printed.size() + " 份纸单 · " + printedPacks
                    + " 个打印包 · " + Cleanup.bytesLabel(Cleanup.printedBytes(snapshot)),
                    15, ui.onSurface, false);
            value.setPadding(0, ui.dp(3), 0, 0);
            column.addView(value);
            TextView support = ui.text("可清理 " + Cleanup.countLabel(allPapers.size(),
                    allPacks.size()) + " · "
                    + Cleanup.bytesLabel(Cleanup.bytes(allPapers, allPacks))
                    + "。也可在「已打印」页点「多选」逐项勾选。",
                    12.5f, ui.onSurfaceVariant, false);
            support.setPadding(0, ui.dp(4), 0, 0);
            support.setLineSpacing(ui.dp(2), 1f);
            column.addView(support);
        }
        top.addView(column, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f));
        card.addView(top, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        LinearLayout actions = ui.row();
        TextView recommend = ui.button("推荐清理", false);
        recommend.setTextSize(14);
        recommend.setMinHeight(ui.dp(44));
        recommend.setOnClickListener(v -> {
            settingsSheet.dismiss();
            showCleanupSheet();
        });
        LinearLayout.LayoutParams recParams = new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f);
        recParams.topMargin = ui.dp(8);
        actions.addView(recommend, recParams);
        TextView all = ui.button("全部清理", false);
        all.setTextSize(14);
        all.setMinHeight(ui.dp(44));
        all.setTextColor(ui.error);
        all.setBackground(ui.ripple(ui.errorContainer, 26, ui.onErrorContainer));
        all.setOnClickListener(v -> {
            settingsSheet.dismiss();
            confirmAllCleanup();
        });
        LinearLayout.LayoutParams allParams = new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f);
        allParams.topMargin = ui.dp(8);
        allParams.setMarginStart(ui.dp(6));
        actions.addView(all, allParams);
        card.addView(actions, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        card.setContentDescription("手动清理已打印纸单与打印包");
        card.setOnClickListener(v -> {
            settingsSheet.dismiss();
            showCleanupSheet();
        });
    }

    /** 图标 + 标题 + 主值 + 说明 + 可选动作的设置卡。 */
    private void addSettingCard(LinearLayout body, int iconRes, String title, String value,
                                String supporting, String action, Runnable run) {
        LinearLayout card = ui.row();
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(ui.dp(14), ui.dp(12), ui.dp(8), ui.dp(12));
        card.setBackground(ui.rounded(ui.surfaceContainer, 20));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        params.topMargin = ui.dp(6);
        body.addView(card, params);

        ImageView icon = new ImageView(this);
        icon.setImageResource(iconRes);
        icon.setImageTintList(ColorStateList.valueOf(ui.onSurfaceVariant));
        icon.setScaleType(ImageView.ScaleType.CENTER);
        icon.setBackground(ui.rounded(ui.surfaceLow, 14));
        icon.setPadding(ui.dp(9), ui.dp(9), ui.dp(9), ui.dp(9));
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        card.addView(icon, new LinearLayout.LayoutParams(ui.dp(40), ui.dp(40)));

        LinearLayout column = ui.column();
        column.setPadding(ui.dp(12), 0, 0, 0);
        column.addView(ui.label(title));
        TextView valueText = ui.text(value == null ? "" : value, 15, ui.onSurface, false);
        valueText.setPadding(0, ui.dp(3), 0, 0);
        valueText.setTextIsSelectable(true);
        column.addView(valueText);
        if (supporting != null && !supporting.isEmpty()) {
            TextView support = ui.text(supporting, 12.5f, ui.onSurfaceVariant, false);
            support.setPadding(0, ui.dp(4), 0, 0);
            support.setLineSpacing(ui.dp(2), 1f);
            column.addView(support);
        }
        card.addView(column, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f));
        if (action != null && run != null) {
            TextView button = ui.textButton(action);
            button.setTextSize(13);
            button.setPadding(ui.dp(9), ui.dp(6), ui.dp(9), ui.dp(6));
            button.setMinWidth(0);
            button.setMinimumWidth(0);
            button.setOnClickListener(view -> run.run());
            card.addView(button, new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT));
        }
    }

    /** 设置页里的「打印份数」：分段直改，说明跟着份数走，不另开弹层。 */
    private void addCopiesSetting(LinearLayout body) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12));
        row.setBackground(ui.rounded(ui.surfaceContainer, 20));
        LinearLayout.LayoutParams group = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        group.topMargin = ui.dp(6);
        body.addView(row, group);
        final TextView[] noteRef = new TextView[1];
        row.addView(copiesRow(() -> {
            if (noteRef[0] != null) noteRef[0].setText(copiesHint(printCopies));
            updateHeader();
        }, ui.surfaceLow));
        TextView note = ui.text(copiesHint(printCopies), 13, ui.onSurfaceVariant, false);
        note.setPadding(ui.dp(2), ui.dp(9), 0, 0);
        note.setLineSpacing(ui.dp(2), 1f);
        noteRef[0] = note;
        row.addView(note);
    }

    /** 从详情弹层直接打开全屏看样台（打印动作会先收起详情）。 */
    private void openViewer(Paper paper, Sheet[] sheetRef) {
        DocumentViewer.show(this, ui, paper, () -> {
            if (sheetRef[0] != null) sheetRef[0].dismiss();
            if (blockedByBatch()) return;
            startSequential(Collections.singletonList(paper));
        });
    }

    private void showPaperSheet(Paper paper) {
        int screen = getResources().getDisplayMetrics().heightPixels;
        ScrollView scroll = new MaxScrollView(this,
                Math.min(ui.dp(620), (int) (screen * 0.72f)));
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(ui.dp(22), ui.dp(2), ui.dp(22), ui.dp(10));
        body.setLayoutParams(new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        scroll.addView(body);

        LinearLayout badges = ui.row();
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
            TextView statusBadge = ui.badge(paper.printedAt > 0
                            ? "已打印 " + paper.printedLabel() : "已打印",
                    ui.successContainer, ui.onSuccessContainer);
            statusBadge.setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            params.setMargins(ui.dp(6), 0, 0, 0);
            badges.addView(statusBadge, params);
        }
        body.addView(badges);

        TextView title = ui.heading(ui.serif(paper.title(), 23, ui.onSurface));
        title.setPadding(0, ui.dp(10), 0, 0);
        body.addView(title);

        // 第一页预览：点按进入全屏看样台；页数角标在加载完成后浮现。
        TextView previewLabel = ui.label("文档预览");
        previewLabel.setPadding(0, ui.dp(14), 0, ui.dp(6));
        body.addView(previewLabel);
        FrameLayout previewBox = new FrameLayout(this);
        previewBox.setBackground(ui.stroked(ui.surfaceContainer, 18, ui.outlineVariant, 1f));
        previewBox.setClickable(true);
        previewBox.setFocusable(true);
        ui.focus(previewBox, ui.primary, 18);
        ui.pressScale(previewBox, 0.985f);
        previewBox.setContentDescription("纸单第一页预览，点按查看全文");

        TextView previewHint = ui.text("正在加载第一页预览…", 13, ui.onSurfaceVariant, false);
        previewHint.setGravity(Gravity.CENTER);
        previewHint.setPadding(ui.dp(14), ui.dp(44), ui.dp(14), ui.dp(44));
        previewHint.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        previewBox.addView(previewHint, new FrameLayout.LayoutParams(
                MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER));

        ImageView preview = new ImageView(this);
        preview.setAdjustViewBounds(true);
        preview.setMaxHeight(ui.dp(232));
        preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        preview.setContentDescription("纸单第一页预览");
        preview.setVisibility(View.GONE);
        previewBox.addView(preview, new FrameLayout.LayoutParams(
                MATCH_PARENT, WRAP_CONTENT));
        final TextView[] previewChip = new TextView[1];
        LinearLayout.LayoutParams boxParams = new LinearLayout.LayoutParams(
                MATCH_PARENT, WRAP_CONTENT);
        boxParams.topMargin = ui.dp(2);
        body.addView(previewBox, boxParams);

        if (paper.contentVerified && paper.printed) {
            TextView note = ui.text("文件时间已更新，内容与已打印版本一致，已保留打印记录。",
                    13, ui.onSuccessContainer, false);
            note.setLineSpacing(ui.dp(2), 1f);
            note.setPadding(ui.dp(13), ui.dp(10), ui.dp(13), ui.dp(10));
            note.setBackground(ui.rounded(ui.successContainer, 16));
            LinearLayout.LayoutParams noteParams = new LinearLayout.LayoutParams(
                    MATCH_PARENT, WRAP_CONTENT);
            noteParams.topMargin = ui.dp(12);
            body.addView(note, noteParams);
        } else if (!paper.printed && paper.updatedAfterPrint) {
            TextView note = ui.text("文件已重新生成"
                    + (paper.previousPrintedAt > 0
                    ? "，之前版本于 " + paper.previousPrintedLabel() + " 已打印" : "，之前版本已打印")
                    + "。请核对内容后再打印。",
                    13, ui.onWarningContainer, false);
            note.setLineSpacing(ui.dp(2), 1f);
            note.setPadding(ui.dp(13), ui.dp(10), ui.dp(13), ui.dp(10));
            note.setBackground(ui.rounded(ui.warningContainer, 16));
            LinearLayout.LayoutParams noteParams = new LinearLayout.LayoutParams(
                    MATCH_PARENT, WRAP_CONTENT);
            noteParams.topMargin = ui.dp(12);
            body.addView(note, noteParams);
        }

        if (!paper.summary.isEmpty()) {
            TextView summary = ui.text(paper.summary, 13.5f, ui.onSecondaryContainer, false);
            summary.setLineSpacing(ui.dp(2), 1f);
            summary.setPadding(ui.dp(13), ui.dp(10), ui.dp(13), ui.dp(10));
            summary.setBackground(ui.rounded(ui.secondaryContainer, 16));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            params.setMargins(0, ui.dp(12), 0, 0);
            body.addView(summary, params);
        }

        if (!paper.board.isEmpty()) {
            addIdentity(body, "看板 · 点按复制", paper.board, 22);
        }
        if (!paper.outbound.isEmpty()) {
            addIdentity(body, paper.isDelivery() ? "关联出库单" : "出库单 · 点按复制",
                    paper.outbound, 15);
        }

        LinearLayout firstRow = ui.row();
        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                MATCH_PARENT, WRAP_CONTENT);
        rowParams.topMargin = ui.dp(12);
        LinearLayout.LayoutParams halfA = new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f);
        LinearLayout.LayoutParams halfB = new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f);
        halfB.setMarginStart(ui.dp(7));
        firstRow.addView(factTile(paper.created > 0 ? "出单" : "落盘", paper.fullTimeLabel()), halfA);
        firstRow.addView(factTile("文件", paper.sizeLabel()), halfB);
        body.addView(firstRow, rowParams);
        LinearLayout secondRow = ui.row();
        LinearLayout.LayoutParams secondParams = new LinearLayout.LayoutParams(
                MATCH_PARENT, WRAP_CONTENT);
        secondParams.topMargin = ui.dp(7);
        LinearLayout.LayoutParams halfC = new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f);
        LinearLayout.LayoutParams halfD = new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f);
        halfD.setMarginStart(ui.dp(7));
        secondRow.addView(factTile("状态", paper.printed
                ? (paper.printedAt > 0 ? "已打印 " + paper.printedLabel() : "已打印")
                : "未打印"), halfC);
        secondRow.addView(factTile("方向", paper.direction.isEmpty() ? "—" : paper.direction), halfD);
        body.addView(secondRow, secondParams);
        if (paper.printed && !paper.receipt.isEmpty()) {
            LinearLayout.LayoutParams receiptParams = new LinearLayout.LayoutParams(
                    MATCH_PARENT, WRAP_CONTENT);
            receiptParams.topMargin = ui.dp(7);
            body.addView(factTile("出纸核对", paper.receipt), receiptParams);
        }

        TextView pathLabel = ui.label("位置");
        pathLabel.setPadding(0, ui.dp(13), 0, ui.dp(5));
        body.addView(pathLabel);
        TextView path = ui.text(paper.path, 12.5f, ui.onSurfaceVariant, false);
        path.setTextIsSelectable(true);
        body.addView(path);

        Sheet sheet = sheet("纸单详情", scroll);
        final Sheet[] sheetRef = {sheet};
        previewBox.setOnClickListener(v -> openViewer(paper, sheetRef));

        // ---- 底部操作：预览全文 / 用文档打开并排，主动作独占一行
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        LinearLayout tools = ui.row();
        TextView viewDoc = ui.button("预览全文", false);
        viewDoc.setTextSize(14);
        viewDoc.setMinHeight(ui.dp(46));
        viewDoc.setMinimumHeight(ui.dp(46));
        ui.startIcon(viewDoc, R.drawable.ic_document, ui.onPrimaryContainer);
        viewDoc.setContentDescription("打开全屏 PDF 预览");
        viewDoc.setOnClickListener(view -> openViewer(paper, sheetRef));
        tools.addView(viewDoc, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f));
        TextView openDoc = ui.button(DocumentOpener.label(this), false);
        openDoc.setTextSize(14);
        openDoc.setMinHeight(ui.dp(46));
        openDoc.setMinimumHeight(ui.dp(46));
        ui.startIcon(openDoc, R.drawable.ic_open_doc, ui.onPrimaryContainer);
        openDoc.setContentDescription("用系统文档应用打开这份 PDF");
        openDoc.setOnClickListener(view -> {
            if (!DocumentOpener.open(this, paper)) toast("没有可打开 PDF 的应用");
        });
        LinearLayout.LayoutParams openLp = new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f);
        openLp.setMarginStart(ui.dp(8));
        tools.addView(openDoc, openLp);
        LinearLayout.LayoutParams toolsLp = new LinearLayout.LayoutParams(
                MATCH_PARENT, WRAP_CONTENT);
        toolsLp.bottomMargin = ui.dp(8);
        actions.addView(tools, toolsLp);

        if (paper.printed) {
            TextView reprint = ui.button("重新打印", true);
            reprint.setOnClickListener(view -> {
                if (blockedByBatch()) return;
                sheet.dismiss();
                startSequential(Collections.singletonList(paper));
            });
            TextView mark = ui.textButton("标记未打印");
            mark.setOnClickListener(view -> {
                if (blockedByBatch()) return;
                sheet.dismiss();
                runMark(Collections.singletonList(paper), false, false);
            });
            actions.addView(reprint);
            actions.addView(mark);
        } else {
            TextView printOne = ui.button("打印这一份", true);
            printOne.setOnClickListener(view -> {
                if (blockedByBatch()) return;
                sheet.dismiss();
                startSequential(Collections.singletonList(paper));
            });
            TextView mark = ui.textButton("标记已打印");
            mark.setOnClickListener(view -> {
                if (blockedByBatch()) return;
                sheet.dismiss();
                runMark(Collections.singletonList(paper), true, false);
            });
            actions.addView(printOne);
            actions.addView(mark);
        }
        TextView close = ui.textButton("关闭");
        close.setOnClickListener(view -> sheet.dismiss());
        actions.addView(close);
        sheet.actions.addView(actions);
        sheet.show();

        // 预览只读本地文件；内存/磁盘缓存命中直接显示，失败时安静说明，不挡打印。
        final int width = Math.min(ui.dp(300) * 3,
                getResources().getDisplayMetrics().widthPixels - ui.dp(88));
        final PaperPreview.Result hit = PaperPreview.cached(paper.file, width);
        if (hit != null) {
            showSheetPreview(previewBox, previewHint, preview, previewChip, hit, paper);
        } else {
            io.execute(() -> {
                final PaperPreview.Result result;
                try {
                    result = PaperPreview.render(paper.file, getCacheDir(), width);
                } catch (Exception ignored) {
                    main.post(() -> {
                        if (sheet.dialog.isShowing()) {
                            previewHint.setText("无法预览这张纸单的第一页，可点按用「文档」打开");
                        }
                    });
                    return;
                }
                main.post(() -> {
                    if (!sheet.dialog.isShowing()) return;
                    showSheetPreview(previewBox, previewHint, preview, previewChip, result, paper);
                });
            });
        }
    }

    private void showSheetPreview(FrameLayout box, TextView hint, ImageView preview,
                                  TextView[] chipHolder, PaperPreview.Result result, Paper paper) {
        hint.setVisibility(View.GONE);
        preview.setImageBitmap(result.bitmap);
        preview.setVisibility(View.VISIBLE);
        TextView chip = chipHolder[0];
        if (chip == null) {
            chip = ui.chip("", ui.primary, ui.onPrimary);
            chip.setTextSize(11.5f);
            chip.setPadding(ui.dp(10), ui.dp(5), ui.dp(10), ui.dp(5));
            chip.setBackground(ui.rounded(Ink.withAlpha(ui.primary, 0.90f), 20));
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    WRAP_CONTENT, WRAP_CONTENT, Gravity.END | Gravity.BOTTOM);
            lp.setMargins(ui.dp(10), 0, ui.dp(10), ui.dp(10));
            box.addView(chip, lp);
            chipHolder[0] = chip;
        }
        chip.setText("共 " + result.pages + " 页 · 点按看全文");
        chip.setVisibility(View.VISIBLE);
        box.setContentDescription("纸单第一页预览，共 " + result.pages + " 页，点按查看全文");
    }

    private LinearLayout factTile(String label, String value) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
        cell.setBackground(ui.rounded(ui.surfaceContainer, 16));
        cell.addView(ui.label(label));
        TextView text = ui.text(value, 14, ui.onSurface, false);
        text.setPadding(0, ui.dp(3), 0, 0);
        text.setTextIsSelectable(true);
        cell.addView(text);
        return cell;
    }

    /** 点按可复制的单号：看板与出库单是现场最常报给别人的两项。 */
    private void addIdentity(LinearLayout body, String label, String value, float sizeSp) {
        TextView caption = ui.label(label);
        caption.setPadding(0, ui.dp(12), 0, ui.dp(5));
        body.addView(caption);
        TextView text = ui.text(value, sizeSp, ui.onSurface, true);
        text.setTypeface(Typeface.create("monospace", Typeface.BOLD));
        text.setMinHeight(ui.dp(48));
        text.setGravity(Gravity.CENTER_VERTICAL);
        text.setPadding(ui.dp(10), ui.dp(6), ui.dp(10), ui.dp(6));
        text.setBackground(ui.ripple(ui.surfaceContainer, 12, ui.primary));
        ui.focus(text, ui.primary, 12);
        ui.endIcon(text, R.drawable.ic_copy, ui.primary);
        text.setFocusable(true);
        text.setContentDescription(label.replace(" · 点按复制", "") + " " + value + "，点按复制");
        text.setOnClickListener(view -> {
            ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (clipboard != null) {
                clipboard.setPrimaryClip(ClipData.newPlainText(label, value));
                toast("已复制 " + value);
            }
        });
        body.addView(text, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
    }

    private Sheet sheet(String title, View content) {
        Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout surface = new LinearLayout(this);
        surface.setOrientation(LinearLayout.VERTICAL);
        surface.setPadding(0, ui.dp(10), 0, 0);
        surface.setBackground(ui.strokeCorners(ui.surfaceLow, 28, 28, 0, 0,
                ui.outlineVariant, 0.8f));
        View handle = new View(this);
        handle.setBackground(ui.rounded(Ink.withAlpha(ui.outline, 0.6f), 2));
        LinearLayout.LayoutParams handleParams = new LinearLayout.LayoutParams(ui.dp(34), ui.dp(4));
        handleParams.gravity = Gravity.CENTER_HORIZONTAL;
        handleParams.setMargins(0, 0, 0, ui.dp(10));
        surface.addView(handle, handleParams);
        TextView heading = ui.heading(ui.serif(title, 19, ui.onSurface));
        heading.setPadding(ui.dp(22), 0, ui.dp(22), ui.dp(12));
        surface.addView(heading);
        int height = getResources().getDisplayMetrics().heightPixels;
        if (!(content instanceof ScrollView) && !(content instanceof ListView)) {
            ScrollView wrap = new MaxScrollView(this, height * 2 / 3);
            wrap.addView(content);
            content = wrap;
        }
        // 先给操作区留位。横屏或超大字号时，两区都能单独滚动。
        surface.addView(content, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f));
        LinearLayout actions = ui.column();
        actions.setPadding(ui.dp(22), ui.dp(10), ui.dp(22), ui.dp(14));
        ScrollView actionScroll = new MaxScrollView(this, height * 2 / 5);
        actionScroll.addView(actions);
        surface.addView(actionScroll, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        final int baseLeft = surface.getPaddingLeft();
        final int baseTop = surface.getPaddingTop();
        final int baseRight = surface.getPaddingRight();
        final int baseBottom = surface.getPaddingBottom();
        surface.setOnApplyWindowInsetsListener((view, insets) -> {
            int left = insets.getSystemWindowInsetLeft();
            int right = insets.getSystemWindowInsetRight();
            int bottom = insets.getSystemWindowInsetBottom();
            if (Build.VERSION.SDK_INT >= 30) {
                bottom = Math.max(bottom, insets.getInsets(
                        android.view.WindowInsets.Type.ime()).bottom);
            }
            view.setPadding(baseLeft + left, baseTop, baseRight + right, baseBottom + bottom);
            return insets;
        });
        surface.requestApplyInsets();
        dialog.setContentView(surface);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawableResource(android.R.color.transparent);
            window.setLayout(getResources().getConfiguration().screenWidthDp > 620
                    ? ui.dp(620) : MATCH_PARENT, WRAP_CONTENT);
            window.setWindowAnimations(R.style.SheetAnimation);
            if (Build.VERSION.SDK_INT >= 30 && window.getInsetsController() != null) {
                int nav = android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                window.getInsetsController().setSystemBarsAppearance(ui.dark ? 0 : nav, nav);
            }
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
            android.content.pm.ActivityInfo info = getPackageManager().getActivityInfo(
                    new ComponentName(HUAWEI_PKG, HUAWEI_ACTIVITY), 0);
            return info.enabled && info.applicationInfo.enabled && info.exported;
        } catch (Exception ignored) {
            return false;
        }
    }

    private void checkUpdate(boolean manual) {
        android.content.SharedPreferences prefs = getPreferences(MODE_PRIVATE);
        long now = System.currentTimeMillis(), last = prefs.getLong("updateCheck", 0);
        if (checkingUpdate || !manual && last <= now && now - last < 86_400_000L) return;
        checkingUpdate = true;
        prefs.edit().putLong("updateCheck", now).apply();
        if (manual) toast("正在检查更新…");
        // 单独线程，不占用准备纸单和扫描目录的队列。
        new Thread(() -> {
            try {
                int installed = getPackageManager().getPackageInfo(getPackageName(), 0).versionCode;
                String available = RemoteFiles.newer(installed);
                prefs.edit().putString("available", available).apply();
                main.post(() -> {
                    checkingUpdate = false;
                    if (!resumed || isDestroyed() || isFinishing()) return;
                    if (available.isEmpty()) {
                        if (manual) toast("已是最新版本");
                    } else if (manual) {
                        new android.app.AlertDialog.Builder(this)
                                .setTitle("知微打印 " + available)
                                .setMessage("由浏览器下载新版 APK，下载完成后打开文件并确认安装。")
                                .setPositiveButton("下载更新", (dialog, which) -> downloadUpdate(available))
                                .setNegativeButton("稍后", null).show();
                    } else if (!launching && !verifying && previewJob == null) {
                        toast("知微打印 " + available + " 已发布，可在设置中下载");
                    }
                });
            } catch (Exception error) {
                main.post(() -> {
                    checkingUpdate = false;
                    if (manual && resumed) toast("暂时无法检查更新，请稍后重试");
                });
            }
        }, "version-check").start();
    }

    private void downloadUpdate(String version) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(RemoteFiles.download(version))));
        } catch (Exception e) {
            toast("无法打开下载链接，请检查浏览器");
        }
    }

    private String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception ignored) {
            return "未知";
        }
    }

    private void toast(String message) {
        if (message == null || message.isEmpty()) {
            return;
        }
        if (snack != null) {
            snack.show(message, null, null);
        } else {
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
        }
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
            int mode = MeasureSpec.getMode(heightMeasureSpec);
            int available = mode == MeasureSpec.UNSPECIFIED
                    ? maxHeight : Math.min(maxHeight, MeasureSpec.getSize(heightMeasureSpec));
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(available,
                    mode == MeasureSpec.EXACTLY ? mode : MeasureSpec.AT_MOST));
        }
    }

    // ------------------------------------------------------------------ 列表

    /** 每一页独立适配器与回收池，横向滑动时另一页可以同时布局而不串数据。 */
    private final class DocumentAdapter extends BaseAdapter {
        private final PageUi page;

        DocumentAdapter(PageUi page) {
            this.page = page;
        }

        private boolean isRecent() {
            return snapshot != null && page.tab == TAB_UNPRINTED
                    && snapshot.unprinted.isEmpty() && !snapshot.printed.isEmpty()
                    && recordError == null && storageError == null;
        }

        @Override
        public int getCount() {
            if (snapshot == null) return 0;
            if (page.tab == TAB_PRINTED) return printedFeed.size();
            if (page.matches != null) return page.matches.size();
            return isRecent() ? Math.min(3, snapshot.printed.size()) : snapshot.unprinted.size();
        }

        @Override
        public Object getItem(int position) {
            if (page.tab == TAB_PRINTED) return printedFeed.get(position);
            if (page.matches != null) return page.matches.get(position);
            return (isRecent() ? snapshot.printed : snapshot.unprinted).get(position);
        }

        @Override public long getItemId(int position) { return position; }

        @Override public int getViewTypeCount() { return 3; }

        @Override
        public int getItemViewType(int position) {
            if (page.tab == TAB_PRINTED) {
                PrintedFeed.Entry entry = printedFeed.get(position);
                if (entry.type == PrintedFeed.TYPE_SHIFT) return 1;
                if (entry.type == PrintedFeed.TYPE_FOLDER) return 2;
                return 0;
            }
            return 0;
        }

        private String queryForRow() {
            return queries[page.tab].trim().toLowerCase(Locale.ROOT);
        }

        @Override
        public View getView(int position, View recycled, ViewGroup parent) {
            if (page.tab == TAB_PRINTED) {
                return printedView(position, recycled);
            }
            PaperSlipView row = recycled instanceof PaperSlipView ? (PaperSlipView) recycled
                    : new PaperSlipView(ui, this::toggle, MainActivity.this::showPaperSheet,
                            MainActivity.this::showPackSheet, pack -> { });
            Paper paper = (Paper) getItem(position);
            row.setLongSelect(null);
            row.setQuery(queryForRow());
            row.bind(paper, !isRecent(), selectionOrder.get(paper.name), false);
            row.group(position == 0, position == getCount() - 1);
            return row;
        }

        private View printedView(int position, View recycled) {
            PrintedFeed.Entry entry = printedFeed.get(position);
            if (entry.type == PrintedFeed.TYPE_SHIFT) {
                ShiftHeaderView row = recycled instanceof ShiftHeaderView
                        ? (ShiftHeaderView) recycled : new ShiftHeaderView(ui);
                row.bind(entry);
                return row;
            }
            if (entry.type == PrintedFeed.TYPE_FOLDER) {
                FolderSlipView row = recycled instanceof FolderSlipView
                        ? (FolderSlipView) recycled : new FolderSlipView(ui);
                int selected = 0;
                int cleanable = 0;
                if (bulkSelecting) {
                    long now = System.currentTimeMillis();
                    for (Paper paper : entry.papers) {
                        if (!Cleanup.cleanablePaper(paper, now, protectedPaperNames)) continue;
                        cleanable++;
                        if (bulkPapers.contains(paper.name)) selected++;
                    }
                }
                row.bind(entry, bulkSelecting, selected, cleanable,
                        v -> {
                            if (tab != TAB_PRINTED) return;
                            togglePrintedFolder(entry);
                        },
                        v -> {
                            if (tab != TAB_PRINTED) return;
                            togglePrintedFolderSelection(entry);
                        },
                        v -> {
                            if (tab != TAB_PRINTED) return false;
                            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                            enterBulkSelectionWithFolder(entry);
                            return true;
                        });
                return row;
            }
            PaperSlipView row = recycled instanceof PaperSlipView ? (PaperSlipView) recycled
                    : new PaperSlipView(ui, this::toggle, MainActivity.this::showPaperSheet,
                            MainActivity.this::showPackSheet, pack -> { });
            Paper paper = entry.paper;
            row.setQuery(queryForRow());
            row.setLongSelect(bulkSelecting || tab != TAB_PRINTED ? null : () -> {
                if (tab != TAB_PRINTED) return;
                enterBulkSelectionWithPaper(paper);
            });
            if (bulkSelecting) {
                boolean selectable = BulkSelection.eligible(paper, System.currentTimeMillis(),
                        protectedPaperNames);
                row.bindSelection(paper, selectable, bulkPapers.contains(paper.name),
                        entry.nested);
            } else if (entry.nested) {
                row.bindFolderChild(paper);
            } else {
                row.bind(paper, false, null, true);
            }
            if (entry.nested) row.group(entry.firstInFolder, entry.lastInFolder);
            else row.group(true, true);
            return row;
        }

        private void toggle(Paper paper) {
            if (tab != page.tab) return;
            if (blockedByBatch()) return;
            if (bulkSelecting && tab == TAB_PRINTED) {
                if (!BulkSelection.eligible(paper, System.currentTimeMillis(),
                        protectedPaperNames)) {
                    toast("这项正在打印或已变化，暂不可选择");
                    return;
                }
                if (!bulkPapers.add(paper.name)) bulkPapers.remove(paper.name);
                notifyDataSetChanged();
                updateSelection();
                return;
            }
            if (!selected.add(paper.name)) selected.remove(paper.name);
            updateSelection();
            // 只更新当前窗口里的序号和选中态，避免重绑文字和时间。
            for (int i = 0; i < page.list.getChildCount(); i++) {
                if (page.list.getChildAt(i) instanceof PaperSlipView row) {
                    row.updateOrder(selectionOrder);
                }
            }
        }
    }
}
