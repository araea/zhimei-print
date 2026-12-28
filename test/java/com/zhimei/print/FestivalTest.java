package com.zhimei.print;

import java.time.ZonedDateTime;

/** 纯 JVM 回归：岁末/新岁时间窗、文案与开关，以及报头日期/班次行。 */
public final class FestivalTest {
    private static int checks;

    public static void main(String[] args) {
        testBoundaries();
        testCopy();
        testDayLine();
        System.out.println("OK " + checks + " checks");
    }

    private static long at(int year, int month, int day, int hour, int minute, int second) {
        return ZonedDateTime.of(year, month, day, hour, minute, second, 0,
                ShiftCalendar.ZONE).toInstant().toEpochMilli();
    }

    private static void testBoundaries() {
        Festival.Info none = Festival.at(at(2026, 12, 19, 23, 59, 59));
        eq("dec 19 is off", Festival.Phase.NONE, none.phase);
        assertTrue("dec 19 inactive", !none.active());

        Festival.Info first = Festival.at(at(2026, 12, 20, 0, 0, 0));
        eq("dec 20 starts pre", Festival.Phase.PRE, first.phase);
        eq("pre year", 2027, first.year);
        eq("pre days left", 12, first.daysLeft);
        eq("pre seal", "岁", first.seal);
        eq("pre short tag", "距 2027 12 天", first.shortTag);
        eq("pre tag", "岁末 · 距 2027 还有 12 天", first.tag);
        assertTrue("pre hero mentions year", first.hero.contains("2027"));
        assertTrue("pre empty title seasonal", first.emptyTitle.contains("岁末"));
        assertTrue("pre active", first.active());

        Festival.Info eve = Festival.at(at(2026, 12, 31, 23, 59, 59));
        eq("eve phase", Festival.Phase.PRE, eve.phase);
        eq("eve days", 1, eve.daysLeft);
        eq("eve short tag", "明日 2027", eve.shortTag);
        eq("eve tag", "岁末 · 明天就是 2027", eve.tag);

        Festival.Info newYear = Festival.at(at(2027, 1, 1, 0, 0, 0));
        eq("jan 1 new year", Festival.Phase.NEW_YEAR, newYear.phase);
        eq("new year year", 2027, newYear.year);
        eq("new year days", 0, newYear.daysLeft);
        eq("new year seal", "新", newYear.seal);
        eq("new year short tag", "2027 新岁", newYear.shortTag);
        eq("new year tag", "2027 · 新岁启封", newYear.tag);
        assertTrue("new year hero", newYear.hero.contains("万事胜意"));
        assertTrue("new year empty title", newYear.emptyTitle.startsWith("2027 新年好"));

        Festival.Info last = Festival.at(at(2027, 1, 10, 23, 59, 59));
        eq("jan 10 still new year", Festival.Phase.NEW_YEAR, last.phase);

        Festival.Info after = Festival.at(at(2027, 1, 11, 0, 0, 0));
        eq("jan 11 off", Festival.Phase.NONE, after.phase);
        assertTrue("jan 11 inactive", !after.active());

        Festival.Info summer = Festival.at(at(2027, 7, 1, 12, 0, 0));
        eq("summer off", Festival.Phase.NONE, summer.phase);

        // 跨年窗每年都按同一规则成立
        Festival.Info next = Festival.at(at(2027, 12, 31, 12, 0, 0));
        eq("next pre year", 2028, next.year);
        eq("next pre days", 1, next.daysLeft);
        Festival.Info nextYear = Festival.at(at(2028, 1, 3, 12, 0, 0));
        eq("next new year", 2028, nextYear.year);
    }

    private static void testCopy() {
        long dec = at(2026, 12, 29, 12, 0, 0);
        Festival.Info off = Festival.at(dec, false);
        eq("disabled pre", Festival.Phase.NONE, off.phase);
        assertTrue("disabled inactive", !off.active());
        Festival.Info on = Festival.at(dec, true);
        eq("enabled pre", Festival.Phase.PRE, on.phase);
        eq("disabled new year", Festival.Phase.NONE,
                Festival.at(at(2027, 1, 1, 8, 0, 0), false).phase);
    }

    private static void testDayLine() {
        eq("day line day shift", "12-29 周二 · 白班", ShiftCalendar.currentDayLine(at(2026, 12, 29, 10, 0, 0)));
        eq("day line night shift", "12-29 周二 · 夜班", ShiftCalendar.currentDayLine(at(2026, 12, 29, 20, 0, 0)));
        eq("after midnight still night", "12-30 周三 · 夜班",
                ShiftCalendar.currentDayLine(at(2026, 12, 30, 3, 0, 0)));
    }

    private static void check(boolean ok, String label) {
        checks++;
        if (!ok) throw new AssertionError("FAILED: " + label);
    }

    private static void assertTrue(String label, boolean ok) {
        check(ok, label);
    }

    private static void eq(String label, Object expected, Object actual) {
        check(expected == null ? actual == null : expected.equals(actual),
                label + " expected=" + expected + " actual=" + actual);
    }
}
