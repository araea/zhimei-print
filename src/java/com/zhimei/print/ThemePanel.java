package com.zhimei.print;

import android.app.Activity;
import android.app.Dialog;
import android.content.res.ColorStateList;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.accessibility.AccessibilityManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.function.IntConsumer;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

/** 全屏外观编辑器。草稿与正在使用的设计 token 不共享，返回或取消均不写入。 */
final class ThemePanel {
    private final Activity activity;
    private final Dialog dialog;
    private final Runnable apply;
    private Appearance draft;
    private Ink ui;
    private ScrollView scroll;
    private FrameLayout root;
    private int controlId;

    ThemePanel(Activity activity, Runnable apply, Runnable onDismiss) {
        this.activity = activity;
        this.apply = apply;
        draft = Appearance.read(activity);
        dialog = new Dialog(activity, R.style.AppTheme);
        dialog.setOnDismissListener(d -> onDismiss.run());
    }

    void show() {
        render();
        dialog.show();
    }

    void dismiss() {
        dialog.dismiss();
    }

    void configurationChanged() {
        if (dialog.isShowing()) render();
    }

    private void render() {
        render(null);
    }

    private void render(View trigger) {
        int offset = scroll == null ? 0 : scroll.getScrollY();
        View focused = dialog.getCurrentFocus();
        boolean explore = trigger != null && activity.getSystemService(AccessibilityManager.class)
                .isTouchExplorationEnabled();
        int restore = explore ? trigger.getId() : focused == null ? View.NO_ID : focused.getId();
        controlId = 0;
        ui = new Ink(activity, draft);
        root = new FrameLayout(activity);
        root.setBackgroundColor(ui.surface);
        LinearLayout page = ui.column();
        FrameLayout.LayoutParams bounds = new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT,
                Gravity.CENTER_HORIZONTAL);
        if (activity.getResources().getConfiguration().screenWidthDp > 600) bounds.width = ui.dp(600);
        root.addView(page, bounds);

