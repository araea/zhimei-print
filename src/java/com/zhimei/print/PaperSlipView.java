package com.zhimei.print;

import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * 纸单票签（自绘单 View）：左侧朱/靛「序」印、标题与方向徽标、点线目次、等宽单号
 * （末四位加粗）、摘要与时间。
 *
 * <p>6.0 把密集布局的全部排印测量结果（标题省略、徽标位置、单号分段、点线起止）在绑定或
 * 宽度变化时一次算好，滚动绘制只做 drawText；查找激活时才走逐段朱批高亮的动态路径。
 * 整行仍是一个 Canvas View，支持大字号纵向重排、多选与整行朗读。</p>
 */
final class PaperSlipView extends View {
    private static final String ELLIPSIS = "…";

    private final Ink ui;
    private final float density;
    private final float scaled;
    private final boolean compact;
    private final boolean relaxed;
    private final boolean stacked;

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint.FontMetrics fm = new Paint.FontMetrics();
    private final Path glyphPath = new Path();

    private final float stampSize;
    private final float stampRadius;
    private final float cardEdge;
    private final float cardMid;
    private final float nestedEdge;
    private final float nestedMid;
    private final float textStart;
    private final float moreWidth;
    private final float vpad;
    private final float gap;

    private Paper paper;
    private Runnable longSelect;
    private Runnable detailsAction;
    private boolean selectable;
    private boolean checkMode;
    private boolean marked;
    private Integer order;
    private boolean nested;
    private boolean first = true;
    private boolean last = true;
    private int shapeKey = -1;

    private String stampMain = "";
    private String stampSub = "";
    private int stampFill;
    private int stampInk;
    private String titleText = "";
    private String badgeText = "";
    private int badgeFill;
    private int badgeInk;
    private boolean hasBadge;
    private String codesLeft = "";
    private String codesRight = "";
    private String summaryText = "";
    private String timeText = "";
    private boolean timeSuccess;
    private boolean hasMore;
    private String query = "";
    private String description = "";
    private boolean showCheckGlyph;
    private boolean updatedRow;

    // 大字号重排用
    private StaticLayout stackTitle;
    private StaticLayout stackCodes;
    private StaticLayout stackSummary;
    private int stackWidth = -1;
    private int stackHeight;

    // 密集布局的一次性排印缓存（宽度或内容变化时失效）
    private int denseWidth = -1;
    private int denseHeight;
    private float denseTextX;
    private float denseTextRight;
    private float denseMaxText;
    private float denseTop;
    private float line1;
    private float line2;
    private float line3;
    private float baseline1;
    private float baseline2;
    private float denseBaseline3;
    private float titleCenter;
    private String denseTitle = "";
    private float denseTitleW;
    private boolean denseBadgeVisible;
    private float denseBadgeX;
    private float denseBadgeW;
    private String denseSummary = "";
    private float denseTimeW;
    private boolean denseLeaderVisible;
    private float denseLeaderStart;
    private float denseLeaderEnd;
    private int codeCount;
    private final String[] codeTexts = new String[4];
    private final float[] codeX = new float[4];
    private final boolean[] codeBold = new boolean[4];
    private final boolean[] codeInk = new boolean[4];

    // 更多按钮命中与按压
    private final RectF moreRect = new RectF();
    private boolean trackingMore;
    private boolean morePressed;

    PaperSlipView(Ink ui, Consumer<Paper> toggle, Consumer<Paper> details,
                  Consumer<PrintPack> open, Consumer<PrintPack> togglePack) {
        super(ui.context);
        this.ui = ui;
        density = getResources().getDisplayMetrics().density;
        scaled = getResources().getDisplayMetrics().scaledDensity;
        compact = ui.style.density == 0;
        relaxed = ui.style.density == 2;
        stacked = ui.largeType();
        stampSize = dp(compact ? 34 : 38);
        stampRadius = dp(11);
        cardEdge = dp(Ink.CARD_EDGE);
        cardMid = dp(Ink.CARD_MID);
        nestedEdge = dp(Ink.CARD_NESTED_EDGE);
        nestedMid = dp(Ink.CARD_NESTED_MID);
        textStart = dp(12) + stampSize + dp(12);
        moreWidth = dp(44);
        vpad = dp(compact ? 9 : relaxed ? 13 : 11);
        gap = dp(compact ? 1.5f : 2.5f);
        setClickable(true);
        setFocusable(true);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        setDefaultFocusHighlightEnabled(false);
        this.detailsAction = () -> {
            if (paper != null && details != null) details.accept(paper);
        };
        setOnClickListener(v -> {
            if (selectable) {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                if (toggle != null && paper != null) toggle.accept(paper);
            } else {
                detailsAction.run();
            }
        });
        setOnLongClickListener(v -> {
            if (!selectable && longSelect != null) {
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                longSelect.run();
                return true;
            }
            detailsAction.run();
            return true;
        });
    }

    private float dp(float value) {
        return value * density;
    }

    void setDetailsAction(Runnable action) {
        if (action != null) detailsAction = action;
    }

    void setLongSelect(Runnable action) {
        longSelect = action;
    }

    void setQuery(String lowerQuery) {
        String next = lowerQuery == null ? "" : lowerQuery;
        if (!next.equals(query)) {
            query = next;
            denseWidth = -1;
            invalidate();
        }
    }

    // ------------------------------------------------------------------ 绑定

    void bind(Paper item, boolean selectable, Integer order) {
        bind(item, selectable, order, false);
    }

    void bind(Paper item, boolean selectable, Integer order, boolean showOrderTime) {
        bindPaper(item, selectable, showOrderTime, false);
        checkMode = false;
        showCheckGlyph = false;
        this.order = selectable ? order : null;
        marked = this.order != null;
        if (!marked) applyNormalStampStyle();
        applyBackground();
    }

