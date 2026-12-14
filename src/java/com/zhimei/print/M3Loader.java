package com.zhimei.print;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;
import android.view.animation.LinearInterpolator;

/**
 * M3 Expressive 风格的形变加载指示器：圆形与多瓣柔和星形之间连续呼吸并旋转。
 *
 * <p>只在可见时运行；系统关闭动画或减少动态效果时不启动动画，仍显示一个静止形状。</p>
 */
final class M3Loader extends View {
    private static final int STEPS = 96;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private ValueAnimator animator;
    private float phase = 0.18f;

    M3Loader(Context context, int color) {
        super(context);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(color);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void setLoaderColor(int color) {
        if (paint.getColor() == color) return;
        paint.setColor(color);
        invalidate();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        sync();
    }

    @Override
    protected void onDetachedFromWindow() {
        stop();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        sync();
    }

    @Override
    public void setVisibility(int visibility) {
        super.setVisibility(visibility);
        sync();
    }

    private void sync() {
        if (isAttachedToWindow() && isShown() && getVisibility() == VISIBLE) start();
        else stop();
    }

    private void start() {
        if (animator != null && animator.isRunning()) return;
        if (!ValueAnimator.areAnimatorsEnabled()) {
            phase = 0.3f;
            invalidate();
            return;
        }
        animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(1150L);
        animator.setRepeatCount(ValueAnimator.INFINITE);
        animator.setInterpolator(new LinearInterpolator());
        animator.addUpdateListener(animation -> {
            phase = (float) animation.getAnimatedValue();
            invalidate();
        });
        animator.start();
    }

    private void stop() {
        if (animator != null) {
            animator.cancel();
            animator = null;
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float width = getWidth();
        float height = getHeight();
        if (width <= 0 || height <= 0) return;
        float cx = width / 2f;
        float cy = height / 2f;
        float radius = Math.min(width, height) * 0.36f;
        double turn = phase * Math.PI * 2d;
        float morph = (float) ((Math.sin(turn) + 1d) / 2d);
        float amplitude = 0.035f + 0.145f * morph;
        float rotation = (float) (turn * 0.55d);
        float lobes = 8f;
        path.reset();
        for (int i = 0; i <= STEPS; i++) {
            double angle = rotation + (Math.PI * 2d * i / STEPS);
            float r = radius * (1f - amplitude + amplitude
                    * (float) Math.cos(lobes * angle));
            float x = cx + (float) Math.cos(angle) * r;
            float y = cy + (float) Math.sin(angle) * r;
            if (i == 0) path.moveTo(x, y);
            else path.lineTo(x, y);
        }
        path.close();
        canvas.drawPath(path, paint);
    }
}
