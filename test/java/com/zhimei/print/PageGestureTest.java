package com.zhimei.print;

/** 纯 JVM 回归：翻页手势的速度/距离判定、边界夹紧与越界阻尼。 */
public final class PageGestureTest {
    private static int checks;

    public static void main(String[] args) {
        float width = 1080f;
        // 从第 0 页向左轻扫，距离足够但速度未达阈值 -> 按 30% 确认线切到第 1 页。
        eq("distance commits forward", 1,
                PagerMath.decideTarget(0, 2, width, width * 0.31f, 0f, 320, 0.30f));
        // 拖得不够远且速度不大 -> 弹回原页。
        eq("short drag snaps back", 0,
                PagerMath.decideTarget(0, 2, width, width * 0.29f, 0f, 320, 0.30f));
        // 快速轻扫即使距离很短也切页。
        eq("fast fling forward", 1,
                PagerMath.decideTarget(0, 2, width, width * 0.05f, -800f, 320, 0.30f));
        eq("fast fling backward", 0,
                PagerMath.decideTarget(1, 2, width, -width * 0.05f, 800f, 320, 0.30f));
        // 页边界夹紧：第 0 页继续向右拖、末页继续向左拖都不会越界。
        eq("left boundary clamped", 0,
                PagerMath.decideTarget(0, 2, width, -width, 900f, 320, 0.30f));
        eq("right boundary clamped", 1,
                PagerMath.decideTarget(1, 2, width, width, -900f, 320, 0.30f));
        // 越界阻尼：第一页向右拖是 0.3 倍位移；末页向左拖同样阻尼。
        eq("left edge resistance", -90f,
                PagerMath.resistedPosition(-300f, width, 0.30f));
        eq("right edge resistance", width + 90f,
                PagerMath.resistedPosition(width + 300f, width, 0.30f));
        eq("inside range untouched", 540f,
                PagerMath.resistedPosition(540f, width, 0.30f));
        System.out.println("PageGestureTest OK " + checks + " checks");
    }

    private static void eq(String label, int expected, int actual) {
        checks++;
        if (expected != actual) {
            throw new AssertionError(label + ": expected " + expected + " but was " + actual);
        }
    }

    private static void eq(String label, float expected, float actual) {
        checks++;
        if (Math.abs(expected - actual) > 0.01f) {
            throw new AssertionError(label + ": expected " + expected + " but was " + actual);
        }
    }
}
