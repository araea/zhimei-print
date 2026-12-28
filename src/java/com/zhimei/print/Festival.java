package com.zhimei.print;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;

/**
 * 岁末 / 新岁氛围的时间窗与文案：12 月 20 日起进入「岁末」，次年 1 月 1 日至 10 日为「新岁」。
 *
 * <p>只决定文案与是否点亮装饰，不改任何业务状态；时间按北京时间计算，便于测试与跨时区一致。
 * 用户可在主题面板关闭（{@link Appearance#festival}）。</p>
 */
final class Festival {
    enum Phase { NONE, PRE, NEW_YEAR }

    static final int PRE_START_DAY = 20;
    static final int NEW_YEAR_LAST_DAY = 10;

    static final class Info {
        final Phase phase;
        /** 岁末时是即将到来的年份，新岁时是当前年份；其余为 0。 */
        final int year;
        /** 岁末距元旦的天数；新岁与非节日为 0。 */
        final int daysLeft;
        /** 印章里的单字：「岁」或「新」。 */
        final String seal;
        /** 报头短签，例如「距 2027 3 天」「2027 新岁」。 */
        final String shortTag;
        /** 完整一句，例如「岁末 · 距 2027 还有 3 天」。 */
        final String tag;
        /** 完成页主卡里的新岁贺句。 */
        final String hero;
        /** 空态标题（仅在「确实没有纸单 / 未打印为空」时使用）。 */
        final String emptyTitle;

        Info(Phase phase, int year, int daysLeft, String seal, String shortTag, String tag,
             String hero, String emptyTitle) {
            this.phase = phase;
            this.year = year;
            this.daysLeft = daysLeft;
            this.seal = seal;
            this.shortTag = shortTag;
            this.tag = tag;
            this.hero = hero;
            this.emptyTitle = emptyTitle;
        }

        boolean active() {
            return phase != Phase.NONE;
        }
    }

    static final Info OFF = new Info(Phase.NONE, 0, 0, "", "", "", "", "");

    private Festival() {}

    static Info at(long nowMillis) {
        ZonedDateTime local = Instant.ofEpochMilli(nowMillis).atZone(ShiftCalendar.ZONE);
        LocalDate date = local.toLocalDate();
        int month = date.getMonthValue();
        int day = date.getDayOfMonth();
        if (month == 12 && day >= PRE_START_DAY) {
            int year = date.getYear() + 1;
            LocalDate target = LocalDate.of(year, 1, 1);
            int days = (int) ChronoUnit.DAYS.between(date, target);
            String shortTag = days == 1 ? "明日 " + year : "距 " + year + " " + days + " 天";
            String tag = days == 1 ? "岁末 · 明天就是 " + year
                    : "岁末 · 距 " + year + " 还有 " + days + " 天";
            return new Info(Phase.PRE, year, days, "岁", shortTag, tag,
                    year + " · 岁序更新，春山可望",
                    "岁末 · 暂无待打印纸单");
        }
        if (month == 1 && day <= NEW_YEAR_LAST_DAY) {
            int year = date.getYear();
            return new Info(Phase.NEW_YEAR, year, 0, "新", year + " 新岁",
                    year + " · 新岁启封",
                    year + " · 新岁启封，万事胜意",
                    year + " 新年好 · 暂无待打印纸单");
        }
        return OFF;
    }

    /** 结合用户开关：关闭后不显示任何岁末/新岁装饰。 */
    static Info at(long nowMillis, boolean enabled) {
        return enabled ? at(nowMillis) : OFF;
    }
}
