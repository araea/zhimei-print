package com.zhimei.print;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.function.IntSupplier;

/**
 * 墨条提示：替代系统 Toast 的应用内轻提示，浮在底栏上方，可带一个动作（例如「撤销」）。
 * 同一时刻只显示一条；新消息替换旧消息；动作可点击，自动消失后可再次触发。
 */
final class Notice {
    private final Ink ui;
    private final FrameLayout root;
    private final LinearLayout bar;
    private final TextView text;
    private final TextView action;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable autoHide = this::dismiss;
    private IntSupplier liftPx = () -> 0;
    private Runnable pendingAction;
    private boolean showing;
    private int appliedBottomMargin = -1;
    private boolean watching;
    private final android.view.ViewTreeObserver.OnPreDrawListener liftWatcher =
            new android.view.ViewTreeObserver.OnPreDrawListener() {
                @Override
                public boolean onPreDraw() {
                    if (showing) syncLift();
                    return true;
                }
            };

    Notice(Activity activity, Ink ui, FrameLayout root) {
        this.ui = ui;
        this.root = root;
        bar = new LinearLayout(ui.context);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setMinimumHeight(ui.dp(48));
        bar.setPadding(ui.dp(16), ui.dp(8), ui.dp(8), ui.dp(8));
        bar.setElevation(ui.dp(8));
        bar.setBackground(ui.rounded(barFill(), 18));
        bar.setVisibility(View.GONE);
        bar.setClickable(true);
        text = ui.text("", 13.5f, barInk(), false);
        text.setMaxLines(3);
        text.setLineSpacing(ui.dp(2), 1f);
        bar.addView(text, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        action = ui.textButton("");
        action.setTextSize(13.5f);
        action.setPadding(ui.dp(12), ui.dp(6), ui.dp(10), ui.dp(6));
        action.setBackground(ui.ripple(0, 16, actionInk()));
        action.setTextColor(actionInk());
        ui.focus(action, actionInk(), 16);
        action.setVisibility(View.GONE);
        action.setOnClickListener(v -> {
            Runnable run = pendingAction;
            pendingAction = null;
            dismiss();
            if (run != null) run.run();
        });
        bar.addView(action, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    private int barFill() {
        return ui.dark ? ui.surfaceContainerHighest : ui.primary;
    }

    private int barInk() {
        return ui.dark ? ui.onSurface : ui.onPrimary;
    }

    private int actionInk() {
        return ui.dark ? ui.tertiary : ui.tertiaryContainer;
    }

    void setLiftSource(IntSupplier source) {
        liftPx = source == null ? () -> 0 : source;
    }

    void show(String message, String actionLabel, Runnable onAction) {
        if (message == null || message.isEmpty()) return;
        handler.removeCallbacks(autoHide);
        text.setText(message);
        pendingAction = onAction;
        boolean hasAction = actionLabel != null && !actionLabel.isEmpty() && onAction != null;
        action.setVisibility(hasAction ? View.VISIBLE : View.GONE);
        if (hasAction) action.setText(actionLabel);
        bar.setContentDescription(message);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        int side = ui.dp(14);
        lp.setMargins(side, 0, side, liftPx.getAsInt() + ui.dp(12));
        appliedBottomMargin = lp.bottomMargin;
        if (bar.getParent() == null) root.addView(bar, lp);
        else {
            if (bar.getLayoutParams() instanceof FrameLayout.LayoutParams) {
                ((FrameLayout.LayoutParams) bar.getLayoutParams()).bottomMargin = lp.bottomMargin;
                bar.setLayoutParams(bar.getLayoutParams());
            }
        }
        if (!watching) {
            watching = true;
            bar.getViewTreeObserver().addOnPreDrawListener(liftWatcher);
        }
        // 让文字宽度自适应，但不超过屏幕宽度。
        int maxWidth = root.getWidth() > 0 ? root.getWidth() - ui.dp(28)
                : ui.context.getResources().getDisplayMetrics().widthPixels - ui.dp(28);
        text.setMaxWidth(maxWidth - ui.dp(40));
        bar.setVisibility(View.VISIBLE);
        boolean wasShowing = showing;
        showing = true;
        Motion.reveal(bar, wasShowing ? ui.dp(6) : ui.dp(18));
        handler.postDelayed(autoHide, hasAction ? 5200 : 2800);
    }

    /** 底栏在这一帧之后才显示/收起时，墨条在绘制前自动抬到它上方。 */
    private void syncLift() {
        if (bar.getParent() == null) return;
        if (!(bar.getLayoutParams() instanceof FrameLayout.LayoutParams params)) return;
        int target = liftPx.getAsInt() + ui.dp(12);
        if (target == appliedBottomMargin && params.bottomMargin == target) return;
        appliedBottomMargin = target;
        if (params.bottomMargin != target) {
            params.bottomMargin = target;
            bar.setLayoutParams(params);
        }
    }

    void dismiss() {
        handler.removeCallbacks(autoHide);
        if (!showing && bar.getVisibility() != View.VISIBLE) return;
        showing = false;
        pendingAction = null;
        bar.animate().cancel();
        bar.animate().alpha(0f).translationY(ui.dp(10))
                .setDuration(170).setInterpolator(Motion.ACCELERATE)
                .withEndAction(() -> {
                    if (!showing) bar.setVisibility(View.GONE);
                }).start();
    }
}