    void bindFolderChild(Paper item) {
        bindPaper(item, false, true, true);
        checkMode = false;
        showCheckGlyph = false;
        order = null;
        marked = false;
        applyBackground();
    }

    void bindSelection(Paper item, boolean selectable, boolean checked, boolean folderChild) {
        boolean sameItem = paper == item;
        boolean wasChecked = marked;
        bindPaper(item, selectable, false, folderChild);
        checkMode = true;
        showCheckGlyph = checked;
        marked = checked;
        order = checked ? 1 : null;
        hasMore = !selectable;
        applyBackground();
        if (sameItem && selectable && checked && !wasChecked) Motion.pop(this);
        requestLayoutInvalidate();
    }

    private void bindPaper(Paper item, boolean selectable, boolean showOrderTime, boolean folderChild) {
        paper = item;
        this.selectable = selectable;
        this.nested = folderChild;
        updatedRow = !item.printed && item.updatedAfterPrint;
        hasMore = !selectable;
        query = query == null ? "" : query;

        // 标题：序号已经由左侧「序」印承担，标题只保留最易辨认的供应商与部位。
        String title;
        if (folderChild) {
            title = !item.direction.isEmpty() ? item.direction
                    : item.seq > 0 ? "第 " + item.seq + " 序" : item.title();
        } else if ("board".equals(item.kind) && item.seq > 0
                && !item.supplier.isEmpty() && !item.part.isEmpty()) {
            title = item.supplier + " · " + item.part;
        } else {
            title = item.title();
        }
        titleText = title;

        // 左侧序印：排序单显示第几序，配送单显示「配」，认不出时显示类别首字。
        if (item.seq > 0 && !item.isDelivery()) {
            stampMain = String.valueOf(item.seq);
            stampSub = "序";
        } else if (item.isDelivery()) {
            stampMain = "配";
            stampSub = "";
        } else {
            stampMain = item.label;
            stampSub = "";
        }

        // 徽标：已更新 > 文件夹子行只标类别（方向已在标题） > 配送单只标方向（标题已写明类别）
        // > 排序单标方向 > 其余标类别。
        String tag = updatedRow ? "已更新"
                : folderChild ? item.label
                : item.isDelivery() ? item.direction
                : item.direction.isEmpty() ? item.label
                : item.seq > 0 ? item.direction : item.label + " · " + item.direction;
        badgeText = tag;
        hasBadge = !tag.isEmpty();
        if (updatedRow) {
            badgeFill = ui.warningContainer;
            badgeInk = ui.onWarningContainer;
        } else if (item.isDelivery()) {
            badgeFill = ui.tertiaryContainer;
            badgeInk = ui.onTertiaryContainer;
        } else {
            badgeFill = ui.secondaryContainer;
            badgeInk = ui.onSecondaryContainer;
        }

        timeText = showOrderTime ? item.clockLabel()
                : item.printedAt > 0 ? item.printedLabel() : item.timeLabel();
        timeSuccess = item.printed;

        String left = item.board.isEmpty() || item.board.startsWith("RLN")
                ? item.board : "看板 " + item.board;
        String right = item.outbound.isEmpty() || item.outbound.startsWith("PDO")
                ? item.outbound : "出库单 " + item.outbound;
        codesLeft = left;
        codesRight = right;

        String summary = compact ? "" : item.summaryLine();
        if (updatedRow) {
            summary = summary.isEmpty() ? "文件已重新生成，请核对后重打"
                    : "文件已更新 · " + summary;
        }
        summaryText = summary == null ? "" : summary;

        description = item.spoken();

        // 行高由内容决定（单号、摘要有无）：ListView 复用的行只在 isLayoutRequested()
        // 时重新测量，必须请求一次布局，否则会沿用上一条纸单的旧高度而让文字顶出卡片。
        stackWidth = -1;
        denseWidth = -1;
        applyNormalStampStyle();
        requestLayout();
        invalidate();
    }

    /** 未选中或非多选时左侧显示第几序的「序」印；选中后才会换成打印/勾选序号。 */
    private void applyNormalStampStyle() {
        if (updatedRow) {
            stampFill = ui.warningContainer;
            stampInk = ui.onWarningContainer;
        } else if (paper != null && paper.isDelivery()) {
            stampFill = ui.tertiaryContainer;
            stampInk = ui.onTertiaryContainer;
        } else {
            stampFill = ui.secondaryContainer;
            stampInk = ui.onSecondaryContainer;
        }
    }

    void preview() {
        paper = null;
        selectable = false;
        markPreview();
        order = 1;
        marked = true;
        checkMode = false;
        showCheckGlyph = false;
        hasMore = true;
        nested = false;
        query = "";
        badgeText = "左侧";
        badgeFill = ui.secondaryContainer;
        badgeInk = ui.onSecondaryContainer;
        hasBadge = true;
        timeText = "09:41";
        timeSuccess = false;
        codesLeft = "RLN261210662376";
        codesRight = "PDO1261210009573";
        summaryText = compact ? "" : "总装一线 · 雾灯 24 件";
        description = "";
        applyNormalStampStyle();
        stampMain = "12";
        stampSub = "序";
        applyBackground();
        stackWidth = -1;
        denseWidth = -1;
        requestLayoutInvalidate();
    }

    private void markPreview() {
        titleText = "美辰 · 雾灯";
        stampMain = "12";
        stampSub = "序";
        first = true;
        last = true;
        updatedRow = false;
    }

    void updateOrder(Map<String, Integer> orders) {
        if (!selectable || paper == null) return;
        Integer next = orders.get(paper.name);
        if (Objects.equals(order, next)) return;
        order = next;
        marked = next != null;
        showCheckGlyph = false;
        if (!marked) applyNormalStampStyle();
        applyBackground();
        if (next != null) Motion.pop(this);
        updateDescription();
        invalidate();
    }

    void group(boolean first, boolean last) {
        if (this.first == first && this.last == last) return;
        this.first = first;
        this.last = last;
        applyBackground();
    }

