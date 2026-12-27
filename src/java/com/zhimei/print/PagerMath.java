package com.zhimei.print;

/** 翻页手势的纯决策函数：便于回归测试，也让 SwipePager 的触摸逻辑保持单一来源。 */
final class PagerMath {
    private PagerMath() {}

    static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    /** 拖出页面范围时逐级阻尼：越拖越沉，但始终保留轻微跟手感。 */
    static float resistedPosition(float raw, float max, float resistance) {
        if (raw < 0f) return raw * resistance;
        if (raw > max) return max + (raw - max) * resistance;
        return raw;
    }

    /** 速度优先、距离其次；页边界直接夹紧，不允许越界翻页。 */
    static int decideTarget(int originPage, int pageCount, float width,
                            float displacement, float velocityX, int flingCommit,
                            float commitFraction) {
        int target = originPage;
        if (velocityX <= -flingCommit) target = originPage + 1;
        else if (velocityX >= flingCommit) target = originPage - 1;
        else if (displacement > width * commitFraction) target = originPage + 1;
        else if (displacement < -width * commitFraction) target = originPage - 1;
        return Math.max(0, Math.min(pageCount - 1, target));
    }
}
