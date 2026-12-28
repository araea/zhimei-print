package com.zhimei.print;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;

/**
 * 已打印页的班次抬头（自绘单 View）：宋体日期 · 班次、时间范围与右侧份数/组数。
 * 当前班次用主色纸签底；其它班次只留一条细线，安静分节。
 */
final class ShiftHeaderView extends View {
    private final Ink ui;
    private final float density;
    private final float scaled;
    private final boolean compact;
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint.FontMetrics fm = new Paint.FontMetrics();
    private final Drawable sun;
    private final Drawable moon;
    private final float height;

    private ShiftCalendar.Info info;
    private int papers;
    private int groups;
    private int styleKey = -1;
    private String description = "";

    ShiftHeaderView(Ink ui) {
        super(ui.context);
        this.ui = ui;
        density = getResources().getDisplayMetrics().density;
        scaled = getResources().getDisplayMetrics().scaledDensity;
        compact = ui.style.density == 0;
        height = dp(ui.largeType() ? 64 : compact ? 50 : 54);
        sun = ui.context.getDrawable(R.drawable.ic_sun).mutate();
        moon = ui.context.getDrawable(R.drawable.ic_moon).mutate();
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        setFocusable(false);
    }

    private float dp(float value) {
        return value * density;
    }

    void bind(PrintedFeed.Entry entry) {
        info = entry.shift;
        papers = entry.shiftPapers;
        groups = entry.shiftGroups;
        if (info == null) return;
        int key = (info.current ? 1 : 0) | (info.day ? 2 : 0);
        styleKey = key;
        description = info.label + "，" + info.meta + "，共 " + papers + " 份，" + groups + " 组";
        invalidate();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), Math.round(height));
    }

    @Override
    public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo node) {
        super.onInitializeAccessibilityNodeInfo(node);
        node.setClassName("android.widget.TextView");
        node.setHeading(true);
        node.setContentDescription(description);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (info == null) return;
        int w = getWidth();
        int h = getHeight();
        float top = dp(6);
        int titleColor = info.current ? ui.onPrimaryContainer : ui.onSurface;
        int metaColor = info.current ? Ink.withAlpha(ui.onPrimaryContainer, 0.82f)
                : ui.onSurfaceVariant;
        if (info.current) {
            fillPaint.setColor(ui.primaryContainer);
            canvas.drawRoundRect(0, top, w, h, dp(18), dp(18), fillPaint);
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeWidth(dp(1f));
            strokePaint.setColor(Ink.withAlpha(ui.primary, 0.10f));
            canvas.drawRoundRect(dp(0.6f), top + dp(0.6f), w - dp(0.6f), h - dp(0.6f),
                    dp(17.4f), dp(17.4f), strokePaint);
        } else {
            // 旧班次之间只留一道发丝线，安静分节
            fillPaint.setColor(Ink.withAlpha(ui.outlineVariant, 0.65f));
            canvas.drawRect(dp(2), h - dp(1f), w - dp(2), h, fillPaint);
        }
        // 左侧图标：圆底太阳/月亮
        float size = dp(30);
        float left = dp(10);
        float cy = (top + h) / 2f;
        fillPaint.setColor(info.current ? ui.surfaceLow : ui.surfaceContainer);
        canvas.drawCircle(left + size / 2f, cy, size / 2f, fillPaint);
        Drawable icon = info.day ? sun : moon;
        icon.setTint(info.day ? (info.current ? ui.onPrimaryContainer : ui.primary)
                : (info.current ? ui.onPrimaryContainer : ui.secondary));
        int is = Math.round(dp(17));
        icon.setBounds(Math.round(left + size / 2f - is / 2f), Math.round(cy - is / 2f),
                Math.round(left + size / 2f + is / 2f), Math.round(cy + is / 2f));
        icon.draw(canvas);

        float textX = left + size + dp(10);
        float right = w - dp(10);

        // 右侧数字
        textPaint.setTypeface(Ink.SANS_BOLD);
        textPaint.setTextSize(13.5f * scaled);
        textPaint.setFontFeatureSettings("tnum");
        textPaint.setColor(titleColor);
        textPaint.getFontMetrics(fm);
        String countText = papers + " 份";
        float countW = textPaint.measureText(countText);
        textPaint.setTypeface(Ink.SANS);
        textPaint.setTextSize(11f * scaled);
        String groupText = groups + " 组";
        float groupW = textPaint.measureText(groupText);
        float numberBlock = Math.max(countW, groupW);

        textPaint.setTypeface(Ink.SERIF);
        textPaint.setFakeBoldText(true);
        textPaint.setTextSize((compact ? 14f : 15f) * scaled);
        textPaint.setFontFeatureSettings(null);
        textPaint.setColor(titleColor);
        textPaint.getFontMetrics(fm);
        float titleBase = cy - dp(1);
        float titleMax = Math.max(0, right - textX - numberBlock - dp(10));
        drawClipped(canvas, info.label, textX, titleBase, titleMax, titleColor, textPaint);

        textPaint.setFakeBoldText(false);
        textPaint.setTypeface(Ink.SANS);
        textPaint.setTextSize(11.5f * scaled);
        textPaint.setColor(metaColor);
        textPaint.setTextAlign(Paint.Align.LEFT);
        canvas.drawText(info.meta, textX, titleBase + dp(15.5f), textPaint);

        textPaint.setTextAlign(Paint.Align.RIGHT);
        textPaint.setTypeface(Ink.SANS_BOLD);
        textPaint.setTextSize(13.5f * scaled);
        textPaint.setFontFeatureSettings("tnum");
        textPaint.setColor(titleColor);
        canvas.drawText(countText, right, titleBase, textPaint);
        textPaint.setTypeface(Ink.SANS);
        textPaint.setTextSize(11f * scaled);
        textPaint.setColor(metaColor);
        canvas.drawText(groupText, right, titleBase + dp(15.5f), textPaint);
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setFontFeatureSettings(null);
    }

    private void drawClipped(Canvas canvas, String text, float x, float baseline, float maxWidth,
                             int color, Paint paint) {
        if (text == null || text.isEmpty() || maxWidth <= 0) return;
        paint.setColor(color);
        float w = paint.measureText(text);
        if (w <= maxWidth) {
            canvas.drawText(text, x, baseline, paint);
            return;
        }
        float ellipsisW = paint.measureText("…");
        float budget = maxWidth - ellipsisW;
        int lo = 0;
        int hi = text.length();
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (paint.measureText(text, 0, mid) <= budget) lo = mid;
            else hi = mid - 1;
        }
        if (lo > 0) canvas.drawText(text, 0, lo, x, baseline, paint);
        canvas.drawText("…", x + (lo > 0 ? paint.measureText(text, 0, lo) : 0f), baseline, paint);
    }
}
