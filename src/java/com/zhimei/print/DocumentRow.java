package com.zhimei.print;

import android.animation.ValueAnimator;
import android.graphics.Typeface;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Map;
import java.util.function.Consumer;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

/** 可回收的分组行。标题、完整单号、分类与摘要分层，大字号时纵向重排。 */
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
    private final Consumer<PrintPack> togglePack;
    private final boolean compact;
    private final boolean stacked;
    private final int baseBottomInset;
    private final int nestedInset;
    private Paper paper;
    private PrintPack pack;
    private boolean nested;
    private boolean selectable;
    private Runnable longSelect;
    private Integer order;
    private boolean checkMode;
    private boolean marked;
    private String description;
    private boolean first;
    private boolean last;
    private int shape = -1;
    private int badgeFill;

    DocumentRow(M3 ui, Consumer<Paper> toggle, Consumer<Paper> details, Consumer<PrintPack> open,
                Consumer<PrintPack> togglePack) {
        super(ui.context);
        this.ui = ui;
        this.togglePack = togglePack;
        compact = ui.style.density == 0;
        boolean relaxed = ui.style.density == 2;
        stacked = ui.largeType();
        int vertical = ui.dp(compact ? 6 : relaxed ? 13 : 8);
        baseBottomInset = ui.dp(relaxed ? 3 : 2);
        nestedInset = ui.dp(12);
        setPadding(0, 0, 0, baseBottomInset);
        card = ui.row();
        card.setPadding(ui.dp(11), vertical, 0, vertical);
        card.setMinimumHeight(ui.dp(compact ? 56 : relaxed ? 74 : 63));
        card.setFocusable(true);
        ui.focus(card, ui.primary, 12);
        ui.pressScale(card, 0.985f);
        addView(card, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        marker = ui.text("", 13, ui.onPrimary, true);
        marker.setGravity(Gravity.CENTER);
        marker.setMinWidth(ui.dp(26));
        marker.setMinHeight(ui.dp(26));
        marker.setPadding(ui.dp(3), ui.dp(2), ui.dp(3), ui.dp(2));
        marker.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        LayoutParams lead = new LayoutParams(WRAP_CONTENT, WRAP_CONTENT);
        lead.setMarginEnd(ui.dp(11));
        if (!stacked) card.addView(marker, lead);

        LinearLayout column = ui.column();
        // 整行由 card 一次朗读。大字号时，列内的更多操作仍需单独获得焦点。
        column.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        card.addView(column, flex());
        LinearLayout heading = stacked ? ui.column() : ui.row();
        title = ui.text("", relaxed ? 17.5f : compact ? 15.5f : 16.5f, ui.onSurface, true);
        title.setMaxLines(stacked ? Integer.MAX_VALUE : 3);
        title.setEllipsize(TextUtils.TruncateAt.END);
        heading.addView(title, stacked ? line() : flex());
        badge = ui.badge("", ui.secondaryContainer, ui.onSecondaryContainer);
        badge.setMaxWidth(ui.dp(stacked ? 102 : 86));
        badge.setPadding(ui.dp(6), ui.dp(2), ui.dp(6), ui.dp(2));
        LinearLayout meta = stacked ? ui.row() : heading;
        if (stacked) meta.addView(marker, lead);
        LayoutParams tag = new LayoutParams(WRAP_CONTENT, WRAP_CONTENT);
        if (!stacked) tag.setMarginStart(ui.dp(6));
        meta.addView(badge, tag);
        time = ui.text("", 13, ui.onSurfaceVariant, false);
        time.setPadding(ui.dp(8), 0, 0, 0);
        time.setFontFeatureSettings("tnum");
        time.setMinWidth(ui.dp(39));
        meta.addView(time, stacked ? flex() : new LayoutParams(WRAP_CONTENT, WRAP_CONTENT));
        if (stacked) heading.addView(meta);
        column.addView(heading);

        identity = ui.text("", relaxed ? 14.5f : 13.5f, ui.onSurfaceVariant, false);
        identity.setFontFeatureSettings("tnum");
        identity.setPadding(0, ui.dp(relaxed ? 6 : 3), 0, 0);
        column.addView(identity, line());

        summary = ui.text("", relaxed ? 14.5f : 12.5f, ui.onSurfaceVariant, false);
        summary.setPadding(0, ui.dp(relaxed ? 8 : 3), 0, 0);
        summary.setMaxLines(stacked || relaxed ? Integer.MAX_VALUE : 1);
        summary.setEllipsize(TextUtils.TruncateAt.END);
        column.addView(summary, line());

        more = ui.icon(R.drawable.ic_more, "查看详情");
        (stacked ? meta : card).addView(more, new LayoutParams(ui.dp(48), ui.dp(48)));
        for (TextView text : new TextView[]{title, time, badge, identity, summary}) {
            text.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }
        if (stacked) {
            int inset = ui.dp(12);
            title.setPadding(0, 0, inset, 0);
            identity.setPadding(0, 0, inset, 0);
            summary.setPadding(0, ui.dp(5), inset, 0);
        }
        OnClickListener show = v -> {
            if (pack != null) open.accept(pack);
            else details.accept(paper);
        };
        more.setOnClickListener(show);
        card.setOnClickListener(v -> {
            if (selectable) {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                if (pack != null) togglePack.accept(pack);
                else toggle.accept(paper);
            } else {
                show.onClick(v);
            }
        });
        card.setOnLongClickListener(v -> {
            if (!selectable && longSelect != null) {
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                longSelect.run();
                return true;
            }
            show.onClick(v);
            return true;
        });
        card.setAccessibilityDelegate(new AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(selectable ? "android.widget.CheckBox" : "android.widget.Button");
                info.setCheckable(selectable);
                info.setChecked(marked);
            }
        });
    }

    private static LayoutParams flex() {
        return new LayoutParams(0, WRAP_CONTENT, 1f);
    }

    private static LayoutParams line() {
        return new LayoutParams(MATCH_PARENT, WRAP_CONTENT);
    }

    void bind(Paper item, boolean selectable, Integer order) {
        bind(item, selectable, order, false);
    }

    /** `showOrderTime` 用于已打印列表：排序按出单时间，行尾也显示同一个时间方便核对。 */
    void bind(Paper item, boolean selectable, Integer order, boolean showOrderTime) {
        bindPaper(item, selectable, showOrderTime, false);
        checkMode = false;
        setOrder(selectable ? order : null);
    }

    /** 已打印文件夹展开后的子行：缩进一级，标题只保留序号，类型已由文件夹标题说明。 */
    void bindFolderChild(Paper item) {
        bindPaper(item, false, true, true);
        checkMode = false;
        setOrder(null);
    }

    /** 已打印多选：用勾选标记而不是打印序号，避免和未打印页的打印顺序混淆。 */
    void bindSelection(Paper item, boolean selectable, boolean checked) {
        bindSelection(item, selectable, checked, false);
    }

    void bindSelection(Paper item, boolean selectable, boolean checked, boolean folderChild) {
        boolean sameItem = paper == item;
        boolean wasChecked = marked;
        bindPaper(item, selectable, false, folderChild);
        checkMode = true;
        more.setVisibility(selectable ? GONE : VISIBLE);
        setCheck(selectable && checked);
        if (sameItem && selectable && checked && !wasChecked
                && ValueAnimator.areAnimatorsEnabled()) {
            ui.pop(marker);
        }
    }

    /** 已打印页长按直接进入多选并勾选当前项；其他状态保留长按看详情。 */
    void setLongSelect(Runnable action) {
        longSelect = action;
    }

    private void setNested(boolean value) {
        if (nested == value) return;
        nested = value;
        shape = -1;
        setPadding(nested ? nestedInset : 0, 0, 0, baseBottomInset);
    }

    private void bindPaper(Paper item, boolean selectable, boolean showOrderTime,
                           boolean folderChild) {
        paper = item;
        pack = null;
        setNested(folderChild);
        more.setVisibility(VISIBLE);
        this.selectable = selectable;
        title.setText(folderChild && item.seq > 0 ? "第 " + item.seq + " 序" : item.title());
        time.setText(showOrderTime
                ? item.clockLabel()
                : (!showOrderTime && item.printedAt > 0 ? item.printedLabel() : item.timeLabel()));
        time.setTextColor(item.printed ? ui.success : ui.onSurfaceVariant);
        codes(item.board, item.outbound);
        boolean updated = !item.printed && item.updatedAfterPrint;
        String tag = updated ? "已更新"
                : item.direction.isEmpty() ? item.label
                : item.seq > 0 ? item.direction : item.label + " · " + item.direction;
        if (updated) {
            setBadge(tag, ui.warningContainer, ui.onWarningContainer);
        } else {
            setBadge(tag, item.isDelivery() ? ui.tertiaryContainer : ui.secondaryContainer,
                    item.isDelivery() ? ui.onTertiaryContainer : ui.onSecondaryContainer);
        }
        String summaryText = compact ? "" : item.summaryLine();
        if (updated) {
            summaryText = summaryText.isEmpty() ? "文件已重新生成，请核对后重打"
                    : "文件已更新 · " + summaryText;
        }
        detail(summaryText);
        description = item.spoken();
        more.setContentDescription(item.shortTitle() + "，纸单详情与操作");
    }

    private void codes(String board, String outbound) {
        // 常用 RLN / PDO 前缀已经表明类别。非标准编号保留中文标签。
        String left = board.isEmpty() || board.startsWith("RLN") ? board : "看板 " + board;
        String right = outbound.isEmpty() || outbound.startsWith("PDO") ? outbound : "出库单 " + outbound;
        if (stacked) {
            left = breakBeforeTail(left);
            right = breakBeforeTail(right);
        }
        String ids = left.isEmpty() ? right : right.isEmpty() ? left
                : left + (stacked ? "\n" : "    ") + right;
        identity.setVisibility(ids.isEmpty() ? GONE : VISIBLE);
        if (ui.style.highlight && !ids.isEmpty()) {
            SpannableString text = new SpannableString(ids);
            emphasize(text, left.length(), board.length());
            emphasize(text, ids.length(), outbound.length());
            identity.setText(text);
        } else {
            identity.setText(ids);
        }
    }

    // 只有大字重排时才允许在末四位之前断行，避免单个尾数孤立在下一行。
    private static String breakBeforeTail(String code) {
        int end = code.length() - 4;
        return end <= 0 ? code : code.substring(0, end) + "\u200B" + code.substring(end);
    }

    private static void emphasize(SpannableString text, int end, int length) {
        if (length > 0) text.setSpan(new StyleSpan(Typeface.BOLD), end - Math.min(length, 4),
                end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    void preview() {
        setNested(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
        card.setFocusable(false);
        more.setOnClickListener(null);
        card.setOnClickListener(null);
        card.setOnLongClickListener(null);
        card.setClickable(false);
        card.setLongClickable(false);
        more.setVisibility(INVISIBLE);
        title.setText("第 12 序 · 美辰 · 雾灯");
        time.setText("09:41");
        codes("RLN261210662376", "PDO1261210009573");
        setBadge("左侧", ui.secondaryContainer, ui.onSecondaryContainer);
        detail(compact ? "" : "总装一线 · 雾灯 24 件");
        selectable = true;
        description = "";
        setOrder(1);
        group(true, true);
    }

    void bind(PrintPack item) {
        bindPack(item);
        checkMode = false;
        selectable = false;
        setOrder(null);
    }

    void bindCleanup(PrintPack item, boolean selectable, boolean checked) {
        bindPack(item);
        this.selectable = selectable;
        checkMode = true;
        more.setVisibility(selectable ? GONE : VISIBLE);
        setCheck(selectable && checked);
        if (!selectable) marker.setVisibility(GONE);
    }

    private void bindPack(PrintPack item) {
        paper = null;
        pack = item;
        setNested(false);
        more.setVisibility(VISIBLE);
        selectable = false;
        order = null;
        marked = false;
        marker.setVisibility(GONE);
        title.setText(item.manifest ? item.count() + " 份纸单"
                + (item.copies > 1 ? " × " + item.copies : "")
                + (item.pages > 0 ? "  ·  " + item.pages + " 页" : "") : "打印包");
        time.setText(item.timeLabel());
        time.setTextColor(ui.onSurfaceVariant);
        boolean warning = !item.manifest || item.stale;
        setBadge(item.statusLabel(), warning ? ui.warningContainer
                : item.printed ? ui.successContainer : ui.primaryContainer,
                warning ? ui.onWarningContainer : item.printed ? ui.onSuccessContainer
                        : ui.onPrimaryContainer);
        String firstItem = item.manifest ? item.items.get(0).title() : "请逐单核对";
        identity.setVisibility(VISIBLE);
        identity.setText(item.sizeLabel() + (item.manifest ? "  ·  首份 " + firstItem : ""));
        detail(!item.manifest ? "缺少清单，打印后请手动标记"
                : item.stale ? "含 " + item.staleCount() + " 份旧版，打印前请核对"
                : item.printedCount > 0 && !item.printed ? "可只打印剩余的纸单" : "");
        description = item.spoken() + "，" + firstItem;
        card.setContentDescription(description);
        more.setContentDescription(item.timeLabel() + "，打印包详情");
    }

    private void detail(String text) {
        summary.setText(text);
        summary.setVisibility(text.isEmpty() ? GONE : VISIBLE);
    }

    private void setBadge(String label, int background, int foreground) {
        badge.setText(label);
        if (badgeFill == background) return;
        badgeFill = background;
        badge.setTextColor(foreground);
        badge.setBackground(ui.rounded(background, 7));
    }

    void updateOrder(Map<String, Integer> orders) {
        if (!selectable) return;
        Integer next = orders.get(paper.name);
        if (!java.util.Objects.equals(order, next)) {
            setOrder(next);
            group(first, last);
            if (next != null) ui.pop(marker);
        }
    }

    private void setOrder(Integer next) {
        marker.setVisibility(selectable ? VISIBLE : GONE);
        if (selectable) {
            marker.setText(next == null ? "" : next.toString());
            if (marker.getBackground() == null || marker.isSelected() != (next != null)) {
                marker.setSelected(next != null);
                marker.setBackground(next == null ? ui.stroked(ui.surfaceLow, 20, ui.outline, 1.5f)
                        : ui.rounded(ui.primary, 8));
            }
        }
        order = next;
        marked = next != null;
        card.setContentDescription(order == null ? description : description + "，打印顺序第 " + order + " 份");
    }

    private void setCheck(boolean checked) {
        marked = checked;
        order = checked ? 1 : null;
        marker.setVisibility(selectable ? VISIBLE : GONE);
        if (selectable) {
            marker.setText(checked ? "✓" : "");
            marker.setSelected(checked);
            marker.setBackground(checked ? ui.rounded(ui.primary, 8)
                    : ui.stroked(ui.surfaceLow, 20, ui.outline, 1.5f));
        }
        if (!selectable) {
            card.setContentDescription(description);
        } else if (!checkMode) {
            card.setContentDescription(description);
        } else {
            card.setContentDescription(description + (checked ? "，已选中" : "，未选中"));
        }
    }

    void group(boolean first, boolean last) {
        this.first = first;
        this.last = last;
        int next = (first ? 1 : 0) | (last ? 2 : 0) | (marked ? 4 : 0)
                | (nested ? 8 : 0);
        if (shape == next) return;
        shape = next;
        int top = first ? (nested ? 16 : 24) : (nested ? 7 : 8);
        int bottom = last ? (nested ? 16 : 24) : (nested ? 7 : 8);
        card.setBackground(ui.ripple(ui.corners(marked ? ui.primaryContainer : ui.surfaceLow,
                top, top, bottom, bottom), marked ? ui.onPrimaryContainer : ui.onSurface));
    }
}