    // ------------------------------------------------------------------ 背景与形状

    private int stateKey() {
        int fill;
        int stroke = 0;
        if (marked && selectable) {
            fill = 1;
            stroke = 1;
        } else if (marked && !selectable) {
            fill = 1;
            stroke = 1;
        } else {
            fill = 0;
        }
        return fill * 1000 + stroke * 100 + (nested ? 50 : 0) + (first ? 10 : 0)
                + (last ? 5 : 0) + (checkMode ? 2 : 0) + (selectable ? 1 : 0);
    }

    private void applyBackground() {
        int key = stateKey();
        if (key == shapeKey) return;
        shapeKey = key;
        boolean selectedFill = marked && (selectable || checkMode || paper == null);
        if (paper == null && marked) selectedFill = true;
        int fill = selectedFill ? ui.primaryContainer : ui.surfaceLow;
        int stroke = selectedFill ? ui.primary : Ink.withAlpha(ui.outlineVariant, 0.78f);
        float strokeW = selectedFill ? (selectable ? 1.7f : 1.3f) : 0.9f;
        float tl = nested ? (first ? nestedEdge : nestedMid) : (first ? cardEdge : cardMid);
        float bl = nested ? (first ? nestedEdge : nestedMid) : (first ? cardEdge : cardMid);
        float tr = nested ? (last ? nestedEdge : nestedMid) : (last ? cardEdge : cardMid);
        float br = nested ? (last ? nestedEdge : nestedMid) : (last ? cardEdge : cardMid);
        GradientDrawable shapeDrawable = ui.strokeCorners(fill, tl, tr, br, bl, stroke, strokeW);
        setBackground(new RippleDrawable(ColorStateList.valueOf(
                Ink.withAlpha(selectedFill ? ui.onPrimaryContainer : ui.onSurface, 0.12f)),
                shapeDrawable, shapeDrawable));
    }

    // ------------------------------------------------------------------ 测量

    private float titleSize() {
        return (relaxed ? 18f : compact ? 15.5f : 17f) * scaled;
    }

    private float codeSize() {
        return (relaxed ? 13.6f : compact ? 12f : 12.8f) * scaled;
    }

    private float summarySize() {
        return (relaxed ? 14f : 13.2f) * scaled;
    }

    private float timeSize() {
        return 12.3f * scaled;
    }

    private boolean hasCodes() {
        return !codesLeft.isEmpty() || !codesRight.isEmpty();
    }

    private int stackPad() {
        return Math.round(dp(14));
    }

    private StaticLayout buildLayout(String text, float sizeSp, Typeface face, int color,
                                     int width, int maxLines, float factor) {
        TextPaint pen = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        pen.setTextSize(sizeSp * scaled);
        pen.setTypeface(face);
        pen.setColor(color);
        pen.setTextAlign(Paint.Align.LEFT);
        StaticLayout.Builder builder = StaticLayout.Builder.obtain(text, 0, text.length(), pen,
                Math.max(1, width))
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setIncludePad(false)
                .setLineSpacing(dp(2), factor)
                .setMaxLines(maxLines)
                .setEllipsize(maxLines < Integer.MAX_VALUE ? TextUtils.TruncateAt.END : null);
        return builder.build();
    }

    private void ensureStack(int width) {
        if (!stacked) return;
        if (stackWidth == width && stackTitle != null) return;
        stackWidth = width;
        int inset = nested ? ui.dp(12) : 0;
        int content = Math.max(1, width - inset - ui.dp(30));
        int stampBlock = Math.round(stampSize) + ui.dp(11);
        int titleW = Math.max(1, content - stampBlock - (hasMore ? Math.round(moreWidth) : 0));
        stackTitle = buildLayout(titleText, relaxed ? 18f : compact ? 15.5f : 17f,
                Ink.SANS_BOLD, ui.onSurface, titleW, 3, 1.08f);
        String codes = joinCodes();
        stackCodes = codes.isEmpty() ? null
                : buildLayout(codes, 12.8f, Ink.MONO, ui.onSurfaceVariant, content, 2, 1.1f);
        stackSummary = summaryText.isEmpty() ? null
                : buildLayout(summaryText, 13.5f, Ink.SANS, ui.onSurfaceVariant, content,
                Integer.MAX_VALUE, 1.1f);
        int h = stackPad() * 2 + Math.max(Math.round(stampSize),
                stackTitle.getHeight() + Math.round(20 * scaled) + ui.dp(4));
        if (stackCodes != null) h += ui.dp(5) + stackCodes.getHeight();
        if (stackSummary != null) h += ui.dp(5) + stackSummary.getHeight();
        stackHeight = h;
    }

    private String joinCodes() {
        if (codesLeft.isEmpty()) return codesRight;
        if (codesRight.isEmpty()) return codesLeft;
        return codesLeft + "  " + codesRight;
    }

