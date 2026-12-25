package com.zhimei.print;

import android.animation.ValueAnimator;
import android.content.res.ColorStateList;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

/**
 * 已打印页的文件夹行：同种类排序单折叠成一张卡；展开后子行缩进排列。
 * 多选模式下左侧变为勾选标记，整行勾选/取消本类，右侧箭头仍可展开。
 */
final class PrintedFolderRow extends LinearLayout {
    private final M3 ui;
    private final LinearLayout card;
    private final FrameLayout lead;
    private final ImageView folderIcon;
    private final TextView marker;
    private final TextView title;
    private final TextView meta;
    private final TextView badge;
    private final ImageView chevron;
    private final boolean stacked;
    private int bgKey = -1;
    private int markerKey = -1;
    private int badgeKey = -1;
    private String boundKey;
    private boolean boundExpanded;
    private boolean boundSelecting;
    private int boundSelectedState;

    PrintedFolderRow(M3 ui) {
        super(ui.context);
        this.ui = ui;
        stacked = ui.largeType();
        setPadding(0, 0, 0, ui.dp(2));
        card = ui.row();
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(ui.dp(9), ui.dp(3), ui.dp(2), ui.dp(3));
        card.setMinimumHeight(ui.dp(54));
        card.setFocusable(true);
        ui.focus(card, ui.primary, 18);
        ui.pressScale(card, 0.985f);
        card.setAccessibilityDelegate(new AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(boundSelecting
                        ? "android.widget.CheckBox" : "android.widget.Button");
                info.setCheckable(boundSelecting);
                info.setChecked(boundSelecting && boundSelectedState == 2);
            }
        });
        addView(card, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        lead = new FrameLayout(ui.context);
        lead.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        folderIcon = new ImageView(ui.context);
        folderIcon.setScaleType(ImageView.ScaleType.CENTER);
        folderIcon.setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8));
        lead.addView(folderIcon, new FrameLayout.LayoutParams(ui.dp(34), ui.dp(34), Gravity.CENTER));
        marker = ui.text("", 13, ui.onPrimary, true);
        marker.setGravity(Gravity.CENTER);
        marker.setMinWidth(ui.dp(25));
        marker.setMinHeight(ui.dp(25));
        marker.setPadding(ui.dp(3), ui.dp(2), ui.dp(3), ui.dp(2));
        lead.addView(marker, new FrameLayout.LayoutParams(
                WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER));
        card.addView(lead, new LinearLayout.LayoutParams(ui.dp(38), ui.dp(40)));

        LinearLayout column = ui.column();
        column.setPadding(ui.dp(8), 0, ui.dp(2), 0);
        column.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        card.addView(column, new LayoutParams(0, WRAP_CONTENT, 1f));

        LinearLayout heading = ui.row();
        heading.setGravity(Gravity.CENTER_VERTICAL);
        title = ui.text("", 15, ui.onSurface, true);
        title.setMaxLines(2);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        heading.addView(title, new LayoutParams(0, WRAP_CONTENT, 1f));
        badge = ui.badge("", ui.surfaceContainer, ui.onSurfaceVariant);
        badge.setTextSize(11.5f);
        badge.setPadding(ui.dp(7), ui.dp(2), ui.dp(7), ui.dp(2));
        badge.setMaxLines(1);
        LinearLayout.LayoutParams badgeParams = new LinearLayout.LayoutParams(
                WRAP_CONTENT, WRAP_CONTENT);
        badgeParams.setMarginStart(ui.dp(6));
        heading.addView(badge, badgeParams);
        column.addView(heading, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        meta = ui.text("", 12, ui.onSurfaceVariant, false);
        meta.setPadding(0, ui.dp(2), 0, 0);
        meta.setFontFeatureSettings("tnum");
        meta.setMaxLines(stacked ? 2 : 1);
        meta.setEllipsize(android.text.TextUtils.TruncateAt.END);
        column.addView(meta, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        chevron = new ImageView(ui.context);
        chevron.setImageResource(R.drawable.ic_next);
        chevron.setScaleType(ImageView.ScaleType.CENTER);
        chevron.setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12));
        chevron.setClickable(true);
        chevron.setFocusable(true);
        chevron.setBackground(ui.ripple(android.graphics.Color.TRANSPARENT, 24, ui.onSurface));
        ui.focus(chevron, ui.primary, 24);
        card.addView(chevron, new LinearLayout.LayoutParams(ui.dp(44), ui.dp(44)));
    }

    void bind(PrintedFeed.Entry entry, boolean selecting, int selected, int cleanable,
              View.OnClickListener expand, View.OnClickListener select,
              View.OnLongClickListener longSelect) {
        boolean expanded = entry.expanded;
        boolean sameKey = entry.folderKey.equals(boundKey);
        int previousState = boundSelectedState;
        int selectedState = 0;
        if (selecting && cleanable > 0) {
            selectedState = selected >= cleanable ? 2 : selected > 0 ? 1 : 0;
        }
        boundSelecting = selecting;
        boundSelectedState = selectedState;
        int bgKey = selecting
                ? (expanded ? 200 : 100) + selectedState * 10 + (cleanable > 0 ? 1 : 0)
                : (expanded ? 2 : 1);
        int top = expanded ? 20 : 18;
        int bottom = expanded ? 8 : 18;
        if (this.bgKey != bgKey) {
            this.bgKey = bgKey;
            if (selecting) {
                if (selectedState == 2) {
                    card.setBackground(ui.ripple(ui.corners(ui.primaryContainer,
                            top, top, bottom, bottom), ui.onPrimaryContainer));
                } else if (selectedState == 1) {
                    card.setBackground(ui.ripple(ui.corners(ui.secondaryContainer,
                            top, top, bottom, bottom), ui.onSecondaryContainer));
                } else {
                    card.setBackground(ui.ripple(ui.strokeCorners(ui.surfaceLow,
                            top, top, bottom, bottom, ui.outlineVariant, 1f), ui.onSurface));
                }
            } else if (expanded) {
                card.setBackground(ui.ripple(ui.corners(ui.primaryContainer,
                        top, top, bottom, bottom), ui.onPrimaryContainer));
            } else {
                card.setBackground(ui.ripple(ui.strokeCorners(ui.surfaceLow,
                        18, 18, 18, 18, ui.outlineVariant, 1f), ui.onSurface));
            }
        }

        int titleColor;
        int metaColor;
        int badgeBg;
        int badgeFg;
        int chevronColor;
        if (selecting && selectedState == 2) {
            titleColor = ui.onPrimaryContainer;
            metaColor = M3.withAlpha(ui.onPrimaryContainer, 0.84f);
            badgeBg = ui.surfaceLow;
            badgeFg = ui.onPrimaryContainer;
            chevronColor = ui.onPrimaryContainer;
        } else if (selecting && selectedState == 1) {
            titleColor = ui.onSecondaryContainer;
            metaColor = M3.withAlpha(ui.onSecondaryContainer, 0.86f);
            badgeBg = ui.surfaceLow;
            badgeFg = ui.onSecondaryContainer;
            chevronColor = ui.onSecondaryContainer;
        } else if (!selecting && expanded) {
            titleColor = ui.onPrimaryContainer;
            metaColor = M3.withAlpha(ui.onPrimaryContainer, 0.84f);
            badgeBg = ui.surfaceLow;
            badgeFg = ui.onPrimaryContainer;
            chevronColor = ui.onPrimaryContainer;
        } else {
            titleColor = ui.onSurface;
            metaColor = ui.onSurfaceVariant;
            badgeBg = ui.surfaceContainer;
            badgeFg = ui.onSurfaceVariant;
            chevronColor = ui.onSurfaceVariant;
        }
        title.setTextColor(titleColor);
        meta.setTextColor(metaColor);
        title.setText(entry.folderTitle);
        meta.setText(entry.folderMeta);
        badge.setText(selecting && selected > 0 && selected < entry.folderCount
                ? selected + "/" + entry.folderCount + " 份"
                : entry.folderCount + " 份");
        int nextBadgeKey = badgeBg;
        if (badgeKey != nextBadgeKey) {
            badgeKey = nextBadgeKey;
            badge.setBackground(ui.rounded(badgeBg, 8));
        }
        badge.setTextColor(badgeFg);
        chevron.setImageTintList(ColorStateList.valueOf(chevronColor));

        if (selecting) {
            folderIcon.setVisibility(GONE);
            marker.setVisibility(VISIBLE);
            int nextMarker = cleanable <= 0 ? -1
                    : selectedState == 2 ? 2 : selectedState == 1 ? 1 : 0;
            if (markerKey != nextMarker) {
                markerKey = nextMarker;
                if (nextMarker == 2) {
                    marker.setText("✓");
                    marker.setTextColor(ui.onPrimary);
                    marker.setBackground(ui.rounded(ui.primary, 8));
                } else if (nextMarker == 1) {
                    marker.setText("–");
                    marker.setTextColor(ui.onPrimary);
                    marker.setBackground(ui.rounded(ui.primary, 8));
                } else {
                    marker.setText("");
                    marker.setTextColor(ui.onPrimary);
                    marker.setBackground(ui.stroked(ui.surfaceLow, 20,
                            nextMarker < 0 ? ui.outlineVariant : ui.outline, 1.5f));
                }
            }
            if (sameKey && selectedState > previousState && selectedState > 0
                    && ValueAnimator.areAnimatorsEnabled()) {
                ui.pop(marker);
            }
        } else {
            marker.setVisibility(GONE);
            folderIcon.setVisibility(VISIBLE);
            folderIcon.setImageResource(expanded
                    ? R.drawable.ic_folder_open : R.drawable.ic_folder);
            int iconBg = expanded ? M3.withAlpha(ui.onPrimaryContainer, 0.10f)
                    : ui.primaryContainer;
            int iconFg = expanded ? ui.onPrimaryContainer : ui.onPrimaryContainer;
            folderIcon.setBackground(ui.rounded(iconBg, 12));
            folderIcon.setImageTintList(ColorStateList.valueOf(iconFg));
        }

        // 箭头：同一文件夹展开/收起时旋转；复用到其他文件夹时立即定位。
        float target = expanded ? 90f : 0f;
        if (sameKey && boundExpanded != expanded
                && ValueAnimator.areAnimatorsEnabled()) {
            chevron.animate().cancel();
            chevron.animate().rotation(target).setDuration(190)
                    .setInterpolator(new DecelerateInterpolator(1.5f)).start();
        } else {
            chevron.animate().cancel();
            chevron.setRotation(target);
        }
        boundKey = entry.folderKey;
        boundExpanded = expanded;

        if (selecting) {
            chevron.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
            chevron.setFocusable(true);
            chevron.setContentDescription((expanded ? "收起 " : "展开 ")
                    + entry.folderTitle + " 文件夹");
            card.setContentDescription(entry.folderSpoken
                    + (expanded ? "，已展开" : "，已收起")
                    + (cleanable <= 0 ? "，暂不可选择"
                    : "，已选 " + selected + " 份，共 " + entry.folderCount + " 份，点按"
                    + (selectedState == 2 ? "取消全选本类" : "全选本类")));
            card.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                select.onClick(v);
            });
            card.setOnLongClickListener(null);
            chevron.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                expand.onClick(v);
            });
        } else {
            chevron.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            chevron.setFocusable(false);
            chevron.setContentDescription(null);
            card.setContentDescription(entry.folderSpoken + (expanded
                    ? "，已展开，点按收起" : "，已收起，点按展开"));
            card.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                expand.onClick(v);
            });
            card.setOnLongClickListener(longSelect);
            chevron.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                expand.onClick(v);
            });
        }
    }
}
