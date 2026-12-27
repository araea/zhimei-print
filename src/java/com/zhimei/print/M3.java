package com.zhimei.print;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.StateListDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.animation.ValueAnimator;
import android.view.Gravity;
import android.view.animation.Interpolator;
import android.view.animation.OvershootInterpolator;
import android.view.animation.PathInterpolator;
import android.view.View;
import android.view.Window;
import android.view.ContextThemeWrapper;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 极小的 M3 Expressive 视觉层：颜色角色、圆角、按压/焦点态、字号与间距。
 * 局部配置上下文允许在不重启打印会话的情况下独立选择明暗和预览主题。
 */
final class M3 {
    static final int RADIUS_M = 18;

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
    final boolean dark;

    final Appearance style;

    M3(Context base, Appearance style) {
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
        outlineVariant = color(R.color.outline_variant);
        primary = color(style.palette.primary);
        onPrimary = color(R.color.on_primary);
        primaryContainer = color(style.palette.container);
        onPrimaryContainer = color(style.palette.onContainer);
        secondary = color(R.color.secondary);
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
    }

    static M3 of(Context context) {
        return new M3(context, Appearance.read(context));
    }

    private int color(int id) {
        return context.getColor(id);
    }

    int dp(float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    /** M3 Expressive 的强调缓动：起步快、落点稳，用于页签、底栏与弹层。 */
    static Interpolator emphasized() {
        return new PathInterpolator(0.2f, 0f, 0f, 1f);
    }

    static Interpolator standard() {
        return new PathInterpolator(0.2f, 0f, 0f, 1f);
    }

    /** M3 Expressive 的轻微按压缩放；系统关闭动画时完全不动。 */
    void pressScale(View target, float scale) {
        if (target == null) return;
        target.setOnTouchListener((view, event) -> {
            if (ValueAnimator.areAnimatorsEnabled()) {
                switch (event.getActionMasked()) {
                    case android.view.MotionEvent.ACTION_DOWN:
                        view.animate().cancel();
                        view.animate().scaleX(scale).scaleY(scale)
                                .setDuration(90).start();
                        break;
                    case android.view.MotionEvent.ACTION_UP:
                    case android.view.MotionEvent.ACTION_CANCEL:
                        view.animate().cancel();
                        view.animate().scaleX(1f).scaleY(1f)
                                .setDuration(180)
                                .setInterpolator(new OvershootInterpolator(1.6f))
                                .start();
                        break;
                }
            }
            return false;
        });
    }

    /** 进入视图时的轻量上浮淡入，只用于整块内容出现。 */
    void enter(View target) {
        if (!ValueAnimator.areAnimatorsEnabled() || !target.isAttachedToWindow()) {
            target.setAlpha(1f);
            target.setTranslationY(0f);
            return;
        }
        target.setAlpha(0f);
        target.setTranslationY(dp(12));
        target.animate().alpha(1f).translationY(0f)
                .setDuration(300).setInterpolator(emphasized()).start();
    }

    /** 底部操作区出现时轻轻上浮，不改变布局高度，也不阻塞点击。 */
    void reveal(View target) {
        if (target == null || target.getVisibility() != View.VISIBLE) return;
        target.animate().cancel();
        if (!ValueAnimator.areAnimatorsEnabled() || !target.isAttachedToWindow()) {
            target.setAlpha(1f);
            target.setTranslationY(0f);
            return;
        }
        target.setAlpha(0f);
        target.setTranslationY(dp(12));
        target.animate().alpha(1f).translationY(0f)
                .setDuration(240).setInterpolator(emphasized()).start();
    }

    /** 小型强调动效：用于选中标记等明确的状态切换。 */
    void pop(View target) {
        if (!ValueAnimator.areAnimatorsEnabled()) return;
        target.animate().cancel();
        target.setScaleX(0.82f);
        target.setScaleY(0.82f);
        target.animate().scaleX(1f).scaleY(1f)
                .setDuration(220).setInterpolator(new OvershootInterpolator(2.2f)).start();
    }

    TextView text(String value, float sizeSp, int color, boolean medium) {
        TextView view = new TextView(context);
        view.setText(value);
        view.setBreakStrategy(android.text.Layout.BREAK_STRATEGY_SIMPLE);
        view.setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE);
        view.setTextSize(sizeSp);
        view.setTextColor(color);
        view.setIncludeFontPadding(false);
        view.setTypeface(Typeface.create("sans-serif", medium ? Typeface.BOLD : Typeface.NORMAL));
        view.setLineSpacing(dp(2), 1f);
        return view;
    }

    TextView title(String value) {
        TextView view = text(value, 24, onSurface, true);
        if (Build.VERSION.SDK_INT >= 28) view.setAccessibilityHeading(true);
        return view;
    }

    TextView label(String value) {
        return text(value, 12, onSurfaceVariant, true);
    }

