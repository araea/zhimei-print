package com.zhimei.print;

import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;

/** 打印包列表里的票签（自绘单 View）：状态图标、名称、徽标、时间容量与可清理提示。 */
final class PackSlipView extends View {
    private final Ink ui;
    private final float density;
    private final float scaled;
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint.FontMetrics fm = new Paint.FontMetrics();
    private final Drawable packIcon;
    private final Path chevron = new Path();
    private final float height;

    private String title = "";
    private String badge = "";
    private String info = "";
    private boolean cleanable;
    private int bg = -1;
    private String description = "";

    PackSlipView(Ink ui) {
        super(ui.context);
        this.ui = ui;
        density = getResources().getDisplayMetrics().density;
        scaled = getResources().getDisplayMetrics().scaledDensity;
        height = dp(ui.style.density == 0 ? 60 : ui.style.density == 2 ? 74 : 66);
        packIcon = ui.context.getDrawable(R.drawable.ic_pack).mutate();
        setClickable(true);
        setFocusable(true);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        setDefaultFocusHighlightEnabled(false);
    }

    private float dp(float value) {
        return value * density;
    }

    void bind(PrintPack pack, boolean canClean) {
        boolean warn = !pack.manifest || pack.stale;
        int nextBg = warn ? 0 : pack.printed ? 1 : 2;
        if (nextBg != bg) {
            bg = nextBg;
            GradientDrawable shape = ui.strokeCorners(ui.surfaceLow, 18, 18, 18, 18,
                    ui.outlineVariant, 1f);
            setBackground(new RippleDrawable(ColorStateList.valueOf(
                    Ink.withAlpha(ui.onSurface, 0.12f)), shape, shape));
        }
        int fill = warn ? ui.warningContainer : pack.printed ? ui.successContainer
                : ui.primaryContainer;
        int ink = warn ? ui.onWarningContainer : pack.printed ? ui.onSuccessContainer
                : ui.onPrimaryContainer;
        title = pack.manifest ? pack.count() + " 份纸单"
                + (pack.pages > 0 ? " · " + pack.pages + " 页" : "") : "缺少清单";
        badge = pack.statusLabel();
        int rest = pack.currentUnprintedCount;
        StringBuilder meta = new StringBuilder(pack.timeLabel()).append(" · ").append(pack.sizeLabel());
        if (!pack.manifest) meta.append(" · 缺少成员清单");
        else if (pack.stale) meta.append(" · 含 ").append(pack.staleCount()).append(" 份旧版");
        else if (!pack.printed && rest > 0 && rest < pack.count()) {
            meta.append(" · 可补打剩余 ").append(rest).append(" 份");
        }
        info = meta.toString();
        cleanable = canClean;
        iconFill = fill;
        iconInk = ink;
        badgeFill = fill;
        badgeInk = ink;
        description = pack.spoken() + (canClean ? "，可清理" : "") + "，点按查看详情";
        invalidate();
    }

    private int iconFill;
    private int iconInk;
    private int badgeFill;
    private int badgeInk;

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), Math.round(height));
    }

    @Override
    public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo node) {
        super.onInitializeAccessibilityNodeInfo(node);
        node.setClassName("android.widget.Button");
        node.setContentDescription(description);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;
        float iconSize = dp(40);
        float iconLeft = dp(11);
        float iconTop = h / 2f - iconSize / 2f;
        fillPaint.setColor(iconFill);
        canvas.drawRoundRect(iconLeft, iconTop, iconLeft + iconSize, iconTop + iconSize,
                dp(12), dp(12), fillPaint);
        packIcon.setTint(iconInk);
        int is = Math.round(dp(20));
        packIcon.setBounds(Math.round(iconLeft + iconSize / 2f - is / 2f),
                Math.round(iconTop + iconSize / 2f - is / 2f),
                Math.round(iconLeft + iconSize / 2f + is / 2f),
                Math.round(iconTop + iconSize / 2f + is / 2f));
        packIcon.draw(canvas);

        float textX = iconLeft + iconSize + dp(11);
        float textRight = w - dp(36);
        float avail = Math.max(0, textRight - textX);

        // 徽标
        textPaint.setTypeface(Ink.SANS_BOLD);
        textPaint.setTextSize(11f * scaled);
        float badgeW = textPaint.measureText(badge) + dp(12);
        float badgeH = dp(20);

        float titleSize = 15.5f * scaled;
        float infoSize = 12.2f * scaled;
        float line1 = titleSize * 1.34f;
        float line2 = infoSize * 1.38f;
        float line3 = cleanable ? 13.5f * scaled : 0f;
        float total = line1 + line2 + line3;
        float top = (h - total) / 2f;

        textPaint.setTypeface(Ink.SANS_BOLD);
        textPaint.setTextSize(titleSize);
        textPaint.getFontMetrics(fm);
        float base1 = top - fm.ascent;
        float titleMax = Math.max(0, avail - badgeW - dp(8));
        drawClipped(canvas, title, textX, base1, titleMax, ui.onSurface, textPaint);
        float bx = Math.min(textX + Math.min(textPaint.measureText(title), titleMax) + dp(7),
                textRight - badgeW);
        float bTop = base1 + (fm.ascent + fm.descent) / 2f - badgeH / 2f;
        fillPaint.setColor(badgeFill);
        canvas.drawRoundRect(bx, bTop, bx + badgeW, bTop + badgeH, dp(6.5f), dp(6.5f), fillPaint);
        textPaint.setTextSize(11f * scaled);
        textPaint.setColor(badgeInk);
        textPaint.getFontMetrics(fm);
        canvas.drawText(badge, bx + dp(6), bTop + badgeH / 2f - (fm.ascent + fm.descent) / 2f,
                textPaint);

        textPaint.setTypeface(Ink.SANS);
        textPaint.setTextSize(infoSize);
        textPaint.setColor(ui.onSurfaceVariant);
        textPaint.getFontMetrics(fm);
        float base2 = top + line1 - fm.ascent;
        drawClipped(canvas, info, textX, base2, avail, ui.onSurfaceVariant, textPaint);
        if (cleanable) {
            textPaint.setTypeface(Ink.SANS_BOLD);
            textPaint.setTextSize(11.5f * scaled);
            textPaint.setColor(ui.tertiary);
            canvas.drawText("可清理", textX, top + line1 + line2 + dp(2) - fm.ascent, textPaint);
        }

        // 右侧箭头
        float cx = w - dp(20);
        float cy = h / 2f;
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(dp(2f));
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        strokePaint.setColor(ui.onSurfaceVariant);
        chevron.reset();
        chevron.moveTo(cx - dp(2.5f), cy - dp(5.5f));
        chevron.lineTo(cx + dp(3f), cy);
        chevron.lineTo(cx - dp(2.5f), cy + dp(5.5f));
        canvas.drawPath(chevron, strokePaint);
        strokePaint.setStrokeCap(Paint.Cap.BUTT);
        strokePaint.setStrokeJoin(Paint.Join.MITER);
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