    /** 在给定字体/字号下截断加省略号；返回适合直接 drawText 的字符串。 */
    private String fitText(String text, float maxWidth) {
        if (text == null || text.isEmpty() || maxWidth <= 0) return "";
        float w = textPaint.measureText(text);
        if (w <= maxWidth) return text;
        float ellipsisW = textPaint.measureText(ELLIPSIS);
        if (ellipsisW > maxWidth) return "";
        float budget = maxWidth - ellipsisW;
        int lo = 0;
        int hi = text.length();
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (textPaint.measureText(text, 0, mid) <= budget) lo = mid;
            else hi = mid - 1;
        }
        return lo > 0 ? text.substring(0, lo) + ELLIPSIS : ELLIPSIS;
    }

    /** 密集布局的一次性排印计算：测量、省略、徽标/点线/单号分段位置全部缓存。 */
    private void ensureDense(int w) {
        if (stacked || denseWidth == w) return;
        denseWidth = w;
        float textX = (nested ? dp(12) : 0f) + textStart;
        float textRight = w - (hasMore ? moreWidth : dp(12));
        float maxText = Math.max(0, textRight - textX);
        line1 = titleSize() * 1.32f;
        line2 = hasCodes() ? codeSize() * 1.34f : 0f;
        line3 = summaryText.isEmpty() ? 0f : summarySize() * 1.36f;
        float total = line1 + (line2 > 0 ? gap + line2 : 0) + (line3 > 0 ? gap + line3 : 0);
        denseHeight = Math.max(Math.round(vpad * 2 + total), ui.dp(compact ? 54 : 58));
        denseTextX = textX;
        denseTextRight = textRight;
        denseMaxText = maxText;
        denseTop = (denseHeight - total) / 2f;

        // 时间
        denseTimeW = 0f;
        if (!timeText.isEmpty()) {
            textPaint.setTypeface(Ink.SANS_MEDIUM);
            textPaint.setTextSize(timeSize());
            denseTimeW = textPaint.measureText(timeText);
        }
        // 标题与徽标
        textPaint.setTypeface(Ink.SANS_BOLD);
        textPaint.setTextSize(titleSize());
        textPaint.getFontMetrics(fm);
        baseline1 = denseTop - fm.ascent;
        titleCenter = baseline1 + (fm.ascent + fm.descent) / 2f;
        float badgeRaw = 0f;
        float badgeH = dp(21);
        if (hasBadge) {
            textPaint.setTypeface(Ink.SANS_BOLD);
            textPaint.setTextSize(11f * scaled);
            badgeRaw = textPaint.measureText(badgeText) + dp(13);
        }
        float titleMax = maxText - (denseTimeW > 0 ? denseTimeW + dp(7) : 0)
                - (hasBadge ? badgeRaw + dp(7) : 0);
        textPaint.setTypeface(Ink.SANS_BOLD);
        textPaint.setTextSize(titleSize());
        denseTitle = fitText(titleText, Math.max(0, titleMax));
        denseTitleW = denseTitle.isEmpty() ? 0f : Math.min(maxText, textPaint.measureText(denseTitle));
        float actualTitle = Math.min(textPaint.measureText(titleText), Math.max(0, titleMax));
        denseBadgeVisible = false;
        denseBadgeX = 0;
        denseBadgeW = 0;
        if (hasBadge) {
            float bx = textX + actualTitle + (actualTitle >= titleMax - 0.5f ? dp(6) : dp(7));
            float right = Math.min(bx + badgeRaw, textRight - (denseTimeW > 0 ? denseTimeW + dp(5) : 0));
            if (right - bx >= dp(22)) {
                denseBadgeVisible = true;
                denseBadgeX = bx;
                denseBadgeW = right - bx;
            }
        }
        // 目次点线：标题（与徽标）之后到时间之前的留白里点一串淡墨点
        float leaderLeft = textX + actualTitle + dp(7)
                + (denseBadgeVisible ? denseBadgeW + dp(7) : 0);
        float leaderRight = textRight - (denseTimeW > 0 ? denseTimeW + dp(7) : 0);
        denseLeaderVisible = denseTimeW > 0 && !hasBadge && actualTitle < titleMax - dp(4)
                && leaderRight - leaderLeft > dp(14);
        denseLeaderStart = leaderLeft;
        denseLeaderEnd = leaderRight;

        // 摘要
        if (line3 > 0) {
            textPaint.setTypeface(Ink.SANS);
            textPaint.setTextSize(summarySize());
            textPaint.getFontMetrics(fm);
            denseBaseline3 = denseTop + line1 + (line2 > 0 ? gap + line2 : 0) + gap - fm.ascent;
            denseSummary = query.isEmpty() ? fitText(summaryText, maxText) : "";
        } else {
            denseSummary = "";
            denseBaseline3 = 0;
        }
        // 单号分段（仅无查找词时使用）
        textPaint.setTypeface(Ink.MONO);
        textPaint.setTextSize(codeSize());
        textPaint.getFontMetrics(fm);
        baseline2 = denseTop + line1 + gap - fm.ascent;
        codeCount = 0;
        if (line2 > 0) prepareCodes(maxText);
    }

    private void prepareCodes(float limitRel) {
        float cursor = 0f;
        boolean firstCode = true;
        if (!codesLeft.isEmpty()) {
            cursor = addCodePieces(codesLeft, cursor, limitRel);
            firstCode = false;
        }
        if (!codesRight.isEmpty()) {
            if (!firstCode) {
                textPaint.setTypeface(Ink.MONO);
                textPaint.setTextSize(codeSize());
                cursor += textPaint.measureText("    ");
                if (cursor >= limitRel - dp(10)) return;
            }
            addCodePieces(codesRight, cursor, limitRel);
        }
    }

    private float addCodePieces(String code, float x, float limit) {
        float maxWidth = limit - x;
        if (maxWidth <= 0) return x;
        textPaint.setTypeface(Ink.MONO);
        textPaint.setTextSize(codeSize());
        int n = code.length();
        int tail = Math.min(4, n);
        float headW = textPaint.measureText(code, 0, n - tail);
        textPaint.setTypeface(Ink.MONO_BOLD);
        float tailW = textPaint.measureText(code, n - tail, n);
        if (headW + tailW > maxWidth) {
            textPaint.setTypeface(Ink.MONO);
            String fitted = fitText(code, maxWidth);
            float w = textPaint.measureText(code);
            if (!fitted.isEmpty()) addPiece(fitted, x, false, false);
            return Math.min(x + w, limit);
        }
        if (n - tail > 0) addPiece(code.substring(0, n - tail), x, false, false);
        addPiece(code.substring(n - tail), x + headW, ui.style.highlight, ui.style.highlight);
        return x + headW + tailW;
    }

    private void addPiece(String text, float x, boolean bold, boolean ink) {
        if (codeCount >= codeTexts.length || text.isEmpty()) return;
        codeTexts[codeCount] = text;
        codeX[codeCount] = x;
        codeBold[codeCount] = bold;
        codeInk[codeCount] = ink;
        codeCount++;
    }

    private int contentHeight() {
        if (stacked) return Math.max(stackHeight, ui.dp(56));
        return denseHeight;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = MeasureSpec.getSize(widthMeasureSpec);
        if (stacked) {
            ensureStack(width);
            setMeasuredDimension(width, Math.max(stackHeight, ui.dp(56)));
            return;
        }
        ensureDense(width);
        setMeasuredDimension(width, contentHeight());
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        float top = (h - moreWidth) / 2f;
        moreRect.set(w - moreWidth - dp(2), top, w - dp(2), top + moreWidth);
        if (stacked) ensureStack(w);
    }

    private void requestLayoutInvalidate() {
        requestLayout();
        invalidate();
    }

    // ------------------------------------------------------------------ 绘制

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;
        if (stacked) {
            drawStacked(canvas, w, h);
        } else if (query.isEmpty()) {
            drawDenseCached(canvas, w, h);
        } else {
            drawDenseDynamic(canvas, w, h);
        }
        if (morePressed) {
            fillPaint.setColor(Ink.withAlpha(ui.onSurface, 0.10f));
            canvas.drawRoundRect(moreRect, moreRect.width() / 2f, moreRect.height() / 2f, fillPaint);
        }
    }

    /** 无查找词时的快速路径：只做 drawText / drawRoundRect，不再测量与二分截断。 */
    private void drawDenseCached(Canvas canvas, int w, int h) {
        if (denseWidth != w) {
            ensureDense(w);
            // getHeight 可能因布局缓存与计算值相差一两个像素，用实际高度重算顶线。
            float total = line1 + (line2 > 0 ? gap + line2 : 0) + (line3 > 0 ? gap + line3 : 0);
            float shift = (h - total) / 2f - denseTop;
            if (Math.abs(shift) > 0.01f) {
                denseTop += shift;
                baseline1 += shift;
                baseline2 += shift;
                denseBaseline3 += shift;
                titleCenter += shift;
            }
        }
        drawStamp(canvas, denseTextX - dp(11) - stampSize, (h - stampSize) / 2f);

        // 时间
        if (!timeText.isEmpty()) {
            textPaint.setTypeface(Ink.SANS_MEDIUM);
            textPaint.setTextSize(timeSize());
            textPaint.setFontFeatureSettings("tnum");
            textPaint.setColor(timeSuccess ? ui.success : ui.onSurfaceVariant);
            textPaint.setTextAlign(Paint.Align.RIGHT);
            canvas.drawText(timeText, denseTextRight, baseline1, textPaint);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setFontFeatureSettings(null);
        }
        // 目次点线
        if (denseLeaderVisible) {
            fillPaint.setColor(Ink.withAlpha(ui.outline, 0.55f));
            float r = dp(0.8f);
            float step = dp(5.2f);
            for (float x = denseLeaderStart; x <= denseLeaderEnd; x += step) {
                canvas.drawCircle(x, titleCenter + dp(0.5f), r, fillPaint);
            }
        }
        // 标题
        if (!denseTitle.isEmpty()) {
            textPaint.setTypeface(Ink.SANS_BOLD);
            textPaint.setTextSize(titleSize());
            textPaint.setColor(ui.onSurface);
            canvas.drawText(denseTitle, denseTextX, baseline1, textPaint);
        }
        // 徽标
        if (denseBadgeVisible) {
            drawBadgeAt(canvas, denseBadgeX, titleCenter - dp(10.5f), denseBadgeW, dp(21),
                    badgeText, badgeFill, badgeInk);
        }
        // 单号
        if (codeCount > 0) {
            for (int i = 0; i < codeCount; i++) {
                textPaint.setTypeface(codeBold[i] ? Ink.MONO_BOLD : Ink.MONO);
                textPaint.setTextSize(codeSize());
                textPaint.setColor(codeInk[i] ? ui.onSurface : ui.onSurfaceVariant);
                canvas.drawText(codeTexts[i], denseTextX + codeX[i], baseline2, textPaint);
            }
        }
        // 摘要
        if (!denseSummary.isEmpty()) {
            textPaint.setTypeface(Ink.SANS);
            textPaint.setTextSize(summarySize());
            textPaint.setColor(ui.onSurfaceVariant);
            canvas.drawText(denseSummary, denseTextX, denseBaseline3, textPaint);
        }
        if (hasMore) drawMore(canvas, h);
    }

    /** 查找激活时的动态路径：逐段绘制并把命中片段落朱批。 */
    private void drawDenseDynamic(Canvas canvas, int w, int h) {
        float textX = (nested ? dp(12) : 0f) + textStart;
        float textRight = w - (hasMore ? moreWidth : dp(12));
        float maxText = Math.max(0, textRight - textX);
        float l1 = titleSize() * 1.32f;
        float l2 = hasCodes() ? codeSize() * 1.34f : 0f;
        float l3 = summaryText.isEmpty() ? 0f : summarySize() * 1.36f;
        float total = l1 + (l2 > 0 ? gap + l2 : 0) + (l3 > 0 ? gap + l3 : 0);
        float top = (h - total) / 2f;

        drawStamp(canvas, textX - dp(11) - stampSize, (h - stampSize) / 2f);

        textPaint.setTypeface(Ink.SANS_BOLD);
        textPaint.setTextSize(titleSize());
        textPaint.getFontMetrics(fm);
        float baseline1 = top - fm.ascent;
        float titleCenter = baseline1 + (fm.ascent + fm.descent) / 2f;
        float timeW = 0f;
        if (!timeText.isEmpty()) {
            textPaint.setTypeface(Ink.SANS_MEDIUM);
            textPaint.setTextSize(timeSize());
            textPaint.setFontFeatureSettings("tnum");
            timeW = textPaint.measureText(timeText);
            textPaint.setColor(timeSuccess ? ui.success : ui.onSurfaceVariant);
            textPaint.setTextAlign(Paint.Align.RIGHT);
            canvas.drawText(timeText, textRight, baseline1, textPaint);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setFontFeatureSettings(null);
        }
        float badgeW = 0f;
        float badgeH = dp(21);
        if (hasBadge) {
            textPaint.setTypeface(Ink.SANS_BOLD);
            textPaint.setTextSize(11f * scaled);
            badgeW = textPaint.measureText(badgeText) + dp(13);
        }
        float titleMax = maxText - (timeW > 0 ? timeW + dp(7) : 0)
                - (hasBadge ? badgeW + dp(7) : 0);
        textPaint.setTypeface(Ink.SANS_BOLD);
        textPaint.setTextSize(titleSize());
        drawClipped(canvas, titleText, textX, baseline1, Math.max(0, titleMax),
                ui.onSurface, query, ui.tertiary);
        if (hasBadge) {
            float actualTitle = Math.min(titleWidthClipped(titleText, titleMax), titleMax);
            float bx = textX + actualTitle + (actualTitle >= titleMax - 0.5f ? dp(6) : dp(7));
            float right = Math.min(bx + badgeW, textRight - (timeW > 0 ? timeW + dp(5) : 0));
            if (right - bx >= dp(22)) drawBadgeAt(canvas, bx, titleCenter - badgeH / 2f,
                    right - bx, badgeH, badgeText, badgeFill, badgeInk);
        }

        float y = top + l1;
        if (l2 > 0) {
            y += gap;
            textPaint.setTypeface(Ink.MONO);
            textPaint.setTextSize(codeSize());
            textPaint.getFontMetrics(fm);
            float baseline2 = y - fm.ascent;
            drawCodesDynamic(canvas, textX, baseline2, maxText);
            y += l2;
        }
        if (l3 > 0) {
            y += gap;
            textPaint.setTypeface(Ink.SANS);
            textPaint.setTextSize(summarySize());
            textPaint.getFontMetrics(fm);
            float baseline3 = y - fm.ascent;
            drawClipped(canvas, summaryText, textX, baseline3, maxText,
                    ui.onSurfaceVariant, query, ui.tertiary);
        }
        if (hasMore) drawMore(canvas, h);
    }

    private float titleWidthClipped(String text, float maxWidth) {
        if (text == null || text.isEmpty()) return 0f;
        float w = textPaint.measureText(text);
        if (w <= maxWidth) return w;
        return maxWidth;
    }

    private void drawStamp(Canvas canvas, float x, float y) {
        float size = stampSize;
        float rad = stampRadius;
        boolean boxStyle = checkMode || (selectable && marked);
        if (boxStyle) {
            if (marked) {
                fillPaint.setColor(ui.primary);
                canvas.drawRoundRect(x, y, x + size, y + size, rad, rad, fillPaint);
                if (showCheckGlyph) {
                    drawCheck(canvas, x + size / 2f, y + size / 2f, size, ui.onPrimary);
                } else {
                    String value = order == null ? "" : String.valueOf(order);
                    textPaint.setTypeface(Ink.SANS_BOLD);
                    textPaint.setTextSize((compact ? 14f : 15.5f) * scaled);
                    textPaint.setColor(ui.onPrimary);
                    textPaint.setFontFeatureSettings("tnum");
                    textPaint.setTextAlign(Paint.Align.CENTER);
                    textPaint.getFontMetrics(fm);
                    float by = y + size / 2f - (fm.ascent + fm.descent) / 2f;
                    canvas.drawText(value, x + size / 2f, by, textPaint);
                    textPaint.setTextAlign(Paint.Align.LEFT);
                    textPaint.setFontFeatureSettings(null);
                }
            } else {
                strokePaint.setStyle(Paint.Style.STROKE);
                strokePaint.setStrokeWidth(dp(1.6f));
                strokePaint.setColor(selectable ? ui.outline : ui.outlineVariant);
                canvas.drawRoundRect(x + dp(2), y + dp(2), x + size - dp(2),
                        y + size - dp(2), rad - dp(2), rad - dp(2), strokePaint);
            }
            return;
        }
        fillPaint.setColor(stampFill);
        canvas.drawRoundRect(x, y, x + size, y + size, rad, rad, fillPaint);
        // 印面内圈：一圈很淡的同色墨线，像盖在纸上的双线印章
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(dp(1.1f));
        strokePaint.setColor(Ink.withAlpha(stampInk, 0.22f));
        float inset = dp(2.6f);
        canvas.drawRoundRect(x + inset, y + inset, x + size - inset, y + size - inset,
                rad - inset, rad - inset, strokePaint);
        textPaint.setColor(stampInk);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setFontFeatureSettings("tnum");
        textPaint.getFontMetrics(fm);
        if (!stampSub.isEmpty()) {
            textPaint.setTypeface(Ink.SANS_BOLD);
            textPaint.setTextSize(17f * scaled);
            float numberW = textPaint.measureText(stampMain);
            textPaint.setTextSize(8.5f * scaled);
            float subW = textPaint.measureText(stampSub);
            float total = numberW + dp(1) + subW;
            float startX = x + (size - total) / 2f;
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setTypeface(Ink.SANS_BOLD);
            textPaint.setTextSize(17f * scaled);
            float baseY = y + size / 2f - (fm.ascent + fm.descent) / 2f;
            canvas.drawText(stampMain, startX, baseY, textPaint);
            textPaint.setTextSize(8.5f * scaled);
            canvas.drawText(stampSub, startX + numberW + dp(1), baseY - dp(1), textPaint);
        } else {
            float sizeSp = stampMain.length() >= 2 ? 11.5f : 15f;
            textPaint.setTypeface(Ink.SANS_BOLD);
            textPaint.setTextSize(sizeSp * scaled);
            float baseY = y + size / 2f - (fm.ascent + fm.descent) / 2f;
            canvas.drawText(stampMain, x + size / 2f, baseY, textPaint);
        }
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setFontFeatureSettings(null);
    }

    private void drawCheck(Canvas canvas, float cx, float cy, float box, int color) {
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(dp(2.3f));
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        strokePaint.setColor(color);
        float u = box * 0.20f;
        glyphPath.reset();
        glyphPath.moveTo(cx - u, cy + dp(0.5f));
        glyphPath.lineTo(cx - u * 0.25f, cy + u * 0.75f);
        glyphPath.lineTo(cx + u, cy - u * 0.65f);
        canvas.drawPath(glyphPath, strokePaint);
        strokePaint.setStrokeCap(Paint.Cap.BUTT);
        strokePaint.setStrokeJoin(Paint.Join.MITER);
    }

    private void drawBadgeAt(Canvas canvas, float x, float top, float width, float height,
                             String text, int fill, int ink) {
        fillPaint.setColor(fill);
        canvas.drawRoundRect(x, top, x + width, top + height, dp(6.5f), dp(6.5f), fillPaint);
        textPaint.setTypeface(Ink.SANS_BOLD);
        textPaint.setTextSize(11f * scaled);
        textPaint.setColor(ink);
        textPaint.getFontMetrics(fm);
        float baseline = top + height / 2f - (fm.ascent + fm.descent) / 2f;
        float textW = textPaint.measureText(text);
        float tx = x + Math.max(dp(6.5f), (width - textW) / 2f);
        drawClipped(canvas, text, tx, baseline, width - dp(6), ink, "", 0);
    }

    private void drawMore(Canvas canvas, int h) {
        float cx = moreRect.centerX();
        float cy = moreRect.centerY();
        fillPaint.setColor(morePressed ? ui.onSurface : ui.onSurfaceVariant);
        float r = dp(1.55f);
        canvas.drawCircle(cx, cy - dp(5.5f), r, fillPaint);
        canvas.drawCircle(cx, cy, r, fillPaint);
        canvas.drawCircle(cx, cy + dp(5.5f), r, fillPaint);
    }

    private void drawCodesDynamic(Canvas canvas, float x, float baseline, float maxWidth) {
        float cursor = x;
        float limit = x + maxWidth;
        boolean firstCode = true;
        if (!codesLeft.isEmpty()) {
            Float pos = drawCodeDynamic(canvas, codesLeft, cursor, baseline, limit);
            if (pos == null) return;
            cursor = pos;
            firstCode = false;
        }
        if (!codesRight.isEmpty()) {
            if (!firstCode) {
                cursor += textPaint.measureText("    ");
                if (cursor >= limit - dp(10)) return;
            }
            drawCodeDynamic(canvas, codesRight, cursor, baseline, limit);
        }
    }

    private Float drawCodeDynamic(Canvas canvas, String code, float x, float baseline, float limit) {
        float maxWidth = limit - x;
        if (!query.isEmpty() && code.toLowerCase(Locale.ROOT).contains(query)) {
            return drawClippedAdvance(canvas, code, x, baseline, maxWidth,
                    ui.onSurfaceVariant, query, ui.tertiary);
        }
        int n = code.length();
        int tail = Math.min(4, n);
        textPaint.setTypeface(Ink.MONO);
        float headW = textPaint.measureText(code, 0, n - tail);
        textPaint.setTypeface(Ink.MONO_BOLD);
        float tailW = textPaint.measureText(code, n - tail, n);
        if (headW + tailW > maxWidth) {
            textPaint.setTypeface(Ink.MONO);
            return drawClippedAdvance(canvas, code, x, baseline, maxWidth,
                    ui.onSurfaceVariant, query, ui.tertiary);
        }
        textPaint.setTypeface(Ink.MONO);
        textPaint.setColor(ui.onSurfaceVariant);
        canvas.drawText(code, 0, n - tail, x, baseline, textPaint);
        textPaint.setTypeface(ui.style.highlight ? Ink.MONO_BOLD : Ink.MONO);
        textPaint.setColor(ui.style.highlight ? ui.onSurface : ui.onSurfaceVariant);
        canvas.drawText(code, n - tail, n, x + headW, baseline, textPaint);
        return x + headW + tailW;
    }

    // ------------------------------------------------------------------ 文本裁剪与高亮

    private void drawClipped(Canvas canvas, String text, float x, float baseline, float maxWidth,
                             int color, String lowerQuery, int highlight) {
        if (text == null || text.isEmpty() || maxWidth <= 0) return;
        textPaint.setColor(color);
        if (lowerQuery == null || lowerQuery.isEmpty()) {
            drawEllipsized(canvas, text, 0, text.length(), x, baseline, maxWidth, textPaint);
            return;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        if (!lower.contains(lowerQuery)) {
            drawEllipsized(canvas, text, 0, text.length(), x, baseline, maxWidth, textPaint);
            return;
        }
        float cursor = x;
        float limit = x + maxWidth;
        int i = 0;
        int n = text.length();
        float ellipsisW = textPaint.measureText(ELLIPSIS);
        while (i < n && cursor < limit - ellipsisW) {
            int hit = lower.indexOf(lowerQuery, i);
            int normalEnd = hit < 0 ? n : hit;
            if (normalEnd > i) {
                float w = textPaint.measureText(text, i, normalEnd);
                if (cursor + w <= limit) {
                    textPaint.setColor(color);
                    canvas.drawText(text, i, normalEnd, cursor, baseline, textPaint);
                    cursor += w;
                } else {
                    drawEllipsized(canvas, text, i, normalEnd, cursor, baseline, limit - cursor,
                            textPaint);
                    return;
                }
            }
            if (hit < 0) return;
            int hitEnd = Math.min(n, hit + lowerQuery.length());
            float hw = textPaint.measureText(text, hit, hitEnd);
            if (cursor + hw > limit - ellipsisW * 0.5f) {
                textPaint.setColor(color);
                canvas.drawText(ELLIPSIS, cursor, baseline, textPaint);
                return;
            }
            textPaint.setColor(highlight);
            canvas.drawText(text, hit, hitEnd, cursor, baseline, textPaint);
            cursor += hw;
            i = hitEnd;
        }
    }

    private float drawClippedAdvance(Canvas canvas, String text, float x, float baseline,
                                     float maxWidth, int color, String lowerQuery, int highlight) {
        drawClipped(canvas, text, x, baseline, maxWidth, color, lowerQuery, highlight);
        float w = textPaint.measureText(text);
        return Math.min(x + w, x + maxWidth);
    }

    private void drawEllipsized(Canvas canvas, String text, int start, int end, float x,
                                float baseline, float maxWidth, Paint paint) {
        if (end <= start || maxWidth <= 0) return;
        float w = paint.measureText(text, start, end);
        if (w <= maxWidth) {
            canvas.drawText(text, start, end, x, baseline, paint);
            return;
        }
        float ellipsisW = paint.measureText(ELLIPSIS);
        if (ellipsisW > maxWidth) return;
        float budget = maxWidth - ellipsisW;
        int lo = start;
        int hi = end;
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (paint.measureText(text, start, mid) <= budget) lo = mid;
            else hi = mid - 1;
        }
        if (lo > start) canvas.drawText(text, start, lo, x, baseline, paint);
        float used = lo > start ? paint.measureText(text, start, lo) : 0f;
        canvas.drawText(ELLIPSIS, x + used, baseline, paint);
    }

    // ------------------------------------------------------------------ 大字号重排

    private void drawStacked(Canvas canvas, int w, int h) {
        int inset = nested ? ui.dp(12) : 0;
        float contentLeft = inset + ui.dp(15);
        int textX = inset + ui.dp(15) + Math.round(stampSize) + ui.dp(11);
        float titleTop = stackPad();

        drawStamp(canvas, contentLeft, titleTop);

        canvas.save();
        canvas.translate(textX, titleTop);
        if (stackTitle != null) stackTitle.draw(canvas);
        canvas.restore();
        float y = titleTop + (stackTitle == null ? 0 : stackTitle.getHeight()) + ui.dp(4);

        textPaint.setTypeface(Ink.SANS_BOLD);
        textPaint.setTextSize(11f * scaled);
        textPaint.getFontMetrics(fm);
        float bx = textX;
        float badgeH = dp(21);
        if (hasBadge) {
            float bw = textPaint.measureText(badgeText) + dp(13);
            drawBadgeAt(canvas, bx, y, bw, badgeH, badgeText, badgeFill, badgeInk);
            bx += bw + dp(7);
        }
        textPaint.setTypeface(Ink.SANS_MEDIUM);
        textPaint.setTextSize(timeSize());
        textPaint.setColor(timeSuccess ? ui.success : ui.onSurfaceVariant);
        textPaint.getFontMetrics(fm);
        canvas.drawText(timeText, bx, y - fm.ascent, textPaint);
        y += Math.max(badgeH, Math.round(18 * scaled)) + ui.dp(4);

        if (stackCodes != null) {
            canvas.save();
            canvas.translate(contentLeft, y);
            stackCodes.draw(canvas);
            canvas.restore();
            y += stackCodes.getHeight() + ui.dp(5);
        }
        if (stackSummary != null) {
            canvas.save();
            canvas.translate(contentLeft, y);
            stackSummary.draw(canvas);
            canvas.restore();
        }
        if (hasMore) drawMore(canvas, h);
    }

    // ------------------------------------------------------------------ 触摸（行尾 ⋮）

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            if (hasMore && moreRect.contains(event.getX(), event.getY())) {
                trackingMore = true;
                morePressed = true;
                invalidate();
                return true;
            }
            trackingMore = false;
            return super.onTouchEvent(event);
        }
        if (trackingMore) {
            if (action == MotionEvent.ACTION_MOVE) {
                boolean inside = moreRect.contains(event.getX(), event.getY());
                if (inside != morePressed) {
                    morePressed = inside;
                    invalidate();
                }
                return true;
            }
            if (action == MotionEvent.ACTION_UP) {
                boolean inside = moreRect.contains(event.getX(), event.getY());
                trackingMore = false;
                morePressed = false;
                invalidate();
                if (inside) {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    detailsAction.run();
                }
                return true;
            }
            if (action == MotionEvent.ACTION_CANCEL) {
                trackingMore = false;
                morePressed = false;
                invalidate();
                return true;
            }
        }
        return super.onTouchEvent(event);
    }

    // ------------------------------------------------------------------ 无障碍

    @Override
    public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setClassName(selectable ? "android.widget.CheckBox" : "android.widget.Button");
        info.setCheckable(selectable);
        info.setChecked(selectable && marked);
        updateDescription();
        info.setContentDescription(description);
        if (selectable && hasMore) {
            AccessibilityNodeInfo.AccessibilityAction more =
                    new AccessibilityNodeInfo.AccessibilityAction(
                            R.id.action_slip_details, "纸单详情与操作");
            info.addAction(more);
        }
    }

    @Override
    public boolean performAccessibilityAction(int action, android.os.Bundle arguments) {
        if (action == R.id.action_slip_details) {
            detailsAction.run();
            return true;
        }
        return super.performAccessibilityAction(action, arguments);
    }

    private void updateDescription() {
        if (selectable) {
            if (checkMode) {
                description = spokenFull() + (marked ? "，已选中" : "，未选中");
            } else {
                description = spokenFull() + (order == null
                        ? "" : "，打印顺序第 " + order + " 份");
            }
        } else {
            description = spokenFull();
        }
    }

    private String spokenFull() {
        if (paper == null) return "示例纸单";
        return paper.spoken();
    }
}
