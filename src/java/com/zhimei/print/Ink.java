package com.zhimei.print;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 纸墨 · 印坊 6.0 设计系统的唯一入口：颜色角色、排印、形状、涟漪、焦点与系统栏。
 *
 * <p>颜色角色在浅/深两套纸墨基调上由四套主色派生，6.0 新增古金（岁末吉签）与看样台墨色
 * （PDF 预览底）；字体区分衬线标题（宋体韵）、无衬线正文与等宽编码；按压、弹层与翻页
 * 动效统一走 {@link Motion}；岁末/新岁装饰由 {@link Backdrop} 与 {@link Festival} 提供。</p>
 */
final class Ink {
    static final int RADIUS_M = 16;
    /** 分组卡片的首尾 / 中间圆角。 */
    static final float CARD_EDGE = 22f;
    static final float CARD_MID = 8f;
    static final float CARD_NESTED_EDGE = 16f;
    static final float CARD_NESTED_MID = 7f;
    /** 按钮与输入框的胶囊圆角。 */
    static final float PILL = 26f;
    static final float PILL_SMALL = 22f;

    static final Typeface SANS = Typeface.create("sans-serif", Typeface.NORMAL);
    static final Typeface SANS_MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    static final Typeface SANS_BOLD = Typeface.create("sans-serif", Typeface.BOLD);
    /** 宋体韵的展示字体：报头、弹层标题、完成页主句。系统 serif 家族不含中文，29+ 直接取 Noto Serif CJK SC。 */
    static final Typeface SERIF = loadSerif();
    static final Typeface MONO = Typeface.create("monospace", Typeface.NORMAL);
    static final Typeface MONO_BOLD = Typeface.create("monospace", Typeface.BOLD);

