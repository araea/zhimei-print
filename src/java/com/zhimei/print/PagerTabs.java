package com.zhimei.print;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.TextView;

/**
 * 纸墨分段胶囊页签：轨道与底片自绘，两个可聚焦单选文字按钮保持原生读屏语义。
 * 底片随手指连续滑动，拖动中段时向两侧轻微拉伸，像一枚被推着走的墨块。
 */
final class PagerTabs extends ViewGroup {
    interface Listener {
        void onTabSelected(int index);
    }

    private final Ink ui;
    private final Listener listener;
    private final TextView[] tabs = new TextView[2];
    private final String[] labels = {"未打印", "已打印"};
    private final int[] counts = new int[2];
    private final String[] descriptions = new String[2];
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tick = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float pad;
    private final float gap;
    private final float indicatorRadius;
    private float progress;
    private int selected = -1;

    PagerTabs(Ink ui, Listener listener) {
        super(ui.context);
        this.ui = ui;
        this.listener = listener;
        pad = ui.dp(4);
        gap = ui.dp(4);
        indicatorRadius = ui.dp(Ink.PILL - 4);
        setWillNotDraw(false);
        setClipChildren(false);
        setBackground(ui.stroked(ui.surfaceContainer, Ink.PILL,
                Ink.withAlpha(ui.outlineVariant, 0.62f), 0.9f));

        for (int i = 0; i < tabs.length; i++) {
            final int index = i;
            TextView tab = ui.text("", ui.largeType() ? 14 : 15f, ui.onSurfaceVariant, true);
            tab.setGravity(Gravity.CENTER);
            tab.setMaxLines(ui.largeType() ? 2 : 1);
            tab.setMinHeight(ui.dp(44));
            tab.setPadding(ui.dp(6), ui.dp(5), ui.dp(6), ui.dp(5));
            tab.setFontFeatureSettings("tnum");
            tab.setClickable(true);
            tab.setFocusable(true);
            tab.setBackground(ui.ripple(Color.TRANSPARENT, Ink.PILL - 4, ui.onSurface));
            ui.focus(tab, ui.primary, Ink.PILL - 4);
            ui.pressScale(tab, 0.96f);
            tab.setAccessibilityDelegate(new AccessibilityDelegate() {
                @Override
                public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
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
            addView(tab);
            tabs[i] = tab;
        }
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
        text.setSpan(new RelativeSizeSpan(ui.largeType() ? 0.84f : 0.86f), start,
                text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        text.setSpan(new StyleSpan(Typeface.BOLD), start, text.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        tabs[index].setText(text);
    }

    void setProgress(float value) {
        progress = Math.max(0f, Math.min(1f, value));
        int nearest = progress < 0.5f ? 0 : 1;
        if (nearest != selected) {
            selected = nearest;
            for (int i = 0; i < tabs.length; i++) tabs[i].setSelected(i == selected);
        }
        // 底片移过中点时切换主次文字；两种颜色在底片与轨道上都超过 5.8:1。
        tabs[0].setTextColor(progress < 0.5f ? ui.onSurface : ui.onSurfaceVariant);
        tabs[1].setTextColor(progress >= 0.5f ? ui.onSurface : ui.onSurfaceVariant);
        invalidate();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = MeasureSpec.getSize(widthMeasureSpec);
        if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) {
            width = ui.dp(320);
        }
        int content = Math.max(0, width - Math.round(pad * 2));
        int seg = Math.max(0, (content - Math.round(gap)) / 2);
        int segSpec = MeasureSpec.makeMeasureSpec(seg, MeasureSpec.EXACTLY);
        int heightSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
        int childHeight = 0;
        for (TextView tab : tabs) {
            tab.measure(segSpec, heightSpec);
            childHeight = Math.max(childHeight, tab.getMeasuredHeight());
        }
        int height = childHeight + Math.round(pad * 2);
        setMeasuredDimension(resolveSize(width, widthMeasureSpec),
                resolveSize(height, heightMeasureSpec));
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        int width = right - left;
        int height = bottom - top;
        int content = Math.max(0, width - Math.round(pad * 2));
        int seg = Math.max(0, (content - Math.round(gap)) / 2);
        int rowTop = Math.round(pad);
        int rowBottom = height - Math.round(pad);
        int gapHalf = Math.round(gap / 2f);
        tabs[0].layout(Math.round(pad), rowTop, Math.round(pad) + seg - gapHalf, rowBottom);
        int x1 = Math.round(pad) + seg + (Math.round(gap) - gapHalf);
        tabs[1].layout(x1, rowTop, x1 + seg, rowBottom);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;
        float content = w - pad * 2;
        float seg = Math.max(0, (content - gap) / 2f);
        // 拖动中段拉伸：两端刚好贴合，中间最多外扩 16% 段宽。
        float mid = 1f - Math.abs(progress * 2f - 1f);
        float stretch = seg * 0.16f * mid;
        float indLeft = pad + progress * (content - seg) - stretch / 2f;
        float indRight = indLeft + seg + stretch;
        float top = pad;
        float bottom = h - pad;

        // 底片下沿一层极轻的投影，让选中的纸片像被墨块托起
        shadow.setColor(Ink.withAlpha(ui.dark ? 0xFF000000 : ui.onSurface, 0.10f));
        canvas.drawRoundRect(indLeft, top + ui.dp(1.6f), indRight, bottom + ui.dp(1.6f),
                indicatorRadius, indicatorRadius, shadow);
        fill.setColor(ui.dark ? ui.surfaceContainerHigh : ui.surfaceLow);
        canvas.drawRoundRect(indLeft, top, indRight, bottom, indicatorRadius, indicatorRadius, fill);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(Math.max(1f, ui.dp(0.9f)));
        stroke.setColor(Ink.withAlpha(ui.outlineVariant, 0.95f));
        float half = stroke.getStrokeWidth() / 2f;
        canvas.drawRoundRect(indLeft + half, top + half, indRight - half, bottom - half,
                indicatorRadius, indicatorRadius, stroke);

        // 底片底部一枚墨色短横，指示当前页签
        float cx = (indLeft + indRight) / 2f;
        tick.setColor(ui.primary);
        float tickW = ui.dp(16);
        float tickH = ui.dp(2.6f);
        float tickBottom = bottom - ui.dp(5.5f);
        canvas.drawRoundRect(cx - tickW / 2f, tickBottom - tickH, cx + tickW / 2f, tickBottom,
                tickH / 2f, tickH / 2f, tick);
    }
}
