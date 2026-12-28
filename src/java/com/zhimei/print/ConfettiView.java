package com.zhimei.print;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;
import android.view.animation.LinearInterpolator;

import java.util.Random;

/**
 * 完成页的墨金彩屑：岁末/新岁进入完成页时，从报头下方散落数十枚纸屑与金点。
 * 只在系统允许动画时播放一次；纯装饰、不拦截触摸、可随时被回收。
 */
final class ConfettiView extends View {
    private static final int COUNT = 38;
    private final Ink ui;
    private final float density;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final android.graphics.Path starPath = new android.graphics.Path();
    private final float[] originX = new float[COUNT];
    private final float[] originY = new float[COUNT];
    private final float[] velX = new float[COUNT];
    private final float[] velY = new float[COUNT];
    private final float[] rot0 = new float[COUNT];
    private final float[] vrot = new float[COUNT];
    private final float[] size = new float[COUNT];
    private final int[] color = new int[COUNT];
    private final byte[] shape = new byte[COUNT];
    private final float[] delay = new float[COUNT];
    private final Random random = new Random();
    private ValueAnimator animator;
    private boolean active;
    private float progress;

    ConfettiView(Ink ui) {
        super(ui.context);
        this.ui = ui;
        density = getResources().getDisplayMetrics().density;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setClickable(false);
        setFocusable(false);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec),
                MeasureSpec.getSize(heightMeasureSpec));
    }

    void burst() {
        if (!ValueAnimator.areAnimatorsEnabled() || !isAttachedToWindow()) return;
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) {
            w = getResources().getDisplayMetrics().widthPixels;
            h = getResources().getDisplayMetrics().heightPixels;
        }
        int[] palette = {ui.gold, ui.tertiary, ui.secondary, ui.gold, ui.tertiary};
        for (int i = 0; i < COUNT; i++) {
            originX[i] = w * (0.12f + random.nextFloat() * 0.76f);
            originY[i] = h * (0.04f + random.nextFloat() * 0.10f);
            velX[i] = (random.nextFloat() - 0.5f) * w * 0.34f;
            velY[i] = -(h * 0.05f + random.nextFloat() * h * 0.12f);
            rot0[i] = random.nextFloat() * 360f;
            vrot[i] = (random.nextFloat() - 0.5f) * 520f;
            size[i] = (3.4f + random.nextFloat() * 4.6f) * density;
            color[i] = palette[random.nextInt(palette.length)];
            shape[i] = (byte) random.nextInt(3);
            delay[i] = random.nextFloat() * 0.16f;
        }
        if (animator != null) animator.cancel();
        active = true;
        progress = 0f;
        animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(1500);
        animator.setInterpolator(new LinearInterpolator());
        animator.addUpdateListener(a -> {
            progress = (float) a.getAnimatedValue();
            invalidate();
        });
        animator.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(android.animation.Animator animation) {
                active = false;
                invalidate();
            }
        });
        animator.start();
    }

    @Override
    protected void onDetachedFromWindow() {
        if (animator != null) {
            animator.cancel();
            animator = null;
        }
        active = false;
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (!active) return;
        float w = getWidth();
        float h = getHeight();
        float total = 0.9f; // 物理时间归一化：progress*1.5s → 以 0.9s 为衰减基准
        for (int i = 0; i < COUNT; i++) {
            float t = progress * 1.5f - delay[i];
            if (t <= 0f) continue;
            float alpha = Math.max(0f, Math.min(1f, (1f - progress) / 0.35f));
            if (alpha <= 0f) continue;
            float x = originX[i] + velX[i] * t * 0.75f;
            float y = originY[i] + velY[i] * t + 0.5f * h * 0.62f * t * t / total;
            if (y > h + size[i]) continue;
            paint.setColor(Ink.withAlpha(color[i], 0.86f * alpha));
            canvas.save();
            canvas.translate(x, y);
            canvas.rotate(rot0[i] + vrot[i] * t);
            float s = size[i];
            if (shape[i] == 0) {
                canvas.drawCircle(0, 0, s * 0.42f, paint);
            } else if (shape[i] == 1) {
                canvas.drawRoundRect(-s, -s * 0.42f, s, s * 0.42f, s * 0.2f, s * 0.2f, paint);
            } else {
                // 四角星纸屑
                float r = s * 0.8f;
                paint.setStyle(Paint.Style.FILL);
                starPath.reset();
                for (int k = 0; k < 8; k++) {
                    double angle = Math.PI / 4 * k;
                    float radius = (k & 1) == 0 ? r : r * 0.28f;
                    float px = (float) Math.cos(angle) * radius;
                    float py = (float) Math.sin(angle) * radius;
                    if (k == 0) starPath.moveTo(px, py);
                    else starPath.lineTo(px, py);
                }
                starPath.close();
                canvas.drawPath(starPath, paint);
            }
            canvas.restore();
        }
    }
}