        LinearLayout top = ui.row();
        top.setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(6));
        ImageView back = ui.tonalIcon(R.drawable.ic_back, "返回，放弃未应用的更改",
                ui.onSurface, ui.surfaceContainer);
        back.setId(++controlId);
        back.setOnClickListener(v -> dismiss());
        top.addView(back);
        TextView title = ui.heading(ui.serif("主题与阅读", 21, ui.onSurface));
        title.setPadding(ui.dp(12), 0, 0, 0);
        top.addView(title, flex());
        TextView reset = ui.textButton("恢复默认");
        reset.setId(++controlId);
        reset.setOnClickListener(v -> {
            draft = new Appearance();
            render(v);
        });
        top.addView(reset);
        page.addView(top);

        scroll = new ScrollView(activity);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setClipToPadding(false);
        LinearLayout body = ui.column();
        body.setPadding(ui.dp(16), ui.dp(4), ui.dp(16), ui.dp(16));
        scroll.addView(body);
        page.addView(scroll, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f));

        TextView preview = ui.label("纸单预览");
        preview.setPadding(ui.dp(5), ui.dp(4), 0, ui.dp(9));
        body.addView(preview);
        PaperSlipView sample = new PaperSlipView(ui, null, null, null, null);
        sample.preview();
        body.addView(sample, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        heading(body, "外观");
        segments(body, Appearance.MODES, draft.mode, choice -> draft.mode = choice);
        heading(body, "配色");
        LinearLayout swatches = ui.row();
        for (Appearance.Palette p : Appearance.Palette.values()) {
            boolean selected = draft.palette == p;
            LinearLayout tile = ui.column();
            tile.setId(++controlId);
            tile.setGravity(Gravity.CENTER);
            tile.setPadding(0, ui.dp(12), 0, ui.dp(10));
            tile.setBackground(ui.ripple(selected
                    ? ui.stroked(ui.primaryContainer, 20, ui.primary, 2)
                    : ui.stroked(ui.surfaceLow, 20, ui.outlineVariant, 1f), ui.primary));
            tile.setContentDescription(p.label);
            tile.setFocusable(true);
            tile.setSelected(selected);
            ui.radio(tile);
            ui.focus(tile, ui.onSurface, 16);
            tile.setOnClickListener(v -> {
                if (selected) return;
                v.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
                draft.palette = p;
                render(v);
            });
            ImageView color = new ImageView(ui.context);
            color.setBackground(ui.rounded(ui.context.getColor(p.primary), selected ? 12 : 20));
            color.setScaleType(ImageView.ScaleType.CENTER);
            if (selected) {
                color.setImageResource(R.drawable.ic_check);
                color.setImageTintList(ColorStateList.valueOf(ui.onPrimary));
            }
            tile.addView(color, new LinearLayout.LayoutParams(ui.dp(40), ui.dp(40)));
            TextView name = ui.text(p.label, 14, selected ? ui.onPrimaryContainer : ui.onSurface, true);
            name.setGravity(Gravity.CENTER);
            name.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            name.setPadding(0, ui.dp(7), 0, 0);
            tile.addView(name);
            LinearLayout.LayoutParams cell = flex();
            cell.height = MATCH_PARENT;
            if (swatches.getChildCount() > 0) cell.setMarginStart(ui.dp(6));
            swatches.addView(tile, cell);
        }
        body.addView(swatches);

        heading(body, "列表密度");
        segments(body, Appearance.DENSITIES, draft.density, choice -> draft.density = choice);
        TextView note = ui.text(switch (draft.density) {
            case 0 -> "收起纸单摘要，只留标题与单号，同屏更多。";
            case 2 -> "放大单号与摘要，增加行间留白。";
            default -> "保留单号与摘要，便于逐份核对。";
        }, 13, ui.onSurfaceVariant, false);
        note.setPadding(ui.dp(6), ui.dp(9), ui.dp(6), ui.dp(14));
        body.addView(note);
        toggle(body, "加粗单号末 4 位", null, draft.highlight, checked -> draft.highlight = checked);
        toggle(body, "增强文字与选择框对比度", null, draft.contrast, checked -> draft.contrast = checked);

        heading(body, "岁末新岁");
        Festival.Info live = Festival.at(System.currentTimeMillis());
        String seasonNote = draft.festival
                ? (live.active() ? "当前生效：" + live.tag + "。报头吉签、纸面梅枝与完成页彩屑低调用色，不挡阅读。"
                : "12 月 20 日至次年 1 月 10 日自动点亮报头吉签、纸面梅枝与完成页墨金彩屑。")
                : "已关闭：不显示任何岁末 / 新岁装饰。";
        toggle(body, "新岁氛围装饰", seasonNote, draft.festival, checked -> draft.festival = checked);

        TextView footerNote = ui.text("修改只影响本机；应用后保留当前列表、查找词与勾选。",
                12, ui.onSurfaceVariant, false);
        footerNote.setGravity(Gravity.CENTER);
        footerNote.setPadding(ui.dp(6), ui.dp(4), ui.dp(6), 0);
        body.addView(footerNote);
        TextView save = ui.button("应用设置", true);
        save.setOnClickListener(v -> {
            draft.save(activity);
            dismiss();
            apply.run();
        });
        LinearLayout.LayoutParams footer = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        footer.setMargins(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(14));
        page.addView(save, footer);

        dialog.setContentView(root);
        Window window = dialog.getWindow();
        window.setLayout(MATCH_PARENT, MATCH_PARENT);
        window.setBackgroundDrawableResource(android.R.color.transparent);
        window.setWindowAnimations(R.style.PanelAnimation);
        ui.edgeToEdge(window, root);
        final View next = restore == View.NO_ID ? null : root.findViewById(restore);
        scroll.post(() -> {
            scroll.scrollTo(0, offset);
            if (next != null) {
                if (explore) next.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null);
                else next.requestFocus();
            }
        });
        if (dialog.isShowing()) root.announceForAccessibility(draft.summary()
                + (draft.highlight ? "，加粗单号末四位" : "，单号正常字重")
                + (draft.contrast ? "，增强对比度" : "，标准对比度")
                + (draft.festival ? "，新岁装饰开启" : "，新岁装饰关闭"));
    }

    private void toggle(LinearLayout body, String label, String support, boolean active,
                        java.util.function.Consumer<Boolean> change) {
        LinearLayout card = ui.column();
        card.setBackground(ui.ripple(ui.surfaceLow, 18, ui.primary));
        CheckBox box = new CheckBox(ui.context);
        box.setId(++controlId);
        box.setText(label);
        box.setTextColor(ui.onSurface);
        box.setTextSize(15);
        box.setButtonTintList(ColorStateList.valueOf(ui.primary));
        box.setPadding(ui.dp(12), ui.dp(8), ui.dp(10), support == null ? ui.dp(8) : ui.dp(2));
        box.setMinHeight(ui.dp(52));
        ui.focus(box, ui.primary, 18);
        box.setChecked(active);
        box.setOnCheckedChangeListener((v, checked) -> {
            change.accept(checked);
            render(v);
        });
        card.addView(box, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        if (support != null) {
            TextView note = ui.text(support, 12.5f, ui.onSurfaceVariant, false);
            note.setLineSpacing(ui.dp(2), 1f);
            note.setPadding(ui.dp(48), 0, ui.dp(14), ui.dp(10));
            card.addView(note, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        }
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        params.bottomMargin = ui.dp(4);
        body.addView(card, params);
    }

    private void heading(LinearLayout body, String label) {
        TextView title = ui.heading(ui.serif(label, 16, ui.onSurface));
        title.setPadding(ui.dp(5), ui.dp(20), 0, ui.dp(9));
        body.addView(title);
    }

    private void segments(LinearLayout body, String[] labels, int active, IntConsumer change) {
        LinearLayout row = ui.row();
        for (int i = 0; i < labels.length; i++) {
            int index = i;
            TextView option = ui.textButton(labels[i]);
            option.setId(++controlId);
            option.setPadding(ui.dp(3), ui.dp(6), ui.dp(3), ui.dp(6));
            ui.radio(option);
            ui.segment(option, i, labels.length, i == active);
            option.setOnClickListener(v -> {
                if (index == active) return;
                change.accept(index);
                render(v);
            });
            LinearLayout.LayoutParams cell = flex();
            cell.height = MATCH_PARENT;
            if (i > 0) cell.setMarginStart(ui.dp(3));
            row.addView(option, cell);
        }
        body.addView(row);
    }

    private static LinearLayout.LayoutParams flex() {
        return new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f);
    }
}
