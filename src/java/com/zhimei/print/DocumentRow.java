package com.zhimei.print;

import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Map;
import java.util.function.Consumer;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

/** 纸单和打印包共用的可回收行。标题与时间对齐，单号占整行，摘要允许换行。 */
final class DocumentRow extends LinearLayout {
    private final M3 ui;
    private final LinearLayout card;
    private final TextView marker;
    private final TextView title;
    private final TextView time;
    private final TextView identity;
    private final TextView badge;
    private final TextView summary;
    private final ImageView more;
    private Paper paper;
    private PrintPack pack;
    private boolean selectable;
    private Integer order;
    private String description;
    private boolean first;
    private boolean last;

    DocumentRow(M3 ui, Consumer<Paper> toggle, Consumer<Paper> details, Consumer<PrintPack> open) {
        super(ui.context);
        this.ui = ui;
        setPadding(0, 0, 0, ui.dp(3));
        card = ui.row();
        card.setPadding(ui.dp(14), ui.dp(11), 0, ui.dp(11));
        card.setMinimumHeight(ui.dp(76));
        card.setFocusable(true);
        addView(card, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        marker = ui.text("", 13, ui.onPrimary, true);
        marker.setGravity(Gravity.CENTER);
        marker.setMinWidth(ui.dp(28));
        marker.setMinHeight(ui.dp(28));
        marker.setPadding(ui.dp(4), ui.dp(3), ui.dp(4), ui.dp(3));
        marker.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        LayoutParams lead = new LayoutParams(WRAP_CONTENT, WRAP_CONTENT);
        lead.setMarginEnd(ui.dp(12));
        card.addView(marker, lead);

        LinearLayout column = ui.column();
        column.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        card.addView(column, flex());
        boolean stacked = ui.largeType();
        LinearLayout heading = stacked ? ui.column() : ui.row();
        title = ui.text("", 17, ui.onSurface, true);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        time = ui.text("", 13, ui.onSurfaceVariant, true);
        time.setPadding(stacked ? 0 : ui.dp(6), 0, 0, 0);
        time.setFontFeatureSettings("tnum");
        heading.addView(title, stacked ? new LayoutParams(MATCH_PARENT, WRAP_CONTENT) : flex());
        heading.addView(time);
        column.addView(heading);

        LinearLayout codes = stacked ? ui.column() : ui.row();
        codes.setPadding(0, ui.dp(4), 0, 0);
        identity = ui.text("", 13, ui.onSurfaceVariant, false);
        identity.setTypeface(Typeface.MONOSPACE);
        identity.setLineSpacing(ui.dp(2), 1f);
        codes.addView(identity, stacked ? new LayoutParams(MATCH_PARENT, WRAP_CONTENT) : flex());
        badge = ui.badge("", ui.secondaryContainer, ui.onSecondaryContainer);
        badge.setPadding(ui.dp(8), ui.dp(3), ui.dp(8), ui.dp(3));
        codes.addView(badge, new LayoutParams(WRAP_CONTENT, WRAP_CONTENT));
        column.addView(codes);
        summary = ui.text("", 13, ui.onSurfaceVariant, false);
        summary.setPadding(0, ui.dp(4), 0, 0);
        summary.setMaxLines(2);
        summary.setEllipsize(TextUtils.TruncateAt.END);
        column.addView(summary);

        more = ui.icon(R.drawable.ic_more, "查看详情");
        card.addView(more, new LayoutParams(ui.dp(48), ui.dp(48)));
        OnClickListener show = v -> {
            if (pack != null) open.accept(pack);
            else details.accept(paper);
        };
        more.setOnClickListener(show);
        card.setOnClickListener(v -> {
            if (selectable) toggle.accept(paper);
            else show.onClick(v);
        });
        card.setOnLongClickListener(v -> {
            show.onClick(v);
            return true;
        });
        card.setAccessibilityDelegate(new AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(selectable ? "android.widget.CheckBox" : "android.widget.Button");
                info.setCheckable(selectable);
                info.setChecked(order != null);
            }
        });
    }

    private static LayoutParams flex() {
        return new LayoutParams(0, WRAP_CONTENT, 1f);
    }

    void bind(Paper item, boolean selectable, Integer order) {
        paper = item;
        pack = null;
        this.selectable = selectable;
        title.setText(item.title());
        time.setText(item.printedAt > 0 ? item.printedLabel() : item.timeLabel());
        time.setTextColor(item.printed ? ui.success : ui.onSurfaceVariant);
        String ids = item.codes();
        identity.setText(ids);
        identity.setVisibility(ids.isEmpty() ? GONE : VISIBLE);
        setBadge(item.label, item.isDelivery() ? ui.tertiaryContainer : ui.secondaryContainer,
                item.isDelivery() ? ui.onTertiaryContainer : ui.onSecondaryContainer);
        detail(item.summaryLine());
        description = item.spoken();
        more.setContentDescription(item.shortTitle() + "，纸单详情与操作");
        setOrder(selectable ? order : null);
    }

    void bind(PrintPack item) {
        paper = null;
        pack = item;
        selectable = false;
        order = null;
        marker.setVisibility(GONE);
        title.setText(item.manifest ? item.count() + " 份纸单"
                + (item.pages > 0 ? "  ·  " + item.pages + " 页" : "") : "打印包");
        time.setText(item.timeLabel());
        time.setTextColor(ui.onSurfaceVariant);
        boolean warning = !item.manifest || item.stale;
        setBadge(item.statusLabel(), warning ? ui.warningContainer
                : item.printed ? ui.successContainer : ui.primaryContainer,
                warning ? ui.onWarningContainer : item.printed ? ui.onSuccessContainer
                        : ui.onPrimaryContainer);
        String firstItem = item.manifest ? item.items.get(0).title() : "无法自动核对";
        identity.setVisibility(VISIBLE);
        identity.setText(item.sizeLabel() + (item.manifest ? "  ·  首份 " + firstItem : ""));
        detail(!item.manifest ? "缺少清单，打印后请手动标记"
                : item.stale ? "含 " + item.staleCount() + " 份旧版，打印前请核对"
                : item.printedCount > 0 && !item.printed ? "可只打印剩余的纸单" : "");
        card.setContentDescription(item.spoken() + "，" + firstItem);
        more.setContentDescription(item.timeLabel() + "，打印包详情");
    }

    private void detail(String text) {
        summary.setText(text);
        summary.setVisibility(text.isEmpty() ? GONE : VISIBLE);
    }

    private void setBadge(String label, int background, int foreground) {
        badge.setText(label);
        badge.setTextColor(foreground);
        badge.setBackground(ui.rounded(background, 8));
    }

    void updateOrder(Map<String, Integer> orders) {
        if (!selectable) return;
        Integer next = orders.get(paper.name);
        if (!java.util.Objects.equals(order, next)) {
            setOrder(next);
            group(first, last);
        }
    }

    private void setOrder(Integer next) {
        order = next;
        marker.setVisibility(selectable ? VISIBLE : GONE);
        if (selectable) {
            marker.setText(next == null ? "" : next.toString());
            marker.setBackground(next == null ? ui.stroked(ui.surfaceLow, 24, ui.outline, 1.6f)
                    : ui.rounded(ui.primary, 10));
        }
        card.setContentDescription(description + (order == null ? "" : "，打印顺序第 " + order + " 份"));
    }

    void group(boolean first, boolean last) {
        this.first = first;
        this.last = last;
        int top = first ? 22 : 6;
        int bottom = last ? 22 : 6;
        card.setBackground(ui.ripple(ui.corners(order != null ? ui.primaryContainer : ui.surfaceLow,
                top, top, bottom, bottom), ui.onSurface));
    }
}
