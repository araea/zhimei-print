package com.zhimei.print;

import android.animation.ValueAnimator;
import android.content.res.ColorStateList;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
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
 * 全部纸单已打印时的完成页：加盖「讫」印的完工笺、三格指标、新岁贺签、最近四份
 * 记录、清理卡与浮动操作栏。岁末/新岁进入时会落下一阵墨金彩屑。
 */
final class CompleteHome extends FrameLayout {
    private static final int RECENT_LIMIT = 4;
    private static final TimeZone BEIJING = TimeZone.getTimeZone("Asia/Shanghai");
    private static final SimpleDateFormat HOUR = format("HH:mm");
    private static final SimpleDateFormat DAY = format("MM-dd");

    private final Ink ui;
    private final TextView heroBody;
    private final TextView[] metricValues = new TextView[3];
    private final TextView[] metricLabels = new TextView[3];
    private final LinearLayout[] metricTiles = new LinearLayout[3];
    private final ImageView seal;
    private final TextView allLink;
    private final PaperSlipView[] recentRows = new PaperSlipView[RECENT_LIMIT];
    private final TextView cleanupTitle;
    private final TextView cleanupBody;
    private final TextView cleanupAction;
    private final TextView rescanButton;
    private final TextView allButton;
    private final ScrollView scroll;
    private final LinearLayout festivalStrip;
    private final ImageView festivalGlyph;
    private final TextView festivalText;
    private final ConfettiView confetti;
    private int shownTotal = -1;
    private int shownShift = -1;
    private ValueAnimator countAnim;
    private boolean festivalActive;

