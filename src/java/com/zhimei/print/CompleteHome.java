package com.zhimei.print;

import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.function.Consumer;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

/**
 * 全部纸单已打印时的完成页。
 *
 * <p>1.6–2.1 的空状态把三份最近记录顶在列表上方，下面留出大半屏空白。这里改成一张
 * 有明确收束感的完成面板：成功主卡给出总数与最近时间，三格指标给出累计、今日与最近打印，
 * 最近记录可以继续点开详情，底部固定「重新扫描 / 查看已打印」两个下一步动作，把剩余高度
 * 变成有意的呼吸空间，而不是没有内容的空场。</p>
 */
final class CompleteHome extends LinearLayout {
    private static final int RECENT_LIMIT = 3;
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
    private final TextView note;
    private final TextView rescanButton;
    private final TextView allButton;
    private final ScrollView scroll;

    CompleteHome(M3 ui, Runnable rescan, Runnable viewAll, Consumer<Paper> details) {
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
        body.setGravity(Gravity.CENTER_VERTICAL);
        body.setPadding(ui.dp(14), ui.dp(8), ui.dp(14), ui.dp(12));
        scroll.addView(body, new ScrollView.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        addView(scroll, new LayoutParams(MATCH_PARENT, 0, 1f));

        // 成功主卡：大圆角、成功容器色、错落的 Expressive 形状。
        LinearLayout hero = new LinearLayout(ui.context);
        boolean stacked = ui.largeType();
        hero.setOrientation(stacked ? VERTICAL : HORIZONTAL);
        hero.setGravity(stacked ? Gravity.START : Gravity.CENTER_VERTICAL);
        hero.setPadding(ui.dp(18), ui.dp(17), ui.dp(18), ui.dp(17));
        hero.setBackground(ui.corners(ui.successContainer, 32, 32, 12, 32));
        ImageView mark = new ImageView(ui.context);
        mark.setImageResource(R.drawable.ic_check);
        mark.setImageTintList(android.content.res.ColorStateList.valueOf(ui.onSuccess));
        mark.setScaleType(ImageView.ScaleType.CENTER);
        mark.setPadding(ui.dp(14), ui.dp(14), ui.dp(14), ui.dp(14));
        mark.setBackground(ui.corners(ui.success, 20, 20, 8, 20));
        mark.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout heroText = ui.column();
        heroText.setPadding(stacked ? 0 : ui.dp(15), stacked ? ui.dp(13) : 0, 0, 0);
        TextView heroTitle = ui.text("纸单已全部打印", stacked ? 21 : 23, ui.onSuccessContainer, true);
        if (android.os.Build.VERSION.SDK_INT >= 28) heroTitle.setAccessibilityHeading(true);
        heroText.addView(heroTitle);
        heroBody = ui.text("", 13.5f, ui.onSuccessContainer, false);
        heroBody.setPadding(0, ui.dp(4), 0, 0);
        heroText.addView(heroBody);
        if (stacked) {
            hero.addView(mark, new LayoutParams(ui.dp(52), ui.dp(52)));
            hero.addView(heroText, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        } else {
            hero.addView(mark, new LayoutParams(ui.dp(56), ui.dp(56)));
            hero.addView(heroText, new LayoutParams(0, WRAP_CONTENT, 1f));
        }
        body.addView(hero, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        // 三格指标：标准字号并排，大字号改为三行避免挤压。
        LinearLayout metrics = stacked ? ui.column() : ui.row();
        String[] labels = {"累计已打印", "今日已打印", "最近打印"};
        for (int i = 0; i < 3; i++) {
            LinearLayout tile = stacked ? ui.row() : ui.column();
            tile.setGravity(stacked ? Gravity.CENTER_VERTICAL : Gravity.START);
            tile.setPadding(ui.dp(13), ui.dp(10), ui.dp(13), ui.dp(10));
            tile.setBackground(ui.rounded(ui.surfaceLow, 20));
            tile.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
            TextView value = ui.text("—", stacked ? 19 : 22, ui.onSurface, true);
            value.setFontFeatureSettings("tnum");
            TextView label = ui.text(labels[i], stacked ? 13 : 11.5f, ui.onSurfaceVariant, true);
            if (stacked) {
                label.setPadding(ui.dp(10), 0, 0, 0);
                tile.addView(value, new LayoutParams(WRAP_CONTENT, WRAP_CONTENT));
                tile.addView(label, new LayoutParams(0, WRAP_CONTENT, 1f));
            } else {
                label.setPadding(ui.dp(1), ui.dp(3), 0, 0);
                tile.addView(value, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));
                tile.addView(label, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));
            }
            metricValues[i] = value;
            metricLabels[i] = label;
            metricTiles[i] = tile;
            LinearLayout.LayoutParams params = stacked
                    ? new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
                    : new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f);
            if (stacked) {
                if (i > 0) params.topMargin = ui.dp(6);
            } else if (i > 0) {
                params.setMarginStart(ui.dp(7));
            }
            metrics.addView(tile, params);
        }
        LinearLayout.LayoutParams metricsParams = new LinearLayout.LayoutParams(
                MATCH_PARENT, WRAP_CONTENT);
        metricsParams.topMargin = ui.dp(10);
        body.addView(metrics, metricsParams);

        // 最近打印：标题与「查看全部」共享一行，下面复用列表的纸单行。
        LinearLayout recentHeader = ui.row();
        recentHeader.setPadding(ui.dp(4), ui.dp(4), 0, 0);
        LinearLayout.LayoutParams headerParams = new LinearLayout.LayoutParams(
                MATCH_PARENT, WRAP_CONTENT);
        headerParams.topMargin = ui.dp(8);
        TextView recentTitle = ui.text("最近打印", 15, ui.onSurface, true);
        if (android.os.Build.VERSION.SDK_INT >= 28) recentTitle.setAccessibilityHeading(true);
        recentHeader.addView(recentTitle, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f));
        allLink = ui.textButton("");
        allLink.setPadding(ui.dp(6), 0, ui.dp(4), 0);
        ui.endIcon(allLink, R.drawable.ic_next, ui.primary);
        allLink.setOnClickListener(v -> viewAll.run());
        recentHeader.addView(allLink, new LayoutParams(WRAP_CONTENT, WRAP_CONTENT));
        body.addView(recentHeader, headerParams);

