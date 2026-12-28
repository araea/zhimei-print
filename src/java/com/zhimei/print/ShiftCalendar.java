package com.zhimei.print;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * 现场班次日历：白班 07:00–19:00，夜班 19:00–次日 07:00。
 *
 * <p>班次按出单时间归属。凌晨 00:00–07:00 仍属于前一天 19:00 开始的夜班，
 * 不会因为跨过零点就被塞进新一天。所有时间按北京时间计算，不依赖设备时区。</p>
 */
final class ShiftCalendar {
    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    static final int DAY_START_HOUR = 7;
    static final int NIGHT_START_HOUR = 19;
    static final long SHIFT_MILLIS = 12L * 3600_000L;
    private static final DateTimeFormatter CLOCK =
            DateTimeFormatter.ofPattern("HH:mm", Locale.CHINA);
    private static final DateTimeFormatter MONTH_DAY_WEEK =
            DateTimeFormatter.ofPattern("MM-dd EEE", Locale.CHINA);
    private static final DateTimeFormatter FULL_DATE =
            DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.CHINA);
    private static final DateTimeFormatter DAY_WEEK =
            DateTimeFormatter.ofPattern("MM-dd EEE", Locale.CHINA);

    private ShiftCalendar() {}

    /** 某个时刻所属班次的开始时间（Unix 毫秒）。 */
    static long shiftStart(long timestamp) {
        ZonedDateTime local = Instant.ofEpochMilli(timestamp).atZone(ZONE);
        LocalDate date = local.toLocalDate();
        int hour = local.getHour();
        LocalDateTime start;
        if (hour >= DAY_START_HOUR && hour < NIGHT_START_HOUR) {
            start = date.atTime(DAY_START_HOUR, 0);
        } else if (hour >= NIGHT_START_HOUR) {
            start = date.atTime(NIGHT_START_HOUR, 0);
        } else {
            start = date.minusDays(1).atTime(NIGHT_START_HOUR, 0);
        }
        return start.atZone(ZONE).toInstant().toEpochMilli();
    }

    static long shiftEnd(long shiftStart) {
        return shiftStart + SHIFT_MILLIS;
    }

    static boolean isDayShift(long shiftStart) {
        return Instant.ofEpochMilli(shiftStart).atZone(ZONE).getHour() == DAY_START_HOUR;
    }

    static long currentShiftStart(long now) {
        return shiftStart(now);
    }

    static String currentShiftName(long now) {
        return isDayShift(currentShiftStart(now)) ? "白班" : "夜班";
    }

    static String hourMinute(long timestamp) {
        return CLOCK.format(Instant.ofEpochMilli(timestamp).atZone(ZONE));
    }

    /** 报头第二行的日期与当前班次，例如「12-29 周二 · 夜班」。 */
    static String currentDayLine(long now) {
        ZonedDateTime local = Instant.ofEpochMilli(now).atZone(ZONE);
        return DAY_WEEK.format(local) + " · " + currentShiftName(now);
    }

    static Info describe(long shiftStart, long now) {
        ZonedDateTime start = Instant.ofEpochMilli(shiftStart).atZone(ZONE);
        LocalDate day = start.toLocalDate();
        LocalDate today = Instant.ofEpochMilli(now).atZone(ZONE).toLocalDate();
        String dateLabel;
        if (day.equals(today)) {
            dateLabel = "今天";
        } else if (day.equals(today.minusDays(1))) {
            dateLabel = "昨天";
        } else if (day.getYear() == today.getYear()) {
            dateLabel = MONTH_DAY_WEEK.format(day);
        } else {
            dateLabel = FULL_DATE.format(day);
        }
        boolean dayShift = start.getHour() == DAY_START_HOUR;
        String shiftName = dayShift ? "白班" : "夜班";
        String timeRange = dayShift ? "07:00–19:00" : "19:00–次日 07:00";
        boolean current = shiftStart == currentShiftStart(now);
        String label = dateLabel + " · " + shiftName;
        String meta = timeRange + (current ? " · 当前班次" : "");
        return new Info(shiftStart, shiftStart + SHIFT_MILLIS, dayShift, current,
                label, dateLabel, shiftName, timeRange, meta);
    }

    static final class Info {
        final long start;
        final long end;
        final boolean day;
        final boolean current;
        final String label;
        final String dateLabel;
        final String shiftName;
        final String timeRange;
        final String meta;

        Info(long start, long end, boolean day, boolean current, String label,
             String dateLabel, String shiftName, String timeRange, String meta) {
            this.start = start;
            this.end = end;
            this.day = day;
            this.current = current;
            this.label = label;
            this.dateLabel = dateLabel;
            this.shiftName = shiftName;
            this.timeRange = timeRange;
            this.meta = meta;
        }
    }
}