    Drawable rounded(int fill, float radiusDp) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(dp(radiusDp));
        return shape;
    }

    Drawable corners(int color, int tl, int tr, int br, int bl) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadii(new float[]{dp(tl), dp(tl), dp(tr), dp(tr),
                dp(br), dp(br), dp(bl), dp(bl)});
        return shape;
    }

    Drawable strokeCorners(int fill, int tl, int tr, int br, int bl, int stroke, float widthDp) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadii(new float[]{dp(tl), dp(tl), dp(tr), dp(tr),
                dp(br), dp(br), dp(bl), dp(bl)});
        shape.setStroke(dp(widthDp), stroke);
        return shape;
    }

    Drawable stroked(int fill, float radiusDp, int stroke, float widthDp) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(dp(radiusDp));
        shape.setStroke(dp(widthDp), stroke);
        return shape;
    }

    Drawable ripple(int fill, float radiusDp, int rippleColor) {
        if (fill == Color.TRANSPARENT) {
            // 无填充的图标和文字按钮也需要有形状的水波纹遮罩。
            return new RippleDrawable(ColorStateList.valueOf(withAlpha(rippleColor, 0.16f)),
                    null, rounded(Color.WHITE, radiusDp));
        }
        return ripple(rounded(fill, radiusDp), rippleColor);
    }

    Drawable ripple(Drawable content, int rippleColor) {
        return new RippleDrawable(ColorStateList.valueOf(withAlpha(rippleColor, 0.16f)),
                content, null);
    }

    TextView button(String label, boolean filled) {
        TextView view = text(label, 15, filled ? onPrimary : onPrimaryContainer, true);
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(dp(48));
        view.setMinimumHeight(dp(48));
        view.setPadding(dp(16), dp(9), dp(16), dp(9));
        view.setClickable(true);
        view.setFocusable(true);
        view.setAccessibilityDelegate(BUTTON);
        focus(view, filled ? onPrimary : primary, 26);
        view.setBackground(filled
                ? ripple(primary, 26, onPrimary)
                : ripple(primaryContainer, 26, onPrimaryContainer));
        pressScale(view, 0.98f);
        return view;
    }

    /** M3 错误色按钮：只用于永久删除等不可撤销操作。 */
    TextView dangerButton(String label) {
        TextView view = text(label, 15, onError, true);
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(dp(48));
        view.setMinimumHeight(dp(48));
        view.setPadding(dp(16), dp(9), dp(16), dp(9));
        view.setClickable(true);
        view.setFocusable(true);
        view.setAccessibilityDelegate(BUTTON);
        focus(view, onError, 26);
        view.setBackground(ripple(error, 26, onError));
        pressScale(view, 0.98f);
        return view;
    }

    TextView textButton(String label) {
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
        pressScale(view, 0.97f);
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
        pressScale(view, 0.94f);
        return view;
    }

    /** 弹层与设置里的分组小标题。 */
    TextView sectionLabel(String value) {
        TextView view = text(value, 13, onSurfaceVariant, true);
        view.setLetterSpacing(0.02f);
        view.setPadding(dp(6), dp(18), 0, dp(8));
        if (Build.VERSION.SDK_INT >= 28) view.setAccessibilityHeading(true);
        return view;
    }

    TextView badge(String label, int background, int foreground) {
        TextView view = text(label, 12, foreground, true);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(9), dp(4), dp(9), dp(4));
        view.setBackground(rounded(background, 9));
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

    static int withAlpha(int color, float alpha) {
        return Color.argb(Math.round(Color.alpha(color) * alpha),
                Color.red(color), Color.green(color), Color.blue(color));
    }

    LinearLayout column() {
        LinearLayout column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        return column;
    }

    boolean largeType() {
        Configuration config = context.getResources().getConfiguration();
        return config.screenWidthDp < 360 || config.screenWidthDp < 325 * config.fontScale
                || config.fontScale >= 1.35f && config.screenWidthDp < 540;
    }

    // 焦点环画在控件内部，列表裁剪和圆角都不会把它遮住。
    void focus(View target, int color, int radius) {
        StateListDrawable ring = new StateListDrawable();
        ring.addState(new int[]{android.R.attr.state_focused},
                stroked(Color.TRANSPARENT, radius, color, 2));
        target.setDefaultFocusHighlightEnabled(false);
        target.setForeground(ring);
    }

    void radio(View view) {
        view.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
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
        int start = active || index == 0 ? 28 : 6;
        int end = active || index == count - 1 ? 28 : 6;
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
                bottom = Math.max(bottom, insets.getInsets(android.view.WindowInsets.Type.ime()).bottom);
            }
            view.setPadding(left + insets.getSystemWindowInsetLeft(), top,
                    right + insets.getSystemWindowInsetRight(), bottom);
            return insets;
        });
        root.requestApplyInsets();
    }
}
