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
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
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

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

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
    private TextView overview;
    private long scannedAt;
    private PrintPack fullPack;
    private TextView status;
    private ImageView refresh;
    private LinearLayout notice;
    private ImageView noticeIcon;
    private TextView noticeText;
    private TextView noticeAction;
    private TextView tabUnprinted;
    private TextView tabPacks;
    private TextView tabPrinted;
    private ListView list;
    private ThemePanel themePanel;
    private LinearLayout searchBar;
    private TextView findPending;
    private boolean findingPending;
    private boolean limitedHeight;
    private final String[] queries = {"", "", ""};
    private final int[] positions = new int[3];
    private final int[] offsets = new int[3];
    private boolean switchingTab;
    private int hiddenCount;
    private EditText search;
    private ImageView clearSearch;
    private List<Paper> matches;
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

    private final DocumentAdapter adapter = new DocumentAdapter();
    private PaperStore.Snapshot snapshot;
    private int recordCount = -1;
    private String recordError;
    private String storageError;
    private boolean localRoot;
    private boolean scanning;
    private boolean scanProgressVisible;
    private final Runnable showScanProgress = () -> {
        scanProgressVisible = true;
        bindScanControls();
    };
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
            queries[TAB_UNPRINTED] = savedInstanceState.getString("pendingQuery", "");
            queries[TAB_PRINTED] = savedInstanceState.getString("historyQuery", "");
            findingPending = savedInstanceState.getBoolean("findingPending");
            ArrayList<String> saved = savedInstanceState.getStringArrayList("selected");
            if (saved != null) {
                selected.addAll(saved);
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
        if (!scanning && !verifying && !merging && !launching) {
            scan(false);
        }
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
        rememberPosition();
        CharSequence message = status.getText();
        list.setAdapter(null);
        search = null;
        clearSearch = null;
        ui = M3.of(this);
        buildUi();
        setContentView(root);
        ui.edgeToEdge(this, root);
        if (batch != null || merging || verifying || launching) status.setText(message);
    }

    @Override
    protected void onDestroy() {
        generation++;
        main.removeCallbacks(showScanProgress);
        verifyGeneration++;
        mergeGeneration++;
        packPreview = null;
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
        outState.putInt("tab", tab);
        outState.putString("pendingQuery", queries[TAB_UNPRINTED]);
        outState.putString("historyQuery", queries[TAB_PRINTED]);
        outState.putBoolean("findingPending", findingPending);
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
        if (tab == TAB_UNPRINTED && findingPending) {
            closePendingSearch();
            return;
        }
        if (tab == TAB_PRINTED && search != null && search.length() > 0) {
            search.setText("");
            return;
        }
        if (tab == TAB_UNPRINTED && !selected.isEmpty()) {
            selected.clear();
            updateSelection();
            adapter.notifyDataSetChanged();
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
            if (!scanning && PaperStore.storageAllowed(this)) {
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

    private static LinearLayout.LayoutParams flex() {
        return new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f);
    }

    private void buildUi() {
        root = new FrameLayout(this);
        root.setBackgroundColor(ui.surface);
        LinearLayout page = ui.column();
        FrameLayout.LayoutParams pageParams = match();
        pageParams.gravity = Gravity.CENTER_HORIZONTAL;
        if (getResources().getConfiguration().screenWidthDp > 760) {
            pageParams.width = ui.dp(760);
        }
        root.addView(page, pageParams);

        // 小窗口把标题和提示一起滚走，始终给列表留出可用高度。
        LinearLayout intro = ui.column();
        Configuration config = getResources().getConfiguration();
        boolean compact = config.screenHeightDp < 540
                || config.fontScale >= 1.35f && config.screenHeightDp < 780;
        View header = buildHeader();
        View tabs = buildTabs();
        if (compact) {
            header.setPadding(ui.dp(4), ui.dp(8), 0, ui.dp(8));
            tabs.setPadding(0, 0, 0, ui.dp(8));
        }
        (compact ? intro : page).addView(header);
        (compact ? intro : page).addView(tabs);
        searchBar = ui.row();
        searchBar.setPadding(ui.dp(14), 0, ui.dp(14), ui.dp(8));
        // 短屏的查找框放在列表外，软键盘弹出后仍能输入或退出。
        page.addView(searchBar);
        notice = buildNotice();
        jobBanner = buildJobBanner();
        packBanner = buildPackBanner();
        intro.addView(notice);
        intro.addView(jobBanner);
        intro.addView(packBanner);
        LinearLayout section = ui.row();
        overview = ui.text("", 13, ui.onSurfaceVariant, true);
        overview.setPadding(ui.dp(5), ui.dp(5), 0, ui.dp(10));
        if (Build.VERSION.SDK_INT >= 28) overview.setAccessibilityHeading(true);
        section.addView(overview, flex());
        findPending = ui.textButton("查找");
        findPending.setPadding(ui.dp(8), 0, ui.dp(6), 0);
        ui.startIcon(findPending, R.drawable.ic_search, ui.primary);
        findPending.setContentDescription("查找未打印纸单");
        findPending.setOnClickListener(v -> {
            findingPending = true;
            setTab(TAB_UNPRINTED);
            search.requestFocus();
            search.post(() -> getSystemService(InputMethodManager.class)
                    .showSoftInput(search, InputMethodManager.SHOW_IMPLICIT));
        });
        section.addView(findPending);
        empty = buildEmpty();
        intro.addView(empty);
        intro.addView(section);

        list = new ListView(this);
        list.setDivider(null);
        list.setSelector(android.R.color.transparent);
        list.setItemsCanFocus(true);
        list.setClipToPadding(false);
        int side = ui.dp(14);
        list.setPadding(side, 0, side, ui.dp(18));
        list.setCacheColorHint(Color.TRANSPARENT);
        list.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        list.addHeaderView(intro, null, false);
        list.setAdapter(adapter);
        page.addView(list, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f));
        page.addView(buildBottom());
        // 短屏输入时优先留给结果列表，收起键盘后恢复操作区。
        page.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            boolean limited = b - t < ui.dp(300);
            if (limited != limitedHeight) {
                limitedHeight = limited;
                updateSelection();
            }
        });
        displayTab();
    }

    private View buildHeader() {
        LinearLayout top = ui.row();
        top.setPadding(ui.dp(17), ui.dp(10), ui.dp(12), ui.dp(13));
        ImageView mark = new ImageView(this);
        mark.setImageResource(R.drawable.ic_print);
        mark.setScaleType(ImageView.ScaleType.CENTER);
        mark.setImageTintList(ColorStateList.valueOf(ui.onPrimary));
        mark.setBackground(ui.corners(ui.primary, 16, 16, 6, 16));
        if (!ui.largeType()) {
            top.addView(mark, new LinearLayout.LayoutParams(ui.dp(44), ui.dp(44)));
        }
        LinearLayout titles = ui.column();
        titles.setPadding(ui.largeType() ? 0 : ui.dp(12), 0, 0, 0);
        titles.addView(ui.title("知微打印"));
        status = ui.text("正在扫描…", 12, ui.onSurfaceVariant, false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setPadding(0, ui.dp(2), 0, 0);
        titles.addView(status);
        top.addView(titles, flex());

        FrameLayout slot = new FrameLayout(this);
        refresh = ui.icon(R.drawable.ic_refresh, "重新扫描纸单目录");
        refresh.setOnClickListener(view -> { if (!scanning) scan(true); });
        slot.addView(refresh, match());
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleSmall);
        progress.getIndeterminateDrawable().setTint(ui.primary);
        progress.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        progress.setVisibility(View.GONE);
        slot.addView(progress, new FrameLayout.LayoutParams(ui.dp(22), ui.dp(22), Gravity.CENTER));
        top.addView(slot, new LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)));
        if (!ui.largeType()) {
            ImageView appearance = ui.icon(R.drawable.ic_appearance, "主题与阅读");
            appearance.setOnClickListener(v -> showAppearance());
            top.addView(appearance);
        }
        ImageView settings = ui.icon(R.drawable.ic_settings, "设置与诊断");
        settings.setBackground(ui.ripple(ui.surfaceContainer, 24, ui.onSurface));
        settings.setOnClickListener(view -> showSettings());
        top.addView(settings);
        return top;
    }

    private LinearLayout buildNotice() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(ui.dp(14), ui.dp(10), ui.dp(10), ui.dp(10));
        bar.setBackground(ui.rounded(ui.warningContainer, M3.RADIUS_M));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.setMargins(0, 0, 0, ui.dp(8));
        bar.setLayoutParams(params);
        noticeIcon = ui.icon(R.drawable.ic_warning, "");
        noticeIcon.setImageTintList(ColorStateList.valueOf(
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
            } else if (!localRoot && snapshot != null) {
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
        params.setMargins(0, 0, 0, ui.dp(8));
        bar.setLayoutParams(params);
        ImageView icon = ui.icon(R.drawable.ic_print, "");
        icon.setImageTintList(ColorStateList.valueOf(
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

    private LinearLayout buildPackBanner() {
        LinearLayout bar = ui.row();
        packBannerText = ui.textButton("");
        packBannerText.setMinHeight(ui.dp(48));
        packBannerText.setGravity(Gravity.CENTER_VERTICAL);
        packBannerText.setTextColor(ui.onPrimaryContainer);
        packBannerText.setBackground(ui.ripple(ui.primaryContainer, 16, ui.onPrimaryContainer));
        packBannerText.setCompoundDrawablePadding(ui.dp(10));
        packBannerText.setCompoundDrawablesRelative(ui.iconDrawable(R.drawable.ic_pack, ui.onPrimaryContainer),
                null, ui.iconDrawable(R.drawable.ic_next, ui.onPrimaryContainer), null);
        packBannerText.setOnClickListener(view -> setTab(TAB_PACKS));
        bar.addView(packBannerText, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        return bar;
    }

    private View buildTabs() {
        LinearLayout tabs = ui.row();
        tabs.setPadding(ui.dp(14), 0, ui.dp(14), ui.dp(10));
        tabUnprinted = tabView(tabs, TAB_UNPRINTED);
        tabPacks = tabView(tabs, TAB_PACKS);
        tabPrinted = tabView(tabs, TAB_PRINTED);
        return tabs;
    }

    private TextView tabView(LinearLayout tabs, int index) {
        TextView view = ui.textButton("");
        view.setPadding(ui.dp(2), ui.dp(5), ui.dp(2), ui.dp(5));
        view.setOnClickListener(v -> setTab(index));
        ui.radio(view);
        LinearLayout.LayoutParams params = flex();
        params.height = MATCH_PARENT;
        if (index > 0) params.setMarginStart(ui.dp(3));
        tabs.addView(view, params);
        return view;
    }

    private void bindTab(TextView view, int index, String label, int count) {
        boolean active = index == tab;
        view.setText(label + (ui.largeType() || count > 999 ? "\n" : "  ") + count);
        view.setFontFeatureSettings("tnum");
        ui.segment(view, index, 3, active);
    }

    private void buildSearch() {
        LinearLayout field = ui.row();
        field.setBackground(ui.rounded(ui.surfaceContainer, 24));
        searchBar.addView(field, flex());
        search = new EditText(ui.context);
        search.setSingleLine();
        search.setOnFocusChangeListener((v, focused) -> {
            if (limitedHeight) updateSelection();
        });
        search.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        search.setHint("单号、供应商、部位或序号");
        search.setHintTextColor(ui.onSurfaceVariant);
        search.setTextColor(ui.onSurface);
        search.setTextSize(15);
        search.setMinHeight(ui.dp(48));
        search.setBackground(null);
        search.setPadding(ui.dp(16), ui.dp(6), 0, ui.dp(6));
        ui.startIcon(search, R.drawable.ic_search, ui.onSurfaceVariant);
        ui.focus(search, ui.primary, 22);
        field.addView(search, flex());
        clearSearch = ui.icon(R.drawable.ic_close, "清空查找内容");
        clearSearch.setOnClickListener(v -> {
            if (tab == TAB_UNPRINTED && search.length() == 0) closePendingSearch();
            else search.setText("");
        });
        field.addView(clearSearch);
        search.setOnEditorActionListener((v, action, event) -> {
            hideSearchKeyboard();
            return true;
        });
        search.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void afterTextChanged(android.text.Editable s) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (switchingTab) return;
                queries[tab] = s.toString();
                refreshList();
                list.setSelection(0);
            }
        });
    }

    private void hideSearchKeyboard() {
        if (search != null && search.hasFocus()) {
            getSystemService(InputMethodManager.class).hideSoftInputFromWindow(search.getWindowToken(), 0);
            search.clearFocus();
        }
    }

    private void closePendingSearch() {
        hideSearchKeyboard();
        findingPending = false;
        queries[TAB_UNPRINTED] = "";
        positions[TAB_UNPRINTED] = offsets[TAB_UNPRINTED] = 0;
        displayTab();
    }

    private void filterPapers() {
        matches = null;
        if (tab == TAB_PACKS || tab == TAB_UNPRINTED && !findingPending) return;
        boolean pending = tab == TAB_UNPRINTED;
        String query = queries[tab].trim().toLowerCase(Locale.ROOT);
        clearSearch.setVisibility(search.length() == 0 && !pending ? View.GONE : View.VISIBLE);
        clearSearch.setContentDescription(search.length() == 0 ? "退出查找" : "清空查找内容");
        if (!query.isEmpty() && snapshot != null && !recent()) {
            matches = new ArrayList<>();
            for (Paper paper : pending ? snapshot.unprinted : snapshot.printed) {
                if (paper.matches(query)) matches.add(paper);
            }
        }
        if (matches != null) {
            overview.setText("找到 " + matches.size() + (pending ? " 份未打印纸单" : " 份已打印纸单"));
        } else if (pending) {
            overview.setText("按出单时间从早到晚");
        } else {
            overview.setText("按打印时间从新到旧");
        }
    }

    private LinearLayout buildEmpty() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        int space = ui.dp(14 + 4 * ui.style.density);
        box.setPadding(ui.dp(12), space, ui.dp(12), space);
        emptyIcon = new ImageView(this);
        int inset = ui.dp(14);
        emptyIcon.setPadding(inset, inset, inset, inset);
        box.addView(emptyIcon, new LinearLayout.LayoutParams(ui.dp(64), ui.dp(64)));
        emptyTitle = ui.text("还没有纸单", 20, ui.onSurface, true);
        emptyTitle.setGravity(Gravity.CENTER);
        emptyTitle.setPadding(0, ui.dp(12), 0, 0);
        if (Build.VERSION.SDK_INT >= 28) emptyTitle.setAccessibilityHeading(true);
        box.addView(emptyTitle);
        emptyBody = ui.text("知微推送后，PDF 会出现在 Download/知微纸单。", 13,
                ui.onSurfaceVariant, false);
        emptyBody.setGravity(Gravity.CENTER);
        emptyBody.setPadding(0, ui.dp(6), 0, 0);
        box.addView(emptyBody);
        emptyAction = ui.button("重新扫描", false);
        ui.startIcon(emptyAction, R.drawable.ic_refresh, ui.onPrimaryContainer);
        LinearLayout.LayoutParams actionParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actionParams.setMargins(0, ui.dp(14), 0, 0);
        emptyAction.setOnClickListener(view -> { if (!scanning) scan(true); });
        box.addView(emptyAction, actionParams);
        return box;
    }

    private LinearLayout buildBottom() {
        bottomOuter = ui.column();
        bottomOuter.setBackground(ui.corners(ui.surfaceLow, 26, 26, 0, 0));
        bottomOuter.setElevation(ui.dp(3));
        bottomOuter.setClipToOutline(true);
        bottomOuter.setPadding(ui.dp(14), ui.dp(8), ui.dp(14), ui.dp(10));
        selection = ui.textButton("");
        selection.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        selection.setGravity(Gravity.CENTER_VERTICAL);
        selection.setPadding(ui.dp(8), ui.dp(5), ui.dp(8), ui.dp(5));
        ui.endIcon(selection, R.drawable.ic_next, ui.primary);
        selection.setMaxLines(ui.largeType() ? 3 : 2);
        selection.setEllipsize(TextUtils.TruncateAt.END);
        selection.setOnClickListener(view -> showQueueSheet());
        bottomOuter.addView(selection);
        LinearLayout bar = ui.row();
        selectAll = ui.textButton("全选");
        selectAll.setMinWidth(ui.dp(ui.largeType() ? 60 : 72));
        selectAll.setBackground(ui.ripple(ui.surfaceContainer, 24, ui.primary));
        selectAll.setPadding(ui.dp(8), 0, ui.dp(8), 0);
        selectAll.setOnClickListener(view -> toggleSelectAll());
        bar.addView(selectAll);
        markSelected = ui.textButton(ui.largeType() ? "标记" : "标记已打印");
        markSelected.setTextColor(ui.onSurfaceVariant);
        markSelected.setPadding(ui.dp(4), 0, ui.dp(4), 0);
        markSelected.setContentDescription("标记所选纸单为已打印，不会出纸");
        markSelected.setOnClickListener(view -> confirmMarkSelected());
        bar.addView(markSelected, flex());
        print = ui.button("全部打印", true);
        print.setPadding(ui.dp(10), ui.dp(9), ui.dp(10), ui.dp(9));
        print.setOnClickListener(view -> {
            if (batch != null) {
                confirmStopBatch();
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
        bar.addView(print, params);
        bottomOuter.addView(bar);
        return bottomOuter;
    }

    private LinearLayout bottomOuter;

    // ------------------------------------------------------------------ 扫描

    // 按钮始终占用原位。保留上次扫描时间，避免窄屏的两行状态在刷新时缩成一行。
    private void bindScanControls() {
        refresh.setEnabled(!scanning);
        emptyAction.setEnabled(!scanning);
        noticeAction.setEnabled(!scanning);
        refresh.setImageAlpha(scanProgressVisible ? 0 : 255);
        progress.setVisibility(scanProgressVisible ? View.VISIBLE : View.GONE);
        String label = scanProgressVisible ? "正在扫描" : "重新扫描";
        if (!label.contentEquals(emptyAction.getText())) emptyAction.setText(label);
        status.setContentDescription(scanProgressVisible && snapshot != null ? "正在扫描纸单" : null);
    }

    private void scan(boolean loud) {
        if (verifying || merging || launching || packPreview != null) {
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
            String error = null;
            PrintRecords.Index loaded = null;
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
                        PrintRecords.Record match = loaded.find(job.name, job.createdAt);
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
            final PrintRecords.Index finalRecords = loaded;
            final boolean finalRoot = rootOk;
            final PaperStore.Snapshot finalNext = next;
            final List<MergeJobs.Job> finalPending = pending;
            final int finalRecovered = recovered;
            main.post(() -> {
                if (ticket != generation || isFinishing()) {
                    return;
                }
                scanning = false;
                main.removeCallbacks(showScanProgress);
                scanProgressVisible = false;
                localRoot = finalRoot;
                recordCount = finalRecords == null ? -1 : finalRecords.size();
                recordError = finalError;
                pendingJobs = finalPending;
                if (finalNext != null) {
                    snapshot = finalNext;
                    scannedAt = System.currentTimeMillis();
                    pruneSelection();
                }
                if (finalRecovered > 0) {
                    toast("已补记上次合并打印的 " + finalRecovered + " 个任务");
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
        if (selected.isEmpty()) return;
        Set<String> names = new HashSet<>();
        if (snapshot != null) {
            for (Paper paper : snapshot.unprinted) {
                names.add(paper.name);
            }
        }
        selected.retainAll(names);
    }

    private void updateHeader() {
        if (storageError != null) {
            status.setText("文件访问未就绪");
        } else if (snapshot == null && (scanning || recordError == null)) {
            status.setText("正在扫描…");
        } else if (snapshot == null) {
            status.setText("扫描失败");
        } else {
            String mode = localRoot && recordError == null ? "自动核对" : "手动核对";
            status.setText(getResources().getConfiguration().fontScale >= 1.6f ? mode
                    : clock.format(new Date(scannedAt)) + (ui.largeType() ? " · " : " 扫描  ·  ") + mode);
        }

        bindScanControls();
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
        bindTab(tabUnprinted, TAB_UNPRINTED, "未打印", unprintedCount);
        bindTab(tabPacks, TAB_PACKS, "打印包", packCount);
        bindTab(tabPrinted, TAB_PRINTED, "已打印", printedCount);
        tabUnprinted.setContentDescription("未打印，共 " + unprintedCount + " 份");
        tabPacks.setContentDescription("打印包，共 " + packCount + " 个，"
                + packPending + " 个待打印");
        tabPrinted.setContentDescription("已打印，共 " + printedCount + " 份");

        fullPack = tab == TAB_UNPRINTED ? coveringPack() : null;
        if (tab == TAB_UNPRINTED && unprintedCount > 0) {
            int deliveries = 0;
            int boards = 0;
            for (Paper paper : snapshot.unprinted) {
                if (paper.isDelivery()) deliveries++;
                else if ("board".equals(paper.kind)) boards++;
            }
            int other = unprintedCount - deliveries - boards;
            overview.setText("最早 " + snapshot.unprinted.get(0).timeLabel()
                    + (boards > 0 ? "   ·   排序 " + boards : "")
                    + (deliveries > 0 ? "   ·   配送 " + deliveries : "")
                    + (other > 0 ? "   ·   其他 " + other : ""));
        } else if (tab == TAB_PACKS) {
            overview.setText("待打印 " + packPending + "   ·   已打印 " + (packCount - packPending));
        }

        boolean installed = huaweiInstalled();
        boolean showNotice = storageError != null || !installed || recordError != null
                || (snapshot != null && !localRoot);
        notice.setVisibility(showNotice ? View.VISIBLE : View.GONE);
        if (showNotice) {
            boolean unavailable = storageError == null && !installed;
            int ink = unavailable ? ui.onErrorContainer : ui.onWarningContainer;
            notice.setBackground(ui.rounded(unavailable ? ui.errorContainer : ui.warningContainer,
                    M3.RADIUS_M));
            noticeText.setTextColor(ink);
            noticeIcon.setImageTintList(ColorStateList.valueOf(ink));
            noticeAction.setVisibility(unavailable ? View.GONE : View.VISIBLE);
            if (storageError != null) {
                noticeText.setText(storageError);
                noticeAction.setText("授予");
            } else if (unavailable) {
                noticeText.setText("没有找到华为智慧生活 17+，无法打开打印预览");
            } else if (!localRoot && snapshot != null) {
                noticeText.setText("未获得 root，仍可打印。请手动核对出纸状态。");
                noticeAction.setText("检查");
            } else {
                noticeText.setText("读取失败，请到设置查看详情。");
                noticeAction.setText("重试");
            }
        }

        if (tab == TAB_UNPRINTED && findingPending && snapshot != null && unprintedCount == 0) {
            findingPending = false;
            queries[TAB_UNPRINTED] = "";
            hideSearchKeyboard();
            searchBar.setVisibility(View.GONE);
        }
        boolean showPack = packPending > 0 && batch == null && !verifying && !findingPending
                && !merging && tab == TAB_UNPRINTED;
        packBanner.setVisibility(showPack ? View.VISIBLE : View.GONE);
        if (showPack) {
            packBannerText.setText(packPending + " 个打印包待打印"
                    + (packItems > 0 && !ui.largeType() ? "  ·  共 " + packItems + " 份" : ""));
        }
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

        refreshList();
    }

    private void rememberPosition() {
        positions[tab] = list.getFirstVisiblePosition();
        offsets[tab] = list.getChildCount() == 0 ? 0 : list.getChildAt(0).getTop();
    }

    private void setTab(int next) {
        hideSearchKeyboard();
        rememberPosition();
        if (next == tab) positions[next] = offsets[next] = 0;
        tab = next;
        displayTab();
    }

    private void displayTab() {
        boolean show = tab == TAB_PRINTED || tab == TAB_UNPRINTED && findingPending;
        searchBar.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) {
            if (search == null) buildSearch();
            switchingTab = true;
            search.setText(queries[tab]);
            search.setSelection(search.length());
            switchingTab = false;
        }
        updateHeader();
        list.setSelectionFromTop(Math.min(positions[tab], adapter.getCount()), offsets[tab]);
    }

    private void refreshList() {
        filterPapers();
        updateSelection();
        adapter.notifyDataSetChanged();
        updateEmpty();
    }

    private boolean recent() {
        return tab == TAB_UNPRINTED && snapshot != null && snapshot.unprinted.isEmpty()
                && !snapshot.printed.isEmpty() && recordError == null && storageError == null;
    }

    private void updateEmpty() {
        boolean complete = recent();
        boolean blank = complete || adapter.getCount() == 0;
        empty.setVisibility(blank ? View.VISIBLE : View.GONE);
        overview.setVisibility(blank && !complete ? View.GONE : View.VISIBLE);
        findPending.setVisibility(!blank && tab == TAB_UNPRINTED && !findingPending
                ? View.VISIBLE : View.GONE);
        if (complete) overview.setText("最近打印");
        if (!blank) return;

        emptyIcon.setImageResource(complete ? R.drawable.ic_check : R.drawable.ic_document);
        emptyIcon.setImageTintList(ColorStateList.valueOf(
                complete ? ui.onSuccessContainer : ui.onPrimaryContainer));
        emptyIcon.setBackground(ui.corners(complete ? ui.successContainer : ui.primaryContainer,
                32, 32, 12, 32));
        boolean canRescan = storageError == null && matches == null
                && (snapshot != null || recordError != null);
        emptyAction.setVisibility(canRescan ? View.VISIBLE : View.GONE);
        if (storageError != null) {
            emptyTitle.setText("等待文件访问权限");
            emptyBody.setText("授权后即可读取知微纸单目录。");
        } else if (snapshot == null) {
            boolean failed = !scanning && recordError != null;
            emptyTitle.setText(failed ? "未能读取纸单" : "正在扫描纸单");
            emptyBody.setText(failed ? "请检查目录与文件访问权限。" : "正在读取目录和打印记录。");
        } else if (matches != null) {
            emptyTitle.setText("没有匹配的纸单");
            emptyBody.setText("试试单号末几位，或清空查找内容。");
        } else if (tab == TAB_PACKS) {
            emptyTitle.setText("还没有打印包");
            emptyBody.setText("知微合成的打印包会显示在这里。");
        } else if (tab == TAB_PRINTED) {
            emptyTitle.setText("还没有打印记录");
            emptyBody.setText("核对出纸或手动标记后，可在这里查找和补打。");
        } else {
            emptyTitle.setText(complete ? "纸单已全部打印" : "暂无待打印纸单");
            emptyBody.setText(complete ? "共 " + snapshot.printed.size() + " 份，可在「已打印」中查找或补打。"
                    : "从 Download/知微纸单 读取新单和更新的纸单。");
        }
    }

    private void updateSelection() {
        int count = selected.size();
        selectionOrder.clear();
        Paper first = null;
        if (snapshot != null && count > 0) {
            int order = 1;
            for (Paper paper : snapshot.unprinted) {
                if (selected.contains(paper.name)) {
                    if (first == null) first = paper;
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
        bottomOuter.setVisibility(busy || hasWork && !typing ? View.VISIBLE : View.GONE);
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
        print.setEnabled(!merging);
        print.setAlpha(merging ? 0.5f : 1f);
        if (merging) {
            selection.setText("正在合并为一份 PDF…");
            print.setText("正在合并");
        } else if (batch != null) {
            Paper current = batch.current();
            selection.setText(batch.merged ? "合并打印  ·  " + batch.papers.size() + " 份"
                    + (batch.pages > 0 ? "  ·  " + batch.pages + " 页" : "")
                    : "正在打印 " + (batch.index + 1) + "/" + batch.papers.size()
                    + (current == null ? "" : "  ·  " + current.title()));
            print.setText("结束打印");
        } else if (count > 0) {
            String hint = first == null || ui.largeType() ? "打印顺序" : "首份 " + first.queueLabel();
            if (hiddenCount > 0) hint = "含结果外 " + hiddenCount + " 份";
            selection.setText("已选 " + count + " 份  ·  " + hint);
            print.setText(hiddenCount > 0 ? "核对所选" : count == 1 ? "打印 1 份"
                    : (mergePreferred ? "合并打印" : "逐份打印") + (ui.largeType() ? "" : " " + count + " 份"));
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
        hint.setPadding(0, 0, 0, ui.dp(12));
        body.addView(hint);

        Sheet sheet = sheet("打印顺序  ·  " + chosen.size() + " 份",
                orderList(body, chosen, null));
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        TextView start = ui.button("", true);
        Runnable refresh = () -> {
            boolean merged = mergePreferred && chosen.size() > 1;
            hint.setText(merged ? "按出单顺序合并，在华为预览中确认一次即可。"
                    : chosen.size() > 1 ? "按出单顺序逐份预览，确认出纸后自动打开下一份。"
                    : "请在华为预览中点「开始打印」。");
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
            io.execute(() -> {
                try {
                    PaperStore.markAll(this, chosen, true, "manual");
                    main.post(() -> {
                        toast("已标记 " + chosen.size() + " 份为已打印");
                        selected.clear();
                        updateSelection();
                        adapter.notifyDataSetChanged();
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
        if (batch == null && !merging && !launching && !verifying && packPreview == null) {
            return false;
        }
        toast(verifying ? "正在核对出纸，请稍等"
                : merging ? "正在合并纸单，请稍等" : "正在打印，请先结束本次打印");
        return true;
    }

    /** 找一个正好覆盖当前全部未打印纸单、且没有旧版的打印包。 */
    private PrintPack coveringPack() {
        if (snapshot == null || snapshot.unprinted.isEmpty() || snapshot.packs.isEmpty()) {
            return null;
        }
        for (PrintPack pack : snapshot.packs) {
            if (!pack.manifest || pack.printed || pack.stale || pack.printedCount > 0
                    || pack.count() != snapshot.unprinted.size()) continue;
            Set<String> names = new HashSet<>();
            for (PrintPack.Item item : pack.items) names.add(item.name);
            if (names.size() != pack.count()) continue;
            for (Paper paper : snapshot.unprinted) names.remove(paper.name);
            if (names.isEmpty()) return pack;
        }
        return null;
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
        // 知微已经把这一整批合成打印包时，直接用包：华为预览只开一次。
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
        if (!huaweiInstalled()) {
            toast("没有找到华为智慧生活，无法打开打印机");
            return;
        }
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
        if (papers.isEmpty() || blockedByBatch()) {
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
        if (papers.isEmpty() || blockedByBatch()) {
            return;
        }
        selected.clear();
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
                PrintRecords.Index latest = PrintRecords.read(this,
                        Math.max(0, since - 10L * 60_000L));
                PrintRecords.Record match = latest.find(name, since);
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
        if (pack == null || blockedByBatch()) {
            return;
        }
        if (scanning) {
            toast("正在扫描纸单，请稍候");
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
        launching = true;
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
                launching = false;
                if (isFinishing() || isDestroyed()) return;
                if (finalError != null) {
                    updateHeader();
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
                    io.execute(() -> PaperStore.unpinPack(this, pack));
                    updateHeader();
                    toast("打不开华为打印预览，请确认智慧生活 17+ 已安装");
                } catch (Exception e) {
                    packPreview = null;
                    io.execute(() -> PaperStore.unpinPack(this, pack));
                    updateHeader();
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
        LinearLayout body = ui.column();
        TextView title = ui.text(pack.manifest ? pack.count() + " 份纸单"
                + (pack.pages > 0 ? "  ·  " + pack.pages + " 页" : "") : "缺少清单",
                22, ui.onSurface, true);
        body.addView(title);
        TextView desc = ui.text(pack.statusLabel() + "  ·  " + pack.timeLabel()
                + "  ·  " + pack.sizeLabel(), 14, ui.onSurfaceVariant, false);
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

    // ------------------------------------------------------------------ 合并任务恢复

    private void verifyPendingJob(MergeJobs.Job job) {
        if (job == null || batch != null || merging || verifying || launching) {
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

        Sheet sheet = sheet("设置与诊断", scroll);
        TextView theme = ui.textButton("主题与阅读\n" + ui.style.summary());
        theme.setGravity(Gravity.CENTER_VERTICAL);
        theme.setTextColor(ui.onPrimaryContainer);
        theme.setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(14));
        theme.setLineSpacing(ui.dp(5), 1f);
        theme.setBackground(ui.ripple(ui.primaryContainer, 20, ui.onPrimaryContainer));
        theme.setCompoundDrawablesRelative(ui.iconDrawable(R.drawable.ic_appearance, ui.onPrimaryContainer),
                null, ui.iconDrawable(R.drawable.ic_next, ui.onPrimaryContainer), null);
        theme.setCompoundDrawablePadding(ui.dp(12));
        theme.setOnClickListener(v -> {
            sheet.dismiss();
            showAppearance();
        });
        body.addView(theme);
        addSetting(body, "纸单目录", PaperStore.root().getAbsolutePath(),
                "文件访问", PaperStore.storageAllowed(this) ? "已授予" : "未授予",
                PaperStore.storageAllowed(this) ? null : "授予", () -> openStorageSettings());
        addSetting(body, "Root", localRoot ? "已就绪" : "未就绪",
                "华为智慧生活", huaweiInstalled() ? "已安装" : "未找到",
                localRoot ? "重新检查" : "检查 root", this::checkRootNow);
        addSetting(body, "打印记录", recordError == null
                        ? (recordCount < 0 ? "尚未读取" : "最近读取 " + recordCount + " 条")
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
            addSetting(body, "纸单索引", indexValue,
                    "索引内容", "供应商 · 部位 · 第几序 · 看板 · 出库单 · 出单时间", null, null);
        }
        TextView policy = ui.text("清理策略", 12, ui.onSurfaceVariant, true);
        policy.setPadding(0, ui.dp(18), 0, ui.dp(6));
        body.addView(policy);
        body.addView(ui.text("知微只删除 App 已核对出纸、且文件时间超过保留天数的纸单。"
                + "未打印或状态对不上的会一直保留。", 14, ui.onSurfaceVariant, false));

        TextView close = ui.button("完成", true);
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
        row.setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(14));
        row.setBackground(ui.rounded(ui.surfaceContainer, 16));
        LinearLayout.LayoutParams group = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        group.topMargin = ui.dp(6);
        body.addView(row, group);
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
            button.setPadding(0, ui.dp(6), ui.dp(12), 0);
            button.setOnClickListener(view -> run.run());
            row.addView(button);
        }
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
        if (paper.printed && !ui.largeType()) {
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
        TextView path = ui.text(paper.path, 13, ui.onSurfaceVariant, false);
        path.setPadding(0, ui.dp(2), 0, 0);
        path.setTextIsSelectable(true);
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
                startSequential(Collections.singletonList(paper));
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
                startSequential(Collections.singletonList(paper));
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
        surface.setBackground(ui.corners(ui.surfaceLow, 28, 28, 0, 0));
        View handle = new View(this);
        handle.setBackground(ui.rounded(ui.outlineVariant, 2));
        LinearLayout.LayoutParams handleParams = new LinearLayout.LayoutParams(ui.dp(36), ui.dp(4));
        handleParams.gravity = Gravity.CENTER_HORIZONTAL;
        handleParams.setMargins(0, 0, 0, ui.dp(12));
        surface.addView(handle, handleParams);
        TextView heading = ui.text(title, 18, ui.onSurface, true);
        if (Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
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
        dialog.setContentView(surface);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawableResource(android.R.color.transparent);
            window.setLayout(getResources().getConfiguration().screenWidthDp > 620
                    ? ui.dp(620) : MATCH_PARENT, WRAP_CONTENT);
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
            return "1.6.0";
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
            int mode = MeasureSpec.getMode(heightMeasureSpec);
            int available = mode == MeasureSpec.UNSPECIFIED
                    ? maxHeight : Math.min(maxHeight, MeasureSpec.getSize(heightMeasureSpec));
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(available,
                    mode == MeasureSpec.EXACTLY ? mode : MeasureSpec.AT_MOST));
        }
    }

    // ------------------------------------------------------------------ 列表

    /** 同一列表切换数据源，刷新时保留滚动位置和回收池。 */
    private final class DocumentAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            if (snapshot == null) return 0;
            if (tab == TAB_PACKS) return snapshot.packs.size();
            if (matches != null) return matches.size();
            if (tab == TAB_PRINTED) return snapshot.printed.size();
            return recent() ? Math.min(3, snapshot.printed.size()) : snapshot.unprinted.size();
        }

        @Override
        public Object getItem(int position) {
            if (tab == TAB_PACKS) return snapshot.packs.get(position);
            if (matches != null) return matches.get(position);
            return (tab == TAB_PRINTED || recent() ? snapshot.printed : snapshot.unprinted).get(position);
        }

        @Override public long getItemId(int position) { return position; }

        @Override
        public View getView(int position, View recycled, ViewGroup parent) {
            DocumentRow row = recycled == null
                    ? new DocumentRow(ui, this::toggle, MainActivity.this::showPaperSheet,
                            MainActivity.this::showPackSheet)
                    : (DocumentRow) recycled;
            Object item = getItem(position);
            if (item instanceof Paper paper) {
                row.bind(paper, tab == TAB_UNPRINTED && !recent(), selectionOrder.get(paper.name));
            } else {
                row.bind((PrintPack) item);
            }
            row.group(position == 0, position == getCount() - 1);
            return row;
        }

        private void toggle(Paper paper) {
            if (blockedByBatch()) return;
            if (!selected.add(paper.name)) selected.remove(paper.name);
            updateSelection();
            // 只更新当前窗口里的序号和选中态，避免重绑文字和时间。
            for (int i = 0; i < list.getChildCount(); i++) {
                if (list.getChildAt(i) instanceof DocumentRow row) {
                    row.updateOrder(selectionOrder);
                }
            }
        }
    }
}
