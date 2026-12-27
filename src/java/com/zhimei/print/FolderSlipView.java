package com.zhimei.print;

import android.animation.ValueAnimator;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;

/**
 * 已打印页的文件夹票签（自绘单 View）：左上角是展开/收起的文件夹图标或全选框，
 * 标题与份数徽标第一行、序号范围与时间第二行，右侧箭头随展开旋转。
 */
final class FolderSlipView extends View {
    private final Ink ui;
    private final float density;
    private final float scaled;
    private final boolean compact;
    private final boolean stacked;
    private final float height;
    private final float inset;

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint.FontMetrics fm = new Paint.FontMetrics();
    private final Drawable folderIcon;
    private final Drawable folderOpenIcon;

    private PrintedFeed.Entry entry;
    private boolean selecting;
    private int selectedCount;
    private int cleanable;
    private int selectedState;
    private boolean expanded;
    private float chevronAngle;
    private int bgKey = -1;
    private String title = "";
    private String meta = "";
    private String badge = "";
    private String description = "";
    private View.OnClickListener expandClick;
    private View.OnClickListener selectClick;
    private OnLongClickListener longSelect;
    private ValueAnimator chevronAnim;
    private final Path chevronPath = new Path();
    private boolean checkingChevron;

    FolderSlipView(Ink ui) {
        super(ui.context);
        this.ui = ui;
        density = getResources().getDisplayMetrics().density;
        scaled = getResources().getDisplayMetrics().scaledDensity;
        compact = ui.style.density == 0;
        stacked = ui.largeType();
        height = dp(compact ? 52 : stacked ? 68 : ui.style.density == 2 ? 62 : 56);
        inset = dp(2);
        folderIcon = ui.context.getDrawable(R.drawable.ic_folder).mutate();
        folderOpenIcon = ui.context.getDrawable(R.drawable.ic_folder_open).mutate();
        setClickable(true);
        setFocusable(true);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        setDefaultFocusHighlightEnabled(false);
        setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            if (selecting) {
                if (selectClick != null) selectClick.onClick(v);
            } else if (expandClick != null) {
                expandClick.onClick(v);
            }
        });
        setOnLongClickListener(v -> longSelect != null && longSelect.onLongClick(v));
    }

    private float dp(float value) {
        return value * density;
    }

    void bind(PrintedFeed.Entry entry, boolean selecting, int selected, int cleanable,
              OnClickListener expand, OnClickListener select, OnLongClickListener longSelect) {
        this.entry = entry;
        String nextKey = keyOf(entry);
        boolean sameKey = nextKey.equals(boundKey);
        boundKey = nextKey;
        boolean wasExpanded = expanded;
        this.selecting = selecting;
        this.selectedCount = selected;
        this.cleanable = cleanable;
        this.expandClick = expand;
        this.selectClick = select;
        this.longSelect = longSelect;
        expanded = entry != null && entry.expanded;
        selectedState = 0;
        if (selecting && cleanable > 0) {
            selectedState = selected >= cleanable ? 2 : selected > 0 ? 1 : 0;
        }
        title = entry == null ? "" : entry.folderTitle;
        meta = entry == null ? "" : entry.folderMeta;
        if (entry != null) {
            badge = selecting && selected > 0 && selected < entry.folderCount
                    ? selected + "/" + entry.folderCount + " 份" : entry.folderCount + " 份";
            description = entry.folderSpoken + (expanded ? "，已展开" : "，已收起");
            if (selecting) {
                description += cleanable <= 0 ? "，暂不可选择"
                        : "，已选 " + selected + " 份，共 " + entry.folderCount
                        + " 份，点按" + (selectedState == 2 ? "取消全选本类" : "全选本类");
            } else {
                description += expanded ? "，点按收起" : "，点按展开";
            }
        } else {
            badge = "";
            description = "";
        }
        updateBackground();
        invalidate();
        // 箭头：同一文件夹展开/收起时旋转；复用到其他文件夹时立即定位。
        float target = expanded ? 90f : 0f;
        if (sameKey && wasExpanded != expanded && ValueAnimator.areAnimatorsEnabled()) {
            if (chevronAnim != null) chevronAnim.cancel();
            chevronAnim = ValueAnimator.ofFloat(chevronAngle, target);
            chevronAnim.setDuration(Motion.SPATIAL_DEFAULT.durationMs());
            chevronAnim.setInterpolator(Motion.SPATIAL_DEFAULT);
            chevronAnim.addUpdateListener(a -> {
                chevronAngle = (float) a.getAnimatedValue();
                invalidate();
            });
            chevronAnim.start();
        } else {
            if (chevronAnim != null) {
                chevronAnim.cancel();
                chevronAnim = null;
            }
            chevronAngle = target;
        }
    }

    private String boundKey = "";
    private static String keyOf(PrintedFeed.Entry e) {
        return e == null ? "" : e.folderKey;
    }

    private void updateBackground() {
        int key = (selecting ? 100 : 0) + (expanded ? 10 : 0) + selectedState * 2
                + (cleanable > 0 ? 1 : 0);
        if (key == bgKey) return;
        bgKey = key;
        boolean full = (selecting && selectedState == 2) || (!selecting && expanded);
        boolean partial = selecting && selectedState == 1;
        int fill = full ? ui.primaryContainer : partial ? ui.secondaryContainer : ui.surfaceLow;
        int stroke = full ? ui.primary : partial ? ui.secondary : ui.outlineVariant;
        float width = full || partial ? 1.3f : 1f;
        GradientDrawable shape = ui.strokeCorners(fill, 20, 20, 20, 20, stroke, width);
        setBackground(new RippleDrawable(ColorStateList.valueOf(Ink.withAlpha(
                full ? ui.onPrimaryContainer : partial ? ui.onSecondaryContainer : ui.onSurface,
                0.12f)), shape, shape));
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), Math.round(height));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;
        boolean full = (selecting && selectedState == 2) || (!selecting && expanded);
        boolean partial = selecting && selectedState == 1;
        int titleColor = full ? ui.onPrimaryContainer : partial ? ui.onSecondaryContainer
                : ui.onSurface;
        int metaColor = full ? Ink.withAlpha(ui.onPrimaryContainer, 0.84f)
                : partial ? Ink.withAlpha(ui.onSecondaryContainer, 0.86f) : ui.onSurfaceVariant;
        int chipFill = full || partial ? ui.surfaceLow : ui.surfaceContainer;
        int chipInk = full ? ui.onPrimaryContainer : partial ? ui.onSecondaryContainer
                : ui.onSurfaceVariant;

        // 左侧：文件夹图标或勾选框
        float iconSize = dp(34);
        float iconLeft = dp(10);
        float iconTop = h / 2f - iconSize / 2f;
        if (selecting) {
            float box = dp(30);
            float bx = iconLeft + (iconSize - box) / 2f;
            float by = h / 2f - box / 2f;
            if (selectedState == 2 || selectedState == 1) {
                fillPaint.setColor(ui.primary);
                canvas.drawRoundRect(bx, by, bx + box, by + box, dp(9), dp(9), fillPaint);
                if (selectedState == 2) {
                    strokePaint.setStyle(Paint.Style.STROKE);
                    strokePaint.setStrokeWidth(dp(2.2f));
                    strokePaint.setStrokeCap(Paint.Cap.ROUND);
                    strokePaint.setStrokeJoin(Paint.Join.ROUND);
                    strokePaint.setColor(ui.onPrimary);
                    float cx = bx + box / 2f;
                    float cy = by + box / 2f;
                    float u = box * 0.2f;
                    chevronPath.reset();
                    chevronPath.moveTo(cx - u, cy + dp(0.5f));
                    chevronPath.lineTo(cx - u * 0.25f, cy + u * 0.75f);
                    chevronPath.lineTo(cx + u, cy - u * 0.65f);
                    canvas.drawPath(chevronPath, strokePaint);
                    strokePaint.setStrokeCap(Paint.Cap.BUTT);
                    strokePaint.setStrokeJoin(Paint.Join.MITER);
                } else {
                    strokePaint.setStyle(Paint.Style.STROKE);
                    strokePaint.setStrokeWidth(dp(2.2f));
                    strokePaint.setStrokeCap(Paint.Cap.ROUND);
                    strokePaint.setColor(ui.onPrimary);
                    canvas.drawLine(bx + box * 0.28f, h / 2f, bx + box * 0.72f, h / 2f, strokePaint);
                    strokePaint.setStrokeCap(Paint.Cap.BUTT);
                }
            } else {
                strokePaint.setStyle(Paint.Style.STROKE);
                strokePaint.setStrokeWidth(dp(1.6f));
                strokePaint.setColor(cleanable <= 0 ? ui.outlineVariant : ui.outline);
                float small = box - dp(4);
                canvas.drawRoundRect(bx + dp(2), by + dp(2), bx + dp(2) + small, by + dp(2) + small,
                        dp(8), dp(8), strokePaint);
            }
        } else {
            fillPaint.setColor(expanded ? ui.surfaceLow : ui.primaryContainer);
            canvas.drawRoundRect(iconLeft, iconTop, iconLeft + iconSize, iconTop + iconSize,
                    dp(11), dp(11), fillPaint);
            Drawable icon = expanded ? folderOpenIcon : folderIcon;
            int tint = expanded ? ui.onPrimaryContainer : ui.onPrimaryContainer;
            icon.setTint(tint);
            int is = Math.round(dp(18));
            icon.setBounds(Math.round(iconLeft + iconSize / 2f - is / 2f),
                    Math.round(iconTop + iconSize / 2f - is / 2f),
                    Math.round(iconLeft + iconSize / 2f + is / 2f),
                    Math.round(iconTop + iconSize / 2f + is / 2f));
            icon.draw(canvas);
        }

        // 文本区
        float textX = dp(54);
        float textRight = w - dp(44);
        float avail = Math.max(0, textRight - textX);

        // 徽标宽度
        textPaint.setTypeface(Ink.SANS_BOLD);
        textPaint.setTextSize(11f * scaled);
        float badgeW = badge.isEmpty() ? 0 : textPaint.measureText(badge) + dp(12);
        float badgeH = dp(20);

        float titleSize = (compact ? 14.5f : 15f) * scaled;
        float metaSize = 12f * scaled;
        float line1 = titleSize * 1.32f;
        float line2 = metaSize * 1.34f;
        float total = line1 + line2;
        float top = (h - total) / 2f;

        textPaint.setTypeface(Ink.SANS_BOLD);
        textPaint.setTextSize(titleSize);
        textPaint.getFontMetrics(fm);
        float base1 = top - fm.ascent;
        float titleMax = avail - (badgeW > 0 ? badgeW + dp(6) : 0);
        drawClipped(canvas, title, textX, base1, titleMax, titleColor, textPaint);
        if (badgeW > 0) {
            float bx = Math.min(textX + Math.min(textPaint.measureText(title), titleMax) + dp(6),
                    textRight - badgeW);
            float bTop = base1 + (fm.ascent + fm.descent) / 2f - badgeH / 2f;
            fillPaint.setColor(chipFill);
            canvas.drawRoundRect(bx, bTop, bx + badgeW, bTop + badgeH, dp(6.5f), dp(6.5f), fillPaint);
            textPaint.setTextSize(11f * scaled);
            textPaint.setColor(chipInk);
            textPaint.getFontMetrics(fm);
            canvas.drawText(badge, bx + dp(6), bTop + badgeH / 2f - (fm.ascent + fm.descent) / 2f,
                    textPaint);
        }

        textPaint.setTypeface(Ink.SANS);
        textPaint.setTextSize(metaSize);
        textPaint.setFontFeatureSettings("tnum");
        textPaint.setColor(metaColor);
        textPaint.getFontMetrics(fm);
        float base2 = top + line1 - fm.ascent;
        canvas.drawText(meta, textX, base2, textPaint);
        textPaint.setFontFeatureSettings(null);

        // 右侧箭头
        float cx = w - dp(24);
        float cy = h / 2f;
        canvas.save();
        canvas.rotate(chevronAngle, cx, cy);
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(dp(2f));
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        strokePaint.setColor(full ? ui.onPrimaryContainer : partial ? ui.onSecondaryContainer
                : ui.onSurfaceVariant);
        chevronPath.reset();
        chevronPath.moveTo(cx - dp(3f), cy - dp(6f));
        chevronPath.lineTo(cx + dp(3f), cy);
        chevronPath.lineTo(cx - dp(3f), cy + dp(6f));
        canvas.drawPath(chevronPath, strokePaint);
        strokePaint.setStrokeCap(Paint.Cap.BUTT);
        strokePaint.setStrokeJoin(Paint.Join.MITER);
        canvas.restore();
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

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (selecting) {
            float x = event.getX();
            float y = event.getY();
            boolean inChevron = x >= getWidth() - dp(44) && y >= dp(4) && y <= getHeight() - dp(4);
            if (action == MotionEvent.ACTION_DOWN) {
                checkingChevron = inChevron;
                if (inChevron) return true;
            } else if (checkingChevron) {
                if (action == MotionEvent.ACTION_UP) {
                    checkingChevron = false;
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    if (expandClick != null) expandClick.onClick(this);
                } else if (action == MotionEvent.ACTION_CANCEL) {
                    checkingChevron = false;
                }
                return true;
            }
        }
        return super.onTouchEvent(event);
    }

    @Override
    public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setClassName(selecting ? "android.widget.CheckBox" : "android.widget.Button");
        info.setCheckable(selecting);
        info.setChecked(selecting && selectedState == 2);
        info.setContentDescription(description);
        if (selecting) {
            info.addAction(new AccessibilityNodeInfo.AccessibilityAction(
                    R.id.action_slip_details, (expanded ? "收起 " : "展开 ") + title + " 文件夹"));
        }
    }

    @Override
    public boolean performAccessibilityAction(int action, android.os.Bundle arguments) {
        if (action == R.id.action_slip_details) {
            if (expandClick != null) expandClick.onClick(this);
            return true;
        }
        return super.performAccessibilityAction(action, arguments);
    }

    @Override
    protected void onDetachedFromWindow() {
        if (chevronAnim != null) {
            chevronAnim.cancel();
            chevronAnim = null;
        }
        super.onDetachedFromWindow();
    }
}