    CompleteHome(Ink ui, Runnable rescan, Runnable viewAll, Consumer<Paper> details,
                 Runnable cleanup) {
        super(ui.context);
        this.ui = ui;
        LinearLayout column = ui.column();
        addView(column, new LayoutParams(MATCH_PARENT, MATCH_PARENT));

        scroll = new ScrollView(ui.context);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setClipToPadding(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        LinearLayout body = ui.column();
        body.setGravity(Gravity.TOP);
        body.setPadding(ui.dp(14), ui.dp(2), ui.dp(14), ui.dp(6));
        scroll.addView(body, new ScrollView.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        column.addView(scroll, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f));

        // ---- 完工笺主卡
        boolean stacked = ui.largeType();
        LinearLayout summary = ui.column();
        summary.setBackground(ui.strokeCorners(ui.surfaceLow, 26, 26, 26, 26,
                ui.outlineVariant, 1f));
        summary.setElevation(ui.dp(1.5f));

        LinearLayout hero = new LinearLayout(ui.context);
        hero.setOrientation(stacked ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        hero.setGravity(stacked ? Gravity.START : Gravity.CENTER_VERTICAL);
        hero.setPadding(ui.dp(15), ui.dp(12), ui.dp(15), ui.dp(10));
        seal = new ImageView(ui.context);
        seal.setImageResource(R.drawable.ic_seal_done);
        seal.setImageTintList(ColorStateList.valueOf(ui.tertiary));
        seal.setScaleType(ImageView.ScaleType.CENTER);
        seal.setRotation(-6f);
        seal.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);

        LinearLayout heroText = ui.column();
        heroText.setPadding(stacked ? 0 : ui.dp(14), stacked ? ui.dp(10) : 0, 0, 0);
        TextView eyebrow = ui.text("全部完成", 11.5f, ui.success, true);
        eyebrow.setLetterSpacing(0.12f);
        heroText.addView(eyebrow);
        TextView heroTitle = ui.serif("纸单已全部打印", stacked ? 21 : 22.5f, ui.onSurface);
        heroTitle.setPadding(0, ui.dp(3), 0, 0);
        if (android.os.Build.VERSION.SDK_INT >= 28) heroTitle.setAccessibilityHeading(true);
        heroText.addView(heroTitle);
        heroBody = ui.text("", 12.5f, ui.onSurfaceVariant, false);
        heroBody.setPadding(0, ui.dp(4), 0, 0);
        heroText.addView(heroBody);
        if (stacked) {
            hero.addView(seal, new LayoutParams(ui.dp(56), ui.dp(56)));
            hero.addView(heroText, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        } else {
            hero.addView(seal, new LayoutParams(ui.dp(58), ui.dp(58)));
            hero.addView(heroText, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f));
        }
        summary.addView(hero, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        // 新岁贺签（仅在岁末/新岁显示）
        festivalStrip = ui.row();
        festivalStrip.setPadding(ui.dp(10), ui.dp(7), ui.dp(10), ui.dp(7));
        festivalStrip.setBackground(ui.rounded(ui.goldContainer, 14));
        festivalGlyph = new ImageView(ui.context);
        festivalGlyph.setImageResource(R.drawable.ic_glyph_sui);
        festivalGlyph.setImageTintList(ColorStateList.valueOf(ui.onGoldContainer));
        festivalGlyph.setScaleType(ImageView.ScaleType.CENTER);
        festivalGlyph.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        festivalStrip.addView(festivalGlyph, new LayoutParams(ui.dp(18), ui.dp(18)));
        festivalText = ui.serif("", 13.5f, ui.onGoldContainer);
        festivalText.setPadding(ui.dp(8), 0, 0, 0);
        festivalStrip.addView(festivalText);
        festivalStrip.setVisibility(GONE);
        LinearLayout.LayoutParams festivalLp = new LinearLayout.LayoutParams(
                MATCH_PARENT, WRAP_CONTENT);
        festivalLp.setMargins(ui.dp(12), 0, ui.dp(12), ui.dp(8));
        summary.addView(festivalStrip, festivalLp);

        View divider = new View(ui.context);
        divider.setBackgroundColor(ui.outlineVariant);
        LinearLayout.LayoutParams dividerParams = new LinearLayout.LayoutParams(MATCH_PARENT, 1);
        dividerParams.setMargins(ui.dp(15), 0, ui.dp(15), 0);
        summary.addView(divider, dividerParams);

        LinearLayout metrics = stacked ? ui.column() : ui.row();
        String[] labels = {"累计已打印", "本班已打印", "最近打印"};
        for (int i = 0; i < 3; i++) {
            if (stacked && i > 0) {
                View line = new View(ui.context);
                line.setBackgroundColor(ui.outlineVariant);
                metrics.addView(line, new LinearLayout.LayoutParams(MATCH_PARENT, 1));
            }
            LinearLayout tile = stacked ? ui.row() : ui.column();
            tile.setGravity(stacked ? Gravity.CENTER_VERTICAL : Gravity.START);
            tile.setPadding(ui.dp(15), ui.dp(8), ui.dp(12), ui.dp(9));
            tile.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
            TextView value = ui.text("—", stacked ? 19 : 24, ui.onSurface, true);
            value.setFontFeatureSettings("tnum");
            TextView label = ui.text(labels[i], stacked ? 12.5f : 11.5f,
                    ui.onSurfaceVariant, false);
            if (stacked) {
                label.setPadding(ui.dp(10), 0, 0, 0);
                tile.addView(value, new LayoutParams(WRAP_CONTENT, WRAP_CONTENT));
                tile.addView(label, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f));
            } else {
                label.setPadding(ui.dp(1), ui.dp(3), 0, 0);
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
                    separator.setBackgroundColor(ui.outlineVariant);
                    LinearLayout.LayoutParams sep = new LinearLayout.LayoutParams(1, MATCH_PARENT);
                    sep.topMargin = ui.dp(11);
                    sep.bottomMargin = ui.dp(11);
                    metrics.addView(separator, sep);
                }
                metrics.addView(tile, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f));
            }
        }
        summary.addView(metrics, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        body.addView(summary, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        // ---- 最近打印
        LinearLayout recentHeader = ui.row();
        recentHeader.setPadding(ui.dp(4), ui.dp(4), 0, 0);
        TextView recentTitle = ui.serif("最近打印", 16, ui.onSurface);
        if (android.os.Build.VERSION.SDK_INT >= 28) recentTitle.setAccessibilityHeading(true);
        recentHeader.addView(recentTitle, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f));
        allLink = ui.textButton("");
        allLink.setPadding(ui.dp(6), 0, ui.dp(4), 0);
        allLink.setMinHeight(ui.dp(44));
        allLink.setMinimumHeight(ui.dp(44));
        ui.endIcon(allLink, R.drawable.ic_next, ui.primary);
        allLink.setOnClickListener(v -> viewAll.run());
        recentHeader.addView(allLink, new LayoutParams(WRAP_CONTENT, WRAP_CONTENT));
        body.addView(recentHeader, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        LinearLayout recentList = ui.column();
        recentList.setPadding(0, ui.dp(2), 0, 0);
        for (int i = 0; i < RECENT_LIMIT; i++) {
            PaperSlipView row = new PaperSlipView(ui, p -> {}, details, p -> {}, p -> {});
            row.setVisibility(GONE);
            recentRows[i] = row;
            recentList.addView(row, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        }
        body.addView(recentList, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        // ---- 清理卡
        LinearLayout cleanCard = ui.row();
        cleanCard.setPadding(ui.dp(12), ui.dp(11), ui.dp(8), ui.dp(11));
        cleanCard.setBackground(ui.strokeCorners(ui.surfaceContainer, 20, 20, 20, 20,
                Ink.withAlpha(ui.outlineVariant, 0.5f), 0.8f));
        LinearLayout.LayoutParams cleanParams = new LinearLayout.LayoutParams(
                MATCH_PARENT, WRAP_CONTENT);
        cleanParams.topMargin = ui.dp(8);
        ImageView cleanIcon = new ImageView(ui.context);
        cleanIcon.setImageResource(R.drawable.ic_clean);
        cleanIcon.setImageTintList(ColorStateList.valueOf(ui.onSurfaceVariant));
        cleanIcon.setScaleType(ImageView.ScaleType.CENTER);
        cleanIcon.setBackground(ui.rounded(ui.surfaceLow, 12));
        cleanIcon.setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8));
        cleanIcon.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        cleanCard.addView(cleanIcon, new LayoutParams(ui.dp(38), ui.dp(38)));
        LinearLayout cleanText = ui.column();
        cleanText.setPadding(ui.dp(11), 0, ui.dp(4), 0);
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

        // ---- 浮动底栏
        FrameLayout dockWrap = new FrameLayout(ui.context);
        dockWrap.setPadding(ui.dp(12), ui.dp(0), ui.dp(12), ui.dp(8));
        dockWrap.setClipToPadding(false);
        LinearLayout dock = ui.column();
        dock.setBackground(ui.strokeCorners(ui.surfaceLow, 26, 26, 26, 26,
                ui.outlineVariant, 1f));
        dock.setElevation(ui.dp(6));
        dock.setClipToOutline(true);
        dock.setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(8));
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
        dockWrap.addView(dock, new FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT,
                Gravity.BOTTOM));
        column.addView(dockWrap, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        // ---- 墨金彩屑覆盖层（不拦截触摸）
        confetti = new ConfettiView(ui);
        addView(confetti, new LayoutParams(MATCH_PARENT, MATCH_PARENT));
    }

