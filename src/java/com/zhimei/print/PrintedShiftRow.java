package com.zhimei.print;

import android.content.res.ColorStateList;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

/** 已打印页的班次标题：白班/夜班、日期、时间范围与本班数量。 */
final class PrintedShiftRow extends LinearLayout {
    private final M3 ui;
    private final LinearLayout card;
    private final ImageView icon;
    private final TextView title;
    private final TextView meta;
    private final TextView count;
    private final TextView groups;
    private int styleKey = -1;

    PrintedShiftRow(M3 ui) {
        super(ui.context);
        this.ui = ui;
        setOrientation(VERTICAL);
        setPadding(0, ui.dp(10), 0, ui.dp(3));
        card = ui.row();
        card.setPadding(ui.dp(7), ui.dp(6), ui.dp(10), ui.dp(6));
        card.setMinimumHeight(ui.dp(48));
        card.setFocusable(false);
        card.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        addView(card, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        icon = new ImageView(ui.context);
        icon.setScaleType(ImageView.ScaleType.CENTER);
        icon.setPadding(ui.dp(7), ui.dp(7), ui.dp(7), ui.dp(7));
        icon.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        card.addView(icon, new LayoutParams(ui.dp(32), ui.dp(32)));

        LinearLayout column = ui.column();
        column.setPadding(ui.dp(10), 0, ui.dp(6), 0);
        column.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        card.addView(column, new LayoutParams(0, WRAP_CONTENT, 1f));

        title = ui.text("", 14.5f, ui.onSurface, true);
        title.setMaxLines(2);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        if (Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        column.addView(title, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        meta = ui.text("", 11.5f, ui.onSurfaceVariant, false);
        meta.setPadding(0, ui.dp(1), 0, 0);
        meta.setMaxLines(2);
        meta.setEllipsize(android.text.TextUtils.TruncateAt.END);
        column.addView(meta, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        LinearLayout numbers = ui.column();
        numbers.setGravity(Gravity.END);
        numbers.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        count = ui.text("", 14, ui.onSurface, true);
        count.setGravity(Gravity.END);
        count.setFontFeatureSettings("tnum");
        numbers.addView(count, new LayoutParams(WRAP_CONTENT, WRAP_CONTENT));
        groups = ui.text("", 11, ui.onSurfaceVariant, false);
        groups.setGravity(Gravity.END);
        groups.setFontFeatureSettings("tnum");
        groups.setPadding(0, ui.dp(1), 0, 0);
        numbers.addView(groups, new LayoutParams(WRAP_CONTENT, WRAP_CONTENT));
        card.addView(numbers, new LayoutParams(WRAP_CONTENT, WRAP_CONTENT));
    }

    void bind(PrintedFeed.Entry entry) {
        ShiftCalendar.Info info = entry.shift;
        int key = (info.current ? 1 : 0) | (info.day ? 2 : 0);
        if (styleKey != key) {
            styleKey = key;
            card.setBackground(ui.rounded(
                    info.current ? ui.primaryContainer : ui.surfaceContainer, 18));
            icon.setBackground(ui.rounded(ui.surfaceLow, 12));
            icon.setImageTintList(ColorStateList.valueOf(info.day ? ui.primary : ui.secondary));
            int titleColor = info.current ? ui.onPrimaryContainer : ui.onSurface;
            int metaColor = info.current
                    ? M3.withAlpha(ui.onPrimaryContainer, 0.84f) : ui.onSurfaceVariant;
            title.setTextColor(titleColor);
            meta.setTextColor(metaColor);
            count.setTextColor(titleColor);
            groups.setTextColor(metaColor);
        }
        icon.setImageResource(info.day ? R.drawable.ic_sun : R.drawable.ic_moon);
        title.setText(info.label);
        meta.setText(info.meta);
        count.setText(entry.shiftPapers + " 份");
        groups.setText(entry.shiftGroups + " 组");
        card.setContentDescription(info.label + "，" + info.meta + "，共 " + entry.shiftPapers
                + " 份，" + entry.shiftGroups + " 组");
    }
}
