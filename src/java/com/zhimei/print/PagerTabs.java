package com.zhimei.print;

import android.graphics.Color;
import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.LinearLayout;
import android.widget.TextView;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;

/**
 * 两页切换的 M3 Expressive 分段胶囊：选中底片随手指与程序切换连续滑动。
 * 文本仍由两个独立可聚焦按钮承担，读屏、点击热区与焦点环保持原生语义。
 */
final class PagerTabs extends ViewGroup {
    interface Listener {
        void onTabSelected(int index);
    }

    private final M3 ui;
    private final Listener listener;
    private final LinearLayout row;
    private final android.view.View indicator;
    private final TextView[] tabs = new TextView[2];
    private final String[] labels = {"未打印", "已打印"};
    private final int[] counts = new int[2];
    private final String[] descriptions = new String[2];
    private final int pad;
    private final int gap;
    private float progress;
    private int selected;
    private boolean geometryReady;
    private boolean selectionInitialized;

    PagerTabs(M3 ui, Listener listener) {
        super(ui.context);
        this.ui = ui;
        this.listener = listener;
        pad = ui.dp(4);
        gap = ui.dp(4);
        setBackground(ui.rounded(ui.surfaceContainer, 27));
        setClipToOutline(true);

        indicator = new android.view.View(ui.context);
        // 纸白色底片：滑块经过文字时，活动与未活动页签都保持高对比，不依赖瞬间换色。
        indicator.setBackground(ui.stroked(
                ui.dark ? ui.surfaceContainerHigh : ui.surfaceLow, 23,
                M3.withAlpha(ui.outlineVariant, 0.9f), 0.8f));
        indicator.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        addView(indicator);

        row = ui.row();
        row.setBaselineAligned(false);
        for (int i = 0; i < tabs.length; i++) {
            final int index = i;
            TextView tab = ui.text("", ui.largeType() ? 14 : 14.5f,
                    ui.onSurfaceVariant, true);
            tab.setGravity(Gravity.CENTER);
            tab.setMaxLines(ui.largeType() ? 2 : 1);
            tab.setMinHeight(ui.dp(44));
            tab.setPadding(ui.dp(6), ui.dp(5), ui.dp(6), ui.dp(5));
            tab.setFontFeatureSettings("tnum");
            tab.setClickable(true);
            tab.setFocusable(true);
            tab.setBackground(ui.ripple(Color.TRANSPARENT, 23, ui.onSurface));
            ui.focus(tab, ui.primary, 23);
            ui.pressScale(tab, 0.97f);
            tab.setAccessibilityDelegate(new AccessibilityDelegate() {
                @Override
                public void onInitializeAccessibilityNodeInfo(android.view.View host,
                                                              AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(host, info);
                    info.setClassName("android.widget.RadioButton");
                    info.setCheckable(true);
                    info.setChecked(host.isSelected());
                }
            });
            tab.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                listener.onTabSelected(index);
            });
            LinearLayout.LayoutParams cell = new LinearLayout.LayoutParams(0, MATCH_PARENT, 1f);
            if (i == 0) cell.setMarginEnd(gap / 2);
            else cell.setMarginStart(gap - gap / 2);
            row.addView(tab, cell);
            tabs[i] = tab;
        }
        addView(row);
        setProgress(0f);
        rebuildText(0);
        rebuildText(1);
    }

    void setTab(int index, int count, String description) {
        if (counts[index] == count && description.equals(descriptions[index])) return;
        counts[index] = count;
        descriptions[index] = description;
        rebuildText(index);
        tabs[index].setContentDescription(description);
    }

    private void rebuildText(int index) {
        String label = labels[index];
        String count = String.valueOf(counts[index]);
        SpannableStringBuilder text = new SpannableStringBuilder(label);
        text.append(ui.largeType() ? "\n" : "  ").append(count);
        int start = text.length() - count.length();
        text.setSpan(new RelativeSizeSpan(ui.largeType() ? 0.86f : 0.88f), start,
                text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        text.setSpan(new StyleSpan(Typeface.BOLD), start, text.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        tabs[index].setText(text);
    }

    void setProgress(float value) {
        progress = Math.max(0f, Math.min(1f, value));
        int nearest = progress < 0.5f ? 0 : 1;
        if (nearest != selected || !selectionInitialized) {
            selected = nearest;
            selectionInitialized = true;
            for (int i = 0; i < tabs.length; i++) tabs[i].setSelected(i == selected);
        }
        // 底片移过中点时切换主次文字；两种文字在底片和轨道上都超过 5.8:1。
        tabs[0].setTextColor(progress < 0.5f ? ui.onSurface : ui.onSurfaceVariant);
        tabs[1].setTextColor(progress >= 0.5f ? ui.onSurface : ui.onSurfaceVariant);
        if (geometryReady) positionIndicator();
    }

    private void positionIndicator() {
        int content = getWidth() - pad * 2;
        int segment = Math.max(0, (content - gap) / 2);
        indicator.setTranslationX(progress * (segment + gap));
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = MeasureSpec.getSize(widthMeasureSpec);
        if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) {
            width = ui.dp(320);
        }
        int content = Math.max(0, width - pad * 2);
        row.measure(MeasureSpec.makeMeasureSpec(content, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
        int height = row.getMeasuredHeight() + pad * 2;
        setMeasuredDimension(resolveSize(width, widthMeasureSpec),
                resolveSize(height, heightMeasureSpec));
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        int width = right - left;
        int height = bottom - top;
        int content = Math.max(0, width - pad * 2);
        int segment = Math.max(0, (content - gap) / 2);
        int rowHeight = Math.max(0, height - pad * 2);
        row.layout(pad, pad, pad + content, pad + rowHeight);
        indicator.layout(pad, pad, pad + segment, height - pad);
        geometryReady = segment > 0;
        if (geometryReady) positionIndicator();
    }
}
