package com.zhimei.print;

import android.graphics.drawable.Drawable;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

/** M3 Expressive 提示卡：图标、主副文案与可选动作，用于打印包、待核对任务和权限提示。 */
final class Banner extends LinearLayout {
    private final M3 ui;
    private final TextView title;
    private final TextView body;
    private final TextView action;
    private final ImageView chevron;

    Banner(M3 ui, int iconResource, int container, int onContainer) {
        super(ui.context);
        this.ui = ui;
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        setMinimumHeight(ui.dp(56));
        setPadding(ui.dp(12), ui.dp(9), ui.dp(10), ui.dp(9));
        setBackground(ui.ripple(ui.rounded(container, 20), onContainer));

        ImageView icon = new ImageView(ui.context);
        icon.setImageResource(iconResource);
        icon.setImageTintList(android.content.res.ColorStateList.valueOf(onContainer));
        icon.setScaleType(ImageView.ScaleType.CENTER);
        icon.setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8));
        icon.setBackground(ui.rounded(M3.withAlpha(onContainer, 0.13f), 12));
        icon.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        LayoutParams iconParams = new LayoutParams(ui.dp(36), ui.dp(36));
        addView(icon, iconParams);

        LinearLayout text = ui.column();
        text.setPadding(ui.dp(11), 0, ui.dp(6), 0);
        title = ui.text("", 14, onContainer, true);
        title.setMaxLines(3);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        body = ui.text("", 12, onContainer, false);
        body.setPadding(0, ui.dp(2), 0, 0);
        body.setMaxLines(2);
        body.setEllipsize(android.text.TextUtils.TruncateAt.END);
        body.setVisibility(GONE);
        text.addView(title);
        text.addView(body);
        addView(text, new LayoutParams(0, WRAP_CONTENT, 1f));

        action = ui.textButton("");
        action.setTextColor(onContainer);
        action.setTextSize(13);
        action.setMinWidth(0);
        action.setMinimumWidth(0);
        action.setPadding(ui.dp(10), ui.dp(6), ui.dp(10), ui.dp(6));
        action.setVisibility(GONE);
        addView(action, new LayoutParams(WRAP_CONTENT, WRAP_CONTENT));

        chevron = new ImageView(ui.context);
        Drawable arrow = ui.iconDrawable(R.drawable.ic_next, onContainer);
        chevron.setImageDrawable(arrow);
        chevron.setScaleType(ImageView.ScaleType.CENTER);
        chevron.setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8));
        chevron.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        chevron.setVisibility(GONE);
        addView(chevron, new LayoutParams(ui.dp(36), ui.dp(36)));
    }

    Banner bind(String heading, String supporting) {
        title.setText(heading == null ? "" : heading);
        boolean hasBody = supporting != null && !supporting.isEmpty();
        body.setText(hasBody ? supporting : "");
        body.setVisibility(hasBody ? VISIBLE : GONE);
        setContentDescription((heading == null ? "" : heading)
                + (hasBody ? "，" + supporting : ""));
        return this;
    }

    Banner action(String label, OnClickListener listener) {
        action(label);
        action.setOnClickListener(listener);
        return this;
    }

    Banner actionLabel(String label) {
        action(label);
        return this;
    }

    private void action(String label) {
        boolean show = label != null && !label.isEmpty();
        action.setVisibility(show ? VISIBLE : GONE);
        action.setText(show ? label : "");
    }

    Banner chevron(boolean show) {
        chevron.setVisibility(show ? VISIBLE : GONE);
        return this;
    }

    Banner clickable(OnClickListener listener, float pressScale) {
        setClickable(listener != null);
        setFocusable(listener != null);
        setOnClickListener(listener);
        if (listener != null) {
            ui.pressScale(this, pressScale);
            ui.focus(this, ui.primary, 18);
        }
        return this;
    }

    /** 一行内同时出现两个提示时，去掉多余的 bottomMargin 由外层容器统一安排。 */
    @Override
    public void setVisibility(int visibility) {
        super.setVisibility(visibility);
    }
}
