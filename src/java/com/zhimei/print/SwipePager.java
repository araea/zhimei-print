package com.zhimei.print;

import android.content.Context;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.OverScroller;

/**
 * 轻量双页横向 Pager：跟手拖动、边缘阻尼、速度判定、弹簧回弹，不依赖 AndroidX。
 *
 * <p>只有位于搜索输入框里的横向手势会被让给输入框；纵向滚动在移动初期即胜出，
 * 不会等横向判定而拖慢列表。所有布局都只移动父容器 scrollX，绘制阶段不创建对象。</p>
 */
final class SwipePager extends ViewGroup {
    interface Listener {
        void onPageScrolled(float progress);

        void onPageSelected(int index);

        /** 按下时询问该位置是否允许开始横向翻页（屏幕坐标）。 */
        boolean canStartSwipe(float rawX, float rawY);
    }

    private static final int INVALID_POINTER = -1;
    private static final float EDGE_RESISTANCE = 0.30f;
    private static final float COMMIT_FRACTION = 0.30f;

    private final OverScroller scroller;
    private final int touchSlop;
    private final int minimumFling;
    private final int maximumFling;
    private final int flingCommit;
    private Listener listener;

    private float visualPos;
    private float dragStartVisual;
    private float dragStartX;
    private float downX;
    private float downY;
    private int originPage;
    private int targetPage;
    private int activePointer = INVALID_POINTER;
    private boolean swipeAllowed;
    private boolean dragging;
    private boolean scrolling;
    private boolean layoutReady;
    private boolean thresholdTick;
    private int pendingPage;
    private boolean hasPending;
    private VelocityTracker velocity;

    SwipePager(Context context) {
        super(context);
        scroller = new OverScroller(context);
        ViewConfiguration config = ViewConfiguration.get(context);
        touchSlop = config.getScaledTouchSlop();
        minimumFling = config.getScaledMinimumFlingVelocity();
        maximumFling = config.getScaledMaximumFlingVelocity();
        flingCommit = Math.max(minimumFling * 6, 320);
        setClipChildren(true);
        setMotionEventSplittingEnabled(false);
    }

    void setListener(Listener listener) {
        this.listener = listener;
    }

    int getPageCount() {
        return getChildCount();
    }

    float getProgress() {
        int width = getWidth();
        if (width <= 0) return pendingPage;
        return Math.max(0f, Math.min(getPageCount() - 1f, visualPos / width));
    }

    int getCurrentPage() {
        int width = getWidth();
        if (width <= 0) return pendingPage;
        return Math.max(0, Math.min(getPageCount() - 1, Math.round(visualPos / width)));
    }

    boolean isDragging() {
        return dragging;
    }

    boolean isScrolling() {
        return scrolling;
    }

    void setCurrentItem(int index, boolean smooth, int durationMs) {
        int count = getPageCount();
        if (count == 0) return;
        index = Math.max(0, Math.min(count - 1, index));
        if (!layoutReady || getWidth() <= 0) {
            pendingPage = index;
            hasPending = true;
            visualPos = 0f;
            return;
        }
        hasPending = false;
        scroller.abortAnimation();
        scrolling = false;
        float target = index * (float) getWidth();
        if (!smooth) {
            visualPos = target;
            targetPage = index;
            applyVisual(visualPos, true);
            if (listener != null) {
                listener.onPageScrolled(getProgress());
                listener.onPageSelected(index);
            }
            return;
        }
        if (Math.abs(visualPos - target) < 0.5f) {
            visualPos = target;
            targetPage = index;
            applyVisual(visualPos, true);
            if (listener != null) {
                listener.onPageScrolled(getProgress());
                listener.onPageSelected(index);
            }
            return;
        }
        startScrollTo(index, durationMs > 0 ? durationMs : 280);
    }

