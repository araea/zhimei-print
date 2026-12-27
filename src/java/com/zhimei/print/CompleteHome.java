package com.zhimei.print;

import android.content.res.ColorStateList;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.function.Consumer;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

/**
 * 全部纸单已打印时的完成页。
 *
 * <p>与列表页共用同一套表面色、圆角与紧凑行，只把成功感收在一枚小面积成功色图标和
 * 一条成功色眉题里。主卡把「状态 + 三格指标」合成一张卡，下方接最近记录与清理入口，
 * 顶部对齐内容区而不是悬浮居中；有内容可看、有动作可做，剩余空间才自然成为呼吸感。</p>
 */
final class CompleteHome extends LinearLayout {
    private static final int RECENT_LIMIT = 4;
    private static final TimeZone BEIJING = TimeZone.getTimeZone("Asia/Shanghai");
    private static final SimpleDateFormat HOUR = format("HH:mm");
    private static final SimpleDateFormat DAY = format("MM-dd");

    private final M3 ui;
    private final TextView heroBody;
    private final TextView[] metricValues = new TextView[3];
    private final TextView[] metricLabels = new TextView[3];
    private final LinearLayout[] metricTiles = new LinearLayout[3];
    private final TextView allLink;
    private final DocumentRow[] recentRows = new DocumentRow[RECENT_LIMIT];
    private final TextView cleanupTitle;
    private final TextView cleanupBody;
    private final TextView cleanupAction;
    private final TextView rescanButton;
    private final TextView allButton;
    private final ScrollView scroll;

