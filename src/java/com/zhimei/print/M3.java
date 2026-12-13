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
import android.os.Build;
import android.animation.ValueAnimator;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 极小的 M3 Expressive 视觉层：颜色角色、圆角、按压/焦点态、字号与间距。
 * 不引第三方 UI 库；所有对比度在 colors.xml 里按 WCAG AA 选过。
 */
final class M3 {
    static final int RADIUS_M = 16;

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
    final int onSurface;
    final int onSurfaceVariant;
    final int outline;
    final int outlineVariant;
    final int primary;
    final int onPrimary;
    final int primaryContainer;
    final int onPrimaryContainer;
    final int secondaryContainer;
    final int onSecondaryContainer;
    final int tertiaryContainer;
    final int onTertiaryContainer;
    final int success;
    final int successContainer;
    final int onSuccessContainer;
    final int warning;
    final int warningContainer;
    final int onWarningContainer;
    final int errorContainer;
    final int onErrorContainer;
    final boolean dark;

    private M3(Context context) {
        this.context = context;
        dark = (context.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        surface = color(R.color.surface);
        surfaceLow = color(R.color.surface_container_low);
        surfaceContainer = color(R.color.surface_container);
        onSurface = color(R.color.on_surface);
        onSurfaceVariant = color(R.color.on_surface_variant);
        outline = color(R.color.outline);
        outlineVariant = color(R.color.outline_variant);
        primary = color(R.color.primary);
        onPrimary = color(R.color.on_primary);
        primaryContainer = color(R.color.primary_container);
        onPrimaryContainer = color(R.color.on_primary_container);
        secondaryContainer = color(R.color.secondary_container);
        onSecondaryContainer = color(R.color.on_secondary_container);
        tertiaryContainer = color(R.color.tertiary_container);
        onTertiaryContainer = color(R.color.on_tertiary_container);
        success = color(R.color.success);
        successContainer = color(R.color.success_container);
        onSuccessContainer = color(R.color.on_success_container);
        warning = color(R.color.warning);
        warningContainer = color(R.color.warning_container);
        onWarningContainer = color(R.color.on_warning_container);
        errorContainer = color(R.color.error_container);
        onErrorContainer = color(R.color.on_error_container);
    }

    static M3 of(Context context) {
        return new M3(context);
    }

    private int color(int id) {
        return context.getColor(id);
    }

    int dp(float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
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
        view.setLineSpacing(dp(3), 1f);
        return view;
    }

    TextView title(String value) {
        TextView view = text(value, 25, onSurface, true);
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

    Drawable stroked(int fill, float radiusDp, int stroke, float widthDp) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(dp(radiusDp));
        shape.setStroke(dp(widthDp), stroke);
        return shape;
    }

    Drawable ripple(int fill, float radiusDp, int rippleColor) {
        return ripple(rounded(fill, radiusDp), rippleColor);
    }

    Drawable ripple(Drawable content, int rippleColor) {
        return new RippleDrawable(ColorStateList.valueOf(withAlpha(rippleColor, 0.16f)),
                content, null);
    }

    TextView button(String label, boolean filled) {
        TextView view = text(label, 15, filled ? onPrimary : onPrimaryContainer, true);
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(dp(52));
        view.setMinimumHeight(dp(52));
        view.setPadding(dp(16), dp(10), dp(16), dp(10));
        view.setClickable(true);
        view.setFocusable(true);
        view.setAccessibilityDelegate(BUTTON);
        view.setBackground(filled
                ? ripple(primary, 26, onPrimary)
                : ripple(primaryContainer, 26, onPrimaryContainer));
        // M3E 的轻微按压反馈；系统关闭动画时完全不动。
        view.setOnTouchListener((target, event) -> {
            if (ValueAnimator.areAnimatorsEnabled()) {
                switch (event.getActionMasked()) {
                    case android.view.MotionEvent.ACTION_DOWN:
                        target.animate().scaleX(0.98f).scaleY(0.98f).setDuration(90).start();
                        break;
                    case android.view.MotionEvent.ACTION_UP:
                    case android.view.MotionEvent.ACTION_CANCEL:
                        target.animate().scaleX(1f).scaleY(1f).setDuration(140).start();
                        break;
                }
            }
            return false;
        });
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
        view.setBackground(ripple(Color.TRANSPARENT, 24, primary));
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
        view.setMinimumWidth(dp(48));
        view.setMinimumHeight(dp(48));
        view.setPadding(dp(12), dp(12), dp(12), dp(12));
        view.setBackground(ripple(Color.TRANSPARENT, 24, onSurface));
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
        return config.fontScale >= 1.35f || config.screenWidthDp < 360;
    }

    void startIcon(TextView button, int resource, int tint) {
        Drawable icon = context.getDrawable(resource).mutate();
        icon.setTint(tint);
        icon.setBounds(0, 0, dp(20), dp(20));
        button.setCompoundDrawablePadding(dp(8));
        button.setCompoundDrawablesRelative(icon, null, null, null);
    }

    void edgeToEdge(Activity activity, View root) {
        Window window = activity.getWindow();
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
            view.setPadding(left + insets.getSystemWindowInsetLeft(), top,
                    right + insets.getSystemWindowInsetRight(), bottom);
            return insets;
        });
        root.requestApplyInsets();
    }
}
