package com.derech.app;

import java.util.Calendar;
import java.util.TimeZone;

/** Dates and times in Israel's time zone. */
final class IsraelTime {
    static final TimeZone ZONE = TimeZone.getTimeZone("Asia/Jerusalem");

    private static int cachedDay = Integer.MIN_VALUE;
    private static long cachedAt;

    /** Follows the system's 12/24-hour setting. */
    static boolean twelveHour;

    /** The local date as an epoch day. */
    static int dayOf(long secs) {
        return (int) Math.floorDiv(secs + ZONE.getOffset(secs * 1000) / 1000, 86400L);
    }

    /**
     * Start of a service day. GTFS defines it as noon minus twelve hours, which differs from
     * midnight when the clocks change.
     */
    static synchronized long midnight(int day) {
        if (day == cachedDay) {
            return cachedAt;
        }
        long noon = day * 86400L + 43200;
        long offset = ZONE.getOffset((noon - 7200) * 1000) / 1000;
        cachedAt = noon - offset - 43200;
        cachedDay = day;
        return cachedAt;
    }

    static Calendar calendar(long secs) {
        Calendar calendar = Calendar.getInstance(ZONE);
        calendar.setTimeInMillis(secs * 1000);
        return calendar;
    }

    static int secondOfDay(long secs) {
        return (int) (secs - midnight(dayOf(secs)));
    }

    static int hourOf(long secs) {
        return calendar(secs).get(Calendar.HOUR_OF_DAY);
    }

    static String hourName(long secs) {
        int hour = hourOf(secs);
        return twelveHour ? (hour % 12 == 0 ? 12 : hour % 12) + (hour < 12 ? " AM" : " PM") : String.valueOf(hour);
    }

    static String formatTime(long secs) {
        Calendar calendar = calendar(secs);
        return formatTime(calendar.get(Calendar.HOUR_OF_DAY), calendar.get(Calendar.MINUTE));
    }

    private static String formatTime(int hour, int minute) {
        return (twelveHour ? hour % 12 == 0 ? 12 : hour % 12 : hour)
                + ":"
                + (minute < 10 ? "0" : "")
                + minute
                + (twelveHour ? hour < 12 ? " AM" : " PM" : "");
    }

    static String formatSecondOfDay(int secOfDay) {
        return formatTime(secOfDay / 3600 % 24, secOfDay / 60 % 60);
    }

    /** When a date starts by the clock, unlike {@link #midnight}. */
    static long wallMidnight(int day) {
        long start = midnight(day);
        while (dayOf(start) < day) {
            start += 3600;
        }
        while (dayOf(start - 1) >= day) {
            start -= 3600;
        }
        return start;
    }

    static String formatDayAndTime(long at, long now) {
        return Names.formatDate(dayOf(at), dayOf(now)) + ", " + formatTime(at);
    }

    /** 0 is Sunday. */
    static int weekday(int day) {
        return Math.floorMod(day + 4, 7);
    }

    static int[] yearMonthDay(int day) {
        Calendar calendar = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        calendar.setTimeInMillis(day * 86400000L);
        return new int[] {
            calendar.get(Calendar.YEAR), calendar.get(Calendar.MONTH) + 1, calendar.get(Calendar.DAY_OF_MONTH)
        };
    }
}