    CompleteHome(M3 ui, Runnable rescan, Runnable viewAll, Consumer<Paper> details,
                 Runnable cleanup) {
        super(ui.context);
        this.ui = ui;
        setOrientation(VERTICAL);
        setBackgroundColor(ui.surface);

        scroll = new ScrollView(ui.context);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setClipToPadding(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        LinearLayout body = ui.column();
        body.setGravity(Gravity.TOP);
        body.setPadding(ui.dp(14), ui.dp(6), ui.dp(14), ui.dp(12));
        scroll.addView(body, new ScrollView.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        addView(scroll, new LayoutParams(MATCH_PARENT, 0, 1f));

        // 完成主卡：与列表卡片同底色，薄描边 + 成功色图标；状态与指标合并为一张卡。
        boolean stacked = ui.largeType();
        LinearLayout summary = ui.column();
        summary.setBackground(ui.strokeCorners(ui.surfaceLow, 28, 28, 12, 28,
                ui.outlineVariant, 1f));
        summary.setElevation(ui.dp(1));

        LinearLayout hero = new LinearLayout(ui.context);
        hero.setOrientation(stacked ? VERTICAL : HORIZONTAL);
        hero.setGravity(stacked ? Gravity.START : Gravity.CENTER_VERTICAL);
        hero.setPadding(ui.dp(15), ui.dp(13), ui.dp(15), ui.dp(12));
        ImageView mark = new ImageView(ui.context);
        mark.setImageResource(R.drawable.ic_check);
        mark.setImageTintList(ColorStateList.valueOf(ui.onSuccessContainer));
        mark.setScaleType(ImageView.ScaleType.CENTER);
        mark.setPadding(ui.dp(11), ui.dp(11), ui.dp(11), ui.dp(11));
        mark.setBackground(ui.corners(ui.successContainer, 18, 18, 6, 18));
        mark.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);

        LinearLayout heroText = ui.column();
        heroText.setPadding(stacked ? 0 : ui.dp(13), stacked ? ui.dp(10) : 0, 0, 0);
        TextView eyebrow = ui.text("全部完成", 11.5f, ui.success, true);
        eyebrow.setLetterSpacing(0.08f);
        heroText.addView(eyebrow);
        TextView heroTitle = ui.text("纸单已全部打印", stacked ? 20 : 20.5f,
                ui.onSurface, true);
        heroTitle.setPadding(0, ui.dp(2), 0, 0);
        if (android.os.Build.VERSION.SDK_INT >= 28) heroTitle.setAccessibilityHeading(true);
        heroText.addView(heroTitle);
        heroBody = ui.text("", 12.5f, ui.onSurfaceVariant, false);
        heroBody.setPadding(0, ui.dp(3), 0, 0);
        heroText.addView(heroBody);
        if (stacked) {
            hero.addView(mark, new LayoutParams(ui.dp(44), ui.dp(44)));
            hero.addView(heroText, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        } else {
            hero.addView(mark, new LayoutParams(ui.dp(46), ui.dp(46)));
            hero.addView(heroText, new LayoutParams(0, WRAP_CONTENT, 1f));
        }
        summary.addView(hero, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        View divider = new View(ui.context);
        divider.setBackgroundColor(M3.withAlpha(ui.outlineVariant, 0.85f));
        LinearLayout.LayoutParams dividerParams = new LinearLayout.LayoutParams(MATCH_PARENT, 1);
        dividerParams.setMargins(ui.dp(15), 0, ui.dp(15), 0);
        summary.addView(divider, dividerParams);

        // 三格指标合并到主卡底部，用细竖线分隔，不再摆三张独立白卡。
        LinearLayout metrics = stacked ? ui.column() : ui.row();
        String[] labels = {"累计已打印", "本班已打印", "最近打印"};
        for (int i = 0; i < 3; i++) {
            if (stacked && i > 0) {
                View line = new View(ui.context);
                line.setBackgroundColor(M3.withAlpha(ui.outlineVariant, 0.7f));
                metrics.addView(line, new LinearLayout.LayoutParams(MATCH_PARENT, 1));
            }
            LinearLayout tile = stacked ? ui.row() : ui.column();
            tile.setGravity(stacked ? Gravity.CENTER_VERTICAL : Gravity.START);
            tile.setPadding(stacked ? ui.dp(15) : ui.dp(15), ui.dp(8), ui.dp(12), ui.dp(9));
            tile.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
            TextView value = ui.text("—", stacked ? 18 : 20, ui.onSurface, true);
            value.setFontFeatureSettings("tnum");
            TextView label = ui.text(labels[i], stacked ? 12.5f : 11.5f,
                    ui.onSurfaceVariant, true);
            if (stacked) {
                label.setPadding(ui.dp(10), 0, 0, 0);
                tile.addView(value, new LayoutParams(WRAP_CONTENT, WRAP_CONTENT));
                tile.addView(label, new LayoutParams(0, WRAP_CONTENT, 1f));
            } else {
                label.setPadding(ui.dp(1), ui.dp(2), 0, 0);
                tile.addView(value, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));
                tile.addView(label, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));
            }
            metricValues[i] = value;
            metricLabels[i] = label;
            metricTiles[i] = tile;
            if (stacked) {
                metrics.addView(tile, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
            } else {
                if (i > 0) {
                    View separator = new View(ui.context);
                    separator.setBackgroundColor(M3.withAlpha(ui.outlineVariant, 0.7f));
                    LinearLayout.LayoutParams sep = new LinearLayout.LayoutParams(1, MATCH_PARENT);
                    sep.topMargin = ui.dp(10);
                    sep.bottomMargin = ui.dp(10);
                    metrics.addView(separator, sep);
                }
                metrics.addView(tile, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f));
            }
        }
        summary.addView(metrics, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        body.addView(summary, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        // 最近打印：紧凑标题与「查看全部」共享一行。
        LinearLayout recentHeader = ui.row();
        recentHeader.setPadding(ui.dp(4), ui.dp(2), 0, 0);
        TextView recentTitle = ui.text("最近打印", 14.5f, ui.onSurface, true);
        if (android.os.Build.VERSION.SDK_INT >= 28) recentTitle.setAccessibilityHeading(true);
        recentHeader.addView(recentTitle, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f));
        allLink = ui.textButton("");
        allLink.setPadding(ui.dp(6), 0, ui.dp(4), 0);
        allLink.setMinHeight(ui.dp(44));
        allLink.setMinimumHeight(ui.dp(44));
        ui.endIcon(allLink, R.drawable.ic_next, ui.primary);
        allLink.setOnClickListener(v -> viewAll.run());
        recentHeader.addView(allLink, new LayoutParams(WRAP_CONTENT, WRAP_CONTENT));
        LinearLayout.LayoutParams headerParams = new LinearLayout.LayoutParams(
                MATCH_PARENT, WRAP_CONTENT);
        headerParams.topMargin = ui.dp(7);
        body.addView(recentHeader, headerParams);

        LinearLayout recentList = ui.column();
        recentList.setPadding(0, ui.dp(2), 0, 0);
        for (int i = 0; i < RECENT_LIMIT; i++) {
            DocumentRow row = new DocumentRow(ui, p -> {}, details, p -> {}, p -> {});
            row.setVisibility(GONE);
            recentRows[i] = row;
            recentList.addView(row, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        }
        body.addView(recentList, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        // 清理卡：把静态说明换成可用的清理入口与占用提示。
        LinearLayout cleanCard = ui.row();
        cleanCard.setPadding(ui.dp(12), ui.dp(9), ui.dp(8), ui.dp(9));
        cleanCard.setBackground(ui.rounded(ui.surfaceContainer, 20));
        LinearLayout.LayoutParams cleanParams = new LinearLayout.LayoutParams(
                MATCH_PARENT, WRAP_CONTENT);
        cleanParams.topMargin = ui.dp(9);
        ImageView cleanIcon = new ImageView(ui.context);
        cleanIcon.setImageResource(R.drawable.ic_clean);
        cleanIcon.setImageTintList(ColorStateList.valueOf(ui.onSurfaceVariant));
        cleanIcon.setScaleType(ImageView.ScaleType.CENTER);
        cleanIcon.setBackground(ui.rounded(ui.surfaceLow, 12));
        cleanIcon.setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8));
        cleanIcon.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        cleanCard.addView(cleanIcon, new LayoutParams(ui.dp(36), ui.dp(36)));
        LinearLayout cleanText = ui.column();
        cleanText.setPadding(ui.dp(10), 0, ui.dp(4), 0);
        cleanupTitle = ui.text("", 13.5f, ui.onSurface, true);
        cleanText.addView(cleanupTitle);
        cleanupBody = ui.text("", 12, ui.onSurfaceVariant, false);
        cleanupBody.setPadding(0, ui.dp(2), 0, 0);
        cleanText.addView(cleanupBody);
        cleanCard.addView(cleanText, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f));
        cleanupAction = ui.textButton("清理");
        cleanupAction.setTextSize(13.5f);
        cleanupAction.setPadding(ui.dp(10), 0, ui.dp(10), 0);
        cleanupAction.setMinWidth(ui.dp(56));
        cleanupAction.setMinHeight(ui.dp(44));
        cleanupAction.setMinimumHeight(ui.dp(44));
        cleanupAction.setBackground(ui.ripple(ui.surfaceLow, 20, ui.primary));
        cleanupAction.setOnClickListener(v -> cleanup.run());
        cleanCard.addView(cleanupAction, new LayoutParams(WRAP_CONTENT, WRAP_CONTENT));
        cleanCard.setFocusable(true);
        ui.focus(cleanCard, ui.primary, 16);
        ui.pressScale(cleanCard, 0.985f);
        cleanCard.setOnClickListener(v -> cleanup.run());
        body.addView(cleanCard, cleanParams);

        // 固定底部操作区：无论内容多少，下一步动作都在拇指可达处。
        LinearLayout dock = ui.column();
        dock.setBackground(ui.strokeCorners(ui.surfaceLow, 28, 28, 0, 0,
                ui.outlineVariant, 0.8f));
        dock.setElevation(ui.dp(4));
        dock.setClipToOutline(true);
        dock.setPadding(ui.dp(14), ui.dp(9), ui.dp(14), ui.dp(9));
        LinearLayout actions = stacked ? ui.column() : ui.row();
        rescanButton = ui.button("重新扫描", false);
        rescanButton.setMinHeight(ui.dp(50));
        ui.startIcon(rescanButton, R.drawable.ic_refresh, ui.onPrimaryContainer);
        rescanButton.setOnClickListener(v -> rescan.run());
        allButton = ui.button("查看已打印", true);
        allButton.setMinHeight(ui.dp(50));
        ui.endIcon(allButton, R.drawable.ic_next, ui.onPrimary);
        allButton.setOnClickListener(v -> viewAll.run());
        if (stacked) {
            actions.addView(rescanButton, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
            LinearLayout.LayoutParams second = new LinearLayout.LayoutParams(
                    MATCH_PARENT, WRAP_CONTENT);
            second.topMargin = ui.dp(7);
            actions.addView(allButton, second);
        } else {
            actions.addView(rescanButton, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f));
            LinearLayout.LayoutParams second = new LinearLayout.LayoutParams(
                    0, WRAP_CONTENT, 1.25f);
            second.setMarginStart(ui.dp(8));
            actions.addView(allButton, second);
        }
        dock.addView(actions, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        addView(dock, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));
    }

    private static SimpleDateFormat format(String pattern) {
        SimpleDateFormat formatter = new SimpleDateFormat(pattern, Locale.CHINA);
        formatter.setTimeZone(BEIJING);
        return formatter;
    }

    private static long startOfToday() {
        Calendar calendar = Calendar.getInstance(BEIJING, Locale.CHINA);
        calendar.set(Calendar.HOUR_OF_DAY, 0);
        calendar.set(Calendar.MINUTE, 0);
        calendar.set(Calendar.SECOND, 0);
        calendar.set(Calendar.MILLISECOND, 0);
        return calendar.getTimeInMillis();
    }

    void bind(List<Paper> printed, String cleanTitle, String cleanBody) {
        int total = printed == null ? 0 : printed.size();
        long now = System.currentTimeMillis();
        long todayStart = startOfToday();
        long shiftStart = ShiftCalendar.shiftStart(now);
        long shiftEnd = ShiftCalendar.shiftEnd(shiftStart);
        String shiftName = ShiftCalendar.currentShiftName(now);
        int shiftCount = 0;
        long latest = 0;
        if (printed != null) {
            for (Paper paper : printed) {
                long when = paper.printedAt > 0 ? paper.printedAt : paper.mtime;
                if (when >= shiftStart && when < shiftEnd) shiftCount++;
                if (when > latest) latest = when;
            }
        }
        String latestLabel = latest > 0
                ? (latest >= todayStart ? HOUR : DAY).format(new Date(latest))
                : "—";
        heroBody.setText(total == 0
                ? "等待下一次出单。"
                : "共 " + total + " 份已核实出纸 · 当前" + shiftName
                        + " · 最近核对 " + latestLabel);
        metricValues[0].setText(String.valueOf(total));
        metricLabels[0].setText("累计已打印");
        metricTiles[0].setContentDescription("累计已打印 " + total + " 份");
        metricValues[1].setText(String.valueOf(shiftCount));
        metricLabels[1].setText("本班已打印");
        metricTiles[1].setContentDescription("本班" + shiftName + "已打印 " + shiftCount + " 份");
        metricValues[2].setText(latestLabel);
        metricLabels[2].setText("最近打印");
        metricTiles[2].setContentDescription("最近打印时间 " + latestLabel);

        // 最近打印按核实/打印时间倒序，与已打印列表的「出单顺序」互不影响。
        List<Paper> recent = printed == null ? new ArrayList<>() : new ArrayList<>(printed);
        recent.sort((left, right) -> Long.compare(
                right.printedAt > 0 ? right.printedAt : right.mtime,
                left.printedAt > 0 ? left.printedAt : left.mtime));
        int shown = Math.min(RECENT_LIMIT, recent.size());
        for (int i = 0; i < RECENT_LIMIT; i++) {
            DocumentRow row = recentRows[i];
            if (i < shown) {
                Paper paper = recent.get(i);
                row.bind(paper, false, null);
                row.group(i == 0, i == shown - 1);
                row.setVisibility(VISIBLE);
            } else {
                row.setVisibility(GONE);
            }
        }
        allLink.setText(ui.largeType() ? "全部 " + total : "查看全部 " + total + " 份");
        allLink.setContentDescription("查看已打印的 " + total + " 份纸单");
        cleanupTitle.setText(cleanTitle == null ? "" : cleanTitle);
        cleanupBody.setText(cleanBody == null ? "" : cleanBody);
        cleanupAction.setContentDescription("打开清理已打印文件");
    }

    void setScanning(boolean scanning, boolean progressVisible) {
        rescanButton.setEnabled(!scanning);
        rescanButton.setAlpha(scanning ? 0.55f : 1f);
        rescanButton.setText(scanning && progressVisible ? "正在扫描" : "重新扫描");
        rescanButton.setContentDescription(scanning ? "正在扫描纸单" : "重新扫描纸单目录");
    }

    void enter() {
        ui.enter(scroll);
    }
}
