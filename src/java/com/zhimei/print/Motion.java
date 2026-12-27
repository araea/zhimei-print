package com.zhimei.print;

import android.animation.ValueAnimator;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;

/**
 * 5.0 动效 token：Material 3 Expressive 的弹簧物理（阻尼比 + 刚度）与本机缓动曲线。
 *
 * <p>弹簧用解析解直接求值，不需要外部依赖；空间类（位移、缩放）允许轻微回弹，
 * 效果类（颜色、透明度）临界阻尼不过冲。所有动效在系统关闭动画时自动归零。</p>
 */
final class Motion {
    private Motion() {}

    /** 阻尼比 ζ 与刚度 k 的解析弹簧；duration 取包络衰减到 2% 的时间。 */
    static final class Spring implements Interpolator {
        final float damping;
        final float stiffness;
        final double omega;
        final double omegaD;
        final double duration;
        private final double end;

        Spring(float damping, float stiffness) {
            this.damping = damping;
            this.stiffness = stiffness;
            omega = Math.sqrt(stiffness);
            omegaD = damping < 1f ? omega * Math.sqrt(1.0 - damping * damping) : 0.0;
            duration = 4.0 / (damping * omega);
            end = raw(1.0);
        }

        private double raw(double t) {
            double time = t * duration;
            if (damping >= 1f) {
                double e = Math.exp(-omega * time);
                return 1.0 - e * (1.0 + omega * time);
            }
            double e = Math.exp(-damping * omega * time);
            return 1.0 - e * (Math.cos(omegaD * time)
                    + (damping * omega / omegaD) * Math.sin(omegaD * time));
        }

        @Override
        public float getInterpolation(float input) {
            if (input <= 0f) return 0f;
            if (input >= 1f) return 1f;
            return (float) (raw(input) / end);
        }

        int durationMs() {
            return Math.max(80, (int) Math.round(duration * 1000.0));
        }
    }

    /** Material 3 Expressive 空间弹簧：快速 / 默认 / 慢速（允许轻微过冲）。 */
    static final Spring SPATIAL_FAST = new Spring(0.60f, 800f);
    static final Spring SPATIAL_DEFAULT = new Spring(0.80f, 380f);
    static final Spring SPATIAL_SLOW = new Spring(0.80f, 200f);
    /** Material 3 Expressive 效果弹簧：临界阻尼，只用于透明度与颜色。 */
    static final Spring EFFECTS_FAST = new Spring(1.0f, 3800f);
    static final Spring EFFECTS_DEFAULT = new Spring(1.0f, 1600f);
    static final Spring EFFECTS_SLOW = new Spring(1.0f, 800f);

    /** 标准强调缓动，用于整页/整块进入与结束。 */
    static final Interpolator EMPHASIZED = new PathInterpolator(0.2f, 0f, 0f, 1f);
    static final Interpolator DECELERATE = new PathInterpolator(0f, 0f, 0f, 1f);
    static final Interpolator ACCELERATE = new PathInterpolator(0.3f, 0f, 1f, 1f);

    static int ms(Spring spring) {
        return spring.durationMs();
    }

    /** 轻微按压缩放：按下立即收紧，松手用空间弹簧回弹；不拦截点击。 */
    static void pressScale(View target, float scale) {
        if (target == null) return;
        target.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View view, MotionEvent event) {
                if (!ValueAnimator.areAnimatorsEnabled()) return false;
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        view.animate().cancel();
                        view.animate().scaleX(scale).scaleY(scale)
                                .setDuration(90).setInterpolator(DECELERATE).start();
                        break;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        view.animate().cancel();
                        view.animate().scaleX(1f).scaleY(1f)
                                .setDuration(SPATIAL_FAST.durationMs())
                                .setInterpolator(SPATIAL_FAST).start();
                        break;
                    default:
                        break;
                }
                return false;
            }
        });
    }

    /** 选中标记等明确状态切换：先压后弹。 */
    static void pop(View target) {
        if (target == null || !ValueAnimator.areAnimatorsEnabled()) return;
        target.animate().cancel();
        target.setScaleX(0.80f);
        target.setScaleY(0.80f);
        target.animate().scaleX(1f).scaleY(1f)
                .setDuration(SPATIAL_FAST.durationMs())
                .setInterpolator(SPATIAL_FAST).start();
    }

    /** 整块内容进入：轻微上浮 + 淡入。 */
    static void enter(View target, int riseDp) {
        if (target == null) return;
        if (!ValueAnimator.areAnimatorsEnabled() || !target.isAttachedToWindow()) {
            target.setAlpha(1f);
            target.setTranslationY(0f);
            return;
        }
        target.animate().cancel();
        target.setAlpha(0f);
        target.setTranslationY(riseDp);
        target.animate().alpha(1f).translationY(0f)
                .setDuration(300).setInterpolator(EMPHASIZED).start();
    }

    static void reveal(View target, int riseDp) {
        if (target == null || target.getVisibility() != View.VISIBLE) return;
        if (!ValueAnimator.areAnimatorsEnabled() || !target.isAttachedToWindow()) {
            target.setAlpha(1f);
            target.setTranslationY(0f);
            return;
        }
        target.animate().cancel();
        target.setAlpha(0f);
        target.setTranslationY(riseDp);
        target.animate().alpha(1f).translationY(0f)
                .setDuration(240).setInterpolator(EMPHASIZED).start();
    }

    /** 弹层/底栏收起后的复位。 */
    static void settle(View target) {
        if (target == null) return;
        target.animate().cancel();
        target.setAlpha(1f);
        target.setTranslationY(0f);
    }
}