    private static SimpleDateFormat format(String pattern) {
        SimpleDateFormat formatter = new SimpleDateFormat(pattern, Locale.CHINA);
        formatter.setTimeZone(BEIJING);
        return formatter;
    }

    private static Calendar today() {
        Calendar calendar = Calendar.getInstance(BEIJING, Locale.CHINA);
        calendar.set(Calendar.HOUR_OF_DAY, 0);
        calendar.set(Calendar.MINUTE, 0);
        calendar.set(Calendar.SECOND, 0);
        calendar.set(Calendar.MILLISECOND, 0);
        return calendar;
    }

    void bind(PaperStore.Snapshot snapshot, String cleanTitle, String cleanBody) {
        int total = snapshot == null ? 0 : snapshot.printed.size();
        long now = System.currentTimeMillis();
        long todayStart = today().getTimeInMillis();
        String shiftName = ShiftCalendar.currentShiftName(now);
        int shiftCount = snapshot == null ? 0 : snapshot.printedShiftCount;
        long latest = snapshot == null ? 0 : snapshot.latestPrintedAt;
        String latestLabel = latest > 0
                ? (latest >= todayStart ? HOUR : DAY).format(new Date(latest))
                : "—";
        heroBody.setText(total == 0
                ? "等待下一次出单。"
                : "共 " + total + " 份已核实出纸 · 当前" + shiftName
                        + " · 最近核对 " + latestLabel);
        animateMetric(0, total, "累计已打印", total);
        animateMetric(1, shiftCount, "本班已打印", shiftCount);
        metricValues[2].setText(latestLabel);
        metricLabels[2].setText("最近打印");
        metricTiles[2].setContentDescription("最近打印时间 " + latestLabel);
        metricTiles[1].setContentDescription("本班" + shiftName + "已打印 " + shiftCount + " 份");

        Festival.Info festival = Festival.at(now, ui.style.festival);
        festivalActive = festival.active();
        if (festivalActive) {
            festivalStrip.setVisibility(VISIBLE);
            festivalGlyph.setImageResource(festival.phase == Festival.Phase.PRE
                    ? R.drawable.ic_glyph_sui : R.drawable.ic_glyph_xin);
            festivalText.setText(festival.hero);
            festivalStrip.setContentDescription(festival.hero);
        } else {
            festivalStrip.setVisibility(GONE);
        }

        List<Paper> recent = snapshot == null ? java.util.Collections.emptyList()
                : snapshot.recentPrinted;
        int shown = Math.min(RECENT_LIMIT, recent.size());
        for (int i = 0; i < RECENT_LIMIT; i++) {
            PaperSlipView row = recentRows[i];
            if (i < shown) {
                row.bind(recent.get(i), false, null);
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

    private void animateMetric(int index, int value, String label, int suffixCheck) {
        boolean isTotal = index == 0;
        int previous = isTotal ? shownTotal : shownShift;
        if (isTotal) shownTotal = value; else shownShift = value;
        TextView view = metricValues[index];
        view.setContentDescription((index == 0 ? "累计已打印 " : "本班已打印 ") + value + " 份");
        if (previous < 0 || previous == value || !ValueAnimator.areAnimatorsEnabled()
                || !isAttachedToWindow()) {
            view.setText(String.valueOf(value));
            return;
        }
        if (countAnim != null) countAnim.cancel();
        countAnim = ValueAnimator.ofInt(previous, value);
        countAnim.setDuration(520);
        countAnim.setInterpolator(Motion.DECELERATE);
        countAnim.addUpdateListener(a -> view.setText(String.valueOf((int) a.getAnimatedValue())));
        countAnim.start();
    }

    void setScanning(boolean scanning, boolean progressVisible) {
        rescanButton.setEnabled(!scanning);
        rescanButton.setAlpha(scanning ? 0.55f : 1f);
        String label = scanning && progressVisible ? "正在扫描" : "重新扫描";
        if (!label.contentEquals(rescanButton.getText())) rescanButton.setText(label);
        rescanButton.setContentDescription(scanning ? "正在扫描纸单" : "重新扫描纸单目录");
    }

    void enter() {
        ui.enter(scroll);
        Motion.pop(seal);
        if (festivalActive) confetti.post(confetti::burst);
    }
}