    private static Typeface loadSerif() {
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                java.io.File file = new java.io.File("/system/fonts/NotoSerifCJK-Regular.ttc");
                if (file.canRead()) {
                    android.graphics.fonts.Font font = new android.graphics.fonts.Font.Builder(file)
                            .setTtcIndex(2).build();
                    android.graphics.fonts.FontFamily family =
                            new android.graphics.fonts.FontFamily.Builder(font).build();
                    Typeface base = new Typeface.CustomFallbackBuilder(family)
                            .setSystemFallback("sans-serif").build();
                    if (base != null) return Typeface.create(base, Typeface.BOLD);
                }
            } catch (Throwable ignored) {
                // 设备没有这套字体时退回系统 serif。
            }
        }
        return Typeface.create("serif", Typeface.BOLD);
    }

    private static final View.AccessibilityDelegate BUTTON = new View.AccessibilityDelegate() {
        @Override
        public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(host, info);
            info.setClassName("android.widget.Button");
        }
    };

    final Context context;
    final int surface;
    final int surfaceLow;
    final int surfaceContainer;
    final int surfaceContainerHigh;
    final int surfaceContainerHighest;
    final int onSurface;
    final int onSurfaceVariant;
    final int outline;
    final int outlineVariant;
    final int primary;
    final int onPrimary;
    final int primaryContainer;
    final int onPrimaryContainer;
    final int secondary;
    final int onSecondary;
    final int secondaryContainer;
    final int onSecondaryContainer;
    final int tertiary;
    final int onTertiary;
    final int tertiaryContainer;
    final int onTertiaryContainer;
    final int success;
    final int onSuccess;
    final int successContainer;
    final int onSuccessContainer;
    final int error;
    final int onError;
    final int warning;
    final int warningContainer;
    final int onWarningContainer;
    final int errorContainer;
    final int onErrorContainer;
    final int gold;
    final int goldContainer;
    final int onGoldContainer;
    /** 看样台：全屏 PDF 预览里衬白纸的墨色底与纸白字。 */
    final int bench;
    final int benchInk;
    final boolean dark;

    final Appearance style;

    Ink(Context base, Appearance style) {
        this.style = style;
        dark = style.dark(base);
        Configuration config = new Configuration(base.getResources().getConfiguration());
        config.uiMode = (config.uiMode & ~Configuration.UI_MODE_NIGHT_MASK)
                | (dark ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO);
        ContextThemeWrapper themed = new ContextThemeWrapper(base, R.style.AppTheme);
        themed.applyOverrideConfiguration(config);
        context = themed;
        surface = color(R.color.surface);
        surfaceLow = color(R.color.surface_container_low);
        surfaceContainer = color(R.color.surface_container);
        surfaceContainerHigh = color(R.color.surface_container_high);
        surfaceContainerHighest = color(R.color.surface_container_highest);
        onSurface = color(R.color.on_surface);
        onSurfaceVariant = style.contrast ? onSurface : color(R.color.on_surface_variant);
        outline = style.contrast ? onSurface : color(R.color.outline);
        outlineVariant = style.contrast ? onSurfaceVariant : color(R.color.outline_variant);
        primary = color(style.palette.primary);
        onPrimary = color(R.color.on_primary);
        primaryContainer = color(style.palette.container);
        onPrimaryContainer = color(style.palette.onContainer);
        secondary = color(R.color.secondary);
        onSecondary = color(R.color.on_secondary);
        secondaryContainer = color(R.color.secondary_container);
        onSecondaryContainer = color(R.color.on_secondary_container);
        tertiary = color(R.color.tertiary);
        onTertiary = color(R.color.on_tertiary);
        tertiaryContainer = color(R.color.tertiary_container);
        onTertiaryContainer = color(R.color.on_tertiary_container);
        success = color(R.color.success);
        onSuccess = color(R.color.on_success);
        successContainer = color(R.color.success_container);
        onSuccessContainer = color(R.color.on_success_container);
        warning = color(R.color.warning);
        warningContainer = color(R.color.warning_container);
        onWarningContainer = color(R.color.on_warning_container);
        error = color(R.color.error);
        onError = color(R.color.on_error);
        errorContainer = color(R.color.error_container);
        onErrorContainer = color(R.color.on_error_container);
        gold = color(R.color.gold);
        goldContainer = color(R.color.gold_container);
        onGoldContainer = color(R.color.on_gold_container);
        bench = dark ? 0xFF0C0B09 : 0xFF211E19;
        benchInk = dark ? 0xFFF2ECDF : 0xFFFFF8EC;
    }

    static Ink of(Context context) {
        return new Ink(context, Appearance.read(context));
    }

    private int color(int id) {
        return context.getColor(id);
    }

    int dp(float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    // ------------------------------------------------------------------ 动效转发

    void pressScale(View target, float scale) {
        Motion.pressScale(target, scale);
    }

    void enter(View target) {
        Motion.enter(target, dp(14));
    }

    void reveal(View target) {
        Motion.reveal(target, dp(12));
    }

    void pop(View target) {
        Motion.pop(target);
    }

    // ------------------------------------------------------------------ 排印

    /** 正文与标题：strong 为无衬线粗体，其余为常规。 */
    TextView text(CharSequence value, float sizeSp, int color, boolean strong) {
        TextView view = new TextView(context);
        view.setText(value);
        view.setBreakStrategy(android.text.Layout.BREAK_STRATEGY_SIMPLE);
        view.setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE);
        view.setTextSize(sizeSp);
        view.setTextColor(color);
        view.setIncludeFontPadding(false);
        view.setTypeface(strong ? SANS_BOLD : SANS);
        view.setLineSpacing(dp(2), 1f);
        return view;
    }

    /** 等宽单号：看板、出库单、页码、份数数字。 */
    TextView mono(CharSequence value, float sizeSp, int color, boolean strong) {
        TextView view = text(value, sizeSp, color, strong);
        view.setTypeface(strong ? MONO_BOLD : MONO);
        view.setFontFeatureSettings("tnum");
        return view;
    }

    TextView tabular(TextView view) {
        view.setFontFeatureSettings("tnum");
        return view;
    }

    /** 中等字重（500），用于需要存在感但不抢标题的副标题。 */
    TextView medium(CharSequence value, float sizeSp, int color) {
        TextView view = text(value, sizeSp, color, false);
        view.setTypeface(SANS_MEDIUM);
        return view;
    }

    /** 报头与主句：宋体粗体，承接印刷品的编辑气质。 */
    TextView serif(CharSequence value, float sizeSp, int color) {
        TextView view = text(value, sizeSp, color, false);
        view.setTypeface(SERIF);
        // Noto Serif CJK 只有常规字重：用仿粗体得到宋体标题该有的墨量。
        view.getPaint().setFakeBoldText(true);
        view.setLetterSpacing(0.01f);
        return view;
    }

    TextView heading(TextView view) {
        if (Build.VERSION.SDK_INT >= 28) view.setAccessibilityHeading(true);
        return view;
    }

    TextView title(CharSequence value) {
        return heading(serif(value, 22, onSurface));
    }

    TextView label(CharSequence value) {
        TextView view = text(value, 11.5f, onSurfaceVariant, true);
        view.setLetterSpacing(0.06f);
        return view;
    }

    /** 弹层与设置里的分组小标题。 */
    TextView sectionLabel(CharSequence value) {
        TextView view = text(value, 12.5f, onSurfaceVariant, true);
        view.setLetterSpacing(0.05f);
        view.setPadding(dp(6), dp(18), 0, dp(8));
        if (Build.VERSION.SDK_INT >= 28) view.setAccessibilityHeading(true);
        return view;
    }

    // ------------------------------------------------------------------ 形状

    /** 纸面底纹：从暖纸到略深的纸边自上而下过渡，给整屏一点纸张的厚度。 */
    Drawable paper() {
        return new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{surface, mix(surface, surfaceContainer, 0.55f)});
    }

    /** 6.0 纸面：渐变 + 纤维 + 岁末新岁梅枝金屑（见 {@link Backdrop}）。 */
    Drawable backdrop(Festival.Info festival) {
        return new Backdrop(this, festival);
    }

    /** 报头或弹层里的柔和小胶囊（如岁末吉签、状态标签）。 */
    TextView chip(CharSequence label, int fill, int ink) {
        TextView view = text(label, 11, ink, true);
        view.setGravity(Gravity.CENTER);
        view.setLetterSpacing(0.03f);
        view.setPadding(dp(8), dp(3), dp(8), dp(3));
        view.setBackground(rounded(fill, 20));
        view.setMaxLines(1);
        return view;
    }

    GradientDrawable rounded(int fill, float radiusDp) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(dp(radiusDp));
        return shape;
    }

    GradientDrawable corners(int color, float tl, float tr, float br, float bl) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadii(new float[]{dp(tl), dp(tl), dp(tr), dp(tr),
                dp(br), dp(br), dp(bl), dp(bl)});
        return shape;
    }

    GradientDrawable strokeCorners(int fill, float tl, float tr, float br, float bl,
                                   int stroke, float widthDp) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadii(new float[]{dp(tl), dp(tl), dp(tr), dp(tr),
                dp(br), dp(br), dp(bl), dp(bl)});
        shape.setStroke(dp(widthDp), stroke);
        return shape;
    }

    GradientDrawable stroked(int fill, float radiusDp, int stroke, float widthDp) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(dp(radiusDp));
        shape.setStroke(dp(widthDp), stroke);
        return shape;
    }

    /** 有界涟漪：遮罩使用同一圆角形状，水波不会溢出卡片角。 */
    Drawable ripple(int fill, float radiusDp, int rippleColor) {
        GradientDrawable shape = rounded(fill, radiusDp);
        return new RippleDrawable(ColorStateList.valueOf(withAlpha(rippleColor, 0.14f)),
                shape, shape);
    }

    Drawable ripple(Drawable content, int rippleColor) {
        Drawable mask = content instanceof GradientDrawable ? content : null;
        return new RippleDrawable(ColorStateList.valueOf(withAlpha(rippleColor, 0.14f)),
                content, mask);
    }

    // ------------------------------------------------------------------ 控件

    TextView button(CharSequence label, boolean filled) {
        TextView view = text(label, 15, filled ? onPrimary : onPrimaryContainer, true);
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(dp(50));
        view.setMinimumHeight(dp(50));
        view.setPadding(dp(18), dp(9), dp(18), dp(9));
        view.setClickable(true);
        view.setFocusable(true);
        view.setAccessibilityDelegate(BUTTON);
        focus(view, filled ? onPrimary : primary, PILL);
        view.setBackground(filled
                ? ripple(primary, PILL, onPrimary)
                : ripple(primaryContainer, PILL, onPrimaryContainer));
        pressScale(view, 0.97f);
        return view;
    }

    /** 错误色按钮：只用于永久删除等不可撤销操作。 */
    TextView dangerButton(CharSequence label) {
        TextView view = text(label, 15, onError, true);
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(dp(50));
        view.setMinimumHeight(dp(50));
        view.setPadding(dp(18), dp(9), dp(18), dp(9));
        view.setClickable(true);
        view.setFocusable(true);
        view.setAccessibilityDelegate(BUTTON);
        focus(view, onError, PILL);
        view.setBackground(ripple(error, PILL, onError));
        pressScale(view, 0.97f);
        return view;
    }

    TextView textButton(CharSequence label) {
        TextView view = text(label, 14, primary, true);
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(dp(48));
        view.setMinimumHeight(dp(48));
        view.setPadding(dp(14), dp(8), dp(14), dp(8));
        view.setClickable(true);
        view.setFocusable(true);
        view.setAccessibilityDelegate(BUTTON);
        focus(view, primary, 22);
        view.setBackground(ripple(Color.TRANSPARENT, 24, primary));
        pressScale(view, 0.96f);
        return view;
    }

    ImageView icon(int drawable, String description) {
        ImageView view = new ImageView(context);
        view.setImageResource(drawable);
        view.setImageTintList(ColorStateList.valueOf(onSurfaceVariant));
        view.setScaleType(ImageView.ScaleType.CENTER);
        view.setContentDescription(description);
        view.setClickable(true);
        view.setFocusable(true);
        view.setAccessibilityDelegate(BUTTON);
        focus(view, primary, 22);
        view.setMinimumWidth(dp(48));
        view.setMinimumHeight(dp(48));
        view.setPadding(dp(12), dp(12), dp(12), dp(12));
        view.setBackground(ripple(Color.TRANSPARENT, 24, onSurface));
        pressScale(view, 0.92f);
        return view;
    }

    /** 页头圆形 tonal 图标按钮：纸面上一枚克制的墨点。 */
    ImageView tonalIcon(int drawable, String description, int inkColor, int fill) {
        ImageView view = icon(drawable, description);
        view.setImageTintList(ColorStateList.valueOf(inkColor));
        view.setBackground(ripple(fill, 22, inkColor));
        return view;
    }

    TextView badge(CharSequence label, int background, int foreground) {
        TextView view = text(label, 11.5f, foreground, true);
        view.setGravity(Gravity.CENTER);
        view.setLetterSpacing(0.02f);
        view.setPadding(dp(8), dp(3), dp(8), dp(3));
        view.setBackground(rounded(background, 7));
        view.setMaxLines(3);
        view.setEllipsize(android.text.TextUtils.TruncateAt.END);
        return view;
    }

    LinearLayout row() {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBaselineAligned(false);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    LinearLayout column() {
        LinearLayout column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        return column;
    }

    View divider(int color) {
        View line = new View(context);
        line.setBackgroundColor(color);
        return line;
    }

    static int withAlpha(int color, float alpha) {
        int a = Math.round(Color.alpha(color) * alpha);
        return Color.argb(Math.max(0, Math.min(255, a)),
                Color.red(color), Color.green(color), Color.blue(color));
    }

    /** 两色按比例混合。 */
    static int mix(int from, int to, float t) {
        float f = 1f - t;
        return Color.argb(Math.round(Color.alpha(from) * f + Color.alpha(to) * t),
                Math.round(Color.red(from) * f + Color.red(to) * t),
                Math.round(Color.green(from) * f + Color.green(to) * t),
                Math.round(Color.blue(from) * f + Color.blue(to) * t));
    }

    boolean largeType() {
        Configuration config = context.getResources().getConfiguration();
        return config.screenWidthDp < 360 || config.screenWidthDp < 325 * config.fontScale
                || config.fontScale >= 1.35f && config.screenWidthDp < 540;
    }

    // 焦点环画在控件内部，列表裁剪和圆角都不会把它遮住。
    void focus(View target, int color, float radius) {
        StateListDrawable ring = new StateListDrawable();
        ring.addState(new int[]{android.R.attr.state_focused},
                stroked(Color.TRANSPARENT, radius, color, 2));
        target.setDefaultFocusHighlightEnabled(false);
        target.setForeground(ring);
    }

    void radio(View view) {
        view.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName("android.widget.RadioButton");
                info.setCheckable(true);
                info.setChecked(host.isSelected());
            }
        });
    }

    void segment(TextView view, int index, int count, boolean active) {
        segment(view, index, count, active, surfaceContainer);
    }

    void segment(TextView view, int index, int count, boolean active, int idleBackground) {
        view.setSelected(active);
        view.setTextColor(active ? onPrimary : onSurfaceVariant);
        float start = active || index == 0 ? 26 : 6;
        float end = active || index == count - 1 ? 26 : 6;
        view.setBackground(ripple(corners(active ? primary : idleBackground,
                start, end, end, start), active ? onPrimary : onSurface));
        focus(view, active ? onPrimary : primary, active ? 24 : 12);
    }

    Drawable iconDrawable(int resource, int tint) {
        Drawable icon = context.getDrawable(resource).mutate();
        icon.setTint(tint);
        icon.setBounds(0, 0, dp(20), dp(20));
        return icon;
    }

    void endIcon(TextView button, int resource, int tint) {
        button.setCompoundDrawablePadding(dp(8));
        button.setCompoundDrawablesRelative(null, null, iconDrawable(resource, tint), null);
    }

    void startIcon(TextView button, int resource, int tint) {
        button.setCompoundDrawablePadding(dp(8));
        button.setCompoundDrawablesRelative(iconDrawable(resource, tint), null, null, null);
    }

    // ------------------------------------------------------------------ 系统栏

    void edgeToEdge(Activity activity, View root) {
        edgeToEdge(activity.getWindow(), root);
    }

    void edgeToEdge(Window window, View root) {
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false);
            android.view.WindowInsetsController controller = window.getInsetsController();
            if (controller != null) {
                int light = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                controller.setSystemBarsAppearance(dark ? 0 : light, light);
            }
        } else {
            window.getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | (dark ? 0 : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                            | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR));
        }
        final int left = root.getPaddingLeft();
        final int right = root.getPaddingRight();
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            // getSystemWindowInset* 在 30+ 已废弃，但仍会返回系统栏与刘海的总内边距；
            // 不走 WindowInsets.Type，避免 minSdk 26 的类校验在旧系统上碰到新 API。
            int top = insets.getSystemWindowInsetTop();
            int bottom = insets.getSystemWindowInsetBottom();
            if (Build.VERSION.SDK_INT >= 30) {
                bottom = Math.max(bottom, insets.getInsets(
                        android.view.WindowInsets.Type.ime()).bottom);
            }
            view.setPadding(left + insets.getSystemWindowInsetLeft(), top,
                    right + insets.getSystemWindowInsetRight(), bottom);
            return insets;
        });
        root.requestApplyInsets();
    }
}