    private void startScrollTo(int index, int durationMs) {
        int width = getWidth();
        if (width <= 0) return;
        index = Math.max(0, Math.min(getPageCount() - 1, index));
        targetPage = index;
        int start = Math.round(visualPos);
        int end = index * width;
        if (Math.abs(end - start) < 1) {
            visualPos = end;
            scrolling = false;
            applyVisual(end, true);
            if (listener != null) {
                listener.onPageScrolled(getProgress());
                listener.onPageSelected(index);
            }
            return;
        }
        float distance = Math.min(1f, Math.abs(end - visualPos) / (float) width);
        int duration = Math.max(140, Math.min(durationMs, (int) (durationMs * (0.55f + 0.45f * distance))));
        scrolling = true;
        scroller.startScroll(start, 0, end - start, 0, duration);
        postInvalidateOnAnimation();
    }

    private void applyVisual(float pixel, boolean notify) {
        scrollTo(Math.round(pixel), 0);
        if (notify && listener != null && getWidth() > 0) {
            listener.onPageScrolled(getProgress());
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = MeasureSpec.getSize(widthMeasureSpec);
        int height = MeasureSpec.getSize(heightMeasureSpec);
        int childWidth = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY);
        int childHeight = MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY);
        for (int i = 0; i < getChildCount(); i++) {
            getChildAt(i).measure(childWidth, childHeight);
        }
        setMeasuredDimension(width, height);
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        int width = right - left;
        int height = bottom - top;
        for (int i = 0; i < getChildCount(); i++) {
            getChildAt(i).layout(i * width, 0, (i + 1) * width, height);
        }
        if (width <= 0) return;
        if (!layoutReady) {
            layoutReady = true;
            visualPos = (hasPending ? pendingPage : Math.round(visualPos / Math.max(1, width))) * (float) width;
            targetPage = hasPending ? pendingPage : 0;
            hasPending = false;
            applyVisual(visualPos, true);
        } else if (scrolling) {
            // 宽度变化时重新对齐当前目标页。
            visualPos = targetPage * (float) width;
            scroller.abortAnimation();
            scrolling = false;
            applyVisual(visualPos, true);
        } else {
            applyVisual(visualPos, false);
        }
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        if (getPageCount() < 2 || !isEnabled()) return false;
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            resetGesture();
            downX = ev.getX();
            downY = ev.getY();
            activePointer = ev.getPointerId(0);
            swipeAllowed = listener == null || listener.canStartSwipe(ev.getRawX(), ev.getRawY());
            if (!swipeAllowed) return false;
            boolean settling = scrolling;
            velocity = VelocityTracker.obtain();
            velocity.addMovement(ev);
            originPage = getCurrentPage();
            // 滑动结算中的轻点不会误触列表；继续按住拖动仍可接管。
            return settling;
        }
        if (activePointer == INVALID_POINTER || !swipeAllowed) return false;
        if (action == MotionEvent.ACTION_POINTER_DOWN) {
            swipeAllowed = false;
            return false;
        }
        if (action == MotionEvent.ACTION_MOVE) {
            if (velocity != null) velocity.addMovement(ev);
            int pointer = ev.findPointerIndex(activePointer);
            if (pointer < 0) return false;
            float x = ev.getX(pointer);
            float y = ev.getY(pointer);
            float dx = x - downX;
            float dy = y - downY;
            if (Math.abs(dy) > touchSlop && Math.abs(dy) > Math.abs(dx) * 0.85f) {
                // 纵向滚动胜出，本次手势不再翻页。
                swipeAllowed = false;
                releaseVelocity();
                return false;
            }
            if (Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy) * 1.25f) {
                beginDrag(x);
                return true;
            }
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            activePointer = INVALID_POINTER;
            releaseVelocity();
        }
        return false;
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (!swipeAllowed || getPageCount() < 2) return false;
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            if (!dragging) {
                resetGesture();
                downX = ev.getX();
                downY = ev.getY();
                activePointer = ev.getPointerId(0);
                swipeAllowed = listener == null || listener.canStartSwipe(ev.getRawX(), ev.getRawY());
                velocity = VelocityTracker.obtain();
                velocity.addMovement(ev);
                originPage = getCurrentPage();
            }
            return true;
        }
        if (action == MotionEvent.ACTION_POINTER_DOWN) {
            if (dragging) finishDrag(true, 0f);
            return false;
        }
        if (velocity != null) velocity.addMovement(ev);
        if (action == MotionEvent.ACTION_MOVE) {
            int pointer = ev.findPointerIndex(activePointer);
            if (pointer < 0) return dragging;
            float x = ev.getX(pointer);
            float y = ev.getY(pointer);
            if (!dragging) {
                float dx = x - downX;
                float dy = y - downY;
                if (Math.abs(dy) > touchSlop && Math.abs(dy) > Math.abs(dx) * 0.85f) {
                    swipeAllowed = false;
                    releaseVelocity();
                    return true;
                }
                if (Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy) * 1.25f) {
                    beginDrag(x);
                }
            }
            if (dragging) {
                updateDrag(x);
                return true;
            }
        } else if (action == MotionEvent.ACTION_UP) {
            float vx = 0f;
            if (velocity != null) {
                velocity.computeCurrentVelocity(1000, maximumFling);
                vx = velocity.getXVelocity(activePointer);
            }
            finishDrag(false, vx);
            return true;
        } else if (action == MotionEvent.ACTION_CANCEL) {
            finishDrag(true, 0f);
            return true;
        }
        return true;
    }

    private void resetGesture() {
        dragging = false;
        thresholdTick = false;
        activePointer = INVALID_POINTER;
        releaseVelocity();
    }

    private void releaseVelocity() {
        if (velocity != null) {
            velocity.recycle();
            velocity = null;
        }
    }

    private void beginDrag(float x) {
        dragging = true;
        thresholdTick = false;
        dragStartX = x;
        dragStartVisual = visualPos;
        originPage = Math.max(0, Math.min(getPageCount() - 1,
                Math.round(visualPos / Math.max(1, getWidth()))));
        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
        if (scrolling) {
            scroller.abortAnimation();
            scrolling = false;
        }
        performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
    }

    private void updateDrag(float x) {
        int width = getWidth();
        if (width <= 0) return;
        float raw = dragStartVisual + (dragStartX - x);
        float max = (getPageCount() - 1) * (float) width;
        visualPos = PagerMath.resistedPosition(raw, max, EDGE_RESISTANCE);
        applyVisual(visualPos, true);
        // 越过翻页确认线时给一次轻触觉提示，告诉用户松手会切页。
        float displacement = visualPos - originPage * (float) width;
        int would = originPage;
        if (displacement > width * COMMIT_FRACTION) would = originPage + 1;
        else if (displacement < -width * COMMIT_FRACTION) would = originPage - 1;
        would = Math.max(0, Math.min(getPageCount() - 1, would));
        boolean crossed = would != originPage;
        if (crossed && !thresholdTick) {
            thresholdTick = true;
            performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
        } else if (!crossed) {
            thresholdTick = false;
        }
    }

    private void finishDrag(boolean cancelled, float velocityX) {
        if (!dragging) {
            resetGesture();
            return;
        }
        dragging = false;
        int width = getWidth();
        if (width <= 0) {
            resetGesture();
            return;
        }
        float displacement = visualPos - originPage * (float) width;
        int target = cancelled ? originPage : PagerMath.decideTarget(originPage,
                getPageCount(), width, displacement, velocityX, flingCommit, COMMIT_FRACTION);
        int baseDuration = 230;
        float speed = Math.abs(velocityX);
        if (speed > flingCommit) {
            baseDuration = (int) Math.max(150, 230 - Math.min(70, speed / 90f));
        }
        releaseVelocity();
        activePointer = INVALID_POINTER;
        thresholdTick = false;
        startScrollTo(target, baseDuration);
    }

    @Override
    public void computeScroll() {
        if (!scrolling) return;
        if (scroller.computeScrollOffset()) {
            visualPos = scroller.getCurrX();
            applyVisual(visualPos, true);
            postInvalidateOnAnimation();
            return;
        }
        scrolling = false;
        visualPos = targetPage * (float) getWidth();
        applyVisual(visualPos, true);
        if (listener != null) listener.onPageSelected(targetPage);
        postInvalidateOnAnimation();
    }

    @Override
    protected void onDetachedFromWindow() {
        scroller.abortAnimation();
        releaseVelocity();
        super.onDetachedFromWindow();
    }
}