        LinearLayout recentList = ui.column();
        recentList.setPadding(0, ui.dp(4), 0, 0);
        for (int i = 0; i < RECENT_LIMIT; i++) {
            DocumentRow row = new DocumentRow(ui, p -> {}, details, p -> {});
            row.setVisibility(GONE);
            recentRows[i] = row;
            recentList.addView(row, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        }
        body.addView(recentList, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        // 底部说明卡：扫描时间与下一步，承接剩余高度。
        LinearLayout tip = ui.row();
        tip.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
        tip.setBackground(ui.rounded(ui.surfaceContainer, 16));
        ImageView info = new ImageView(ui.context);
        info.setImageResource(R.drawable.ic_info);
        info.setImageTintList(android.content.res.ColorStateList.valueOf(ui.onSurfaceVariant));
        info.setScaleType(ImageView.ScaleType.CENTER);
        info.setPadding(ui.dp(3), ui.dp(3), ui.dp(3), ui.dp(3));
        info.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        tip.addView(info, new LayoutParams(ui.dp(26), ui.dp(26)));
        note = ui.text("", 12.5f, ui.onSurfaceVariant, false);
        note.setPadding(ui.dp(8), 0, 0, 0);
        note.setLineSpacing(ui.dp(3), 1f);
        tip.addView(note, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams tipParams = new LinearLayout.LayoutParams(
                MATCH_PARENT, WRAP_CONTENT);
        tipParams.topMargin = ui.dp(10);
        body.addView(tip, tipParams);

        // 固定底部操作区：无论内容多少，下一步动作都在拇指可达处。
        LinearLayout dock = ui.column();
        dock.setBackground(ui.corners(ui.surfaceLow, 26, 26, 0, 0));
        dock.setElevation(ui.dp(3));
        dock.setClipToOutline(true);
        dock.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10));
        LinearLayout actions = stacked ? ui.column() : ui.row();
        rescanButton = ui.button("重新扫描", false);
        rescanButton.setMinHeight(ui.dp(52));
        ui.startIcon(rescanButton, R.drawable.ic_refresh, ui.onPrimaryContainer);
        rescanButton.setOnClickListener(v -> rescan.run());
        allButton = ui.button("查看已打印", true);
        allButton.setMinHeight(ui.dp(52));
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

    void bind(List<Paper> printed) {
        int total = printed == null ? 0 : printed.size();
        long todayStart = startOfToday();
        int today = 0;
        long latest = 0;
        if (printed != null) {
            for (Paper paper : printed) {
                long when = paper.printedAt > 0 ? paper.printedAt : paper.mtime;
                if (when >= todayStart) today++;
                if (when > latest) latest = when;
            }
        }
        String latestLabel = latest > 0
                ? (latest >= todayStart ? HOUR : DAY).format(new Date(latest))
                : "—";
        heroBody.setText(total == 0
                ? "等待下一次出单。"
                : "共 " + total + " 份已全部核实出纸。最近一次核对为 " + latestLabel
                + "，可在「已打印」中查找或补打。");
        metricValues[0].setText(String.valueOf(total));
        metricLabels[0].setText("累计已打印");
        metricTiles[0].setContentDescription("累计已打印 " + total + " 份");
        metricValues[1].setText(String.valueOf(today));
        metricLabels[1].setText("今日已打印");
        metricTiles[1].setContentDescription("今日已打印 " + today + " 份");
        metricValues[2].setText(latestLabel);
        metricLabels[2].setText("最近打印");
        metricTiles[2].setContentDescription("最近打印时间 " + latestLabel);

        int shown = printed == null ? 0 : Math.min(RECENT_LIMIT, printed.size());
        for (int i = 0; i < RECENT_LIMIT; i++) {
            DocumentRow row = recentRows[i];
            if (i < shown) {
                Paper paper = printed.get(i);
                row.bind(paper, false, null);
                row.group(i == 0, i == shown - 1);
                row.setVisibility(VISIBLE);
            } else {
                row.setVisibility(GONE);
            }
        }
        allLink.setText(ui.largeType() ? "全部 " + total : "查看全部 " + total + " 份");
        allLink.setContentDescription("查看已打印的 " + total + " 份纸单");
        note.setText("重新打印另建任务核对；新纸单到达后重新扫描即可看到。");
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
